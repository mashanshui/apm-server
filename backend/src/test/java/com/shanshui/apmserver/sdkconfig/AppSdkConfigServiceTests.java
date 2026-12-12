package com.shanshui.apmserver.sdkconfig;

import com.shanshui.apmserver.sdkconfig.api.SdkConfigValidationException;
import com.shanshui.apmserver.sdkconfig.internal.application.AppSdkConfigService;
import com.shanshui.apmserver.sdkconfig.internal.domain.AppSdkConfigView;
import com.shanshui.apmserver.sdkconfig.internal.domain.ClientSdkConfigResponse;
import com.shanshui.apmserver.sdkconfig.internal.domain.SdkConfigValidator;
import com.shanshui.apmserver.sdkconfig.internal.domain.SdkRemoteConfigPayload;
import com.shanshui.apmserver.sdkconfig.internal.persistence.AppSdkConfigRecord;
import com.shanshui.apmserver.sdkconfig.internal.persistence.AppSdkConfigRepository;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证应用级 SDK 远程配置服务的默认态、保存递增、恢复默认及校验拦截行为。
 */
class AppSdkConfigServiceTests {

    /** 固定测试时间。 */
    private static final Instant FIXED_TIME = Instant.parse("2026-12-06T08:00:00Z");

    /** 内存仓储桩，模拟 PostgreSQL UPSERT 版本递增语义。 */
    private static final class InMemoryRepository implements AppSdkConfigRepository {
        private final Map<UUID, AppSdkConfigRecord> store = new HashMap<>();

        @Override
        public Optional<AppSdkConfigRecord> findByAppId(UUID appId) {
            return Optional.ofNullable(store.get(appId));
        }

        @Override
        public AppSdkConfigRecord upsertIncrementVersion(
                UUID appId,
                boolean customized,
                String configJson,
                UUID updatedBy,
                Instant updatedAt
        ) {
            AppSdkConfigRecord previous = store.get(appId);
            long nextVersion = previous == null ? 1L : previous.version() + 1L;
            AppSdkConfigRecord next = new AppSdkConfigRecord(
                    appId, nextVersion, customized, configJson, updatedBy, updatedAt
            );
            store.put(appId, next);
            return next;
        }
    }

    @Test
    void returnsDefaultStateWhenAppHasNeverBeenConfigured() {
        AppSdkConfigService service = new AppSdkConfigService(
                new InMemoryRepository(),
                new SdkConfigValidator(),
                new ObjectMapper(),
                Clock.fixed(FIXED_TIME, ZoneOffset.UTC)
        );
        UUID appId = UUID.randomUUID();

        AppSdkConfigView consoleView = service.getForConsole(appId, true);
        assertThat(consoleView.version()).isZero();
        assertThat(consoleView.customized()).isFalse();
        assertThat(consoleView.config()).isEqualTo(SdkRemoteConfigPayload.defaults());
        assertThat(consoleView.updatedAt()).isNull();
        assertThat(consoleView.canEdit()).isTrue();

        ClientSdkConfigResponse clientResponse = service.getForClient(appId);
        assertThat(clientResponse.version()).isZero();
        assertThat(clientResponse.customized()).isFalse();
        assertThat(clientResponse.config()).isNull();
    }

    @Test
    void incrementsVersionOnUpdateAndResetToDefault() {
        AppSdkConfigService service = new AppSdkConfigService(
                new InMemoryRepository(),
                new SdkConfigValidator(),
                new ObjectMapper(),
                Clock.fixed(FIXED_TIME, ZoneOffset.UTC)
        );
        UUID appId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        SdkRemoteConfigPayload defaults = SdkRemoteConfigPayload.defaults();
        SdkRemoteConfigPayload custom = new SdkRemoteConfigPayload(
                defaults.crash(),
                new SdkRemoteConfigPayload.AnrRemoteConfig(true, true, 0.25, 60_000L),
                defaults.jank(),
                defaults.fps(),
                defaults.memory(),
                defaults.memoryLeak()
        );

        AppSdkConfigView saved = service.update(appId, userId, custom);
        assertThat(saved.version()).isEqualTo(1L);
        assertThat(saved.customized()).isTrue();
        assertThat(saved.config().anr().sampleRate()).isEqualTo(0.25);
        assertThat(saved.updatedBy()).isEqualTo(userId);
        assertThat(saved.updatedAt()).isEqualTo(FIXED_TIME);

        ClientSdkConfigResponse clientAfterUpdate = service.getForClient(appId);
        assertThat(clientAfterUpdate.version()).isEqualTo(1L);
        assertThat(clientAfterUpdate.customized()).isTrue();
        assertThat(clientAfterUpdate.config().anr().enabled()).isTrue();

        AppSdkConfigView reset = service.resetToDefault(appId, userId);
        assertThat(reset.version()).isEqualTo(2L);
        assertThat(reset.customized()).isFalse();
        assertThat(reset.config()).isEqualTo(SdkRemoteConfigPayload.defaults());

        ClientSdkConfigResponse clientAfterReset = service.getForClient(appId);
        assertThat(clientAfterReset.version()).isEqualTo(2L);
        assertThat(clientAfterReset.customized()).isFalse();
        assertThat(clientAfterReset.config()).isNull();
    }

    @Test
    void rejectsInvalidConfigWithoutPersisting() {
        InMemoryRepository repo = new InMemoryRepository();
        AppSdkConfigService service = new AppSdkConfigService(
                repo,
                new SdkConfigValidator(),
                new ObjectMapper(),
                Clock.fixed(FIXED_TIME, ZoneOffset.UTC)
        );
        UUID appId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        SdkRemoteConfigPayload defaults = SdkRemoteConfigPayload.defaults();
        SdkRemoteConfigPayload invalid = new SdkRemoteConfigPayload(
                new SdkRemoteConfigPayload.CrashRemoteConfig(true, true, 30_000L, 999),
                defaults.anr(),
                defaults.jank(),
                defaults.fps(),
                defaults.memory(),
                defaults.memoryLeak()
        );

        assertThatThrownBy(() -> service.update(appId, userId, invalid))
                .isInstanceOf(SdkConfigValidationException.class);
        assertThat(repo.findByAppId(appId)).isEmpty();
    }
}
