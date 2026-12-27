package com.shanshui.apmserver.symbol.internal.web;

import com.shanshui.apmserver.identity.api.AppKeyAuthentication;
import com.shanshui.apmserver.identity.api.AuthenticatedApp;
import com.shanshui.apmserver.identity.api.PackageNameMismatchException;
import com.shanshui.apmserver.symbol.api.SymbolFileMetadata;
import com.shanshui.apmserver.symbol.api.SymbolStoreUnavailableException;
import com.shanshui.apmserver.symbol.api.SymbolValidationException;
import com.shanshui.apmserver.symbol.internal.application.NativeBatch;
import com.shanshui.apmserver.symbol.internal.application.NativeBatchService;
import com.shanshui.apmserver.symbol.internal.application.SymbolManagementService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.util.WebUtils;

import java.util.Set;

/**
 * 面向 Android 构建插件的无状态受限符号上传入口。
 * 仅允许基于 X-App-Key 与绑定 packageName 执行新建及同内容幂等上传，禁止查询、覆盖替换与删除。
 */
@RestController
@RequestMapping("/ingest/v1/symbols")
public class BuildSymbolUploadController {

    /** 控制器日志对象，仅记录安全阶段信息，不记录凭据或文件内容。 */
    private static final Logger log = LoggerFactory.getLogger(BuildSymbolUploadController.class);
    /** 构建上传 SO 接口明确禁止的越界参数集合。 */
    private static final Set<String> FORBIDDEN_NATIVE_FIELDS = Set.of(
            "buildId", "expectedEntries", "targetAbi", "targetElfBuildId");

    /** X-App-Key 认证服务。 */
    private final AppKeyAuthentication authenticator;
    /** mapping 符号表管理服务。 */
    private final SymbolManagementService managementService;
    /** SO 符号包批次服务。 */
    private final NativeBatchService nativeBatches;

    /**
     * 构造受限构建符号上传控制器。
     *
     * @param authenticator X-App-Key 认证服务
     * @param managementService mapping 符号表管理服务
     * @param nativeBatches SO 符号包批次服务
     */
    public BuildSymbolUploadController(AppKeyAuthentication authenticator,
                                       SymbolManagementService managementService,
                                       NativeBatchService nativeBatches) {
        this.authenticator = authenticator;
        this.managementService = managementService;
        this.nativeBatches = nativeBatches;
    }

    /**
     * 接收构建插件自动上传的构建专用 R8 mapping 文件。
     * 必填 packageName、appVersion、非空 buildId 与 file；仅允许新建和同 SHA-256 幂等，内容不同返回 409。
     *
     * @param appKey 请求头 X-App-Key
     * @param packageName 应用包名，必须与 X-App-Key 绑定包名一致
     * @param appVersion 应用版本名
     * @param buildId 非空构建标识，禁止写入版本默认 mapping
     * @param file R8 mapping 文件
     * @return 201 Created（首次创建）或 200 OK（同内容幂等）
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<SymbolFileMetadata> uploadMapping(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestPart(value = "packageName", required = false) String packageName,
            @RequestPart(value = "appVersion", required = false) String appVersion,
            @RequestPart(value = "buildId", required = false) String buildId,
            @RequestPart(value = "file", required = false) MultipartFile file) {
        // 先校验凭据，确保非法或缺失 X-App-Key 始终优先返回 401。
        AuthenticatedApp app = authenticator.authenticate(appKey);
        verifyPackageName(app, packageName);
        SymbolManagementService.UploadResult result = managementService.uploadFromBuildPlugin(
                app.appId(), appVersion, buildId, file);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        log.info("构建插件上传 mapping 完成：appId={} 新建={} 修订={}",
                app.appId(), result.created(), result.metadata().revision());
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(result.metadata());
    }

    /**
     * 接收构建插件自动上传的 AGP native-debug-symbols.zip 符号包。
     * 必填 packageName、appVersion 与 file，显式拒绝 buildId、expectedEntries、targetAbi、targetElfBuildId。
     *
     * @param appKey 请求头 X-App-Key（已在 NativeUploadFilter 预先认证）
     * @param packageName 应用包名，必须与 X-App-Key 绑定包名一致
     * @param appVersion 应用版本名
     * @param file 原生符号 ZIP 归档
     * @param request HTTP 请求对象，携带过滤器写入的认证应用与接收截止时间
     * @return 201 Created（含新建模块）或 200 OK（全部同内容幂等）
     */
    @PostMapping(value = "/native-batches", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<NativeBatch.Result> uploadNativeBatch(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestPart(value = "packageName", required = false) String packageName,
            @RequestPart(value = "appVersion", required = false) String appVersion,
            @RequestPart(value = "file", required = false) MultipartFile file,
            HttpServletRequest request) {
        // 复用 NativeUploadFilter 在取得许可前完成的认证结果；兜底避免脱离过滤器调用绕过鉴权。
        AuthenticatedApp app = resolveAuthenticatedApp(appKey, request);
        rejectForbiddenNativeFields(request);
        verifyPackageName(app, packageName);
        Object deadline = request.getAttribute(NativeUploadFilter.REQUEST_ATTR_DEADLINE);
        if (!(deadline instanceof Long)) {
            log.warn("构建插件上传 SO 被拒绝：未取得接收许可 appId={}", app.appId());
            throw new SymbolStoreUnavailableException("未取得 SO 接收许可");
        }
        NativeBatch.Result result = nativeBatches.uploadFromBuildPlugin(
                app.appId(), appVersion, file, (Long) deadline);
        HttpStatus status = result.createdCount() > 0 ? HttpStatus.CREATED : HttpStatus.OK;
        log.info("构建插件上传 SO 批次完成：appId={} 新建={} 相同={}",
                app.appId(), result.createdCount(), result.unchangedCount());
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(result);
    }

    /** 读取过滤器传递的已认证应用身份，缺失时回退执行 X-App-Key 认证。 */
    private AuthenticatedApp resolveAuthenticatedApp(String appKey, HttpServletRequest request) {
        Object attr = request.getAttribute(NativeUploadFilter.REQUEST_ATTR_AUTHENTICATED_APP);
        if (attr instanceof AuthenticatedApp authenticatedApp) {
            return authenticatedApp;
        }
        return authenticator.authenticate(appKey);
    }

    /** 校验请求携带的 packageName 非空且与 X-App-Key 绑定包名完全一致。 */
    private void verifyPackageName(AuthenticatedApp app, String packageName) {
        if (packageName == null || packageName.isBlank()) {
            log.warn("构建插件上传符号被拒绝：缺少 packageName appId={}", app.appId());
            throw new SymbolValidationException("INVALID_PACKAGE_NAME", "packageName 不能为空", 400);
        }
        if (!app.packageName().equals(packageName)) {
            log.warn("构建插件上传符号被拒绝：包名不匹配 appId={}", app.appId());
            throw new PackageNameMismatchException();
        }
    }

    /** 检查并拒绝构建上传 SO 接口不允许携带的 buildId 及覆盖确认类参数。 */
    private void rejectForbiddenNativeFields(HttpServletRequest request) {
        MultipartHttpServletRequest multipart = WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class);
        for (String forbidden : FORBIDDEN_NATIVE_FIELDS) {
            if (request.getParameterMap().containsKey(forbidden)
                    || (multipart != null && multipart.getFileMap().containsKey(forbidden))) {
                log.warn("构建插件上传 SO 被拒绝：包含禁止字段={}", forbidden);
                throw new SymbolValidationException(
                        "SYMBOL_TYPE_MISMATCH",
                        "构建上传 SO 接口不接受 buildId、expectedEntries、targetAbi 或 targetElfBuildId",
                        400);
            }
        }
    }
}
