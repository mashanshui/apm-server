package com.shanshui.apmserver;

import com.shanshui.apmserver.bootstrap.internal.config.IngestConfigurationProperties;
import com.shanshui.apmserver.platform.api.StorageProperties;

import com.shanshui.apmserver.ingest.api.EventEnvelope;
import com.shanshui.apmserver.jank.api.FrameSceneSummaryPayload;
import com.shanshui.apmserver.jank.api.JankPayload;
import com.shanshui.apmserver.jank.api.JankSample;
import com.shanshui.apmserver.telemetry.api.StackFrame;
import com.shanshui.apmserver.jank.api.ForegroundSuspensionSummaryPayload;
import com.shanshui.apmserver.platform.api.EventStoreUnavailableException;
import com.shanshui.apmserver.jank.internal.persistence.InMemoryJankEventRepository;
import com.shanshui.apmserver.telemetry.api.EventValidationException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.shanshui.apmserver.ingest.api.EventBatchRequest;
import com.shanshui.apmserver.jank.internal.application.JankAnalysisService;
import com.shanshui.apmserver.jank.internal.application.JankFingerprintService;
import com.shanshui.apmserver.jank.internal.domain.JankStoredSignal;
import com.shanshui.apmserver.telemetry.api.AppendResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JankIngestionTests {

    /** 以固定集锁定旧版散列、重复写入、跨事件归组和等权路径的字典序。 */
    @Test
    void preservesFixedDatasetFingerprintAndTieBreak() throws Exception {
        // 固定应用参与指纹计算。
        var appId = TestAppIds.id("demo-app");
        // 原始批次包含重复上传的第一条事件。
        EventBatchRequest batch;
        // 从共享测试资源读取，避免手写副本偏离固定集。
        try (var input = getClass().getResourceAsStream("/fixtures/jank-dataset.json")) {
            batch = CrashTestSupport.objectMapper().readValue(input, EventBatchRequest.class);
        }
        // 保留重复记录交给仓储处理。
        var signals = batch.events().stream().filter(event -> "jank".equals(event.eventType()))
                .<JankStoredSignal>map(event -> JankTestSupport.storedEvent(appId, event)).toList();
        // 同一批次重放不得新增逻辑事件。
        var repository = new InMemoryJankEventRepository(CrashTestSupport.storageProperties());
        assertEquals(new AppendResult(3, 1), repository.append(appId, signals));
        assertEquals(new AppendResult(0, 4), repository.append(appId, signals));
        // 按发生时间读取去重结果。
        var events = repository.findJankEvents(appId);
        // 固化原始 jank-v1 的散列值，避免测试用被测算法生成期望值。
        String expected = "ea37eeff5e2975dbb92b73575c570ea1e59d143b651da4b0c990fe448fb7d945";
        assertTrue(events.stream().allMatch(event -> "jank-v1".equals(event.fingerprintVersion())));
        assertEquals(expected, events.getFirst().fingerprint());
        assertEquals(expected, events.get(1).fingerprint());
        assertEquals(2, events.stream().map(JankStoredSignal::crashFingerprint).distinct().count());

        // 让字典序较大的路径先出现，两个路径各覆盖一个采样间隔。
        var original = events.getFirst().payload();
        // 与固定集首条事件保持相同场景及业务栈。
        var tied = new JankPayload(original.scene(), original.algorithmVersion(), 200_000_000L,
                original.thresholdNs(), 100_000_000L,
                List.of(new JankSample(0L, "z"), new JankSample(100_000_000L, "s1")),
                Map.of("z", List.of(new StackFrame("z.Task", "run", null, null, true)),
                        "s1", original.stackDictionary().get("s1")), 2, 2, 0);
        // 验证并列时仍由原始路径胜出。
        var analysis = new JankAnalysisService(CrashTestSupport.ingestProperties()).analyze(tied);
        assertEquals(List.of(100_000_000L, 100_000_000L),
                analysis.sampleSlices().stream().map(slice -> slice.durationNs()).toList());
        assertEquals(expected, new JankFingerprintService().fingerprint(appId,
                events.getFirst().packageName(), tied, analysis));
    }

    /** 摘要只取胜出路径中的合法方法，截断不影响完整散列。 */
    @Test
    void limitsSummaryWithoutChangingGroup() {
        // 构造不同长度的相同前缀。
        String prefix = "run".repeat(100);
        assertEquals(256, identity(prefix, true).summary().length());
        assertFalse(identity(prefix, true).fingerprint().equals(identity(prefix + "x", true).fingerprint()));
        assertEquals("application", identity("submit", true).summarySource());
        assertEquals("demo.task#submit", identity("submit", true).summary());
        assertEquals("other", identity("submit", false).summarySource());
        // 动态业务方法不可展示，回退到同栈系统方法。
        var fallback = identity("trace 0xdeadbeef", true);
        assertEquals("other", fallback.summarySource());
        assertEquals("android.os.looper#loop", fallback.summary());
        assertEquals(List.of(fallback.summary()), fallback.criticalPath());
        assertEquals(identity("trace 0x123abc", true).fingerprint(), fallback.fingerprint());
        assertFalse(identity("submit", true).fingerprint().equals(fallback.fingerprint()));
        assertEquals("missing", identity(null, false).summarySource());
    }

    /** 构造单片证据，系统帧在业务方法之前。 */
    private JankFingerprintService.Identity identity(String method, boolean application) {
        // 空方法表示没有采样。
        List<StackFrame> frames = method == null ? List.of() : List.of(
                new StackFrame("android.os.Looper", "loop", null, null, false),
                new StackFrame("Demo.Task", method, null, null, application));
        // 固定时间与场景。
        var payload = new JankPayload("checkout", "jank-artifact-v2", 100_000_000L, 100_000_000L,
                100_000_000L, method == null ? List.of() : List.of(new JankSample(0L, "s")),
                Map.of("s", frames), 1, method == null ? 0 : 1, method == null ? 1 : 0);
        // 使用真实分析逻辑生成时间片。
        var analysis = new JankAnalysisService(CrashTestSupport.ingestProperties()).analyze(payload);
        return new JankFingerprintService().identify(TestAppIds.id("demo-app"), "demo", payload, analysis);
    }

    /** Jank 指标入库时保留与 mapping 注册表精确匹配的 buildId。 */
    @Test
    void preservesBuildIdThatMatchesPhonePattern() {
        /** Jank 内存仓库。 */
        InMemoryJankEventRepository repository = new InMemoryJankEventRepository(CrashTestSupport.storageProperties());
        /** 使用真实事件处理链构造批次接收器。 */
        var ingestion = CrashTestSupport.ingestion(repository, CrashTestSupport.ingestProperties());
        /** 构造合法帧指标事件，并替换成包含日期数字的构建标识。 */
        EventEnvelope source = frame("frame-build-id", "device");
        EventEnvelope event = new EventEnvelope(source.schemaVersion(), source.eventId(), source.eventType(),
                source.occurredAt(), source.sessionId(), source.processId(), source.anonymousDeviceId(),
                source.packageName(), source.appVersion(), source.versionCode(), "symbol-validation-2026-09-20",
                source.environment(), source.channel(), source.osVersion(), source.deviceModel(), source.networkType(),
                source.measurements(), source.attributes(), null, null, source.frameSceneSummary(), null, null);
        /** 批次入库响应。 */
        var response = ingestion.ingest(TestAppIds.id("app-build-id"), CrashTestSupport.batch(List.of(event)));

        /** 事件必须被接收，且保存的构建标识不得被电话号码规则改写。 */
        assertEquals(1, response.accepted());
        assertEquals("symbol-validation-2026-09-20", repository.findAll(TestAppIds.id("app-build-id")).get(0).buildId());
    }

    @Test
    void rejectsJsonJankAndPointsClientToArtifactEndpoint() {
        InMemoryJankEventRepository repository = new InMemoryJankEventRepository(CrashTestSupport.storageProperties());
        var ingestion = CrashTestSupport.ingestion(repository, CrashTestSupport.ingestProperties());
        EventEnvelope event = jank("jank-1", 0L, "device-raw");

        var response = ingestion.ingest(TestAppIds.id("app-a"), CrashTestSupport.batch(List.of(event)));
        assertEquals(0, response.accepted());
        assertEquals(1, response.rejected());
        assertTrue(response.errors().stream().anyMatch(error -> error.code().equals("JANK_ARTIFACT_REQUIRED")));
        assertTrue(repository.findJankEvents(TestAppIds.id("app-a")).isEmpty());
    }

    @Test
    void repeatedJsonJankNeverCreatesAnEvent() {
        InMemoryJankEventRepository repository = new InMemoryJankEventRepository(CrashTestSupport.storageProperties());
        var ingestion = CrashTestSupport.ingestion(repository, CrashTestSupport.ingestProperties());
        EventEnvelope event = jank("same-id", 0L, "device");
        assertEquals(1, ingestion.ingest(TestAppIds.id("app-a"), CrashTestSupport.batch(List.of(event))).rejected());
        var retry = ingestion.ingest(TestAppIds.id("app-a"), CrashTestSupport.batch(List.of(event)));
        assertEquals(0, retry.accepted());
        assertEquals(1, retry.rejected());
        assertEquals(0, repository.findJankEvents(TestAppIds.id("app-a")).size());
    }

    @Test
    void rejectsJsonJankBeforeInspectingLegacyEvidenceFields() {
        InMemoryJankEventRepository repository = new InMemoryJankEventRepository(CrashTestSupport.storageProperties());
        var ingestion = CrashTestSupport.ingestion(repository, CrashTestSupport.ingestProperties());
        EventEnvelope invalid = jank("invalid", 300_000_000L, "device");
        var response = ingestion.ingest(TestAppIds.id("app-a"), CrashTestSupport.batch(List.of(invalid)));
        assertEquals(0, response.accepted());
        assertTrue(response.errors().stream().anyMatch(error -> error.code().equals("JANK_ARTIFACT_REQUIRED")));
    }

    @Test
    void mixedBatchAcceptsFrameAndRejectsJsonJank() {
        InMemoryJankEventRepository repository = new InMemoryJankEventRepository(CrashTestSupport.storageProperties());
        var ingestion = CrashTestSupport.ingestion(repository, CrashTestSupport.ingestProperties());
        EventEnvelope validFrame = frame("frame-valid", "device");
        var response = ingestion.ingest(TestAppIds.id("app-a"), CrashTestSupport.batch(List.of(
                jank("legacy", 0L, "device"), validFrame)));
        assertEquals(1, response.accepted());
        assertEquals(1, response.rejected());
        assertTrue(response.errors().stream().anyMatch(error -> error.code().equals("JANK_ARTIFACT_REQUIRED")));
    }

    @Test
    void unavailableMemoryStoreRemainsRetryableForMetricEvents() {
        InMemoryJankEventRepository repository = new InMemoryJankEventRepository(CrashTestSupport.storageProperties());
        repository.setAvailable(false);
        var ingestion = CrashTestSupport.ingestion(repository, CrashTestSupport.ingestProperties());
        assertThrows(EventStoreUnavailableException.class,
                () -> ingestion.ingest(TestAppIds.id("app-a"), CrashTestSupport.batch(List.of(frame("down", "device")))));
    }

    @Test
    void acceptsFrameAndSuspensionMetricsAndSanitizesDeviceId() {
        InMemoryJankEventRepository repository = new InMemoryJankEventRepository(CrashTestSupport.storageProperties());
        var properties = CrashTestSupport.ingestProperties();
        properties.setSupportedFpsAlgorithmVersions(List.of("fps-v1"));
        properties.setSupportedSuspensionAlgorithmVersions(List.of("suspension-v1"));
        var ingestion = CrashTestSupport.ingestion(repository, properties);
        var response = ingestion.ingest(TestAppIds.id("app-a"), CrashTestSupport.batch(List.of(
                frame("frame-1", "device-raw"), suspension("suspension-1", "device-raw"))));
        assertEquals(2, response.accepted());
        assertTrue(repository.findAll(TestAppIds.id("app-a")).stream().anyMatch(event -> event.isFrameSceneSummary()
                && !"device-raw".equals(event.anonymousDeviceId())));
        assertTrue(repository.findAll(TestAppIds.id("app-a")).stream().anyMatch(event -> event.isForegroundSuspensionSummary()));
    }

    @Test
    void rejectsUnsupportedFrameAndSuspensionAlgorithmsAndInvalidDenominators() {
        InMemoryJankEventRepository repository = new InMemoryJankEventRepository(CrashTestSupport.storageProperties());
        var ingestion = CrashTestSupport.ingestion(repository, CrashTestSupport.ingestProperties());
        EventEnvelope invalidFrame = frame("frame-invalid-algorithm", "device");
        invalidFrame = new EventEnvelope(invalidFrame.schemaVersion(), invalidFrame.eventId(), invalidFrame.eventType(),
                invalidFrame.occurredAt(), invalidFrame.sessionId(), invalidFrame.processId(), invalidFrame.anonymousDeviceId(), invalidFrame.packageName(),
                invalidFrame.appVersion(), invalidFrame.versionCode(), invalidFrame.buildId(), invalidFrame.environment(),
                invalidFrame.channel(), invalidFrame.osVersion(), invalidFrame.deviceModel(), invalidFrame.networkType(),
                null, null, null, null,
                new FrameSceneSummaryPayload("scene", "fps-unknown", 1000L, 30, 60.0, 30.0, null), null);
        EventEnvelope invalidSuspension = new EventEnvelope(2, "suspension-invalid", "foreground_suspension_summary",
                Instant.now().toEpochMilli(), "s", CrashTestSupport.PROCESS_ID, "d", "app", "1.0", 1, "build", "prod", "official", "16", "Pixel", "wifi",
                null, null, null, null, null,
                new ForegroundSuspensionSummaryPayload("suspension-v1", 0L, 1L, 1, 200L));
        var response = ingestion.ingest(TestAppIds.id("app-a"), CrashTestSupport.batch(List.of(invalidFrame, invalidSuspension)));
        assertEquals(0, response.accepted());
        assertTrue(response.errors().stream().anyMatch(error -> error.code().equals("UNSUPPORTED_FPS_ALGORITHM_VERSION")));
        assertTrue(response.errors().stream().anyMatch(error -> error.code().equals("INVALID_FOREGROUND_DURATION")));
    }

    @Test
    void rejectsNegativeFrameHistogramBucketCounts() {
        InMemoryJankEventRepository repository = new InMemoryJankEventRepository(CrashTestSupport.storageProperties());
        var ingestion = CrashTestSupport.ingestion(repository, CrashTestSupport.ingestProperties());
        EventEnvelope invalid = new EventEnvelope(2, "frame-invalid-bucket", "frame_scene_summary",
                Instant.now().toEpochMilli(), "session", CrashTestSupport.PROCESS_ID, "device", "app", "1.0", 1, "build", "prod",
                "official", "16", "Pixel", "wifi", null, null, null, null,
                new FrameSceneSummaryPayload("checkout", "fps-v1", 1000L, 50, 60.0, 50.0,
                        java.util.Map.of("0-16", -1)), null);
        var response = ingestion.ingest(TestAppIds.id("app-a"), CrashTestSupport.batch(List.of(invalid)));
        assertEquals(0, response.accepted());
        assertTrue(response.errors().stream().anyMatch(error -> error.code().equals("INVALID_FRAME_BUCKET_COUNT")));
    }

    /** 默认双算法可用，显式列表完整替换默认值。 */
    @Test
    void respectsSuspensionAllowList() throws Exception {
        // 分别检查 Java 默认值和部署属性，防止启动绑定覆盖默认值。
        var config = CrashTestSupport.ingestProperties();
        assertEquals(List.of("suspension-v1", "frame-metrics-v1"), config.getSupportedSuspensionAlgorithmVersions());
        // 加载部署默认配置。
        var defaults = new java.util.Properties();
        try (var input = java.nio.file.Files.newInputStream(java.nio.file.Path.of("src/main/resources/application.properties"))) {
            defaults.load(input);
        }
        assertEquals("${APM_SUSPENSION_ALGORITHMS:suspension-v1,frame-metrics-v1}",
                defaults.getProperty("apm.ingest.supported-suspension-algorithm-versions"));
        config.setSupportedSuspensionAlgorithmVersions(List.of("suspension-v1"));
        // 验证显式排除新版本不影响旧版本。
        var ingestion = CrashTestSupport.ingestion(new InMemoryJankEventRepository(CrashTestSupport.storageProperties()), config);
        // 统计显式列表下的接收结果。
        var result = ingestion.ingest(TestAppIds.id("app-a"), CrashTestSupport.batch(List.of(
                suspension("old", "device"), render("new", 1000, 350, 1, 200))));
        assertEquals(1, result.accepted());
        assertEquals("UNSUPPORTED_SUSPENSION_ALGORITHM_VERSION", result.errors().getFirst().code());
    }

    /** 阈值独立于通用配置，允许零样本和已封顶的多帧样本。 */
    @Test
    void checksRenderLimitsAndPreservesCount() {
        // 修改全局值不能改变新算法定义。
        var config = CrashTestSupport.ingestProperties();
        config.setSuspensionThresholdMs(400);
        // 检查实际保存的次数。
        var repository = new InMemoryJankEventRepository(CrashTestSupport.storageProperties());
        // 同批合法区间应独立入库。
        var result = CrashTestSupport.ingestion(repository, config).ingest(TestAppIds.id("app-a"),
                CrashTestSupport.batch(List.of(render("cap", 1000, 1000, 2, 200),
                        render("zero", 86400000, 0, 0, 200), render("threshold", 1000, 0, 0, 400),
                        render("long", 86400001, 0, 0, 200), render("empty", 0, 0, 0, 200),
                        render("over", 100, 101, 1, 200), render("missing", 100, 100, 0, 200),
                        render("extra", 100, 0, 1, 200))));
        assertEquals(2, result.accepted());
        assertEquals(6, result.rejected());
        assertEquals(List.of("INVALID_SUSPENSION_THRESHOLD", "INVALID_FOREGROUND_DURATION",
                "INVALID_FOREGROUND_DURATION", "INVALID_SUSPENSION_DURATION", "INVALID_SUSPENSION_COUNT",
                "INVALID_SUSPENSION_COUNT"), result.errors().stream().map(error -> error.code()).toList());
        assertEquals(2, repository.findAll(TestAppIds.id("app-a")).stream()
                .mapToInt(event -> event.foregroundSuspensionSummary().suspensionCount()).sum());
    }

    /** 指标映射不能静默吞掉同一信封中的卡顿个例。 */
    @Test
    void rejectsSuspensionWithLegacyJank() {
        // 组装同时携带两份载荷的信封。
        var mixed = new EventEnvelope(2, "mixed", "foreground_suspension_summary", System.currentTimeMillis(),
                "session", CrashTestSupport.PROCESS_ID, "device", "app", "1.0", 1, "build", "prod",
                "official", "16", "Pixel", "wifi", null, null, null, jank("legacy", 0, "device").jank(),
                null, render("new", 1000, 0, 0, 200).foregroundSuspensionSummary());
        // 走完整事件分派。
        var ingestion = CrashTestSupport.ingestion(new InMemoryJankEventRepository(CrashTestSupport.storageProperties()),
                CrashTestSupport.ingestProperties());
        assertEquals("INVALID_SUSPENSION_PAYLOAD", ingestion.ingest(TestAppIds.id("app-a"),
                CrashTestSupport.batch(List.of(mixed))).errors().getFirst().code());
    }

    /** 构造同设备渲染区间，允许单独改变各项边界。 */
    private EventEnvelope render(String id, long foreground, long duration, int count, long threshold) {
        return new EventEnvelope(2, id, "foreground_suspension_summary", System.currentTimeMillis(),
                "session", CrashTestSupport.PROCESS_ID, "device", "app", "1.0", 1, "build", "prod",
                "official", "16", "Pixel", "wifi", null, null, null, null, null,
                new ForegroundSuspensionSummaryPayload("frame-metrics-v1", foreground, duration, count, threshold));
    }

    private EventEnvelope frame(String eventId, String deviceId) {
        return new EventEnvelope(2, eventId, "frame_scene_summary", Instant.now().toEpochMilli(), "session", CrashTestSupport.PROCESS_ID, deviceId,
                "app", "1.0", 1, "build", "prod", "official", "16", "Pixel", "wifi", null, null, null, null,
                new FrameSceneSummaryPayload("checkout", "fps-v1", 1000L, 50, 60.0, 50.0,
                        java.util.Map.of("0-16", 40)), null);
    }

    private EventEnvelope suspension(String eventId, String deviceId) {
        return new EventEnvelope(2, eventId, "foreground_suspension_summary", Instant.now().toEpochMilli(), "session", CrashTestSupport.PROCESS_ID, deviceId,
                "app", "1.0", 1, "build", "prod", "official", "16", "Pixel", "wifi", null, null, null, null, null,
                new ForegroundSuspensionSummaryPayload("suspension-v1", 3_600_000L, 2_000L, 2, 200L));
    }

    private EventEnvelope jank(String eventId, long offset, String deviceId) {
        JankPayload payload = new JankPayload("checkout", "jank-v1", 200_000_000L, 100_000_000L,
                100_000_000L,
                List.of(new JankSample(0L, "stack"), new JankSample(offset == 0L ? 100_000_000L : offset,
                        offset == 0L ? "stack" : "missing")),
                java.util.Map.of("stack", List.of(new StackFrame("com.example.Payment", "submit", "Checkout.kt", 10, true))),
                2, 2, 0);
        return new EventEnvelope(2, eventId, "jank", Instant.now().toEpochMilli(), "session", CrashTestSupport.PROCESS_ID, deviceId,
                "app", "1.0", 1, "build", "prod", "official", "16", "Pixel", "wifi", null, null,
                null, payload, null, null);
    }
}
