package com.shanshui.apmserver.memory.internal.application;

import com.shanshui.apmserver.memory.internal.domain.MemoryDimensions;
import com.shanshui.apmserver.memory.api.MemoryLeakIssuesResponse;
import com.shanshui.apmserver.memory.api.MemoryLeakReportConfiguration;
import com.shanshui.apmserver.memory.api.MemoryLeakReportDetailResponse;
import com.shanshui.apmserver.memory.api.MemoryLeakReportsResponse;
import com.shanshui.apmserver.memory.api.MemoryLeakQueries;
import com.shanshui.apmserver.memory.api.MemoryLeakTrendResponse;
import com.shanshui.apmserver.memory.internal.domain.MemoryLeakQueryFilter;
import com.shanshui.apmserver.platform.api.QueryValidationException;
import org.springframework.stereotype.Service;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 收敛网页与 Agent 的同一套内存异常参数白名单和查询口径。 */
@Service
public class MemoryLeakQueryFacade implements MemoryLeakQueries {

    /** 参数校验日志不包含调用方提供的具体筛选值。 */
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(MemoryLeakQueryFacade.class);

    private static final Set<String> COMMON = Set.of("from", "to", "appVersion", "deviceModel", "processName",
            "scene", "manufacturer", "sdkInt", "dumpReason", "anonymousDeviceId", "signature", "keyword");
    private static final Set<String> ISSUE = union(COMMON, Set.of("page", "pageSize", "sort", "order"));
    private static final Set<String> TREND = union(COMMON, Set.of("interval"));
    /** 应用级报告列表允许公共筛选中的签名和关键词。 */
    private static final Set<String> ALL_REPORTS = union(COMMON, Set.of("page", "pageSize"));
    /** 路径签名不能通过查询参数再次指定。 */
    private static final Set<String> REPORT = union(withoutSignature(), Set.of("page", "pageSize"));

    /** 查询实现。 */
    private final MemoryLeakQueryService queryService;
    /** 与报告接收时使用相同的字符串字节上限。 */
    private final MemoryLeakReportConfiguration configuration;

    /** 注入查询实现与报告边界配置。 */
    public MemoryLeakQueryFacade(MemoryLeakQueryService queryService, MemoryLeakReportConfiguration configuration) {
        this.queryService = queryService;
        this.configuration = configuration;
    }

    @Override
    public MemoryLeakIssuesResponse issues(UUID appId, Map<String, String> query) {
        validateNames(query.keySet(), ISSUE);
        MemoryLeakQueryFilter filter = filter(appId, query);
        int page = positive(query, "page", 1);
        int pageSize = positive(query, "pageSize", 20);
        if (pageSize > 100) throw invalid("pageSize 最大为 100");
        String sort = query.getOrDefault("sort", "occurrences");
        String order = query.getOrDefault("order", "desc");
        if (!Set.of("occurrences", "affectedDevices", "lastOccurredAt").contains(sort)
                || !Set.of("asc", "desc").contains(order)) throw invalid("sort/order 参数无效");
        return queryService.issues(filter, page, pageSize, sort, order);
    }

    @Override
    public MemoryLeakTrendResponse trend(UUID appId, Map<String, String> query) {
        validateNames(query.keySet(), TREND);
        MemoryLeakQueryFilter filter = filter(appId, query);
        String interval = query.getOrDefault("interval", "hour");
        if (!Set.of("5m", "hour", "day").contains(interval)) throw invalid("interval 参数无效");
        return queryService.trend(filter, interval);
    }

    /** 校验应用级公共筛选与报告分页。 */
    @Override
    public MemoryLeakReportsResponse reports(UUID appId, Map<String, String> query) {
        validateNames(query.keySet(), ALL_REPORTS);
        // 两种列表共享时间、维度和分页校验。
        return reportPage(filter(appId, query), query, false);
    }

    /** 校验公共筛选、路径签名及报告分页。 */
    @Override
    public MemoryLeakReportsResponse reports(UUID appId, String signature, Map<String, String> query) {
        validateNames(query.keySet(), REPORT);
        if (signature == null || signature.isBlank()
                || signature.getBytes(StandardCharsets.UTF_8).length > configuration.getMaxStringBytes()) {
            throw invalid("signature 不能为空或超过字符串大小上限");
        }
        // 将路径签名加入内部筛选，不允许调用者覆盖。
        Map<String, String> effectiveQuery = new HashMap<>(query);
        effectiveQuery.put("signature", signature);
        return reportPage(filter(appId, effectiveQuery), query, true);
    }

    /** 校验分页上限并将已验证的筛选交给查询服务。 */
    private MemoryLeakReportsResponse reportPage(MemoryLeakQueryFilter filter, Map<String, String> query, boolean issuesOnly) {
        // 分页参数在调用仓储前完成边界校验。
        int page = positive(query, "page", 1);
        // 每页最多读取 100 条标量报告。
        int pageSize = positive(query, "pageSize", 20);
        if (pageSize > 100) throw invalid("pageSize 最大为 100");
        return queryService.reports(filter, page, pageSize, issuesOnly);
    }

    /** 使用标准 UUID 文本查询当前应用内的报告。 */
    @Override
    public MemoryLeakReportDetailResponse report(UUID appId, String eventId) {
        // 只接受标准连字符 UUID 文本。
        UUID parsed;
        try {
            parsed = UUID.fromString(eventId);
            if (!parsed.toString().equalsIgnoreCase(eventId)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw invalid("eventId 必须为 UUID");
        }
        return queryService.report(appId, parsed);
    }

    /** 构造不包含签名的公共参数集合。 */
    private static Set<String> withoutSignature() {
        // 创建副本，避免改变其他查询入口的白名单。
        Set<String> values = new HashSet<>(COMMON);
        values.remove("signature");
        return Set.copyOf(values);
    }

    private MemoryLeakQueryFilter filter(UUID appId, Map<String, String> query) {
        Instant to = query.containsKey("to") ? instant(query.get("to")) : Instant.now();
        Instant from = query.containsKey("from") ? instant(query.get("from")) : to.minus(24, ChronoUnit.HOURS);
        if (!from.isBefore(to) || Duration.between(from, to).compareTo(Duration.ofDays(31)) > 0) {
            throw invalid("时间范围必须为正且不超过 31 天");
        }
        Integer sdk = query.get("sdkInt") == null ? null : integer(query.get("sdkInt"), "sdkInt");
        return new MemoryLeakQueryFilter(appId, from, to, dimension(query.get("appVersion")), dimension(query.get("deviceModel")),
                dimension(query.get("processName")), query.get("scene"), query.get("manufacturer"), sdk,
                query.get("dumpReason"), com.shanshui.apmserver.platform.api.AnalysisDeviceKey.normalize(query.get("anonymousDeviceId")), query.get("signature"), query.get("keyword"));
    }

    private Instant instant(String value) {
        try {
            return Instant.parse(value);
        } catch (DateTimeException ex) {
            try {
                return Instant.ofEpochMilli(Long.parseLong(value));
            } catch (RuntimeException ignored) {
                throw invalid("from/to 必须为 ISO-8601 或 Unix 毫秒");
            }
        }
    }

    private int integer(String value, String field) {
        try {
            int parsed = Integer.parseInt(value);
            if (parsed < 0) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException ex) {
            throw invalid(field + " 必须是非负整数");
        }
    }

    private int positive(Map<String, String> query, String field, int defaultValue) {
        int value = query.containsKey(field) ? integer(query.get(field), field) : defaultValue;
        if (value < 1) throw invalid(field + " 必须大于 0");
        return value;
    }

    private void validateNames(Set<String> names, Set<String> allowed) {
        for (String name : names) if (!allowed.contains(name)) throw invalid("查询参数不在允许白名单中: " + name);
    }

    private static Set<String> union(Set<String> left, Set<String> right) {
        Set<String> values = new HashSet<>(left);
        values.addAll(right);
        return Set.copyOf(values);
    }

    private QueryValidationException invalid(String message) {
        LOGGER.warn("内存泄漏查询参数无效");
        return new QueryValidationException("INVALID_FILTER", message, 400);
    }

    /** 独立报告允许较长版本，仍按完整值匹配。 */
    private String dimension(String raw) {
        String value = MemoryDimensions.normalized(raw);
        if (value == null) return null;
        if (value.chars().anyMatch(Character::isISOControl)) throw invalid("维度包含控制字符");
        return value;
    }
}
