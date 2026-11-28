package com.shanshui.apmserver.anr.internal.application;

import com.shanshui.apmserver.crash.api.DiagnosticSupport;
import com.shanshui.apmserver.telemetry.api.ValidationIssue;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 按事件校验和清理 ANR 消息调度分区。 */
final class AnrDispatchTimelineSupport {
    /** JavaScript 可安全表示的最大整数。 */
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    /** 采样前的观察窗口，单位微秒。 */
    private static final long WINDOW_US = 30_000_000L;
    /** 允许的分区字段。 */
    private static final Set<String> TIMELINE_FIELDS = Set.of("status", "reasons", "truncated", "capturedAt", "history", "running");
    /** 允许的记录字段。 */
    private static final Set<String> RECORD_FIELDS = Set.of("type", "startOffsetUs", "endOffsetUs", "wallTimeUs", "cpuTimeMs", "count", "handler", "callback");
    /** 部分采集使用的受控原因。 */
    private static final Set<String> PARTIAL_REASONS = Set.of("coverage_gap", "record_limit", "size_limit");
    /** 不可用时使用的受控原因。 */
    private static final Set<String> UNAVAILABLE_REASONS = Set.of("not_ready", "printer_unavailable", "snapshot_busy", "interrupted");
    /** 用于内部调用的实际 JSON 字节检查。 */
    private final ObjectMapper mapper;
    /** 与其他诊断内容共享的清理规则。 */
    private final DiagnosticSupport diagnostics;

    /** 装配 JSON 编码器和诊断清理能力。 */
    AnrDispatchTimelineSupport(ObjectMapper mapper, DiagnosticSupport diagnostics) {
        this.mapper = mapper;
        this.diagnostics = diagnostics;
    }

    /** 只返回受控错误，不回显客户端提供的字段或内容。 */
    void validate(JsonNode timeline, List<ValidationIssue> issues) {
        if (timeline == null || timeline.isNull()) return;
        if (mapper.writeValueAsBytes(timeline).length > 16 * 1024) {
            issues.add(new ValidationIssue("EVENT_TOO_LARGE", "消息调度分区超过大小上限"));
        } else if (!validTimeline(timeline)) {
            issues.add(new ValidationIssue("INVALID_ANR_DIAGNOSTICS", "消息调度分区结构或计量不合法"));
        }
    }

    /** 清理已验证结构中的标识，保留全部时间、状态及真零值。 */
    JsonNode sanitize(JsonNode timeline) {
        if (timeline == null || timeline.isNull()) return null;
        ObjectNode safe = (ObjectNode) timeline.deepCopy();
        for (JsonNode record : safe.path("history")) cleanRecord((ObjectNode) record);
        JsonNode running = safe.get("running");
        if (running != null && !running.isNull()) cleanRecord((ObjectNode) running);
        return safe;
    }

    /** 在已验证的记录中清理可选 Handler 与 Callback。 */
    private void cleanRecord(ObjectNode record) {
        for (String field : List.of("handler", "callback")) {
            JsonNode value = record.get(field);
            if (value != null && !value.isNull()) record.put(field, diagnostics.sanitizeText(value.asText(), 256));
        }
    }

    /** 验证分区状态、原因及按采样点排序的全部记录。 */
    private boolean validTimeline(JsonNode timeline) {
        if (!timeline.isObject() || !knownFields(timeline, TIMELINE_FIELDS)
                || !text(timeline.get("status")) || !bool(timeline.get("truncated"))
                || !optionalInteger(timeline.get("capturedAt"), 0, MAX_SAFE_INTEGER)) return false;
        String status = timeline.get("status").asText();
        if (!Set.of("ok", "partial", "unavailable").contains(status)) return false;
        JsonNode history = timeline.get("history");
        if (history == null || !history.isArray() || history.size() > 100) return false;
        JsonNode reasons = timeline.get("reasons");
        Set<String> foundReasons = new HashSet<>();
        if (reasons != null && !reasons.isNull()) {
            if (!reasons.isArray()) return false;
            for (JsonNode reason : reasons) {
                if (!text(reason) || !foundReasons.add(reason.asText())) return false;
            }
        }
        boolean truncated = timeline.get("truncated").asBoolean();
        boolean limit = foundReasons.contains("record_limit") || foundReasons.contains("size_limit");
        if ("ok".equals(status) && (!foundReasons.isEmpty() || truncated)) return false;
        if ("partial".equals(status) && (foundReasons.isEmpty() || !PARTIAL_REASONS.containsAll(foundReasons)
                || truncated != limit)) return false;
        JsonNode running = timeline.get("running");
        if ("unavailable".equals(status) && (foundReasons.isEmpty() || !UNAVAILABLE_REASONS.containsAll(foundReasons)
                || truncated || !history.isEmpty() || present(running))) return false;
        Long previousEnd = null;
        for (JsonNode record : history) {
            if (!validRecord(record, false)) return false;
            long start = record.get("startOffsetUs").longValue();
            long end = record.get("endOffsetUs").longValue();
            if (end < -WINDOW_US || previousEnd != null && start < previousEnd) return false;
            previousEnd = end;
        }
        if (present(running)) {
            if (!validRecord(running, true)) return false;
            if (previousEnd != null && running.get("startOffsetUs").longValue() < previousEnd) return false;
        }
        return true;
    }

    /** 校验单条记录的字段组合与可安全计算的数值范围。 */
    private boolean validRecord(JsonNode record, boolean running) {
        if (!record.isObject() || !knownFields(record, RECORD_FIELDS) || !text(record.get("type"))
                || !integer(record.get("startOffsetUs"), -MAX_SAFE_INTEGER, 0)
                || !integer(record.get("wallTimeUs"), 0, MAX_SAFE_INTEGER)
                || !integer(record.get("count"), 0, Integer.MAX_VALUE)
                || !optionalInteger(record.get("cpuTimeMs"), 0, MAX_SAFE_INTEGER)
                || !optionalText(record.get("handler")) || !optionalText(record.get("callback"))) return false;
        String type = record.get("type").asText();
        long start = record.get("startOffsetUs").longValue();
        long wall = record.get("wallTimeUs").longValue();
        long count = record.get("count").longValue();
        if (running) {
            return "running".equals(type) && count == 1 && !present(record.get("endOffsetUs"))
                    && !present(record.get("cpuTimeMs")) && Math.abs(-start - wall) <= 1;
        }
        if (!integer(record.get("endOffsetUs"), -MAX_SAFE_INTEGER, 0)) return false;
        long end = record.get("endOffsetUs").longValue();
        long span = end - start;
        if (span < 0 || wall > span) return false;
        boolean hasIdentifiers = present(record.get("handler")) || present(record.get("callback"));
        return switch (type) {
            // 单条短消息与长消息一样不包含间隔，跨度与耗时最多相差 1 微秒取整误差。
            case "short_group" -> count >= 1 && wall <= 200_000L * count && wall < 500_000L
                    && (count > 1 || span - wall <= 1) && !hasIdentifiers;
            // 纳秒超过阈值但不足一微秒时，向下取整后的值可能恰好等于阈值。
            case "long_message" -> count == 1 && wall >= 200_000L && span - wall <= 1;
            case "dispatch_gap" -> count == 0 && !present(record.get("cpuTimeMs")) && !hasIdentifiers
                    && wall >= 100_000L && span - wall <= 1;
            default -> false;
        };
    }

    /** 对象只允许公开协议中声明的字段。 */
    private boolean knownFields(JsonNode node, Set<String> allowed) {
        for (var entry : node.properties()) if (!allowed.contains(entry.getKey())) return false;
        return true;
    }

    /** 检查必需整数和安全数值范围。 */
    private boolean integer(JsonNode value, long min, long max) {
        return value != null && value.isIntegralNumber() && value.canConvertToLong()
                && value.longValue() >= min && value.longValue() <= max;
    }

    /** 检查可缺省整数。 */
    private boolean optionalInteger(JsonNode value, long min, long max) {
        return !present(value) || integer(value, min, max);
    }

    /** 检查非空 JSON 文本类型。 */
    private boolean text(JsonNode value) { return value != null && value.isString(); }

    /** 检查可缺省标识及长度。 */
    private boolean optionalText(JsonNode value) { return !present(value) || text(value) && value.asText().length() <= 256; }

    /** 检查必需的布尔值。 */
    private boolean bool(JsonNode value) { return value != null && value.isBoolean(); }

    /** 缺失和显式 null 均表示没有该可选值。 */
    private boolean present(JsonNode value) { return value != null && !value.isNull(); }
}
