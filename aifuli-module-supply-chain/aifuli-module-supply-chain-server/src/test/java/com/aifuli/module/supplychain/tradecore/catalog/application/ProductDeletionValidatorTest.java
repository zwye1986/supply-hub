package com.aifuli.module.supplychain.tradecore.catalog.application;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProductDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProjectDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.ProjectListingDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProductMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProjectMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.ProjectListingMapper;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProductStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.ProjectListingStatus;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.BuyerListingDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BuyerListingMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 有效引用必须阻止删除并返回可定位信息；历史分销商品移除不豁免仍有效的项目商品。
 * 设计见 docs/superpowers/specs/2026-09-11-supply-chain-product-center-design.md#32-删除强校验规则4-表物理主键与关联路径检查。
 */
@ExtendWith(MockitoExtension.class)
class ProductDeletionValidatorTest {
    @Mock PlatformSkuMapper skuMapper;
    @Mock SupplierOfferMapper offerMapper;
    @Mock BuyerListingMapper listingMapper;
    @Mock BuyerProductMapper buyerProductMapper;
    @Mock ProjectListingMapper projectListingMapper;
    @Mock SupplierMapper supplierMapper;
    @Mock BuyerMapper buyerMapper;
    @Mock BuyerProjectMapper projectMapper;
    @InjectMocks ProductDeletionValidator validator;

    @BeforeEach
    void skuIdentity() {
        lenient().when(skuMapper.selectById(7L)).thenReturn(PlatformSkuDO.builder()
                .id(7L).skuCode("SKU_015_001").skuName("测试规格").build());
    }

    @Test
    void supplierReferenceReportsSkuSupplierAndOffer() {
        when(offerMapper.selectOne(any())).thenReturn(SupplierOfferDO.builder()
                .id(11L).supplierId(21L).offerCode("OFR_021_001").build());
        when(supplierMapper.selectById(21L)).thenReturn(SupplierDO.builder()
                .supplierCode("SUP_021").supplierName("关联供应商").status((short) 20).build());

        assertThatThrownBy(() -> validator.validateSku(7L))
                .isInstanceOfSatisfying(ServiceException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(PRODUCT_CANNOT_DELETE_HAS_SUPPLIER_OFFER.getCode());
                    assertThat(ex.getMessage()).contains("SKU_015_001", "测试规格",
                            "SUP_021", "关联供应商", "OFR_021_001", "禁止删除", "退役");
                });
    }

    @Test
    void buyerListingReportsDistributorAndListing() {
        when(listingMapper.selectOne(any())).thenReturn(BuyerListingDO.builder()
                .id(12L).buyerId(22L).listingNo("BL_022_001").build());
        givenBuyer();
        assertThatThrownBy(() -> validator.validateSku(7L))
                .isInstanceOfSatisfying(ServiceException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(PRODUCT_CANNOT_DELETE_HAS_BUYER_LISTING.getCode());
                    assertThat(ex.getMessage()).contains("SKU_015_001",
                            "BYR_022", "关联分销商", "BL_022_001", "禁止删除", "退役");
                });
    }

    @Test
    void activeBuyerProductReportsDistributorAndProduct() {
        when(buyerProductMapper.selectList(any())).thenReturn(List.of(buyerProduct(BuyerProductStatus.ACTIVE)));
        givenBuyer();
        assertThatThrownBy(() -> validator.validateSku(7L))
                .isInstanceOfSatisfying(ServiceException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(PRODUCT_CANNOT_DELETE_HAS_BUYER_PRODUCT.getCode());
                    assertThat(ex.getMessage()).contains("SKU_015_001",
                            "BYR_022", "关联分销商", "BPD_022_001", "禁止删除", "移除");
                });
    }

    @Test
    void removedBuyerProductStillBlocksWhenProjectListingIsAvailable() {
        when(buyerProductMapper.selectList(any())).thenReturn(List.of(buyerProduct(BuyerProductStatus.REMOVED)));
        when(projectListingMapper.selectOne(any())).thenReturn(ProjectListingDO.builder()
                .id(41L).projectId(51L).buyerProductId(31L).listingCode("PL_051_001")
                .status(ProjectListingStatus.AVAILABLE.getCode()).build());
        when(projectMapper.selectById(51L)).thenReturn(BuyerProjectDO.builder()
                .projectName("关联项目").projectCode("PRJ_051").buyerId(22L).build());

        assertThatThrownBy(() -> validator.validateSku(7L))
                .isInstanceOfSatisfying(ServiceException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(PRODUCT_CANNOT_DELETE_HAS_PROJECT_LISTING.getCode());
                    assertThat(ex.getMessage()).contains("SKU_015_001",
                            "PRJ_051", "关联项目", "PL_051_001", "禁止删除", "移除");
                });
    }

    @Test
    void missingSupplierProfileStillBlocksAndFallsBackToIds() {
        when(offerMapper.selectOne(any())).thenReturn(SupplierOfferDO.builder()
                .id(11L).supplierId(21L).build());
        assertThatThrownBy(() -> validator.validateSku(7L))
                .isInstanceOfSatisfying(ServiceException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(PRODUCT_CANNOT_DELETE_HAS_SUPPLIER_OFFER.getCode());
                    assertThat(ex.getMessage()).contains("档案缺失", "ID=21", "ID=11", "SKU_015_001");
                });
    }

    @Test
    void removedBuyerProductWithoutLiveProjectAllowsDeletion() {
        when(buyerProductMapper.selectList(any())).thenReturn(List.of(buyerProduct(BuyerProductStatus.REMOVED)));
        assertThatCode(() -> validator.validateSku(7L)).doesNotThrowAnyException();
    }

    @Test
    void spuDeletionReportsTheBlockingChildSku() {
        when(skuMapper.selectList(any())).thenReturn(List.of(PlatformSkuDO.builder().id(7L).build()));
        when(buyerProductMapper.selectList(any())).thenReturn(List.of(buyerProduct(BuyerProductStatus.ACTIVE)));
        givenBuyer();
        assertThatThrownBy(() -> validator.validateSpu(1L))
                .isInstanceOf(ServiceException.class).hasMessageContaining("SKU_015_001").hasMessageContaining("BPD_022_001");
    }

    private void givenBuyer() {
        when(buyerMapper.selectById(22L)).thenReturn(BuyerDO.builder()
                .buyerCode("BYR_022").buyerName("关联分销商").build());
    }

    private BuyerProductDO buyerProduct(BuyerProductStatus status) {
        return BuyerProductDO.builder().id(31L).platformSkuId(7L).buyerId(22L)
                .buyerProductCode("BPD_022_001").status(status.getCode()).build();
    }
}
