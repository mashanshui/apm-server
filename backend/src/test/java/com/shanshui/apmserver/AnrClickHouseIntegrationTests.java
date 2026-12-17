package com.shanshui.apmserver;

import com.shanshui.apmserver.anr.api.AnrPayload;
import com.shanshui.apmserver.anr.internal.application.AnrQueryService;
import com.shanshui.apmserver.anr.internal.domain.AnrEvent;
import com.shanshui.apmserver.anr.internal.persistence.AnrBackfill;
import com.shanshui.apmserver.anr.internal.persistence.ClickHouseAnrRepository;
import com.shanshui.apmserver.anr.internal.persistence.ClickHouseAnrSymbolicationStore;
import com.shanshui.apmserver.anr.internal.persistence.InMemoryAnrRepository;
import com.shanshui.apmserver.anr.internal.persistence.InMemoryAnrSymbolicationStore;
import com.shanshui.apmserver.platform.api.ClickHouseHttpClient;
import com.shanshui.apmserver.platform.api.ClickHouseProperties;
import com.shanshui.apmserver.platform.api.EventStoreUnavailableException;
import com.shanshui.apmserver.platform.api.QueryBudget;
import com.shanshui.apmserver.platform.api.QueryProperties;
import com.shanshui.apmserver.platform.api.QueryValidationException;
import com.shanshui.apmserver.platform.api.StorageProperties;
import com.shanshui.apmserver.telemetry.api.EventMetadata;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 使用隔离的真实 ClickHouse 验证 ANR 写入及确认丢失恢复。 */
@Testcontainers
class AnrClickHouseIntegrationTests {
    /** 测试专用 ClickHouse，不访问已有业务数据。 */
    @Container
    private static final GenericContainer<?> CLICKHOUSE = new GenericContainer<>("clickhouse/clickhouse-server:26.7.3.19")
            .withEnv("CLICKHOUSE_USER", "apm_test")
            .withEnv("CLICKHOUSE_PASSWORD", "apm_test_password")
            .withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1")
            .withExposedPorts(8123);

    /** 并发重复、跨应用和写入响应丢失均固定首次内容。 */
    @Test
    void confirmsWritesAndRecoversAfterLostAcknowledgement() throws Exception {
        var properties = new ClickHouseProperties();
        properties.setUrl("http://" + CLICKHOUSE.getHost() + ":" + CLICKHOUSE.getMappedPort(8123));
        properties.setDatabase("default");
        properties.setUsername("apm_test");
        properties.setPassword("apm_test_password");
        var client = new RecordingClient(properties);
        client.execute("CREATE DATABASE IF NOT EXISTS apm");
        String ddl;
        try (var stream = getClass().getResourceAsStream("/db/clickhouse/013_anr_events.sql")) {
            ddl = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        client.execute(ddl);
        try (var stream = getClass().getResourceAsStream("/db/clickhouse/014_anr_symbolication_state.sql")) {
            client.execute(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
        // 新库及重复升级均需幂等。
        for (String name : List.of("014_anr_symbolication_state.sql", "017_anr_groups.sql", "017_anr_groups.sql")) {
            try (var stream = getClass().getResourceAsStream("/db/clickhouse/" + name)) {
                for (String sql : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!sql.isBlank()) client.execute(sql);
                }
            }
        }
        properties.setDatabase("apm");
        var repository = new ClickHouseAnrRepository(client, new ObjectMapper());
        UUID appId = UUID.randomUUID();
        // 旧库同一分区两行，第二行模拟恢复写入后旧版新增的事件。
        var old = event(appId, "legacy", "at app.Main.run(A:1)");
        repository.append(old);
        // 实际哈希分区。
        int part = Integer.parseInt(client.execute("SELECT _partition_id FROM apm_anr_events LIMIT 1").trim());
        client.execute("ALTER TABLE apm_anr_events UPDATE fingerprint='' WHERE event_id='legacy' SETTINGS mutations_sync=1");
        for (String fault : List.of("missing", "mismatch")) {
            // 注入暂存丢行与设备摘要错误。
            var faulty = new ClickHouseHttpClient(properties) {
                /** 截获暂存写入，保留原表不变。 */
                @Override public String execute(String sql, String body) {
                    if (sql.startsWith("INSERT INTO apm_anr_events_stage")) {
                        if (fault.equals("missing")) return "";
                        body = body.replace("\"device\"", "\"changed\"");
                    }
                    return super.execute(sql, body);
                }
            };
            assertThatThrownBy(() -> new AnrBackfill(faulty).run(part, part))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(client.execute("SELECT countIf(fingerprint='') FROM apm_anr_events FINAL").trim()).isEqualTo("1");
        }
        // 从失败分区恢复，回退版本仍能读取原文，再次升级不覆盖新增事实。
        var job = new AnrBackfill(client);
        job.run(part, part);
        assertThat(repository.find(appId, "legacy").orElseThrow().payload()).isEqualTo(old.payload());
        assertThat(client.execute("SELECT fingerprint FROM apm_anr_events FINAL").trim()).isEqualTo(old.baseGroup().fingerprint());
        // 同分区新身份。
        String next = client.execute("SELECT toString(number) FROM numbers(10000) WHERE cityHash64(toUUID('" + appId
                + "'),toString(number))%32=" + part + " LIMIT 1").trim();
        repository.append(event(appId, next, "app.Main.run(X:5)"));
        job.run(part, part);
        assertThat(client.execute("SELECT count(),uniqExact(fingerprint),uniqExact(anonymous_device_id) FROM apm_anr_events FINAL").trim())
                .isEqualTo("2\t1\t1");
        repository.append(event(appId, "empty-a", null));
        repository.append(event(appId, "empty-b", null));
        repository.append(event(appId, "empty-a", "at demo.A.go(X:1)"));
        assertThat(client.execute("SELECT uniqExact(fingerprint) FROM apm_anr_events FINAL WHERE fingerprint_version='anr-single-v1'").trim()).isEqualTo("2");
        var initial = eventWithTimeline(appId, "shared-id", "first", "first-handler");
        try (var executor = Executors.newFixedThreadPool(8)) {
            var calls = IntStream.range(0, 16)
                    .mapToObj(index -> executor.submit(() -> repository.append(initial))).toList();
            int accepted = 0;
            int duplicate = 0;
            for (var call : calls) {
                var result = call.get();
                accepted += result.accepted();
                duplicate += result.duplicate();
            }
            assertThat(accepted).isEqualTo(1);
            assertThat(duplicate).isEqualTo(15);
        }
        assertThat(repository.append(eventWithTimeline(appId, "shared-id", "changed", "changed-handler")).duplicate()).isEqualTo(1);
        assertThat(repository.find(appId, "shared-id").orElseThrow().payload().mainThreadStack()).isEqualTo("first");
        assertThat(repository.find(appId, "shared-id").orElseThrow().payload().dispatchTimeline()
                .path("running").path("handler").asText()).isEqualTo("first-handler");
        UUID otherApp = UUID.randomUUID();
        assertThat(repository.append(event(otherApp, "shared-id", "other")).accepted()).isEqualTo(1);
        assertThat(repository.find(otherApp, "shared-id").orElseThrow().payload().mainThreadStack()).isEqualTo("other");
        assertThat(repository.find(otherApp, "shared-id").orElseThrow().payload().dispatchTimeline()).isNull();

        // 模拟服务端已写入而 HTTP 应答在数据库与服务之间丢失。
        var loseResponse = new AtomicBoolean(true);
        var faultyClient = new ClickHouseHttpClient(properties) {
            /** 首次写入后丢失响应，其他请求直接转发。 */
            @Override
            public String execute(String query, String body) {
                String result = super.execute(query, body);
                if (query.startsWith("INSERT INTO apm_anr_events") && loseResponse.getAndSet(false)) {
                    throw new EventStoreUnavailableException();
                }
                return result;
            }
        };
        var uncertain = new ClickHouseAnrRepository(faultyClient, new ObjectMapper());
        var pending = event(appId, "lost-response", "retained");
        assertThatThrownBy(() -> uncertain.append(pending)).isInstanceOf(EventStoreUnavailableException.class);
        assertThat(repository.append(pending).duplicate()).isEqualTo(1);
        assertThat(repository.find(appId, "lost-response").orElseThrow().payload().mainThreadStack()).isEqualTo("retained");
        assertThat(client.execute("SELECT count() FROM apm_anr_events FINAL WHERE app_id='" + appId
                + "' AND event_id='lost-response'").trim()).isEqualTo("1");

        // 写入前失败不能产生确认，故障恢复后原事件仍可首次写入。
        var failBeforeWrite = new AtomicBoolean(true);
        var unavailableClient = new ClickHouseHttpClient(properties) {
            /** 首次写入前模拟数据库暂时不可用。 */
            @Override
            public String execute(String query, String body) {
                if (query.startsWith("INSERT INTO apm_anr_events") && failBeforeWrite.getAndSet(false)) {
                    throw new EventStoreUnavailableException();
                }
                return super.execute(query, body);
            }
        };
        var unavailable = new ClickHouseAnrRepository(unavailableClient, new ObjectMapper());
        var retry = event(appId, "failed-before-write", "original");
        assertThatThrownBy(() -> unavailable.append(retry)).isInstanceOf(EventStoreUnavailableException.class);
        assertThat(repository.append(retry).accepted()).isEqualTo(1);
        assertThat(repository.find(appId, "failed-before-write").orElseThrow().payload().mainThreadStack()).isEqualTo("original");

        // 同时间事件和半开时间边界在数据库中完成筛选与分页。
        UUID queryApp = UUID.randomUUID();
        Instant base = Instant.now().truncatedTo(ChronoUnit.MILLIS).minusSeconds(10);
        repository.append(eventAt(queryApp, "a", base, "1", "message_timeout", "device-1"));
        repository.append(eventAt(queryApp, "b", base, "1", "message_timeout", "device-1"));
        repository.append(eventAt(queryApp, "c", base.plusMillis(1), "2", "process_error_state", "device-2"));
        repository.append(eventAt(queryApp, "outside", base.plusSeconds(1), "1", "message_timeout", "device-3"));
        repository.append(eventAt(queryApp, "historical", base.minusSeconds(5), "1", "message_timeout", "device-4"));
        // 人为构造跨数据 part 的后到重复，不能让时间筛选先于首次内容去重。
        client.execute("INSERT INTO apm_anr_events (app_id,event_id,event_time,received_time,first_seen_version,app_version,version_code,device_model,source,anonymous_device_id,metadata_json,payload_json) SELECT app_id,event_id,event_time + INTERVAL 5 SECOND,received_time,"
                + "first_seen_version - 1,app_version,version_code,device_model,source,anonymous_device_id,metadata_json,payload_json "
                + "FROM apm_anr_events FINAL WHERE app_id='" + queryApp + "' AND event_id='historical'");
        var query = new AnrQueryService(repository, new QueryProperties(), new ObjectMapper(),
                new ClickHouseAnrSymbolicationStore(client, new ObjectMapper(), new QueryProperties()));
        String from = base.toString();
        String to = base.plusSeconds(1).toString();
        var overview = query.overview(queryApp, from, to, null, null);
        assertThat(overview.eventCount()).isEqualTo(3);
        assertThat(overview.deviceCount()).isEqualTo(2);
        assertThat(query.overview(queryApp, from, to, "1", "message_timeout").eventCount()).isEqualTo(2);
        var page = query.events(queryApp, from, to, "1", "message_timeout", 1, null, null);
        assertThat(page.events()).extracting(item -> item.eventId()).containsExactly("b");
        assertThat(query.events(queryApp, null, null, "1", "message_timeout", 1, page.nextCursor(), null).events())
                .extracting(item -> item.eventId()).containsExactly("a");
        assertThatThrownBy(() -> query.events(queryApp, from, to, "2", "message_timeout", 1, page.nextCursor(), null))
                .isInstanceOf(QueryValidationException.class);
        assertThatThrownBy(() -> query.events(UUID.randomUUID(), from, to, "1", "message_timeout", 1, page.nextCursor(), null))
                .isInstanceOf(QueryValidationException.class);
        assertThat(query.event(queryApp, "a").anr().mainThreadStack()).isEqualTo("stack-a");
        comparePages(repository, query, base);
        assertThat(client.overview).doesNotContain("payload_json", "metadata_json");
        assertThat(client.list).doesNotContain("payload_json", "metadata_json");
    }

    /** 在真实库与内存之间逐页比较六种顺序、跨桶设备和空结果。 */
    private void comparePages(ClickHouseAnrRepository repository, AnrQueryService query, Instant base) {
        // 独立对照应用及内存仓库。
        UUID app = UUID.randomUUID();
        var memory = new InMemoryAnrRepository(
                new StorageProperties(),
                new InMemoryAnrSymbolicationStore());
        for (int i = 0; i < 126; i++) {
            // 独立栈和共享设备，每两个问题使用同一时间。
            var row = eventAt(app, "item-" + i, base.minusSeconds(i / 2 * 120L), "1", "message_timeout", "d" + (i % 5));
            repository.append(row);
            memory.append(row);
        }
        // 左闭右开，排除 base 的两条。
        var filter = query.filter(app, base.minusSeconds(8000).toString(), base.toString(), null, null,
                null, null, null, null, null, null);
        assertThat(repository.overview(filter).eventCount()).isEqualTo(124);
        assertThat(repository.trend(filter)).containsExactlyInAnyOrderElementsOf(memory.trend(filter));
        filter = query.filter(app, base.minusSeconds(300000).toString(), base.plusMillis(1).toString(), null, null,
                null, null, null, null, null, null);
        assertThat(query.trend(filter).granularity()).isEqualTo("day");
        assertThat(repository.overview(filter).deviceCount()).isEqualTo(5);
        for (String sort : List.of("eventCount", "affectedDeviceCount", "lastSeenAt")) {
            for (boolean asc : new boolean[]{false, true}) {
                for (int page = 1; page <= 8; page++) {
                    // 最后一页 6 个，越界为空且仍有分母。
                    var actual = repository.issues(filter, page, sort, asc);
                    assertThat(actual).isEqualTo(memory.issues(filter, page, sort, asc));
                    assertThat(actual.issues()).hasSize(page < 7 ? 20 : page == 7 ? 6 : 0);
                }
            }
        }
        // 空窗口。
        var empty = query.filter(app, base.plusSeconds(1).toString(), base.plusSeconds(2).toString(),
                null, null, null, null, null, null, null, null);
        assertThat(query.trend(empty).points()).isEmpty();
        assertThat(repository.issues(empty, 1, "eventCount", true).issueCount()).isZero();
    }

    /** 构造带执行中消息的事件，用于核对 JSON 往返和首次写入。 */
    private AnrEvent eventWithTimeline(UUID appId, String id, String stack, String handler) {
        var original = event(appId, id, stack);
        var timeline = new ObjectMapper().readTree("""
                {"status":"ok","reasons":[],"truncated":false,"capturedAt":1234,"history":[],
                 "running":{"type":"running","startOffsetUs":-200000,"wallTimeUs":200000,"count":1}}
                """);
        ((ObjectNode) timeline.path("running")).put("handler", handler);
        var payload = original.payload();
        return new AnrEvent(original.metadata(), new AnrPayload(payload.source(), payload.mainThreadStack(),
                payload.mainThreadStackTruncated(), payload.message(), payload.messageWhenMillis(), payload.foreground(),
                payload.cgroup(), payload.anrInfo(), payload.trace(), payload.diagnostics(), timeline));
    }

    /** 记录受限查询以验证摘要 SQL 不读取正文。 */
    private static final class RecordingClient extends ClickHouseHttpClient {
        /** 最近一次概览 SQL。 */ private String overview;
        /** 最近一次列表 SQL。 */ private String list;

        /** 使用隔离数据库配置。 */
        private RecordingClient(ClickHouseProperties properties) { super(properties); }

        /** 记录摘要查询后继续执行实际 ClickHouse 请求。 */
        @Override
        public String executeQuery(String sql, QueryBudget budget) {
            if (sql.startsWith("SELECT count() AS event_count")) overview = sql;
            if (sql.startsWith("SELECT event_id, event_time")) list = sql;
            return super.executeQuery(sql, budget);
        }
    }

    /** 生成保留期内的合成事件。 */
    private AnrEvent event(UUID appId, String id, String stack) {
        Instant now = Instant.now();
        var metadata = new EventMetadata(appId, "com.example.app", id, "anr", now, now, 2,
                "session", "11111111-1111-4111-8111-111111111111", "device", "1", 1,
                "build", "test", "test", "35", "synthetic", null, Map.of(), Map.of());
        return new AnrEvent(metadata, new AnrPayload("message_timeout", stack, false, null, null,
                true, null, null, null, null));
    }

    /** 生成可控制发生时间、筛选和设备的合成事件。 */
    private AnrEvent eventAt(UUID appId, String id, Instant occurredAt, String version, String source, String device) {
        var metadata = new EventMetadata(appId, "com.example.app", id, "anr", occurredAt, Instant.now(), 2,
                "session", "11111111-1111-4111-8111-111111111111", device, version, 1,
                "build", "test", "test", "35", "synthetic", null, Map.of(), Map.of());
        return new AnrEvent(metadata, new AnrPayload(source, "stack-" + id, false, null, null,
                true, null, null, null, null));
    }
}
