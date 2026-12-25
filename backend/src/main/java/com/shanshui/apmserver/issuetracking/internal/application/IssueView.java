package com.shanshui.apmserver.issuetracking.internal.application;

import com.shanshui.apmserver.issuetracking.internal.domain.IssueState;
import java.time.Instant;
import com.shanshui.apmserver.issuetracking.api.FixVerification;
import java.util.List;
import java.util.UUID;

/** 当前处理状态与最近的有界审计页。 */
public record IssueView(String module, String fingerprintVersion, String fingerprint, boolean tracked, long version,
                        String status, Assignee assignee, String fixedAppVersion, Long fixedVersionCode,
                        String fixedBuildId, Instant resolvedAt, String note, Instant updatedAt, Actor updatedBy,
                        List<History> history, long historyTotal, FixVerification fixVerification) {
    /** 事务提交后附加当次核验，审计只保存人工状态。 */
    IssueView verified(FixVerification result) {
        return new IssueView(module, fingerprintVersion, fingerprint, tracked, version, status, assignee,
                fixedAppVersion, fixedVersionCode, fixedBuildId, resolvedAt, note, updatedAt, updatedBy,
                history, historyTotal, result);
    }


    /** 已离开应用的操作人仅保留原标识。 */
    public record Actor(UUID userId, String displayName) {
    }

    /** 区分禁用账号与已退出应用的负责人。 */
    public record Assignee(UUID userId, String displayName, boolean active, boolean member, boolean assignable) {
    }

    /** 每项均包含操作人和不可变前后快照。 */
    public record History(long id, String action, Actor actor, Instant createdAt, IssueState before, IssueState after) {
    }
}
