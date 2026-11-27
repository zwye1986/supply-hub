package com.aifuli.module.supplychain.border.fulfillment.application;

import com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus;
import com.aifuli.module.supplychain.border.fulfillment.application.huashengflow.HuashengCheckpoint;
import com.aifuli.module.supplychain.border.fulfillment.application.huashengflow.HuashengCheckpointCodec;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.*;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.order.dal.dataobject.OrderStatusLogDO;
import com.aifuli.module.supplychain.border.order.dal.mysql.OrderStatusLogMapper;
import com.aifuli.module.supplychain.border.order.dal.mysql.SupplyChainOrderMapper;
import com.aifuli.module.supplychain.border.order.domain.BOrderFulfillmentStatus;
import com.aifuli.module.supplychain.border.order.domain.SupplierOrderOperationStatus;
import com.aifuli.module.supplychain.border.order.domain.SupplyChainOrderTypes;
import com.aifuli.module.supplychain.infrastructure.identity.OrderNoAllocationService;
import com.aifuli.module.supplychain.infrastructure.identity.OrderNoAllocationService.PurchaseAttemptNumbers;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.routing.application.SupplierRoutingApplicationService;
import com.aifuli.module.supplychain.routing.domain.RoutingCandidate;
import com.aifuli.module.supplychain.routing.domain.RoutingInput;
import com.aifuli.module.supplychain.tradecore.account.application.FundReservationService;
import com.aifuli.module.supplychain.tradecore.account.domain.FundReferenceType;
import com.aifuli.module.supplychain.tradecore.catalog.application.CurrentSupplyEligibilityReader;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentCaseActionCodes.*;

/**
 * 人工态新采购的本地事务：保留原Request及预留，结束源尝试并提交唯一新尝试。
 * 取号在事务外，SKU锁先于聚合锁，外呼仅由提交后的Outbox执行。
 * 设计：docs/superpowers/specs/2026-11-13-manual-failure-and-refulfillment-design.md#53-建立新尝试与切换活动引用原子提交。
 */
@Service
@RequiredArgsConstructor
public class FulfillmentRefulfillmentLifecycle {
    private final FulfillmentCaseAdminService admin;
    private final FulfillmentAcceptanceLifecycle preparation;
    private final FulfillmentCaseActionMapper actions;
    private final FulfillmentExceptionCaseMapper cases;
    private final BOrderMapper bOrders;
    private final FulfillmentOperationMapper operations;
    private final FulfillmentRequestMapper requests;
    private final SupplyChainOrderMapper orders;
    private final OrderStatusLogMapper statusLogs;
    private final FulfillmentAssetMapper assets;
    private final SupplierRoutingRoundMapper rounds;
    private final SupplierRoutingRecordMapper records;
    private final PlatformSkuMapper skus;
    private final SupplierMapper suppliers;
    private final FundReservationService funds;
    private final SupplierRoutingApplicationService routing;
    private final CurrentSupplyEligibilityReader eligibility;
    private final OutboxEventRepository outbox;
    private final SupplyChainDatabaseClock clock;
    private final ObjectMapper json;
    private final HuashengCheckpointCodec checkpointCodec;
    private final ObjectProvider<OrderNoAllocationService> numbers;
    private final ObjectProvider<FulfillmentRefulfillmentLifecycle> self;

    public FulfillmentCaseAdminService.CaseActionView refulfill(FulfillmentCaseAdminService.RefulfillCommand command) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(command.actorId(), "管理端操作人必需");
        Objects.requireNonNull(command.mode(), "采购模式必需");
        if (command.caseNo() == null || command.caseNo().isBlank()
                || command.actionNo() == null || command.actionNo().isBlank() || command.actionNo().length() > 32
                || command.reason() == null || command.reason().isBlank() || command.reason().length() > 512
                || command.expectedCaseVersion() == null || command.expectedCaseVersion() < 0
                || command.expectedGeneration() == null || command.expectedGeneration() < 0) {
            throw new IllegalArgumentException("重采编号、原因、版本与代次必需");
        }
        // 仅探测是否需要取号；真正幂等指纹在锁内校验，并发落败可消耗未使用的号但不得重发。
        PurchaseAttemptNumbers attemptNumbers = actions.selectByActionNo(command.actionNo()) == null
                ? numbers.getObject().preparePurchaseAttempt() : null;
        return self.getObject().switchAttempt(command, attemptNumbers, FulfillmentCaseExecutionTrace.currentId());
    }

    @Transactional(transactionManager = FulfillmentCaseAdminService.TRANSACTION_MANAGER, rollbackFor = Exception.class)
    public FulfillmentCaseAdminService.CaseActionView switchAttempt(FulfillmentCaseAdminService.RefulfillCommand command,
                                                                   PurchaseAttemptNumbers attemptNumbers, String traceId) {
        var locator = cases.selectOne(FulfillmentExceptionCaseDO::getCaseNo, command.caseNo());
        if (locator == null) throw new IllegalArgumentException("Case不存在");
        var locatedOrder = Objects.requireNonNull(orders.selectById(locator.getOrderId()), "平台订单不存在");
        var sku = Objects.requireNonNull(skus.selectByIdForUpdate(locatedOrder.getPlatformSkuId()), "原SKU不存在");
        var ctx = admin.loadCaseContext(command.caseNo());
        String type = command.mode() == FulfillmentCaseAdminService.RefulfillMode.SAME_SUPPLIER
                ? REFULFILL_SAME_SUPPLIER : REFULFILL_REROUTE;
        byte[] fingerprint = FulfillmentCaseAdminService.fingerprint(command.actorId(), type, command.caseNo(),
                ctx.bOrder().getBOrderNo(), ctx.latestOperation().getOperationNo(), command.expectedCaseVersion(),
                command.expectedGeneration(), null, command.reason());
        var previous = actions.selectByActionNoForUpdate(command.actionNo());
        if (previous != null) {
            if (!Arrays.equals(previous.getRequestFingerprint(), fingerprint)) throw new IllegalArgumentException("ActionNo replay with different fingerprint");
            // 重放返回锁内当前读，不能再用外层早已建立的RR快照丢掉刚提交的action／目标尝试。
            var target = previous.getTargetBOrderId() == null ? null : bOrders.selectOne(new LambdaQueryWrapper<BOrderDO>()
                    .eq(BOrderDO::getId, previous.getTargetBOrderId()).last("FOR UPDATE"));
            return FulfillmentCaseAdminService.toActionView(previous, target);
        }
        admin.requireHuashengCard(ctx, type);
        if (!Boolean.TRUE.equals(ctx.bOrder().getActiveFlag()) || !Objects.equals(ctx.request().getActiveBOrderId(), ctx.bOrder().getId())
                || !Objects.equals(ctx.caseDo().getActiveCaseFlag(), 1)
                || ctx.order().getOrderStatus() != SupplyChainOrderStatus.MANUAL.getCode()
                || ctx.request().getStatus() != FulfillmentRequestStatus.MANUAL.getCode()
                || !Objects.equals(ctx.caseDo().getVersion(), command.expectedCaseVersion())
                || !Objects.equals(ctx.latestOperation().getExecutionGeneration(), command.expectedGeneration())) {
            throw new IllegalStateException("仅当前活动人工Case且版本、代次匹配时可重采");
        }
        var now = clock.now();
        ObjectNode snapshot = json.createObjectNode();
        snapshot.put("sourceBOrderId", ctx.bOrder().getId()); snapshot.put("sourceOperationNo", ctx.latestOperation().getOperationNo());
        var before = admin.resolutionState(ctx); snapshot.set("before", before);
        var reservation = funds.lockSnapshotByReference(ctx.request().fundsBuyerId(), FundReferenceType.CARD_ORDER.code(), ctx.request().getRequestNo());
        FulfillmentCaseAdminService.resolutionFunds(before, reservation);
        String rejection = null;
        if (assets.selectCount(new LambdaQueryWrapper<FulfillmentAssetDO>().eq(FulfillmentAssetDO::getFulfillmentRequestId, ctx.request().getId())
                .in(FulfillmentAssetDO::getLifecycleStatus, FulfillmentAssetStatus.AVAILABLE.getCode(), FulfillmentAssetStatus.DELIVERED.getCode())) > 0) rejection = LOCAL_DELIVERY_CONFLICT;
        else if (reservation == null || reservation.status() != FundReservationService.RESERVED || reservation.committedAmount() != 0
                || reservation.releasedAmount() != 0 || reservation.remainingAmount() != ctx.order().getBuyerSettlementAmount()) rejection = RESERVATION_CONFLICT;
        if (reservation != null) snapshot.put("reservationNo", reservation.reservationNo());
        RoutingCandidate selected = null;
        BOrderDO target = null;
        SupplierRoutingApplicationService.RoutingSnapshot route = null;
        HuashengCheckpoint.PlaceParameters sourceParameters = null;
        if (rejection == null && command.mode() == FulfillmentCaseAdminService.RefulfillMode.SAME_SUPPLIER) {
            sourceParameters = admin.decryptCheckpoint(ctx).placeParameters();
            if (routing.exceedsDailyQuotaForRefulfillment(ctx.bOrder().getSupplierId(), sku.getId(), ctx.order().getQuantity(), ctx.bOrder().getId())) {
                rejection = SupplierRoutingApplicationService.REJECT_DAILY_QUOTA_EXCEEDED;
            } else {
                var supplier = Objects.requireNonNull(suppliers.selectById(ctx.bOrder().getSupplierId()), "原供应商不存在");
                selected = new RoutingCandidate(0, supplier.getId(), supplier.getSupplierCode(), supplier.getSupplierName(),
                        ctx.bOrder().getOfferId(), ctx.bOrder().getOfferVersionId(), ctx.bOrder().getConnectorVersionId(), ctx.bOrder().getInventorySourceId(),
                        ctx.bOrder().getSupplierSettlementUnitPrice(), ctx.bOrder().getCurrency(), null, null, true, "CONFIRMED", List.of(), null, null, null, null);
            }
        } else if (rejection == null) {
            var input = new RoutingInput(ctx.order().getBuyerId(), ctx.order().getProjectId(), sku.getId(), sku.getFulfillmentType(),
                    ctx.order().getQuantity(), now, Map.of(), null, ctx.order().getBuyerSettlementAmount() / ctx.order().getQuantity(), ctx.bOrder().getId());
            var result = eligibility.readProject(input);
            route = result.routingSnapshot();
            if (!result.confirmed() || route == null || !route.decision().selected()) {
                rejection = route == null ? String.join(",", result.reasonCodes()) : route.decision().reasonCode();
                snapshot.set("routingReasons", json.valueToTree(result.reasonCodes()));
                if (route != null) snapshot.set("candidates", json.valueToTree(route.decision().orderedCandidates()));
            } else selected = route.decision().selectedCandidate();
        }
        var action = FulfillmentCaseActionDO.builder().actionNo(command.actionNo()).caseId(ctx.caseDo().getId()).caseNo(command.caseNo())
                .bOrderId(ctx.bOrder().getId()).operationNo(ctx.latestOperation().getOperationNo()).commandType(type)
                .actorId(command.actorId()).requestReason(command.reason()).requestFingerprint(fingerprint)
                .expectedCaseVersion(command.expectedCaseVersion()).expectedGeneration(command.expectedGeneration())
                .resolutionSource(RESOLUTION_SOURCE_OFFLINE).resolutionSnapshotSchemaVersion(RESOLUTION_SNAPSHOT_SCHEMA_VERSION)
                .executionStatus(rejection == null ? SUCCEEDED : FAILED).createdAt(now).updatedAt(now).completedAt(now).version(0L).build();
        if (rejection != null) {
            snapshot.put("failureReasonCode", rejection); snapshot.set("after", before.deepCopy());
            action.setCompletionSummary(rejection);
        } else {
            String billno = Objects.requireNonNull(attemptNumbers, "新采购必须预分配供应商请求号和尝试号").billno();
            int attemptNo = bOrders.selectList(new LambdaQueryWrapper<BOrderDO>().eq(BOrderDO::getFulfillmentRequestId, ctx.request().getId()).last("FOR UPDATE"))
                    .stream().mapToInt(BOrderDO::getAttemptNo).max().orElseThrow() + 1;
            for (var operation : operations.selectList(new LambdaQueryWrapper<FulfillmentOperationDO>().eq(FulfillmentOperationDO::getBOrderId, ctx.bOrder().getId()).last("FOR UPDATE"))) {
                if (operation.getStatus() == SupplierOrderOperationStatus.SUCCEEDED.getCode() || operation.getStatus() == SupplierOrderOperationStatus.FAILED.getCode()) continue;
                operation.setStatus(SupplierOrderOperationStatus.FAILED.getCode()); operation.setExecutionGeneration(Math.incrementExact(operation.getExecutionGeneration()));
                operation.setCompletedAt(now); operation.setUpdatedAt(now);
                if (operations.update(operation, new LambdaUpdateWrapper<FulfillmentOperationDO>().eq(FulfillmentOperationDO::getId, operation.getId())
                        .set(FulfillmentOperationDO::getExecutionLeaseUntil, null).set(FulfillmentOperationDO::getNextRecoverAt, null)) != 1) throw new IllegalStateException("旧操作失效CAS失败");
            }
            var source = ctx.bOrder(); source.setFulfillmentStatus(BOrderFulfillmentStatus.FAILED.getCode());
            source.setTerminalReasonCode(MANUAL_CONFIRMED_FAILURE); source.setTerminalReasonNote(SupplierOrderLifecycle.sanitizeNote(command.reason()));
            source.setActiveFlag(null); source.setCompletedAt(now); source.setUpdatedAt(now);
            if (bOrders.update(source, new LambdaUpdateWrapper<BOrderDO>().eq(BOrderDO::getId, source.getId()).set(BOrderDO::getActiveFlag, null)) != 1) throw new IllegalStateException("源尝试失活CAS失败");
            var next = preparation.createBOrder(ctx.order(), ctx.request(), selected, now, billno, attemptNumbers.bOrderNo(), attemptNo);
            bOrders.insert(next);
            target = next;
            var operation = sourceParameters == null ? preparation.createOperation(next, ctx.request(), sku, ctx.order().getFulfillmentAccountType(),
                            ctx.order().getFulfillmentAccountValue(), traceId, now)
                    : preparation.createHuashengPreparedOperation(next, new HuashengCheckpoint.PlaceParameters(billno, sourceParameters.couponId(),
                    sourceParameters.num(), sourceParameters.expireTime(), sourceParameters.outMobile(), sourceParameters.notifyUrl()), traceId, now);
            operations.insert(operation);
            if (route != null) {
                int sequence = rounds.selectList(new LambdaQueryWrapper<SupplierRoutingRoundDO>().eq(SupplierRoutingRoundDO::getOrderId, ctx.order().getId()).last("FOR UPDATE"))
                        .stream().mapToInt(SupplierRoutingRoundDO::getRoundSequence).max().orElse(0) + 1;
                var saved = preparation.persistRouting(ctx.order(), ctx.request(), route, ctx.order().getSkuCodeSnapshot(),
                        ctx.order().getBuyerSettlementAmount() / ctx.order().getQuantity(), sequence, now);
                if (records.attachBOrder(saved.selectedRecordId(), next.getId()) != 1) throw new IllegalStateException("新路由关联失败");
                action.setTargetRoutingRoundId(saved.roundId());
            }
            if (requests.replaceManualBOrder(ctx.request().getId(), source.getId(), ctx.request().getAggregateVersion(), next.getId(), now) != 1) throw new IllegalStateException("活动尝试切换CAS失败");
            var order = ctx.order(); short fromStatus = order.getOrderStatus();
            order.setOrderStatus(SupplyChainOrderStatus.PROCESSING.getCode()); order.setBusinessStage(SupplyChainOrderTypes.STAGE_CARD_AWAITING_RESULT);
            order.setDisplaySupplierId(selected.supplierId()); order.setDisplaySupplierCode(selected.supplierCode()); order.setDisplaySupplierName(selected.supplierName());
            order.setDetailVersion(Math.incrementExact(order.getDetailVersion())); order.setUpdatedAt(now);
            if (orders.update(order, new LambdaUpdateWrapper<com.aifuli.module.supplychain.border.order.dal.dataobject.SupplyChainOrderDO>()
                    .eq(com.aifuli.module.supplychain.border.order.dal.dataobject.SupplyChainOrderDO::getId, order.getId())
                    .set(com.aifuli.module.supplychain.border.order.dal.dataobject.SupplyChainOrderDO::getCompletedAt, null)) != 1) throw new IllegalStateException("平台重采状态CAS失败");
            statusLogs.insert(OrderStatusLogDO.builder().orderId(order.getId()).detailVersion(order.getDetailVersion()).fromOrderStatus(fromStatus).toOrderStatus(order.getOrderStatus())
                    .fromAftersaleStatus(order.getAftersaleStatus()).toAftersaleStatus(order.getAftersaleStatus()).businessStage(order.getBusinessStage())
                    .sourceEventType(type).sourceEventNo(command.actionNo()).reasonCode(MANUAL_CONFIRMED_FAILURE).traceId(traceId).createdAt(now).build());
            preparation.schedulePreparationWatchdogIfApplicable(operation, traceId, now);
            outbox.appendLocal(FulfillmentOutboxCodes.AGGREGATE_B_ORDER, next.getBOrderNo(), 0,
                    FulfillmentOutboxCodes.EVENT_FULFILLMENT_OPERATION_READY, FulfillmentOutboxCodes.TARGET_FULFILLMENT_OPERATION_WORKER,
                    Map.of("operationNo", operation.getOperationNo(), "bOrderNo", next.getBOrderNo()), traceId, order.getOrderNo(), command.actionNo(), now);
            var caseDo = ctx.caseDo(); caseDo.setStatus(FulfillmentExceptionCaseStatus.RESOLVED.getCode()); caseDo.setResolutionAction(type);
            caseDo.setResolutionNote(command.reason()); caseDo.setOperatorId(command.actorId()); caseDo.setResolvedAt(now); caseDo.setUpdatedAt(now);
            if (cases.update(caseDo, new LambdaUpdateWrapper<FulfillmentExceptionCaseDO>().eq(FulfillmentExceptionCaseDO::getId, caseDo.getId())
                    .set(FulfillmentExceptionCaseDO::getActiveCaseFlag, null)) != 1) throw new IllegalStateException("原Case结案CAS失败");
            action.setTargetBOrderId(next.getId()); action.setTargetOperationNo(operation.getOperationNo());
            action.setCompletionSummary("新采购尝试已提交，继续占用原冻结资金；不代表供应商已履约成功");
            snapshot.put("targetBOrderId", next.getId()); snapshot.put("targetOperationNo", operation.getOperationNo());
            if (AdapterStepCode.PLACE_ORDER.name().equals(operation.getAdapterStepCode())
                    && operation.getCheckpointCiphertext() != null) {
                var checkpoint = checkpointCodec.decrypt(new HuashengCheckpointCodec.Stored(operation.getCheckpointSchemaVersion(),
                        operation.getCheckpointKeyVersion(), operation.getCheckpointCiphertext()), new HuashengCheckpoint.Binding(next.getId(),
                        next.getBOrderNo(), operation.getOperationNo(), operation.getSequenceNo(), AdapterStepCode.valueOf(operation.getAdapterStepCode()),
                        next.getConnectorVersionId(), next.getOfferVersionId(), operation.getConfigDigest()));
                snapshot.put("parameterDigest", HuashengCheckpointCodec.placeDigest(checkpoint.placeParameters()));
            }
            var after = admin.resolutionState(admin.loadCaseContext(command.caseNo()));
            after.put("targetBOrderStatus", next.getFulfillmentStatus()); after.put("targetOperationStatus", operation.getStatus());
            FulfillmentCaseAdminService.resolutionFunds(after, reservation); snapshot.set("after", after);
            FulfillmentCaseAdminService.afterCommitLog("[Case重新采购][新尝试已提交] actionNo={}, caseNo={}, orderNo={}, sourceBOrderId={}, targetBOrderId={}, mode={}, actorId={}, traceId={}",
                    command.actionNo(), command.caseNo(), order.getOrderNo(), source.getId(), next.getId(), command.mode(), command.actorId(), traceId);
        }
        var afterContext = admin.loadCaseContext(command.caseNo());
        action.setActualCaseVersion(afterContext.caseDo().getVersion()); action.setActualGeneration(afterContext.latestOperation().getExecutionGeneration());
        try { action.setResolutionSnapshotJson(json.writeValueAsString(snapshot)); }
        catch (java.io.IOException failure) { throw new IllegalStateException("重采审计编码失败", failure); }
        actions.insert(action);
        return FulfillmentCaseAdminService.toActionView(action, target);
    }
}
