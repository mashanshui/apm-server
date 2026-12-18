package com.shanshui.apmserver.health.internal;

import com.shanshui.apmserver.identity.api.AppAccessControl;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** 仅允许已授权成员查看指定应用的版本分析。 */
@RestController
@RequestMapping("/api/v1/apps/{appId}/versions")
@ConditionalOnProperty(name = "apm.storage.mode", havingValue = "clickhouse")
public record VersionController(AppAccessControl access, VersionComparison service) {
    /** 按名称合并版本质量。 */
    @GetMapping
    public ResponseEntity<?> list(@PathVariable UUID appId, @RequestParam Map<String,String> params, Authentication auth) {
        return query(appId, params, auth, "list");
    }

    /** 比较双方完整窗口与每日指标。 */
    @GetMapping("/compare")
    public ResponseEntity<?> compare(@PathVariable UUID appId, @RequestParam Map<String,String> params, Authentication auth) {
        return query(appId, params, auth, "compare");
    }

    /** 按实时归组查询历史证据。 */
    @GetMapping("/compare/issues")
    public ResponseEntity<?> issues(@PathVariable UUID appId, @RequestParam Map<String,String> params, Authentication auth) {
        return query(appId, params, auth, "issues");
    }

    /** 先校验权限，再固定本次查询的时间。 */
    private ResponseEntity<?> query(UUID appId, Map<String,String> params, Authentication auth, String mode) {
        access.requireView(appId, auth);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.load(appId, params, mode, Instant.now()));
    }
}
