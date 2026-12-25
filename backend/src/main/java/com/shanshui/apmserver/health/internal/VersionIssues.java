package com.shanshui.apmserver.health.internal;

import com.shanshui.apmserver.issuetracking.api.*;
import com.shanshui.apmserver.platform.api.ClickHouseHttpClient.ExternalTable;
import com.shanshui.apmserver.platform.api.QueryValidationException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.time.Instant;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import static com.shanshui.apmserver.health.internal.HealthOverview.*;
import static com.shanshui.apmserver.health.internal.VersionComparison.CATEGORIES;

/** 历史分类查询与有限结果转换。 */
final class VersionIssues {
    /** 只在初始化时读取固定模板。 */
    private static final String SQL=template();

    /** 查询模板不包含终端输入。 */
    private static String template() {
        try (var stream=VersionIssues.class.getResourceAsStream("/health/version-issues.sql")) {
            return new String(Objects.requireNonNull(stream).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("版本查询模板读取失败",e);
        }
    }

    /** 分类完成后的固定谓词及配套外部表。 */
    record Filter(String condition, List<ExternalTable> tables, Map<TrackedIssueKey,ResolvedIssueAnchor> anchors) {
        /** 普通状态筛选无需携带修复锚点。 */
        Filter(String condition, List<ExternalTable> tables) {
            this(condition, tables, Map.of());
        }
    }

    /** 与主查询完全一致的目标版本窗口。 */
    record Target(String name, Instant from, Instant to, FixVerificationQuery query) {}

    /** 未建档等价于待处理，采用排除集合避免枚举所有正式组。 */
    static Filter filter(UUID app, String module, String status, IssueTrackingReadPort reader) {
        if ("all".equals(status)) return new Filter("1", List.of());
        if ("native".equals(module)) return new Filter("0", List.of());
        if (Set.of("reoccurred", "needs_verification").contains(status)) {
            // 保留完整快照以便分页后检查并发修改。
            var anchors = reader.findResolvedAnchors(app, module, IssueTrackingReadPort.MAX_KEYS);
            if (anchors.isEmpty()) return new Filter("0", List.of());
            return new Filter("formal=1 AND fixStatus='" + status.toUpperCase(Locale.ROOT) + "'",
                    List.of(FixVerificationQuery.table(anchors)),
                    anchors.stream().collect(Collectors.toMap(ResolvedIssueAnchor::key, a -> a)));
        }
        // 反选时排除已经关闭或不属于待处理的记录。
        var statuses = switch (status) {
            case "unhandled" -> Set.of("RESOLVED", "IGNORED");
            case "OPEN" -> Set.of("IN_PROGRESS", "RESOLVED", "IGNORED");
            default -> Set.of(status);
        };
        boolean exclude = statuses.size() > 1;
        // V25 限制三个字段均不含 TSV 特殊字符。
        var keys = reader.findKeysByStatuses(app, module, statuses, IssueTrackingReadPort.MAX_KEYS);
        if (keys.isEmpty()) return new Filter(exclude ? "formal=1" : "0", List.of());
        var payload = new StringBuilder();
        for (var key : keys) {
            payload.append(key.module()).append('\t').append(key.fingerprintVersion()).append('\t')
                    .append(key.fingerprint()).append('\n');
        }
        // 集合与查询文本分开传输。
        var table = new ExternalTable("_tracking_filter", "module String, fv String, fp String", "TabSeparated",
                payload.toString().getBytes(StandardCharsets.UTF_8));
        return new Filter("formal=1 AND (module,fv,fp) " + (exclude ? "NOT IN" : "IN")
                + " (SELECT module,fv,fp FROM _tracking_filter)", List.of(table));
    }

    /** 只在正式组构造处理键。 */
    private static TrackedIssueKey key(JsonNode row) {
        return new TrackedIssueKey(row.path("module").asString(), row.path("fv").asString(), row.path("fp").asString());
    }

    /** 未建档保留空字段，不可比组只返回可跟踪标志。 */
    private static Map<String,Object> tracking(JsonNode row, Map<TrackedIssueKey,TrackedIssueSummary> summaries, FixVerification verification) {
        if ("uncomparable".equals(row.path("category").asString())) return Map.of("trackable", false);
        // 与详情页的默认待处理语义一致。
        var state = summaries.get(key(row));
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("trackable", true);
        result.put("fixVerification", verification);
        result.put("tracked", state != null);
        result.put("status", state == null ? "OPEN" : state.status());
        result.put("assignee", state == null ? null : state.assignee());
        result.put("fixedAppVersion", state == null ? null : state.fixedAppVersion());
        result.put("fixedVersionCode", state == null ? null : state.fixedVersionCode());
        result.put("fixedBuildId", state == null ? null : state.fixedBuildId());
        result.put("resolvedAt", state == null ? null : state.resolvedAt());
        result.put("updatedAt", state == null ? null : state.updatedAt());
        return result;
    }

    /** 版本名十六进制编码，枚举在入口校验。 */
    static String sql(UUID app,String b,String t,long bf,long bt,long tf,long tt,long history,
                      String module,String category,String sort,String order,long page,Filter tracking) {
        // 全量分类计数先于筛选。
        String counts=CATEGORIES.stream().map(c->"countIf(category='"+c+"') OVER () AS "+c).collect(Collectors.joining(","));
        // 回归联合筛选。
        String filter=switch (category) {
            case "all" -> "1";
            case "regression" -> "category IN ('resurfaced','worsened')";
            default -> "category='"+category+"'";
        };
        // 只有核验筛选需要在分类后关联全量锚点。
        boolean verify = !tracking.anchors().isEmpty();
        return SQL.replace("@fixCte", verify ? ", fix_eval AS (" + FixVerificationQuery.EVALUATION + ")" : "")
                .replace("@fixJoin", verify ? "LEFT JOIN fix_eval USING(module,fv,fp)" : "")
                .replace("@fixFields", verify ? "fixStatus,fixReasons,fixMatches,fixDevices,fixFirst,fixLast,fixSample,fixIgnored," : "")
                .replace("@history",scope(app,history,tt)).replace("@scope",scope(app,history,Math.max(bt,tt)))
                .replace("@h",""+history).replace("@B",literal(b)).replace("@T",literal(t))
                .replace("@bf",""+bf).replace("@bt",""+bt).replace("@tf",""+tf).replace("@tt",""+tt)
                .replace("@module",module.equals("all")?"1":"e.module='"+module+"'")
                .replace("@trackingFilter",tracking.condition())
                .replace("@counts",counts).replace("@category",filter).replace("@order",order)
                .replace("@sort",sort.equals("events")?"te":sort.equals("lastSeenAt")?"tt":"tx")
                .replace("@start",""+(page*20-19)).replace("@end",""+page*20);
    }

    /** 每侧只暴露计数和代表样本，不返回安装身份。 */
    private static Map<String,Object> side(JsonNode r,String prefix) {
        // 按模块独立分母。
        long n=r.path(prefix+"x").asLong(),d=r.path(prefix+"d").asLong();
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("rate",new Rate(n,d,false));
        result.put("effectiveAffected",n);
        result.put("effectiveDevices",d);
        result.put("activeDevices",r.path(prefix+"a").asLong());
        result.put("events",r.path(prefix+"e").asLong());
        result.put("affected",r.path(prefix+"u").asLong());
        result.put("firstSeenAt",r.path(prefix+"f").asLong());
        result.put("lastSeenAt",r.path(prefix+"t").asLong());
        for (String key:List.of("Formal","Total","Id","Build"))
            result.put(switch(key) {case "Id"->"eventId";case "Build"->"buildId";case "Formal"->"formalEvents";default->"moduleEvents";},r.path(prefix+key));
        return result;
    }

    /** 分页外首行仅供读取总数。 */
    static void fill(Map<String,Object> out,List<JsonNode> rows,long history,long end,long page,
                     UUID app, IssueTrackingReadPort reader, String status, Filter filter, Target target) {
        // 统一返回服务端采用的阈值。
        out.put("rules",Map.of("version","v1","devices",100,"coverage",0.5,"coverageGap",0.15,"formal",0.9,
                "affected",5,"points",0.2,"relative",0.5));
        out.put("historyFrom",history);
        out.put("historyTo",end);
        // 分类计数不受分页影响。
        Map<String,Long> counts=new LinkedHashMap<>();
        for (String c:CATEGORIES) counts.put(c,rows.isEmpty()?0:rows.getFirst().path(c).asLong());
        long total=rows.isEmpty()?0:rows.getFirst().path("total").asLong();
        out.put("counts",counts);
        out.put("uncomparableEvents",rows.isEmpty()?0:rows.getFirst().path("uncomparableEvents").asLong());
        out.put("total",total);
        // 剔除仅用于携带计数的首行，再对当前页正式组批量查库。
        var current = rows.stream().filter(r -> r.path("pos").asLong() > page*20-20
                && r.path("pos").asLong() <= Math.min(total,page*20)).toList();
        var keys = current.stream().filter(r -> !"uncomparable".equals(r.path("category").asString()))
                .map(VersionIssues::key).toList();
        Map<TrackedIssueKey,TrackedIssueSummary> summaries = keys.isEmpty() ? Map.of() : reader.findSummaries(app, keys);
        // 当前页的已解决快照，普通模式只核验这些组。
        var resolved = new ArrayList<ResolvedIssueAnchor>();
        for (var key : keys) {
            // 未建档和未解决都不触发额外查询。
            var state = summaries.get(key);
            if (state != null && "RESOLVED".equals(state.status())) {
                resolved.add(new ResolvedIssueAnchor(key.module(),key.fingerprintVersion(),key.fingerprint(),
                        state.fixedVersionCode(),state.fixedBuildId(),state.resolvedAt()));
            }
        }
        // 两次管理库读取之间可能有人更新状态。不能删行或重排，否则总数和分页会失真。
        if (!filter.anchors().isEmpty()) {
            if (resolved.size() != keys.size() || resolved.stream().anyMatch(a -> !a.equals(filter.anchors().get(a.key())))) {
                throw new QueryValidationException("VERSION_COMPARISON_UNAVAILABLE", "问题修复信息已变化，请重试", 503);
            }
        } else if (!"all".equals(status)) {
            for (var key : keys) {
                // 未建档的正式组按待处理校验。
                var summary = summaries.get(key);
                String actual = summary == null ? "OPEN" : summary.status();
                if ("unhandled".equals(status) ? !Set.of("OPEN", "IN_PROGRESS").contains(actual) : !status.equals(actual)) {
                    throw new QueryValidationException(
                            "VERSION_COMPARISON_UNAVAILABLE", "问题处理状态已变化，请重试", 503);
                }
            }
        }
        // 核验筛选已经带回证据，其余模式至多追加一次小批量查询。
        Map<TrackedIssueKey,FixVerification> results = Map.of();
        if (filter.anchors().isEmpty() && !resolved.isEmpty()) {
            try {
                results = target.query().evaluate(app,resolved,target.name(),target.from(),target.to());
            } catch (QueryValidationException failure) {
                // 此处只有分析查询预算异常，管理库键数和外部表大小已在主查询前校验。
                throw new QueryValidationException("VERSION_COMPARISON_UNAVAILABLE", "版本查询暂不可用，请稍后重试", 503);
            }
        }
        // 当前页。
        var items=new ArrayList<>();
        for (var r:current) {
            // 有界字段白名单。
            Map<String,Object> item=new LinkedHashMap<>();
            for (String key:List.of("module","category","reasons","summary","firstTarget","lastBase","lastOlder","olderName",
                    "olderCount","olderVersions","historyDays","gapFrom","gapTo","ga","gd")) item.put(key,r.path(key));
            // 不能将核验结论写回人工状态或用于改变统计分类。
            var verification = filter.anchors().isEmpty() ? results.getOrDefault(key(r), FixVerification.NOT_APPLICABLE)
                    : FixVerificationQuery.decode(r,target.from(),target.to());
            item.put("tracking",tracking(r,summaries,verification));
            item.put("fingerprint",r.path("fp"));
            item.put("fingerprintVersion",r.path("fv"));
            var b=side(r,"b");
            var t=side(r,"t");
            item.put("base",b);
            item.put("target",t);
            // 构建级问题无跨版本差异。
            var delta=VersionComparison.Delta.of("uncomparable".equals(r.path("category").asString())?null:((Rate)b.get("rate")).value(),
                    ((Rate)t.get("rate")).value(),true);
            item.put("deltaPoints",delta.absolute());
            item.put("relativeChange",delta.relative());
            items.add(item);
        }
        out.put("items",items);
    }
}
