package com.shanshui.modularconsumer.leak

import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 使用发布坐标和混淆 APK 验证 KOOM 成功回调接入 APM 队列。 */
@RunWith(AndroidJUnit4::class)
class MinifiedLeakConsumerTest {
    /** 保持模拟器线程压力，验证真实分析报告和元数据可反序列化。 */
    @Test
    fun releaseCallbackPersistsKoomReport() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        val eventsDirectory = File(context.noBackupFilesDir, "performance-memory-leak-reporter/events")
        val hprofDirectory = File(context.getExternalFilesDir(null), "performance/oom/memory/hprof-aly")
        val existingEvents = eventsDirectory.listFiles()?.map { it.name }?.toSet().orEmpty()
        val releaseThreads = CountDownLatch(1)
        val threads = (1..THREAD_COUNT).map { index ->
            Thread({
                try {
                    releaseThreads.await(THREAD_WAIT_SECONDS, TimeUnit.SECONDS)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }, "koom-release-probe-$index").apply { start() }
        }
        val intent = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
            .putExtra("keepLeakMonitorRunning", true)
        val foreground = instrumentation.startActivitySync(intent)
        try {
            val deadline = SystemClock.uptimeMillis() + REPORT_WAIT_MILLIS
            var eventDirectory: File? = null
            var hprofSize = 0L
            while (SystemClock.uptimeMillis() < deadline && eventDirectory == null) {
                hprofSize = maxOf(hprofSize, hprofDirectory.listFiles()
                    ?.filter { it.extension == "hprof" }?.maxOfOrNull { it.length() } ?: 0L)
                eventDirectory = eventsDirectory.listFiles()?.firstOrNull { directory ->
                    directory.isDirectory && directory.name !in existingEvents &&
                        File(directory, "record.json").isFile && File(directory, "report.json").isFile
                }
                if (eventDirectory == null) SystemClock.sleep(POLL_INTERVAL_MILLIS)
            }
            assertNotNull("混淆 APK 未接收到 KOOM 成功报告", eventDirectory)
            assertTrue("线程压力路径未产生非空 HPROF", hprofSize > 0L)
            val directory = requireNotNull(eventDirectory)
            val report = JSONObject(File(directory, "report.json").readText())
            val metadata = JSONObject(File(directory, "record.json").readText()).getJSONObject("metadata")
            assertTrue(report.getJSONObject("runningInfo").getString("dumpReason").contains("reason_thread_oom"))
            assertNotNull(report.getJSONArray("gcPaths"))
            assertNotNull(report.getJSONArray("classInfos"))
            assertNotNull(report.getJSONArray("leakObjects"))
            assertEquals(directory.name, metadata.getString("eventId"))
            assertEquals(context.packageName, metadata.getString("packageName"))
            assertEquals(4, UUID.fromString(metadata.getString("processId")).version())
            assertFalse(metadata.getString("sessionId").isBlank())
            Log.i("MinifiedLeakTest", "线程压力报告已入队，HPROF 字节数=$hprofSize，引用链数=${report.getJSONArray("gcPaths").length()}")
        } finally {
            releaseThreads.countDown()
            threads.forEach { it.join(1_000L) }
            instrumentation.runOnMainSync { foreground.finish() }
        }
    }

    /** 设备探针使用的等待边界和线程数。 */
    private companion object {
        /** 超过当前 APM KOOM 配置的线程阈值。 */
        const val THREAD_COUNT = 64
        /** 防止测试异常时长期保留线程。 */
        const val THREAD_WAIT_SECONDS = 120L
        /** 等待堆转储、独立分析和入队的最长时间。 */
        const val REPORT_WAIT_MILLIS = 90_000L
        /** 轮询队列的间隔。 */
        const val POLL_INTERVAL_MILLIS = 250L
    }
}
