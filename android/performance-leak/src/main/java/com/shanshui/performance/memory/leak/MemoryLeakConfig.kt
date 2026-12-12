package com.shanshui.performance.memory.leak

/** 控制 KOOM Activity 泄漏检测、监控阈值及报告上传。 */
data class MemoryLeakConfig(
    /** 是否启用 Activity 检测；Leak 注册时分析进程准备仍会执行。 */
    val enabled: Boolean = true,
    /** 设备采样率，范围 [0.0, 1.0]。 */
    val sampleRate: Double = 1.0,
    /** 是否启用 HPROF dump 分析。 */
    val enableHprofDumpAnalysis: Boolean = true,
    /** Java 堆占比阈值，默认沿用 APM 原值；显式传空时由 KOOM 按设备选择。 */
    val heapThreshold: Float? = 0.9f,
    /** 线程数阈值，默认沿用 APM 原值；显式传空时由 KOOM 按设备选择。 */
    val threadThreshold: Int? = 50,
    /** FD 文件句柄数阈值。 */
    val fdThreshold: Int = DEFAULT_FD_THRESHOLD,
    /** 连续超过阈值触发次数。 */
    val maxOverThresholdCount: Int = DEFAULT_MAX_OVER_THRESHOLD_COUNT,
    /** 单版本最大分析次数。 */
    val analysisMaxTimesPerVersion: Int = DEFAULT_ANALYSIS_MAX_TIMES_PER_VERSION,
    /** 单版本分析周期（毫秒）。 */
    val analysisPeriodPerVersionMillis: Long = DEFAULT_ANALYSIS_PERIOD_PER_VERSION_MILLIS,
    /** KOOM 监控轮询间隔（毫秒）。 */
    val loopIntervalMillis: Long = DEFAULT_LOOP_INTERVAL_MILLIS,
) {
    /** 校验采样率与 KOOM 各项监控阈值，避免非法配置导致频繁 dump 或监控失效。 */
    init {
        require(!sampleRate.isNaN() && sampleRate in 0.0..1.0) {
            "memoryLeak sampleRate must be between 0.0 and 1.0"
        }
        require(heapThreshold == null || (!heapThreshold.isNaN() && heapThreshold in MIN_HEAP_THRESHOLD..MAX_HEAP_THRESHOLD)) {
            "memoryLeak heapThreshold must be between $MIN_HEAP_THRESHOLD and $MAX_HEAP_THRESHOLD"
        }
        require(threadThreshold == null || threadThreshold in MIN_THREAD_THRESHOLD..MAX_THREAD_THRESHOLD) {
            "memoryLeak threadThreshold must be between $MIN_THREAD_THRESHOLD and $MAX_THREAD_THRESHOLD"
        }
        require(fdThreshold in MIN_FD_THRESHOLD..MAX_FD_THRESHOLD) {
            "memoryLeak fdThreshold must be between $MIN_FD_THRESHOLD and $MAX_FD_THRESHOLD"
        }
        require(maxOverThresholdCount in MIN_OVER_THRESHOLD_COUNT..MAX_OVER_THRESHOLD_COUNT) {
            "memoryLeak maxOverThresholdCount must be between $MIN_OVER_THRESHOLD_COUNT and $MAX_OVER_THRESHOLD_COUNT"
        }
        require(analysisMaxTimesPerVersion in MIN_ANALYSIS_MAX_TIMES..MAX_ANALYSIS_MAX_TIMES) {
            "memoryLeak analysisMaxTimesPerVersion must be between $MIN_ANALYSIS_MAX_TIMES and $MAX_ANALYSIS_MAX_TIMES"
        }
        require(analysisPeriodPerVersionMillis in MIN_ANALYSIS_PERIOD_MILLIS..MAX_ANALYSIS_PERIOD_MILLIS) {
            "memoryLeak analysisPeriodPerVersionMillis must be between $MIN_ANALYSIS_PERIOD_MILLIS and $MAX_ANALYSIS_PERIOD_MILLIS"
        }
        require(loopIntervalMillis in MIN_LOOP_INTERVAL_MILLIS..MAX_LOOP_INTERVAL_MILLIS) {
            "memoryLeak loopIntervalMillis must be between $MIN_LOOP_INTERVAL_MILLIS and $MAX_LOOP_INTERVAL_MILLIS"
        }
    }

    /** KOOM 默认阈值与校验边界常量。 */
    companion object {
        /** 最小 Java 堆占比阈值。 */
        const val MIN_HEAP_THRESHOLD = 0.5f
        /** 最大 Java 堆占比阈值。 */
        const val MAX_HEAP_THRESHOLD = 0.98f
        /** 最小线程数阈值。 */
        const val MIN_THREAD_THRESHOLD = 10
        /** 最大线程数阈值。 */
        const val MAX_THREAD_THRESHOLD = 2_000
        /** 默认 FD 句柄数阈值。 */
        const val DEFAULT_FD_THRESHOLD = 300
        /** 最小 FD 句柄数阈值。 */
        const val MIN_FD_THRESHOLD = 50
        /** 最大 FD 句柄数阈值。 */
        const val MAX_FD_THRESHOLD = 4_096
        /** 默认连续超阈次数。 */
        const val DEFAULT_MAX_OVER_THRESHOLD_COUNT = 1
        /** 最小连续超阈次数。 */
        const val MIN_OVER_THRESHOLD_COUNT = 1
        /** 最大连续超阈次数。 */
        const val MAX_OVER_THRESHOLD_COUNT = 20
        /** 默认每版本最大分析次数。 */
        const val DEFAULT_ANALYSIS_MAX_TIMES_PER_VERSION = 3
        /** 最小每版本分析次数。 */
        const val MIN_ANALYSIS_MAX_TIMES = 1
        /** 最大每版本分析次数。 */
        const val MAX_ANALYSIS_MAX_TIMES = 100
        /** 默认每版本分析周期（15 天）。 */
        const val DEFAULT_ANALYSIS_PERIOD_PER_VERSION_MILLIS = 15L * 24L * 60L * 60L * 1_000L
        /** 最小分析周期（1 小时）。 */
        const val MIN_ANALYSIS_PERIOD_MILLIS = 3_600_000L
        /** KOOM 2.2.5 的毫秒参数类型为 Int。 */
        const val MAX_ANALYSIS_PERIOD_MILLIS = 2_147_483_647L
        /** 默认监控轮询间隔（5 秒）。 */
        const val DEFAULT_LOOP_INTERVAL_MILLIS = 5_000L
        /** 最小监控轮询间隔（1 秒）。 */
        const val MIN_LOOP_INTERVAL_MILLIS = 1_000L
        /** 最大监控轮询间隔（5 分钟）。 */
        const val MAX_LOOP_INTERVAL_MILLIS = 300_000L
    }
}

/** Leak report 上传所需的共享服务配置。 */
internal data class LeakServiceConfig(
    /** 服务端运行环境。 */
    val environment: String,
    /** 服务端渠道。 */
    val channel: String,
    /** Leak report 上传地址。 */
    val baseUrl: String,
    /** Leak report App Key。 */
    val appKey: String,
    /** 建连超时。 */
    val connectTimeoutMillis: Long = 3_000L,
    /** 读取超时。 */
    val readTimeoutMillis: Long = 3_000L,
    /** 写入超时。 */
    val writeTimeoutMillis: Long = 3_000L,
    /** 是否启用网络日志。 */
    val enableNetworkLogging: Boolean = false,
)
