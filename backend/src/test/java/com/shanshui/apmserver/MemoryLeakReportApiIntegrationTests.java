package com.shanshui.apmserver;

import com.shanshui.apmserver.memory.internal.persistence.InMemoryMemoryLeakReportRepository;
import com.shanshui.apmserver.identity.internal.domain.AppUser;
import com.shanshui.apmserver.identity.internal.domain.UserStatus;
import com.shanshui.apmserver.identity.internal.persistence.AppUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 验证内存泄漏报告的文件上传、幂等、查询授权和失败语义。 */
@SpringBootTest
@AutoConfigureMockMvc
class MemoryLeakReportApiIntegrationTests extends AppIngestApiTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private InMemoryMemoryLeakReportRepository repository;

    /** 用于构造没有目标应用成员关系的测试账号。 */
    @Autowired private AppUserRepository userRepository;
    /** 测试账号密码编码器。 */
    @Autowired private PasswordEncoder passwordEncoder;
    /** 解析并比较完整报告原文。 */
    @Autowired private ObjectMapper objectMapper;
    /** 动态压低最终响应上限，验证成功序列化前不提交正文。 */
    @Autowired private com.shanshui.apmserver.platform.api.QueryProperties budgets;

    @BeforeEach
    void reset() {
        repository.clear();
        repository.setAvailable(true);
        resetAppCredential("com.example.memoryleak");
    }

    @Test
    void acceptsMultipartFilesWithIdempotentConflictChecks() throws Exception {
        Instant now = Instant.now();
        UUID event = UUID.randomUUID();
        MockMultipartFile metadata = metadataPart(event, now);
        MockMultipartFile report = reportPart("LeakA");

        mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                        .file(metadata).file(report).header("X-App-Key", appKey()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("accepted"))
                .andExpect(jsonPath("$.attachmentStatus").value("absent"));
        // 用户读取超限不能阻断上传端的幂等判断。
        int limit = budgets.getMaxResponseBytes();
        try {
            budgets.setMaxResponseBytes(64);
            mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/apps/" + appId() + "/memory-leaks/reports/" + event)
                    .session(login())).andExpect(status().is(422));
            mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                            .file(metadata).file(report).header("X-App-Key", appKey()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("duplicate"));
            mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                            .file(metadata).file(reportPart("LeakB")).header("X-App-Key", appKey()))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("EVENT_ID_CONFLICT"));
        } finally { budgets.setMaxResponseBytes(limit); }

        UUID multipartEvent = UUID.randomUUID();
        MockMultipartFile multipartMetadata = metadataPart(multipartEvent, now);
        MockMultipartFile multipartReport = reportPart("LeakB");
        MockMultipartFile hprof = new MockMultipartFile("hprof", "sample.hprof",
                MediaType.APPLICATION_OCTET_STREAM_VALUE, new byte[]{1, 2, 3});
        mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                        .file(multipartMetadata).file(multipartReport).file(hprof).header("X-App-Key", appKey()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("accepted"))
                .andExpect(jsonPath("$.attachmentStatus").value("stored"));
        mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                        .file(multipartMetadata).file(multipartReport).file(hprof).header("X-App-Key", appKey()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("duplicate"))
                .andExpect(jsonPath("$.attachmentStatus").value("stored"));
    }

    @Test
    void servesAuthorizedIssuesAndTrendAndKeepsEmptyStatusDistinct() throws Exception {
        Instant now = Instant.now();
        MockHttpSession session = login();
        String base = "/api/v1/apps/" + appId() + "/memory-leaks";
        String from = now.minusSeconds(60).toString();
        String to = now.plusSeconds(60).toString();

        mockMvc.perform(MockMvcRequestBuilders.get(base + "/issues")
                        .param("from", from).param("to", to).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("no_data"))
                .andExpect(jsonPath("$.items").isArray());
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/trend")
                        .param("from", from).param("to", to).param("interval", "5m").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("no_data"))
                .andExpect(jsonPath("$.points").isArray());

        mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                        .header("X-App-Key", appKey())
                        .file(metadataPart(UUID.randomUUID(), now)).file(reportPart("LeakA")))
                .andExpect(status().isOk());
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/issues")
                        .param("from", from).param("to", to).param("pageSize", "1").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].signature").value("LeakA"));
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/trend")
                        .param("from", from).param("to", to).param("interval", "5m").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.points").isArray());
    }

    @Test
    void enforcesQueryAllowlistAndStorageFailureStatus() throws Exception {
        MockHttpSession session = login();
        String base = "/api/v1/apps/" + appId() + "/memory-leaks";
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/issues").param("unknown", "x").session(session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_FILTER"));
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/trend").param("page", "1").session(session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_FILTER"));
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/issues"))
                .andExpect(status().isUnauthorized());

        repository.setAvailable(false);
        try {
            mockMvc.perform(MockMvcRequestBuilders.get(base + "/issues").session(session))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Retry-After", "30"))
                    .andExpect(jsonPath("$.code").value("EVENT_STORE_UNAVAILABLE"))
                    .andExpect(jsonPath("$.retryable").value(true));
            mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                            .header("X-App-Key", appKey())
                            .file(metadataPart(UUID.randomUUID(), Instant.now())).file(reportPart("Unavailable")))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Retry-After", "30"))
                    .andExpect(jsonPath("$.code").value("EVENT_STORE_UNAVAILABLE"))
                    .andExpect(jsonPath("$.retryable").value(true));
        } finally {
            repository.setAvailable(true);
        }
    }

    /** 应用报告列表包含空引用链，并复用筛选、分页和授权语义。 */
    @Test void listsAllReportsWithOptionalPathFiltersAndAuthorization() throws Exception {
        // 两条报告时间相邻，确保分页顺序可以独立验证。
        Instant now = Instant.now();
        // 分别标识有引用链和无引用链的合成报告。
        UUID withPath = UUID.randomUUID();
        UUID withoutPath = UUID.randomUUID();
        // 列表请求使用已有应用成员会话。
        MockHttpSession owner = login();
        // 两类列表共用同一应用路径。
        String base = "/api/v1/apps/" + appId() + "/memory-leaks/reports";
        // 无引用链仍是合法且可查看的完整报告。
        String emptyReport = "{\"runningInfo\":{},\"gcPaths\":[],\"classInfos\":[],\"leakObjects\":[]}";
        mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                        .header("X-App-Key", appKey()).file(metadataPart(withPath, now.minusSeconds(1)))
                        .file(reportPart("LeakA"))).andExpect(status().isOk());
        mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                        .header("X-App-Key", appKey()).file(metadataPart(withoutPath, now))
                        .file(new MockMultipartFile("report", "report.json", MediaType.APPLICATION_JSON_VALUE,
                                emptyReport.getBytes(StandardCharsets.UTF_8)))).andExpect(status().isOk());

        mockMvc.perform(MockMvcRequestBuilders.get(base).param("pageSize", "1").session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].eventId").value(withoutPath.toString()))
                .andExpect(jsonPath("$.items[0].report").doesNotExist())
                .andExpect(jsonPath("$.items[0].attachmentPath").doesNotExist());
        mockMvc.perform(MockMvcRequestBuilders.get(base).param("page", "2").param("pageSize", "1").session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].eventId").value(withPath.toString()));
        mockMvc.perform(MockMvcRequestBuilders.get(base).param("page", "3").param("pageSize", "1").session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items").isEmpty());
        for (String parameter : new String[]{"signature", "keyword"}) {
            mockMvc.perform(MockMvcRequestBuilders.get(base).param(parameter, "LeakA").session(owner))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                    .andExpect(jsonPath("$.items[0].eventId").value(withPath.toString()));
        }
        mockMvc.perform(MockMvcRequestBuilders.get(base).param("dumpReason", "manual")
                        .param("deviceModel", "Pixel").session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        mockMvc.perform(MockMvcRequestBuilders.get(base).param("signature", "missing").session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("no_data"))
                .andExpect(jsonPath("$.items").isEmpty());
        for (String parameter : new String[]{"unknown", "page", "pageSize"}) {
            mockMvc.perform(MockMvcRequestBuilders.get(base).param(parameter, parameter.equals("pageSize") ? "101" : "0")
                            .session(owner))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_FILTER"));
        }
        mockMvc.perform(MockMvcRequestBuilders.get(base).param("from", "2026-01-01T00:00:00Z")
                        .param("to", "2026-02-02T00:00:00Z").session(owner))
                .andExpect(status().isBadRequest());
        mockMvc.perform(MockMvcRequestBuilders.get(base)).andExpect(status().isUnauthorized());
        mockMvc.perform(MockMvcRequestBuilders.get(base).session(nonMemberLogin())).andExpect(status().isNotFound());
    }

    /** 查询空引用链报告、权限和失败分支，避免暴露附件及内部哈希。 */
    @Test void servesReportDetailAndRejectsInvalidOrUnauthorizedRequests() throws Exception {
        Instant now = Instant.now();
        UUID event = UUID.randomUUID();
        MockHttpSession owner = login();
        String base = "/api/v1/apps/" + appId() + "/memory-leaks";
        String emptyReport = "{\"runningInfo\":{},\"gcPaths\":[],\"classInfos\":[],\"leakObjects\":[],\"futureField\":{\"value\":42}}";
        mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                        .header("X-App-Key", appKey()).file(metadataPart(event, now))
                        .file(new MockMultipartFile("report", "report.json", MediaType.APPLICATION_JSON_VALUE,
                                emptyReport.getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.issueCount").value(0));
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/reports/" + event).session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.eventId").value(event.toString()))
                .andExpect(jsonPath("$.paths").isEmpty()).andExpect(jsonPath("$.report.futureField.value").value(42))
                .andExpect(jsonPath("$.attachmentPath").doesNotExist())
                .andExpect(jsonPath("$.attachmentDigest").doesNotExist())
                .andExpect(jsonPath("$.attachmentBytes").doesNotExist())
                .andExpect(jsonPath("$.payloadHash").doesNotExist())
                .andExpect(jsonPath("$.processId").value("11111111-1111-4111-8111-111111111111"));
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/reports/" + UUID.randomUUID()).session(owner))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("EVENT_NOT_FOUND"));
        int previous = budgets.getMaxResponseBytes();
        try {
            budgets.setMaxResponseBytes(64);
            mockMvc.perform(MockMvcRequestBuilders.get(base + "/reports/" + event).session(owner))
                    .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("QUERY_RESOURCE_LIMIT"))
                    .andExpect(jsonPath("$.report").doesNotExist());
        } finally { budgets.setMaxResponseBytes(previous); }
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/reports/not-a-uuid").session(owner))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_FILTER"));
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/issues/A/reports").param("signature", "A").session(owner))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_FILTER"));
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/issues/A/reports").param("unknown", "x").session(owner))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_FILTER"));
        MockHttpSession outsider = nonMemberLogin();
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/reports/" + event).session(outsider))
                .andExpect(status().isNotFound());
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/issues/A/reports").session(outsider))
                .andExpect(status().isNotFound());
    }

    /** 历史报告缺少进程 ID 时返回 null，不以启动 ID 伪造进程身份。 */
    @Test void keepsMissingLegacyProcessIdDistinctFromSession() throws Exception {
        // 先上传合法报告，再模拟迁移前没有进程 ID 的持久化事实。
        UUID event = UUID.randomUUID();
        // 当前应用拥有者的读取会话。
        MockHttpSession owner = login();
        mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                        .header("X-App-Key", appKey()).file(metadataPart(event, Instant.now()))
                        .file(reportPart("Legacy"))).andExpect(status().isOk());
        // 已解析并保存的原报告用于构造历史记录。
        var value = repository.findByEventId(appId(), event).orElseThrow();
        // 仅历史进程 ID 缺失；启动 ID 不应被用作替代值。
        var legacy = new com.shanshui.apmserver.memory.internal.domain.MemoryLeakReport(value.appId(), value.eventId(),
                value.occurredAt(), value.receivedAt(), value.packageName(), value.appVersion(), value.versionCode(),
                value.anonymousDeviceId(), null, value.processName(), "legacy-session", value.buildId(), value.environment(),
                value.channel(), value.deviceModel(), value.scene(), value.manufacturer(), value.sdkInt(), value.dumpReason(),
                value.report(), value.paths(), value.payloadHash(), value.attachmentDigest(), value.attachmentPath(), value.attachmentBytes());
        repository.clear();
        repository.append(legacy);
        // 返回对象必须包含显式 null，而不是省略字段或填入会话值。
        MvcResult result = mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/apps/" + appId()
                        + "/memory-leaks/reports/" + event).session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sessionId").value("legacy-session")).andReturn();
        // 通过 JSON 树区分字段缺失与字段为 null。
        var body = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(body.has("processId")).isTrue();
        assertThat(body.get("processId").isNull()).isTrue();
    }

    /** 在本机提供真实 KOOM 报告时验证上传、列表和完整原文往返；不把设备数据写入仓库。 */
    @Test
    @EnabledIfEnvironmentVariable(named = "KOOM_REPORT_FIXTURE", matches = ".+")
    void roundTripsRealKoomReportThroughHttp() throws Exception {
        byte[] bytes = Files.readAllBytes(Path.of(System.getenv("KOOM_REPORT_FIXTURE")));
        var original = objectMapper.readTree(bytes);
        String signature = original.path("gcPaths").get(0).path("signature").asText();
        UUID event = UUID.randomUUID();
        Instant now = Instant.now();
        MockHttpSession owner = login();
        String base = "/api/v1/apps/" + appId() + "/memory-leaks";
        mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                        .header("X-App-Key", appKey()).file(metadataPart(event, now))
                        .file(new MockMultipartFile("report", "report.json", MediaType.APPLICATION_JSON_VALUE, bytes)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("accepted"));
        // 真实报告的第一条引用链也可能是大对象告警。
        String reason = original.path("gcPaths").get(0).path("leakReason").asText();
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/issues/{signature}/reports", signature).session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(
                        "Activity Leak".equals(reason) || "Fragment Leak".equals(reason) ? 1 : 0));
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/reports").param("signature", signature).session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].eventId").value(event.toString()))
                .andExpect(jsonPath("$.items[0].report").doesNotExist());
        MvcResult result = mockMvc.perform(MockMvcRequestBuilders.get(base + "/reports/" + event).session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.paths[0].signature").value(signature))
                .andExpect(jsonPath("$.paths[0].contentHash").doesNotExist())
                .andExpect(jsonPath("$.attachmentPath").doesNotExist()).andReturn();
        assertThat(objectMapper.readTree(result.getResponse().getContentAsString()).path("report")).isEqualTo(original);
    }

    @Test
    void rejectsUnknownMetadataFieldsAndMissingReport() throws Exception {
        String invalid = metadata(UUID.randomUUID(), Instant.now())
                .replace("\"processName\":", "\"unexpected\":true,\"processName\":");
        mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                        .header("X-App-Key", appKey())
                        .file(new MockMultipartFile("metadata", "metadata.json", MediaType.APPLICATION_JSON_VALUE,
                                invalid.getBytes(StandardCharsets.UTF_8)))
                        .file(reportPart("LeakA")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_MEMORY_LEAK_REPORT"));
        mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                        .header("X-App-Key", appKey())
                        .file(metadataPart(UUID.randomUUID(), Instant.now())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_MEMORY_LEAK_REPORT"));
    }

    @Test
    void rejectsUnsupportedMediaAndOversizedReportBeforePersisting() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post("/ingest/v1/memory-reports")
                        .header("X-App-Key", appKey()).contentType(MediaType.TEXT_PLAIN).content("{}"))
                .andExpect(status().isUnsupportedMediaType());
        mockMvc.perform(MockMvcRequestBuilders.post("/ingest/v1/memory-reports")
                        .header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnsupportedMediaType());
        mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                        .header("X-App-Key", appKey())
                        .file(metadataPart(UUID.randomUUID(), Instant.now()))
                        .file(new MockMultipartFile("report", "report.json", MediaType.APPLICATION_JSON_VALUE,
                                new byte[2 * 1024 * 1024 + 1])))
                .andExpect(status().isPayloadTooLarge());
        mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                        .header("X-App-Key", appKey())
                        .file(metadataPart(UUID.randomUUID(), Instant.now()))
                        .file(new MockMultipartFile("report", "report.json", MediaType.TEXT_PLAIN_VALUE,
                                report("LeakA").getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isUnsupportedMediaType());
    }

    private MockHttpSession login() throws Exception {
        MvcResult result = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/login")
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"test@example.com\",\"password\":\"Test-password-123!\"}"))
                .andExpect(status().isOk()).andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    /** 创建独立账号并登录，它不属于测试应用。 */
    private MockHttpSession nonMemberLogin() throws Exception {
        String email = UUID.randomUUID() + "@example.com";
        String password = "Member-password-123!";
        Instant now = Instant.now();
        userRepository.save(new AppUser(UUID.randomUUID(), email, "非成员", passwordEncoder.encode(password), UserStatus.ACTIVE, now, now));
        MvcResult result = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/login")
                        .with(SecurityMockMvcRequestPostProcessors.csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    /** 阈值告警保留在报告搜索、路径及原文中，但不能形成问题。 */
    @Test void keepsThresholdReportsSearchableOutsideIssues() throws Exception {
        // 同一应用会话对照两类查询。
        MockHttpSession owner = login();
        // 报告查询入口。
        String base = "/api/v1/apps/" + appId() + "/memory-leaks";
        for (String kind : new String[]{"Bitmap", "Primitive Array", "Object Array"}) {
            // 每种阈值使用独立签名和事件。
            UUID event = UUID.randomUUID();
            // 签名不包含关键词，确保关键词命中原因。
            String signature = event.toString();
            // 模拟 KOOM 带动态值的阈值文案。
            String reason = kind + " Size Over Threshold, 4096";
            mockMvc.perform(MockMvcRequestBuilders.multipart("/ingest/v1/memory-reports")
                            .header("X-App-Key", appKey()).file(metadataPart(event, Instant.now().minusSeconds(1)))
                            .file(new MockMultipartFile("report", "report.json", MediaType.APPLICATION_JSON_VALUE,
                                    report(signature).replace("Activity Leak", reason).getBytes(StandardCharsets.UTF_8))))
                    .andExpect(status().isOk());
            mockMvc.perform(MockMvcRequestBuilders.get(base + "/reports").param("keyword", kind).session(owner))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].eventId").value(signature));
            mockMvc.perform(MockMvcRequestBuilders.get(base + "/reports").param("signature", signature).session(owner))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
            mockMvc.perform(MockMvcRequestBuilders.get(base + "/issues/{signature}/reports", signature).session(owner))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0)).andExpect(jsonPath("$.items").isEmpty());
            mockMvc.perform(MockMvcRequestBuilders.get(base + "/reports/" + event).session(owner))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.paths[0].leakReason").value(reason))
                    .andExpect(jsonPath("$.report.gcPaths[0].leakReason").value(reason));
        }
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/issues").session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mockMvc.perform(MockMvcRequestBuilders.get(base + "/trend").param("interval", "hour").session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("no_data"));
    }

    private MockMultipartFile metadataPart(UUID eventId, Instant occurredAt) {
        return new MockMultipartFile("metadata", "metadata.json", MediaType.APPLICATION_JSON_VALUE,
                metadata(eventId, occurredAt).getBytes(StandardCharsets.UTF_8));
    }

    private MockMultipartFile reportPart(String signature) {
        return new MockMultipartFile("report", "hprof.json", MediaType.APPLICATION_JSON_VALUE,
                report(signature).getBytes(StandardCharsets.UTF_8));
    }

    private String metadata(UUID eventId, Instant occurredAt) {
        return "{\"schemaVersion\":1,\"eventId\":\"" + eventId + "\",\"occurredAt\":"
                + occurredAt.toEpochMilli() + ",\"packageName\":\"com.example.memoryleak\","
                + "\"appVersion\":\"1.0\",\"versionCode\":1,\"anonymousDeviceId\":\"device-1\",\"processId\":\"11111111-1111-4111-8111-111111111111\","
                + "\"processName\":\"com.example.memoryleak\"}";
    }

    private String report(String signature) {
        return "{\"runningInfo\":{\"buildModel\":\"Pixel\",\"currentPage\":\"Home\","
                + "\"manufacture\":\"Google\",\"sdkInt\":34,\"dumpReason\":\"manual\"},"
                + "\"gcPaths\":[{\"signature\":\"" + signature + "\",\"gcRoot\":\"root\","
                + "\"leakReason\":\"Activity Leak\",\"instanceCount\":1,\"path\":[{"
                + "\"reference\":\"com.example.Leak\",\"referenceType\":\"instance\","
                + "\"declaredClass\":\"com.example.Leak\"}]}],\"classInfos\":[],\"leakObjects\":[]}";
    }
}
