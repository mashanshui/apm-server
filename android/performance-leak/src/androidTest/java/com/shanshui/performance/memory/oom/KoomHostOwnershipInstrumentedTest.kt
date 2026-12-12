package com.shanshui.performance.memory.oom

import android.app.Application
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kwai.koom.base.CommonConfig
import com.kwai.koom.base.MonitorLog
import com.kwai.koom.base.MonitorManager
import com.kwai.koom.base.sdkVersionMatch
import com.kwai.koom.javaoom.monitor.ActivityLeakConfig
import com.kwai.koom.javaoom.monitor.OOMMonitor
import com.kwai.koom.javaoom.monitor.OOMMonitorConfig
import com.kwai.koom.javaoom.monitor.OOMReportUploader
import com.shanshui.performance.memory.leak.LeakAcceptanceSetup
import com.shanshui.performance.memory.leak.LeakReportSink
import com.shanshui.performance.memory.leak.MemoryLeakConfig
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 验证已有 KOOM 宿主和不支持设备的真实进程边界。 */
@RunWith(AndroidJUnit4::class)
class KoomHostOwnershipInstrumentedTest {
    /** APM 取得会话失败时保留宿主配置；不支持时不启动或消费转储额度。 */
    @Test
    fun preservesExistingHostAndSkipsUnsupportedDump() {
        /** 当前仪器会话及其目标应用。 */
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext as Application
        /** 分别统计宿主日志、生命周期注册和报告交付。 */
        val hostLogs = AtomicInteger()
        val lifecycleRegistrations = AtomicInteger()
        val hostReports = AtomicInteger()
        /** 宿主自定义日志是配置是否被覆盖的直接证据。 */
        val logger = object : com.kwai.koom.base.Log {
            /** 通过宿主日志接口确认公共配置仍然有效。 */
            override fun i(tag: String, msg: String): Int {
                if (tag == "KoomHostTest" && msg == "host configuration retained") hostLogs.incrementAndGet()
                if (tag == "MonitorManager" && msg == "application lifecycle extension registered") lifecycleRegistrations.incrementAndGet()
                return 0
            }
        }
        /** 原宿主持有的公共配置和监控配置。 */
        val hostConfig = CommonConfig.Builder().setApplication(application)
            .setVersionNameInvoker { "host-owned" }.setSdkVersionMatch(true).setLog(logger).build()
        val monitorConfig = OOMMonitorConfig.Builder()
            .setActivityLeakConfig(ActivityLeakConfig(enabled = true)).build()
        /** 原宿主的成功报告接收方。 */
        val receiver = object : OOMReportUploader {
            /** 测试未触发报告，记录任何意外交付。 */
            override fun upload(file: File, content: String) { hostReports.incrementAndGet() }
        }
        /** 模拟 APM 新建、但尚未取得 KOOM 所有权的接收方。 */
        val reporter = object : LeakReportSink {
            /** 仅验证启动被拒绝，不应产生 APM 报告。 */
            override fun enqueueReport(file: File, content: String): Boolean = false
            /** 测试替身不持有资源。 */
            override fun close() = Unit
        }
        /** 原宿主持有的监控句柄。 */
        lateinit var ownedSession: Closeable
        instrumentation.runOnMainSync {
            MonitorManager.initCommonConfig(hostConfig).onApplicationCreate()
            MonitorManager.addMonitorConfig(monitorConfig)
            ownedSession = OOMMonitor.startOwnedLoop(receiver, 60_000L)
        }
        try {
            /** 验证 APM 的接入被已有会话拒绝。 */
            val rejection = runCatching { OOMMonitorInitTask.init(application, MemoryLeakConfig(), reporter) }.exceptionOrNull()
            assertTrue("已有宿主会话不应被 APM 接管", rejection is IllegalStateException)
            MonitorLog.i("KoomHostTest", "host configuration retained")
            assertEquals("APM 不应替换宿主日志配置", 1, hostLogs.get())
            assertEquals("APM 不应重复注册公共生命周期观察者", 1, lifecycleRegistrations.get())
            /** 普通回调入口也不能接管现有会话。 */
            val later = runCatching { OOMMonitor.bindReportUploader(receiver) }.exceptionOrNull()
            assertTrue("已有宿主会话不应被普通绑定覆盖", later is IllegalStateException)
            assertTrue(sdkVersionMatch())
            Log.i("KoomHostTest", "已有宿主配置和监控会话均已保留")
        } finally {
            ownedSession.close()
        }

        // 使用同一真实监控对象切换支持状态，核对拒绝路径没有消耗本进程额度。
        /** 模拟宿主判定当前设备不支持 KOOM。 */
        val unsupported = CommonConfig.Builder().setApplication(application)
            .setVersionNameInvoker { "unsupported-test" }.setSdkVersionMatch(false).setLog(logger).build()
        MonitorManager.initCommonConfig(unsupported)
        try {
            assertFalse("APM 应尊重已有宿主的不支持标志", OOMMonitorInitTask.isSupported())
            OOMMonitor.startLoop(true, false, 0L)
            OOMMonitor.dumpAndAnalysis()
            assertFalse("不支持的转储不能消费进程额度", LeakAcceptanceSetup.hasAcceptedDump())
            /** 不支持时独占会话必须拒绝创建。 */
            val rejection = runCatching { OOMMonitor.startOwnedLoop(receiver, 0L) }.exceptionOrNull()
            assertTrue("不支持时不能建立监控会话", rejection is IllegalStateException)
            assertEquals(0, hostReports.get())
            Log.i("KoomHostTest", "不支持的设备未启动监控，也未受理堆转储")
        } finally {
            MonitorManager.initCommonConfig(hostConfig)
        }
    }
}
