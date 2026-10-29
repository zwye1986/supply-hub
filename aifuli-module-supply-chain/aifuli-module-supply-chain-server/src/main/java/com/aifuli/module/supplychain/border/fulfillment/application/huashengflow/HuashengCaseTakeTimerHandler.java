package com.aifuli.module.supplychain.border.fulfillment.application.huashengflow;

import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentCaseRetakeExecutionService;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandler;
import com.aifuli.module.supplychain.infrastructure.timer.TimerTaskContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.ObjectProvider;

import java.util.Objects;

/**
 * 华昇人工 Case 原单取卡 Timer 处理器（HS_CASE_TAKE）。
 * 无 @Component，由 HuashengFulfillmentConfiguration 显式条件装配。
 * 设计：docs/superpowers/specs/2026-10-29-huasheng-manual-order-resolution-design.md#142-执行可信资产和资金原子性。
 */
public class HuashengCaseTakeTimerHandler implements PersistentTimerHandler {

    private final FulfillmentCaseRetakeExecutionService executionService;
    private final ObjectProvider<FulfillmentCaseRetakeExecutionService> serviceProvider;

    public HuashengCaseTakeTimerHandler(FulfillmentCaseRetakeExecutionService executionService) {
        this.executionService = Objects.requireNonNull(executionService, "executionService must not be null");
        this.serviceProvider = null;
    }

    public HuashengCaseTakeTimerHandler(ObjectProvider<FulfillmentCaseRetakeExecutionService> serviceProvider) {
        this.executionService = null;
        this.serviceProvider = Objects.requireNonNull(serviceProvider, "serviceProvider must not be null");
    }

    private FulfillmentCaseRetakeExecutionService getService() {
        if (executionService != null) {
            return executionService;
        }
        if (serviceProvider != null) {
            return serviceProvider.getIfAvailable();
        }
        return null;
    }

    @Override
    public String taskType() {
        return com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes.HUASHENG_CASE_TAKE;
    }

    @Override
    public String handle(TimerTaskContext context, JsonNode payload) {
        FulfillmentCaseRetakeExecutionService service = getService();
        if (service == null) {
            throw new IllegalStateException("FulfillmentCaseRetakeExecutionService is not available");
        }
        String actionNo = payload.path("actionNo").asText(null);
        if (actionNo == null || actionNo.isBlank() || actionNo.length() > 32) {
            throw new IllegalArgumentException("Case 取卡 Timer 缺少合法 actionNo");
        }
        return service.executeRetake(actionNo);
    }

    @Override
    public int maxAttempts() {
        return 3;
    }
}
