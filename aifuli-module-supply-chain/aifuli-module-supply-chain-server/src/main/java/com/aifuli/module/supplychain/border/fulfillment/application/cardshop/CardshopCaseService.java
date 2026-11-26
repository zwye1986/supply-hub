package com.aifuli.module.supplychain.border.fulfillment.application.cardshop;

import com.aifuli.module.supplychain.border.fulfillment.application.*;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.*;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.order.domain.SupplierOrderOperationStatus;
import com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimer;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;
import static com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentCaseActionCodes.*;

/**
 * 卡管Case单次原单核实：命令/领取/结果各自短事务，外呼不持事务，未知不释放、不重新购买。
 * STARTED持久标记阻止任务重投重复查询；到期收尾允许新命令，但隔离迟到旧结果。
 * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#63-管理端沿用case接口按适配器分派核实。
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "aifuli.supply-chain.cardshop-fulfillment.enabled", havingValue = "true")
public class CardshopCaseService {
    public static final String VERIFY_TASK = "CARDSHOP_CASE_VERIFY";
    private static final String TX = "supplyChainTransactionManager";
    private static final int EVIDENCE_SCHEMA = 101;
    private final FulfillmentExceptionCaseMapper cases;
    private final FulfillmentCaseActionMapper actions;
    private final FulfillmentOperationMapper operations;
    private final RechargeFrequencyLifecycle locks;
    private final CardshopFulfillmentLifecycle lifecycle;
    private final CardshopRecoveryService recovery;
    private final CardshopCheckpointCodec checkpoints;
    private final EnvelopeCryptoPort crypto;
    private final PersistentTimer timer;
    private final SupplyChainDatabaseClock clock;
    private final ObjectMapper json;
    private final OperationExecutorPort executor;
    private final ObjectProvider<CardshopCaseService> self;

    /** 纯安全投影，金额与版本字符串传输；缺失观察不填零，不返回任何资产字段。 */
    public record SupplierStatus(String supplierOrderState, String supplierChargeState, String chargedAmountFen,
            String refundedAmountFen, String supplierObservedVersion, String supplierObservedAt,
            Boolean canVerifyOriginalOrder, String supplierPaymentRecordId, String refundRecordId) { }

    public SupplierStatus status(FulfillmentOperationDO op, BOrderDO bo, boolean canVerify) {
        return status(checkpoints.readObservation(op, bo), canVerify);
    }

    private SupplierStatus status(JsonNode observation, boolean canVerify) {
        return new SupplierStatus(observation.path("state").asText(null), observation.path("chargeState").asText(null),
                observation.path("chargedAmountFen").asText(null), observation.path("refundedAmountFen").asText(null),
                observation.path("version").asText(null), observation.path("observedAt").asText(null), canVerify,
                observation.path("paymentRecordId").asText(null), observation.path("refundRecordId").asText(null));
    }

    public SupplierStatus actionStatus(FulfillmentCaseActionDO action) {
        if (action.getEvidenceCiphertext() == null) return status(json.createObjectNode(), false);
        if (!Objects.equals(action.getEvidenceSchemaVersion(), EVIDENCE_SCHEMA)) throw new IllegalStateException("卡管核实证据版本无效");
        byte[] bytes = crypto.decrypt(action.getEvidenceCiphertext(), action.getEvidenceKeyVersion(), aad(action));
        try { return status(json.readTree(bytes), false); }
        catch (java.io.IOException failure) { throw new IllegalStateException("卡管核实证据无法解析", failure); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }

    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public FulfillmentCaseAdminService.CaseActionView submit(FulfillmentCaseAdminService.VerifySubmitCommand command) {
        var ctx = lockCase(command.caseNo());
        var op = ctx.locked().operation();
        Objects.requireNonNull(command.actorId(), "管理端操作人必需");
        byte[] fingerprint = FulfillmentCaseAdminService.fingerprint(command.actorId(), VERIFY_ORIGIN, command.caseNo(),
                ctx.locked().bOrder().getBOrderNo(), op.getOperationNo(), command.expectedCaseVersion(), command.expectedGeneration(), null, command.reason());
        var existing = actions.selectByActionNoForUpdate(command.actionNo());
        if (existing != null) {
            if (!Arrays.equals(existing.getRequestFingerprint(), fingerprint)) throw new IllegalArgumentException("卡管核实同号异参");
            return FulfillmentCaseAdminService.toActionView(existing, actionStatus(existing));
        }
        if (!eligible(ctx) || !Objects.equals(ctx.caseDo().getVersion(), command.expectedCaseVersion())
                || !Objects.equals(op.getExecutionGeneration(), command.expectedGeneration())) throw new IllegalStateException("原单核实资格或版本已变化");
        if (actions.selectActiveIntentByCaseId(ctx.caseDo().getId()) != null) throw new IllegalStateException("原单已有活动核实命令");
        var now = clock.now();
        var action = FulfillmentCaseActionDO.builder().actionNo(command.actionNo()).caseNo(command.caseNo()).caseId(ctx.caseDo().getId())
                .bOrderId(ctx.locked().bOrder().getId()).operationNo(op.getOperationNo()).commandType(VERIFY_ORIGIN)
                .activeIntentFlag(true).requestFingerprint(fingerprint).actorId(command.actorId()).requestReason(command.reason())
                .expectedCaseVersion(command.expectedCaseVersion()).expectedGeneration(command.expectedGeneration())
                .executionStatus(RECEIVED).createdAt(now).updatedAt(now).version(0L).build();
        actions.insert(action);
        String origin = org.slf4j.MDC.get("originTraceId");
        if (origin == null) origin = org.slf4j.MDC.get("traceId");
        timer.scheduleOnce(VERIFY_TASK, "start:" + command.actionNo(), json.createObjectNode()
                .put("actionNo", command.actionNo()).put("originTraceId", origin), clock.toInstant(now));
        return FulfillmentCaseAdminService.toActionView(action, actionStatus(action));
    }

    /** Timer重投不会再次外呼；收尾任务也走本入口，只有STARTED且过期才失效。 */
    public String execute(String actionNo, String originTraceId) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("卡管核实外呼不能持事务");
        var previous = org.slf4j.MDC.getCopyOfContextMap();
        try {
            String traceId = UUID.randomUUID().toString().replace("-", "");
            org.slf4j.MDC.put("traceId", traceId);
            org.slf4j.MDC.put("executionId", UUID.randomUUID().toString().replace("-", ""));
            if (originTraceId == null || originTraceId.isBlank()) org.slf4j.MDC.remove("originTraceId");
            else org.slf4j.MDC.put("originTraceId", originTraceId);
            CardshopFulfillmentLifecycle.Permit permit;
            try {
                permit = self.getObject().start(actionNo, traceId);
            } catch (RuntimeException failure) {
                // start代理已回滚；独立事务清理未开始意图，不能让材料故障永久占住Case。
                self.getObject().failBeforeQuery(actionNo);
                throw failure;
            }
            if (permit == null) return "SKIPPED";
            var outcome = executor.execute(permit.ticket().toBuilder().executionGeneration(permit.generation()).build());
            return self.getObject().complete(actionNo, permit, outcome, traceId);
        } finally { if (previous == null) org.slf4j.MDC.clear(); else org.slf4j.MDC.setContextMap(previous); }
    }

    /** 领取事务已回滚且未外呼时释放活动意图；不能清除其他工作线程已取得的STARTED资格。设计§6.3。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public void failBeforeQuery(String actionNo) {
        var locator = actions.selectByActionNo(actionNo);
        if (locator == null || !VERIFY_ORIGIN.equals(locator.getCommandType())) return;
        lockCase(locator.getCaseNo());
        var action = actions.selectByActionNoForUpdate(actionNo);
        if (RECEIVED.equals(action.getExecutionStatus()) && !Boolean.TRUE.equals(action.getQueryStartedFlag()))
            finish(action, UNKNOWN, "核实领取失败，未开始查询；原预占不变，可用新命令核实");
    }

    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public CardshopFulfillmentLifecycle.Permit start(String actionNo, String traceId) {
        var locator = actions.selectByActionNo(actionNo);
        if (locator == null || !VERIFY_ORIGIN.equals(locator.getCommandType())) return null;
        var ctx = lockCase(locator.getCaseNo());
        var action = actions.selectByActionNoForUpdate(actionNo);
        if (STARTED.equals(action.getExecutionStatus())) {
            if (!clock.now().isBefore(action.getLeaseUntil())) expire(ctx, action);
            return null;
        }
        if (!RECEIVED.equals(action.getExecutionStatus()) || Boolean.TRUE.equals(action.getQueryStartedFlag())) return null;
        if (!eligible(ctx) || !Objects.equals(action.getExpectedCaseVersion(), ctx.caseDo().getVersion())
                || !Objects.equals(action.getExpectedGeneration(), ctx.locked().operation().getExecutionGeneration())
                || !Objects.equals(action.getOperationNo(), ctx.locked().operation().getOperationNo())) {
            finish(action, UNKNOWN, "原单或Case版本变化，未开始查询"); return null;
        }
        var permit = lifecycle.claimManualQuery(action.getOperationNo(), recovery.queryTicket(action.getOperationNo(), traceId), action.getExpectedGeneration());
        if (permit == null) { finish(action, UNKNOWN, "原单查询资格已失效"); return null; }
        action.setQueryStartedFlag(true); action.setExecutionStatus(STARTED); action.setActualGeneration(permit.generation());
        action.setActualCaseVersion(ctx.caseDo().getVersion()); action.setLeaseUntil(permit.leaseUntil()); action.setUpdatedAt(clock.now());
        if (actions.updateById(action) != 1) throw new IllegalStateException("卡管核实认领CAS失败");
        timer.scheduleOnce(VERIFY_TASK, "finalize:" + actionNo, json.createObjectNode()
                .put("actionNo", actionNo).put("originTraceId", org.slf4j.MDC.get("originTraceId")), clock.toInstant(permit.leaseUntil()));
        return permit;
    }

    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public String complete(String actionNo, CardshopFulfillmentLifecycle.Permit permit, OperationOutcome outcome, String traceId) {
        var locator = actions.selectByActionNo(actionNo);
        var ctx = lockCase(locator.getCaseNo());
        var action = actions.selectByActionNoForUpdate(actionNo);
        if (!STARTED.equals(action.getExecutionStatus())) return "STALE_ACTION";
        if (!clock.now().isBefore(action.getLeaseUntil()) || !Objects.equals(action.getActualCaseVersion(), ctx.caseDo().getVersion())
                || !Objects.equals(action.getActualGeneration(), ctx.locked().operation().getExecutionGeneration()) || !eligible(ctx)) {
            expire(ctx, action); return "STALE_ACTION";
        }
        String result = lifecycle.apply(permit, outcome, traceId);
        // 每条动作保留当次安全观察，查询历史动作不能投影后一次结果。
        if (outcome.protocolFact() instanceof CardshopOrderFact fact) {
            var observation = checkpoints.observation(fact, outcome).put("observedAt", clock.now().toString());
            byte[] bytes = null;
            try {
                bytes = json.writeValueAsBytes(observation);
                var encrypted = crypto.encrypt(bytes, aad(action));
                action.setEvidenceSchemaVersion(EVIDENCE_SCHEMA); action.setEvidenceKeyVersion(encrypted.keyVersion());
                action.setEvidenceCiphertext(encrypted.ciphertext()); action.setExternalSupplierStatus(fact.state());
            } catch (java.io.IOException failure) { throw new IllegalStateException("卡管核实证据加密失败", failure); }
            finally { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
        } else if (CardshopOrderFact.RESULT_NOT_FOUND.equals(outcome.externalErrorCode())) {
            // 明确查无原单只作为本次动作观察，不能据此结案或释放预占。见详细设计 §4.5。
            action.setExternalSupplierStatus(CardshopOrderFact.RESULT_NOT_FOUND);
        }
        action.setVerifyConclusion(result);
        var op = operations.selectById(ctx.locked().operation().getId());
        if (op.getStatus() == SupplierOrderOperationStatus.SUCCEEDED.getCode() || op.getStatus() == SupplierOrderOperationStatus.FAILED.getCode()) {
            if (cases.update(null, new LambdaUpdateWrapper<FulfillmentExceptionCaseDO>().eq(FulfillmentExceptionCaseDO::getId, ctx.caseDo().getId())
                    .eq(FulfillmentExceptionCaseDO::getVersion, ctx.caseDo().getVersion()).set(FulfillmentExceptionCaseDO::getActiveCaseFlag, null)
                    .set(FulfillmentExceptionCaseDO::getStatus, FulfillmentExceptionCaseStatus.RESOLVED.getCode())
                    .set(FulfillmentExceptionCaseDO::getOperatorId, action.getActorId()).set(FulfillmentExceptionCaseDO::getResolvedAt, clock.now())
                    .set(FulfillmentExceptionCaseDO::getResolutionAction,
                            op.getStatus() == SupplierOrderOperationStatus.SUCCEEDED.getCode() ? CONFIRM_SUCCESS : CONFIRM_FAILURE)
                    .set(FulfillmentExceptionCaseDO::getResolutionNote, "原单核实可信终态；动作=" + actionNo)
                    .set(FulfillmentExceptionCaseDO::getUpdatedAt, clock.now()).set(FulfillmentExceptionCaseDO::getVersion, ctx.caseDo().getVersion() + 1)) != 1)
                throw new IllegalStateException("卡管Case解决CAS失败");
        }
        finish(action, outcome.protocolFact() instanceof CardshopOrderFact ? SUCCEEDED : UNKNOWN,
                "原单核实已完成；资金处置以原单可信到账或交付判据为准");
        return result;
    }

    private void expire(Context ctx, FulfillmentCaseActionDO action) {
        var op = ctx.locked().operation();
        if (Objects.equals(op.getExecutionGeneration(), action.getActualGeneration())) {
            op.setExecutionGeneration(op.getExecutionGeneration() + 1); op.setUpdatedAt(clock.now());
            if (operations.updateById(op) != 1) throw new IllegalStateException("卡管核实失效CAS失败");
        }
        finish(action, UNKNOWN, "核实结果未知，原预占不变；可用新命令核实原单");
    }

    private void finish(FulfillmentCaseActionDO action, String status, String summary) {
        action.setExecutionStatus(status); action.setCompletionSummary(summary); action.setUpdatedAt(clock.now());
        if (actions.update(action, new LambdaUpdateWrapper<FulfillmentCaseActionDO>().eq(FulfillmentCaseActionDO::getId, action.getId())
                .set(FulfillmentCaseActionDO::getActiveIntentFlag, null)) != 1) throw new IllegalStateException("卡管核实结束CAS失败");
    }

    private Context lockCase(String caseNo) {
        var locator = cases.selectOne(new LambdaQueryWrapper<FulfillmentExceptionCaseDO>().eq(FulfillmentExceptionCaseDO::getCaseNo, caseNo));
        if (locator == null) throw new IllegalArgumentException("卡管Case不存在");
        var op = operations.selectById(locator.getOperationId());
        var locked = locks.lockForResult(op.getOperationNo());
        var caseDo = cases.selectOne(new LambdaQueryWrapper<FulfillmentExceptionCaseDO>().eq(FulfillmentExceptionCaseDO::getCaseNo, caseNo).last("FOR UPDATE"));
        if (!Objects.equals(locked.operation().getCheckpointSchemaVersion(), CardshopCheckpointCodec.STORED_SCHEMA_VERSION)) throw new IllegalArgumentException("不是卡管Case");
        return new Context(caseDo, locked);
    }

    private static boolean eligible(Context ctx) {
        return Objects.equals(ctx.caseDo().getActiveCaseFlag(), 1)
                && (ctx.caseDo().getStatus() == FulfillmentExceptionCaseStatus.OPEN.getCode() || ctx.caseDo().getStatus() == FulfillmentExceptionCaseStatus.PROCESSING.getCode())
                && ctx.locked().operation().getStatus() == SupplierOrderOperationStatus.MANUAL.getCode()
                && Objects.equals(ctx.locked().request().getActiveBOrderId(), ctx.locked().bOrder().getId());
    }
    private static byte[] aad(FulfillmentCaseActionDO action) {
        return String.join("|", "CARDSHOP_CASE_OBSERVATION_V1", action.getActionNo(), action.getCaseNo(), action.getOperationNo(),
                String.valueOf(action.getActualGeneration())).getBytes(StandardCharsets.UTF_8);
    }
    private record Context(FulfillmentExceptionCaseDO caseDo, RechargeFrequencyLifecycle.LockedExecution locked) { }
}
