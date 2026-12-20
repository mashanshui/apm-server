package com.shanshui.apmserver;

import com.shanshui.apmserver.jank.api.*;
import com.shanshui.apmserver.jank.internal.application.*;
import com.shanshui.apmserver.jank.internal.domain.*;
import com.shanshui.apmserver.jank.internal.persistence.*;
import com.shanshui.apmserver.platform.api.*;
import com.shanshui.apmserver.bootstrap.internal.observability.MicrometerTelemetryMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.*;
import tools.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** 隔离库验证卡顿摘要预检、断点与统计。 */
@Testcontainers
class JankBackfillTests {
    /** 固定版本及合成凭据，避免依赖现有开发数据库。 */
    @Container private static final GenericContainer<?> DATABASE = new GenericContainer<>("clickhouse/clickhouse-server:26.7.3.19")
            .withEnv("CLICKHOUSE_USER", "apm_test").withEnv("CLICKHOUSE_PASSWORD", "apm_test_password")
            .withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1").withExposedPorts(8123);
    /** 测试应用固定，数据不包含真实设备信息。 */
    private static final UUID APP = TestAppIds.id("aggregation");
    /** 查询与插入共用昨天的 UTC 时间窗，避免固定历史样本被真实 30 天 TTL 删除。 */
    private static final String FROM = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.DAYS).minus(1, java.time.temporal.ChronoUnit.DAYS).toString();
    /** 固定一日统计范围，原样本的聚合期望保持不变。 */
    private static final String TO = java.time.Instant.parse(FROM).plus(1, java.time.temporal.ChronoUnit.DAYS).toString();

    /** 在真实迁移和固定集上验证幂等、跳过与恢复。 */
    @Test void resumesAfterInterruption() throws Exception {
        // 独立容器连接。
        var config = new ClickHouseProperties();
        config.setUrl("http://" + DATABASE.getHost() + ":" + DATABASE.getMappedPort(8123));
        config.setDatabase("default");
        config.setUsername("apm_test");
        config.setPassword("apm_test_password");
        // 正常客户端。
        var client = new ClickHouseHttpClient(config);
        // 建立最小旧版表集合。
        var schema = Files.readString(Path.of("src/main/resources/db/clickhouse/004_application_identity_schema.sql"));
        for (String name : List.of("apm_event_raw", "apm_jank_event", "apm_jank_detail",
                "apm_frame_scene_summary", "apm_device_suspension_segment")) {
            // 使用发布版本定义。
            int start = schema.indexOf("CREATE TABLE apm." + name);
            client.execute(schema.substring(start, schema.indexOf(';', start)).replace("apm." + name, name));
            if (!name.endsWith("detail")) client.execute("ALTER TABLE " + name + " ADD COLUMN process_id String DEFAULT ''");
            client.execute("SYSTEM STOP TTL MERGES " + name);
        }
        client.execute(Files.readString(Path.of("src/main/resources/db/clickhouse/019_jank_summary.sql"))
                .replace("apm.apm_jank_event", "apm_jank_event"));
        // 复用固定集，将时间平移到昨天。
        var mapper = CrashTestSupport.objectMapper();
        // 固定样本。
        var batch = mapper.readValue(getClass().getResourceAsStream("/fixtures/jank-dataset.json"),
                com.shanshui.apmserver.ingest.api.EventBatchRequest.class);
        // 模拟旧版未写摘要。
        var rows = batch.events().stream().filter(e -> e.jank() != null).map(e -> JankTestSupport.storedEvent(APP, e))
                .<JankStoredSignal>map(e -> {
                    // 调整时间以避开真实 TTL。
                    var data = mapper.valueToTree(e.metadata()).deepCopy();
                    ((tools.jackson.databind.node.ObjectNode) data).put("occurredAt", FROM);
                    return new JankEvent(mapper.treeToValue(data, com.shanshui.apmserver.telemetry.api.EventMetadata.class),
                            e.fingerprint(), e.fingerprintVersion(), "raw_only", e.payload(), e.analysis());
                }).toList();
        // 使用生产仓储两次写入同一批。
        var store = new ClickHouseJankEventRepository(client, mapper, new MicrometerTelemetryMetrics(new SimpleMeterRegistry()));
        assertEquals(3, store.append(APP, rows).accepted());
        assertEquals(0, store.append(APP, rows).accepted());
        // 额外缺详情、错误散列、过期样本。
        client.execute("INSERT INTO apm_jank_event SELECT * REPLACE('missing' AS event_id) FROM apm_jank_event FINAL LIMIT 1");
        for (String table : List.of("apm_jank_event","apm_jank_detail")) {
            client.execute("INSERT INTO " + table + " SELECT * REPLACE('wrong' AS event_id,'wrong' AS fingerprint) FROM "
                    + "(SELECT * FROM " + table + " FINAL ORDER BY event_id LIMIT 1)");
        }
        client.execute("INSERT INTO apm_jank_event SELECT * REPLACE('expired' AS event_id,event_time-INTERVAL 29 DAY AS event_time) FROM apm_jank_event FINAL LIMIT 1");
        // 旧读取投影也用于回退验证。
        String old = "SELECT count(),uniqExact(fingerprint),uniqExact(session_id),uniqExact(anonymous_device_id),"
                + "quantilesExact(0.5,0.9,0.99)(message_duration_ns),groupBitXor(cityHash64(event_id,received_time,event_time,fingerprint)) FROM apm_jank_event FINAL";
        // 变更前快照。
        String before = client.execute(old);
        assertEquals("6", client.execute("SELECT count() FROM apm_jank_event FINAL").trim());
        // 有界检查范围。
        var from = java.time.Instant.parse(FROM).minus(java.time.Duration.ofDays(29));
        // 窗口结束。
        var to = java.time.Instant.parse(TO);
        // 正常维护工具。
        var job = new JankBackfill(client);
        assertEquals(3, job.run(APP, from, to, 2, false));
        // 在第二次写入前模拟中断。
        var broken = new JankBackfill(new ClickHouseHttpClient(config) {
            /** 已发送的批数。 */
            int calls;
            /** 注入故障。 */
            @Override public String execute(String sql) {
                if (sql.startsWith("ALTER") && ++calls == 2) throw new IllegalStateException();
                return super.execute(sql);
            }
        });
        assertThrows(IllegalStateException.class, () -> broken.run(APP, from, to, 1, true));
        assertEquals(2, job.run(APP, from, to, 2, true));
        assertEquals(0, job.run(APP, from, to, 2, true));
        assertEquals(before, client.execute(old));
        assertEquals("3", client.execute("SELECT count() FROM apm_jank_event FINAL WHERE summary!=''").trim());
        assertTrue(client.execute("SHOW CREATE TABLE apm_jank_event").contains("TTL event_time"));
    }
}
