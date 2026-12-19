package com.shanshui.apmserver.jank.internal.persistence;

import com.shanshui.apmserver.jank.api.JankAnalysis;
import com.shanshui.apmserver.jank.api.JankPayload;
import com.shanshui.apmserver.jank.internal.application.JankFingerprintService;
import com.shanshui.apmserver.platform.api.*;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

import java.time.*;
import java.util.*;

/** 离线运行，已复核的非空摘要本身就是持久断点，重启从剩余空行恢复。 */
public record JankBackfill(ClickHouseHttpClient client) {
    /** 只记录批次计数，不记录事件、方法或异常正文。 */
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(JankBackfill.class);
    /** 批量证据查询硬上限。 */
    private static final QueryBudget LIMIT = new QueryBudget(30000, 10000000, 4L << 30, 1L << 30, 32 << 20);
    /** 使用已有指纹算法。 */
    private static final JankFingerprintService SERVICE = new JankFingerprintService();
    /** 解析离线证据。 */
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 参数为 check 或 offline、应用 UUID、起止 UTC 时间、批大小。写入前须停写并备份。 */
    public static void main(String[] args) {
        if (args.length != 5 || !Set.of("check", "offline").contains(args[0])) {
            throw new IllegalArgumentException("需要 check/offline、应用、起止时间和批大小");
        }
        // 不允许缺省库。
        var config = new ClickHouseProperties();
        config.setUrl(Objects.requireNonNull(System.getenv("JANK_CH_URL")));
        config.setDatabase(Objects.requireNonNull(System.getenv("JANK_CH_DATABASE")));
        config.setUsername(Objects.requireNonNull(System.getenv("JANK_CH_USER")));
        config.setPassword(Objects.requireNonNull(System.getenv("JANK_CH_PASSWORD")));
        new JankBackfill(new ClickHouseHttpClient(config)).run(UUID.fromString(args[1]), Instant.parse(args[2]),
                Instant.parse(args[3]), Integer.parseInt(args[4]), args[0].equals("offline"));
    }

    /** 按 UTC 日拆分，保证单次更新不会跨月分区。 */
    public int run(UUID app, Instant from, Instant to, int size, boolean write) {
        if (!from.isBefore(to) || to.isAfter(from.plus(Duration.ofDays(31))) || size < 1 || size > 100) {
            throw new IllegalArgumentException("窗口须在 31 天内，批大小为 1 至 100");
        }
        if (from.getNano() % 1_000_000 != 0 || to.getNano() % 1_000_000 != 0) {
            throw new IllegalArgumentException("窗口边界需对齐毫秒");
        }
        // 可处理总数。
        int total = 0;
        try {
            while (from.isBefore(to)) {
                // 取次日零点与结束时间的较早者。
                Instant end = from.truncatedTo(java.time.temporal.ChronoUnit.DAYS).plus(Duration.ofDays(1));
                if (end.isAfter(to)) end = to;
                total += scan(app, from.toEpochMilli(), end.toEpochMilli(), size, write);
                from = end;
            }
            LOG.info("卡顿摘要完成 写入模式={} 可处理={}", write, total);
            return total;
        } catch (RuntimeException failure) {
            LOG.error("卡顿摘要中断 类型={}，检查在途变更后重跑", failure.getClass().getSimpleName());
            throw new IllegalStateException("卡顿摘要中断，请核查在途变更");
        }
    }

    /** 稳定键分页，校验详情版本和采样正文后才允许生成更新。 */
    private int scan(UUID app, long from, long to, int size, boolean write) {
        // 仅拼接已解析的数字、UUID 与十六进制键。
        String scope = "app_id='" + app + "' AND event_time>=fromUnixTimestamp64Milli(" + from
                + ") AND event_time<fromUnixTimestamp64Milli(" + to + ")";
        // 任何已填值都不覆盖。
        String empty = " AND summary='' AND summary_source='missing'";
        // 本轮扫描位置。
        String after = "";
        // 可处理计数。
        int total = 0;
        while (true) {
            // 单批耗时起点。
            long start = System.nanoTime();
            // 用有界事实键限制详情读取。
            String sql = "WITH batch AS (SELECT *,hex(event_id) AS eid,toUnixTimestamp64Milli(event_time) AS ms,"
                    + "toUnixTimestamp64Milli(received_time) AS rev,event_time<=now64(3)-INTERVAL 30 DAY AS expired "
                    + "FROM apm_jank_event FINAL WHERE " + scope + empty + after
                    + " ORDER BY event_time,event_id LIMIT " + size + ") "
                    + "SELECT b.*,d.stack_dictionary_json AS dict,d.samples_json AS slices,d.call_tree_json AS tree "
                    + "FROM batch b LEFT JOIN (SELECT * FROM apm_jank_detail FINAL WHERE " + scope
                    + " AND (event_id,event_time) IN (SELECT event_id,event_time FROM batch)) d "
                    + "USING (app_id,event_id,event_time,received_time,fingerprint,fingerprint_version) "
                    + "ORDER BY b.event_time,b.event_id FORMAT JSONEachRow";
            // 限制解码规模。
            var rows = client.decodeJsonEachRow(client.executeQuery(sql, LIMIT), JSON);
            if (rows.isEmpty()) return total;
            // 更新条件与预期值。
            var changes = new LinkedHashMap<String, JankFingerprintService.Identity>();
            // 分类跳过计数。
            int expired = 0, missing = 0, mismatch = 0;
            for (var row : rows) {
                // 唯一事件键及接收版本。
                String key = "(event_time=fromUnixTimestamp64Milli(" + row.path("ms").asLong()
                        + ") AND event_id=unhex('" + row.path("eid").asText() + "') AND received_time=fromUnixTimestamp64Milli("
                        + row.path("rev").asLong() + ")";
                after = " AND (event_time,event_id)>(fromUnixTimestamp64Milli(" + row.path("ms").asLong()
                        + "),unhex('" + row.path("eid").asText() + "'))";
                if (row.path("expired").asInt() != 0) { expired++; continue; }
                if (row.path("dict").asText().isBlank() || row.path("jank_payload_json").asText().isBlank()
                        || row.path("jank_analysis_json").asText().isBlank()) { missing++; continue; }
                // 从原始事实复算，拒绝同键但不同证据的详情。
                var payload = JSON.readValue(row.path("jank_payload_json").asText(), JankPayload.class);
                // 原始采样时间片和树。
                var analysis = JSON.readValue(row.path("jank_analysis_json").asText(), JankAnalysis.class);
                // 与线上接收共用同一算法。
                var id = SERVICE.identify(app, row.path("package_name").asText(), payload, analysis);
                if (!SERVICE.version().equals(row.path("fingerprint_version").asText())
                        || !id.fingerprint().equals(row.path("fingerprint").asText())
                        || !JSON.readTree(row.path("dict").asText()).equals(JSON.valueToTree(payload.stackDictionary()))
                        || !JSON.readTree(row.path("slices").asText()).equals(JSON.readTree(JSON.writeValueAsString(analysis.sampleSlices())))
                        || !JSON.readTree(row.path("tree").asText()).equals(JSON.readTree(JSON.writeValueAsString(analysis.callTree())))) {
                    mismatch++;
                    continue;
                }
                if (id.summary() == null) { missing++; continue; }
                changes.put(key + " AND fingerprint='" + id.fingerprint() + "' AND fingerprint_version='jank-v1')", id);
            }
            if (write && !changes.isEmpty()) apply(scope, empty, changes);
            total += changes.size();
            LOG.info("卡顿摘要批次 可处理={} 过期={} 缺失={} 不符={} 耗时毫秒={}",
                    changes.size(), expired, missing, mismatch, (System.nanoTime() - start) / 1000000);
            if (rows.size() < size) return total;
        }
    }

    /** 串行等待 mutation，复核命中行及两列，禁止刷新 received_time。 */
    private void apply(String scope, String empty, Map<String, JankFingerprintService.Identity> changes) {
        if (!client.execute("SELECT 1 FROM system.mutations WHERE database=currentDatabase() "
                + "AND table='apm_jank_event' AND NOT is_done LIMIT 1").isBlank()) {
            throw new IllegalStateException("存在在途变更");
        }
        // 仅使用白名单方法名与固定枚举。
        var methods = new StringJoiner(",", "multiIf(", ",summary)");
        // 来源选择与方法使用完全相同的键。
        var sources = new StringJoiner(",", "multiIf(", ",summary_source)");
        changes.forEach((key, id) -> {
            methods.add(key + ",'" + id.summary() + "'");
            sources.add(key + ",'" + id.summarySource() + "'");
        });
        // 限定版本，防止误改同一事件的其他物理记录。
        String where = " WHERE " + scope + " AND (" + String.join(" OR ", changes.keySet()) + ")";
        client.execute("ALTER TABLE apm_jank_event UPDATE summary=" + methods + ",summary_source=" + sources
                + where + empty + " AND event_time>now64(3)-INTERVAL 30 DAY SETTINGS mutations_sync=1");
        if (Integer.parseInt(client.executeQuery("SELECT count() FROM apm_jank_event FINAL" + where
                + " AND summary=" + methods + " AND summary_source=" + sources, LIMIT).trim()) != changes.size()) {
            throw new IllegalStateException("回填复核失败");
        }
    }
}
