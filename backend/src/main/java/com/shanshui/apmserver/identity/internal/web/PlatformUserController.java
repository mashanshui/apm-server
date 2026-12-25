package com.shanshui.apmserver.identity.internal.web;

import com.shanshui.apmserver.identity.internal.application.PlatformAdminAccess;
import com.shanshui.apmserver.identity.internal.application.PlatformUserManagementService;
import com.shanshui.apmserver.identity.internal.application.PlatformUserManagementService.User;
import com.shanshui.apmserver.identity.internal.domain.ManagementPage;
import com.shanshui.apmserver.identity.internal.domain.UserStatus;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

/** 平台账号管理与应用权限完全分离。 */
@RestController
@RequestMapping("/api/v1/admin/users")
public record PlatformUserController(PlatformAdminAccess admins, PlatformUserManagementService service) {
    /** 读写均禁止缓存。 */
    @ModelAttribute
    public void preventCaching(jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store, private");
        response.setHeader("Pragma", "no-cache");
    }

    /** 创建账号。 */
    public record Create(String email, String displayName, String password) {
        /** 防止调试日志输出密码。 */
        @Override
        public String toString() {
            return "凭据已隐藏";
        }
    }
    /** 仅接收新名称。 */
    public record Rename(String displayName) {}
    /** 重置凭据。 */
    public record Reset(String password) {
        /** 防止调试日志输出密码。 */
        @Override
        public String toString() {
            return "凭据已隐藏";
        }
    }
    /** 更改状态。 */
    public record Change(UserStatus status) {}

    /** 查询平台用户。 */
    @GetMapping
    public ManagementPage<User> list(Authentication auth, @RequestParam(defaultValue = "") String query,
            @RequestParam(required = false) UserStatus status, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        admins.requirePlatformAdmin(auth);
        return service.list(query, status, page, size);
    }

    /** 创建活跃账号。 */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public User create(Authentication auth, @RequestBody Create body) {
        admins.requirePlatformAdmin(auth);
        return service.create(body.email(), body.displayName(), body.password());
    }

    /** 修改指定用户的显示名称。 */
    @PatchMapping("/{userId}")
    public User rename(Authentication auth, @PathVariable UUID userId, @RequestBody Rename body) {
        admins.requirePlatformAdmin(auth);
        return service.rename(userId, body.displayName());
    }

    /** 重置并撤销全部旧会话。 */
    @PostMapping("/{userId}/reset-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reset(Authentication auth, @PathVariable UUID userId, @RequestBody Reset body) {
        admins.requirePlatformAdmin(auth);
        service.reset(userId, body.password());
    }

    /** 使用服务端身份校验自操作。 */
    @PatchMapping("/{userId}/status")
    public User status(Authentication auth, @PathVariable UUID userId, @RequestBody Change body) {
        return service.status(admins.requirePlatformAdmin(auth), userId, body.status());
    }
}
