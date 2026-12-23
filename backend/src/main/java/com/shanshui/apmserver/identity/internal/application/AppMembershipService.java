package com.shanshui.apmserver.identity.internal.application;

import com.shanshui.apmserver.identity.api.AppMemberLookup;
import com.shanshui.apmserver.identity.api.AppMemberSummary;
import com.shanshui.apmserver.identity.internal.domain.UserStatus;
import com.shanshui.apmserver.identity.internal.persistence.AppMemberRepository.MemberRow;
import org.springframework.data.domain.PageRequest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import com.shanshui.apmserver.identity.api.AppNotFoundException;
import com.shanshui.apmserver.identity.api.AppRoleDeniedException;
import com.shanshui.apmserver.identity.internal.domain.AppRole;
import com.shanshui.apmserver.identity.internal.persistence.AppMemberRepository;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class AppMembershipService implements AppMemberLookup {

    private final AppMemberRepository memberRepository;

    public AppMembershipService(AppMemberRepository memberRepository) {
        this.memberRepository = memberRepository;
    }

    public AppRole roleFor(UUID appId, UUID userId) {
        return memberRepository.findRole(appId, userId).orElse(null);
    }

    public void requireView(UUID appId, UUID userId) {
        if (roleFor(appId, userId) == null) {
            throw new AppNotFoundException();
        }
    }

    public void requireEdit(UUID appId, UUID userId) {
        AppRole role = roleFor(appId, userId);
        if (role == null) {
            throw new AppNotFoundException();
        }
        if (!role.canEditApp()) {
            throw new AppRoleDeniedException();
        }
    }

    public void requireCredentialView(UUID appId, UUID userId) {
        requireEdit(appId, userId);
    }

    /** 单事件分析授权不扩大应用配置或凭据管理权限。 */
    public void requireAnalysis(UUID appId, UUID userId) {
        // 角色从当前数据库关系推导。
        AppRole role = roleFor(appId, userId);
        if (role == null) {
            throw new AppNotFoundException();
        }
        if (role != AppRole.OWNER && role != AppRole.ADMIN && role != AppRole.DEVELOPER) {
            throw new AppRoleDeniedException();
        }
    }

    /** 校验操作者角色，避免向非成员暴露应用。 */
    public void requireIssueManage(UUID appId, UUID userId) {
        // 与指派使用同一角色集合。
        AppRole role = roleFor(appId, userId);
        if (role == null) {
            throw new AppNotFoundException();
        }
        if (!canManageIssues(role)) {
            throw new AppRoleDeniedException();
        }
    }

    /** 仅允许明确授权的写角色。 */
    private boolean canManageIssues(AppRole role) {
        return role == AppRole.OWNER || role == AppRole.ADMIN || role == AppRole.DEVELOPER;
    }

    /** 读取有界活跃成员。 */
    @Override
    public List<AppMemberSummary> activeMembers(UUID appId) {
        return memberRepository.active(appId, PageRequest.of(0, 200)).stream().map(this::summary).toList();
    }

    /** 按应用批量解析，避免历史列表逐行查询。 */
    @Override
    public Map<UUID, AppMemberSummary> resolve(UUID appId, Set<UUID> ids) {
        return ids.isEmpty() ? Map.of() : memberRepository.resolve(appId, ids).stream()
                .collect(Collectors.toMap(MemberRow::getUserId, this::summary));
    }

    /** 被禁用的成员可以显示历史姓名，但不能再被指派。 */
    private AppMemberSummary summary(MemberRow row) {
        // 当前账号状态独立于应用角色。
        boolean active = row.getStatus() == UserStatus.ACTIVE;
        return new AppMemberSummary(row.getUserId(), row.getDisplayName(), row.getRole().name(),
                active, active && canManageIssues(row.getRole()));
    }
}
