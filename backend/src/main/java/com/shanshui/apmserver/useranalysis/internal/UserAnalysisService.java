package com.shanshui.apmserver.useranalysis.internal;

import com.shanshui.apmserver.platform.api.*;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.slf4j.LoggerFactory;

/** 只读跨来源查询。各表先过滤取前 N 条，再在数据库归并。 */
@Service
public record UserAnalysisService(ClickHouseHttpClient client, ObjectMapper mapper, AnalysisDeviceKey keys) {
    /** 两个标签页共用筛选契约。 */
    public record Filter(String view, String timeField, long from, long to, List<String> types,
                         String deviceId, String sessionId, String processId,
                         Integer limit, String cursor) {}
    /** 仅返回当前页和续查位置。 */
    public record Page(List<JsonNode> items, String nextCursor) {}
    /** 游标绑定当前应用和去除原始设备值后的筛选。 */
    private record Position(String scope, long time, String type, String id) {}
    /** 每个分支只使用固定列与表达式。 */
    private record Source(String table, String condition, String summary) {}
    /** 受限的来源白名单。 */
    private static final Map<String,Source> SOURCES = Map.of(
        "app_start", new Source("apm_crash_fact","event_type='app_start'","'应用启动'"),
        "java_crash", new Source("apm_crash_fact","event_type='crash' AND crash_kind='jvm'","exception_type"),
        "native_crash", new Source("apm_crash_fact","event_type='crash' AND crash_kind='native'","exception_type"),
        "anr", new Source("apm_anr_events","1","source"),
        "jank", new Source("apm_jank_event","1","concat(scene,' · ',toString(round(message_duration_ns/1000000,1)),' ms')"),
        // 仅展示已知 KOOM 原因，历史报告中的自由文本也不能进入摘要。
        "memory_leak", new Source("apm_memory_report","1",
                "multiIf(dump_reason='reanalysis','历史堆重分析（原进程未知）',dump_reason IN ('activity_retained','reason_thread_oom','reason_fd_oom','reason_heap_oom',"
                + "'reason_fast_huge_high_watermark','reason_fast_huge_delta','reason_lmk_oom'),dump_reason,'内存泄漏报告')"),
        "fps", new Source("apm_frame_scene_summary","1","concat(scene,' · ',toString(normalized_fps60),' FPS')"),
        "suspension", new Source("apm_device_suspension_segment","1","concat(toString(suspension_duration_ms),' ms')"),
        "memory_peak", new Source("apm_memory_peak_summary","1","concat('PSS ',ifNull(toString(round(pss_bytes/1048576,1)),'—'),' MiB · VSS ',ifNull(toString(round(vss_bytes/1048576,1)),'—'),' MiB · Java 堆 ',ifNull(toString(round(java_heap_used_bytes/1048576,1)),'—'),' MiB（峰值可能不同时）')"));
    /** 单次调用总资源限制。 */
    private static final QueryBudget BUDGET = new QueryBudget(10000,5000000,1073741824,536870912,2097152);

    /** 校验、构造和执行有界查询。 */
    public Page query(UUID app, Filter f) {
        // 用单调时钟记录耗时。
        long start = System.nanoTime();
        try {
            // 仅处理通过校验的请求。
            Page result = load(app, f);
            LoggerFactory.getLogger(getClass()).info("用户分析完成，数量 {}，耗时 {} ms", result.items.size(),
                    (System.nanoTime()-start)/1000000);
            return result;
        } catch (RuntimeException error) {
            LoggerFactory.getLogger(getClass()).warn("用户分析查询失败 {}",error.getClass().getSimpleName());
            throw error;
        }
    }

    /** 用稳定排序元组续查，忽略额外一行。 */
    private Page load(UUID app, Filter f) {
        // 分页及排序模式。
        int limit = f.limit == null ? 50 : f.limit;
        // 按发生时间递增展示。
        boolean timeline = "timeline".equals(f.view);
        // 筛选使用服务端接收时间。
        boolean received = "receivedAt".equals(f.timeField);
        if ((!timeline && !"list".equals(f.view)) || (!received && !"occurredAt".equals(f.timeField))
                || f.from < 0 || f.to <= f.from || f.to-f.from > 31L*86400000 || limit<1 || limit>100
                || f.types==null || f.types.isEmpty() || f.types.size()>9
                || f.types.stream().anyMatch(t -> t==null || !SOURCES.containsKey(t))) throw invalid();
        // 统一后的设备查询键。
        String device = Objects.requireNonNullElse(AnalysisDeviceKey.normalize(f.deviceId), "");
        // 启动实例匹配值。
        String session = clean(f.sessionId,16384);
        // 进程实例匹配值。
        String process = clean(f.processId,36);
        if (timeline && device.isEmpty() && session.isEmpty() && process.isEmpty()) throw invalid();
        // 游标只包含筛选摘要及末行，不保存原始输入。
        var types = new TreeSet<>(f.types);
        // 当前应用和筛选的不可逆指纹。
        String scope = keys.hash(mapper.writeValueAsString(List.of(app,f.view,f.timeField,f.from,f.to,
                types,device,session,process,limit)));
        // 上页末条位置。
        Position pos = decode(f.cursor,scope);
        // 时间范围字段。
        String time = received ? "received_time" : "event_time";
        // 主排序字段。
        String sort = received && !timeline ? "receivedAt" : "occurredAt";
        // 同毫秒记录按类型和事件 ID 区分。
        String tuple = "tuple("+sort+",type,eventId)";
        // 分支与全局排序一致。
        String order = " ORDER BY "+tuple+(timeline?" ASC":" DESC")+" LIMIT "+(limit+1);
        // 组合身份精确匹配。
        String predicate = " WHERE 1"+equal("deviceId",device)+equal("sessionId",session)+equal("processId",process);
        if (pos!=null) predicate += " AND "+tuple+(timeline?">":"<")+"("+pos.time+","+literal(pos.type)+","+literal(pos.id)+")";
        // 分支内先按应用和时间过滤。
        String appScope = "app_id='"+app+"'";
        // 按接收时间查补传时，不能将同一窗口套到状态表的发生时间。
        String range = appScope+" AND "+time+">=fromUnixTimestamp64Milli("+f.from+") AND "
                +time+"<fromUnixTimestamp64Milli("+f.to+")";
        // 受选中类型限制的查询分支。
        var union = new StringJoiner(" UNION ALL ");
        for (String type : types) {
            // 两种 Crash 共享一次事实和状态读取，避免混查重复构建关联集合。
            if (type.equals("native_crash") && types.contains("java_crash")) continue;
            // 只对 Crash 分支构造状态关联。
            String branch = type.endsWith("_crash")
                    ? crashProjection(types, appScope, range, received, device, session, process)
                    : project(type, range);
            union.add("(SELECT * FROM ("+branch+")"+predicate+order+")");
        }
        // 数据库统一归并并限制返回量。
        String sql = "SELECT * FROM ("+union+")"+order+" SETTINGS output_format_json_quote_64bit_integers=0 FORMAT JSONEachRow";
        // 受资源预算限制的当前批次。
        List<JsonNode> rows = client.decodeJsonEachRow(client.executeQuery(sql,BUDGET),mapper);
        if (rows.size()<=limit) return new Page(rows,null);
        // 最后一条可见记录决定下一页起点。
        JsonNode last = rows.get(limit-1);
        // 下一批的起点。
        Position next = new Position(scope,last.get(sort).asLong(),last.get("type").asText(),last.get("eventId").asText());
        // 不含原始筛选值的游标载荷。
        String data = Base64.getUrlEncoder().withoutPadding().encodeToString(mapper.writeValueAsBytes(next));
        return new Page(rows.subList(0,limit),data+"."+sign(data));
    }

    /** 对发生时间直接裁剪状态表，接收时间则使用匹配事实的完整关联键。 */
    private String crashProjection(Set<String> types, String appScope, String range, boolean received,
                                   String device, String session, String process) {
        // 类型和身份在构造候选集前过滤，保留无状态的启动事件独立分支。
        String kind = types.contains("java_crash") && types.contains("native_crash")
                ? "event_type='crash' AND crash_kind IN ('jvm','native')"
                : SOURCES.get(types.contains("java_crash") ? "java_crash" : "native_crash").condition;
        // 事实表只投影时间线和关联所需列。
        String facts = " FROM apm_crash_fact FINAL WHERE " + range + " AND " + kind
                + equal("anonymous_device_id", device) + equal("session_id", session) + equal("process_id", process);
        // 限定应用后，余下三列与状态表排序键一致。
        String stateScope = received ? appScope + " AND (build_id,event_time,event_id) IN "
                + "(SELECT build_id,event_time,event_id" + facts + ")" : range;
        // 先取有效当前状态，再应用分页，避免无状态事实占用页容量。
        String from = "(SELECT app_id,build_id,event_time,event_id,received_time,crash_kind,anonymous_device_id,"
                + "session_id,process_id,app_version,device_model" + facts + ") AS facts INNER JOIN "
                + "(SELECT app_id,build_id,event_time,event_id,exception_type FROM apm_crash_state FINAL WHERE "
                + stateScope + ") AS states USING(app_id,build_id,event_time,event_id)";
        return columns("if(crash_kind='jvm','java_crash','native_crash')", "session_id", "process_id",
                "exception_type", from);
    }

    /** 统一事件粒度和字段，ANR 从元数据提取运行身份。 */
    private String project(String type, String range) {
        // 白名单限定来源表。
        Source source = SOURCES.get(type);
        // 历史报告可能保留首尾空白，查询时与新写入统一。
        String session = switch (type) {
            case "anr" -> "JSONExtractString(metadata_json,'sessionId')";
            case "memory_leak" -> "replaceRegexpAll(session_id,'^[\\\\x00-\\\\x20]+|[\\\\x00-\\\\x20]+$','')";
            default -> "session_id";
        };
        // ANR 的进程身份只存在于元数据。
        String process = type.equals("anr") ? "JSONExtractString(metadata_json,'processId')" : "process_id";
        return columns("'" + type + "'", session, process, source.summary,
                source.table + " FINAL WHERE " + range + " AND " + source.condition);
    }

    /** 统一各分支的排序键、运行身份和展示字段。 */
    private String columns(String type, String session, String process, String summary, String from) {
        return "SELECT " + type + " AS type,toString(event_id) AS eventId,toUnixTimestamp64Milli(event_time) AS occurredAt,"
                + "toUnixTimestamp64Milli(received_time) AS receivedAt,anonymous_device_id AS deviceId," + session + " AS sessionId,"
                + process + " AS processId,app_version AS appVersion,device_model AS deviceModel,"
                + "substringUTF8(" + summary + ",1,160) AS summary FROM " + from;
    }

    /** 使用独立随机密钥保护游标，不复用用户可查询的设备哈希。 */
    private static final byte[] CURSOR_KEY = new java.security.SecureRandom().generateSeed(32);

    /** 单实例重启后旧游标失效，重新查询即可。 */
    private String sign(String data) {
        try {
            // 每次请求独立签名，避免多线程共享状态。
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(CURSOR_KEY,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException error) {
            throw new IllegalStateException(error);
        }
    }

    /** 校验完整性及应用、筛选绑定。 */
    private Position decode(String cursor,String scope) {
        if (cursor==null || cursor.isEmpty()) return null;
        try {
            // 游标载荷及签名。
            String[] parts = cursor.split("[.]",-1);
            if (cursor.length()>4096 || parts.length!=2 || !sign(parts[0]).equals(parts[1])) throw invalid();
            // 验证通过的游标内容。
            Position value = mapper.readValue(Base64.getUrlDecoder().decode(parts[0]),Position.class);
            if (!scope.equals(value.scope)) throw invalid();
            return value;
        } catch (RuntimeException error) { throw invalid(); }
    }

    /** 去除边缘空白并限制输入长度。 */
    private String clean(String text,int max) {
        if (text==null) return "";
        if (text.length()>max) throw invalid();
        return text.trim();
    }

    /** 字段名固定，值仅编码为十六进制常量。 */
    private String equal(String column,String value) {
        return value.isEmpty()?"":" AND "+column+"="+literal(value);
    }

    /** 防止输入改变 SQL 结构。 */
    private String literal(String value) {
        return "unhex('"+HexFormat.of().formatHex(value.getBytes(StandardCharsets.UTF_8))+"')";
    }

    /** 参数错误不暴露查询正文。 */
    private QueryValidationException invalid() {
        return new QueryValidationException("INVALID_USER_ANALYSIS","请检查时间范围、监控类型、身份或分页参数",400);
    }
}
