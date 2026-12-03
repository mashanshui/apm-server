package com.shanshui.apmserver.memory.internal.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UriUtils;

/** 仅对报告列表签名路径隔离编码字符，保留其他路由的默认防火墙规则。 */
@Configuration
public class MemoryLeakSignaturePathConfiguration {
    /** 不记录签名或报告正文的流程日志。 */
    private static final Logger LOGGER = LoggerFactory.getLogger(MemoryLeakSignaturePathConfiguration.class);
    /** 转交给控制器的单次解码签名。 */
    static final String SIGNATURE_ATTRIBUTE = MemoryLeakSignaturePathConfiguration.class.getName() + ".signature";
    /** 仅接受固定路由、标准 UUID 和单个原始路径段。 */
    private static final Pattern REPORT_PATH = Pattern.compile("^/api/v1/apps/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/memory-leaks/issues/([^/]+)/reports$");
    /** 业务路由中使用的无歧义占位符。 */
    private static final String PLACEHOLDER = "memory-leak-signature";

    /** 容器保留编码斜杠给专用过滤器处理，其他路由仍由 Spring 防火墙拒绝。 */
    @Bean
    public WebServerFactoryCustomizer<TomcatServletWebServerFactory> memoryLeakEncodedSignatureConnector() {
        return factory -> factory.addConnectorCustomizers(connector -> {
            connector.setEncodedSolidusHandling("passthrough");
            connector.setEncodedReverseSolidusHandling("passthrough");
            // 16 KiB UTF-8 签名百分号编码后最多约 48 KiB，预留正常请求头空间。
            if (connector.getProtocolHandler() instanceof AbstractHttp11Protocol<?> protocol) {
                protocol.setMaxHttpRequestHeaderSize(64 * 1024);
            }
            LOGGER.info("内存报告签名路径保留编码字符，其他路径继续使用严格防火墙");
        });
    }

    /** 在安全过滤链前安装仅处理该固定 GET 路由的路径隔离器。 */
    @Bean
    public FilterRegistrationBean<SignaturePathFilter> memoryLeakSignaturePathFilter() {
        // 注册顺序必须早于 Spring Security 的严格路径检查。
        FilterRegistrationBean<SignaturePathFilter> registration = new FilterRegistrationBean<>(new SignaturePathFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    /** 将签名字面值保存为属性，安全链和 MVC 仅看到固定的规范化路由。 */
    static final class SignaturePathFilter extends OncePerRequestFilter {
        /** 不匹配的请求原样交给默认安全链；匹配时只解码一次。 */
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            // 上下文路径用于保留可能存在的部署前缀。
            String context = request.getContextPath();
            // 原始 URI 保留百分号编码，供精确拆分单个签名段。
            String uri = request.getRequestURI();
            if (!"GET".equals(request.getMethod()) || !uri.startsWith(context)) {
                chain.doFilter(request, response);
                return;
            }
            // 固定结构之外的请求必须保持原样进入默认安全链。
            Matcher matcher = REPORT_PATH.matcher(uri.substring(context.length()));
            if (!matcher.matches()) {
                chain.doFilter(request, response);
                return;
            }
            // 只解码一次的签名字面值。
            String signature;
            try {
                signature = UriUtils.decode(matcher.group(2), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ex) {
                LOGGER.warn("内存报告签名 URL 编码无效");
                response.sendError(HttpServletResponse.SC_BAD_REQUEST);
                return;
            }
            // 防火墙与 MVC 使用不含用户签名的固定路由。
            String safePath = "/api/v1/apps/" + matcher.group(1) + "/memory-leaks/issues/" + PLACEHOLDER + "/reports";
            request.setAttribute(SIGNATURE_ATTRIBUTE, signature);
            // 保留认证、会话和查询参数，仅替换路径视图。
            HttpServletRequest wrapped = new HttpServletRequestWrapper(request) {
                /** 安全链只读取固定结构，不将签名解释为路径。 */
                @Override public String getRequestURI() { return context + safePath; }
                /** MVC 仅匹配固定占位符路径。 */
                @Override public String getServletPath() { return safePath; }
                /** 该应用没有额外的路径信息。 */
                @Override public String getPathInfo() { return null; }
            };
            LOGGER.debug("内存报告签名路径已隔离，应用={}", matcher.group(1));
            chain.doFilter(wrapped, response);
        }
    }
}
