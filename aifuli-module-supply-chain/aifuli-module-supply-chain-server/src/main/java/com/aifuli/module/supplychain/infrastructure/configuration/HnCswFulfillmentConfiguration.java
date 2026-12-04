package com.aifuli.module.supplychain.infrastructure.configuration;

import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationDispatchHandler;
import com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes;
import com.aifuli.module.supplychain.border.fulfillment.domain.OperationExecutorPort;
import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxDeliveryProperties;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxDispatchHandlerRegistry;
import com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandlerRegistry;
import com.aifuli.module.supplychain.infrastructure.timer.TimerEngineProperties;
import com.aifuli.module.supplychain.supplieradapter.CompositeOperationExecutor;
import com.aifuli.module.supplychain.supplieradapter.hncsw.HnCswSupplierAdapter;
import com.aifuli.module.supplychain.supplieradapter.metadata.AdapterMetadataRegistry;
import com.aifuli.module.supplychain.supplieradapter.metadata.HnCswRechargeV1Metadata;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/** 湖南适配器显式装配；默认不提供协议元数据，也不开放任何商品或商户。设计：docs/superpowers/specs/2026-12-01-hn-csw-direct-recharge-design.md#2-独立商户连接器和原单。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "aifuli.supply-chain.hn-csw-fulfillment.enabled", havingValue = "true", matchIfMissing = false)
public class HnCswFulfillmentConfiguration {
    @Bean HnCswRechargeV1Metadata hnCswRechargeV1Metadata() { return new HnCswRechargeV1Metadata(); }

    @Bean HnCswSupplierAdapter hnCswSupplierAdapter(SupplierEndpointPolicy endpoints, SupplierCallEvidenceService audit) {
        return new HnCswSupplierAdapter(endpoints, audit);
    }

    /** 只检查进程内装配和配置，不读库、不发供应商请求、不伪装生产业务准入。 */
    @Bean SmartInitializingSingleton hnCswDependencies(List<OperationExecutorPort> executors,
            AdapterMetadataRegistry metadata, PersistentTimerHandlerRegistry timers,
            OutboxDispatchHandlerRegistry outbox, TimerEngineProperties timerProperties, OutboxDeliveryProperties outboxProperties) {
        return () -> {
            long supported = executors.stream().filter(item -> !(item instanceof CompositeOperationExecutor) && item.supports(HnCswSupplierAdapter.TYPE)).count();
            if (supported != 1 || !(metadata.require(HnCswSupplierAdapter.TYPE) instanceof HnCswRechargeV1Metadata)
                    || !timerProperties.isEnabled() || !outboxProperties.isEnabled()) throw new IllegalStateException("湖南履约装配不完整");
            for (String type : List.of(FulfillmentTimerTaskTypes.OPERATION_EXECUTE, FulfillmentTimerTaskTypes.SINGLE_STEP_QUERY,
                    FulfillmentTimerTaskTypes.SINGLE_STEP_WATCHDOG, FulfillmentTimerTaskTypes.SINGLE_STEP_PREPARATION_WATCHDOG,
                    FulfillmentTimerTaskTypes.SINGLE_STEP_CAPACITY_WAKE)) timers.require(type);
            if (!(outbox.find(FulfillmentOperationDispatchHandler.TARGET_NAME) instanceof FulfillmentOperationDispatchHandler))
                throw new IllegalStateException("湖南履约缺少原单 Outbox 调度链");
        };
    }
}
