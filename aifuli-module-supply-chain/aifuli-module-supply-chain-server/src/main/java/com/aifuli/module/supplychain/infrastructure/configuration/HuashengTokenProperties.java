package com.aifuli.module.supplychain.infrastructure.configuration;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 华昇履约的唯一Token来源配置，DIRECT只保留隔离账号的原有行为；共用正式账号必须CARDSHOP。
 * 设计：docs/superpowers/specs/2026-11-12-huasheng-single-token-authority-design.md#3-内部http契约与安全。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "aifuli.supply-chain.huasheng-fulfillment")
public class HuashengTokenProperties {
    public enum TokenSource { DIRECT, CARDSHOP }

    private TokenSource tokenSource = TokenSource.DIRECT;
    private String tokenBrokerUrl;
    private int tokenBrokerConnectTimeoutMs = 10_000;
    private int tokenBrokerReadTimeoutMs = 35_000;

    @Override public String toString() { return "HuashengTokenProperties[redacted]"; }
}
