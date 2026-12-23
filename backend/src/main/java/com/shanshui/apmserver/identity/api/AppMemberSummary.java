package com.shanshui.apmserver.identity.api;

import java.util.UUID;

/** 当前应用成员的公开身份和可指派性，不包含登录凭据。 */
public record AppMemberSummary(UUID userId, String displayName, String role, boolean active, boolean assignable) {
}
