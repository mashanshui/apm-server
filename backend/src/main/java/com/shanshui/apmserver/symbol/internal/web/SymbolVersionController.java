package com.shanshui.apmserver.symbol.internal.web;

import com.shanshui.apmserver.identity.api.AppAccessControl;
import com.shanshui.apmserver.symbol.api.SymbolVersionPage;
import com.shanshui.apmserver.symbol.api.SymbolVersionProgress;
import com.shanshui.apmserver.symbol.internal.application.SymbolVersionService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** 应用符号表按版本聚合总览及按版本双进度查询 HTTP 接口。 */
@RestController
@RequestMapping("/api/v1/apps/{appId}/symbol-versions")
public class SymbolVersionController {

    /** 应用访问权限边界。 */
    private final AppAccessControl accessControl;
    /** 版本聚合与按版本进度查询服务。 */
    private final SymbolVersionService versionService;

    /** 注入权限控制与版本查询服务。 */
    public SymbolVersionController(AppAccessControl accessControl, SymbolVersionService versionService) {
        this.accessControl = accessControl;
        this.versionService = versionService;
    }

    /** 查询当前应用按版本聚合的符号表覆盖总览分页。 */
    @GetMapping
    public ResponseEntity<SymbolVersionPage> listVersions(@PathVariable UUID appId,
                                                          @RequestParam(required = false) String appVersion,
                                                          @RequestParam(required = false) String type,
                                                          @RequestParam(required = false) String abi,
                                                          @RequestParam(required = false) String cursor,
                                                          @RequestParam(required = false) Integer limit,
                                                          Authentication authentication) {
        accessControl.requireView(appId, authentication);
        return noStore(versionService.listVersions(appId, appVersion, type, abi, cursor, limit));
    }

    /** 查询单个应用版本的 JVM 与 Native 后台符号化进展，应用成员均可查看。 */
    @GetMapping("/progress")
    public ResponseEntity<SymbolVersionProgress> progress(@PathVariable UUID appId,
                                                          @RequestParam String appVersion,
                                                          Authentication authentication) {
        accessControl.requireView(appId, authentication);
        return noStore(versionService.progress(appId, appVersion));
    }

    /** 统一为符号表响应设置禁止缓存头。 */
    private <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(body);
    }
}
