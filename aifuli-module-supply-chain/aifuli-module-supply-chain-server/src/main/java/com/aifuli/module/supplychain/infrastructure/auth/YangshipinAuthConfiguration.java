package com.aifuli.module.supplychain.infrastructure.auth;

import com.aifuli.module.supplychain.infrastructure.auth.dal.mysql.ProjectCapabilityMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/** 默认无央视频Filter Bean；Q6明确后才通过部署配置启用，路径由协议注册表精确派生。 */
@Configuration
@EnableConfigurationProperties(YangshipinAuthProperties.class)
public class YangshipinAuthConfiguration {
    @Bean
    @ConditionalOnProperty(prefix = "aifuli.supply-chain.yangshipin.auth", name = "enabled", havingValue = "true")
    public FilterRegistrationBean<YangshipinAuthFilter> yangshipinAuthFilter(
            ProjectAppCredentialService credentialService, ProjectCapabilityMapper capabilityMapper,
            ObjectMapper objectMapper, YangshipinAuthProperties properties) {
        if (properties.getTimestampSkewSeconds() <= 0 || properties.getMaxRequestBodyBytes() <= 0
                || properties.getMaxRequestBodyBytes() > 1048576) {
            throw new IllegalStateException("央视频认证时间窗或正文限制配置无效");
        }
        var registration = new FilterRegistrationBean<>(new YangshipinAuthFilter(
                credentialService, capabilityMapper, objectMapper, properties));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        registration.setAsyncSupported(false);
        registration.addUrlPatterns(com.aifuli.module.supplychain.interfaceapi.open.yangshipin.YangshipinApiPaths.PREFIX + "/*");
        return registration;
    }
}
