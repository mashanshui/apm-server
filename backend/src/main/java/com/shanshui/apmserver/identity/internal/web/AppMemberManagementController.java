package com.shanshui.apmserver.identity.internal.web;

import com.shanshui.apmserver.identity.internal.application.AppMemberManagementService;
import com.shanshui.apmserver.identity.internal.application.CurrentUserService;
import com.shanshui.apmserver.identity.internal.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

/** 原有轻量查询仍由 AppController 提供。 */
@RestController
@RequestMapping("/api/v1/apps/{appId}/members")
public record AppMemberManagementController(CurrentUserService current, AppMemberManagementService service) {
    /** 添加时必须指定完整邮箱。 */
    public record Add(String email, AppRole role) {}
    /** 仅允许更新角色。 */
    public record Change(AppRole role) {}

    /** 禁止缓存成员信息。 */
    @ModelAttribute
    public void preventCaching(jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store, private");
        response.setHeader("Pragma", "no-cache");
    }

    /** 按应用分页查询。 */
    @GetMapping("/manage")
    public ManagementPage<ManagedMember> list(Authentication auth, @PathVariable UUID appId,
            @RequestParam(defaultValue = "") String query, @RequestParam(required = false) AppRole role,
            @RequestParam(required = false) UserStatus status, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.list(appId, current.requireId(auth), query, role, status, page, size);
    }

    /** 添加活跃用户。 */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ManagedMember add(Authentication auth, @PathVariable UUID appId, @RequestBody Add body) {
        return service.add(appId, current.requireId(auth), body.email(), body.role());
    }

    /** 更新目标角色。 */
    @PatchMapping("/{userId}")
    public ManagedMember change(Authentication auth, @PathVariable UUID appId, @PathVariable UUID userId,
                                @RequestBody Change body) {
        return service.change(appId, current.requireId(auth), userId, body.role());
    }

    /** 移除成员。 */
    @DeleteMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(Authentication auth, @PathVariable UUID appId, @PathVariable UUID userId) {
        service.remove(appId, current.requireId(auth), userId);
    }
}
