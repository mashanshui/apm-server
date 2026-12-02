package com.shanshui.performance.memory.leak

/** 控制 KOOM Activity 泄漏检测及报告上传。 */
data class MemoryLeakConfig(
    /** 是否启用 Activity 检测；Leak 注册时分析进程准备仍会执行。 */
    val enabled: Boolean = true,
)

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
