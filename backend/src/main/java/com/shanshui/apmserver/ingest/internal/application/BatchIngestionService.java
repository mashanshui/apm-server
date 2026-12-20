package com.shanshui.apmserver.ingest.internal.application;

import com.shanshui.apmserver.crash.api.CrashEventProcessing;
import com.shanshui.apmserver.crash.api.CrashIngestCommand;
import com.shanshui.apmserver.crash.api.CrashMetrics;
import com.shanshui.apmserver.ingest.api.IngestMetrics;
import com.shanshui.apmserver.jank.api.JankMetricEventProcessing;
import com.shanshui.apmserver.jank.api.JankMetricIngestCommand;
import com.shanshui.apmserver.jank.api.JankMetrics;
import com.shanshui.apmserver.memory.api.MemoryEventProcessing;
import com.shanshui.apmserver.memory.api.MemoryIngestCommand;
import com.shanshui.apmserver.anr.api.AnrEventProcessing;
import com.shanshui.apmserver.anr.api.AnrIngestCommand;
import com.shanshui.apmserver.ingest.api.EventIngestionService;
import com.shanshui.apmserver.telemetry.api.EventValidationException;
import com.shanshui.apmserver.ingest.api.InvalidBatchException;

import com.shanshui.apmserver.ingest.api.BatchIngestResponse;
import com.shanshui.apmserver.identity.api.AuthenticatedApp;
import com.shanshui.apmserver.identity.api.PackageNameMismatchException;
import com.shanshui.apmserver.ingest.api.EventBatchRequest;
import com.shanshui.apmserver.ingest.api.EventEnvelope;
import com.shanshui.apmserver.ingest.api.EventError;
import com.shanshui.apmserver.telemetry.api.SignalIngestResult;
import com.shanshui.apmserver.telemetry.api.ValidationIssue;
import com.shanshui.apmserver.platform.api.EventStoreUnavailableException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class BatchIngestionService implements EventIngestionService {

    /** 接收失败只记录安全类别和数量。 */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(BatchIngestionService.class);
    /** Spring 接收入口使用独立观测存储。 */
    @org.springframework.beans.factory.annotation.Autowired
    private HealthObservationStore observations;
    private final CrashEventProcessing crashProcessor;
    private final JankMetricEventProcessing jankMetricProcessor;
    private final MemoryEventProcessing memoryProcessor;
    /** ANR 独立事件处理器。 */
    private final AnrEventProcessing anrProcessor;
    private final IngestMetrics ingestMetrics;
    private final CrashMetrics crashMetrics;
    private final JankMetrics jankMetrics;
    private final Clock clock = Clock.systemUTC();

    @org.springframework.beans.factory.annotation.Autowired
    public BatchIngestionService(CrashEventProcessing crashProcessor,
                                 JankMetricEventProcessing jankMetricProcessor,
                                 MemoryEventProcessing memoryProcessor,
                                 AnrEventProcessing anrProcessor,
                                 IngestMetrics ingestMetrics,
                                 CrashMetrics crashMetrics,
                                 JankMetrics jankMetrics) {
        this.crashProcessor = crashProcessor;
        this.jankMetricProcessor = jankMetricProcessor;
        this.memoryProcessor = memoryProcessor;
        this.anrProcessor = anrProcessor;
        this.ingestMetrics = ingestMetrics;
        this.crashMetrics = crashMetrics;
        this.jankMetrics = jankMetrics;
    }

    /** 保留已有领域测试的构造方式。 */
    public BatchIngestionService(CrashEventProcessing crashProcessor,
                                 JankMetricEventProcessing jankMetricProcessor,
                                 MemoryEventProcessing memoryProcessor,
                                 IngestMetrics ingestMetrics,
                                 CrashMetrics crashMetrics,
                                 JankMetrics jankMetrics) {
        this(crashProcessor, jankMetricProcessor, memoryProcessor, (appId, command, receivedAt) -> {
            throw new EventValidationException(List.of(new ValidationIssue("ANR_PROCESSOR_UNAVAILABLE", "ANR 事件处理器未装配")));
        }, ingestMetrics, crashMetrics, jankMetrics);
    }

    /** 兼容仅装配 Crash/Jank 处理器的领域级测试和旧内部调用。 */
    public BatchIngestionService(CrashEventProcessing crashProcessor,
                                 JankMetricEventProcessing jankMetricProcessor,
                                 IngestMetrics ingestMetrics,
                                 CrashMetrics crashMetrics,
                                 JankMetrics jankMetrics) {
        this(crashProcessor, jankMetricProcessor, (appId, command, receivedAt) -> {
            throw new EventValidationException(List.of(
                    new ValidationIssue("MEMORY_PROCESSOR_UNAVAILABLE", "内存事件处理器未装配")));
        }, ingestMetrics, crashMetrics, jankMetrics);
    }

    @Override
    public BatchIngestResponse ingest(AuthenticatedApp app, EventBatchRequest request) {
        if (request == null || request.events() == null || request.events().isEmpty()) {
            throw new InvalidBatchException("events 不能为空");
        }
        validateAppPackage(app, request.events());
        java.util.UUID appId = app.appId();
        String requestId = request.requestId() == null || request.requestId().isBlank()
                ? UUID.randomUUID().toString() : request.requestId();
        Instant receivedAt = Instant.now(clock);
        List<EventError> errors = new ArrayList<>();
        int rejectedEvents = 0;
        int acceptedEvents = 0;
        int duplicateEvents = 0;
        ingestMetrics.received(request.events().size());
        // 夹带其他领域载荷的项仍走原互斥校验，不能在映射时丢失。
        var commands = new java.util.LinkedHashMap<Integer, JankMetricIngestCommand>();
        for (int index = 0; index < request.events().size(); index++) {
            // 使用原始位置而不是指标子集位置。
            var event = request.events().get(index);
            if (isJankMetricEvent(event) && !"jank".equals(event.eventType()) && event.health() == null
                    && event.crash() == null && event.anr() == null && event.memoryPeakSummary() == null
                    && event.jank() == null) {
                commands.put(index, new JankMetricIngestCommand(
                    event.schemaVersion(), event.eventId(), event.eventType(), event.occurredAt(),
                    event.sessionId(), event.processId(), event.anonymousDeviceId(), event.packageName(), event.appVersion(),
                    event.versionCode(), event.buildId(), event.environment(), event.channel(), event.osVersion(),
                    event.deviceModel(), event.networkType(), event.measurements(), event.attributes(),
                    event.frameSceneSummary(), event.foregroundSuspensionSummary()));
            }
        }
        // 临时失败整批重试，已写入项由下次查重确认。
        java.util.Map<Integer, JankMetricEventProcessing.Result> metrics;
        try {
            metrics = commands.isEmpty() ? java.util.Map.of() : jankMetricProcessor.ingestBatch(appId, commands, receivedAt);
        } catch (EventStoreUnavailableException unavailable) {
            ingestMetrics.retryableFailure();
            throw unavailable;
        }
        for (int index = 0; index < request.events().size(); index++) {
            EventEnvelope event = request.events().get(index);
            if (event != null && "jank".equals(event.eventType())) {
                jankMetrics.jankReceived();
            }
            try {
                // 以原始解压字节为准，避免 JSON 转义在绑定后缩短而绕过单事件上限。
                if (event != null && "anr".equals(event.eventType()) && request.eventBytes() != null
                        && request.eventBytes().get(index) > 256L * 1024) {
                    throw new EventValidationException(List.of(new ValidationIssue("EVENT_TOO_LARGE", "单事件超过大小上限")));
                }
                if (event != null && "anr".equals(event.eventType()) && request.dispatchTimelineBytes() != null
                        && request.dispatchTimelineBytes().get(index) > 16L * 1024) {
                    throw new EventValidationException(List.of(new ValidationIssue("EVENT_TOO_LARGE", "消息调度分区超过大小上限")));
                }
                SignalIngestResult processed = commands.containsKey(index)
                        ? metrics.get(index).requireSignal() : processEvent(appId, event, receivedAt);
                acceptedEvents += processed.appendResult().accepted();
                duplicateEvents += processed.appendResult().duplicate();
                if (isJankMetricEvent(event)) {
                    jankMetrics.jankSchemaVersion(processed.metadata().schemaVersion());
                    jankMetrics.jankAlgorithmVersion(processed.metadata().eventType(), processed.algorithmVersion());
                }
                Duration delay = Duration.between(processed.metadata().occurredAt(), receivedAt);
                if (!delay.isNegative()) {
                    ingestMetrics.uploadDelay(delay);
                    if ("crash".equals(processed.metadata().eventType())) {
                        crashMetrics.visibleDelay(delay);
                    }
                }
            } catch (EventValidationException ex) {
                rejectedEvents++;
                if (event != null && "crash".equals(event.eventType())) {
                    log.warn("Crash 接收校验失败：问题数量={}", ex.getIssues().size());
                }
                boolean metricEvent = event != null && isJankMetricEvent(event);
                if (event != null && "jank".equals(event.eventType())) {
                    jankMetrics.jankRejected();
                }
                if (metricEvent && ex.getIssues().stream()
                        .anyMatch(issue -> "UNSUPPORTED_SCHEMA_VERSION".equals(issue.code()))) {
                    jankMetrics.jankSchemaRejected();
                }
                if (metricEvent && ex.getIssues().stream()
                        .anyMatch(issue -> issue.code().contains("ALGORITHM_VERSION"))) {
                    jankMetrics.jankAlgorithmRejected();
                }
                String eventId = event == null ? null : event.eventId();
                for (ValidationIssue issue : ex.getIssues()) {
                    errors.add(new EventError(index, eventId, issue.code(), issue.message(), false));
                }
            } catch (EventStoreUnavailableException ex) {
                ingestMetrics.retryableFailure();
                throw ex;
            }
        }
        ingestMetrics.rejected(rejectedEvents);
        ingestMetrics.duplicate(duplicateEvents);
        return BatchIngestResponse.accepted(requestId, acceptedEvents, rejectedEvents, duplicateEvents, errors);
    }

    /** 仅供领域级测试和内部调用；HTTP 接收入口始终使用数据库鉴权得到的应用身份。 */
    public BatchIngestResponse ingest(java.util.UUID appId, EventBatchRequest request) {
        String packageName = request == null || request.events() == null
                ? "" : request.events().stream()
                .filter(event -> event != null && event.packageName() != null)
                .map(EventEnvelope::packageName)
                .findFirst()
                .orElse("");
        return ingest(new AuthenticatedApp(appId, packageName), request);
    }

    private void validateAppPackage(AuthenticatedApp app, List<EventEnvelope> events) {
        for (EventEnvelope event : events) {
            if (event == null || event.packageName() == null
                    || !app.packageName().equals(event.packageName())) {
                throw new PackageNameMismatchException();
            }
        }
    }

    private boolean isJankMetricEvent(EventEnvelope event) {
        return event != null && ("jank".equals(event.eventType())
                || "frame_scene_summary".equals(event.eventType())
                || "foreground_suspension_summary".equals(event.eventType()));
    }

    /** 按事件类型分派，互斥载荷错误只拒绝对应事件。 */
    private SignalIngestResult processEvent(java.util.UUID appId, EventEnvelope event, Instant receivedAt) {
        if (event != null && (event.health() != null || "health_observation".equals(event.eventType()))) {
            return observations.append(appId, event, receivedAt);
        }
        // ANR 载荷与其他事件载荷互斥，不能静默丢弃。
        if (event != null && event.anr() != null && !"anr".equals(event.eventType())) {
            throw new EventValidationException(List.of(new ValidationIssue("INVALID_ANR_PAYLOAD", "ANR 载荷必须匹配事件类型")));
        }
        if (event != null && "anr".equals(event.eventType())) {
            if (event.anr() == null || event.crash() != null || event.jank() != null || event.memoryPeakSummary() != null
                    || event.frameSceneSummary() != null || event.foregroundSuspensionSummary() != null) {
                throw new EventValidationException(List.of(new ValidationIssue("INVALID_ANR_PAYLOAD", "anr 事件必须且只能携带 anr 载荷")));
            }
            return anrProcessor.ingest(appId, new AnrIngestCommand(event.schemaVersion(), event.eventId(),
                    event.eventType(), event.occurredAt(), event.sessionId(), event.processId(), event.anonymousDeviceId(),
                    event.packageName(), event.appVersion(), event.versionCode(), event.buildId(), event.environment(),
                    event.channel(), event.osVersion(), event.deviceModel(), event.networkType(), event.measurements(),
                    event.attributes(), event.anr()), receivedAt);
        }
        // 其他领域不能在分派时悄悄忽略 Crash 及其诊断载荷。
        if (event != null && event.crash() != null && !"crash".equals(event.eventType())
                && !"app_start".equals(event.eventType()) && !"memory_peak_summary".equals(event.eventType())) {
            throw new EventValidationException(List.of(new ValidationIssue("INVALID_CRASH_PAYLOAD", "Crash 载荷必须匹配事件类型")));
        }
        // 其他领域不能悄悄忽略运行峰值载荷，避免数据被错误归类。
        if (event != null && event.memoryPeakSummary() != null && !"memory_peak_summary".equals(event.eventType())) {
            throw new EventValidationException(List.of(new ValidationIssue("INVALID_MEMORY_PAYLOAD", "峰值载荷必须匹配事件类型")));
        }
        if (event != null && "jank".equals(event.eventType())) {
            throw new EventValidationException(List.of(
                    new ValidationIssue("JANK_ARTIFACT_REQUIRED",
                            "卡顿个例必须通过 /ingest/v1/stack-artifacts:parse 上传")));
        }
        if (isJankMetricEvent(event) && event.jank() != null) {
            throw new EventValidationException(List.of(new ValidationIssue(
                    "frame_scene_summary".equals(event.eventType()) ? "INVALID_FRAME_PAYLOAD" : "INVALID_SUSPENSION_PAYLOAD",
                    "指标事件不能携带卡顿个例")));
        }
        if (event != null && "memory_peak_summary".equals(event.eventType())) {
            if (event.memoryPeakSummary() == null || event.crash() != null || event.jank() != null
                    || event.frameSceneSummary() != null || event.foregroundSuspensionSummary() != null) {
                throw new EventValidationException(List.of(
                        new ValidationIssue("INVALID_MEMORY_PAYLOAD", "memory_peak_summary 事件必须且只能携带 memoryPeakSummary 载荷")));
            }
            return memoryProcessor.ingest(appId, new MemoryIngestCommand(
                    event.schemaVersion(), event.eventId(), event.eventType(), event.occurredAt(),
                    event.sessionId(), event.processId(), event.anonymousDeviceId(), event.packageName(), event.appVersion(),
                    event.versionCode(), event.buildId(), event.environment(), event.channel(), event.osVersion(),
                    event.deviceModel(), event.networkType(), event.measurements(), event.attributes(),
                    event.memoryPeakSummary()), receivedAt);
        }
        CrashIngestCommand command = event == null ? null : new CrashIngestCommand(
                event.schemaVersion(), event.eventId(), event.eventType(), event.occurredAt(), event.sessionId(),
                event.processId(), event.anonymousDeviceId(), event.packageName(), event.appVersion(), event.versionCode(),
                event.buildId(), event.environment(), event.channel(), event.osVersion(), event.deviceModel(),
                event.networkType(), event.measurements(), event.attributes(), event.crash());
        return crashProcessor.ingest(appId, command, receivedAt);
    }
}
