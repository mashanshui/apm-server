package com.shanshui.apmserver.crash.api;

import java.time.Instant;
import java.util.List;

public record CrashIssueResponse(
        java.util.UUID appId,
        Instant from,
        Instant to,
        List<CrashIssueSummary> issues,
        String nextCursor,
        String dataSource,
        /** 以下三项仅页码查询返回。 */
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Long totalIssues,
        /** 同一筛选下全部崩溃次数。 */
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Long totalEvents,
        /** 跨问题去重设备总数。 */
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Long totalAffectedDevices) {
}
