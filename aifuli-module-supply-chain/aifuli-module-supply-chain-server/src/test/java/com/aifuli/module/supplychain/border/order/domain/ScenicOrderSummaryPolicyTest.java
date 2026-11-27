package com.aifuli.module.supplychain.border.order.domain;

import com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus;
import com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOrderStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ScenicOrderSummaryPolicyTest {

    private final ScenicOrderSummaryPolicy policy = new ScenicOrderSummaryPolicy();

    @Test
    void mapsScenarioStatesWithoutAddingAnotherCancelledStatus() {
        assertThat(decide(ScenicOrderStatus.LOCKING).orderStatus())
                .isEqualTo(SupplyChainOrderStatus.PROCESSING.getCode());
        assertThat(decide(ScenicOrderStatus.LOCKED).orderStatus())
                .isEqualTo(SupplyChainOrderStatus.PROCESSING.getCode());
        assertThat(decide(ScenicOrderStatus.ISSUED).orderStatus())
                .isEqualTo(SupplyChainOrderStatus.SUCCEEDED.getCode());
        assertThat(decide(ScenicOrderStatus.CANCELLED).orderStatus())
                .isEqualTo(SupplyChainOrderStatus.CANCELLED.getCode());
        assertThat(decide(ScenicOrderStatus.FAILED).orderStatus())
                .isEqualTo(SupplyChainOrderStatus.FAILED.getCode());
        assertThat(decide(ScenicOrderStatus.MANUAL).orderStatus())
                .isEqualTo(SupplyChainOrderStatus.MANUAL.getCode());
    }

    private OrderSummaryDecision decide(ScenicOrderStatus status) {
        return policy.decide(new OrderSummaryFact(SupplyChainOrderTypes.ORDER_TYPE_SCENIC_TICKET,
                SupplyChainOrderTypes.DETAIL_TYPE_SCENIC_TICKET, status.getCode(), 2, 0, null));
    }
}
