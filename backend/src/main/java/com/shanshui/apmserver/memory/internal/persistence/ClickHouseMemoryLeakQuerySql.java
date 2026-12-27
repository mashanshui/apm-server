package com.shanshui.apmserver.memory.internal.persistence;

import com.shanshui.apmserver.memory.internal.domain.MemoryLeakQueryFilter;
import com.shanshui.apmserver.memory.internal.domain.MemoryLeakPath;
import java.time.Instant;
import java.util.stream.Collectors;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** 报告事实先去重，再展开匹配路径；正文不参与列表与趋势。 */
public final class ClickHouseMemoryLeakQuerySql {
    /** 从领域常量生成稳定的 SQL 白名单，仅用于问题查询。 */
    private static final String TRACKED_REASONS = MemoryLeakPath.TRACKED_REASONS.stream().sorted()
            .map(reason -> "'" + escape(reason) + "'").collect(Collectors.joining(",", "(", ")"));

    /** SQL 生成器无需实例。 */
    private ClickHouseMemoryLeakQuerySql() {}

    /** 一条查询同时返回完整分母和最终问题页；空末页仍有总计。 */
    public static String issues(MemoryLeakQueryFilter filter,int page,int size,String sort,String order) {
        // 排序仅允许固定标量列，调用端不能注入 SQL 标识符。
        String column = switch(sort) { case "occurrences" -> "occurrences"; case "affectedDevices" -> "devices";
            case "lastOccurredAt" -> "last_ms"; default -> throw new IllegalArgumentException("sort 无效"); };
        if (!"asc".equals(order) && !"desc".equals(order)) throw new IllegalArgumentException("order 无效");
        long offset = (long)(page-1)*size;
        String aggregation = "SELECT signature,count() AS occurrences,uniqExact(anonymous_device_id) AS devices,"
                + "max(toUnixTimestamp64Milli(event_time)) AS last_ms,"
                + "argMin(matched_path,tuple(-toUnixTimestamp64Milli(event_time),toString(event_id))) AS representative,"
                + "arraySort(groupUniqArray(app_version)) AS versions FROM matched GROUP BY signature";
        return "WITH " + matched(filter, true) + ", aggregated AS (" + aggregation + "), "
                + "totals AS (SELECT (SELECT count() FROM aggregated) AS total,count() AS total_occurrences,"
                + "uniqExact(anonymous_device_id) AS total_devices FROM matched) "
                + "SELECT *, (SELECT groupArray(tuple(signature,occurrences,devices,last_ms,representative,versions)) "
                + "FROM (SELECT * FROM aggregated ORDER BY " + column + " " + order + ",signature ASC LIMIT "
                + size + " OFFSET " + offset + ")) AS items FROM totals FORMAT JSONEachRow";
    }

    /** 每报告每 signature 仅计一次，设备在各桶内去重。 */
    public static String trend(MemoryLeakQueryFilter filter,long seconds) {
        return "WITH " + matched(filter, true) + " SELECT intDiv(toUnixTimestamp(event_time)," + seconds
                + ")*" + seconds + "*1000 AS bucket_ms,count() AS occurrences,uniqExact(anonymous_device_id) AS devices "
                + "FROM matched GROUP BY bucket_ms ORDER BY bucket_ms FORMAT JSONEachRow";
    }

    /** 筛选、去重与分页均在数据库内完成，空末页仍返回匹配总数。 */
    public static String reports(MemoryLeakQueryFilter filter, int page, int size) {
        return reports(filter, page, size, false);
    }

    /** 仅同组报告要求匹配路径属于组件泄漏。 */
    public static String reports(MemoryLeakQueryFilter filter, int page, int size, boolean issuesOnly) {
        // 先转为 long，避免大页码计算偏移时溢出。
        long offset = (long) (page - 1) * size;
        // 无路径筛选时直接读取标量，保留没有引用链的报告。
        String where = scalarWhere(filter);
        // 无路径条件无需展开数组；存在条件时按同一匹配路径去重。
        String prefix = "";
        // 总数独立于页码，即使当前页为空仍然返回。
        String count = "SELECT count() FROM apm_memory_report FINAL WHERE " + where;
        if (issuesOnly || filter.signature() != null || filter.keyword() != null) {
            prefix = "WITH " + matched(filter, issuesOnly) + ", ids AS (SELECT DISTINCT event_id FROM matched) ";
            count = "SELECT count() FROM ids";
            where += " AND event_id IN (SELECT event_id FROM ids)";
        }
        return prefix + "SELECT (" + count + ") AS total, "
                + "(SELECT groupArray(tuple(toString(event_id),toUnixTimestamp64Milli(event_time),app_version,"
                + "version_code,device_model,manufacturer,sdk_int,scene,dump_reason,process_name,anonymous_device_id)) "
                + "FROM (SELECT event_id,event_time,app_version,version_code,device_model,manufacturer,sdk_int,"
                + "scene,dump_reason,process_name,anonymous_device_id FROM apm_memory_report FINAL WHERE " + where
                + " ORDER BY event_time DESC,event_id ASC LIMIT "
                + size + " OFFSET " + offset + ")) AS items FORMAT JSONEachRow";
    }

    /** 先 FINAL 还原完整逻辑报告，匹配后按事件与 signature 保留首条匹配路径。 */
    private static String matched(MemoryLeakQueryFilter filter, boolean issuesOnly) {
        // 路径查询与全量报告查询共用相同的应用、时间和维度条件。
        String where = scalarWhere(filter);
        String pathPredicate = "signature!='' AND notEmpty(JSONExtractArrayRaw(path,'path'))";
        if (issuesOnly) pathPredicate += " AND JSONExtractString(path,'leakReason') IN " + TRACKED_REASONS;
        if (filter.signature()!=null) pathPredicate += " AND signature='"+escape(filter.signature())+"'";
        if (filter.keyword()!=null) {
            // position 是大小写敏感的字面匹配，百分号、下划线与反斜线没有通配符含义。
            String keyword="'"+escape(filter.keyword())+"'";
            pathPredicate += " AND (position(signature,"+keyword+")>0 OR position(JSONExtractString(path,'gcRoot'),"+keyword+")>0"
                    + " OR position(JSONExtractString(path,'leakReason'),"+keyword+")>0"
                    + " OR arrayExists(node -> position(JSONExtractString(node,'reference'),"+keyword+")>0"
                    + " OR position(JSONExtractString(node,'referenceType'),"+keyword+")>0"
                    + " OR position(JSONExtractString(node,'declaredClass'),"+keyword+")>0,JSONExtractArrayRaw(path,'path')))";
        }
        return "expanded AS (SELECT event_id,event_time,anonymous_device_id,app_version,entry.1 AS path,entry.2 AS path_index,"
                + "JSONExtractString(entry.1,'signature') AS signature FROM apm_memory_report FINAL "
                + "ARRAY JOIN arrayZip(JSONExtractArrayRaw(gc_paths_json),arrayEnumerate(JSONExtractArrayRaw(gc_paths_json))) AS entry "
                + "WHERE " + where + "), matched AS (SELECT event_id,event_time,anonymous_device_id,app_version,signature,"
                + "argMin(path,path_index) AS matched_path FROM expanded WHERE " + pathPredicate
                + " GROUP BY event_id,event_time,anonymous_device_id,app_version,signature)";
    }
    /** 构造仅依赖标量列的应用、时间与维度筛选。 */
    private static String scalarWhere(MemoryLeakQueryFilter filter) {
        // 固定列名与转义后的字面值共同构造数据库过滤条件。
        StringBuilder where = new StringBuilder("app_id='").append(filter.appId()).append("' AND event_time>=")
                .append(time(filter.from())).append(" AND event_time<").append(time(filter.to()));
        exact(where,MemoryDimensionSql.normalized("app_version"),filter.appVersion());
        exact(where,MemoryDimensionSql.normalized("device_model"),filter.deviceModel());
        exact(where,MemoryDimensionSql.normalized("process_name"),filter.processName());
        exact(where,"scene",filter.scene());
        exact(where,"manufacturer",filter.manufacturer()); exact(where,"dump_reason",filter.dumpReason());
        exact(where,"anonymous_device_id",filter.anonymousDeviceId());
        if (filter.sdkInt()!=null) where.append(" AND sdk_int=").append(filter.sdkInt());
        return where.toString();
    }
    /** 固定维度的字面过滤。 */
    private static void exact(StringBuilder where,String column,String value) {
        if (value!=null) where.append(" AND ").append(column).append("='").append(escape(value)).append("'");
    }
    /** 保留默认绝对时间窗的纳秒边界。 */
    private static String time(Instant value) {
        return "toDateTime64('"+DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSSSSS").withZone(ZoneOffset.UTC).format(value)+"',9,'UTC')";
    }
    /** ClickHouse 字符串字面量转义，禁止把关键词解释为模式。 */
    private static String escape(String value) { return value.replace("\\","\\\\").replace("'","\\'"); }
}
