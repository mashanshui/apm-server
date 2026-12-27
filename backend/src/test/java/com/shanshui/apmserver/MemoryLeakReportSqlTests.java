package com.shanshui.apmserver;

import com.shanshui.apmserver.memory.internal.domain.MemoryLeakQueryFilter;
import com.shanshui.apmserver.memory.internal.persistence.ClickHouseMemoryLeakQuerySql;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

/** 检查报告列表 SQL 的查询边界和字面量转义。 */
class MemoryLeakReportSqlTests {
    /** 问题、趋势与同组报告在同一路径上过滤，全部报告保留任意原因。 */
    @Test void limitsOnlyIssueQueriesToComponentLeaks() {
        // 固定谓词同时验证大小写与完整原因集合。
        String predicate = "JSONExtractString(path,'leakReason') IN ('Activity Leak','Fragment Leak')";
        for (String signature : new String[]{null, "array"}) {
            for (String keyword : new String[]{null, "Threshold"}) {
                // 覆盖无条件、单条件和联合筛选。
                MemoryLeakQueryFilter filter = new MemoryLeakQueryFilter(UUID.randomUUID(), Instant.EPOCH,
                        Instant.EPOCH.plusSeconds(3600), null, null, null, null, null, null, null, null, signature, keyword);
                assertThat(ClickHouseMemoryLeakQuerySql.reports(filter, 1, 20)).doesNotContain(predicate);
                assertThat(ClickHouseMemoryLeakQuerySql.issues(filter, 1, 20, "occurrences", "desc")).contains(predicate);
                assertThat(ClickHouseMemoryLeakQuerySql.trend(filter, 3600)).contains(predicate);
                assertThat(ClickHouseMemoryLeakQuerySql.reports(filter, 1, 20, true)).contains(predicate);
            }
        }
    }

    /** 报告列表只读取标量与引用链筛选字段，且页码偏移不会溢出。 */
    @Test void createsBoundedReportListWithoutReportBody() {
        UUID appId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        MemoryLeakQueryFilter filter = new MemoryLeakQueryFilter(appId, Instant.EPOCH, Instant.EPOCH.plusSeconds(3600),
                null, null, null, null, null, null, null, null, "a'\\b", "x'\\_%");
        String sql = ClickHouseMemoryLeakQuerySql.reports(filter, Integer.MAX_VALUE, 100);
        assertThat(sql).doesNotContain("report_json");
        assertThat(sql).contains("app_id='" + appId + "'", "event_time>=", "event_time<", "FROM matched",
                "ORDER BY event_time DESC,event_id ASC", "OFFSET 214748364600", "signature='a\\'\\\\b'",
                "position(signature,'x\\'\\\\_%')");
    }

    /** 应用级列表不筛选路径时只读标量，关键词存在时才展开路径。 */
    @Test void readsAllReportsWithoutExpandingPathsUnlessPathFilteringIsRequested() {
        // 固定应用与时间范围，并检查维度字面量转义。
        UUID appId = UUID.fromString("22222222-2222-2222-2222-222222222222");
        // 不带路径条件的筛选覆盖全部公共标量条件。
        MemoryLeakQueryFilter all = new MemoryLeakQueryFilter(appId, Instant.EPOCH, Instant.EPOCH.plusSeconds(3600),
                "v'1", "Pixel", "process", "home", "maker", 34, "manual", "device", null, null);
        // 大页码偏移和稳定排序必须留在数据库中。
        String sql = ClickHouseMemoryLeakQuerySql.reports(all, Integer.MAX_VALUE, 100);
        assertThat(sql).doesNotContain("report_json", "gc_paths_json", "ARRAY JOIN", "FROM matched");
        assertThat(sql).contains("app_id='" + appId + "'", "trimBoth(app_version, ' \\t\\n\\r\\x0B\\x0C')='v\\'1'", "trimBoth(device_model, ' \\t\\n\\r\\x0B\\x0C')='Pixel'",
                "trimBoth(process_name, ' \\t\\n\\r\\x0B\\x0C')='process'", "scene='home'", "manufacturer='maker'", "sdk_int=34",
                "dump_reason='manual'", "anonymous_device_id='device'", "ORDER BY event_time DESC,event_id ASC",
                "OFFSET 214748364600");

        // 仅关键词也必须基于引用链匹配，不能包含空引用链报告。
        MemoryLeakQueryFilter keyword = new MemoryLeakQueryFilter(appId, Instant.EPOCH, Instant.EPOCH.plusSeconds(3600),
                null, null, null, null, null, null, null, null, null, "x'\\_%");
        assertThat(ClickHouseMemoryLeakQuerySql.reports(keyword, 1, 20))
                .contains("FROM matched", "position(signature,'x\\'\\\\_%')")
                .doesNotContain("report_json");
    }
}
