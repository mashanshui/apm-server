package com.shanshui.apmserver.sdkconfig;

import com.shanshui.apmserver.bootstrap.internal.web.ApiExceptionHandler;
import com.shanshui.apmserver.identity.api.AppAccessControl;
import com.shanshui.apmserver.identity.api.AppKeyAuthentication;
import com.shanshui.apmserver.identity.api.AppRoleDeniedException;
import com.shanshui.apmserver.identity.api.AuthenticatedApp;
import com.shanshui.apmserver.identity.api.InvalidAppKeyException;
import com.shanshui.apmserver.sdkconfig.internal.application.AppSdkConfigService;
import com.shanshui.apmserver.sdkconfig.internal.domain.SdkConfigValidator;
import com.shanshui.apmserver.sdkconfig.internal.domain.SdkRemoteConfigPayload;
import com.shanshui.apmserver.sdkconfig.internal.persistence.AppSdkConfigRecord;
import com.shanshui.apmserver.sdkconfig.internal.persistence.AppSdkConfigRepository;
import com.shanshui.apmserver.sdkconfig.internal.web.AppSdkConfigController;
import com.shanshui.apmserver.sdkconfig.internal.web.ClientSdkConfigController;
import com.shanshui.apmserver.sdkconfig.internal.web.SdkConfigExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MockMvc 验证管理端 CRUD 权限与客户端拉取鉴权/ETag 304 协议。
 */
class AppSdkConfigControllerTests {

    /** 测试应用 ID。 */
    private final UUID appId = UUID.randomUUID();
    /** 测试用户 ID。 */
    private final UUID userId = UUID.randomUUID();
    /** 测试应用包名。 */
    private static final String PACKAGE_NAME = "com.shanshui.demo";
    /** 测试 App Key。 */
    private static final String VALID_APP_KEY = "valid-app-key";

    /** 权限控制桩。 */
    private AppAccessControl accessControl;
    /** App Key 认证桩。 */
    private AppKeyAuthentication appKeyAuthentication;
    /** MockMvc 实例。 */
    private MockMvc mockMvc;
    /** JSON 序列化器。 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        accessControl = mock(AppAccessControl.class);
        appKeyAuthentication = mock(AppKeyAuthentication.class);
        Map<UUID, AppSdkConfigRecord> store = new HashMap<>();
        AppSdkConfigRepository repository = new AppSdkConfigRepository() {
            @Override
            public Optional<AppSdkConfigRecord> findByAppId(UUID id) {
                return Optional.ofNullable(store.get(id));
            }

            @Override
            public AppSdkConfigRecord upsertIncrementVersion(
                    UUID id, boolean customized, String configJson, UUID updatedBy, Instant updatedAt) {
                AppSdkConfigRecord prev = store.get(id);
                long nextVer = prev == null ? 1L : prev.version() + 1L;
                AppSdkConfigRecord record = new AppSdkConfigRecord(
                        id, nextVer, customized, configJson, updatedBy, updatedAt);
                store.put(id, record);
                return record;
            }
        };
        AppSdkConfigService service = new AppSdkConfigService(
                repository,
                new SdkConfigValidator(),
                objectMapper,
                Clock.fixed(Instant.parse("2026-12-06T08:00:00Z"), ZoneOffset.UTC)
        );
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new AppSdkConfigController(accessControl, service),
                        new ClientSdkConfigController(appKeyAuthentication, service)
                )
                .setControllerAdvice(new SdkConfigExceptionHandler(), new ApiExceptionHandler())
                .build();
    }

    @Test
    void consoleGetPutDeleteAndReadOnlyMemberFlow() throws Exception {
        doNothing().when(accessControl).requireView(eq(appId), any());
        doNothing().when(accessControl).requireEdit(eq(appId), any());
        when(accessControl.requireUserId(any())).thenReturn(userId);

        // 1. 默认态读取
        mockMvc.perform(get("/api/v1/apps/{appId}/sdk-config", appId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.customized").value(false))
                .andExpect(jsonPath("$.config.memoryLeak.heapThreshold").value(0.9))
                .andExpect(jsonPath("$.config.memoryLeak.threadThreshold").value(50))
                .andExpect(jsonPath("$.config.memoryLeak.fdThreshold").value(300))
                .andExpect(jsonPath("$.config.memoryLeak.vssSizeThreshold").doesNotExist())
                .andExpect(jsonPath("$.config.memoryLeak.loopIntervalMillis").value(5_000))
                .andExpect(jsonPath("$.canEdit").value(true));

        // 2. 更新配置
        SdkRemoteConfigPayload defaults = SdkRemoteConfigPayload.defaults();
        SdkRemoteConfigPayload updated = new SdkRemoteConfigPayload(
                defaults.crash(),
                new SdkRemoteConfigPayload.AnrRemoteConfig(true, true, 0.3, 60_000L),
                defaults.jank(),
                defaults.fps(),
                defaults.memory(),
                defaults.memoryLeak()
        );
        mockMvc.perform(put("/api/v1/apps/{appId}/sdk-config", appId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updated)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.customized").value(true))
                .andExpect(jsonPath("$.config.memoryLeak.heapThreshold").value(0.9))
                .andExpect(jsonPath("$.config.memoryLeak.threadThreshold").value(50))
                .andExpect(jsonPath("$.config.anr.sampleRate").value(0.3));

        // 发布后的客户端视图同样保留 APM 原有阈值。
        when(appKeyAuthentication.authenticate(VALID_APP_KEY))
                .thenReturn(new AuthenticatedApp(appId, PACKAGE_NAME));
        mockMvc.perform(get("/ingest/v1/sdk-config")
                        .header("X-App-Key", VALID_APP_KEY)
                        .header("X-Package-Name", PACKAGE_NAME))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.config.memoryLeak.heapThreshold").value(0.9))
                .andExpect(jsonPath("$.config.memoryLeak.threadThreshold").value(50))
                .andExpect(jsonPath("$.config.memoryLeak.fdThreshold").value(300));

        // 3. 恢复默认
        mockMvc.perform(delete("/api/v1/apps/{appId}/sdk-config", appId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.customized").value(false))
                .andExpect(jsonPath("$.config.memoryLeak.fdThreshold").value(300))
                .andExpect(jsonPath("$.config.memoryLeak.maxOverThresholdCount").value(1));

        // 4. 只读成员 GET 返回 canEdit=false，PUT 返回 403
        doThrow(new AppRoleDeniedException()).when(accessControl).requireEdit(eq(appId), any());
        mockMvc.perform(get("/api/v1/apps/{appId}/sdk-config", appId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canEdit").value(false));

        mockMvc.perform(put("/api/v1/apps/{appId}/sdk-config", appId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updated)))
                .andExpect(status().isForbidden());
    }

    @Test
    void consoleRejectsInvalidPayloadAndCrashSampleRateWith400() throws Exception {
        doNothing().when(accessControl).requireEdit(eq(appId), any());
        when(accessControl.requireUserId(any())).thenReturn(userId);

        SdkRemoteConfigPayload defaults = SdkRemoteConfigPayload.defaults();
        SdkRemoteConfigPayload invalid = new SdkRemoteConfigPayload(
                new SdkRemoteConfigPayload.CrashRemoteConfig(true, true, 30_000L, 100),
                defaults.anr(),
                defaults.jank(),
                defaults.fps(),
                defaults.memory(),
                defaults.memoryLeak()
        );
        mockMvc.perform(put("/api/v1/apps/{appId}/sdk-config", appId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalid)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_SDK_CONFIG"))
                .andExpect(jsonPath("$.errors[0].field").value("crash.batchSize"));

        String unknownFieldBody = """
                {
                  "crash": {
                    "enabled": true,
                    "nativeEnabled": true,
                    "uploadIntervalMillis": 30000,
                    "batchSize": 20,
                    "sampleRate": 0.5
                  }
                }
                """;
        mockMvc.perform(put("/api/v1/apps/{appId}/sdk-config", appId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(unknownFieldBody))
                .andExpect(status().isBadRequest());
    }

    /** 错误的 JSON 类型不能被自动转换并写入已发布配置。 */
    @Test
    void consoleRejectsCoercedJsonTypesWithoutChangingVersion() throws Exception {
        doNothing().when(accessControl).requireView(eq(appId), any());
        doNothing().when(accessControl).requireEdit(eq(appId), any());
        when(accessControl.requireUserId(any())).thenReturn(userId);

        // 先发布一份有效配置，便于检查错误请求是否意外改写。
        String valid = objectMapper.writeValueAsString(SdkRemoteConfigPayload.defaults());
        mockMvc.perform(put("/api/v1/apps/{appId}/sdk-config", appId)
                        .contentType(MediaType.APPLICATION_JSON).content(valid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        // 分别覆盖整数字符串、浮点数转整数、布尔字符串与采样率字符串。
        for (int scenario = 0; scenario < 4; scenario++) {
            // 每个场景从有效载荷独立构造，避免前一场景的变更相互影响。
            ObjectNode invalid = (ObjectNode) objectMapper.readTree(valid);
            ObjectNode crash = (ObjectNode) invalid.get("crash");
            ObjectNode fps = (ObjectNode) invalid.get("fps");
            // 接口错误响应应指出实际出现类型错误的字段。
            String expectedField;
            switch (scenario) {
                case 0 -> { crash.put("batchSize", "20"); expectedField = "crash.batchSize"; }
                case 1 -> { crash.put("batchSize", 20.5); expectedField = "crash.batchSize"; }
                case 2 -> { crash.put("enabled", "true"); expectedField = "crash.enabled"; }
                default -> { fps.put("sampleRate", "0.5"); expectedField = "fps.sampleRate"; }
            }
            mockMvc.perform(put("/api/v1/apps/{appId}/sdk-config", appId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(invalid)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_SDK_CONFIG"))
                    .andExpect(jsonPath("$.errors[0].field").value(expectedField));
        }
        mockMvc.perform(get("/api/v1/apps/{appId}/sdk-config", appId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.config.crash.batchSize").value(20));

        // 浮点字段接受合法 JSON 数字，即使调用方将 1.0 写为 1。
        ObjectNode numericSample = (ObjectNode) objectMapper.readTree(valid);
        ((ObjectNode) numericSample.get("fps")).put("sampleRate", 1);
        mockMvc.perform(put("/api/v1/apps/{appId}/sdk-config", appId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(numericSample)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2));
    }

    /** 管理端仅发布 KOOM 2.2.5 能完整执行的分析周期和字段。 */
    @Test
    void limitsPublishedLeakConfigToSupportedKoomParameters() throws Exception {
        doNothing().when(accessControl).requireView(eq(appId), any());
        doNothing().when(accessControl).requireEdit(eq(appId), any());
        when(accessControl.requireUserId(any())).thenReturn(userId);
        /** 以完整的默认载荷为基础逐项修改 KOOM 边界。 */
        ObjectNode payload = objectMapper.valueToTree(SdkRemoteConfigPayload.defaults());
        /** 单独访问内存泄漏配置区域。 */
        ObjectNode leak = (ObjectNode) payload.get("memoryLeak");
        leak.put("analysisPeriodPerVersionMillis", (long) Integer.MAX_VALUE);
        mockMvc.perform(put("/api/v1/apps/{appId}/sdk-config", appId)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.config.memoryLeak.analysisPeriodPerVersionMillis").value(Integer.MAX_VALUE));

        leak.put("analysisPeriodPerVersionMillis", (long) Integer.MAX_VALUE + 1L);
        mockMvc.perform(put("/api/v1/apps/{appId}/sdk-config", appId)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("memoryLeak.analysisPeriodPerVersionMillis"));
        leak.put("analysisPeriodPerVersionMillis", (long) Integer.MAX_VALUE);
        leak.put("vssSizeThreshold", 1_000_000);
        mockMvc.perform(put("/api/v1/apps/{appId}/sdk-config", appId)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/apps/{appId}/sdk-config", appId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));
    }

    @Test
    void clientFetchSupportsAuthPackageMatchAndEtag304() throws Exception {
        when(appKeyAuthentication.authenticate(VALID_APP_KEY))
                .thenReturn(new AuthenticatedApp(appId, PACKAGE_NAME));
        when(appKeyAuthentication.authenticate("bad-key"))
                .thenThrow(new InvalidAppKeyException());

        // 1. 首次拉取 200 + ETag "0"
        mockMvc.perform(get("/ingest/v1/sdk-config")
                        .header("X-App-Key", VALID_APP_KEY)
                        .header("X-Package-Name", PACKAGE_NAME))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.customized").value(false));

        // 2. 命中 If-None-Match 返回 304
        mockMvc.perform(get("/ingest/v1/sdk-config")
                        .header("X-App-Key", VALID_APP_KEY)
                        .header("X-Package-Name", PACKAGE_NAME)
                        .header(HttpHeaders.IF_NONE_MATCH, "\"0\""))
                .andExpect(status().isNotModified())
                .andExpect(header().string(HttpHeaders.ETAG, "\"0\""));

        // 3. App Key 无效返回 401
        mockMvc.perform(get("/ingest/v1/sdk-config")
                        .header("X-App-Key", "bad-key")
                        .header("X-Package-Name", PACKAGE_NAME))
                .andExpect(status().isUnauthorized());

        // 4. 包名不匹配返回 403
        mockMvc.perform(get("/ingest/v1/sdk-config")
                        .header("X-App-Key", VALID_APP_KEY)
                        .header("X-Package-Name", "com.other.app"))
                .andExpect(status().isForbidden());
    }
}
