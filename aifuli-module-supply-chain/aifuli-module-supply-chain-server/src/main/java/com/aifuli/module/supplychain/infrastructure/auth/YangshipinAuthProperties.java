package com.aifuli.module.supplychain.infrastructure.auth;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 央视频候选签名配置；Q6未确认前默认关闭，不能回退既有HMAC或匿名认证。 */
@ConfigurationProperties(prefix = "aifuli.supply-chain.yangshipin.auth")
@Data
public class YangshipinAuthProperties {
    private boolean enabled;
    private long timestampSkewSeconds = 300;
    private int maxRequestBodyBytes = 1048576;
}
