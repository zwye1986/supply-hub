package com.aifuli.module.supplychain.border.scenicticket.application;

import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.SensitiveAccessAuditDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.SensitiveAccessAuditMapper;
import com.aifuli.module.supplychain.border.fulfillment.domain.SensitiveAccessAuditAccessType;
import com.aifuli.module.supplychain.border.fulfillment.domain.SensitiveAccessAuditResultStatus;
import com.aifuli.module.supplychain.border.fulfillment.domain.ProjectStandardAssetAuditReason;
import com.aifuli.module.supplychain.infrastructure.auth.YangshipinCallContextHolder;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoPrefixes;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 票码解密后追加不含票码或游客明文的访问审计；审计失败不返回资产。 */
@Service
@RequiredArgsConstructor
public class ScenicTicketAccessAuditService {
    private final SensitiveAccessAuditMapper auditMapper;
    private final BusinessNoGenerator numbers;
    private final SupplyChainDatabaseClock clock;

    @Transactional(transactionManager = "supplyChainTransactionManager", propagation = Propagation.REQUIRES_NEW,
            rollbackFor = Exception.class)
    public void recordIssuedRead(YangshipinCallContextHolder.Context context, ScenicTicketLifecycle.OrderView order) {
        auditMapper.insert(SensitiveAccessAuditDO.builder().auditNo(numbers.next(BusinessNoPrefixes.AUD))
                .accessType(SensitiveAccessAuditAccessType.ASSET_QUERY.name()).principalType("PROJECT_APPLICATION")
                .principalId(context.appId()).projectId(context.projectId()).appKeyVersion(context.keyVersion())
                .orderNo(order.orderNo()).resourceType("SCENIC_ORDER").resourceId(0L)
                .scopeCode("YANGSHIPIN_ORDER_INFO").resultStatus(SensitiveAccessAuditResultStatus.SUCCESS.getCode())
                .reasonCode(ProjectStandardAssetAuditReason.AUTHORIZED_QUERY.name()).traceId(org.slf4j.MDC.get("traceId") == null
                        ? order.orderNo() : org.slf4j.MDC.get("traceId")).accessedAt(clock.now()).build());
    }
}
