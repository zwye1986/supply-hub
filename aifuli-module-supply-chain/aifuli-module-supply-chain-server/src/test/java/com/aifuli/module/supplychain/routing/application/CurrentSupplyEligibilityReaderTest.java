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
        assertThatCode(() -> assertThat(f.evaluate().reasonCode()).isEqualTo("NO_EFFECTIVE_OFFER"))
                .doesNotThrowAnyException();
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
        assertThatCode(() -> assertThat(f.evaluate().availability()).isEqualTo(ListingAvailability.UNAVAILABLE))
                .doesNotThrowAnyException();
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
    void completeSupplyIsAvailableWithRealFrozenBasisAndBoundedValidity() {
        Fixture f = new Fixture();
        f.publishedSupply();
        assertThatCode(() -> {
            var result = f.evaluate();
            assertThat(result.availability()).isEqualTo(ListingAvailability.AVAILABLE);
            assertThat(result.reasonCode()).isEqualTo("SUPPLY_CONFIRMED");
            assertThat(result.validUntil()).isEqualTo(NOW.plusSeconds(30));
            assertThat(result.basisJson()).contains("policyVersionId", "offerVersionId", "connectorVersionId")
                    .doesNotContain("PRIVATE_REFERENCE", "credential", "test-merchant", "https:");
        }).doesNotThrowAnyException();
    }

    @Test
    void expiredOfferIsNotMisclassifiedAsDamagedReference() {
        Fixture f = new Fixture();
        f.publishedSupply();
        f.offerVersion.setValidTo(NOW);
        assertThatCode(() -> {
            assertThat(f.evaluate().availability()).isEqualTo(ListingAvailability.UNAVAILABLE);
            assertThat(f.evaluate().reasonCode()).isEqualTo("NO_EFFECTIVE_OFFER");
        }).doesNotThrowAnyException();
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

    @Test
    void missingCredentialSlotIsTechnicalFailureNotUnknown() {
        Fixture f = new Fixture(); f.publishedSupply();
        when(f.slots.selectById(30L)).thenReturn(null);
        supplyFailure(f, "credential slot");
    }

    @Test
    void inactiveCredentialSlotIsUnavailableWithoutExecuting() {
        Fixture f = new Fixture(); f.publishedSupply(); f.slot.setStatus(INACTIVE);
        assertThatCode(() -> {
            var result = f.evaluate();
            assertThat(result.availability()).isEqualTo(ListingAvailability.UNAVAILABLE);
            assertThat(result.reasonCode()).isEqualTo("CREDENTIAL_NOT_READY");
            assertThat(result.basisJson()).doesNotContain("PRIVATE_REFERENCE", "credential", "test-merchant");
        }).doesNotThrowAnyException();
        verify(f.executor, never()).execute(any());
    }

    @Test
    void exclusiveCredentialReferencesAreRequiredEvenForInactiveSupplier() {
        Fixture f = new Fixture(); f.publishedSupply(); f.supplier.setStatus(INACTIVE);
        f.connectorVersion.setCredentialSetId(40L);
        supplyFailure(f, "credential binding");
    }

    @Test
    void credentialSetOwnershipAndFrozenItemReferencesMustBeReal() {
        Fixture f = new Fixture(); f.publishedSupply(); f.setBinding();
        f.credentialSet.setSupplierId(99L);
        supplyFailure(f, "credential set ownership");
        Fixture missing = new Fixture(); missing.publishedSupply(); missing.setBinding();
        when(missing.items.selectById(41L)).thenReturn(null);
        supplyFailure(missing, "credential item");
    }

    @Test
    void frozenCredentialSnapshotRejectsUnknownFieldsDuplicateKeysAndNumericStrings() {
        for (String snapshot : List.of(
                "[{\"itemId\":41,\"itemKey\":\"secretKey\",\"providerType\":\"ENV\",\"activeSecretVersion\":1,\"secretRef\":\"hidden\"}]",
                "[{\"itemId\":41,\"itemId\":42,\"itemKey\":\"secretKey\",\"providerType\":\"ENV\",\"activeSecretVersion\":1}]",
                "[{\"itemId\":\"41\",\"itemKey\":\"secretKey\",\"providerType\":\"ENV\",\"activeSecretVersion\":1}]",
                "[] {}", "{}", "[]")) {
            Fixture f = new Fixture(); f.publishedSupply(); f.setBinding();
            f.connectorVersion.setCredentialItemSnapshot(snapshot);
            supplyFailure(f, "credential snapshot");
        }
    }

    @Test
    void credentialProviderAndVersionDriftAreStaleNotTechnicalDamage() {
        for (boolean provider : List.of(true, false)) {
            Fixture f = new Fixture(); f.publishedSupply(); f.setBinding();
            if (provider) f.item.setProviderType("ENVELOPE"); else f.item.setActiveSecretVersion(2);
            assertThatCode(() -> {
                var result = f.evaluate();
                assertThat(result.availability()).isEqualTo(ListingAvailability.UNAVAILABLE);
                assertThat(result.reasonCode()).isEqualTo("CREDENTIAL_IDENTITY_STALE");
            }).doesNotThrowAnyException();
        }
    }

    @Test
    void inactiveCredentialItemIsUnavailableAndForeignItemIsTechnicalDamage() {
        Fixture f = new Fixture(); f.publishedSupply(); f.setBinding(); f.item.setStatus(INACTIVE);
        assertThatCode(() -> assertThat(f.evaluate().reasonCode()).isEqualTo("CREDENTIAL_NOT_READY"))
                .doesNotThrowAnyException();
        Fixture other = new Fixture(); other.publishedSupply(); other.setBinding(); other.item.setCredentialSetId(99L);
        supplyFailure(other, "credential item ownership");
    }

    @Test
    void offerIdentityDriftRequiresRepublicationOfFrozenExecutionIdentity() {
        for (int field = 0; field < 4; field++) {
            Fixture f = new Fixture(); f.publishedSupply();
            switch (field) {
                case 0 -> f.offer.setExternalSkuCode("CHANGED");
                case 1 -> f.offer.setDraftUnitPrice(51L);
                case 2 -> f.offer.setDraftMinQuantity(2L);
                case 3 -> f.offer.setDraftMaxQuantity(2L);
            }
            assertThatCode(() -> {
                var result = f.evaluate();
                assertThat(result.reasonCode()).isEqualTo("EXECUTION_IDENTITY_STALE");
                assertThat(result.availability()).isEqualTo(ListingAvailability.UNAVAILABLE);
            }).doesNotThrowAnyException();
        }
    }

    @Test
    void offerAndPolicyFutureBoundariesTruncateMaximumInterval() {
        Fixture offer = new Fixture(); offer.publishedSupply(); offer.offerVersion.setValidTo(NOW.plusSeconds(7));
        assertThatCode(() -> assertThat(offer.evaluate().validUntil()).isEqualTo(NOW.plusSeconds(7)))
                .doesNotThrowAnyException();
        Fixture policy = new Fixture(); policy.publishedSupply(); policy.policyVersion.setValidTo(NOW.plusSeconds(4));
        assertThatCode(() -> assertThat(policy.evaluate().validUntil()).isEqualTo(NOW.plusSeconds(4)))
                .doesNotThrowAnyException();
    }

    @Test
    void futureOfferAndPolicyActivationBoundNegativeAndPositiveResults() {
        Fixture offer = new Fixture(); offer.publishedSupply(); offer.offerVersion.setValidFrom(NOW.plusSeconds(9));
        assertThatCode(() -> {
            var result = offer.evaluate();
            assertThat(result.availability()).isEqualTo(ListingAvailability.UNAVAILABLE);
            assertThat(result.validUntil()).isEqualTo(NOW.plusSeconds(9));
        }).doesNotThrowAnyException();
        Fixture policy = new Fixture(); policy.publishedSupply();
        var future = SupplierRoutingPolicyVersionDO.builder().id(99L).policyId(15L).status(ACTIVE)
                .validFrom(NOW.plusSeconds(3)).build();
        when(policy.policyVersions.selectPublished(15L)).thenReturn(List.of(policy.policyVersion, future));
        assertThatCode(() -> assertThat(policy.evaluate().validUntil()).isEqualTo(NOW.plusSeconds(3)))
                .doesNotThrowAnyException();
    }

    @Test
    void nextNaturalDayBoundsQuotaEvenWhenThirtySecondsCrossMidnight() {
        Fixture f = new Fixture(); f.publishedSupply();
        var late = NOW.toLocalDate().atTime(23, 59, 55);
        when(f.clock.now()).thenReturn(late);
        when(f.policyVersions.selectEffective(15L, late)).thenReturn(List.of(f.policyVersion));
        assertThatCode(() -> assertThat(f.evaluate().validUntil()).isEqualTo(late.toLocalDate().plusDays(1).atStartOfDay()))
                .doesNotThrowAnyException();
    }

    @Test
    void optionalUnknownPreferredCandidateCannotBeReplacedByLowerConfirmedCandidate() {
        Fixture f = new Fixture(); f.publishedSupply(); f.twoCandidates("OPTIONAL");
        assertThatCode(() -> {
            var result = f.evaluate();
            assertThat(result.availability()).isEqualTo(ListingAvailability.UNKNOWN);
            assertThat(result.reasonCode()).isEqualTo("SELECTED_SUPPLY_UNKNOWN");
            assertThat(result.basisJson()).contains("\"selectedSupplierId\":19");
        }).doesNotThrowAnyException();
    }

    @Test
    void requiredMissingFactsRemainUnknownWithoutPromotingEligibility() {
        Fixture f = new Fixture(); f.publishedSupply(); f.twoCandidates("REQUIRED");
        when(f.candidates.selectByRuleId(17L)).thenReturn(List.of(f.firstCandidate));
        assertThatCode(() -> {
            var result = f.evaluate();
            assertThat(result.availability()).isEqualTo(ListingAvailability.UNKNOWN);
            assertThat(result.reasonCode()).isEqualTo("INVENTORY_FACT_REQUIRED");
            assertThat(result.basisJson()).contains("\"eligible\":false", "INVENTORY_FACT_REQUIRED");
        }).doesNotThrowAnyException();
    }

    @Test
    void stalePreferredExecutionCannotFallBackToLowerConfirmedCandidate() {
        Fixture f = new Fixture(); f.publishedSupply(); f.twoCandidates("UNSUPPORTED");
        f.offer.setExternalSkuCode("CHANGED");
        assertThatCode(() -> {
            var result = f.evaluate();
            assertThat(result.availability()).isEqualTo(ListingAvailability.UNAVAILABLE);
            assertThat(result.reasonCode()).isEqualTo("EXECUTION_IDENTITY_STALE");
        }).doesNotThrowAnyException();
    }

    @Test
    void corruptedPublishedPolicyBoundaryCannotBeIgnored() {
        Fixture f = new Fixture(); f.publishedSupply(); f.policyVersion.setValidTo(f.policyVersion.getValidFrom());
        supplyFailure(f, "policy validity");
    }

    @Test
    void malformedCredentialIdentityRowsAndFrozenDuplicateIdentitiesAreTechnicalFailures() {
        Fixture foreign = new Fixture(); foreign.publishedSupply(); foreign.setBinding();
        foreign.item.setCredentialSetId(99L); supplyFailure(foreign, "credential item ownership");
        Fixture duplicate = new Fixture(); duplicate.publishedSupply(); duplicate.setBinding();
        String frozen = duplicate.connectorVersion.getCredentialItemSnapshot();
        duplicate.connectorVersion.setCredentialItemSnapshot(frozen.substring(0, frozen.length() - 1)
                + "," + frozen.substring(1));
        supplyFailure(duplicate, "credential snapshot");
        Fixture invalid = new Fixture(); invalid.publishedSupply(); invalid.setBinding();
        invalid.item.setActiveSecretVersion(0); supplyFailure(invalid, "credential item identity");
        Fixture state = new Fixture(); state.publishedSupply(); state.slot.setStatus((short) 30);
        supplyFailure(state, "credential status");
    }

    @Test
    void validCredentialSetContinuesToConfirmedSupplyWithoutProjectingSnapshot() {
        Fixture f = new Fixture(); f.publishedSupply(); f.setBinding();
        var result = f.evaluate();
        assertThat(result.availability()).isEqualTo(ListingAvailability.AVAILABLE);
        assertThat(result.basisJson()).doesNotContain("secretKey", "providerType", "activeSecretVersion", "PRIVATE_REFERENCE");
        verify(f.sets, never()).selectByIdForUpdate(any());
        verify(f.items, never()).selectListBySetIdForUpdate(any());
        verify(f.executor, never()).execute(any());
    }

    @Test
    void knownStructuralRejectionDoesNotBecomeUnknownBecauseItAlsoLacksRequiredFacts() {
        Fixture f = new Fixture(); f.publishedSupply(); f.twoCandidates("REQUIRED");
        when(f.candidates.selectByRuleId(17L)).thenReturn(List.of(f.firstCandidate));
        f.supplier.setStatus(INACTIVE);
        var result = f.evaluate();
        assertThat(result.availability()).isEqualTo(ListingAvailability.UNAVAILABLE);
        assertThat(result.reasonCode()).isEqualTo("SUPPLIER_NOT_ACTIVE");
        assertThat(result.basisJson()).contains("INVENTORY_FACT_REQUIRED", "SUPPLIER_NOT_ACTIVE");
    }

    @Test
    void futurePublishedPolicyBoundsTypedNoEffectiveVersionResult() {
        Fixture f = new Fixture(); f.publishedSupply();
        f.policyVersion.setValidFrom(NOW.plusSeconds(2));
        when(f.policyVersions.selectEffective(15L, NOW)).thenReturn(List.of());
        var result = f.evaluate();
        assertThat(result.availability()).isEqualTo(ListingAvailability.UNKNOWN);
        assertThat(result.reasonCode()).isEqualTo("NO_EFFECTIVE_POLICY_VERSION");
        assertThat(result.validUntil()).isEqualTo(NOW.plusSeconds(2));
    }

    @Test
    void lowerCandidateFutureValidityConservativelyBoundsPreferredResult() {
        Fixture f = new Fixture(); f.publishedSupply(); f.twoCandidates("UNSUPPORTED");
        f.offerVersions.selectById(51L).setValidFrom(NOW.plusSeconds(6));
        var result = f.evaluate();
        assertThat(result.availability()).isEqualTo(ListingAvailability.AVAILABLE);
        assertThat(result.validUntil()).isEqualTo(NOW.plusSeconds(6));
    }

    @Test
    void oneConfirmedProjectAggregatesAvailableButKeepsUnknownProjectAndItsBoundary() throws Exception {
        Fixture f = new Fixture(); f.publishedSupply(); f.twoCandidates("OPTIONAL");
        var rule = f.rules.selectByPolicyVersionId(16L).getFirst();
        rule.setProjectMode("ALL"); rule.setDistributorMode("ALL"); rule.setSupplierMode("ALL");
        // 商品类型专属AUTO+ALL让项目A使用CONFIRMED动态候选，项目B命中更细的OPTIONAL规则。
        rule.setRouteMode("FIXED");
        var unknownRule = StdRoutingRuleDO.builder().id(18L).policyVersionId(16L).ruleCode("RULE_UNKNOWN")
                .distributorMode("SPECIFIED").projectMode("SPECIFIED").productTypeMode("SPECIFIED")
                .supplierMode("SPECIFIED").routeMode("AUTO").status(ACTIVE)
                .strategyPriority1("STABLE").strategyPriority2("PRICE").strategyPriority3("COMPOSITE").build();
        when(f.rules.selectByPolicyVersionId(16L)).thenReturn(List.of(rule, unknownRule));
        var scopes = mock(StdRoutingRuleScopeMapper.class);
        when(scopes.selectByRuleIds(List.of(17L, 18L))).thenReturn(List.of(
                StdRoutingRuleScopeDO.builder().ruleId(17L).scopeKind("PRODUCT_TYPE").scopeCode("TYPE_READER").build(),
                StdRoutingRuleScopeDO.builder().ruleId(18L).scopeKind("PRODUCT_TYPE").scopeCode("TYPE_READER").build(),
                StdRoutingRuleScopeDO.builder().ruleId(18L).scopeKind("DISTRIBUTOR").scopeCode("BYR_READER").build(),
                StdRoutingRuleScopeDO.builder().ruleId(18L).scopeKind("PROJECT").scopeCode("PRJ_10").build()));
        when(f.candidates.selectByRuleId(18L)).thenReturn(List.of(f.firstCandidate));
        f.projects(9L, 10L);
        f.routeWith(scopes);
        f.offerVersion.setValidTo(NOW.plusSeconds(5));
        var result = f.evaluate();
        assertThat(result.availability()).isEqualTo(ListingAvailability.AVAILABLE);
        assertThat(result.reasonCode()).isEqualTo("SUPPLY_CONFIRMED");
        assertThat(result.validUntil()).isEqualTo(NOW.plusSeconds(5));
        var projects = new ObjectMapper().readTree(result.basisJson()).get("projects");
        assertThat(projects.get(0).get("availability").asText()).isEqualTo("AVAILABLE");
        assertThat(projects.get(1).get("availability").asText()).isEqualTo("UNKNOWN");
    }

    @Test
    void earlierConfirmedProjectDoesNotHideLaterProjectTechnicalDamage() {
        Fixture f = new Fixture(); f.publishedSupply(); f.projects(9L, 10L);
        when(f.policies.selectActiveByType(RoutingType.STANDARD_PRODUCT.code()))
                .thenReturn(List.of(SupplierRoutingPolicyDO.builder().id(15L).build()),
                        List.of(SupplierRoutingPolicyDO.builder().id(15L).build()),
                        List.of(SupplierRoutingPolicyDO.builder().id(15L).build(), SupplierRoutingPolicyDO.builder().id(15L).build()));
        supplyFailure(f, "found 2");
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
        final StdRoutingCandidateMapper candidates = mock(StdRoutingCandidateMapper.class);
        final StdRoutingCandidateDO firstCandidate = StdRoutingCandidateDO.builder().supplierId(19L).candidatePriority(0)
                .inventoryCheckMode("OPTIONAL").inventoryMaxAgeSeconds(30).balanceCheckMode("UNSUPPORTED")
                .healthCheckMode("UNSUPPORTED").build();
        final SupplierRoutingPolicyVersionDO policyVersion = SupplierRoutingPolicyVersionDO.builder()
                .id(16L).policyId(15L).status(ACTIVE).versionNo(1).configDigest(new byte[32])
                .validFrom(NOW.minusMinutes(1)).build();
        final SupplierMapper suppliers = mock(SupplierMapper.class);
        final SupplierOfferMapper offers = mock(SupplierOfferMapper.class);
        final SupplierOfferVersionMapper offerVersions = mock(SupplierOfferVersionMapper.class);
        final SupplierConnectorMapper connectors = mock(SupplierConnectorMapper.class);
        final SupplierConnectorVersionMapper connectorVersions = mock(SupplierConnectorVersionMapper.class);
        final InventorySourceMapper inventory = mock(InventorySourceMapper.class);
        final SupplierConnectorCapabilityMapper capabilities = mock(SupplierConnectorCapabilityMapper.class);
        final OperationExecutorPort executor = mock(OperationExecutorPort.class);
        final CredentialSlotMapper slots = mock(CredentialSlotMapper.class);
        final CredentialSetMapper sets = mock(CredentialSetMapper.class);
        final CredentialItemMapper items = mock(CredentialItemMapper.class);
        final CredentialSlotDO slot = CredentialSlotDO.builder().id(30L).providerType("ENV")
                .activeSecretVersion("v1").secretRef("env:PRIVATE_REFERENCE").status(ACTIVE).build();
        final CredentialSetDO credentialSet = CredentialSetDO.builder().id(40L).supplierId(19L).status(ACTIVE).build();
        final CredentialItemDO item = CredentialItemDO.builder().id(41L).credentialSetId(40L).itemKey("secretKey")
                .providerType("ENV").activeSecretVersion(1).secretRef("env:PRIVATE_REFERENCE").status(ACTIVE).build();
        AdapterMetadata metadata = new QnmGameOrderV1Metadata();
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
                .externalSkuCode("READER-1").draftUnitPrice(50L).draftMinQuantity(1L).draftMaxQuantity(1L)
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
                mock(StdRoutingRuleScopeMapper.class), candidates, buyers, projects,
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
            when(policyVersions.selectEffective(15L, NOW)).thenReturn(List.of(policyVersion));
            when(policyVersions.selectPublished(15L)).thenReturn(List.of(policyVersion));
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
            when(slots.selectById(30L)).thenReturn(slot);
        }

        void twoCandidates(String mode) {
            var rule = rules.selectByPolicyVersionId(16L).getFirst();
            rule.setRouteMode("AUTO"); rule.setSupplierMode("SPECIFIED");
            // 指定供应商仅支持四维全指定；fixture不能使用不存在的范围形状。
            rule.setDistributorMode("SPECIFIED"); rule.setProjectMode("SPECIFIED"); rule.setProductTypeMode("SPECIFIED");
            when(listings.selectAvailableByBuyerProductId(BPD)).thenReturn(List.of(ProjectListingDO.builder()
                    .buyerProductId(BPD).projectId(PROJECT).build()));
            when(projects.selectById(PROJECT)).thenReturn(BuyerProjectDO.builder().id(PROJECT).buyerId(BUYER)
                    .projectCode("PRJ_READER").status(ACTIVE).build());
            var scopeMapper = mock(StdRoutingRuleScopeMapper.class);
            when(scopeMapper.selectByRuleIds(List.of(17L))).thenReturn(List.of(
                    StdRoutingRuleScopeDO.builder().ruleId(17L).scopeKind("PRODUCT_TYPE").scopeCode("TYPE_READER").build(),
                    StdRoutingRuleScopeDO.builder().ruleId(17L).scopeKind("DISTRIBUTOR").scopeCode("BYR_READER").build(),
                    StdRoutingRuleScopeDO.builder().ruleId(17L).scopeKind("PROJECT").scopeCode("PRJ_READER").build()));
            routingWithScope = new SupplierRoutingApplicationService(policies, policyVersions, rules, scopeMapper,
                    candidates, buyers, projects, skus, spus, suppliers, offers, offerVersions,
                    mock(SupplierSkuDailyQuotaMapper.class), mock(SupplierDeliveryRegionMapper.class),
                    mock(SupplyChainOrderMapper.class), connectors, connectorVersions, inventory);
            firstCandidate.setInventoryCheckMode(mode);
            when(candidates.selectByRuleId(17L)).thenReturn(List.of(firstCandidate,
                    StdRoutingCandidateDO.builder().supplierId(29L).candidatePriority(1)
                            .inventoryCheckMode("UNSUPPORTED").balanceCheckMode("UNSUPPORTED")
                            .healthCheckMode("UNSUPPORTED").build()));
            when(suppliers.selectById(29L)).thenReturn(SupplierDO.builder().id(29L).supplierCode("SUP_LOWER")
                    .supplierName("低优先级").status(ACTIVE).build());
            var lower = SupplierOfferDO.builder().id(50L).supplierId(29L).platformSkuId(SKU).status(ACTIVE)
                    .currentVersionId(51L).externalSkuCode("LOWER").draftUnitPrice(50L)
                    .draftMinQuantity(1L).draftMaxQuantity(1L).stabilityScore(70).timelinessScore(70).build();
            var lowerVersion = SupplierOfferVersionDO.builder().id(51L).offerId(50L).connectorVersionId(52L)
                    .inventorySourceId(54L).supplierSettlementUnitPrice(50L).currency("CNY").minQuantity(1L)
                    .maxQuantity(1L).quantityStep(1L).validFrom(NOW.minusMinutes(1)).externalSkuCode("LOWER")
                    .primaryCapabilityCode("ISSUE_ASSET").completionMode("QUERY_OR_CALLBACK")
                    .createIdempotencyMode("DEDUP_ONLY").unknownResultPolicy("QUERY_ORDER")
                    .partialDeliveryMode("FORBIDDEN").resultMultiplicity("SINGLE")
                    .fulfillmentConfigSchemaVersion(1).fulfillmentConfigJson("{}").build();
            when(offers.selectPublishedBySupplierAndSku(29L, SKU)).thenReturn(List.of(lower));
            when(offerVersions.selectById(51L)).thenReturn(lowerVersion);
            when(connectorVersions.selectById(52L)).thenReturn(SupplierConnectorVersionDO.builder().id(52L)
                    .connectorId(53L).status(ACTIVE).credentialSlotId(30L).adapterConfigSchemaVersion(1)
                    .adapterConfigJson("{}").extraConfig("{}").build());
            when(connectors.selectById(53L)).thenReturn(SupplierConnectorDO.builder().id(53L).supplierId(29L)
                    .currentVersionId(52L).adapterType(QnmGameOrderV1Metadata.TYPE).status(ACTIVE).build());
            when(inventory.selectById(54L)).thenReturn(InventorySourceDO.builder().id(54L).supplierId(29L)
                    .platformSkuId(SKU).sourceType("REMOTE_ON_DEMAND").status(ACTIVE).build());
            when(capabilities.selectByConnectorVersionId(52L)).thenReturn(capabilityRows.stream()
                    .map(row -> SupplierConnectorCapabilityDO.builder().connectorVersionId(52L)
                            .capabilityCode(row.getCapabilityCode()).enabled(row.getEnabled()).build()).toList());
        }

        SupplierRoutingApplicationService routingWithScope;

        void projects(Long... ids) {
            when(listings.selectAvailableByBuyerProductId(BPD)).thenReturn(java.util.Arrays.stream(ids)
                    .map(id -> ProjectListingDO.builder().buyerProductId(BPD).projectId(id).build()).toList());
            for (Long id : ids) when(projects.selectById(id)).thenReturn(BuyerProjectDO.builder().id(id).buyerId(BUYER)
                    .projectCode("PRJ_" + id).status(ACTIVE).build());
        }

        void routeWith(StdRoutingRuleScopeMapper scopes) {
            routingWithScope = new SupplierRoutingApplicationService(policies, policyVersions, rules, scopes,
                    candidates, buyers, projects, skus, spus, suppliers, offers, offerVersions,
                    mock(SupplierSkuDailyQuotaMapper.class), mock(SupplierDeliveryRegionMapper.class),
                    mock(SupplyChainOrderMapper.class), connectors, connectorVersions, inventory);
        }

        /** 仅src/test声明集模式，不注册生产适配器；仍复用真实QNM Schema与能力。 */
        void setBinding() {
            metadata = mock(AdapterMetadata.class, org.mockito.AdditionalAnswers.delegatesTo(new QnmGameOrderV1Metadata()));
            doReturn(CredentialBindingMode.CREDENTIAL_SET).when(metadata).credentialBindingMode();
            connectorVersion.setCredentialSlotId(null); connectorVersion.setCredentialSetId(40L);
            connectorVersion.setCredentialItemSnapshot("[{\"itemId\":41,\"itemKey\":\"secretKey\",\"providerType\":\"ENV\",\"activeSecretVersion\":1}]");
            when(sets.selectById(40L)).thenReturn(credentialSet);
            when(items.selectById(41L)).thenReturn(item);
            when(items.selectListBySetId(40L)).thenReturn(List.of(item));
        }

        CurrentSupplyEligibilityReader.Evaluation evaluate() {
            return new CurrentSupplyEligibilityReader(buyers, skus, spus, brands, categories, types,
                    products, prices, priceVersions, listings, projects, routingWithScope == null ? routing : routingWithScope,
                    offers, offerVersions, connectors, connectorVersions, inventory, capabilities,
                    new AdapterMetadataRegistry(List.of(metadata)),
                    new ClosedJsonSchemaValidator(new ObjectMapper()), executor, slots, sets, items,
                    policies, policyVersions, clock, new ObjectMapper())
                    .evaluate(BUYER, SKU);
        }
    }
}
