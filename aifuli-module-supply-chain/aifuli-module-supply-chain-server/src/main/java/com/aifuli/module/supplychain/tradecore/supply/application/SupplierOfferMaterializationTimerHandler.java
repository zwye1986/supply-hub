package com.aifuli.module.supplychain.tradecore.supply.application;

import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandler;
import com.aifuli.module.supplychain.infrastructure.timer.TimerTaskContext;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 商业／技术事务提交后准备当前执行快照；只传定位事实，失败交由持久Timer重试／死信。
 * 延迟取得服务避免Timer处理器注册表与发布器相互构造；不在处理器内吞技术异常。
 * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#52-履约版本与历史冻结。
 */
@Component
@RequiredArgsConstructor
public class SupplierOfferMaterializationTimerHandler implements PersistentTimerHandler {
    public static final String TASK_TYPE = "SUPPLIER_OFFER_MATERIALIZATION";
    private final ObjectProvider<SupplierOfferPublicationService> publication;

    @Override public String taskType() { return TASK_TYPE; }

    @Override public String handle(TimerTaskContext context, JsonNode payload) {
        var previous = MDC.getCopyOfContextMap();
        try {
            MDC.clear();
            MDC.put("traceId", UUID.randomUUID().toString().replace("-", ""));
            MDC.put("executionId", UUID.randomUUID().toString());
            MDC.put("taskNo", context.taskNo());
            if (payload.path("originTraceId").isTextual() && !payload.path("originTraceId").textValue().isBlank()) {
                MDC.put("originTraceId", payload.path("originTraceId").textValue());
            }
            JsonNode supplier = payload.path("supplierId");
            JsonNode offer = payload.path("offerNo");
            JsonNode operator = payload.path("operatorId");
            if (!supplier.isIntegralNumber() || !supplier.canConvertToLong() || supplier.longValue() <= 0
                    || !offer.isTextual() || offer.textValue().isBlank()
                    || (!operator.isNull() && (!operator.isIntegralNumber() || !operator.canConvertToLong()))) {
                throw new IllegalArgumentException("Offer materialization requires supplierId, offerNo and operatorId");
            }
            publication.getObject().materializeOffer(supplier.longValue(), offer.textValue(), operator.isNull() ? null : operator.longValue());
            return "CURRENT_SUPPLY_RECONCILED";
        } finally {
            if (previous == null) MDC.clear();
            else MDC.setContextMap(previous);
        }
    }
}
