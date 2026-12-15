package com.shanshui.apmserver.crash.api;

import com.shanshui.apmserver.platform.api.QueryValidationException;

import java.util.List;
import java.util.Map;

/** 问题列表专用分页，排序字段仅允许三个公开值。 */
public record CrashIssuePaging(int page, Field field, boolean ascending) {
    /** 固定页长，游标调用不使用此值。 */
    public static final int SIZE = 20;

    /** 白名单字段，避免将请求文本传给 SQL。 */
    public enum Field { LAST_SEEN, EVENTS, DEVICES }

    /** 转为长整数后再计算，最大整数页码也不会溢出。 */
    public long offset() {
        return (page - 1L) * SIZE;
    }

    /** 区分未提供和显式空值，拒绝歧义参数，未启用页码时保留游标查询。 */
    public static CrashIssuePaging parse(Map<String, List<String>> params) {
        if (!params.containsKey("page") && !params.containsKey("sortBy") && !params.containsKey("order")) {
            return null;
        }
        if (params.containsKey("cursor") || params.containsKey("limit")) {
            throw invalid("页码查询不能同时指定 cursor 或 limit");
        }
        // 限制为正整数，避免溢出后回到首页。
        String raw = single(params, "page", "");
        if (!raw.matches("[1-9][0-9]{0,9}") || Long.parseLong(raw) > Integer.MAX_VALUE) {
            throw invalid("page 必须为 1 到 2147483647 的整数");
        }
        // 未指定排序时按最近发生时间降序。
        Field field = switch (single(params, "sortBy", "lastSeenAt")) {
            case "lastSeenAt" -> Field.LAST_SEEN;
            case "eventCount" -> Field.EVENTS;
            case "affectedDeviceCount" -> Field.DEVICES;
            default -> throw invalid("不支持该问题排序字段");
        };
        // 方向独立于字段。
        boolean ascending = switch (single(params, "order", "desc")) {
            case "asc" -> true;
            case "desc" -> false;
            default -> throw invalid("order 仅支持 asc 或 desc");
        };
        return new CrashIssuePaging(Integer.parseInt(raw), field, ascending);
    }

    /** 同一参数只能出现一次。 */
    private static String single(Map<String, List<String>> params, String key, String fallback) {
        // 仅对缺省参数使用默认值。
        List<String> values = params.getOrDefault(key, List.of(fallback));
        if (values.size() != 1) throw invalid(key + " 不能重复");
        return values.getFirst();
    }

    /** 统一返回可修正的参数错误。 */
    private static QueryValidationException invalid(String message) {
        return new QueryValidationException("INVALID_ISSUE_PAGE", message, 400);
    }
}
