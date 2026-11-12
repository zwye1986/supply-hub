package com.aifuli.module.movie.framework.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;

import static com.aifuli.module.movie.api.MovieBrowseApi.TOKEN_HEADER;

/**
 * 中台到电影浏览 RPC 的独立认证，不接受用户登录令牌或供应商配置 RPC 令牌替代。
 * 设计：docs/superpowers/specs/2026-11-06-movie-toc-query-design.md#5-内部-rpc-与安全
 */
@Component
public class MovieBrowseRpcAccess {
    /** 动态读取专用令牌及受控本地 HTTPS 例外配置。 */
    private final Environment environment;

    /** 只注入配置源，不缓存密钥快照。 */
    public MovieBrowseRpcAccess(Environment environment) {
        this.environment = environment;
    }

    /** 缺配置、重复认证头、未签名 query 或不安全传输统一拒绝。 */
    public boolean allowed(HttpServletRequest request) {
        String expected = environment.getProperty("movie.browse.rpc-token", "");
        if (expected.isBlank() || expected.length() < 32 || expected.length() > 512
                || (request.getQueryString() != null && !request.getQueryString().isEmpty())) {
            return false;
        }
        if (environment.getProperty("movie.browse.rpc-require-https", Boolean.class, true) && !request.isSecure()) {
            return false;
        }
        var headers = Collections.list(request.getHeaders(TOKEN_HEADER));
        if (headers.size() != 1 || headers.getFirst().length() > 512) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                headers.getFirst().getBytes(StandardCharsets.UTF_8));
    }
}
