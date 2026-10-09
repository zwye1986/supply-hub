package com.aifuli.module.supplychain.routing.application;

import com.aifuli.module.supplychain.border.order.dal.mysql.SupplyChainOrderMapper;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.border.fulfillment.domain.OperationExecutorPort;
import com.aifuli.module.supplychain.supplieradapter.metadata.*;
import com.aifuli.module.supplychain.routing.dal.dataobject.*;
import com.aifuli.module.supplychain.routing.dal.mysql.*;
import com.aifuli.module.supplychain.routing.domain.RoutingType;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProductStatus;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.domain.ListingAvailability;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.*;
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

    @Test
    void missingCurrentOfferVersionIsTechnicalFailureEvenWhenRouteFiltersItOut() {
        Fixture f = new Fixture();
        f.publishedSupply();
        when(f.offerVersions.selectById(21L)).thenReturn(null);
        supplyFailure(f, "offer version");
    }

    @Test
    void currentOfferVersionOwnedByAnotherOfferIsTechnicalFailure() {
        Fixture f = new Fixture();
        f.publishedSupply();
        f.offerVersion.setOfferId(99L);
        supplyFailure(f, "offer version ownership");
    }

    @Test
    void publishedIdentityWithoutExecutionVersionRemainsUnconfiguredNotDamaged() {
        Fixture f = new Fixture();
        f.publishedSupply();
        f.offer.setCurrentVersionId(null);
        // 真实Mapper排除无版本的合法身份供货价；不拿它冒充已配置履约。
        when(f.offers.selectPublishedBySupplierAndSku(19L, SKU)).thenReturn(List.of());
        assertThatThrownBy(f::evaluate).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void missingConnectorVersionIsTechnicalFailureNotNoEffectiveOffer() {
        Fixture f = new Fixture();
        f.publishedSupply();
        when(f.connectorVersions.selectById(22L)).thenReturn(null);
        supplyFailure(f, "connector version");
    }

    @Test
    void missingConnectorIdentityIsTechnicalFailure() {
        Fixture f = new Fixture();
        f.publishedSupply();
        when(f.connectors.selectById(23L)).thenReturn(null);
        supplyFailure(f, "connector identity");
    }

    @Test
    void connectorOwnedByAnotherSupplierIsTechnicalFailure() {
        Fixture f = new Fixture();
        f.publishedSupply();
        f.connector.setSupplierId(99L);
        supplyFailure(f, "connector ownership");
    }

    @Test
    void missingNewCurrentConnectorVersionIsTechnicalFailureNotNormalReplacement() {
        Fixture f = new Fixture();
        f.publishedSupply();
        f.connector.setCurrentVersionId(99L);
        supplyFailure(f, "current connector version");
    }

    @Test
    void newCurrentConnectorVersionOwnedByAnotherConnectorIsTechnicalFailure() {
        Fixture f = new Fixture();
        f.publishedSupply();
        f.connector.setCurrentVersionId(99L);
        when(f.connectorVersions.selectById(99L)).thenReturn(SupplierConnectorVersionDO.builder()
                .id(99L).connectorId(100L).status(ACTIVE).build());
        supplyFailure(f, "current connector version ownership");
    }

    @Test
    void realConnectorReplacementIsNotTechnicalDamageAndStillFailsClosed() {
        Fixture f = new Fixture();
        f.publishedSupply();
        f.connector.setCurrentVersionId(99L);
        when(f.connectorVersions.selectById(99L)).thenReturn(SupplierConnectorVersionDO.builder()
                .id(99L).connectorId(23L).status(ACTIVE).build());
        assertThatThrownBy(f::evaluate).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void missingInventorySourceIsTechnicalFailure() {
        Fixture f = new Fixture();
        f.publishedSupply();
        when(f.inventory.selectById(24L)).thenReturn(null);
        supplyFailure(f, "inventory source");
    }

    @Test
    void inventoryOwnedByAnotherSkuIsTechnicalFailure() {
        Fixture f = new Fixture();
        f.publishedSupply();
        f.inventorySource.setPlatformSkuId(99L);
        supplyFailure(f, "inventory ownership");
    }

    @Test
    void offerOwnedByAnotherSkuCannotPassFromFilteredMapperResult() {
        Fixture f = new Fixture();
        f.publishedSupply();
        f.offer.setPlatformSkuId(99L);
        supplyFailure(f, "offer ownership");
    }

    @Test
    void duplicateEffectiveOffersRemainTechnicalFailureInsteadOfUnavailable() {
        Fixture f = new Fixture();
        f.publishedSupply();
        var second = SupplierOfferDO.builder().id(25L).supplierId(19L).platformSkuId(SKU)
                .status(ACTIVE).currentVersionId(26L).build();
        var version = SupplierOfferVersionDO.builder().id(26L).offerId(25L).versionNo(1)
                .connectorVersionId(22L).inventorySourceId(24L).supplierSettlementUnitPrice(50L)
                .currency("CNY").minQuantity(1L).maxQuantity(1L).quantityStep(1L).validFrom(NOW.minusMinutes(1)).build();
        when(f.offers.selectPublishedBySupplierAndSku(19L, SKU)).thenReturn(List.of(f.offer, second));
        when(f.offerVersions.selectById(26L)).thenReturn(version);
        supplyFailure(f, "duplicate effective offers");
    }

    @Test
    void negativePublishedSupplyPriceIsTechnicalFailure() {
        Fixture f = new Fixture();
        f.publishedSupply();
        f.offerVersion.setSupplierSettlementUnitPrice(-1L);
        supplyFailure(f, "offer commercial terms");
    }

    @Test
    void invalidPublishedQuantityRangeIsTechnicalFailure() {
        Fixture f = new Fixture();
        f.publishedSupply();
        f.offerVersion.setMinQuantity(2L);
        supplyFailure(f, "offer commercial terms");
    }

    @Test
    void inactiveSupplierDoesNotHideMissingOfferVersion() {
        Fixture f = new Fixture();
        f.publishedSupply();
        f.supplier.setStatus(INACTIVE);
        when(f.offerVersions.selectById(21L)).thenReturn(null);
        supplyFailure(f, "offer version");
    }

    @Test
    void completeSupplyStillFailsClosedUntilRemainingPositiveChecksAreImplemented() {
        Fixture f = new Fixture();
        f.publishedSupply();
        assertThatThrownBy(f::evaluate).isInstanceOf(UnsupportedOperationException.class)
                .hasMessage("Current supply positive qualification is not implemented");
    }

    @Test
    void expiredOfferIsNotMisclassifiedAsDamagedReference() {
        Fixture f = new Fixture();
        f.publishedSupply();
        f.offerVersion.setValidTo(NOW);
        assertThatThrownBy(f::evaluate).isInstanceOf(UnsupportedOperationException.class);
    }

    private static void supplyFailure(Fixture f, String message) {
        assertThatThrownBy(f::evaluate).isInstanceOf(IllegalStateException.class)
                .isNotInstanceOf(SupplyQualificationUnavailableException.class).hasMessageContaining(message);
    }

    @Test
    void damagedConnectorJsonIsTechnicalFailureWithOriginalCause() {
        Fixture f = new Fixture(); f.publishedSupply();
        f.connectorVersion.setAdapterConfigJson("{");
        assertThatThrownBy(f::evaluate).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("connector config").hasCauseInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
    }

    @Test
    void duplicateConfigKeysCannotDisappearDuringParsing() {
        Fixture f = new Fixture(); f.publishedSupply();
        f.offerVersion.setFulfillmentConfigJson("{\"x\":1,\"x\":2}");
        supplyFailure(f, "fulfillment config");
    }

    @Test
    void trailingJsonContentCannotBeIgnored() {
        Fixture f = new Fixture(); f.publishedSupply();
        f.connectorVersion.setAdapterConfigJson("{} {}");
        supplyFailure(f, "connector config");
    }

    @Test
    void damagedExecutionProfileRemainsTechnicalFailureEvenForInactiveSupplier() {
        Fixture f = new Fixture(); f.publishedSupply(); f.supplier.setStatus(INACTIVE);
        f.offerVersion.setCompletionMode("OTHER");
        supplyFailure(f, "execution profile");
    }

    @Test
    void replayWithoutReplayableResultIsDamagedPublishedProfile() {
        Fixture f = new Fixture(); f.publishedSupply();
        f.offerVersion.setUnknownResultPolicy("REPLAY_SAME_KEY");
        supplyFailure(f, "execution profile");
    }

    @Test
    void capabilityRowOwnedByAnotherVersionIsTechnicalFailure() {
        Fixture f = new Fixture(); f.publishedSupply();
        f.capabilityRows.getFirst().setConnectorVersionId(99L);
        supplyFailure(f, "capability ownership");
    }

    @Test
    void duplicateCapabilityRowsAreNotSilentlyCollapsed() {
        Fixture f = new Fixture(); f.publishedSupply();
        when(f.capabilities.selectByConnectorVersionId(22L)).thenReturn(List.of(f.capabilityRows.getFirst(), f.capabilityRows.getFirst()));
        supplyFailure(f, "duplicate capability");
    }

    @Test
    void disabledRequiredQueryCapabilityCannotQualifyExecution() {
        Fixture f = new Fixture(); f.publishedSupply();
        f.capabilityRows.stream().filter(row -> row.getCapabilityCode().equals("QUERY_ORDER"))
                .forEach(row -> row.setEnabled((short) 0));
        assertThat(f.evaluate().reasonCode()).isEqualTo("EXECUTION_CAPABILITY_NOT_READY");
        verifyNoInteractions(f.executor);
    }

    @Test
    void frozenPrimaryCapabilityMustMatchRealSku() {
        Fixture f = new Fixture(); f.publishedSupply(); f.offerVersion.setPrimaryCapabilityCode("CREATE_RECHARGE");
        assertThat(f.evaluate().availability()).isEqualTo(ListingAvailability.UNAVAILABLE);
        verifyNoInteractions(f.executor);
    }

    @Test
    void missingHuashengMetadataReturnsUnknownWithoutRegisteringProductionImplementation() {
        Fixture f = new Fixture(); f.publishedSupply(); f.connector.setAdapterType("HUA_SHENG");
        var result = f.evaluate();
        assertThat(result.availability()).isEqualTo(ListingAvailability.UNKNOWN);
        assertThat(result.reasonCode()).isEqualTo("ADAPTER_METADATA_NOT_READY");
        verifyNoInteractions(f.executor);
        assertThat(result.basisJson()).doesNotContain("secret", "credential", "test-merchant", "https:");
    }

    @Test
    void missingExecutorReturnsUnknownAndNeverExecutesSupplier() {
        Fixture f = new Fixture(); f.publishedSupply(); when(f.executor.supports(QnmGameOrderV1Metadata.TYPE)).thenReturn(false);
        var result = f.evaluate();
        assertThat(result.reasonCode()).isEqualTo("OPERATION_EXECUTOR_NOT_READY");
        assertThat(result.availability()).isEqualTo(ListingAvailability.UNKNOWN);
        verify(f.executor).supports(QnmGameOrderV1Metadata.TYPE); verifyNoMoreInteractions(f.executor);
    }

    @Test
    void registeredMetadataStillEnforcesOfferSchemaAndVersion() {
        Fixture f = new Fixture(); f.publishedSupply(); f.offerVersion.setFulfillmentConfigSchemaVersion(2);
        assertThatThrownBy(f::evaluate).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Schema version");
    }

    @Test
    void executorSupportsFailureIsNotDowngradedToUnknown() {
        Fixture f = new Fixture(); f.publishedSupply();
        var failure = new IllegalStateException("test registration fault");
        when(f.executor.supports(QnmGameOrderV1Metadata.TYPE)).thenThrow(failure);
        assertThatThrownBy(f::evaluate).isSameAs(failure);
    }

    @Test
    void unknownCapabilityAndNonBooleanEnabledFlagAreTechnicalDamage() {
        Fixture f = new Fixture(); f.publishedSupply();
        f.capabilityRows.getFirst().setCapabilityCode("OTHER");
        supplyFailure(f, "capability code");
        Fixture other = new Fixture(); other.publishedSupply();
        other.capabilityRows.getFirst().setEnabled((short) 2);
        supplyFailure(other, "enabled flag");
    }

    @Test
    void blankFrozenExternalSkuIsTechnicalDamageRatherThanExecutableSupply() {
        Fixture f = new Fixture(); f.publishedSupply(); f.offerVersion.setExternalSkuCode(" ");
        supplyFailure(f, "external SKU");
    }

    @Test
    void missingCallbackCapabilityIsUnavailableAndSkipsExecutorProbe() {
        Fixture f = new Fixture(); f.publishedSupply();
        f.capabilityRows.stream().filter(row -> row.getCapabilityCode().equals("RECEIVE_CALLBACK"))
                .forEach(row -> row.setEnabled((short) 0));
        assertThat(f.evaluate().reasonCode()).isEqualTo("EXECUTION_CAPABILITY_NOT_READY");
        verifyNoInteractions(f.executor);
    }

    @Test
    void bothUnavailableProjectsKeepIndependentReasonsWithoutFallingBackToDefault() throws Exception {
        Fixture f = new Fixture(); f.publishedSupply();
        when(f.executor.supports(QnmGameOrderV1Metadata.TYPE)).thenReturn(false);
        when(f.listings.selectAvailableByBuyerProductId(BPD)).thenReturn(List.of(
                ProjectListingDO.builder().projectId(PROJECT).buyerProductId(BPD).build(),
                ProjectListingDO.builder().projectId(PROJECT + 1).buyerProductId(BPD).build()));
        for (long id : List.of(PROJECT, PROJECT + 1)) {
            when(f.projects.selectById(id)).thenReturn(BuyerProjectDO.builder().id(id).buyerId(BUYER)
                    .status(ACTIVE).projectCode("PRJ_" + id).build());
        }
        var result = f.evaluate();
        var entries = new ObjectMapper().readTree(result.basisJson()).get("projects");
        assertThat(entries.size()).isEqualTo(2);
        assertThat(entries.get(0).get("projectId").asLong()).isEqualTo(PROJECT);
        assertThat(entries.get(1).get("projectId").asLong()).isEqualTo(PROJECT + 1);
        assertThat(entries.get(0).get("reasonCode").asText()).isEqualTo("OPERATION_EXECUTOR_NOT_READY");
        assertThat(entries.get(1).get("reasonCode").asText()).isEqualTo("OPERATION_EXECUTOR_NOT_READY");
        assertThat(result.availability()).isEqualTo(ListingAvailability.UNKNOWN);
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
        final SupplierRoutingPolicyVersionMapper policyVersions = mock(SupplierRoutingPolicyVersionMapper.class);
        final StdRoutingRuleMapper rules = mock(StdRoutingRuleMapper.class);
        final SupplierMapper suppliers = mock(SupplierMapper.class);
        final SupplierOfferMapper offers = mock(SupplierOfferMapper.class);
        final SupplierOfferVersionMapper offerVersions = mock(SupplierOfferVersionMapper.class);
        final SupplierConnectorMapper connectors = mock(SupplierConnectorMapper.class);
        final SupplierConnectorVersionMapper connectorVersions = mock(SupplierConnectorVersionMapper.class);
        final InventorySourceMapper inventory = mock(InventorySourceMapper.class);
        final SupplierConnectorCapabilityMapper capabilities = mock(SupplierConnectorCapabilityMapper.class);
        final OperationExecutorPort executor = mock(OperationExecutorPort.class);
        final List<SupplierConnectorCapabilityDO> capabilityRows = new QnmGameOrderV1Metadata().capabilities().stream()
                .map(capability -> SupplierConnectorCapabilityDO.builder().connectorVersionId(22L)
                        .capabilityCode(capability.name()).enabled((short) 1).build()).toList();
        final SupplierConnectorVersionDO connectorVersion = SupplierConnectorVersionDO.builder()
                .id(22L).connectorId(23L).status(ACTIVE).adapterConfigSchemaVersion(1).adapterConfigJson("{}")
                .extraConfig("{}").baseUrl("https://api.qinameng.com").merchantAccount("test-merchant")
                .connectTimeoutMs(3000).readTimeoutMs(10000).credentialSlotId(30L).build();
        final SupplierDO supplier = SupplierDO.builder().id(19L).supplierCode("SUP_READER")
                .supplierName("reader供货").status(ACTIVE).build();
        final SupplierOfferDO offer = SupplierOfferDO.builder().id(20L).supplierId(19L).platformSkuId(SKU)
                .currentVersionId(21L).status(ACTIVE).stabilityScore(80).timelinessScore(80).build();
        final SupplierOfferVersionDO offerVersion = SupplierOfferVersionDO.builder().id(21L).offerId(20L)
                .versionNo(1).connectorVersionId(22L).inventorySourceId(24L).supplierSettlementUnitPrice(50L)
                .currency("CNY").minQuantity(1L).maxQuantity(1L).quantityStep(1L).validFrom(NOW.minusMinutes(1))
                .externalSkuCode("READER-1").primaryCapabilityCode("ISSUE_ASSET").completionMode("QUERY_OR_CALLBACK")
                .createIdempotencyMode("DEDUP_ONLY").unknownResultPolicy("QUERY_ORDER")
                .partialDeliveryMode("FORBIDDEN").resultMultiplicity("SINGLE")
                .fulfillmentConfigSchemaVersion(1).fulfillmentConfigJson("{}").build();
        final SupplierConnectorDO connector = SupplierConnectorDO.builder().id(23L).supplierId(19L)
                .currentVersionId(22L).adapterType(QnmGameOrderV1Metadata.TYPE).status(ACTIVE).build();
        final InventorySourceDO inventorySource = InventorySourceDO.builder().id(24L).supplierId(19L)
                .platformSkuId(SKU).sourceType("REMOTE_ON_DEMAND").status(ACTIVE).build();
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
                policyVersions, rules,
                mock(StdRoutingRuleScopeMapper.class), mock(StdRoutingCandidateMapper.class), buyers, projects,
                skus, spus, suppliers, offers,
                offerVersions, mock(SupplierSkuDailyQuotaMapper.class),
                mock(SupplierDeliveryRegionMapper.class), mock(SupplyChainOrderMapper.class),
                connectors, connectorVersions, inventory);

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

        /** 只控制Mapper，正向快照由真实route构造；不stub reader或路由决策。 */
        void publishedSupply() {
            when(policies.selectActiveByType(RoutingType.STANDARD_PRODUCT.code()))
                    .thenReturn(List.of(SupplierRoutingPolicyDO.builder().id(15L).build()));
            when(policyVersions.selectEffective(15L, NOW)).thenReturn(List.of(SupplierRoutingPolicyVersionDO.builder()
                    .id(16L).policyId(15L).versionNo(1).configDigest(new byte[32]).build()));
            when(rules.selectByPolicyVersionId(16L)).thenReturn(List.of(StdRoutingRuleDO.builder().id(17L)
                    .policyVersionId(16L).ruleCode("RULE_READER").routeMode("FIXED").primarySupplierId(19L)
                    .distributorMode("ALL").projectMode("ALL").productTypeMode("ALL").supplierMode("ALL")
                    .status(ACTIVE).strategyPriority1("STABLE").strategyPriority2("PRICE")
                    .strategyPriority3("COMPOSITE").build()));
            when(suppliers.selectById(19L)).thenReturn(supplier);
            when(offers.selectPublishedBySupplierAndSku(19L, SKU)).thenReturn(List.of(offer));
            when(offerVersions.selectById(21L)).thenReturn(offerVersion);
            when(connectorVersions.selectById(22L)).thenReturn(connectorVersion);
            when(capabilities.selectByConnectorVersionId(22L)).thenReturn(capabilityRows);
            when(executor.supports(QnmGameOrderV1Metadata.TYPE)).thenReturn(true);
            when(connectors.selectById(23L)).thenReturn(connector);
            when(inventory.selectById(24L)).thenReturn(inventorySource);
        }

        CurrentSupplyEligibilityReader.Evaluation evaluate() {
            return new CurrentSupplyEligibilityReader(buyers, skus, spus, brands, categories, types,
                    products, prices, priceVersions, listings, projects, routing,
                    offers, offerVersions, connectors, connectorVersions, inventory, capabilities,
                    new AdapterMetadataRegistry(List.of(new QnmGameOrderV1Metadata())),
                    new ClosedJsonSchemaValidator(new ObjectMapper()), executor, clock, new ObjectMapper())
                    .evaluate(BUYER, SKU);
        }
    }
}
