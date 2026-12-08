package com.aifuli.module.supplychain.border.fulfillment.application.cardshop;

import com.aifuli.module.supplychain.border.fulfillment.application.*;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.*;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.order.domain.SupplierOrderOperationStatus;
import com.aifuli.module.supplychain.infrastructure.identity.*;
import com.aifuli.module.supplychain.infrastructure.security.HmacFingerprintPort;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimer;
import com.aifuli.module.supplychain.supplieradapter.metadata.CardshopOrderV1Metadata;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.Objects;
import static com.aifuli.module.supplychain.border.fulfillment.domain.CardshopOrderFact.*;

/**
 * 卡管短事务领取/恢复/结果收敛；未知只查原单，可信退款到账才允许既有资金服务释放。
 * 复用聚合锁序与operation代次，不持事务执行HTTP，也不访问账户DAL。
 * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#62-原单查询和崩溃恢复。
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "aifuli.supply-chain.cardshop-fulfillment.enabled", havingValue = "true")
public class CardshopFulfillmentLifecycle {
    public static final String RECOVERY_TASK = FulfillmentTimerTaskTypes.CARDSHOP_ORDER_RECOVER;
    private static final String TX = "supplyChainTransactionManager";
    private static final int RECOVERY_WINDOW_MINUTES = 30;
    private static final int MIN_LEASE_SECONDS = 60;
    private static final int LEASE_MARGIN_SECONDS = 30;
    private static final int[] QUERY_DELAY_SECONDS = {5, 15, 30, 60};
    private static final String SNAPSHOT_CONFLICT = "CARDSHOP_SNAPSHOT_CONFLICT";
    private static final String RECOVERY_EXHAUSTED = "CARDSHOP_RECOVERY_EXHAUSTED";
    private final RechargeFrequencyLifecycle locks;
    private final SupplierOrderLifecycle orders;
    private final FulfillmentOperationMapper operations;
    private final FulfillmentExceptionCaseMapper cases;
    private final CardshopCheckpointCodec checkpoints;
    private final PersistentTimer timer;
    private final SupplyChainDatabaseClock clock;
    private final BusinessNoGenerator numbers;
    private final HmacFingerprintPort hmac;

    /** 人工核实服务已锁定Case并认领动作后才能调用；不受自动恢复截止限制，也不授予create资格。 */
    @Transactional(transactionManager = TX, propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Permit claimManualQuery(String operationNo, OperationTicket ticket, long expectedGeneration) {
        var locked = locks.lockForResult(operationNo);
        if (locked == null) return null;
        var op = locked.operation(); var now = clock.now();
        if (op.getStatus() != SupplierOrderOperationStatus.MANUAL.getCode()
                || !Objects.equals(op.getExecutionGeneration(), expectedGeneration)
                || ticket.operationKind() != FulfillmentOperationKind.QUERY_ORDER
                || !CardshopOrderV1Metadata.TYPE.equals(ticket.adapterType())
                || !Objects.equals(locked.request().getActiveBOrderId(), locked.bOrder().getId())) return null;
        checkpoints.read(op, locked.bOrder(), ticket);
        op.setExecutionGeneration(expectedGeneration + 1);
        long timeoutSeconds = ((long) ticket.connectTimeoutMs() + ticket.readTimeoutMs() + 999) / 1000;
        op.setExecutionLeaseUntil(now.plusSeconds(Math.max(MIN_LEASE_SECONDS, timeoutSeconds + LEASE_MARGIN_SECONDS)));
        op.setUpdatedAt(now); save(op);
        return new Permit(operationNo, locked.bOrder().getId(), op.getExecutionGeneration(), op.getExecutionLeaseUntil(), ticket);
    }

    /** 首次和恢复都先持久租约看门狗，提交后才可使用返回的单次执行资格。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public Permit claim(String operationNo, OperationTicket ticket, boolean recovery, Long expectedGeneration) {
        var locked = locks.lockForResult(operationNo);
        if (locked == null) return null;
        var op = locked.operation(); var bo = locked.bOrder(); var now = clock.now();
        if (!CardshopOrderV1Metadata.TYPE.equals(ticket.adapterType())) throw new IllegalArgumentException("非卡管执行资格");
        if (terminal(op) || op.getStatus() == SupplierOrderOperationStatus.MANUAL.getCode()) return null;
        if (expectedGeneration != null && !Objects.equals(expectedGeneration, op.getExecutionGeneration())) return null;
        boolean pending = op.getStatus() == SupplierOrderOperationStatus.PENDING.getCode()
                || op.getStatus() == SupplierOrderOperationStatus.CLAIMED.getCode();
        if (recovery) {
            if (pending || op.getCheckpointCiphertext() == null) return null;
            if (op.getExecutionLeaseUntil() != null && now.isBefore(op.getExecutionLeaseUntil())) return null;
            if (op.getNextRecoverAt() != null && now.isBefore(op.getNextRecoverAt())) return null;
        } else if (!pending || op.getBusinessSendPossibleAt() != null || op.getCheckpointCiphertext() != null) return null;
        ObjectNode checkpoint = recovery ? checkpoints.read(op, bo, ticket) : checkpoints.initial(op, bo, ticket);
        if (recovery && !now.isBefore(op.getRecoveryDeadlineAt())) {
            orders.applyCardshopOutcome(op.getOperationNo(), manual(), ticket.traceId(), op.getExecutionGeneration());
            openCase(locked, RECOVERY_EXHAUSTED, now);
            return null;
        }
        if (locked.request().getActiveBOrderId() != null && !Objects.equals(locked.request().getActiveBOrderId(), bo.getId())) return null;
        op.setExecutionGeneration((op.getExecutionGeneration() == null ? 0 : op.getExecutionGeneration()) + 1);
        long timeoutSeconds = ((long) ticket.connectTimeoutMs() + ticket.readTimeoutMs() + 999) / 1000;
        op.setExecutionLeaseUntil(now.plusSeconds(Math.max(MIN_LEASE_SECONDS, timeoutSeconds + LEASE_MARGIN_SECONDS)));
        op.setStatus(SupplierOrderOperationStatus.EXECUTING.getCode());
        if (!recovery) {
            op.setBusinessSendPossibleAt(now);
            op.setRecoveryDeadlineAt(now.plusMinutes(RECOVERY_WINDOW_MINUTES));
            op.setRecoveryCount(0);
        } else op.setRecoveryCount(op.getRecoveryCount() + 1);
        op.setNextRecoverAt(op.getExecutionLeaseUntil()); op.setUpdatedAt(now);
        checkpoints.write(op, bo, checkpoint);
        save(op);
        schedule(op, "lease", op.getExecutionLeaseUntil());
        return new Permit(op.getOperationNo(), bo.getId(), op.getExecutionGeneration(), op.getExecutionLeaseUntil(), ticket);
    }

    /** 锁后校验代次/租约/快照顺序，再原子提交状态、资产、资金与下一次查询任务。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public String apply(Permit permit, OperationOutcome outcome, String traceId) {
        var locked = locks.lockForResult(permit.operationNo());
        if (locked == null) return "NOT_FOUND";
        var op = locked.operation(); var bo = locked.bOrder(); var now = clock.now();
        boolean manualQuery = op.getStatus() == SupplierOrderOperationStatus.MANUAL.getCode();
        orders.observeCardshopOutcome(op.getOperationNo(), outcome, traceId,
                permit.ticket().operationKind() == FulfillmentOperationKind.QUERY_ORDER);
        if (!Objects.equals(permit.bOrderId(), bo.getId()) || !Objects.equals(permit.generation(), op.getExecutionGeneration())
                || !Objects.equals(permit.leaseUntil(), op.getExecutionLeaseUntil()) || !now.isBefore(permit.leaseUntil())) return "STALE_PERMIT";
        var checkpoint = checkpoints.read(op, bo, permit.ticket());
        if (outcome.protocolFact() instanceof CardshopOrderFact fact) {
            var observation = checkpoints.observation(fact, outcome);
            var previous = checkpoint.get("observation");
            if (previous != null && fact.version() < previous.path("version").longValue()) {
                if (!terminal(op) && !manualQuery) waitForQuery(op, now);
                return "OLD_SNAPSHOT";
            }
            boolean conflict = previous != null && (!Objects.equals(fact.orderSn(), previous.path("orderSn").asText())
                    || (previous.path("chargedAmountFen").longValue() > 0
                        && (fact.chargedAmountFen() != previous.path("chargedAmountFen").longValue()
                            || !Objects.equals(fact.paymentRecordId(), previous.path("paymentRecordId").asText(null))))
                    || (fact.version() == previous.path("version").longValue()
                        && !observation.path("digest").equals(previous.path("digest"))));
            OperationOutcome normalized = classify(bo, outcome);
            if (normalized.outcomeClass() == OperationOutcomeClass.SUCCEEDED
                    && outcome.assets().getFirst().validUntil() != null
                    && !outcome.assets().getFirst().validUntil().isAfter(now)) normalized = manual();
            boolean opposite = terminal(op) && (normalized.outcomeClass() == OperationOutcomeClass.SUCCEEDED
                    || normalized.outcomeClass() == OperationOutcomeClass.REJECTED)
                    && ((op.getStatus() == SupplierOrderOperationStatus.SUCCEEDED.getCode())
                    != (normalized.outcomeClass() == OperationOutcomeClass.SUCCEEDED));
            if (conflict || opposite) {
                openCase(locked, SNAPSHOT_CONFLICT, now);
                if (!terminal(op)) orders.applyCardshopOutcome(op.getOperationNo(), manual(), traceId, permit.generation());
                return SNAPSHOT_CONFLICT;
            }
            if (terminal(op)) return "ALREADY_COMPLETED";
            checkpoint.set("observation", observation);
            checkpoint.withObject("observation").put("observedAt", now.toString());
            checkpoints.write(op, bo, checkpoint); save(op);
            // 人工核实的非终态只更新观察，不能重新打开自动查询链或将MANUAL变回在途。
            if (!manualQuery || normalized.outcomeClass() == OperationOutcomeClass.SUCCEEDED
                    || normalized.outcomeClass() == OperationOutcomeClass.REJECTED)
                orders.applyCardshopOutcome(op.getOperationNo(), normalized, traceId, permit.generation());
            if (normalized.outcomeClass() == OperationOutcomeClass.MANUAL_REQUIRED) openCase(locked, SNAPSHOT_CONFLICT, now);
        } else {
            if (terminal(op)) return "ALREADY_COMPLETED";
            if (!manualQuery) orders.applyCardshopOutcome(op.getOperationNo(), outcome.outcomeClass() == OperationOutcomeClass.RESULT_UNKNOWN
                    ? OperationOutcome.builder().outcomeClass(OperationOutcomeClass.RESULT_UNKNOWN).build() : manual(), traceId, permit.generation());
            if (outcome.outcomeClass() != OperationOutcomeClass.RESULT_UNKNOWN) openCase(locked, SNAPSHOT_CONFLICT, now);
        }
        var current = operations.selectById(op.getId());
        if (!manualQuery && !terminal(current) && current.getStatus() != SupplierOrderOperationStatus.MANUAL.getCode()) {
            waitForQuery(current, now);
        }
        return operations.selectById(op.getId()).getResultClass();
    }

    private void waitForQuery(FulfillmentOperationDO op, LocalDateTime now) {
        int count = op.getRecoveryCount() == null ? 0 : op.getRecoveryCount();
        var next = now.plusSeconds(QUERY_DELAY_SECONDS[Math.min(count, QUERY_DELAY_SECONDS.length - 1)]);
        op.setNextRecoverAt(next);
        // 结果已提交后立即结束本轮租约，下一查询任务才不会在旧租约内被消费后丢失。
        int changed = operations.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<FulfillmentOperationDO>()
                .eq(FulfillmentOperationDO::getId, op.getId()).eq(FulfillmentOperationDO::getVersion, op.getVersion())
                .set(FulfillmentOperationDO::getExecutionLeaseUntil, now)
                .set(FulfillmentOperationDO::getNextRecoverAt, next).set(FulfillmentOperationDO::getUpdatedAt, now)
                .set(FulfillmentOperationDO::getVersion, op.getVersion() + 1));
        if (changed != 1) throw new IllegalStateException("卡管查询调度CAS失败");
        schedule(op, "result", next);
    }

    private void schedule(FulfillmentOperationDO op, String phase, LocalDateTime at) {
        var payload = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()
                .put("operationNo", op.getOperationNo()).put("generation", op.getExecutionGeneration())
                .put("originTraceId", org.slf4j.MDC.get("traceId"));
        timer.scheduleOnce(RECOVERY_TASK, op.getOperationNo() + ":" + op.getExecutionGeneration() + ":" + phase, payload, clock.toInstant(at));
    }

    private void openCase(RechargeFrequencyLifecycle.LockedExecution locked, String reason, LocalDateTime now) {
        if (cases.selectActiveByOperationId(locked.operation().getId()) != null) return;
        cases.insert(FulfillmentExceptionCaseDO.builder().caseNo(numbers.next(BusinessNoPrefixes.CASE))
                .orderId(locked.order().getId()).fulfillmentRequestId(locked.request().getId())
                .bOrderId(locked.bOrder().getId()).operationId(locked.operation().getId()).reasonCode(reason)
                .status(FulfillmentExceptionCaseStatus.OPEN.getCode()).activeCaseFlag(1).evidenceRef(locked.operation().getOperationNo())
                .evidenceDigest(hmac.fingerprint("CARDSHOP_CASE_EVIDENCE", locked.operation().getCheckpointCiphertext()))
                .createdAt(now).updatedAt(now).version(0L).build());
    }

    /**
     * 按卡管实际扣款核对付款和全额退款，不用中台供应报价替代实扣证据。
     * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#32-价格口径。
     */
    public static OperationOutcome classify(BOrderDO bo, OperationOutcome outcome) {
        if (!(outcome.protocolFact() instanceof CardshopOrderFact f) || f.version() < 0
                || f.orderSn() == null || f.orderSn().isBlank() || !Objects.equals(f.outOrderSn(), bo.getBillno())
                || !Objects.equals(outcome.externalOrderNo(), f.orderSn())
                || (bo.getExternalOrderNo() != null && !Objects.equals(bo.getExternalOrderNo(), f.orderSn()))) return manual();
        long charged = f.chargedAmountFen();
        boolean noAssets = outcome.assets().isEmpty() && f.deliveredQuantity() == 0;
        boolean rejected = STATE_REJECTED.equals(f.state()) && f.deliveryClosed() && noAssets
                && CHARGE_NOT_CHARGED.equals(f.chargeState()) && f.chargedAmountFen() == 0 && f.refundedAmountFen() == 0
                && f.paymentRecordId() == null && f.refundRecordId() == null;
        boolean paid = charged > 0 && f.paymentRecordId() != null && !f.paymentRecordId().isBlank();
        boolean refunded = STATE_FAILED_FINAL.equals(f.state()) && f.deliveryClosed() && noAssets && paid
                && CHARGE_REFUNDED.equals(f.chargeState()) && f.refundedAmountFen() == charged
                && f.refundRecordId() != null && !f.refundRecordId().isBlank();
        boolean success = STATE_SUCCEEDED.equals(f.state()) && f.deliveryClosed() && paid && f.deliveredQuantity() == 1
                && CHARGE_CHARGED.equals(f.chargeState()) && f.refundedAmountFen() == 0 && f.refundRecordId() == null
                && outcome.assets().size() == 1 && Objects.equals(outcome.reportedSettlementAmount(), charged);
        if (success) {
            byte[] verified = null;
            try { verified = new CardshopAssetCodec().validate(outcome.assets().getFirst()); }
            catch (IllegalArgumentException failure) { return manual(); }
            finally { if (verified != null) java.util.Arrays.fill(verified, (byte) 0); }
        }
        boolean pending = STATE_FAILED_FINAL.equals(f.state()) && f.deliveryClosed() && noAssets && paid
                && CHARGE_REFUND_PENDING.equals(f.chargeState()) && f.refundedAmountFen() == 0 && f.refundRecordId() == null;
        boolean accepted = (STATE_ACCEPTED.equals(f.state()) || STATE_PROCESSING.equals(f.state())) && !f.deliveryClosed()
                && noAssets && paid && CHARGE_CHARGED.equals(f.chargeState()) && f.refundedAmountFen() == 0 && f.refundRecordId() == null;
        OperationOutcomeClass result = success ? OperationOutcomeClass.SUCCEEDED : rejected || refunded ? OperationOutcomeClass.REJECTED
                : pending ? OperationOutcomeClass.RESULT_UNKNOWN : accepted ? OperationOutcomeClass.ACCEPTED : OperationOutcomeClass.MANUAL_REQUIRED;
        return new OperationOutcome(result, f.orderSn(), success ? charged : null, null, null,
                success ? outcome.assets() : java.util.List.of(), null, null, null, f);
    }

    private void save(FulfillmentOperationDO op) {
        if (operations.updateById(op) != 1) throw new IllegalStateException("卡管执行代次CAS失败");
    }
    private static boolean terminal(FulfillmentOperationDO op) {
        return op.getStatus() == SupplierOrderOperationStatus.SUCCEEDED.getCode() || op.getStatus() == SupplierOrderOperationStatus.FAILED.getCode();
    }
    private static OperationOutcome manual() { return OperationOutcome.builder().outcomeClass(OperationOutcomeClass.MANUAL_REQUIRED).build(); }

    @JsonSerialize(using = FulfillmentInternalOnlySerializer.class)
    public record Permit(String operationNo, Long bOrderId, long generation, LocalDateTime leaseUntil, OperationTicket ticket) {
        @Override public String toString() { return "CardshopPermit[redacted]"; }
    }
}
