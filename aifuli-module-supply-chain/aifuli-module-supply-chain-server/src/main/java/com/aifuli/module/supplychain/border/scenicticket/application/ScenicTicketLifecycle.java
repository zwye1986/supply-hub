package com.aifuli.module.supplychain.border.scenicticket.application;

import com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus;
import com.aifuli.module.supplychain.border.order.dal.dataobject.OrderStatusLogDO;
import com.aifuli.module.supplychain.border.order.dal.dataobject.SupplyChainOrderDO;
import com.aifuli.module.supplychain.border.order.dal.mysql.OrderStatusLogMapper;
import com.aifuli.module.supplychain.border.order.dal.mysql.SupplyChainOrderMapper;
import com.aifuli.module.supplychain.border.order.domain.OrderSummaryDecision;
import com.aifuli.module.supplychain.border.order.domain.OrderSummaryFact;
import com.aifuli.module.supplychain.border.order.domain.OrderSummaryPolicyRegistry;
import com.aifuli.module.supplychain.border.order.domain.SupplyChainOrderTypes;
import com.aifuli.module.supplychain.border.scenicticket.dal.dataobject.ScenicOperationDO;
import com.aifuli.module.supplychain.border.scenicticket.dal.dataobject.ScenicOrderDO;
import com.aifuli.module.supplychain.border.scenicticket.dal.dataobject.ScenicTicketDO;
import com.aifuli.module.supplychain.border.scenicticket.dal.mysql.ScenicOperationMapper;
import com.aifuli.module.supplychain.border.scenicticket.dal.mysql.ScenicOrderMapper;
import com.aifuli.module.supplychain.border.scenicticket.dal.mysql.ScenicTicketMapper;
import com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction;
import com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationStatus;
import com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOrderProtocolStatus;
import com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOrderStatus;
import com.aifuli.module.supplychain.border.scenicticket.domain.ScenicTicketStatus;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoPrefixes;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.supplieradapter.scenic.ScenicTicketSupplier;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicCatalog;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketException;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketFailure;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketSaleRequest;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 景区本地事实与短事务所有者。所有方法不得调用供应商；结果事务提交后Facade才应答成功。
 * 设计见 docs/superpowers/specs/2026-11-25-yangshipin-scenic-ticket-detailed-design.md#4-同步出票的事务和重放。
 */
@Service
@RequiredArgsConstructor
public class ScenicTicketLifecycle {
    private static final String TX = "supplyChainTransactionManager";
    private static final String CURRENCY_CNY = "CNY";
    private static final long INITIAL_DETAIL_VERSION = 0L;

    private final SupplyChainOrderMapper orderMapper;
    private final OrderStatusLogMapper statusLogMapper;
    private final ScenicOrderMapper scenicOrderMapper;
    private final ScenicTicketMapper ticketMapper;
    private final ScenicOperationMapper operationMapper;
    private final ScenicTicketSensitiveCodec sensitiveCodec;
    private final BusinessNoGenerator businessNoGenerator;
    private final SupplyChainDatabaseClock clock;
    private final OrderSummaryPolicyRegistry summaryPolicyRegistry;

    public record ProjectIdentity(long projectId, String projectCode, String projectName,
                                  long buyerId, String buyerCode, String buyerName) { }
    public record NewOrderCommand(ProjectIdentity identity, ScenicTicketSaleRequest request,
                                  ScenicCatalog.SaleablePrice saleable, long buyerSettlementAmount,
                                  String orderNo, String operationNo, byte[] requestFingerprint) {
        public NewOrderCommand withOrderNo(String newOrderNo) {
            return new NewOrderCommand(identity, request, saleable, buyerSettlementAmount, newOrderNo,
                    operationNo, requestFingerprint);
        }
    }
    public record LockPreparation(String orderNo, ScenicTicketSupplier.LockRequest request,
                                  ScenicTicketSupplier.QueryRequest recovery, boolean replay, boolean recover) { }
    public record ReleasePreparation(ScenicTicketSupplier.ReleaseRequest request,
                                     ScenicTicketSupplier.QueryRequest recovery, boolean replay, boolean recover) { }
    public record IssuePreparation(ScenicTicketSupplier.IssueRequest request,
                                   ScenicTicketSupplier.QueryRequest recovery, boolean replay, boolean recover,
                                   boolean latePayment) {
        public IssuePreparation(ScenicTicketSupplier.IssueRequest request,
                         ScenicTicketSupplier.QueryRequest recovery, boolean replay, boolean recover) {
            this(request, recovery, replay, recover, false);
        }
        public static IssuePreparation latePaymentResult() {
            return new IssuePreparation(null, null, false, false, true);
        }
    }
    public record TicketView(String id, String priceCode, long price, String codeImage, String status) { }
    public record OrderView(String orderNo, String electronicCode, int status, List<TicketView> tickets) { }

    @Transactional(transactionManager = TX, readOnly = true)
    public SupplyChainOrderDO findByProjectAndPayOrderNo(long projectId, String payOrderNo) {
        return orderMapper.selectOne(new LambdaQueryWrapper<SupplyChainOrderDO>()
                .eq(SupplyChainOrderDO::getProjectId, projectId)
                .eq(SupplyChainOrderDO::getBuyerOrderNo, payOrderNo)
                .eq(SupplyChainOrderDO::getOrderType, SupplyChainOrderTypes.ORDER_TYPE_SCENIC_TICKET));
    }

    /** 总单、详情、逐票和锁票操作同一事务；唯一键冲突由Facade在失败事务结束后重读。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public LockPreparation createLock(NewOrderCommand command) {
        var identity = command.identity();
        var request = command.request();
        var saleable = command.saleable();
        LocalDateTime now = clock.now();
        var summary = summary(ScenicOrderStatus.LOCKING, request.quantity());
        SupplyChainOrderDO order = SupplyChainOrderDO.builder()
                .orderNo(command.orderNo()).orderType(SupplyChainOrderTypes.ORDER_TYPE_SCENIC_TICKET)
                .buyerId(identity.buyerId()).projectId(identity.projectId())
                .buyerCodeSnapshot(identity.buyerCode()).buyerNameSnapshot(identity.buyerName())
                .buyerUserId(null).buyerOrderNo(request.payOrderNo())
                .projectCodeSnapshot(identity.projectCode()).projectNameSnapshot(identity.projectName())
                .buyerSettlementAmount(command.buyerSettlementAmount()).currency(CURRENCY_CNY)
                .platformSkuId(saleable.price().getPlatformSkuId())
                .salesUnitPriceCents(saleable.price().getUnitPriceCents())
                .productSubtotalCents(request.amount().longValueExact()).serviceFeeCents(0L)
                .userPayableAmountCents(request.amount().longValueExact())
                .quantity(request.quantity().longValue())
                .orderStatus(summary.orderStatus()).aftersaleStatus(summary.aftersaleStatus())
                .businessStage(summary.businessStage()).detailType(SupplyChainOrderTypes.DETAIL_TYPE_SCENIC_TICKET)
                .detailId(null).detailVersion(INITIAL_DETAIL_VERSION).requestFingerprint(command.requestFingerprint())
                .version(0L).createdAt(now).updatedAt(now).build();
        orderMapper.insert(order);
        ScenicOrderDO scenicOrder = ScenicOrderDO.builder().orderId(order.getId())
                .scenicCode(request.scenicCode()).repertoireCode(request.repertoireCode())
                .sessionCode(request.sessionCode()).priceCode(request.priceCode())
                .platformSpuId(saleable.product().getPlatformSpuId()).platformSkuId(saleable.price().getPlatformSkuId())
                .ticketMode(saleable.product().getTicketMode()).unitPriceCents(saleable.price().getUnitPriceCents())
                .totalAmountCents(request.amount().longValueExact()).quantity(request.quantity())
                .requestFingerprint(command.requestFingerprint()).status(ScenicOrderStatus.LOCKING.getCode())
                .version(0L).createdAt(now).updatedAt(now).build();
        scenicOrderMapper.insert(scenicOrder);
        if (orderMapper.attachDetail(order.getId(), scenicOrder.getId(), INITIAL_DETAIL_VERSION, now) != 1) {
            throw new IllegalStateException("景区订单详情关联失败");
        }
        for (int index = 0; index < request.visitors().size(); index++) {
            int sequence = index + 1;
            var encrypted = sensitiveCodec.encryptVisitor(order.getId(), sequence, request.visitors().get(index));
            ticketMapper.insert(ScenicTicketDO.builder().orderId(order.getId()).scenicOrderId(scenicOrder.getId())
                    .ticketMode(scenicOrder.getTicketMode()).ticketSeq(sequence)
                    .visitorCiphertext(encrypted.ciphertext()).visitorKeyVersion(encrypted.keyVersion())
                    .status(ScenicTicketStatus.PENDING.getCode()).version(0L).createdAt(now).updatedAt(now).build());
        }
        operationMapper.insert(ScenicOperationDO.builder().orderId(order.getId()).scenicOrderId(scenicOrder.getId())
                .action(ScenicOperationAction.LOCK.name()).requestNo(command.operationNo())
                .status(ScenicOperationStatus.EXECUTING.getCode()).attemptCount(1)
                .version(0L).createdAt(now).updatedAt(now).build());
        appendInitialStatusLog(order, summary, command.operationNo(), now);
        return lockPreparation(order, scenicOrder, operationMapper.selectByOrderAndAction(order.getId(), ScenicOperationAction.LOCK),
                false, false);
    }

    /** 已有锁票单先比完整指纹，再按冻结状态回放或恢复，不查询当前目录价格。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public LockPreparation prepareExistingLock(long projectId, ScenicTicketSaleRequest request, byte[] fingerprint) {
        SupplyChainOrderDO order = requireOrder(projectId, request.payOrderNo());
        ScenicOrderDO detail = scenicOrderMapper.selectByOrderId(order.getId());
        requireFingerprint(detail, fingerprint);
        ScenicOperationDO operation = operationMapper.selectByOrderAndAction(order.getId(), ScenicOperationAction.LOCK);
        ScenicOrderStatus status = ScenicOrderStatus.fromCode(detail.getStatus());
        if (status == ScenicOrderStatus.LOCKED && operation.getStatus().equals(ScenicOperationStatus.SUCCEEDED.getCode())) {
            return lockPreparation(order, detail, operation, true, false);
        }
        if (status != ScenicOrderStatus.LOCKING) {
            if (operation.getStatus().equals(ScenicOperationStatus.REJECTED.getCode())) {
                throw new ScenicTicketException(ScenicTicketFailure.INVENTORY_INSUFFICIENT, "原锁票请求已被明确拒绝");
            }
            throw stateConflict();
        }
        if (operation.getStatus().equals(ScenicOperationStatus.REJECTED.getCode())) {
            throw new ScenicTicketException(ScenicTicketFailure.INVENTORY_INSUFFICIENT, "原锁票请求已被明确拒绝");
        }
        return lockPreparation(order, detail, operation, false, true);
    }

    private LockPreparation lockPreparation(SupplyChainOrderDO order, ScenicOrderDO detail,
                                            ScenicOperationDO operation, boolean replay, boolean recover) {
        var tickets = ticketMapper.selectByOrderId(order.getId());
        var refs = tickets.stream().map(ticket -> new ScenicTicketSupplier.TicketRef(ticket.getTicketSeq(),
                sensitiveCodec.decryptVisitor(order.getId(), ticket.getTicketSeq(), ticket.getVisitorCiphertext(),
                        ticket.getVisitorKeyVersion()))).toList();
        return new LockPreparation(order.getOrderNo(), new ScenicTicketSupplier.LockRequest(order.getOrderNo(),
                operation.getRequestNo(), detail.getScenicCode(), detail.getRepertoireCode(), detail.getSessionCode(),
                detail.getPriceCode(), detail.getQuantity(), refs),
                new ScenicTicketSupplier.QueryRequest(order.getOrderNo(), operation.getRequestNo(), operation.getExternalReference()),
                replay, recover);
    }

    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public void lockSucceeded(String orderNo, ScenicTicketSupplier.LockData result) {
        var aggregate = requireAggregate(orderNo, ScenicOperationAction.LOCK);
        if (aggregate.detail().getStatus().equals(ScenicOrderStatus.LOCKED.getCode())) return;
        requireStatus(aggregate.detail(), ScenicOrderStatus.LOCKING);
        if (result == null || blank(result.lockReference())) throw new IllegalArgumentException("锁票成功结果缺少凭据");
        LocalDateTime now = clock.now();
        int changed = scenicOrderMapper.update(null, new LambdaUpdateWrapper<ScenicOrderDO>()
                .set(ScenicOrderDO::getStatus, ScenicOrderStatus.LOCKED.getCode())
                .set(ScenicOrderDO::getSupplierLockReference, result.lockReference())
                .set(ScenicOrderDO::getLockExpiresAt, result.expiresAt())
                .set(ScenicOrderDO::getFailureReasonCode, null).set(ScenicOrderDO::getUpdatedAt, now)
                .setSql("version = version + 1").eq(ScenicOrderDO::getId, aggregate.detail().getId())
                .eq(ScenicOrderDO::getStatus, ScenicOrderStatus.LOCKING.getCode()));
        if (changed != 1) throw stateConflict();
        completeOperation(aggregate.operation(), result.lockReference(), null, null, ScenicOperationStatus.SUCCEEDED, now);
        project(aggregate.order(), aggregate.detail(), ScenicOrderStatus.LOCKED, "SCENIC_LOCKED",
                aggregate.operation().getRequestNo(), null, now);
    }

    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public void operationRejected(String orderNo, ScenicOperationAction action, String reasonCode) {
        var aggregate = requireAggregate(orderNo, action);
        LocalDateTime now = clock.now();
        ScenicOrderStatus next = switch (action) {
            case LOCK, ISSUE -> ScenicOrderStatus.FAILED;
            case RELEASE -> ScenicOrderStatus.MANUAL;
        };
        if (aggregate.detail().getStatus().equals(next.getCode())) return;
        ScenicOrderStatus expected = switch (action) {
            case LOCK -> ScenicOrderStatus.LOCKING;
            case RELEASE -> ScenicOrderStatus.RELEASING;
            case ISSUE -> ScenicOrderStatus.ISSUING;
        };
        requireStatus(aggregate.detail(), expected);
        int changed = scenicOrderMapper.update(null, new LambdaUpdateWrapper<ScenicOrderDO>()
                .set(ScenicOrderDO::getStatus, next.getCode()).set(ScenicOrderDO::getFailureReasonCode, reasonCode)
                .set(ScenicOrderDO::getUpdatedAt, now).set(ScenicOrderDO::getCompletedAt, now)
                .setSql("version = version + 1").eq(ScenicOrderDO::getId, aggregate.detail().getId())
                .eq(ScenicOrderDO::getStatus, expected.getCode()));
        if (changed != 1) throw stateConflict();
        completeOperation(aggregate.operation(), aggregate.operation().getExternalReference(), reasonCode, null,
                ScenicOperationStatus.REJECTED, now);
        project(aggregate.order(), aggregate.detail(), next, "SCENIC_" + action.name() + "_REJECTED",
                aggregate.operation().getRequestNo(), reasonCode, now);
    }

    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public void operationUnknown(String orderNo, ScenicOperationAction action, String reasonCode) {
        var aggregate = requireAggregate(orderNo, action);
        if (aggregate.operation().getStatus().equals(ScenicOperationStatus.SUCCEEDED.getCode())) return;
        completeOperation(aggregate.operation(), aggregate.operation().getExternalReference(), null, reasonCode,
                ScenicOperationStatus.UNKNOWN, clock.now());
    }

    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public ReleasePreparation prepareRelease(long projectId, String orderNo, String payOrderNo) {
        SupplyChainOrderDO order = requireOrder(projectId, orderNo, payOrderNo);
        ScenicOrderDO detail = scenicOrderMapper.selectByOrderId(order.getId());
        ScenicOrderStatus status = ScenicOrderStatus.fromCode(detail.getStatus());
        ScenicOperationDO operation = operationMapper.selectByOrderAndAction(order.getId(), ScenicOperationAction.RELEASE);
        if (status == ScenicOrderStatus.CANCELLED && operation != null
                && operation.getStatus().equals(ScenicOperationStatus.SUCCEEDED.getCode())) {
            return new ReleasePreparation(null, null, true, false);
        }
        if (status == ScenicOrderStatus.RELEASING) {
            return releasePreparation(order, detail, operation, false, true);
        }
        requireStatus(detail, ScenicOrderStatus.LOCKED);
        if (blank(detail.getSupplierLockReference())) throw new IllegalStateException("已锁票订单缺少原始锁定凭据");
        LocalDateTime now = clock.now();
        if (scenicOrderMapper.transition(detail.getId(), ScenicOrderStatus.LOCKED, ScenicOrderStatus.RELEASING,
                null, null, now) != 1) throw stateConflict();
        String operationNo = businessNoGenerator.next(BusinessNoPrefixes.OP);
        operation = ScenicOperationDO.builder().orderId(order.getId()).scenicOrderId(detail.getId())
                .action(ScenicOperationAction.RELEASE.name()).requestNo(operationNo)
                .status(ScenicOperationStatus.EXECUTING.getCode()).attemptCount(1).version(0L)
                .createdAt(now).updatedAt(now).build();
        operationMapper.insert(operation);
        project(order, detail, ScenicOrderStatus.RELEASING, "SCENIC_RELEASE_CLAIMED", operationNo, null, now);
        return releasePreparation(order, detail, operation, false, false);
    }

    private ReleasePreparation releasePreparation(SupplyChainOrderDO order, ScenicOrderDO detail,
                                                  ScenicOperationDO operation, boolean replay, boolean recover) {
        if (operation == null) throw new IllegalStateException("释放中订单缺少原释放操作");
        return new ReleasePreparation(new ScenicTicketSupplier.ReleaseRequest(order.getOrderNo(), operation.getRequestNo(),
                detail.getSupplierLockReference()), new ScenicTicketSupplier.QueryRequest(order.getOrderNo(),
                operation.getRequestNo(), operation.getExternalReference()), replay, recover);
    }

    @Transactional(transactionManager = TX, rollbackFor = Exception.class)
    public void releaseSucceeded(String orderNo, ScenicTicketSupplier.ReleaseData result) {
        var aggregate = requireAggregate(orderNo, ScenicOperationAction.RELEASE);
        if (aggregate.detail().getStatus().equals(ScenicOrderStatus.CANCELLED.getCode())) return;
        requireStatus(aggregate.detail(), ScenicOrderStatus.RELEASING);
        LocalDateTime now = clock.now();
        int changed = scenicOrderMapper.update(null, new LambdaUpdateWrapper<ScenicOrderDO>()
                .set(ScenicOrderDO::getStatus, ScenicOrderStatus.CANCELLED.getCode())
                .set(ScenicOrderDO::getUpdatedAt, now).set(ScenicOrderDO::getCompletedAt, now)
                .set(ScenicOrderDO::getFailureReasonCode, null).setSql("version = version + 1")
                .eq(ScenicOrderDO::getId, aggregate.detail().getId()).eq(ScenicOrderDO::getStatus,
                        ScenicOrderStatus.RELEASING.getCode()));
        if (changed != 1) throw stateConflict();
        completeOperation(aggregate.operation(), result == null ? null : result.externalReference(), null, null,
                ScenicOperationStatus.SUCCEEDED, now);
        project(aggregate.order(), aggregate.detail(), ScenicOrderStatus.CANCELLED, "SCENIC_RELEASED",
                aggregate.operation().getRequestNo(), null, now);
    }

    @Transactional(transactionManager = TX, propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public IssuePreparation prepareIssue(long projectId, String orderNo, String payOrderNo) {
        SupplyChainOrderDO order = requireOrder(projectId, orderNo, payOrderNo);
        ScenicOrderDO detail = scenicOrderMapper.selectByOrderId(order.getId());
        ScenicOrderStatus status = ScenicOrderStatus.fromCode(detail.getStatus());
        ScenicOperationDO operation = operationMapper.selectByOrderAndAction(order.getId(), ScenicOperationAction.ISSUE);
        if (status == ScenicOrderStatus.ISSUED) return new IssuePreparation(null, null, true, false);
        if (status == ScenicOrderStatus.CANCELLED || status == ScenicOrderStatus.RELEASING
                || (status == ScenicOrderStatus.MANUAL && detail.getLatePaidNotifiedAt() != null)) {
            recordLatePayment(order, detail, status);
            return IssuePreparation.latePaymentResult();
        }
        if (status == ScenicOrderStatus.ISSUING) return issuePreparation(order, detail, operation, false, true);
        if (status == ScenicOrderStatus.FAILED && operation != null) {
            throw new ScenicTicketException(ScenicTicketFailure.ISSUE_REJECTED, "原出票请求已明确失败");
        }
        requireStatus(detail, ScenicOrderStatus.LOCKED);
        if (blank(detail.getSupplierLockReference())) throw new IllegalStateException("已锁票订单缺少原始锁定凭据");
        LocalDateTime now = clock.now();
        if (scenicOrderMapper.transition(detail.getId(), ScenicOrderStatus.LOCKED, ScenicOrderStatus.ISSUING,
                now, null, now) != 1) throw stateConflict();
        String operationNo = businessNoGenerator.next(BusinessNoPrefixes.OP);
        operation = ScenicOperationDO.builder().orderId(order.getId()).scenicOrderId(detail.getId())
                .action(ScenicOperationAction.ISSUE.name()).requestNo(operationNo)
                .status(ScenicOperationStatus.EXECUTING.getCode()).attemptCount(1).version(0L)
                .createdAt(now).updatedAt(now).build();
        operationMapper.insert(operation);
        project(order, detail, ScenicOrderStatus.ISSUING, "SCENIC_PAYMENT_NOTIFIED", operationNo, null, now);
        return issuePreparation(order, detail, operation, false, false);
    }

    private IssuePreparation issuePreparation(SupplyChainOrderDO order, ScenicOrderDO detail,
                                              ScenicOperationDO operation, boolean replay, boolean recover) {
        if (operation == null) throw new IllegalStateException("出票中订单缺少原出票操作");
        var sequences = ticketMapper.selectByOrderId(order.getId()).stream().map(ScenicTicketDO::getTicketSeq).toList();
        return new IssuePreparation(new ScenicTicketSupplier.IssueRequest(order.getOrderNo(), operation.getRequestNo(),
                detail.getSupplierLockReference(), sequences), new ScenicTicketSupplier.QueryRequest(order.getOrderNo(),
                operation.getRequestNo(), operation.getExternalReference()), replay, recover);
    }

    private void recordLatePayment(SupplyChainOrderDO order, ScenicOrderDO detail, ScenicOrderStatus status) {
        if (status == ScenicOrderStatus.MANUAL && detail.getLatePaidNotifiedAt() != null) {
            throw new ScenicTicketException(ScenicTicketFailure.STATE_CONFLICT, "迟到支付已在受控处置中");
        }
        LocalDateTime now = clock.now();
        int changed = scenicOrderMapper.update(null, new LambdaUpdateWrapper<ScenicOrderDO>()
                .set(ScenicOrderDO::getStatus, ScenicOrderStatus.MANUAL.getCode())
                .set(ScenicOrderDO::getPaidNotifiedAt, now).set(ScenicOrderDO::getLatePaidNotifiedAt, now)
                .set(ScenicOrderDO::getFailureReasonCode, "LATE_PAYMENT").set(ScenicOrderDO::getUpdatedAt, now)
                .setSql("version = version + 1").eq(ScenicOrderDO::getId, detail.getId())
                .eq(ScenicOrderDO::getStatus, status.getCode()));
        if (changed != 1) throw stateConflict();
        project(order, detail, ScenicOrderStatus.MANUAL, "SCENIC_LATE_PAYMENT", order.getOrderNo(), "LATE_PAYMENT", now);
    }

    @Transactional(transactionManager = TX, propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void issueSucceeded(String orderNo, ScenicTicketSupplier.IssueData result) {
        var aggregate = requireAggregate(orderNo, ScenicOperationAction.ISSUE);
        if (aggregate.detail().getStatus().equals(ScenicOrderStatus.ISSUED.getCode())) return;
        requireStatus(aggregate.detail(), ScenicOrderStatus.ISSUING);
        List<ScenicTicketDO> tickets = ticketMapper.selectByOrderId(aggregate.order().getId());
        validateIssueResult(aggregate.detail(), tickets, result);
        LocalDateTime now = clock.now();
        var orderCode = sensitiveCodec.encryptDelivery(aggregate.order().getId(), 0, result.electronicCode());
        for (ScenicTicketDO ticket : tickets) {
            var issued = result.tickets().stream().filter(item -> item.ticketSeq() == ticket.getTicketSeq()).findFirst().orElseThrow();
            var encrypted = sensitiveCodec.encryptDelivery(aggregate.order().getId(), ticket.getTicketSeq(), issued.codeImage());
            int changed = ticketMapper.update(null, new LambdaUpdateWrapper<ScenicTicketDO>()
                    .set(ScenicTicketDO::getSupplierTicketId, issued.ticketId())
                    .set(ScenicTicketDO::getCodeImageCiphertext, encrypted.ciphertext())
                    .set(ScenicTicketDO::getCodeImageKeyVersion, encrypted.keyVersion())
                    .set(ScenicTicketDO::getStatus, ScenicTicketStatus.UNUSED.getCode())
                    .set(ScenicTicketDO::getUpdatedAt, now).setSql("version = version + 1")
                    .eq(ScenicTicketDO::getId, ticket.getId()).eq(ScenicTicketDO::getStatus, ScenicTicketStatus.PENDING.getCode()));
            if (changed != 1) throw new IllegalStateException("逐票出票状态发生竞争");
        }
        int orderChanged = scenicOrderMapper.update(null, new LambdaUpdateWrapper<ScenicOrderDO>()
                .set(ScenicOrderDO::getStatus, ScenicOrderStatus.ISSUED.getCode())
                .set(ScenicOrderDO::getElectronicCodeCiphertext, orderCode.ciphertext())
                .set(ScenicOrderDO::getElectronicCodeKeyVersion, orderCode.keyVersion())
                .set(ScenicOrderDO::getFailureReasonCode, null).set(ScenicOrderDO::getUpdatedAt, now)
                .set(ScenicOrderDO::getCompletedAt, now).setSql("version = version + 1")
                .eq(ScenicOrderDO::getId, aggregate.detail().getId()).eq(ScenicOrderDO::getStatus,
                        ScenicOrderStatus.ISSUING.getCode()));
        if (orderChanged != 1) throw new IllegalStateException("景区订单出票状态发生竞争");
        completeOperation(aggregate.operation(), aggregate.operation().getExternalReference(), null, null,
                ScenicOperationStatus.SUCCEEDED, now);
        project(aggregate.order(), aggregate.detail(), ScenicOrderStatus.ISSUED, "SCENIC_ISSUED",
                aggregate.operation().getRequestNo(), null, now);
    }

    static void validateIssueResult(ScenicOrderDO detail, List<ScenicTicketDO> tickets,
                                    ScenicTicketSupplier.IssueData result) {
        if (result == null || blank(result.electronicCode()) || result.tickets() == null
                || result.tickets().size() != tickets.size() || tickets.size() != detail.getQuantity()) {
            throw new ScenicTicketException(ScenicTicketFailure.RESULT_UNKNOWN, "供应商未完整返回整单票券");
        }
        Set<Integer> sequences = new HashSet<>();
        Set<String> ids = new HashSet<>();
        for (ScenicTicketSupplier.IssuedTicket ticket : result.tickets()) {
            if (ticket == null || ticket.ticketSeq() < 1 || ticket.ticketSeq() > tickets.size()
                    || blank(ticket.ticketId()) || !ids.add(ticket.ticketId()) || !sequences.add(ticket.ticketSeq())
                    || (detail.getTicketMode() == 1 && blank(ticket.codeImage()))) {
                throw new ScenicTicketException(ScenicTicketFailure.RESULT_UNKNOWN, "供应商逐票结果不完整或重复");
            }
            if (detail.getTicketMode() != 1 && blank(ticket.codeImage())) {
                throw new ScenicTicketException(ScenicTicketFailure.RESULT_UNKNOWN, "当前票种缺少code_image交付约定");
            }
        }
        for (ScenicTicketDO ticket : tickets) {
            if (!sequences.contains(ticket.getTicketSeq())) {
                throw new ScenicTicketException(ScenicTicketFailure.RESULT_UNKNOWN, "供应商逐票关联不一致");
            }
        }
    }

    @Transactional(transactionManager = TX, readOnly = true)
    public OrderView queryIssued(long projectId, String orderNo, String payOrderNo) {
        SupplyChainOrderDO order = requireOrder(projectId, orderNo, payOrderNo);
        ScenicOrderDO detail = scenicOrderMapper.selectByOrderId(order.getId());
        requireStatus(detail, ScenicOrderStatus.ISSUED);
        List<ScenicTicketDO> tickets = ticketMapper.selectByOrderId(order.getId());
        if (tickets.size() != detail.getQuantity()) throw new IllegalStateException("已出票订单逐票记录不完整");
        var views = tickets.stream().map(ticket -> {
            ScenicTicketStatus status = ScenicTicketStatus.fromCode(ticket.getStatus());
            if (status == ScenicTicketStatus.PENDING || blank(ticket.getSupplierTicketId())) {
                throw new IllegalStateException("待出票票券不能输出协议票ID");
            }
            return new TicketView(ticket.getSupplierTicketId(), detail.getPriceCode(), detail.getUnitPriceCents(),
                    sensitiveCodec.decryptDelivery(order.getId(), ticket.getTicketSeq(), ticket.getCodeImageCiphertext(),
                            ticket.getCodeImageKeyVersion()), status.protocolCode());
        }).toList();
        String electronicCode = sensitiveCodec.decryptDelivery(order.getId(), 0,
                detail.getElectronicCodeCiphertext(), detail.getElectronicCodeKeyVersion());
        int status = ScenicOrderProtocolStatus.aggregate(tickets.stream()
                .map(ticket -> ScenicTicketStatus.fromCode(ticket.getStatus())).toList());
        return new OrderView(order.getOrderNo(), electronicCode, status, views);
    }

    private SupplyChainOrderDO requireOrder(long projectId, String payOrderNo) {
        SupplyChainOrderDO order = findByProjectAndPayOrderNo(projectId, payOrderNo);
        if (order == null) throw inaccessible();
        return order;
    }

    private SupplyChainOrderDO requireOrder(long projectId, String orderNo, String payOrderNo) {
        SupplyChainOrderDO order = orderMapper.selectByOrderNo(orderNo);
        // 双号、项目、场景任一不符统一不可访问，不能透露其他项目订单存在性。
        if (order == null || !Objects.equals(order.getProjectId(), projectId)
                || !Objects.equals(order.getBuyerOrderNo(), payOrderNo)
                || !SupplyChainOrderTypes.ORDER_TYPE_SCENIC_TICKET.equals(order.getOrderType())) throw inaccessible();
        return order;
    }

    private void requireFingerprint(ScenicOrderDO detail, byte[] expected) {
        if (detail == null || !Arrays.equals(detail.getRequestFingerprint(), expected)) {
            throw new ScenicTicketException(ScenicTicketFailure.IDEMPOTENCY_CONFLICT, "同一央视频订单号业务参数不一致");
        }
    }

    private Aggregate requireAggregate(String orderNo) {
        SupplyChainOrderDO order = orderMapper.selectByOrderNo(orderNo);
        if (order == null) throw inaccessible();
        ScenicOrderDO detail = scenicOrderMapper.selectByOrderId(order.getId());
        return new Aggregate(order, detail, null);
    }

    private Aggregate requireAggregate(String orderNo, ScenicOperationAction action) {
        SupplyChainOrderDO order = orderMapper.selectByOrderNo(orderNo);
        if (order == null) throw inaccessible();
        ScenicOrderDO detail = scenicOrderMapper.selectByOrderId(order.getId());
        ScenicOperationDO operation = operationMapper.selectByOrderAndAction(order.getId(), action);
        if (operation == null) throw new IllegalStateException("景区订单缺少原业务操作");
        return new Aggregate(order, detail, operation);
    }

    private void completeOperation(ScenicOperationDO operation, String externalReference, String rejection,
                                   String unknown, ScenicOperationStatus status, LocalDateTime now) {
        int changed = operationMapper.update(null, new LambdaUpdateWrapper<ScenicOperationDO>()
                .set(ScenicOperationDO::getStatus, status.getCode())
                .set(externalReference != null, ScenicOperationDO::getExternalReference, externalReference)
                .set(ScenicOperationDO::getRejectionCode, rejection).set(ScenicOperationDO::getUnknownReasonCode, unknown)
                .set(ScenicOperationDO::getUpdatedAt, now)
                .set(status == ScenicOperationStatus.SUCCEEDED || status == ScenicOperationStatus.REJECTED,
                        ScenicOperationDO::getCompletedAt, now)
                .setSql("version = version + 1").eq(ScenicOperationDO::getId, operation.getId())
                .eq(ScenicOperationDO::getVersion, operation.getVersion()));
        if (changed != 1) throw new IllegalStateException("景区操作结果发生并发更新");
    }

    private void project(SupplyChainOrderDO order, ScenicOrderDO detail, ScenicOrderStatus status,
                         String eventType, String eventNo, String reason, LocalDateTime now) {
        OrderSummaryDecision summary = summary(status, detail.getQuantity());
        long nextVersion = order.getDetailVersion() + 1;
        int changed = orderMapper.update(null, new LambdaUpdateWrapper<SupplyChainOrderDO>()
                .set(SupplyChainOrderDO::getOrderStatus, summary.orderStatus())
                .set(SupplyChainOrderDO::getAftersaleStatus, summary.aftersaleStatus())
                .set(SupplyChainOrderDO::getBusinessStage, summary.businessStage())
                .set(SupplyChainOrderDO::getDetailVersion, nextVersion)
                .set(SupplyChainOrderDO::getUpdatedAt, now)
                .set(summary.orderStatus() == SupplyChainOrderStatus.SUCCEEDED.getCode()
                        || summary.orderStatus() == SupplyChainOrderStatus.CANCELLED.getCode()
                        || summary.orderStatus() == SupplyChainOrderStatus.FAILED.getCode(),
                        SupplyChainOrderDO::getCompletedAt, now)
                .setSql("version = version + 1").eq(SupplyChainOrderDO::getId, order.getId())
                .eq(SupplyChainOrderDO::getDetailVersion, order.getDetailVersion()));
        if (changed != 1) throw new IllegalStateException("景区公共订单投影发生并发更新");
        statusLogMapper.insert(OrderStatusLogDO.builder().orderId(order.getId()).detailVersion(nextVersion)
                .fromOrderStatus(order.getOrderStatus()).toOrderStatus(summary.orderStatus())
                .fromAftersaleStatus(order.getAftersaleStatus()).toAftersaleStatus(summary.aftersaleStatus())
                .businessStage(summary.businessStage()).sourceEventType(eventType).sourceEventNo(eventNo)
                .reasonCode(reason).traceId(traceId(eventNo)).createdAt(now).build());
        order.setOrderStatus(summary.orderStatus());
        order.setAftersaleStatus(summary.aftersaleStatus());
        order.setDetailVersion(nextVersion);
    }

    private void appendInitialStatusLog(SupplyChainOrderDO order, OrderSummaryDecision summary,
                                        String operationNo, LocalDateTime now) {
        statusLogMapper.insert(OrderStatusLogDO.builder().orderId(order.getId()).detailVersion(INITIAL_DETAIL_VERSION)
                .fromOrderStatus(null).toOrderStatus(summary.orderStatus()).fromAftersaleStatus(null)
                .toAftersaleStatus(summary.aftersaleStatus()).businessStage(summary.businessStage())
                .sourceEventType("SCENIC_LOCK_CREATED").sourceEventNo(operationNo)
                .traceId(traceId(operationNo)).createdAt(now).build());
    }

    private OrderSummaryDecision summary(ScenicOrderStatus status, long quantity) {
        return summaryPolicyRegistry.require(SupplyChainOrderTypes.ORDER_TYPE_SCENIC_TICKET)
                .decide(new OrderSummaryFact(SupplyChainOrderTypes.ORDER_TYPE_SCENIC_TICKET,
                        SupplyChainOrderTypes.DETAIL_TYPE_SCENIC_TICKET, status.getCode(), quantity,
                        status == ScenicOrderStatus.ISSUED ? quantity : 0, null));
    }

    private static String traceId(String fallback) {
        String traceId = MDC.get("traceId");
        return blank(traceId) ? fallback : traceId;
    }

    private static void requireStatus(ScenicOrderDO detail, ScenicOrderStatus expected) {
        if (detail == null || detail.getStatus() == null || detail.getStatus() != expected.getCode()) throw stateConflict();
    }

    private static ScenicTicketException stateConflict() {
        return new ScenicTicketException(ScenicTicketFailure.STATE_CONFLICT, "订单状态不允许当前操作");
    }

    private static ScenicTicketException inaccessible() {
        return new ScenicTicketException(ScenicTicketFailure.INACCESSIBLE, "订单不可访问");
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private record Aggregate(SupplyChainOrderDO order, ScenicOrderDO detail, ScenicOperationDO operation) { }
}
