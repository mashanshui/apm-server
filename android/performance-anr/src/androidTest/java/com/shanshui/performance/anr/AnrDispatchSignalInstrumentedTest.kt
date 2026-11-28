package com.shanshui.performance.anr

import android.app.ActivityManager
import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shanshui.performance.LooperMonitor
import com.shanshui.performance.anr.internal.SignalAnrTracer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 验证早期 Java 采样和延迟确认之间的消息快照归属。 */
@RunWith(AndroidJUnit4::class)
class AnrDispatchSignalInstrumentedTest {
    /** 主线程恢复和相邻捕获不会改变已取得的快照。 */
    @Test
    fun delayedReportsKeepEachEarlySnapshot() {
        /** 用真实主 Looper 边界记录消息。 */
        val recorder = AnrDispatchRecorder()
        val subscription = LooperMonitor.subscribe(Looper.getMainLooper(), recorder)
        val handler = Handler(Looper.getMainLooper())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val recovered = CountDownLatch(1)
        /** 保存每次采样与随后确认时实际收到的对象。 */
        val samples = mutableListOf<AnrDispatchTimeline>()
        val reports = ConcurrentHashMap<String, AnrDispatchTimeline>()
        val unavailable = ConcurrentHashMap.newKeySet<String>()
        val captures = AtomicInteger()
        val application = ApplicationProvider.getApplicationContext<Application>()
        val tracer = SignalAnrTracer(application)
        tracer.setSignalAnrDetectedListener(object : SignalAnrTracer.SignalAnrDetectedListener {
            /** 每次外部采样只读取一次当前会话状态。 */
            override fun onCaptureDispatchTimeline(): AnrDispatchTimeline {
                if (captures.incrementAndGet() == 3) throw IllegalStateException("受控采样失败")
                return recorder.snapshot(subscription.attachmentState).also { synchronized(samples) { samples.add(it) } }
            }

            /** 保存传入确认报告的同次快照。 */
            override fun onAnrDetectedWithTimeline(captureId: String, occurredAt: Long, stack: String, message: String?,
                whenMillis: Long?, foreground: Boolean, fromError: Boolean, cgroup: String, anrInfo: String?,
                timeline: AnrDispatchTimeline?) {
                if (timeline == null) unavailable.add(captureId) else reports[captureId] = timeline
            }

            /** 当前测试只验证带快照的确认回调。 */
            override fun onAnrDetected(captureId: String, occurredAt: Long, stack: String, message: String?,
                whenMillis: Long?, foreground: Boolean, fromError: Boolean, cgroup: String, anrInfo: String?) = Unit
            /** 当前测试不发送 debugger 信号。 */
            override fun onNativeBacktraceDetected(stack: String, message: String, whenMillis: Long, fromError: Boolean) = Unit
            /** 当前测试不解析锁环。 */
            override fun onDeadLockAnrDetected(mainThread: String, lockThread1: String, lockThread2: String,
                waitingList: MutableMap.MutableEntry<IntArray, Array<String>>) = Unit
            /** 当前测试不解析 nativePollOnce。 */
            override fun onMainThreadStuckAtNativePollOnce(mainThread: String) = Unit
        })
        try {
            handler.post { entered.countDown(); release.await(5, TimeUnit.SECONDS) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            /** 只调用 Matrix 的 Java 采样入口，不发出系统信号。 */
            val entry = SignalAnrTracer::class.java.getDeclaredMethod("onANRDumped").apply { isAccessible = true }
            val firstId = entry.invoke(null) as String
            assertNotNull(samples[0].running)
            release.countDown()
            handler.post { recovered.countDown() }
            assertTrue(recovered.await(5, TimeUnit.SECONDS))
            val secondId = entry.invoke(null) as String
            val thirdId = entry.invoke(null) as String
            assertNotEquals(firstId, secondId)
            assertTrue("没有确认的 Java 采样不应产生报告", reports.isEmpty())
            assertEquals(3, captures.get())

            /** 模拟系统错误状态稍后确认，按捕获标识读取原先保存的 Capture。 */
            val captureClass = Class.forName("com.shanshui.performance.anr.internal.SignalAnrTracer\$Capture")
            val captureMap = SignalAnrTracer::class.java.getDeclaredField("activeCaptures").apply { isAccessible = true }
                .get(null) as Map<*, *>
            val report = SignalAnrTracer::class.java.getDeclaredMethod("report", captureClass,
                Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
                ActivityManager.ProcessErrorStateInfo::class.java).apply { isAccessible = true }
            report.invoke(null, captureMap[firstId], true, true, null)
            report.invoke(null, captureMap[secondId], true, true, null)
            report.invoke(null, captureMap[thirdId], true, true, null)
            assertSame(samples[0], reports[firstId])
            assertSame(samples[1], reports[secondId])
            assertNotNull(reports[firstId]!!.running)
            assertTrue("采样失败仍应交付原始 ANR 判定", unavailable.contains(thirdId))
            assertEquals("确认时不得重新采样", 3, captures.get())
        } finally {
            release.countDown()
            tracer.setSignalAnrDetectedListener(null)
            subscription.close()
        }
    }
}
