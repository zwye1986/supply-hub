package com.aifuli.module.supplychain.supplieradapter.metadata;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationTicketFactory;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentTargetSchemaRegistry;
import com.aifuli.module.supplychain.border.fulfillment.application.singlestep.*;
import com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort;
import com.aifuli.module.supplychain.infrastructure.security.FrozenCredentialSetResolver;
import com.aifuli.module.supplychain.infrastructure.security.HmacFingerprintPort;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimer;
import com.aifuli.module.supplychain.tradecore.supply.application.MerchantQuotaService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 仁跃生产装配唯一启用入口：默认关闭，true才显式注册唯一Metadata。
 * 装配不等于供给许可；新单资格仍由发布配置/白名单/额度与独立准入控制。
 * 设计：docs/superpowers/specs/2026-11-26-renyue-production-assembly-design.md#31-唯一启用入口。
 */
@Configuration(proxyBeanMethods = false)
public class RenyueProductionConfiguration {

    @Bean
    @ConditionalOnProperty(name = "aifuli.supply-chain.suppliers.renyue.assembly-enabled", havingValue = "true", matchIfMissing = false)
    public RenyueRechargeV2Metadata renyueRechargeV2Metadata() {
        return new RenyueRechargeV2Metadata();
    }
    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean(RenyueProductionAssemblyCheck.Dependencies.class)
    public RenyueProductionAssemblyCheck.Dependencies renyueAssemblyDependencies(
            SingleStepFulfillmentRunner runner, FulfillmentOperationTicketFactory tickets,
            SingleStepCheckpointCodec codec, FrozenCredentialSetResolver frozenCredentials,
            EnvelopeCryptoPort envelopeCrypto, HmacFingerprintPort fingerprint,
            FulfillmentTargetSchemaRegistry targetSchemas, SingleStepCallbackApplicationService callback,
            MerchantQuotaService merchantQuota, SupplyChainDatabaseClock clock, PersistentTimer timer) {
        return new RenyueProductionAssemblyCheck.Dependencies(runner, tickets, codec, frozenCredentials,
                envelopeCrypto, fingerprint, targetSchemas, callback, merchantQuota, clock, timer);
    }
}
