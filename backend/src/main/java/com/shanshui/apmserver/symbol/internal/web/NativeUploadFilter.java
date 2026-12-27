package com.shanshui.apmserver.symbol.internal.web;

import com.shanshui.apmserver.identity.api.AppAccessControl;
import com.shanshui.apmserver.identity.api.AppKeyAuthentication;
import com.shanshui.apmserver.identity.api.AuthenticatedApp;
import com.shanshui.apmserver.symbol.api.SymbolStoreUnavailableException;
import com.shanshui.apmserver.symbol.internal.archive.NativeUploadLimiter;
import com.shanshui.apmserver.symbol.internal.storage.SymbolFileStore;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.beans.factory.annotation.Qualifier;
import java.io.IOException;
import java.util.Set;
import java.util.UUID;

/** 安全过滤链之后、DispatcherServlet multipart 解析之前取得 SO 上传许可。 */
@Component
@Order(org.springframework.core.Ordered.LOWEST_PRECEDENCE - 20)
public class NativeUploadFilter extends OncePerRequestFilter {
    /** 过滤器日志对象，仅记录安全阶段信息，不记录凭据或文件内容。 */
    private static final Logger log = LoggerFactory.getLogger(NativeUploadFilter.class);
    /** 请求属性键：单并发接收许可的截止时间纳秒戳。 */
    public static final String REQUEST_ATTR_DEADLINE = "nativeUploadDeadline";
    /** 请求属性键：构建插件路由在过滤器阶段已认证的应用身份。 */
    public static final String REQUEST_ATTR_AUTHENTICATED_APP = "buildSymbolAuthenticatedApp";
    /** 网页管理 SO 上传路由正则。 */
    private static final String WEB_NATIVE_BATCHES_REGEX = "/api/v1/apps/[0-9a-fA-F-]{36}/symbols/native-batches";
    /** 构建插件 SO 上传固定路由。 */
    private static final String BUILD_NATIVE_BATCHES_URI = "/ingest/v1/symbols/native-batches";
    /** 单实例不排队许可，覆盖接收和 Servlet multipart 清理。 */
    private final NativeUploadLimiter limiter = new NativeUploadLimiter();
    /** 网页端权限验证，不读取请求参数或正文。 */
    private final AppAccessControl access;
    /** 构建端 X-App-Key 认证，不读取请求参数或正文。 */
    private final AppKeyAuthentication appKeyAuthentication;
    /** 与正式符号卷相同的暂存磁盘。 */
    private final SymbolFileStore store;
    /** 过滤器错误沿用正式安全 API 响应。 */
    private final HandlerExceptionResolver errors;

    /** 注入公开权限边界、App Key 认证服务及统一错误解析器。 */
    public NativeUploadFilter(AppAccessControl access,
                              AppKeyAuthentication appKeyAuthentication,
                              SymbolFileStore store,
                              @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
        this.access = access;
        this.appKeyAuthentication = appKeyAuthentication;
        this.store = store;
        this.errors = errors;
    }

    /** 仅网页 SO 批次与构建插件 SO 批次走大文件接收预算。 */
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!"POST".equals(request.getMethod())) {
            return true;
        }
        String uri = request.getRequestURI();
        return !BUILD_NATIVE_BATCHES_URI.equals(uri) && !uri.matches(WEB_NATIVE_BATCHES_REGEX);
    }

    /** 先鉴权与磁盘检查，再取得单并发许可并解析正文，结束后自动释放。 */
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            boolean buildUpload = BUILD_NATIVE_BATCHES_URI.equals(request.getRequestURI());
            if (buildUpload) {
                // 在取得单并发许可与解析正文前校验 X-App-Key，避免非法凭据占用槽位与暂存磁盘。
                AuthenticatedApp authenticatedApp = appKeyAuthentication.authenticate(request.getHeader("X-App-Key"));
                request.setAttribute(REQUEST_ATTR_AUTHENTICATED_APP, authenticatedApp);
                log.info("构建插件 SO 上传鉴权通过：appId={}", authenticatedApp.appId());
            } else {
                UUID app = UUID.fromString(request.getRequestURI().split("/")[4]);
                access.requireEdit(app, SecurityContextHolder.getContext().getAuthentication());
            }
            try (var permit = limiter.tryAcquire(store.root())) {
                request.setAttribute(REQUEST_ATTR_DEADLINE, permit.deadlineNanos());
                if (org.springframework.web.util.WebUtils.getNativeRequest(request, org.springframework.web.multipart.MultipartHttpServletRequest.class) != null) {
                    chain.doFilter(request, response);
                } else try (var multipart = new NativeMultipartBody(store)) {
                    Set<String> allowedFields = buildUpload ? NativeMultipartBody.BUILD_PLUGIN_FIELDS : NativeMultipartBody.WEB_FIELDS;
                    chain.doFilter(multipart.parse(request, permit.deadlineNanos(), allowedFields), response);
                }
            }
        } catch (NativeUploadLimiter.BusyException busy) {
            response.setHeader("Retry-After", "30");
            respond(request, response, new SymbolStoreUnavailableException("SO 上传繁忙"));
        } catch (IOException disk) {
            respond(request, response, new SymbolStoreUnavailableException("SO 暂存空间或接收不可用"));
        } catch (RuntimeException failure) { respond(request, response, failure); }
    }

    /** 提前拒绝大正文时明确响应长度，避免客户端将连接中止误解为截断 JSON。 */
    private void respond(HttpServletRequest request, HttpServletResponse response, RuntimeException failure) throws IOException {
        log.warn("SO 请求已拒绝或中止：类别={}", failure.getClass().getSimpleName());
        var buffered = new org.springframework.web.util.ContentCachingResponseWrapper(response);
        if (errors.resolveException(request, buffered, null, failure) == null) throw failure;
        buffered.setHeader("Connection", "close");
        buffered.copyBodyToResponse();
    }
}
