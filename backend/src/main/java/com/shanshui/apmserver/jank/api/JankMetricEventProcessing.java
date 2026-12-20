package com.shanshui.apmserver.jank.api;

import com.shanshui.apmserver.telemetry.api.SignalIngestResult;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import com.shanshui.apmserver.telemetry.api.ValidationIssue;
import com.shanshui.apmserver.telemetry.api.EventValidationException;

/** Jank 模块对公共批次编排暴露的指标事件处理能力。 */
public interface JankMetricEventProcessing {

    /** 校验错误按原请求索引归组。 */
    record Result(SignalIngestResult signal, List<ValidationIssue> issues) {
        /** 复用原批次的错误统计与回执路径。 */
        public SignalIngestResult requireSignal() {
            if (!issues.isEmpty()) throw new EventValidationException(issues);
            return signal;
        }
    }

    /** 同应用内指标批量分派，键为原始请求位置。 */
    Map<Integer, Result> ingestBatch(java.util.UUID appId, Map<Integer, JankMetricIngestCommand> commands,
                                     Instant receivedAt);
}
