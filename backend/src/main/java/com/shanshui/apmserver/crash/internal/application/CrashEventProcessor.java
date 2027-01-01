package com.shanshui.apmserver.crash.internal.application;

import com.shanshui.apmserver.crash.internal.domain.RawStacks;
import com.shanshui.apmserver.crash.api.CrashEventProcessing;
import com.shanshui.apmserver.crash.api.CrashIngestCommand;
import com.shanshui.apmserver.crash.api.CrashPayload;
import com.shanshui.apmserver.crash.internal.domain.AppStartEvent;
import com.shanshui.apmserver.crash.internal.domain.CrashEvent;
import com.shanshui.apmserver.crash.internal.domain.CrashStoredSignal;
import com.shanshui.apmserver.crash.internal.port.CrashWritePort;
import com.shanshui.apmserver.telemetry.api.EventMetadata;
import com.shanshui.apmserver.telemetry.api.SignalIngestResult;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;

@Service
public class CrashEventProcessor implements CrashEventProcessing {

    /** 只输出安全阶段和计数，不输出异常或诊断原文。 */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(CrashEventProcessor.class);
    private final CrashEventValidator validator;
    private final CrashSanitizer sanitizer;
    private final CrashFingerprintService fingerprintService;
    private final CrashWritePort repository;
    /** 当前原始链序列化。 */
    private final tools.jackson.databind.ObjectMapper mapper;
    /** 跨库通知失败由活动构建定时对账补偿。 */
    private final com.shanshui.apmserver.crash.api.CrashSymbolicationWork work;
    /** 只查可用性，不执行还原。 */
    private final com.shanshui.apmserver.symbol.api.SymbolRegistry symbols;
    public CrashEventProcessor(CrashEventValidator validator,
                               CrashSanitizer sanitizer,
                               CrashFingerprintService fingerprintService,
                               CrashWritePort repository,
                               tools.jackson.databind.ObjectMapper mapper,
                               com.shanshui.apmserver.crash.api.CrashSymbolicationWork work,
                               com.shanshui.apmserver.symbol.api.SymbolRegistry symbols) {
        this.validator = validator;
        this.sanitizer = sanitizer;
        this.fingerprintService = fingerprintService;
        this.repository = repository;
        this.mapper = mapper;
        this.work = work;
        this.symbols = symbols;
    }

    @Override
    public SignalIngestResult ingest(java.util.UUID appId, CrashIngestCommand event, Instant receivedAt) {
        validator.validate(event);
        CrashIngestCommand sanitized = sanitizer.sanitize(event);
        // 脱敏文本可能变长；最终存储材料仍必须满足独立分区及事件预算。
        if (sanitized.crash() != null && sanitized.crash().diagnostics() != null) validator.validate(sanitized);
        CrashPayload crash = sanitized.crash();
        // 状态中的主异常永远不嵌入诊断；现场与辅助栈独立存放并共享摘要。
        var diagnostics = crash == null ? null : new CrashDiagnosticsStorage(mapper).encode(sanitized);
        boolean nativeCrash = crash != null && "native".equals(crash.kind());
        String exceptionType = crash == null ? null : nativeCrash ? crash.nativeCrash().signal().name()
                : crash.throwableChain().get(0).type();
        String fingerprint = "crash".equals(sanitized.eventType())
                ? nativeCrash ? fingerprintService.nativeTemporary(appId, sanitized.packageName(), sanitized.buildId(), crash.nativeCrash())
                : fingerprintService.temporary(appId, sanitized.packageName(), sanitized.buildId(), crash)
                : null;
        EventMetadata metadata = new EventMetadata(appId, sanitized.packageName(), sanitized.eventId(),
                sanitized.eventType(), Instant.ofEpochMilli(sanitized.occurredAt()), receivedAt,
                sanitized.schemaVersion(), sanitized.sessionId(), sanitized.processId(), sanitized.anonymousDeviceId(),
                sanitized.appVersion(), sanitized.versionCode(), sanitized.buildId(), sanitized.environment(),
                sanitized.channel(), sanitized.osVersion(), sanitized.deviceModel(), sanitized.networkType(),
                sanitized.measurements() == null ? Map.of() : sanitized.measurements(),
                sanitized.attributes() == null ? Map.of() : sanitized.attributes());
        // JVM 复用同一份脱敏 JSON，Native 只保留可靠关联的非空 Java 栈。
        String initial = crash == null ? "" : nativeCrash ? mapper.writeValueAsString(crash.nativeCrash())
                : mapper.writeValueAsString(new CrashPayload(crash.kind(), crash.fatal(), crash.throwableChain()));
        // 原始物理回溯由当前状态保留。
        var javaStack = nativeCrash ? crash.nativeCrash().javaStack() : null;
        // 主栈事实不参与后续状态发布。
        String original = !nativeCrash ? initial : javaStack == null || javaStack.frames() == null || javaStack.frames().isEmpty()
                ? "" : mapper.writeValueAsString(javaStack.frames());
        CrashStoredSignal stored = crash == null
                ? new AppStartEvent(metadata)
                : new CrashEvent(metadata, crash.kind(), Boolean.TRUE.equals(crash.fatal()),
                new com.shanshui.apmserver.crash.internal.domain.CrashState(appId, metadata.eventId(), metadata.buildId(), metadata.occurredAt(),
                        0, "pending", nativeCrash ? "native_symbolication_deferred" : "awaiting_processing",
                        nativeCrash ? "raw_native" : "raw_chain",
                        initial, exceptionType,
                        fingerprint, nativeCrash ? "native-tmp-v1" : "tmp-v1", "temporary", null, null, null, null, null,
                        diagnostics.captureSha256(), diagnostics.threadStacksPayload()), diagnostics.diagnosticsPayload(),
                new RawStacks(original, diagnostics.rawThreads()));
        var appendResult = repository.append(appId, java.util.List.of(stored));
        if (crash != null) log.info("Crash 接收已确认：accepted={} duplicate={} diagnostics={}",
                appendResult.accepted(), appendResult.duplicate(), crash.diagnostics() != null);
        if (crash != null && !nativeCrash) {
            // 两侧已确认后通知失败不能伪造未持久化；定时轮转仍可发现当前事件。
            try (var mapping = symbols.acquireVersioned(appId, metadata.appVersion(), metadata.buildId()).orElse(null)) {
                if (mapping != null) work.wake(appId, metadata.appVersion());
            } catch (Exception unavailable) {
                // 不记录含原始内容的异常；通知的可靠性由持久化轮转检查点补偿。
            }
        }
        if (nativeCrash) {
            try {
                work.wakeNative(appId, metadata.appVersion());
            } catch (Exception unavailable) {
                log.warn("Native 接收后工作通知失败，等待活动来源对账");
            }
        }
        return new SignalIngestResult(appendResult, metadata, null);
    }
}
