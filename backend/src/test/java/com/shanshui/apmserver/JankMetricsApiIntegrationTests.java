package com.shanshui.apmserver;

import com.shanshui.apmserver.identity.internal.persistence.ApmAppRepository;
import com.shanshui.apmserver.jank.internal.persistence.InMemoryJankEventRepository;
import com.shanshui.apmserver.identity.internal.persistence.AppMemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class JankMetricsApiIntegrationTests extends AppIngestApiTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private InMemoryJankEventRepository repository;

    @Autowired
    private ApmAppRepository appRepository;

    @Autowired
    private AppMemberRepository memberRepository;

    /** 只模拟查询超限，验证 HTTP 层不返回部分数据。 */
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    private com.shanshui.apmserver.jank.internal.persistence.InMemoryJankMetricsRepository queries;

    /** 数据库超限保持稳定错误码。 */
    @Test
    void reportsBudgetErrors() throws Exception {
        // 共用已授权会话。
        var session = loginAndCreateDemoApp();
        for (int code : new int[]{408, 422}) {
            // 超时与资源用尽分别报告。
            String reason = code == 408 ? "QUERY_TIMEOUT" : "QUERY_RESOURCE_LIMIT";
            org.mockito.Mockito.doThrow(new com.shanshui.apmserver.platform.api.QueryValidationException(reason, reason, code))
                    .when(queries).querySuspensionTrend(org.mockito.ArgumentMatchers.any());
            mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/apps/" + appId() + "/jank-metrics/trend")
                            .param("metric", "suspension_rate").param("interval", "day").session(session))
                    .andExpect(status().is(code)).andExpect(jsonPath("$.code").value(reason));
        }
    }

    /** 混合分派保留原索引，非法项不占编号，同批重放只返回重复或冲突。 */
    @Test
    void dispatchesByOriginalPosition() throws Exception {
        // 使用固定时间，确保重试可比较。
        long now = System.currentTimeMillis();
        // 两条业务错误同属第三项。
        String bad = suspensionJson("shared", now, "frame-metrics-v1", 1000, 1200)
                .replace("thresholdMs\":200", "thresholdMs\":300");
        // 验证其他领域仍按原分派接收。
        String start = frameJson("start", now, "scene", "fps-v1", 50)
                .replace("frame_scene_summary", "app_start").split(",\"frameSceneSummary\"")[0] + "}";
        // 规范化后的相同编号。
        String good = suspensionJson("shared", now, "frame-metrics-v1", 1000, 500);
        // 最后一条改变载荷，不能被等价副本遮蔽。
        String body = "{\"requestId\":\"mixed\",\"events\":[" + String.join(",",
                frameJson("fps", now, "scene", "fps-v1", 50), start, bad, good,
                good.replace("shared", " shared "), good.replace(":500,", ":400,")) + "]}";
        repository.setAvailable(false);
        try {
            mockMvc.perform(MockMvcRequestBuilders.post("/ingest/v1/batches").header("X-App-Key", appKey())
                            .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isServiceUnavailable());
        } finally {
            repository.setAvailable(true);
        }
        for (int accepted : new int[]{3, 0}) {
            mockMvc.perform(MockMvcRequestBuilders.post("/ingest/v1/batches").header("X-App-Key", appKey())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(accepted))
                    .andExpect(jsonPath("$.duplicate").value(4 - accepted)).andExpect(jsonPath("$.rejected").value(2))
                    .andExpect(jsonPath("$.errors[0].index").value(2)).andExpect(jsonPath("$.errors[1].index").value(2))
                    .andExpect(jsonPath("$.errors[2].index").value(5))
                    .andExpect(jsonPath("$.errors[2].code").value("EVENT_ID_CONFLICT"));
        }
    }

    @BeforeEach
    void clearRepository() {
        repository.clear();
        memberRepository.deleteAll();
        appRepository.deleteAll();
        resetAppCredential("com.example.app");
    }

    /** 封顶的多帧区间和零样本应先合并分母再计算设备日。 */
    @Test
    void combinesCappedAndZeroSegments() throws Exception {
        // 固定两条记录的接收日，避免测试跨午夜。
        long now = System.currentTimeMillis() - 1000;
        // 第二段没有慢帧。
        String zero = suspensionJson("quiet", now, "frame-metrics-v1", 1000, 0)
                .replace("\"suspensionCount\":2", "\"suspensionCount\":0");
        mockMvc.perform(MockMvcRequestBuilders.post("/ingest/v1/batches")
                        .header("X-App-Key", appKey()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"cap\",\"events\":["
                                + suspensionJson("cap", now, "frame-metrics-v1", 1000, 1000) + "," + zero + "]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(2));
        // 设备日为 3600 × 1000 / 2000。
        var session = loginAndCreateDemoApp();
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/apps/" + appId() + "/jank-metrics/suspension-rate")
                        .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metrics[0].averageSecondsPerHour").value(1800.0));
    }

    @Test
    void authorizedMemberCanQueryFpsSuspensionAndDimensions() throws Exception {
        long now = System.currentTimeMillis();
        String body = "{\"requestId\":\"metrics\",\"events\":["
                + frameJson("frame-api", now, "checkout", "fps-v1", 50.0)
                + "," + suspensionJson("susp-api", now, "suspension-v1", 3600000, 2000)
                + "]}";
        mockMvc.perform(MockMvcRequestBuilders.post("/ingest/v1/batches")
                        .header("X-App-Key", appKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(2));

        MockHttpSession session = loginAndCreateDemoApp();
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/apps/" + appId() + "/jank-metrics/fps")
                        .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.metrics[0].algorithmVersion").value("fps-v1"))
                .andExpect(jsonPath("$.metrics[0].p50Fps").value(50.0));
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/apps/" + appId() + "/jank-metrics/suspension-rate")
                        .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.metrics[0].averageSecondsPerHour").value(2.0));
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/apps/" + appId() + "/jank-metrics/dimensions")
                        .param("metric", "fps").param("dimension", "scene").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points[0].dimensionValue").value("checkout"));
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/apps/" + appId() + "/jank-metrics/dimensions")
                        .param("metric", "suspension_rate").param("dimension", "scene").session(session))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DIMENSION"));
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/apps/" + appId() + "/jank-metrics/trend")
                        .param("metric", "fps").param("interval", "hour").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metric").value("fps"))
                .andExpect(jsonPath("$.interval").value("hour"))
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.points[0].algorithmVersion").value("fps-v1"))
                .andExpect(jsonPath("$.points[0].p50Fps").value(50.0))
                .andExpect(jsonPath("$.points[0].averageSecondsPerHour").isEmpty());
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/apps/" + appId() + "/jank-metrics/trend")
                        .param("metric", "suspension_rate").param("interval", "day").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points[0].validRecords").value(1))
                .andExpect(jsonPath("$.points[0].averageSecondsPerHour").value(2.0))
                .andExpect(jsonPath("$.points[0].averageFps").isEmpty());
    }

    @Test
    void metricsRequireSessionAndAppMembership() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/apps/" + appId() + "/jank-metrics/fps"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/apps/" + appId() + "/jank-metrics/trend")
                        .param("metric", "fps").param("interval", "hour"))
                .andExpect(status().isUnauthorized());
        MockHttpSession session = loginAndCreateDemoApp();
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/apps/" + java.util.UUID.randomUUID() + "/jank-metrics/fps")
                        .session(session).header("X-App-Id", "demo-app"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("APP_NOT_FOUND"));
        mockMvc.perform(MockMvcRequestBuilders.get("/api/v1/apps/" + java.util.UUID.randomUUID() + "/jank-metrics/trend")
                        .param("metric", "fps").param("interval", "hour").session(session)
                        .header("X-App-Id", "demo-app"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("APP_NOT_FOUND"));
    }

    @Test
    void trendRejectsInvalidMetricIntervalRangeLimitAndTimeout() throws Exception {
        MockHttpSession session = loginAndCreateDemoApp();
        String path = "/api/v1/apps/" + appId() + "/jank-metrics/trend";
        mockMvc.perform(MockMvcRequestBuilders.get(path)
                        .param("metric", "cpu").param("interval", "day").session(session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_METRIC"));
        mockMvc.perform(MockMvcRequestBuilders.get(path)
                        .param("metric", "fps").param("interval", "week").session(session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INTERVAL"));
        mockMvc.perform(MockMvcRequestBuilders.get(path)
                        .param("metric", "suspension_rate").param("interval", "hour").session(session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INTERVAL"));
        mockMvc.perform(MockMvcRequestBuilders.get(path)
                        .param("metric", "fps").param("interval", "hour")
                        .param("from", "2026-01-01T00:00:00Z").param("to", "2026-03-01T00:00:00Z")
                        .session(session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("TIME_RANGE_TOO_LARGE"));
        mockMvc.perform(MockMvcRequestBuilders.get(path)
                        .param("metric", "fps").param("interval", "hour").param("limit", "501").session(session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_LIMIT"));
        mockMvc.perform(MockMvcRequestBuilders.get(path)
                        .param("metric", "fps").param("interval", "hour").param("timeoutMs", "5001").session(session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_TIMEOUT"));
    }

    private MockHttpSession loginAndCreateDemoApp() throws Exception {
        MvcResult login = mockMvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/login")
                        .with(SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"test@example.com\",\"password\":\"Test-password-123!\"}"))
                .andExpect(status().isOk()).andReturn();
        MockHttpSession session = (MockHttpSession) login.getRequest().getSession(false);
        return session;
    }

    private String frameJson(String eventId, long occurredAt, String scene, String algorithm, double fps) {
        return "{\"schemaVersion\":2,\"eventId\":\"" + eventId + "\",\"eventType\":\"frame_scene_summary\"," 
                + "\"occurredAt\":" + occurredAt + ",\"sessionId\":\"session-metrics\",\"processId\":\"11111111-1111-4111-8111-111111111111\",\"anonymousDeviceId\":\"device-metrics\","
                + "\"packageName\":\"com.example.app\",\"appVersion\":\"1.0\",\"versionCode\":1,\"buildId\":\"build\","
                + "\"environment\":\"production\",\"channel\":\"official\",\"osVersion\":\"16\",\"deviceModel\":\"Pixel\","
                + "\"frameSceneSummary\":{\"scene\":\"" + scene + "\",\"algorithmVersion\":\"" + algorithm
                + "\",\"activeDurationMs\":1000,\"uiRefreshFrameCount\":50,\"refreshRateHz\":60,\"normalizedFps60\":" + fps + "}}";
    }

    private String suspensionJson(String eventId, long occurredAt, String algorithm,
                                  long foregroundMs, long suspensionMs) {
        return "{\"schemaVersion\":2,\"eventId\":\"" + eventId + "\",\"eventType\":\"foreground_suspension_summary\"," 
                + "\"occurredAt\":" + occurredAt + ",\"sessionId\":\"session-metrics\",\"processId\":\"11111111-1111-4111-8111-111111111111\",\"anonymousDeviceId\":\"device-metrics\","
                + "\"packageName\":\"com.example.app\",\"appVersion\":\"1.0\",\"versionCode\":1,\"buildId\":\"build\","
                + "\"environment\":\"production\",\"channel\":\"official\",\"osVersion\":\"16\",\"deviceModel\":\"Pixel\","
                + "\"foregroundSuspensionSummary\":{\"algorithmVersion\":\"" + algorithm + "\",\"foregroundDurationMs\":"
                + foregroundMs + ",\"suspensionDurationMs\":" + suspensionMs + ",\"suspensionCount\":2,\"thresholdMs\":200}}";
    }
}
