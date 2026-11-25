package com.aifuli.module.supplychain.application.facade;

import com.aifuli.module.supplychain.border.scenicticket.application.ScenicTicketLifecycle;
import com.aifuli.module.supplychain.border.scenicticket.application.ScenicTicketOrderCreationCoordinator;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoPrefixes;
import com.aifuli.module.supplychain.supplieradapter.scenic.ScenicTicketSupplier;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerProjectAccessResolver;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerResolver;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicCatalog;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicCatalogService;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketException;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketFailure;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketSaleRequest;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketSaleValidator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/** 央视频景区应用编排：事务外调用供应商，结果提交前绝不返回成功。 */
@Slf4j
@Service
public class YangshipinScenicTicketFacade {
    private final ScenicTicketLifecycle lifecycle;
    private final ScenicCatalogService catalogService;
    private final BuyerProjectAccessResolver projectAccessResolver;
    private final BuyerResolver buyerResolver;
    private final com.aifuli.module.supplychain.border.scenicticket.application.ScenicTicketSensitiveCodec sensitiveCodec;
    private final ScenicTicketOrderCreationCoordinator creationCoordinator;
    private final BusinessNoGenerator businessNoGenerator;
    private final ObjectProvider<ScenicTicketSupplier> supplierProvider;
    private final org.springframework.beans.factory.ObjectProvider<ScenicTicketResultRecorder> resultRecorderProvider;

    public YangshipinScenicTicketFacade(ScenicTicketLifecycle lifecycle, ScenicCatalogService catalogService,
                                        BuyerProjectAccessResolver projectAccessResolver, BuyerResolver buyerResolver,
                                        com.aifuli.module.supplychain.border.scenicticket.application.ScenicTicketSensitiveCodec sensitiveCodec,
                                        ScenicTicketOrderCreationCoordinator creationCoordinator,
                                        BusinessNoGenerator businessNoGenerator,
                                        ObjectProvider<ScenicTicketSupplier> supplierProvider,
                                        org.springframework.beans.factory.ObjectProvider<ScenicTicketResultRecorder> resultRecorderProvider) {
        this.lifecycle = lifecycle;
        this.catalogService = catalogService;
        this.projectAccessResolver = projectAccessResolver;
        this.buyerResolver = buyerResolver;
        this.sensitiveCodec = sensitiveCodec;
        this.creationCoordinator = creationCoordinator;
        this.businessNoGenerator = businessNoGenerator;
        this.supplierProvider = supplierProvider;
        this.resultRecorderProvider = resultRecorderProvider;
    }

    public ScenicCatalog list(long projectId, long buyerId) {
        projectAccessResolver.requireActive(projectId, buyerId);
        return catalogService.list(projectId);
    }

    public String lock(long projectId, long buyerId, ScenicTicketSaleRequest request) {
        var fingerprint = sensitiveCodec.fingerprint(request);
        // 冻结事实优先于当前目录，避免重放时因变价或停售被拒绝或改价。
        if (lifecycle.findByProjectAndPayOrderNo(projectId, request == null ? null : request.payOrderNo()) != null) {
            return executeLock(lifecycle.prepareExistingLock(projectId, request, fingerprint));
        }
        var project = projectAccessResolver.requireActive(projectId, buyerId);
        var buyer = buyerResolver.requireActiveById(buyerId);
        var saleable = catalogService.requireSaleable(projectId, request);
        long amount = ScenicTicketSaleValidator.validateNewRequest(request, saleable.price().getUnitPriceCents());
        long settlementAmount;
        try {
            settlementAmount = Math.multiplyExact(saleable.settlementUnitPriceCents(), request.quantity().longValue());
        } catch (ArithmeticException exception) {
            throw new ScenicTicketException(ScenicTicketFailure.INVALID_ARGUMENT, "采购结算金额超出可表示范围", exception);
        }
        String operationNo = businessNoGenerator.next(BusinessNoPrefixes.OP);
        var identity = new ScenicTicketLifecycle.ProjectIdentity(project.projectId(), project.projectCode(),
                project.projectName(), buyer.id(), buyer.buyerCode(), buyer.buyerName());
        var command = new ScenicTicketLifecycle.NewOrderCommand(identity, request, saleable, settlementAmount,
                null, operationNo, fingerprint);
        return executeLock(creationCoordinator.create(command));
    }

    private String executeLock(ScenicTicketLifecycle.LockPreparation preparation) {
        if (preparation.replay()) return preparation.orderNo();
        var supplier = requireSupplier();
        if (preparation.recover()) {
            ScenicTicketSupplier.SupplierResult<ScenicTicketSupplier.QueryData> result = supplier.query(preparation.recovery());
            if (result.outcome() == ScenicTicketSupplier.Outcome.SUCCEEDED && result.data() != null && result.data().lock() != null) {
                lifecycle.lockSucceeded(preparation.orderNo(), result.data().lock());
                return preparation.orderNo();
            }
            throw resultFailure(preparation.orderNo(), com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction.LOCK,
                    result);
        } else {
            ScenicTicketSupplier.SupplierResult<ScenicTicketSupplier.LockData> result;
            try {
                result = supplier.lock(preparation.request());
            } catch (RuntimeException transportFailure) {
                resultRecorderProvider.getObject().unknown(preparation.orderNo(),
                        com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction.LOCK,
                        "SUPPLIER_TRANSPORT_FAILURE");
                throw new ScenicTicketException(ScenicTicketFailure.RESULT_UNKNOWN, "锁票结果待核实", transportFailure);
            }
            if (result.outcome() == ScenicTicketSupplier.Outcome.SUCCEEDED) {
                try {
                    lifecycle.lockSucceeded(preparation.orderNo(), result.data());
                } catch (IllegalArgumentException invalidResult) {
                    resultRecorderProvider.getObject().unknown(preparation.orderNo(),
                            com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction.LOCK,
                            "INCOMPLETE_LOCK_RESULT");
                    throw new ScenicTicketException(ScenicTicketFailure.RESULT_UNKNOWN, "锁票结果待核实", invalidResult);
                }
                log.info("[scenicLock][真实锁票已确认] orderNo={}", preparation.orderNo());
                return preparation.orderNo();
            }
            throw resultFailure(preparation.orderNo(), com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction.LOCK,
                    result);
        }
    }

    public void unlock(long projectId, long buyerId, String orderNo, String payOrderNo) {
        ScenicTicketSaleValidator.validateOrderNumbers(orderNo, payOrderNo);
        projectAccessResolver.requireActive(projectId, buyerId);
        var preparation = lifecycle.prepareRelease(projectId, orderNo, payOrderNo);
        if (preparation.replay()) return;
        var supplier = requireSupplier();
        if (preparation.recover()) {
            ScenicTicketSupplier.SupplierResult<ScenicTicketSupplier.QueryData> result = supplier.query(preparation.recovery());
            if (result.outcome() == ScenicTicketSupplier.Outcome.SUCCEEDED && result.data() != null && result.data().release() != null) {
                lifecycle.releaseSucceeded(orderNo, result.data().release());
                return;
            }
            throw resultFailure(orderNo, com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction.RELEASE,
                    result);
        } else {
            ScenicTicketSupplier.SupplierResult<ScenicTicketSupplier.ReleaseData> result;
            try {
                result = supplier.release(preparation.request());
            } catch (RuntimeException transportFailure) {
                resultRecorderProvider.getObject().unknown(orderNo,
                        com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction.RELEASE,
                        "SUPPLIER_TRANSPORT_FAILURE");
                throw new ScenicTicketException(ScenicTicketFailure.RESULT_UNKNOWN, "释放结果待核实", transportFailure);
            }
            if (result.outcome() == ScenicTicketSupplier.Outcome.SUCCEEDED) {
                lifecycle.releaseSucceeded(orderNo, result.data());
                log.info("[scenicUnlock][真实资源已释放] orderNo={}", orderNo);
                return;
            }
            throw resultFailure(orderNo, com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction.RELEASE,
                    result);
        }
    }

    public void complete(long projectId, long buyerId, String orderNo, String payOrderNo) {
        ScenicTicketSaleValidator.validateOrderNumbers(orderNo, payOrderNo);
        projectAccessResolver.requireActive(projectId, buyerId);
        var preparation = lifecycle.prepareIssue(projectId, orderNo, payOrderNo);
        if (preparation.replay()) return;
        if (preparation.latePayment()) {
            throw new ScenicTicketException(ScenicTicketFailure.STATE_CONFLICT, "订单已取消，迟到支付已转受控处置");
        }
        var supplier = requireSupplier();
        if (preparation.recover()) {
            ScenicTicketSupplier.SupplierResult<ScenicTicketSupplier.QueryData> result = supplier.query(preparation.recovery());
            if (result.outcome() == ScenicTicketSupplier.Outcome.SUCCEEDED && result.data() != null && result.data().issue() != null) {
                lifecycle.issueSucceeded(orderNo, result.data().issue());
                return;
            }
            throw resultFailure(orderNo, com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction.ISSUE,
                    result);
        } else {
            ScenicTicketSupplier.SupplierResult<ScenicTicketSupplier.IssueData> result;
            try {
                result = supplier.issue(preparation.request());
            } catch (RuntimeException transportFailure) {
                resultRecorderProvider.getObject().unknown(orderNo,
                        com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction.ISSUE,
                        "SUPPLIER_TRANSPORT_FAILURE");
                throw new ScenicTicketException(ScenicTicketFailure.RESULT_UNKNOWN, "出票结果待核实", transportFailure);
            }
            if (result.outcome() == ScenicTicketSupplier.Outcome.SUCCEEDED) {
                try {
                    lifecycle.issueSucceeded(orderNo, result.data());
                } catch (ScenicTicketException invalidResult) {
                    if (invalidResult.reason() != ScenicTicketFailure.RESULT_UNKNOWN) throw invalidResult;
                    resultRecorderProvider.getObject().unknown(orderNo,
                            com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction.ISSUE,
                            "INCOMPLETE_ISSUE_RESULT");
                    throw invalidResult;
                }
                log.info("[scenicIssue][整单票券与取票码已提交] orderNo={}", orderNo);
                return;
            }
            throw resultFailure(orderNo, com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction.ISSUE,
                    result);
        }
    }

    public ScenicTicketLifecycle.OrderView info(long projectId, long buyerId, String orderNo, String payOrderNo) {
        ScenicTicketSaleValidator.validateOrderNumbers(orderNo, payOrderNo);
        projectAccessResolver.requireActive(projectId, buyerId);
        return lifecycle.queryIssued(projectId, orderNo, payOrderNo);
    }

    private ScenicTicketSupplier requireSupplier() {
        ScenicTicketSupplier supplier = supplierProvider.getIfAvailable();
        if (supplier == null) {
            throw new ScenicTicketException(ScenicTicketFailure.SUPPLIER_NOT_CONFIGURED, "具体景区供应商尚未接入");
        }
        return supplier;
    }

    private ScenicTicketException resultFailure(String orderNo,
            com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction action,
            ScenicTicketSupplier.SupplierResult<?> result) {
        return resultRecorderProvider.getObject().record(orderNo, action, result);
    }
}
