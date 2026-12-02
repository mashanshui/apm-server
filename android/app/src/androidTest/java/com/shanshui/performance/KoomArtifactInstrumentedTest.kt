package com.shanshui.performance

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 通过示例的 APM SDK 入口验证真实 KOOM 泄漏分析和报告入队。 */
@RunWith(AndroidJUnit4::class)
class KoomArtifactInstrumentedTest {
    /** 正常销毁的 Activity 被回收，且不会产生新的泄漏报告。 */
    @Test
    fun normalDestroyDoesNotProduceReport() {
        assumeTrue("需要显式 Leak 隔离验收 Debug 构建", BuildConfig.DEBUG && BuildConfig.PERFORMANCE_LEAK_ACCEPTANCE)
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val sdk = requireNotNull(PerformanceSdk.current()) { "示例未初始化 APM SDK" }
        val eventsDirectory = File(targetContext.noBackupFilesDir, "$REPORT_DIRECTORY/events")
        val existingEvents = eventsDirectory.listFiles()?.map { it.name }?.toSet().orEmpty()
        /** 观察测试前已有的 HPROF，避免误把历史文件算作新转储。 */
        val hprofDirectory = File(targetContext.getExternalFilesDir(null), "performance/oom/memory/hprof-aly")
        val existingHprofs = hprofDirectory.listFiles()?.filter { it.extension == "hprof" }?.map { it.name }?.toSet().orEmpty()
        /** 通过仅存在于 Debug 的探针检查实际受理状态。 */
        val dumpAccepted = Class.forName("com.shanshui.performance.memory.leak.LeakAcceptanceSetup")
            .getMethod("hasAcceptedDump")
        assertFalse("正常销毁测试开始前不能已有堆转储", dumpAccepted.invoke(null) as Boolean)
        val application = targetContext.applicationContext as Application
        val collected = ReferenceQueue<Activity>()
        val reference = AtomicReference<WeakReference<Activity>>()
        val destroyed = CountDownLatch(1)
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            /** 创建事件无须处理。 */
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            /** 启动事件无须处理。 */
            override fun onActivityStarted(activity: Activity) = Unit
            /** 恢复事件无须处理。 */
            override fun onActivityResumed(activity: Activity) = Unit
            /** 暂停事件无须处理。 */
            override fun onActivityPaused(activity: Activity) = Unit
            /** 停止事件无须处理。 */
            override fun onActivityStopped(activity: Activity) = Unit
            /** 状态保存事件无须处理。 */
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            /** 只记录被测页面的弱引用，并通知测试线程销毁已完成。 */
            override fun onActivityDestroyed(activity: Activity) {
                if (activity is TestMemoryLeakActivity) {
                    reference.set(WeakReference(activity, collected))
                    destroyed.countDown()
                }
            }
        }
        application.registerActivityLifecycleCallbacks(lifecycle)
        try {
            targetContext.startActivity(Intent(targetContext, TestMemoryLeakActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            onView(withId(R.id.normalDestroyButton)).perform(click())
            assertTrue("正常销毁回调未执行", destroyed.await(5, TimeUnit.SECONDS))
            targetContext.startActivity(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val deadline = SystemClock.uptimeMillis() + NORMAL_WAIT_MILLIS
            var wasCollected = false
            while (SystemClock.uptimeMillis() < deadline && !wasCollected) {
                // 只检查引用队列，避免测试线程因反复读取弱引用而暂时持有 Activity。
                wasCollected = collected.poll() === reference.get()
                SystemClock.sleep(REPORT_POLL_INTERVAL_MILLIS)
            }
            assertTrue("正常销毁的 Activity 未被回收", wasCollected)
            // 检查线程完成后仍需观察一次排队窗口，不能只凭弱引用已清空判断。
            SystemClock.sleep(1_500L)
            val newEvents = eventsDirectory.listFiles()?.filter { it.name !in existingEvents }.orEmpty()
            assertTrue("正常销毁不应入队泄漏报告", newEvents.isEmpty())
            assertFalse("正常销毁不应受理堆转储", dumpAccepted.invoke(null) as Boolean)
            /** 检查观察窗口内没有新增的堆文件。 */
            val newHprofs = hprofDirectory.listFiles()?.filter { it.extension == "hprof" && it.name !in existingHprofs }.orEmpty()
            assertTrue("正常销毁不应创建 HPROF", newHprofs.isEmpty())
            Log.i(TAG, "正常销毁的 Activity 已回收，未受理堆转储或产生报告")
        } finally {
            application.unregisterActivityLifecycleCallbacks(lifecycle)
            sdk.close()
        }
    }

    /** 验证 Activity 路径、成功回调、完整报告和共享运行身份。 */
    @Test
    fun leakProducesPersistentReportArtifact() {
        assumeTrue("需要显式 Leak 隔离验收 Debug 构建", BuildConfig.DEBUG && BuildConfig.PERFORMANCE_LEAK_ACCEPTANCE)
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val sdk = requireNotNull(PerformanceSdk.current()) { "示例未初始化 APM SDK" }
        assertTrue("主进程 Leak 组件不可用", sdk.isMemoryLeakAvailable)
        val reportRoot = File(targetContext.noBackupFilesDir, REPORT_DIRECTORY)
        val eventsDirectory = File(reportRoot, "events")
        val existingEvents = eventsDirectory.listFiles()?.map { it.name }?.toSet().orEmpty()
        val scenario = ActivityScenario.launch(TestMemoryLeakActivity::class.java)
        onView(withId(R.id.leakDestroyButton)).perform(click())
        scenario.close()
        // ActivityScenario 关闭时会切换到测试进程的空页面，因此之后再恢复宿主前台。
        val foreground = ActivityScenario.launch(MainActivity::class.java)
        try {
            // 只接受本次触发后新产生且元数据、报告均已落盘的队列项。
            val deadline = SystemClock.uptimeMillis() + REPORT_WAIT_MILLIS
            var eventDirectory: File? = null
            while (SystemClock.uptimeMillis() < deadline && eventDirectory == null) {
                eventDirectory = eventsDirectory.listFiles()?.firstOrNull { directory ->
                    directory.isDirectory && directory.name !in existingEvents &&
                        File(directory, "record.json").isFile && File(directory, "report.json").isFile
                }
                if (eventDirectory == null) SystemClock.sleep(REPORT_POLL_INTERVAL_MILLIS)
            }
            assertNotNull("真实 KOOM 报告未进入 APM 队列", eventDirectory)
            val directory = requireNotNull(eventDirectory)
            val report = JSONObject(File(directory, "report.json").readText())
            val metadata = JSONObject(File(directory, "record.json").readText()).getJSONObject("metadata")
            assertEquals("activity_retained", report.getJSONObject("runningInfo").getString("dumpReason"))
            val paths = report.getJSONArray("gcPaths")
            assertTrue("报告未包含测试 Activity 的引用链", (0 until paths.length()).any { index ->
                val path = paths.getJSONObject(index)
                path.optString("leakReason") == "Activity Leak" &&
                    path.optString("gcRoot").isNotBlank() &&
                    path.getJSONArray("path").toString().contains("TestMemoryLeakActivity")
            })
            assertEquals(sdk.sessionId, metadata.getString("sessionId"))
            assertEquals(sdk.processId, metadata.getString("processId"))
            assertEquals(directory.name, metadata.getString("eventId"))
            val hprofSize = File(targetContext.cacheDir, "leak-acceptance-hprof-size")
            val cleanupDeadline = SystemClock.uptimeMillis() + 5_000L
            while (!hprofSize.isFile && SystemClock.uptimeMillis() < cleanupDeadline) {
                SystemClock.sleep(REPORT_POLL_INTERVAL_MILLIS)
            }
            assertTrue("未观察到非空 HPROF", hprofSize.isFile && hprofSize.readText().toLong() > 0L)
            if (InstrumentationRegistry.getArguments().getString("expectRetry") == "true") {
                // 联合验收在后端已接收时故意返回 503，确保进程退出前退避状态已持久化。
                val recordFile = File(directory, "record.json")
                val retryDeadline = SystemClock.uptimeMillis() + 15_000L
                var attempts = 0
                while (SystemClock.uptimeMillis() < retryDeadline && attempts == 0) {
                    attempts = runCatching { JSONObject(recordFile.readText()).getInt("attempts") }.getOrDefault(0)
                    if (attempts == 0) SystemClock.sleep(REPORT_POLL_INTERVAL_MILLIS)
                }
                assertTrue("可重试结果未持久化", attempts > 0 && directory.isDirectory)
                Log.i(TAG, "可重试报告及原事件身份已持久化")
            }
            Log.i(TAG, "APM 已接收真实 KOOM Activity 报告并保存共享身份")
        } finally {
            foreground.close()
            sdk.close()
        }
    }

    /** 新进程恢复旧报告并在服务端确认后清理原队列项。 */
    @Test
    fun restartRecoversPendingReport() {
        assumeTrue("仅用于显式 HTTP 联合验收", InstrumentationRegistry.getArguments().getString("verifyRestored") == "true")
        val arguments = InstrumentationRegistry.getArguments()
        val eventId = requireNotNull(arguments.getString("expectedEventId"))
        val previousProcessId = requireNotNull(arguments.getString("previousProcessId"))
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val sdk = requireNotNull(PerformanceSdk.current()) { "新进程未初始化 APM SDK" }
        val eventDirectory = File(targetContext.noBackupFilesDir, "$REPORT_DIRECTORY/events/$eventId")
        try {
            assertNotEquals("联合验收必须在新进程执行", previousProcessId, sdk.processId)
            assertTrue("重启时旧报告未保留", eventDirectory.isDirectory)
            val restored = JSONObject(File(eventDirectory, "record.json").readText()).getJSONObject("metadata")
            assertEquals(eventId, restored.getString("eventId"))
            assertEquals(previousProcessId, restored.getString("processId"))
            val deadline = SystemClock.uptimeMillis() + REPORT_WAIT_MILLIS
            while (eventDirectory.exists() && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(REPORT_POLL_INTERVAL_MILLIS)
            }
            assertTrue("服务端确认后旧队列项未清理", !eventDirectory.exists())
            Log.i(TAG, "新进程已恢复并确认旧报告")
        } finally {
            sdk.close()
        }
    }

    /** 异步 dump、独立进程分析与本地入队的等待边界。 */
    private companion object {
        /** 测试日志标签。 */
        const val TAG = "KoomArtifactTest"
        /** APM 内存报告队列目录。 */
        const val REPORT_DIRECTORY = "performance-memory-leak-reporter"
        /** 真实分析最长等待时间。 */
        const val REPORT_WAIT_MILLIS = 90_000L
        /** 正常销毁后的首次 GC 和引用清理等待边界。 */
        const val NORMAL_WAIT_MILLIS = 10_000L
        /** 队列轮询周期。 */
        const val REPORT_POLL_INTERVAL_MILLIS = 250L
    }
}
