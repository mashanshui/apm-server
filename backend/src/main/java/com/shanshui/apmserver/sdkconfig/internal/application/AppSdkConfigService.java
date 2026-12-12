package com.shanshui.apmserver.sdkconfig.internal.application;

import com.shanshui.apmserver.sdkconfig.internal.domain.AppSdkConfigView;
import com.shanshui.apmserver.sdkconfig.internal.domain.ClientSdkConfigResponse;
import com.shanshui.apmserver.sdkconfig.internal.domain.SdkConfigValidator;
import com.shanshui.apmserver.sdkconfig.internal.domain.SdkRemoteConfigPayload;
import com.shanshui.apmserver.sdkconfig.internal.persistence.AppSdkConfigRecord;
import com.shanshui.apmserver.sdkconfig.internal.persistence.AppSdkConfigRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * 应用级 SDK 远程配置业务服务，负责默认态回退、校验保存、恢复默认与客户端下发视图构造。
 */
@Service
public class AppSdkConfigService {

    /** 服务日志对象。 */
    private static final Logger log = LoggerFactory.getLogger(AppSdkConfigService.class);

    /** 配置仓储。 */
    private final AppSdkConfigRepository repository;
    /** 配置严格校验器。 */
    private final SdkConfigValidator validator;
    /** JSON 序列化器。 */
    private final ObjectMapper objectMapper;
    /** 时钟来源，便于测试控制时间。 */
    private final Clock clock;

    /**
     * 构造应用级 SDK 远程配置服务（默认使用 UTC 时钟）。
     *
     * @param repository 配置仓储
     * @param validator 配置校验器
     * @param objectMapper JSON 序列化器
     */
    @org.springframework.beans.factory.annotation.Autowired
    public AppSdkConfigService(
            AppSdkConfigRepository repository,
            SdkConfigValidator validator,
            ObjectMapper objectMapper
    ) {
        this(repository, validator, objectMapper, Clock.systemUTC());
    }

    /**
     * 构造可注入时钟的配置服务，供单元测试使用。
     *
     * @param repository 配置仓储
     * @param validator 配置校验器
     * @param objectMapper JSON 序列化器
     * @param clock 时钟
     */
    public AppSdkConfigService(
            AppSdkConfigRepository repository,
            SdkConfigValidator validator,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.repository = repository;
        this.validator = validator;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * 读取 Web 控制台展示用的应用 SDK 配置视图。
     *
     * @param appId 应用标识
     * @param canEdit 当前用户是否具备编辑权限
     * @return 完整配置视图
     */
    public AppSdkConfigView getForConsole(UUID appId, boolean canEdit) {
        Optional<AppSdkConfigRecord> existing = repository.findByAppId(appId);
        if (existing.isEmpty()) {
            log.info("读取应用 SDK 配置（未配置过，返回默认态）：appId={}", appId);
            return new AppSdkConfigView(
                    appId,
                    0L,
                    false,
                    SdkRemoteConfigPayload.defaults(),
                    null,
                    null,
                    canEdit
            );
        }
        AppSdkConfigRecord record = existing.get();
        SdkRemoteConfigPayload payload = record.customized()
                ? deserializePayload(appId, record.configJson())
                : SdkRemoteConfigPayload.defaults();
        log.info("读取应用 SDK 配置成功：appId={}，version={}，customized={}",
                appId, record.version(), record.customized());
        return new AppSdkConfigView(
                appId,
                record.version(),
                record.customized(),
                payload,
                record.updatedBy(),
                record.updatedAt(),
                canEdit
        );
    }

    /**
     * 校验并保存应用自定义 SDK 配置，单调递增版本号。
     *
     * @param appId 应用标识
     * @param operatorId 操作人用户标识
     * @param payload 待保存配置载荷
     * @return 更新后的控制台配置视图
     */
    public AppSdkConfigView update(UUID appId, UUID operatorId, SdkRemoteConfigPayload payload) {
        validator.validate(payload);
        String json = objectMapper.writeValueAsString(payload);
        Instant now = Instant.now(clock);
        AppSdkConfigRecord saved = repository.upsertIncrementVersion(appId, true, json, operatorId, now);
        log.info("更新应用 SDK 配置成功：appId={}，version={}，operatorId={}", appId, saved.version(), operatorId);
        return new AppSdkConfigView(
                appId,
                saved.version(),
                true,
                payload,
                saved.updatedBy(),
                saved.updatedAt(),
                true
        );
    }

    /**
     * 恢复应用配置为默认态并单调递增版本号，使客户端下次拉取感知重置。
     *
     * @param appId 应用标识
     * @param operatorId 操作人用户标识
     * @return 重置后的控制台配置视图
     */
    public AppSdkConfigView resetToDefault(UUID appId, UUID operatorId) {
        Instant now = Instant.now(clock);
        AppSdkConfigRecord saved = repository.upsertIncrementVersion(appId, false, "{}", operatorId, now);
        log.info("恢复应用 SDK 默认配置成功：appId={}，version={}，operatorId={}", appId, saved.version(), operatorId);
        return new AppSdkConfigView(
                appId,
                saved.version(),
                false,
                SdkRemoteConfigPayload.defaults(),
                saved.updatedBy(),
                saved.updatedAt(),
                true
        );
    }

    /**
     * 读取面向 Android 客户端的精简下发响应。
     *
     * @param appId 应用标识
     * @return 客户端下发响应
     */
    public ClientSdkConfigResponse getForClient(UUID appId) {
        Optional<AppSdkConfigRecord> existing = repository.findByAppId(appId);
        if (existing.isEmpty()) {
            log.info("客户端拉取 SDK 配置（应用未配置，返回默认态）：appId={}", appId);
            return new ClientSdkConfigResponse(0L, false, null);
        }
        AppSdkConfigRecord record = existing.get();
        if (!record.customized()) {
            log.info("客户端拉取 SDK 配置（已恢复默认态）：appId={}，version={}", appId, record.version());
            return new ClientSdkConfigResponse(record.version(), false, null);
        }
        SdkRemoteConfigPayload payload = deserializePayload(appId, record.configJson());
        log.info("客户端拉取 SDK 配置成功：appId={}，version={}", appId, record.version());
        return new ClientSdkConfigResponse(record.version(), true, payload);
    }

    /** 反序列化持久化 JSON；若存储内容异常则记录错误并抛出非法状态异常。 */
    private SdkRemoteConfigPayload deserializePayload(UUID appId, String configJson) {
        try {
            return objectMapper.readValue(configJson, SdkRemoteConfigPayload.class);
        } catch (RuntimeException ex) {
            log.error("反序列化应用 SDK 配置失败：appId={}", appId, ex);
            throw new IllegalStateException("已保存的 SDK 配置数据无法解析", ex);
        }
    }
}
