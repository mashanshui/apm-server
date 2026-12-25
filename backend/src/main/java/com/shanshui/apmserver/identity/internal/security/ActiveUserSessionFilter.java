package com.shanshui.apmserver.identity.internal.security;

import com.shanshui.apmserver.identity.internal.domain.UserStatus;
import com.shanshui.apmserver.identity.internal.persistence.AppUserRepository;
import com.shanshui.apmserver.platform.api.ApiErrorResponse;
import com.shanshui.apmserver.platform.api.JsonResponseWriter;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** 仅在网页安全链恢复身份后执行，不依赖会话存储方式。 */
public final class ActiveUserSessionFilter extends OncePerRequestFilter {
    /** 管理接口在 CSRF 校验之前识别缺失或已被物理删除的会话。 */
    private static final RequestMatcher MANAGEMENT = new OrRequestMatcher(
            PathPatternRequestMatcher.pathPattern("/api/v1/admin/users/**"),
            PathPatternRequestMatcher.pathPattern("/api/v1/apps/{appId}/members/**"));
    /** 认证状态查询。 */
    private final AppUserRepository users;
    /** 统一错误响应。 */
    private final JsonResponseWriter writer;

    /** 由安全链直接创建，避免容器重复注册。 */
    public ActiveUserSessionFilter(AppUserRepository users, JsonResponseWriter writer) {
        this.users = users;
        this.writer = writer;
    }

    /** 在业务执行前撤销失效会话。 */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // 上报请求不依赖网页身份。
        if (!request.getServletPath().startsWith("/ingest/")) {
            // 当前请求恢复的会话身份。
            var auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth == null || !auth.isAuthenticated()) {
                if (MANAGEMENT.matches(request)) {
                    writer.write(response, HttpStatus.UNAUTHORIZED, ApiErrorResponse.of("AUTH_REQUIRED", "请先登录", false, null));
                    return;
                }
            } else if (auth.getPrincipal() instanceof AppUserPrincipal user
                    && !users.existsByIdAndStatusAndSessionVersion(user.getUserId(), UserStatus.ACTIVE, user.getSessionVersion())) {
                SecurityContextHolder.clearContext();
                // 只销毁已有会话。
                var session = request.getSession(false);
                if (session != null) session.invalidate();
                LoggerFactory.getLogger(getClass()).info("已拒绝失效会话 userId={}", user.getUserId());
                writer.write(response, HttpStatus.UNAUTHORIZED, ApiErrorResponse.of("AUTH_REQUIRED", "请先登录", false, null));
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
