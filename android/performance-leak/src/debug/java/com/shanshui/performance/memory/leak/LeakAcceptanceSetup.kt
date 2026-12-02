package com.shanshui.performance.memory.leak

import android.app.Application
import android.util.Log
import com.kwai.koom.base.MonitorManager
import com.kwai.koom.javaoom.monitor.ActivityLeakConfig
import com.kwai.koom.javaoom.monitor.OOMHprofUploader
import com.kwai.koom.javaoom.monitor.OOMMonitor
import com.kwai.koom.javaoom.monitor.OOMMonitorConfig
import com.shanshui.performance.memory.oom.OOMMonitorInitTask
import java.io.File

/** 仅供显式 Debug 验收构建使用的 KOOM 短间隔接线。 */
object LeakAcceptanceSetup {
    /** 日志标签。 */
    private const val TAG = "LeakAcceptanceSetup"

    /** 仅供 Debug 验收读取本进程是否已经受理堆转储。 */
    @JvmStatic
    fun hasAcceptedDump(): Boolean {
        /** 仅在 Debug 探针中读取 KOOM 的内部协调器。 */
        val field = OOMMonitor::class.java.getDeclaredField("mDumpCoordinator")
        field.isAccessible = true
        /** 原协调器提供进程级转储额度状态。 */
        val coordinator = field.get(OOMMonitor)
        return coordinator.javaClass.getDeclaredMethod("hasDumped").invoke(coordinator) as Boolean
    }

    /** 主进程预置短间隔配置，分析进程仍由 APM 常规入口准备。 */
    @JvmStatic
    fun prepare(application: Application) {
        if (!OOMMonitorInitTask.isMainProcess(application)) {
            Log.i(TAG, "分析或其他子进程跳过测试配置")
            return
        }
        OOMMonitorInitTask.ensureCommonConfig(application)
        val config = OOMMonitorConfig.Builder()
            .setLoopInterval(60_000L)
            .setActivityLeakConfig(
                ActivityLeakConfig(
                    enabled = true,
                    foregroundScanIntervalMillis = 1_000L,
                    backgroundScanIntervalMillis = 1_000L,
                    maxRecheckCount = 1,
                    gcDelayMillis = 1_000L,
                    skipWhenDebuggerConnected = false,
                ),
            )
            .setHprofUploader(object : OOMHprofUploader {
                /** 沿用正式接入只保留报告、不上传 HPROF 的清理约定。 */
                override fun upload(file: File, type: OOMHprofUploader.HprofType) {
                    val size = file.length()
                    // 仅在隔离测试应用中记录尺寸，供设备断言真实 HPROF 非空。
                    File(application.cacheDir, "leak-acceptance-hprof-size").writeText(size.toString())
                    if (file.exists() && !file.delete()) {
                        Log.w(TAG, "测试 HPROF 清理失败")
                    } else {
                        Log.i(TAG, "测试 HPROF 已清理，字节数=$size")
                    }
                }
            })
            .build()
        MonitorManager.addMonitorConfig(config)
        Log.i(TAG, "主进程短间隔 KOOM 测试配置已准备")
    }
}
