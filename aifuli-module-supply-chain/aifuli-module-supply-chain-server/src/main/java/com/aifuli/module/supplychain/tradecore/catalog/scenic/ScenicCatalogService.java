package com.aifuli.module.supplychain.tradecore.catalog.scenic;

import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProductDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.ProjectListingDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProductMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.ProjectListingMapper;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProductStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.ProjectListingStatus;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.ProjectListingVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectListingVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 央视频景区目录与首次锁票共用的可售来源：先按项目有效PLT裁剪SKU，再构建景区树。
 * 不把total当作剩余库存，不用展示文案计价。详细设计见
 * docs/superpowers/specs/2026-11-25-yangshipin-scenic-ticket-detailed-design.md#2-目录按场次票档落库按授权项目读取。
 */
@Service
@RequiredArgsConstructor
public class ScenicCatalogService {
    private static final short PUBLISHED = 10;

    private final ScenicSiteMapper siteMapper;
    private final ScenicProductMapper productMapper;
    private final ScenicSessionPriceMapper priceMapper;
    private final ProjectListingMapper projectListingMapper;
    private final ProjectListingVersionMapper projectListingVersionMapper;
    private final BuyerProductMapper buyerProductMapper;
    private final PlatformSkuMapper platformSkuMapper;

    @Transactional(transactionManager = "supplyChainTransactionManager", readOnly = true)
    public ScenicCatalog list(long projectId) {
        return build(authorizedPrices(projectId, null));
    }

    @Transactional(transactionManager = "supplyChainTransactionManager", readOnly = true)
    public ScenicCatalog.SaleablePrice requireSaleable(long projectId, ScenicTicketSaleRequest request) {
        var prices = authorizedPrices(projectId, request);
        if (prices.isEmpty()) {
            throw new ScenicTicketException(ScenicTicketFailure.INACCESSIBLE, "景区票档不可售");
        }
        return prices.getFirst();
    }

    private List<ScenicCatalog.SaleablePrice> authorizedPrices(long projectId, ScenicTicketSaleRequest request) {
        var leaves = priceMapper.selectList(new LambdaQueryWrapper<ScenicSessionPriceDO>()
                .eq(ScenicSessionPriceDO::getStatus, PUBLISHED)
                .orderByAsc(ScenicSessionPriceDO::getProductId)
                .orderByAsc(ScenicSessionPriceDO::getBusinessDate)
                .orderByAsc(ScenicSessionPriceDO::getStartTime)
                .orderByAsc(ScenicSessionPriceDO::getSessionCode)
                .orderByAsc(ScenicSessionPriceDO::getPriceCode));
        if (leaves.isEmpty()) return List.of();
        var productIds = leaves.stream().map(ScenicSessionPriceDO::getProductId).collect(java.util.stream.Collectors.toSet());
        var products = productMapper.selectList(new LambdaQueryWrapper<ScenicProductDO>()
                        .in(ScenicProductDO::getId, productIds).eq(ScenicProductDO::getStatus, PUBLISHED))
                .stream().collect(Collectors.toMap(ScenicProductDO::getId, Function.identity()));
        var siteIds = products.values().stream().map(ScenicProductDO::getSiteId).collect(java.util.stream.Collectors.toSet());
        var sites = siteMapper.selectList(new LambdaQueryWrapper<ScenicSiteDO>()
                        .in(ScenicSiteDO::getId, siteIds).eq(ScenicSiteDO::getStatus, PUBLISHED))
                .stream().collect(Collectors.toMap(ScenicSiteDO::getId, Function.identity()));
        Map<Long, Long> settlementPrices = loadAuthorizedSettlementPrices(projectId);
        var result = new ArrayList<ScenicCatalog.SaleablePrice>();
        for (ScenicSessionPriceDO leaf : leaves) {
            ScenicProductDO product = products.get(leaf.getProductId());
            ScenicSiteDO site = product == null ? null : sites.get(product.getSiteId());
            Long settlementPrice = settlementPrices.get(leaf.getPlatformSkuId());
            if (site == null || settlementPrice == null) continue;
            if (request != null && (!site.getScenicCode().equals(request.scenicCode())
                    || !product.getRepertoireCode().equals(request.repertoireCode())
                    || !leaf.getSessionCode().equals(request.sessionCode())
                    || !leaf.getPriceCode().equals(request.priceCode()))) continue;
            result.add(new ScenicCatalog.SaleablePrice(site, product, leaf, settlementPrice));
        }
        return List.copyOf(result);
    }

    private Map<Long, Long> loadAuthorizedSettlementPrices(long projectId) {
        List<ProjectListingDO> listings = projectListingMapper.selectList(new LambdaQueryWrapper<ProjectListingDO>()
                .eq(ProjectListingDO::getProjectId, projectId)
                .eq(ProjectListingDO::getStatus, ProjectListingStatus.AVAILABLE.getCode())
                .isNotNull(ProjectListingDO::getCurrentVersionId));
        if (listings.isEmpty()) return Map.of();
        var buyerProductIds = listings.stream().map(ProjectListingDO::getBuyerProductId).toList();
        Map<Long, BuyerProductDO> buyerProducts = buyerProductMapper.selectList(
                        new LambdaQueryWrapper<BuyerProductDO>().in(BuyerProductDO::getId, buyerProductIds)
                                .eq(BuyerProductDO::getStatus, BuyerProductStatus.ACTIVE.getCode()))
                .stream().collect(Collectors.toMap(BuyerProductDO::getId, Function.identity()));
        var skuIds = buyerProducts.values().stream().map(BuyerProductDO::getPlatformSkuId).toList();
        Map<Long, PlatformSkuDO> skus = platformSkuMapper.selectList(new LambdaQueryWrapper<PlatformSkuDO>()
                        .in(PlatformSkuDO::getId, skuIds).eq(PlatformSkuDO::getStatus, CatalogEntityStatus.ACTIVE.getCode()))
                .stream().collect(Collectors.toMap(PlatformSkuDO::getId, Function.identity()));
        var versionIds = listings.stream().map(ProjectListingDO::getCurrentVersionId).toList();
        Map<Long, ProjectListingVersionDO> versions = projectListingVersionMapper.selectList(
                        new LambdaQueryWrapper<ProjectListingVersionDO>().in(ProjectListingVersionDO::getId, versionIds))
                .stream().collect(Collectors.toMap(ProjectListingVersionDO::getId, Function.identity()));
        Map<Long, Long> result = new HashMap<>();
        for (ProjectListingDO listing : listings) {
            BuyerProductDO buyerProduct = buyerProducts.get(listing.getBuyerProductId());
            ProjectListingVersionDO version = versions.get(listing.getCurrentVersionId());
            if (buyerProduct == null || version == null || !Objects.equals(version.getListingId(), listing.getId())
                    || !skus.containsKey(buyerProduct.getPlatformSkuId())) continue;
            // 同一稳定SKU的多条有效项目关系必须给出同一结算价，避免按数据库偶然顺序选价。
            Long previous = result.putIfAbsent(buyerProduct.getPlatformSkuId(), version.getBuyerSettlementUnitPrice());
            if (previous != null && !previous.equals(version.getBuyerSettlementUnitPrice())) {
                throw new ScenicTicketException(ScenicTicketFailure.INACCESSIBLE, "项目SKU结算价不唯一");
            }
        }
        return result;
    }

    private ScenicCatalog build(List<ScenicCatalog.SaleablePrice> prices) {
        Map<Long, ScenicSiteDO> sites = prices.stream().map(ScenicCatalog.SaleablePrice::site)
                .collect(Collectors.toMap(ScenicSiteDO::getId, Function.identity(), (a, b) -> a));
        Map<Long, ScenicProductDO> products = prices.stream().map(ScenicCatalog.SaleablePrice::product)
                .collect(Collectors.toMap(ScenicProductDO::getId, Function.identity(), (a, b) -> a));
        Map<Long, Map<Long, Map<LocalDate, Map<String, List<ScenicSessionPriceDO>>>>> grouped = new LinkedHashMap<>();
        for (ScenicCatalog.SaleablePrice item : prices) {
            grouped.computeIfAbsent(item.site().getId(), key -> new LinkedHashMap<>())
                    .computeIfAbsent(item.product().getId(), key -> new LinkedHashMap<>())
                    .computeIfAbsent(item.price().getBusinessDate(), key -> new LinkedHashMap<>())
                    .computeIfAbsent(item.price().getSessionCode(), key -> new ArrayList<>()).add(item.price());
        }
        List<ScenicCatalog.Site> result = new ArrayList<>();
        sites.values().stream().sorted(Comparator.comparing(ScenicSiteDO::getScenicCode)).forEach(site -> {
            List<ScenicCatalog.Product> repertoire = new ArrayList<>();
            products.values().stream().filter(p -> p.getSiteId().equals(site.getId()))
                    .sorted(Comparator.comparing(ScenicProductDO::getRepertoireCode)).forEach(product -> {
                        List<ScenicCatalog.DateSessions> dates = new ArrayList<>();
                        var byProduct = grouped.getOrDefault(site.getId(), Map.of()).getOrDefault(product.getId(), Map.of());
                        byProduct.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(dateEntry -> {
                            List<ScenicCatalog.Session> sessions = new ArrayList<>();
                            dateEntry.getValue().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(sessionEntry -> {
                                List<ScenicSessionPriceDO> leaves = sessionEntry.getValue();
                                ScenicSessionPriceDO first = leaves.getFirst();
                                for (ScenicSessionPriceDO leaf : leaves) requireSameSession(first, leaf);
                                leaves.sort(Comparator.comparing(ScenicSessionPriceDO::getPriceCode));
                                sessions.add(new ScenicCatalog.Session(first.getSessionCode(), first.getSessionName(),
                                        first.getDramaRemark(), first.getStartTime(), first.getEndTime(),
                                        leaves.stream().map(p -> new ScenicCatalog.Price(p.getPriceCode(), p.getPriceName(),
                                                p.getUnitPriceCents(), p.getTotal())).toList()));
                            });
                            sessions.sort(Comparator.comparing(ScenicCatalog.Session::startTime)
                                    .thenComparing(ScenicCatalog.Session::sessionCode));
                            dates.add(new ScenicCatalog.DateSessions(dateEntry.getKey(), List.copyOf(sessions)));
                        });
                        repertoire.add(new ScenicCatalog.Product(product.getRepertoireCode(), product.getName(),
                                product.getImage(), product.getRepertoireDesc(), product.getRepertoireNotice(),
                                product.getUseMode(), product.getTicketMode(), product.getStartTime(), product.getEndTime(),
                                List.copyOf(dates)));
                    });
            result.add(new ScenicCatalog.Site(site.getScenicCode(), site.getName(), site.getImage(), site.getCityId(),
                    site.getCityName(), site.getCityAddress(), site.getProjectDesc(), site.getTicketNotice(),
                    site.getPriceMin(), site.getPriceInfo(), site.getStartTime(), site.getEndTime(), List.copyOf(repertoire)));
        });
        return new ScenicCatalog(List.copyOf(result));
    }

    private static void requireSameSession(ScenicSessionPriceDO expected, ScenicSessionPriceDO actual) {
        if (!expected.getBusinessDate().equals(actual.getBusinessDate())
                || !expected.getSessionName().equals(actual.getSessionName())
                || !expected.getDramaRemark().equals(actual.getDramaRemark())
                || !expected.getStartTime().equals(actual.getStartTime())
                || !expected.getEndTime().equals(actual.getEndTime())) {
            throw new IllegalStateException("同一场次的票档元数据不一致");
        }
    }
}
