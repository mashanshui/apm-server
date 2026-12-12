package com.shanshui.apmserver.sdkconfig.internal.domain;

import com.shanshui.apmserver.sdkconfig.api.SdkConfigValidationException;
import com.shanshui.apmserver.sdkconfig.api.SdkConfigValidationException.FieldError;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * SDK 远程配置严格校验器，负责全部字段的必填、数值边界与跨字段联动约束检查。
 */
@Component
public class SdkConfigValidator {

    /** 校验器日志对象。 */
    private static final Logger log = LoggerFactory.getLogger(SdkConfigValidator.class);

    /** 最小上传间隔（毫秒）。 */
    private static final long MIN_UPLOAD_INTERVAL_MILLIS = 1_000L;
    /** 最大上传间隔（毫秒）。 */
    private static final long MAX_UPLOAD_INTERVAL_MILLIS = 3_600_000L;
    /** 最小批次大小。 */
    private static final int MIN_BATCH_SIZE = 1;
    /** 最大批次大小。 */
    private static final int MAX_BATCH_SIZE = 50;
    /** KOOM 最小分析周期（1 小时）。 */
    private static final long MIN_ANALYSIS_PERIOD_MILLIS = 3_600_000L;
    /** KOOM 2.2.5 的毫秒参数类型为 int。 */
    private static final long MAX_ANALYSIS_PERIOD_MILLIS = Integer.MAX_VALUE;

    /**
     * 校验完整的 SDK 远程配置载荷；存在任何错误时抛出 {@link SdkConfigValidationException}。
     *
     * @param payload 待校验的配置载荷
     */
    public void validate(SdkRemoteConfigPayload payload) {
        List<FieldError> errors = new ArrayList<>();
        if (payload == null) {
            errors.add(new FieldError("config", "REQUIRED", "配置内容不能为空"));
            log.warn("SDK 远程配置校验失败：请求配置载荷为空");
            throw new SdkConfigValidationException("SDK 配置参数校验失败", errors);
        }

        validateCrash(payload.crash(), errors);
        validateAnr(payload.anr(), errors);
        validateJank(payload.jank(), errors);
        validateFps(payload.fps(), errors);
        validateMemory(payload.memory(), errors);
        validateMemoryLeak(payload.memoryLeak(), errors);

        if (!errors.isEmpty()) {
            log.warn("SDK 远程配置校验失败：共 {} 项参数错误，首项 field={}", errors.size(), errors.getFirst().field());
            throw new SdkConfigValidationException("SDK 配置参数校验失败", errors);
        }
        log.info("SDK 远程配置校验通过");
    }

    /** 校验 Crash 模块配置。 */
    private void validateCrash(SdkRemoteConfigPayload.CrashRemoteConfig crash, List<FieldError> errors) {
        if (crash == null) {
            errors.add(new FieldError("crash", "REQUIRED", "crash 配置不能为空"));
            return;
        }
        requireNotNull(crash.enabled(), "crash.enabled", errors);
        requireNotNull(crash.nativeEnabled(), "crash.nativeEnabled", errors);
        requireLongRange(crash.uploadIntervalMillis(), "crash.uploadIntervalMillis",
                MIN_UPLOAD_INTERVAL_MILLIS, MAX_UPLOAD_INTERVAL_MILLIS, errors);
        requireIntRange(crash.batchSize(), "crash.batchSize", MIN_BATCH_SIZE, MAX_BATCH_SIZE, errors);
    }

    /** 校验 ANR 模块配置。 */
    private void validateAnr(SdkRemoteConfigPayload.AnrRemoteConfig anr, List<FieldError> errors) {
        if (anr == null) {
            errors.add(new FieldError("anr", "REQUIRED", "anr 配置不能为空"));
            return;
        }
        requireNotNull(anr.enabled(), "anr.enabled", errors);
        requireNotNull(anr.uploadEnabled(), "anr.uploadEnabled", errors);
        requireSampleRate(anr.sampleRate(), "anr.sampleRate", errors);
        requireLongRange(anr.uploadIntervalMillis(), "anr.uploadIntervalMillis",
                MIN_UPLOAD_INTERVAL_MILLIS, MAX_UPLOAD_INTERVAL_MILLIS, errors);
    }

    /** 校验 Jank 模块配置及其采样间隔联动约束。 */
    private void validateJank(SdkRemoteConfigPayload.JankRemoteConfig jank, List<FieldError> errors) {
        if (jank == null) {
            errors.add(new FieldError("jank", "REQUIRED", "jank 配置不能为空"));
            return;
        }
        requireNotNull(jank.enabled(), "jank.enabled", errors);
        requireSampleRate(jank.sampleRate(), "jank.sampleRate", errors);
        requireNotNull(jank.foregroundOnly(), "jank.foregroundOnly", errors);
        requireNotNull(jank.enableSyncSampling(), "jank.enableSyncSampling", errors);
        requireNotNull(jank.enableAsyncSampling(), "jank.enableAsyncSampling", errors);
        requireLongRange(jank.minSampleIntervalMillis(), "jank.minSampleIntervalMillis", 5L, 60_000L, errors);
        requireLongRange(jank.asyncSampleIntervalMillis(), "jank.asyncSampleIntervalMillis", 10L, 60_000L, errors);
        requireNotNull(jank.enableJniHook(), "jank.enableJniHook", errors);
        requireNotNull(jank.enableObjectAllocation(), "jank.enableObjectAllocation", errors);
        requireNotNull(jank.enableWakeup(), "jank.enableWakeup", errors);
        requireNotNull(jank.enableRusage(), "jank.enableRusage", errors);
        requireNotNull(jank.enableStackCaptureStats(), "jank.enableStackCaptureStats", errors);
        requireLongRange(jank.uploadIntervalMillis(), "jank.uploadIntervalMillis",
                MIN_UPLOAD_INTERVAL_MILLIS, MAX_UPLOAD_INTERVAL_MILLIS, errors);

        // 启用异步采样时，异步采样间隔不得小于最小采样间隔。
        if (Boolean.TRUE.equals(jank.enableAsyncSampling())
                && jank.asyncSampleIntervalMillis() != null
                && jank.minSampleIntervalMillis() != null
                && jank.asyncSampleIntervalMillis() < jank.minSampleIntervalMillis()) {
            errors.add(new FieldError(
                    "jank.asyncSampleIntervalMillis",
                    "INVALID_RELATION",
                    "启用异步采样时，异步采样间隔不得小于最小采样间隔"
            ));
        }
    }

    /** 校验 FPS 模块配置。 */
    private void validateFps(SdkRemoteConfigPayload.FpsRemoteConfig fps, List<FieldError> errors) {
        if (fps == null) {
            errors.add(new FieldError("fps", "REQUIRED", "fps 配置不能为空"));
            return;
        }
        requireNotNull(fps.enabled(), "fps.enabled", errors);
        requireSampleRate(fps.sampleRate(), "fps.sampleRate", errors);
        requireLongRange(fps.snapshotIntervalMillis(), "fps.snapshotIntervalMillis", 1_000L, 300_000L, errors);
        requireLongRange(fps.uploadIntervalMillis(), "fps.uploadIntervalMillis",
                MIN_UPLOAD_INTERVAL_MILLIS, MAX_UPLOAD_INTERVAL_MILLIS, errors);
        requireIntRange(fps.batchSize(), "fps.batchSize", MIN_BATCH_SIZE, MAX_BATCH_SIZE, errors);
    }

    /** 校验内存运行峰值模块配置。 */
    private void validateMemory(SdkRemoteConfigPayload.MemoryRemoteConfig memory, List<FieldError> errors) {
        if (memory == null) {
            errors.add(new FieldError("memory", "REQUIRED", "memory 配置不能为空"));
            return;
        }
        requireNotNull(memory.enabled(), "memory.enabled", errors);
        requireSampleRate(memory.sampleRate(), "memory.sampleRate", errors);
        requireLongRange(memory.foregroundSamplingIntervalMillis(), "memory.foregroundSamplingIntervalMillis",
                1_000L, 300_000L, errors);
        requireLongRange(memory.backgroundSamplingIntervalMillis(), "memory.backgroundSamplingIntervalMillis",
                5_000L, 600_000L, errors);
        requireLongRange(memory.uploadIntervalMillis(), "memory.uploadIntervalMillis",
                MIN_UPLOAD_INTERVAL_MILLIS, MAX_UPLOAD_INTERVAL_MILLIS, errors);
        requireIntRange(memory.batchSize(), "memory.batchSize", MIN_BATCH_SIZE, MAX_BATCH_SIZE, errors);
    }

    /** 校验内存泄漏（KOOM）模块配置与各项阈值边界。 */
    private void validateMemoryLeak(SdkRemoteConfigPayload.MemoryLeakRemoteConfig leak, List<FieldError> errors) {
        if (leak == null) {
            errors.add(new FieldError("memoryLeak", "REQUIRED", "memoryLeak 配置不能为空"));
            return;
        }
        requireNotNull(leak.enabled(), "memoryLeak.enabled", errors);
        requireSampleRate(leak.sampleRate(), "memoryLeak.sampleRate", errors);
        requireNotNull(leak.enableHprofDumpAnalysis(), "memoryLeak.enableHprofDumpAnalysis", errors);
        // 未指定时跟随客户端；提供数值时仍按统一边界严格校验。
        if (leak.heapThreshold() != null) {
            requireDoubleRange(leak.heapThreshold(), "memoryLeak.heapThreshold", 0.5, 0.98, errors);
        }
        if (leak.threadThreshold() != null) {
            requireIntRange(leak.threadThreshold(), "memoryLeak.threadThreshold", 10, 2_000, errors);
        }
        requireIntRange(leak.fdThreshold(), "memoryLeak.fdThreshold", 50, 4_096, errors);
        requireIntRange(leak.maxOverThresholdCount(), "memoryLeak.maxOverThresholdCount", 1, 20, errors);
        requireIntRange(leak.analysisMaxTimesPerVersion(), "memoryLeak.analysisMaxTimesPerVersion", 1, 100, errors);
        requireLongRange(leak.analysisPeriodPerVersionMillis(), "memoryLeak.analysisPeriodPerVersionMillis",
                MIN_ANALYSIS_PERIOD_MILLIS, MAX_ANALYSIS_PERIOD_MILLIS, errors);
        requireLongRange(leak.loopIntervalMillis(), "memoryLeak.loopIntervalMillis", 1_000L, 300_000L, errors);
    }

    /** 校验必填项非空。 */
    private void requireNotNull(Object value, String field, List<FieldError> errors) {
        if (value == null) {
            errors.add(new FieldError(field, "REQUIRED", field + " 不能为空"));
        }
    }

    /** 校验采样率在 [0.0, 1.0] 且非 NaN/Infinity。 */
    private void requireSampleRate(Double value, String field, List<FieldError> errors) {
        requireDoubleRange(value, field, 0.0, 1.0, errors);
    }

    /** 校验浮点数值范围。 */
    private void requireDoubleRange(Double value, String field, double min, double max, List<FieldError> errors) {
        if (value == null) {
            errors.add(new FieldError(field, "REQUIRED", field + " 不能为空"));
            return;
        }
        if (Double.isNaN(value) || Double.isInfinite(value) || value < min || value > max) {
            errors.add(new FieldError(field, "OUT_OF_RANGE",
                    String.format("%s 必须在 %.2f 到 %.2f 之间", field, min, max)));
        }
    }

    /** 校验整数值范围。 */
    private void requireIntRange(Integer value, String field, int min, int max, List<FieldError> errors) {
        if (value == null) {
            errors.add(new FieldError(field, "REQUIRED", field + " 不能为空"));
            return;
        }
        if (value < min || value > max) {
            errors.add(new FieldError(field, "OUT_OF_RANGE",
                    String.format("%s 必须在 %d 到 %d 之间", field, min, max)));
        }
    }

    /** 校验长整数值范围。 */
    private void requireLongRange(Long value, String field, long min, long max, List<FieldError> errors) {
        if (value == null) {
            errors.add(new FieldError(field, "REQUIRED", field + " 不能为空"));
            return;
        }
        if (value < min || value > max) {
            errors.add(new FieldError(field, "OUT_OF_RANGE",
                    String.format("%s 必须在 %d 到 %d 之间", field, min, max)));
        }
    }
}
