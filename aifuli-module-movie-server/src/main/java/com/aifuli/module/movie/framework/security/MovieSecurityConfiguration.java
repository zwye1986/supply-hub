package com.aifuli.module.movie.framework.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * 独立电影安全边界：仅开放健康检查与八个受专用令牌保护的查询 RPC。
 * 设计：docs/superpowers/specs/2026-11-06-movie-toc-query-design.md#5-内部-rpc-与安全
 */
@Configuration(proxyBeanMethods = false)
public class MovieSecurityConfiguration {

    /** 精确查询路径同用于授权和 CSRF 例外，未知 RPC 与其它 HTTP 方法继续拒绝。 */
    private static final String[] BROWSE_PATHS = {
            "/rpc-api/movie/browse/cities/list", "/rpc-api/movie/browse/films/hot",
            "/rpc-api/movie/browse/films/soon", "/rpc-api/movie/browse/films/detail",
            "/rpc-api/movie/browse/cinemas/list", "/rpc-api/movie/browse/cinemas/detail",
            "/rpc-api/movie/browse/cinemas/schedules", "/rpc-api/movie/browse/films/shows"
    };

    /** 无会话服务认证不依赖浏览器 CSRF；只对明确登记的八条内部路径忽略 CSRF。 */
    @Bean
    public SecurityFilterChain movieSecurityFilterChain(HttpSecurity http, MovieBrowseRpcAccess access) throws Exception {
        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.ignoringRequestMatchers(BROWSE_PATHS))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, failure) -> {
                            response.setStatus(401);
                            response.setContentType("application/json;charset=UTF-8");
                            response.getWriter().write("{\"code\":401,\"msg\":\"电影查询服务认证失败\",\"data\":null}");
                        }))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers("/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.POST, BROWSE_PATHS)
                        .access((authentication, context) -> new AuthorizationDecision(access.allowed(context.getRequest())))
                        .anyRequest().denyAll())
                .build();
    }
}
