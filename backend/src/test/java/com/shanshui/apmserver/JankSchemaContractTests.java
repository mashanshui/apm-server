package com.shanshui.apmserver;

import com.shanshui.apmserver.bootstrap.internal.config.IngestConfigurationProperties;
import com.shanshui.apmserver.ingest.api.EventBatchRequest;
import com.shanshui.apmserver.ingest.api.EventEnvelope;
import com.shanshui.apmserver.ingest.internal.protocol.EventSchemaValidator;
import com.shanshui.apmserver.jank.internal.application.JankMetricEventValidator;
import com.shanshui.apmserver.jank.internal.persistence.InMemoryJankEventRepository;
import com.shanshui.apmserver.telemetry.api.EventValidationException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JankSchemaContractTests {

    private final ObjectMapper mapper = CrashTestSupport.objectMapper();

    /** 两种指标载荷分别合法时，也不能在同一事件中同时出现。 */
    @Test
    void rejectsMixedRenderPayloads() {
        // 复用实际批次映射和业务层校验。
        var validator = new JankMetricEventValidator(CrashTestSupport.ingestProperties(), mapper);
        // 两种声明类型均须拒绝双载荷。
        for (String type : java.util.List.of("frame_scene_summary", "foreground_suspension_summary")) {
            // 各自合法的两份载荷。
            var event = new EventEnvelope(2, "mixed", type, System.currentTimeMillis(), "s",
                    CrashTestSupport.PROCESS_ID, "d", "com.example.app", "1", 1, "b", "prod", "c",
                    "1", "m", null, null, null, null, null,
                    new com.shanshui.apmserver.jank.api.FrameSceneSummaryPayload("scene", "fps-v1", 1000L, 50, 60.0, 50.0, null),
                    new com.shanshui.apmserver.jank.api.ForegroundSuspensionSummaryPayload("frame-metrics-v1", 1000L, 0L, 0, 200L));
            // 确认拒绝原因来自载荷互斥。
            var failure = assertThrows(EventValidationException.class,
                    () -> validator.validate(CrashTestSupport.metricCommand(event)));
            assertTrue(failure.getIssues().stream().anyMatch(issue -> issue.code().endsWith("_PAYLOAD")));
        }
    }

    @Test
    void fixedDatasetMetricsMatchBatchContractAndJsonJankIsRejected() throws Exception {
        IngestConfigurationProperties properties = properties();
        JankMetricEventValidator validator = new JankMetricEventValidator(properties, mapper);
        EventBatchRequest batch;
        try (InputStream input = getClass().getResourceAsStream("/fixtures/jank-dataset.json")) {
            batch = mapper.readValue(input, EventBatchRequest.class);
        }
        assertDoesNotThrow(() -> batch.events().stream()
                .filter(event -> !"jank".equals(event.eventType()))
                .forEach(event -> validator.validate(CrashTestSupport.metricCommand(event))));
        batch.events().stream().filter(event -> "jank".equals(event.eventType())).forEach(event -> {
            var response = CrashTestSupport.ingestion(new InMemoryJankEventRepository(CrashTestSupport.storageProperties()), properties)
                    .ingest(TestAppIds.id("app-a"), new EventBatchRequest("jank-contract", java.util.List.of(event)));
            assertTrue(response.errors().stream().anyMatch(error -> error.code().equals("JANK_ARTIFACT_REQUIRED")));
        });
    }

    @Test
    void unknownFieldsAreRejectedByTheJsonContract() {
        String json = "{\"schemaVersion\":1,\"eventId\":\"x\",\"eventType\":\"jank\","
                + "\"occurredAt\":1,\"sessionId\":\"s\",\"anonymousDeviceId\":\"d\","
                + "\"appVersion\":\"1\",\"versionCode\":1,\"buildId\":\"b\","
                + "\"environment\":\"prod\",\"channel\":\"c\",\"osVersion\":\"1\","
                + "\"deviceModel\":\"m\",\"unexpected\":true}";
        EventSchemaValidator schemaValidator = new EventSchemaValidator();
        assertThrows(RuntimeException.class, () -> schemaValidator.validateBatch(mapper.readTree(
                "{\"requestId\":\"r\",\"events\":[" + json + "]}")));
    }

    @Test
    void jsonJankUsesStableTransportErrorBeforeLegacyPayloadValidation() {
        IngestConfigurationProperties properties = properties();
        EventEnvelope event = new EventEnvelope(2, "x", "jank", System.currentTimeMillis(), "s", CrashTestSupport.PROCESS_ID, "d",
                "app", "1", 1, "b", "prod", "c", "1", "m", null, null, null, null,
                null, null, null);
        var response = CrashTestSupport.ingestion(new InMemoryJankEventRepository(CrashTestSupport.storageProperties()), properties)
                .ingest(TestAppIds.id("app-a"), new EventBatchRequest("jank-contract", java.util.List.of(event)));
        assertTrue(response.errors().stream().anyMatch(issue -> issue.code().equals("JANK_ARTIFACT_REQUIRED")));
    }

    private IngestConfigurationProperties properties() {
        IngestConfigurationProperties properties = CrashTestSupport.ingestProperties();
        properties.setMaxPastDays(3650);
        properties.setSupportedFpsAlgorithmVersions(java.util.List.of("fps-v1", "fps-v2"));
        properties.setSupportedSuspensionAlgorithmVersions(java.util.List.of("suspension-v1", "suspension-v2"));
        return properties;
    }
}
