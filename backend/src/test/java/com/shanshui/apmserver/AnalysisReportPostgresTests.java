package com.shanshui.apmserver;

import com.shanshui.apmserver.agent.internal.AnalysisEvidence;
import com.shanshui.apmserver.agent.internal.AnalysisMaintenance;
import com.shanshui.apmserver.agent.internal.AnalysisRepairResult;
import com.shanshui.apmserver.agent.internal.AnalysisResult;
import tools.jackson.databind.ObjectMapper;
import com.shanshui.apmserver.crash.api.CrashAnalysisSnapshot;
import com.shanshui.apmserver.crash.api.NativeStack;
import com.shanshui.apmserver.crash.api.CrashThreadStack;
import com.shanshui.apmserver.crash.api.CrashEventDetailResponse;
import com.shanshui.apmserver.crash.api.CrashPayload;
import com.shanshui.apmserver.crash.api.CrashQueries;
import com.shanshui.apmserver.crash.api.ThrowableNode;
import com.shanshui.apmserver.identity.internal.application.AppManagementService;
import com.shanshui.apmserver.identity.internal.domain.AppCreateRequest;
import com.shanshui.apmserver.identity.internal.persistence.AppUserRepository;
import com.shanshui.apmserver.identity.internal.security.AppUserPrincipal;
import com.shanshui.apmserver.platform.api.QueryValidationException;
import com.shanshui.apmserver.telemetry.api.StackFrame;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** PostgreSQL 负责真实授权、幂等及证据发布；只替换各事件详情查询边界。 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate", "apm.agent.analysis.enabled=true","apm.agent.query.enabled=false"})
@AutoConfigureMockMvc
class AnalysisReportPostgresTests {
    /** 隔离数据库，执行全部 Flyway 迁移。 */
    @Container private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    /** Session 接口真实安全链。 */
    @Autowired private MockMvc mvc;
    /** 可重复调用的后台期限及到期维护。 */
    @Autowired private AnalysisMaintenance maintenance;
    /** 与生产一致的 JSON 序列化器。 */
    @Autowired private ObjectMapper mapper;
    /** 应用创建服务。 */
    @Autowired private AppManagementService apps;
    /** 真实用户存储。 */
    @Autowired private AppUserRepository users;
    /** 检查冻结内容与模拟准备期间的取消竞争。 */
    @Autowired private JdbcTemplate jdbc;
    /** 仅 mock 单事件原始查询与同次还原。 */
    @MockitoBean private CrashQueries crashes;
    /** ANR 只读接口。 */
    @MockitoBean private com.shanshui.apmserver.anr.internal.application.AnrQueryService anrs;
    /** 卡顿只读接口。 */
    @MockitoBean private com.shanshui.apmserver.jank.internal.application.JankQueryService janks;
    /** 内存报告只读接口。 */
    @MockitoBean private com.shanshui.apmserver.memory.api.MemoryLeakQueries memory;
    /** 每项独立的应用。 */
    private UUID appId;
    /** 测试用户标识。 */
    private UUID userId;
    /** 经过已有身份域验证的 principal。 */
    private Authentication owner;

    /** 注入专用数据库。 */
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    /** 每次只操作本测试创建的应用。 */
    @BeforeEach
    void setup() {
        // 使用系统已引导用户，不通过测试角色绕过业务权限。
        var principal = AppUserPrincipal.from(users.findByEmailNormalized("test@example.com").orElseThrow());
        userId = principal.getUserId();
        owner = UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities());
        appId = apps.create(userId, new AppCreateRequest("com.example.task.p" + UUID.randomUUID().toString().replace("-", ""))).appId();
        when(crashes.event(eq(appId), anyString())).thenAnswer(call -> detail(call.getArgument(1), "token=sample-key user@example.com", "jvm", true));
        when(crashes.analysisSnapshot(eq(appId), anyString())).thenAnswer(call -> new CrashAnalysisSnapshot(
                detail(call.getArgument(1), "token=sample-key user@example.com", "jvm", true)));
    }

    /** 仅开启分析时也能通过真实管理员接口取得应用 Token。 */
    private String bearer() throws Exception {
        // 不向日志输出完整凭据。
        String body=mvc.perform(post("/api/v1/apps/"+appId+"/query-tokens").with(authentication(owner)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"分析测试\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return "Bearer "+mapper.readTree(body).path("token").asText();
    }

    /** 固定测试事件入口。 */
    private static final String BASE="/api/analysis/v1/crash/events/event/";

    /** 真实鉴权、摘要、引用、重传、分页和到期清理。 */
    @Test
    void roundTrip() throws Exception {
        // 当前应用身份。
        String auth=bearer();
        var response=mvc.perform(get(BASE+"evidence").header("Authorization",auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.schemaVersion").value(4)).andReturn().getResponse();
        String text=response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(text.contains("sample-key") || text.contains("user@example.com") || text.contains("private-device"));
        assertEquals(AnalysisEvidence.digest(text),response.getHeader("X-Analysis-Evidence-Sha256"));
        UUID id=UUID.fromString(mapper.readTree(text).path("evidenceId").asText());
        UUID key=UUID.randomUUID();
        String report=result(id,"Example.kt","crash-stack","结论");
        for (int i=0;i<2;i++) submit(auth,key,id,text,report,200);
        submit(auth,key,id,text,report.replace("结论","其他"),409);
        submit(auth,UUID.randomUUID(),id,text,report.replace("Example.kt","../secret"),409);
        submit(auth,UUID.randomUUID(),id,text,report.replace("crash-stack","other"),409);
        submit(auth,UUID.randomUUID(),id,text,report.replace("0.7.0","0.5.0"),400);
        submit(auth,UUID.randomUUID(),id,text,report.replace("结论","大".repeat(350000)),422);
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM analysis_report WHERE app_id=?",Integer.class,appId));
        // HTTP 信封不能夹带 appId。
        var input=new com.shanshui.apmserver.agent.internal.AnalysisClientController.Submission(key,id,AnalysisEvidence.digest(text),report,AnalysisEvidence.digest(report));
        var extra=(tools.jackson.databind.node.ObjectNode)mapper.valueToTree(input);
        extra.put("appId",appId.toString());
        mvc.perform(post(BASE+"reports").header("Authorization",auth).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(extra))).andExpect(status().isBadRequest());
        // 只通过 Session 读取正文。
        String url="/api/v1/apps/"+appId+"/crash/events/event/analysis-reports";
        mvc.perform(get(url).with(authentication(owner))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].result.summary").value("结论"));
        mvc.perform(get(url+"?page=1&size=1").with(authentication(owner))).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(url+"?size=101").with(authentication(owner))).andExpect(status().isBadRequest());
        // 插入超过一个批次的历史正文，验证清理上限。
        jdbc.update("""
            INSERT INTO analysis_report(report_id,app_id,event_type,event_id,fingerprint,idempotency_key,
                evidence_id,evidence_sha256,schema_version,conclusion,repair_status,verification_status,result,result_text,result_sha256,created_at)
            SELECT gen_random_uuid(),?,event_type,'batch','sample',gen_random_uuid(),
                evidence_id,evidence_sha256,schema_version,conclusion,repair_status,verification_status,result,result_text,result_sha256,now()-interval '32 days'
            FROM analysis_report CROSS JOIN generate_series(1,101) WHERE app_id=? AND event_id='event'
            """,appId,appId);
        maintenance.sweep();
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM analysis_report WHERE app_id=? AND event_id='batch' AND NOT content_expired",Integer.class,appId));
        jdbc.update("UPDATE analysis_report SET created_at=now()-interval '31 days' WHERE event_id='event' AND app_id=?",appId);
        maintenance.sweep();
        assertTrue(jdbc.queryForObject("SELECT content_expired AND result IS NULL AND result_text IS NULL FROM analysis_report WHERE event_id='event' AND app_id=?",Boolean.class,appId));
        mvc.perform(get(url).with(authentication(owner))).andExpect(jsonPath("$[0].contentExpired").value(true));
        submit(auth,key,id,text,report,200);

    }

    /** 后台还原不能替换首次证据，重复提交也不能改变证据绑定。 */
    @Test
    void freezesEvidenceAcrossSymbolication() throws Exception {
        // 同一应用的分析凭据。
        String auth = bearer();
        // 先拉取未还原的原始链。
        String raw = evidenceText(auth, "pending", "raw_chain");
        // 本轮使用的原始证据标识。
        UUID first = UUID.fromString(mapper.readTree(raw).path("evidenceId").asText());
        // 模拟后台在提交前发布新的还原文本。
        var restored = spy(detail("event", "raw", "jvm", true));
        doReturn("symbolicated").when(restored).symbolicationStatus();
        doReturn(null).when(restored).symbolicationReason();
        doReturn(new com.shanshui.apmserver.crash.api.CrashStack("retrace_text", "Example.crash(Example.kt:2)")).when(restored).stack();
        doReturn(new CrashAnalysisSnapshot(restored)).when(crashes).analysisSnapshot(appId, "event");
        // 本轮重试只能使用最初的证据及结果。
        UUID key = UUID.randomUUID();
        // 原报告正文固定，分别改变信封中的证据标识与摘要。
        String report = result(first, "Example.kt", "crash-stack", "原始链");
        submit(auth, key, first, raw, report, 200);
        submit(auth, key, UUID.randomUUID(), raw, report, 409);
        submit(auth, key, first, raw + " ", report, 409);
        submit(auth, key, first, raw, report, 200);
        // 新一轮可独立获取并提交已还原材料。
        String updated = evidenceText(auth, "symbolicated", "retrace_text");
        // 第二轮独立证据标识。
        UUID second = UUID.fromString(mapper.readTree(updated).path("evidenceId").asText());
        assertNotEquals(first, second);
        submit(auth, UUID.randomUUID(), second, updated, result(second, "Example.kt", "crash-stack", "还原栈"), 200);
        // 两份报告应分别保留各自的原文摘要。
        String query = "SELECT evidence_sha256 FROM analysis_report WHERE app_id=? AND evidence_id=?";
        assertEquals(AnalysisEvidence.digest(raw), jdbc.queryForObject(query, String.class, appId, first));
        assertEquals(AnalysisEvidence.digest(updated), jdbc.queryForObject(query, String.class, appId, second));
    }

    /** 校验已发布的状态及格式，并保留原始响应字节对应的文本。 */
    private String evidenceText(String auth, String statusName, String format) throws Exception {
        return mvc.perform(get(BASE + "evidence").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.mapping.status").value(statusName))
                .andExpect(jsonPath("$.fragments[0].format").value(format))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** 用指定原文字节构造幂等提交。 */
    private void submit(String auth,UUID key,UUID id,String text,String report,int expected) throws Exception {
        // 摘要覆盖完整正文。
        var input=new com.shanshui.apmserver.agent.internal.AnalysisClientController.Submission(key,id,AnalysisEvidence.digest(text),report,AnalysisEvidence.digest(report));
        mvc.perform(post(BASE+"reports").header("Authorization",auth).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(input))).andExpect(status().is(expected));
    }

    /** 身份混用、事件归属、类型及资源保护。 */
    @Test
    void boundaries() throws Exception {
        // 仅使用本测试创建的身份。
        String auth=bearer();
        mvc.perform(get(BASE+"evidence").header("Authorization",auth).header("Cookie","x=y")).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE+"evidence").header("Authorization",auth).header("X-App-Key","key")).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE+"evidence?appId=a").header("Authorization",auth)).andExpect(status().isBadRequest());
        mvc.perform(post(BASE+"reports").header("Authorization",auth).contentType(MediaType.APPLICATION_JSON).content(new byte[2097153])).andExpect(status().is(413));
        mvc.perform(get(BASE+"evidence?section=fd").header("Authorization",auth)).andExpect(status().isNotFound());
        for (var detail : List.of(detail("event","x","native",true),detail("event","x","jvm",false))) {
            doReturn(new CrashAnalysisSnapshot(detail)).when(crashes).analysisSnapshot(appId,"event");
            mvc.perform(get(BASE+"evidence").header("Authorization",auth)).andExpect(status().isBadRequest());
        }
        doReturn(new CrashAnalysisSnapshot(detail("event","x".repeat(1048576),"jvm",true))).when(crashes).analysisSnapshot(appId,"event");
        mvc.perform(get(BASE+"evidence").header("Authorization",auth)).andExpect(status().is(422));
        // 超限的诊断不应截断或影响主栈。
        var withDiagnostics=spy(detail("event","x","jvm",true));
        var diagnostic=mapper.createObjectNode();
        diagnostic.putObject("logcat").put("status","ok").put("reason","x".repeat(1048576));
        doReturn(mapper.treeToValue(diagnostic,com.shanshui.apmserver.crash.api.CrashDiagnosticsResponse.class)).when(withDiagnostics).diagnostics();
        doReturn(new CrashAnalysisSnapshot(withDiagnostics)).when(crashes).analysisSnapshot(appId,"event");
        mvc.perform(get(BASE+"evidence?section=logcat").header("Authorization",auth)).andExpect(status().is(422));
        mvc.perform(get(BASE+"evidence").header("Authorization",auth)).andExpect(status().isOk());
        // 合成其他应用同名事件。
        UUID original=appId;
        appId=UUID.randomUUID();
        doReturn(new CrashAnalysisSnapshot(detail("event","x","jvm",true))).when(crashes).analysisSnapshot(original,"event");
        mvc.perform(get(BASE+"evidence?section=memory").header("Authorization",auth)).andExpect(status().isNotFound());
    }

    /** 各诊断只返回本分区且按文本脱敏。 */
    @Test
    void diagnostics() throws Exception {
        // 复用真实事件响应字段构造各类诊断。
        String auth=bearer();
        var sections=mapper.createObjectNode();
        for (String name:List.of("logcat","otherThreads","memory","openFiles","process"))
            sections.putObject(name).put("status","ok").put("reason","token=hidden");
        var detail=spy(detail("event","x","jvm",true));
        doReturn(mapper.treeToValue(sections,com.shanshui.apmserver.crash.api.CrashDiagnosticsResponse.class)).when(detail).diagnostics();
        doReturn(new CrashAnalysisSnapshot(detail)).when(crashes).analysisSnapshot(appId,"event");
        for (String name:List.of("logcat","threads","memory","fd","process"))
            mvc.perform(get(BASE+"evidence?section="+name).header("Authorization",auth))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.section").value(name))
                    .andExpect(jsonPath("$.content.reason").value("token=[REDACTED]"));
        mvc.perform(get(BASE+"evidence?section=fd&section=process").header("Authorization",auth)).andExpect(status().isBadRequest());
    }

    /** 构造当前版本的自报结果。 */
    private String result(UUID evidenceId, String path, String fragment, String summary) {
        return mapper.writeValueAsString(new AnalysisResult(6, evidenceId, "crash", "event", "ROOT_CAUSE_CANDIDATE", summary,
                List.of(new AnalysisResult.Candidate("test", "明确抛出异常", List.of(fragment))),
                List.of(new AnalysisResult.SourceReference(path, 2, 2, "throw IllegalStateException()", AnalysisEvidence.digest("throw IllegalStateException()"), "HOST_REPORTED", "CURRENT_MATCH")),
                List.of("仅合成测试"), List.of(), List.of("人工检查"), List.of("复现验证"),
                new AnalysisResult.Execution(null, null, "HOST_AGENT", null, null, "0.7.0", "UNKNOWN"), new AnalysisResult.Usage(null, null, null, null, null),
                new AnalysisResult.Repair("NOT_REQUESTED", List.of(), "仅分析", "HOST_REPORTED"),
                new AnalysisResult.Verification("NOT_RUN", "HOST_REPORTED", List.of(), "未执行测试")));
    }

    /** 构造挂接到主报告下的追加修复记录正文。 */
    private String repairResult(UUID reportId, String eventId, String summary, String repairStatus,
            List<AnalysisResult.Edit> files, String verificationStatus, List<AnalysisResult.Command> commands) {
        return mapper.writeValueAsString(new AnalysisRepairResult(6, reportId, "crash", eventId, summary,
                new AnalysisResult.Execution(null, null, "HOST_AGENT", "Antigravity", null, "0.7.0", "HOST_REPORTED"),
                new AnalysisResult.Repair(repairStatus, files, "执行本地修改", "HOST_REPORTED"),
                new AnalysisResult.Verification(verificationStatus, "HOST_REPORTED", commands, "执行验证命令")));
    }

    /** 提交追加修复记录并断言状态码。 */
    private String submitRepair(String auth, String eventId, UUID reportId, UUID key, String body, int expected) throws Exception {
        var input = new com.shanshui.apmserver.agent.internal.AnalysisClientController.RepairSubmission(
                key, body, AnalysisEvidence.digest(body));
        return mvc.perform(post("/api/analysis/v1/crash/events/" + eventId + "/reports/" + reportId + "/repairs")
                .header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(input)))
                .andExpect(status().is(expected))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** 先分析后修复挂接原报告、幂等重传、上限、权限及 30 天过期清理。 */
    @Test
    void appendRepairToReport() throws Exception {
        String auth = bearer();
        String evidenceJson = evidenceText(auth, "pending", "raw_chain");
        UUID evidenceId = UUID.fromString(mapper.readTree(evidenceJson).path("evidenceId").asText());
        String reportJson = result(evidenceId, "Example.kt", "crash-stack", "先只读分析");
        var reportInput = new com.shanshui.apmserver.agent.internal.AnalysisClientController.Submission(
                UUID.randomUUID(), evidenceId, AnalysisEvidence.digest(evidenceJson), reportJson, AnalysisEvidence.digest(reportJson));
        String createdReport = mvc.perform(post(BASE + "reports").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(reportInput)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        UUID reportId = UUID.fromString(mapper.readTree(createdReport).path("reportId").asText());

        // 第 1 次追加修复（失败尝试），验证幂等重传与冲突拒绝。
        UUID repairKey1 = UUID.randomUUID();
        String failedRepair = repairResult(reportId, "event", "首次修复测试失败", "APPLIED",
                List.of(new AnalysisResult.Edit("Example.kt", "初步判空")), "FAILED",
                List.of(new AnalysisResult.Command("./gradlew test", 1, "1 failed")));
        // 同一应用同一 ID 不允许跨类型挂接。
        String wrongType = failedRepair.replace("\"crash\"", "\"anr\"");
        var other = new com.shanshui.apmserver.agent.internal.AnalysisClientController.RepairSubmission(
                UUID.randomUUID(), wrongType, AnalysisEvidence.digest(wrongType));
        mvc.perform(post("/api/analysis/v1/anr/events/event/reports/"+reportId+"/repairs").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(other))).andExpect(status().isNotFound());
        String firstReceipt = submitRepair(auth, "event", reportId, repairKey1, failedRepair, 200);
        String retryReceipt = submitRepair(auth, "event", reportId, repairKey1, failedRepair, 200);
        assertEquals(mapper.readTree(firstReceipt).path("repairId").asText(), mapper.readTree(retryReceipt).path("repairId").asText());
        submitRepair(auth, "event", reportId, repairKey1, failedRepair.replace("初步判空", "篡改"), 409);

        // 拒绝 NOT_REQUESTED、非法路径、超 256 KiB、错误事件与额外信封字段。
        String notRequested = repairResult(reportId, "event", "未请求", "NOT_REQUESTED", List.of(), "NOT_RUN", List.of());
        submitRepair(auth, "event", reportId, UUID.randomUUID(), notRequested, 409);
        submitRepair(auth, "event", reportId, UUID.randomUUID(), failedRepair.replace("Example.kt", "../secret"), 409);
        submitRepair(auth, "event", reportId, UUID.randomUUID(), failedRepair.replace("首次修复测试失败", "大".repeat(90000)), 422);
        submitRepair(auth, "other-event", reportId, UUID.randomUUID(), failedRepair.replace("\"eventId\":\"event\"", "\"eventId\":\"other-event\""), 404);
        submitRepair(auth, "event", UUID.randomUUID(), UUID.randomUUID(), failedRepair.replace(reportId.toString(), UUID.randomUUID().toString()), 400);
        var badEnvelope = (tools.jackson.databind.node.ObjectNode) mapper.valueToTree(
                new com.shanshui.apmserver.agent.internal.AnalysisClientController.RepairSubmission(
                        UUID.randomUUID(), failedRepair, AnalysisEvidence.digest(failedRepair)));
        badEnvelope.put("appId", appId.toString());
        mvc.perform(post(BASE + "reports/" + reportId + "/repairs").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(badEnvelope)))
                .andExpect(status().isBadRequest());

        // 第 2 次追加修复（成功），查询网页列表仍为 1 份主报告，repairs 按时间倒序排列且最新在前。
        String passedRepair = repairResult(reportId, "event", "二次修复并通过验证", "APPLIED",
                List.of(new AnalysisResult.Edit("Example.kt", "完善空安全处理")), "PASSED",
                List.of(new AnalysisResult.Command("./gradlew test", 0, "all passed")));
        submitRepair(auth, "event", reportId, UUID.randomUUID(), passedRepair, 200);

        String listUrl = "/api/v1/apps/" + appId + "/crash/events/event/analysis-reports";
        mvc.perform(get(listUrl).with(authentication(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].reportId").value(reportId.toString()))
                .andExpect(jsonPath("$[0].repairs.length()").value(2))
                .andExpect(jsonPath("$[0].repairs[0].verificationStatus").value("PASSED"))
                .andExpect(jsonPath("$[0].repairs[0].result.summary").value("二次修复并通过验证"))
                .andExpect(jsonPath("$[0].repairs[1].verificationStatus").value("FAILED"));

        // 跨应用 Token 无法向该主报告追加修复。
        UUID otherAppId = apps.create(userId, new AppCreateRequest("com.example.other.p" + UUID.randomUUID().toString().replace("-", ""))).appId();
        String otherTokenBody = mvc.perform(post("/api/v1/apps/" + otherAppId + "/query-tokens").with(authentication(owner)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"他应用\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String otherAuth = "Bearer " + mapper.readTree(otherTokenBody).path("token").asText();
        submitRepair(otherAuth, "event", reportId, UUID.randomUUID(), passedRepair, 404);

        // 填满单份报告 20 条上限后拒绝第 21 条。
        for (int i = 2; i < 20; i++) {
            submitRepair(auth, "event", reportId, UUID.randomUUID(), passedRepair, 200);
        }
        String limitError = submitRepair(auth, "event", reportId, UUID.randomUUID(), passedRepair, 409);
        assertEquals("ANALYSIS_REPAIR_LIMIT_REACHED", mapper.readTree(limitError).path("code").asText());

        // 超过 30 天的修复记录正文自动清理，原幂等重传仍返回 200。
        jdbc.update("UPDATE analysis_report_repair SET created_at=now()-interval '31 days' WHERE report_id=?", reportId);
        maintenance.sweep();
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM analysis_report_repair WHERE report_id=? AND NOT content_expired", Integer.class, reportId));
        mvc.perform(get(listUrl).with(authentication(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].repairs[0].contentExpired").value(true))
                .andExpect(jsonPath("$[0].repairs[0].result").doesNotExist());
        submitRepair(auth, "event", reportId, repairKey1, failedRepair, 200);

        // 主报告过期后禁止再追加新修复记录。
        jdbc.update("UPDATE analysis_report SET content_expired=true, result=NULL, result_text=NULL WHERE report_id=?", reportId);
        String expiredError = submitRepair(auth, "event", reportId, UUID.randomUUID(), passedRepair, 409);
        assertEquals("ANALYSIS_REPORT_EXPIRED", mapper.readTree(expiredError).path("code").asText());
    }

    /** 合成已发布栈。 */
    private CrashEventDetailResponse detail(String eventId, String message, String kind, boolean fatal) {
        return new CrashEventDetailResponse(appId, eventId, "com.example.test", Instant.parse("2026-10-01T00:00:00Z"),
                Instant.parse("2026-10-01T00:00:01Z"), "private-session", "private-process", "private-device", "1", 1,
                "probe-build", "test", "debug", "13", "synthetic", "wifi", "java.lang.IllegalStateException", "fingerprint", "1",
                "pending", new com.shanshui.apmserver.crash.api.CrashStack("raw_chain", new CrashPayload(kind, fatal,
                List.of(new ThrowableNode("java.lang.IllegalStateException", message,
                        List.of(new StackFrame("Example", "crash", "Example.kt", 2, true)))))), null, null, "mapping_missing", kind, fatal, "temporary", null, null, null, null);
    }


    /** 同一 ID 的四类现场分别取证、保存、重传，拒绝跨类型引用和挂接。 */
    @Test
    void multipleEvents() throws Exception {
        String auth = bearer(); // 同应用凭据。
        String id = UUID.randomUUID().toString(); // 故意复用标识。
        var raw = new CrashThreadStack.Stack("raw_frames", List.of(new com.shanshui.apmserver.telemetry.api.StackFrame("A", "a", null, null, null)));
        // 带未还原关联栈的 Native 现场。
        var pending = new NativeStack.JavaStack("ok", null, false, 1L, "pending", "missing_mapping", raw, null, null, null, null);
        var stack = new NativeStack("arm64-v8a", 1, null, true, null, null, List.of(),
                new NativeStack.Backtrace("unavailable", "missing", false, 1L, List.of()), pending);
        var nativeDetail = spy(detail(id, "x", "native", true)); // 同一版本物理栈。
        doReturn(new com.shanshui.apmserver.crash.api.CrashStack("native_stack", stack)).when(nativeDetail).stack();
        // 真实序列化线程对象，验证 Native 辅助栈独立于主证据。
        doReturn(mapper.readValue("""
                {"nativeThreads":{"status":"ok","threads":[{"systemTid":7,"name":"token=hidden","backtrace":["libtest.so"]}]}}
                """, com.shanshui.apmserver.crash.api.CrashDiagnosticsResponse.class)).when(nativeDetail).diagnostics();
        doReturn(new CrashAnalysisSnapshot(nativeDetail)).when(crashes).analysisSnapshot(appId, id);
        when(anrs.event(appId, id)).thenReturn(mapper.readValue("""
                {"metadata":{"schemaVersion":1,"appId":"%s","eventId":"%s","sessionId":"hidden"},
                "anr":{"mainThreadStack":"main","dispatchTimeline":{"items":["token=hidden"]},"anrInfo":{"text":"reason"},"trace":{"text":"token=hidden"}}}
                """.formatted(appId, id), com.shanshui.apmserver.anr.api.AnrEventDetailResponse.class));
        when(janks.event(appId, id)).thenReturn(mapper.readValue("""
                {"appId":"%s","eventId":"%s","anonymousDeviceId":"hidden","analysis":{"exactMessageDurationNs":1,"estimatedDurationNs":1,"estimatedUnattributedDurationNs":0,"coveredDurationNs":1,"uncoveredDurationNs":0,"expectedSampleCount":1,"parsedSampleCount":1,"missingSampleCount":0,"callTree":[],"stackDictionary":{},"sampleSlices":[{"startOffsetNs":0,"endOffsetNs":1,"stackId":"token=hidden","covered":true}]}}
                """.formatted(appId, id), com.shanshui.apmserver.jank.api.JankEventDetailResponse.class));
        when(memory.report(appId, id)).thenReturn(mapper.readValue("""
                {"eventId":"%s","paths":[],"report":{"processId":"hidden","runningInfo":{"threadList":["main"],"token":"hidden"},"leakObjects":[{"token":"hidden"}],"classInfos":[{"token":"hidden"}],"extra":{"sessionId":"hidden"}}}
                """.formatted(id), com.shanshui.apmserver.memory.api.MemoryLeakReportDetailResponse.class));
        // 实际主片段包括两个可选片段。
        var refs = java.util.Map.of("crash","native-java-stack","anr","anr-info","jank","jank-call-tree","memory-leak","memory-leak-paths");
        for (var type : refs.keySet()) {
            String base = "/api/analysis/v1/"+type+"/events/"+id+"/"; // 直连接口。
            String text = mvc.perform(get(base+"evidence").header("Authorization",auth)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.eventType").value(type)).andReturn().getResponse().getContentAsString();
            assertFalse(text.contains("hidden") || text.contains("sampleSlices") || text.contains("threadList"));
            mvc.perform(get(base+"evidence?section=unknown").header("Authorization",auth)).andExpect(status().isBadRequest());
            UUID evidence = UUID.fromString(mapper.readTree(text).path("evidenceId").asText()); // 冻结标识。
            String body = result(evidence,"Example.kt",refs.get(type),"ok").replace("\"crash\"","\""+type+"\"").replace("\"event\"","\""+id+"\"");
            var input = new com.shanshui.apmserver.agent.internal.AnalysisClientController.Submission(
                    UUID.randomUUID(),evidence,AnalysisEvidence.digest(text),body,AnalysisEvidence.digest(body));
            for (int retry=0; retry<2; retry++) {
                mvc.perform(post(base+"reports").header("Authorization",auth).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input))).andExpect(status().isOk()).andExpect(jsonPath("$.eventType").value(type));
            }
            mvc.perform(get("/api/v1/apps/"+appId+"/"+type+"/events/"+id+"/analysis-reports").with(authentication(owner)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].eventType").value(type));
        }
        // 各类型非空分区均应保留结构、过滤凭据，摘要与最终响应一致。
        assertSection(auth, id, "crash", "aux-threads", "/threads/0/name", "token=[REDACTED]");
        assertSection(auth, id, "anr", "dispatch-timeline", "/items/0", "token=[REDACTED]");
        assertSection(auth, id, "jank", "sample-slices", "/0/stackId", "token=[REDACTED]");
        assertSection(auth, id, "memory-leak", "running-info", "/token", "[REDACTED]");
        assertSection(auth, id, "memory-leak", "leak-objects", "/0/token", "[REDACTED]");
        assertSection(auth, id, "memory-leak", "class-infos", "/0/token", "[REDACTED]");
        assertSection(auth, id, "memory-leak", "raw-report", "/classInfos/0/token", "[REDACTED]");
        mvc.perform(get("/api/analysis/v1/memory-leak/events/"+id+"/evidence?section=threads").header("Authorization",auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0]").value("main"));
        mvc.perform(get("/api/analysis/v1/anr/events/"+id+"/evidence?section=trace").header("Authorization",auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content.trace.text").value("token=[REDACTED]"));
    }

    /** 核对分区身份、脱敏后的指定字段及实际响应摘要。 */
    private void assertSection(String auth, String id, String type, String section, String pointer, String expected) throws Exception {
        // 使用原始 UTF-8 响应校验摘要，避免 JSON 重新排序。
        var response = mvc.perform(get("/api/analysis/v1/" + type + "/events/" + id + "/evidence")
                        .param("section", section).header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.eventType").value(type))
                .andExpect(jsonPath("$.eventId").value(id)).andExpect(jsonPath("$.section").value(section))
                .andReturn().getResponse();
        String body = response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8); // 脱敏响应正文。
        assertFalse(body.contains("hidden"));
        assertEquals(expected, mapper.readTree(body).path("content").at(pointer).asString());
        assertEquals(AnalysisEvidence.digest(body), response.getHeader("X-Analysis-Evidence-Sha256"));
    }

    /** 空采样返回缺失，超限原文拒绝发布，仍允许读取内存主证据。 */
    @Test
    void missingAndOversizedSections() throws Exception {
        String auth = bearer(); // 当前应用的分析凭据。
        String id = UUID.randomUUID().toString(); // 仅本用例使用的事件。
        when(janks.event(appId, id)).thenReturn(mapper.readValue("""
                {"appId":"%s","eventId":"%s","anonymousDeviceId":"hidden","analysis":{"exactMessageDurationNs":1,"estimatedDurationNs":1,"estimatedUnattributedDurationNs":0,"coveredDurationNs":1,"uncoveredDurationNs":0,"expectedSampleCount":1,"parsedSampleCount":1,"missingSampleCount":0,"callTree":[],"stackDictionary":{},"sampleSlices":[]}}
                """.formatted(appId, id), com.shanshui.apmserver.jank.api.JankEventDetailResponse.class));
        mvc.perform(get("/api/analysis/v1/jank/events/" + id + "/evidence?section=sample-slices").header("Authorization", auth))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SECTION_UNAVAILABLE"));
        when(memory.report(appId, id)).thenReturn(mapper.readValue("""
                {"eventId":"%s","paths":[],"report":{"large":"%s"}}
                """.formatted(id, "x".repeat(1048576)), com.shanshui.apmserver.memory.api.MemoryLeakReportDetailResponse.class));
        String path = "/api/analysis/v1/memory-leak/events/" + id + "/evidence"; // 同一报告入口。
        mvc.perform(get(path + "?section=raw-report").header("Authorization", auth))
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("EVIDENCE_TOO_LARGE"));
        mvc.perform(get(path).header("Authorization", auth)).andExpect(status().isOk());
    }
}
