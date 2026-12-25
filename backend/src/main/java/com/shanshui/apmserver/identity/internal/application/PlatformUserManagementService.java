package com.shanshui.apmserver.identity.internal.application;

import com.shanshui.apmserver.identity.api.*;
import com.shanshui.apmserver.identity.internal.domain.*;
import com.shanshui.apmserver.identity.internal.persistence.*;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.UUID;
import static com.shanshui.apmserver.identity.api.ManagementException.Reason.*;

@Service
@Transactional
public class PlatformUserManagementService {
    /** 操作日志不含凭据。 */
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(PlatformUserManagementService.class);
    /** 账号仓储。 */
    private final AppUserRepository users;
    /** 管理员判定。 */
    private final PlatformAdminAccess admins;
    /** 密码编码器。 */
    private final org.springframework.security.crypto.password.PasswordEncoder encoder;
    /** 事务事件。 */
    private final org.springframework.context.ApplicationEventPublisher events;

    /** 注入管理操作依赖。 */
    public PlatformUserManagementService(AppUserRepository users,
            PlatformAdminAccess admins,
            org.springframework.security.crypto.password.PasswordEncoder encoder,
            org.springframework.context.ApplicationEventPublisher events) {
        this.users = users;
        this.admins = admins;
        this.encoder = encoder;
        this.events = events;
    }

    /** 公开信息不包含凭据。 */
    public record User(UUID id, String email, String displayName, UserStatus status, boolean platformAdmin,
                       Instant createdAt, Instant updatedAt) {}

    /** 仅映射本页公开字段。 */
    @Transactional(readOnly = true)
    public ManagementPage<User> list(String query, UserStatus status, int page, int size) {
        return ManagementPage.of(users.search(ManagementPage.pattern(query), status,
                ManagementPage.request(page, size)).map(this::view));
    }

    /** 依靠唯一约束处理并发注册。 */
    public User create(String email, String displayName, String password) {
        // 创建和更新时间一致。
        var now = Instant.now();
        var user = new AppUser(UUID.randomUUID(), AppInputValidator.managementEmail(email), name(displayName),
                hash(password), UserStatus.ACTIVE, now, now);
        try {
            users.saveAndFlush(user);
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            throw new ManagementException(USER_EMAIL_CONFLICT);
        }
        LOG.info("创建用户 userId={}", user.getId());
        return view(user);
    }

    /** 仅允许修改显示名称。 */
    public User rename(UUID id, String displayName) {
        // 锁定目标账号。
        var user = lock(id);
        user.updateDisplayName(name(displayName), Instant.now());
        LOG.info("修改用户名称 userId={}", id);
        return view(user);
    }

    /** 更新凭据与会话版本。 */
    public void reset(UUID id, String password) {
        // 在加锁前完成耗时编码。
        String encoded = hash(password);
        var user = lock(id);
        user.resetPassword(encoded, Instant.now());
        events.publishEvent(new UserSessionInvalidator.Revoked(user.getEmailNormalized()));
        LOG.info("重置密码 userId={}", id);
    }

    /** 停用不删除历史成员关系，即使目标为唯一所有者。 */
    public User status(UUID actor, UUID id, UserStatus status) {
        if (status == null) throw new InvalidAppInputException("status", "INVALID_STATUS", "请选择账号状态");
        if (actor.equals(id) && status == UserStatus.DISABLED) throw new ManagementException(SELF_DISABLE_NOT_ALLOWED);
        // 串行化状态变更。
        var user = lock(id);
        if (user.getStatus() != status) {
            user.changeStatus(status, Instant.now());
            if (status == UserStatus.DISABLED) {
                events.publishEvent(new UserSessionInvalidator.Revoked(user.getEmailNormalized()));
            }
            LOG.info("更新用户状态 userId={} status={}", id, status);
        }
        return view(user);
    }

    /** 写入前获取目标。 */
    private AppUser lock(UUID id) {
        return users.lockUser(id).orElseThrow(() -> new ManagementException(USER_NOT_FOUND));
    }

    /** 裁剪名称边界。 */
    private String name(String input) {
        // 空值按空名称拒绝。
        String value = input == null ? "" : input.strip();
        if (value.isBlank() || value.length() > 120) {
            throw new InvalidAppInputException("displayName", "INVALID_DISPLAY_NAME", "显示名称须为 1 至 120 个字符");
        }
        return value;
    }

    /** 校验原始输入，禁止静默截断。 */
    private String hash(String password) {
        if (password == null || password.length() < 8 || password.length() > 128
                || !password.equals(password.strip()) || Character.isSpaceChar(password.charAt(0))
                || Character.isSpaceChar(password.charAt(password.length() - 1))) {
            throw new InvalidAppInputException("password", "INVALID_PASSWORD", "密码须为 8 至 128 个字符且首尾无空白");
        }
        return encoder.encode(password);
    }

    /** 隔离内部实体。 */
    private User view(AppUser user) {
        return new User(user.getId(), user.getEmailNormalized(), user.getDisplayName(), user.getStatus(),
                admins.matches(user.getEmailNormalized(), user.getStatus()), user.getCreatedAt(), user.getUpdatedAt());
    }
}
