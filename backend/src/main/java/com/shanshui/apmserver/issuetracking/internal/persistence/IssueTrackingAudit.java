package com.shanshui.apmserver.issuetracking.internal.persistence;

import com.shanshui.apmserver.issuetracking.internal.domain.IssueKey;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueState;
import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;
import tools.jackson.databind.json.JsonMapper;
import java.time.Instant;
import java.util.UUID;

/** 每次实际写入只追加一行，快照使用标准 JSON 文本。 */
@Entity
@Table(name = "issue_tracking_audit")
@Immutable
public class IssueTrackingAudit {
    /** 固定快照编解码器，独立于 HTTP 序列化配置。 */
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** 同时间的稳定排序键。 */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    /** 当前问题身份。 */
    @Embedded
    private IssueKey key;
    /** 创建或更新。 */
    @Column(name = "action")
    private String action;
    /** 操作人。 */
    @Column(name = "actor_user_id")
    private UUID actorUserId;
    /** 操作时间。 */
    @Column(name = "created_at")
    private Instant createdAt;
    /** 变更前状态。 */
    @Column(name = "before_status")
    private String beforeStatus;
    /** 变更后状态。 */
    @Column(name = "after_status")
    private String afterStatus;
    /** 首次创建时没有旧快照。 */
    @Column(name = "before_snapshot", columnDefinition = "text")
    private String beforeSnapshot;
    /** 修改后的完整快照。 */
    @Column(name = "after_snapshot", columnDefinition = "text")
    private String afterSnapshot;

    /** 供 JPA 实例化。 */
    protected IssueTrackingAudit() {
    }

    /** 从同一事务的当前行提取操作人和时间。 */
    public IssueTrackingAudit(IssueKey key, IssueState before, IssueTracking current) {
        this.key = key;
        action = before == null ? "CREATED" : "UPDATED";
        actorUserId = current.updatedBy();
        createdAt = current.updatedAt();
        beforeStatus = before == null ? null : before.status();
        afterStatus = current.state().status();
        beforeSnapshot = before == null ? null : JSON.writeValueAsString(before);
        afterSnapshot = JSON.writeValueAsString(current.state());
    }

    /** 审计编号。 */
    public Long id() {
        return id;
    }

    /** 变更动作。 */
    public String action() {
        return action;
    }

    /** 操作人标识。 */
    public UUID actorUserId() {
        return actorUserId;
    }

    /** 操作时间。 */
    public Instant createdAt() {
        return createdAt;
    }

    /** 还原变更前状态。 */
    public IssueState before() {
        return beforeSnapshot == null ? null : JSON.readValue(beforeSnapshot, IssueState.class);
    }

    /** 还原变更后状态。 */
    public IssueState after() {
        return JSON.readValue(afterSnapshot, IssueState.class);
    }
}
