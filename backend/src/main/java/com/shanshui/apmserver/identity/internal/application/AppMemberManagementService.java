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
public class AppMemberManagementService {
    /** 操作日志不含凭据。 */
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(AppMemberManagementService.class);
    /** 账号查询。 */
    private final AppUserRepository users;
    /** 应用级写锁。 */
    private final ApmAppRepository apps;
    /** 成员关系。 */
    private final AppMemberRepository members;
    /** 应用授权。 */
    private final AppMembershipService access;

    /** 注入管理操作依赖。 */
    public AppMemberManagementService(AppUserRepository users,
            ApmAppRepository apps,
            AppMemberRepository members,
            AppMembershipService access) {
        this.users = users;
        this.apps = apps;
        this.members = members;
        this.access = access;
    }

    /** 所有成员都可以查询。 */
    @Transactional(readOnly = true)
    public ManagementPage<ManagedMember> list(UUID app, UUID actor, String query, AppRole role, UserStatus status,
                                               int page, int size) {
        access.requireView(app, actor);
        return ManagementPage.of(members.manage(app, ManagementPage.pattern(query), role, status,
                ManagementPage.request(page, size)));
    }

    /** 仅允许精确邮箱添加。 */
    public ManagedMember add(UUID app, UUID actor, String email, AppRole role) {
        // 先鉴权，再查询目标，避免越权探测。
        AppRole manager = lock(app, actor);
        checkRole(manager, role);
        var user = users.findByEmailNormalized(AppInputValidator.managementEmail(email))
                .orElseThrow(() -> new ManagementException(USER_NOT_FOUND));
        if (user.getStatus() != UserStatus.ACTIVE) throw new ManagementException(USER_DISABLED);
        // 写入前检查复合主键。
        var key = new AppMemberId(app, user.getId());
        if (members.existsById(key)) throw new ManagementException(APP_MEMBER_CONFLICT);
        var member = members.save(new AppMember(key, role, Instant.now()));
        LOG.info("添加应用成员 app={} actor={} target={} role={}", app, actor, user.getId(), role);
        return view(member, user);
    }

    /** 修改已有成员的角色。 */
    public ManagedMember change(UUID app, UUID actor, UUID target, AppRole role) {
        // 目标与新角色都需要授权。
        var member = editable(app, actor, target, role, false);
        member.changeRole(role);
        LOG.info("修改应用成员 app={} actor={} target={} role={}", app, actor, target, role);
        return view(member, users.findById(target).orElseThrow(() -> new ManagementException(USER_NOT_FOUND)));
    }

    /** 删除关系，保留平台用户。 */
    public void remove(UUID app, UUID actor, UUID target) {
        members.delete(editable(app, actor, target, null, true));
        LOG.info("移除应用成员 app={} actor={} target={}", app, actor, target);
    }

    /** 先检查成员关系，再锁应用并重新读取角色。 */
    private AppRole lock(UUID app, UUID actor) {
        access.requireView(app, actor);
        apps.lockApp(app).orElseThrow(AppNotFoundException::new);
        return members.findRole(app, actor).orElseThrow(AppNotFoundException::new);
    }

    /** 检查目标层级，并在同一事务里维护剩余所有者约束。 */
    private AppMember editable(UUID app, UUID actor, UUID target, AppRole next, boolean remove) {
        // 等待锁期间操作者可能已被移除或降权。
        AppRole manager = lock(app, actor);
        if (actor.equals(target)) throw new ManagementException(SELF_MEMBER_OPERATION_NOT_ALLOWED);
        if (!manager.canEditApp()) throw new AppRoleDeniedException();
        if (!remove) checkRole(manager, next);
        // 读取实际角色，不能信任页面提交的旧状态。
        var member = members.findById(new AppMemberId(app, target))
                .orElseThrow(() -> new ManagementException(APP_MEMBER_NOT_FOUND));
        checkRole(manager, member.getRole());
        // 平台可能已经停用唯一所有者，修改或移除普通成员也必须检查操作后的活跃所有者。
        if (next != AppRole.OWNER && members.remainingOwners(app, target) < 1) {
            throw new ManagementException(LAST_ACTIVE_OWNER_REQUIRED);
        }
        return member;
    }

    /** 管理员只能操作开发者和查看者。 */
    private void checkRole(AppRole manager, AppRole role) {
        if (!manager.canEditApp()) throw new AppRoleDeniedException();
        if (role == null) throw new InvalidAppInputException("role", "INVALID_ROLE", "请选择应用角色");
        if (manager == AppRole.ADMIN && role.canEditApp()) throw new AppRoleDeniedException();
    }

    /** 与查询使用同一公开结构。 */
    private ManagedMember view(AppMember member, AppUser user) {
        return new ManagedMember(user.getId(), user.getEmailNormalized(), user.getDisplayName(), member.getRole(),
                user.getStatus(), member.getCreatedAt());
    }
}
