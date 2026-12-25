package com.shanshui.apmserver.identity.internal.domain;

import java.time.Instant;
import java.util.UUID;

/** 应用内管理投影，独立于问题指派列表。 */
public record ManagedMember(UUID userId, String email, String displayName, AppRole role,
                            UserStatus status, Instant joinedAt) {
}
