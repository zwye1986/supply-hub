package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationDispatchHandler;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationTicketFactory;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentTargetSchemaRegistry;
import com.aifuli.module.supplychain.border.fulfillment.application.singlestep.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes;
import com.aifuli.module.supplychain.border.fulfillment.domain.OperationExecutorPort;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxDeliveryProperties;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxDispatchHandlerRegistry;
import com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort;
import com.aifuli.module.supplychain.infrastructure.security.FrozenCredentialSetResolver;
import com.aifuli.module.supplychain.infrastructure.security.HmacFingerprintPort;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimer;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandler;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandlerRegistry;
import com.aifuli.module.supplychain.infrastructure.timer.TimerEngineProperties;
import com.aifuli.module.supplychain.supplieradapter.CompositeOperationExecutor;
import com.aifuli.module.supplychain.supplieradapter.renyue.RenyueSupplierAdapter;
import com.aifuli.module.supplychain.tradecore.supply.application.MerchantQuotaService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 默认关闭的显式装配与失败关闭门禁；设计：docs/superpowers/specs/2026-11-26-renyue-production-assembly-design.md#3-装配合同。 */
class RenyueProductionAssemblyTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Deps.class, RenyueProductionConfiguration.class, RenyueProductionAssemblyCheck.class);

    @Test void defaultAndFalseDoNotRegisterMetadata() {
        runner.run(context -> assertThat(context).hasNotFailed()
                .doesNotHaveBean(RenyueRechargeV2Metadata.class));
        runner.withPropertyValues("aifuli.supply-chain.suppliers.renyue.assembly-enabled=false")
                .run(context -> assertThat(context).hasNotFailed()
                        .doesNotHaveBean(RenyueRechargeV2Metadata.class));
    }

    @Test void enabledRegistersExactlyOneMetadataAndPassesCheck() {
        runner.withPropertyValues("aifuli.supply-chain.suppliers.renyue.assembly-enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(RenyueRechargeV2Metadata.class);
                    assertThat(context.getBean(AdapterMetadataRegistry.class).require(RenyueSupplierAdapter.TYPE))
                            .isInstanceOf(RenyueRechargeV2Metadata.class);
                });
    }

    @Test void bypassRegistrationWhileDisabledFailsStartup() {
        runner.withBean("bypassRenyue", RenyueRechargeV2Metadata.class)
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasMessageContaining("仁跃生产装配未启用但存在绕过注册"));
    }

    @Test void enabledWithoutMetadataFailsStartup() {
        // 直接构造check验证缺失分支，避免Spring壳重复类型干扰。
        var check = new RenyueProductionAssemblyCheck(true,
                new AdapterMetadataRegistry(List.of()), Deps.executors(), Deps.dependencies(),
                Deps.timerHandlers(), Deps.outboxHandlers(), new TimerEngineProperties(), new OutboxDeliveryProperties());
        org.assertj.core.api.Assertions.assertThatThrownBy(check::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃生产装配不完整");
    }

    @Configuration(proxyBeanMethods = false)
    static class Deps {
        static List<OperationExecutorPort> executors() {
            return List.of(mock(RenyueSupplierAdapter.class, org.mockito.Mockito.CALLS_REAL_METHODS));
        }
        static RenyueProductionAssemblyCheck.Dependencies dependencies() {
            return new RenyueProductionAssemblyCheck.Dependencies(mock(SingleStepFulfillmentRunner.class), mock(FulfillmentOperationTicketFactory.class),
                    mock(SingleStepCheckpointCodec.class), mock(FrozenCredentialSetResolver.class),
                    mock(EnvelopeCryptoPort.class), mock(HmacFingerprintPort.class), new FulfillmentTargetSchemaRegistry(),
                    mock(SingleStepCallbackApplicationService.class), mock(MerchantQuotaService.class),
                    mock(SupplyChainDatabaseClock.class), mock(PersistentTimer.class));
        }
        static PersistentTimerHandler handler(String type) {
            var h = mock(PersistentTimerHandler.class); when(h.taskType()).thenReturn(type); return h;
        }
        static PersistentTimerHandlerRegistry timerHandlers() {
            return new PersistentTimerHandlerRegistry(List.of(
                    handler(FulfillmentTimerTaskTypes.OPERATION_EXECUTE), handler(FulfillmentTimerTaskTypes.SINGLE_STEP_QUERY),
                    handler(FulfillmentTimerTaskTypes.SINGLE_STEP_WATCHDOG), handler(FulfillmentTimerTaskTypes.SINGLE_STEP_PREPARATION_WATCHDOG),
                    handler(FulfillmentTimerTaskTypes.SINGLE_STEP_CAPACITY_WAKE)));
        }
        static OutboxDispatchHandlerRegistry outboxHandlers() {
            var dispatch = mock(FulfillmentOperationDispatchHandler.class);
            when(dispatch.targetName()).thenReturn(com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentOutboxCodes.TARGET_FULFILLMENT_OPERATION_WORKER);
            return new OutboxDispatchHandlerRegistry(List.of(dispatch));
        }
        @Bean AdapterMetadataRegistry registry(List<AdapterMetadata> metadata) { return new AdapterMetadataRegistry(metadata); }
        @Bean List<OperationExecutorPort> executorList() { return executors(); }
        @Bean RenyueProductionAssemblyCheck.Dependencies renyueAssemblyDependencies() { return dependencies(); }
        @Bean PersistentTimerHandlerRegistry timerRegistry() { return timerHandlers(); }
        @Bean OutboxDispatchHandlerRegistry outboxRegistry() { return outboxHandlers(); }
        @Bean TimerEngineProperties timerProperties() { return new TimerEngineProperties(); }
        @Bean OutboxDeliveryProperties outboxProperties() { return new OutboxDeliveryProperties(); }
    }
    private RenyueProductionAssemblyCheck check(List<OperationExecutorPort> executors,
            RenyueProductionAssemblyCheck.Dependencies deps) {
        return new RenyueProductionAssemblyCheck(true,
                new AdapterMetadataRegistry(List.of(new RenyueRechargeV2Metadata())),
                executors, deps, Deps.timerHandlers(), Deps.outboxHandlers(),
                new TimerEngineProperties(), new OutboxDeliveryProperties());
    }

    @Test void missingExecutorFailsStartup() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> check(List.of(), Deps.dependencies()).afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃执行器装配不完整");
    }

    @Test void duplicateExecutorFailsStartup() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> check(List.of(Deps.executors().getFirst(), Deps.executors().getFirst()),
                        Deps.dependencies()).afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃执行器装配不完整");
    }

    @Test void wrongTypeExecutorFailsStartup() {
        var wrong = mock(OperationExecutorPort.class);
        when(wrong.supports(RenyueSupplierAdapter.TYPE)).thenReturn(true);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> check(List.of(wrong), Deps.dependencies()).afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃执行器装配不完整");
    }

    @Test void compositeIsExcludedFromUniqueness() {
        var concrete = Deps.executors().getFirst();
        var composite = new CompositeOperationExecutor(List.of(concrete));
        org.assertj.core.api.Assertions.assertThatCode(
                () -> check(List.of(composite, concrete), Deps.dependencies()).afterSingletonsInstantiated())
                .doesNotThrowAnyException();
    }

    @Test void missingDependencyFailsStartup() {
        var broken = new RenyueProductionAssemblyCheck.Dependencies(null, Deps.dependencies().tickets(),
                Deps.dependencies().codec(), Deps.dependencies().frozenCredentials(), Deps.dependencies().envelopeCrypto(),
                Deps.dependencies().fingerprint(), Deps.dependencies().targetSchemas(), Deps.dependencies().callback(),
                Deps.dependencies().merchantQuota(), Deps.dependencies().clock(), Deps.dependencies().timer());
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> check(Deps.executors(), broken).afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃运行依赖不完整");
    }
    @Test void missingTimerHandlerFailsStartup() {
        var partial = new PersistentTimerHandlerRegistry(List.of(
                Deps.handler(FulfillmentTimerTaskTypes.OPERATION_EXECUTE)));
        var c = new RenyueProductionAssemblyCheck(true,
                new AdapterMetadataRegistry(List.of(new RenyueRechargeV2Metadata())),
                Deps.executors(), Deps.dependencies(), partial, Deps.outboxHandlers(),
                new TimerEngineProperties(), new OutboxDeliveryProperties());
        org.assertj.core.api.Assertions.assertThatThrownBy(c::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test void missingOutboxDispatchHandlerFailsStartup() {
        var c = new RenyueProductionAssemblyCheck(true,
                new AdapterMetadataRegistry(List.of(new RenyueRechargeV2Metadata())),
                Deps.executors(), Deps.dependencies(), Deps.timerHandlers(),
                new OutboxDispatchHandlerRegistry(List.of()),
                new TimerEngineProperties(), new OutboxDeliveryProperties());
        org.assertj.core.api.Assertions.assertThatThrownBy(c::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃首次执行调度链不完整");
    }

    @Test void disabledTimerOrOutboxFailsStartup() {
        var timerOff = new TimerEngineProperties(); timerOff.setEnabled(false);
        var c1 = new RenyueProductionAssemblyCheck(true,
                new AdapterMetadataRegistry(List.of(new RenyueRechargeV2Metadata())),
                Deps.executors(), Deps.dependencies(), Deps.timerHandlers(), Deps.outboxHandlers(),
                timerOff, new OutboxDeliveryProperties());
        org.assertj.core.api.Assertions.assertThatThrownBy(c1::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃调度引擎未启用");
        var outboxOff = new OutboxDeliveryProperties(); outboxOff.setEnabled(false);
        var c2 = new RenyueProductionAssemblyCheck(true,
                new AdapterMetadataRegistry(List.of(new RenyueRechargeV2Metadata())),
                Deps.executors(), Deps.dependencies(), Deps.timerHandlers(), Deps.outboxHandlers(),
                new TimerEngineProperties(), outboxOff);
        org.assertj.core.api.Assertions.assertThatThrownBy(c2::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("仁跃调度引擎未启用");
    }
}
