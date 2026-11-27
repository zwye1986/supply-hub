package com.aifuli.module.supplychain.border.scenicticket.application;

import com.aifuli.module.supplychain.infrastructure.identity.OrderCreationSupport;
import com.aifuli.module.supplychain.infrastructure.identity.OrderNoAllocationService;
import com.aifuli.module.supplychain.infrastructure.identity.OrderNoPurpose;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketException;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/** 景区发号协调器：在事务外准备数字订单号，唯一键冲突后沿原项目永久键重读，不新建订单。 */
@Service
@RequiredArgsConstructor
public class ScenicTicketOrderCreationCoordinator {
    private final ScenicTicketLifecycle lifecycle;
    private final OrderNoAllocationService allocator;

    public ScenicTicketLifecycle.LockPreparation create(ScenicTicketLifecycle.NewOrderCommand command) {
        OrderCreationSupport.requireOutsideTransaction();
        String orderNo = allocator.prepare(OrderNoPurpose.ORDER_ONLY).orderNo();
        try {
            return lifecycle.createLock(command.withOrderNo(orderNo));
        } catch (DuplicateKeyException conflict) {
            OrderCreationSupport.requireOutsideTransaction();
            if (!OrderCreationSupport.isKnownBusinessKey(conflict, "uk_sc_order_scenic_project_key")) {
                throw conflict;
            }
            return lifecycle.prepareExistingLock(command.identity().projectId(), command.request(),
                    command.requestFingerprint());
        }
    }
}
