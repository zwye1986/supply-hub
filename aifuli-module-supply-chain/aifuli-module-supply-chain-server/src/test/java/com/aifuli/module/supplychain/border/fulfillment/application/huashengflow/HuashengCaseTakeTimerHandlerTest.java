package com.aifuli.module.supplychain.border.fulfillment.application.huashengflow;

import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentCaseRetakeExecutionService;
import com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 原单TAKE及租约收尾使用分离任务，不接受缺失/过长actionNo。
 * 设计：docs/superpowers/specs/2026-10-29-huasheng-manual-order-resolution-design.md#142-执行可信资产和资金原子性。
 */
class HuashengCaseTakeTimerHandlerTest {
    @Test void takeAndFinalizeDispatchTheirOwnCommand() {
        var service = mock(FulfillmentCaseRetakeExecutionService.class);
        var take = new HuashengCaseTakeTimerHandler(service);
        var finalize = new HuashengCaseTakeFinalizeTimerHandler(service);
        var payload = new ObjectMapper().createObjectNode().put("actionNo", "take-action");
        when(service.executeRetake("take-action")).thenReturn("taken");
        when(service.finalizeExpiredRetake("take-action")).thenReturn("finalized");
        assertThat(take.taskType()).isEqualTo(FulfillmentTimerTaskTypes.HUASHENG_CASE_TAKE);
        assertThat(finalize.taskType()).isEqualTo(FulfillmentTimerTaskTypes.HUASHENG_CASE_TAKE_FINALIZE);
        assertThat(take.handle(null, payload)).isEqualTo("taken");
        assertThat(finalize.handle(null, payload)).isEqualTo("finalized");
        verify(service).executeRetake("take-action");
        verify(service).finalizeExpiredRetake("take-action");
        verifyNoMoreInteractions(service);
    }
    @Test void invalidActionCannotReachService() {
        var service = mock(FulfillmentCaseRetakeExecutionService.class);
        var take = new HuashengCaseTakeTimerHandler(service);
        var finalize = new HuashengCaseTakeFinalizeTimerHandler(service);
        for (String action : java.util.List.of("", " ", "x".repeat(33))) {
            var payload = new ObjectMapper().createObjectNode().put("actionNo", action);
            assertThatThrownBy(() -> take.handle(null, payload)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> finalize.handle(null, payload)).isInstanceOf(IllegalArgumentException.class);
        }
        verifyNoInteractions(service);
    }
}
