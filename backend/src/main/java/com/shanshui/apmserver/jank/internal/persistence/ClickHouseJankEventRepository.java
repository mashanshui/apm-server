package com.shanshui.apmserver.jank.internal.persistence;

import com.shanshui.apmserver.jank.api.ForegroundSuspensionSummaryPayload;
import com.shanshui.apmserver.jank.api.FrameSceneSummaryPayload;
import com.shanshui.apmserver.jank.api.JankAnalysis;
import com.shanshui.apmserver.jank.api.JankPayload;
import com.shanshui.apmserver.jank.internal.domain.ForegroundSuspensionSummary;
import com.shanshui.apmserver.jank.internal.domain.FrameSceneSummary;
import com.shanshui.apmserver.jank.internal.domain.JankEvent;
import com.shanshui.apmserver.jank.internal.domain.JankStoredSignal;
import com.shanshui.apmserver.jank.internal.port.JankEventRepository;
import com.shanshui.apmserver.platform.api.ClickHouseHttpClient;
import com.shanshui.apmserver.platform.api.QueryBudget;
import com.shanshui.apmserver.platform.api.QueryProperties;
import com.shanshui.apmserver.platform.api.EventStoreUnavailableException;
import com.shanshui.apmserver.telemetry.api.AppendResult;
import com.shanshui.apmserver.jank.api.JankMetrics;
import com.shanshui.apmserver.telemetry.api.EventMetadata;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Jank 个例、事实、详情及指标事件专属 ClickHouse 写入适配器。 */
@Repository
@ConditionalOnProperty(name = "apm.storage.mode", havingValue = "clickhouse")
public class ClickHouseJankEventRepository implements JankEventRepository {

    private static final DateTimeFormatter CLICKHOUSE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss[.SSS]");
    private final ClickHouseHttpClient client;
    private final ObjectMapper objectMapper;
    private final JankMetrics metrics;

    /** 与平台分析查询共享资源上限。 */
    @org.springframework.beans.factory.annotation.Autowired
    private com.shanshui.apmserver.platform.api.QueryProperties limits = new com.shanshui.apmserver.platform.api.QueryProperties();

    /** 单次 HTTP 查询和数据库读取使用同一预算。 */
    private com.shanshui.apmserver.platform.api.QueryBudget budget(long timeout) {
        return new com.shanshui.apmserver.platform.api.QueryBudget(timeout, limits.getMaxRowsToRead(),
                limits.getMaxBytesToRead(), limits.getMaxMemoryUsage(), limits.getMaxResponseBytes());
    }

    public ClickHouseJankEventRepository(ClickHouseHttpClient client, ObjectMapper objectMapper,
                                         JankMetrics metrics) {
        this.client = client;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
    }

    /** 一块最多三次读取，先取得全部证据再写原始和缺失的专用记录。 */
    @Override
    public List<Outcome> appendMetrics(UUID appId, List<JankStoredSignal> events) {
        if (events.isEmpty()) return List.of();
        try {
            // 不能用本次上报时间或设备缩小查重范围。
            String ids = events.stream().map(JankStoredSignal::eventId).distinct()
                    .map(id -> "'" + escape(id) + "'").collect(java.util.stream.Collectors.joining(","));
            // 两张专用表的 TTL 长于原始表。
            var raw = evidence("apm_event_raw", appId, ids,
                    "event_type,schema_version,package_name,version_code,build_id,network_type,measurements,attributes");
            // 已有明细还需比较专用载荷。
            var fps = evidence("apm_frame_scene_summary", appId, ids,
                    "scene,algorithm_version,active_duration_ms,ui_refresh_frame_count,refresh_rate_hz,normalized_fps60,frame_duration_histogram_json");
            // 读取失败不能推断缺失。
            var suspension = evidence("apm_device_suspension_segment", appId, ids,
                    "algorithm_version,foreground_duration_ms,suspension_duration_ms,suspension_count,threshold_ms");
            // 保留每个 ID 首个符合全部证据的项。
            Map<String, JankStoredSignal> winners = new LinkedHashMap<>();
            // 新记录与补写分开，避免原始事件重复触发物化视图。
            List<JankStoredSignal> fresh = new ArrayList<>();
            // 仅在专用记录缺失时追加。
            List<JankStoredSignal> details = new ArrayList<>();
            // 回执保持输入顺序。
            List<Outcome> results = new ArrayList<>();
            for (var event : events) {
                // 已确定基准后，同组后续项只和基准比较。
                String id = event.eventId();
                if (winners.containsKey(id)) {
                    results.add(MetricEvidence.equivalent(winners.get(id), event) ? Outcome.DUPLICATE : Outcome.CONFLICT);
                    continue;
                }
                // 原始表过期时仍以留存明细为准。
                boolean hasDetail = fps.containsKey(id) || suspension.containsKey(id);
                if (!raw.getOrDefault(id, List.of()).stream().allMatch(row -> matches(row, MetricEvidence.raw(event)))
                        || !fps.getOrDefault(id, List.of()).stream().allMatch(row -> matchesFrame(row, event))
                        || !suspension.getOrDefault(id, List.of()).stream().allMatch(row -> matchesSuspension(row, event))) {
                    results.add(Outcome.CONFLICT);
                    continue;
                }
                winners.put(id, event);
                if (!hasDetail) details.add(event);
                if (!hasDetail && !raw.containsKey(id)) {
                    fresh.add(event);
                    results.add(Outcome.ACCEPTED);
                } else {
                    results.add(Outcome.DUPLICATE);
                }
            }
            if (!fresh.isEmpty()) insertRaw(fresh);
            insertDedicated(details);
            return results;
        } catch (RuntimeException failure) {
            throw new EventStoreUnavailableException("指标查重或写入失败", failure);
        }
    }

    /** 使用覆盖投影，保留所有物理证据，不能任取一条掩盖冲突。 */
    private Map<String, List<JsonNode>> evidence(String table, UUID appId, String ids, String columns) {
        // 仅使用内部列清单，数据库按毫秒返回时间。
        String sql = "SELECT event_id,toUnixTimestamp64Milli(event_time) AS event_ms,session_id,process_id,"
                + "anonymous_device_id,app_version,channel,environment,os_version,device_model," + columns
                + " FROM " + table + " WHERE app_id = '" + appId + "' AND event_id IN (" + ids + ") FORMAT JSONEachRow";
        // 无效响应必须进入重试分支。
        String response = java.util.Objects.requireNonNull(client.executeQuery(sql, budget(limits.getDefaultTimeoutMs())));
        return client.decodeJsonEachRow(response, objectMapper).stream()
                .collect(java.util.stream.Collectors.groupingBy(row -> row.required("event_id").asText()));
    }

    /** 兼容 JSONEachRow 将 64 位整数编码为字符串。 */
    private boolean matches(JsonNode row, Map<String, Object> expected) {
        return expected.entrySet().stream().allMatch(entry -> {
            // 映射按键比较，不依赖序列化顺序或 JSON 数值的整数写法。
            JsonNode actual = row.required(entry.getKey());
            if (entry.getValue() instanceof Map<?, ?> map) {
                return actual.isObject() && actual.size() == map.size() && map.entrySet().stream().allMatch(field -> {
                    // 缺失、类型不同或值不匹配都不能补写。
                    JsonNode value = actual.get(field.getKey().toString());
                    if (value == null) return false;
                    return field.getValue() instanceof Number number
                            ? value.isNumber() && value.asDouble() == number.doubleValue()
                            : value.isString() && field.getValue().equals(value.asText());
                });
            }
            return java.util.Objects.toString(entry.getValue(), "").equals(actual.asText());
        });
    }

    /** FPS 浮点值按落库双精度比较，直方图忽略键顺序。 */
    private boolean matchesFrame(JsonNode row, JankStoredSignal event) {
        // 其他类型即使身份相同也不能补写。
        var frame = event.frameSceneSummary();
        return frame != null && matches(row, MetricEvidence.dimensions(event))
                && frame.scene().equals(text(row, "scene"))
                && frame.algorithmVersion().equals(text(row, "algorithm_version"))
                && frame.activeDurationMs() == row.required("active_duration_ms").asLong()
                && frame.uiRefreshFrameCount() == row.required("ui_refresh_frame_count").asInt()
                && frame.refreshRateHz() == row.required("refresh_rate_hz").asDouble()
                && frame.normalizedFps60() == row.required("normalized_fps60").asDouble()
                && objectMapper.readTree(write(frame.frameDurationHistogram())).equals(
                        objectMapper.readTree(text(row, "frame_duration_histogram_json")));
    }

    /** 已有挂起明细的五项指标均须匹配。 */
    private boolean matchesSuspension(JsonNode row, JankStoredSignal event) {
        // 不能用本次重试值覆盖历史记录。
        var segment = event.foregroundSuspensionSummary();
        return segment != null && matches(row, MetricEvidence.dimensions(event))
                && segment.algorithmVersion().equals(text(row, "algorithm_version"))
                && segment.foregroundDurationMs() == row.required("foreground_duration_ms").asLong()
                && segment.suspensionDurationMs() == row.required("suspension_duration_ms").asLong()
                && segment.suspensionCount() == row.required("suspension_count").asInt()
                && segment.thresholdMs() == row.required("threshold_ms").asLong();
    }

    @Override
    public AppendResult append(UUID appId, List<JankStoredSignal> events) {
        Map<String, JankStoredSignal> unique = new LinkedHashMap<>();
        events.forEach(event -> unique.putIfAbsent(event.eventId(), event));
        List<JankStoredSignal> uniqueEvents = List.copyOf(unique.values());
        Set<String> existing = existingJankIds(appId, uniqueEvents);
        List<JankStoredSignal> fresh = uniqueEvents.stream().filter(event -> !existing.contains(event.eventId())).toList();
        if (!fresh.isEmpty()) {
            insertRaw(fresh);
            insertDedicated(fresh);
        }
        repairExistingJank(appId, uniqueEvents, existing);
        return new AppendResult(fresh.size(), events.size() - fresh.size());
    }

    @Override
    public List<JankStoredSignal> findAll(UUID appId) {
        String sql = ClickHouseJankQuerySql.selectEvents(new com.shanshui.apmserver.jank.internal.domain.JankQueryFilter(
                appId, Instant.EPOCH, Instant.parse("9999-12-31T23:59:59Z"),
                null, null, null, null, null, null, null, null, 10_000, null, 10_000));
        return new ArrayList<>(parseJankRows(client.execute(sql)));
    }

    @Override
    public Optional<JankStoredSignal> findByEventId(UUID appId, String eventId) {
        return findByEventId(appId, eventId, new QueryProperties());
    }

    /** 按单条证据查询，限制扫描、执行和响应大小。 */
    Optional<JankStoredSignal> findByEventId(UUID appId, String eventId, QueryProperties limits) {
        // 沿用当前服务的查询预算。
        var budget = new QueryBudget(limits.getDefaultTimeoutMs(), limits.getMaxRowsToRead(),
                limits.getMaxBytesToRead(), limits.getMaxMemoryUsage(), limits.getMaxResponseBytes());
        // 仅详情读取正文。
        String sql = "SELECT app_id, package_name, event_id, event_time, received_time, schema_version, session_id, process_id, "
                + "anonymous_device_id, app_version, version_code, build_id, channel, environment, os_version, "
                + "device_model, network_type, fingerprint, fingerprint_version, jank_payload_json, jank_analysis_json "
                + "FROM apm_jank_event FINAL WHERE app_id = '" + escape(appId.toString()) + "' AND event_id = '"
                + escape(eventId) + "' LIMIT 1 FORMAT JSONEachRow";
        return parseJankRows(client.executeQuery(sql, budget)).stream().map(JankStoredSignal.class::cast).findFirst();
    }

    private void insertDedicated(List<JankStoredSignal> events) {
        List<JankEvent> janks = events.stream().filter(JankEvent.class::isInstance).map(JankEvent.class::cast).toList();
        if (!janks.isEmpty()) {
            insertJankFacts(janks);
            try { insertJankDetails(janks); }
            catch (EventStoreUnavailableException ex) { metrics.jankFactDetailInconsistency(); throw ex; }
        }
        List<FrameSceneSummary> frames = events.stream().filter(FrameSceneSummary.class::isInstance)
                .map(FrameSceneSummary.class::cast).toList();
        if (!frames.isEmpty()) insertFrameSummaries(frames);
        List<ForegroundSuspensionSummary> suspensions = events.stream()
                .filter(ForegroundSuspensionSummary.class::isInstance).map(ForegroundSuspensionSummary.class::cast).toList();
        if (!suspensions.isEmpty()) insertSuspensionSegments(suspensions);
    }

    /** 在个例写入和补写前排除其他类型，原始记录过期后仍检查两张保留更久的指标表。 */
    private Set<String> existingJankIds(UUID appId, List<JankStoredSignal> events) {
        if (events.isEmpty()) return Set.of();
        // 三个分支共用应用和事件编号条件，不能用发生时间过滤冲突。
        String where = " WHERE app_id = '" + appId + "' AND event_id IN (" + events.stream()
                .map(event -> "'" + escape(event.eventId()) + "'").collect(java.util.stream.Collectors.joining(",")) + ")";
        // 不使用 FINAL，避免隐藏同编号的冲突事实。
        String sql = "SELECT event_id, event_type FROM apm_event_raw" + where
                + " UNION ALL SELECT event_id, 'frame_scene_summary' FROM apm_frame_scene_summary" + where
                + " UNION ALL SELECT event_id, 'foreground_suspension_summary' FROM apm_device_suspension_segment"
                + where + " FORMAT JSONEachRow";
        // 在写入任何专用记录之前核对所有结果。
        Set<String> existing = new HashSet<>();
        try {
            for (JsonNode row : client.decodeJsonEachRow(client.executeQuery(sql, budget(limits.getDefaultTimeoutMs())), objectMapper)) {
                if (!"jank".equals(row.required("event_type").asText())) {
                    throw new com.shanshui.apmserver.jank.api.InvalidStackArtifactException("EVENT_ID_CONFLICT", "事件编号已用于其他类型");
                }
                existing.add(row.required("event_id").asText());
            }
        } catch (com.shanshui.apmserver.jank.api.InvalidStackArtifactException conflict) {
            throw conflict;
        } catch (RuntimeException failure) {
            throw new EventStoreUnavailableException("个例查重失败", failure);
        }
        return existing;
    }

    private void repairExistingJank(UUID appId, List<JankStoredSignal> events, Set<String> existingRawIds) {
        List<JankEvent> existingJank = events.stream().filter(JankEvent.class::isInstance).map(JankEvent.class::cast)
                .filter(event -> existingRawIds.contains(event.eventId())).toList();
        if (existingJank.isEmpty()) return;
        Set<String> facts = findExistingIds("apm_jank_event", appId, new ArrayList<>(existingJank));
        List<JankEvent> missingFacts = existingJank.stream().filter(event -> !facts.contains(event.eventId())).toList();
        if (!missingFacts.isEmpty()) insertJankFacts(missingFacts);
        Set<String> details = findExistingIds("apm_jank_detail", appId, new ArrayList<>(existingJank));
        List<JankEvent> missingDetails = existingJank.stream().filter(event -> !details.contains(event.eventId())).toList();
        if (!missingDetails.isEmpty()) {
            try { insertJankDetails(missingDetails); }
            catch (EventStoreUnavailableException ex) { metrics.jankFactDetailInconsistency(); throw ex; }
        }
    }

    private Set<String> findExistingIds(String table, UUID appId, List<? extends JankStoredSignal> events) {
        if (events.isEmpty()) return Set.of();
        String ids = events.stream().map(JankStoredSignal::eventId).distinct()
                .map(id -> "'" + escape(id) + "'").reduce((left, right) -> left + "," + right).orElse("");
        String sql = "SELECT event_id FROM " + table + " FINAL WHERE app_id = '" + escape(appId.toString())
                + "' AND event_id IN (" + ids + ") GROUP BY event_id FORMAT JSONEachRow";
        Set<String> existing = new HashSet<>();
        rows(client.execute(sql)).forEach(row -> existing.add(row.path("event_id").asText()));
        return existing;
    }

    private void insertRaw(List<JankStoredSignal> events) {
        StringBuilder body = new StringBuilder();
        for (JankStoredSignal event : events) {
            Map<String, Object> row = commonRow(event);
            row.put("duration_ms", null);
            row.put("status", "");
            row.put("measurements", event.measurements());
            row.put("attributes", event.attributes());
            row.put("crash_kind", "");
            row.put("crash_fatal", 0);
            row.put("crash_exception_type", "");
            row.put("crash_fingerprint", valueOrEmpty(event.crashFingerprint()));
            row.put("fingerprint_version", valueOrEmpty(event.fingerprintVersion()));
            row.put("symbolication_status", valueOrEmpty(event.symbolicationStatus()));
            body.append(write(row)).append('\n');
        }
        client.execute("INSERT INTO apm_event_raw FORMAT JSONEachRow", body.toString());
    }

    private Map<String, Object> commonRow(JankStoredSignal event) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("app_id", event.appId().toString());
        row.put("package_name", event.packageName());
        row.put("event_id", event.eventId());
        row.put("event_type", event.eventType());
        row.put("event_time", formatTime(event.occurredAt()));
        row.put("received_time", formatTime(event.receivedAt()));
        row.put("schema_version", event.schemaVersion());
        row.put("session_id", event.sessionId());
        row.put("process_id", valueOrEmpty(event.processId()));
        row.put("anonymous_device_id", event.anonymousDeviceId());
        row.put("app_version", event.appVersion());
        row.put("version_code", event.versionCode());
        row.put("build_id", event.buildId());
        row.put("channel", event.channel());
        row.put("environment", event.environment());
        row.put("os_version", event.osVersion());
        row.put("device_model", event.deviceModel());
        row.put("network_type", event.networkType());
        return row;
    }

    private void insertJankFacts(List<JankEvent> events) {
        StringBuilder body = new StringBuilder();
        for (JankEvent event : events) {
            JankPayload payload = event.payload(); JankAnalysis analysis = event.analysis();
            Map<String, Object> row = commonRow(event);
            row.put("scene", payload.scene()); row.put("algorithm_version", payload.algorithmVersion());
            row.put("message_duration_ns", payload.messageDurationNs()); row.put("threshold_ns", payload.thresholdNs());
            row.put("sampling_interval_ns", payload.samplingIntervalNs());
            row.put("estimated_duration_ns", analysis.estimatedDurationNs());
            row.put("estimated_unattributed_duration_ns", analysis.estimatedUnattributedDurationNs());
            row.put("covered_duration_ns", analysis.coveredDurationNs()); row.put("uncovered_duration_ns", analysis.uncoveredDurationNs());
            row.put("expected_sample_count", analysis.expectedSampleCount()); row.put("parsed_sample_count", analysis.parsedSampleCount());
            row.put("missing_sample_count", analysis.missingSampleCount()); row.put("fingerprint", valueOrEmpty(event.fingerprint()));
            row.put("fingerprint_version", valueOrEmpty(event.fingerprintVersion()));
            row.put("summary", valueOrEmpty(event.summary()));
            row.put("summary_source", event.summarySource());
            row.put("jank_payload_json", write(payload)); row.put("jank_analysis_json", write(analysis));
            body.append(write(row)).append('\n');
        }
        client.execute("INSERT INTO apm_jank_event FORMAT JSONEachRow", body.toString());
    }

    private void insertJankDetails(List<JankEvent> events) {
        StringBuilder body = new StringBuilder();
        for (JankEvent event : events) {
            JankAnalysis analysis = event.analysis(); Map<String, Object> row = new LinkedHashMap<>();
            row.put("app_id", event.appId().toString()); row.put("event_id", event.eventId());
            row.put("event_time", formatTime(event.occurredAt())); row.put("received_time", formatTime(event.receivedAt()));
            row.put("fingerprint", valueOrEmpty(event.fingerprint())); row.put("fingerprint_version", valueOrEmpty(event.fingerprintVersion()));
            row.put("stack_dictionary_json", write(analysis.stackDictionary())); row.put("samples_json", write(analysis.sampleSlices()));
            row.put("call_tree_json", write(analysis.callTree()));
            row.put("evidence_json", write(Map.of("exactMessageDurationNs", analysis.exactMessageDurationNs(),
                    "estimatedDurationNs", analysis.estimatedDurationNs(), "estimatedUnattributedDurationNs", analysis.estimatedUnattributedDurationNs(),
                    "coveredDurationNs", analysis.coveredDurationNs(), "uncoveredDurationNs", analysis.uncoveredDurationNs(),
                    "algorithmVersion", analysis.algorithmVersion(), "warnings", analysis.warnings())));
            body.append(write(row)).append('\n');
        }
        client.execute("INSERT INTO apm_jank_detail FORMAT JSONEachRow", body.toString());
    }

    private void insertFrameSummaries(List<FrameSceneSummary> events) {
        StringBuilder body = new StringBuilder();
        for (FrameSceneSummary event : events) {
            FrameSceneSummaryPayload payload = event.payload(); Map<String, Object> row = commonRow(event);
            row.put("scene", payload.scene()); row.put("algorithm_version", payload.algorithmVersion());
            row.put("active_duration_ms", payload.activeDurationMs()); row.put("ui_refresh_frame_count", payload.uiRefreshFrameCount());
            row.put("refresh_rate_hz", payload.refreshRateHz()); row.put("normalized_fps60", payload.normalizedFps60());
            row.put("frame_duration_histogram_json", write(payload.frameDurationHistogram())); body.append(write(row)).append('\n');
        }
        client.execute("INSERT INTO apm_frame_scene_summary FORMAT JSONEachRow", body.toString());
    }

    private void insertSuspensionSegments(List<ForegroundSuspensionSummary> events) {
        StringBuilder body = new StringBuilder();
        for (ForegroundSuspensionSummary event : events) {
            ForegroundSuspensionSummaryPayload payload = event.payload(); Map<String, Object> row = commonRow(event);
            row.put("algorithm_version", payload.algorithmVersion()); row.put("foreground_duration_ms", payload.foregroundDurationMs());
            row.put("suspension_duration_ms", payload.suspensionDurationMs()); row.put("suspension_count", payload.suspensionCount());
            row.put("threshold_ms", payload.thresholdMs()); body.append(write(row)).append('\n');
        }
        client.execute("INSERT INTO apm_device_suspension_segment FORMAT JSONEachRow", body.toString());
    }

    List<JankEvent> parseJankRows(String response) {
        List<JankEvent> events = new ArrayList<>();
        for (JsonNode row : rows(response)) {
            try {
                JankPayload payload = objectMapper.readValue(text(row, "jank_payload_json"), JankPayload.class);
                JankAnalysis analysis = objectMapper.readValue(text(row, "jank_analysis_json"), JankAnalysis.class);
                EventMetadata metadata = new EventMetadata(UUID.fromString(text(row, "app_id")), text(row, "package_name"),
                        text(row, "event_id"), "jank", parseTime(text(row, "event_time")), parseTime(text(row, "received_time")),
                        row.path("schema_version").asInt(), text(row, "session_id"), emptyToNull(text(row, "process_id")), text(row, "anonymous_device_id"),
                        text(row, "app_version"), row.path("version_code").asInt(), text(row, "build_id"),
                        text(row, "environment"), text(row, "channel"), text(row, "os_version"), text(row, "device_model"),
                        text(row, "network_type"), Map.of(), Map.of());
                events.add(new JankEvent(metadata, emptyToNull(text(row, "fingerprint")),
                        emptyToNull(text(row, "fingerprint_version")), "raw_only", payload, analysis));
            } catch (RuntimeException ex) { throw new EventStoreUnavailableException(); }
        }
        return List.copyOf(events);
    }

    private List<JsonNode> rows(String response) { List<JsonNode> rows = new ArrayList<>(); if (response == null || response.isBlank()) return rows; for (String line : response.split("\\R")) if (!line.isBlank()) rows.add(objectMapper.readTree(line)); return rows; }
    private String write(Object value) { try { return objectMapper.writeValueAsString(value); } catch (RuntimeException ex) { throw new EventStoreUnavailableException(); } }
    private String text(JsonNode row, String name) { JsonNode value = row.get(name); return value == null || value.isNull() ? null : value.asText(); }
    private Instant parseTime(String value) { return value.contains("T") ? Instant.parse(value.endsWith("Z") ? value : value + "Z") : LocalDateTime.parse(value, CLICKHOUSE_TIME).toInstant(ZoneOffset.UTC); }
    private String formatTime(Instant value) { return CLICKHOUSE_TIME.format(LocalDateTime.ofInstant(value, ZoneOffset.UTC)); }
    private String escape(String value) { return value == null ? "" : value.replace("\\", "\\\\").replace("'", "\\'"); }
    private String valueOrEmpty(String value) { return value == null ? "" : value; }
    private String emptyToNull(String value) { return value == null || value.isBlank() ? null : value; }
}
