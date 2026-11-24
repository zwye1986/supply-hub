package com.aifuli.module.supplychain.infrastructure.configuration;

import com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy;
import com.aifuli.module.supplychain.infrastructure.token.cardshop.CardshopTokenManager;
import com.aifuli.module.supplychain.supplieradapter.cardshop.*;
import com.aifuli.module.supplychain.supplieradapter.metadata.*;
import com.aifuli.module.supplychain.border.fulfillment.application.cardshop.*;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** 默认不开放卡管类型或恢复任务；显式装配不触发网络、任务或下单。 */
class CardshopFulfillmentConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(CardshopFulfillmentConfiguration.class)
            .withBean(SupplierEndpointPolicy.class, () -> new SupplierEndpointPolicy(new MockEnvironment()))
            .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
            .withBean(RedissonClient.class, () -> mock(RedissonClient.class));

    @Test void absentOrFalsePropertyDoesNotRegisterCardshop() {
        runner.run(context -> assertThat(context).doesNotHaveBean(CardshopOrderV1Metadata.class)
                .doesNotHaveBean(CardshopOperationExecutor.class).doesNotHaveBean(CardshopTokenManager.class));
        runner.withPropertyValues("aifuli.supply-chain.cardshop-fulfillment.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(CardshopOrderV1Metadata.class)
                        .doesNotHaveBean(CardshopOperationExecutor.class).doesNotHaveBean(CardshopHttpClient.class));
    }

    @Test void explicitEnableRegistersRealExecutorAndMetadataWithoutNetwork() {
        runner.withPropertyValues("aifuli.supply-chain.cardshop-fulfillment.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(CardshopOperationExecutor.class).hasSingleBean(CardshopHttpClient.class)
                    .hasSingleBean(CardshopTokenManager.class).hasSingleBean(CardshopOrderV1Metadata.class);
            var registry = new AdapterMetadataRegistry(context.getBeansOfType(AdapterMetadata.class).values().stream().toList());
            assertThat(registry.require(CardshopOrderV1Metadata.TYPE)).isSameAs(context.getBean(CardshopOrderV1Metadata.class));
        });
    }

    @Test void disabledRecoveryDoesNotRequireDatabaseCryptoOrTimerBeans() {
        var recovery = new ApplicationContextRunner().withUserConfiguration(CardshopFulfillmentLifecycle.class,
                CardshopCheckpointCodec.class, CardshopRecoveryService.class, CardshopRecoveryTimerHandler.class,
                CardshopCaseService.class, CardshopCaseTimerHandler.class);
        recovery.run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(CardshopFulfillmentLifecycle.class)
                .doesNotHaveBean(CardshopCheckpointCodec.class).doesNotHaveBean(CardshopRecoveryService.class)
                .doesNotHaveBean(CardshopRecoveryTimerHandler.class).doesNotHaveBean(CardshopCaseService.class)
                .doesNotHaveBean(CardshopCaseTimerHandler.class));
        recovery.withPropertyValues("aifuli.supply-chain.cardshop-fulfillment.enabled=false").run(context ->
                assertThat(context).hasNotFailed().doesNotHaveBean(CardshopRecoveryTimerHandler.class));
    }
}
