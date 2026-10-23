package com.aifuli.module.supplychain.tradecore.catalog.application;

import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProductDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProjectDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.ProjectListingDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProjectMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProductMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.ProjectListingMapper;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProductStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.ProjectListingStatus;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.BuyerListingDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BuyerListingMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.BuyerListingStatus;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;

import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.PRODUCT_CANNOT_DELETE_HAS_BUYER_LISTING;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.PRODUCT_CANNOT_DELETE_HAS_BUYER_PRODUCT;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.PRODUCT_CANNOT_DELETE_HAS_PROJECT_LISTING;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.PRODUCT_CANNOT_DELETE_HAS_SUPPLIER_OFFER;

/**
 * 平台商品删除引用校验器。项目商品必须通过该 SKU 的全部 BuyerProduct 查找，不能按 BuyerProduct 状态过滤。
 * 设计见 {@code docs/superpowers/specs/2026-09-11-supply-chain-product-center-design.md#32-删除强校验规则4-表物理主键与关联路径检查}。
 */
@Component
@RequiredArgsConstructor
public class ProductDeletionValidator {

    private final PlatformSkuMapper skuMapper;
    private final SupplierOfferMapper offerMapper;
    private final BuyerListingMapper buyerListingMapper;
    private final BuyerProductMapper buyerProductMapper;
    private final ProjectListingMapper projectListingMapper;
    private final SupplierMapper supplierMapper;
    private final BuyerMapper buyerMapper;
    private final BuyerProjectMapper projectMapper;

    public void validateSpu(Long spuId) {
        for (PlatformSkuDO sku : skuMapper.selectList(new LambdaQueryWrapper<PlatformSkuDO>()
                .eq(PlatformSkuDO::getSpuId, spuId).orderByAsc(PlatformSkuDO::getId))) {
            validateSku(sku.getId());
        }
    }

    /**
     * 按既有优先级返回一条可定位的有效引用；档案缺失只影响展示，不解除删除保护。
     * 关联方状态不参与豁免，项目引用须沿全部历史分销商品查询。
     * 设计见 docs/superpowers/specs/2026-09-11-supply-chain-product-center-design.md#32-删除强校验规则4-表物理主键与关联路径检查。
     */
    public void validateSku(Long skuId) {
        SupplierOfferDO offer = offerMapper.selectOne(new LambdaQueryWrapper<SupplierOfferDO>()
                .eq(SupplierOfferDO::getPlatformSkuId, skuId)
                .ne(SupplierOfferDO::getStatus, OfferStatus.RETIRED.getCode())
                .orderByAsc(SupplierOfferDO::getId).last("LIMIT 1"));
        if (offer != null) {
            SupplierDO supplier = supplierMapper.selectById(offer.getSupplierId());
            throw exception(PRODUCT_CANNOT_DELETE_HAS_SUPPLIER_OFFER, skuIdentity(skuId),
                    name(supplier == null ? null : supplier.getSupplierName()),
                    code(supplier == null ? null : supplier.getSupplierCode(), offer.getSupplierId()),
                    code(offer.getOfferCode(), offer.getId()));
        }
        BuyerListingDO listing = buyerListingMapper.selectOne(new LambdaQueryWrapper<BuyerListingDO>()
                .eq(BuyerListingDO::getPlatformSkuId, skuId)
                .ne(BuyerListingDO::getStatus, BuyerListingStatus.RETIRED.getCode())
                .orderByAsc(BuyerListingDO::getId).last("LIMIT 1"));
        if (listing != null) {
            BuyerDO buyer = buyerMapper.selectById(listing.getBuyerId());
            throw exception(PRODUCT_CANNOT_DELETE_HAS_BUYER_LISTING, skuIdentity(skuId),
                    name(buyer == null ? null : buyer.getBuyerName()),
                    code(buyer == null ? null : buyer.getBuyerCode(), listing.getBuyerId()),
                    code(listing.getListingNo(), listing.getId()));
        }

        List<BuyerProductDO> allBuyerProducts = buyerProductMapper.selectList(
                new LambdaQueryWrapper<BuyerProductDO>().eq(BuyerProductDO::getPlatformSkuId, skuId)
                        .orderByAsc(BuyerProductDO::getId));
        List<Long> allBuyerProductIds = allBuyerProducts.stream().map(BuyerProductDO::getId).toList();
        if (!allBuyerProductIds.isEmpty()) {
            ProjectListingDO projectListing = projectListingMapper.selectOne(new LambdaQueryWrapper<ProjectListingDO>()
                    .in(ProjectListingDO::getBuyerProductId, allBuyerProductIds)
                    .eq(ProjectListingDO::getStatus, ProjectListingStatus.AVAILABLE.getCode())
                    .orderByAsc(ProjectListingDO::getId).last("LIMIT 1"));
            if (projectListing != null) {
                BuyerProjectDO project = projectMapper.selectById(projectListing.getProjectId());
                throw exception(PRODUCT_CANNOT_DELETE_HAS_PROJECT_LISTING, skuIdentity(skuId),
                        name(project == null ? null : project.getProjectName()),
                        code(project == null ? null : project.getProjectCode(), projectListing.getProjectId()),
                        code(projectListing.getListingCode(), projectListing.getId()));
            }
        }
        BuyerProductDO activeBuyerProduct = allBuyerProducts.stream()
                .filter(product -> product.getStatus() != null && product.getStatus() == BuyerProductStatus.ACTIVE.getCode())
                .findFirst().orElse(null);
        if (activeBuyerProduct != null) {
            BuyerDO buyer = buyerMapper.selectById(activeBuyerProduct.getBuyerId());
            throw exception(PRODUCT_CANNOT_DELETE_HAS_BUYER_PRODUCT, skuIdentity(skuId),
                    name(buyer == null ? null : buyer.getBuyerName()),
                    code(buyer == null ? null : buyer.getBuyerCode(), activeBuyerProduct.getBuyerId()),
                    code(activeBuyerProduct.getBuyerProductCode(), activeBuyerProduct.getId()));
        }
    }

    /** 仅命中阻塞时读取 SKU 展示信息，历史残缺数据仍保留可定位主键。 */
    private String skuIdentity(Long skuId) {
        PlatformSkuDO sku = skuMapper.selectById(skuId);
        return "「" + name(sku == null ? null : sku.getSkuName()) + "」（"
                + code(sku == null ? null : sku.getSkuCode(), skuId) + "）";
    }

    private static String name(String value) {
        return StringUtils.hasText(value) ? value : "档案缺失";
    }

    private static String code(String value, Long id) {
        return StringUtils.hasText(value) ? value : "ID=" + id;
    }
}
