package com.shanshui.performance.memory.leak

import android.app.Application
import com.shanshui.performance.ApplicationMetadata
import com.shanshui.performance.core.PerformanceEventContext
import com.shanshui.performance.identity.RuntimeIdentity
import com.shanshui.performance.network.NetworkConfig
import com.shanshui.performance.network.TransportSession
import java.io.Closeable
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证 Leak 组件对 KOOM 准备、回滚和会话资源的归属。 */
class LeakComponentBoundaryTest {
    /** 禁用时只准备公共配置，不创建 reporter 或监控。 */
    @Test
    fun disabledLeakPreparesCommonConfigWithoutStartingKoom() {
        val boundary = FakeLeakKoomBoundary()
        withTransport { session ->
            val handle = LeakComponent.startInternal(
                Application(), MemoryLeakConfig(enabled = false), createContext(), session, boundary,
                reporterFactory = { error("禁用时不应创建报告队列") },
            )
            assertFalse(handle.isAvailable)
            assertEquals(1, boundary.ensureCommonConfigCalls)
            assertEquals(0, boundary.initCalls)
            handle.close()
            assertEquals(0, boundary.stopCalls)
        }
    }

    /** 采样未命中时仅启动历史报告上传器，关闭句柄时释放上传资源。 */
    @Test
    fun unsampledLeakKeepsPendingReportUploaderWithoutStartingKoom() {
        /** 记录上传器关闭事件。 */
        val events = mutableListOf<String>()
        /** 记录 KOOM 边界调用。 */
        val boundary = FakeLeakKoomBoundary(events = events)
        withTransport { session ->
            /** 只负责补传的组件句柄。 */
            val handle = LeakComponent.startInternal(
                Application(), MemoryLeakConfig(enabled = false), createContext(), session, boundary,
                uploadPendingReportsWhenDisabled = true,
                reporterFactory = { FakeReportSink(events) },
            )
            assertFalse(handle.isAvailable)
            assertEquals(1, boundary.ensureCommonConfigCalls)
            assertEquals(0, boundary.initCalls)
            handle.close()
            handle.close()
            assertEquals(listOf("reporter"), events)
        }
    }

    /** 非主进程即使未命中采样也不能启动历史报告上传器。 */
    @Test
    fun unsampledLeakDoesNotStartUploaderInOtherProcess() {
        /** 模拟普通子进程。 */
        val boundary = FakeLeakKoomBoundary(isMainProcess = false)
        withTransport { session ->
            /** 非主进程的降级句柄。 */
            val handle = LeakComponent.startInternal(
                Application(), MemoryLeakConfig(enabled = false), createContext(), session, boundary,
                uploadPendingReportsWhenDisabled = true,
                reporterFactory = { error("非主进程不应创建报告队列") },
            )
            assertFalse(handle.isAvailable)
            assertEquals(0, boundary.initCalls)
            handle.close()
        }
    }

    /** 分析子进程只执行公共配置准备，不创建上传队列。 */
    @Test
    fun analysisProcessOnlyPreparesCommonConfig() {
        val boundary = FakeLeakKoomBoundary(isAnalysisProcess = true)
        withTransport { session ->
            val handle = LeakComponent.startInternal(
                Application(), MemoryLeakConfig(enabled = true), createContext(), session, boundary,
                reporterFactory = { error("分析进程不应创建报告队列") },
            )
            assertFalse(handle.isAvailable)
            assertEquals(1, boundary.ensureCommonConfigCalls)
            assertEquals(0, boundary.initCalls)
            handle.close()
        }
    }

    /** 普通子进程不能创建监控或报告队列。 */
    @Test
    fun nonMainProcessDoesNotStartLeakMonitoring() {
        val boundary = FakeLeakKoomBoundary(isMainProcess = false)
        withTransport { session ->
            val handle = LeakComponent.startInternal(
                Application(), MemoryLeakConfig(), createContext(), session, boundary,
                reporterFactory = { error("普通子进程不应创建报告队列") },
            )
            assertFalse(handle.isAvailable)
            assertEquals(0, boundary.initCalls)
            handle.close()
        }
    }

    /** KOOM 不支持当前设备时不创建报告队列或监控。 */
    @Test
    fun unsupportedKoomDoesNotCreateReporterOrMonitor() {
        /** 使用声明设备不支持的 KOOM 边界。 */
        val boundary = FakeLeakKoomBoundary(supported = false)
        withTransport { session ->
            /** 拒绝 reporter 创建可发现错误的资源分配。 */
            val handle = LeakComponent.startInternal(
                Application(), MemoryLeakConfig(), createContext(), session, boundary,
                reporterFactory = { error("不支持设备时不应创建报告队列") },
            )
            assertFalse(handle.isAvailable)
            assertEquals(0, boundary.initCalls)
            handle.close()
        }
    }

    /** 启用时绑定当前 reporter，并按监控、reporter 的顺序各关闭一次。 */
    @Test
    fun enabledLeakOwnsItsMonitorAndReporter() {
        val events = mutableListOf<String>()
        val boundary = FakeLeakKoomBoundary(events = events)
        val reporter = FakeReportSink(events)
        withTransport { session ->
            val handle = LeakComponent.startInternal(
                Application(), MemoryLeakConfig(), createContext(), session, boundary,
                reporterFactory = { reporter },
            )
            assertTrue(handle.isAvailable)
            assertEquals(1, boundary.initCalls)
            assertSame(reporter, boundary.reporter)
            handle.close()
            handle.close()
            assertEquals(listOf("monitor", "reporter"), events)
        }
    }

    /** 初始化失败时只关闭本次 reporter，不停止其他会话。 */
    @Test
    fun failedInitializationClosesOnlyNewReporter() {
        val events = mutableListOf<String>()
        val boundary = FakeLeakKoomBoundary(events = events, failInit = true)
        withTransport { session ->
            assertThrows(IllegalStateException::class.java) {
                LeakComponent.startInternal(
                    Application(), MemoryLeakConfig(), createContext(), session, boundary,
                    reporterFactory = { FakeReportSink(events) },
                )
            }
            assertEquals(listOf("reporter"), events)
            assertEquals(0, boundary.stopCalls)
        }
    }

    /** 执行测试并确保传输会话关闭。 */
    private fun withTransport(block: (TransportSession) -> Unit) {
        val session = TransportSession.create(NetworkConfig("http://localhost", "test-key"))
        try {
            block(session)
        } finally {
            session.close()
        }
    }

    /** 创建不依赖 Android PackageManager 的共享事件上下文。 */
    private fun createContext(): PerformanceEventContext = PerformanceEventContext(
        runtimeIdentity = RuntimeIdentity(
            sessionId = "00000000-0000-4000-8000-000000000001",
            processId = "00000000-0000-4000-8000-000000000001",
        ),
        anonymousDeviceId = "anonymous-device",
        applicationMetadata = ApplicationMetadata("com.shanshui.test", "1.0", 1),
        buildId = "test-build",
    )

    /** 记录报告资源的关闭行为。 */
    private class FakeReportSink(private val events: MutableList<String>) : LeakReportSink {
        /** 测试中的入队默认成功。 */
        override fun enqueueReport(file: File, content: String): Boolean = true

        /** 记录 reporter 关闭。 */
        override fun close() { events.add("reporter") }
    }

    /** 记录 KOOM 边界调用，避免触发真实分析和 dump。 */
    private class FakeLeakKoomBoundary(
        /** 是否将调用方视为分析子进程。 */
        private val isAnalysisProcess: Boolean = false,
        /** 是否将调用方视为主进程。 */
        private val isMainProcess: Boolean = true,
        /** 是否模拟 KOOM 支持当前设备。 */
        private val supported: Boolean = true,
        /** 初始化是否模拟失败。 */
        private val failInit: Boolean = false,
        /** 会话资源的关闭顺序。 */
        private val events: MutableList<String> = mutableListOf(),
    ) : LeakKoomBoundary {
        /** 公共配置准备次数。 */
        var ensureCommonConfigCalls: Int = 0
        /** 监控初始化次数。 */
        var initCalls: Int = 0
        /** 会话停止次数。 */
        var stopCalls: Int = 0
        /** 本次绑定的 reporter。 */
        var reporter: LeakReportSink? = null

        /** 判断测试进程是否为分析子进程。 */
        override fun isHeapAnalysisProcess(application: Application): Boolean = isAnalysisProcess
        /** 判断测试进程是否为主进程。 */
        override fun isMainProcess(application: Application): Boolean = isMainProcess
        /** 记录公共配置准备。 */
        override fun ensureCommonConfig(application: Application) { ensureCommonConfigCalls++ }
        /** 返回测试指定的设备支持状态。 */
        override fun isSupported(): Boolean = supported
        /** 返回只归本次组件所有的监控句柄。 */
        override fun init(application: Application, reporter: LeakReportSink): Closeable {
            initCalls++
            if (failInit) error("模拟 KOOM 初始化失败")
            this.reporter = reporter
            return Closeable { stopCalls++; events.add("monitor") }
        }
    }
}
