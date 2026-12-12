package com.shanshui.apmserver.sdkconfig.internal.persistence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 基于 PostgreSQL 的应用级 SDK 远程配置仓储实现。
 */
@Repository
public class JdbcAppSdkConfigRepository implements AppSdkConfigRepository {

    /** 仓储日志对象。 */
    private static final Logger log = LoggerFactory.getLogger(JdbcAppSdkConfigRepository.class);

    /** JDBC 模板。 */
    private final JdbcTemplate jdbcTemplate;

    /** 行映射器。 */
    private final RowMapper<AppSdkConfigRecord> rowMapper = (rs, rowNum) -> {
        UUID updatedBy = rs.getObject("updated_by", UUID.class);
        Timestamp updatedAtTs = rs.getTimestamp("updated_at");
        return new AppSdkConfigRecord(
                rs.getObject("app_id", UUID.class),
                rs.getLong("version"),
                rs.getBoolean("customized"),
                rs.getString("config_json"),
                updatedBy,
                updatedAtTs != null ? updatedAtTs.toInstant() : null
        );
    };

    /**
     * 构造 JDBC 配置仓储。
     *
     * @param jdbcTemplate Spring JDBC 模板
     */
    public JdbcAppSdkConfigRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Optional<AppSdkConfigRecord> findByAppId(UUID appId) {
        List<AppSdkConfigRecord> rows = jdbcTemplate.query(
                """
                SELECT app_id, version, customized, config_json::text AS config_json, updated_by, updated_at
                FROM app_sdk_config
                WHERE app_id = ?
                """,
                rowMapper,
                appId
        );
        log.debug("查询应用 SDK 远程配置完成：appId={}，found={}", appId, !rows.isEmpty());
        return rows.stream().findFirst();
    }

    @Override
    public AppSdkConfigRecord upsertIncrementVersion(
            UUID appId,
            boolean customized,
            String configJson,
            UUID updatedBy,
            Instant updatedAt
    ) {
        AppSdkConfigRecord saved = jdbcTemplate.queryForObject(
                """
                INSERT INTO app_sdk_config (app_id, version, customized, config_json, updated_by, updated_at)
                VALUES (?, 1, ?, ?::jsonb, ?, ?)
                ON CONFLICT (app_id) DO UPDATE
                SET version = app_sdk_config.version + 1,
                    customized = EXCLUDED.customized,
                    config_json = EXCLUDED.config_json,
                    updated_by = EXCLUDED.updated_by,
                    updated_at = EXCLUDED.updated_at
                RETURNING app_id, version, customized, config_json::text AS config_json, updated_by, updated_at
                """,
                rowMapper,
                appId,
                customized,
                configJson,
                updatedBy,
                Timestamp.from(updatedAt)
        );
        log.info("持久化应用 SDK 远程配置成功：appId={}，version={}，customized={}",
                appId, saved != null ? saved.version() : -1, customized);
        return saved;
    }
}
