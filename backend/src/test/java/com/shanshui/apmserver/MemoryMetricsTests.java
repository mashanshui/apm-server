package com.shanshui.apmserver;

import com.shanshui.apmserver.memory.internal.domain.MemoryDimensions;
import com.shanshui.apmserver.bootstrap.internal.config.IngestConfigurationProperties;
import com.shanshui.apmserver.bootstrap.internal.observability.MicrometerTelemetryMetrics;
import com.shanshui.apmserver.crash.internal.application.CrashEventProcessor;
import com.shanshui.apmserver.crash.internal.application.CrashEventValidator;
import com.shanshui.apmserver.crash.internal.application.CrashFingerprintService;
import com.shanshui.apmserver.crash.internal.application.CrashSanitizer;
import com.shanshui.apmserver.crash.internal.persistence.InMemoryCrashRepository;
import com.shanshui.apmserver.ingest.api.EventEnvelope;
import com.shanshui.apmserver.ingest.internal.application.BatchIngestionService;
import com.shanshui.apmserver.ingest.internal.protocol.EventSchemaValidator;
import com.shanshui.apmserver.jank.internal.application.JankMetricEventProcessor;
import com.shanshui.apmserver.jank.internal.application.JankMetricEventValidator;
import com.shanshui.apmserver.jank.internal.application.JankSanitizer;
import com.shanshui.apmserver.jank.internal.application.JankWriteCoordinator;
import com.shanshui.apmserver.jank.internal.persistence.InMemoryJankEventRepository;
import com.shanshui.apmserver.memory.api.MemoryMetricStats;
import com.shanshui.apmserver.memory.api.MemoryPeakSummaryPayload;
import com.shanshui.apmserver.memory.internal.application.MemoryEventProcessor;
import com.shanshui.apmserver.memory.internal.application.MemoryEventValidator;
import com.shanshui.apmserver.memory.internal.application.MemoryMetricsQueryService;
import com.shanshui.apmserver.memory.internal.application.MemorySanitizer;
import com.shanshui.apmserver.memory.internal.application.MemoryWriteCoordinator;
import com.shanshui.apmserver.memory.internal.domain.MemoryQueryCommand;
import com.shanshui.apmserver.memory.internal.persistence.InMemoryMemoryMetricsRepository;
import com.shanshui.apmserver.platform.api.QueryProperties;
import com.shanshui.apmserver.telemetry.api.EventValidationException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MemoryMetricsTests {

    private static final UUID APP_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Instant NOW = Instant.parse("2026-09-08T08:00:00Z");

    @Test
    void summaryUsesIndependentSamplesAndLinearInterpolation() {
        IngestConfigurationProperties properties = properties();
        InMemoryMemoryMetricsRepository repository = new InMemoryMemoryMetricsRepository(CrashTestSupport.storageProperties());
        BatchIngestionService ingestion = ingestion(properties, repository);
        ingestion.ingest(APP_ID, CrashTestSupport.batch(List.of(
                memory("m0", 0L, 10L, null), memory("m1", 100L, 20L, 5L),
                memory("m2", 200L, null, 6L), memory("m3", 300L, 40L, 7L),
                memory("missing", null, 50L, 8L))));
        ingestion.ingest(APP_ID, CrashTestSupport.batch(List.of(memory("m1", 100L, 20L, 5L))));

        QueryProperties queryProperties = CrashTestSupport.queryProperties();
        MemoryMetricsQueryService query = new MemoryMetricsQueryService(repository, queryProperties,
                Clock.fixed(NOW, ZoneOffset.UTC), new com.shanshui.apmserver.platform.api.AnalysisDeviceKey("test"));
        var response = query.summary(APP_ID, NOW.minusSeconds(60).toString(), NOW.plusSeconds(1).toString(),
                MemoryQueryCommand.empty());

        assertThat(response.status()).isEqualTo("ok");
        assertStats(response.pss(), 4, 150D, 150D, 270D, 285D, 297D);
        assertThat(response.vss().runCount()).isEqualTo(4);
        assertThat(response.javaHeap().runCount()).isEqualTo(4);
        assertThat(response.pss().averageBytes()).isEqualTo(150D);
    }

    @Test
    void zeroIsValidAndMissingAllMetricsIsRejected() {
        IngestConfigurationProperties properties = properties();
        var validator = new MemoryEventValidator(properties, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
        validator.validate(new com.shanshui.apmserver.memory.api.MemoryIngestCommand(2, "zero", "memory_peak_summary",
                NOW.toEpochMilli(), "session", CrashTestSupport.PROCESS_ID, "device", "com.example.app", "1.0", 1, "build", "prod",
                "official", "16", "Pixel", "wifi", null, null,
                peakSummary(0L, null, null, "com.example.app", false, null)));
        assertThatThrownBy(() -> validator.validate(new com.shanshui.apmserver.memory.api.MemoryIngestCommand(2,
                "missing", "memory_peak_summary", NOW.toEpochMilli(), "session", CrashTestSupport.PROCESS_ID, "device", "com.example.app", "1.0",
                1, "build", "prod", "official", "16", "Pixel", "wifi", null, null,
                peakSummary(null, null, null, "com.example.app", true, null))))
                .isInstanceOf(EventValidationException.class)
                .hasMessageContaining("至少需要提供一项");
    }

    @Test
    void rejectsNegativeAndUnsafeMemoryValuesAndSchemaFractions() {
        IngestConfigurationProperties properties = properties();
        var validator = new MemoryEventValidator(properties, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
        assertThatThrownBy(() -> validator.validate(new com.shanshui.apmserver.memory.api.MemoryIngestCommand(2,
                "negative", "memory_peak_summary", NOW.toEpochMilli(), "session", CrashTestSupport.PROCESS_ID, "device", "com.example.app", "1.0",
                1, "build", "prod", "official", "16", "Pixel", "wifi", null, null,
                peakSummary(-1L, null, null, "com.example.app", true, null))))
                .isInstanceOf(EventValidationException.class)
                .hasMessageContaining("非负整数");
        assertThatThrownBy(() -> validator.validate(new com.shanshui.apmserver.memory.api.MemoryIngestCommand(2,
                "too-large", "memory_peak_summary", NOW.toEpochMilli(), "session", CrashTestSupport.PROCESS_ID, "device", "com.example.app", "1.0",
                1, "build", "prod", "official", "16", "Pixel", "wifi", null, null,
                peakSummary(properties.getMaxMemoryMetricBytes() + 1, null, null,
                        "com.example.app", true, null))))
                .isInstanceOf(EventValidationException.class)
                .hasMessageContaining("安全整数上限");

        EventSchemaValidator schema = new EventSchemaValidator();
        assertThatThrownBy(() -> schema.validateBatch(new ObjectMapper().readTree(
                "{\"requestId\":\"fraction\",\"events\":[{\"schemaVersion\":2,"
                        + "\"eventId\":\"fraction\",\"eventType\":\"memory_peak_summary\","
                        + "\"occurredAt\":1,\"sessionId\":\"s\",\"processId\":\"11111111-1111-4111-8111-111111111111\",\"anonymousDeviceId\":\"d\","
                        + "\"packageName\":\"com.example.app\",\"appVersion\":\"1\",\"versionCode\":1,"
                        + "\"buildId\":\"b\",\"environment\":\"p\",\"channel\":\"c\","
                        + "\"osVersion\":\"16\",\"deviceModel\":\"m\",\"memoryPeakSummary\":{"
                        + "\"pss\":{\"bytes\":1.5},\"processName\":\"com.example.app\"}}]}")))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("bytes 必须是整数");
    }

    @Test
    void mixedBatchRejectsConflictingMemoryPayloadPerEvent() {
        IngestConfigurationProperties properties = properties();
        InMemoryMemoryMetricsRepository repository = new InMemoryMemoryMetricsRepository(CrashTestSupport.storageProperties());
        BatchIngestionService ingestion = ingestion(properties, repository);
        EventEnvelope conflicting = new EventEnvelope(2, "conflict", "memory_peak_summary", NOW.toEpochMilli(), "session", CrashTestSupport.PROCESS_ID,
                "device-conflict", "com.example.app", "1.0", 1, "build", "prod", "official", "16", "Pixel",
                "wifi", null, null, CrashTestSupport.crash("java.lang.IllegalStateException", "boom", 1, "A"),
                null, null, null, peakSummary(10L, null, null, "com.example.app", true, null));
        var response = ingestion.ingest(APP_ID, CrashTestSupport.batch(List.of(memory("valid", 10L, null, null), conflicting)));
        assertThat(response.accepted()).isEqualTo(1);
        assertThat(response.rejected()).isEqualTo(1);
        assertThat(response.errors()).extracting(error -> error.code()).contains("INVALID_MEMORY_PAYLOAD");
    }

    @Test
    void hashesAnonymousDeviceIdExactlyOnce() {
        IngestConfigurationProperties properties = properties();
        InMemoryMemoryMetricsRepository repository = new InMemoryMemoryMetricsRepository(CrashTestSupport.storageProperties());
        BatchIngestionService ingestion = ingestion(properties, repository);
        ingestion.ingest(APP_ID, CrashTestSupport.batch(List.of(memory("hash", 1L, null, null))));
        var stored = repository.findByEventId(APP_ID, "hash").orElseThrow();
        assertThat(stored.processId()).isEqualTo(CrashTestSupport.PROCESS_ID);
        assertThat(stored.metadata().anonymousDeviceId())
                .isEqualTo(new MemorySanitizer(properties).hashDeviceId("device-hash"));
    }

    @Test
    void preservesDigitsInProcessAndActivityNamesForExactFilters() {
        IngestConfigurationProperties properties = properties();
        InMemoryMemoryMetricsRepository repository = new InMemoryMemoryMetricsRepository(CrashTestSupport.storageProperties());
        BatchIngestionService ingestion = ingestion(properties, repository);
        EventEnvelope event = new EventEnvelope(2, "named", "memory_peak_summary", NOW.toEpochMilli(), "session", CrashTestSupport.PROCESS_ID,
                "device-named", "com.example.app2", "1.0", 1, "symbol-validation-2026-09-20", "prod", "official", "16", "Pixel",
                "wifi", null, null, null, null, null, null,
                peakSummary(42L, null, null, "com.example.app2:worker", true,
                        "com.example.MainActivity2"));

        ingestion.ingest(APP_ID, CrashTestSupport.batch(List.of(event)));

        var stored = repository.findByEventId(APP_ID, "named").orElseThrow();
        assertThat(stored.processName()).isEqualTo("com.example.app2:worker");
        assertThat(stored.payload().pss().scene()).isEqualTo("com.example.MainActivity2");
        assertThat(stored.metadata().buildId()).isEqualTo("symbol-validation-2026-09-20");
    }

    @Test
    void trendFillsEmptyUtcBucketsWithNulls() {
        IngestConfigurationProperties properties = properties();
        InMemoryMemoryMetricsRepository repository = new InMemoryMemoryMetricsRepository(CrashTestSupport.storageProperties());
        BatchIngestionService ingestion = ingestion(properties, repository);
        ingestion.ingest(APP_ID, CrashTestSupport.batch(List.of(
                memoryAt("first", NOW.plus(5, java.time.temporal.ChronoUnit.MINUTES), 100L),
                memoryAt("third", NOW.plus(2, java.time.temporal.ChronoUnit.HOURS)
                        .plus(5, java.time.temporal.ChronoUnit.MINUTES), 300L))));
        MemoryMetricsQueryService query = new MemoryMetricsQueryService(repository, CrashTestSupport.queryProperties(),
                Clock.fixed(NOW, ZoneOffset.UTC), new com.shanshui.apmserver.platform.api.AnalysisDeviceKey("test"));
        var trend = query.trend(APP_ID, "pss", "hour", NOW.toString(),
                NOW.plus(3, java.time.temporal.ChronoUnit.HOURS).toString(), MemoryQueryCommand.empty());
        assertThat(trend.points()).hasSize(3);
        assertThat(trend.points().get(1).runCount()).isZero();
        assertThat(trend.points().get(1).p50Bytes()).isNull();
        assertThat(trend.points().get(0).p50Bytes()).isEqualTo(100D);
        assertThat(trend.points().get(2).p50Bytes()).isEqualTo(300D);
    }

    /** 峰值窗口独立于公共窗口，起点可以早于接收窗口。 */
    @Test
    void peakHistoryWindowUsesPersistedEndAndKeepsBoundaryExclusive() {
        var properties = properties();
        properties.setMaxFutureSkewMinutes(5);
        var validator = new MemoryEventValidator(properties, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
        long boundary = NOW.minusSeconds(90L * 86400).toEpochMilli();
        validator.validate(peakCommand(boundary + 1));
        validator.validate(peakCommand(NOW.minusSeconds(8L * 86400).toEpochMilli()));
        assertThatThrownBy(() -> validator.validate(peakCommand(boundary)))
                .isInstanceOf(EventValidationException.class).hasMessageContaining("历史窗口");
        assertThatThrownBy(() -> validator.validate(peakCommand(NOW.plusSeconds(86400).toEpochMilli())))
                .isInstanceOf(EventValidationException.class).hasMessageContaining("未来窗口");
        assertThat(properties.getMaxPastDays()).isNotEqualTo(properties.getMaxMemoryPeakPastDays());
    }

    /** 不同指标上下文筛选互不借用，时间统一按运行截止归属。 */
    @Test
    void filtersEachPeakContextAndRetainsOriginalVersion() {
        var repository = new InMemoryMemoryMetricsRepository(CrashTestSupport.storageProperties());
        var base = memory("contexts", 200L, 500L, 80L);
        long end = base.occurredAt();
        var payload = new MemoryPeakSummaryPayload("com.example.app", end - 86400000, end,
                new com.shanshui.apmserver.memory.api.MemoryPeak(200L, end - 1000, true, "A"),
                new com.shanshui.apmserver.memory.api.MemoryPeak(500L, end - 2000, false, null),
                new com.shanshui.apmserver.memory.api.MemoryPeak(80L, end - 3000, true, "B"));
        var event = new EventEnvelope(base.schemaVersion(), base.eventId(), base.eventType(), base.occurredAt(),
                base.sessionId(), base.processId(), base.anonymousDeviceId(), base.packageName(), base.appVersion(),
                base.versionCode(), base.buildId(), base.environment(), base.channel(), base.osVersion(), base.deviceModel(),
                base.networkType(), null, null, null, null, null, null, payload);
        ingestion(properties(), repository).ingest(APP_ID, CrashTestSupport.batch(List.of(event, event)));
        var query = new MemoryMetricsQueryService(repository, CrashTestSupport.queryProperties(), Clock.fixed(NOW, ZoneOffset.UTC), new com.shanshui.apmserver.platform.api.AnalysisDeviceKey("test"));
        var response = query.summary(APP_ID, NOW.minusSeconds(60).toString(), NOW.toString(),
                new MemoryQueryCommand(null, null, null, null, "A", true, null, null));
        assertThat(response.pss().runCount()).isEqualTo(1);
        assertThat(response.vss().runCount()).isZero();
        assertThat(response.javaHeap().runCount()).isZero();
        assertThat(repository.findByEventId(APP_ID, "contexts").orElseThrow().appVersion()).isEqualTo("1.0");
    }

    /** 构造长运行补报命令，峰值与起点均可早于历史窗口。 */
    private com.shanshui.apmserver.memory.api.MemoryIngestCommand peakCommand(long end) {
        long start = end - 100L * 86400000;
        var payload = new MemoryPeakSummaryPayload("com.example.app", start, end,
                new com.shanshui.apmserver.memory.api.MemoryPeak(0L, start, true, null), null, null);
        return new com.shanshui.apmserver.memory.api.MemoryIngestCommand(2, "history", "memory_peak_summary", end,
                "session", CrashTestSupport.PROCESS_ID, "device", "com.example.app", "1.0", 1, "build", "prod",
                "official", "16", "Pixel", null, null, null, payload);
    }

    private BatchIngestionService ingestion(IngestConfigurationProperties properties,
                                             InMemoryMemoryMetricsRepository memoryRepository) {
        var storage = CrashTestSupport.storageProperties();
        var crashRepository = new InMemoryCrashRepository(storage);
        var crashProcessor = CrashTestSupport.processor(new CrashEventValidator(properties, new ObjectMapper()),
                new CrashSanitizer(properties), new CrashFingerprintService(), crashRepository);
        var jankRepository = new InMemoryJankEventRepository(storage);
        var jankProcessor = new JankMetricEventProcessor(new JankMetricEventValidator(properties, new ObjectMapper()),
                new JankSanitizer(properties), new JankWriteCoordinator(jankRepository));
        var memoryProcessor = new MemoryEventProcessor(new MemoryEventValidator(properties, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC)),
                new MemorySanitizer(properties), new MemoryWriteCoordinator(memoryRepository), new com.shanshui.apmserver.platform.api.AnalysisDeviceKey("test"));
        var metrics = new MicrometerTelemetryMetrics(new SimpleMeterRegistry());
        return new BatchIngestionService(crashProcessor, jankProcessor, memoryProcessor, metrics, metrics, metrics);
    }

    private EventEnvelope memory(String id, Long pss, Long vss, Long javaHeap) {
        return memoryAt(id, NOW.minusSeconds(1), pss, vss, javaHeap);
    }

    private EventEnvelope memoryAt(String id, Instant occurredAt, Long pss) {
        return memoryAt(id, occurredAt, pss, null, null);
    }

    private EventEnvelope memoryAt(String id, Instant occurredAt, Long pss, Long vss, Long javaHeap) {
        return new EventEnvelope(2, id, "memory_peak_summary", occurredAt.toEpochMilli(), "session", CrashTestSupport.PROCESS_ID, "device-" + id,
                "com.example.app", "1.0", 1, "build", "prod", "official", "16", "Pixel", "wifi", null, null,
                null, null, null, null, peakSummaryAt(occurredAt.toEpochMilli(), pss, vss, javaHeap, "com.example.app", true,
                        "com.example.HomeActivity"));
    }

    private IngestConfigurationProperties properties() {
        return CrashTestSupport.ingestProperties();
    }

    private void assertStats(MemoryMetricStats value, long count, double average, double p50, double p90,
                             double p95, double p99) {
        assertThat(value.runCount()).isEqualTo(count);
        assertThat(value.averageBytes()).isEqualTo(average);
        assertThat(value.p50Bytes()).isEqualTo(p50);
        assertThat(value.p90Bytes()).isEqualTo(p90);
        assertThat(value.p95Bytes()).isEqualTo(p95);
        assertThat(value.p99Bytes()).isEqualTo(p99);
        assertThat(value.status()).isEqualTo("ok");
    }
    /** 使用固定时钟创建单轮测试峰值，便于原有统计夹具复用。 */
    private MemoryPeakSummaryPayload peakSummary(Long pss, Long vss, Long heap, String process, boolean foreground, String scene) {
        return peakSummaryAt(NOW.toEpochMilli(), pss, vss, heap, process, foreground, scene);
    }

    /** 为每项峰值固定独立上下文，并保留测试运行的观测截止。 */
    private MemoryPeakSummaryPayload peakSummaryAt(long time, Long pss, Long vss, Long heap,
                                                    String process, boolean foreground, String scene) {
        return new MemoryPeakSummaryPayload(process, time, time,
                pss == null ? null : new com.shanshui.apmserver.memory.api.MemoryPeak(pss, time, foreground, scene),
                vss == null ? null : new com.shanshui.apmserver.memory.api.MemoryPeak(vss, time, foreground, scene),
                heap == null ? null : new com.shanshui.apmserver.memory.api.MemoryPeak(heap, time, foreground, scene));
    }

    /** 全局并列排序、去重与跨应用边界不改变统计分母。 */
    @Test
    void ranksOnlyTwentyMatchingRuns() {
        var repository = new InMemoryMemoryMetricsRepository(CrashTestSupport.storageProperties());
        var service = ingestion(properties(), repository);
        var events = java.util.stream.IntStream.range(0, 25)
                .mapToObj(index -> memory("run-%02d".formatted(24 - index), 0L, null, null)).toList();
        service.ingest(APP_ID, CrashTestSupport.batch(events));
        service.ingest(APP_ID, CrashTestSupport.batch(List.of(events.getFirst())));
        service.ingest(UUID.randomUUID(), CrashTestSupport.batch(List.of(memory("other", 100L, null, null))));
        var key = new com.shanshui.apmserver.platform.api.AnalysisDeviceKey("test");
        var query = new MemoryMetricsQueryService(repository, CrashTestSupport.queryProperties(), Clock.fixed(NOW, ZoneOffset.UTC), key);
        var filters = new com.shanshui.apmserver.memory.api.MemoryMetricQuery(" 1.0 ", null, "Pixel ", null, null, true, null, null);
        var result = query.runs(APP_ID, "pss", null, null, filters);
        assertThat(result.items()).hasSize(20);
        assertThat(result.items().getFirst().eventId()).isEqualTo("run-00");
        assertThat(result.items().getLast().eventId()).isEqualTo("run-19");
        assertThat(query.summary(APP_ID, null, null, filters).pss().runCount()).isEqualTo(25);
        assertThat(query.runs(APP_ID, "vss", null, null, filters).items()).isEmpty();
    }

    /** 区分应用、字段和完整数值，不泄露匹配摘要。 */
    @Test void scopesMatchingKeysAndPreservesInteriorSymbols() {
        var key = new com.shanshui.apmserver.platform.api.AnalysisDeviceKey("test");
        var original = MemoryDimensions.of(key, APP_ID, "000123456789", "000123456789");
        assertThat(original.version()).isNotEqualTo(original.model())
                .isNotEqualTo(MemoryDimensions.of(key, UUID.randomUUID(), "000123456789", null).version())
                .isNotEqualTo(MemoryDimensions.of(key, APP_ID, "123456789", null).version());
        assertThat(original.toString()).doesNotContain(original.model(), original.version());
        assertThat(MemoryDimensions.normalized("\t  A+_ %  001 \r")).isEqualTo("A+_ %  001");
        assertThat(MemoryDimensions.matches("202612191230", null, "[phone]", null)).isFalse();
        assertThat(MemoryDimensions.matches("A", null, " a ", null)).isFalse();
    }
}
