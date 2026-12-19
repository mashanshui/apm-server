package com.shanshui.apmserver.jank.internal.domain;

import com.shanshui.apmserver.jank.api.JankAnalysis;
import com.shanshui.apmserver.jank.api.JankPayload;
import com.shanshui.apmserver.telemetry.api.EventMetadata;

/** 卡顿个例及其分析证据。 */
public record JankEvent(
        EventMetadata metadata,
        String fingerprint,
        String fingerprintVersion,
        String symbolicationStatus,
        JankPayload payload,
        JankAnalysis analysis,
        /** 有界方法摘要。 */
        String summary,
        /** 业务推断、其他或缺失。 */
        String summarySource) implements JankStoredSignal {

    /** 旧事件没有持久化摘要，读取时不额外解析路径。 */
    public JankEvent(EventMetadata metadata, String fingerprint, String fingerprintVersion,
                     String symbolicationStatus, JankPayload payload, JankAnalysis analysis) {
        this(metadata, fingerprint, fingerprintVersion, symbolicationStatus, payload, analysis, null, "missing");
    }
}
