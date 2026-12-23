package com.shanshui.apmserver.issuetracking.internal.web;

import com.shanshui.apmserver.identity.api.AppAccessControl;
import com.shanshui.apmserver.issuetracking.internal.application.IssueTrackingService;
import com.shanshui.apmserver.issuetracking.internal.application.IssueView;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueKey;
import com.shanshui.apmserver.issuetracking.internal.domain.IssueUpdate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import java.util.UUID;

/** 问题处理接口先校验应用权限再解析归组和字段。 */
@RestController
@RequestMapping("/api/v1/apps/{appId}/issues/{module}/{fingerprintVersion}/{fingerprint}/tracking")
public class IssueTrackingController {
    /** 日志仅记录应用、版本和错误类型。 */
    private static final Logger LOG = LoggerFactory.getLogger(IssueTrackingController.class);
    /** 身份授权。 */
    private final AppAccessControl access;
    /** 事务服务。 */
    private final IssueTrackingService service;

    /** 注入授权和业务服务。 */
    public IssueTrackingController(AppAccessControl access, IssueTrackingService service) {
        this.access = access;
        this.service = service;
    }

    /** 成员可读当前状态与历史。 */
    @GetMapping
    public ResponseEntity<IssueView> get(@PathVariable UUID appId, @PathVariable String module,
            @PathVariable String fingerprintVersion, @PathVariable String fingerprint, Authentication authentication) {
        access.requireView(appId, authentication);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.read(new IssueKey(appId, module, fingerprintVersion, fingerprint)));
    }

    /** 提交全量表单，事务提交后记录结果。 */
    @PutMapping
    public ResponseEntity<IssueView> put(@PathVariable UUID appId, @PathVariable String module,
            @PathVariable String fingerprintVersion, @PathVariable String fingerprint,
            @RequestBody JsonNode body, Authentication authentication) {
        try {
            access.requireIssueManage(appId, authentication);
            // 仅依赖服务端登录主体。
            IssueView saved = service.update(new IssueKey(appId, module, fingerprintVersion, fingerprint),
                    IssueUpdate.parse(body), access.requireUserId(authentication));
            LOG.info("问题处理保存成功 appId={} module={} version={}", appId, module, saved.version());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(saved);
        } catch (RuntimeException failure) {
            LOG.warn("问题处理保存失败 appId={} cause={}", appId, failure.getClass().getSimpleName());
            throw failure;
        }
    }
}
