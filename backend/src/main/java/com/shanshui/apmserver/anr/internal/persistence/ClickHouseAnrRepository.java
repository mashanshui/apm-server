package com.shanshui.apmserver.anr.internal.persistence;

import com.shanshui.apmserver.anr.api.AnrEventSummary;
import com.shanshui.apmserver.anr.api.AnrGrouping;
import com.shanshui.apmserver.anr.api.AnrIssues;
import com.shanshui.apmserver.anr.api.AnrPayload;
import com.shanshui.apmserver.anr.api.AnrTrend;
import com.shanshui.apmserver.anr.internal.domain.AnrCounts;
import com.shanshui.apmserver.anr.internal.domain.AnrEvent;
import com.shanshui.apmserver.anr.internal.domain.AnrGroup;
import com.shanshui.apmserver.anr.internal.domain.AnrQueryFilter;
import com.shanshui.apmserver.anr.internal.port.AnrRepository;
import com.shanshui.apmserver.platform.api.ClickHouseHttpClient;
import com.shanshui.apmserver.platform.api.EventStoreUnavailableException;
import com.shanshui.apmserver.platform.api.QueryBudget;
import com.shanshui.apmserver.platform.api.QueryProperties;
import com.shanshui.apmserver.telemetry.api.AppendResult;
import com.shanshui.apmserver.telemetry.api.EventMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** ClickHouse ANR 写入适配器，单实例内串行裁决同一事件身份。 */
@Repository
@ConditionalOnProperty(name = "apm.storage.mode", havingValue = "clickhouse")
public class ClickHouseAnrRepository implements AnrRepository {
    /** 不包含诊断正文的存储日志。 */
    private static final Logger LOG = LoggerFactory.getLogger(ClickHouseAnrRepository.class);
    /** ClickHouse UTC 毫秒格式。 */
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneOffset.UTC);
    /** 数据库 HTTP 客户端。 */
    private final ClickHouseHttpClient client;
    /** 与接收链共用的 JSON 映射器。 */
    private final ObjectMapper mapper;
    /** 数据库分析查询资源限制。 */
    private final QueryProperties queryProperties;

    /** 使用配置的 ClickHouse 和 JSON 编码器。 */
    @org.springframework.beans.factory.annotation.Autowired
    public ClickHouseAnrRepository(ClickHouseHttpClient client, ObjectMapper mapper, QueryProperties queryProperties) {
        this.client = client;
        this.mapper = mapper;
        this.queryProperties = queryProperties;
    }

    /** 测试使用平台默认查询预算。 */
    public ClickHouseAnrRepository(ClickHouseHttpClient client, ObjectMapper mapper) {
        this(client, mapper, new QueryProperties());
    }

    /** 先查重，使用固定去重令牌写入，并读取确认持久化结果。 */
    @Override
    public synchronized AppendResult append(AnrEvent event) {
        try {
            var metadata = event.metadata();
            if (find(metadata.appId(), metadata.eventId()).isPresent()) return new AppendResult(0, 1);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("app_id", metadata.appId().toString());
            row.put("event_id", metadata.eventId());
            row.put("event_time", format(metadata.occurredAt()));
            row.put("received_time", format(metadata.receivedAt()));
            row.put("first_seen_version", Long.MAX_VALUE - metadata.receivedAt().toEpochMilli());
            row.put("app_version", metadata.appVersion());
            row.put("version_code", metadata.versionCode());
            row.put("device_model", metadata.deviceModel());
            row.put("os_version", Objects.toString(metadata.osVersion(), ""));
            row.put("build_id", Objects.toString(metadata.buildId(), ""));
            event.baseGroup().project(row);
            row.put("source", event.payload().source());
            row.put("anonymous_device_id", metadata.anonymousDeviceId());
            row.put("metadata_json", mapper.writeValueAsString(metadata));
            row.put("payload_json", mapper.writeValueAsString(event.payload()));
            String token = token(metadata.appId(), metadata.eventId());
            client.execute("INSERT INTO apm_anr_events SETTINGS insert_deduplication_token='" + token + "' FORMAT JSONEachRow",
                    mapper.writeValueAsString(row) + "\n");
            if (find(metadata.appId(), metadata.eventId()).isEmpty()) throw new EventStoreUnavailableException();
            LOG.info("ANR 事件持久化已确认，appId={}", metadata.appId());
            return new AppendResult(1, 0);
        } catch (EventStoreUnavailableException failure) {
            LOG.warn("ANR 存储未确认");
            throw failure;
        } catch (RuntimeException failure) {
            LOG.warn("ANR 存储失败，类型={}", failure.getClass().getSimpleName());
            throw new EventStoreUnavailableException("ANR 存储暂时不可用", failure);
        }
    }

    /** 只按应用和事件标识读取一条已确认的原始现场。 */
    @Override
    public Optional<AnrEvent> find(UUID appId, String eventId) {
        try {
            String sql = "SELECT metadata_json, payload_json FROM apm_anr_events FINAL WHERE app_id='"
                    + appId + "' AND event_id='" + escape(eventId) + "' LIMIT 1 FORMAT JSONEachRow";
            var rows = client.decodeJsonEachRow(client.executeQuery(sql, budget(queryProperties.getDefaultTimeoutMs())), mapper);
            if (rows.isEmpty()) return Optional.empty();
            var row = rows.getFirst();
            return Optional.of(new AnrEvent(mapper.readValue(row.path("metadata_json").asText(), EventMetadata.class),
                    mapper.readValue(row.path("payload_json").asText(), AnrPayload.class)));
        } catch (EventStoreUnavailableException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new EventStoreUnavailableException("ANR 读取暂时不可用", failure);
        }
    }

    /** 先分别取得唯一当前事实和主线程状态，再整组选择派生列。 */
    private String current(AnrQueryFilter filter) {
        // 两侧均在 FINAL 后过滤时间，避免旧失败版本被提前选中。
        String time = "app_id='" + filter.appId() + "' AND event_time >= " + dateLiteral(filter.from())
                + " AND event_time < " + dateLiteral(filter.to());
        // 从固定白名单拼接精确维度。
        StringBuilder where = new StringBuilder(time);
        if (filter.appVersion() != null) where.append(" AND app_version='").append(escape(filter.appVersion())).append("'");
        if (filter.source() != null) where.append(" AND source='").append(escape(filter.source())).append("'");
        if (filter.osVersion() != null) where.append(" AND os_version='").append(escape(filter.osVersion())).append("'");
        if (filter.deviceModel() != null) where.append(" AND device_model='").append(escape(filter.deviceModel())).append("'");
        return " FROM (SELECT event_id,event_time,app_version,version_code,device_model,source,build_id,os_version,anonymous_device_id,"
                + "if(formal='',base,formal) AS fp,if(formal='',base_v,formal_v) AS fv,if(formal='',base_s,formal_s) AS title "
                + "FROM (SELECT app_id,event_id,event_time,app_version,version_code,device_model,source,build_id,os_version,"
                + "anonymous_device_id,fingerprint AS base,fingerprint_version AS base_v,summary AS base_s "
                + "FROM apm_anr_events FINAL WHERE " + where + ") AS facts LEFT JOIN "
                + "(SELECT app_id,event_id,fingerprint AS formal,fingerprint_version AS formal_v,summary AS formal_s "
                + "FROM apm_anr_symbolication FINAL WHERE section='main' AND " + time + ") AS states USING (app_id,event_id)) WHERE "
                + (filter.fingerprint() == null ? "1" : "fp='" + escape(filter.fingerprint()) + "'");
    }

    /** 同一资源限制下读取摘要。 */
    private List<JsonNode> read(String sql, AnrQueryFilter filter) {
        return client.decodeJsonEachRow(client.executeQuery(sql
                + " SETTINGS optimize_move_to_prewhere_if_final=0 FORMAT JSONEachRow", budget(filter.timeoutMs())), mapper);
    }

    /** 从派生列构造公开归组。 */
    private AnrGrouping group(JsonNode row) {
        return new AnrGroup(row.path("fp").asText(), row.path("fv").asText(), row.path("title").asText()).response();
    }

    /** 在数据库内按 UTC 分桶。 */
    @Override
    public List<AnrTrend.Point> trend(AnrQueryFilter filter) {
        // 只允许两种分桶函数。
        String bucket = filter.unit() == ChronoUnit.HOURS ? "toStartOfHour" : "toStartOfDay";
        return read("SELECT " + bucket + "(event_time,'UTC') AS bucket,count() AS n,uniqExact(anonymous_device_id) AS d"
                + current(filter) + " GROUP BY bucket ORDER BY bucket LIMIT 49", filter).stream()
                .map(row -> new AnrTrend.Point(parseTime(row.path("bucket").asText()), row.path("n").asLong(), row.path("d").asLong())).toList();
    }

    /** 全局汇总行独立分区，不参与问题排名或页码截取。 */
    @Override
    public AnrIssues issues(AnrQueryFilter filter, int page, String sortBy, boolean ascending) {
        // 排序字段只能来自内部常量。
        String order = switch (sortBy) {
            case "eventCount" -> "n";
            case "affectedDeviceCount" -> "d";
            default -> "last_time";
        };
        // 长整数避免页码溢出。
        long offset = (page - 1L) * 20;
        // 汇总行和排名后的当前页来自同一条查询。
        var rows = read("SELECT * FROM (SELECT *, countIf(total=0) OVER () AS groups_count,"
                + "row_number() OVER (PARTITION BY total ORDER BY " + order + (ascending ? " ASC" : " DESC")
                + ",fp ASC) AS pos FROM (SELECT fp,grouping(fp) AS total,any(fv) AS fv,any(title) AS title,"
                + "any(app_version) AS ver,any(build_id) AS build,any(version_code) AS code,max(event_time) AS last_time,"
                + "count() AS n,uniqExact(anonymous_device_id) AS d" + current(filter)
                + " GROUP BY GROUPING SETS ((fp),()))) WHERE total=1 OR pos BETWEEN " + (offset + 1) + " AND " + (offset + 20)
                + " ORDER BY total DESC,pos LIMIT 21", filter);
        if (rows.isEmpty()) return new AnrIssues(0, 0, 0, List.of());
        // 全局设备数不能按问题相加。
        var total = rows.getFirst();
        if (total.path("total").asInt() != 1) throw new EventStoreUnavailableException();
        return new AnrIssues(total.path("groups_count").asLong(), total.path("n").asLong(), total.path("d").asLong(),
                rows.stream().skip(1).map(row -> {
                    // 仅临时问题有唯一构建范围。
                    var grouping = group(row);
                    // 正式和独立问题不展示构建。
                    boolean temp = grouping.status().equals("temporary");
                    return new AnrIssues.Issue(grouping, parseTime(row.path("last_time").asText()), row.path("n").asLong(),
                            row.path("d").asLong(), temp ? row.path("ver").asText() : null,
                            temp ? row.path("code").asInt() : null, temp ? row.path("build").asText() : null);
                }).toList());
    }

    /** 在数据库过滤并统计逻辑事件和匿名设备。 */
    @Override
    public AnrCounts overview(AnrQueryFilter filter) {
        // 唯一事实行与当前指纹。
        var row = read("SELECT count() AS event_count, uniqExact(anonymous_device_id) AS device_count, uniqExact(fp) AS issues"
                + current(filter), filter).getFirst();
        return new AnrCounts(row.path("event_count").asLong(), row.path("device_count").asLong(), row.path("issues").asLong());
    }

    /** 在数据库完成筛选、排序和分页，投影不包含原始现场。 */
    @Override
    public List<AnrEventSummary> list(AnrQueryFilter filter) {
        // 摘要与概览复用相同的唯一事实。
        StringBuilder sql = new StringBuilder("SELECT event_id, event_time, app_version, version_code, device_model, source,"
                + "build_id,os_version,anonymous_device_id,fp,fv,title").append(current(filter));
        if (filter.afterTime() != null) {
            String time = dateLiteral(filter.afterTime());
            sql.append(" AND (event_time < ").append(time).append(" OR (event_time = ").append(time)
                    .append(" AND event_id < '").append(escape(filter.afterId())).append("'))");
        }
        sql.append(" ORDER BY event_time DESC, event_id DESC LIMIT ").append(filter.limit() + 1)
                .append(" SETTINGS optimize_move_to_prewhere_if_final=0 FORMAT JSONEachRow");
        var rows = client.decodeJsonEachRow(client.executeQuery(sql.toString(), budget(filter.timeoutMs())), mapper);
        return rows.stream().map(row -> new AnrEventSummary(row.path("event_id").asText(),
                parseTime(row.path("event_time").asText()), row.path("app_version").asText(),
                row.path("version_code").asInt(), row.path("device_model").asText(), row.path("source").asText(),
                row.path("build_id").asText(), row.path("os_version").asText(), row.path("anonymous_device_id").asText(),
                group(row))).toList();
    }

    /** 后台只读取指定应用版本的有限身份，不扫描诊断正文。 */
    @Override
    public List<String> candidateIds(UUID appId, String appVersion, Instant afterTime, String afterEventId, int limit) {
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("ANR 候选批次超限");
        StringBuilder sql = new StringBuilder("SELECT event_id FROM apm_anr_events FINAL WHERE app_id='")
                .append(appId).append("' AND app_version='").append(escape(appVersion))
                .append("' AND event_time >= ").append(dateLiteral(afterTime));
        if (afterEventId != null) sql.append(" AND event_id > '").append(escape(afterEventId)).append("'");
        sql.append(" ORDER BY event_id LIMIT ").append(limit)
                .append(" SETTINGS optimize_move_to_prewhere_if_final=0 FORMAT JSONEachRow");
        return client.decodeJsonEachRow(client.executeQuery(sql.toString(), budget(queryProperties.getDefaultTimeoutMs())), mapper)
                .stream().map(row -> row.path("event_id").asText()).toList();
    }

    /** 复用平台统一行数、字节、内存与响应限制。 */
    private QueryBudget budget(long timeoutMs) {
        return new QueryBudget(timeoutMs, queryProperties.getMaxRowsToRead(), queryProperties.getMaxBytesToRead(),
                queryProperties.getMaxMemoryUsage(), queryProperties.getMaxResponseBytes());
    }

    /** 使用 UTC 毫秒构造数据库时间常量。 */
    private String dateLiteral(Instant value) {
        return "toDateTime64('" + format(value) + "', 3, 'UTC')";
    }

    /** 解析 ClickHouse UTC 毫秒结果。 */
    private Instant parseTime(String value) {
        try {
            if (value.indexOf('T') >= 0) return Instant.parse(value);
            return LocalDateTime.parse(value, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss[.SSS]"))
                    .toInstant(ZoneOffset.UTC);
        } catch (RuntimeException failure) {
            throw new EventStoreUnavailableException("ANR 事件时间无效", failure);
        }
    }

    /** 规范化数据库时间。 */
    private String format(Instant value) {
        return TIME.format(value);
    }

    /** 转义事件标识中的 SQL 字符。 */
    private String escape(String value) {
        return value.replace("\\", "\\\\").replace("'", "\\'");
    }

    /** 以应用和事件身份生成固定且不泄露原值的写入令牌。 */
    private String token(UUID appId, String eventId) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest((appId + ":" + eventId).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("JVM 必须支持 SHA-256", failure);
        }
    }
}
