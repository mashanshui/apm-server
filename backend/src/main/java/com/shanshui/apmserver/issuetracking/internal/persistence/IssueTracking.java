package com.shanshui.apmserver.issuetracking.internal.persistence;

import com.shanshui.apmserver.issuetracking.internal.domain.IssueKey;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueState;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Column;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

/** 每次实际修改由 Hibernate 对旧版本执行条件更新。 */
@Entity
@Table(name = "issue_tracking")
public class IssueTracking {
    /** 应用和正式组。 */
    @EmbeddedId
    private IssueKey key;
    /** 首条记录从版本一开始。 */
    @Version
    private long version = 1;
    /** 当前快照。 */
    @Embedded
    private IssueState state;
    /** 最近操作时间。 */
    @Column(name = "updated_at")
    private Instant updatedAt;
    /** 最近操作人。 */
    @Column(name = "updated_by")
    private UUID updatedBy;

    /** 供 JPA 实例化。 */
    protected IssueTracking() {
    }

    /** 尚未持久化的记录不带快照。 */
    public IssueTracking(IssueKey key) {
        this.key = key;
    }

    /** 首次保存默认值也创建记录，已存在的相同内容则不触发写入。 */
    public boolean change(IssueState next, UUID actor, Instant now) {
        if (next.equals(state)) {
            return false;
        }
        state = next;
        updatedAt = now;
        updatedBy = actor;
        return true;
    }

    /** 批量读取时用于匹配当前页。 */
    IssueKey key() {
        return key;
    }

    /** 当前持久化版本。 */
    public long version() {
        return version;
    }

    /** 变更前后使用独立的不可变快照。 */
    public IssueState state() {
        return state;
    }

    /** 最近操作人。 */
    public UUID updatedBy() {
        return updatedBy;
    }

    /** 最近操作时间。 */
    public Instant updatedAt() {
        return updatedAt;
    }
}
