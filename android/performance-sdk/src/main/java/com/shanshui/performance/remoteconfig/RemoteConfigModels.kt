package com.shanshui.performance.remoteconfig

/** 服务端返回的 SDK 远程配置响应载荷。 */
internal data class ClientRemoteConfigDto(
    /** 单调递增的配置版本号。 */
    val version: Long = 0L,
    /** 是否为已自定义配置；false 时客户端回落本地配置。 */
    val customized: Boolean = false,
    /** 自定义模块配置；默认态时为 null。 */
    val config: RemoteConfigSectionsDto? = null,
)

/** 远程配置六大模块载荷，字段均可空以支持安全合并与向后演进。 */
internal data class RemoteConfigSectionsDto(
    /** Crash 模块远程配置。 */
    val crash: CrashRemoteDto? = null,
    /** ANR 模块远程配置。 */
    val anr: AnrRemoteDto? = null,
    /** Jank 卡顿模块远程配置。 */
    val jank: JankRemoteDto? = null,
    /** FPS 模块远程配置。 */
    val fps: FpsRemoteDto? = null,
    /** 内存峰值模块远程配置。 */
    val memory: MemoryRemoteDto? = null,
    /** 内存泄漏（KOOM）模块远程配置。 */
    val memoryLeak: MemoryLeakRemoteDto? = null,
)

/** Crash 模块远程配置字段（不含 sampleRate）。 */
internal data class CrashRemoteDto(
    /** 是否启用 Crash 捕获。 */
    val enabled: Boolean? = null,
    /** 是否启用 Native 信号捕获。 */
    val nativeEnabled: Boolean? = null,
    /** 上传检查间隔（毫秒）。 */
    val uploadIntervalMillis: Long? = null,
    /** 单批事件数量上限。 */
    val batchSize: Int? = null,
)

/** ANR 模块远程配置字段。 */
internal data class AnrRemoteDto(
    /** 是否启用 ANR 采集。 */
    val enabled: Boolean? = null,
    /** 是否启用 ANR 上传。 */
    val uploadEnabled: Boolean? = null,
    /** 设备采样率。 */
    val sampleRate: Double? = null,
    /** 上传检查间隔（毫秒）。 */
    val uploadIntervalMillis: Long? = null,
)

/** Jank 模块远程配置字段。 */
internal data class JankRemoteDto(
    /** 是否启用卡顿采集。 */
    val enabled: Boolean? = null,
    /** 设备采样率。 */
    val sampleRate: Double? = null,
    /** 是否仅前台采集。 */
    val foregroundOnly: Boolean? = null,
    /** 是否启用同步抓栈。 */
    val enableSyncSampling: Boolean? = null,
    /** 是否启用后台异步主线程采样。 */
    val enableAsyncSampling: Boolean? = null,
    /** 最小采样间隔（毫秒）。 */
    val minSampleIntervalMillis: Long? = null,
    /** 异步主线程采样间隔（毫秒）。 */
    val asyncSampleIntervalMillis: Long? = null,
    /** 是否启用 JNI hook。 */
    val enableJniHook: Boolean? = null,
    /** 是否启用对象分配采集。 */
    val enableObjectAllocation: Boolean? = null,
    /** 是否启用线程唤醒采集。 */
    val enableWakeup: Boolean? = null,
    /** 是否启用 rusage 统计。 */
    val enableRusage: Boolean? = null,
    /** 是否启用堆栈采集统计。 */
    val enableStackCaptureStats: Boolean? = null,
    /** ZIP 上传间隔（毫秒）。 */
    val uploadIntervalMillis: Long? = null,
)

/** FPS 模块远程配置字段。 */
internal data class FpsRemoteDto(
    /** 是否启用 FPS 采集。 */
    val enabled: Boolean? = null,
    /** 设备采样率。 */
    val sampleRate: Double? = null,
    /** 快照采样间隔（毫秒）。 */
    val snapshotIntervalMillis: Long? = null,
    /** 上传间隔（毫秒）。 */
    val uploadIntervalMillis: Long? = null,
    /** 单批事件数量上限。 */
    val batchSize: Int? = null,
)

/** 内存运行峰值模块远程配置字段。 */
internal data class MemoryRemoteDto(
    /** 是否启用内存运行峰值采集。 */
    val enabled: Boolean? = null,
    /** 设备采样率。 */
    val sampleRate: Double? = null,
    /** 前台采样间隔（毫秒）。 */
    val foregroundSamplingIntervalMillis: Long? = null,
    /** 后台采样间隔（毫秒）。 */
    val backgroundSamplingIntervalMillis: Long? = null,
    /** 上传间隔（毫秒）。 */
    val uploadIntervalMillis: Long? = null,
    /** 单批事件数量上限。 */
    val batchSize: Int? = null,
)

/** 内存泄漏（KOOM）模块远程配置字段。 */
internal data class MemoryLeakRemoteDto(
    /** 是否启用泄漏检测。 */
    val enabled: Boolean? = null,
    /** 设备采样率。 */
    val sampleRate: Double? = null,
    /** 是否启用 HPROF dump 分析。 */
    val enableHprofDumpAnalysis: Boolean? = null,
    /** Java 堆占比阈值。 */
    val heapThreshold: Float? = null,
    /** 线程数阈值。 */
    val threadThreshold: Int? = null,
    /** FD 句柄数阈值。 */
    val fdThreshold: Int? = null,
    /** 连续超过阈值触发次数。 */
    val maxOverThresholdCount: Int? = null,
    /** 单版本最大分析次数。 */
    val analysisMaxTimesPerVersion: Int? = null,
    /** 单版本分析周期（毫秒）。 */
    val analysisPeriodPerVersionMillis: Long? = null,
    /** 监控轮询间隔（毫秒）。 */
    val loopIntervalMillis: Long? = null,
)

/** 本地磁盘缓存的远程配置包装结构。 */
internal data class CachedRemoteConfig(
    /** 缓存文件格式版本。 */
    val schemaFormat: Int = CURRENT_SCHEMA_FORMAT,
    /** 服务端配置版本号。 */
    val version: Long = 0L,
    /** 是否为自定义配置。 */
    val customized: Boolean = false,
    /** 模块配置内容。 */
    val config: RemoteConfigSectionsDto? = null,
) {
    /** 缓存格式常量。 */
    companion object {
        /** 当前支持的本地缓存格式版本。 */
        const val CURRENT_SCHEMA_FORMAT = 1
    }
}
