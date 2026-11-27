package com.aifuli.module.supplychain.application.facade;

import com.aifuli.module.supplychain.border.scenicticket.application.ScenicTicketLifecycle;
import com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction;
import com.aifuli.module.supplychain.supplieradapter.scenic.ScenicTicketSupplier;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketException;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 外呼失败或协议结果不完整时，独立提交处置事实，避免外层异常回滚支付或结果未知记录。 */
@Component
@RequiredArgsConstructor
public class ScenicTicketResultRecorder {
    private final ScenicTicketLifecycle lifecycle;

    @Transactional(transactionManager = "supplyChainTransactionManager", propagation = Propagation.REQUIRES_NEW,
            rollbackFor = Exception.class)
    public ScenicTicketException record(String orderNo, ScenicOperationAction action,
                                        ScenicTicketSupplier.SupplierResult<?> result) {
        if (result == null) {
            lifecycle.operationUnknown(orderNo, action, "EMPTY_RESULT");
            return new ScenicTicketException(ScenicTicketFailure.RESULT_UNKNOWN, "供应商结果待核实");
        }
        return switch (result.outcome()) {
            case UNKNOWN -> {
                lifecycle.operationUnknown(orderNo, action, result.reasonCode());
                yield new ScenicTicketException(ScenicTicketFailure.RESULT_UNKNOWN, "供应商结果待核实");
            }
            case REJECTED -> {
                lifecycle.operationRejected(orderNo, action, result.reasonCode());
                yield new ScenicTicketException(action == ScenicOperationAction.LOCK
                        ? ScenicTicketFailure.INVENTORY_INSUFFICIENT : ScenicTicketFailure.ISSUE_REJECTED,
                        "供应商明确拒绝业务动作");
            }
            case SUCCEEDED -> {
                lifecycle.operationUnknown(orderNo, action, "RESULT_ACTION_MISMATCH");
                yield new ScenicTicketException(ScenicTicketFailure.RESULT_UNKNOWN, "供应商未确认原业务动作");
            }
        };
    }

    @Transactional(transactionManager = "supplyChainTransactionManager", propagation = Propagation.REQUIRES_NEW,
            rollbackFor = Exception.class)
    public void unknown(String orderNo, ScenicOperationAction action, String reasonCode) {
        lifecycle.operationUnknown(orderNo, action, reasonCode);
    }
}
