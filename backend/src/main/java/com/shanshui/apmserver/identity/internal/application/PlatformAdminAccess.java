package com.shanshui.apmserver.identity.internal.application;

import com.shanshui.apmserver.identity.api.AppRoleDeniedException;
import com.shanshui.apmserver.identity.api.UnauthenticatedException;
import com.shanshui.apmserver.identity.internal.config.AuthProperties;
import com.shanshui.apmserver.identity.internal.domain.*;
import com.shanshui.apmserver.identity.internal.persistence.AppUserRepository;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.util.UUID;

/** 唯一平台管理员判定，不授予任何应用权限。 */
@Service
public record PlatformAdminAccess(AuthProperties properties, CurrentUserService current, AppUserRepository users) {
    /** 规范化配置后仅匹配活跃账号。 */
    public boolean matches(String email, UserStatus status) {
        // 每次读取当前引导配置。
        String configured = properties.getBootstrapAdminEmail();
        return status == UserStatus.ACTIVE && configured != null && email.equals(configured.strip().toLowerCase(java.util.Locale.ROOT));
    }

    /** 会话恢复时也刷新显示名称。 */
    public CurrentUserResponse describe(Authentication authentication) {
        // 只接受仍然存在的活跃用户。
        var user = users.findById(current.requireId(authentication))
                .filter(u -> u.getStatus() == UserStatus.ACTIVE).orElseThrow(UnauthenticatedException::new);
        return new CurrentUserResponse(user.getId(), user.getEmailNormalized(), user.getDisplayName(),
                matches(user.getEmailNormalized(), user.getStatus()));
    }

    /** 返回授权操作者，供禁止自停用检查。 */
    public UUID requirePlatformAdmin(Authentication authentication) {
        // 服务端独立判定。
        var actor = describe(authentication);
        if (!actor.platformAdmin()) throw new AppRoleDeniedException();
        return actor.id();
    }
}
