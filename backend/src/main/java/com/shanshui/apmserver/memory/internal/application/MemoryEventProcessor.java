package com.shanshui.apmserver.memory.internal.application;

import com.shanshui.apmserver.memory.internal.domain.MemoryDimensions;
import com.shanshui.apmserver.platform.api.AnalysisDeviceKey;
import com.shanshui.apmserver.memory.api.MemoryEventProcessing;
import com.shanshui.apmserver.memory.api.MemoryIngestCommand;
import com.shanshui.apmserver.memory.internal.domain.MemoryEvent;
import com.shanshui.apmserver.telemetry.api.EventMetadata;
import com.shanshui.apmserver.telemetry.api.SignalIngestResult;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** 将内存上传命令转换为领域事件并执行幂等写入。 */
@Service
public class MemoryEventProcessor implements MemoryEventProcessing {

    /** 峰值接收流程日志，仅包含标识与确认计数。 */
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(MemoryEventProcessor.class);
    /** 复用部署盐，独立于设备标识计算。 */
    private final AnalysisDeviceKey key;
    private final MemoryEventValidator validator;
    private final MemorySanitizer sanitizer;
    private final MemoryWriteCoordinator writeCoordinator;

    /** 注入域内清洗、去重写入和独立的维度摘要能力。 */
    public MemoryEventProcessor(MemoryEventValidator validator, MemorySanitizer sanitizer,
                                MemoryWriteCoordinator writeCoordinator, AnalysisDeviceKey key) {
        this.key = key;
        this.validator = validator;
        this.sanitizer = sanitizer;
        this.writeCoordinator = writeCoordinator;
    }

    /** 先完成结构校验，再分开计算匹配值和展示值。 */
    @Override
    public SignalIngestResult ingest(UUID appId, MemoryIngestCommand event, Instant receivedAt) {
        validator.validate(event);
        // 在通用脱敏前构造精确匹配摘要，之后不再保存维度原值。
        var dimensions = MemoryDimensions.of(key, appId, event.appVersion(), event.deviceModel());
        MemoryIngestCommand sanitized = sanitizer.sanitize(event);
        EventMetadata metadata = new EventMetadata(appId,
                sanitizer.sanitizeIdentifier(sanitized.packageName(), 255),
                sanitizer.sanitizeIdentifier(sanitized.eventId(), 128), sanitized.eventType(),
                Instant.ofEpochMilli(sanitized.occurredAt()), receivedAt, sanitized.schemaVersion(),
                // MemorySanitizer 已经完成匿名设备哈希，这里直接复用结果，避免同一设备因重复哈希产生不同 ID。
                sanitizer.sanitizeIdentifier(sanitized.sessionId(), 128), sanitized.processId(), sanitized.anonymousDeviceId(),
                sanitizer.sanitizeText(sanitized.appVersion(), 128), sanitized.versionCode(),
                sanitizer.sanitizeIdentifier(sanitized.buildId(), 256), sanitizer.sanitizeIdentifier(sanitized.environment(), 64),
                sanitizer.sanitizeIdentifier(sanitized.channel(), 128), sanitizer.sanitizeIdentifier(sanitized.osVersion(), 64),
                sanitizer.sanitizeText(sanitized.deviceModel(), 256), sanitizer.sanitizeIdentifier(sanitized.networkType(), 32),
                sanitized.measurements() == null ? Map.of() : sanitized.measurements(),
                sanitized.attributes() == null ? Map.of() : sanitized.attributes());
        MemoryEvent stored = new MemoryEvent(metadata, sanitized.memoryPeakSummary(), dimensions);
        var appendResult = writeCoordinator.append(appId, java.util.List.of(stored));
        LOGGER.info("memory peak persisted appId={} eventId={} accepted={} duplicate={}",
                appId, metadata.eventId(), appendResult.accepted(), appendResult.duplicate());
        return new SignalIngestResult(appendResult, metadata, null);
    }
}
