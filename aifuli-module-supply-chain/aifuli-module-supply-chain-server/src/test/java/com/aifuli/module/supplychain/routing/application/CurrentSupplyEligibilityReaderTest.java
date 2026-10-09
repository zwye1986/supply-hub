package com.aifuli.module.supplychain.routing.application;

import com.aifuli.module.supplychain.border.order.dal.mysql.SupplyChainOrderMapper;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.routing.dal.dataobject.*;
import com.aifuli.module.supplychain.routing.dal.mysql.*;
import com.aifuli.module.supplychain.routing.domain.RoutingType;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProductStatus;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.domain.ListingAvailability;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * reader 负向准入调用真实路由，持久化边界受控；不伪造 AVAILABLE。
 * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#51-reader-分步实现与失败关闭检查点。
 */
class CurrentSupplyEligibilityReaderTest {
    private static final Long BUYER = 1L, SKU = 2L, SPU = 3L, BRAND = 4L, CATEGORY = 5L;
    private static final Long BPD = 6L, PRICING = 7L, PRICE_VERSION = 8L, PROJECT = 9L;
    private static final short ACTIVE = 10, INACTIVE = 20;
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 9, 12, 0);

    @Test
    void absentPolicyProducesUnknownWithRealCurrentPricingBasisAndDatabaseTime() throws Exception {
        Fixture f = new Fixture();
        var result = f.evaluate();
        assertThat(result.availability()).isEqualTo(ListingAvailability.UNKNOWN);
        assertThat(result.reasonCode()).isEqualTo("NO_ACTIVE_POLICY");
        assertThat(result.evaluatedAt()).isEqualTo(NOW);
        assertThat(result.validUntil()).isEqualTo(NOW.plusSeconds(30));
        var basis = new ObjectMapper().readTree(result.basisJson());
        assertThat(basis.get("sourceBuyerPricingVersionId").asLong()).isEqualTo(PRICE_VERSION);
        assertThat(basis.get("projects").get(0).get("projectId").isNull()).isTrue();
        byte[] digest = result.basisDigest();
        assertThat(digest).hasSize(32);
        byte[] expected = digest.clone();
        digest[0] ^= 1;
        assertThat(result.basisDigest()).isEqualTo(expected);
    }

    @Test
    void draftWithoutRealPricingVersionCannotBecomeSupplyAvailable() {
        Fixture f = new Fixture();
        f.pricing.setCurrentVersionId(null);
        f.pricing.setPricingStatus("UNPRICED");
        assertThat(f.evaluate().reasonCode()).isEqualTo("UNPRICED");
        verifyNoInteractions(f.policies, f.priceVersions);
    }

    @Test
    void inactiveBuyerIsRejectedBeforeRouting() {
        Fixture f = new Fixture();
        f.buyer.setStatus(INACTIVE);
        var result = f.evaluate();
        assertThat(result.availability()).isEqualTo(ListingAvailability.UNAVAILABLE);
        assertThat(result.reasonCode()).isEqualTo("BUYER_NOT_ACTIVE");
        verifyNoInteractions(f.policies);
    }

    @Test
    void removedSelectionIsRejectedWithoutPromotingReadyPrice() {
        Fixture f = new Fixture();
        f.product.setStatus(BuyerProductStatus.REMOVED.getCode());
        assertThat(f.evaluate().reasonCode()).isEqualTo("BUYER_PRODUCT_NOT_ACTIVE");
        verifyNoInteractions(f.policies);
    }

    @Test
    void currentPricingReferenceMissingIsTechnicalFailureNotUnpriced() {
        Fixture f = new Fixture();
        when(f.priceVersions.selectById(PRICE_VERSION)).thenReturn(null);
        assertThatThrownBy(f::evaluate).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("pricing version");
    }

    @Test
    void pricingVersionOwnedByAnotherIdentityIsTechnicalFailure() {
        Fixture f = new Fixture();
        f.priceVersion.setPricingId(PRICING + 1);
        assertThatThrownBy(f::evaluate).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("pricing version");
    }

    @Test
    void missingBrandReferenceIsTechnicalFailureNotInactiveProduct() {
        Fixture f = new Fixture();
        when(f.brands.selectById(BRAND)).thenReturn(null);
        assertThatThrownBy(f::evaluate).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("brand");
    }

    @Test
    void duplicateActivePoliciesRemainTechnicalFailureInsteadOfUnknown() {
        Fixture f = new Fixture();
        var policy = SupplierRoutingPolicyDO.builder().id(11L).build();
        when(f.policies.selectActiveByType(RoutingType.STANDARD_PRODUCT.code()))
                .thenReturn(List.of(policy, policy));
        assertThatThrownBy(f::evaluate).isInstanceOf(IllegalStateException.class)
                .isNotInstanceOf(SupplyQualificationUnavailableException.class).hasMessageContaining("found 2");
    }

    @Test
    void availableProjectSelectionUsesItsActualProjectNotDefaultRoute() throws Exception {
        Fixture f = new Fixture();
        when(f.listings.selectAvailableByBuyerProductId(BPD)).thenReturn(List.of(
                ProjectListingDO.builder().id(10L).projectId(PROJECT).buyerProductId(BPD).status(ACTIVE).build()));
        when(f.projects.selectById(PROJECT)).thenReturn(BuyerProjectDO.builder()
                .id(PROJECT).buyerId(BUYER).projectCode("PRJ_READER").status(ACTIVE).build());
        var basis = new ObjectMapper().readTree(f.evaluate().basisJson());
        assertThat(basis.get("projects").get(0).get("projectId").asLong()).isEqualTo(PROJECT);
    }

    @Test
    void projectOwnedByAnotherBuyerIsTechnicalFailure() {
        Fixture f = new Fixture();
        when(f.listings.selectAvailableByBuyerProductId(BPD)).thenReturn(List.of(
                ProjectListingDO.builder().id(10L).projectId(PROJECT).buyerProductId(BPD).status(ACTIVE).build()));
        when(f.projects.selectById(PROJECT)).thenReturn(BuyerProjectDO.builder()
                .id(PROJECT).buyerId(BUYER + 1).status(ACTIVE).build());
        assertThatThrownBy(f::evaluate).isInstanceOf(IllegalStateException.class).hasMessageContaining("project");
    }

    private static final class Fixture {
        final BuyerMapper buyers = mock(BuyerMapper.class);
        final PlatformSkuMapper skus = mock(PlatformSkuMapper.class);
        final PlatformSpuMapper spus = mock(PlatformSpuMapper.class);
        final BrandMapper brands = mock(BrandMapper.class);
        final ProductCategoryMapper categories = mock(ProductCategoryMapper.class);
        final ProductTypeMapper types = mock(ProductTypeMapper.class);
        final BuyerProductMapper products = mock(BuyerProductMapper.class);
        final BuyerSkuPricingMapper prices = mock(BuyerSkuPricingMapper.class);
        final BuyerSkuPricingVersionMapper priceVersions = mock(BuyerSkuPricingVersionMapper.class);
        final ProjectListingMapper listings = mock(ProjectListingMapper.class);
        final BuyerProjectMapper projects = mock(BuyerProjectMapper.class);
        final SupplierRoutingPolicyMapper policies = mock(SupplierRoutingPolicyMapper.class);
        final SupplyChainDatabaseClock clock = mock(SupplyChainDatabaseClock.class);
        final BuyerDO buyer = BuyerDO.builder().id(BUYER).buyerCode("BYR_READER").status(ACTIVE).build();
        final BuyerProductDO product = BuyerProductDO.builder().id(BPD).buyerId(BUYER).platformSkuId(SKU)
                .buyerProductCode("BPD_READER").status(ACTIVE).version(1L).build();
        final BuyerSkuPricingDO pricing = BuyerSkuPricingDO.builder().id(PRICING).buyerProductId(BPD)
                .currentVersionId(PRICE_VERSION).pricingStatus("READY").version(1L).build();
        final BuyerSkuPricingVersionDO priceVersion = BuyerSkuPricingVersionDO.builder().id(PRICE_VERSION)
                .pricingId(PRICING).versionNo(1).pricingStatus("READY").distributionPriceCents(100L)
                .currency("CNY").build();
        final SupplierRoutingApplicationService routing = new SupplierRoutingApplicationService(policies,
                mock(SupplierRoutingPolicyVersionMapper.class), mock(StdRoutingRuleMapper.class),
                mock(StdRoutingRuleScopeMapper.class), mock(StdRoutingCandidateMapper.class), buyers, projects,
                skus, spus, mock(SupplierMapper.class), mock(SupplierOfferMapper.class),
                mock(SupplierOfferVersionMapper.class), mock(SupplierSkuDailyQuotaMapper.class),
                mock(SupplierDeliveryRegionMapper.class), mock(SupplyChainOrderMapper.class),
                mock(SupplierConnectorMapper.class), mock(SupplierConnectorVersionMapper.class),
                mock(InventorySourceMapper.class));

        Fixture() {
            when(clock.now()).thenReturn(NOW);
            when(buyers.selectById(BUYER)).thenReturn(buyer);
            when(skus.selectById(SKU)).thenReturn(PlatformSkuDO.builder().id(SKU).spuId(SPU)
                    .status(ACTIVE).version(1L).fulfillmentType("CARD_CODE_SECRET").build());
            when(spus.selectById(SPU)).thenReturn(PlatformSpuDO.builder().id(SPU).brandId(BRAND)
                    .primaryCategoryId(CATEGORY).productType("TYPE_READER").status(ACTIVE).version(1L).build());
            when(brands.selectById(BRAND)).thenReturn(BrandDO.builder().id(BRAND).status(ACTIVE).version(1L).build());
            when(categories.selectById(CATEGORY)).thenReturn(ProductCategoryDO.builder()
                    .id(CATEGORY).status(ACTIVE).version(1L).build());
            when(types.selectByCode("TYPE_READER")).thenReturn(ProductTypeDO.builder().id(12L)
                    .typeCode("TYPE_READER").status(ACTIVE).version(1L).build());
            when(products.selectByBuyerAndSku(BUYER, SKU)).thenReturn(product);
            when(prices.selectByBuyerProductId(BPD)).thenReturn(pricing);
            when(priceVersions.selectById(PRICE_VERSION)).thenReturn(priceVersion);
            when(listings.selectAvailableByBuyerProductId(BPD)).thenReturn(List.of());
            when(policies.selectActiveByType(RoutingType.STANDARD_PRODUCT.code())).thenReturn(List.of());
        }

        CurrentSupplyEligibilityReader.Evaluation evaluate() {
            return new CurrentSupplyEligibilityReader(buyers, skus, spus, brands, categories, types,
                    products, prices, priceVersions, listings, projects, routing, clock, new ObjectMapper())
                    .evaluate(BUYER, SKU);
        }
    }
}
