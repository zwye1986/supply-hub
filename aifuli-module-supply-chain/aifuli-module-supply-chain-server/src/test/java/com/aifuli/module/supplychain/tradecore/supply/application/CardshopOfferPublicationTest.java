package com.aifuli.module.supplychain.tradecore.supply.application;

import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import com.aifuli.module.supplychain.infrastructure.security.AdapterTypeAllowList;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimer;
import com.aifuli.module.supplychain.supplieradapter.metadata.*;
import com.aifuli.module.supplychain.tradecore.catalog.application.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.supply.domain.ConnectorVersionStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.LocalDateTime;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 手工发布入口也必须遵守卡管单张与封闭画像，不能仅依赖自动物化默认值。 */
class CardshopOfferPublicationTest {
    private final SupplierMapper suppliers = mock(SupplierMapper.class);
    private final SupplierConnectorMapper connectors = mock(SupplierConnectorMapper.class);
    private final SupplierConnectorVersionMapper connectorVersions = mock(SupplierConnectorVersionMapper.class);
    private final SupplierConnectorCapabilityMapper capabilities = mock(SupplierConnectorCapabilityMapper.class);
    private final InventorySourceMapper inventories = mock(InventorySourceMapper.class);
    private final SupplierOfferMapper offers = mock(SupplierOfferMapper.class);
    private final SupplierOfferVersionMapper versions = mock(SupplierOfferVersionMapper.class);
    private final SupplierExternalSkuBindingMapper bindings = mock(SupplierExternalSkuBindingMapper.class);
    private final AdapterTypeAllowList allowlist = mock(AdapterTypeAllowList.class);
    private final PlatformSkuMapper skus = mock(PlatformSkuMapper.class);
    private final PlatformSkuPricingMapper pricing = mock(PlatformSkuPricingMapper.class);
    private final LocalDateTime now = LocalDateTime.of(2026, 11, 14, 0, 0);
    private final SupplierOfferDO offer = SupplierOfferDO.builder().id(1L).offerNo("offer").supplierId(7L)
            .platformSkuId(9L).status((short)10).version(0L).commercialRevision(1L).priceMode("FIXED")
            .draftUnitPrice(100L).externalSkuCode("123").offerSupplyMode("API_DIRECT")
            .draftMinQuantity(1L).draftMaxQuantity(1L).build();
    private SupplierOfferPublicationService service;

    @BeforeEach void setup() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                SupplierOfferDO.class);
        ObjectMapper json = new ObjectMapper();
        var clock = mock(SupplyChainDatabaseClock.class);
        when(clock.now()).thenReturn(now);
        service = new SupplierOfferPublicationService(clock, mock(PersistentTimer.class), suppliers, connectors,
                connectorVersions, capabilities, inventories, offers, versions, bindings,
                new AdapterMetadataRegistry(List.of(new CardshopOrderV1Metadata())), new ClosedJsonSchemaValidator(json),
                mock(BusinessNoGenerator.class), mock(OutboxEventRepository.class), json, mock(ProductSellabilityService.class),
                mock(ApplicationEventPublisher.class), allowlist, mock(CredentialSetMapper.class));
        ReflectionTestUtils.setField(service, "shelfService", mock(ProductSupplyShelfService.class));
        ReflectionTestUtils.setField(service, "skuMapper", skus);
        ReflectionTestUtils.setField(service, "pricingMapper", pricing);
        when(offers.selectByNo("offer")).thenReturn(offer);
        when(offers.selectByNoForUpdate("offer")).thenReturn(offer);
        when(suppliers.selectByIdForUpdate(7L)).thenReturn(SupplierDO.builder().id(7L).status((short)10).build());
        var connector = SupplierConnectorDO.builder().id(3L).supplierId(7L).currentVersionId(4L)
                .status((short)10).adapterType(CardshopOrderV1Metadata.TYPE).build();
        var version = SupplierConnectorVersionDO.builder().id(4L).connectorId(3L).status(ConnectorVersionStatus.PUBLISHED.getCode()).build();
        when(connectorVersions.selectById(4L)).thenReturn(version);
        when(connectorVersions.selectByIdForUpdate(4L)).thenReturn(version);
        when(connectors.selectById(3L)).thenReturn(connector);
        when(connectors.selectByIdForUpdate(3L)).thenReturn(connector);
        when(allowlist.isAllowed(CardshopOrderV1Metadata.TYPE)).thenReturn(true);
        when(capabilities.selectByConnectorVersionIdForUpdate(4L)).thenReturn(List.of("ISSUE_ASSET", "QUERY_ORDER").stream()
                .map(code -> SupplierConnectorCapabilityDO.builder().capabilityCode(code).enabled((short)1).build()).toList());
        when(skus.selectById(9L)).thenReturn(PlatformSkuDO.builder().id(9L).fulfillmentType("VOUCHER_CODE").build());
        when(inventories.selectByNoForUpdate("source")).thenReturn(InventorySourceDO.builder().id(6L)
                .supplierId(7L).platformSkuId(9L).status((short)10).sourceType("REMOTE_ON_DEMAND").build());
        when(offers.update(isNull(), any())).thenReturn(1);
        when(pricing.selectProductTypeBySkuId(9L)).thenReturn("EQUITY_PRODUCT");
        when(pricing.selectBySkuIdForUpdate(9L)).thenReturn(
                com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuPricingDO.builder().platformSkuId(9L).build());
    }

    private SupplierOfferPublicationService.PublishOfferCommand command(long min, long max, long step,
            String primary, String completion, String idempotency, String unknown, String partial, String multiplicity) {
        return new SupplierOfferPublicationService.PublishOfferCommand("offer", 0L, "123", 100L, 4L, "source",
                min, max, step, primary, completion, idempotency, unknown, partial, multiplicity, "{}", now,
                null, "test", 1L, "trace", null, null);
    }

    @Test void validSingleAssetQueryProfilePublishes() {
        offer.setDraftMaxQuantity(9_999_999L);
        service.publish(command(1, 1, 1, "ISSUE_ASSET", "QUERY", "DEDUP_ONLY", "QUERY_ORDER", "FORBIDDEN", "SINGLE"));
        var snapshot = org.mockito.ArgumentCaptor.forClass(SupplierOfferVersionDO.class);
        verify(versions).insert(snapshot.capture());
        assertThat(snapshot.getValue().getMaxQuantity()).isEqualTo(1L);
        assertThat(offer.getDraftMaxQuantity()).isEqualTo(9_999_999L);
    }

    @Test void materializationPreservesSupplyLimitAndReusesSingleAssetSnapshot() {
        offer.setDraftMaxQuantity(9_999_999L);
        var connector = connectors.selectById(3L);
        when(connectors.selectPublishedBySupplier(7L)).thenReturn(connector);
        when(inventories.selectActiveBySupplierSkuAndTypeForUpdate(7L, 9L, "REMOTE_ON_DEMAND"))
                .thenReturn(InventorySourceDO.builder().sourceNo("source").build());

        service.materializeOffer(7L, "offer", 1L);

        var snapshot = org.mockito.ArgumentCaptor.forClass(SupplierOfferVersionDO.class);
        verify(versions).insert(snapshot.capture());
        var frozen = snapshot.getValue();
        assertThat(offer.getDraftMaxQuantity()).isEqualTo(9_999_999L);
        assertThat(SupplierOfferEligibilityService.isQuantityEligible(frozen, 1)).isTrue();
        assertThat(SupplierOfferEligibilityService.isQuantityEligible(frozen, 2)).isFalse();

        frozen.setId(8L);
        offer.setCurrentVersionId(8L);
        when(versions.selectById(8L)).thenReturn(frozen);
        service.materializeOffer(7L, "offer", 1L);
        verify(versions, times(1)).insert(any(SupplierOfferVersionDO.class));
    }

    @Test void manualProfilesCannotOverrideClosedDefaults() {
        for (var command : List.of(
                command(1, 1, 1, "ISSUE_ASSET", "SYNCHRONOUS", "DEDUP_ONLY", "QUERY_ORDER", "FORBIDDEN", "SINGLE"),
                command(1, 1, 1, "ISSUE_ASSET", "QUERY", "REPLAYABLE_RESULT", "QUERY_ORDER", "FORBIDDEN", "SINGLE"),
                command(1, 1, 1, "ISSUE_ASSET", "QUERY", "DEDUP_ONLY", "MANUAL", "FORBIDDEN", "SINGLE"),
                command(1, 1, 1, "ISSUE_ASSET", "QUERY", "DEDUP_ONLY", "QUERY_ORDER", "ALLOWED", "SINGLE"),
                command(1, 1, 1, "ISSUE_ASSET", "QUERY", "DEDUP_ONLY", "QUERY_ORDER", "FORBIDDEN", "MULTIPLE"),
                command(1, 1, 1, "QUERY_ORDER", "QUERY", "DEDUP_ONLY", "QUERY_ORDER", "FORBIDDEN", "SINGLE"))) {
            assertThatThrownBy(() -> service.publish(command)).isInstanceOf(RuntimeException.class);
        }
        verify(versions, never()).insert(any(SupplierOfferVersionDO.class));
    }

    @Test void nonSingleCommercialQuantityCannotPublish() {
        offer.setDraftMaxQuantity(2L);
        assertThatThrownBy(() -> service.publish(command(1, 2, 1, "ISSUE_ASSET", "QUERY", "DEDUP_ONLY", "QUERY_ORDER", "FORBIDDEN", "SINGLE")))
                .isInstanceOf(IllegalArgumentException.class);
        offer.setDraftMinQuantity(2L);
        assertThatThrownBy(() -> service.publish(command(2, 2, 1, "ISSUE_ASSET", "QUERY", "DEDUP_ONLY", "QUERY_ORDER", "FORBIDDEN", "SINGLE")))
                .isInstanceOf(IllegalArgumentException.class);
        verify(versions, never()).insert(any(SupplierOfferVersionDO.class));
    }

    /** 执行票据必然拒绝的编码不得进入供给版本，否则订单命中后在领取和恢复任务登记前首次执行失败。设计§6.1。 */
    @Test void executionRejectedSkuCodesCannotPublish() {
        for (String code : List.of("ABC.DEF", "x".repeat(33), "a/b", "带空格")) {
            offer.setExternalSkuCode(code);
            var command = new SupplierOfferPublicationService.PublishOfferCommand("offer", 0L, code, 100L, 4L, "source",
                    1, 1, 1, "ISSUE_ASSET", "QUERY", "DEDUP_ONLY", "QUERY_ORDER", "FORBIDDEN", "SINGLE", "{}", now,
                    null, "test", 1L, "trace", null, null);
            assertThatThrownBy(() -> service.publish(command)).as("编码[%s]必须被发布拒绝", code)
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("卡管商品编码");
        }
        verify(versions, never()).insert(any(SupplierOfferVersionDO.class));
    }
}
