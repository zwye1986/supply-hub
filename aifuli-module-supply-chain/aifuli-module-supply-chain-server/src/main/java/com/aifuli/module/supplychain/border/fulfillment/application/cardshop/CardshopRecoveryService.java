package com.aifuli.module.supplychain.border.fulfillment.application.cardshop;

import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationTicketFactory;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.supplieradapter.metadata.*;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.*;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.util.UUID;

/**
 * 卡管事务外出站编排：EXECUTE仅首次create，恢复始终query原billno；失败由已落库租约任务接续。
 * 冻结凭据装配失败交给Timer重试，不换新凭据、不伪造明确拒绝。
 * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#62-原单查询和崩溃恢复。
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "aifuli.supply-chain.cardshop-fulfillment.enabled", havingValue = "true")
public class CardshopRecoveryService {
    private final FulfillmentOperationMapper operations;
    private final BOrderMapper bOrders;
    private final FulfillmentRequestMapper requests;
    private final SupplierMapper suppliers;
    private final SupplierOfferVersionMapper offers;
    private final PublishedConnectorConfigurationResolver connectors;
    private final FulfillmentOperationTicketFactory tickets;
    private final CardshopFulfillmentLifecycle lifecycle;
    private final OperationExecutorPort executor;

    /** 人工核实与自动恢复共享原冻结材料；这里只构造QUERY资格，不外呼。 */
    OperationTicket queryTicket(String operationNo, String traceId) {
        var op = operations.selectOne(new LambdaQueryWrapper<com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentOperationDO>()
                .eq(com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentOperationDO::getOperationNo, operationNo));
        var bo = bOrders.selectById(op.getBOrderId());
        // 人工核实只读原冻结快照：连接器退役不得切断在途原单查询，见设计§6.2第8条。
        var config = connectors.resolveFrozenSnapshot(bo.getConnectorVersionId());
        if (!CardshopOrderV1Metadata.TYPE.equals(config.adapterType())) throw new IllegalStateException("核实连接器不是卡管");
        return tickets.create(op, bo, requests.selectById(bo.getFulfillmentRequestId()), suppliers.selectById(bo.getSupplierId()),
                offers.selectById(bo.getOfferVersionId()), config, FulfillmentOperationKind.QUERY_ORDER, null, null, traceId);
    }

    public String run(String operationNo, boolean recovery, Long generation, String originTraceId) {
        var previous = MDC.getCopyOfContextMap();
        try {
            String traceId = UUID.randomUUID().toString().replace("-", "");
            MDC.put("traceId", traceId); MDC.put("executionId", UUID.randomUUID().toString().replace("-", ""));
            if (originTraceId != null && !originTraceId.isBlank()) MDC.put("originTraceId", originTraceId);
            else MDC.remove("originTraceId");
            var op = operations.selectOne(new LambdaQueryWrapper<com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentOperationDO>()
                    .eq(com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentOperationDO::getOperationNo, operationNo));
            if (op == null) return "NOT_FOUND";
            var bo = bOrders.selectById(op.getBOrderId());
            // 恢复只读原冻结快照（含退役版本）；首次FULFILL仍仅接受PUBLISHED，退役连接器不得接收新单。
            var config = recovery ? connectors.resolveFrozenSnapshot(bo.getConnectorVersionId())
                    : connectors.resolve(bo.getConnectorVersionId());
            if (!CardshopOrderV1Metadata.TYPE.equals(config.adapterType())) throw new IllegalStateException("恢复连接器不是卡管");
            var ticket = tickets.create(op, bo, requests.selectById(bo.getFulfillmentRequestId()), suppliers.selectById(bo.getSupplierId()),
                    offers.selectById(bo.getOfferVersionId()), config,
                    recovery ? FulfillmentOperationKind.QUERY_ORDER : FulfillmentOperationKind.FULFILL, null, null, traceId);
            var permit = lifecycle.claim(operationNo, ticket, recovery, generation);
            if (permit == null) return "CLAIM_SKIPPED";
            OperationOutcome outcome = executor.execute(ticket.toBuilder().executionGeneration(permit.generation()).build());
            return lifecycle.apply(permit, outcome, traceId);
        } finally {
            if (previous == null) MDC.clear(); else MDC.setContextMap(previous);
        }
    }
}
