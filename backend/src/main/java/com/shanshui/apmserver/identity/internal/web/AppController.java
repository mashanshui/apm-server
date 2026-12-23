package com.shanshui.apmserver.identity.internal.web;

import com.shanshui.apmserver.identity.internal.domain.AppCreateRequest;
import com.shanshui.apmserver.identity.internal.domain.AppResponse;
import com.shanshui.apmserver.identity.internal.domain.AppIngestCredentialResponse;
import com.shanshui.apmserver.identity.internal.domain.AppUpdateRequest;
import com.shanshui.apmserver.identity.internal.application.CurrentUserService;
import com.shanshui.apmserver.identity.internal.application.AppManagementService;
import org.springframework.http.ResponseEntity;
import org.springframework.http.CacheControl;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.shanshui.apmserver.identity.api.AppAccessControl;
import com.shanshui.apmserver.identity.api.AppMemberLookup;
import java.util.UUID;
import java.net.URI;
import java.util.List;

@RestController
@RequestMapping("/api/v1/apps")
public class AppController {

    private final CurrentUserService currentUserService;
    private final AppManagementService appService;

    /** 应用访问校验。 */
    private final AppAccessControl access;
    /** 成员查询端口。 */
    private final AppMemberLookup members;

    /** 注入应用与成员服务。 */
    public AppController(CurrentUserService currentUserService,
                             AppManagementService appService, AppAccessControl access, AppMemberLookup members) {
        this.access = access;
        this.members = members;
        this.currentUserService = currentUserService;
        this.appService = appService;
    }

    @GetMapping
    public List<AppResponse> list(@RequestParam(defaultValue = "") String query,
                                     Authentication authentication) {
        return appService.list(currentUserService.requireId(authentication), query);
    }

    @PostMapping
    public ResponseEntity<AppResponse> create(@RequestBody AppCreateRequest request,
                                                  Authentication authentication) {
        AppResponse created = appService.create(currentUserService.requireId(authentication), request);
        return ResponseEntity.created(URI.create("/api/v1/apps/" + created.appId())).body(created);
    }

    @GetMapping("/{appId}")
    public AppResponse get(@PathVariable java.util.UUID appId, Authentication authentication) {
        return appService.get(currentUserService.requireId(authentication), appId);
    }

    @PatchMapping("/{appId}")
    public AppResponse update(@PathVariable java.util.UUID appId,
                                  @RequestBody AppUpdateRequest request,
                                  Authentication authentication) {
        return appService.update(currentUserService.requireId(authentication), appId, request);
    }

    @GetMapping("/{appId}/ingest-credential")
    public ResponseEntity<AppIngestCredentialResponse> getIngestCredential(
            @PathVariable java.util.UUID appId, Authentication authentication) {
        AppIngestCredentialResponse credential = appService.getIngestCredential(
                currentUserService.requireId(authentication), appId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header("Pragma", "no-cache")
                .body(credential);
    }

    /** 对外仅返回指派所需的公开字段。 */
    public record Member(UUID userId, String displayName, String role, boolean assignable) {
    }

    /** 所有当前应用成员均可查看活跃成员列表。 */
    @GetMapping("/{appId}/members")
    public ResponseEntity<List<Member>> members(@PathVariable UUID appId, Authentication authentication) {
        access.requireView(appId, authentication);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(members.activeMembers(appId).stream()
                .map(m -> new Member(m.userId(), m.displayName(), m.role(), m.assignable())).toList());
    }
}
