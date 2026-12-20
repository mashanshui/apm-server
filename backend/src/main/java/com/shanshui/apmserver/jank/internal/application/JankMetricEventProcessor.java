package com.shanshui.apmserver.jank.internal.application;

import com.shanshui.apmserver.jank.api.JankMetricEventProcessing;
import com.shanshui.apmserver.jank.api.JankMetricIngestCommand;
import com.shanshui.apmserver.jank.internal.domain.ForegroundSuspensionSummary;
import com.shanshui.apmserver.jank.internal.domain.FrameSceneSummary;
import com.shanshui.apmserver.jank.internal.domain.JankStoredSignal;
import com.shanshui.apmserver.telemetry.api.EventMetadata;
import com.shanshui.apmserver.telemetry.api.SignalIngestResult;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import com.shanshui.apmserver.telemetry.api.*;
import com.shanshui.apmserver.jank.internal.port.JankEventRepository.Outcome;

/** 将结构化指标命令转换为 Jank 模块存储模型。 */
@Service
public class JankMetricEventProcessor implements JankMetricEventProcessing {

    private final JankMetricEventValidator validator;
    private final JankSanitizer sanitizer;
    private final JankWriteCoordinator writeCoordinator;

    public JankMetricEventProcessor(JankMetricEventValidator validator, JankSanitizer sanitizer,
                                    JankWriteCoordinator writeCoordinator) {
        this.validator = validator;
        this.sanitizer = sanitizer;
        this.writeCoordinator = writeCoordinator;
    }

    /** 非法项直接返回全部问题，不占用有效事件的去重编号。 */
    @Override
    public Map<Integer, Result> ingestBatch(UUID appId, Map<Integer, JankMetricIngestCommand> commands,
                                             Instant receivedAt) {
        // 原请求索引到业务回执。
        Map<Integer, Result> output = new LinkedHashMap<>();
        // 按请求顺序保留通过验证的记录。
        Map<Integer, JankStoredSignal> valid = new TreeMap<>();
        commands.forEach((index, command) -> {
            try {
                valid.put(index, prepare(appId, command, receivedAt));
            } catch (EventValidationException invalid) {
                output.put(index, new Result(null, invalid.getIssues()));
            }
        });
        // 按有效项顺序合并仓储结果。
        var outcomes = writeCoordinator.appendMetrics(appId, List.copyOf(valid.values())).iterator();
        valid.forEach((index, event) -> {
            // 一条有效输入只产生一种业务结果。
            var outcome = outcomes.next();
            if (outcome == Outcome.CONFLICT) {
                output.put(index, new Result(null, List.of(new ValidationIssue("EVENT_ID_CONFLICT", "事件编号与已有记录冲突"))));
                return;
            }
            // 保持原有算法与延迟统计。
            var algorithm = event.isFrameSceneSummary() ? event.frameSceneSummary().algorithmVersion()
                    : event.foregroundSuspensionSummary().algorithmVersion();
            var counts = outcome == Outcome.ACCEPTED ? new AppendResult(1, 0) : new AppendResult(0, 1);
            output.put(index, new Result(new SignalIngestResult(counts, event.metadata(), algorithm), List.of()));
        });
        return output;
    }

    /** 校验并脱敏，保留原始毫秒时间。 */
    private JankStoredSignal prepare(UUID appId, JankMetricIngestCommand event, Instant receivedAt) {
        validator.validate(event);
        // 仅保留对应事件类型的已校验载荷。
        var frame = event.frameSceneSummary() == null ? null : sanitizer.sanitizeFrameScene(event.frameSceneSummary());
        // 挂起载荷不包含场景信息。
        var suspension = event.foregroundSuspensionSummary() == null
                ? null : sanitizer.sanitizeSuspension(event.foregroundSuspensionSummary());
        // 对齐原始表的 Float64 和 String 映射，消除整数与小数的表示差异。
        Map<String, Object> measurements = new LinkedHashMap<>();
        // 属性按原始表字符串值比较。
        Map<String, Object> attributes = new LinkedHashMap<>();
        if (event.measurements() != null) event.measurements().forEach((name, value) -> {
            if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) {
                throw new EventValidationException(List.of(new ValidationIssue("INVALID_EVENT", "测量值必须为有限数值")));
            }
            measurements.put(name, number.doubleValue());
        });
        if (event.attributes() != null) event.attributes().forEach((name, value) -> {
            if (value == null) throw new EventValidationException(List.of(new ValidationIssue("INVALID_EVENT", "属性值不能为空")));
            attributes.put(name, value.toString());
        });
        // 冻结本次比较与写入共用的身份。
        EventMetadata metadata = new EventMetadata(appId, sanitizer.sanitizeIdentifier(event.packageName(), 255),
                sanitizer.sanitizeIdentifier(event.eventId(), 128), event.eventType(),
                Instant.ofEpochMilli(event.occurredAt()), receivedAt, event.schemaVersion(),
                sanitizer.sanitizeIdentifier(event.sessionId(), 128), event.processId(), sanitizer.hashDeviceId(event.anonymousDeviceId()),
                sanitizer.sanitizeText(event.appVersion(), 128), event.versionCode(),
                sanitizer.sanitizeIdentifier(event.buildId(), 256), sanitizer.sanitizeIdentifier(event.environment(), 64),
                sanitizer.sanitizeIdentifier(event.channel(), 128), sanitizer.sanitizeIdentifier(event.osVersion(), 64),
                sanitizer.sanitizeText(event.deviceModel(), 256), sanitizer.sanitizeIdentifier(event.networkType(), 32),
                Map.copyOf(measurements), Map.copyOf(attributes));
        return frame != null
                ? new FrameSceneSummary(metadata, frame)
                : new ForegroundSuspensionSummary(metadata, suspension);
    }
}
