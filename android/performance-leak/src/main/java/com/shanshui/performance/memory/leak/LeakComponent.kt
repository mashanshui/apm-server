package com.shanshui.performance.memory.leak

import android.app.Application
import android.util.Log
import com.shanshui.performance.core.PerformanceEventContext
import com.shanshui.performance.memory.oom.OOMMonitorInitTask
import com.shanshui.performance.network.LeakNetworkClientFactory
import com.shanshui.performance.network.TransportSession
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** 当前 Leak 会话拥有的报告接收和上传资源。 */
internal interface LeakReportSink : Closeable {
    /** 将 KOOM 成功报告原样持久化；失败时保留原始报告。 */
    fun enqueueReport(file: File, content: String): Boolean
}

/** KOOM 生命周期的可替换边界，便于验证分析进程和会话所有权。 */
internal interface LeakKoomBoundary {
    /** 判断当前进程是否为 KOOM 分析子进程。 */
    fun isHeapAnalysisProcess(application: Application): Boolean

    /** 判断当前进程是否为应用主进程。 */
    fun isMainProcess(application: Application): Boolean

    /** 准备 KOOM 公共配置，但不启动监控循环。 */
    fun ensureCommonConfig(application: Application)

    /** 判断当前设备是否满足 KOOM 的 API 支持范围。 */
    fun isSupported(): Boolean

    /** 注册本次报告回调并按配置启动本组件拥有的 KOOM 监控。 */
    fun init(application: Application, config: MemoryLeakConfig, reporter: LeakReportSink): Closeable =
        init(application, reporter)

    /** 兼容既有测试桩的简化初始化回调。 */
    fun init(application: Application, reporter: LeakReportSink): Closeable =
        error("init must be implemented")
}

/** 生产环境使用 OOMMonitorInitTask 的真实 KOOM 边界。 */
private object DefaultLeakKoomBoundary : LeakKoomBoundary {
    /** 判断当前进程是否为 KOOM 分析子进程。 */
    override fun isHeapAnalysisProcess(application: Application): Boolean =
        OOMMonitorInitTask.isHeapAnalysisProcess(application)

    /** 判断当前进程是否为应用主进程。 */
    override fun isMainProcess(application: Application): Boolean =
        OOMMonitorInitTask.isMainProcess(application)

    /** 准备 KOOM 公共配置。 */
    override fun ensureCommonConfig(application: Application) {
        OOMMonitorInitTask.ensureCommonConfig(application)
    }

    /** 判断当前设备是否满足 KOOM 的 API 支持范围。 */
    override fun isSupported(): Boolean = OOMMonitorInitTask.isSupported()

    /** 注册本次报告回调并按配置启动 KOOM 监控。 */
    override fun init(application: Application, config: MemoryLeakConfig, reporter: LeakReportSink): Closeable =
        OOMMonitorInitTask.init(application, config, reporter)
}

/** Leak 能力的公开装配入口；KOOM 类型只在本模块内部使用。 */
object LeakComponent {
    /** 启动 Leak；分析子进程只完成 KOOM 公共配置准备。 */
    fun start(
        application: Application,
        config: MemoryLeakConfig = MemoryLeakConfig(),
        context: PerformanceEventContext,
        session: TransportSession,
        /** 仅关闭采集时，是否继续补传已经持久化的报告。 */
        uploadPendingReportsWhenDisabled: Boolean = false,
    ): LeakHandle = startInternal(
        application, config, context, session, DefaultLeakKoomBoundary, uploadPendingReportsWhenDisabled,
    )

    /** 使用可替换边界验证进程准备、回滚及资源归属。 */
    internal fun startInternal(
        application: Application,
        config: MemoryLeakConfig,
        context: PerformanceEventContext,
        session: TransportSession,
        koomBoundary: LeakKoomBoundary,
        /** 采样未命中时保留独立的历史报告上传器。 */
        uploadPendingReportsWhenDisabled: Boolean = false,
        reporterFactory: () -> LeakReportSink = { createReporter(application, context, session) },
    ): LeakHandle {
        if (koomBoundary.isHeapAnalysisProcess(application)) {
            koomBoundary.ensureCommonConfig(application)
            return LeakHandle(isAvailable = false)
        }
        if (!config.enabled) {
            // 已注册 Leak 时仍准备公共配置，确保分析子进程可以恢复。
            koomBoundary.ensureCommonConfig(application)
            if (uploadPendingReportsWhenDisabled && koomBoundary.isMainProcess(application)) {
                // 采样只禁止新采集；已有报告仍需要按原策略恢复和重试。
                /** 本次会话拥有的历史报告上传器。 */
                val reporter = reporterFactory()
                runCatching { Log.i("LeakComponent", "内存泄漏采集未命中采样，继续补传历史报告") }
                return LeakHandle(isAvailable = false, reporter = reporter)
            }
            return LeakHandle(isAvailable = false)
        }
        if (!koomBoundary.isSupported() || !koomBoundary.isMainProcess(application)) {
            return LeakHandle(isAvailable = false)
        }
        val reporter = reporterFactory()
        return try {
            val monitor = koomBoundary.init(application, config, reporter)
            LeakHandle(isAvailable = true, monitor = monitor, reporter = reporter)
        } catch (throwable: Throwable) {
            // 未取得 KOOM 所有权时只释放当前创建的 reporter。
            runCatching { reporter.close() }
            throw throwable
        }
    }

    /** 使用共享身份和网络会话创建独立持久报告上传器。 */
    private fun createReporter(
        application: Application,
        context: PerformanceEventContext,
        session: TransportSession,
    ): LeakReportSink {
        val serviceConfig = LeakServiceConfig(
            environment = context.environment,
            channel = context.channel,
            baseUrl = session.config.baseUrl,
            appKey = session.config.appKey,
            connectTimeoutMillis = session.config.connectTimeoutMillis,
            readTimeoutMillis = session.config.readTimeoutMillis,
            writeTimeoutMillis = session.config.writeTimeoutMillis,
            enableNetworkLogging = session.config.enableLogging,
        )
        return MemoryLeakReportReporter.create(
            application = application,
            serviceConfig = serviceConfig,
            metadata = context.applicationMetadata,
            buildId = context.buildId,
            runtimeIdentity = context.runtimeIdentity,
            anonymousDeviceId = context.anonymousDeviceId,
            networkFactory = LeakNetworkClientFactory.create(session),
        )
    }
}

/** Leak 句柄只释放本次拥有的 KOOM 会话和报告上传器。 */
class LeakHandle internal constructor(
    /** 当前进程是否具备 Leak 检测能力。 */
    val isAvailable: Boolean,
    /** 本次启动的 KOOM 会话。 */
    private val monitor: Closeable? = null,
    /** 本次创建的报告上传器。 */
    private val reporter: LeakReportSink? = null,
) : Closeable {
    /** 避免重复关闭本次资源。 */
    private val closed = AtomicBoolean(false)

    /** 先解除 KOOM 回调并停止监控，再关闭本次报告上传器。 */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            monitor?.close()
        } finally {
            reporter?.close()
        }
    }
}
