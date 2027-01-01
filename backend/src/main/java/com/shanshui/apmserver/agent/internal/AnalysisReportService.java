package com.shanshui.apmserver.agent.internal;

import com.shanshui.apmserver.crash.api.CrashAnalysisSnapshot;
import com.shanshui.apmserver.crash.api.CrashQueries;
import com.shanshui.apmserver.identity.api.AppAccessControl;
import com.shanshui.apmserver.identity.api.AuthenticatedQueryToken;
import com.shanshui.apmserver.platform.api.QueryValidationException;
import jakarta.validation.Validator;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

/** 实时取证，持久化不可变主分析报告及挂接的本地修复记录。 */
@Service
public class AnalysisReportService {
    /** 单条追加修复记录的最大正文字节数（256 KiB）。 */
    private static final int MAX_REPAIR_RESULT_BYTES = 262144;
    /** 单份主分析报告允许挂接的最大修复记录条数。 */
    private static final int MAX_REPAIRS_PER_REPORT = 20;

    /** 应用成员权限。 */
    private final AppAccessControl access;
    /** 已发布事件。 */
    private final CrashQueries crashes;
    /** 报告与修复记录存储。 */
    private final JdbcTemplate jdbc;
    /** 平台 JSON 编解码器。 */
    private final ObjectMapper mapper;
    /** 嵌套字段验证。 */
    private final Validator validator;
    /** 单个分区上限。 */
    private final int limit;

    /** 注入只读事件查询与报告存储依赖。 */
    public AnalysisReportService(AppAccessControl access, CrashQueries crashes, JdbcTemplate jdbc,
            ObjectMapper mapper, Validator validator, @Value("${apm.agent.analysis.max-evidence-bytes:1048576}") int limit) {
        this.access = access;
        this.crashes = crashes;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.validator = validator;
        if (limit < 1 || limit > 1048576) throw new IllegalArgumentException("证据上限无效");
        this.limit = limit;
    }

    /** 应用和事件双重核对，阻止非 JVM fatal 的读取和提交。 */
    private CrashAnalysisSnapshot snapshot(UUID appId, String eventId) {
        // 只读当前发布状态，不重新还原。
        var snapshot = crashes.analysisSnapshot(appId, eventId);
        if (snapshot == null || !appId.equals(snapshot.detail().appId()) || !eventId.equals(snapshot.detail().eventId()))
            throw new QueryValidationException("EVENT_NOT_FOUND", "事件不存在", 404);
        // 主栈是新分析的必需材料。
        var detail = snapshot.detail();
        if (!"jvm".equals(detail.crashKind()) || !detail.fatal() || detail.stack() == null)
            throw new QueryValidationException("UNSUPPORTED_ANALYSIS_EVENT", "仅支持 JVM fatal Crash", 400);
        return snapshot;
    }

    /** 仅选择所需分区，逐个字符串脱敏，避免破坏 JSON 结构。 */
    public String evidence(UUID appId, String eventId, String section) {
        if (section != null && !Set.of("logcat", "threads", "memory", "fd", "process").contains(section))
            throw new QueryValidationException("INVALID_PARAMETER", "未知诊断分区", 400);
        // 主证据和诊断独立传输。
        var snapshot = snapshot(appId, eventId);
        String text;
        if (section == null) {
            text = AnalysisEvidence.create(mapper, UUID.randomUUID(), snapshot);
        } else {
            // 诊断可能未采集。
            var diagnostics = snapshot.detail().diagnostics();
            Object part = diagnostics == null ? null : switch (section) {
                case "logcat" -> diagnostics.logcat();
                case "threads" -> diagnostics.otherThreads();
                case "memory" -> diagnostics.memory();
                case "fd" -> diagnostics.openFiles();
                default -> diagnostics.process();
            };
            if (part == null) throw new QueryValidationException("SECTION_UNAVAILABLE", "没有此诊断分区", 404);
            text = mapper.writeValueAsString(Map.of("appId", appId, "eventId", eventId, "section", section,
                    "content", redact(mapper.convertValue(part, Object.class))));
        }
        checkSize(text, limit, "EVIDENCE_TOO_LARGE");
        LoggerFactory.getLogger(getClass()).info("应用 {} 已读取分析证据 {}", appId, section == null ? "stack" : section);
        return text;
    }

    /** 只处理序列化生成的可变树，不改动原始事件。 */
    private Object redact(Object value) {
        if (value instanceof String text) return AnalysisEvidence.redact(text);
        if (value instanceof Map<?, ?> map) {
            // 仅保留公开响应的字段。
            Map<String, Object> clean = new LinkedHashMap<>();
            map.forEach((key, item) -> clean.put(key.toString(), redact(item)));
            return clean;
        }
        if (value instanceof List<?> list) return list.stream().map(this::redact).toList();
        return value;
    }

    /** 同时约束线上字节和 PostgreSQL 规范化结果。 */
    private void checkSize(String text, int max, String code) {
        try {
            if (text.getBytes(StandardCharsets.UTF_8).length > max ||
                    jdbc.queryForObject("SELECT octet_length(?::jsonb::text)", Integer.class, text) > max)
                throw new QueryValidationException(code, "正文超过大小限制", 422);
        } catch (org.springframework.dao.DataIntegrityViolationException invalid) {
            throw new QueryValidationException("INVALID_ANALYSIS_CONTENT", "正文包含不支持的字符", 422);
        }
    }

    /** 插入冲突后重新读取已提交行，避免并发重试产生重复报告。 */
    public AnalysisReportView submit(AuthenticatedQueryToken token, String eventId, AnalysisClientController.Submission input) {
        // 只接受原字节对应的结果。
        String text = input.resultJson();
        if (!AnalysisEvidence.digest(text).equals(input.resultSha256()) || text.indexOf("\\u0000") >= 0)
            throw new QueryValidationException("INVALID_ANALYSIS_RESULT", "结果摘要或编码无效", 400);
        // 保留重传时的原始证据，无需再次生成。
        var existing = find(token.appId(), input.idempotencyKey());
        if (existing.isEmpty()) {
            // 展开字段前拒绝超限正文。
            if (text.getBytes(StandardCharsets.UTF_8).length > 1048576)
                throw new QueryValidationException("RESULT_TOO_LARGE", "报告超限", 422);
            AnalysisResult result;
            try {
                result = mapper.readerFor(AnalysisResult.class).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(text);
            } catch (RuntimeException invalid) {
                throw new QueryValidationException("INVALID_ANALYSIS_RESULT", "报告格式不正确", 400);
            }
            if (result == null || !validator.validate(result).isEmpty() || !eventId.equals(result.eventId()) || !input.evidenceId().equals(result.evidenceId()))
                throw new QueryValidationException("INVALID_ANALYSIS_RESULT", "报告字段或归属无效", 400);
            validateReferences(result);
            checkSize(text, 1048576, "RESULT_TOO_LARGE");
            // 提交时核对归属，允许期间已发布新的还原结果。
            var detail = snapshot(token.appId(), eventId).detail();
            jdbc.update("""
                INSERT INTO crash_analysis_report(report_id,app_id,event_id,fingerprint,token_id,idempotency_key,
                    evidence_id,evidence_sha256,schema_version,conclusion,repair_status,verification_status,result,result_text,result_sha256)
                VALUES (?,?,?,?,?,?,?,?,5,?,?,?,?::jsonb,?,?) ON CONFLICT (app_id,idempotency_key) DO NOTHING
                """, UUID.randomUUID(), token.appId(), eventId, detail.fingerprint(), token.tokenId(), input.idempotencyKey(),
                    input.evidenceId(), input.evidenceSha256(), result.conclusion(), result.repair().status(), result.verification().status(),
                    text, text, input.resultSha256());
            existing = find(token.appId(), input.idempotencyKey());
        }
        // 相同键不能更换事件、原报告或证据摘要。
        var saved = existing.getFirst();
        if (!eventId.equals(saved.eventId()) || !input.resultSha256().equals(saved.resultSha256())
                || !input.evidenceId().equals(saved.evidenceId()) || !input.evidenceSha256().equals(saved.evidenceSha256()))
            throw conflict("ANALYSIS_IDEMPOTENCY_CONFLICT", "重复提交内容不一致");
        LoggerFactory.getLogger(getClass()).info("分析报告已确认 {}", saved.reportId());
        return saved;
    }

    /**
     * 向既有未过期主报告幂等追加本地修复与验证记录，保持主报告正文不可变。
     *
     * @param token 已认证的应用 Agent Token
     * @param eventId 崩溃事件标识
     * @param reportId 目标主报告标识
     * @param input 追加修复记录提交信封
     * @return 已确认的修复记录视图
     */
    @Transactional
    public AnalysisRepairView submitRepair(AuthenticatedQueryToken token, String eventId, UUID reportId,
            AnalysisClientController.RepairSubmission input) {
        // 严格校验原文摘要与非法空字符编码。
        String text = input.resultJson();
        if (!AnalysisEvidence.digest(text).equals(input.resultSha256()) || text.indexOf("\\u0000") >= 0)
            throw new QueryValidationException("INVALID_ANALYSIS_RESULT", "修复结果摘要或编码无效", 400);
        // 幂等重传快速命中，不受后续过期或条数上限影响。
        var existing = findRepair(token.appId(), input.idempotencyKey());
        if (existing.isEmpty()) {
            if (text.getBytes(StandardCharsets.UTF_8).length > MAX_REPAIR_RESULT_BYTES)
                throw new QueryValidationException("RESULT_TOO_LARGE", "修复记录正文超限", 422);
            AnalysisRepairResult result;
            try {
                result = mapper.readerFor(AnalysisRepairResult.class)
                        .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(text);
            } catch (RuntimeException invalid) {
                throw new QueryValidationException("INVALID_ANALYSIS_RESULT", "修复记录格式不正确", 400);
            }
            if (result == null || !validator.validate(result).isEmpty()
                    || !eventId.equals(result.eventId()) || !reportId.equals(result.reportId()))
                throw new QueryValidationException("INVALID_ANALYSIS_RESULT", "修复记录字段或归属无效", 400);
            if ("NOT_REQUESTED".equals(result.repair().status()))
                throw conflict("ANALYSIS_REFERENCE_INVALID", "追加修复状态不能为未请求");
            validateExecution(result.schemaVersion(), result.execution());
            validateRepairAndVerification(result.repair(), result.verification());
            checkSize(text, MAX_REPAIR_RESULT_BYTES, "RESULT_TOO_LARGE");
            // 锁定同应用同事件的主报告行，串行校验过期状态和单报告 20 条上限。
            List<Boolean> parentStates = jdbc.query("""
                SELECT (content_expired OR created_at < now()-interval '30 days') AS expired
                FROM crash_analysis_report
                WHERE app_id=? AND report_id=? AND event_id=?
                FOR UPDATE
                """, (rs, idx) -> rs.getBoolean(1), token.appId(), reportId, eventId);
            if (parentStates.isEmpty()) {
                LoggerFactory.getLogger(getClass()).warn("追加修复目标主报告不存在 appId={} reportId={}", token.appId(), reportId);
                throw new QueryValidationException("REPORT_NOT_FOUND", "分析报告不存在", 404);
            }
            if (Boolean.TRUE.equals(parentStates.getFirst())) {
                throw conflict("ANALYSIS_REPORT_EXPIRED", "分析报告已过期，无法追加修复记录");
            }
            // 加锁后再检查幂等记录，防止并发提交绕过上限或重复判断。
            existing = findRepair(token.appId(), input.idempotencyKey());
            if (existing.isEmpty()) {
                Integer currentCount = jdbc.queryForObject(
                        "SELECT count(*) FROM crash_analysis_report_repair WHERE app_id=? AND report_id=?",
                        Integer.class, token.appId(), reportId);
                if (currentCount != null && currentCount >= MAX_REPAIRS_PER_REPORT) {
                    throw conflict("ANALYSIS_REPAIR_LIMIT_REACHED", "单份报告挂接修复记录已达上限");
                }
                jdbc.update("""
                    INSERT INTO crash_analysis_report_repair(repair_id,report_id,app_id,event_id,token_id,idempotency_key,
                        schema_version,repair_status,verification_status,result,result_text,result_sha256)
                    VALUES (?,?,?,?,?,?,5,?,?,?::jsonb,?,?) ON CONFLICT (app_id,idempotency_key) DO NOTHING
                    """, UUID.randomUUID(), reportId, token.appId(), eventId, token.tokenId(), input.idempotencyKey(),
                        result.repair().status(), result.verification().status(), text, text, input.resultSha256());
                existing = findRepair(token.appId(), input.idempotencyKey());
            }
        }
        // 相同幂等键不可更换主报告、事件或结果摘要。
        var saved = existing.getFirst();
        if (!reportId.equals(saved.reportId()) || !eventId.equals(saved.eventId())
                || !input.resultSha256().equals(saved.resultSha256()))
            throw conflict("ANALYSIS_IDEMPOTENCY_CONFLICT", "重复提交修复记录内容不一致");
        LoggerFactory.getLogger(getClass()).info("分析修复记录已确认 {} (报告 {})", saved.repairId(), saved.reportId());
        return saved;
    }

    /** 查询主报告时即隐藏过期内容，无需等待清理任务。 */
    private static final String SELECT = """
        SELECT p.report_id,p.app_id,p.event_id,t.name,p.created_at,p.schema_version,p.evidence_id,
            p.evidence_sha256,p.result_sha256,p.conclusion,p.repair_status,p.verification_status,
            (p.content_expired OR p.created_at<now()-interval '30 days') AS expired,
            CASE WHEN ? AND NOT p.content_expired AND p.created_at>=now()-interval '30 days' THEN p.result_text END AS body
        FROM crash_analysis_report p LEFT JOIN app_query_token t ON t.id=p.token_id AND t.app_id=p.app_id
        WHERE p.app_id=?
        """;

    /** 查询挂接修复记录时同步应用 30 天过期掩码。 */
    private static final String SELECT_REPAIR = """
        SELECT r.repair_id,r.report_id,r.app_id,r.event_id,t.name,r.created_at,r.schema_version,
            r.result_sha256,r.repair_status,r.verification_status,
            (r.content_expired OR r.created_at<now()-interval '30 days') AS expired,
            CASE WHEN ? AND NOT r.content_expired AND r.created_at>=now()-interval '30 days' THEN r.result_text END AS body
        FROM crash_analysis_report_repair r LEFT JOIN app_query_token t ON t.id=r.token_id AND t.app_id=r.app_id
        WHERE r.app_id=?
        """;

    /** 仅对未过期的网页主报告读取正文。 */
    private RowMapper<AnalysisReportView> row() {
        return (rs, index) -> new AnalysisReportView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), rs.getTimestamp(5).toInstant(), rs.getInt(6), rs.getObject(7, UUID.class),
                rs.getString(8), rs.getString(9), rs.getString(10), rs.getString(11), rs.getString(12), rs.getBoolean(13),
                rs.getString(14) == null ? null : mapper.readTree(rs.getString(14)), List.of());
    }

    /** 仅对未过期的网页挂接修复记录读取正文。 */
    private RowMapper<AnalysisRepairView> repairRow() {
        return (rs, index) -> new AnalysisRepairView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant(),
                rs.getInt(7), rs.getString(8), rs.getString(9), rs.getString(10), rs.getBoolean(11),
                rs.getString(12) == null ? null : mapper.readTree(rs.getString(12)));
    }

    /** 仅返回主报告幂等对账所需元数据。 */
    private List<AnalysisReportView> find(UUID appId, UUID key) {
        return jdbc.query(SELECT + " AND p.idempotency_key=?", row(), false, appId, key);
    }

    /** 仅返回修复记录幂等对账所需元数据。 */
    private List<AnalysisRepairView> findRepair(UUID appId, UUID key) {
        return jdbc.query(SELECT_REPAIR + " AND r.idempotency_key=?", repairRow(), false, appId, key);
    }

    /**
     * 批量加载当前页主报告挂接的全部修复记录，按报告标识归组且按时间倒序排列，避免 N+1 查询。
     *
     * @param appId 所属应用标识
     * @param reportIds 当前页主报告标识集合
     * @return 按报告标识分组的修复记录映射
     */
    private Map<UUID, List<AnalysisRepairView>> loadRepairsByReportIds(UUID appId, List<UUID> reportIds) {
        if (reportIds.isEmpty()) return Map.of();
        /** 动态占位符列表，数量受分页上限 size<=100 约束。 */
        String placeholders = String.join(",", Collections.nCopies(reportIds.size(), "?"));
        /** 构造参数数组：includeBody + appId + reportIds。 */
        List<Object> params = new ArrayList<>(reportIds.size() + 2);
        params.add(true);
        params.add(appId);
        params.addAll(reportIds);
        List<AnalysisRepairView> repairs = jdbc.query(
                SELECT_REPAIR + " AND r.report_id IN (" + placeholders + ") ORDER BY r.created_at DESC, r.repair_id DESC",
                repairRow(), params.toArray());
        /** 保持 SQL 倒序归组。 */
        Map<UUID, List<AnalysisRepairView>> grouped = new LinkedHashMap<>();
        for (var repair : repairs) {
            grouped.computeIfAbsent(repair.reportId(), ignored -> new ArrayList<>()).add(repair);
        }
        return grouped;
    }

    /** 仅成员可读，按事件索引稳定分页并一次性装配各报告挂接的修复记录。 */
    public List<AnalysisReportView> list(UUID appId, String eventId, Authentication auth, int page, int size) {
        access.requireView(appId, auth);
        if (page < 0 || page > 1000 || size < 1 || size > 100)
            throw new QueryValidationException("INVALID_PARAMETER", "分页越界", 400);
        List<AnalysisReportView> reports = jdbc.query(
                SELECT + " AND p.event_id=? ORDER BY p.created_at DESC,p.report_id DESC LIMIT ? OFFSET ?",
                row(), true, appId, eventId, size, page * size);
        if (reports.isEmpty()) return reports;
        List<UUID> reportIds = reports.stream().map(AnalysisReportView::reportId).toList();
        Map<UUID, List<AnalysisRepairView>> groupedRepairs = loadRepairsByReportIds(appId, reportIds);
        LoggerFactory.getLogger(getClass()).debug("已查询事件分析报告 {} 份，含修复记录 {} 份",
                reports.size(), groupedRepairs.values().stream().mapToInt(List::size).sum());
        return reports.stream()
                .map(report -> report.withRepairs(groupedRepairs.getOrDefault(report.reportId(), List.of())))
                .toList();
    }

    /** 记录安全错误码，不输出报告原文。 */
    private QueryValidationException conflict(String code, String message) {
        LoggerFactory.getLogger(getClass()).warn("分析报告校验失败 {}", code);
        return new QueryValidationException(code, message, 409);
    }

    /** 核对当前版本、来源和引用的一致性。 */
    private void validateReferences(AnalysisResult result) {
        // 唯一允许的主证据片段。
        Set<String> fragments = Set.of("crash-stack");
        for (var candidate : result.candidates()) {
            if (!fragments.containsAll(candidate.evidenceRefs())) throw conflict("ANALYSIS_REFERENCE_INVALID", "证据片段不存在");
        }
        if (("ROOT_CAUSE_CANDIDATE".equals(result.conclusion()) && result.candidates().isEmpty())
                || ("INSUFFICIENT_EVIDENCE".equals(result.conclusion()) && result.unknowns().isEmpty()))
            throw conflict("ANALYSIS_REFERENCE_INVALID", "结论缺少对应候选或未知项");
        for (var source : result.sourceRefs()) {
            // 相对路径白名单不允许目录穿越、Windows 驱动器或 Git 元数据。
            if (source.path().startsWith("/") || source.path().contains("\\") || source.path().contains(":") || source.path().indexOf(0) >= 0
                    || java.util.Arrays.stream(source.path().split("/", -1)).anyMatch(part -> part.isEmpty() || part.equals(".") || part.equals("..") || part.equals(".git"))
                    || source.endLine() < source.startLine() || (long) source.endLine() - source.startLine() >= 200
                    || !validPath(source.path())
                    || source.snippet().getBytes(StandardCharsets.UTF_8).length > 8192
                    || source.snippet().split("\n", -1).length != (long) source.endLine() - source.startLine() + 1
                    || !AnalysisEvidence.digest(source.snippet()).equals(source.snippetSha256()))
                throw conflict("ANALYSIS_REFERENCE_INVALID", "源码引用边界或摘要无效");
        }
        validateExecution(result.schemaVersion(), result.execution());
        validateRepairAndVerification(result.repair(), result.verification());
    }

    /**
     * 校验协议版本与宿主自报执行来源元数据的一致性。
     *
     * @param schemaVersion 正文协议版本
     * @param execution 宿主自报执行来源
     */
    private void validateExecution(int schemaVersion, AnalysisResult.Execution execution) {
        if (schemaVersion != 5
                || ("HOST_REPORTED".equals(execution.metadataSource()) && (execution.host() == null || execution.host().isBlank()))
                || ("UNKNOWN".equals(execution.metadataSource()) && (execution.host() != null || execution.hostVersion() != null))) {
            throw conflict("ANALYSIS_CONFIG_MISMATCH", "实际执行配置不一致");
        }
    }

    /**
     * 校验修改文件白名单、去重与修改/验证状态内部一致性。
     *
     * @param repair 宿主自报修改信息
     * @param verification 宿主自报验证信息
     */
    private void validateRepairAndVerification(AnalysisResult.Repair repair, AnalysisResult.Verification verification) {
        // 修改事实与自报测试分开校验，不能以成功保存报告伪造验证通过。
        for (var file : repair.files()) {
            if (!validPath(file.path())) throw conflict("ANALYSIS_REFERENCE_INVALID", "修改路径无效");
        }
        if (repair.files().stream().map(AnalysisResult.Edit::path).distinct().count() != repair.files().size()
                || (List.of("NOT_REQUESTED", "NOT_APPLICABLE").contains(repair.status()) && !repair.files().isEmpty())
                || (List.of("APPLIED", "PARTIAL").contains(repair.status()) && repair.files().isEmpty())
                || ("NOT_RUN".equals(verification.status()) && (!verification.commands().isEmpty() || verification.reason().isBlank()))
                || ("FAILED".equals(verification.status()) && verification.commands().stream().noneMatch(command -> command.exitCode() != 0))
                || ("PASSED".equals(verification.status()) && (verification.commands().isEmpty() || verification.commands().stream().anyMatch(command -> command.exitCode() != 0)))) {
            throw conflict("ANALYSIS_REFERENCE_INVALID", "修改或验证事实不一致");
        }
    }

    /** 项目相对路径白名单；不能通过自报引用回传工具、秘密或构建附件。 */
    private boolean validPath(String path) {
        // 路径保持普通相对形式，不规范化危险输入。
        if (path.isBlank() || path.startsWith("/") || path.contains("\\") || path.contains(":") || path.indexOf(0) >= 0) return false;
        // 工具配置与本地运行环境不属于公开报告源码。
        Set<String> excluded = Set.of(".git", ".agents", ".codex", ".venv", "venv", "__pycache__", "node_modules", "build", "dist", "target", ".gradle", ".idea", "agent-skills", "agent-worker");
        // 不允许空段、目录穿越或元数据目录。
        String[] parts = path.split("/", -1);
        if (java.util.Arrays.stream(parts).anyMatch(part -> part.isEmpty() || part.equals(".") || part.equals("..") || excluded.contains(part))) return false;
        // 秘密配置和签名文件只按名称拒绝，不读取其内容。
        String name = parts[parts.length - 1].toLowerCase(java.util.Locale.ROOT);
        if (name.startsWith(".env") || Set.of("local.properties", "credentials.json", "repositories.json", "config.local.json").contains(name)) return false;
        // 二进制附件与签名不能作为文本源码引用或修改事实。
        Set<String> suffixes = Set.of("pem", "key", "p12", "pfx", "jks", "keystore", "aar", "jar", "apk", "aab", "dex", "class", "so", "dll", "dylib", "o", "a", "hprof", "zip", "gz", "7z", "rar", "tar", "bz2", "xz", "png", "jpg", "jpeg", "gif", "webp", "ico", "pdf", "mp4", "mp3", "woff", "woff2", "ttf", "otf");
        // 仅检查最后扩展名，普通无扩展源码仍可引用。
        int dot = name.lastIndexOf('.');
        return dot < 0 || !suffixes.contains(name.substring(dot + 1));
    }
}
