package com.shanshui.apmserver;

import com.shanshui.apmserver.identity.internal.persistence.AppMemberRepository;
import com.shanshui.apmserver.platform.api.ClickHouseHttpClient;
import com.shanshui.apmserver.platform.api.ClickHouseProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.assertj.core.api.Assertions.assertThat;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;

/** 接入真实 ClickHouse 的 HTTP 和应用权限联合测试。 */
@Testcontainers
@SpringBootTest(properties = {"apm.storage.mode=clickhouse", "apm.clickhouse.enabled=true"})
@AutoConfigureMockMvc
class AnrClickHouseHttpTests extends AppIngestApiTestSupport {
    /** 隔离数据库，不连接工作区已有服务。 */
    @Container
    private static final GenericContainer<?> DATABASE = new GenericContainer<>("clickhouse/clickhouse-server:26.7.3.19")
            .withEnv("CLICKHOUSE_USER", "test").withEnv("CLICKHOUSE_PASSWORD", "test-only")
            .withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1").withExposedPorts(8123);
    /** MVC 请求入口。 */
    @Autowired private MockMvc mvc;
    /** 隔离库中模拟旧报告的迁移。 */
    @Autowired private ClickHouseHttpClient storage;
    /** 复用当前部署的摘要配置。 */
    @Autowired private com.shanshui.apmserver.platform.api.AnalysisDeviceKey keys;
    /** 应用成员关系，用于撤销测试用户的查看权限。 */
    @Autowired private AppMemberRepository members;

    /** 启动上下文前初始化独立数据库和必要迁移。 */
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws Exception {
        var properties = new ClickHouseProperties();
        properties.setUrl("http://" + DATABASE.getHost() + ":" + DATABASE.getMappedPort(8123));
        properties.setUsername("test");
        properties.setPassword("test-only");
        properties.setDatabase("default");
        var client = new ClickHouseHttpClient(properties);
        for (String name : List.of("008_background_crash_symbolication.sql", "010_crash_diagnostics.sql",
                "011_native_crash_state.sql", "012_native_symbolication_state.sql", "022_crash_raw_stacks.sql", "013_anr_events.sql",
                "014_anr_symbolication_state.sql", "017_anr_groups.sql","018_health_observations.sql")) {
            executeMigration(client, name);
        }
        executeMigration(client, "006_memory_leak_reports.sql");
        // 此测试库仅初始化所需来源，执行 007 中报告对应的增量。
        client.execute("ALTER TABLE apm.apm_memory_report ADD COLUMN IF NOT EXISTS process_id String DEFAULT ''");
        registry.add("apm.clickhouse.url", properties::getUrl);
        registry.add("apm.clickhouse.database", () -> "apm");
        registry.add("apm.clickhouse.username", () -> "test");
        registry.add("apm.clickhouse.password", () -> "test-only");
    }

    /** 已存在数据库记录在成员权限撤销后不能被查询。 */
    @Test
    void enforcesAuthorizationAgainstPersistedEvents() throws Exception {
        resetAppCredential("com.example.app");
        String body = """
                {"requestId":"anr-http","events":[{"schemaVersion":2,"eventId":"http-anr","eventType":"anr",
                 "occurredAt":%d,"sessionId":"session","processId":"11111111-1111-4111-8111-111111111111",
                 "anonymousDeviceId":"device","packageName":"com.example.app","appVersion":"1","versionCode":1,
                 "buildId":"build","environment":"test","channel":"test","osVersion":"35","deviceModel":"synthetic",
                 "anr":{"source":"message_timeout","mainThreadStack":"a.b(Source.java:1)","mainThreadStackTruncated":false}}]}
                """.formatted(System.currentTimeMillis());
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1));
        /** 第二个事件携带可识别的调度快照，重复上报不能覆盖首次内容。 */
        String timeline = "{\"status\":\"ok\",\"reasons\":[],\"truncated\":false,\"capturedAt\":1234,\"history\":[],"
                + "\"running\":{\"type\":\"running\",\"startOffsetUs\":-200000,\"wallTimeUs\":200000,"
                + "\"count\":1,\"handler\":\"example.FirstHandler\"}}";
        String withTimeline = body.replace("http-anr", "http-anr-timeline")
                .replace("\"mainThreadStackTruncated\":false", "\"mainThreadStackTruncated\":false,\"dispatchTimeline\":" + timeline);
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON).content(withTimeline))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1));
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON)
                        .content(withTimeline.replace("FirstHandler", "ChangedHandler")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(1));
        MockHttpSession session = (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"test@example.com\",\"password\":\"Test-password-123!\"}"))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
        String base = "/api/v1/apps/" + appId() + "/anrs";
        mvc.perform(get(base + "/overview").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.eventCount").value(2));
        mvc.perform(get(base + "/events/http-anr").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.anr.mainThreadStack").value("a.b(Source.java:1)"));
        mvc.perform(get(base + "/events/http-anr-timeline").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.anr.dispatchTimeline.running.handler").value("example.FirstHandler"));
        mvc.perform(get(base + "/events").session(session)).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("FirstHandler"))));
        // 用真实上报验证用户分析会话授权和 ANR 元数据解析。
        String analysis = "/api/v1/apps/" + appId() + "/user-analysis/query";
        // 只选已安装的 ANR 来源。
        String filter = """
                {"view":"timeline","timeField":"occurredAt","from":%d,"to":%d,"types":["anr"],
                 "sessionId":"session"}
                """.formatted(System.currentTimeMillis()-60000,System.currentTimeMillis()+60000);
        mvc.perform(post(analysis).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(filter))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(analysis).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(filter))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].processId").value("11111111-1111-4111-8111-111111111111"))
                .andExpect(jsonPath("$.items[0].deviceId").value(not("device")));
        members.deleteAll();
        mvc.perform(post(analysis).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(filter))
                .andExpect(status().isNotFound());
        mvc.perform(get(base + "/overview").session(session)).andExpect(status().isNotFound());
        mvc.perform(get(base + "/events").session(session)).andExpect(status().isNotFound());
        mvc.perform(get(base + "/events/http-anr").session(session)).andExpect(status().isNotFound());
        mvc.perform(get(base + "/events/http-anr-timeline").session(session)).andExpect(status().isNotFound());
    }

    /** 在测试容器内按真实脚本顺序执行迁移。 */
    private static void executeMigration(ClickHouseHttpClient client, String name) throws Exception {
        try (var stream = AnrClickHouseHttpTests.class.getResourceAsStream("/db/clickhouse/" + name)) {
            for (String sql : new String(stream.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                if (!sql.isBlank()) client.execute(sql);
            }
        }
    }

    /** 同一设备的真实 Crash 和报告写入可关联，迁移后原样重试仍幂等。 */
    @Test
    void correlatesCrashWithMigratedReport() throws Exception {
        resetAppCredential("com.example.app");
        // 两个事件的发生时间保持固定，重试使用相同正文。
        long now = System.currentTimeMillis();
        // 合成 Java Crash。
        String batch = """
                {"requestId":"ua","events":[{"schemaVersion":2,"eventId":"ua-crash","eventType":"crash",
                "occurredAt":%d,"sessionId":"run","processId":"11111111-1111-4111-8111-111111111111",
                "anonymousDeviceId":"device","packageName":"com.example.app","appVersion":"1","versionCode":1,
                "buildId":"build","environment":"test","channel":"test","osVersion":"35","deviceModel":"synthetic",
                "crash":{"kind":"jvm","fatal":true,"throwableChain":[{"type":"java.lang.Error",
                "frames":[{"className":"A","methodName":"run"}]}]}}]}
                """.formatted(now);
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey())
                .contentType(MediaType.APPLICATION_JSON).content(batch))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1));
        // 启动 ID 两端保留空格，校验写入不会改动参与哈希的 metadata。
        String metadata = """
                {"schemaVersion":1,"eventId":"22222222-2222-4222-8222-222222222222","occurredAt":%d,
                "packageName":"com.example.app","appVersion":"1","versionCode":1,"anonymousDeviceId":"device",
                "sessionId":" run ","processId":"11111111-1111-4111-8111-111111111111","processName":"com.example.app"}
                """.formatted(now + 1);
        uploadReport(metadata, "accepted");
        // 将落库字段还原成旧格式，保留真实事件身份和内容摘要。
        String digest = keys.hash("device");
        assertThat(storage.execute("SELECT session_id,anonymous_device_id FROM apm_memory_report").trim())
                .isEqualTo("run\t" + digest);
        executeMigration(storage, "015_user_analysis.sql");
        storage.execute("ALTER TABLE apm_memory_report UPDATE analysis_device_id=anonymous_device_id,"
                + "anonymous_device_id='device',session_id=' run ' WHERE 1 SETTINGS mutations_sync=1");
        executeMigration(storage, "016_unify_report_device_digest.sql");
        uploadReport(metadata, "duplicate");
        assertThat(storage.execute("SELECT count() FROM apm_memory_report").trim()).isEqualTo("1");
        // 同时验证历史空格处理、跨来源摘要匹配及自由文本隔离。
        var session = (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"test@example.com\",\"password\":\"Test-password-123!\"}"))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
        // 发生时间窗口只覆盖两个事件。
        String query = """
                {"view":"timeline","timeField":"occurredAt","from":%d,"to":%d,"types":["java_crash","memory_leak"],
                "deviceId":"%s","sessionId":" run "}
                """.formatted(now, now + 2, digest);
        mvc.perform(post("/api/v1/apps/" + appId() + "/user-analysis/query").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(query))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].type").value("java_crash"))
                .andExpect(jsonPath("$.items[1].sessionId").value("run"))
                .andExpect(jsonPath("$.items[1].summary").value("内存泄漏报告"))
                .andExpect(content().string(not(containsString("private@example.org"))));
    }

    /** 通过实际 multipart 入口提交含自由文本的合成报告。 */
    private void uploadReport(String metadata, String expected) throws Exception {
        // 摘要禁止透传未识别的原因文本。
        String report = """
                {"runningInfo":{"dumpReason":"manual private@example.org"},"gcPaths":[],"classInfos":[],"leakObjects":[]}
                """;
        mvc.perform(multipart("/ingest/v1/memory-reports")
                .file(new MockMultipartFile("metadata", "metadata.json", "application/json", metadata.getBytes(StandardCharsets.UTF_8)))
                .file(new MockMultipartFile("report", "report.json", "application/json", report.getBytes(StandardCharsets.UTF_8)))
                .header("X-App-Key", appKey())).andExpect(status().isOk()).andExpect(jsonPath("$.status").value(expected));
    }

    /** 两类主进程观测混合一个非法载荷，复核授权、重复及有效分母。 */
    @Test
    void healthBatchPreservesValidSiblings() throws Exception {
        resetAppCredential("com.example.health");
        // 固定在昨天中午。
        long day = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).minusDays(1)
                .atStartOfDay(java.time.ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
        // 独立生成请求事件，重放时保持原始字节。
        String event = """
                {"schemaVersion":2,"eventId":"%s","eventType":"health_observation","occurredAt":%d,
                "sessionId":"11111111-1111-4111-8111-111111111111","processId":"11111111-1111-4111-8111-111111111111",
                "anonymousDeviceId":"22222222-2222-4222-8222-222222222222","packageName":"com.example.health",
                "appVersion":"1","versionCode":1,"buildId":"build","environment":"test","channel":"test",
                "osVersion":"35","deviceModel":"phone","health":{"kind":"%s","jvm":"enabled","native":"failed","anr":"enabled"}}
                """;
        // 第三项应逐条拒绝。
        String body = "{\"requestId\":\"h\",\"events\":[" + String.join(",",List.of("start","foreground","bad").stream()
                .map(kind -> event.formatted(java.util.UUID.randomUUID(),day+43200000,kind)).toList())+"]}";
        for (String field : List.of("accepted","duplicate")) {
            mvc.perform(post("/ingest/v1/batches").header("X-App-Key",appKey()).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk()).andExpect(jsonPath("$."+field).value(2)).andExpect(jsonPath("$.rejected").value(1));
        }
        // 只有当前应用成员可访问。
        String url = "/api/v1/apps/"+appId()+"/health-overview?from="+day+"&to="+(day+86400000);
        mvc.perform(get(url).header("X-App-Key",appKey())).andExpect(status().isUnauthorized());
        // 登录应用所有者。
        var session = (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"test@example.com\",\"password\":\"Test-password-123!\"}")).andReturn().getRequest().getSession(false);
        mvc.perform(get(url).session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.metrics.crash.deviceRate.status").value("denominator_insufficient"))
                .andExpect(jsonPath("$.summary.metrics.jvm.deviceRate.value").value(0.0))
                .andExpect(jsonPath("$.summary.starts").value(1)).andExpect(jsonPath("$.summary.activeDevices").value(1));
        mvc.perform(get(url+"&appVersion=other").session(session)).andExpect(jsonPath("$.summary.starts").value(0));
        members.deleteAll();
        mvc.perform(get(url).session(session)).andExpect(status().isNotFound());
    }
}
