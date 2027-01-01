package com.shanshui.apmserver;

import com.shanshui.apmserver.crash.internal.domain.CrashFact;
import com.shanshui.apmserver.crash.internal.domain.CrashState;
import com.shanshui.apmserver.crash.internal.persistence.ClickHouseCrashStateStore;
import com.shanshui.apmserver.platform.api.ClickHouseHttpClient;
import com.shanshui.apmserver.platform.api.ClickHouseProperties;
import com.shanshui.apmserver.platform.api.QueryProperties;
import com.shanshui.apmserver.telemetry.api.EventMetadata;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 真实隔离 ClickHouse 核验最新状态、两侧持久化与旧数据集隔离。 */
@Testcontainers(disabledWithoutDocker = true)
class BackgroundCrashClickHouseTests {
    /** 临时服务只使用安全合成账号。 */
    @Container
    private static final GenericContainer<?> CLICKHOUSE = new GenericContainer<>("clickhouse/clickhouse-server:26.7.3.19")
            .withEnv("CLICKHOUSE_USER", "test").withEnv("CLICKHOUSE_PASSWORD", "test-only")
            .withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1").withExposedPorts(8123);

    /** 重试不能回退状态；迟到失败低版本不能覆盖成功。 */
    @Test
    void keepsOneLogicalResultAndSelectsLatestBeforeFiltering() throws Exception {
        // 专用容器数据库，不执行旧初始化脚本，不连接开发库。
        ClickHouseProperties properties = new ClickHouseProperties();
        properties.setUrl("http://" + CLICKHOUSE.getHost() + ":" + CLICKHOUSE.getMappedPort(8123));
        properties.setDatabase("default");
        properties.setUsername("test");
        properties.setPassword("test-only");
        ClickHouseHttpClient client = new ClickHouseHttpClient(properties);
        // 直接执行实际版本化 DDL，确认迁移可重复且不依赖旧结构。
        String ddl = new String(getClass().getResourceAsStream("/db/clickhouse/008_background_crash_symbolication.sql")
                .readAllBytes(), StandardCharsets.UTF_8);
        for (String statement : ddl.split(";")) if (!statement.isBlank()) client.execute(statement);
        for (String statement : ddl.split(";")) if (!statement.isBlank()) client.execute(statement);
        String factTtl = ttl(client, "apm_crash_fact");
        String stateTtl = ttl(client, "apm_crash_state");
        // 先保存无诊断的旧事实，再执行新迁移两次，验证默认空值和幂等。
        client.execute("INSERT INTO apm.apm_crash_fact(app_id,event_id,event_type,package_name,build_id,event_time,received_time,schema_version,crash_kind,crash_fatal) VALUES ('11111111-1111-4111-8111-111111111111','migration-old','app_start','com.example','build',now64(3),now64(3),2,'',0)");
        client.execute("INSERT INTO apm.apm_crash_state(app_id,event_id,build_id,event_time,state_version,symbolication_status,symbolication_reason,stack_format,stack_payload,exception_type,fingerprint,fingerprint_version,grouping_kind) VALUES ('11111111-1111-4111-8111-111111111111','migration-old','build',now64(3),0,'pending','awaiting_processing','raw_chain','{}','X','fp','tmp-v1','temporary')");
        String diagnosticsDdl = new String(getClass().getResourceAsStream("/db/clickhouse/010_crash_diagnostics.sql")
                .readAllBytes(), StandardCharsets.UTF_8);
        for (String statement : diagnosticsDdl.split(";")) if (!statement.isBlank()) client.execute(statement);
        for (String statement : diagnosticsDdl.split(";")) if (!statement.isBlank()) client.execute(statement);
        // 在已有事实和状态上增量扩展约束，重复执行不能更改数据或 TTL。
        String nativeDdl = new String(getClass().getResourceAsStream("/db/clickhouse/011_native_crash_state.sql")
                .readAllBytes(), StandardCharsets.UTF_8);
        for (String statement : nativeDdl.split(";")) if (!statement.isBlank()) client.execute(statement);
        for (String statement : nativeDdl.split(";")) if (!statement.isBlank()) client.execute(statement);
        // 历史原始 Native 无需重传即可进入初次候选，迁移不能改变指纹或捕获摘要。
        client.execute("INSERT INTO apm.apm_crash_state(app_id,event_id,build_id,event_time,state_version,symbolication_status,symbolication_reason,stack_format,stack_payload,fingerprint,fingerprint_version,grouping_kind,capture_sha256) VALUES ('11111111-1111-4111-8111-111111111111','native-before-012','build',now64(3),0,'pending','native_symbolication_deferred','raw_native','{}','native-original','native-tmp-v1','temporary',repeat('a',64))");
        String stateBefore = client.execute("SELECT count() AS n,any(fingerprint) AS fp,any(capture_sha256) AS sha FROM apm.apm_crash_state WHERE event_id='native-before-012' FORMAT JSONEachRow");
        String symbolicationDdl = new String(getClass().getResourceAsStream("/db/clickhouse/012_native_symbolication_state.sql")
                .readAllBytes(), StandardCharsets.UTF_8);
        for (String statement : symbolicationDdl.split(";")) if (!statement.isBlank()) client.execute(statement);
        for (String statement : symbolicationDdl.split(";")) if (!statement.isBlank()) client.execute(statement);
        assertEquals(stateBefore, client.execute("SELECT count() AS n,any(fingerprint) AS fp,any(capture_sha256) AS sha FROM apm.apm_crash_state WHERE event_id='native-before-012' FORMAT JSONEachRow"));
        assertEquals(1, new ObjectMapper().readTree(client.execute("SELECT native_work_remaining AS value FROM apm.apm_crash_state WHERE event_id='native-before-012' FORMAT JSONEachRow")).path("value").asInt());
        assertEquals(0, new ObjectMapper().readTree(client.execute("SELECT native_work_remaining AS value FROM apm.apm_crash_state WHERE event_id='migration-old' FORMAT JSONEachRow")).path("value").asInt());
        // 三态 Native 均保持 temporary，成功不允许顶层单份 SO 来源。
        for (String status : java.util.List.of("pending", "failed", "symbolicated")) {
            client.execute("INSERT INTO apm.apm_crash_state(app_id,event_id,build_id,event_time,state_version,symbolication_status,symbolication_reason,stack_format,stack_payload,fingerprint,fingerprint_version,grouping_kind,processed_at,native_work_remaining) VALUES ('11111111-1111-4111-8111-111111111111','native-012-" + status + "','build',now64(3),1,'" + status + "','test','native_stack','{}','native-original','native-tmp-v1','temporary',now64(3),1)");
        }
        assertThrows(RuntimeException.class, () -> client.execute("INSERT INTO apm.apm_crash_state(app_id,event_id,build_id,event_time,state_version,symbolication_status,stack_format,stack_payload,fingerprint,fingerprint_version,grouping_kind) VALUES ('11111111-1111-4111-8111-111111111111','bad-jvm-012','build',now64(3),1,'symbolicated','retrace_text','{}','fp','v1','resolved')"));
        assertThrows(RuntimeException.class, () -> client.execute("INSERT INTO apm.apm_crash_state(app_id,event_id,build_id,event_time,state_version,symbolication_status,stack_format,stack_payload,fingerprint,fingerprint_version,grouping_kind,processed_at,symbol_id) VALUES ('11111111-1111-4111-8111-111111111111','bad-native-012','build',now64(3),1,'symbolicated','native_stack','{}','fp','native-tmp-v1','temporary',now64(3),'22222222-2222-4222-8222-222222222222')"));
        assertThrows(RuntimeException.class, () -> client.execute("INSERT INTO apm.apm_crash_state(app_id,event_id,build_id,event_time,state_version,symbolication_status,stack_format,stack_payload,fingerprint,fingerprint_version,grouping_kind,native_work_remaining) VALUES ('11111111-1111-4111-8111-111111111111','bad-work-012','build',now64(3),1,'pending','raw_chain','{}','fp','tmp-v1','temporary',1)"));
        client.execute("ALTER TABLE apm.apm_crash_state DELETE WHERE event_id='native-before-012' OR startsWith(event_id,'native-012-') SETTINGS mutations_sync=2");
        var historical = new ObjectMapper().readTree(client.execute("SELECT diagnostics_payload,capture_sha256 FROM apm.apm_crash_fact WHERE event_id='migration-old' FORMAT JSONEachRow"));
        assertEquals("", historical.path("diagnostics_payload").asText());
        assertEquals("", historical.path("capture_sha256").asText());
        var historicalState = new ObjectMapper().readTree(client.execute("SELECT thread_stacks_payload,capture_sha256 FROM apm.apm_crash_state WHERE event_id='migration-old' FORMAT JSONEachRow"));
        assertEquals("", historicalState.path("thread_stacks_payload").asText());
        assertEquals("", historicalState.path("capture_sha256").asText());
        assertEquals(factTtl, ttl(client, "apm_crash_fact"));
        assertEquals(stateTtl, ttl(client, "apm_crash_state"));
        client.execute("ALTER TABLE apm.apm_crash_fact DELETE WHERE event_id='migration-old' SETTINGS mutations_sync=2");
        client.execute("ALTER TABLE apm.apm_crash_state DELETE WHERE event_id='migration-old' SETTINGS mutations_sync=2");
        properties.setDatabase("apm");
        ClickHouseCrashStateStore store = new ClickHouseCrashStateStore(client, new ObjectMapper(), new QueryProperties());
        assertThrows(RuntimeException.class, store::requireCurrentSchema);
        // 旧表首次升级和重复部署使用同一脚本。
        String rawDdl = new String(getClass().getResourceAsStream("/db/clickhouse/022_crash_raw_stacks.sql")
                .readAllBytes(), StandardCharsets.UTF_8).replace(";", "");
        client.execute(rawDdl);
        client.execute(rawDdl);
        store.requireCurrentSchema();
        UUID app = UUID.randomUUID();
        UUID symbol = UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant occurred = now.minusSeconds(3600);
        EventMetadata metadata = new EventMetadata(app, "com.example.test", "event", "crash", occurred,
                now, 2, "session", "11111111-1111-4111-8111-111111111111", "device", "1", 1,
                "build", "production", "official", "16", "test", "wifi", Map.of(), Map.of());
        CrashState pending = state(app, "event", occurred, 0, "pending", null, null, now);
        // 单侧已写只有孤立状态，不得被详情或后台读取。
        store.publish(pending);
        assertTrue(store.current(app, "event").isEmpty());
        assertTrue(store.candidates(app, "build", symbol, 1, now.minusSeconds(86400), now, 100).isEmpty());
        assertTrue(store.accept(new CrashFact(metadata, "jvm", true), pending));
        assertFalse(store.accept(new CrashFact(metadata, "jvm", true), pending));
        assertEquals(pending, store.current(app, "event").orElseThrow());
        assertEquals(1, store.candidates(app, "build", symbol, 1, now.minusSeconds(86400), now, 100).size());
        // 新版第一阶段只取轻量身份，版本先于 LIMIT，第二阶段只读明确身份。
        var page = store.candidatePage(app, "1", now.minusSeconds(86400), now, null, null, 100);
        assertEquals(1, page.size());
        assertEquals("event", page.getFirst().eventId());
        assertTrue(store.candidatePage(app, "2", now.minusSeconds(86400), now, null, null, 100).isEmpty());
        assertTrue(store.candidatePage(app, "1", now.minusSeconds(86400), now, occurred, "event", 100).isEmpty());
        assertEquals(1, store.payloads(app, "1", page).size());
        assertTrue(store.payloads(app, "2", page).isEmpty());
        CrashState success = state(app, "event", occurred, 5, "symbolicated", symbol, null, now);
        store.publish(success);
        store.publish(success);
        store.publish(state(app, "event", occurred, 4, "failed", symbol, now.plusSeconds(3600), now));
        assertFalse(store.accept(new CrashFact(metadata, "jvm", true), pending));
        assertEquals(success, store.current(app, "event").orElseThrow());
        assertTrue(store.candidates(app, "build", symbol, 1, now.minusSeconds(86400), now, 100).isEmpty());
        assertTrue(store.current(UUID.randomUUID(), "event").isEmpty());
        assertEquals(1, new ObjectMapper().readTree(client.execute("SELECT count() AS n FROM apm_crash_fact FINAL FORMAT JSONEachRow")).path("n").asInt());
        // Native 共享构建时按原始状态保存，不进入 JVM mapping 候选。
        EventMetadata nativeMetadata = new EventMetadata(app, metadata.packageName(), "native-event", "crash", occurred,
                now, 2, "session", metadata.processId(), "device", "1", 1, "build", "production", "official",
                "16", "test", "wifi", Map.of(), Map.of());
        CrashState nativeState = new CrashState(app, "native-event", "build", occurred, 0, "pending",
                "native_symbolication_deferred", "raw_native", "{\"abi\":\"arm64-v8a\"}", "SIGSEGV", "native-fp",
                "native-tmp-v1", "temporary", null, null, null, null, null, "a".repeat(64), "{}");
        CrashFact nativeFact = new CrashFact(nativeMetadata, "native", true, "{\"memory\":{}}", "a".repeat(64));
        assertTrue(store.accept(nativeFact, nativeState));
        assertFalse(store.accept(nativeFact, nativeState));
        assertEquals(nativeState, store.current(app, "native-event").orElseThrow());
        // Native 状态先落盘而事实缺失时，不同摘要不得与原状态拼接。
        EventMetadata orphanNativeMetadata = new EventMetadata(app, metadata.packageName(), "native-orphan", "crash", occurred,
                now, 2, "session", metadata.processId(), "device", "1", 1, "build", "production", "official",
                "16", "test", "wifi", Map.of(), Map.of());
        CrashState orphanNative = new CrashState(app, "native-orphan", "build", occurred, 0, "pending",
                "native_symbolication_deferred", "raw_native", "{}", "SIGSEGV", "native-fp", "native-tmp-v1",
                "temporary", null, null, null, null, null, "c".repeat(64), "{}");
        store.publish(orphanNative);
        CrashState otherNative = new CrashState(app, "native-orphan", "build", occurred, 0, "pending",
                "native_symbolication_deferred", "raw_native", "{}", "SIGSEGV", "native-fp", "native-tmp-v1",
                "temporary", null, null, null, null, null, "d".repeat(64), "{}");
        assertThrows(com.shanshui.apmserver.telemetry.api.EventValidationException.class, () -> store.accept(
                new CrashFact(orphanNativeMetadata, "native", true, "{}", "d".repeat(64)), otherNative));
        assertTrue(store.current(app, "native-orphan").isEmpty());
        assertTrue(store.accept(new CrashFact(orphanNativeMetadata, "native", true, "{}", "c".repeat(64)), orphanNative));
        assertEquals(orphanNative, store.current(app, "native-orphan").orElseThrow());
        assertTrue(store.candidates(app, "build", symbol, 1, now.minusSeconds(86400), now, 100).isEmpty());
        assertEquals(1, new ObjectMapper().readTree(client.execute("SELECT count() AS n FROM apm_crash_fact FINAL WHERE event_id='native-event' FORMAT JSONEachRow")).path("n").asInt());
        assertThrows(RuntimeException.class, () -> client.execute("INSERT INTO apm_crash_state(app_id,event_id,build_id,event_time,state_version,symbolication_status,symbolication_reason,stack_format,stack_payload,fingerprint,fingerprint_version,grouping_kind) VALUES ('" + app + "','invalid-native','build',now64(3),0,'failed','native_symbolication_deferred','raw_native','{}','fp','native-tmp-v1','temporary')"));
        CrashState changedNative = new CrashState(app, "native-event", "build", occurred, 0, "pending",
                "native_symbolication_deferred", "raw_native", "{\"abi\":\"x86_64\"}", "SIGSEGV", "native-fp",
                "native-tmp-v1", "temporary", null, null, null, null, null, "b".repeat(64), "{}");
        var nativeConflict = assertThrows(com.shanshui.apmserver.telemetry.api.EventValidationException.class,
                () -> store.accept(new CrashFact(nativeMetadata, "native", true, "{}", "b".repeat(64)), changedNative));
        assertEquals("CRASH_CONTENT_CONFLICT", nativeConflict.getIssues().getFirst().code());
        // 同一原始身份发布结构化 Native 状态后，重传不能重置结果或捕获摘要。
        var nativeMapper = new ObjectMapper();
        var nativeSource = new com.shanshui.apmserver.crash.api.NativeStack.Source("NATIVE_SO", UUID.randomUUID(), 1, "d".repeat(64));
        var nativeResolution = new com.shanshui.apmserver.crash.api.NativeStack.Resolution("symbolicated", null,
                List.of(new com.shanshui.apmserver.crash.api.NativeStack.Inline("function", "source.cc", 1, null)),
                nativeSource, nativeSource, now, null);
        var nativeFrame = new com.shanshui.apmserver.crash.api.NativeStack.Frame(0, "module", "0x11", null, null, nativeResolution);
        var structuredStack = new com.shanshui.apmserver.crash.api.NativeStack("arm64-v8a", 1, null, false, null, null,
                List.of(new com.shanshui.apmserver.crash.api.NativeCrash.Module("module", "lib.so", null, "arm64-v8a", "abcd")),
                new com.shanshui.apmserver.crash.api.NativeStack.Backtrace("ok", null, false, 1L, List.of(nativeFrame)), null);
        var structured = new CrashState(app, "native-event", "build", occurred, 1, "symbolicated", null,
                "native_stack", nativeMapper.writeValueAsString(structuredStack), "SIGSEGV", "native-fp", "native-tmp-v1",
                "temporary", null, null, null, now, null, "a".repeat(64), "", true);
        store.publish(structured);
        assertEquals(structured, store.current(app, "native-event").orElseThrow());
        // 主栈成功仍有辅助工作时，轻量候选不能按主栈成功状态排除。
        var nativePage = store.nativeCandidatePage(app, "1", now.minusSeconds(86400), now, null, null, 100);
        assertTrue(nativePage.stream().anyMatch(item -> item.eventId().equals("native-event") && item.status().equals("symbolicated")));
        var selectedNative = nativePage.stream().filter(item -> item.eventId().equals("native-event")).toList();
        assertEquals(structured, store.nativePayloads(app, "1", selectedNative).getFirst().state());
        assertTrue(store.nativePayloads(app, "other-version", selectedNative).isEmpty());
        assertTrue(store.nativeCandidatePage(app, "other-version", now.minusSeconds(86400), now, null, null, 100).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> store.nativeCandidatePage(app, "1", now.minusSeconds(86400), now, null, null, 101));
        // 独立应用的 101 条事件跨页，较早迟到事件在下一次轮转时重新可见。
        UUID pageApp = UUID.randomUUID();
        for (int index = 0; index < 101; index++) {
            Instant eventTime = now.minusSeconds(1800 - index);
            String eventId = "page-" + index;
            var pageMetadata = new EventMetadata(pageApp, "com.example.page", eventId, "crash", eventTime, now, 2,
                    "session", metadata.processId(), "device", "page-version", 1, "build", "production", "official", "16", "test", null, Map.of(), Map.of());
            var pageState = new CrashState(pageApp, eventId, "build", eventTime, 0, "pending", "native_symbolication_deferred",
                    "raw_native", "{}", "SIGSEGV", "fp", "native-tmp-v1", "temporary", null, null, null, null, null, "a".repeat(64), "");
            assertTrue(store.accept(new CrashFact(pageMetadata, "native", true, "", pageState.captureSha256()), pageState));
        }
        var firstNativePage = store.nativeCandidatePage(pageApp, "page-version", now.minusSeconds(86400), now, null, null, 100);
        assertEquals(100, firstNativePage.size());
        var lastFirst = firstNativePage.getLast();
        var secondNativePage = store.nativeCandidatePage(pageApp, "page-version", now.minusSeconds(86400), now,
                lastFirst.eventTime(), lastFirst.eventId(), 100);
        assertEquals(1, secondNativePage.size());
        Instant lateTime = now.minusSeconds(2000);
        var lateMetadata = new EventMetadata(pageApp, "com.example.page", "late", "crash", lateTime, now, 2,
                "session", metadata.processId(), "device", "page-version", 1, "build", "production", "official", "16", "test", null, Map.of(), Map.of());
        var lateState = new CrashState(pageApp, "late", "build", lateTime, 0, "pending", "native_symbolication_deferred",
                "raw_native", "{}", "SIGSEGV", "fp", "native-tmp-v1", "temporary", null, null, null, null, null, "b".repeat(64), "");
        assertTrue(store.accept(new CrashFact(lateMetadata, "native", true, "", lateState.captureSha256()), lateState));
        var lastSecond = secondNativePage.getLast();
        assertTrue(store.nativeCandidatePage(pageApp, "page-version", now.minusSeconds(86400), now,
                lastSecond.eventTime(), lastSecond.eventId(), 100).isEmpty());
        assertEquals("late", store.nativeCandidatePage(pageApp, "page-version", now.minusSeconds(86400), now, null, null, 100).getFirst().eventId());
        assertFalse(store.accept(nativeFact, nativeState));
        assertEquals(structured, store.current(app, "native-event").orElseThrow());
        client.execute("ALTER TABLE apm_crash_state DELETE WHERE event_id='native-event' SETTINGS mutations_sync=2");
        assertTrue(store.current(app, "native-event").isEmpty());
        assertFalse(store.accept(nativeFact, nativeState));
        assertEquals(nativeState, store.current(app, "native-event").orElseThrow());
        // 模拟事实存在而状态丢失；原 eventId 重试必须补齐另一侧后才确认重复。
        client.execute("ALTER TABLE apm_crash_state DELETE WHERE event_id='event' SETTINGS mutations_sync=2");
        assertTrue(store.current(app, "event").isEmpty());
        assertFalse(store.accept(new CrashFact(metadata, "jvm", true), pending));
        assertEquals(pending, store.current(app, "event").orElseThrow());
        store.publish(success);
        // 确定性失败在同一 mapping 下不空转，新身份可以恢复处理。
        CrashState failed = state(app, "failed-event", occurred, 6, "failed", symbol, null, now);
        EventMetadata failedMetadata = new EventMetadata(app, metadata.packageName(), "failed-event", "crash", occurred,
                now, 2, "session", metadata.processId(), "device", "1", 1,
                "build", "production", "official", "16", "test", "wifi", Map.of(), Map.of());
        store.accept(new CrashFact(failedMetadata, "jvm", true), state(app, "failed-event", occurred, 0, "pending", null, null, now));
        store.publish(failed);
        assertTrue(store.candidates(app, "build", symbol, 1, now.minusSeconds(86400), now, 100).isEmpty());
        assertEquals(1, store.candidates(app, "build", UUID.randomUUID(), 1, now.minusSeconds(86400), now, 100).size());
        // 仅轻量列投影的查询计划不能读取堆栈列。
        String plan = client.execute("EXPLAIN PLAN actions=1 SELECT event_id,fingerprint,grouping_kind FROM apm_crash_state FINAL WHERE app_id='" + app + "'");
        assertFalse(plan.contains("stack_payload"), plan);
        // 状态先写且事实未写时，不同诊断摘要不能与原状态拼接。
        EventMetadata partialMetadata = new EventMetadata(app, metadata.packageName(), "partial-diagnostics", "crash", occurred,
                now, 2, "session", metadata.processId(), "device", "1", 1, "digest-build", "production", "official",
                "16", "test", "wifi", Map.of(), Map.of());
        CrashState original = diagnosticState(partialMetadata, "a".repeat(64));
        store.publish(original);
        var conflict = assertThrows(com.shanshui.apmserver.telemetry.api.EventValidationException.class, () -> store.accept(
                new CrashFact(partialMetadata, "jvm", true, "{\"memory\":{}}", "b".repeat(64)),
                diagnosticState(partialMetadata, "b".repeat(64))));
        assertEquals("CRASH_CONTENT_CONFLICT", conflict.getIssues().getFirst().code());
        assertTrue(store.current(app, "partial-diagnostics").isEmpty());
        // 状态先写成功的重试也应补齐两列原始材料。
        var raw = new com.shanshui.apmserver.crash.internal.domain.RawStacks(original.stackPayload(),
                "[{\"javaId\":\"2\",\"frames\":[]}]");
        CrashFact originalFact = new CrashFact(partialMetadata, "jvm", true, "{\"memory\":{}}", "a".repeat(64), raw);
        assertTrue(store.accept(originalFact, original));
        assertFalse(store.accept(originalFact, original));
        // 确认重复上报后实际列值不变。
        var stored = new ObjectMapper().readTree(client.execute("SELECT raw_stack_payload,raw_thread_stacks_payload "
                + "FROM apm_crash_fact FINAL WHERE event_id='partial-diagnostics' FORMAT JSONEachRow"));
        assertEquals(raw.main(), stored.path("raw_stack_payload").asText());
        assertEquals(raw.threads(), stored.path("raw_thread_stacks_payload").asText());
        assertEquals(original, store.current(app, "partial-diagnostics").orElseThrow());
        // 原始状态仍是新三态；无法解析的状态在构造入口明确失败。
        assertThrows(IllegalArgumentException.class, () -> state(app, "bad", occurred, 1, "raw_only", null, null, now));
        // 缺少新结构必须明确失败，即便有旧表也不回退。
        client.execute("CREATE TABLE apm_crash_detail (event_id String) ENGINE=Memory");
        client.execute("INSERT INTO apm_crash_detail VALUES ('legacy')");
        assertTrue(store.current(app, "legacy").isEmpty());
        client.execute("DROP TABLE apm_crash_state");
        assertThrows(RuntimeException.class, () -> store.current(app, "event"));
        assertEquals(1, new ObjectMapper().readTree(client.execute("SELECT count() AS n FROM apm_crash_detail FORMAT JSONEachRow")).path("n").asInt());
    }

    /** 从实际建表语句提取 TTL，验证加列不会改变保留期。 */
    private String ttl(ClickHouseHttpClient client, String table) {
        String row = client.execute("SELECT create_table_query FROM system.tables WHERE database='apm' AND name='" + table + "' FORMAT JSONEachRow");
        String ddl = new ObjectMapper().readTree(row).path("create_table_query").asText();
        int start = ddl.lastIndexOf(" TTL ");
        int end = ddl.indexOf(" SETTINGS ", start);
        if (start < 0) throw new IllegalStateException("建表语句缺少 TTL");
        return ddl.substring(start, end < 0 ? ddl.length() : end);
    }

    /** 构造携带摘要和辅助线程材料的初始状态。 */
    private CrashState diagnosticState(EventMetadata metadata, String digest) {
        return new CrashState(metadata.appId(), metadata.eventId(), metadata.buildId(), metadata.occurredAt(), 0,
                "pending", "awaiting_processing", "raw_chain", "{}", "E", "fp", "tmp-v1", "temporary",
                null, null, null, null, null, digest, "[]");
    }

    /** 合成单份原始或还原状态，来源身份固定。 */
    private CrashState state(UUID app, String event, Instant time, long version, String status,
                              UUID symbol, Instant retry, Instant now) {
        // 成功只有还原文本，其他状态只有原始异常链。
        boolean success = "symbolicated".equals(status);
        return new CrashState(app, event, "build", time, version, status, success ? null : "waiting_mapping",
                success ? "retrace_text" : "raw_chain", success ? "java.lang.RuntimeException\n\tat com.example.Main.call(Main.java:1)" : "{\"kind\":\"jvm\",\"fatal\":true,\"throwableChain\":[]}",
                "java.lang.RuntimeException", success ? "resolved-fingerprint" : "temporary-fingerprint",
                success ? "resolved-v1" : "tmp-v1", success ? "resolved" : "temporary", symbol,
                symbol == null ? null : 1, symbol == null ? null : "a".repeat(64), symbol == null ? null : now, retry);
    }
}
