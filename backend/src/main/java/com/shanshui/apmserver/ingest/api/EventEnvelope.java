package com.shanshui.apmserver.ingest.api;

import com.shanshui.apmserver.crash.api.CrashPayload;
import com.shanshui.apmserver.jank.api.ForegroundSuspensionSummaryPayload;
import com.shanshui.apmserver.jank.api.FrameSceneSummaryPayload;
import com.shanshui.apmserver.jank.api.JankPayload;
import com.shanshui.apmserver.memory.api.MemoryPeakSummaryPayload;
import com.shanshui.apmserver.anr.api.AnrPayload;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = false)
public record EventEnvelope(
        Integer schemaVersion,
        String eventId,
        String eventType,
        Long occurredAt,
        String sessionId,
        String processId,
        String anonymousDeviceId,
        String packageName,
        String appVersion,
        Integer versionCode,
        String buildId,
        String environment,
        String channel,
        String osVersion,
        String deviceModel,
        String networkType,
        Map<String, Object> measurements,
        Map<String, Object> attributes,
        CrashPayload crash,
        JankPayload jank,
        FrameSceneSummaryPayload frameSceneSummary,
        ForegroundSuspensionSummaryPayload foregroundSuspensionSummary,
        MemoryPeakSummaryPayload memoryPeakSummary,
        AnrPayload anr,
        /** 主进程观测载荷。 */
        Health health) {

    /** 采集时冻结的模块状态。 */
    public record Health(String kind, String jvm, @com.fasterxml.jackson.annotation.JsonProperty("native") String nativeState, String anr) {}
    /** 保留已有批次调用方的完整构造方式。 */
    public EventEnvelope(Integer schemaVersion, String eventId, String eventType, Long occurredAt,
                         String sessionId, String processId, String anonymousDeviceId, String packageName,
                         String appVersion, Integer versionCode, String buildId, String environment, String channel,
                         String osVersion, String deviceModel, String networkType, Map<String, Object> measurements,
                         Map<String, Object> attributes, CrashPayload crash, JankPayload jank,
                         FrameSceneSummaryPayload frameSceneSummary,
                         ForegroundSuspensionSummaryPayload foregroundSuspensionSummary,
                         MemoryPeakSummaryPayload memoryPeakSummary, AnrPayload anr) {
        this(schemaVersion, eventId, eventType, occurredAt, sessionId, processId, anonymousDeviceId,
                packageName, appVersion, versionCode, buildId, environment, channel, osVersion, deviceModel,
                networkType, measurements, attributes, crash, jank, frameSceneSummary,
                foregroundSuspensionSummary, memoryPeakSummary, anr, null);
    }



    /** 保留已有批次调用方的完整构造方式。 */
    public EventEnvelope(Integer schemaVersion, String eventId, String eventType, Long occurredAt,
                         String sessionId, String processId, String anonymousDeviceId, String packageName,
                         String appVersion, Integer versionCode, String buildId, String environment, String channel,
                         String osVersion, String deviceModel, String networkType, Map<String, Object> measurements,
                         Map<String, Object> attributes, CrashPayload crash, JankPayload jank,
                         FrameSceneSummaryPayload frameSceneSummary,
                         ForegroundSuspensionSummaryPayload foregroundSuspensionSummary,
                         MemoryPeakSummaryPayload memoryPeakSummary) {
        this(schemaVersion, eventId, eventType, occurredAt, sessionId, processId, anonymousDeviceId,
                packageName, appVersion, versionCode, buildId, environment, channel, osVersion, deviceModel,
                networkType, measurements, attributes, crash, jank, frameSceneSummary,
                foregroundSuspensionSummary, memoryPeakSummary, null);
    }

    /**
     * 保留 JVM Crash/启动事件原有构造签名，避免已有客户端和测试因新增互斥载荷字段而破坏编译兼容性。
     */
    public EventEnvelope(Integer schemaVersion,
                         String eventId,
                         String eventType,
                         Long occurredAt,
                         String sessionId,
                         String processId,
                         String anonymousDeviceId,
                         String packageName,
                         String appVersion,
                         Integer versionCode,
                         String buildId,
                         String environment,
                         String channel,
                         String osVersion,
                         String deviceModel,
                         String networkType,
                         Map<String, Object> measurements,
                         Map<String, Object> attributes,
                         CrashPayload crash) {
        this(schemaVersion, eventId, eventType, occurredAt, sessionId, processId, anonymousDeviceId,
                packageName, appVersion, versionCode, buildId, environment, channel, osVersion,
                deviceModel, networkType, measurements, attributes, crash, null, null, null, null);
    }

    /** 保留新增 Jank 结构化载荷前的完整构造签名。 */
    public EventEnvelope(Integer schemaVersion,
                         String eventId,
                         String eventType,
                         Long occurredAt,
                         String sessionId,
                         String processId,
                         String anonymousDeviceId,
                         String packageName,
                         String appVersion,
                         Integer versionCode,
                         String buildId,
                         String environment,
                         String channel,
                         String osVersion,
                         String deviceModel,
                         String networkType,
                         Map<String, Object> measurements,
                         Map<String, Object> attributes,
                         CrashPayload crash,
                         JankPayload jank,
                         FrameSceneSummaryPayload frameSceneSummary,
                         ForegroundSuspensionSummaryPayload foregroundSuspensionSummary) {
        this(schemaVersion, eventId, eventType, occurredAt, sessionId, processId, anonymousDeviceId,
                packageName, appVersion, versionCode, buildId, environment, channel, osVersion,
                deviceModel, networkType, measurements, attributes, crash, jank, frameSceneSummary,
                foregroundSuspensionSummary, null);
    }
}
