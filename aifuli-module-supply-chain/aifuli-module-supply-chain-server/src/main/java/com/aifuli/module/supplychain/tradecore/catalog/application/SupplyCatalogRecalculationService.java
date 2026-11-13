package com.aifuli.module.supplychain.tradecore.catalog.application;

import com.aifuli.module.supplychain.infrastructure.outbox.OutboxDispatchHandler;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.BuyerListingDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BuyerListingMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.BuyerListingManagementMode;
import com.aifuli.module.supplychain.tradecore.catalog.domain.BuyerListingStatus;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericBatchPricingService;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.PricingDependencyChangedEvent;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 两类历史LOCAL目标的事务外消费编排：当前供给重算定价，再逐目录提交刷新；不外呼、不改商业报价。
 * 配置按版本直接读库，没有连接器本地缓存可清；保留旧目标名并执行真实重算，不能空确认事件。
 * 见 docs/superpowers/specs/2026-11-12-supply-materialization-recovery-design.md#3-两个-local-目标的真实消费。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SupplyCatalogRecalculationService {
    private static final String CONFIG_TARGET = "supplier-config-cache-invalidation";
    private static final String AVAILABILITY_TARGET = "supply-availability-recalculation";
    /** 单次普通读最多取100个目录ID，沿用后台目录扫描的批量口径。 */
    private static final int CATALOG_PAGE_SIZE = 100;

    private final SupplierConnectorMapper connectors;
    private final SupplierOfferMapper offers;
    private final BuyerListingMapper listings;
    private final GenericBatchPricingService pricing;
    private final BuyerSelectionCatalogRefreshService refresh;

    @Bean
    OutboxDispatchHandler supplierConfigurationRecalculationHandler() {
        return new Handler(CONFIG_TARGET, this);
    }

    @Bean
    OutboxDispatchHandler supplyAvailabilityRecalculationHandler() {
        return new Handler(AVAILABILITY_TARGET, this);
    }

    /**
     * 重读当前聚合，不信任迟到载荷里的旧版本。每项代理独立提交，失败上抛由Outbox重试；
     * 已完成部分依靠价格依赖和目录摘要幂等收敛，不把部分成功记为投递成功。
     */
    public void dispatch(OutboxEventDO event) {
        var previous = MDC.getCopyOfContextMap();
        long started = System.nanoTime();
        try {
            MDC.clear();
            MDC.put("traceId", UUID.randomUUID().toString().replace("-", ""));
            MDC.put("executionId", UUID.randomUUID().toString());
            MDC.put("eventId", event.getEventId());
            if (event.getTraceId() != null && !event.getTraceId().isBlank()) {
                MDC.put("originTraceId", event.getTraceId());
            }
            List<Long> skuIds;
            switch (event.getAggregateType()) {
                case "SUPPLIER_CONNECTOR" -> {
                    var connector = connectors.selectByNo(event.getAggregateId());
                    if (connector == null) throw new IllegalStateException("供给事件引用的连接器不存在");
                    skuIds = offers.selectPublishedBySupplier(connector.getSupplierId()).stream()
                            .map(offer -> offer.getPlatformSkuId()).distinct().sorted().toList();
                }
                case "SUPPLIER_OFFER" -> {
                    var offer = offers.selectByNo(event.getAggregateId());
                    if (offer == null) throw new IllegalStateException("供给事件引用的报价不存在");
                    skuIds = List.of(offer.getPlatformSkuId());
                }
                case "ROUTING_POLICY" -> {
                    refreshCatalogs(null);
                    skuIds = List.of();
                }
                default -> throw new IllegalArgumentException("不支持的供给事件聚合类型");
            }
            for (Long skuId : skuIds) {
                pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(skuId));
                refreshCatalogs(skuId);
            }
            log.info("[recalculateSupplyCatalog][供给目录重算完成] eventId={}, aggregateType={}, aggregateId={}, elapsedMs={}",
                    event.getEventId(), event.getAggregateType(), event.getAggregateId(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        } finally {
            if (previous == null) MDC.clear();
            else MDC.setContextMap(previous);
        }
    }

    /** 本次冻结最大ID防止新增目录导致无界遍历；MANUAL/RETIRED不写，暂停目录由原刷新规则保护。 */
    private void refreshCatalogs(Long skuId) {
        Long upperId = listings.selectMaxAutoSweepableId();
        if (upperId == null) return;
        Long cursor = null;
        while (true) {
            var page = listings.selectList(new LambdaQueryWrapper<BuyerListingDO>()
                    .select(BuyerListingDO::getId)
                    .eq(BuyerListingDO::getManagementMode, BuyerListingManagementMode.AUTO_SELECTION.name())
                    .ne(BuyerListingDO::getStatus, BuyerListingStatus.RETIRED.getCode())
                    .eq(skuId != null, BuyerListingDO::getPlatformSkuId, skuId)
                    .gt(cursor != null, BuyerListingDO::getId, cursor)
                    .le(BuyerListingDO::getId, upperId)
                    .orderByAsc(BuyerListingDO::getId)
                    .last("LIMIT " + CATALOG_PAGE_SIZE));
            if (page.isEmpty()) return;
            for (var listing : page) {
                refresh.refresh(listing.getId(), BuyerSelectionCatalogRefreshService.Trigger.SWEEP, null);
                cursor = listing.getId();
            }
            if (cursor >= upperId) return;
        }
    }

    /** 同一编排注册两个已有目标，不复制消费逻辑或引入额外框架层。 */
    private record Handler(String targetName, SupplyCatalogRecalculationService service) implements OutboxDispatchHandler {
        @Override public void dispatch(OutboxEventDO event) { service.dispatch(event); }
    }
}
