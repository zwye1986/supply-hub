package com.aifuli.module.supplychain.border.order.domain;

import com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus;
import com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOrderStatus;
import org.springframework.stereotype.Component;

/**
 * 景区履约到公共订单的唯一状态投影；核销和退票不反向改变已出票公共状态。
 * 设计见 docs/superpowers/specs/2026-11-25-yangshipin-scenic-ticket-detailed-design.md#4-同步出票的事务和重放。
 */
@Component
public class ScenicOrderSummaryPolicy implements OrderSummaryPolicy {
    private static final short NO_AFTERSALE = 0;

    @Override
    public String orderType() {
        return SupplyChainOrderTypes.ORDER_TYPE_SCENIC_TICKET;
    }

    @Override
    public OrderSummaryDecision decide(OrderSummaryFact fact) {
        if (fact == null || !orderType().equals(fact.orderType())
                || !SupplyChainOrderTypes.DETAIL_TYPE_SCENIC_TICKET.equals(fact.detailType())) {
            throw new IllegalArgumentException("景区订单状态策略只接受景区场景事实");
        }
        ScenicOrderStatus status = ScenicOrderStatus.fromCode(fact.fulfillmentStatus());
        SupplyChainOrderStatus summary = switch (status) {
            case LOCKING, LOCKED, RELEASING, ISSUING -> SupplyChainOrderStatus.PROCESSING;
            case ISSUED -> SupplyChainOrderStatus.SUCCEEDED;
            case CANCELLED -> SupplyChainOrderStatus.CANCELLED;
            case FAILED -> SupplyChainOrderStatus.FAILED;
            case MANUAL -> SupplyChainOrderStatus.MANUAL;
        };
        return new OrderSummaryDecision(summary.getCode(), NO_AFTERSALE, "SCENIC_" + status.name());
    }
}
