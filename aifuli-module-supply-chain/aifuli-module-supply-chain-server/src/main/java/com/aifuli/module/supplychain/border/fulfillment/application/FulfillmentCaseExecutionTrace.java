package com.aifuli.module.supplychain.border.fulfillment.application;

import org.slf4j.MDC;
import java.util.Map;
import java.util.UUID;

/**
 * 人工Case后台动作建立本次执行关联，来源与执行编号分离；退出恢复完整调用者快照。
 * 设计：docs/superpowers/specs/2026-10-29-huasheng-manual-order-resolution-design.md#143-前向迁移审计及验收；
 * docs/superpowers/specs/2026-10-04-logging-standardization-spec.md#53-后台执行与来源关联。
 */
final class FulfillmentCaseExecutionTrace implements AutoCloseable {
    private final Map<String, String> previous;
    private FulfillmentCaseExecutionTrace() {
        previous = MDC.getCopyOfContextMap();
        String parent = MDC.get("traceId");
        if (parent != null && !parent.isBlank() && MDC.get("originTraceId") == null) MDC.put("originTraceId", parent);
        MDC.put("traceId", newId());
        MDC.put("executionId", newId());
    }
    static FulfillmentCaseExecutionTrace open() { return new FulfillmentCaseExecutionTrace(); }
    static String currentId() {
        String id = MDC.get("traceId");
        return id == null || id.isBlank() ? newId() : id;
    }
    private static String newId() { return UUID.randomUUID().toString().replace("-", ""); }
    @Override public void close() {
        if (previous == null) MDC.clear();
        else MDC.setContextMap(previous);
    }
}
