package com.shanshui.apmserver.health.internal;

import com.shanshui.apmserver.platform.api.*;
import com.shanshui.apmserver.issuetracking.api.IssueTrackingReadPort;
import com.shanshui.apmserver.issuetracking.api.FixVerificationQuery;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import static com.shanshui.apmserver.health.internal.HealthOverview.*;

/** 复用应用总览的时间、采集和比例口径。 */
@Service
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="apm.storage.mode",havingValue="clickhouse")
public record VersionComparison(HealthOverview health, IssueTrackingReadPort tracking, FixVerificationQuery verification) {
    /** 仅记录请求标识、阶段与统计量。 */
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(VersionComparison.class);
    /** 双版固定参数。 */
    private static final Set<String> PAIR=Set.of("base","target","baseFrom","baseTo","targetFrom","targetTo");
    /** 上海日长。 */
    static final long DAY=86400000L;
    /** 互斥的问题分类。 */
    static final List<String> CATEGORIES=List.of("new_in_window","resurfaced","worsened","persistent","insufficient","uncomparable");

    /** 限制参数与排序列。 */
    private static void check(boolean ok) {
        if (!ok) throw new QueryValidationException("INVALID_VERSION_COMPARISON","请检查版本、日期、排序和页码",400);
    }

    /** 版本名按原值保留。 */
    private static String name(String value) {
        check(value!=null && !value.isBlank() && value.length()<=256);
        return value;
    }

    /** 只允许十进制整数。 */
    private static long number(String value) {
        check(value!=null && value.matches("[0-9]{1,15}"));
        return Long.parseLong(value);
    }

    /** 生成一次有界查询，问题与趋势独立执行。 */
    Map<String,Object> load(UUID app,Map<String,String> p,String mode,Instant now) {
        // 校验字段白名单。
        boolean list=mode.equals("list"), issues=mode.equals("issues");
        // 当前允许的参数。
        var allowed=new HashSet<>(list?Set.of("from","to","appVersion"):PAIR);
        if (issues) allowed.addAll(List.of("module","category","trackingStatus"));
        if (list || issues) allowed.addAll(List.of("page","sortBy","order"));
        check(allowed.containsAll(p.keySet()));
        // 页码及固定排序方向。
        long page=number(p.getOrDefault("page","1"));
        String order=p.getOrDefault("order","desc"), sort=p.getOrDefault("sortBy",list?"maxCode":"affectedDevices");
        check(page>=1 && page<=500 && Set.of("asc","desc").contains(order)
                && (list?Set.of("maxCode","activeDevices"):Set.of("affectedDevices","events","lastSeenAt")).contains(sort));
        // 两侧时间均按发生时间校验。
        long bf=number(p.get(list?"from":"baseFrom")),bt=number(p.get(list?"to":"baseTo"));
        long tf=list?bf:number(p.get("targetFrom")),tt=list?bt:number(p.get("targetTo"));
        check(valid(bf,bt,now) && valid(tf,tt,now) && bt-bf==tt-tf && (bf==tf || (bt-bf)%DAY==0));
        // 回看下界。
        long history=now.atZone(ZONE).toLocalDate().minusDays(29).atStartOfDay(ZONE).toInstant().toEpochMilli();
        // 两侧查询共用分页元信息。
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("partial",(bt-bf)%DAY!=0);
        if (list || issues) out.putAll(Map.of("page",page,"pageSize",20));
        if (list) {
            // 精确过滤在聚合前执行。
            String filter=p.containsKey("appVersion")?" AND app_version="+literal(name(p.get("appVersion"))):"";
            // 空名称只报告缺失量，超出总页数保留元信息。
            String sql="SELECT *,countIf(appVersion!='') OVER () AS total,sumIf(records,appVersion='') OVER () AS missingName,"+
                    "row_number() OVER (ORDER BY appVersion='',"+(sort.equals("maxCode")?"maxCode":"active")+" "+order+",appVersion) AS pos FROM ("+
                    aggregate(app,bf,bt,filter,true,true)+") QUALIFY pos=1 OR pos BETWEEN "+(page*20-19)+" AND "+page*20+" ORDER BY pos"+SETTINGS;
            // 仅转换当前页。
            var rows=execute(sql,mode);
            out.put("total",rows.isEmpty()?0:rows.getFirst().path("total").asLong());
            out.put("missingName",rows.isEmpty()?0:rows.getFirst().path("missingName").asLong());
            out.put("items",rows.stream().filter(r->r.path("pos").asLong()>page*20-20 && !r.path("appVersion").asString().isEmpty())
                    .map(r->side(List.of(r),r.path("appVersion").asString(),bf,bt,false)).toList());
        } else {
            // 名称独立于版本码。
            String b=name(p.get("base")),t=name(p.get("target"));
            check(!b.equals(t));
            if (issues) {
                // 严格限制筛选值。
                String module=p.getOrDefault("module","all"),category=p.getOrDefault("category","all");
                check(Set.of("all","jvm","anr","native").contains(module) &&
                        (CATEGORIES.contains(category)||Set.of("all","regression").contains(category)));
                // 跟踪过滤不参与历史证据和分母计算。
                String status = p.getOrDefault("trackingStatus", "all");
                check(Set.of("all","unhandled","reoccurred","needs_verification","OPEN","IN_PROGRESS","RESOLVED","IGNORED").contains(status));
                try {
                    // 空正选集合和 Native 无需访问分析库。
                    var filter = VersionIssues.filter(app, module, status, tracking);
                    List<JsonNode> rows = filter.condition().equals("0") ? List.of() : execute(
                            VersionIssues.sql(app,b,t,bf,bt,tf,tt,history,module,category,sort,order,page,filter),
                            mode, filter.tables());
                    VersionIssues.fill(out, rows, history, tt, page, app, tracking, status, filter,
                            new VersionIssues.Target(t, Instant.ofEpochMilli(tf), Instant.ofEpochMilli(tt),
                                    verification));
                    LOG.info("版本问题状态查询成功 模块={} 状态={} 页={} 总数={}", module, status, page, out.get("total"));
                } catch (RuntimeException error) {
                    LOG.warn("版本问题状态查询失败 模块={} 状态={} 类型={}", module, status, error.getClass().getSimpleName());
                    if (error instanceof QueryValidationException validation) throw validation;
                    throw new QueryValidationException("VERSION_COMPARISON_UNAVAILABLE","版本查询暂不可用，请稍后重试",503);
                }
            } else {
                // 一次生成双方日序列和区间。
                String filter=" AND ((app_version="+literal(b)+" AND "+scope(app,bf,bt)+") OR (app_version="+literal(t)+" AND "+scope(app,tf,tt)+"))";
                var rows=execute(aggregate(app,Math.min(bf,tf),Math.max(bt,tt),filter,true,false)+SETTINGS,mode);
                var base=side(rows,b,bf,bt,true);
                var target=side(rows,t,tf,tt,true);
                out.put("base",base);
                out.put("target",target);
                out.put("changes",changes(base,target));
            }
        }
        out.put("generatedAt",System.currentTimeMillis());
        return out;
    }

    /** 预算及异常不包含查询文本。 */
    private List<JsonNode> execute(String sql,String mode) {
        return execute(sql, mode, List.of());
    }

    /** 外部表和普通查询使用相同的执行预算。 */
    private List<JsonNode> execute(String sql, String mode, List<ClickHouseHttpClient.ExternalTable> tables) {
        // 外部表大小取决于筛选数据，超限应直接返回 422，不能引导重复请求。
        ClickHouseHttpClient.validateExternalTables(tables);
        // 执行标识。
        var id=UUID.randomUUID();
        long start=System.nanoTime();
        try {
            // 原子读取完整响应。
            var response = tables.isEmpty() ? health.client().executeQuery(sql,LIMIT)
                    : health.client().executeQuery(sql,LIMIT,tables);
            var rows=health.client().decodeJsonEachRow(response,health.mapper());
            LOG.info("版本分析 {} {} 成功 {} 行 {}ms",id,mode,rows.size(),(System.nanoTime()-start)/1000000);
            return rows;
        } catch (RuntimeException e) {
            LOG.warn("版本分析 {} {} 失败 {}ms {}",id,mode,(System.nanoTime()-start)/1000000,
                    e instanceof QueryValidationException v?v.getCode():e.getClass().getSimpleName());
            throw new QueryValidationException("VERSION_COMPARISON_UNAVAILABLE","版本查询暂不可用，请稍后重试",503);
        }
    }

    /** 版本元信息与空桶补齐。 */
    private Map<String,Object> side(List<JsonNode> rows,String version,long from,long to,boolean trend) {
        // 仅索引当前版本。
        Map<Long,JsonNode> buckets=new HashMap<>();
        for (var r:rows) if (version.equals(r.path("appVersion").asString())) buckets.put(r.path("bucket").asLong(),r);
        // 区间摘要。
        var row=buckets.get(0L);
        Map<String,Object> side=new LinkedHashMap<>();
        side.put("appVersion",version);
        for (String k:List.of("versionCodeCount","buildCount","observedDays")) side.put(k,row==null?0:row.path(k).asLong());
        for (String k:List.of("minCode","maxCode")) side.put(k,row==null?null:row.path(k).asString());
        side.put("summary",health.bucket(row,from,to));
        // 综合无崩溃率只在综合分母有效时可用。
        long enabled=row==null?0:row.path("crash_enabled").asLong();
        side.put("crashFree",new Rate(enabled-(row==null?0:row.path("crash_affected").asLong()),enabled,row==null));
        if (trend) {
            // 保留没有样本的日期。
            var days=new ArrayList<>();
            for (long d=from;d<to;d+=DAY) days.add(health.bucket(buckets.get(d),d,Math.min(d+DAY,to)));
            side.put("days",days);
        }
        return side;
    }

    /** 绝对变化按计数或百分点，零基准不计算相对变化。 */
    record Delta(Double absolute,Double relative,String reason) {
        /** 转换原始比率。 */
        static Delta of(Double b,Double t,boolean rate) {
            if (b==null || t==null) return new Delta(null,null,"NO_DATA");
            return new Delta((t-b)*(rate?100:1),b==0?null:(t-b)/b,b==0?"ZERO_BASE":"");
        }
    }

    /** 对全部可比数值统一计算差异。 */
    private Map<String,Object> changes(Map<String,Object> base,Map<String,Object> target) {
        // 两侧只转换汇总。
        JsonNode b=health.mapper().valueToTree(base.get("summary")),t=health.mapper().valueToTree(target.get("summary"));
        Map<String,Object> changes=new LinkedHashMap<>();
        // 无事实的窗口不能当成零，只有异常的旧版本仍有真实计数。
        boolean missing="no_data".equals(((Rate)base.get("crashFree")).status())
                || "no_data".equals(((Rate)target.get("crashFree")).status());
        for (String key:List.of("activeDevices","starts","startedDevices"))
            changes.put(key,missing?new Delta(null,null,"NO_DATA"):Delta.of(b.path(key).asDouble(),t.path(key).asDouble(),false));
        changes.put("crashFree",Delta.of(((Rate)base.get("crashFree")).value(),((Rate)target.get("crashFree")).value(),true));
        for (String m:MODULES) {
            // 当前模块。
            var left=b.path("metrics").path(m);
            var right=t.path("metrics").path(m);
            for (String k:List.of("events","matchedEvents","unmatchedEvents"))
                changes.put(m+"."+k,missing?new Delta(null,null,"NO_DATA"):Delta.of(left.path(k).asDouble(),right.path(k).asDouble(),false));
            for (String k:List.of("coverage","deviceRate","startRate")) {
                // 空分母保留空值。
                var x=left.path(k).path("value");
                var y=right.path(k).path("value");
                changes.put(m+"."+k,Delta.of(x.isNumber()?x.asDouble():null,y.isNumber()?y.asDouble():null,true));
            }
            // 读量上限一千万，交叉乘积可安全保存在长整数中。
            long bd=left.at("/coverage/numerator").asLong(),td=right.at("/coverage/numerator").asLong();
            long ba=left.at("/coverage/denominator").asLong(),ta=right.at("/coverage/denominator").asLong();
            changes.put(m+".warning",Math.min(bd,td)<100 || bd*2<ba || td*2<ta || Math.abs(bd*ta-td*ba)*20>3*ba*ta);
        }
        return changes;
    }
}
