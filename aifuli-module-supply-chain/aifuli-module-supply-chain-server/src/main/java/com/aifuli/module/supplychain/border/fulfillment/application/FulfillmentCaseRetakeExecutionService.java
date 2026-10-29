package com.aifuli.module.supplychain.border.fulfillment.application;

import com.aifuli.module.supplychain.border.fulfillment.application.huashengflow.*;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentCaseActionDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentAssetMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentCaseActionMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentOperationMapper;
import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.order.domain.BOrderFulfillmentStatus;
import com.aifuli.module.supplychain.border.order.domain.SupplierOrderOperationStatus;
import com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimer;
import com.aifuli.module.supplychain.tradecore.account.application.FundReservationService;
import com.aifuli.module.supplychain.tradecore.account.domain.FundReferenceType;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import static com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentCaseActionCodes.*;

/**
 * 原单人工取卡：持久动作认领、事务外原单TAKE、独立结果留证、原资产/资金事务交付。
 * 不创建采购、不清零自动次数、不把MANUAL复活为自动执行，不自动结案。
 * 设计：docs/superpowers/specs/2026-10-29-huasheng-manual-order-resolution-design.md#14-本轮已批准实施供应商成功但本地缺卡的受控取卡。
 */
@lombok.extern.slf4j.Slf4j
@Service
@RequiredArgsConstructor
public class FulfillmentCaseRetakeExecutionService {
    static final int MAX_MANUAL_TAKES = 3;
    static final int MANUAL_INTERVAL_SECONDS = 60;
    private static final int EVIDENCE_SCHEMA_VERSION = 1;
    private static final String EVIDENCE_PURPOSE = "HS_CASE_TAKE_EVIDENCE";
    private static final String TX = "supplyChainTransactionManager";

    private final FulfillmentCaseAdminService admin;
    private final FulfillmentCaseVerifyExecutionService verify;
    private final FulfillmentCaseActionMapper actions;
    private final FulfillmentOperationMapper operations;
    private final FulfillmentAssetMapper assets;
    private final FundReservationService funds;
    private final SupplierOrderLifecycle lifecycle;
    private final EnvelopeCryptoPort crypto;
    private final ObjectMapper json;
    private final SupplyChainDatabaseClock clock;
    private final PersistentTimer timer;
    @Autowired private ObjectProvider<FulfillmentCaseRetakeExecutionService> self;
    @Autowired private ObjectProvider<HuashengOperationExecutor> executor;
    @Autowired @Qualifier("huashengExecutionLock") private ObjectProvider<ReentrantLock> lockProvider;

    /** 命令与Timer同事务受理；同号重放先比较全部业务参数，不再次执行。设计§14.1。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public FulfillmentCaseAdminService.CaseActionView submitRetake(FulfillmentCaseAdminService.RetryTakeCommand command) {
        Objects.requireNonNull(command);
        if (command.actorId() == null || command.actorId() <= 0 || command.reason() == null || command.reason().isBlank()
                || command.actionNo() == null || command.actionNo().isBlank() || command.actionNo().length() > 32 || command.reason().length() > 512
                || command.verifyActionNo() == null || command.verifyActionNo().isBlank() || command.verifyActionNo().length() > 32
                || command.expectedCaseVersion() == null || command.expectedGeneration() == null) {
            throw new IllegalArgumentException("原单取卡命令缺少合法参数或操作人");
        }
        var ctx = admin.loadCaseContext(command.caseNo());
        admin.requireHuashengCard(ctx, "retry-take");
        byte[] fingerprint = FulfillmentCaseAdminService.fingerprint(command.actorId(), RETRY_TAKE, command.caseNo(),
                ctx.bOrder().getBOrderNo(), ctx.latestOperation().getOperationNo(), command.expectedCaseVersion(),
                command.expectedGeneration(), command.verifyActionNo(), command.reason());
        var existing = actions.selectByActionNoForUpdate(command.actionNo());
        if (existing != null) {
            if (!Arrays.equals(existing.getRequestFingerprint(), fingerprint)) throw new IllegalArgumentException("ActionNo replay with different fingerprint");
            return FulfillmentCaseAdminService.toActionView(existing);
        }
        requireState(ctx);
        requireVersions(ctx, command.expectedCaseVersion(), command.expectedGeneration());
        requireVerified(ctx, command.verifyActionNo(), command.expectedGeneration());
        requireBudget(ctx.bOrder().getId());
        if (actions.selectActiveIntentByCaseId(ctx.caseDo().getId()) != null) throw new IllegalStateException("Case已有活动动作");
        var now = clock.now();
        var action = FulfillmentCaseActionDO.builder().actionNo(command.actionNo()).caseNo(command.caseNo())
                .caseId(ctx.caseDo().getId()).bOrderId(ctx.bOrder().getId()).operationNo(ctx.latestOperation().getOperationNo())
                .commandType(RETRY_TAKE).actorId(command.actorId()).verifyActionNo(command.verifyActionNo()).requestReason(command.reason())
                .expectedCaseVersion(command.expectedCaseVersion()).expectedGeneration(command.expectedGeneration())
                .requestFingerprint(fingerprint).activeIntentFlag(true).executionStatus(RECEIVED)
                .leaseUntil(now.plusSeconds(HuashengFlowPolicy.LEASE_SECONDS)).createdAt(now).updatedAt(now).version(0L).build();
        actions.insert(action);
        schedule(FulfillmentTimerTaskTypes.HUASHENG_CASE_TAKE, "HS:CASE_TAKE:" + command.actionNo(), action, now.plusSeconds(1));
        schedule(FulfillmentTimerTaskTypes.HUASHENG_CASE_TAKE_FINALIZE, "HS:CASE_TAKE_RECEIVED:" + command.actionNo(), action, action.getLeaseUntil());
        FulfillmentCaseAdminService.afterCommitLog("[Case取卡][命令受理] caseNo={}, actionNo={}, actorId={}", command.caseNo(), command.actionNo(), command.actorId());
        return FulfillmentCaseAdminService.toActionView(action);
    }

    /** 与自动执行共用唯一进程锁；认领后不自动重试，结果先持久留证再应用。设计§14.2。 */
    public String executeRetake(String actionNo) {
        try (var scope = FulfillmentCaseExecutionTrace.open()) {
            return executeRetakeInScope(actionNo);
        }
    }

    private String executeRetakeInScope(String actionNo) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("TAKE外呼不得在事务中运行");
        var lock = lockProvider.getObject();
        boolean acquired = false;
        try {
            acquired = lock.tryLock(3, TimeUnit.SECONDS);
            if (!acquired) throw new IllegalStateException("华昇执行锁繁忙");
            var started = self.getObject().markRetakeStarted(actionNo);
            if (started == null) return "ALREADY_STARTED_OR_FINISHED";
            try {
                OperationOutcome outcome = executor.getObject().execute(started.ticket());
                self.getObject().recordRetakeResult(actionNo, outcome);
                self.getObject().recordRetakeCallDiagnostic(actionNo, outcome);
                self.getObject().completeRetake(actionNo);
                return "TAKE_COMPLETED";
            } catch (RuntimeException failure) {
                self.getObject().completeRetakeUnknown(actionNo);
                // 任意异常消息可能包含远端凭证；边界仅输出封闭原因与异常类型，不打印原始消息。
                log.error("[Case取卡][人工动作结果未知] actionNo={}, causeKind={}, failureType={}", actionNo,
                        com.aifuli.module.supplychain.supplieradapter.huasheng.failure.HuashengDiagnosticProjector.classifyCause(failure),
                        failure.getClass().getName());
                return "TAKE_UNKNOWN";
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("原单取卡执行中断", interrupted);
        } finally {
            if (acquired) lock.unlock();
        }
    }

    /** 独立持久认领TAKE，保留原自动Operation状态与预算，新代次废弃全部旧permit。设计§14.2。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public RetakeStartContext markRetakeStarted(String actionNo) {
        var locator = actions.selectByActionNo(actionNo);
        if (locator == null || !RETRY_TAKE.equals(locator.getCommandType())) return null;
        var ctx = admin.loadCaseContext(locator.getCaseNo());
        var action = actions.selectByActionNoForUpdate(actionNo);
        if (!RECEIVED.equals(action.getExecutionStatus()) || Boolean.TRUE.equals(action.getTakeStartedFlag())) return null;
        try {
            if (action.getLeaseUntil() == null || !clock.now().isBefore(action.getLeaseUntil())) throw new IllegalStateException("动作受理已过期");
            requireState(ctx);
            requireVersions(ctx, action.getExpectedCaseVersion(), action.getExpectedGeneration());
            if (!Objects.equals(action.getOperationNo(), ctx.latestOperation().getOperationNo())) throw new IllegalStateException("原操作已变化");
            requireVerified(ctx, action.getVerifyActionNo(), action.getExpectedGeneration());
            requireBudget(ctx.bOrder().getId());
        } catch (RuntimeException rejected) {
            finish(action, UNKNOWN, "原单取卡资格失效，未发起TAKE");
            return null;
        }
        long generation = ctx.latestOperation().getExecutionGeneration() + 1;
        var now = clock.now();
        ctx.latestOperation().setExecutionGeneration(generation);
        ctx.latestOperation().setUpdatedAt(now);
        if (operations.updateById(ctx.latestOperation()) != 1) throw new IllegalStateException("取卡代次CAS失败");
        action.setExecutionStatus(STARTED); action.setTakeStartedFlag(true);
        action.setActualCaseVersion(ctx.caseDo().getVersion()); action.setActualGeneration(generation);
        action.setLeaseUntil(now.plusSeconds(HuashengFlowPolicy.LEASE_SECONDS)); action.setUpdatedAt(now);
        if (actions.updateById(action) != 1) throw new IllegalStateException("取卡认领CAS失败");
        schedule(FulfillmentTimerTaskTypes.HUASHENG_CASE_TAKE_FINALIZE, "HS:CASE_TAKE_STARTED:" + actionNo, action, action.getLeaseUntil());
        var permit = new HuashengExecutionPermit(action.getOperationNo(), action.getBOrderId(), generation,
                AdapterStepCode.TAKE_CARD, HuashengFlowTrigger.MANUAL_TAKE, action.getLeaseUntil());
        var ticket = verify.buildTicket(verifyContext(ctx), generation, FulfillmentCaseExecutionTrace.currentId(), AdapterStepCode.TAKE_CARD, HuashengFlowTrigger.MANUAL_TAKE);
        return new RetakeStartContext(ticket, permit);
    }

    public record RetakeStartContext(OperationTicket ticket, HuashengExecutionPermit permit) { }

    /** 独立事务保留实际TAKE事实；重复或迟到结果不覆盖第一份证据、不授予新执行资格。设计§14.2。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public void recordRetakeResult(String actionNo, OperationOutcome outcome) {
        var locator = actions.selectByActionNo(actionNo);
        if (locator == null || !RETRY_TAKE.equals(locator.getCommandType())) throw new IllegalArgumentException("原单取卡动作不存在");
        var ctx = admin.loadCaseContext(locator.getCaseNo());
        var action = actions.selectByActionNoForUpdate(actionNo);
        if (!Boolean.TRUE.equals(action.getTakeStartedFlag()) || (!STARTED.equals(action.getExecutionStatus()) && !UNKNOWN.equals(action.getExecutionStatus()))) return;
        if (action.getEvidenceCiphertext() != null) return;
        if (!(outcome.protocolFact() instanceof HuashengStepFact fact) || fact.endpoint() != HuashengStepFact.Endpoint.TAKE) throw new IllegalArgumentException("必须保存实际TAKE事实");
        ObjectNode node = json.createObjectNode();
        node.put("endpoint", fact.endpoint().name()); node.put("resultClass", fact.resultClass().name());
        node.put("outOrderSn", fact.outOrderSn()); node.put("orderSn", fact.orderSn()); node.put("num", fact.num());
        node.put("status", fact.status() == null ? null : fact.status().name());
        node.put("failureReason", fact.failureReason() == null ? null : fact.failureReason().name());
        var types = node.putArray("cardTypes"); fact.cardTypes().forEach(types::add);
        node.put("causeKind", fact.causeKind() == null ? null : fact.causeKind().name());
        node.put("rawErrorCode", fact.rawErrorCode());
        var attempts = node.putArray("attempts");
        for (var attempt : fact.attempts()) {
            var entry = attempts.addObject(); entry.put("endpoint", attempt.endpoint());
            entry.put("httpStatus", attempt.httpStatus()); entry.put("rawBusinessCode", attempt.rawBusinessCode());
            entry.put("elapsedMs", attempt.durationMs()); entry.put("physicalSendCount", attempt.physicalSendCount());
            entry.put("wasBusinessCallStarted", attempt.wasBusinessCallStarted());
        }
        byte[] payload = fact.protectedAssetPayload();
        boolean complete = outcome.assets().size() == 1 && payload != null
                && Arrays.equals(payload, outcome.assets().getFirst().protectedPayload());
        node.put("completeAsset", complete);
        if (payload != null) { node.put("assetPayload", java.util.Base64.getEncoder().encodeToString(payload)); Arrays.fill(payload, (byte) 0); }
        byte[] plaintext;
        try { plaintext = json.writeValueAsBytes(node); } catch (java.io.IOException failure) { throw new IllegalStateException("取卡证据编码失败", failure); }
        try {
            var encrypted = crypto.encrypt(plaintext, aad(action, ctx));
            action.setEvidenceSchemaVersion(EVIDENCE_SCHEMA_VERSION); action.setEvidenceKeyVersion(encrypted.keyVersion());
            action.setEvidenceCiphertext(encrypted.ciphertext()); action.setUpdatedAt(clock.now());
            if (actions.updateById(action) != 1) throw new IllegalStateException("取卡证据CAS失败");
        } finally { Arrays.fill(plaintext, (byte) 0); }
    }

    /** 调用日志是独立的次级审计事务，失败不能回滚已经保存的唯一完整TAKE结果。设计§14.2。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public void recordRetakeCallDiagnostic(String actionNo, OperationOutcome outcome) {
        var locator = actions.selectByActionNo(actionNo);
        if (locator == null || !RETRY_TAKE.equals(locator.getCommandType())) return;
        var ctx = admin.loadCaseContext(locator.getCaseNo());
        var action = actions.selectByActionNoForUpdate(actionNo);
        if (!STARTED.equals(action.getExecutionStatus()) || action.getEvidenceCiphertext() == null
                || !Objects.equals(action.getActualGeneration(), ctx.latestOperation().getExecutionGeneration())) return;
        if (outcome.protocolFact() instanceof HuashengStepFact fact) {
            lifecycle.recordHuashengResult(action.getOperationNo(), fact, FulfillmentCaseExecutionTrace.currentId(), clock.now());
        }
    }

    /** 只从已持久且认证成功的结果重建资产，原交付及预留COMMIT和命令完成同事务。设计§14.2。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public void completeRetake(String actionNo) {
        var locator = actions.selectByActionNo(actionNo);
        if (locator == null || !RETRY_TAKE.equals(locator.getCommandType())) return;
        var ctx = admin.loadCaseContext(locator.getCaseNo());
        var action = actions.selectByActionNoForUpdate(actionNo);
        if (!STARTED.equals(action.getExecutionStatus())) return;
        if (!Boolean.TRUE.equals(action.getTakeStartedFlag()) || action.getLeaseUntil() == null || !clock.now().isBefore(action.getLeaseUntil())
                || !Objects.equals(action.getOperationNo(), ctx.latestOperation().getOperationNo())
                || !Objects.equals(action.getActualGeneration(), ctx.latestOperation().getExecutionGeneration())
                || !Objects.equals(action.getActualCaseVersion(), ctx.caseDo().getVersion())) {
            invalidate(ctx, action); finish(action, UNKNOWN, "原单取卡围栏失效，结果只留证"); return;
        }
        requireState(ctx, actionNo);
        JsonNode query = requireVerified(ctx, action.getVerifyActionNo(), action.getExpectedGeneration());
        JsonNode evidence = readTakeEvidence(action, ctx);
        if (!HuashengStepFact.Endpoint.TAKE.name().equals(evidence.path("endpoint").asText()) || !HuashengStepFact.StepResult.ACCEPTED.name().equals(evidence.path("resultClass").asText())
                || !HuashengStepFact.Status.SUCCESS.name().equals(evidence.path("status").asText()) || !evidence.path("completeAsset").asBoolean(false)
                || !Objects.equals(evidence.path("outOrderSn").textValue(), ctx.bOrder().getBillno())
                || !Objects.equals(evidence.path("orderSn").textValue(), ctx.bOrder().getExternalOrderNo())
                || evidence.path("num").asInt() != 1) {
            invalidate(ctx, action); finish(action, UNKNOWN, "TAKE未返回原单完整合法卡券"); return;
        }
        byte[] payload = java.util.Base64.getDecoder().decode(evidence.path("assetPayload").asText());
        try {
            var codec = new HuashengType201AssetCodec();
            var card = codec.readStoredPayload(payload, 1, com.aifuli.module.supplychain.tradecore.catalog.domain.FulfillmentType.CARD_CODE_SECRET.code(), null, null, null);
            var asset = OperationAssetFact.huashengType201(card.cardCode(), card.cardSecret(), payload);
            Long reported = query.hasNonNull("totalPriceMinorUnits") ? query.get("totalPriceMinorUnits").longValue() : null;
            var permit = new HuashengExecutionPermit(action.getOperationNo(), action.getBOrderId(), action.getActualGeneration(),
                    AdapterStepCode.TAKE_CARD, HuashengFlowTrigger.MANUAL_TAKE, action.getLeaseUntil());
            var outcome = OperationOutcome.builder().outcomeClass(OperationOutcomeClass.SUCCEEDED)
                    .externalOrderNo(ctx.bOrder().getExternalOrderNo()).reportedSettlementAmount(reported).assets(List.of(asset)).build();
            lifecycle.commitHuashengSuccess(permit, outcome, FulfillmentCaseExecutionTrace.currentId());
            finish(action, SUCCEEDED, "订单已交付，Case待运营确认");
            FulfillmentCaseAdminService.afterCommitLog("[Case取卡][交付完成] caseNo={}, actionNo={}, actorId={}", action.getCaseNo(), actionNo, action.getActorId());
        } finally { Arrays.fill(payload, (byte) 0); }
    }

    /** 未知终结不释放资金，不退还人工额度，独立密文仍保留。设计§14.2。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public void completeRetakeUnknown(String actionNo) {
        var locator = actions.selectByActionNo(actionNo);
        if (locator == null || !RETRY_TAKE.equals(locator.getCommandType())) return;
        var ctx = admin.loadCaseContext(locator.getCaseNo());
        var action = actions.selectByActionNoForUpdate(actionNo);
        if (!STARTED.equals(action.getExecutionStatus()) && !RECEIVED.equals(action.getExecutionStatus())) return;
        invalidate(ctx, action); finish(action, UNKNOWN, "原单取卡结果未知，不能重投旧动作或失败释放");
    }

    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public String finalizeExpiredRetake(String actionNo) {
        var locator = actions.selectByActionNo(actionNo);
        if (locator == null || !RETRY_TAKE.equals(locator.getCommandType())) return "SKIPPED";
        var ctx = admin.loadCaseContext(locator.getCaseNo());
        var action = actions.selectByActionNoForUpdate(actionNo);
        if (!STARTED.equals(action.getExecutionStatus()) && !RECEIVED.equals(action.getExecutionStatus())) return "SKIPPED";
        if (action.getLeaseUntil() != null && clock.now().isBefore(action.getLeaseUntil())) {
            schedule(FulfillmentTimerTaskTypes.HUASHENG_CASE_TAKE_FINALIZE, "HS:CASE_TAKE_UNTIL:" + actionNo + ":" + action.getLeaseUntil(), action, action.getLeaseUntil());
            return "LEASE_NOT_EXPIRED";
        }
        invalidate(ctx, action); finish(action, UNKNOWN, "原单取卡租约到期，结果未知"); return "FINALIZED_UNKNOWN";
    }

    private void requireState(FulfillmentCaseAdminService.CaseContext ctx) {
        requireState(ctx, null);
    }

    private void requireState(FulfillmentCaseAdminService.CaseContext ctx, String ownActionNo) {
        if (!FulfillmentCaseAdminService.isVerifiableCase(ctx.caseDo(), ctx.bOrder(), ctx.order(), ctx.request())
                || !Objects.equals(ctx.bOrder().getFulfillmentStatus(), BOrderFulfillmentStatus.SUCCEEDED.getCode())
                || !FulfillmentExceptionReasonCodes.HUASHENG_RECOVERY_LIMIT.equals(ctx.caseDo().getReasonCode())
                || !Objects.equals(ctx.latestOperation().getStatus(), SupplierOrderOperationStatus.MANUAL.getCode())) throw new IllegalStateException("仅支持供应商成功、平台人工且恢复到限的原单");
        admin.requireHuashengCard(ctx, "retry-take");
        var checkpoint = verify.decryptCheckpoint(verifyContext(ctx));
        if (!Objects.equals(checkpoint.placeParameters().outOrderSn(), ctx.bOrder().getBillno())
                || !Objects.equals(checkpoint.orderSn(), ctx.bOrder().getExternalOrderNo()) || checkpoint.placeParameters().num() != 1
                || checkpoint.pendingAssetPayload() != null || ctx.bOrder().getExternalOrderNo() == null || ctx.bOrder().getExternalOrderNo().isBlank()) throw new IllegalStateException("原单冻结身份或待核资产不满足取卡条件");
        if (!assets.selectList(new LambdaQueryWrapper<com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentAssetDO>()
                .eq(com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentAssetDO::getBOrderId, ctx.bOrder().getId()).last("FOR UPDATE")).isEmpty()) throw new IllegalStateException("原单已有资产记录，禁止重取覆盖");
        // 已有受保护原卡应走本地交付调查，不能再次外呼覆盖；当前动作仅允许消费自己的留证。
        for (var previous : actions.selectList(new LambdaQueryWrapper<FulfillmentCaseActionDO>()
                .eq(FulfillmentCaseActionDO::getBOrderId, ctx.bOrder().getId())
                .eq(FulfillmentCaseActionDO::getCommandType, RETRY_TAKE)
                .isNotNull(FulfillmentCaseActionDO::getEvidenceCiphertext).last("FOR UPDATE"))) {
            if (!Objects.equals(previous.getActionNo(), ownActionNo) && readTakeEvidence(previous, ctx).hasNonNull("assetPayload")) {
                throw new IllegalStateException("原单已有受保护取卡结果，禁止重复取卡");
            }
        }
        var snapshot = funds.lockSnapshotByReference(ctx.request().fundsBuyerId(), FundReferenceType.CARD_ORDER.code(), ctx.request().getRequestNo());
        if (snapshot == null || snapshot.status() != FundReservationService.RESERVED || snapshot.committedAmount() != 0
                || snapshot.releasedAmount() != 0 || snapshot.remainingAmount() <= 0 || snapshot.remainingAmount() != snapshot.totalAmount()
                || !Objects.equals(snapshot.totalAmount(), ctx.order().getBuyerSettlementAmount())) throw new IllegalStateException("原预留缺失、已释放或金额状态矛盾");
    }

    private JsonNode requireVerified(FulfillmentCaseAdminService.CaseContext ctx, String verifyNo, Long verifiedGeneration) {
        var source = actions.selectByActionNo(verifyNo);
        // 外单引用先拒绝，避免持有本聚合锁时再锁另一聚合的命令而产生反向锁序。
        if (source == null || !Objects.equals(source.getBOrderId(), ctx.bOrder().getId())) throw new IllegalStateException("核实证据不属于原单");
        source = actions.selectByActionNoForUpdate(verifyNo);
        if (source == null || !VERIFY_ORIGIN.equals(source.getCommandType()) || !SUCCEEDED.equals(source.getExecutionStatus())
                || !Boolean.TRUE.equals(source.getQueryStartedFlag()) || !Objects.equals(source.getCaseId(), ctx.caseDo().getId())
                || !Objects.equals(source.getOperationNo(), ctx.latestOperation().getOperationNo())
                || !Objects.equals(source.getBOrderId(), ctx.bOrder().getId()) || !Objects.equals(source.getActualGeneration(), verifiedGeneration)
                || !Objects.equals(source.getActualCaseVersion(), ctx.caseDo().getVersion())
                || source.getFreshUntil() == null || !clock.now().isBefore(source.getFreshUntil())
                || !FulfillmentCaseAdminService.CONCLUSION_ORDER_SUCCEEDED.equals(source.getVerifyConclusion())) throw new IllegalStateException("必须引用新鲜且同原单代次的成功核实");
        var e = admin.readEvidence(source, ctx);
        if (!e.path("validIdentity").asBoolean(false) || !HuashengStepFact.Endpoint.QUERY.name().equals(e.path("endpoint").asText())
                || !HuashengStepFact.StepResult.ACCEPTED.name().equals(e.path("resultClass").asText()) || !HuashengStepFact.Status.SUCCESS.name().equals(e.path("status").asText())
                || !Objects.equals(e.path("outOrderSn").textValue(), ctx.bOrder().getBillno())
                || !Objects.equals(e.path("orderSn").textValue(), ctx.bOrder().getExternalOrderNo()) || e.path("num").asInt() != 1
                || e.path("hasAsset").asBoolean(true)
                || !(HuashengStepFact.RefundStatus.NONE.name().equals(e.path("refundStatus").asText()) || HuashengStepFact.RefundStatus.ABSENT.name().equals(e.path("refundStatus").asText()))
                || !(HuashengStepFact.IsTake.Y.name().equals(e.path("isTake").asText()) || HuashengStepFact.IsTake.N.name().equals(e.path("isTake").asText()))) throw new IllegalStateException("原单核实存在退款、身份或提卡状态矛盾");
        return e;
    }

    private void requireVersions(FulfillmentCaseAdminService.CaseContext ctx, Long caseVersion, Long generation) {
        if (!Objects.equals(caseVersion, ctx.caseDo().getVersion()) || !Objects.equals(generation, ctx.latestOperation().getExecutionGeneration())) throw new IllegalStateException("原单Case版本或代次已变化");
    }

    private void requireBudget(Long bOrderId) {
        var history = actions.selectList(new LambdaQueryWrapper<FulfillmentCaseActionDO>()
                .eq(FulfillmentCaseActionDO::getBOrderId, bOrderId).eq(FulfillmentCaseActionDO::getCommandType, RETRY_TAKE)
                .eq(FulfillmentCaseActionDO::getTakeStartedFlag, true).last("FOR UPDATE"));
        if (history.size() >= MAX_MANUAL_TAKES) throw new IllegalStateException("原单人工取卡3次额度已用尽");
        for (var previous : history) {
            if (previous.getLeaseUntil() == null || clock.now().isBefore(previous.getLeaseUntil().minusSeconds(HuashengFlowPolicy.LEASE_SECONDS).plusSeconds(MANUAL_INTERVAL_SECONDS))) throw new IllegalStateException("原单人工取卡间隔不得少于60秒");
        }
    }

    private void invalidate(FulfillmentCaseAdminService.CaseContext ctx, FulfillmentCaseActionDO action) {
        if (action.getActualGeneration() != null && Objects.equals(action.getOperationNo(), ctx.latestOperation().getOperationNo())
                && Objects.equals(action.getActualGeneration(), ctx.latestOperation().getExecutionGeneration())) {
            ctx.latestOperation().setExecutionGeneration(action.getActualGeneration() + 1); ctx.latestOperation().setUpdatedAt(clock.now());
            if (operations.updateById(ctx.latestOperation()) != 1) throw new IllegalStateException("取卡失效代次CAS失败");
        }
    }

    private void finish(FulfillmentCaseActionDO action, String status, String summary) {
        action.setExecutionStatus(status); action.setUpdatedAt(clock.now()); action.setCompletionSummary(summary);
        if (actions.update(action, new LambdaUpdateWrapper<FulfillmentCaseActionDO>().eq(FulfillmentCaseActionDO::getId, action.getId())
                .set(FulfillmentCaseActionDO::getActiveIntentFlag, null)) != 1) throw new IllegalStateException("取卡命令完成CAS失败");
    }

    private void schedule(String task, String key, FulfillmentCaseActionDO action, LocalDateTime at) {
        timer.scheduleOnce(task, key, json.createObjectNode().put("actionNo", action.getActionNo()), clock.toInstant(at));
    }

    private byte[] aad(FulfillmentCaseActionDO action, FulfillmentCaseAdminService.CaseContext ctx) {
        return String.join("|", EVIDENCE_PURPOSE, action.getActionNo(), action.getCaseNo(), action.getOperationNo(),
                ctx.bOrder().getConnectorVersionId().toString(), ctx.bOrder().getOfferVersionId().toString(), action.getActualGeneration().toString()).getBytes(StandardCharsets.UTF_8);
    }

    private JsonNode readTakeEvidence(FulfillmentCaseActionDO action, FulfillmentCaseAdminService.CaseContext ctx) {
        if (!Objects.equals(action.getEvidenceSchemaVersion(), EVIDENCE_SCHEMA_VERSION) || action.getEvidenceCiphertext() == null) throw new IllegalStateException("取卡结果证据缺失");
        byte[] plaintext = crypto.decrypt(action.getEvidenceCiphertext(), action.getEvidenceKeyVersion(), aad(action, ctx));
        try { return json.readTree(plaintext); } catch (java.io.IOException invalid) { throw new IllegalStateException("取卡证据不可解析"); }
        finally { Arrays.fill(plaintext, (byte) 0); }
    }

    private FulfillmentCaseVerifyExecutionService.CaseContext verifyContext(FulfillmentCaseAdminService.CaseContext ctx) {
        return new FulfillmentCaseVerifyExecutionService.CaseContext(ctx.caseDo(), ctx.bOrder(), ctx.request(), ctx.order(), ctx.latestOperation());
    }
}
