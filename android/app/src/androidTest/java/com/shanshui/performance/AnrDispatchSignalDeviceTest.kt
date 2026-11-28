package com.shanshui.performance

import android.app.Application
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Process
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shanshui.performance.anr.AnrComponent
import com.shanshui.performance.anr.AnrConfig
import com.shanshui.performance.anr.AnrHandle
import com.shanshui.performance.anr.AnrReportResult
import com.shanshui.performance.anr.AnrReportSummary
import com.shanshui.performance.anr.AnrReportType
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 用受控外部 SIGQUIT 验证调度快照与确认报告之间的关联。 */
@RunWith(AndroidJUnit4::class)
class AnrDispatchSignalDeviceTest {
    /** 阻塞期间收到外部信号，报告必须保存同次执行中消息。 */
    @Test
    fun externalSignalSavesCurrentDispatchInMatchingReport() {
        /** 使用隔离 Application 和受支持的 64 位进程。 */
        val application = ApplicationProvider.getApplicationContext<Application>()
        assumeTrue(application.javaClass == Application::class.java)
        assumeTrue(Build.VERSION.SDK_INT >= 23 && Process.is64Bit())
        assumeTrue(Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val handleRef = AtomicReference<AnrHandle>()
        instrumentation.runOnMainSync { handleRef.set(AnrComponent.start(application, AnrConfig(enabled = true))) }
        val handle = handleRef.get()
        assertTrue(handle.isAvailable)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val saved = CountDownLatch(1)
        val summary = AtomicReference<AnrReportSummary>()
        val handler = Handler(Looper.getMainLooper())
        try {
            handle.setReportListener {
                if (it.type == AnrReportType.SIGNAL_ANR) { summary.set(it); saved.countDown() }
            }
            handler.post { entered.countDown(); release.await(15, TimeUnit.SECONDS) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            /** 过期队首消息触发 Matrix 原有消息超时判断。 */
            val due = (SystemClock.uptimeMillis() - 15_000L).coerceAtLeast(1L)
            assertTrue(handler.sendMessageAtTime(Message.obtain(handler, TEST_MESSAGE), due))
            val sender = java.lang.ProcessBuilder("/system/bin/sh", "-c", "kill -3 ${Process.myPid()}").start()
            assertEquals(0, sender.waitFor())
            assertTrue("受控外部信号未保存 ANR 报告", saved.await(10, TimeUnit.SECONDS))
            val report = (handle.reports.read(summary.get().id) as AnrReportResult.Success).value
            assertEquals(report.id, report.captureId)
            assertEquals("ok", report.dispatchTimeline?.status)
            assertNotNull(report.dispatchTimeline?.capturedAt)
            assertEquals("running", report.dispatchTimeline?.running?.type)
            assertNull(report.dispatchTimeline?.running?.cpuTimeMs)
            assertTrue(handle.reports.delete(report.id) is AnrReportResult.Success)
        } finally {
            release.countDown()
            handler.removeMessages(TEST_MESSAGE)
            instrumentation.runOnMainSync { handle.close() }
        }
    }

    /** 专用于构造过期队首消息。 */
    private companion object { const val TEST_MESSAGE = 42_427 }
}
