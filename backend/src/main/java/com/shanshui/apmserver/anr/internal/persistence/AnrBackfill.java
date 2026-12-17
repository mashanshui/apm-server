package com.shanshui.apmserver.anr.internal.persistence;

import com.shanshui.apmserver.anr.api.AnrJavaView;
import com.shanshui.apmserver.anr.api.AnrPayload;
import com.shanshui.apmserver.anr.internal.domain.AnrEvent;
import com.shanshui.apmserver.anr.internal.domain.AnrGroup;
import com.shanshui.apmserver.platform.api.*;
import com.shanshui.apmserver.telemetry.api.EventMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** 仅在备份、暂停写入及发布后运行 backfillAnr --args="offline 起始分区 结束分区"（含两端）。 */
public final class AnrBackfill {
    /** 仅记录进度与资源。 */
    private static final Logger LOG = LoggerFactory.getLogger(AnrBackfill.class);
    /** 每次读取和写入的硬上限。 */
    private static final int BYTES = 16 * 1024 * 1024;
    /** 维护操作仍受资源上限保护。 */
    private static final QueryBudget BUDGET = new QueryBudget(30000, 10000000, 4L << 30, 1L << 30, BYTES);
    /** 独立数据库连接。 */
    private final ClickHouseHttpClient client;
    /** 原始 JSON 字符串只解析，不重新编码其内容。 */
    private final JsonMapper mapper = JsonMapper.builder().build();

    /** 绑定已停写的目标库。 */
    public AnrBackfill(ClickHouseHttpClient client) {
        this.client = client;
    }

    /** 从显式环境变量取得连接，拒绝默认目标。 */
    public static void main(String[] args) {
        if (args.length != 3 || !"offline".equals(args[0])) throw new IllegalArgumentException("需确认停写并指定分区范围");
        // 专用维护连接。
        var config = new ClickHouseProperties();
        config.setUrl(Objects.requireNonNull(System.getenv("ANR_CH_URL")));
        config.setDatabase(Objects.requireNonNull(System.getenv("ANR_CH_DATABASE")));
        config.setUsername(Objects.requireNonNull(System.getenv("ANR_CH_USER")));
        config.setPassword(Objects.requireNonNull(System.getenv("ANR_CH_PASSWORD")));
        new AnrBackfill(new ClickHouseHttpClient(config)).run(Integer.parseInt(args[1]), Integer.parseInt(args[2]));
    }

    /** 每次从当前事实重建，不复用上次中断遗留的数据。 */
    public void run(int start, int end) {
        if (start < 0 || end > 31 || start > end) throw new IllegalArgumentException("分区范围无效");
        for (int part = start; part <= end; part++) {
            try {
                // 两表都核验后才开始替换。分区之间允许中断。
                var tables = List.of("apm_anr_events", "apm_anr_symbolication");
                for (String table : tables) {
                    client.execute("CREATE TABLE IF NOT EXISTS " + table + "_stage AS " + table);
                    client.execute("ALTER TABLE " + table + "_stage DROP PARTITION " + part);
                    scan(table, part, true, true, 0);
                }
                // 用数据库时钟排除复制期间自然过期的行。
                long cutoff = Long.parseLong(client.execute("SELECT toUnixTimestamp(now() - INTERVAL 30 DAY)").trim());
                for (String table : tables) verify(table, part, cutoff, true);
                for (String table : tables) {
                    if (!client.execute("SELECT 1 FROM " + table + "_stage WHERE _partition_id='" + part + "' LIMIT 1").isBlank()) {
                        client.execute("ALTER TABLE " + table + " REPLACE PARTITION " + part + " FROM " + table + "_stage");
                        verify(table, part, cutoff, false);
                    }
                }
                LOG.info("ANR 补算完成 partition={} cutoff={}", part, cutoff);
            } catch (RuntimeException failure) {
                LOG.error("ANR 补算中断，请保持停写并从分区 {} 重试，类型={}", part, failure.getClass().getSimpleName());
                throw new IllegalStateException("ANR 补算失败，禁止恢复写入");
            }
        }
    }

    /** 对同一排序下的完整列逐行计算摘要，覆盖键、原文、设备、版本及预期派生值。 */
    private void verify(String table, int part, long cutoff, boolean beforeSwitch) {
        if (!MessageDigest.isEqual(scan(table, part, false, beforeSwitch, cutoff), scan(table + "_stage", part, false, false, cutoff))) {
            throw new IllegalStateException("分区数据不一致");
        }
        if (table.equals("apm_anr_events")) {
            // 独立检查设备去重数。
            String sql = "SELECT uniqExact(anonymous_device_id) FROM %s FINAL WHERE _partition_id='" + part
                    + "' AND event_time >= toDateTime(" + cutoff + ") SETTINGS optimize_move_to_prewhere_if_final=0";
            if (!client.executeQuery(sql.formatted(table), BUDGET).equals(client.executeQuery(sql.formatted(table + "_stage"), BUDGET))) {
                throw new IllegalStateException("设备数不一致");
            }
        }
    }

    /** 键集分页，仅在复制阶段写入。排序键按十六进制编码避免将事件原文拼入 SQL。 */
    private byte[] scan(String table, int part, boolean copy, boolean derive, long cutoff) {
        // 每张表按身份稳定排序。
        boolean facts = table.startsWith("apm_anr_events");
        // 使用固定长度应用和分隔符隔离可变字段。
        String key = "concat(hex(app_id), ':', hex(event_id)" + (facts ? "" : ", ':', hex(section)") + ")";
        // 上一批结束位置。
        String after = "";
        // 全分区流式校验。
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
        while (true) {
            // 批次耗时。
            long started = System.nanoTime();
            // 每批最多 16 行，响应同时受字节限制。
            String sql = "SELECT *, " + key + " AS resume_key FROM " + table + " FINAL WHERE _partition_id='" + part
                    + "' AND event_time >= toDateTime(" + cutoff + ") AND resume_key > '" + after
                    + "' ORDER BY resume_key LIMIT 16 SETTINGS optimize_move_to_prewhere_if_final=0 FORMAT JSONEachRow";
            // 原始 UInt64 按字符串传输，避免精度丢失。
            var rows = client.decodeJsonEachRow(client.executeQuery(sql, BUDGET), mapper);
            if (rows.isEmpty()) return digest.digest();
            // 输出按数据库原列顺序编码。
            var body = new StringBuilder();
            for (var node : rows) {
                // 保持原始字段和 JSON 文本。
                Map<String, Object> row = new LinkedHashMap<>();
                node.properties().forEach(e -> row.put(e.getKey(), e.getValue().asText()));
                after = (String) row.remove("resume_key");
                if (!after.matches("[0-9A-F:]+")) throw new IllegalStateException("非法续传位置");
                if (derive) project(row, facts);
                body.append(mapper.writeValueAsString(row)).append('\n');
            }
            // 一次只保留一批。
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            if (bytes.length > BYTES) throw new IllegalStateException("补算批次超限");
            digest.update(bytes);
            if (copy) {
                client.execute("INSERT INTO " + table + "_stage SETTINGS insert_deduplicate=0 FORMAT JSONEachRow", body.toString());
                LOG.info("ANR 暂存 table={} partition={} rows={} bytes={} ms={}", table, part, rows.size(),
                        bytes.length, (System.nanoTime() - started) / 1000000);
            }
        }
    }

    /** 完全复用在线算法，不调用还原和设备摘要服务。 */
    private void project(Map<String, Object> row, boolean facts) {
        // 原始应用身份。
        UUID app = UUID.fromString((String) row.get("app_id"));
        if (facts) {
            // 读取原始元数据与主线程正文。
            var metadata = mapper.readValue((String) row.get("metadata_json"), EventMetadata.class);
            // 已脱敏的原始现场。
            var payload = mapper.readValue((String) row.get("payload_json"), AnrPayload.class);
            if (!app.equals(metadata.appId()) || !metadata.eventId().equals(row.get("event_id"))) {
                throw new IllegalStateException("原始身份不一致");
            }
            row.put("build_id", Objects.toString(metadata.buildId(), ""));
            row.put("os_version", Objects.toString(metadata.osVersion(), ""));
            new AnrEvent(metadata, payload).baseGroup().project(row);
        } else {
            // 无可信结果时清空所有正式列。
            var view = mapper.readValue((String) row.get("view_json"), AnrJavaView.class);
            AnrGroup.restored(app, (String) row.get("section"), view).orElse(new AnrGroup("", "", "")).project(row);
        }
    }
}
