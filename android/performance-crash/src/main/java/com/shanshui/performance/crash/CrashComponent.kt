package com.shanshui.performance.crash

import android.app.Application
import android.util.Log
import com.shanshui.performance.core.PerformanceEventContext
import com.shanshui.performance.network.CrashNetworkClientFactory
import com.shanshui.performance.network.TransportSession
import java.io.Closeable

/** Crash 能力的公开装配入口，不向消费者暴露队列、DTO 或线程实现。 */
object CrashComponent {
    /** 日志标签。 */
    private const val TAG = "CrashComponent"

    /** 按共享上下文和传输会话创建 Crash 句柄；禁用时返回 null。 */
    fun start(
        application: Application,
        config: CrashConfig,
        context: PerformanceEventContext,
        session: TransportSession,
        schemaVersion: Int = DEFAULT_SCHEMA_VERSION,
    ): CrashHandle? {
        if (!config.enabled) {
            // 显式关闭 Crash 采集时跳过监听安装并记录状态。
            logInfo("Crash 采集已关闭，跳过装配")
            return null
        }
        val reporterConfig = buildReporterConfig(config, context)
        val serviceConfig = CrashServiceConfig(
            schemaVersion = schemaVersion,
            environment = context.environment,
            channel = context.channel,
            crashUploadIntervalMillis = config.uploadIntervalMillis,
            crashBatchSize = config.batchSize,
            crashMaxBatchBytes = config.maxBatchBytes,
            baseUrl = session.config.baseUrl,
            appKey = session.config.appKey,
            connectTimeoutMillis = session.config.connectTimeoutMillis,
            readTimeoutMillis = session.config.readTimeoutMillis,
            writeTimeoutMillis = session.config.writeTimeoutMillis,
            enableNetworkLogging = session.config.enableLogging,
        )
        val networkFactory = CrashNetworkClientFactory.create(session, schemaVersion)
        val reporter = CrashReporter.start(
            context = application,
            config = reporterConfig,
            serviceConfig = serviceConfig,
            networkFactory = networkFactory,
            runtimeIdentity = context.runtimeIdentity,
            anonymousDeviceId = context.anonymousDeviceId,
        )
        logInfo(
            "Crash 组件装配完成: packageName=${reporterConfig.packageName}, " +
                "applicationPackage=${reporterConfig.applicationPackage}, " +
                "jvmInstalled=${reporter.jvmInstalled}, nativeInstalled=${reporter.nativeInstalled}",
        )
        return CrashHandle(reporter)
    }

    /**
     * 将公开配置与共享事件上下文组装为内部 Crash 运行配置。
     * 上报 packageName 始终取自 Application 元数据，避免 applicationPackage 覆盖导致服务端包名校验失败。
     */
    internal fun buildReporterConfig(
        config: CrashConfig,
        context: PerformanceEventContext,
    ): CrashReporterConfig {
        val metadata = context.applicationMetadata
        // applicationPackage 仅用于异常堆栈与线程诊断的应用帧识别，不覆盖上报包名。
        val resolvedApplicationPackage = config.applicationPackage ?: metadata.packageName
        return CrashReporterConfig(
            packageName = metadata.packageName,
            appVersion = config.appVersion ?: metadata.versionName,
            versionCode = config.versionCode ?: metadata.versionCode,
            buildId = config.buildId ?: context.buildId,
            applicationPackage = resolvedApplicationPackage,
            nativeEnabled = config.nativeEnabled,
        )
    }

    /** 安全输出运行日志，避免纯 JVM 单元测试因 android.util.Log 未模拟而抛错。 */
    private fun logInfo(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    /** Crash 默认协议版本。 */
    private const val DEFAULT_SCHEMA_VERSION = 2
}

/** Crash 运行句柄；只管理 Crash 自身监听和队列，不关闭宿主传输会话。 */
class CrashHandle internal constructor(
    /** 实际 Crash reporter。 */
    private val reporter: CrashReporter,
) : Closeable {
    /** JVM 实际安装结果。 */
    val jvmInstalled get() = reporter.jvmInstalled
    /** Native 实际安装结果。 */
    val nativeInstalled get() = reporter.nativeInstalled

    /** 返回当前待上传事件数量。 */
    fun pendingEventCount(): Int = reporter.pendingEventCount()

    /** 异步触发一次队列刷新。 */
    fun flushAsync() {
        reporter.flushAsync()
    }

    /** 关闭 Crash 监听和调度器；重复调用安全。 */
    override fun close() {
        reporter.close()
    }
}
