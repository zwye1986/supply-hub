package com.aifuli.module.supplychain.border.fulfillment.application.cardshop;

import com.aifuli.module.supplychain.infrastructure.timer.*;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 卡管人工查询和到期收尾共享持久动作标记，不使用自动恢复或华昇执行器。设计见卡管接入§6.3。 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "aifuli.supply-chain.cardshop-fulfillment.enabled", havingValue = "true")
public class CardshopCaseTimerHandler implements PersistentTimerHandler {
    private final ObjectProvider<CardshopCaseService> service;
    @Override public String taskType() { return CardshopCaseService.VERIFY_TASK; }
    @Override public String handle(TimerTaskContext context, JsonNode payload) {
        if (!payload.path("actionNo").isTextual() || payload.path("actionNo").textValue().isBlank()) throw new IllegalArgumentException("核实动作编号必需");
        return service.getObject().execute(payload.path("actionNo").textValue(), payload.path("originTraceId").asText(null));
    }
}
