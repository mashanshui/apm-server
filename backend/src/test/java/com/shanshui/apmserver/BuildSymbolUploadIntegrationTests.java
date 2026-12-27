package com.shanshui.apmserver;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实 PostgreSQL 与嵌入式 Servlet 容器测试：验证受限构建符号上传契约、
 * NativeUploadFilter 预鉴权、权限隔离以及网页管理员替换/删除后的审计来源切换。
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.autoconfigure.exclude=",
        "spring.session.jdbc.initialize-schema=never",
        "server.address=127.0.0.1",
        "spring.servlet.multipart.max-file-size=256MB",
        "spring.servlet.multipart.max-request-size=260MB"
})
class BuildSymbolUploadIntegrationTests {

    /** 隔离测试 PostgreSQL 容器。 */
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    /** 隔离测试符号表目录。 */
    private static final Path SYMBOL_DIR = Path.of(
            System.getProperty("java.io.tmpdir"), "build-symbol-upload-it-" + UUID.randomUUID());

    /** 第一份合法 R8 mapping。 */
    private static final byte[] FIRST_MAPPING = "com.example.App -> a:\n".getBytes(StandardCharsets.UTF_8);
    /** 第二份不同内容的合法 R8 mapping。 */
    private static final byte[] SECOND_MAPPING = "com.example.App -> b:\n".getBytes(StandardCharsets.UTF_8);

    /** 当前测试服务随机端口。 */
    @LocalServerPort
    private int port;
    /** JSON 序列化工具。 */
    @Autowired
    private ObjectMapper mapper;
    /** 真实数据库核验工具。 */
    @Autowired
    private JdbcTemplate jdbc;

    /** 网页管理员会话 Cookie 管理器。 */
    private CookieManager cookies;
    /** 真实 HTTP 客户端。 */
    private HttpClient http;
    /** 当前测试应用 ID。 */
    private String appId;
    /** 当前测试应用包名。 */
    private String packageName;
    /** 当前测试应用 X-App-Key。 */
    private String appKey;

    /** 注册隔离数据库和符号存储路径。 */
    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("apm.symbol.directory", SYMBOL_DIR::toString);
    }

    /** 每个测试登录引导管理员并创建独立应用与 App Key。 */
    @BeforeEach
    void setUpApp() throws Exception {
        cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        packageName = "com.example.build" + UUID.randomUUID().toString().substring(0, 8);
        assertEquals(200, jsonRequest("POST", "/api/v1/auth/login",
                "{\"email\":\"test@example.com\",\"password\":\"Test-password-123!\"}", true).statusCode());
        HttpResponse<String> created = jsonRequest("POST", "/api/v1/apps",
                "{\"packageName\":\"" + packageName + "\"}", true);
        assertEquals(201, created.statusCode(), created.body());
        appId = mapper.readTree(created.body()).path("appId").asText();
        HttpResponse<String> cred = jsonRequest("GET", "/api/v1/apps/" + appId + "/ingest-credential", null, true);
        assertEquals(200, cred.statusCode(), cred.body());
        appKey = mapper.readTree(cred.body()).path("appKey").asText();
    }

    /** 验证构建上传 mapping 的新建、同内容幂等、冲突 409、缺失 buildId、包名不匹配、无效 Key 及网页权限隔离。 */
    @Test
    void enforcesBuildMappingUploadContractAndWebAuditTransition() throws Exception {
        // 1. 无效或缺失 X-App-Key 返回 401 INVALID_APP_KEY。
        HttpResponse<String> invalidKey = buildMultipart("/ingest/v1/symbols", "invalid-key",
                Map.of("packageName", packageName, "appVersion", "1.0.0", "buildId", "1.0.0-1-aaa"),
                "mapping.txt", "text/plain", FIRST_MAPPING);
        assertEquals(401, invalidKey.statusCode(), invalidKey.body());
        assertEquals("INVALID_APP_KEY", mapper.readTree(invalidKey.body()).path("code").asText());

        // 2. 缺失或空白 buildId 返回 400 INVALID_BUILD_ID，禁止写入版本默认 mapping。
        HttpResponse<String> missingBuildId = buildMultipart("/ingest/v1/symbols", appKey,
                Map.of("packageName", packageName, "appVersion", "1.0.0"),
                "mapping.txt", "text/plain", FIRST_MAPPING);
        assertEquals(400, missingBuildId.statusCode(), missingBuildId.body());
        assertEquals("INVALID_BUILD_ID", mapper.readTree(missingBuildId.body()).path("code").asText());

        HttpResponse<String> blankBuildId = buildMultipart("/ingest/v1/symbols", appKey,
                Map.of("packageName", packageName, "appVersion", "1.0.0", "buildId", "   "),
                "mapping.txt", "text/plain", FIRST_MAPPING);
        assertEquals(400, blankBuildId.statusCode(), blankBuildId.body());
        assertEquals("INVALID_BUILD_ID", mapper.readTree(blankBuildId.body()).path("code").asText());

        // 3. 包名不匹配返回 403 PACKAGE_NAME_MISMATCH。
        HttpResponse<String> wrongPackage = buildMultipart("/ingest/v1/symbols", appKey,
                Map.of("packageName", "com.other.app", "appVersion", "1.0.0", "buildId", "1.0.0-1-aaa"),
                "mapping.txt", "text/plain", FIRST_MAPPING);
        assertEquals(403, wrongPackage.statusCode(), wrongPackage.body());
        assertEquals("PACKAGE_NAME_MISMATCH", mapper.readTree(wrongPackage.body()).path("code").asText());

        // 4. 仅持 X-App-Key 不能访问网页符号管理接口（无 Session）。
        HttpClient statelessClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        HttpResponse<String> webListWithKey = statelessClient.send(
                HttpRequest.newBuilder(uri("/api/v1/apps/" + appId + "/symbols"))
                        .header("X-App-Key", appKey)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, webListWithKey.statusCode(), webListWithKey.body());

        // 5. 合法首次上传返回 201，记录来源 BUILD_PLUGIN 且 uploadedBy 为空，唤醒后台符号化。
        HttpResponse<String> created = buildMultipart("/ingest/v1/symbols", appKey,
                Map.of("packageName", packageName, "appVersion", "1.0.0", "buildId", "1.0.0-1-aaa"),
                "mapping.txt", "text/plain", FIRST_MAPPING);
        assertEquals(201, created.statusCode(), created.body());
        JsonNode createdBody = mapper.readTree(created.body());
        String symbolId = createdBody.path("symbolId").asText();
        assertEquals("BUILD_PLUGIN", createdBody.path("uploadSource").asText());
        assertTrue(createdBody.path("uploadedBy").isNull());
        assertEquals("build", createdBody.path("mappingScope").asText());
        assertEquals("1.0.0-1-aaa", createdBody.path("buildId").asText());
        assertEquals(1, createdBody.path("revision").asInt());
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM app_symbol_file_audit WHERE symbol_id=? AND actor_source='BUILD_PLUGIN' AND changed_by IS NULL",
                Integer.class, UUID.fromString(symbolId)));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM crash_symbolication_job WHERE app_id=? AND app_version='1.0.0' AND crash_kind='jvm'",
                Integer.class, UUID.fromString(appId)));

        // 6. 同内容幂等重试返回 200，不增加修订号也不新增审计。
        HttpResponse<String> idempotent = buildMultipart("/ingest/v1/symbols", appKey,
                Map.of("packageName", packageName, "appVersion", "1.0.0", "buildId", "1.0.0-1-aaa"),
                "mapping.txt", "text/plain", FIRST_MAPPING);
        assertEquals(200, idempotent.statusCode(), idempotent.body());
        assertEquals(1, mapper.readTree(idempotent.body()).path("revision").asInt());
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM app_symbol_file_audit WHERE symbol_id=?",
                Integer.class, UUID.fromString(symbolId)));

        // 7. 同 buildId 不同内容返回 409 SYMBOL_CONFLICT。
        HttpResponse<String> conflict = buildMultipart("/ingest/v1/symbols", appKey,
                Map.of("packageName", packageName, "appVersion", "1.0.0", "buildId", "1.0.0-1-aaa"),
                "mapping.txt", "text/plain", SECOND_MAPPING);
        assertEquals(409, conflict.statusCode(), conflict.body());
        assertEquals("SYMBOL_CONFLICT", mapper.readTree(conflict.body()).path("code").asText());

        // 8. 网页管理员替换构建上传的记录后，来源切换为 WEB 且审计准确记录真实管理员 UUID。
        HttpResponse<String> replaced = webMultipart("PUT", "/api/v1/apps/" + appId + "/symbols/" + symbolId,
                Map.of("expectedRevision", "1"), "mapping.txt", "text/plain", SECOND_MAPPING);
        assertEquals(200, replaced.statusCode(), replaced.body());
        JsonNode replacedBody = mapper.readTree(replaced.body());
        assertEquals(2, replacedBody.path("revision").asInt());
        assertEquals("WEB", replacedBody.path("uploadSource").asText());
        assertTrue(replacedBody.path("uploadedBy").isTextual());
        UUID adminUserId = UUID.fromString(replacedBody.path("uploadedBy").asText());
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM app_symbol_file_audit WHERE symbol_id=? AND new_revision=1 AND actor_source='BUILD_PLUGIN' AND changed_by IS NULL",
                Integer.class, UUID.fromString(symbolId)));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM app_symbol_file_audit WHERE symbol_id=? AND new_revision=2 AND actor_source='WEB' AND changed_by=?",
                Integer.class, UUID.fromString(symbolId), adminUserId));

        // 9. 再上传另一条构建记录并由网页管理员直接删除，验证删除审计记录为 WEB + 真实管理员。
        HttpResponse<String> secondCreated = buildMultipart("/ingest/v1/symbols", appKey,
                Map.of("packageName", packageName, "appVersion", "1.0.0", "buildId", "1.0.0-1-bbb"),
                "mapping.txt", "text/plain", FIRST_MAPPING);
        assertEquals(201, secondCreated.statusCode(), secondCreated.body());
        String secondSymbolId = mapper.readTree(secondCreated.body()).path("symbolId").asText();

        HttpResponse<String> deleted = jsonRequest("DELETE",
                "/api/v1/apps/" + appId + "/symbols/" + secondSymbolId + "?expectedRevision=1", null, true);
        assertEquals(204, deleted.statusCode(), deleted.body());
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM app_symbol_file_audit WHERE symbol_id=? AND action='DELETE' AND actor_source='WEB' AND changed_by=?",
                Integer.class, UUID.fromString(secondSymbolId), adminUserId));
    }

    /** 验证构建上传 SO 符号包的过滤器预鉴权、越界字段拒绝、新建/幂等/409 及网页替换审计切换。 */
    @Test
    void enforcesBuildNativeBatchUploadContractThroughRealFilter() throws Exception {
        byte[] buildIdBytes = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20};
        byte[] firstZip = syntheticNativeZip("arm64-v8a/libdemo.so.sym", buildIdBytes, new byte[]{0x11, 0x22, 0x33, 0x44});
        byte[] conflictZip = syntheticNativeZip("arm64-v8a/libdemo.so.sym", buildIdBytes, new byte[]{0x55, 0x66, 0x77, 0x08});

        // 1. 无效 X-App-Key 在 NativeUploadFilter 预鉴权阶段直接返回 401。
        HttpResponse<String> invalidKey = buildMultipart("/ingest/v1/symbols/native-batches", "bad-key",
                Map.of("packageName", packageName, "appVersion", "2.0.0"),
                "native-debug-symbols.zip", "application/zip", firstZip);
        assertEquals(401, invalidKey.statusCode(), invalidKey.body());
        assertEquals("INVALID_APP_KEY", mapper.readTree(invalidKey.body()).path("code").asText());

        // 2. 携带越界字段 buildId / expectedEntries / targetAbi / targetElfBuildId 均被拒绝并返回 400。
        for (String forbiddenField : List.of("buildId", "expectedEntries", "targetAbi", "targetElfBuildId")) {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("packageName", packageName);
            fields.put("appVersion", "2.0.0");
            fields.put(forbiddenField, "forbidden-value");
            HttpResponse<String> rejected = buildMultipart("/ingest/v1/symbols/native-batches", appKey,
                    fields, "native-debug-symbols.zip", "application/zip", firstZip);
            assertEquals(400, rejected.statusCode(), "字段 " + forbiddenField + " 应被拒绝: " + rejected.body());
            assertEquals("SYMBOL_TYPE_MISMATCH", mapper.readTree(rejected.body()).path("code").asText());
        }

        // 3. 包名不匹配返回 403 PACKAGE_NAME_MISMATCH。
        HttpResponse<String> mismatch = buildMultipart("/ingest/v1/symbols/native-batches", appKey,
                Map.of("packageName", "com.mismatch.pkg", "appVersion", "2.0.0"),
                "native-debug-symbols.zip", "application/zip", firstZip);
        assertEquals(403, mismatch.statusCode(), mismatch.body());
        assertEquals("PACKAGE_NAME_MISMATCH", mapper.readTree(mismatch.body()).path("code").asText());

        // 4. 合法首次上传返回 201，记录 BUILD_PLUGIN 来源且 uploadedBy 为空。
        HttpResponse<String> created = buildMultipart("/ingest/v1/symbols/native-batches", appKey,
                Map.of("packageName", packageName, "appVersion", "2.0.0"),
                "native-debug-symbols.zip", "application/zip", firstZip);
        assertEquals(201, created.statusCode(), created.body());
        JsonNode createdNode = mapper.readTree(created.body());
        assertEquals(1, createdNode.path("createdCount").asInt());
        assertEquals(0, createdNode.path("replacedCount").asInt());
        assertEquals(0, createdNode.path("unchangedCount").asInt());
        JsonNode item = createdNode.path("items").get(0);
        String symbolId = item.path("symbolId").asText();
        String elfBuildId = item.path("elfBuildId").asText();
        assertEquals("NATIVE_SO", item.path("type").asText());
        assertEquals("arm64-v8a", item.path("abi").asText());
        assertEquals("BUILD_PLUGIN", item.path("uploadSource").asText());
        assertTrue(item.path("uploadedBy").isNull());
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM app_symbol_file_audit WHERE symbol_id=? AND actor_source='BUILD_PLUGIN' AND changed_by IS NULL",
                Integer.class, UUID.fromString(symbolId)));

        // 5. 同内容幂等重试返回 200 且不新增审计。
        HttpResponse<String> idempotent = buildMultipart("/ingest/v1/symbols/native-batches", appKey,
                Map.of("packageName", packageName, "appVersion", "2.0.0"),
                "native-debug-symbols.zip", "application/zip", firstZip);
        assertEquals(200, idempotent.statusCode(), idempotent.body());
        assertEquals(1, mapper.readTree(idempotent.body()).path("unchangedCount").asInt());
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM app_symbol_file_audit WHERE symbol_id=?",
                Integer.class, UUID.fromString(symbolId)));

        // 6. 相同 ELF Build ID 不同内容返回 409 SYMBOL_BATCH_CONFLICT，不覆盖已有记录。
        HttpResponse<String> conflict = buildMultipart("/ingest/v1/symbols/native-batches", appKey,
                Map.of("packageName", packageName, "appVersion", "2.0.0"),
                "native-debug-symbols.zip", "application/zip", conflictZip);
        assertEquals(409, conflict.statusCode(), conflict.body());
        assertEquals("SYMBOL_BATCH_CONFLICT", mapper.readTree(conflict.body()).path("code").asText());

        // 7. 网页管理员通过 expectedEntries 确认替换后，来源切换为 WEB 且审计记录管理员身份。
        String expectedJson = mapper.writeValueAsString(List.of(Map.of(
                "abi", "arm64-v8a",
                "elfBuildId", elfBuildId,
                "symbolId", symbolId,
                "revision", 1)));
        HttpResponse<String> webReplaced = webMultipart("POST", "/api/v1/apps/" + appId + "/symbols/native-batches",
                Map.of("appVersion", "2.0.0", "expectedEntries", expectedJson),
                "native-debug-symbols.zip", "application/zip", conflictZip);
        assertEquals(200, webReplaced.statusCode(), webReplaced.body());
        JsonNode replacedItem = mapper.readTree(webReplaced.body()).path("items").get(0);
        assertEquals(2, replacedItem.path("revision").asInt());
        assertEquals("WEB", replacedItem.path("uploadSource").asText());
        assertNotNull(replacedItem.path("uploadedBy").asText());
        assertNull(jdbc.queryForObject(
                "SELECT changed_by FROM app_symbol_file_audit WHERE symbol_id=? AND new_revision=1",
                UUID.class, UUID.fromString(symbolId)));
        assertEquals("WEB", jdbc.queryForObject(
                "SELECT actor_source FROM app_symbol_file_audit WHERE symbol_id=? AND new_revision=2",
                String.class, UUID.fromString(symbolId)));
    }

    /** 构造满足 ElfInspector 校验的最小 64 位 arm64-v8a ELF 文件并打包成 ZIP。 */
    private byte[] syntheticNativeZip(String entryName, byte[] gnuBuildId, byte[] debugLinePayload) throws IOException {
        byte[] elf = syntheticArm64Elf(gnuBuildId, debugLinePayload);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry(entryName));
            zip.write(elf);
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    /** 生成包含 .shstrtab、.note.gnu.build-id 和 .debug_line 的最小合法 ELF64 (arm64-v8a) 二进制。 */
    private byte[] syntheticArm64Elf(byte[] gnuBuildId, byte[] debugLinePayload) {
        byte[] shstrtab = "\0.shstrtab\0.note.gnu.build-id\0.debug_line\0".getBytes(StandardCharsets.UTF_8);
        int nameShstrtab = 1;
        int nameNote = 11;
        int nameDebugLine = 30;

        // GNU Build ID note: namesz(4) + descsz(4) + type(4) + "GNU\0"(4) + buildId(padded to 4).
        int descPadded = (gnuBuildId.length + 3) & ~3;
        ByteBuffer noteBuf = ByteBuffer.allocate(16 + descPadded).order(ByteOrder.LITTLE_ENDIAN);
        noteBuf.putInt(4);
        noteBuf.putInt(gnuBuildId.length);
        noteBuf.putInt(3);
        noteBuf.put(new byte[]{'G', 'N', 'U', 0});
        noteBuf.put(gnuBuildId);
        byte[] noteBytes = noteBuf.array();

        int ehdrSize = 64;
        int shstrtabOffset = ehdrSize;
        int noteOffset = align8(shstrtabOffset + shstrtab.length);
        int debugLineOffset = align8(noteOffset + noteBytes.length);
        int shdrOffset = align8(debugLineOffset + debugLinePayload.length);
        int totalSize = shdrOffset + 4 * 64;

        ByteBuffer buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN);
        // ELF64 header
        buf.put(0, (byte) 0x7f);
        buf.put(1, (byte) 'E');
        buf.put(2, (byte) 'L');
        buf.put(3, (byte) 'F');
        buf.put(4, (byte) 2); // ELFCLASS64
        buf.put(5, (byte) 1); // ELFDATA2LSB
        buf.put(6, (byte) 1); // EV_CURRENT
        buf.putShort(16, (short) 3);   // ET_DYN
        buf.putShort(18, (short) 183); // EM_AARCH64 -> arm64-v8a
        buf.putInt(20, 1);             // EV_CURRENT
        buf.putLong(40, shdrOffset);   // e_shoff
        buf.putShort(52, (short) 64);  // e_ehsize
        buf.putShort(58, (short) 64);  // e_shentsize
        buf.putShort(60, (short) 4);   // e_shnum
        buf.putShort(62, (short) 1);   // e_shstrndx

        // Section contents
        buf.position(shstrtabOffset);
        buf.put(shstrtab);
        buf.position(noteOffset);
        buf.put(noteBytes);
        buf.position(debugLineOffset);
        buf.put(debugLinePayload);

        // Section 0: NULL (already zeroed)
        // Section 1: .shstrtab (SHT_STRTAB = 3)
        writeShdr64(buf, shdrOffset + 64, nameShstrtab, 3, shstrtabOffset, shstrtab.length);
        // Section 2: .note.gnu.build-id (SHT_NOTE = 7)
        writeShdr64(buf, shdrOffset + 2 * 64, nameNote, 7, noteOffset, noteBytes.length);
        // Section 3: .debug_line (SHT_PROGBITS = 1)
        writeShdr64(buf, shdrOffset + 3 * 64, nameDebugLine, 1, debugLineOffset, debugLinePayload.length);
        return buf.array();
    }

    /** 写入单条 64 位 ELF Section Header。 */
    private void writeShdr64(ByteBuffer buf, int base, int nameOffset, int type, long fileOffset, long size) {
        buf.putInt(base, nameOffset);
        buf.putInt(base + 4, type);
        buf.putLong(base + 24, fileOffset);
        buf.putLong(base + 32, size);
    }

    /** 向上按 8 字节对齐。 */
    private int align8(int value) {
        return (value + 7) & ~7;
    }

    /** 发送携带 X-App-Key 的无状态 multipart 构建上传请求。 */
    private HttpResponse<String> buildMultipart(String path, String key, Map<String, String> fields,
                                                String filename, String contentType, byte[] fileBytes) throws Exception {
        String boundary = "----BuildUploadBoundary" + UUID.randomUUID().toString().replace("-", "");
        byte[] body = encodeMultipart(boundary, fields, filename, contentType, fileBytes);
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (key != null) {
            builder.header("X-App-Key", key);
        }
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
                .send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 发送携带网页 Session 与 CSRF 请求头的 multipart 管理请求。 */
    private HttpResponse<String> webMultipart(String method, String path, Map<String, String> fields,
                                              String filename, String contentType, byte[] fileBytes) throws Exception {
        String boundary = "----WebUploadBoundary" + UUID.randomUUID().toString().replace("-", "");
        byte[] body = encodeMultipart(boundary, fields, filename, contentType, fileBytes);
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .method(method, HttpRequest.BodyPublishers.ofByteArray(body));
        String xsrf = xsrfToken();
        if (xsrf != null) {
            builder.header("X-XSRF-TOKEN", xsrf);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 编码标准 multipart/form-data 正文。 */
    private byte[] encodeMultipart(String boundary, Map<String, String> fields,
                                   String filename, String contentType, byte[] fileBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(("Content-Disposition: form-data; name=\"" + entry.getKey() + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
            out.write("\r\n".getBytes(StandardCharsets.UTF_8));
        }
        if (fileBytes != null) {
            out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(("Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(("Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(fileBytes);
            out.write("\r\n".getBytes(StandardCharsets.UTF_8));
        }
        out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    /** 发送 JSON 网页会话请求并在需要时附加 X-XSRF-TOKEN。 */
    private HttpResponse<String> jsonRequest(String method, String path, String jsonBody, boolean withCsrf) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .timeout(Duration.ofSeconds(10));
        if (withCsrf) {
            String xsrf = xsrfToken();
            if (xsrf == null) {
                http.send(HttpRequest.newBuilder(uri("/api/v1/session")).GET().build(), HttpResponse.BodyHandlers.ofString());
                xsrf = xsrfToken();
            }
            if (xsrf != null) {
                builder.header("X-XSRF-TOKEN", xsrf);
            }
        }
        if (jsonBody != null) {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(jsonBody));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 从当前测试会话 Cookie 读取 XSRF-TOKEN。 */
    private String xsrfToken() {
        return cookies.getCookieStore().getCookies().stream()
                .filter(cookie -> "XSRF-TOKEN".equals(cookie.getName()))
                .map(HttpCookie::getValue)
                .findFirst()
                .orElse(null);
    }

    /** 构造指向当前随机端口的本地 URI。 */
    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }
}
