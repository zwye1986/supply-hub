package com.aifuli.module.supplychain.tradecore.supply.application;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import com.aifuli.module.supplychain.infrastructure.security.AdapterTypeAllowList;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.supplieradapter.metadata.AdapterMetadataRegistry;
import com.aifuli.module.supplychain.supplieradapter.metadata.ClosedJsonSchemaValidator;
import com.aifuli.module.supplychain.supplieradapter.metadata.QnmGameOrderV1Metadata;
import com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityMapper;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductSellabilityService;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSpuDO;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierOfferPublicationService.ListOnShelfCommand;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.InventorySourceMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierExternalSkuBindingMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.ConnectorVersionStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplierStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.time.LocalDateTime;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.OFFER_CAPABILITY_MISSING;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SUPPLIER_NO_PUBLISHED_CONNECTOR;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 后台物化对技术缺口／损坏引用／数据库故障传播以便重试；旧上下架入口只返回迁移拒绝。
 * 技术发布不得覆盖新旧商业权威，也不得激活历史未生效关系；真实事务/恢复见生命周期集成测试。
 * 设计见 {@code docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#52-履约版本与历史冻结}。
 */
class SupplierOfferPublicationListOnShelfTest {

    private static final String OFFER_NO = "OFR_1";
    private static final String SUPPLIER_CODE = "SPL_QNM";
    private static final long SUPPLIER_ID = 7L;
    private static final long SKU_ID = 3L;
    private static final long CONNECTOR_ID = 11L;
    private static final long CONNECTOR_VERSION_ID = 21L;

    private final SupplierMapper supplierMapper = mock(SupplierMapper.class);
    private final SupplierConnectorMapper connectorMapper = mock(SupplierConnectorMapper.class);
    private final SupplierConnectorVersionMapper connectorVersionMapper = mock(SupplierConnectorVersionMapper.class);
    private final SupplierConnectorCapabilityMapper capabilityMapper = mock(SupplierConnectorCapabilityMapper.class);
    private final InventorySourceMapper inventorySourceMapper = mock(InventorySourceMapper.class);
    private final SupplierOfferMapper offerMapper = mock(SupplierOfferMapper.class);
    private final SupplierOfferVersionMapper offerVersionMapper = mock(SupplierOfferVersionMapper.class);
    private final SupplierExternalSkuBindingMapper externalSkuBindingMapper =
            mock(SupplierExternalSkuBindingMapper.class);
    private final ClosedJsonSchemaValidator schemaValidator = mock(ClosedJsonSchemaValidator.class);
    private final BusinessNoGenerator businessNoGenerator = mock(BusinessNoGenerator.class);
    private final OutboxEventRepository outboxRepository = mock(OutboxEventRepository.class);
    private final ProductSellabilityService productSellabilityService = mock(ProductSellabilityService.class);
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final SupplyChainDatabaseClock databaseClock = mock(SupplyChainDatabaseClock.class);
    private final AdapterTypeAllowList adapterTypeAllowList = mock(AdapterTypeAllowList.class);
    private final com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper skuMapper =
            mock(com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper.class);

    private SupplierOfferPublicationService service;

    @BeforeEach
    void setUp() {
        service = new SupplierOfferPublicationService(
                databaseClock, mock(com.aifuli.module.supplychain.infrastructure.timer.PersistentTimer.class),
                supplierMapper, connectorMapper, connectorVersionMapper, capabilityMapper,
                inventorySourceMapper, offerMapper, offerVersionMapper, externalSkuBindingMapper,
                new AdapterMetadataRegistry(List.of(new QnmGameOrderV1Metadata())), schemaValidator,
                businessNoGenerator, outboxRepository, new ObjectMapper(), productSellabilityService,
                eventPublisher, adapterTypeAllowList, mock(com.aifuli.module.supplychain.tradecore.supply.dal.mysql.CredentialSetMapper.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "shelfService",
                mock(com.aifuli.module.supplychain.tradecore.catalog.application.ProductSupplyShelfService.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "skuMapper", skuMapper);
    }

    private void stubOfferSupplierAndSku(String fulfillmentType) {
        SupplierOfferDO offer = SupplierOfferDO.builder()
                .id(1L).offerNo(OFFER_NO).supplierId(SUPPLIER_ID).platformSkuId(SKU_ID)
                .externalSkuCode("QNM-EXT-1").priceMode("FIXED").draftUnitPrice(1999L)
                .commercialRevision(1L).offerSupplyMode("API_DIRECT")
                .draftMinQuantity(1L).draftMaxQuantity(100L)
                .status(OfferStatus.PUBLISHED.getCode()).version(0L).build();
        when(offerMapper.selectByNoForUpdate(OFFER_NO)).thenReturn(offer);
        when(offerMapper.selectByNo(OFFER_NO)).thenReturn(offer);
        SupplierDO supplier = SupplierDO.builder()
                .id(SUPPLIER_ID).supplierCode(SUPPLIER_CODE).supplierType("STANDARD_SUPPLIER")
                .status(SupplierStatus.ACTIVE.getCode()).build();
        when(supplierMapper.selectByCodeForUpdate(SUPPLIER_CODE)).thenReturn(supplier);
        when(supplierMapper.selectByIdForUpdate(SUPPLIER_ID)).thenReturn(supplier);
        PlatformSkuDO sku = PlatformSkuDO.builder().id(SKU_ID).fulfillmentType(fulfillmentType).build();
        when(skuMapper.selectById(SKU_ID)).thenReturn(sku);
        when(productSellabilityService.requireSellableById(SKU_ID))
                .thenReturn(new ProductSellabilityService.SellableProduct(sku, new PlatformSpuDO()));
    }

    /** 技术端新增同样遵循供应商互斥与默认下架，不得旁路生命周期。 */
    @Test void technicalCreateOfferIsSuspendedAndLocksSupplierBeforeInsert() {
        stubTechnicalCreate();
        service.createOffer(new SupplierOfferPublicationService.CreateOfferCommand(SUPPLIER_CODE,"SKU_1","OF_1",1L));
        var row = org.mockito.ArgumentCaptor.forClass(SupplierOfferDO.class);
        var order = org.mockito.Mockito.inOrder(supplierMapper,offerMapper);
        order.verify(supplierMapper).selectByCodeForUpdate(SUPPLIER_CODE);
        order.verify(offerMapper).insert(row.capture());
        org.assertj.core.api.Assertions.assertThat(row.getValue().getStatus()).isEqualTo(OfferStatus.SUSPENDED.getCode());
        org.assertj.core.api.Assertions.assertThat(row.getValue().getCurrentVersionId()).isNull();
    }
    @Test void technicalInventoryCreateLocksSupplierBeforeInsert() {
        stubTechnicalCreate();
        service.createRemoteOnDemandInventory(new SupplierOfferPublicationService.CreateInventorySourceCommand(
                SUPPLIER_CODE,"SKU_1","EXT_1",1L));
        var order = org.mockito.Mockito.inOrder(supplierMapper,inventorySourceMapper);
        order.verify(supplierMapper).selectByCodeForUpdate(SUPPLIER_CODE);
        order.verify(inventorySourceMapper).insert(org.mockito.ArgumentMatchers.any(com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.InventorySourceDO.class));
    }
    @Test void technicalCreatesRejectDefaultOuterIsolationBeforeReadingSupplier() {
        org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> service.createOffer(new SupplierOfferPublicationService.CreateOfferCommand(
                    SUPPLIER_CODE,"SKU_1","OF_1",1L))).isInstanceOf(IllegalStateException.class).hasMessageContaining("READ_COMMITTED");
            assertThatThrownBy(() -> service.createRemoteOnDemandInventory(new SupplierOfferPublicationService.CreateInventorySourceCommand(
                    SUPPLIER_CODE,"SKU_1","EXT_1",1L))).isInstanceOf(IllegalStateException.class).hasMessageContaining("READ_COMMITTED");
            org.mockito.Mockito.verifyNoInteractions(supplierMapper,offerMapper,inventorySourceMapper);
        } finally { org.springframework.transaction.support.TransactionSynchronizationManager.clear(); }
    }
    private void stubTechnicalCreate() {
        SupplierDO supplier = SupplierDO.builder().id(SUPPLIER_ID).supplierCode(SUPPLIER_CODE)
                .supplierType("STANDARD_SUPPLIER").status(SupplierStatus.ACTIVE.getCode()).build();
        when(supplierMapper.selectByCode(SUPPLIER_CODE)).thenReturn(supplier);
        when(supplierMapper.selectByCodeForUpdate(SUPPLIER_CODE)).thenReturn(supplier);
        when(productSellabilityService.requireSellableByCode("SKU_1")).thenReturn(new ProductSellabilityService.SellableProduct(
                PlatformSkuDO.builder().id(SKU_ID).build(),new PlatformSpuDO()));
    }

    private void stubPublishedConnector() {
        SupplierConnectorDO connector = SupplierConnectorDO.builder().id(CONNECTOR_ID).supplierId(SUPPLIER_ID)
                .status((short)10).adapterType(QnmGameOrderV1Metadata.TYPE).currentVersionId(CONNECTOR_VERSION_ID).build();
        SupplierConnectorVersionDO version = SupplierConnectorVersionDO.builder().id(CONNECTOR_VERSION_ID).connectorId(CONNECTOR_ID)
                .status(ConnectorVersionStatus.PUBLISHED.getCode()).build();
        when(connectorMapper.selectPublishedBySupplier(SUPPLIER_ID)).thenReturn(connector);
        when(connectorMapper.selectByIdForUpdate(CONNECTOR_ID)).thenReturn(connector);
        when(connectorVersionMapper.selectById(CONNECTOR_VERSION_ID)).thenReturn(version);
        when(connectorVersionMapper.selectByIdForUpdate(CONNECTOR_VERSION_ID)).thenReturn(version);
        when(adapterTypeAllowList.isAllowed(QnmGameOrderV1Metadata.TYPE)).thenReturn(true);
        when(capabilityMapper.selectByConnectorVersionIdForUpdate(CONNECTOR_VERSION_ID)).thenReturn(List.of());
    }

    private ListOnShelfCommand command() {
        return new ListOnShelfCommand(SUPPLIER_CODE, OFFER_NO, null, 99L, "trace", "corr", "cause");
    }

    @Test
    void skipsRealtimeWithoutPretendingItHasExecutableCost() {
        stubOfferSupplierAndSku("VOUCHER_CODE");
        SupplierOfferDO offer = offerMapper.selectByNoForUpdate(OFFER_NO);
        offer.setPriceMode("REALTIME");
        stubPublishedConnector();
        materialize();
        org.mockito.Mockito.verify(offerVersionMapper, org.mockito.Mockito.never()).insert(org.mockito.ArgumentMatchers.any(SupplierOfferVersionDO.class));
    }

    @Test
    void rejectsWhenOfferDoesNotBelongToPathSupplier() {
        SupplierOfferDO offer = SupplierOfferDO.builder()
                .id(1L).offerNo(OFFER_NO).supplierId(999L).platformSkuId(SKU_ID)
                .externalSkuCode("QNM-EXT-1").priceMode("FIXED").draftUnitPrice(1999L)
                .draftMinQuantity(1L).draftMaxQuantity(100L)
                .status(OfferStatus.PUBLISHED.getCode()).version(0L).build();
        when(offerMapper.selectByNoForUpdate(OFFER_NO)).thenReturn(offer);
        when(offerMapper.selectByNo(OFFER_NO)).thenReturn(offer);
        when(supplierMapper.selectByCodeForUpdate(SUPPLIER_CODE)).thenReturn(SupplierDO.builder()
                .id(SUPPLIER_ID).supplierCode(SUPPLIER_CODE).supplierType("STANDARD_SUPPLIER")
                .status(SupplierStatus.ACTIVE.getCode()).build());

        stubPublishedConnector();
        assertThatThrownBy(() -> service.listOnShelf(command()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsWhenSupplierHasNoPublishedConnector() {
        stubOfferSupplierAndSku("VOUCHER_CODE");
        when(connectorMapper.selectPublishedBySupplier(SUPPLIER_ID)).thenReturn(null);
        assertThatThrownBy(this::materialize).isInstanceOf(IllegalStateException.class).hasMessageContaining("not ready");
        org.mockito.Mockito.verify(offerVersionMapper, org.mockito.Mockito.never()).insert(org.mockito.ArgumentMatchers.any(SupplierOfferVersionDO.class));
    }

    @Test
    void rejectsWhenPublishedConnectorAdapterTypeNotWhitelisted() {
        stubOfferSupplierAndSku("VOUCHER_CODE");
        stubPublishedConnector();
        when(adapterTypeAllowList.isAllowed(QnmGameOrderV1Metadata.TYPE)).thenReturn(false);
        assertThatThrownBy(this::materialize).isInstanceOf(IllegalStateException.class).hasMessageContaining("not ready");
        org.mockito.Mockito.verify(offerVersionMapper, org.mockito.Mockito.never()).insert(org.mockito.ArgumentMatchers.any(SupplierOfferVersionDO.class));
    }

    @Test
    void rejectsWhenConnectorMissingRequiredCapability() {
        stubOfferSupplierAndSku("VOUCHER_CODE");
        when(connectorMapper.selectPublishedBySupplier(SUPPLIER_ID)).thenReturn(
                SupplierConnectorDO.builder().id(CONNECTOR_ID).supplierId(SUPPLIER_ID)
                        .status((short)10).adapterType(QnmGameOrderV1Metadata.TYPE).currentVersionId(CONNECTOR_VERSION_ID).build());
        when(adapterTypeAllowList.isAllowed(QnmGameOrderV1Metadata.TYPE)).thenReturn(true);
        when(connectorVersionMapper.selectByIdForUpdate(CONNECTOR_VERSION_ID)).thenReturn(
                SupplierConnectorVersionDO.builder().id(CONNECTOR_VERSION_ID).connectorId(CONNECTOR_ID)
                        .status(ConnectorVersionStatus.PUBLISHED.getCode()).build());
        SupplierConnectorVersionDO version = connectorVersionMapper.selectByIdForUpdate(CONNECTOR_VERSION_ID);
        when(connectorVersionMapper.selectById(CONNECTOR_VERSION_ID)).thenReturn(version);
        SupplierConnectorDO connector = connectorMapper.selectPublishedBySupplier(SUPPLIER_ID);
        when(connectorMapper.selectByIdForUpdate(CONNECTOR_ID)).thenReturn(connector);
        when(capabilityMapper.selectByConnectorVersionIdForUpdate(CONNECTOR_VERSION_ID)).thenReturn(List.of());

        assertThatThrownBy(this::materialize).isInstanceOf(ServiceException.class);
        org.mockito.Mockito.verify(offerVersionMapper, org.mockito.Mockito.never()).insert(org.mockito.ArgumentMatchers.any(SupplierOfferVersionDO.class));
    }
    @Test
    void locksPublicationDependenciesBeforeOffer() {
        stubOfferSupplierAndSku("VOUCHER_CODE");
        stubPublishedConnector();
        assertThatThrownBy(this::materialize).isInstanceOf(ServiceException.class);
        var ordered = org.mockito.Mockito.inOrder(supplierMapper, connectorMapper, connectorVersionMapper, capabilityMapper, offerMapper);
        ordered.verify(connectorMapper).selectByIdForUpdate(CONNECTOR_ID);
        ordered.verify(connectorVersionMapper).selectByIdForUpdate(CONNECTOR_VERSION_ID);
        ordered.verify(capabilityMapper).selectByConnectorVersionIdForUpdate(CONNECTOR_VERSION_ID);
        ordered.verify(offerMapper).selectByNoForUpdate(OFFER_NO);
    }

    @Test void listOnShelfAlwaysExplainsMigrationInsteadOfPublishing() {
        assertThatThrownBy(() -> service.listOnShelf(command())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("合作保存");
        org.mockito.Mockito.verifyNoInteractions(offerMapper, connectorMapper, inventorySourceMapper);
    }

    @Test void corruptedConnectorReferenceIsNotSwallowedAsMissingConfiguration() {
        stubOfferSupplierAndSku("VOUCHER_CODE"); stubPublishedConnector();
        when(connectorVersionMapper.selectById(CONNECTOR_VERSION_ID)).thenReturn(null);
        assertThatThrownBy(this::materialize).isInstanceOf(IllegalStateException.class).hasMessageContaining("corrupted");
    }

    @Test void databaseFailureIsNotSwallowedAsMissingConfiguration() {
        stubOfferSupplierAndSku("VOUCHER_CODE");
        var failure = new org.springframework.dao.DataAccessResourceFailureException("fixture database failure");
        when(connectorMapper.selectPublishedBySupplier(SUPPLIER_ID)).thenThrow(failure);
        assertThatThrownBy(this::materialize).isSameAs(failure);
    }

    /** 技术发布必须以历史真实生效版本为权威，不能用命令或遗留身份草稿替代商业保存。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"PRICE", "EXTERNAL", "MIN", "MAX", "STEP", "FROM", "TO"})
    void technicalPublishCannotChangeLegacyCommercialAuthority(String damage) {
        SupplierOfferVersionDO current = stubLegacyTechnicalPublish();
        assertThatThrownBy(() -> service.publish(legacyPublishCommand(current, damage)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不能覆盖当前商业条款");
        org.mockito.Mockito.verifyNoInteractions(inventorySourceMapper, externalSkuBindingMapper, outboxRepository, eventPublisher);
        org.mockito.Mockito.verify(offerVersionMapper, org.mockito.Mockito.never())
                .insert(org.mockito.ArgumentMatchers.any(SupplierOfferVersionDO.class));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = OfferStatus.class, names = {"DRAFT", "SUSPENDED"})
    void technicalPublishCannotActivateLegacyUnpublishedRelationship(OfferStatus status) {
        SupplierOfferVersionDO current = stubLegacyTechnicalPublish();
        offerMapper.selectByNo(OFFER_NO).setStatus(status.getCode());
        assertThatThrownBy(() -> service.publish(legacyPublishCommand(current, "UNCHANGED")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("不能激活历史草稿");
        org.mockito.Mockito.verifyNoInteractions(inventorySourceMapper, outboxRepository, eventPublisher);
    }

    @Test void technicalPublishCannotCreateCommercialAuthorityForLegacyNullPointer() {
        SupplierOfferVersionDO current = stubLegacyTechnicalPublish();
        offerMapper.selectByNo(OFFER_NO).setCurrentVersionId(null);
        assertThatThrownBy(() -> service.publish(legacyPublishCommand(current, "UNCHANGED")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("合作保存");
        org.mockito.Mockito.verifyNoInteractions(inventorySourceMapper, outboxRepository, eventPublisher);
    }

    @Test void technicalRefreshPreservesLegacyEffectiveTermsInsteadOfPendingIdentityDraft() {
        SupplierOfferVersionDO current = stubLegacyTechnicalPublish();
        var inventory = com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.InventorySourceDO.builder()
                .id(41L).sourceNo("INV_1").supplierId(SUPPLIER_ID).platformSkuId(SKU_ID)
                .sourceType("REMOTE_ON_DEMAND").status((short)10).build();
        when(inventorySourceMapper.selectByNoForUpdate("INV_1")).thenReturn(inventory);
        when(capabilityMapper.selectByConnectorVersionIdForUpdate(CONNECTOR_VERSION_ID)).thenReturn(
                List.of("ISSUE_ASSET", "QUERY_ORDER", "RECEIVE_CALLBACK").stream().map(code ->
                        com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityDO.builder()
                                .capabilityCode(code).enabled((short)1).build()).toList());
        when(offerVersionMapper.selectLatest(1L)).thenReturn(current);
        when(offerMapper.update(org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.any())).thenReturn(1);
        org.mockito.Mockito.doAnswer(call -> { ((SupplierOfferVersionDO)call.getArgument(0)).setId(52L); return 1; })
                .when(offerVersionMapper).insert(org.mockito.ArgumentMatchers.any(SupplierOfferVersionDO.class));
        var prices = mock(com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuPricingMapper.class);
        when(prices.selectProductTypeBySkuId(SKU_ID)).thenReturn("EQUITY_PRODUCT");
        when(prices.selectBySkuIdForUpdate(SKU_ID)).thenReturn(
                com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuPricingDO.builder().platformSkuId(SKU_ID).build());
        org.springframework.test.util.ReflectionTestUtils.setField(service, "pricingMapper", prices);

        service.publish(legacyPublishCommand(current, "UNCHANGED"));

        var snapshot = org.mockito.ArgumentCaptor.forClass(SupplierOfferVersionDO.class);
        org.mockito.Mockito.verify(offerVersionMapper).insert(snapshot.capture());
        org.assertj.core.api.Assertions.assertThat(snapshot.getValue().getSupplierSettlementUnitPrice()).isEqualTo(1888L);
        org.assertj.core.api.Assertions.assertThat(snapshot.getValue().getExternalSkuCode()).isEqualTo("LEGACY_EFFECTIVE");
        org.assertj.core.api.Assertions.assertThat(snapshot.getValue().getMinQuantity()).isEqualTo(2L);
        org.assertj.core.api.Assertions.assertThat(snapshot.getValue().getMaxQuantity()).isEqualTo(50L);
        org.assertj.core.api.Assertions.assertThat(snapshot.getValue().getQuantityStep()).isEqualTo(2L);
        org.assertj.core.api.Assertions.assertThat(snapshot.getValue().getValidFrom()).isEqualTo(current.getValidFrom());
        org.assertj.core.api.Assertions.assertThat(snapshot.getValue().getValidTo()).isEqualTo(current.getValidTo());
        org.assertj.core.api.Assertions.assertThat(snapshot.getValue().getCommercialRevision()).isNull();
        org.mockito.Mockito.verify(offerVersionMapper, org.mockito.Mockito.never()).updateById(org.mockito.ArgumentMatchers.any(SupplierOfferVersionDO.class));
    }

    private SupplierOfferVersionDO stubLegacyTechnicalPublish() {
        stubOfferSupplierAndSku("VOUCHER_CODE"); stubPublishedConnector();
        LocalDateTime at = LocalDateTime.of(2026,10,24,12,0);
        when(databaseClock.now()).thenReturn(at);
        var configuration = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        for (Class<?> type : List.of(SupplierOfferDO.class,
                com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuPricingDO.class)) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(new org.apache.ibatis.builder.MapperBuilderAssistant(configuration, ""), type);
        }
        SupplierOfferDO offer = offerMapper.selectByNo(OFFER_NO);
        offer.setCommercialRevision(null); offer.setCurrentVersionId(51L);
        var current = SupplierOfferVersionDO.builder().id(51L).offerId(1L).versionNo(1).externalSkuCode("LEGACY_EFFECTIVE")
                .supplierSettlementUnitPrice(1888L).currency("CNY").minQuantity(2L).maxQuantity(50L).quantityStep(2L)
                .validFrom(at.minusDays(1)).validTo(at.plusDays(1)).build();
        when(offerVersionMapper.selectById(51L)).thenReturn(current);
        SupplierDO supplier = supplierMapper.selectByCodeForUpdate(SUPPLIER_CODE);
        SupplierConnectorDO connector = connectorMapper.selectPublishedBySupplier(SUPPLIER_ID);
        PlatformSkuDO sku = productSellabilityService.requireSellableById(SKU_ID).sku();
        when(supplierMapper.selectByIdForUpdate(SUPPLIER_ID)).thenReturn(supplier);
        when(connectorMapper.selectById(CONNECTOR_ID)).thenReturn(connector);
        when(skuMapper.selectById(SKU_ID)).thenReturn(sku);
        return current;
    }

    private SupplierOfferPublicationService.PublishOfferCommand legacyPublishCommand(SupplierOfferVersionDO current, String damage) {
        var profile = new QnmGameOrderV1Metadata().defaultExecutionProfile();
        return new SupplierOfferPublicationService.PublishOfferCommand(OFFER_NO, 0L,
                damage.equals("EXTERNAL") ? "PENDING_DRAFT" : current.getExternalSkuCode(),
                damage.equals("PRICE") ? 1999L : current.getSupplierSettlementUnitPrice(), CONNECTOR_VERSION_ID, "INV_1",
                damage.equals("MIN") ? 1L : current.getMinQuantity(), damage.equals("MAX") ? 100L : current.getMaxQuantity(),
                damage.equals("STEP") ? 1L : current.getQuantityStep(), "ISSUE_ASSET", profile.completionMode().code(),
                profile.createIdempotencyMode().code(), profile.unknownResultPolicy().code(), profile.partialDeliveryMode().code(),
                profile.resultMultiplicity().code(), profile.fulfillmentConfigJson(),
                damage.equals("FROM") ? current.getValidFrom().plusHours(1) : current.getValidFrom(),
                damage.equals("TO") ? null : current.getValidTo(), "技术刷新", 1L, "trace", null, null);
    }

    private void materialize() {
        when(databaseClock.now()).thenReturn(java.time.LocalDateTime.of(2026,10,24,12,0));
        service.materializeOffer(SUPPLIER_ID, OFFER_NO, 1L);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void preparationTaskHasIndependentTraceAndRestoresWorkerScope(boolean hasParent, boolean fails) {
        var publisher = mock(SupplierOfferPublicationService.class);
        var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
        beans.addBean("publication", publisher);
        var handler = new SupplierOfferMaterializationTimerHandler(beans.getBeanProvider(SupplierOfferPublicationService.class));
        var payload = new ObjectMapper().createObjectNode().put("supplierId", SUPPLIER_ID)
                .put("offerNo", OFFER_NO).put("operatorId", 1L);
        if (hasParent) payload.put("originTraceId", "business-origin");
        var worker = hasParent ? java.util.Map.of("traceId", "worker", "executionId", "old", "custom", "preserve") : null;
        var original = org.slf4j.MDC.getCopyOfContextMap();
        var failure = new IllegalStateException("technical failure");
        org.mockito.Mockito.doAnswer(call -> {
            org.assertj.core.api.Assertions.assertThat(org.slf4j.MDC.get("traceId")).isNotBlank().isNotEqualTo("worker");
            org.assertj.core.api.Assertions.assertThat(org.slf4j.MDC.get("executionId")).isNotBlank().isNotEqualTo("old");
            org.assertj.core.api.Assertions.assertThat(org.slf4j.MDC.get("taskNo")).isEqualTo("TASK-1");
            org.assertj.core.api.Assertions.assertThat(org.slf4j.MDC.get("custom")).isNull();
            org.assertj.core.api.Assertions.assertThat(org.slf4j.MDC.get("originTraceId")).isEqualTo(hasParent ? "business-origin" : null);
            if (fails) throw failure;
            return null;
        }).when(publisher).materializeOffer(SUPPLIER_ID, OFFER_NO, 1L);
        try {
            if (worker == null) org.slf4j.MDC.clear(); else org.slf4j.MDC.setContextMap(worker);
            var task = new com.aifuli.module.supplychain.infrastructure.timer.TimerTaskContext("TASK-1", 1L, 1, 1L, "worker");
            if (fails) assertThatThrownBy(() -> handler.handle(task, payload)).isSameAs(failure);
            else org.assertj.core.api.Assertions.assertThat(handler.handle(task, payload)).isEqualTo("CURRENT_SUPPLY_RECONCILED");
            org.assertj.core.api.Assertions.assertThat(org.slf4j.MDC.getCopyOfContextMap()).isEqualTo(worker);
        } finally {
            if (original == null) org.slf4j.MDC.clear(); else org.slf4j.MDC.setContextMap(original);
        }
    }
}
