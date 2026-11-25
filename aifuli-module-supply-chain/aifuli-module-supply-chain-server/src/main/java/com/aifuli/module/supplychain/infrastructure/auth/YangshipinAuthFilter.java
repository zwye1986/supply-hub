package com.aifuli.module.supplychain.infrastructure.auth;

import com.aifuli.module.supplychain.infrastructure.auth.dal.mysql.ProjectCapabilityMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Enumeration;
import java.util.Map;

/**
 * 央视频独立认证，不参与既有HMAC回退。因Q6动作绑定尚未确认，默认不注册；
 * 若配置开启也只按PDF候选算法验证，不能视为正式联调验收。
 */
public class YangshipinAuthFilter extends OncePerRequestFilter {
    public static final String CAPABILITY_SCENIC_TICKET = "SCENIC_TICKET";
    private final ProjectAppCredentialService credentialService;
    private final ProjectCapabilityMapper capabilityMapper;
    private final ObjectMapper objectMapper;
    private final YangshipinAuthProperties properties;
    private final Clock clock;

    public YangshipinAuthFilter(ProjectAppCredentialService credentialService,
                                ProjectCapabilityMapper capabilityMapper, ObjectMapper objectMapper,
                                YangshipinAuthProperties properties) {
        this.credentialService = credentialService;
        this.capabilityMapper = capabilityMapper;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.clock = Clock.systemUTC();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        YangshipinCallContextHolder.clear();
        try {
            CachedBodyHttpServletRequestWrapper wrapped = new CachedBodyHttpServletRequestWrapper(
                    request, properties.getMaxRequestBodyBytes());
            String appId = header(wrapped, "app_id", 128);
            String signature = header(wrapped, "signature", 32);
            long timestamp = Long.parseLong(header(wrapped, "timestamp", 20));
            long now = clock.instant().getEpochSecond();
            if (timestamp < now - properties.getTimestampSkewSeconds()
                    || timestamp > now + properties.getTimestampSkewSeconds()) throw new SecurityException();
            // 候选PDF没有keyVersion，只能使用应用当前版本；轮换规则未确认前不能猜测尝试GRACE版本。
            var application = credentialService.authenticateCurrent(appId);
            String expected = YangshipinCandidateSigner.sign(application.appKey(), wrapped.getQueryString(),
                    wrapped.bodyForDigest(), timestamp);
            if (!YangshipinCandidateSigner.matches(expected, signature)) throw new SecurityException();
            var capability = capabilityMapper.selectByProjectIdAndCode(application.projectId(), CAPABILITY_SCENIC_TICKET);
            if (capability == null || !ProjectAuthStatus.ENABLED.matches(capability.getStatus())) throw new SecurityException();
            YangshipinCallContextHolder.set(new YangshipinCallContextHolder.Context(
                    application.projectId(), application.buyerId(), application.appId(), application.keyVersion()));
            filterChain.doFilter(wrapped, response);
        } catch (Exception exception) {
            if (response.isCommitted()) throw exception;
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setHeader("Cache-Control", "no-store");
            objectMapper.writeValue(response.getWriter(), Map.of("status", 401, "message", "认证失败"));
        } finally {
            YangshipinCallContextHolder.clear();
        }
    }

    private static String header(HttpServletRequest request, String name, int maxLength) {
        Enumeration<String> values = request.getHeaders(name);
        if (values == null || !values.hasMoreElements()) throw new SecurityException();
        String value = values.nextElement();
        if (values.hasMoreElements() || value == null || value.isBlank() || value.length() > maxLength
                || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) throw new SecurityException();
        return value;
    }
}
