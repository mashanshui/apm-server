package com.shanshui.apmserver;

import com.shanshui.apmserver.memory.api.MemoryLeakPathNode;
import com.shanshui.apmserver.memory.internal.domain.MemoryLeakPath;
import com.shanshui.apmserver.memory.internal.domain.MemoryLeakReport;
import com.shanshui.apmserver.memory.internal.persistence.InMemoryMemoryLeakReportRepository;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;

/** 真实 Tomcat 中验证签名字面值与其他路由的安全边界。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "apm.storage.mode=memory"})
class MemoryLeakSignatureHttpTests extends AppIngestApiTestSupport {
    /** 系统分配的本地端口。 */
    @LocalServerPort private int port;
    /** 测试专用内存报告仓储。 */
    @Autowired private InMemoryMemoryLeakReportRepository repository;
    /** 结果 JSON 解析器。 */
    private final ObjectMapper mapper = new ObjectMapper();
    /** 网页 Session 和 CSRF Cookie。 */
    private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    /** 使用真实 HTTP 发起网页请求。 */
    private final HttpClient client = HttpClient.newBuilder().cookieHandler(cookies).build();

    /** 字符只作为一个签名比较，不改变路由或绕过 Session 和应用授权。 */
    @Test void acceptsEncodedSignaturesOnlyOnTheAuthorizedReportRoute() throws Exception {
        repository.clear();
        repository.setAvailable(true);
        resetAppCredential("com.example.signature");
        assertThat(send("GET", "/api/v1/session", null).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/api/v1/auth/login", "{\"email\":\"test@example.com\",\"password\":\"Test-password-123!\"}").statusCode()).isEqualTo(200);
        String prefix = "/api/v1/apps/" + appId() + "/memory-leaks/issues/";
        for (String signature : List.of("a/b", "a%b", "a%2Fb", "a\\b", "a;b", "a//b", "../other", "中/文", "a".repeat(16000), "中".repeat(5461) + "a")) {
            UUID eventId = UUID.randomUUID();
            repository.append(report(signature, eventId));
            String encoded = URLEncoder.encode(signature, StandardCharsets.UTF_8).replace("+", "%20");
            HttpResponse<String> response = send("GET", prefix + encoded + "/reports", null);
            assertThat(response.statusCode()).as("签名 %s 的 HTTP 状态", signature.length() > 100 ? "长签名" : signature).isEqualTo(200);
            assertThat(mapper.readTree(response.body()).path("items").get(0).path("eventId").asText()).isEqualTo(eventId.toString());
        }
        HttpClient anonymous = HttpClient.newHttpClient();
        assertThat(anonymous.send(HttpRequest.newBuilder(uri(prefix + "a%2Fb/reports")).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/v1/apps/" + UUID.randomUUID() + "/memory-leaks/issues/a%2Fb/reports", null).statusCode()).isEqualTo(404);
        assertThat(send("GET", "/api/v1/apps/" + appId() + "/crashes/events/a%2Fb", null).statusCode()).isEqualTo(400);
        assertThat(send("GET", "/api/v1/apps/" + appId() + "/crashes/events/a%25b", null).statusCode()).isEqualTo(400);
    }

    /** 构造一份只含合成标量和单路径的报告。 */
    private MemoryLeakReport report(String signature, UUID eventId) {
        Instant now = Instant.now();
        MemoryLeakPath path = new MemoryLeakPath(signature, "root", "Fragment Leak", 1,
                List.of(new MemoryLeakPathNode("com.example.Leak", "instance", null)), "hash");
        return new MemoryLeakReport(appId(), eventId, now, now, "com.example.signature", "1.0", 1,
                "device", null, "main", null, null, null, null, null, null, null, null, null,
                mapper.readTree("{}"), List.of(path), "hash", null, null, 0);
    }

    /** 发出带 Cookie 和当前 CSRF 的网页请求。 */
    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path));
        if (body != null) {
            String csrf = cookies.getCookieStore().getCookies().stream().filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                    .findFirst().orElseThrow().getValue();
            builder.header("Content-Type", "application/json").header("X-XSRF-TOKEN", csrf)
                    .method(method, HttpRequest.BodyPublishers.ofString(body));
        } else builder.GET();
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 构造隔离服务的本地 URI。 */
    private URI uri(String path) { return URI.create("http://127.0.0.1:" + port + path); }
}
