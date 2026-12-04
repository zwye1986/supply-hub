package com.aifuli.module.supplychain.infrastructure.configuration;

import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationDispatchHandler;
import com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes;
import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxDeliveryProperties;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxDispatchHandlerRegistry;
import com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandler;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandlerRegistry;
import com.aifuli.module.supplychain.infrastructure.timer.TimerEngineProperties;
import com.aifuli.module.supplychain.supplieradapter.CompositeOperationExecutor;
import com.aifuli.module.supplychain.supplieradapter.hncsw.HnCswSupplierAdapter;
import com.aifuli.module.supplychain.supplieradapter.metadata.AdapterMetadataRegistry;
import com.aifuli.module.supplychain.supplieradapter.metadata.HnCswRechargeV1Metadata;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 装配测试不读数据库、不启动调度，也不发实际请求。 */
class HnCswFulfillmentConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(HnCswFulfillmentConfiguration.class, AdapterMetadataRegistry.class, CompositeOperationExecutor.class)
            .withBean(SupplierEndpointPolicy.class, () -> mock(SupplierEndpointPolicy.class))
            .withBean(SupplierCallEvidenceService.class, () -> mock(SupplierCallEvidenceService.class))
            .withBean(TimerEngineProperties.class, TimerEngineProperties::new)
            .withBean(OutboxDeliveryProperties.class, OutboxDeliveryProperties::new)
            .withBean(OutboxDispatchHandlerRegistry.class, () -> {
                var handler = mock(FulfillmentOperationDispatchHandler.class);
                when(handler.targetName()).thenReturn(FulfillmentOperationDispatchHandler.TARGET_NAME);
                return new OutboxDispatchHandlerRegistry(List.of(handler));
            });

    @Test void notEnabledByDefault() {
        runner.run(context -> assertThat(context).doesNotHaveBean(HnCswSupplierAdapter.class).doesNotHaveBean(HnCswRechargeV1Metadata.class));
    }

    @Test void explicitEnableRequiresRecoveryHandlers() {
        var enabled = runner.withPropertyValues("aifuli.supply-chain.hn-csw-fulfillment.enabled=true");
        enabled.withBean(PersistentTimerHandlerRegistry.class, () -> new PersistentTimerHandlerRegistry(List.of()))
                .run(context -> assertThat(context.getStartupFailure()).hasMessageContaining("No PersistentTimerHandler"));
        enabled.withBean(PersistentTimerHandlerRegistry.class, () -> new PersistentTimerHandlerRegistry(Stream.of(
                FulfillmentTimerTaskTypes.OPERATION_EXECUTE, FulfillmentTimerTaskTypes.SINGLE_STEP_QUERY,
                FulfillmentTimerTaskTypes.SINGLE_STEP_WATCHDOG, FulfillmentTimerTaskTypes.SINGLE_STEP_PREPARATION_WATCHDOG,
                FulfillmentTimerTaskTypes.SINGLE_STEP_CAPACITY_WAKE).map(type -> {
                    var handler = mock(PersistentTimerHandler.class);
                    when(handler.taskType()).thenReturn(type);
                    return handler;
                }).toList())).run(context -> {
                    assertThat(context).hasSingleBean(HnCswSupplierAdapter.class).hasSingleBean(HnCswRechargeV1Metadata.class);
                    assertThat(context.getBean(CompositeOperationExecutor.class).supports(HnCswSupplierAdapter.TYPE)).isTrue();
                });
    }
}
