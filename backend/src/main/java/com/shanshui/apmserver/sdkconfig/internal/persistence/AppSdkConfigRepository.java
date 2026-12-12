package com.shanshui.apmserver.sdkconfig.internal.persistence;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * 应用级 SDK 远程配置仓储接口。
 */
public interface AppSdkConfigRepository {

    /**
     * 按应用 ID 查询已持久化的配置记录。
     *
     * @param appId 应用标识
     * @return 配置记录（尚未配置过时为空）
     */
    Optional<AppSdkConfigRecord> findByAppId(UUID appId);

    /**
     * 新增或更新应用配置并原子递增版本号。
     *
     * @param appId 应用标识
     * @param customized 是否为自定义配置
     * @param configJson 序列化后的 JSON 配置文本
     * @param updatedBy 修改人用户标识
     * @param updatedAt 修改时间
     * @return 更新后的最新记录
     */
    AppSdkConfigRecord upsertIncrementVersion(
            UUID appId,
            boolean customized,
            String configJson,
            UUID updatedBy,
            Instant updatedAt
    );
}
