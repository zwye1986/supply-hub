package com.aifuli.module.supplychain.infrastructure.configuration;

import com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy;
import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService;
import org.springframework.beans.factory.ObjectProvider;
import com.aifuli.module.supplychain.infrastructure.token.cardshop.CardshopTokenManager;
import com.aifuli.module.supplychain.supplieradapter.cardshop.*;
import com.aifuli.module.supplychain.supplieradapter.metadata.CardshopOrderV1Metadata;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 卡管T7组件显式装配，默认关闭；T8资产往返和T9持久恢复完成前禁止真实新单。
 * 复用既有元数据/执行器列表注册，不接入华昇任务或Token来源。
 * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#61-元数据和冻结执行参数。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name="aifuli.supply-chain.cardshop-fulfillment.enabled", havingValue="true", matchIfMissing=false)
public class CardshopFulfillmentConfiguration {
    private static final String CONFIG_PREFIX = "aifuli.supply-chain.cardshop-fulfillment.";

    @Bean public CardshopOrderV1Metadata cardshopOrderV1Metadata() { return new CardshopOrderV1Metadata(); }
    @Bean public CardshopProtocol cardshopProtocol() { return new CardshopProtocol(); }
    @Bean public CardshopHttpClient cardshopHttpClient(SupplierEndpointPolicy policy, Environment environment) {
        return new CardshopHttpClient(policy, environment.getProperty(CONFIG_PREFIX + "private-endpoint"),
                environment.getProperty(CONFIG_PREFIX + "private-ip"));
    }
    @Bean public CardshopTokenManager cardshopTokenManager(StringRedisTemplate redis, RedissonClient redisson, CardshopHttpClient http) {
        return new CardshopTokenManager(redis,redisson,http);
    }
    @Bean public CardshopOperationExecutor cardshopOperationExecutor(CardshopHttpClient http, CardshopTokenManager tokens,
            CardshopProtocol protocol, ObjectProvider<SupplierCallEvidenceService> audit) {
        return new CardshopOperationExecutor(http, tokens, protocol, audit.getIfAvailable());
    }
}
