package com.shanshui.performance.remoteconfig

import android.util.Log
import com.shanshui.performance.PerformanceConfig
import com.shanshui.performance.core.DeterministicSampler

/**
 * 远程配置合并与采样执行器。
 * 合并优先级：服务端远程配置 > 宿主传入本地配置 > SDK 默认值。
 */
internal object RemoteConfigMerger {

    /** 日志标签。 */
    private const val TAG = "RemoteConfigMerger"

    /**
     * 严格合并远程配置与本地配置；若远程字段越界或联动非法则抛出异常，供拉取阶段拦截脏配置。
     *
     * @param localConfig 宿主传入的本地配置
     * @param remoteSections 服务端下发的模块配置
     * @return 合并并校验通过的配置
     */
    fun mergeStrict(
        localConfig: PerformanceConfig,
        remoteSections: RemoteConfigSectionsDto,
    ): PerformanceConfig {
        val mergedCrash = remoteSections.crash?.let { r ->
            localConfig.crash.copy(
                enabled = r.enabled ?: localConfig.crash.enabled,
                nativeEnabled = r.nativeEnabled ?: localConfig.crash.nativeEnabled,
                uploadIntervalMillis = r.uploadIntervalMillis ?: localConfig.crash.uploadIntervalMillis,
                batchSize = r.batchSize ?: localConfig.crash.batchSize,
            )
        } ?: localConfig.crash

        val mergedAnr = remoteSections.anr?.let { r ->
            localConfig.anr.copy(
                enabled = r.enabled ?: localConfig.anr.enabled,
                uploadEnabled = r.uploadEnabled ?: localConfig.anr.uploadEnabled,
                sampleRate = r.sampleRate ?: localConfig.anr.sampleRate,
                uploadIntervalMillis = r.uploadIntervalMillis ?: localConfig.anr.uploadIntervalMillis,
            )
        } ?: localConfig.anr

        val mergedJank = remoteSections.jank?.let { r ->
            localConfig.jank.copy(
                enabled = r.enabled ?: localConfig.jank.enabled,
                sampleRate = r.sampleRate ?: localConfig.jank.sampleRate,
                foregroundOnly = r.foregroundOnly ?: localConfig.jank.foregroundOnly,
                enableSyncSampling = r.enableSyncSampling ?: localConfig.jank.enableSyncSampling,
                enableAsyncSampling = r.enableAsyncSampling ?: localConfig.jank.enableAsyncSampling,
                minSampleIntervalMillis = r.minSampleIntervalMillis ?: localConfig.jank.minSampleIntervalMillis,
                asyncSampleIntervalMillis = r.asyncSampleIntervalMillis ?: localConfig.jank.asyncSampleIntervalMillis,
                enableJniHook = r.enableJniHook ?: localConfig.jank.enableJniHook,
                enableObjectAllocation = r.enableObjectAllocation ?: localConfig.jank.enableObjectAllocation,
                enableWakeup = r.enableWakeup ?: localConfig.jank.enableWakeup,
                enableRusage = r.enableRusage ?: localConfig.jank.enableRusage,
                enableStackCaptureStats = r.enableStackCaptureStats ?: localConfig.jank.enableStackCaptureStats,
                uploadIntervalMillis = r.uploadIntervalMillis ?: localConfig.jank.uploadIntervalMillis,
            )
        } ?: localConfig.jank

        val mergedFps = remoteSections.fps?.let { r ->
            localConfig.fps.copy(
                enabled = r.enabled ?: localConfig.fps.enabled,
                sampleRate = r.sampleRate ?: localConfig.fps.sampleRate,
                snapshotIntervalMillis = r.snapshotIntervalMillis ?: localConfig.fps.snapshotIntervalMillis,
                uploadIntervalMillis = r.uploadIntervalMillis ?: localConfig.fps.uploadIntervalMillis,
                batchSize = r.batchSize ?: localConfig.fps.batchSize,
            )
        } ?: localConfig.fps

        val mergedMemory = remoteSections.memory?.let { r ->
            localConfig.memory.copy(
                enabled = r.enabled ?: localConfig.memory.enabled,
                sampleRate = r.sampleRate ?: localConfig.memory.sampleRate,
                foregroundSamplingIntervalMillis = r.foregroundSamplingIntervalMillis
                    ?: localConfig.memory.foregroundSamplingIntervalMillis,
                backgroundSamplingIntervalMillis = r.backgroundSamplingIntervalMillis
                    ?: localConfig.memory.backgroundSamplingIntervalMillis,
                uploadIntervalMillis = r.uploadIntervalMillis ?: localConfig.memory.uploadIntervalMillis,
                batchSize = r.batchSize ?: localConfig.memory.batchSize,
            )
        } ?: localConfig.memory

        val mergedLeak = remoteSections.memoryLeak?.let { r ->
            localConfig.memoryLeak.copy(
                enabled = r.enabled ?: localConfig.memoryLeak.enabled,
                sampleRate = r.sampleRate ?: localConfig.memoryLeak.sampleRate,
                enableHprofDumpAnalysis = r.enableHprofDumpAnalysis ?: localConfig.memoryLeak.enableHprofDumpAnalysis,
                heapThreshold = r.heapThreshold ?: localConfig.memoryLeak.heapThreshold,
                threadThreshold = r.threadThreshold ?: localConfig.memoryLeak.threadThreshold,
                fdThreshold = r.fdThreshold ?: localConfig.memoryLeak.fdThreshold,
                maxOverThresholdCount = r.maxOverThresholdCount ?: localConfig.memoryLeak.maxOverThresholdCount,
                analysisMaxTimesPerVersion = r.analysisMaxTimesPerVersion
                    ?: localConfig.memoryLeak.analysisMaxTimesPerVersion,
                analysisPeriodPerVersionMillis = r.analysisPeriodPerVersionMillis
                    ?: localConfig.memoryLeak.analysisPeriodPerVersionMillis,
                loopIntervalMillis = r.loopIntervalMillis ?: localConfig.memoryLeak.loopIntervalMillis,
            )
        } ?: localConfig.memoryLeak

        return localConfig.copy(
            crash = mergedCrash,
            anr = mergedAnr,
            jank = mergedJank,
            fps = mergedFps,
            memory = mergedMemory,
            memoryLeak = mergedLeak,
        )
    }

    /**
     * 安全合并本地缓存与宿主配置；未自定义或校验失败时自动回退到宿主本地配置。
     *
     * @param localConfig 宿主传入的本地配置
     * @param cached 本地缓存的远程配置
     * @return 生效配置
     */
    fun mergeOrFallback(
        localConfig: PerformanceConfig,
        cached: CachedRemoteConfig?,
    ): PerformanceConfig {
        if (cached == null || !cached.customized || cached.config == null) {
            return localConfig
        }
        return try {
            mergeStrict(localConfig, cached.config).also {
                runCatching { Log.i(TAG, "冷启动应用本地远程配置缓存成功：version=${cached.version}") }
            }
        } catch (throwable: Throwable) {
            runCatching {
                Log.w(TAG, "远程配置缓存校验失败，已回退本地配置：${throwable.javaClass.simpleName}")
            }
            localConfig
        }
    }

    /**
     * 按设备标识执行五模块确定性采样；Crash 不受采样过滤。
     * 未命中采样仅关闭本次新采集开关，保留 ANR 的 uploadEnabled 以便补传历史报告。
     *
     * @param config 合并后的配置
     * @param anonymousDeviceId 持久化匿名设备标识
     * @return 采样判定后的运行期配置
     */
    fun applySampling(
        config: PerformanceConfig,
        anonymousDeviceId: String,
    ): PerformanceConfig {
        val anrSampled = config.anr.enabled &&
            DeterministicSampler.shouldSample(anonymousDeviceId, "anr", config.anr.sampleRate)
        val jankSampled = config.jank.enabled &&
            DeterministicSampler.shouldSample(anonymousDeviceId, "jank", config.jank.sampleRate)
        val fpsSampled = config.fps.enabled &&
            DeterministicSampler.shouldSample(anonymousDeviceId, "fps", config.fps.sampleRate)
        val memorySampled = config.memory.enabled &&
            DeterministicSampler.shouldSample(anonymousDeviceId, "memory", config.memory.sampleRate)
        val leakSampled = config.memoryLeak.enabled &&
            DeterministicSampler.shouldSample(anonymousDeviceId, "memoryLeak", config.memoryLeak.sampleRate)

        return config.copy(
            anr = config.anr.copy(enabled = anrSampled),
            jank = config.jank.copy(enabled = jankSampled),
            fps = config.fps.copy(enabled = fpsSampled),
            memory = config.memory.copy(enabled = memorySampled),
            memoryLeak = config.memoryLeak.copy(enabled = leakSampled),
        )
    }
}
