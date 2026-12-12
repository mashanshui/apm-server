package com.shanshui.performance.memory.oom

import android.app.ActivityManager
import android.app.Application
import android.os.Build
import com.kwai.koom.base.DefaultInitTask
import com.kwai.koom.base.MonitorLog
import com.kwai.koom.base.MonitorManager
import com.kwai.koom.base.sdkVersionMatch
import com.kwai.koom.javaoom.monitor.ActivityLeakConfig
import com.kwai.koom.javaoom.monitor.OOMHprofUploader
import com.kwai.koom.javaoom.monitor.OOMMonitor
import com.kwai.koom.javaoom.monitor.OOMMonitorConfig
import com.kwai.koom.javaoom.monitor.OOMReportUploader
import com.shanshui.performance.memory.leak.LeakReportSink
import com.shanshui.performance.memory.leak.MemoryLeakConfig
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** 初始化 KOOM 并为本次 Leak 组件取得独立的监控和报告绑定。 */
object OOMMonitorInitTask {
    /** 日志标签。 */
    private const val TAG = "OOMMonitorInitTask"
    /** KOOM 独立分析进程名称后缀。 */
    private const val KOOM_HEAP_ANALYSIS_PROCESS_SUFFIX = ":heap_analysis"
    /** 原有 OOM 采样循环的启动延迟。 */
    private const val LOOP_START_DELAY_MILLIS = 5_000L
    /** 串行化进程内的公共配置和监控配置注册。 */
    private val stateLock = Any()
    /** 当前进程是否已完成 KOOM 公共配置。 */
    private val baseInitialized = AtomicBoolean(false)
    /** 是否已经向 KOOM 注册本模块的监控配置。 */
    private val configRegistered = AtomicBoolean(false)

    /** 根据 MemoryLeakConfig 动态构造 KOOM 监控配置。 */
    internal fun buildMonitorConfig(config: MemoryLeakConfig): OOMMonitorConfig {
        /** 未指定堆或线程阈值时保留 KOOM 根据设备计算的默认值。 */
        val builder = OOMMonitorConfig.Builder()
            .setFdThreshold(config.fdThreshold)
            .setMaxOverThresholdCount(config.maxOverThresholdCount)
            .setAnalysisMaxTimesPerVersion(config.analysisMaxTimesPerVersion)
            // MemoryLeakConfig 已校验 KOOM Int 毫秒参数的范围。
            .setAnalysisPeriodPerVersion(config.analysisPeriodPerVersionMillis.toInt())
            .setLoopInterval(config.loopIntervalMillis)
            .setEnableHprofDumpAnalysis(config.enableHprofDumpAnalysis)
            .setActivityLeakConfig(ActivityLeakConfig(enabled = config.enabled))
        config.heapThreshold?.let(builder::setHeapThreshold)
        config.threadThreshold?.let(builder::setThreadThreshold)
        return builder
            .setHprofUploader(object : OOMHprofUploader {
                /** HPROF 仅用于本地分析，完成后按既有约定清理。 */
                override fun upload(file: File, type: OOMHprofUploader.HprofType) {
                    if (file.exists() && !file.delete()) {
                        MonitorLog.e(TAG, "unable to delete local hprof ${file.name}")
                    } else {
                        MonitorLog.i(TAG, "local hprof cleanup completed")
                    }
                }
            })
            .build()
    }

    /** 与 KOOM 的系统版本及已有宿主配置检查保持一致。 */
    internal fun isSupported(): Boolean =
        Build.VERSION.SDK_INT in Build.VERSION_CODES.LOLLIPOP..36 &&
            (!MonitorManager.isCommonConfigInitialized() || sdkVersionMatch())

    /** 判断当前进程是否为 KOOM 独立分析进程。 */
    internal fun isHeapAnalysisProcess(application: Application): Boolean =
        currentProcessName() == application.packageName + KOOM_HEAP_ANALYSIS_PROCESS_SUFFIX

    /** 仅允许主进程创建上传队列和监控会话。 */
    internal fun isMainProcess(application: Application): Boolean =
        currentProcessName() == application.packageName

    /** 获取兼容 API 21 的进程名称。 */
    private fun currentProcessName(): String? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Application.getProcessName()
    } else {
        val processInfo = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(processInfo)
        processInfo.processName
    }

    /** 分析进程只准备 CommonConfig，不注册监控、回调或上传队列。 */
    internal fun ensureCommonConfig(application: Application) {
        synchronized(stateLock) { ensureCommonConfigLocked(application) }
    }

    /** 绑定本次报告接收方并按配置启动本组件拥有的 KOOM 监控。 */
    internal fun init(
        application: Application,
        config: MemoryLeakConfig,
        reporter: LeakReportSink,
    ): Closeable {
        synchronized(stateLock) {
            ensureCommonConfigLocked(application)
            if (configRegistered.compareAndSet(false, true)) {
                try {
                    val monitorConfig = buildMonitorConfig(config)
                    MonitorManager.addMonitorConfig(monitorConfig)
                    MonitorLog.i(
                        TAG,
                        "KOOM monitor config registered heap=${monitorConfig.heapThreshold} thread=${monitorConfig.threadThreshold} fd=${monitorConfig.fdThreshold}",
                    )
                } catch (throwable: Throwable) {
                    configRegistered.set(false)
                    throw throwable
                }
            }
            val receiver = KoomReportReceiver(reporter)
            return try {
                OOMMonitor.startOwnedLoop(receiver, LOOP_START_DELAY_MILLIS).also {
                    MonitorLog.i(TAG, "KOOM monitoring session started")
                }
            } catch (throwable: Throwable) {
                MonitorLog.e(TAG, "unable to start KOOM session type=${throwable.javaClass.simpleName}")
                throw throwable
            }
        }
    }

    /** 调用方持有状态锁时初始化 KOOM 的公共配置。 */
    private fun ensureCommonConfigLocked(application: Application) {
        if (!baseInitialized.compareAndSet(false, true)) return
        try {
            DefaultInitTask.ensureInitialized(application)
            MonitorLog.i(TAG, "KOOM common configuration ready")
        } catch (throwable: Throwable) {
            baseInitialized.set(false)
            throw throwable
        }
    }
}

/** 与单次 KOOM 监控会话绑定的报告回调。 */
internal class KoomReportReceiver(
    /** 只引用创建本回调时的 reporter。 */
    private val reporter: LeakReportSink,
    /** 记录入队结果，不输出报告正文。 */
    private val logOutcome: (Boolean) -> Unit = { accepted ->
        if (accepted) {
            MonitorLog.i("OOMMonitorInitTask", "KOOM report accepted by the local queue")
        } else {
            MonitorLog.e("OOMMonitorInitTask", "unable to enqueue KOOM report")
        }
    },
) : OOMReportUploader {
    /** 将完整报告交给本次 reporter；入队失败时不自行删除原文件。 */
    override fun upload(file: File, content: String) {
        val accepted = runCatching { reporter.enqueueReport(file, content) }.getOrDefault(false)
        logOutcome(accepted)
    }
}
