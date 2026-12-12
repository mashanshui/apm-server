package com.shanshui.apmserver.sdkconfig;

import com.shanshui.apmserver.sdkconfig.api.SdkConfigValidationException;
import com.shanshui.apmserver.sdkconfig.internal.domain.SdkConfigValidator;
import com.shanshui.apmserver.sdkconfig.internal.domain.SdkRemoteConfigPayload;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证 SDK 远程配置模型反序列化约束与全部字段范围/联动校验规则。
 */
class SdkConfigValidatorTests {

    /** 待测校验器。 */
    private final SdkConfigValidator validator = new SdkConfigValidator();
    /** Jackson 3 序列化器。 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 默认载荷与 APM 原有 KOOM 监控阈值一致。 */
    @Test
    void acceptsDefaultPayload() {
        SdkRemoteConfigPayload defaults = SdkRemoteConfigPayload.defaults();
        assertThatCode(() -> validator.validate(defaults)).doesNotThrowAnyException();
        assertThat(defaults.memoryLeak().heapThreshold()).isEqualTo(0.9);
        assertThat(defaults.memoryLeak().threadThreshold()).isEqualTo(50);
        assertThat(defaults.memoryLeak().fdThreshold()).isEqualTo(300);
        assertThat(defaults.memoryLeak().maxOverThresholdCount()).isEqualTo(1);
        assertThat(defaults.memoryLeak().analysisMaxTimesPerVersion()).isEqualTo(3);
        assertThat(defaults.memoryLeak().analysisPeriodPerVersionMillis()).isEqualTo(1_296_000_000L);
        assertThat(defaults.memoryLeak().loopIntervalMillis()).isEqualTo(5_000L);
        assertThat(objectMapper.writeValueAsString(defaults.memoryLeak()))
                .doesNotContain("vssSizeThreshold");
    }

    @Test
    void rejectsOutOfRangeSampleRateBatchSizeAndHeapThreshold() {
        SdkRemoteConfigPayload base = SdkRemoteConfigPayload.defaults();
        SdkRemoteConfigPayload invalid = new SdkRemoteConfigPayload(
                new SdkRemoteConfigPayload.CrashRemoteConfig(true, true, 30_000L, 51),
                new SdkRemoteConfigPayload.AnrRemoteConfig(true, true, 1.5, 0L),
                base.jank(),
                base.fps(),
                base.memory(),
                new SdkRemoteConfigPayload.MemoryLeakRemoteConfig(
                        true, -0.1, true, 0.4, 5, 10, 0, 0, (long) Integer.MAX_VALUE + 1L, 500L
                )
        );

        assertThatThrownBy(() -> validator.validate(invalid))
                .isInstanceOf(SdkConfigValidationException.class)
                .satisfies(ex -> {
                    SdkConfigValidationException validationEx = (SdkConfigValidationException) ex;
                    assertThat(validationEx.getErrors())
                            .extracting(SdkConfigValidationException.FieldError::field)
                            .contains(
                                    "crash.batchSize",
                                    "anr.sampleRate",
                                    "anr.uploadIntervalMillis",
                                    "memoryLeak.sampleRate",
                                    "memoryLeak.heapThreshold",
                                    "memoryLeak.threadThreshold",
                                    "memoryLeak.fdThreshold",
                                    "memoryLeak.maxOverThresholdCount",
                                    "memoryLeak.analysisMaxTimesPerVersion",
                                    "memoryLeak.analysisPeriodPerVersionMillis",
                                    "memoryLeak.loopIntervalMillis"
                            );
                });
    }

    @Test
    void rejectsAsyncSampleIntervalBelowMinSampleIntervalWhenAsyncEnabled() {
        SdkRemoteConfigPayload base = SdkRemoteConfigPayload.defaults();
        SdkRemoteConfigPayload invalid = new SdkRemoteConfigPayload(
                base.crash(),
                base.anr(),
                new SdkRemoteConfigPayload.JankRemoteConfig(
                        true, 0.5, true, true, true, 100L, 50L,
                        false, false, false, false, false, 30_000L
                ),
                base.fps(),
                base.memory(),
                base.memoryLeak()
        );

        assertThatThrownBy(() -> validator.validate(invalid))
                .isInstanceOf(SdkConfigValidationException.class)
                .satisfies(ex -> {
                    SdkConfigValidationException validationEx = (SdkConfigValidationException) ex;
                    assertThat(validationEx.getErrors())
                            .extracting(SdkConfigValidationException.FieldError::field)
                            .containsExactly("jank.asyncSampleIntervalMillis");
                });
    }

    @Test
    void rejectsCrashSampleRateAndUnknownFieldsDuringDeserialization() {
        String jsonWithCrashSampleRate = """
                {
                  "crash": {
                    "enabled": true,
                    "nativeEnabled": true,
                    "uploadIntervalMillis": 30000,
                    "batchSize": 20,
                    "sampleRate": 0.5
                  }
                }
                """;

        assertThatThrownBy(() -> objectMapper.readValue(jsonWithCrashSampleRate, SdkRemoteConfigPayload.class))
                .isInstanceOf(JacksonException.class);
    }
}
