package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationDispatchHandler;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationTicketFactory;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentTargetSchemaRegistry;
import com.aifuli.module.supplychain.border.fulfillment.application.singlestep.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.OperationExecutorPort;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxDeliveryProperties;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxDispatchHandlerRegistry;
import com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort;
import com.aifuli.module.supplychain.infrastructure.security.FrozenCredentialSetResolver;
import com.aifuli.module.supplychain.infrastructure.security.HmacFingerprintPort;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimer;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandlerRegistry;
import com.aifuli.module.supplychain.infrastructure.timer.TimerEngineProperties;
import com.aifuli.module.supplychain.supplieradapter.CompositeOperationExecutor;
import com.aifuli.module.supplychain.supplieradapter.renyue.RenyueSupplierAdapter;
import com.aifuli.module.supplychain.tradecore.supply.application.MerchantQuotaService;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 仁跃生产装配失败关闭检查：不查库、不发HTTP、不创建任务；固定安全错误信息。
 * 设计：docs/superpowers/specs/2026-11-26-renyue-production-assembly-design.md#32-失败关闭。
 */
@Component
public class RenyueProductionAssemblyCheck implements SmartInitializingSingleton {

    /** 单步运行依赖聚合；只证明Bean存在，不证明数据库/配置可用。 */
    public record Dependencies(SingleStepFulfillmentRunner runner, FulfillmentOperationTicketFactory tickets,
                               SingleStepCheckpointCodec codec, FrozenCredentialSetResolver frozenCredentials,
                               EnvelopeCryptoPort envelopeCrypto, HmacFingerprintPort fingerprint,
                               FulfillmentTargetSchemaRegistry targetSchemas, SingleStepCallbackApplicationService callback,
                               MerchantQuotaService merchantQuota, SupplyChainDatabaseClock clock, PersistentTimer timer) { }

    private final boolean enabled;
    private final AdapterMetadataRegistry registry;
    private final List<OperationExecutorPort> executors;
    private final Dependencies dependencies;
    private final PersistentTimerHandlerRegistry timerHandlers;
    private final OutboxDispatchHandlerRegistry outboxHandlers;
    private final TimerEngineProperties timerProperties;
    private final OutboxDeliveryProperties outboxProperties;

    public RenyueProductionAssemblyCheck(
            @Value("${aifuli.supply-chain.suppliers.renyue.assembly-enabled:false}") boolean enabled,
            AdapterMetadataRegistry registry, List<OperationExecutorPort> executors, Dependencies dependencies,
            PersistentTimerHandlerRegistry timerHandlers, OutboxDispatchHandlerRegistry outboxHandlers,
            TimerEngineProperties timerProperties, OutboxDeliveryProperties outboxProperties) {
        this.enabled = enabled;
        this.registry = registry;
        this.executors = executors;
        this.dependencies = dependencies;
        this.timerHandlers = timerHandlers;
        this.outboxHandlers = outboxHandlers;
        this.timerProperties = timerProperties;
        this.outboxProperties = outboxProperties;
    }

    @Override
    public void afterSingletonsInstantiated() {
        long count = registry.all().stream()
                .filter(m -> RenyueSupplierAdapter.TYPE.equals(m.adapterType())).count();
        if (!enabled) {
            if (count > 0) throw new IllegalStateException("仁跃生产装配未启用但存在绕过注册");
            return;
        }
        if (count != 1 || !(registry.require(RenyueSupplierAdapter.TYPE) instanceof RenyueRechargeV2Metadata)) {
            throw new IllegalStateException("仁跃生产装配不完整");
        }
        var concrete = executors.stream()
                .filter(java.util.Objects::nonNull)
                .filter(e -> !(e instanceof CompositeOperationExecutor))
                .filter(e -> e.supports(RenyueSupplierAdapter.TYPE))
                .toList();
        if (concrete.size() != 1 || !(concrete.get(0) instanceof RenyueSupplierAdapter)) {
            throw new IllegalStateException("仁跃执行器装配不完整");
        }
        if (dependencies == null || dependencies.runner() == null || dependencies.tickets() == null
                || dependencies.codec() == null || dependencies.frozenCredentials() == null
                || dependencies.envelopeCrypto() == null || dependencies.fingerprint() == null
                || dependencies.targetSchemas() == null || dependencies.callback() == null
                || dependencies.merchantQuota() == null || dependencies.clock() == null || dependencies.timer() == null) {
            throw new IllegalStateException("仁跃运行依赖不完整");
        }
        for (String taskType : List.of(
                com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes.OPERATION_EXECUTE,
                com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes.SINGLE_STEP_QUERY,
                com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes.SINGLE_STEP_WATCHDOG,
                com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes.SINGLE_STEP_PREPARATION_WATCHDOG,
                com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes.SINGLE_STEP_CAPACITY_WAKE)) {
            timerHandlers.require(taskType);
        }
        var dispatch = outboxHandlers.find(
                com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentOutboxCodes.TARGET_FULFILLMENT_OPERATION_WORKER);
        if (!(dispatch instanceof FulfillmentOperationDispatchHandler)) {
            throw new IllegalStateException("仁跃首次执行调度链不完整");
        }
        if (!timerProperties.isEnabled() || !outboxProperties.isEnabled()) {
            throw new IllegalStateException("仁跃调度引擎未启用");
        }
    }
}
