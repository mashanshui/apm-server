package com.shanshui.apmserver.health.internal;

import com.shanshui.apmserver.identity.api.AppAccessControl;
import com.shanshui.apmserver.platform.api.*;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.*;
import java.time.*;
import java.util.*;

/** 仅向应用成员提供去标识的主进程健康统计。 */
@RestController
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="apm.storage.mode",havingValue="clickhouse")
public record HealthOverview(AppAccessControl access, ClickHouseHttpClient client, ObjectMapper mapper) {
    /** 与 Android 日切一致。 */
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    /** 覆盖表顺序。 */
    static final List<String> MODULES = List.of("crash","jvm","native","anr");
    /** 单次趋势与汇总共享预算。 */
    static final QueryBudget LIMIT = new QueryBudget(8000,10000000,2147483648L,536870912,1048576);
    /** 仅记录统计耗时和结果。 */
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(HealthOverview.class);

    /** 权限校验先于查询。 */
    @GetMapping("/api/v1/apps/{appId}/health-overview")
    public ResponseEntity<?> query(@PathVariable UUID appId, @RequestParam Map<String,String> params, Authentication auth) {
        access.requireView(appId,auth);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(load(appId,params,Instant.now()));
    }

    /** 校验自然日范围，只补齐日桶，不在应用侧处理事件明细。 */
    public Map<String,Object> load(UUID app, Map<String,String> params, Instant now) {
        // 调用方冻结的半开区间。
        long from, to;
        try {
            from = Long.parseLong(params.get("from"));
            to = Long.parseLong(params.get("to"));
        } catch (NumberFormatException e) { throw invalid(); }
        // 指定名称必须完整匹配。
        String version=params.get("appVersion");
        if (!Set.of("from","to","appVersion").containsAll(params.keySet()) || !valid(from,to,now)
                || version!=null && (version.isBlank() || version.length()>256)) throw invalid();
        // 同一次查询的结果按桶索引，0 表示整段。
        Map<Long,JsonNode> rows = new HashMap<>();
        try {
            // 只允许完整的 JSONEachRow 响应。
            String result = client.executeQuery(sql(app,from,to,version),LIMIT);
            for (var row : client.decodeJsonEachRow(result,mapper)) rows.put(row.path("bucket").asLong(),row);
        } catch (RuntimeException error) {
            LOG.warn("总览不可用，原因 {}",error.getClass().getSimpleName());
            throw new QueryValidationException("HEALTH_UNAVAILABLE","总览查询暂不可用，请稍后重试",503);
        }
        // 天数最多三十。
        var days = new ArrayList<>();
        for (long day=from; day<to; day+=86400000L) days.add(bucket(rows.get(day),day,Math.min(to,day+86400000L)));
        LOG.info("总览查询成功，天数 {}，耗时 {}ms",days.size(),Duration.between(now,Instant.now()).toMillis());
        return Map.of("from",from,"to",to,"zone",ZONE.getId(),"generatedAt",System.currentTimeMillis(),
                "summary",bucket(rows.get(0L),from,to),"days",days);
    }

    /** 两个页面共用上海自然日边界。 */
    static boolean valid(long from,long to,Instant now) {
        // 仅今天允许未完结。
        long today=now.atZone(ZONE).toLocalDate().atStartOfDay(ZONE).toInstant().toEpochMilli();
        return from>=today-29*86400000L && from<to && to<=now.toEpochMilli()
                && (today-from)%86400000L==0 && (to>=today || (today-to)%86400000L==0);
    }

    /** 统一参数错误。 */
    private static QueryValidationException invalid() {
        return new QueryValidationException("INVALID_HEALTH_RANGE","请检查日期范围和版本",400);
    }

    /** 保留空分母与真实零的区别。 */
    record Rate(long numerator,long denominator,Double value,String status) {
        /** 将数据库精确计数转换为比例。 */
        Rate(long n,long d,boolean empty) {
            this(n,d,d==0?null:(double)n/d,empty?"no_data":d==0?"denominator_insufficient":"ok");
        }
    }

    /** 组装计数与独立比例。 */
    Map<String,Object> bucket(JsonNode row,long from,long to) {
        // 无记录日使用空节点。
        var r = row==null?mapper.createObjectNode():row;
        // 各指标分子分母分别计算。
        Map<String,Object> metrics = new LinkedHashMap<>();
        for (String m : MODULES) {
            // 事件数量与活跃匹配事件数。
            long total=r.path(m+"_events").asLong(), matched=r.path(m+"_matched").asLong();
            // 分状态去重设备，可能跨状态。
            Map<String,Long> states = new LinkedHashMap<>();
            for (String state : List.of("enabled","failed","disabled","sampled_out"))
                states.put(state,r.path(m+"_"+state).asLong());
            metrics.put(m,Map.of("events",total,"matchedEvents",matched,"unmatchedEvents",total-matched,"states",states,
                    "coverage",new Rate(states.get("enabled"),r.path("active").asLong(),row==null),
                    "deviceRate",new Rate(r.path(m+"_affected").asLong(),states.get("enabled"),row==null),
                    "startRate",new Rate(r.path(m+"_hit").asLong(),r.path(m+"_starts").asLong(),row==null)));
        }
        return Map.of("from",from,"to",to,"partial",(to-from)%86400000L!=0,"activeDevices",r.path("active").asLong(),
                "startedDevices",r.path("started").asLong(),"starts",r.path("starts").asLong(),"metrics",metrics);
    }

    /** 各源先裁剪列和时间；窗口将同日主进程首次观测投影到异常行。 */
    public static String sql(UUID app,long from,long to,String version) {
        return aggregate(app,from,to,version==null?"":" AND app_version="+literal(version),false,false);
    }

    /** 避免字符串转义与注入。 */
    static String literal(String value) {
        return "unhex('"+HexFormat.of().formatHex(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))+"')";
    }

    /** 限定应用和事件时间。 */
    static String scope(UUID app,long from,long to) {
        return "app_id='"+app+"' AND event_time>=fromUnixTimestamp64Milli("+from+
                ") AND event_time<fromUnixTimestamp64Milli("+to+")";
    }

    /** 按需保留版本维度，列表只输出整段。 */
    static String aggregate(UUID app,long from,long to,String filter,boolean versions,boolean list) {
        // 状态仅按时间和应用过滤。
        String timeScope=scope(app,from,to), scope=timeScope+filter;
        // 相同身份按日关联，子进程不会误命中。
        String columns = "unhex(anonymous_device_id) AS dev,build_id,app_version,version_code,event_time,";
        // 设备摘要为统一的十六进制 SHA-256，转回字节无损节省窗口内存。
        // 观测只接收主进程，子进程映射到无法命中观测的空会话，仍保留事件总数。
        String sources = "SELECT "+columns+"session_id AS identitySession,kind,jvm,native,anr FROM apm_health_observation FINAL WHERE "+scope+
                " UNION ALL SELECT "+columns+"if(session_id=process_id,session_id,''),crash_kind,'','','' FROM apm_crash_fact FINAL WHERE "+scope+
                " AND event_type='crash' AND crash_fatal=1 AND (event_id,build_id,event_time) IN (SELECT event_id,build_id,event_time FROM apm_crash_state FINAL WHERE "+timeScope+")"+
                " UNION ALL SELECT "+columns+"if(JSONExtractString(metadata_json,'sessionId')=JSONExtractString(metadata_json,'processId'),JSONExtractString(metadata_json,'sessionId'),''),'anr','','','' FROM apm_anr_events FINAL WHERE "+scope;
        // 每个会话取最早快照，重复事件不增加启动数。
        StringBuilder windows = new StringBuilder(), counts = new StringBuilder();
        for (String m : MODULES) {
            // 综合监控需两项同时可用。
            String state = m.equals("crash")?"multiIf(jvm='enabled' AND native='enabled','enabled',jvm='failed' OR native='failed','failed',jvm='disabled' OR native='disabled','disabled','sampled_out')":m;
            // 对应事件类型。
            String event = m.equals("crash")?"kind IN ('jvm','native')":"kind='"+m+"'";
            for (String type : List.of("start","foreground"))
                windows.append(",argMinIf(").append(state).append(",(event_time,").append(state).append("),kind='").append(type).append("') OVER w AS ").append(m).append("_").append(type);
            // 当日有效设备、异常和启动。
            String active = m+"_foreground='enabled' AND event_time>=fg";
            String start = m+"_start='enabled' AND rn=1";
            windows.append(",maxIf(event_time,"+event+") OVER w AS "+m+"_last");
            counts.append(",countIf("+event+") AS "+m+"_events,countIf("+event+" AND "+active+") AS "+m+"_matched")
                .append(",uniqExactIf(dev,"+event+" AND "+active+") AS "+m+"_affected")
                .append(",countIf("+start+") AS "+m+"_starts")
                .append(",countIf("+start+" AND "+m+"_last>=st) AS "+m+"_hit");
            for (String s : List.of("enabled","disabled","sampled_out","failed"))
                counts.append(",uniqExactIf(dev,kind='foreground' AND "+m+"_foreground='"+s+"') AS "+m+"_"+s);
        }
        // 按名称合并时，构建信息只作辅助展示。
        String dimensions=versions?"app_version AS appVersion,count() AS records,uniqExact(version_code) AS versionCodeCount,min(version_code) AS minCode,max(version_code) AS maxCode,uniqExact(build_id) AS buildCount,uniqExactIf(dayKey,kind='foreground') AS observedDays,":"";
        // 总览与双版都保留独立整段。
        String groups=list?"app_version":versions?"GROUPING SETS ((app_version,dayKey),(app_version))":"GROUPING SETS ((dayKey),())";
        return "SELECT "+dimensions+(list?"0":"if(grouping(dayKey)=1,0,dayKey)")+" AS bucket,uniqExactIf(dev,kind='foreground') AS active,"+
                "uniqExactIf(dev,kind='start') AS started,countIf(rn=1 AND st>0) AS starts"+counts+
                " FROM (SELECT *,toInt64(toUnixTimestamp(toStartOfDay(event_time,'Asia/Shanghai')))*1000 AS dayKey,"+

                "row_number() OVER w AS rn,minIf(event_time,kind='start') OVER w AS st,minIf(event_time,kind='foreground') OVER w AS fg"+windows+
                " FROM ("+sources+") WINDOW w AS (PARTITION BY dayKey,dev,identitySession,build_id,app_version,version_code)) GROUP BY "+groups+" HAVING count()>0"+(versions?"":SETTINGS);
    }

    /** 控制排序及聚合内存。 */
    static final String SETTINGS=
                " SETTINGS max_threads=1,max_block_size=4096,max_bytes_before_external_sort=33554432,max_bytes_before_external_group_by=67108864 FORMAT JSONEachRow";
}
