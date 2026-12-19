package com.shanshui.apmserver.jank.api;

import com.shanshui.apmserver.platform.api.QueryValidationException;
import java.util.*;

/** 网页分页白名单，游标调用不构造此对象。 */
public record JankPage(int page, String sortBy, boolean ascending) {
    /** 固定页长。 */
    public static final int SIZE = 20;

    /** 严格按原始参数校验，禁止混用或覆盖重复值。 */
    public static JankPage parse(Map<String, List<String>> values) {
        for (String key : List.of("page", "sortBy", "order", "cursor", "limit")) {
            if (values.containsKey(key) && values.get(key).size() != 1) throw invalid();
        }
        if (!values.containsKey("page")) {
            if (values.containsKey("sortBy") || values.containsKey("order")) throw invalid();
            return null;
        }
        // 原始页码不能有前导零或溢出。
        String raw = values.get("page").getFirst();
        // 默认按最近发生倒序。
        String sort = values.getOrDefault("sortBy", List.of("lastSeenAt")).getFirst();
        // 仅允许固定方向。
        String order = values.getOrDefault("order", List.of("desc")).getFirst();
        if (values.containsKey("limit") || values.containsKey("cursor") || !raw.matches("[1-9][0-9]{0,9}")
                || Long.parseLong(raw) > Integer.MAX_VALUE || !Set.of("asc","desc").contains(order)
                || !Set.of("lastSeenAt","eventCount","affectedDeviceCount","p90DurationMs").contains(sort)) throw invalid();
        return new JankPage(Integer.parseInt(raw), sort, order.equals("asc"));
    }

    /** 宽整数偏移。 */
    public long offset() { return (page - 1L) * SIZE; }

    /** 统一分页错误。 */
    private static QueryValidationException invalid() {
        return new QueryValidationException("INVALID_ISSUE_PAGE", "问题分页或排序参数无效", 400);
    }

    /** 仅保留当前页和全窗口问题总数。 */
    public record Result(List<JankIssueSummary> issues, long count) {}
}
