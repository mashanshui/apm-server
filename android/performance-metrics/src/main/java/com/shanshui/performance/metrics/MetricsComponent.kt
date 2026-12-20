package com.shanshui.performance.metrics

import android.app.Activity
import android.app.Application
import com.shanshui.performance.core.PerformanceEventContext
import com.shanshui.performance.fps.FpsReporter
import com.shanshui.performance.core.DeterministicSampler
import com.shanshui.performance.memory.MemoryReporter
import com.shanshui.performance.network.MetricsNetworkClientFactory
import com.shanshui.performance.network.TransportSession
import java.io.Closeable

/** FPS 和内存指标的公开装配入口；两项能力可以分别启用。 */
object MetricsComponent {
    /** 同时覆盖聚合和按需入口，Application、TransportSession 使用实例身份。 */
    private val ownership = MetricsOwnership<Key, Reporters>()

    /** 仅在内存中比较，禁止写入日志。 */
    private data class Key(
        /** 宿主实例。 */ val app: Application,
        /** 借入的传输实例。 */ val transport: TransportSession,
        /** 事件与构建身份。 */ val context: PerformanceEventContext,
        /** 采样后配置。 */ val fps: FpsConfig,
        /** 内存配置。 */ val memory: MemoryConfig,
        /** 帧补传。 */ val pendingFps: Boolean,
        /** 内存补传。 */ val pendingMemory: Boolean,
    )

    /** 创建采集或仅补传历史队列的 Metrics 句柄，进程不支持时返回 null。 */
    fun start(
        application: Application,
        fpsConfig: FpsConfig = FpsConfig(),
        memoryConfig: MemoryConfig = MemoryConfig(),
        context: PerformanceEventContext,
        session: TransportSession,
        /** FPS 未命中采样时，继续补传历史帧率数据。 */
        uploadPendingFpsWhenDisabled: Boolean = false,
        /** 内存峰值未命中采样时，继续补传历史数据。 */
        uploadPendingMemoryWhenDisabled: Boolean = false,
    ): MetricsHandle? {
        // 按需入口和全量入口使用一致的确定性设备采样。
        val effective = fpsConfig.copy(enabled = fpsConfig.enabled &&
            DeterministicSampler.shouldSample(context.anonymousDeviceId, "fps", fpsConfig.sampleRate))
        val pendingFps = uploadPendingFpsWhenDisabled || fpsConfig.enabled && !effective.enabled
        val serviceConfig = MetricsServiceConfig(
            environment = context.environment,
            channel = context.channel,
            fpsEnabled = effective.enabled,
            fpsEventTtlMillis = fpsConfig.eventTtlMillis,
            fpsQueueDiskQuotaBytes = fpsConfig.queueDiskQuotaBytes,
            memoryEnabled = memoryConfig.enabled,
            memoryEventTtlMillis = memoryConfig.eventTtlMillis,
            memoryQueueDiskQuotaBytes = memoryConfig.queueDiskQuotaBytes,
            memoryMaxAttempts = memoryConfig.maxAttempts,
        )
        /** FPS 功能已开启或仅需补传，且当前进程支持 FPS。 */
        val startFps = (effective.enabled || pendingFps) &&
            FpsReporter.isProcessAvailable(application)
        /** 内存功能已开启或仅需补传，且当前进程拥有内存指标目录。 */
        val startMemory = (memoryConfig.enabled || uploadPendingMemoryWhenDisabled) &&
            MemoryReporter.isProcessAvailable(application)
        if (!startFps && !startMemory) {
            return null
        }
        // 仅内存接入不占用帧队列。
        fun create(): Reporters = createReporters(application, effective, memoryConfig, context, session,
            serviceConfig, startFps, startMemory)
        if (!startFps) {
            val reporters = create()
            return MetricsHandle(MetricsOwnership.Lease({ reporters }, reporters::close))
        }
        val key = Key(application, session, context, effective, memoryConfig, pendingFps, uploadPendingMemoryWhenDisabled)
        return MetricsHandle(ownership.acquire(key, ::create))
    }

    /** 取得占用后才允许创建工厂、打开目录和注册监听。 */
    private fun createReporters(
        application: Application, fpsConfig: FpsConfig, memoryConfig: MemoryConfig,
        context: PerformanceEventContext, session: TransportSession, serviceConfig: MetricsServiceConfig,
        startFps: Boolean, startMemory: Boolean,
    ): Reporters {
        val networkFactory = MetricsNetworkClientFactory.create(session)
        val metadata = context.applicationMetadata
        var fpsReporter: FpsReporter? = null
        var memoryReporter: MemoryReporter? = null
        try {
            if (startFps) {
                fpsReporter = FpsReporter.create(
                    application = application,
                    serviceConfig = serviceConfig,
                    fpsConfig = fpsConfig,
                    metadata = metadata,
                    buildId = context.buildId,
                    runtimeIdentity = context.runtimeIdentity,
                    anonymousDeviceId = context.anonymousDeviceId,
                    networkFactory = networkFactory,
                )
            }
            if (startMemory) {
                memoryReporter = MemoryReporter.create(
                    application = application,
                    config = serviceConfig,
                    memoryConfig = memoryConfig,
                    metadata = metadata,
                    buildId = context.buildId,
                    runtimeIdentity = context.runtimeIdentity,
                    anonymousDeviceId = context.anonymousDeviceId,
                    networkFactory = networkFactory,
                )
            }
            return Reporters(fpsReporter, memoryReporter)
        } catch (throwable: Throwable) {
            runCatching { memoryReporter?.close() }
            runCatching { fpsReporter?.close() }
            throw throwable
        }
    }
}

/** 仅持有本次创建的 Reporter，不释放借入的 TransportSession。 */
internal class Reporters(
    /** FPS 与挂起共用。 */ val fps: FpsReporter?,
    /** 同次启动的内存采集。 */ val memory: MemoryReporter?,
) : Closeable {
    /** 一方关闭失败也必须释放另一方。 */
    override fun close() {
        try { memory?.close() } finally { fps?.close() }
    }
}

/** 所有者与借用方都只操作尚未关闭的当前代。 */
class MetricsHandle internal constructor(
    /** 当前句柄的使用权。 */
    private val lease: MetricsOwnership.Lease<Reporters>,
) : Closeable {
    /** 可用的帧采集器。 */
    private val fpsReporter get() = lease.value?.fps
    /** 可用的内存采集器。 */
    private val memoryReporter get() = lease.value?.memory
    /** FPS 是否已启动并可采集。 */
    val isFpsAvailable: Boolean
        get() = fpsReporter?.isAvailable == true

    /** 内存指标是否已启动。 */
    val isMemoryAvailable: Boolean
        get() = memoryReporter?.isAvailable == true

    /** 当前待上传 FPS 事件数。 */
    fun pendingFpsEventCount(): Int = fpsReporter?.pendingEventCount() ?: 0

    /** 当前待上传内存事件数。 */
    fun pendingMemoryEventCount(): Int = memoryReporter?.pendingEventCount() ?: 0

    /** 设置 Activity 的 FPS 业务场景。 */
    fun setFpsScene(activity: Activity, scene: String?) {
        fpsReporter?.takeIf { it.isAvailable }?.setFpsScene(activity, scene)
    }

    /** 异步刷新 FPS 和内存队列。 */
    fun flushAsync() {
        fpsReporter?.flushAsync()
        memoryReporter?.flushAsync()
    }

    /** 关闭所有指标监听和调度器；重复调用安全。 */
    override fun close() {
        lease.close()
    }
}
