package com.shanshui.apmserver.jank.api;

import java.time.Instant;
import java.util.List;

public record JankIssueResponse(
        java.util.UUID appId,
        Instant from,
        Instant to,
        List<JankIssueSummary> issues,
        String nextCursor,
        String status,
        String dataSource,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Integer page,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Integer pageSize,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long issueCount) {
}
