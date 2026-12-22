package com.shanshui.apmserver.symbol.internal.persistence;

import com.shanshui.apmserver.symbol.api.SymbolVersionSummary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 符号表按应用版本聚合与旧无版本统计的数据库查询仓库。 */
@Repository
public class SymbolVersionQueryRepository {

    /** 参数化数据库查询模板。 */
    private final JdbcTemplate jdbcTemplate;

    /** 注入 JDBC 查询模板。 */
    public SymbolVersionQueryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 在 PostgreSQL 侧按应用版本聚合符号表覆盖情况并执行稳定键集分页。
     * 类型与 ABI 筛选置于 HAVING 子句，保证命中版本仍返回完整的 mapping 与 SO 统计。
     *
     * @param appId 应用标识
     * @param appVersion 可选精确应用版本
     * @param type 可选符号类型（MAPPING 或 NATIVE_SO）
     * @param abi 可选 CPU 架构
     * @param afterUpdatedAt 游标末行最近更新时间，首页为空
     * @param afterVersion 游标末行应用版本，首页为空
     * @param limitPlusOne 单页上限加一，用于判断是否还有下一页
     * @return 按最近更新时间降序、版本号降序排列的版本摘要列表
     */
    public List<SymbolVersionSummary> findVersionPage(UUID appId,
                                                      String appVersion,
                                                      String type,
                                                      String abi,
                                                      Instant afterUpdatedAt,
                                                      String afterVersion,
                                                      int limitPlusOne) {
        /** 构造参数化 SQL 语句。 */
        StringBuilder sql = new StringBuilder("""
                SELECT app_version,
                       COALESCE(BOOL_OR(symbol_type = 'MAPPING' AND build_id IS NULL), FALSE) AS has_default_mapping,
                       COUNT(*) FILTER (WHERE symbol_type = 'MAPPING' AND build_id IS NOT NULL) AS build_mapping_count,
                       COUNT(*) FILTER (WHERE symbol_type = 'MAPPING') AS mapping_count,
                       COUNT(*) FILTER (WHERE symbol_type = 'NATIVE_SO') AS native_so_count,
                       ARRAY_AGG(DISTINCT native_abi ORDER BY native_abi) FILTER (WHERE symbol_type = 'NATIVE_SO') AS native_abis,
                       MAX(updated_at) AS latest_updated_at
                FROM app_symbol_file
                WHERE app_id = ?
                  AND deleted_at IS NULL
                  AND app_version IS NOT NULL
                """);
        /** 按占位符顺序收集绑定参数。 */
        List<Object> params = new ArrayList<>();
        params.add(appId);
        if (appVersion != null) {
            sql.append("  AND app_version = ?\n");
            params.add(appVersion);
        }
        sql.append("GROUP BY app_version\n");

        /** HAVING 条件同时承接类型、ABI 与键集游标过滤。 */
        List<String> having = new ArrayList<>();
        if ("MAPPING".equals(type)) {
            having.add("BOOL_OR(symbol_type = 'MAPPING')");
        } else if ("NATIVE_SO".equals(type)) {
            having.add("BOOL_OR(symbol_type = 'NATIVE_SO')");
        }
        if (abi != null) {
            having.add("BOOL_OR(symbol_type = 'NATIVE_SO' AND native_abi = ?)");
            params.add(abi);
        }
        if (afterUpdatedAt != null && afterVersion != null) {
            OffsetDateTime afterUtc = OffsetDateTime.ofInstant(afterUpdatedAt, ZoneOffset.UTC);
            having.add("(MAX(updated_at) < ? OR (MAX(updated_at) = ? AND app_version < ?))");
            params.add(afterUtc);
            params.add(afterUtc);
            params.add(afterVersion);
        }
        if (!having.isEmpty()) {
            sql.append("HAVING ").append(String.join(" AND ", having)).append('\n');
        }
        sql.append("ORDER BY MAX(updated_at) DESC, app_version DESC\nLIMIT ?");
        params.add(limitPlusOne);

        return jdbcTemplate.query(sql.toString(), (rs, rowNum) -> {
            /** 读取并转换 PostgreSQL text[] 数组为不可变 ABI 列表。 */
            Array abiArray = rs.getArray("native_abis");
            List<String> nativeAbis = List.of();
            if (abiArray != null) {
                Object raw = abiArray.getArray();
                if (raw instanceof Object[] values) {
                    List<String> collected = new ArrayList<>(values.length);
                    for (Object value : values) {
                        if (value != null) {
                            collected.add(value.toString());
                        }
                    }
                    nativeAbis = List.copyOf(collected);
                }
            }
            /** 保持微秒级 UTC 时间戳，与游标编码精度一致。 */
            OffsetDateTime latest = rs.getObject("latest_updated_at", OffsetDateTime.class);
            return new SymbolVersionSummary(
                    rs.getString("app_version"),
                    rs.getBoolean("has_default_mapping"),
                    rs.getInt("build_mapping_count"),
                    rs.getInt("mapping_count"),
                    rs.getInt("native_so_count"),
                    nativeAbis,
                    latest.toInstant());
        }, params.toArray());
    }

    /**
     * 统计当前应用仍处于活动状态的旧无版本 mapping 数量。
     *
     * @param appId 应用标识
     * @return 旧无版本活动记录数
     */
    public long countLegacyUnversioned(UUID appId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM app_symbol_file WHERE app_id = ? AND deleted_at IS NULL AND app_version IS NULL",
                Long.class,
                appId);
        return count == null ? 0L : count;
    }
}
