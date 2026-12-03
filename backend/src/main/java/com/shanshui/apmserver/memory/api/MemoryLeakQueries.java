package com.shanshui.apmserver.memory.api;

import java.util.Map;
import java.util.UUID;

/** 网页与 Agent 共用的 SDK 内存异常问题和趋势查询契约。 */
public interface MemoryLeakQueries {
    /** 查询按签名聚合的问题。 */
    MemoryLeakIssuesResponse issues(UUID appId, Map<String, String> query);
    /** 查询问题趋势。 */
    MemoryLeakTrendResponse trend(UUID appId, Map<String, String> query);
    /** 分页查询当前应用的全部报告。 */
    MemoryLeakReportsResponse reports(UUID appId, Map<String, String> query);
    /** 查询指定问题下的报告分页。 */
    MemoryLeakReportsResponse reports(UUID appId, String signature, Map<String, String> query);
    /** 查询指定应用下的一份报告。 */
    MemoryLeakReportDetailResponse report(UUID appId, String eventId);
}
