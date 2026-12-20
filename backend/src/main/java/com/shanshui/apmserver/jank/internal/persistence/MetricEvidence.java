package com.shanshui.apmserver.jank.internal.persistence;

import com.shanshui.apmserver.jank.internal.domain.JankStoredSignal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 仅比较落库后可复原的字段。接收时间和请求 ID 不参与重试判断。 */
final class MetricEvidence {
    /** 原始表与明细表都保存的维度。 */
    static Map<String, Object> dimensions(JankStoredSignal event) {
        // 统一使用毫秒精度，数据库读取时也转换为毫秒。
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("event_id", event.eventId());
        fields.put("event_ms", event.occurredAt().toEpochMilli());
        fields.put("session_id", event.sessionId());
        fields.put("process_id", Objects.toString(event.processId(), ""));
        fields.put("anonymous_device_id", event.anonymousDeviceId());
        fields.put("app_version", event.appVersion());
        fields.put("channel", event.channel());
        fields.put("environment", event.environment());
        fields.put("os_version", event.osVersion());
        fields.put("device_model", event.deviceModel());
        return fields;
    }

    /** 原始表额外保存的身份。 */
    static Map<String, Object> raw(JankStoredSignal event) {
        // 允许网络类型缺省。
        var fields = dimensions(event);
        fields.put("event_type", event.eventType());
        fields.put("schema_version", event.schemaVersion());
        fields.put("package_name", event.packageName());
        fields.put("version_code", event.versionCode());
        fields.put("build_id", event.buildId());
        fields.put("network_type", Objects.toString(event.networkType(), ""));
        fields.put("measurements", event.measurements());
        fields.put("attributes", event.attributes());
        return fields;
    }

    /** 统一内存与同批比较规则，直方图按键值比较。 */
    static boolean equivalent(JankStoredSignal left, JankStoredSignal right) {
        return raw(left).equals(raw(right))
                && Objects.equals(left.frameSceneSummary(), right.frameSceneSummary())
                && Objects.equals(left.foregroundSuspensionSummary(), right.foregroundSuspensionSummary());
    }
}
