package com.shanshui.apmserver.health.internal;

import java.util.*;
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

    /** 版本名十六进制编码，枚举在入口校验。 */
    static String sql(UUID app,String b,String t,long bf,long bt,long tf,long tt,long history,
                      String module,String category,String sort,String order,long page) {
        // 全量分类计数先于筛选。
        String counts=CATEGORIES.stream().map(c->"countIf(category='"+c+"') OVER () AS "+c).collect(Collectors.joining(","));
        // 回归联合筛选。
        String filter=switch (category) {
            case "all" -> "1";
            case "regression" -> "category IN ('resurfaced','worsened')";
            default -> "category='"+category+"'";
        };
        return SQL.replace("@history",scope(app,history,tt)).replace("@scope",scope(app,history,Math.max(bt,tt)))
                .replace("@h",""+history).replace("@B",literal(b)).replace("@T",literal(t))
                .replace("@bf",""+bf).replace("@bt",""+bt).replace("@tf",""+tf).replace("@tt",""+tt)
                .replace("@module",module.equals("all")?"1":"e.module='"+module+"'")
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
    static void fill(Map<String,Object> out,List<JsonNode> rows,long history,long end,long page) {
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
        // 当前页。
        var items=new ArrayList<>();
        for (var r:rows) {
            if (r.path("pos").asLong()<=page*20-20 || r.path("pos").asLong()>total) continue;
            // 有界字段白名单。
            Map<String,Object> item=new LinkedHashMap<>();
            for (String key:List.of("module","category","reasons","summary","firstTarget","lastBase","lastOlder","olderName",
                    "olderCount","olderVersions","historyDays","gapFrom","gapTo","ga","gd")) item.put(key,r.path(key));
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
