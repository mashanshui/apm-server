package com.shanshui.apmserver.agent.internal;

import com.shanshui.apmserver.platform.api.QueryValidationException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 验证 AI 分析 Skill 模板包加载、platformUrl 校验预填、0600 权限保留以及登录鉴权边界。
 */
@SpringBootTest(properties = "server.forward-headers-strategy=framework")
@AutoConfigureMockMvc
class AnalyzeSkillTests {
    /** 真实安全链与 MVC 调度。 */
    @Autowired
    private MockMvc mockMvc;
    /** 真实注入的 Skill 下载服务。 */
    @Autowired
    private AnalyzeSkillService skillService;
    /** 平台 JSON 编解码器。 */
    @Autowired
    private ObjectMapper objectMapper;

    /**
     * 验证 Gradle 打包进入类路径的模板包不包含真实凭据，且重打包后仅更新 platformUrl 并保留 0600 权限。
     */
    @Test
    void buildsPackageWithPrefilledPlatformUrlAndPreservesEntriesAndPermissions() throws Exception {
        // 先读取构建期生成的模板包，用于逐条比对非配置文件字节。
        byte[] templateBytes = new ClassPathResource(AnalyzeSkillService.DEFAULT_TEMPLATE_LOCATION)
                .getInputStream().readAllBytes();
        Map<String, byte[]> templateEntries = readZipEntries(templateBytes);
        assertThat(templateEntries).containsKey(AnalyzeSkillService.CONFIG_ENTRY_NAME);
        assertThat(templateEntries).containsKeys("apm-analyze/SKILL.md",
                "apm-analyze/references/crash.md",
                "apm-analyze/references/anr.md",
                "apm-analyze/references/jank.md",
                "apm-analyze/references/memory-leak.md");
        assertThat(templateEntries).containsKey("apm-analyze/scripts/apm_analysis.py");
        assertThat(templateEntries).containsKey("apm-analyze/worker/pyproject.toml");
        // 确认构建期打包产物中的模板配置为空，绝不泄露本地开发凭据。
        Map<String, String> templateConfig = objectMapper.readValue(
                templateEntries.get(AnalyzeSkillService.CONFIG_ENTRY_NAME),
                new TypeReference<>() { });
        assertThat(templateConfig).containsEntry("platformUrl", "").containsEntry("agentToken", "");

        // 模拟通过 Nginx 反代访问带自定义端口和部署前缀的站点。
        AnalyzeSkillService.SkillDownloadPackage downloaded = skillService.buildDownloadPackage(
                "https://apm.example.com:8443/console/", "https", "apm.example.com", 8443);
        assertThat(downloaded.fileName()).isEqualTo("apm-analyze-0.7.0.zip");
        assertThat(downloaded.platformUrl()).isEqualTo("https://apm.example.com:8443/console");

        // 校验生成的 ZIP 内容、配置字段及 0600 POSIX 权限。
        Map<String, byte[]> actualEntries = readZipEntries(downloaded.content());
        assertThat(actualEntries.keySet()).containsExactlyElementsOf(templateEntries.keySet());
        for (Map.Entry<String, byte[]> entry : templateEntries.entrySet()) {
            if (AnalyzeSkillService.CONFIG_ENTRY_NAME.equals(entry.getKey())) {
                continue;
            }
            assertThat(actualEntries.get(entry.getKey())).isEqualTo(entry.getValue());
        }
        Map<String, String> actualConfig = objectMapper.readValue(
                actualEntries.get(AnalyzeSkillService.CONFIG_ENTRY_NAME),
                new TypeReference<>() { });
        assertThat(actualConfig)
                .hasSize(2)
                .containsEntry("platformUrl", "https://apm.example.com:8443/console")
                .containsEntry("agentToken", "");
        assertThat(readEntryUnixMode(downloaded.content(), AnalyzeSkillService.CONFIG_ENTRY_NAME) & 0777)
                .isEqualTo(0600);
    }

    /** 验证显式默认端口和隐式默认端口等价，并保留 Vite 开发端口。 */
    @Test
    void acceptsEquivalentDefaultPortsAndDevelopmentOrigin() {
        assertThat(skillService.resolvePlatformUrl("https://APM.example.com:443", "https", "apm.example.com", 443))
                .isEqualTo("https://APM.example.com:443");
        assertThat(skillService.resolvePlatformUrl("http://localhost", "http", "localhost", 80))
                .isEqualTo("http://localhost");
        assertThat(skillService.resolvePlatformUrl(null, "http", "127.0.0.1", 5173))
                .isEqualTo("http://127.0.0.1:5173");
        assertThatThrownBy(() -> skillService.resolvePlatformUrl("http://localhost:5173", "http", "127.0.0.1", 5173))
                .isInstanceOf(QueryValidationException.class);
    }

    /** 验证代理还原的协议和端口用于默认配置及显式地址校验。 */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void usesExternalOriginBehindProxy(CapturedOutput output) throws Exception {
        // 模拟 Nginx 覆盖后的外部地址和已认证会话。
        MockHttpSession session = login();
        // 不提供参数时直接检查下载包内实际配置。
        byte[] zip = mockMvc.perform(get("/api/v1/agent-skills/apm-analyze/download")
                        .session(session).header("X-Forwarded-Host", "apm.example.com:8443")
                        .header("X-Forwarded-Proto", "https"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(objectMapper.readTree(readZipEntries(zip).get(AnalyzeSkillService.CONFIG_ENTRY_NAME))
                .path("platformUrl").asString()).isEqualTo("https://apm.example.com:8443");
        assertThat(output.getAll()).contains("已向登录用户分发").doesNotContain("apm.example.com");
        // 显式空白和带空白的地址也必须拒绝。
        for (String url : new String[]{"", "  ", " https://apm.example.com:8443", "http://apm.example.com:8443", "https://apm.example.com:9000",
                "https://apm.example.com", "https://other.example.com:8443"}) {
            mockMvc.perform(get("/api/v1/agent-skills/apm-analyze/download")
                            .session(session).header("X-Forwarded-Host", "apm.example.com:8443")
                            .header("X-Forwarded-Proto", "https").param("platformUrl", url))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PLATFORM_URL"));
        }
    }

    /** 验证拒绝带凭据和查询参数的地址时日志不包含原文。 */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void redactsRejectedUrls(CapturedOutput output) {
        assertThatThrownBy(() -> skillService.resolvePlatformUrl(
                "http://user:secretMarker@localhost?token=queryMarker", "http", "localhost", 80))
                .isInstanceOf(QueryValidationException.class);
        assertThat(output.getAll()).contains("拒绝非法 platformUrl").doesNotContain("secretMarker", "queryMarker");
    }

    /**
     * 验证拒绝跨主机、非法协议、带凭据或含查询片段的恶意 platformUrl。
     */
    @Test
    void rejectsCrossHostAndMalformedPlatformUrls() {
        String[] invalidUrls = {
                "https://evil.example.com",
                "https://evil.example.com:8080",
                "ftp://apm.example.com",
                "javascript:alert(1)",
                "http://user:pass@apm.example.com",
                "http://apm.example.com?token=1",
                "http://apm.example.com#frag",
                "http://apm.example.com/a/../b",
                "http://apm.example.com\\evil",
                "http://apm.example.com:",
                "http://apm.example.com:0",
        };
        for (String invalid : invalidUrls) {
            assertThatThrownBy(() -> skillService.buildDownloadPackage(invalid, "http", "apm.example.com", 80))
                    .as("应当拒绝非法 platformUrl: %s", invalid)
                    .isInstanceOf(QueryValidationException.class)
                    .extracting("code", "status")
                    .containsExactly("INVALID_PLATFORM_URL", 400);
        }
    }

    /**
     * 验证未登录拒绝 401，登录后返回 ZIP 附件与安全头，并拒绝非法或多余查询参数。
     */
    @Test
    void enforcesAuthenticationAndReturnsAttachmentHeaders() throws Exception {
        // 未登录直接下载必须返回 401 AUTH_REQUIRED。
        mockMvc.perform(get("/api/v1/agent-skills/apm-analyze/download"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));

        // 建立合法登录会话。
        MockHttpSession session = login();

        // 已登录用户传入同源地址可正常下载 ZIP 附件。
        byte[] responseBytes = mockMvc.perform(get("/api/v1/agent-skills/apm-analyze/download")
                        .session(session)
                        .header("X-Forwarded-Host", "127.0.0.1:8080")
                        .header("X-Forwarded-Proto", "http")
                        .param("platformUrl", "http://127.0.0.1:8080"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/zip"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                        org.hamcrest.Matchers.containsString("apm-analyze-0.7.0.zip")))
                .andReturn()
                .getResponse()
                .getContentAsByteArray();
        Map<String, byte[]> entries = readZipEntries(responseBytes);
        Map<String, String> config = objectMapper.readValue(
                entries.get(AnalyzeSkillService.CONFIG_ENTRY_NAME),
                new TypeReference<>() { });
        assertThat(config).containsEntry("platformUrl", "http://127.0.0.1:8080").containsEntry("agentToken", "");

        // 传入额外查询参数返回 400 INVALID_PARAMETER。
        mockMvc.perform(get("/api/v1/agent-skills/apm-analyze/download")
                        .session(session)
                        .header("X-Forwarded-Host", "127.0.0.1:8080")
                        .header("X-Forwarded-Proto", "http")
                        .param("platformUrl", "http://127.0.0.1:8080")
                        .param("extra", "1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));

        // 传入跨主机地址返回 400 INVALID_PLATFORM_URL。
        mockMvc.perform(get("/api/v1/agent-skills/apm-analyze/download")
                        .session(session)
                        .param("platformUrl", "https://evil.example.com"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PLATFORM_URL"));
    }

    /**
     * 使用测试引导管理员账号建立登录会话。
     *
     * @return 已认证的模拟 HTTP 会话
     * @throws Exception 请求失败时抛出
     */
    private MockHttpSession login() throws Exception {
        return (MockHttpSession) mockMvc.perform(post("/api/v1/auth/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"test@example.com\",\"password\":\"Test-password-123!\"}"))
                .andExpect(status().isOk())
                .andReturn()
                .getRequest()
                .getSession(false);
    }

    /**
     * 读取 ZIP 内存字节中的所有条目内容。
     *
     * @param zipBytes ZIP 字节数组
     * @return 按条目名保序映射的字节表
     * @throws IOException 解析失败时抛出
     */
    private Map<String, byte[]> readZipEntries(byte[] zipBytes) throws IOException {
        Map<String, byte[]> result = new LinkedHashMap<>();
        try (SeekableInMemoryByteChannel channel = new SeekableInMemoryByteChannel(zipBytes);
             ZipFile zipFile = ZipFile.builder().setSeekableByteChannel(channel).get()) {
            var entries = zipFile.getEntries();
            while (entries.hasMoreElements()) {
                ZipArchiveEntry entry = entries.nextElement();
                try (InputStream stream = zipFile.getInputStream(entry)) {
                    result.put(entry.getName(), stream.readAllBytes());
                }
            }
        }
        return result;
    }

    /**
     * 读取 ZIP 中指定条目的 Unix 权限模式位。
     *
     * @param zipBytes ZIP 字节数组
     * @param entryName 条目路径
     * @return Unix 模式位
     * @throws IOException 解析失败时抛出
     */
    private int readEntryUnixMode(byte[] zipBytes, String entryName) throws IOException {
        try (SeekableInMemoryByteChannel channel = new SeekableInMemoryByteChannel(zipBytes);
             ZipFile zipFile = ZipFile.builder().setSeekableByteChannel(channel).get()) {
            ZipArchiveEntry entry = zipFile.getEntry(entryName);
            assertThat(entry).isNotNull();
            assertThat(entry.getPlatform()).isEqualTo(ZipArchiveEntry.PLATFORM_UNIX);
            return entry.getUnixMode();
        }
    }
}
