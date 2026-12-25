package com.shanshui.apmserver.identity.internal.domain;

import java.util.UUID;

/** 会话公开信息，平台管理标记只用于展示。 */
public record CurrentUserResponse(UUID id, String email, String displayName, boolean platformAdmin) {
}
