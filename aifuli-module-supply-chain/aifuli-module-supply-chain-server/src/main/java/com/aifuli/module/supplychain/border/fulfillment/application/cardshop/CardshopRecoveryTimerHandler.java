package com.aifuli.module.supplychain.border.fulfillment.application.cardshop;

import com.aifuli.module.supplychain.infrastructure.timer.*;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.ObjectProvider;

/** 原单恢复Timer入口；任务重投只查询，不得复用首次create。设计见卡管聚合接入详细设计§6.2。 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "aifuli.supply-chain.cardshop-fulfillment.enabled", havingValue = "true")
public class CardshopRecoveryTimerHandler implements PersistentTimerHandler {
    private final ObjectProvider<CardshopRecoveryService> recovery;
    @Override public String taskType() { return CardshopFulfillmentLifecycle.RECOVERY_TASK; }
    @Override public String handle(TimerTaskContext context, JsonNode payload) {
        if (!payload.path("operationNo").isTextual() || !payload.path("generation").isIntegralNumber()
                || !payload.path("generation").canConvertToLong()) throw new IllegalArgumentException("卡管恢复任务身份缺失");
        return recovery.getObject().run(payload.get("operationNo").textValue(), true, payload.get("generation").longValue(),
                payload.path("originTraceId").asText(null));
    }
}
