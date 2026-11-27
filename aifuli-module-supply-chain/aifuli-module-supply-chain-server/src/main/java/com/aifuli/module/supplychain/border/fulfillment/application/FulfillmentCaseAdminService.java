package com.aifuli.module.supplychain.border.fulfillment.application;

import com.aifuli.module.supplychain.border.fulfillment.application.huashengflow.HuashengCheckpoint;
import com.aifuli.module.supplychain.border.fulfillment.application.huashengflow.HuashengCheckpointCodec;
import com.aifuli.module.supplychain.border.fulfillment.application.huashengflow.HuashengErrorClassification;
import com.aifuli.module.supplychain.border.fulfillment.application.huashengflow.HuashengExecutionPermit;
import com.aifuli.module.supplychain.border.fulfillment.application.huashengflow.HuashengFlowTrigger;
import com.aifuli.module.supplychain.border.fulfillment.application.huashengflow.HuashengStableFailureReason;
import com.aifuli.module.supplychain.border.fulfillment.application.cardshop.CardshopCaseService;
import com.aifuli.module.supplychain.border.fulfillment.application.cardshop.CardshopCheckpointCodec;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.BOrderDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentCaseActionDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentExceptionCaseDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentOperationDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentRequestDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.BOrderMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentCaseActionMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentExceptionCaseMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentOperationMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentRequestMapper;
import com.aifuli.module.supplychain.border.fulfillment.domain.AdapterStepCode;
import com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentExceptionCaseStatus;
import com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentTimerTaskTypes;
import com.aifuli.module.supplychain.border.fulfillment.domain.OperationOutcome;
import com.aifuli.module.supplychain.border.fulfillment.domain.OperationOutcomeClass;
import com.aifuli.module.supplychain.border.order.dal.dataobject.SupplyChainOrderDO;
import com.aifuli.module.supplychain.border.order.dal.mysql.SupplyChainOrderMapper;
import com.aifuli.module.supplychain.border.order.domain.BOrderFulfillmentStatus;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimer;
import com.aifuli.module.supplychain.supplieradapter.metadata.HuashengOrderV1Metadata;
import com.aifuli.module.supplychain.supplieradapter.metadata.PublishedConnectorConfigurationResolver;
import com.aifuli.module.supplychain.tradecore.account.application.FundReservationService;
import com.aifuli.module.supplychain.tradecore.account.domain.FundReferenceType;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Objects;

import static com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentCaseActionCodes.*;

/**
 * 履约异常 Case 人工核实与失败关单受控应用服务（两步命令的受理与查询）。
 *
 * <p>职责（设计 §6）：
 * <ul>
 *   <li>查询：Case、原单状态、资金处置摘要、脱敏证据及可操作条件；只读不外呼；</li>
 *   <li>核实受理：同事务命令审计＋持久 Timer 提交；HTTP 成功只表示命令已受理，
 *       外呼执行由 {@link FulfillmentCaseVerifyExecutionService} 承担；</li>
 *   <li>失败确认：仅接受同 Case 最近成功、生成后不超过 5 分钟、同当前代次且未失效的核实结果；
 *       由真实操作人在同事务结案，不提供独立释放资金按钮。</li>
 * </ul>
 *
 * <p>不变量：命令指纹绑定真实 actor、命令类型、Case／原单身份及全部业务参数；
 * 相同 actionNo 且相同指纹幂等返回，同号异参拒绝；核实与动账权限分开；服务端始终复核。
 *
 * <p>设计：docs/superpowers/specs/2026-10-13-huasheng-error-classification-and-failure-closure-design.md#6-存量人工单的受控入口。
 */
@Slf4j
@Service
public class FulfillmentCaseAdminService {

    public static final String TRANSACTION_MANAGER = "supplyChainTransactionManager";

    /** 核实结论：供应商已取消且零交付退款成功，具备 §5.2 失败确认资格。 */
    public static final String CONCLUSION_SUPPLIER_CANCELLED = "HUASHENG_SUPPLIER_CANCELLED";
    /** 核实结论：供应商终态失败且退款成功，具备 §5.2 失败确认资格。 */
    public static final String CONCLUSION_SUPPLIER_FAILED = "HUASHENG_SUPPLIER_FAILED";
    /** 核实结论：可信未建单（四次有效 7014），具备 §5.4 失败确认资格。 */
    public static final String CONCLUSION_NOT_CREATED = "HUASHENG_NOT_CREATED";
    /** 核实结论：原单仍在途，不提供失败确认资格。 */
    public static final String CONCLUSION_ORDER_WAITING = "SUPPLIER_ORDER_WAITING";
    /** 核实结论：原单已成功，禁止失败释放。 */
    public static final String CONCLUSION_ORDER_SUCCEEDED = "SUPPLIER_ORDER_SUCCEEDED";
    /** 核实结论：退款未完成或已提卡，不可失败确认。 */
    public static final String CONCLUSION_REFUND_PENDING = "SUPPLIER_REFUND_PENDING";
    /** 核实结论：查无此单但未满足可信未建单判据，不可确认。 */
    public static final String CONCLUSION_ORDER_NOT_FOUND = "SUPPLIER_ORDER_NOT_FOUND";
    /** 核实结论：查询被拒或结果未知，不可确认。 */
    public static final String CONCLUSION_QUERY_REJECTED = "SUPPLIER_QUERY_REJECTED";

    private final FulfillmentExceptionCaseMapper exceptionCaseMapper;
    private final FulfillmentCaseActionMapper caseActionMapper;
    private final FulfillmentOperationMapper operationMapper;
    private final BOrderMapper bOrderMapper;
    private final com.aifuli.module.supplychain.border.fulfillment.dal.mysql.RechargeFrequencyExecutionMapper executionMapper;
    private final com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort envelopeCrypto;
    private final FulfillmentRequestMapper requestMapper;
    private final SupplyChainOrderMapper orderMapper;
    private final FundReservationService fundReservationService;
    private final SupplierOrderLifecycle supplierOrderLifecycle;
    private final PublishedConnectorConfigurationResolver connectorResolver;
    private final HuashengCheckpointCodec checkpointCodec;
    private final PersistentTimer timer;
    private final SupplyChainDatabaseClock databaseClock;
    private final ObjectMapper objectMapper;
    private final com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentAssetMapper assetMapper;

    public FulfillmentCaseAdminService(
            FulfillmentExceptionCaseMapper exceptionCaseMapper,
            FulfillmentCaseActionMapper caseActionMapper,
            FulfillmentOperationMapper operationMapper,
            BOrderMapper bOrderMapper,
            FulfillmentRequestMapper requestMapper,
            SupplyChainOrderMapper orderMapper,
            FundReservationService fundReservationService,
            SupplierOrderLifecycle supplierOrderLifecycle,
            PublishedConnectorConfigurationResolver connectorResolver,
            HuashengCheckpointCodec checkpointCodec,
            PersistentTimer timer,
            SupplyChainDatabaseClock databaseClock,
            ObjectMapper objectMapper,
            com.aifuli.module.supplychain.border.fulfillment.dal.mysql.RechargeFrequencyExecutionMapper executionMapper,
            com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort envelopeCrypto,
            com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentAssetMapper assetMapper) {
        this.assetMapper = Objects.requireNonNull(assetMapper);
        this.executionMapper = Objects.requireNonNull(executionMapper);
        this.envelopeCrypto = Objects.requireNonNull(envelopeCrypto);
        this.exceptionCaseMapper = Objects.requireNonNull(exceptionCaseMapper);
        this.caseActionMapper = Objects.requireNonNull(caseActionMapper);
        this.operationMapper = Objects.requireNonNull(operationMapper);
        this.bOrderMapper = Objects.requireNonNull(bOrderMapper);
        this.requestMapper = Objects.requireNonNull(requestMapper);
        this.orderMapper = Objects.requireNonNull(orderMapper);
        this.fundReservationService = Objects.requireNonNull(fundReservationService);
        this.supplierOrderLifecycle = Objects.requireNonNull(supplierOrderLifecycle);
        this.connectorResolver = Objects.requireNonNull(connectorResolver);
        this.checkpointCodec = Objects.requireNonNull(checkpointCodec);
        this.timer = Objects.requireNonNull(timer);
        this.databaseClock = Objects.requireNonNull(databaseClock);
        this.objectMapper = Objects.requireNonNull(objectMapper);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<FulfillmentCaseRetakeExecutionService> retakeService;
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<CardshopCaseService> cardshopCases;

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<FulfillmentRefulfillmentLifecycle> refulfillmentLifecycle;

    // ==================== 查询（只读，不外呼） ====================

    /** 资金处置摘要：仍冻结／已扣款／已释放／未知，无预留时不默认已释放（设计 §8.1）。 */
    public record FundDispositionSummary(String reservationStatus, Long totalAmount, Long committedAmount,
                                         Long releasedAmount, Long remainingAmount) {
    }

    /** Case 详情视图：Case、原单状态、原因、价差与资金处置摘要及可操作条件。 */
    public record CaseDetailView(String caseNo, String reasonCode, Short caseStatus, Long caseVersion, Long generation,
                                 String bOrderNo, Short bOrderFulfillmentStatus, String terminalReasonCode,
                                 String terminalReasonNote, Long expectedSupplierSettlementAmount,
                                 Long reportedSupplierSettlementAmount, Short settlementStatus,
                                 String orderNo, Short orderStatus, String businessStage,
                                 FundDispositionSummary fundDisposition,
                                 String latestActionNo, String latestActionStatus, String latestVerifyConclusion,
                                 boolean canVerify, boolean canConfirmFailure,
                                 boolean canManualFail, boolean canRefulfillSameSupplier, boolean canRefulfillReroute,
                                 String manualFailUnavailableReason, String refulfillSameSupplierUnavailableReason,
                                 String refulfillRerouteUnavailableReason,
                                 Long sourceSupplierId, Long sourceOfferId, Long sourceOfferVersionId,
                                 Long sourceConnectorVersionId, Long quantity, Long buyerSettlementAmount,
                                 @com.fasterxml.jackson.annotation.JsonUnwrapped CardshopCaseService.SupplierStatus cardshop) {
    }

    public CaseDetailView getCaseDetail(String caseNo) {
        var ctx = loadCaseContext(caseNo);
        var snapshot = fundReservationService.findSnapshotByReference(ctx.request().fundsBuyerId(),
                FundReferenceType.CARD_ORDER.code(), ctx.request().getRequestNo());
        FundDispositionSummary fund = snapshot == null ? null : new FundDispositionSummary(
                fundStatusName(snapshot.status()), snapshot.totalAmount(), snapshot.committedAmount(),
                snapshot.releasedAmount(), snapshot.remainingAmount());
        var latestAction = caseActionMapper.selectList(new LambdaQueryWrapper<FulfillmentCaseActionDO>()
                        .eq(FulfillmentCaseActionDO::getCaseId, ctx.caseDo().getId()))
                .stream().max(java.util.Comparator.comparing(FulfillmentCaseActionDO::getId)).orElse(null);
        boolean activeCase = ctx.caseDo().getActiveCaseFlag() != null && ctx.caseDo().getActiveCaseFlag() == 1;
        boolean canVerify = isVerifiableCase(ctx.caseDo(), ctx.bOrder(), ctx.order(), ctx.request())
                && (latestAction == null || latestAction.getActiveIntentFlag() == null);
        boolean canConfirmFailure = activeCase && latestAction != null
                && SUCCEEDED.equals(latestAction.getExecutionStatus())
                && isConfirmableConclusion(latestAction.getVerifyConclusion())
                && isVerifiableCase(ctx.caseDo(), ctx.bOrder(), ctx.order(), ctx.request())
                && isManualCase(ctx.caseDo(), ctx.bOrder())
                && latestAction.getFreshUntil() != null && databaseClock.now().isBefore(latestAction.getFreshUntil())
                && Objects.equals(latestAction.getActualGeneration(), ctx.latestOperation().getExecutionGeneration())
                && Objects.equals(latestAction.getActualCaseVersion(), ctx.caseDo().getVersion())
                && snapshot != null && snapshot.committedAmount() == 0 && snapshot.remainingAmount() > 0
                && hasSafeEvidence(ctx, latestAction);
        String offlineReason = offlineUnavailableReason(ctx, snapshot);
        return new CaseDetailView(
                ctx.caseDo().getCaseNo(), ctx.caseDo().getReasonCode(), ctx.caseDo().getStatus(),
                ctx.caseDo().getVersion(), ctx.latestOperation().getExecutionGeneration(),
                ctx.bOrder().getBOrderNo(), ctx.bOrder().getFulfillmentStatus(),
                ctx.bOrder().getTerminalReasonCode(), ctx.bOrder().getTerminalReasonNote(),
                ctx.bOrder().getExpectedSupplierSettlementAmount(),
                ctx.bOrder().getReportedSupplierSettlementAmount(), ctx.bOrder().getSettlementStatus(),
                ctx.order().getOrderNo(), ctx.order().getOrderStatus(), ctx.order().getBusinessStage(),
                fund,
                latestAction != null ? latestAction.getActionNo() : null,
                latestAction != null ? latestAction.getExecutionStatus() : null,
                latestAction != null ? latestAction.getVerifyConclusion() : null,
                canVerify, !isCardshop(ctx) && canConfirmFailure, offlineReason == null, offlineReason == null, offlineReason == null,
                offlineReason, offlineReason, offlineReason,
                ctx.bOrder().getSupplierId(), ctx.bOrder().getOfferId(), ctx.bOrder().getOfferVersionId(),
                ctx.bOrder().getConnectorVersionId(), ctx.bOrder().getRequestedQuantity(), ctx.order().getBuyerSettlementAmount(),
                isCardshop(ctx) ? cardshopCases.getObject().status(ctx.latestOperation(), ctx.bOrder(), canVerify) : null);
    }

    /** 仅给出本地操作资格，不预测当前路由或把历史供应商成功当作线下结论的否决证据。人工重履约设计§3.1、§8。 */
    private String offlineUnavailableReason(CaseContext ctx, FundReservationService.ReservationSnapshot snapshot) {
        if (!Boolean.TRUE.equals(ctx.bOrder().getActiveFlag()) || !Objects.equals(ctx.request().getActiveBOrderId(), ctx.bOrder().getId())
                || !Objects.equals(ctx.caseDo().getActiveCaseFlag(), 1)) return HISTORICAL_ATTEMPT_READ_ONLY;
        if (!Objects.equals(ctx.order().getOrderStatus(), com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus.MANUAL.getCode())
                || !Objects.equals(ctx.request().getStatus(), com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentRequestStatus.MANUAL.getCode())) return CURRENT_ORDER_NOT_MANUAL;
        if (!com.aifuli.module.supplychain.border.order.domain.SupplyChainOrderType.CARD.name().equals(ctx.order().getOrderType())
                || !Objects.equals(ctx.order().getQuantity(), 1L)
                || !HuashengOrderV1Metadata.TYPE.equals(connectorResolver.resolve(ctx.bOrder().getConnectorVersionId()).adapterType())) return UNSUPPORTED_MANUAL_RESOLUTION;
        if (assetMapper.selectCount(new LambdaQueryWrapper<com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentAssetDO>()
                .eq(com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentAssetDO::getFulfillmentRequestId, ctx.request().getId())
                .in(com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentAssetDO::getLifecycleStatus,
                        com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentAssetStatus.AVAILABLE.getCode(),
                        com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentAssetStatus.DELIVERED.getCode())) > 0) return LOCAL_DELIVERY_CONFLICT;
        if (snapshot == null || snapshot.status() != FundReservationService.RESERVED || snapshot.committedAmount() != 0
                || snapshot.releasedAmount() != 0 || snapshot.remainingAmount() != ctx.order().getBuyerSettlementAmount()) return RESERVATION_CONFLICT;
        return null;
    }

    private static String fundStatusName(short status) {
        return switch (status) {
            case FundReservationService.RESERVED -> "RESERVED";
            case FundReservationService.COMMITTED -> "COMMITTED";
            case FundReservationService.RELEASED -> "RELEASED";
            default -> "UNKNOWN";
        };
    }

    /** 命令视图：返回实际 caseVersion、generation、核实时间及 freshUntil，供后续确认使用（设计 §6.2）。 */
    public record CaseActionView(String actionNo, String commandType, String executionStatus,
                                 String verifyConclusion, String externalSupplierStatus,
                                 Integer validNotCreatedCount, LocalDateTime freshUntil,
                                 Long actualCaseVersion, Long actualGeneration,
                                 String completionSummary, LocalDateTime createdAt, LocalDateTime updatedAt,
                                 Long bOrderId, String operationNo, Long targetBOrderId, String targetBOrderNo,
                                 String targetBillno, String targetOperationNo, Long targetRoutingRoundId,
                                 String resolutionSource, String resolutionSnapshotJson, LocalDateTime completedAt,
                                 String requestReason, Long actorId, Long targetSupplierId,
                                 @com.fasterxml.jackson.annotation.JsonUnwrapped CardshopCaseService.SupplierStatus cardshop) {
    }

    public CaseActionView getAction(String caseNo, String actionNo) {
        var ctx = loadCaseContext(caseNo);
        var action = caseActionMapper.selectByActionNo(actionNo);
        if (action == null || !Objects.equals(action.getCaseId(), ctx.caseDo().getId())) {
            throw new IllegalArgumentException("Case action does not exist: " + actionNo);
        }
        var target = action.getTargetBOrderId() == null ? null : bOrderMapper.selectById(action.getTargetBOrderId());
        return toActionView(action, target, isCardshop(ctx) ? cardshopCases.getObject().actionStatus(action) : null);
    }

    static CaseActionView toActionView(FulfillmentCaseActionDO action) {
        return toActionView(action, null, null);
    }

    /** 完整视图：人工处置关联目标尝试，卡管核实带供应商状态，二者由调用方按 Case 类型分别提供。 */
    static CaseActionView toActionView(FulfillmentCaseActionDO action, BOrderDO target, CardshopCaseService.SupplierStatus cardshop) {
        return new CaseActionView(action.getActionNo(), action.getCommandType(), action.getExecutionStatus(),
                action.getVerifyConclusion(), action.getExternalSupplierStatus(), action.getValidNotCreatedCount(),
                action.getFreshUntil(), action.getActualCaseVersion(), action.getActualGeneration(),
                action.getCompletionSummary(), action.getCreatedAt(), action.getUpdatedAt(),
                action.getBOrderId(), action.getOperationNo(), action.getTargetBOrderId(), target == null ? null : target.getBOrderNo(),
                target == null ? null : target.getBillno(), action.getTargetOperationNo(), action.getTargetRoutingRoundId(),
                action.getResolutionSource(), action.getResolutionSnapshotJson(), action.getCompletedAt(), action.getRequestReason(), action.getActorId(),
                target == null ? null : target.getSupplierId(), cardshop);
    }

    /** 卡管核实：只带卡管供应商状态，不读取目标尝试。 */
    public static CaseActionView toActionView(FulfillmentCaseActionDO action, CardshopCaseService.SupplierStatus cardshop) {
        return toActionView(action, null, cardshop);
    }

    /** 人工处置的目标尝试关联；无卡管状态。 */
    static CaseActionView toActionView(FulfillmentCaseActionDO action, BOrderDO target) {
        return toActionView(action, target, null);
    }

    /** 完整历史按时间、主键倒序分页；批量关联目标尝试，不读取checkpoint或卡密。人工重履约设计§7。 */
    public com.aifuli.framework.common.pojo.PageResult<CaseActionView> getActions(String caseNo, com.aifuli.framework.common.pojo.PageParam page) {
        var ctx = loadCaseContext(caseNo);
        var cardshop = isCardshop(ctx) ? cardshopCases.getObject() : null;
        var rows = caseActionMapper.selectPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<FulfillmentCaseActionDO>(page.getPageNo(), page.getPageSize()),
                new LambdaQueryWrapper<FulfillmentCaseActionDO>().eq(FulfillmentCaseActionDO::getCaseId, ctx.caseDo().getId())
                        .orderByDesc(FulfillmentCaseActionDO::getCreatedAt).orderByDesc(FulfillmentCaseActionDO::getId));
        var ids = rows.getRecords().stream().map(FulfillmentCaseActionDO::getTargetBOrderId).filter(Objects::nonNull).distinct().toList();
        var targets = ids.isEmpty() ? java.util.Map.<Long, BOrderDO>of() : bOrderMapper.selectByIds(ids).stream()
                .collect(java.util.stream.Collectors.toMap(BOrderDO::getId, java.util.function.Function.identity()));
        return new com.aifuli.framework.common.pojo.PageResult<>(rows.getRecords().stream()
                .map(action -> toActionView(action, action.getTargetBOrderId() == null ? null : targets.get(action.getTargetBOrderId()),
                        cardshop == null ? null : cardshop.actionStatus(action))).toList(), rows.getTotal());
    }

    // ==================== 核实受理（HTTP 成功只表示命令已受理） ====================

    public record VerifySubmitCommand(String caseNo, String actionNo, Long expectedCaseVersion,
                                      Long expectedGeneration, String reason, Long actorId) {
    }

    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class)
    public CaseActionView submitVerify(VerifySubmitCommand command) {
        Objects.requireNonNull(command, "command is required");
        var ctx = loadCaseContext(command.caseNo());
        if (isCardshop(ctx)) return cardshopCases.getObject().submit(command);
        requireHuashengCard(ctx, "verify");
        byte[] fingerprint = fingerprint(command.actorId(), VERIFY_ORIGIN, command.caseNo(),
                ctx.bOrder().getBOrderNo(), ctx.latestOperation().getOperationNo(),
                command.expectedCaseVersion(), command.expectedGeneration(), null, command.reason());

        // 幂等：相同 actionNo 且相同指纹返回原受理；同号异参拒绝（设计 §6.3）。
        var existing = caseActionMapper.selectByActionNoForUpdate(command.actionNo());
        if (existing != null) {
            if (!Arrays.equals(existing.getRequestFingerprint(), fingerprint)) {
                throw new IllegalArgumentException("ActionNo replay with different fingerprint: " + command.actionNo());
            }
            return toActionView(existing);
        }

        if (!isVerifiableCase(ctx.caseDo(), ctx.bOrder(), ctx.order(), ctx.request())) {
            throw new IllegalStateException("仅允许活动原人工 Case 核实");
        }
        requireVerifyCooldown(ctx.caseDo(), ctx.bOrder());
        Objects.requireNonNull(command.actorId(), "管理端操作人必需");

        // 同一 Case 同时只允许一个核实意图：数据库唯一约束及锁后检查（设计 §6.2）。
        var activeIntent = caseActionMapper.selectActiveIntentByCaseId(ctx.caseDo().getId());
        if (activeIntent != null) {
            throw new IllegalStateException("Case already has an active verify intent: " + activeIntent.getActionNo());
        }
        if (!Objects.equals(ctx.caseDo().getVersion(), command.expectedCaseVersion())) {
            throw new IllegalStateException("Case version mismatch, refresh and retry");
        }
        long currentGeneration = ctx.latestOperation().getExecutionGeneration() != null
                ? ctx.latestOperation().getExecutionGeneration() : 0L;
        if (currentGeneration != command.expectedGeneration()) {
            throw new IllegalStateException("Generation mismatch, refresh and retry");
        }

        LocalDateTime now = databaseClock.now();
        var action = FulfillmentCaseActionDO.builder()
                .actionNo(command.actionNo())
                .caseNo(ctx.caseDo().getCaseNo())
                .caseId(ctx.caseDo().getId())
                .bOrderId(ctx.bOrder().getId())
                .operationNo(ctx.latestOperation().getOperationNo())
                .commandType(VERIFY_ORIGIN)
                .activeIntentFlag(true)
                .requestFingerprint(fingerprint)
                .actorId(command.actorId())
                .requestReason(command.reason())
                .expectedCaseVersion(command.expectedCaseVersion())
                .expectedGeneration(command.expectedGeneration())
                .executionStatus(RECEIVED)
                .createdAt(now)
                .updatedAt(now)
                .version(0L)
                .build();
        caseActionMapper.insert(action);

        // 提交过早时由持久 Timer 等到 nextQueryAt；候选分支共享退避间隔（设计 §6.2）。
        LocalDateTime fireAt = now.plusSeconds(1);
        var candidate = peekCandidate(ctx);
        if (candidate != null && !candidate.exited() && candidate.nextQueryAt() != null
                && candidate.nextQueryAt().isAfter(fireAt)) {
            fireAt = candidate.nextQueryAt();
        }
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("actionNo", command.actionNo());
        timer.scheduleOnce(FulfillmentTimerTaskTypes.HUASHENG_CASE_VERIFY,
                "HS:CASE_VERIFY:" + command.actionNo(), payload, databaseClock.toInstant(fireAt));

        afterCommitLog("[Case核实][命令受理] caseNo={}, actionNo={}, actorId={}, fireAt={}",
                command.caseNo(), command.actionNo(), command.actorId(), fireAt);
        return toActionView(action);
    }

    /**
     * 原单取卡只受理持久命令，实际外呼由Timer执行；不把人工Operation改回自动状态。
     * 设计：docs/superpowers/specs/2026-10-29-huasheng-manual-order-resolution-design.md#14-本轮已批准实施供应商成功但本地缺卡的受控取卡。
     */
    public record RetryTakeCommand(String caseNo, String actionNo, String verifyActionNo,
                                   Long expectedCaseVersion, Long expectedGeneration,
                                   String reason, Long actorId) { }

    public CaseActionView retryTake(RetryTakeCommand command) {
        return retakeService.getObject().submitRetake(command);
    }

    // ==================== 失败确认（第二步关单命令） ====================

    public record ConfirmFailureCommand(String caseNo, String actionNo, String verifyActionNo,
                                        Long expectedCaseVersion, Long expectedGeneration,
                                        String reason, Long actorId) {
    }

    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class)
    public CaseActionView confirmFailure(ConfirmFailureCommand command) {
        Objects.requireNonNull(command, "command is required");
        var ctx = loadCaseContext(command.caseNo());
        requireHuashengCard(ctx, "confirm-failure");
        byte[] fingerprint = fingerprint(command.actorId(), CONFIRM_FAILURE, command.caseNo(),
                ctx.bOrder().getBOrderNo(), ctx.latestOperation().getOperationNo(),
                command.expectedCaseVersion(), command.expectedGeneration(), command.verifyActionNo(), command.reason());

        // 幂等：相同 actionNo 且相同指纹返回原结果；同号异参拒绝（设计 §6.3）。
        var existing = caseActionMapper.selectByActionNoForUpdate(command.actionNo());
        if (existing != null) {
            if (!Arrays.equals(existing.getRequestFingerprint(), fingerprint)) {
                throw new IllegalArgumentException("ActionNo replay with different fingerprint: " + command.actionNo());
            }
            return toActionView(existing);
        }

        requireManualCase(ctx);
        Objects.requireNonNull(command.actorId(), "管理端操作人必需");

        if (!Objects.equals(ctx.caseDo().getVersion(), command.expectedCaseVersion())) {
            throw new IllegalStateException("Case version mismatch, re-verify required");
        }
        long currentGeneration = ctx.latestOperation().getExecutionGeneration() != null
                ? ctx.latestOperation().getExecutionGeneration() : 0L;
        if (currentGeneration != command.expectedGeneration()) {
            throw new IllegalStateException("Generation mismatch, re-verify required");
        }

        // 只能使用同 Case 最近一次成功、新鲜、同当前代次且未失效的核实结果（设计 §6.3）。
        var verifyAction = caseActionMapper.selectByActionNoForUpdate(command.verifyActionNo());
        if (verifyAction == null || !Objects.equals(verifyAction.getCaseId(), ctx.caseDo().getId())
                || !VERIFY_ORIGIN.equals(verifyAction.getCommandType())) {
            throw new IllegalArgumentException("Referenced verify action is invalid: " + command.verifyActionNo());
        }
        LocalDateTime now = databaseClock.now();
        if (!SUCCEEDED.equals(verifyAction.getExecutionStatus())
                || verifyAction.getFreshUntil() == null || !now.isBefore(verifyAction.getFreshUntil())) {
            throw new IllegalStateException("Verify result is not fresh, re-verify required");
        }
        if (!Objects.equals(verifyAction.getActualGeneration(), currentGeneration)) {
            throw new IllegalStateException("Verify result generation is stale, re-verify required");
        }
        if (!Objects.equals(verifyAction.getOperationNo(), ctx.latestOperation().getOperationNo())) {
            throw new IllegalStateException("核实操作身份已变化");
        }
        var latestVerify = caseActionMapper.selectOne(new LambdaQueryWrapper<FulfillmentCaseActionDO>()
                .eq(FulfillmentCaseActionDO::getCaseId, ctx.caseDo().getId())
                .eq(FulfillmentCaseActionDO::getCommandType, VERIFY_ORIGIN)
                .orderByDesc(FulfillmentCaseActionDO::getId).last("LIMIT 1 FOR UPDATE"));
        if (latestVerify == null || !Objects.equals(latestVerify.getActionNo(), command.verifyActionNo())
                || !Objects.equals(verifyAction.getActualCaseVersion(), ctx.caseDo().getVersion())) {
            throw new IllegalStateException("必须使用当前 Case 最近核实结果");
        }
        String conclusion = verifyAction.getVerifyConclusion();
        if (!isConfirmableConclusion(conclusion)) {
            throw new IllegalStateException("Verify conclusion does not qualify failure confirmation: " + conclusion);
        }

        // 服务端复核判据：可信取消/失败走 §5.2，可信未建单走 §5.4；操作人文字不能覆盖判定。
        var checkpoint = decryptCheckpoint(ctx);
        var evidence = readEvidence(verifyAction, ctx);
        for (var historical : caseActionMapper.selectList(new LambdaQueryWrapper<FulfillmentCaseActionDO>()
                .eq(FulfillmentCaseActionDO::getBOrderId, ctx.bOrder().getId())
                .isNotNull(FulfillmentCaseActionDO::getEvidenceCiphertext).last("FOR UPDATE"))) {
            var previous = readEvidence(historical, ctx);
            if ("SUCCESS".equals(previous.path("status").asText()) || "Y".equals(previous.path("isTake").asText())
                    || previous.path("hasAsset").asBoolean(true)
                    || !previous.path("validIdentity").asBoolean(false)) throw new IllegalStateException("历史核实成功、提卡、身份冲突或资产事实禁止失败释放");
        }
        if (!"QUERY".equals(evidence.path("endpoint").asText())
                || !Objects.equals(ctx.bOrder().getBOrderNo(), evidence.path("bOrderNo").asText())
                || evidence.path("frozenNum").asInt(-1) != checkpoint.placeParameters().num()
                || !Objects.equals(java.util.HexFormat.of().formatHex(ctx.latestOperation().getConfigDigest()), evidence.path("configDigest").asText())
                || !Objects.equals(checkpoint.placeParameters().outOrderSn(), evidence.path("outOrderSn").asText())
                || !Objects.equals(checkpoint.placeParametersDigest(), evidence.path("placeDigest").asText())
                || !evidence.has("hasAsset") || evidence.path("hasAsset").asBoolean(true)) {
            throw new IllegalStateException("核实证据身份或资产不满足失败确认");
        }
        if (!CONCLUSION_NOT_CREATED.equals(conclusion)
                && (!"ACCEPTED".equals(evidence.path("resultClass").asText())
                    || !"SUCCESS".equals(evidence.path("refundStatus").asText())
                    || !"N".equals(evidence.path("isTake").asText())
                    || evidence.path("num").asInt(-1) != checkpoint.placeParameters().num()
                    || evidence.path("orderSn").asText().isBlank()
                    || (checkpoint.orderSn() != null && !Objects.equals(checkpoint.orderSn(), evidence.path("orderSn").asText()))
                    || !Objects.equals(CONCLUSION_SUPPLIER_CANCELLED.equals(conclusion) ? "CANCEL" : "FAILED", evidence.path("status").asText()))) {
            throw new IllegalStateException("取消或失败全量核实证据不合格");
        }
        if (checkpoint.pendingAssetPayload() != null) {
            throw new IllegalStateException("Pending protected asset blocks failure confirmation");
        }
        boolean supplierCancelled;
        HuashengStableFailureReason closureReason;
        if (CONCLUSION_SUPPLIER_CANCELLED.equals(conclusion)) {
            supplierCancelled = true;
            closureReason = HuashengStableFailureReason.HUASHENG_SUPPLIER_CANCELLED;
        } else if (CONCLUSION_SUPPLIER_FAILED.equals(conclusion)) {
            supplierCancelled = false;
            closureReason = HuashengStableFailureReason.HUASHENG_SUPPLIER_FAILED;
        } else {
            // 可信未建单：复核候选身份与四次有效查询（设计 §5.4、§6.3）。
            var candidate = checkpoint.notCreatedCandidate();
            var latestValidCount = candidate != null ? candidate.validNotCreatedQueryCount() : 0;
            if (candidate == null || candidate.exited()
                    || evidence.path("rawErrorCode").asInt() != 7014
                    || checkpoint.orderSn() != null || checkpoint.observation() != null
                    || latestValidCount < HuashengErrorClassification.REQUIRED_VALID_NOT_CREATED_QUERIES
                    || !HuashengErrorClassification.isPlaceCreationRejection(candidate.earliestRejectionCode())) {
                throw new IllegalStateException("Trusted not-created criteria not satisfied server-side");
            }
            supplierCancelled = false;
            closureReason = HuashengStableFailureReason.HUASHENG_NOT_CREATED;
        }

        var action = FulfillmentCaseActionDO.builder()
                .actionNo(command.actionNo())
                .caseNo(ctx.caseDo().getCaseNo())
                .caseId(ctx.caseDo().getId())
                .bOrderId(ctx.bOrder().getId())
                .operationNo(ctx.latestOperation().getOperationNo())
                .commandType(CONFIRM_FAILURE)
                .activeIntentFlag(true)
                .requestFingerprint(fingerprint)
                .actorId(command.actorId())
                .verifyActionNo(command.verifyActionNo())
                .expectedCaseVersion(command.expectedCaseVersion())
                .expectedGeneration(command.expectedGeneration())
                .executionStatus(RECEIVED)
                .createdAt(now)
                .updatedAt(now)
                .version(0L)
                .build();
        caseActionMapper.insert(action);

        // 锁内先以核实代次检查原始证据；终态后再使旧资格失效，不能复制事实冒充新 QUERY（设计 §7 接管集成修订）。
        var permit = new HuashengExecutionPermit(ctx.latestOperation().getOperationNo(),
                ctx.bOrder().getId(), currentGeneration,
                AdapterStepCode.valueOf(ctx.latestOperation().getAdapterStepCode()),
                HuashengFlowTrigger.RECOVER, now.plusMinutes(5));
        Long reportedAmount = CONCLUSION_NOT_CREATED.equals(conclusion) ? null
                : evidence.has("totalPriceMinorUnits") ? evidence.path("totalPriceMinorUnits").longValue() : null;
        if (!CONCLUSION_NOT_CREATED.equals(conclusion) && reportedAmount == null) throw new IllegalStateException("缺少供应商金额证据");
        supplierOrderLifecycle.closeHuashengTrustedFailure(permit,
                OperationOutcome.builder()
                        .outcomeClass(OperationOutcomeClass.REJECTED)
                        .externalOrderNo(CONCLUSION_NOT_CREATED.equals(conclusion) ? null : evidence.path("orderSn").asText())
                        .reportedSettlementAmount(reportedAmount)
                        .build(),
                command.actionNo(),
                new SupplierOrderLifecycle.HuashengTrustedFailureClosure(supplierCancelled, closureReason,
                        "人工失败确认（" + (command.reason() != null && !command.reason().isBlank()
                                ? sanitize(command.reason()) : "操作人确认") + "）",
                        reportedAmount));

        // 共同关单入口已更新 Operation，重新读取其CAS版本；仍在同一聚合锁与事务内。
        var terminatedOperation = operationMapper.selectById(ctx.latestOperation().getId());
        long nextGen = currentGeneration + 1;
        terminatedOperation.setExecutionGeneration(nextGen);
        terminatedOperation.setUpdatedAt(now);
        if (operationMapper.updateById(terminatedOperation) != 1) {
            throw new IllegalStateException("Confirm generation CAS failed: " + terminatedOperation.getOperationNo());
        }

        // 真实操作人在同事务结案：CONFIRM_FAILURE、operatorId、resolvedAt（设计 §7.4）。
        var caseDo = ctx.caseDo();
        caseDo.setStatus(FulfillmentExceptionCaseStatus.RESOLVED.getCode());
        caseDo.setResolutionAction(CONFIRM_FAILURE);
        caseDo.setOperatorId(command.actorId());
        caseDo.setResolvedAt(now);
        caseDo.setActiveCaseFlag(null);
        caseDo.setUpdatedAt(now);
        if (exceptionCaseMapper.update(caseDo, new LambdaUpdateWrapper<FulfillmentExceptionCaseDO>()
                .eq(FulfillmentExceptionCaseDO::getId, caseDo.getId())
                .set(FulfillmentExceptionCaseDO::getActiveCaseFlag, null)
                .set(FulfillmentExceptionCaseDO::getResolvedAt, now)) != 1) {
            throw new IllegalStateException("Case resolution CAS failed: " + caseDo.getCaseNo());
        }

        action.setExecutionStatus(SUCCEEDED);
        action.setActiveIntentFlag(null);
        action.setActualCaseVersion(caseDo.getVersion());
        action.setActualGeneration(nextGen);
        action.setCompletionSummary("失败确认完成，稳定原因=" + closureReason.name());
        action.setUpdatedAt(now);
        if (caseActionMapper.update(action, new LambdaUpdateWrapper<FulfillmentCaseActionDO>()
                .eq(FulfillmentCaseActionDO::getId, action.getId())
                .set(FulfillmentCaseActionDO::getActiveIntentFlag, null)) != 1) {
            throw new IllegalStateException("Confirm action finalize CAS failed: " + command.actionNo());
        }
        afterCommitLog("[Case失败确认][完成] caseNo={}, actionNo={}, actorId={}, reason={}",
                command.caseNo(), command.actionNo(), command.actorId(), closureReason);
        return toActionView(action);
    }

    /** 线下结论命令，操作人仅由管理端认证入口提供，不依赖在线verify或恢复次数。 */
    public record ManualFailureCommand(String caseNo, String actionNo, Long expectedCaseVersion,
                                       Long expectedGeneration, String reason, Long actorId) { }

    /** 重新采购模式与命令类型一一对应，不能用任一权限代替另一个模式。 */
    public enum RefulfillMode { SAME_SUPPLIER, REROUTE }

    public record RefulfillCommand(String caseNo, String actionNo, Long expectedCaseVersion,
                                   Long expectedGeneration, String reason, Long actorId, RefulfillMode mode) { }

    /** 非事务协调入口，取新供应商请求号必须在切换事务之外。见人工重履约设计§5.3。 */
    public CaseActionView refulfill(RefulfillCommand command) {
        return refulfillmentLifecycle.getObject().refulfill(command);
    }

    /**
     * 同事务完成原尝试终结、原预留释放与人工审计；已结案后同号重放仍返回原结果。
     * 设计：docs/superpowers/specs/2026-11-13-manual-failure-and-refulfillment-design.md#4-人工失败在一个本地事务中完成。
     */
    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class)
    public CaseActionView manualFailure(ManualFailureCommand command) {
        Objects.requireNonNull(command, "command is required");
        Objects.requireNonNull(command.actorId(), "管理端操作人必需");
        if (command.actionNo() == null || command.actionNo().isBlank() || command.actionNo().length() > 32
                || command.reason() == null || command.reason().isBlank() || command.reason().length() > 512
                || command.expectedCaseVersion() == null || command.expectedGeneration() == null) {
            throw new IllegalArgumentException("线下处置编号、原因、版本与代次必需");
        }
        var ctx = loadCaseContext(command.caseNo());
        byte[] fingerprint = fingerprint(command.actorId(), OFFLINE_CONFIRM_FAILURE, command.caseNo(),
                ctx.bOrder().getBOrderNo(), ctx.latestOperation().getOperationNo(), command.expectedCaseVersion(),
                command.expectedGeneration(), null, command.reason());
        var existing = caseActionMapper.selectByActionNoForUpdate(command.actionNo());
        if (existing != null) {
            if (!Arrays.equals(existing.getRequestFingerprint(), fingerprint)) throw new IllegalArgumentException("ActionNo replay with different fingerprint");
            return toActionView(existing);
        }
        requireHuashengCard(ctx, OFFLINE_CONFIRM_FAILURE);
        if (!Objects.equals(ctx.caseDo().getActiveCaseFlag(), 1)
                || !Boolean.TRUE.equals(ctx.bOrder().getActiveFlag())
                || !Objects.equals(ctx.request().getActiveBOrderId(), ctx.bOrder().getId())
                || !Objects.equals(ctx.order().getOrderStatus(), com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus.MANUAL.getCode())
                || !Objects.equals(ctx.request().getStatus(), com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentRequestStatus.MANUAL.getCode())
                || !Objects.equals(ctx.caseDo().getVersion(), command.expectedCaseVersion())
                || !Objects.equals(ctx.latestOperation().getExecutionGeneration(), command.expectedGeneration())) {
            throw new IllegalStateException("仅当前活动人工Case且版本、代次匹配时可线下处置");
        }
        LocalDateTime now = databaseClock.now();
        String traceId = FulfillmentCaseExecutionTrace.currentId();
        ObjectNode snapshot = objectMapper.createObjectNode();
        snapshot.put("sourceBOrderId", ctx.bOrder().getId()); snapshot.put("sourceOperationNo", ctx.latestOperation().getOperationNo());
        var before = resolutionState(ctx);
        snapshot.set("before", before);
        var action = FulfillmentCaseActionDO.builder().actionNo(command.actionNo()).caseNo(command.caseNo())
                .caseId(ctx.caseDo().getId()).bOrderId(ctx.bOrder().getId()).operationNo(ctx.latestOperation().getOperationNo())
                .commandType(OFFLINE_CONFIRM_FAILURE).actorId(command.actorId()).requestReason(command.reason())
                .requestFingerprint(fingerprint).expectedCaseVersion(command.expectedCaseVersion()).expectedGeneration(command.expectedGeneration())
                .executionStatus(SUCCEEDED).resolutionSource(RESOLUTION_SOURCE_OFFLINE)
                .resolutionSnapshotSchemaVersion(RESOLUTION_SNAPSHOT_SCHEMA_VERSION).createdAt(now).updatedAt(now).completedAt(now).version(0L).build();
        var result = supplierOrderLifecycle.closeHuashengManualFailure(ctx.latestOperation().getOperationNo(), command.reason(),
                traceId, command.actionNo());
        if (result.failureReasonCode() == null) {
            var caseDo = ctx.caseDo();
            caseDo.setStatus(FulfillmentExceptionCaseStatus.RESOLVED.getCode()); caseDo.setResolutionAction(OFFLINE_CONFIRM_FAILURE);
            caseDo.setOperatorId(command.actorId()); caseDo.setResolutionNote(sanitize(command.reason()));
            caseDo.setResolvedAt(now); caseDo.setUpdatedAt(now);
            if (exceptionCaseMapper.update(caseDo, new LambdaUpdateWrapper<FulfillmentExceptionCaseDO>()
                    .eq(FulfillmentExceptionCaseDO::getId, caseDo.getId()).set(FulfillmentExceptionCaseDO::getActiveCaseFlag, null)) != 1) {
                throw new IllegalStateException("线下处置Case结案CAS失败");
            }
            action.setCompletionSummary("线下确认失败完成，已释放本单剩余冻结；不代表供应商已退款");
        } else {
            action.setExecutionStatus(FAILED); action.setCompletionSummary(result.failureReasonCode());
            snapshot.put("failureReasonCode", result.failureReasonCode());
        }
        var afterContext = loadCaseContext(command.caseNo());
        var after = resolutionState(afterContext);
        resolutionFunds(before, result.before()); resolutionFunds(after, result.after());
        if (result.before() != null) snapshot.put("reservationNo", result.before().reservationNo());
        snapshot.set("after", after);
        action.setActualCaseVersion(afterContext.caseDo().getVersion()); action.setActualGeneration(afterContext.latestOperation().getExecutionGeneration());
        try { action.setResolutionSnapshotJson(objectMapper.writeValueAsString(snapshot)); }
        catch (java.io.IOException failure) { throw new IllegalStateException("线下处置审计编码失败", failure); }
        caseActionMapper.insert(action);
        if (SUCCEEDED.equals(action.getExecutionStatus())) {
            afterCommitLog("[Case线下失败][处置完成] actionNo={}, caseNo={}, orderNo={}, sourceBOrderId={}, actorId={}, traceId={}, releasedCents={}",
                    action.getActionNo(), action.getCaseNo(), ctx.order().getOrderNo(), ctx.bOrder().getId(), command.actorId(),
                    traceId, result.after().releasedAmount() - result.before().releasedAmount());
        }
        return toActionView(action);
    }

    ObjectNode resolutionState(CaseContext ctx) {
        var state = objectMapper.createObjectNode();
        state.put("orderStatus", ctx.order().getOrderStatus()); state.put("requestStatus", ctx.request().getStatus());
        state.put("bOrderStatus", ctx.bOrder().getFulfillmentStatus()); state.put("operationStatus", ctx.latestOperation().getStatus());
        return state;
    }

    static void resolutionFunds(ObjectNode state, FundReservationService.ReservationSnapshot funds) {
        if (funds == null) return;
        state.put("reservedCents", funds.remainingAmount()); state.put("committedCents", funds.committedAmount());
        state.put("releasedCents", funds.releasedAmount());
    }

    // ==================== 内部工具 ====================

    static boolean isManualCase(FulfillmentExceptionCaseDO caseDo, BOrderDO bOrder) {
        return Objects.equals(caseDo.getActiveCaseFlag(), 1)
                && (Objects.equals(caseDo.getStatus(), FulfillmentExceptionCaseStatus.OPEN.getCode())
                    || Objects.equals(caseDo.getStatus(), FulfillmentExceptionCaseStatus.PROCESSING.getCode()))
                && Objects.equals(bOrder.getFulfillmentStatus(), BOrderFulfillmentStatus.MANUAL.getCode());
    }

    /** 核实只读资格独立于失败关单；供应商成功不因此获得失败释放资格。设计同§14.1。 */
    static boolean isVerifiableCase(FulfillmentExceptionCaseDO caseDo, BOrderDO bOrder,
                                    SupplyChainOrderDO order, FulfillmentRequestDO request) {
        if (!Boolean.TRUE.equals(bOrder.getActiveFlag()) || !Objects.equals(request.getActiveBOrderId(), bOrder.getId())) return false;
        if (isManualCase(caseDo, bOrder)) return true;
        return Objects.equals(caseDo.getActiveCaseFlag(), 1)
                && (Objects.equals(caseDo.getStatus(), FulfillmentExceptionCaseStatus.OPEN.getCode())
                    || Objects.equals(caseDo.getStatus(), FulfillmentExceptionCaseStatus.PROCESSING.getCode()))
                && com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentExceptionReasonCodes.HUASHENG_RECOVERY_LIMIT.equals(caseDo.getReasonCode())
                && Objects.equals(bOrder.getFulfillmentStatus(), BOrderFulfillmentStatus.SUCCEEDED.getCode())
                && Objects.equals(order.getOrderStatus(), com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus.MANUAL.getCode())
                && com.aifuli.module.supplychain.border.order.domain.SupplyChainOrderTypes.STAGE_CARD_MANUAL.equals(order.getBusinessStage())
                && !Objects.equals(request.getStatus(), com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentRequestStatus.SUCCEEDED.getCode())
                && Objects.equals(request.getActiveBOrderId(), bOrder.getId());
    }

    /** 已成功供应商原单的人工核实限频；原未建单判据保留自己的持久退避。设计同§14.1。 */
    void requireVerifyCooldown(FulfillmentExceptionCaseDO caseDo, BOrderDO bOrder) {
        if (!Objects.equals(bOrder.getFulfillmentStatus(), BOrderFulfillmentStatus.SUCCEEDED.getCode())) return;
        var last = caseActionMapper.selectList(new LambdaQueryWrapper<FulfillmentCaseActionDO>()
                .eq(FulfillmentCaseActionDO::getBOrderId, bOrder.getId())
                .eq(FulfillmentCaseActionDO::getCommandType, VERIFY_ORIGIN)
                .eq(FulfillmentCaseActionDO::getQueryStartedFlag, true).last("FOR UPDATE")).stream()
                .map(FulfillmentCaseActionDO::getUpdatedAt).filter(Objects::nonNull)
                .max(LocalDateTime::compareTo).orElse(null);
        if (last != null && databaseClock.now().isBefore(last.plusSeconds(60))) {
            throw new IllegalStateException("原单核实间隔不得少于60秒");
        }
    }

    private void requireManualCase(CaseContext ctx) {
        if (!isManualCase(ctx.caseDo(), ctx.bOrder())
                || !isVerifiableCase(ctx.caseDo(), ctx.bOrder(), ctx.order(), ctx.request())) {
            throw new IllegalStateException("仅允许活动原人工 Case 两步处置");
        }
    }

    /** UI 资格只作保守提示；密文无法认证、历史反向事实或待核资产均关闭按钮，命令仍锁内复核。设计 §6.3。 */
    private boolean hasSafeEvidence(CaseContext ctx, FulfillmentCaseActionDO latest) {
        try {
            var checkpoint = decryptCheckpoint(ctx);
            if (checkpoint.pendingAssetPayload() != null) return false;
            var reason = CONCLUSION_NOT_CREATED.equals(latest.getVerifyConclusion()) ? HuashengStableFailureReason.HUASHENG_NOT_CREATED
                    : CONCLUSION_SUPPLIER_CANCELLED.equals(latest.getVerifyConclusion()) ? HuashengStableFailureReason.HUASHENG_SUPPLIER_CANCELLED
                    : HuashengStableFailureReason.HUASHENG_SUPPLIER_FAILED;
            if (supplierOrderLifecycle.hasHuashengFailureEvidenceConflict(ctx.latestOperation().getOperationNo(), reason)) return false;
            var evidence = readEvidence(latest, ctx);
            if (!evidence.path("validIdentity").asBoolean(false) || evidence.path("hasAsset").asBoolean(true)) return false;
            for (var historical : caseActionMapper.selectList(new LambdaQueryWrapper<FulfillmentCaseActionDO>()
                    .eq(FulfillmentCaseActionDO::getBOrderId, ctx.bOrder().getId())
                    .isNotNull(FulfillmentCaseActionDO::getEvidenceCiphertext))) {
                var previous = readEvidence(historical, ctx);
                if ("SUCCESS".equals(previous.path("status").asText()) || "Y".equals(previous.path("isTake").asText())
                        || previous.path("hasAsset").asBoolean(true) || !previous.path("validIdentity").asBoolean(false)) return false;
            }
            if (CONCLUSION_NOT_CREATED.equals(latest.getVerifyConclusion())) {
                var candidate = checkpoint.notCreatedCandidate();
                return candidate != null && !candidate.exited() && checkpoint.orderSn() == null
                        && candidate.validNotCreatedQueryCount() == HuashengErrorClassification.REQUIRED_VALID_NOT_CREATED_QUERIES
                        && evidence.path("rawErrorCode").asInt() == 7014;
            }
            return "N".equals(evidence.path("isTake").asText()) && "SUCCESS".equals(evidence.path("refundStatus").asText())
                    && evidence.has("totalPriceMinorUnits");
        } catch (RuntimeException exception) {
            // 无法验证的历史数据不构成动账授权；确认入口保留具体异常因果。
            return false;
        }
    }

    static void afterCommitLog(String message, Object... arguments) {
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void afterCommit() { log.info(message, arguments); }
                });
    }

    com.fasterxml.jackson.databind.JsonNode readEvidence(FulfillmentCaseActionDO action, CaseContext ctx) {
        if (!Objects.equals(action.getEvidenceSchemaVersion(), 1) || action.getEvidenceCiphertext() == null) {
            throw new IllegalStateException("核实证据缺失或版本不支持");
        }
        byte[] aad = String.join("|", "HS_CASE_VERIFY_EVIDENCE", action.getActionNo(), action.getCaseNo(),
                action.getOperationNo(), ctx.bOrder().getConnectorVersionId().toString(),
                ctx.bOrder().getOfferVersionId().toString(), action.getActualGeneration().toString()).getBytes(StandardCharsets.UTF_8);
        byte[] plaintext = envelopeCrypto.decrypt(action.getEvidenceCiphertext(), action.getEvidenceKeyVersion(), aad);
        try { return objectMapper.readTree(plaintext); }
        catch (java.io.IOException e) { throw new IllegalStateException("核实证据不可解析", e); }
        finally { Arrays.fill(plaintext, (byte) 0); }
    }

    private static boolean isConfirmableConclusion(String conclusion) {
        return CONCLUSION_SUPPLIER_CANCELLED.equals(conclusion)
                || CONCLUSION_SUPPLIER_FAILED.equals(conclusion)
                || CONCLUSION_NOT_CREATED.equals(conclusion);
    }

    record CaseContext(FulfillmentExceptionCaseDO caseDo, BOrderDO bOrder,
                               FulfillmentRequestDO request, SupplyChainOrderDO order,
                               FulfillmentOperationDO latestOperation) {
    }

    CaseContext loadCaseContext(String caseNo) {
        var caseDo = exceptionCaseMapper.selectOne(new LambdaQueryWrapper<FulfillmentExceptionCaseDO>()
                .eq(FulfillmentExceptionCaseDO::getCaseNo, caseNo));
        if (caseDo == null) {
            throw new IllegalArgumentException("Fulfillment case does not exist: " + caseNo);
        }
        var bOrder = bOrderMapper.selectById(caseDo.getBOrderId());
        if (bOrder == null) {
            throw new IllegalStateException("BOrder does not exist for case: " + caseNo);
        }
        var request = requestMapper.selectById(bOrder.getFulfillmentRequestId());
        if (request == null) {
            throw new IllegalStateException("FulfillmentRequest does not exist for case: " + caseNo);
        }
        var order = orderMapper.selectById(bOrder.getOrderId());
        if (order == null) {
            throw new IllegalStateException("SupplyChainOrder does not exist for case: " + caseNo);
        }
        var operations = operationMapper.selectList(new LambdaQueryWrapper<FulfillmentOperationDO>()
                .eq(FulfillmentOperationDO::getBOrderId, bOrder.getId())
                .orderByAsc(FulfillmentOperationDO::getSequenceNo));
        if (operations.isEmpty()) {
            throw new IllegalStateException("No operations exist for case: " + caseNo);
        }
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            request = executionMapper.lockRequest(bOrder.getFulfillmentRequestId());
            order = executionMapper.lockOrder(bOrder.getOrderId());
            var locator = bOrder;
            bOrder = executionMapper.lockBOrders(order.getId()).stream()
                    .filter(row -> Objects.equals(row.getId(), locator.getId())).findFirst().orElseThrow();
            operations = executionMapper.lockOperations(order.getId()).stream()
                    .filter(op -> Objects.equals(op.getBOrderId(), locator.getId()))
                    .sorted(java.util.Comparator.comparing(FulfillmentOperationDO::getSequenceNo)).toList();
            caseDo = exceptionCaseMapper.selectOne(new LambdaQueryWrapper<FulfillmentExceptionCaseDO>()
                    .eq(FulfillmentExceptionCaseDO::getCaseNo, caseNo).last("FOR UPDATE"));
        }
        return new CaseContext(caseDo, bOrder, request, order, operations.getLast());
    }

    /** 只支持 HUA_SHENG_ORDER_V1、CARD、quantity=1 的原人工单（设计 §6.1）。 */
    void requireHuashengCard(CaseContext ctx, String action) {
        var connectorConfig = connectorResolver.resolve(ctx.bOrder().getConnectorVersionId());
        if (!HuashengOrderV1Metadata.TYPE.equals(connectorConfig.adapterType())) {
            throw new IllegalArgumentException("Case " + action + " only supports HUA_SHENG_ORDER_V1");
        }
        if (ctx.order().getQuantity() == null || ctx.order().getQuantity() != 1L) {
            throw new IllegalArgumentException("Case " + action + " only supports quantity=1 orders");
        }
        if (!com.aifuli.module.supplychain.border.order.domain.SupplyChainOrderType.CARD.name().equals(ctx.order().getOrderType())) throw new IllegalArgumentException("仅支持 CARD 原单");
    }

    private static boolean isCardshop(CaseContext ctx) {
        return Objects.equals(ctx.latestOperation().getCheckpointSchemaVersion(), CardshopCheckpointCodec.STORED_SCHEMA_VERSION);
    }

    HuashengCheckpoint decryptCheckpoint(CaseContext ctx) {
        var operation = ctx.latestOperation();
        var binding = new HuashengCheckpoint.Binding(ctx.bOrder().getId(), ctx.bOrder().getBOrderNo(),
                operation.getOperationNo(), operation.getSequenceNo(),
                AdapterStepCode.valueOf(operation.getAdapterStepCode()),
                ctx.bOrder().getConnectorVersionId(), ctx.bOrder().getOfferVersionId(), operation.getConfigDigest());
        return checkpointCodec.decrypt(new HuashengCheckpointCodec.Stored(
                operation.getCheckpointSchemaVersion(), operation.getCheckpointKeyVersion(),
                operation.getCheckpointCiphertext()), binding);
    }

    private HuashengCheckpoint.NotCreatedCandidate peekCandidate(CaseContext ctx) {
        try {
            return decryptCheckpoint(ctx).notCreatedCandidate();
        } catch (Exception e) {
            return null;
        }
    }

    /** 命令指纹：绑定真实 actor、命令类型、Case／原单身份及全部业务参数（设计 §6.3）。 */
    public static byte[] fingerprint(Long actorId, String commandType, String caseNo, String bOrderNo,
                                      String operationNo, Long expectedCaseVersion, Long expectedGeneration,
                                      String verifyActionNo, String reason) {
        String canonical;
        try {
            canonical = new ObjectMapper().writeValueAsString(Arrays.asList(actorId, commandType, caseNo,
                    bOrderNo, operationNo, expectedCaseVersion, expectedGeneration, verifyActionNo, reason));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("命令指纹规范化失败", e);
        }
        try {
            return MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String sanitize(String text) {
        StringBuilder sb = new StringBuilder(Math.min(text.length(), 256));
        for (int i = 0; i < text.length() && sb.length() < 256; i++) {
            char c = text.charAt(i);
            if (!Character.isISOControl(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
