package com.aifuli.module.supplychain.tradecore.catalog.application;

import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.catalog.domain.SkuUnshelveReason;
import com.aifuli.module.supplychain.tradecore.catalog.domain.UnshelveMode;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierOfferEligibilityService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierLifecycleTransactions;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * 供给变更对SKU销售意图的唯一联动：全批先锁SKU，再写供给，最后重读商业事实并重算价格。
 * 不锁其它供应商；正常供给恢复不得覆盖INACTIVE及人工意图。商业解析器不依赖本服务，避免循环。
 * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#8-事务并发与所有权。
 */
@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(transactionManager = "supplyChainTransactionManager", propagation = Propagation.MANDATORY,
        rollbackFor = Exception.class)
public class ProductSupplyShelfService {
    private final PlatformSkuMapper skuMapper;
    private final SupplierOfferEligibilityService eligibilityService;
    private final SupplyChainDatabaseClock clock;

    /** 调用者持供应商锁后、任何子对象锁及定价根锁之前，先按升序锁完整批次。 */
    public void lockSkus(Collection<Long> skuIds) {
        SupplierLifecycleTransactions.requireReadCommitted();
        for (Long id : sorted(skuIds)) {
            if (skuMapper.selectByIdForUpdate(id) == null) throw new IllegalStateException("Supply SKU is missing: " + id);
        }
    }

    /**
     * 仅商业保存允许草稿首次上架；退出只将ACTIVE且无正常供给的SKU系统下架。
     * 已下架状态永不自动恢复；依赖重算由外层在所有SKU处理后触发，不在此反向取得定价锁。
     * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#4-sku-状态迁移与供给联动。
     */
    public void reconcileSkus(Collection<Long> skuIds, boolean allowDraftActivation, Long operatorId) {
        SupplierLifecycleTransactions.requireReadCommitted();
        var now = clock.now();
        for (Long id : sorted(skuIds)) {
            PlatformSkuDO sku = skuMapper.selectByIdForUpdate(id);
            if (sku == null) throw new IllegalStateException("Supply SKU is missing: " + id);
            boolean normal = eligibilityService.hasNormalSupply(id, now);
            Short target = null;
            if (Objects.equals(sku.getStatus(), CatalogEntityStatus.DRAFT.getCode()) && allowDraftActivation && normal) {
                target = CatalogEntityStatus.ACTIVE.getCode();
            } else if (Objects.equals(sku.getStatus(), CatalogEntityStatus.ACTIVE.getCode()) && !normal) {
                target = CatalogEntityStatus.INACTIVE.getCode();
            }
            if (target == null) continue;
            boolean inactive = target == CatalogEntityStatus.INACTIVE.getCode();
            var update = new LambdaUpdateWrapper<PlatformSkuDO>().eq(PlatformSkuDO::getId, id)
                    .eq(PlatformSkuDO::getStatus, sku.getStatus())
                    .set(PlatformSkuDO::getStatus, target)
                    .set(PlatformSkuDO::getUnshelveMode, inactive ? UnshelveMode.SYSTEM_UNSHELVE.getCode() : null)
                    .set(PlatformSkuDO::getUnshelveReason, inactive ? SkuUnshelveReason.NO_NORMAL_SUPPLIER.name() : null)
                    .set(PlatformSkuDO::getUpdatedBy, operatorId).set(PlatformSkuDO::getUpdatedAt, now)
                    .set(PlatformSkuDO::getVersion, Math.addExact(sku.getVersion(), 1L));
            if (skuMapper.update(null, update) != 1) throw new IllegalStateException("Supply shelf update lost current SKU");
            Short from = sku.getStatus();
            Short to = target;
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCommit() {
                        log.info("[skuSupplyShelf][供给联动SKU状态已提交] skuId={}, fromStatus={}, toStatus={}, operatorId={}", id, from, to, operatorId);
                    }
                });
            }
        }
    }

    private static List<Long> sorted(Collection<Long> ids) {
        return ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().sorted().toList();
    }
}
