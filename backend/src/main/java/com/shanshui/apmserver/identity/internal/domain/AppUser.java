package com.shanshui.apmserver.identity.internal.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "apm_user")
public class AppUser {

    @Id
    private UUID id;

    @Column(name = "email_normalized", nullable = false, unique = true, length = 320)
    private String emailNormalized;

    @Column(name = "display_name", nullable = false, length = 120)
    private String displayName;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private UserStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected AppUser() {
    }

    public AppUser(UUID id, String emailNormalized, String displayName, String passwordHash,
                   UserStatus status, Instant createdAt, Instant updatedAt) {
        this.id = id;
        this.emailNormalized = emailNormalized;
        this.displayName = displayName;
        this.passwordHash = passwordHash;
        this.status = status;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public UUID getId() {
        return id;
    }

    public String getEmailNormalized() {
        return emailNormalized;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public UserStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    /** 更新展示名称并记录修改时间。 */
    public void updateDisplayName(String displayName, Instant updatedAt) {
        this.displayName = displayName;
        this.updatedAt = updatedAt;
    }

    /** 失效旧登录的单调版本。 */
    @Column(name = "session_version", nullable = false)
    private long sessionVersion;

    /** 读取认证快照版本。 */
    public long getSessionVersion() {
        return sessionVersion;
    }

    /** 更新密码摘要并撤销全部旧会话。 */
    public void resetPassword(String hash, Instant now) {
        passwordHash = hash;
        sessionVersion++;
        updatedAt = now;
    }

    /** 重新启用不会恢复旧会话。 */
    public void changeStatus(UserStatus next, Instant now) {
        if (status != next) {
            status = next;
            if (next == UserStatus.DISABLED) sessionVersion++;
            updatedAt = now;
        }
    }
}
