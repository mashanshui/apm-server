package com.shanshui.apmserver.useranalysis.internal;

import com.shanshui.apmserver.identity.api.AppAccessControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.CacheControl;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

/** 用户分析仅允许当前应用成员查询。 */
@RestController
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="apm.storage.mode", havingValue="clickhouse")
public record UserAnalysisController(AppAccessControl access, UserAnalysisService service) {
    /** 先验证权限，再解析查询，禁止浏览器缓存。 */
    @PostMapping("/api/v1/apps/{appId}/user-analysis/query")
    public ResponseEntity<UserAnalysisService.Page> query(@PathVariable UUID appId,
            @RequestBody UserAnalysisService.Filter request, Authentication authentication) {
        access.requireView(appId, authentication);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.query(appId, request));
    }
}
