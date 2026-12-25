package com.shanshui.apmserver.identity.internal.config;

import com.shanshui.apmserver.platform.api.ApiErrorResponse;
import com.shanshui.apmserver.identity.internal.security.AppUserDetailsService;
import com.shanshui.apmserver.identity.internal.security.QueryTokenFilter;
import com.shanshui.apmserver.platform.api.JsonResponseWriter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import com.shanshui.apmserver.identity.internal.security.AccountPasswordEncoder;
import com.shanshui.apmserver.identity.internal.persistence.AppUserRepository;
import com.shanshui.apmserver.identity.internal.security.ActiveUserSessionFilter;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.CompositeSessionAuthenticationStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import java.util.List;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.core.annotation.Order;
import org.springframework.boot.web.servlet.FilterRegistrationBean;

/** 单进程应用的全局 HTTP Security 装配。 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new AccountPasswordEncoder();
    }

    @Bean
    public SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    public CookieCsrfTokenRepository csrfTokenRepository() {
        return CookieCsrfTokenRepository.withHttpOnlyFalse();
    }

    /** 手动登录与网页安全链共用认证后策略，先轮换会话再清除旧 CSRF。 */
    @Bean
    public SessionAuthenticationStrategy sessionAuthenticationStrategy(CookieCsrfTokenRepository repository) {
        // 与 SPA 的明文 Cookie/请求头约定保持一致。
        CsrfAuthenticationStrategy csrfStrategy = new CsrfAuthenticationStrategy(repository);
        csrfStrategy.setRequestHandler(new CsrfTokenRequestAttributeHandler());
        return new CompositeSessionAuthenticationStrategy(List.of(
                new ChangeSessionIdAuthenticationStrategy(), csrfStrategy));
    }

    @Bean
    public AuthenticationManager authenticationManager(AppUserDetailsService detailsService,
                                                       PasswordEncoder passwordEncoder) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(detailsService);
        provider.setPasswordEncoder(passwordEncoder);
        return new org.springframework.security.authentication.ProviderManager(provider);
    }

    @Bean
    public FilterRegistrationBean<QueryTokenFilter> queryTokenFilterRegistration(QueryTokenFilter filter) {
        // 该过滤器只属于 Agent 安全链，禁止作为 Servlet 全局过滤器注册。
        FilterRegistrationBean<QueryTokenFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    @Order(1)
    public SecurityFilterChain agentSecurityFilterChain(HttpSecurity http,
                                                        QueryTokenFilter queryTokenFilter,
                                                        JsonResponseWriter responseWriter) throws Exception {
        http.securityMatcher("/api/agent/v1/**")
                .securityContext(security -> security.securityContextRepository(new NullSecurityContextRepository()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .addFilterBefore(queryTokenFilter, UsernamePasswordAuthenticationFilter.class)
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint((request, response, exception) ->
                        responseWriter.write(response, HttpStatus.UNAUTHORIZED,
                                ApiErrorResponse.of("QUERY_TOKEN_INVALID", "应用查询 Token 无效", false, null))));
        return http.build();
    }

    @Bean
    @Order(2)
    public SecurityFilterChain securityFilterChain(HttpSecurity http, AppUserRepository users,
                                                   SecurityContextRepository securityContextRepository,
                                                   CookieCsrfTokenRepository csrfRepository,
                                                   SessionAuthenticationStrategy sessionAuthenticationStrategy,
                                                   JsonResponseWriter responseWriter) throws Exception {
        CsrfTokenRequestAttributeHandler csrfRequestHandler = new CsrfTokenRequestAttributeHandler() {
            /** SO 大文件写入只接受请求头，不能为查找 CSRF 参数而先解析正文。 */
            @Override
            public String resolveCsrfTokenValue(jakarta.servlet.http.HttpServletRequest request,
                                                org.springframework.security.web.csrf.CsrfToken token) {
                if (request.getRequestURI().endsWith("/symbols/native-batches")) return request.getHeader(token.getHeaderName());
                return super.resolveCsrfTokenValue(request, token);
            }
        };
        http.addFilterBefore(new ActiveUserSessionFilter(users, responseWriter), CsrfFilter.class)
                .securityContext(security -> security.securityContextRepository(securityContextRepository))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED)
                        .sessionAuthenticationStrategy(sessionAuthenticationStrategy))
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfRepository)
                        .csrfTokenRequestHandler(csrfRequestHandler)
                        .ignoringRequestMatchers("/ingest/**"))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/v1/auth/login", "/api/v1/session", "/actuator/health", "/error", "/ingest/**").permitAll()
                        .anyRequest().authenticated())
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, exception) -> responseWriter.write(
                                response, HttpStatus.UNAUTHORIZED,
                                ApiErrorResponse.of("AUTH_REQUIRED", "请先登录", false, null)))
                        .accessDeniedHandler((request, response, exception) -> responseWriter.write(
                                response, HttpStatus.FORBIDDEN,
                                ApiErrorResponse.of("FORBIDDEN", "当前账号没有执行该操作的权限", false, null))));
        return http.build();
    }
}
