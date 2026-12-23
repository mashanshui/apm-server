package com.shanshui.apmserver.issuetracking.internal.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.time.Instant;
import java.util.UUID;

/** 当前业务字段与审计快照共用不可变结构。 */
@Embeddable
public record IssueState(
        @Column(name = "status") String status,
        @Column(name = "assignee_user_id") UUID assigneeUserId,
        @Column(name = "fixed_app_version", length = 128) String fixedAppVersion,
        @Column(name = "fixed_version_code") Long fixedVersionCode,
        @Column(name = "fixed_build_id", length = 256) String fixedBuildId,
        @Column(name = "note", length = 2000) String note,
        @Column(name = "resolved_at") Instant resolvedAt) {
    /** 不存在记录时只读返回默认值。 */
    public static final IssueState OPEN = new IssueState("OPEN", null, null, null, null, null, null);
}
