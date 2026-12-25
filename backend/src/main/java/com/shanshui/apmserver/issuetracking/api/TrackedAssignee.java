package com.shanshui.apmserver.issuetracking.api;

import java.util.UUID;

/** 负责人标识、显示名、启用状态与当前成员身份。 */
public record TrackedAssignee(UUID userId, String displayName, boolean active, boolean member) {
}
