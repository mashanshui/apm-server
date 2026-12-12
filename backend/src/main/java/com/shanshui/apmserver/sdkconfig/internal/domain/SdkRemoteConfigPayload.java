package com.shanshui.apmserver.sdkconfig.internal.domain;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 应用级 SDK 远程配置载荷，覆盖六个客户端功能模块。
 * 所有嵌套记录均显式拒绝未知属性，防止传入未声明字段（例如 crash.sampleRate）。
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record SdkRemoteConfigPayload(
        /** Crash 模块配置。 */
        CrashRemoteConfig crash,
        /** ANR 模块配置。 */
        AnrRemoteConfig anr,
        /** Jank 卡顿模块配置。 */
        JankRemoteConfig jank,
        /** FPS 帧率模块配置。 */
        FpsRemoteConfig fps,
        /** 内存运行峰值模块配置。 */
        MemoryRemoteConfig memory,
        /** 内存泄漏（KOOM）模块配置。 */
        MemoryLeakRemoteConfig memoryLeak
) {

    /**
     * 拒绝未声明的顶层未知字段。
     *
     * @param field 字段名
     * @param value 字段值
     */
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("SDK 配置包含未知字段: " + field);
    }

    /**
     * 返回与 Android SDK 默认值对齐的完整配置视图。
     *
     * @return 默认配置载荷
     */
    public static SdkRemoteConfigPayload defaults() {
        return new SdkRemoteConfigPayload(
                CrashRemoteConfig.defaults(),
                AnrRemoteConfig.defaults(),
                JankRemoteConfig.defaults(),
                FpsRemoteConfig.defaults(),
                MemoryRemoteConfig.defaults(),
                MemoryLeakRemoteConfig.defaults()
        );
    }

    /** Crash 模块远程配置，不包含 sampleRate。 */
    @JsonIgnoreProperties(ignoreUnknown = false)
    public record CrashRemoteConfig(
            /** 是否启用 Crash 捕获。 */
            Boolean enabled,
            /** 是否启用 Native 信号捕获。 */
            Boolean nativeEnabled,
            /** 队列上传检查间隔（毫秒）。 */
            Long uploadIntervalMillis,
            /** 单批事件数量上限。 */
            Integer batchSize
    ) {
        /** 拒绝 crash 配置中未声明的字段（包括 sampleRate）。 */
        @JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("crash 配置包含未知字段: " + field);
        }

        /**
         * 返回 Crash 模块默认配置。
         *
         * @return Crash 默认配置
         */
        public static CrashRemoteConfig defaults() {
            return new CrashRemoteConfig(true, true, 30_000L, 20);
        }
    }

    /** ANR 模块远程配置。 */
    @JsonIgnoreProperties(ignoreUnknown = false)
    public record AnrRemoteConfig(
            /** 是否启用 ANR 采集。 */
            Boolean enabled,
            /** 是否启用 ANR 上传。 */
            Boolean uploadEnabled,
            /** 设备采样率，范围 [0.0, 1.0]。 */
            Double sampleRate,
            /** 上传检查间隔（毫秒）。 */
            Long uploadIntervalMillis
    ) {
        /** 拒绝 anr 配置中未声明的字段。 */
        @JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("anr 配置包含未知字段: " + field);
        }

        /**
         * 返回 ANR 模块默认配置。
         *
         * @return ANR 默认配置
         */
        public static AnrRemoteConfig defaults() {
            return new AnrRemoteConfig(false, false, 1.0, 30_000L);
        }
    }

    /** Jank 卡顿模块远程配置。 */
    @JsonIgnoreProperties(ignoreUnknown = false)
    public record JankRemoteConfig(
            /** 是否启用卡顿采集。 */
            Boolean enabled,
            /** 设备采样率，范围 [0.0, 1.0]。 */
            Double sampleRate,
            /** 是否仅前台采集。 */
            Boolean foregroundOnly,
            /** 是否启用同步抓栈。 */
            Boolean enableSyncSampling,
            /** 是否启用后台异步主线程采样。 */
            Boolean enableAsyncSampling,
            /** 最小采样间隔（毫秒）。 */
            Long minSampleIntervalMillis,
            /** 异步主线程采样间隔（毫秒）。 */
            Long asyncSampleIntervalMillis,
            /** 是否启用 JNI hook。 */
            Boolean enableJniHook,
            /** 是否启用对象分配采集。 */
            Boolean enableObjectAllocation,
            /** 是否启用线程唤醒采集。 */
            Boolean enableWakeup,
            /** 是否启用 rusage 统计。 */
            Boolean enableRusage,
            /** 是否启用堆栈采集统计。 */
            Boolean enableStackCaptureStats,
            /** ZIP 产物上传间隔（毫秒）。 */
            Long uploadIntervalMillis
    ) {
        /** 拒绝 jank 配置中未声明的字段。 */
        @JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("jank 配置包含未知字段: " + field);
        }

        /**
         * 返回 Jank 模块默认配置。
         *
         * @return Jank 默认配置
         */
        public static JankRemoteConfig defaults() {
            return new JankRemoteConfig(
                    true,
                    1.0,
                    true,
                    true,
                    false,
                    10L,
                    50L,
                    false,
                    false,
                    false,
                    false,
                    false,
                    30_000L
            );
        }
    }

    /** FPS 模块远程配置。 */
    @JsonIgnoreProperties(ignoreUnknown = false)
    public record FpsRemoteConfig(
            /** 是否启用 FPS 采集。 */
            Boolean enabled,
            /** 设备采样率，范围 [0.0, 1.0]。 */
            Double sampleRate,
            /** 快照采样间隔（毫秒）。 */
            Long snapshotIntervalMillis,
            /** 上传间隔（毫秒）。 */
            Long uploadIntervalMillis,
            /** 单批事件数量上限。 */
            Integer batchSize
    ) {
        /** 拒绝 fps 配置中未声明的字段。 */
        @JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("fps 配置包含未知字段: " + field);
        }

        /**
         * 返回 FPS 模块默认配置。
         *
         * @return FPS 默认配置
         */
        public static FpsRemoteConfig defaults() {
            return new FpsRemoteConfig(true, 1.0, 5_000L, 30_000L, 20);
        }
    }

    /** 内存运行峰值模块远程配置。 */
    @JsonIgnoreProperties(ignoreUnknown = false)
    public record MemoryRemoteConfig(
            /** 是否启用内存运行峰值采集。 */
            Boolean enabled,
            /** 设备采样率，范围 [0.0, 1.0]。 */
            Double sampleRate,
            /** 前台采样间隔（毫秒）。 */
            Long foregroundSamplingIntervalMillis,
            /** 后台采样间隔（毫秒）。 */
            Long backgroundSamplingIntervalMillis,
            /** 上传检查间隔（毫秒）。 */
            Long uploadIntervalMillis,
            /** 单批事件数量上限。 */
            Integer batchSize
    ) {
        /** 拒绝 memory 配置中未声明的字段。 */
        @JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("memory 配置包含未知字段: " + field);
        }

        /**
         * 返回内存峰值模块默认配置。
         *
         * @return 内存峰值默认配置
         */
        public static MemoryRemoteConfig defaults() {
            return new MemoryRemoteConfig(true, 1.0, 10_000L, 30_000L, 30_000L, 20);
        }
    }

    /** 内存泄漏（KOOM）模块远程配置。 */
    @JsonIgnoreProperties(ignoreUnknown = false)
    public record MemoryLeakRemoteConfig(
            /** 是否启用泄漏检测。 */
            Boolean enabled,
            /** 设备采样率，范围 [0.0, 1.0]。 */
            Double sampleRate,
            /** 是否启用 HPROF dump 分析。 */
            Boolean enableHprofDumpAnalysis,
            /** Java 堆占比阈值；为空时跟随客户端本地配置。 */
            @JsonInclude(JsonInclude.Include.NON_NULL)
            Double heapThreshold,
            /** 线程数阈值；为空时跟随客户端本地配置。 */
            @JsonInclude(JsonInclude.Include.NON_NULL)
            Integer threadThreshold,
            /** FD 文件句柄数阈值。 */
            Integer fdThreshold,
            /** 连续超过阈值触发次数。 */
            Integer maxOverThresholdCount,
            /** 单版本最大分析次数。 */
            Integer analysisMaxTimesPerVersion,
            /** 单版本分析周期（毫秒）。 */
            Long analysisPeriodPerVersionMillis,
            /** KOOM 监控轮询间隔（毫秒）。 */
            Long loopIntervalMillis
    ) {
        /** 拒绝 memoryLeak 配置中未声明的字段。 */
        @JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("memoryLeak 配置包含未知字段: " + field);
        }

        /**
         * 返回内存泄漏（KOOM）模块默认配置。
         *
         * @return 内存泄漏默认配置
         */
        public static MemoryLeakRemoteConfig defaults() {
            return new MemoryLeakRemoteConfig(
                    true,
                    1.0,
                    true,
                    0.9,
                    50,
                    300,
                    1,
                    3,
                    15L * 24L * 60L * 60L * 1_000L,
                    5_000L
            );
        }
    }
}
