package com.shanshui.apmserver.identity.api;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 仅在已授权的应用范围内查找成员。 */
public interface AppMemberLookup {
    /** 按角色、名称及用户标识返回前 200 位活跃成员。 */
    List<AppMemberSummary> activeMembers(UUID appId);

    /** 解析当前记录及有界审计页涉及的成员，包含已禁用成员。 */
    Map<UUID, AppMemberSummary> resolve(UUID appId, Set<UUID> ids);

    /** 校验指派不受列表分页限制。 */
    default boolean assignable(UUID appId, UUID userId) {
        // 其他应用或不存在的成员统一视为不可用。
        AppMemberSummary member = resolve(appId, Set.of(userId)).get(userId);
        return member != null && member.assignable();
    }
}
