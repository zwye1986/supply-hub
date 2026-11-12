package com.aifuli.framework.security.core.handler;

import com.aifuli.framework.common.exception.enums.GlobalErrorCodeConstants;
import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.framework.common.util.servlet.ServletUtils;
import com.aifuli.framework.security.core.util.SecurityFrameworkUtils;
import com.aifuli.framework.web.core.util.WebFrameworkUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.ExceptionTranslationFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import static com.aifuli.framework.common.biz.system.oauth2.OAuth2TokenConstants.PLATFORM_SSO_EXPIRED;
import static com.aifuli.framework.common.exception.enums.GlobalErrorCodeConstants.UNAUTHORIZED;

/**
 * 访问一个需要认证的 URL 资源，但是此时自己尚未认证（登录）的情况下，返回 {@link GlobalErrorCodeConstants#UNAUTHORIZED} 错误码，从而使前端重定向到登录页
 *
 * 补充：Spring Security 通过 {@link ExceptionTranslationFilter#sendStartAuthentication(HttpServletRequest, HttpServletResponse, FilterChain, AuthenticationException)} 方法，调用当前类
 *
 * 直接安全响应不经过MVC响应处理器，须同步保存实际业务结果供访问审计读取。
 * 设计见 docs/superpowers/specs/2026-10-04-logging-standardization-spec.md#311-servlet安全拒绝与访问审计业务码2026-11-11。
 *
 * @author ruoyi
 */
@Slf4j
@SuppressWarnings("JavadocReference") // 忽略文档引用报错
public class AuthenticationEntryPointImpl implements AuthenticationEntryPoint {

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException e) {
        log.debug("[commence][访问 URL({}) 时，没有登录]", request.getRequestURI(), e);
        CommonResult<?> authenticationError = SecurityFrameworkUtils.getAuthenticationError(request);
        CommonResult<?> result = authenticationError != null
                && PLATFORM_SSO_EXPIRED.getCode().equals(authenticationError.getCode())
                ? authenticationError : CommonResult.error(UNAUTHORIZED);
        WebFrameworkUtils.setCommonResult(request, result);
        ServletUtils.writeJSON(response, result);
    }

}
