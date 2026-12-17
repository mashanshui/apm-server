package com.shanshui.apmserver;

import com.shanshui.apmserver.anr.internal.persistence.InMemoryAnrRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 通过公共 HTTP 接收链验证 ANR 分派、校验和存储前脱敏。 */
@SpringBootTest
@AutoConfigureMockMvc
class AnrIngestionApiTests extends AppIngestApiTestSupport {
    /** 实际批次 HTTP 入口。 */
    @Autowired private MockMvc mvc;
    /** 隔离内存存储。 */
    @Autowired private InMemoryAnrRepository repository;
    /** 读取实际分页响应。 */
    @Autowired private ObjectMapper mapper;

    /** 每次测试建立隔离应用和空事件集。 */
    @BeforeEach
    void reset() {
        repository.clear();
        resetAppCredential("com.example.app");
    }

    /** 两种来源经普通 JSON 和 gzip 接收，重试保留首次正文。 */
    @Test
    void acceptsBothSourcesAndPreservesFirstSanitizedEvent() throws Exception {
        String first = batch(event("one", "message_timeout", "token=secret-one"));
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey())
                        .contentType(MediaType.APPLICATION_JSON).content(first))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1))
                .andExpect(content().string(not(containsString("secret-one"))));
        String second = batch(event("two", "process_error_state", "Cookie: secret-two"));
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey())
                        .header("Content-Encoding", "gzip").contentType(MediaType.APPLICATION_JSON).content(gzip(second)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1));
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON)
                        .content(batch(event("one", "message_timeout", "changed"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(1));
        var stored = repository.find(appId(), "one").orElseThrow();
        assertThat(stored.payload().trace().text()).doesNotContain("secret-one").doesNotContain("changed");
        assertThat(stored.payload().message()).doesNotContain("secret-message");
        assertThat(stored.payload().anrInfo().text()).doesNotContain("secret-info");
        assertThat(stored.payload().diagnostics().logcat().main().lines()).noneMatch(line -> line.contains("secret-log"));
        assertThat(stored.payload().diagnostics().openFiles().entries().getFirst().target()).isEqualTo("[path]");
        assertThat(stored.payload().diagnostics().memory().javaHeapUsedBytes()).isZero();
        assertThat(repository.find(appId(), "two").orElseThrow().payload().source()).isEqualTo("process_error_state");
    }

    /** 同一批次中的无效来源、冲突载荷和不一致分区只拒绝相应事件。 */
    @Test
    void rejectsInvalidEventsIndividually() throws Exception {
        String valid = event("valid", "message_timeout", "safe");
        String badSource = event("bad-source", "unknown", "secret-input");
        String conflict = event("conflict", "message_timeout", "safe").replace("\"anr\":{", "\"crash\":{},\"anr\":{");
        String badStatus = event("bad-status", "message_timeout", "safe").replace("\"status\":\"ok\"", "\"status\":\"unavailable\"");
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"mixed\",\"events\":[" + valid + "," + badSource + "," + conflict + "," + badStatus + "]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1))
                .andExpect(jsonPath("$.rejected").value(3))
                .andExpect(content().string(not(containsString("secret-input"))));
        assertThat(repository.find(appId(), "valid")).isPresent();
        assertThat(repository.find(appId(), "bad-source")).isEmpty();
    }

    /** 合法的调度快照按事件接收，CPU 真零、缺失和标识脱敏分别保留。 */
    @Test
    void acceptsAndSanitizesDispatchTimeline() throws Exception {
        String original = withTimeline("timeline", validTimeline());
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey())
                        .contentType(MediaType.APPLICATION_JSON).content(batch(original)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1))
                .andExpect(content().string(not(containsString("secret-timeline"))));
        var timeline = repository.find(appId(), "timeline").orElseThrow().payload().dispatchTimeline();
        assertThat(timeline.path("history").get(0).path("cpuTimeMs").asLong()).isZero();
        assertThat(timeline.path("history").get(1).has("cpuTimeMs")).isFalse();
        assertThat(timeline.path("history").get(2).path("handler").asText()).doesNotContain("secret-timeline");
        assertThat(timeline.path("running").has("cpuTimeMs")).isFalse();
    }

    /** 接收和拒绝调度分区时，日志与响应均不包含标识原文。 */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void omitsDispatchIdentifiersFromLogsAndResponses(CapturedOutput output) throws Exception {
        /** 合法与非法事件使用同一个敏感标识，覆盖两种处理结果。 */
        String accepted = withTimeline("log-accepted", validTimeline());
        /** 以非法状态触发调度分区事件级拒绝。 */
        String rejected = withTimeline("log-rejected", validTimeline().replace("\"status\":\"ok\"", "\"status\":\"unknown\""));
        /** 在同一批次验证成功和失败日志。 */
        String body = "{\"requestId\":\"timeline-log\",\"events\":[" + accepted + "," + rejected + "]}";
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1))
                .andExpect(jsonPath("$.rejected").value(1))
                .andExpect(content().string(not(containsString("secret-timeline"))));
        assertThat(output.getAll()).contains("ANR 事件已处理").doesNotContain("secret-timeline");
    }

    /** 新分区的类型、顺序、数值或状态无效时只拒绝对应事件。 */
    @Test
    void rejectsMalformedTimelinesIndividuallyWithoutEchoingInputs() throws Exception {
        String good = validTimeline();
        List<String> invalid = List.of(
                "42",
                "{\"status\":\"ok\",\"truncated\":false,\"history\":{}}",
                good.replace("\"startOffsetUs\":-1000000", "\"startOffsetUs\":-90000000000000000"),
                good.replace("\"endOffsetUs\":-650000", "\"endOffsetUs\":1"),
                good.replace("\"startOffsetUs\":-500000", "\"startOffsetUs\":-700000"),
                good.replace("\"wallTimeUs\":300000", "\"wallTimeUs\":-1"),
                good.replace("\"cpuTimeMs\":0", "\"cpuTimeMs\":-1"),
                good.replace("\"type\":\"long_message\",\"count\":1", "\"type\":\"long_message\",\"count\":2"),
                good.replace("\"startOffsetUs\":-500000,\"endOffsetUs\":-200000,\"wallTimeUs\":300000",
                        "\"startOffsetUs\":-500000,\"endOffsetUs\":-200000,\"wallTimeUs\":200000"),
                good.replace("\"type\":\"short_group\",\"count\":2,\"startOffsetUs\":-1000000,\"endOffsetUs\":-650000,\"wallTimeUs\":300000",
                        "\"type\":\"short_group\",\"count\":1,\"startOffsetUs\":-1000000,\"endOffsetUs\":-650000,\"wallTimeUs\":150000"),
                good.replace("\"type\":\"running\",\"count\":1", "\"type\":\"running\",\"count\":1,\"cpuTimeMs\":0"),
                good.replace("\"status\":\"ok\"", "\"status\":\"unavailable\""),
                good.replace("\"reasons\":[]", "\"reasons\":[\"coverage_gap\"]"),
                good.replace("\"capturedAt\":1234", "\"capturedAt\":1234,\"secret-timeline\":1")
        );
        List<String> events = new ArrayList<>();
        events.add(withTimeline("valid-timeline", good));
        for (int index = 0; index < invalid.size(); index++) {
            events.add(withTimeline("bad-timeline-" + index, invalid.get(index)));
        }
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"timeline-mixed\",\"events\":[" + String.join(",", events) + "]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1))
                .andExpect(jsonPath("$.rejected").value(invalid.size()))
                .andExpect(content().string(not(containsString("secret-timeline"))));
    }

    /** 原始转义字节超过分区上限时只拒绝对应事件。 */
    @Test
    void countsOriginalEscapedDispatchPartitionBytes() throws Exception {
        String oversized = validTimeline().replace("token=secret-timeline", "\\u0078".repeat(3_000));
        String body = "{\"requestId\":\"timeline-size\",\"events\":[" + withTimeline("small", validTimeline())
                + "," + withTimeline("oversized", oversized) + "]}";
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1))
                .andExpect(jsonPath("$.rejected").value(1))
                .andExpect(jsonPath("$.errors[0].code").value("EVENT_TOO_LARGE"));
    }

    /** 旧事件和明确不可用的快照分别保持缺省与不可用状态。 */
    @Test
    void acceptsAbsentAndUnavailableTimelines() throws Exception {
        String unavailable = "{\"status\":\"unavailable\",\"reasons\":[\"snapshot_busy\"],\"truncated\":false,\"history\":[]}";
        String body = "{\"requestId\":\"missing\",\"events\":[" + event("old", "message_timeout", "safe")
                + "," + withTimeline("unavailable", unavailable) + "]}";
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(2));
        assertThat(repository.find(appId(), "old").orElseThrow().payload().dispatchTimeline()).isNull();
        assertThat(repository.find(appId(), "unavailable").orElseThrow().payload().dispatchTimeline().path("status").asText())
                .isEqualTo("unavailable");
    }

    /** 纳秒级阈值超出经微秒截取后可等于阈值，部分截断状态也可接收。 */
    @Test
    void acceptsRoundedThresholdsAndPartialCoverage() throws Exception {
        String rounded = """
                {"status":"ok","reasons":[],"truncated":false,"history":[
                  {"type":"dispatch_gap","count":0,"startOffsetUs":-300000,"endOffsetUs":-200000,"wallTimeUs":100000},
                  {"type":"long_message","count":1,"startOffsetUs":-200000,"endOffsetUs":0,"wallTimeUs":200000,"cpuTimeMs":0}]}
                """;
        String partial = "{\"status\":\"partial\",\"reasons\":[\"coverage_gap\",\"record_limit\"],"
                + "\"truncated\":true,\"history\":[]}";
        String body = "{\"requestId\":\"timeline-boundary\",\"events\":[" + withTimeline("rounded", rounded)
                + "," + withTimeline("partial", partial) + "]}";
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(2));
    }

    /** 缺少 ANR 载荷或其他事件附带 ANR 均按事件级拒绝。 */
    @Test
    void rejectsMissingAndMisplacedPayloadsIndividually() throws Exception {
        String valid = event("valid", "message_timeout", "safe");
        String missing = valid.replace("\"eventId\":\"valid\"", "\"eventId\":\"missing\"")
                .replace("\"eventType\":\"anr\"", "\"eventType\":\"app_start\"");
        String wrongType = valid.replace("\"eventId\":\"valid\"", "\"eventId\":\"wrong-type\"")
                .replace("\"eventType\":\"anr\"", "\"eventType\":\"app_start\"");
        // 删除载荷后保留 anr 类型，用于覆盖缺失专属载荷。
        missing = missing.substring(0, missing.indexOf(",\"anr\":")) + "}";
        missing = missing.replace("\"eventType\":\"app_start\"", "\"eventType\":\"anr\"");
        String start = missing.replace("\"eventId\":\"missing\"", "\"eventId\":\"start\"")
                .replace("\"eventType\":\"anr\"", "\"eventType\":\"app_start\"");
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"payloads\",\"events\":[" + valid + "," + start + "," + missing + "," + wrongType + "]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(2))
                .andExpect(jsonPath("$.rejected").value(2));
    }

    /** 包名绑定、进程身份、诊断编码大小都在写入前校验。 */
    @Test
    void rejectsPackageIdentityAndOversizedText() throws Exception {
        String valid = event("valid", "message_timeout", "safe");
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON)
                        .content(batch(valid.replace("com.example.app", "com.example.other"))))
                .andExpect(status().isForbidden());
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON)
                        .content(batch(valid.replace("11111111-1111-4111-8111-111111111111", "123"))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON)
                        .content(batch(event("large", "message_timeout", "x".repeat(100 * 1024)))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rejected").value(1));
        assertThat(repository.find(appId(), "valid")).isEmpty();
        assertThat(repository.find(appId(), "large")).isEmpty();
    }

    /** 原始 JSON 转义占用的字节同样计入事件上限，其他事件仍可接受。 */
    @Test
    void countsOriginalEscapedEventBytes() throws Exception {
        String valid = event("valid", "message_timeout", "safe");
        String escaped = event("escaped", "message_timeout", "\\u0078".repeat(46_000));
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"escaped\",\"events\":[" + valid + "," + escaped + "]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1))
                .andExpect(jsonPath("$.rejected").value(1))
                .andExpect(jsonPath("$.errors[0].code").value("EVENT_TOO_LARGE"));
        assertThat(repository.find(appId(), "escaped")).isEmpty();
    }

    /** 版本、构建和原会话身份按原值保存，不能被自由文本脱敏规则改写。 */
    @Test
    void preservesBuildAndSessionIdentity() throws Exception {
        String event = event("identity", "message_timeout", "safe")
                .replace("\"appVersion\":\"1\"", "\"appVersion\":\"123456789\"")
                .replace("\"sessionId\":\"session\"", "\"sessionId\":\"session-123456789\"");
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON)
                        .content(batch(event)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1));
        var stored = repository.find(appId(), "identity").orElseThrow();
        assertThat(stored.metadata().appVersion()).isEqualTo("123456789");
        assertThat(stored.metadata().sessionId()).isEqualTo("session-123456789");
    }

    /** 验证应用授权、筛选、同时间游标和详情与列表的内容边界。 */
    @Test
    void queriesAuthorizedEventsWithBoundCursor() throws Exception {
        long time = System.currentTimeMillis();
        String first = event("a", "message_timeout", "trace-a").replaceFirst("\\\"occurredAt\\\":\\d+", "\"occurredAt\":" + time);
        String second = event("b", "message_timeout", "trace-b").replaceFirst("\\\"occurredAt\\\":\\d+", "\"occurredAt\":" + time);
        String third = event("c", "process_error_state", "trace-c").replaceFirst("\\\"occurredAt\\\":\\d+", "\"occurredAt\":" + time)
                .replace("\"anonymousDeviceId\":\"device\"", "\"anonymousDeviceId\":\"other-device\"")
                .replace("\"appVersion\":\"1\"", "\"appVersion\":\"2\"");
        mvc.perform(post("/ingest/v1/batches").header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"query\",\"events\":[" + first + "," + second + "," + third + "]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(3));
        MockHttpSession session = (MockHttpSession) mvc.perform(post("/api/v1/auth/login").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"test@example.com\",\"password\":\"Test-password-123!\"}"))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
        String base = "/api/v1/apps/" + appId() + "/anrs";
        String from = Instant.ofEpochMilli(time - 1_000).toString();
        String to = Instant.ofEpochMilli(time + 1_000).toString();
        mvc.perform(get(base + "/overview").session(session).param("from", from).param("to", to))
                .andExpect(status().isOk()).andExpect(jsonPath("$.eventCount").value(3))
                .andExpect(jsonPath("$.deviceCount").value(2));
        mvc.perform(get(base + "/overview").session(session).param("from", from).param("to", to)
                        .param("appVersion", "1").param("source", "message_timeout"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.eventCount").value(2))
                .andExpect(jsonPath("$.deviceCount").value(1));
        var result = mvc.perform(get(base + "/events").session(session).param("from", from).param("to", to)
                        .param("appVersion", "1").param("limit", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.events[0].eventId").value("b"))
                .andExpect(content().string(not(containsString("trace-b")))).andReturn();
        String cursor = mapper.readTree(result.getResponse().getContentAsByteArray()).path("nextCursor").asText();
        mvc.perform(get(base + "/events").session(session).param("appVersion", "1").param("limit", "1").param("cursor", cursor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.events[0].eventId").value("a"));
        mvc.perform(get(base + "/events").session(session).param("appVersion", "2").param("cursor", cursor))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        // 默认窗口、全维筛选、重复参数与非法组合。
        mvc.perform(get(base + "/overview").session(session).param("osVersion", "35").param("deviceModel", "synthetic"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.issueCount").value(2));
        for (String suffix : List.of("issues?page=0", "issues?page=2147483648", "issues?sortBy=source",
                "issues?order=up", "issues?page=1&page=2", "issues?page=1&cursor=x", "events?page=1",
                "events?cursor=bad", "overview?fingerprint=no", "trend?from=2020-01-01T00:00:00Z")) {
            mvc.perform(get(base + "/" + suffix).session(session)).andExpect(status().isBadRequest());
        }
        // 指纹切换后不可复用其他范围游标。
        String fp = mapper.readTree(result.getResponse().getContentAsByteArray()).path("events").get(0)
                .path("group").path("fingerprint").asText();
        mvc.perform(get(base + "/events").session(session).param("appVersion", "1").param("fingerprint", fp).param("cursor", cursor))
                .andExpect(status().isBadRequest());
        var grouped = mvc.perform(get(base + "/events").session(session).param("fingerprint", fp).param("limit", "1"))
                .andExpect(status().isOk()).andReturn();
        // 同一毫秒继续取下一条。
        String next = mapper.readTree(grouped.getResponse().getContentAsByteArray()).path("nextCursor").asText();
        mvc.perform(get(base + "/events").session(session).param("fingerprint", fp).param("cursor", next))
                .andExpect(status().isOk()).andExpect(jsonPath("$.events[0].eventId").value("a"));
        mvc.perform(get(base + "/events/a").session(session)).andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.group.fingerprint").value(fp));
        for (String endpoint : List.of("issues", "overview", "events", "trend")) {
            mvc.perform(get("/api/v1/apps/" + java.util.UUID.randomUUID() + "/anrs/" + endpoint).session(session))
                    .andExpect(status().isNotFound());
        }
        mvc.perform(get(base + "/events/a").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata.processId").value("11111111-1111-4111-8111-111111111111"))
                .andExpect(jsonPath("$.anr.trace.text").value("trace-a"));
        mvc.perform(get("/api/v1/apps/" + java.util.UUID.randomUUID() + "/anrs/events/a").session(session))
                .andExpect(status().isNotFound());
    }

    /** 构造只包含合成文本的 ANR 事件。 */
    private String event(String id, String source, String trace) {
        return """
                {"schemaVersion":2,"eventId":"%s","eventType":"anr","occurredAt":%d,
                 "sessionId":"session","processId":"11111111-1111-4111-8111-111111111111",
                 "anonymousDeviceId":"device","packageName":"com.example.app","appVersion":"1",
                 "versionCode":1,"buildId":"build","environment":"test","channel":"test",
                 "osVersion":"35","deviceModel":"synthetic","anr":{"source":"%s",
                 "mainThreadStack":"a.b(Source.java:1)","mainThreadStackTruncated":false,
                 "message":"token=secret-message",
                 "anrInfo":{"status":"ok","truncated":false,"text":"token=secret-info"},
                 "trace":{"status":"ok","truncated":false,"source":"art_first_write","text":"%s"},
                 "diagnostics":{"memory":{"status":"ok","truncated":false,"javaHeapUsedBytes":0},
                 "logcat":{"status":"ok","truncated":false,"main":{"status":"ok","truncated":false,
                 "lines":["token=secret-log"]}},"openFiles":{"status":"ok","truncated":false,"count":1,
                 "entries":[{"fd":10,"target":"/data/user/0/com.example.app/private"}]}}}}
                """.formatted(id, System.currentTimeMillis(), source, trace);
    }

    /** 给合成 ANR 事件附加指定的调度 JSON。 */
    private String withTimeline(String id, String timeline) {
        return event(id, "message_timeout", "safe").replace("\"anr\":{\"source\"",
                "\"anr\":{\"dispatchTimeline\":" + timeline + ",\"source\"");
    }

    /** 构造有短消息组、间隔、长消息和执行中消息的合法时序。 */
    private String validTimeline() {
        return """
                {"status":"ok","reasons":[],"truncated":false,"capturedAt":1234,"history":[
                  {"type":"short_group","count":2,"startOffsetUs":-1000000,"endOffsetUs":-650000,"wallTimeUs":300000,"cpuTimeMs":0},
                  {"type":"dispatch_gap","count":0,"startOffsetUs":-650000,"endOffsetUs":-500000,"wallTimeUs":150000},
                  {"type":"long_message","count":1,"startOffsetUs":-500000,"endOffsetUs":-200000,"wallTimeUs":300000,"handler":"token=secret-timeline"}],
                  "running":{"type":"running","count":1,"startOffsetUs":-200000,"wallTimeUs":200000}}
                """;
    }

    /** 构造单事件批次。 */
    private String batch(String event) {
        return "{\"requestId\":\"anr-test\",\"events\":[" + event + "]}";
    }

    /** 按实际线上编码压缩完整 UTF-8 正文。 */
    private byte[] gzip(String text) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(output)) {
            gzip.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return output.toByteArray();
    }
}
