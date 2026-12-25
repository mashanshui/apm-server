package com.shanshui.apmserver.issuetracking.api;

import com.shanshui.apmserver.platform.api.ClickHouseHttpClient;
import com.shanshui.apmserver.platform.api.ClickHouseHttpClient.ExternalTable;
import com.shanshui.apmserver.platform.api.QueryBudget;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

/** 详情和对比页共用同一份事件判定及聚合表达式。 */
@Component
@ConditionalOnProperty(name = "apm.storage.mode", havingValue = "clickhouse")
public record FixVerificationQuery(ClickHouseHttpClient client, ObjectMapper mapper) {
    /** 不输出指纹、样本及构建内容。 */
    private static final Logger LOG = LoggerFactory.getLogger(FixVerificationQuery.class);
    /** 限制小批量额外扫描。 */
    private static final QueryBudget LIMIT = new QueryBudget(5000, 5000000, 536870912, 268435456, 1048576);

    /** 从 events 读取正式目标事件，先按证据等级聚合，再保留最高等级与全组忽略数。 */
    public static final String EVALUATION = """
            SELECT module,fv,fp,multiIf(priority=2,'REOCCURRED',priority=1,'NEEDS_VERIFICATION','NO_REOCCURRENCE') AS fixStatus,
                   fixReasons,fixMatches,fixDevices,fixFirst,fixLast,fixSample,
                   sum(older) OVER (PARTITION BY module,fv,fp) AS fixIgnored
            FROM (
                SELECT module,fv,fp,priority,arraySort(groupUniqArrayIf(reason,priority>0)) AS fixReasons,
                       countIf(matched) AS fixMatches,uniqExactIf(dev,matched) AS fixDevices,
                       minIf(ms,matched) AS fixFirst,maxIf(ms,matched) AS fixLast,
                       argMaxIf(tuple(event_id,app_version,version_code,build_id),(ms,event_id),matched) AS fixSample,
                       countIf(reason='OLD_BUILD') AS older
                FROM (
                    SELECT module,fv,fp,ms,event_id,app_version,version_code,build_id,dev,
                           multiIf(fixed_code=0,'MISSING_FIX_VERSION_CODE',
                                   version_code<=0,'INVALID_EVENT_VERSION_CODE',
                                   version_code<fixed_code,'OLD_BUILD',
                                   ms<resolved_ms,if(version_code>fixed_code OR (fixed_build!='' AND build_id=fixed_build),
                                                     'OCCURRED_BEFORE_RESOLVED','OLD_BUILD'),
                                   version_code>fixed_code,'HIGHER_VERSION_CODE',
                                   fixed_build='','MATCHED_FIX_VERSION_CODE',
                                   build_id=fixed_build,'MATCHED_FIX_BUILD','DIFFERENT_BUILD_SAME_VERSION_CODE') AS reason,
                           multiIf(reason='OLD_BUILD',0,reason IN ('HIGHER_VERSION_CODE','MATCHED_FIX_VERSION_CODE',
                                   'MATCHED_FIX_BUILD'),2,1) AS priority,
                           priority>0 AND (fixed_code!=0 OR ms>=resolved_ms) AS matched
                    FROM events INNER JOIN _resolved_anchors USING(module,fv,fp) WHERE inT AND formal
                ) GROUP BY module,fv,fp,priority
            ) QUALIFY row_number() OVER (PARTITION BY module,fv,fp ORDER BY priority DESC)=1
            """;

    /** 构建号允许反斜线，TSV 必须转义。时间向上取整，避免把同毫秒内较早的事件当成再现。 */
    public static ExternalTable table(Collection<ResolvedIssueAnchor> anchors) {
        // V25 禁止控制字符，缺失版本和构建分别编码为零和空串。
        var body = new StringBuilder();
        for (var anchor : anchors) {
            body.append(anchor.module()).append('\t').append(anchor.fingerprintVersion()).append('\t')
                    .append(anchor.fingerprint()).append('\t').append(Objects.requireNonNullElse(anchor.fixedVersionCode(), 0L))
                    .append('\t').append(Objects.toString(anchor.fixedBuildId(), "").replace("\\", "\\\\"))
                    .append('\t').append(anchor.resolvedAt().plusNanos(999999).toEpochMilli()).append('\n');
        }
        return new ExternalTable("_resolved_anchors",
                "module String, fv String, fp String, fixed_code Int64, fixed_build String, resolved_ms Int64",
                "TabSeparated", body.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** 转换单组统计，不对外暴露设备标识。 */
    public static FixVerification decode(JsonNode row, Instant from, Instant to) {
        // 没有命中时 ClickHouse 返回的默认元组不代表真实上报。
        long count = row.required("fixMatches").asLong();
        // 最新样本与最后发生时间来自同一批证据。
        var last = count == 0 ? null : Instant.ofEpochMilli(row.required("fixLast").asLong());
        var sample = row.required("fixSample");
        return new FixVerification(FixVerificationStatus.valueOf(row.required("fixStatus").asString()),
                row.required("fixReasons").valueStream().map(JsonNode::asString).toList(), count,
                row.required("fixDevices").asLong(), row.required("fixIgnored").asLong(),
                count == 0 ? null : Instant.ofEpochMilli(row.required("fixFirst").asLong()), last,
                count == 0 ? null : new FixVerificationSample(sample.get(0).asString(), sample.get(1).asString(),
                        sample.get(2).asLong(), sample.get(3).asString(), last), from, to);
    }

    /** 一次仅核验当前页，详情不限定版本名。 */
    public Map<TrackedIssueKey, FixVerification> evaluate(UUID app, List<ResolvedIssueAnchor> anchors,
                                                           String target, Instant from, Instant to) {
        if (anchors.isEmpty()) return Map.of();
        if (anchors.size() > 20) throw new IllegalArgumentException("单页核验最多二十组");
        try {
            // 模块按需拼接，应用和时间下推到每张表。
            String scope = "app_id='" + app + "' AND event_time>=fromUnixTimestamp64Milli(" + from.toEpochMilli()
                    + ") AND event_time<fromUnixTimestamp64Milli(" + to.toEpochMilli() + ")";
            // 版本名独立编码，状态表没有版本列。
            String version = target == null ? "" : " AND app_version=unhex('"
                    + HexFormat.of().formatHex(target.getBytes(StandardCharsets.UTF_8)) + "')";
            // 两个模块合并后按完整键关联。
            var sources = new StringJoiner(" UNION ALL ");
            if (anchors.stream().anyMatch(a -> a.module().equals("jvm"))) sources.add("""
                    SELECT 'jvm' AS module,fingerprint_version AS fv,fingerprint AS fp,toUnixTimestamp64Milli(event_time) AS ms,
                           event_id,app_version,version_code,build_id,anonymous_device_id AS dev,1 AS formal,1 AS inT
                    FROM (SELECT * FROM apm_crash_fact FINAL WHERE @scope@version AND event_type='crash'
                          AND crash_fatal=1 AND crash_kind='jvm') f
                    INNER JOIN (SELECT app_id,event_id,event_time,build_id,fingerprint,fingerprint_version
                          FROM apm_crash_state FINAL WHERE @scope AND grouping_kind='resolved'
                          AND symbolication_status='symbolicated' AND fingerprint_version='resolved-v1'
                          AND fingerprint IN (SELECT fp FROM _resolved_anchors WHERE module='jvm')) s
                    USING(app_id,event_id,build_id,event_time)
                    """);
            if (anchors.stream().anyMatch(a -> a.module().equals("anr"))) sources.add("""
                    SELECT 'anr' AS module,if(p='',fingerprint_version,v) AS fv,if(p='',fingerprint,p) AS fp,
                           toUnixTimestamp64Milli(event_time) AS ms,event_id,app_version,version_code,build_id,
                           anonymous_device_id AS dev,fv='anr-v1' AS formal,1 AS inT
                    FROM (SELECT * FROM apm_anr_events FINAL WHERE @scope@version) a
                    LEFT JOIN (SELECT app_id,event_id,fingerprint AS p,fingerprint_version AS v
                               FROM apm_anr_symbolication FINAL WHERE @scope AND section='main') s USING(app_id,event_id)
                    WHERE fp IN (SELECT fp FROM _resolved_anchors WHERE module='anr')
                    """);
            // 外部表不拼入 SQL。
            String sql = "WITH events AS (" + sources.toString().replace("@scope", scope).replace("@version", version)
                    + ") " + EVALUATION + " SETTINGS max_threads=1,output_format_json_quote_64bit_integers=0 FORMAT JSONEachRow";
            // 只有成功查询后才为没有事件的键补齐空结果。
            var response = client.executeQuery(sql, LIMIT, List.of(table(anchors)));
            var result = new HashMap<TrackedIssueKey, FixVerification>();
            for (String line : response.lines().toList()) {
                // 每行已是一个正式问题。
                var row = mapper.readTree(line);
                result.put(new TrackedIssueKey(row.required("module").asString(), row.required("fv").asString(),
                        row.required("fp").asString()), decode(row, from, to));
            }
            for (var anchor : anchors) {
                // 缺版本码即使无上报也需要核实。
                boolean missing = anchor.fixedVersionCode() == null;
                result.putIfAbsent(anchor.key(), new FixVerification(missing ? FixVerificationStatus.NEEDS_VERIFICATION
                        : FixVerificationStatus.NO_REOCCURRENCE, missing ? List.of("MISSING_FIX_VERSION_CODE") : List.of(),
                        0, 0, 0, null, null, null, from, to));
            }
            LOG.info("修复核验成功 appId={} 组数={} 限定版本={}", app, anchors.size(), target != null);
            return result;
        } catch (RuntimeException failure) {
            LOG.warn("修复核验失败 appId={} 组数={} 类型={}", app, anchors.size(), failure.getClass().getSimpleName());
            throw failure;
        }
    }
}
