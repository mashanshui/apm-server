package com.shanshui.apmserver.issuetracking.api;

import java.time.Instant;

/** 处理状态、负责人、修复版本三元组、解决与更新时间。 */
public record TrackedIssueSummary(String status, TrackedAssignee assignee, String fixedAppVersion,
                                  Long fixedVersionCode, String fixedBuildId, Instant resolvedAt, Instant updatedAt) {
}
