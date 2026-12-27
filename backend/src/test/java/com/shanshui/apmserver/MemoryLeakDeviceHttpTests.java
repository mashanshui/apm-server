package com.shanshui.apmserver;

import com.shanshui.apmserver.memory.internal.persistence.InMemoryMemoryLeakReportRepository;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** 显式启动时，以隔离的内存数据库和真实 HTTP 接收模拟器中的 KOOM 报告。 */
@EnabledIfEnvironmentVariable(named = "APM_KOOM_DEVICE_VERIFY", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "apm.storage.mode=memory"})
class MemoryLeakDeviceHttpTests extends AppIngestApiTestSupport {
    /** 隔离测试服务由系统分配的端口。 */
    @LocalServerPort private int port;
    /** 仅本测试上下文使用的内存报告仓库。 */
    @Autowired private InMemoryMemoryLeakReportRepository repository;
    /** 标准输入配置和结果摘要的 JSON 编解码器。 */
    private final ObjectMapper mapper = new ObjectMapper();

    /** 真实设备报告经 HTTP 首次接收、进程重启和幂等重试后仍保留完整引用链。 */
    @Test
    void acceptsAndDeduplicatesRealKoomReportAfterProcessRestart() throws Exception {
        repository.clear();
        repository.setAvailable(true);
        resetAppCredential("com.shanshui.performance.leaktest");
        // 临时凭据仅通过标准输入交给验收进程，不进入命令行或公开日志。
        Process process = new ProcessBuilder("python3", "openspec/changes/move-activity-leak-detection-to-koom/verification/verify-koom-http.py")
                .directory(Path.of("..").toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            try (var input = process.getOutputStream()) {
                input.write(mapper.writeValueAsBytes(Map.of("origin", "http://127.0.0.1:" + port, "appKey", appKey())));
            }
            if (!process.waitFor(10, TimeUnit.MINUTES)) throw new AssertionError("模拟器联合验收超时");
            String result = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.exitValue()).as("模拟器联合验收失败：%s", result).isZero();
            var summary = mapper.readTree(result);
            UUID eventId = UUID.fromString(summary.path("eventId").asText());
            var stored = repository.findByEventId(appId(), eventId).orElseThrow();
            assertThat(stored.dumpReason()).isEqualTo("activity_retained");
            assertThat(stored.paths()).anySatisfy(path -> {
                assertThat(path.tracksIssue()).isTrue();
                assertThat(path.leakReason()).isEqualTo("Activity Leak");
                assertThat(path.gcRoot()).isNotBlank();
                assertThat(path.path().toString()).contains("TestMemoryLeakActivity");
            });
            assertThat(stored.attachmentPath()).isNull();
            assertThat(summary.path("statuses").toString()).isEqualTo("[\"accepted\",\"duplicate\"]");
            assertThat(summary.path("samePayload").asBoolean()).isTrue();
            assertThat(summary.path("queueRemoved").asBoolean()).isTrue();
            System.out.println("KOOM 真实报告已接收、去重并清理队列：" + result);
        } finally {
            if (process.isAlive()) {
                process.destroy();
                if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly();
            }
        }
    }
}
