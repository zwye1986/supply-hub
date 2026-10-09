package com.aifuli.module.supplychain.routing.application;

import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.routing.domain.RoutingInput;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProductStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProjectStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerStatus;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.catalog.domain.ListingAvailability;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.PricingStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 当前本地供给的独立只读视图；不加入目录写事务的旧 RR、不取行锁、不调用供应商。
 * <p>当前检查点只交付主体／真实价格／项目和 typed 路由缺条件，正向供给仍失败关闭，
 * 不可用于声称 AUTO 已可发布。设计见
 * docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#51-reader-分步实现与失败关闭检查点。</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CurrentSupplyEligibilityReader {
    private static final String TRANSACTION_MANAGER = "supplyChainTransactionManager";
    private static final String CURRENCY_CNY = "CNY";
    private static final long STANDARD_QUANTITY = 1L;
    private static final long MAX_EVALUATION_INTERVAL_SECONDS = 30L;

    private final BuyerMapper buyers;
    private final PlatformSkuMapper skus;
    private final PlatformSpuMapper spus;
    private final BrandMapper brands;
    private final ProductCategoryMapper categories;
    private final ProductTypeMapper types;
    private final BuyerProductMapper products;
    private final BuyerSkuPricingMapper prices;
    private final BuyerSkuPricingVersionMapper priceVersions;
    private final ProjectListingMapper listings;
    private final BuyerProjectMapper projects;
    private final SupplierRoutingApplicationService routing;
    private final SupplyChainDatabaseClock clock;
    private final ObjectMapper json;

    /**
     * 每次经独立 Spring 代理建立新 RR，basis 只保留真实引用，不包含凭据／供应商配置。
     * 仅捕获封闭业务缺条件，完整性错误向上抛出，不能把损坏降级为 UNKNOWN。
     * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#51-reader-分步实现与失败关闭检查点。
     */
    @Transactional(transactionManager = TRANSACTION_MANAGER, propagation = Propagation.REQUIRES_NEW,
            readOnly = true, isolation = Isolation.REPEATABLE_READ, rollbackFor = Exception.class)
    public Evaluation evaluate(Long buyerId, Long platformSkuId) {
        log.debug("当前供给新视图评估 buyerId={} platformSkuId={}", buyerId, platformSkuId);
        if (buyerId == null || platformSkuId == null) {
            throw new IllegalArgumentException("Supply evaluation buyer and SKU are required");
        }
        LocalDateTime now = clock.now();
        ObjectNode basis = json.createObjectNode().put("buyerId", buyerId).put("platformSkuId", platformSkuId);
        BuyerDO buyer = buyers.selectById(buyerId);
        PlatformSkuDO sku = skus.selectById(platformSkuId);
        if (buyer == null || sku == null) {
            throw new IllegalArgumentException("Supply evaluation buyer or SKU does not exist");
        }
        basis.put("buyerVersion", buyer.getVersion()).put("skuVersion", sku.getVersion());
        if (!active(buyer.getStatus(), BuyerStatus.ACTIVE.getCode())) {
            return result(ListingAvailability.UNAVAILABLE, Reason.BUYER_NOT_ACTIVE, basis, now);
        }
        PlatformSpuDO spu = requireReference(spus.selectById(sku.getSpuId()), "SPU");
        BrandDO brand = requireReference(brands.selectById(spu.getBrandId()), "brand");
        ProductCategoryDO category = requireReference(categories.selectById(spu.getPrimaryCategoryId()), "category");
        ProductTypeDO type = requireReference(types.selectByCode(spu.getProductType()), "product type");
        basis.put("spuId", spu.getId()).put("spuVersion", spu.getVersion())
                .put("brandId", brand.getId()).put("brandVersion", brand.getVersion())
                .put("categoryId", category.getId()).put("categoryVersion", category.getVersion())
                .put("productTypeId", type.getId()).put("productTypeVersion", type.getVersion());
        if (!active(sku.getStatus(), CatalogEntityStatus.ACTIVE.getCode())
                || !active(spu.getStatus(), CatalogEntityStatus.ACTIVE.getCode())
                || !active(brand.getStatus(), CatalogEntityStatus.ACTIVE.getCode())
                || !active(category.getStatus(), CatalogEntityStatus.ACTIVE.getCode())
                || !active(type.getStatus(), CatalogEntityStatus.ACTIVE.getCode())) {
            return result(ListingAvailability.UNAVAILABLE, Reason.PRODUCT_NOT_ACTIVE, basis, now);
        }
        BuyerProductDO product = products.selectByBuyerAndSku(buyerId, platformSkuId);
        if (product == null) return result(ListingAvailability.UNAVAILABLE, Reason.NO_BUYER_PRODUCT, basis, now);
        if (!Objects.equals(product.getBuyerId(), buyerId) || !Objects.equals(product.getPlatformSkuId(), platformSkuId)) {
            throw new IllegalStateException("Buyer product references another buyer or SKU");
        }
        basis.put("buyerProductId", product.getId()).put("buyerProductVersion", product.getVersion());
        if (!active(product.getStatus(), BuyerProductStatus.ACTIVE.getCode())) {
            return result(ListingAvailability.UNAVAILABLE, Reason.BUYER_PRODUCT_NOT_ACTIVE, basis, now);
        }
        BuyerSkuPricingDO price = prices.selectByBuyerProductId(product.getId());
        if (price == null) return result(ListingAvailability.UNAVAILABLE, Reason.UNPRICED, basis, now);
        if (!Objects.equals(price.getBuyerProductId(), product.getId())) {
            throw new IllegalStateException("Buyer pricing identity references another buyer product");
        }
        basis.put("buyerPricingId", price.getId()).put("buyerPricingVersion", price.getVersion());
        if (price.getCurrentVersionId() == null) {
            return result(ListingAvailability.UNAVAILABLE, Reason.UNPRICED, basis, now);
        }
        BuyerSkuPricingVersionDO source = requireReference(priceVersions.selectById(price.getCurrentVersionId()),
                "pricing version");
        if (!Objects.equals(source.getPricingId(), price.getId())) {
            throw new IllegalStateException("Current pricing version references another pricing identity");
        }
        basis.put("sourceBuyerPricingVersionId", source.getId());
        if (!PricingStatus.READY.name().equals(price.getPricingStatus())
                || !PricingStatus.READY.name().equals(source.getPricingStatus())) {
            return result(ListingAvailability.UNAVAILABLE, Reason.PRICING_NOT_READY, basis, now);
        }
        if (source.getDistributionPriceCents() == null || source.getDistributionPriceCents() < 0
                || !CURRENCY_CNY.equals(source.getCurrency())) {
            throw new IllegalStateException("READY pricing version has invalid amount or currency");
        }
        List<BuyerProjectDO> activeProjects = new ArrayList<>();
        for (ProjectListingDO listing : listings.selectAvailableByBuyerProductId(product.getId())) {
            if (!Objects.equals(listing.getBuyerProductId(), product.getId())) {
                throw new IllegalStateException("Available project listing references another buyer product");
            }
            BuyerProjectDO project = requireReference(projects.selectById(listing.getProjectId()), "project");
            if (!Objects.equals(project.getBuyerId(), buyerId)) {
                throw new IllegalStateException("Available project references another buyer");
            }
            if (active(project.getStatus(), BuyerProjectStatus.ACTIVE.getCode())) activeProjects.add(project);
        }
        activeProjects.sort(Comparator.comparing(BuyerProjectDO::getId));
        var projectBasis = basis.putArray("projects");
        List<Long> projectIds = activeProjects.isEmpty() ? java.util.Collections.singletonList(null)
                : activeProjects.stream().map(BuyerProjectDO::getId).distinct().toList();
        String firstReason = null;
        for (Long projectId : projectIds) {
            ObjectNode entry = projectBasis.addObject();
            if (projectId == null) entry.putNull("projectId"); else entry.put("projectId", projectId);
            try {
                routing.route(new RoutingInput(buyerId, projectId, platformSkuId, sku.getFulfillmentType(),
                        STANDARD_QUANTITY, now, Map.of()));
                // TODO 正向供货完整性、执行器／冻结身份和最小有效边界未完成，不得伪装AVAILABLE。
                // docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#51-reader-分步实现与失败关闭检查点
                // docs/superpowers/plans/2026-10-08-bc-01-automatic-catalog-publication.md#5-task-2真实供给读取与商业发布规则
                throw new UnsupportedOperationException("Current supply positive qualification is not implemented");
            } catch (SupplyQualificationUnavailableException absence) {
                entry.put("reasonCode", absence.reason().name());
                if (firstReason == null) firstReason = absence.reason().name();
            }
        }
        return result(ListingAvailability.UNKNOWN, firstReason, basis, now);
    }

    private static boolean active(Short status, short expected) { return status != null && status == expected; }

    private static <T> T requireReference(T value, String name) {
        if (value == null) throw new IllegalStateException("Current supply references missing " + name);
        return value;
    }

    private Evaluation result(ListingAvailability availability, Reason reason, ObjectNode basis, LocalDateTime now) {
        return result(availability, reason.name(), basis, now);
    }

    private Evaluation result(ListingAvailability availability, String reason, ObjectNode basis, LocalDateTime now) {
        basis.put("availability", availability.name()).put("reasonCode", reason);
        String encoded = basis.toString();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(encoded.getBytes(StandardCharsets.UTF_8));
            return new Evaluation(availability, reason, digest, encoded, now, now.plusSeconds(MAX_EVALUATION_INTERVAL_SECONDS));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable for supply basis", failure);
        }
    }

    private enum Reason {
        BUYER_NOT_ACTIVE, PRODUCT_NOT_ACTIVE, NO_BUYER_PRODUCT, BUYER_PRODUCT_NOT_ACTIVE, UNPRICED, PRICING_NOT_READY
    }

    /** 不包含DAL的不可变评估快照；摘要不可被调用者变更。设计见上方§5.1。 */
    public record Evaluation(ListingAvailability availability, String reasonCode, byte[] basisDigest,
                             String basisJson, LocalDateTime evaluatedAt, LocalDateTime validUntil) {
        public Evaluation { basisDigest = Arrays.copyOf(basisDigest, basisDigest.length); }
        @Override public byte[] basisDigest() { return Arrays.copyOf(basisDigest, basisDigest.length); }
    }
}
