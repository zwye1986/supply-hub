package com.aifuli.module.supplychain.tradecore.supply;

import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.*;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.infrastructure.timer.*;
import com.aifuli.module.supplychain.infrastructure.ledger.DefaultAppendScheduleIdentityLedgerService;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.catalog.domain.SuggestedSalePriceRule;
import com.aifuli.module.supplychain.tradecore.catalog.domain.SkuUnshelveReason;
import com.aifuli.module.supplychain.tradecore.catalog.domain.UnshelveMode;
import com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter;
import com.aifuli.module.supplychain.supplieradapter.metadata.*;
import com.aifuli.module.supplychain.testsupport.ProductCenterTestConfiguration;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.*;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.*;
import com.aifuli.module.supplychain.tradecore.supply.application.*;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.supply.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 专用MySQL验证真实生命周期、同步定价新视图、历史冻结与RC锁等待；不mock供给成本。
 * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#10-验收与门禁。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SupplierOfferLifecycleIntegrationTest {
    final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("offer_lifecycle").withUsername("test").withPassword("test");
    ConfigurableApplicationContext context;
    JdbcTemplate jdbc;
    SupplierCooperativeProductService cooperative;
    SupplierOfferPublicationService publication;
    GenericBatchPricingService pricing;
    SupplierOfferEligibilityService eligibility;
    SupplierOfferMapper offers;
    LocalDateTime now;
    String offerNo;

    @BeforeAll void start() {
        mysql.start();
        context = new SpringApplicationBuilder(TestConfiguration.class).web(WebApplicationType.NONE)
                .properties(Map.of("aifuli.supply-chain.enabled",true, "aifuli.supply-chain.timer.enabled",false,
                        "aifuli.supply-chain.datasource.url",mysql.getJdbcUrl(),
                        "aifuli.supply-chain.datasource.username",mysql.getUsername(),
                        "aifuli.supply-chain.datasource.password",mysql.getPassword(),
                        "aifuli.supply-chain.datasource.driver-class-name","com.mysql.cj.jdbc.Driver",
                        "aifuli.supply-chain.connector.allowed-adapter-types","QNM_GAME_ORDER_V1")).run();
        jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
        cooperative = context.getBean(SupplierCooperativeProductService.class);
        publication = context.getBean(SupplierOfferPublicationService.class);
        pricing = context.getBean(GenericBatchPricingService.class);
        eligibility = context.getBean(SupplierOfferEligibilityService.class);
        offers = context.getBean(SupplierOfferMapper.class);
    }
    @AfterAll void stop() { if(context != null) context.close(); mysql.stop(); }
    @BeforeEach void seed() {
        context.getBean(TimerEngineLifecycle.class).stop();
        for (String table : List.of("sc_timer_execution", "sc_timer_task", "sc_timer_schedule_identity",
                "sc_sku_suggested_price_state", "sc_standard_pricing_quote", "sc_project_sku_pricing_version", "sc_project_sku_pricing", "sc_project_listing",
                "sc_buyer_sku_pricing_version", "sc_buyer_sku_pricing", "sc_buyer_product", "sc_buyer_project", "sc_buyer",
                "sc_outbox_event", "sc_supplier_config_publish_record", "sc_supplier_external_sku_binding",
                "sc_supplier_offer_version", "sc_supplier_offer", "sc_inventory_source", "sc_supplier_connector_capability",
                "sc_status_mapping_definition", "sc_supplier_error_code_map", "sc_supplier_supply_scope_mode",
                "sc_supplier_connector_version", "sc_supplier_connector", "sc_credential_slot", "sc_supplier_supply_scope",
                "sc_supplier", "sc_platform_sku_pricing_version", "sc_platform_sku_pricing", "sc_platform_sku", "sc_platform_spu")) {
            jdbc.execute("DELETE FROM " + table);
        }
        now = context.getBean(SupplyChainDatabaseClock.class).now();
        context.getBean(PlatformSpuMapper.class).insert(PlatformSpuDO.builder().id(1L).spuCode("SPU_1").spuName("商品")
                .brandId(1L).primaryCategoryId(1L).sellableCategory("EQUITY").productType("EQUITY_PRODUCT").productClassification("VIRTUAL_CARD")
                .status((short)10).version(0L).createdAt(now).updatedAt(now).build());
        context.getBean(PlatformSkuMapper.class).insert(PlatformSkuDO.builder().id(1L).skuCode("SKU_1").spuId(1L).skuName("规格")
                .fulfillmentType("VOUCHER_CODE").faceValue(10000L).currency("CNY")
                .targetSchemaCode("VOUCHER_DELIVERY_TARGET").targetSchemaVersion(1).resultSchemaCode("VOUCHER_CODE_RESULT").resultSchemaVersion(1)
                .marketPrice(10000L).suggestedSalePrice(10000L).suggestedSalePriceRuleJson(com.aifuli.module.supplychain.tradecore.catalog.domain.SuggestedSalePriceRule.equalMarketPrice()).taxIncluded(false).status((short)10).version(0L).createdAt(now).updatedAt(now).build());
        context.getBean(SupplierMapper.class).insert(SupplierDO.builder().id(1L).supplierCode("SUP_1").supplierName("供应商").shortName("供应商")
                .supplierType("STANDARD_SUPPLIER").status((short)10).version(0L).createdAt(now).updatedAt(now).build());
        context.getBean(SupplierSupplyScopeMapper.class).insert(SupplierSupplyScopeDO.builder().id(1L).supplierId(1L)
                .sellableCategory("EQUITY").productType("EQUITY_PRODUCT").productClassification("VIRTUAL_CARD")
                .maxQuantity(100L).minQuantity(1L).version(0L).createdAt(now).updatedAt(now).build());
        connector(1);
        offerNo = cooperative.createPublished("SUP_1",List.of(line(9500L)),1L).getFirst();
        var direct = new FormulaRule(PriceMode.DIRECT_MARKET_PRICE,null,null,null,null);
        pricing.savePlatform(List.of("SKU_1"),new PricingConfig(direct,direct,
                new ServiceFeeRule(BigDecimal.ONE,FixedOperator.MULTIPLY,BigDecimal.ZERO,true,null),
                new HideRule(null,null),new TaxMetadata(false,PricingTaxRateCodes.NON_TAXABLE,null)),1L);
    }
    SupplierCooperativeProductService.DraftLine line(long price) {
        return new SupplierCooperativeProductService.DraftLine("SKU_1","FIXED",price,null,null,"API_DIRECT",100L,1L,"EXT_1");
    }
    SupplierOfferPublicationService.ListOnShelfCommand command() {
        return new SupplierOfferPublicationService.ListOnShelfCommand("SUP_1",offerNo,null,1L,"trace","corr","cause");
    }
    SupplierOfferDO offer() { return offers.selectByNo(offerNo); }
    Long cost() { return eligibility.resolveMinimumSupplyPrices(List.of(1L),context.getBean(SupplyChainDatabaseClock.class).now()).get(1L); }

    @Test void commercialSaveCommitsNewSnapshotWithoutTimerAndRetainsHistory() {
        var versions = context.getBean(SupplierOfferVersionMapper.class);
        Long first = offer().getCurrentVersionId();
        assertThat(first).as("新增成功即已提交履约快照").isNotNull();
        assertThat(versions.selectById(first).getSupplierSettlementUnitPrice()).isEqualTo(9_500L);

        cooperative.updateCommercial("SUP_1", offerNo, line(8_100L), 1L);

        var current = offer();
        assertThat(current.getCommercialRevision()).isEqualTo(2L);
        assertThat(current.getCurrentVersionId()).isNotNull().isNotEqualTo(first);
        var frozen = versions.selectById(current.getCurrentVersionId());
        assertThat(frozen.getCommercialRevision()).isEqualTo(current.getCommercialRevision());
        assertThat(frozen.getSupplierSettlementUnitPrice()).isEqualTo(8_100L);
        assertThat(frozen.getConnectorVersionId()).isEqualTo(1L);
        assertThat(frozen.getInventorySourceId()).isNotNull();
        assertThat(versions.selectById(first).getSupplierSettlementUnitPrice()).isEqualTo(9_500L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_timer_task WHERE task_type=?", Long.class,
                SupplierOfferMaterializationTimerHandler.TASK_TYPE)).isZero();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void unavailableConnectorRejectsEditWithoutChangingCommittedOffer(boolean blockedByAllowList) {
        if (blockedByAllowList) {
            jdbc.update("UPDATE sc_supplier_connector SET adapter_type=? WHERE id=1",
                    CardshopOrderV1Metadata.TYPE);
        } else {
            jdbc.update("UPDATE sc_supplier_connector SET current_version_id=NULL WHERE id=1");
        }
        var before = commercialWriteState();

        assertThatThrownBy(() -> cooperative.updateCommercial("SUP_1", offerNo, line(8_100L), 1L))
                .isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class)
                .hasMessageContainingAll("SKU_1", blockedByAllowList ? "白名单启用" : "履约技术配置");

        assertThat(commercialWriteState()).usingRecursiveComparison().isEqualTo(before);
    }

    /**
     * 真实 Offer 查询必须先按 SPU/SKU 编码全局排序再分页；创建时间、SKU 主键与编码顺序刻意交错。
     * 保持按 Offer 计数、原供货范围筛选及历史悬空关联，不因排序改变可见性。
     * 设计见 docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#55-合作商品。
     */
    @Test void offerPageSortsSpuAndSkuCodesBeforeOfferPagination() {
        var spus = context.getBean(PlatformSpuMapper.class);
        var skus = context.getBean(PlatformSkuMapper.class);
        var firstSpu = spus.selectById(1L);
        firstSpu.setSpuCode("SPU_SORT_010");
        spus.updateById(firstSpu);
        firstSpu.setId(2L);
        firstSpu.setSpuCode("SPU_SORT_020");
        firstSpu.setProductType("MOVIE");
        spus.insert(firstSpu);
        var sku = skus.selectById(1L);
        sku.setSkuCode("Z_SORT_002");
        skus.updateById(sku);
        sku.setId(2L);
        sku.setSpuId(2L);
        sku.setSkuCode("A_SORT_001");
        skus.insert(sku);
        sku.setId(3L);
        sku.setSpuId(1L);
        sku.setSkuCode("Z_SORT_001");
        sku.setStatus(CatalogEntityStatus.ARCHIVED.getCode());
        skus.insert(sku);
        var firstOffer = offer();
        firstOffer.setCreatedAt(now.minusDays(2));
        offers.updateById(firstOffer);
        for (int id : List.of(2, 3)) {
            offers.insert(SupplierOfferDO.builder().id((long) id).offerNo("OFR_SORT_" + id)
                    .offerCode("SORT_" + id).supplierId(1L).platformSkuId((long) id)
                    .priceMode("FIXED").draftUnitPrice(9000L).commercialRevision(1L)
                    .status(OfferStatus.PUBLISHED.getCode()).version(0L)
                    .createdAt(id == 2 ? now : now.minusDays(1)).updatedAt(now).build());
        }
        var all = cooperative.page("SUP_1", null, null, null, 1, -1);
        assertThat(all.getTotal()).isEqualTo(3);
        assertThat(all.getList()).extracting(SupplierCooperativeProductService.OfferListItem::platformSkuCode)
                .containsExactly("Z_SORT_001", "Z_SORT_002", "A_SORT_001");
        for (int pageNo = 1; pageNo <= 3; pageNo++) {
            var page = cooperative.page("SUP_1", null, null, null, pageNo, 1);
            assertThat(page.getTotal()).isEqualTo(3);
            assertThat(page.getList()).extracting(SupplierCooperativeProductService.OfferListItem::platformSkuCode)
                    .containsExactly(List.of("Z_SORT_001", "Z_SORT_002", "A_SORT_001").get(pageNo - 1));
        }
        var split = cooperative.page("SUP_1", null, null, null, 2, 1);
        assertThat(split.getList().getFirst().platformSpuCode()).isEqualTo("SPU_SORT_010");
        var beyond = cooperative.page("SUP_1", null, null, null, 4, 1);
        assertThat(beyond.getTotal()).isEqualTo(3);
        assertThat(beyond.getList()).isEmpty();
        var filtered = cooperative.page("SUP_1", "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD", 1, 1);
        assertThat(filtered.getTotal()).isEqualTo(2);
        assertThat(filtered.getList()).extracting(SupplierCooperativeProductService.OfferListItem::platformSkuCode)
                .containsExactly("Z_SORT_001");
        assertThat(cooperative.page("SUP_1", null, "EQUITY_PRODUCT", null, 1, -1).getList())
                .extracting(SupplierCooperativeProductService.OfferListItem::platformSkuCode)
                .containsExactly("Z_SORT_001", "Z_SORT_002");
        assertThat(cooperative.page("SUP_1", null, "NO_SUCH_TYPE", null, 1, 20).getTotal()).isZero();
        jdbc.update("UPDATE sc_supplier_offer SET created_at='2099-01-01',updated_at='2099-01-01' WHERE id=2");
        // 退役记录与其它供应商记录不得计入当前列表；缺失主数据则保留并按 NULL/主键兜底。
        for (int id : List.of(4, 5, 6, 7)) {
            offers.insert(SupplierOfferDO.builder().id((long) id).offerNo("OFR_SORT_" + id)
                    .offerCode("SORT_" + id).supplierId(id == 7 ? 2L : 1L).platformSkuId(900L + id)
                    .status(id == 6 ? OfferStatus.RETIRED.getCode() : OfferStatus.SUSPENDED.getCode())
                    .version(0L).createdAt(now.plusDays(id)).updatedAt(now).build());
        }
        sku.setId(4L);
        sku.setSpuId(999L);
        sku.setSkuCode("MISSING_PARENT");
        skus.insert(sku);
        offers.insert(SupplierOfferDO.builder().id(8L).offerNo("OFR_SORT_8").offerCode("SORT_8")
                .supplierId(1L).platformSkuId(4L).status(OfferStatus.SUSPENDED.getCode())
                .version(0L).createdAt(now).updatedAt(now).build());
        var withMissing = cooperative.page("SUP_1", null, null, null, 1, -1);
        assertThat(withMissing.getTotal()).isEqualTo(6);
        assertThat(withMissing.getList()).extracting(SupplierCooperativeProductService.OfferListItem::offerNo)
                .containsExactly("OFR_SORT_4", "OFR_SORT_5", "OFR_SORT_8", "OFR_SORT_3", offerNo, "OFR_SORT_2");
        assertThat(cooperative.page("SUP_1", null, null, null, 1, 2).getTotal()).isEqualTo(6);
    }

    /** 真实发布后显式消费已提交的任务；技术缺口用例保留任务，恢复后再消费。 */
    void connector(int versionNo) { connector(versionNo, true); }
    void connector(int versionNo, boolean capabilityEnabled) {
        if (versionNo == 1) {
            context.getBean(CredentialSlotMapper.class).insert(CredentialSlotDO.builder().id(1L).slotNo("CRD_1").providerType("ENV")
                    .secretRef("env:TEST").maskedHint("test").activeSecretVersion("v1").status((short)10).version(0L).createdAt(now).updatedAt(now).build());
            context.getBean(SupplierConnectorMapper.class).insert(SupplierConnectorDO.builder().id(1L).connectorNo("CON_1")
                    .supplierId(1L).connectorCode("PRIMARY").adapterType("QNM_GAME_ORDER_V1").status((short)10).version(0L).createdAt(now).updatedAt(now).build());
        }
        context.getBean(SupplierConnectorVersionMapper.class).insert(SupplierConnectorVersionDO.builder().id((long)versionNo).connectorId(1L)
                .versionNo(versionNo).baseUrl("https://fixture.invalid").merchantAccount("test").credentialSlotId(1L).protocolVersion("V1")
                .callbackPath("/callback").connectTimeoutMs(1000).readTimeoutMs(1000).rateLimit(10).concurrencyLimit(2)
                .adapterConfigSchemaVersion(1).adapterConfigJson("{}").validationStatus((short)10)
                .validationExpiresAt(now.plusDays(1)).configDigest(new byte[32])
                .status(ConnectorVersionStatus.VALIDATED.getCode()).version(0L).createdAt(now).updatedAt(now).build());
        for(String code:List.of("ISSUE_ASSET","QUERY_ORDER","RECEIVE_CALLBACK")) {
            context.getBean(SupplierConnectorCapabilityMapper.class).insert(SupplierConnectorCapabilityDO.builder()
                    .connectorVersionId((long)versionNo).capabilityCode(code).enabled((short)(capabilityEnabled ? 1 : 0))
                    .metadataVersion(1).createdAt(now).build());
        }
        context.getBean(StatusMappingDefinitionMapper.class).insert(StatusMappingDefinitionDO.builder()
                .connectorVersionId((long)versionNo).mappingVersion(1).externalStatus("SUCCESS").externalSubStatus("")
                .businessPhase("DELIVERY").factType("SUCCEEDED").terminalFlag((short)1).priority(1)
                .status((short)0).createdAt(now).build());
        long expected = context.getBean(SupplierConnectorMapper.class).selectById(1L).getVersion();
        context.getBean(ConnectorPublicationService.class).publish(new ConnectorPublicationService.PublishConnectorCommand(
                "CON_1", (long)versionNo, expected, 1L, "测试技术恢复", "trace", "corr", "cause"));
        if (capabilityEnabled) consumeDueTasks();
    }

    /** 使用真实持久领取／处理器／完成与重试边界，不直接调用私有物化方法。 */
    Map<Long, Throwable> consumeDueTasks() {
        var claims = context.getBean(TimerClaimService.class);
        var registry = context.getBean(PersistentTimerHandlerRegistry.class);
        var clock = context.getBean(SupplyChainDatabaseClock.class);
        Map<Long, Throwable> failures = new LinkedHashMap<>();
        for (var task : claims.claimBatch("fixture-consumer", 100, java.time.Duration.ofSeconds(30))) {
            assertThat(claims.startExecution(task, "fixture-consumer")).isTrue();
            var started = clock.now();
            try {
                String result = registry.require(task.taskType()).handle(new TimerTaskContext(task.taskNo(), task.taskId(),
                        task.attemptNo(), task.fencingToken(), "fixture-consumer"),
                        context.getBean(ObjectMapper.class).readTree(task.payloadJson()));
                assertThat(claims.complete(task, "fixture-consumer", started, result, null)).isTrue();
            } catch (Exception failure) {
                failures.put(task.taskId(), failure);
                assertThat(claims.fail(task, "fixture-consumer", started, failure.getClass().getSimpleName(), null,
                        java.time.Duration.ofSeconds(5), task.attemptNo() >= registry.maxAttempts(task.taskType()))).isTrue();
            }
        }
        return failures;
    }

    void supplierStatus(SupplierStatus status) {
        context.getBean(SupplierProfileCommandService.class).changeStatus("SUP_1", status, 1L);
    }

    void assertShelf(CatalogEntityStatus status, String mode, String reason) {
        PlatformSkuDO sku = context.getBean(PlatformSkuMapper.class).selectById(1L);
        assertThat(sku.getStatus()).isEqualTo(status.getCode());
        assertThat(sku.getUnshelveMode()).isEqualTo(mode);
        assertThat(sku.getUnshelveReason()).isEqualTo(reason);
    }

    /** 只构造迁移前真实有效记录，用于保留旧版本到期门禁，不将新商业事实伪装成执行期限。 */
    void legacyPublishedFixture() {
        jdbc.update("UPDATE sc_supplier_offer SET commercial_revision=NULL WHERE offer_no=?", offerNo);
        jdbc.update("UPDATE sc_supplier_offer_version SET commercial_revision=NULL WHERE id=?", offer().getCurrentVersionId());
    }

    /** 明确种出旧异步模型已保存、执行快照还未准备的存量状态。 */
    void legacyPendingExecutionFixture() {
        jdbc.update("UPDATE sc_supplier_offer SET current_version_id=NULL WHERE id=?", offer().getId());
    }

    void secondSupplier() {
        var supplier = context.getBean(SupplierMapper.class).selectById(1L);
        supplier.setId(2L); supplier.setSupplierCode("SUP_2");
        context.getBean(SupplierMapper.class).insert(supplier);
        var scope = context.getBean(SupplierSupplyScopeMapper.class).selectById(1L);
        scope.setId(2L); scope.setSupplierId(2L);
        context.getBean(SupplierSupplyScopeMapper.class).insert(scope);
        var connectors = context.getBean(SupplierConnectorMapper.class);
        var versions = context.getBean(SupplierConnectorVersionMapper.class);
        var capabilities = context.getBean(SupplierConnectorCapabilityMapper.class);
        var connector = connectors.selectById(1L);
        var version = versions.selectById(connector.getCurrentVersionId());
        connector.setId(20L); connector.setSupplierId(2L); connector.setConnectorNo("CON_2");
        connector.setCurrentVersionId(20L);
        connectors.insert(connector);
        var capabilitiesToCopy = capabilities.selectByConnectorVersionId(version.getId());
        version.setId(20L); version.setConnectorId(20L);
        versions.insert(version);
        for (var capability : capabilitiesToCopy) {
            capability.setId(null); capability.setConnectorVersionId(20L);
            capabilities.insert(capability);
        }
    }

    @Test void readySaveActivatesOnlySelectedDraftSkuAndNotItsSibling() {
        cooperative.retire("SUP_1", offerNo, 1L);
        jdbc.update("UPDATE sc_platform_sku SET status=?,unshelve_mode=NULL,unshelve_reason=NULL WHERE id=1", CatalogEntityStatus.DRAFT.getCode());
        var sibling = context.getBean(PlatformSkuMapper.class).selectById(1L);
        sibling.setId(2L); sibling.setSkuCode("SKU_2");
        context.getBean(PlatformSkuMapper.class).insert(sibling);
        offerNo = cooperative.createPublished("SUP_1", List.of(line(8000L)), 1L).getFirst();
        assertShelf(CatalogEntityStatus.ACTIVE, null, null);
        assertThat(context.getBean(PlatformSkuMapper.class).selectById(2L).getStatus()).isEqualTo(CatalogEntityStatus.DRAFT.getCode());
        assertThat(cost()).isEqualTo(8000L);
        assertThat(eligibility.hasNormalSupply(1L, context.getBean(SupplyChainDatabaseClock.class).now())).isTrue();
        assertThat(offer().getCurrentVersionId()).isNotNull();
        cooperative.updateCommercial("SUP_1", offerNo, line(8100L), 1L);
        assertThat(cost()).isEqualTo(8100L);
        assertThat(offer().getCommercialRevision()).isEqualTo(2L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_offer_version WHERE offer_id=?",
                Long.class, offer().getId())).isEqualTo(2L);
    }

    /** 技术引用损坏拒绝本次合作保存，但不阻断独立的平台上下架意图。设计见权威设计§5.2。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void corruptedConnectorIsSystemFailureAndPreservesCommercialAndShelfState(boolean newCooperation) {
        var frozen = jdbc.queryForList("SELECT * FROM sc_supplier_offer_version");
        jdbc.update("UPDATE sc_supplier_connector SET current_version_id=999999 WHERE id=1");
        if (newCooperation) {
            cooperative.retire("SUP_1", offerNo, 1L);
            jdbc.update("UPDATE sc_platform_sku SET status=?,unshelve_mode=NULL,unshelve_reason=NULL WHERE id=1", CatalogEntityStatus.DRAFT.getCode());
            assertThatThrownBy(() -> cooperative.createPublished("SUP_1", List.of(line(8100L)), 1L))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("Published connector");
            assertShelf(CatalogEntityStatus.DRAFT, null, null);
        } else {
            assertThatThrownBy(() -> cooperative.updateCommercial("SUP_1", offerNo, line(8100L), 1L))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("Published connector");
            assertShelf(CatalogEntityStatus.ACTIVE, null, null);
        }
        assertThat(cost()).isEqualTo(newCooperation ? null : 9500L);
        assertThat(jdbc.queryForList("SELECT * FROM sc_supplier_offer_version")).isEqualTo(frozen);
    }

    @Test void newCooperationRollsBackSnapshotAndSkuActivationOnPricingFailure() {
        var sku = context.getBean(PlatformSkuMapper.class).selectById(1L);
        sku.setId(2L); sku.setSkuCode("SKU_2"); sku.setStatus(CatalogEntityStatus.DRAFT.getCode());
        context.getBean(PlatformSkuMapper.class).insert(sku);
        var before = commercialWriteState();
        failScopePricing = true;
        try {
            assertThatThrownBy(() -> cooperative.createPublished("SUP_1", List.of(new SupplierCooperativeProductService.DraftLine(
                            "SKU_2", "FIXED", 8100L, null, null, "API_DIRECT", 100L, 1L, "EXT_2")), 1L))
                    .hasStackTraceContaining("fixture");
        } finally {
            failScopePricing = false;
        }
        assertThat(commercialWriteState()).usingRecursiveComparison().isEqualTo(before);
    }

    private List<List<Map<String, Object>>> commercialWriteState() {
        return List.of("sc_supplier_offer", "sc_supplier_offer_version", "sc_platform_sku", "sc_inventory_source",
                        "sc_supplier_external_sku_binding", "sc_platform_sku_pricing", "sc_platform_sku_pricing_version",
                        "sc_outbox_event", "sc_timer_task", "sc_timer_schedule_identity").stream()
                .map(table -> jdbc.queryForList("SELECT * FROM " + table)).toList();
    }

    @Test void secondLineCapabilityRejectionRollsBackFirstLineAndReportsItsOwnSku() {
        var sku = context.getBean(PlatformSkuMapper.class).selectById(1L);
        sku.setId(2L); sku.setSkuCode("SKU_2"); sku.setStatus(CatalogEntityStatus.DRAFT.getCode());
        context.getBean(PlatformSkuMapper.class).insert(sku);
        sku.setId(3L); sku.setSkuCode("SKU_3"); sku.setFulfillmentType("DIRECT_RECHARGE");
        context.getBean(PlatformSkuMapper.class).insert(sku);
        var before = commercialWriteState();
        var first = new SupplierCooperativeProductService.DraftLine("SKU_2", "FIXED", 8_100L,
                null, null, "API_DIRECT", 100L, 1L, "EXT_2");
        var second = new SupplierCooperativeProductService.DraftLine("SKU_3", "FIXED", 8_300L,
                null, null, "API_DIRECT", 100L, 1L, "EXT_3");

        assertThatThrownBy(() -> cooperative.createPublished("SUP_1", List.of(first, second), 1L))
                .isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class)
                .hasMessageContainingAll("SKU_3", "启用匹配的履约能力");
        assertThat(commercialWriteState()).usingRecursiveComparison().isEqualTo(before);
    }

    @Test void reverseSkuBatchCommitsMatchingSnapshotsAndReturnsOffersInRequestOrder() {
        var sku = context.getBean(PlatformSkuMapper.class).selectById(1L);
        sku.setStatus(CatalogEntityStatus.DRAFT.getCode());
        for (long id : List.of(2L, 3L)) {
            sku.setId(id); sku.setSkuCode("SKU_" + id);
            context.getBean(PlatformSkuMapper.class).insert(sku);
        }
        var highId = new SupplierCooperativeProductService.DraftLine("SKU_3", "FIXED", 8_300L,
                null, null, "API_DIRECT", 100L, 1L, "EXT_3");
        var lowId = new SupplierCooperativeProductService.DraftLine("SKU_2", "FIXED", 8_100L,
                null, null, "API_DIRECT", 100L, 1L, "EXT_2");

        var saved = cooperative.createPublished("SUP_1", List.of(highId, lowId), 1L);

        var versions = context.getBean(SupplierOfferVersionMapper.class);
        var rows = saved.stream().map(offers::selectByNo).toList();
        assertThat(rows).extracting(SupplierOfferDO::getPlatformSkuId).containsExactly(3L, 2L);
        assertThat(rows.stream().map(row -> versions.selectById(row.getCurrentVersionId())))
                .extracting(SupplierOfferVersionDO::getSupplierSettlementUnitPrice).containsExactly(8_300L, 8_100L);
    }

    @Test void persistedPreparationRetriesOnNewEngineAndUsesLatestRevisionWithoutChangingHistory() throws Exception {
        cooperative.updateCommercial("SUP_1", offerNo, line(8100L), 1L);
        publication.requestMaterialization(1L, "fixture-technical-change-1", 1L);
        cooperative.updateCommercial("SUP_1", offerNo, line(8200L), 1L);
        publication.requestMaterialization(1L, "fixture-technical-change-2", 1L);
        var frozenVersions = jdbc.queryForList("SELECT * FROM sc_supplier_offer_version ORDER BY id");
        Long oldVersion = offer().getCurrentVersionId();
        jdbc.update("UPDATE sc_supplier_connector SET current_version_id=999999 WHERE id=1");
        assertThat(consumeDueTasks()).hasSize(2);
        assertThat(cost()).isEqualTo(8200L);
        assertShelf(CatalogEntityStatus.ACTIVE, null, null);
        assertThat(offer().getCurrentVersionId()).isEqualTo(oldVersion);
        assertThat(jdbc.queryForList("SELECT * FROM sc_supplier_offer_version ORDER BY id")).isEqualTo(frozenVersions);
        // 新版本已发布但未消费其任务；只让新引擎接续持久化的旧重试。
        jdbc.update("UPDATE sc_supplier_connector SET current_version_id=1 WHERE id=1");
        connector(2, false);
        jdbc.update("UPDATE sc_supplier_connector_capability SET enabled=1 WHERE connector_version_id=2");
        jdbc.update("UPDATE sc_timer_task SET next_fire_at=NOW(3)+INTERVAL 1 HOUR WHERE status=?",
                com.aifuli.module.supplychain.infrastructure.timer.dal.mysql.TimerTaskMapper.STATUS_PENDING);
        assertThat(eligibility.resolveEligibleCandidates(1L, context.getBean(SupplyChainDatabaseClock.class).now())).isEmpty();
        jdbc.update("UPDATE sc_timer_task SET next_fire_at=NOW(3) WHERE task_type=? AND status=?",
                SupplierOfferMaterializationTimerHandler.TASK_TYPE,
                com.aifuli.module.supplychain.infrastructure.timer.dal.mysql.TimerTaskMapper.STATUS_RETRY);
        var properties = new TimerEngineProperties();
        properties.setScanInterval(java.time.Duration.ofMillis(20));
        var restarted = new TimerEngineLifecycle(context.getBean(TimerClaimService.class),
                context.getBean(PersistentTimerHandlerRegistry.class), context.getBean(ObjectMapper.class),
                properties, context.getBean(SupplyChainDatabaseClock.class));
        restarted.start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (jdbc.queryForObject("SELECT COUNT(*) FROM sc_timer_task WHERE task_type=? AND attempt_count>0 AND status<>?", Long.class,
                    SupplierOfferMaterializationTimerHandler.TASK_TYPE,
                    com.aifuli.module.supplychain.infrastructure.timer.dal.mysql.TimerTaskMapper.STATUS_COMPLETED) > 0
                    && System.nanoTime() < deadline) Thread.sleep(30);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_timer_task WHERE task_type=? AND attempt_count>0 AND status<>?", Long.class,
                    SupplierOfferMaterializationTimerHandler.TASK_TYPE,
                    com.aifuli.module.supplychain.infrastructure.timer.dal.mysql.TimerTaskMapper.STATUS_COMPLETED)).isZero();
        } finally { restarted.stop(); }
        var current = context.getBean(SupplierOfferVersionMapper.class).selectById(offer().getCurrentVersionId());
        assertThat(current.getCommercialRevision()).isEqualTo(3L);
        assertThat(current.getSupplierSettlementUnitPrice()).isEqualTo(8200L);
        assertThat(current.getConnectorVersionId()).isEqualTo(2L);
        assertThat(jdbc.queryForList("SELECT * FROM sc_supplier_offer_version ORDER BY id")).hasSize(4)
                .containsAll(frozenVersions);
        assertThat(eligibility.resolveEligibleCandidates(1L, context.getBean(SupplyChainDatabaseClock.class).now())).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_timer_execution WHERE status=?", Long.class,
                com.aifuli.module.supplychain.infrastructure.timer.dal.mysql.TimerTaskMapper.STATUS_RETRY)).isEqualTo(2L);
        Long taskCount = jdbc.queryForObject("SELECT COUNT(*) FROM sc_timer_task", Long.class);
        publication.requestMaterialization(1L, "fixture-technical-change-2", 1L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_timer_task", Long.class)).isEqualTo(taskCount);
        assertShelf(CatalogEntityStatus.ACTIVE, null, null);
    }

    @Test void missingConnectorPreparationExhaustsDurableBudgetWithoutChangingCommercialShelf() throws Exception {
        legacyPendingExecutionFixture();
        publication.requestMaterialization(1L, "fixture-old-deferred-execution", 1L);
        jdbc.update("UPDATE sc_supplier_connector SET current_version_id=NULL WHERE id=1");
        var properties = new TimerEngineProperties();
        properties.setScanInterval(java.time.Duration.ofMillis(20));
        properties.setBackoffBase(java.time.Duration.ofMillis(10));
        properties.setBackoffMax(java.time.Duration.ofMillis(10));
        var engine = new TimerEngineLifecycle(context.getBean(TimerClaimService.class),
                context.getBean(PersistentTimerHandlerRegistry.class), context.getBean(ObjectMapper.class),
                properties, context.getBean(SupplyChainDatabaseClock.class));
        engine.start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (jdbc.queryForObject("SELECT status FROM sc_timer_task WHERE task_type=?", Short.class,
                    SupplierOfferMaterializationTimerHandler.TASK_TYPE)
                    != com.aifuli.module.supplychain.infrastructure.timer.dal.mysql.TimerTaskMapper.STATUS_DEAD
                    && System.nanoTime() < deadline) Thread.sleep(30);
            assertThat(jdbc.queryForObject("SELECT status FROM sc_timer_task WHERE task_type=?", Short.class,
                    SupplierOfferMaterializationTimerHandler.TASK_TYPE))
                    .isEqualTo(com.aifuli.module.supplychain.infrastructure.timer.dal.mysql.TimerTaskMapper.STATUS_DEAD);
        } finally { engine.stop(); }
        int maxAttempts = context.getBean(PersistentTimerHandlerRegistry.class).maxAttempts(SupplierOfferMaterializationTimerHandler.TASK_TYPE);
        assertThat(jdbc.queryForObject("SELECT attempt_count FROM sc_timer_task WHERE task_type=?", Integer.class,
                SupplierOfferMaterializationTimerHandler.TASK_TYPE)).isEqualTo(maxAttempts);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_timer_execution", Integer.class)).isEqualTo(maxAttempts);
        assertThat(offer().getCurrentVersionId()).isNull();
        assertThat(cost()).isEqualTo(9500L);
        assertShelf(CatalogEntityStatus.ACTIVE, null, null);

        var deadTasks = jdbc.queryForList("SELECT * FROM sc_timer_task ORDER BY id");
        var attempts = jdbc.queryForList("SELECT * FROM sc_timer_execution ORDER BY id");
        long unavailableVersion = offer().getVersion();
        assertThatThrownBy(() -> publication.rematerialize(offerNo, unavailableVersion, 77L,
                "依赖未修复时不能恢复", "recovery-test")).isInstanceOf(IllegalStateException.class);
        assertThat(offer().getCurrentVersionId()).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE event_type=?",
                Long.class, "SUPPLIER_OFFER_MATERIALIZATION_RECOVERED")).isZero();
        // 恢复真实技术依赖后仍不重置历史任务；正常HTTP命令只准备执行快照，绝不创建订单。
        connector(2, false);
        jdbc.update("UPDATE sc_supplier_connector_capability SET enabled=1 WHERE connector_version_id=2");
        SupplierOfferDO before = offer();
        var controller = new com.aifuli.module.supplychain.interfaceapi.admin.SupplierConfigurationAdminController(
                null, null, null, null, null, publication);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        var user = new com.aifuli.framework.security.core.LoginUser();
        user.setId(77L); user.setUserType(2);
        com.aifuli.framework.security.core.util.SecurityFrameworkUtils.setLoginUser(user,
                new org.springframework.mock.web.MockHttpServletRequest());
        try {
            String response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                            "/supply-chain/supplier-config/offers/rematerialize")
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content(new ObjectMapper().writeValueAsString(Map.of("offerNo", offerNo,
                            "expectedOfferVersion", before.getVersion(), "reason", "白名单修复后恢复"))))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(new ObjectMapper().readTree(response).path("code").asInt()).isZero();
            var after = offer();
            assertThat(after.getCurrentVersionId()).isNotNull();
            assertThat(after.getCommercialRevision()).isEqualTo(before.getCommercialRevision());
            assertThat(after.getDraftUnitPrice()).isEqualTo(before.getDraftUnitPrice());
            assertThat(after.getStatus()).isEqualTo(before.getStatus());
            assertThat(jdbc.queryForList("SELECT * FROM sc_timer_execution ORDER BY id")).isEqualTo(attempts);
            assertThat(jdbc.queryForList("SELECT * FROM sc_timer_task ORDER BY id").subList(0, deadTasks.size()))
                    .isEqualTo(deadTasks);
            String audit = jdbc.queryForObject("SELECT payload_json FROM sc_outbox_event WHERE event_type=?",
                    String.class, "SUPPLIER_OFFER_MATERIALIZATION_RECOVERED");
            assertThat(new ObjectMapper().readTree(audit).path("operatorId").asLong()).isEqualTo(77L);
            assertThat(new ObjectMapper().readTree(audit).path("reason").asText()).isEqualTo("白名单修复后恢复");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_b_order", Long.class)).isZero();
            assertThat(eligibility.resolveEligibleCandidates(1L, context.getBean(SupplyChainDatabaseClock.class).now()))
                    .hasSize(1);
            var versions = jdbc.queryForList("SELECT * FROM sc_supplier_offer_version ORDER BY id");
            assertThatThrownBy(() -> publication.rematerialize(offerNo, before.getVersion(), 77L,
                    "迟到命令不得覆盖", "recovery-test")).isInstanceOf(IllegalStateException.class);
            assertThat(jdbc.queryForList("SELECT * FROM sc_supplier_offer_version ORDER BY id")).isEqualTo(versions);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE event_type=?",
                    Long.class, "SUPPLIER_OFFER_MATERIALIZATION_RECOVERED")).isEqualTo(1L);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void disconnectedExternalCodeTransferRecoversButLegacyUnpublishedDraftCannotReleaseBinding(boolean legacyOwner) {
        var secondSku = context.getBean(PlatformSkuMapper.class).selectById(1L);
        secondSku.setId(2L); secondSku.setSkuCode("SKU_2");
        context.getBean(PlatformSkuMapper.class).insert(secondSku);
        String second = cooperative.createPublished("SUP_1", List.of(new SupplierCooperativeProductService.DraftLine(
                "SKU_2", "FIXED", 9000L, null, null, "API_DIRECT", 100L, 1L, "Y")), 1L).getFirst();
        assertThat(consumeDueTasks()).isEmpty();
        var frozen = jdbc.queryForList("SELECT * FROM sc_supplier_offer_version ORDER BY id");
        Long secondId = offers.selectByNo(second).getId();
        context.getBean(ConnectorPublicationService.class).retire(new ConnectorPublicationService.RetireConnectorVersionCommand(
                "CON_1", 1L, 1L, "测试断连改码", "trace", null, null));
        var changeOwner = new SupplierCooperativeProductService.DraftLine(
                "SKU_2", "FIXED", 9100L, null, null, "API_DIRECT", 100L, 1L, "Z");
        assertThatThrownBy(() -> cooperative.updateCommercial("SUP_1", second, changeOwner, 1L))
                .isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class).hasMessageContaining("连接器");
        assertThat(offers.selectByNo(second).getExternalSkuCode()).isEqualTo("Y");
        assertThat(offers.selectByNo(second).getCommercialRevision()).isEqualTo(1L);
        // 模拟旧异步写实例留下的滞后技术绑定；本次发布不能先行消费任务替原拥有者释放编码。
        if (legacyOwner) {
            // NULL历史的身份Z只是未发布草稿，真实商业权威仍是版本Y，不能被技术回收。
            jdbc.update("UPDATE sc_supplier_offer SET external_sku_code='Z',commercial_revision=NULL WHERE offer_no=?", second);
            jdbc.update("UPDATE sc_supplier_offer_version SET commercial_revision=NULL WHERE id=?", offers.selectByNo(second).getCurrentVersionId());
            frozen = jdbc.queryForList("SELECT * FROM sc_supplier_offer_version ORDER BY id");
        } else {
            jdbc.update("UPDATE sc_supplier_offer SET external_sku_code='Z',commercial_revision=2 WHERE offer_no=?", second);
        }
        var transfer = new SupplierCooperativeProductService.DraftLine(
                "SKU_1", "FIXED", 8200L, null, null, "API_DIRECT", 100L, 1L, "Y");
        assertThat(jdbc.queryForObject("SELECT offer_id FROM sc_supplier_external_sku_binding WHERE external_sku_code='Y'", Long.class)).isEqualTo(secondId);
        connector(2, false);
        jdbc.update("UPDATE sc_supplier_connector_capability SET enabled=1 WHERE connector_version_id=2");
        if (legacyOwner) {
            assertThatThrownBy(() -> cooperative.updateCommercial("SUP_1", offerNo, transfer, 1L))
                    .isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class).hasMessageContaining("占用");
            assertThat(offer().getDraftUnitPrice()).isEqualTo(9500L);
            assertThat(jdbc.queryForObject("SELECT offer_id FROM sc_supplier_external_sku_binding WHERE external_sku_code='Y'", Long.class)).isEqualTo(secondId);
        } else {
            cooperative.updateCommercial("SUP_1", offerNo, transfer, 1L);
            assertThat(offer().getDraftUnitPrice()).isEqualTo(8200L);
            assertThat(jdbc.queryForObject("SELECT offer_id FROM sc_supplier_external_sku_binding WHERE external_sku_code='Y'", Long.class)).isEqualTo(offer().getId());
        }
        for (var row : frozen) assertThat(jdbc.queryForMap("SELECT * FROM sc_supplier_offer_version WHERE id=?", row.get("id"))).isEqualTo(row);
        assertShelf(CatalogEntityStatus.ACTIVE, null, null);
    }

    @Test void missingCapabilitiesRejectSaveAndNewConnectorRestoresExistingExecutionAutomatically() {
        jdbc.update("UPDATE sc_supplier_connector_capability SET enabled=0 WHERE connector_version_id=1");
        var before = commercialWriteState();
        assertThatThrownBy(() -> cooperative.updateCommercial("SUP_1", offerNo, line(8000L), 1L))
                .isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class)
                .hasMessageContainingAll("SKU_1", "启用匹配的履约能力");
        assertThat(commercialWriteState()).usingRecursiveComparison().isEqualTo(before);
        assertThat(cost()).isEqualTo(9500L);
        assertShelf(CatalogEntityStatus.ACTIVE, null, null);
        connector(2);
        var snapshot = context.getBean(SupplierOfferVersionMapper.class).selectById(offer().getCurrentVersionId());
        assertThat(snapshot.getCommercialRevision()).isEqualTo(1L);
        assertThat(snapshot.getSupplierSettlementUnitPrice()).isEqualTo(9500L);
        assertThat(snapshot.getConnectorVersionId()).isEqualTo(2L);
        assertThat(snapshot.getInventorySourceId()).isNotNull();
    }

    @Test void inventoryActivationMaterializesMissingSnapshotAndReusesAlreadyMatchingSnapshot() {
        legacyPendingExecutionFixture();
        String sourceNo = jdbc.queryForObject("SELECT source_no FROM sc_inventory_source", String.class);
        jdbc.update("UPDATE sc_inventory_source SET status=? WHERE source_no=?", InventorySourceStatus.DRAFT.getCode(), sourceNo);
        var source = context.getBean(InventorySourceMapper.class).selectByNo(sourceNo);
        publication.activateInventorySource(sourceNo, source.getVersion(), 1L);
        assertThat(consumeDueTasks()).isEmpty();
        Long snapshot = offer().getCurrentVersionId();
        assertThat(snapshot).isNotNull();
        assertThat(context.getBean(SupplierOfferVersionMapper.class).selectById(snapshot).getInventorySourceId()).isEqualTo(source.getId());
        String another = publication.createRemoteOnDemandInventory(new SupplierOfferPublicationService.CreateInventorySourceCommand(
                "SUP_1", "SKU_1", "UNUSED", 1L));
        publication.activateInventorySource(another, 0L, 1L);
        assertThat(consumeDueTasks()).isEmpty();
        assertThat(offer().getCurrentVersionId()).isEqualTo(snapshot);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_offer_version", Long.class)).isEqualTo(2L);
        assertThat(offer().getCommercialRevision()).isEqualTo(1L);
    }

    @Test void lastNormalSupplierExitUnshelvesButRecoveryAndNewSupplyNeverRestoreInactiveSku() {
        secondSupplier();
        String second = cooperative.createPublished("SUP_2", List.of(line(9000L)), 1L).getFirst();
        cooperative.retire("SUP_1", offerNo, 1L);
        assertShelf(CatalogEntityStatus.ACTIVE, null, null);
        assertThat(cost()).isEqualTo(9000L);
        context.getBean(SupplierProfileCommandService.class).changeStatus("SUP_2", SupplierStatus.SUSPENDED, 1L);
        assertShelf(CatalogEntityStatus.INACTIVE, UnshelveMode.SYSTEM_UNSHELVE.getCode(), SkuUnshelveReason.NO_NORMAL_SUPPLIER.name());
        assertThat(cost()).isNull();
        context.getBean(SupplierProfileCommandService.class).changeStatus("SUP_2", SupplierStatus.ACTIVE, 1L);
        cooperative.updateCommercial("SUP_2", second, line(8500L), 1L);
        cooperative.createPublished("SUP_1", List.of(line(8000L)), 1L);
        assertShelf(CatalogEntityStatus.INACTIVE, UnshelveMode.SYSTEM_UNSHELVE.getCode(), SkuUnshelveReason.NO_NORMAL_SUPPLIER.name());
        assertThat(cost()).isEqualTo(8000L);
    }

    @Test void manualInactiveReasonSurvivesCommercialSaveAndSupplierTechnicalRecovery() {
        context.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService.class)
                .changeSkuStatus("SKU_1", CatalogEntityStatus.INACTIVE, 1L);
        cooperative.updateCommercial("SUP_1", offerNo, line(8000L), 1L);
        secondSupplier(); cooperative.createPublished("SUP_2", List.of(line(8500L)), 1L);
        supplierStatus(SupplierStatus.SUSPENDED); supplierStatus(SupplierStatus.ACTIVE);
        connector(2);
        assertThat(offer().getCurrentVersionId()).isNotNull();
        assertShelf(CatalogEntityStatus.INACTIVE, UnshelveMode.MANUAL_UNSHELVE.getCode(), SkuUnshelveReason.MANUAL.name());
    }

    @Test void legacyUnpublishedIdentityNeverActivatesOnTechnicalRecoveryAndRequiresExplicitSave() {
        legacyPendingExecutionFixture();
        jdbc.update("UPDATE sc_supplier_offer SET commercial_revision=NULL,status=? WHERE offer_no=?", OfferStatus.SUSPENDED.getCode(), offerNo);
        jdbc.update("UPDATE sc_platform_sku SET status=? WHERE id=1", CatalogEntityStatus.DRAFT.getCode());
        connector(2);
        assertThat(cost()).isNull();
        assertThat(offer().getCommercialRevision()).isNull();
        assertThat(offer().getCurrentVersionId()).isNull();
        assertShelf(CatalogEntityStatus.DRAFT, null, null);
        cooperative.updateCommercial("SUP_1", offerNo, line(8000L), 1L);
        assertShelf(CatalogEntityStatus.ACTIVE, null, null);
        assertThat(cost()).isEqualTo(8000L);
        assertThat(offer().getCommercialRevision()).isEqualTo(1L);
        assertThat(consumeDueTasks()).isEmpty();
        assertThat(offer().getCurrentVersionId()).isNotNull();
    }

    @Test void legacyPublishedIdentityUsesRealVersionNotUnpublishedDraftUntilExplicitSave() {
        legacyPublishedFixture();
        Long oldVersion = offer().getCurrentVersionId();
        var frozen = jdbc.queryForMap("SELECT * FROM sc_supplier_offer_version WHERE id=?", oldVersion);
        jdbc.update("UPDATE sc_supplier_offer SET draft_unit_price=1000 WHERE offer_no=?", offerNo);
        assertThat(cost()).isEqualTo(9500L);
        connector(2);
        assertThat(offer().getCurrentVersionId()).isEqualTo(oldVersion);
        assertThat(cost()).isEqualTo(9500L);
        cooperative.updateCommercial("SUP_1", offerNo, line(8000L), 1L);
        assertThat(cost()).isEqualTo(8000L);
        assertThat(offer().getCommercialRevision()).isEqualTo(1L);
        assertThat(jdbc.queryForMap("SELECT * FROM sc_supplier_offer_version WHERE id=?", oldVersion)).isEqualTo(frozen);
    }

    private static volatile CountDownLatch supplyWriterReachedSku;

    /** 等待者先读旧正常供给，再经真实SKU锁等待，专门覆盖RC与MyBatis一级缓存重读。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void differentSupplierConcurrentExitsSerializeAtSkuAndLastCommitUnshelves(boolean suspend) throws Exception {
        secondSupplier();
        String second = cooperative.createPublished("SUP_2", List.of(line(9000L)), 1L).getFirst();
        var held = new CountDownLatch(1); var waiting = new CountDownLatch(1);
        supplyWriterReachedSku = waiting;
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(tx -> {
                if (suspend) supplierStatus(SupplierStatus.SUSPENDED); else cooperative.retire("SUP_1", offerNo, 1L);
                held.countDown(); await(waiting);
            }));
            assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
            var last = pool.submit(() -> transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(tx -> {
                assertThat(eligibility.hasNormalSupply(1L, context.getBean(SupplyChainDatabaseClock.class).now())).isTrue();
                Thread.currentThread().setName("waiting-supply-writer");
                if (suspend) context.getBean(SupplierProfileCommandService.class).changeStatus("SUP_2", SupplierStatus.SUSPENDED, 1L);
                else cooperative.retire("SUP_2", second, 1L);
            }));
            first.get(20, TimeUnit.SECONDS); last.get(20, TimeUnit.SECONDS);
            assertShelf(CatalogEntityStatus.INACTIVE, UnshelveMode.SYSTEM_UNSHELVE.getCode(), SkuUnshelveReason.NO_NORMAL_SUPPLIER.name());
            assertThat(eligibility.hasNormalSupply(1L, context.getBean(SupplyChainDatabaseClock.class).now())).isFalse();
            assertThat(cost()).isNull();
        } finally { waiting.countDown(); supplyWriterReachedSku = null; pool.shutdownNow(); }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void concurrentExitAndAdditionFollowSkuLockCommitOrderWithoutRestoringInactive(boolean addFirst) throws Exception {
        secondSupplier();
        var held = new CountDownLatch(1); var waiting = new CountDownLatch(1);
        supplyWriterReachedSku = waiting;
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(tx -> {
                if (addFirst) cooperative.createPublished("SUP_2", List.of(line(9000L)), 1L);
                else cooperative.retire("SUP_1", offerNo, 1L);
                held.countDown(); await(waiting);
            }));
            assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
            var last = pool.submit(() -> {
                Thread.currentThread().setName("waiting-supply-writer");
                if (addFirst) cooperative.retire("SUP_1", offerNo, 1L);
                else cooperative.createPublished("SUP_2", List.of(line(9000L)), 1L);
            });
            first.get(20, TimeUnit.SECONDS); last.get(20, TimeUnit.SECONDS);
            if (addFirst) assertShelf(CatalogEntityStatus.ACTIVE, null, null);
            else assertShelf(CatalogEntityStatus.INACTIVE, UnshelveMode.SYSTEM_UNSHELVE.getCode(), SkuUnshelveReason.NO_NORMAL_SUPPLIER.name());
            assertThat(cost()).isEqualTo(9000L);
        } finally { waiting.countDown(); supplyWriterReachedSku = null; pool.shutdownNow(); }
    }

    /**
     * 人工恢复与最后供给退出必须由同一SKU锁决定先后；等待者的锁前商业查询不能覆盖提交后事实。
     * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#8-事务并发与所有权。
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void concurrentLastExitAndManualActivationNeverLeaveActiveSkuWithoutSupply(boolean activateFirst) throws Exception {
        var catalog = context.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService.class);
        catalog.changeSkuStatus("SKU_1", CatalogEntityStatus.INACTIVE, 1L);
        var held = new CountDownLatch(1); var waiting = new CountDownLatch(1);
        supplyWriterReachedSku = waiting;
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(tx -> {
                if (activateFirst) catalog.changeSkuStatus("SKU_1", CatalogEntityStatus.ACTIVE, 1L);
                else cooperative.retire("SUP_1", offerNo, 1L);
                held.countDown(); await(waiting);
            }));
            assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
            var last = pool.submit(() -> transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(tx -> {
                assertThat(eligibility.hasNormalSupply(1L, context.getBean(SupplyChainDatabaseClock.class).now())).isTrue();
                Thread.currentThread().setName("waiting-supply-writer");
                if (activateFirst) cooperative.retire("SUP_1", offerNo, 1L);
                else {
                    assertThatThrownBy(() -> catalog.changeSkuStatus("SKU_1", CatalogEntityStatus.ACTIVE, 1L))
                            .isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class)
                            .hasMessageContaining("正常合作供应商");
                    // 真实业务拒绝会标记参与事务回滚；测试外层同样回滚，不将其误报为提交失败。
                    tx.setRollbackOnly();
                }
            }));
            first.get(20, TimeUnit.SECONDS); last.get(20, TimeUnit.SECONDS);
            assertShelf(CatalogEntityStatus.INACTIVE,
                    activateFirst ? UnshelveMode.SYSTEM_UNSHELVE.getCode() : UnshelveMode.MANUAL_UNSHELVE.getCode(),
                    activateFirst ? SkuUnshelveReason.NO_NORMAL_SUPPLIER.name() : SkuUnshelveReason.MANUAL.name());
            assertThat(eligibility.hasNormalSupply(1L, context.getBean(SupplyChainDatabaseClock.class).now())).isFalse();
            assertThat(cost()).isNull();
        } finally { waiting.countDown(); supplyWriterReachedSku = null; pool.shutdownNow(); }
    }

    @Test void commercialSaveImmediatelyChangesExecutionAndRetainsFrozenQuote() throws Exception {
        assertThat(offer().getStatus()).isEqualTo(OfferStatus.PUBLISHED.getCode());
        assertThat(offer().getCommercialRevision()).isEqualTo(1L);
        assertThat(cost()).isEqualTo(9500L);
        assertThat(offer().getCurrentVersionId()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_inventory_source", Long.class)).isEqualTo(1L);
        seedBuyerAndProjectPricing();
        var quotes = context.getBean(StandardPricingQuoteService.class);
        var frozen = quotes.freezeForProject(new ProjectQuoteKeyContext(1L,1L,1L,"FROZEN",1));
        var frozenRows = jdbc.queryForList("SELECT * FROM sc_standard_pricing_quote");
        Long first = offer().getCurrentVersionId();
        assertThat(first).isNotNull();
        var firstSnapshot = jdbc.queryForMap("SELECT * FROM sc_supplier_offer_version WHERE id=?", first);
        cooperative.updateCommercial("SUP_1",offerNo,line(9600L),1L);
        assertThat(cost()).isEqualTo(9600L);
        assertThat(offer().getCommercialRevision()).isEqualTo(2L);
        assertThat(eligibility.resolveEligibleCandidates(1L, context.getBean(SupplyChainDatabaseClock.class).now())).hasSize(1);
        assertThat(offer().getCurrentVersionId()).isNotEqualTo(first);
        var current = context.getBean(SupplierOfferVersionMapper.class).selectById(offer().getCurrentVersionId());
        assertThat(current.getCommercialRevision()).isEqualTo(2L);
        assertThat(current.getSupplierSettlementUnitPrice()).isEqualTo(9600L);
        assertThat(jdbc.queryForMap("SELECT * FROM sc_supplier_offer_version WHERE id=?", first)).isEqualTo(firstSnapshot);
        assertThat(jdbc.queryForList("SELECT * FROM sc_standard_pricing_quote")).isEqualTo(frozenRows);
        var replay = quotes.freezeForProject(new ProjectQuoteKeyContext(1L,1L,1L,"FROZEN",1));
        assertThat(replay).usingRecursiveComparison().ignoringFields("taxMetadataJson").isEqualTo(frozen);
        // MySQL JSON回读会规范化空白；冻结税务事实逐字段比较，不能要求序列化空白不变。
        var json = context.getBean(ObjectMapper.class);
        assertThat(json.readTree(replay.taxMetadataJson())).isEqualTo(json.readTree(frozen.taxMetadataJson()));
        Long published = offer().getCurrentVersionId();
        Long binding = jdbc.queryForObject("SELECT offer_version_id FROM sc_supplier_external_sku_binding WHERE offer_id=?",Long.class,offer().getId());
        cooperative.retire("SUP_1",offerNo,1L);
        assertThat(cost()).isNull();
        assertThat(offer().getCurrentVersionId()).isEqualTo(published);
        assertThat(jdbc.queryForObject("SELECT offer_version_id FROM sc_supplier_external_sku_binding WHERE offer_id=?",Long.class,offer().getId())).isEqualTo(binding);
        offerNo = cooperative.createPublished("SUP_1",List.of(line(9600L)),1L).getFirst();
        assertThat(cost()).isEqualTo(9600L);
        assertThat(jdbc.queryForObject("SELECT unavailable_reason FROM sc_platform_sku_pricing WHERE platform_sku_id=1",String.class)).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_inventory_source",Long.class)).isEqualTo(1L);
        assertShelf(CatalogEntityStatus.INACTIVE, UnshelveMode.SYSTEM_UNSHELVE.getCode(), SkuUnshelveReason.NO_NORMAL_SUPPLIER.name());
    }
    @Test void scopeTypeEditRetiresPublishedOfferAndInvalidatesCostWithoutChangingFrozenVersion() {
        var frozen = jdbc.queryForList("SELECT * FROM sc_supplier_offer_version WHERE offer_id=?", offer().getId());
        Long version = offer().getCurrentVersionId();
        Long pricingBefore = jdbc.queryForObject("SELECT current_version_id FROM sc_platform_sku_pricing WHERE platform_sku_id=1", Long.class);
        assertThat(cost()).isEqualTo(9500L);
        editScopeType();
        assertThat(offer().getStatus()).isEqualTo(OfferStatus.RETIRED.getCode());
        assertThat(offer().getCurrentVersionId()).isEqualTo(version);
        assertThat(cost()).isNull();
        assertShelf(CatalogEntityStatus.INACTIVE, UnshelveMode.SYSTEM_UNSHELVE.getCode(), SkuUnshelveReason.NO_NORMAL_SUPPLIER.name());
        assertThat(jdbc.queryForObject("SELECT current_version_id FROM sc_platform_sku_pricing WHERE platform_sku_id=1", Long.class)).isNotEqualTo(pricingBefore);
        assertThat(jdbc.queryForObject("SELECT v.supply_price_cents FROM sc_platform_sku_pricing p JOIN sc_platform_sku_pricing_version v ON p.current_version_id=v.id WHERE p.platform_sku_id=1", Long.class)).isNull();
        assertThat(jdbc.queryForList("SELECT * FROM sc_supplier_offer_version WHERE offer_id=?", offer().getId())).isEqualTo(frozen);
    }

    /** 删除配置后重加不能恢复旧关系，重新选品产生新身份，历史履约版本仍可追溯。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void deletingScopeRetiresOffersAndReaddingDoesNotRestoreThem(boolean published) {
        if (!published) {
            legacyPendingExecutionFixture();
            jdbc.update("UPDATE sc_supplier_offer SET status=? WHERE offer_no=?", OfferStatus.SUSPENDED.getCode(), offerNo);
        }
        var original = offer();
        var frozen = jdbc.queryForList("SELECT * FROM sc_supplier_offer_version WHERE offer_id=?", original.getId());
        var scopes = context.getBean(SupplierSupplyScopeService.class);

        scopes.replaceAll("SUP_1", List.of(), 7L);

        assertThat(offer().getStatus()).isEqualTo(OfferStatus.RETIRED.getCode());
        assertThat(offer().getUpdatedBy()).isEqualTo(7L);
        assertThat(offer().getSupplyScopeId()).isEqualTo(original.getSupplyScopeId());
        assertThat(offer().getCurrentVersionId()).isEqualTo(original.getCurrentVersionId());
        assertThat(offer().getDraftUnitPrice()).isEqualTo(9500L);
        assertThat(scopes.list("SUP_1")).isEmpty();
        assertThat(cooperative.page("SUP_1", null, null, null, 1, 20).getTotal()).isZero();
        assertThat(cost()).isNull();
        assertThat(jdbc.queryForObject("SELECT v.supply_price_cents FROM sc_platform_sku_pricing p JOIN sc_platform_sku_pricing_version v ON p.current_version_id=v.id WHERE p.platform_sku_id=1", Long.class)).isNull();

        scopes.replaceAll("SUP_1", List.of(new SupplierSupplyScopeService.ScopeLine(
                "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD", List.of("API_DIRECT"), 100L, 1L)), 7L);
        assertThat(scopes.list("SUP_1").getFirst().getId()).isNotEqualTo(original.getSupplyScopeId());
        assertThat(cooperative.page("SUP_1", null, null, null, 1, 20).getTotal()).isZero();
        assertThat(cooperative.page("SUP_1", null, "EQUITY_PRODUCT", null, 1, -1).getList()).isEmpty();
        assertThat(offer().getStatus()).isEqualTo(OfferStatus.RETIRED.getCode());
        assertThat(cost()).isNull();
        assertThat(jdbc.queryForList("SELECT * FROM sc_supplier_offer_version WHERE offer_id=?", original.getId())).isEqualTo(frozen);

        String replacement = cooperative.createPublished("SUP_1", List.of(line(9600L)), 7L).getFirst();
        assertThat(replacement).isNotEqualTo(offerNo);
        assertThat(offers.selectByNo(replacement).getId()).isNotEqualTo(original.getId());
        assertThat(cooperative.page("SUP_1", null, "EQUITY_PRODUCT", null, 1, 20).getList())
                .extracting(SupplierCooperativeProductService.OfferListItem::offerNo).containsExactly(replacement);
        assertThat(offer().getStatus()).isEqualTo(OfferStatus.RETIRED.getCode());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void scopeSaveRollsBackConfigurationOffersAndPricingWhenSynchronousRecalculationFails(boolean delete) {
        var before = jdbc.queryForList("SELECT * FROM sc_supplier_offer");
        var scopeBefore = jdbc.queryForList("SELECT * FROM sc_supplier_supply_scope");
        var pricingBefore = jdbc.queryForList("SELECT * FROM sc_platform_sku_pricing");
        Long versionsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version", Long.class);
        failScopePricing = true;
        try {
            assertThatThrownBy(() -> {
                if (delete) context.getBean(SupplierSupplyScopeService.class).replaceAll("SUP_1", List.of(), 1L);
                else editScopeType();
            }).isInstanceOf(IllegalStateException.class).hasMessageContaining("fixture pricing failure");
        } finally { failScopePricing = false; }
        assertThat(jdbc.queryForList("SELECT * FROM sc_supplier_offer")).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT * FROM sc_supplier_supply_scope")).isEqualTo(scopeBefore);
        assertThat(jdbc.queryForList("SELECT * FROM sc_platform_sku_pricing")).isEqualTo(pricingBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version", Long.class)).isEqualTo(versionsBefore);
    }

    @Test void failingScopeInsertAfterRetirementRestoresDeletedModesAndPricingHistory() {
        context.getBean(SupplierSupplyScopeService.class).replaceAll("SUP_1", List.of(new SupplierSupplyScopeService.ScopeLine(
                1L, "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD", List.of("API_DIRECT"), 100L, 1L)), 1L);
        var before = jdbc.queryForList("SELECT * FROM sc_supplier_offer");
        var scopesBefore = jdbc.queryForList("SELECT * FROM sc_supplier_supply_scope");
        var modesBefore = jdbc.queryForList("SELECT * FROM sc_supplier_supply_scope_mode WHERE supply_scope_id=1");
        var pricesBefore = jdbc.queryForList("SELECT * FROM sc_platform_sku_pricing");
        Long versionsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version", Long.class);
        // 仅独占测试库注入约束，模拟配置重建后段失败；不需要SUPER权限、不更改生产DDL。
        jdbc.execute("ALTER TABLE sc_supplier_supply_scope ADD CONSTRAINT fixture_reject_scope CHECK (product_type<>'MOVIE')");
        try {
            assertThatThrownBy(this::editScopeType).hasStackTraceContaining("fixture_reject_scope");
        } finally { jdbc.execute("ALTER TABLE sc_supplier_supply_scope DROP CHECK fixture_reject_scope"); }
        assertThat(jdbc.queryForList("SELECT * FROM sc_supplier_offer")).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT * FROM sc_supplier_supply_scope")).isEqualTo(scopesBefore);
        assertThat(jdbc.queryForList("SELECT * FROM sc_supplier_supply_scope_mode WHERE supply_scope_id=1")).isEqualTo(modesBefore);
        assertThat(jdbc.queryForList("SELECT * FROM sc_platform_sku_pricing")).isEqualTo(pricesBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version", Long.class)).isEqualTo(versionsBefore);
    }

    @Test void scopeSaveRejectsActualRepeatableReadBeforeWriting() {
        transaction(TransactionDefinition.ISOLATION_REPEATABLE_READ).executeWithoutResult(status -> {
            assertThatThrownBy(this::editScopeType).isInstanceOf(IllegalStateException.class).hasMessageContaining("READ_COMMITTED");
            status.setRollbackOnly();
        });
        assertThat(offer().getStatus()).isEqualTo(OfferStatus.PUBLISHED.getCode());
    }

    @Test void concurrentCreateWaitsForScopeEditAndCannotCreateAgainstOldType() throws Exception {
        cooperative.retire("SUP_1", offerNo, 1L);
        var edited = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var attempting = new CountDownLatch(1);
        var threads = Executors.newFixedThreadPool(2);
        try {
            var saving = threads.submit(() -> transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(status -> {
                editScopeType(); edited.countDown(); await(release);
            }));
            assertThat(edited.await(10, TimeUnit.SECONDS)).isTrue();
            var creating = threads.submit(() -> {
                attempting.countDown();
                return catchThrowable(() -> cooperative.createPublished("SUP_1", List.of(line(9500L)), 1L));
            });
            assertThat(attempting.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> creating.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown(); saving.get(10, TimeUnit.SECONDS);
            assertThat(creating.get(10, TimeUnit.SECONDS)).isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_offer WHERE status<>?", Long.class, OfferStatus.RETIRED.getCode())).isZero();
        } finally { release.countDown(); threads.shutdownNow(); }
    }

    void editScopeType() {
        context.getBean(SupplierSupplyScopeService.class).replaceAll("SUP_1", List.of(new SupplierSupplyScopeService.ScopeLine(
                1L, "EQUITY", "MOVIE", "VIRTUAL_CARD", List.of("API_DIRECT"), 100L, 1L)), 1L);
    }

    private static volatile boolean failScopePricing;

    @Test void oldShelfEndpointsRejectWithMigrationMessageWithoutWriting() {
        var before = jdbc.queryForList("SELECT * FROM sc_supplier_offer");
        var beforeExecution = commercialWriteState();
        for (OfferStatus target : List.of(OfferStatus.PUBLISHED, OfferStatus.SUSPENDED)) {
            assertThatThrownBy(() -> cooperative.changeOfferStatus("SUP_1",offerNo,target,1L))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("SKU");
        }
        assertThatThrownBy(() -> publication.listOnShelf(command()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("合作保存");
        assertThat(jdbc.queryForList("SELECT * FROM sc_supplier_offer")).isEqualTo(before);
        assertThat(commercialWriteState()).usingRecursiveComparison().isEqualTo(beforeExecution);
    }
    @Test void connectorUpgradeAutomaticallyMaterializesNewOfferAndPreservesCommercialRevision() {
        Long first = offer().getCurrentVersionId(); connector(2);
        assertThat(cost()).isEqualTo(9500L);
        assertThat(offer().getCurrentVersionId()).isNotEqualTo(first);
        assertThat(offer().getCommercialRevision()).isEqualTo(1L);
        assertThat(context.getBean(SupplierOfferVersionMapper.class).selectById(offer().getCurrentVersionId()).getConnectorVersionId()).isEqualTo(2L);
        assertThat(jdbc.queryForObject("SELECT connector_version_id FROM sc_supplier_offer_version WHERE id=?",Long.class,first)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT v.supply_price_cents FROM sc_platform_sku_pricing p JOIN sc_platform_sku_pricing_version v ON p.current_version_id=v.id WHERE p.platform_sku_id=1",Long.class)).isEqualTo(9500L);
    }
    @Test void actualOuterRepeatableReadIsRejectedBeforeAnyLifecycleWrite() {
        var before = commercialWriteState();
        var tx = transaction(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.executeWithoutResult(status -> {
            jdbc.queryForObject("SELECT version FROM sc_supplier_offer WHERE offer_no=?",Long.class,offerNo);
            assertThatThrownBy(() -> publication.listOnShelf(command())).isInstanceOf(IllegalStateException.class).hasMessageContaining("READ_COMMITTED");
            status.setRollbackOnly();
        });
        assertThat(commercialWriteState()).usingRecursiveComparison().isEqualTo(before);
    }
    @Test void waitingReadCommittedSaveSeesRetiredConnectorAndPreservesPreviousPrice() throws Exception {
        Long oldVersion = offer().getCurrentVersionId();
        var locked = new CountDownLatch(1); var preRead = new CountDownLatch(1); var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> retire = pool.submit(() -> transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(status -> {
                context.getBean(SupplierMapper.class).selectByIdForUpdate(1L); locked.countDown();
                try { if(!preRead.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("pre-read timeout"); } catch(InterruptedException e){ throw new IllegalStateException(e); }
                context.getBean(ConnectorPublicationService.class).retire(new ConnectorPublicationService.RetireConnectorVersionCommand("CON_1",1L,1L,"测试退役","trace","corr","cause"));
                try { if(!release.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("release timeout"); } catch(InterruptedException e){ throw new IllegalStateException(e); }
            }));
            assertThat(locked.await(10,TimeUnit.SECONDS)).isTrue();
            Future<Throwable> publish = pool.submit(() -> catchThrowable(() -> transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT current_version_id FROM sc_supplier_connector WHERE id=1",Long.class); preRead.countDown();
                cooperative.updateCommercial("SUP_1",offerNo,line(9600L),1L);
            })));
            assertThat(preRead.await(10,TimeUnit.SECONDS)).isTrue(); release.countDown();
            retire.get(20,TimeUnit.SECONDS);
            assertThat(publish.get(20,TimeUnit.SECONDS)).isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class)
                    .hasMessageContaining("发布有效连接器");
            assertThat(offer().getCurrentVersionId()).isEqualTo(oldVersion);
            assertThat(offer().getStatus()).isEqualTo(OfferStatus.PUBLISHED.getCode());
            assertThat(cost()).isEqualTo(9500L);
            assertThat(offer().getCommercialRevision()).isEqualTo(1L);
        } finally { release.countDown(); preRead.countDown(); pool.shutdownNow(); }
    }
    private static volatile CountDownLatch reverseBatchReachedFirstRoot;
    private static volatile CountDownLatch independentInitializerReachedRoot;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void independentInitializationReloadsSkuPricesAfterWaitingRoot(boolean buyerLevel) throws Exception {
        seedBuyerAndProjectPricing();
        var priceChanged = new CountDownLatch(1); var initializerWaiting = new CountDownLatch(1);
        independentInitializerReachedRoot = initializerWaiting;
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> change = pool.submit(() -> transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(status -> {
                context.getBean(PlatformSkuPricingMapper.class).selectBySkuIdForUpdate(1L);
                jdbc.update("UPDATE sc_platform_sku SET market_price=20000,suggested_sale_price=20000 WHERE id=1");
                pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(1L));
                priceChanged.countDown(); await(initializerWaiting);
            }));
            assertThat(priceChanged.await(10, TimeUnit.SECONDS)).isTrue();
            Future<?> initialize = pool.submit(() -> {
                Thread.currentThread().setName("independent-buyer-refresh");
                if (buyerLevel) pricing.initializeBuyerProduct(new BuyerProductPricingInitializationEvent(1L, 1L));
                else pricing.initializeProjectListing(new ProjectListingPricingInitializationEvent(1L, 1L, false));
            });
            change.get(20, TimeUnit.SECONDS); initialize.get(20, TimeUnit.SECONDS);
            String identity = buyerLevel ? "sc_buyer_sku_pricing" : "sc_project_sku_pricing";
            String version = identity + "_version";
            Map<String, Object> current = jdbc.queryForMap("SELECT market_price_cents,suggested_sale_price_cents FROM " + version + " WHERE id=(SELECT current_version_id FROM " + identity + ")");
            assertThat(((Number) current.get("market_price_cents")).longValue()).isEqualTo(20000L);
            assertThat(((Number) current.get("suggested_sale_price_cents")).longValue()).isEqualTo(20000L);
        } finally { initializerWaiting.countDown(); independentInitializerReachedRoot = null; pool.shutdownNow(); }
    }

    @Test void independentBuyerRefreshWaitsForLifecycleAndUsesCommittedParent() throws Exception {
        seedBuyerAndProjectPricing();
        var downCompleted = new CountDownLatch(1); var initializerWaiting = new CountDownLatch(1);
        independentInitializerReachedRoot = initializerWaiting;
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> down = pool.submit(() -> transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(status -> {
                cooperative.retire("SUP_1", offerNo, 1L);
                downCompleted.countDown();
                await(initializerWaiting);
            }));
            assertThat(downCompleted.await(10, TimeUnit.SECONDS)).isTrue();
            Future<?> refresh = pool.submit(() -> {
                Thread.currentThread().setName("independent-buyer-refresh");
                pricing.initializeBuyerProduct(new BuyerProductPricingInitializationEvent(1L, 1L));
            });
            down.get(20, TimeUnit.SECONDS); refresh.get(20, TimeUnit.SECONDS);
            Long platformVersion = jdbc.queryForObject("SELECT current_version_id FROM sc_platform_sku_pricing", Long.class);
            assertThat(jdbc.queryForObject("SELECT platform_pricing_version_id FROM sc_buyer_sku_pricing_version WHERE id=(SELECT current_version_id FROM sc_buyer_sku_pricing)", Long.class))
                    .isEqualTo(platformVersion);
            assertThat(jdbc.queryForObject("SELECT supply_price_cents FROM sc_buyer_sku_pricing_version WHERE id=(SELECT current_version_id FROM sc_buyer_sku_pricing)", Long.class)).isNull();
            assertThat(jdbc.queryForObject("SELECT pricing_status FROM sc_buyer_sku_pricing", String.class)).isEqualTo("DEPENDENCY_MISSING");
        } finally { initializerWaiting.countDown(); independentInitializerReachedRoot = null; pool.shutdownNow(); }
    }

    @Test void reversePlatformBatchAndAscendingLifecycleRecalculationDoNotDeadlock() throws Exception {
        var sku = context.getBean(PlatformSkuMapper.class).selectById(1L);
        sku.setId(2L); sku.setSkuCode("SKU_2"); context.getBean(PlatformSkuMapper.class).insert(sku);
        pricing.savePlatform(List.of("SKU_2"), config(), 1L);
        var held = new CountDownLatch(1); var reached = new CountDownLatch(1);
        reverseBatchReachedFirstRoot = reached;
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> ascending = pool.submit(() -> transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(status -> {
                context.getBean(PlatformSkuPricingMapper.class).selectBySkuIdForUpdate(1L);
                held.countDown();
                await(reached);
                pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(1L));
                pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(2L));
            }));
            assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
            Future<?> reverse = pool.submit(() -> {
                Thread.currentThread().setName("reverse-price-batch");
                pricing.savePlatform(List.of("SKU_2", "SKU_1"), config(), 1L);
            });
            ascending.get(20, TimeUnit.SECONDS); reverse.get(20, TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version", Long.class)).isEqualTo(4L);
        } finally { reached.countDown(); reverseBatchReachedFirstRoot = null; pool.shutdownNow(); }
    }

    @Test void restoresAllThreePricingLevelsAndRollsBackPublicationAfterChildFailure() {
        seedBuyerAndProjectPricing();
        supplierStatus(SupplierStatus.SUSPENDED);
        for (String table : List.of("sc_platform_sku_pricing", "sc_buyer_sku_pricing", "sc_project_sku_pricing")) {
            assertThat(jdbc.queryForObject("SELECT pricing_status FROM " + table, String.class)).isEqualTo("DEPENDENCY_MISSING");
        }
        supplierStatus(SupplierStatus.ACTIVE);
        for (String table : List.of("sc_platform_sku_pricing", "sc_buyer_sku_pricing", "sc_project_sku_pricing")) {
            assertThat(jdbc.queryForObject("SELECT pricing_status FROM " + table, String.class)).isEqualTo("READY");
            assertThat(jdbc.queryForObject("SELECT unavailable_reason FROM " + table, String.class)).isNull();
        }
        cooperative.updateCommercial("SUP_1", offerNo, line(9700L), 1L);
        Long offerVersion = offer().getCurrentVersionId();
        Map<String, Long> versions = new HashMap<>();
        for (String table : List.of("sc_platform_sku_pricing", "sc_buyer_sku_pricing", "sc_project_sku_pricing")) {
            versions.put(table, jdbc.queryForObject("SELECT current_version_id FROM " + table, Long.class));
        }
        Long offerCount = jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_offer_version", Long.class);
        Long priceCount = jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version", Long.class);
        // 合法JSON但非法覆盖结构：失败发生在平台及分销新版本写入之后，验证整次发布回滚。
        jdbc.update("UPDATE sc_project_sku_pricing_version SET override_json='\"broken\"' WHERE id=?", versions.get("sc_project_sku_pricing"));
        assertThatThrownBy(() -> cooperative.updateCommercial("SUP_1", offerNo, line(9800L), 1L)).isInstanceOf(RuntimeException.class);
        assertThat(offer().getCurrentVersionId()).isEqualTo(offerVersion);
        assertThat(cost()).isEqualTo(9700L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_offer_version", Long.class)).isEqualTo(offerCount);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version", Long.class)).isEqualTo(priceCount);
        versions.forEach((table, version) -> assertThat(jdbc.queryForObject("SELECT current_version_id FROM " + table, Long.class)).isEqualTo(version));
    }

    /** 建议价仅在独立状态表物化；测试用运营写入口同事务语义保存公式，不改供应资格。 */
    private void supplyRule(String percentage, SuggestedSalePriceRule.Operator operator, String amount) {
        transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(tx -> {
            var sku = context.getBean(PlatformSkuMapper.class).selectByIdForUpdate(1L);
            sku.setSuggestedSalePriceRuleJson(new SuggestedSalePriceRule(SuggestedSalePriceRule.Mode.CUSTOM,
                    SuggestedSalePriceRule.Base.SUPPLY_PRICE, new BigDecimal(percentage), operator,
                    new BigDecimal(amount), null, null));
            context.getBean(PlatformSkuMapper.class).updateById(sku);
            pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(1L));
        });
    }

    private Map<String,Object> suggestedState() {
        return jdbc.queryForMap("SELECT * FROM sc_sku_suggested_price_state WHERE platform_sku_id=1");
    }
    private PricingConfig suggestedConfig() {
        var formula = new FormulaRule(PriceMode.CUSTOM, PriceBase.SUGGESTED_SALE_PRICE,
                new BigDecimal("100"), FixedOperator.ADD, BigDecimal.ZERO);
        return new PricingConfig(formula, formula, config().serviceFeeRule(), config().hideRule(), config().taxMetadata());
    }
    private void assertSuggested(String status, Long amount) {
        var state = suggestedState();
        assertThat(state.get("calculation_status")).isEqualTo(status);
        assertThat(state.get("effective_price_cents")).isEqualTo(amount);
        var resolved = context.getBean(SuggestedSalePriceResolver.class).resolve(
                context.getBean(PlatformSkuMapper.class).selectById(1L), context.getBean(SupplyChainDatabaseClock.class).now());
        assertThat(resolved.amountCents()).isEqualTo(amount);
        assertThat(resolved.status().name()).isEqualTo(status);
    }

    @Test void commercialSaveImmediatelyRefreshesSuggestedPriceAndAllThreeLevels() {
        supplyRule("110", SuggestedSalePriceRule.Operator.ADD, "1");
        assertSuggested("READY", 10550L);
        assertThat(jdbc.queryForObject("SELECT suggested_sale_price FROM sc_platform_sku WHERE id=1", Long.class)).isEqualTo(10000L);
        cooperative.updateCommercial("SUP_1", offerNo, line(8000L), 1L);
        assertSuggested("READY", 8900L);
        pricing.savePlatform(List.of("SKU_1"), suggestedConfig(), 1L);
        seedBuyerAndProjectPricing();
        cooperative.updateCommercial("SUP_1", offerNo, line(9000L), 1L);
        assertSuggested("READY", 10000L);
        for (String table : List.of("sc_platform_sku_pricing_version", "sc_buyer_sku_pricing_version", "sc_project_sku_pricing_version")) {
            String root = table.substring(0, table.length() - "_version".length());
            assertThat(jdbc.queryForObject("SELECT suggested_sale_price_cents FROM " + table + " WHERE id=(SELECT current_version_id FROM " + root + ")", Long.class)).isEqualTo(10000L);
            assertThat(jdbc.queryForObject("SELECT sales_price_cents FROM " + table + " WHERE id=(SELECT current_version_id FROM " + root + ")", Long.class)).isEqualTo(10000L);
        }
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version", Long.class);
        Long revision = ((Number)suggestedState().get("revision")).longValue();
        pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(1L));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version", Long.class)).isEqualTo(count);
        assertThat(((Number)suggestedState().get("revision")).longValue()).isEqualTo(revision);
        supplierStatus(SupplierStatus.SUSPENDED);
        assertSuggested("DEPENDENCY_MISSING", null);
        assertThat(suggestedState().get("last_valid_price_cents")).isEqualTo(10000L);
        for (String table : List.of("sc_platform_sku_pricing", "sc_buyer_sku_pricing", "sc_project_sku_pricing")) {
            assertThat(jdbc.queryForObject("SELECT pricing_status FROM " + table, String.class)).isEqualTo("DEPENDENCY_MISSING");
            assertThat(jdbc.queryForObject("SELECT suggested_sale_price_cents FROM " + table + "_version WHERE id=(SELECT current_version_id FROM " + table + ")", Long.class)).isNull();
        }
        supplierStatus(SupplierStatus.ACTIVE);
        assertSuggested("READY", 10000L);
        assertThat(suggestedState().get("unavailable_reason")).isNull();
        for (String table : List.of("sc_platform_sku_pricing", "sc_buyer_sku_pricing", "sc_project_sku_pricing")) {
            assertThat(jdbc.queryForObject("SELECT unavailable_reason FROM " + table, String.class)).isNull();
        }
    }

    @Test void changedSupplyCausingNegativeResultIsFailureAndDoesNotBlockDownOrRecovery() {
        cooperative.updateCommercial("SUP_1", offerNo, line(8000L), 1L);
        supplyRule("100", SuggestedSalePriceRule.Operator.SUBTRACT, "50");
        assertSuggested("READY", 3000L);
        pricing.savePlatform(List.of("SKU_1"), suggestedConfig(), 1L);
        cooperative.updateCommercial("SUP_1", offerNo, line(4000L), 1L);
        assertSuggested("CALCULATION_FAILED", null);
        assertThat(suggestedState().get("last_valid_price_cents")).isEqualTo(3000L);
        supplierStatus(SupplierStatus.SUSPENDED);
        assertSuggested("DEPENDENCY_MISSING", null);
        supplierStatus(SupplierStatus.ACTIVE);
        cooperative.updateCommercial("SUP_1", offerNo, line(9000L), 1L);
        assertSuggested("READY", 4000L);
    }

    @Test void delayedBoundaryReadsArePureAndFirstQuoteRefreshesAllLevelsButFrozenQuoteReplays() throws Exception {
        legacyPublishedFixture();
        supplyRule("110", SuggestedSalePriceRule.Operator.ADD, "1");
        pricing.savePlatform(List.of("SKU_1"), suggestedConfig(), 1L); seedBuyerAndProjectPricing();
        var quotes = context.getBean(StandardPricingQuoteService.class);
        var frozen = quotes.freezeForProject(new ProjectQuoteKeyContext(1L,1L,1L,"OLD",1));
        Long oldAmount = frozen.salesUnitPriceCents();
        // 真实版本不可变；构造已过期测试事实以确定性模拟调度延迟。
        jdbc.update("UPDATE sc_supplier_offer_version SET valid_from=NOW(3)-INTERVAL 2 SECOND,valid_to=NOW(3)-INTERVAL 1 SECOND WHERE id=?", offer().getCurrentVersionId());
        var before = suggestedState();
        var resolved = context.getBean(SuggestedSalePriceResolver.class).resolve(
                context.getBean(PlatformSkuMapper.class).selectById(1L),context.getBean(SupplyChainDatabaseClock.class).now());
        assertThat(resolved.amountCents()).isNull();
        assertThat(suggestedState()).isEqualTo(before);
        assertThatThrownBy(() -> quotes.freezeForProject(new ProjectQuoteKeyContext(1L,1L,1L,"NEW",1)))
                .isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote WHERE buyer_order_no='NEW'",Long.class)).isZero();
        assertThat(quotes.freezeForProject(new ProjectQuoteKeyContext(1L,1L,1L,"OLD",1)).salesUnitPriceCents()).isEqualTo(oldAmount);
        // 新报价拒绝会回滚自身补偿；Timer独立事务最终推进不可售状态。
        context.getBean(SuggestedPriceBoundaryTimerHandler.class).handle(null,new ObjectMapper().createObjectNode().put("platformSkuId",1L));
        assertSuggested("DEPENDENCY_MISSING",null);
    }

    @Test void persistedBoundarySurvivesEngineStopAndDuplicateSchedulesThenRecoversAfterRestart() throws Exception {
        legacyPublishedFixture();
        LocalDateTime expireAt = context.getBean(SupplyChainDatabaseClock.class).now().plusSeconds(2);
        jdbc.update("UPDATE sc_supplier_offer_version SET valid_to=? WHERE id=?", expireAt, offer().getCurrentVersionId());
        supplyRule("110", SuggestedSalePriceRule.Operator.ADD, "1");
        assertSuggested("READY",10550L);
        pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(1L));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_timer_task WHERE task_type=?",Long.class,SuggestedPriceBoundaryTimerHandler.TASK_TYPE)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_timer_schedule_identity WHERE task_type=?",Long.class,SuggestedPriceBoundaryTimerHandler.TASK_TYPE)).isEqualTo(1L);
        var props = context.getBean(TimerEngineProperties.class); props.setEnabled(true); props.setScanInterval(java.time.Duration.ofMillis(50));
        var engine = context.getBean(TimerEngineLifecycle.class); engine.start(); engine.stop();
        long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(6);
        while (context.getBean(SupplyChainDatabaseClock.class).now().isBefore(expireAt) && System.nanoTime()<deadline) Thread.sleep(40);
        assertSuggestedStateOnly("READY",10550L);
        engine.start();
        try {
            deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while (!"DEPENDENCY_MISSING".equals(suggestedState().get("calculation_status")) && System.nanoTime()<deadline) Thread.sleep(40);
            assertSuggested("DEPENDENCY_MISSING",null);
            deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while (jdbc.queryForObject("SELECT status FROM sc_timer_task WHERE task_type=?",Integer.class,SuggestedPriceBoundaryTimerHandler.TASK_TYPE)!=com.aifuli.module.supplychain.infrastructure.timer.dal.mysql.TimerTaskMapper.STATUS_COMPLETED && System.nanoTime()<deadline) Thread.sleep(40);
            assertThat(jdbc.queryForObject("SELECT status FROM sc_timer_task WHERE task_type=?",Integer.class,SuggestedPriceBoundaryTimerHandler.TASK_TYPE)).isEqualTo((int)com.aifuli.module.supplychain.infrastructure.timer.dal.mysql.TimerTaskMapper.STATUS_COMPLETED);
        } finally { engine.stop(); }
    }
    private void assertSuggestedStateOnly(String status,Long amount) {
        assertThat(suggestedState().get("calculation_status")).isEqualTo(status);
        assertThat(suggestedState().get("effective_price_cents")).isEqualTo(amount);
    }

    @Test void waitingSupplyChangeReReadsNewRuleWithoutOverwritingSkuAndRollsBackStateWithChildFailure() throws Exception {
        supplyRule("110", SuggestedSalePriceRule.Operator.ADD,"1");
        pricing.savePlatform(List.of("SKU_1"),suggestedConfig(),1L); seedBuyerAndProjectPricing();
        var held = new CountDownLatch(1); var waiting = new CountDownLatch(1);
        supplyWriterReachedSku = waiting;
        var pool = Executors.newFixedThreadPool(2);
        try {
            var edit = pool.submit(() -> transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(tx -> {
                context.getBean(PlatformSkuMapper.class).selectByIdForUpdate(1L);
                context.getBean(PlatformSkuPricingMapper.class).selectBySkuIdForUpdate(1L);
                supplyRule("120", SuggestedSalePriceRule.Operator.ADD,"2");
                jdbc.update("UPDATE sc_platform_sku SET sku_name='运营新名称' WHERE id=1");
                held.countDown(); await(waiting);
            }));
            assertThat(held.await(10,TimeUnit.SECONDS)).isTrue();
            var change = pool.submit(() -> { Thread.currentThread().setName("waiting-supply-writer");
                cooperative.updateCommercial("SUP_1",offerNo,line(9000L),1L); });
            edit.get(20,TimeUnit.SECONDS); change.get(20,TimeUnit.SECONDS);
            assertSuggested("READY",11000L);
            assertThat(jdbc.queryForObject("SELECT sku_name FROM sc_platform_sku WHERE id=1",String.class)).isEqualTo("运营新名称");
        } finally { waiting.countDown(); supplyWriterReachedSku=null; pool.shutdownNow(); }
        var before = suggestedState(); Long version=offer().getCurrentVersionId();
        jdbc.update("UPDATE sc_project_sku_pricing_version SET override_json='\"broken\"' WHERE id=(SELECT current_version_id FROM sc_project_sku_pricing)");
        assertThatThrownBy(() -> cooperative.updateCommercial("SUP_1",offerNo,line(7000L),1L)).isInstanceOf(RuntimeException.class);
        assertThat(suggestedState()).isEqualTo(before);
        assertThat(offer().getCurrentVersionId()).isEqualTo(version);
    }

    @Test void allCandidateBoundariesSwitchMinimumAndOldTasksCannotRestoreChangedRule() throws Exception {
        legacyPublishedFixture();
        var second = new SupplierOfferDO();
        org.springframework.beans.BeanUtils.copyProperties(offer(),second);
        second.setId(null); second.setOfferNo("OFF_SECOND"); second.setOfferCode("SECOND");
        second.setExternalSkuCode("EXT_SECOND"); second.setCurrentVersionId(null); second.setVersion(0L);
        offers.insert(second);
        var version = SupplierOfferVersionDO.builder().build();
        org.springframework.beans.BeanUtils.copyProperties(context.getBean(SupplierOfferVersionMapper.class).selectById(offer().getCurrentVersionId()),version);
        version.setId(null); version.setOfferId(second.getId()); version.setVersionNo(1); version.setExternalSkuCode("EXT_SECOND");
        version.setSupplierSettlementUnitPrice(7000L);
        LocalDateTime start = context.getBean(SupplyChainDatabaseClock.class).now().plusSeconds(2);
        version.setValidFrom(start); version.setValidTo(start.plusSeconds(2));
        context.getBean(SupplierOfferVersionMapper.class).insert(version);
        second.setCurrentVersionId(version.getId()); offers.updateById(second);
        supplyRule("110",SuggestedSalePriceRule.Operator.ADD,"1");
        assertSuggested("READY",10550L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_timer_task WHERE task_type=?",Long.class,SuggestedPriceBoundaryTimerHandler.TASK_TYPE)).isEqualTo(2L);
        assertThat(suggestedState().get("next_check_at").toString()).contains(start.toLocalDate().toString());
        var resolver=context.getBean(SuggestedSalePriceResolver.class); var sku=context.getBean(PlatformSkuMapper.class).selectById(1L);
        assertThat(resolver.resolve(sku,start.plusNanos(1000000)).amountCents()).isEqualTo(7800L);
        assertThat(resolver.resolve(sku,start.plusSeconds(3)).amountCents()).isEqualTo(10550L);
        var props=context.getBean(TimerEngineProperties.class); props.setEnabled(true); props.setScanInterval(java.time.Duration.ofMillis(50));
        var engine=context.getBean(TimerEngineLifecycle.class); engine.start();
        try {
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
            while (!Long.valueOf(7800L).equals(suggestedState().get("effective_price_cents")) && System.nanoTime()<end) Thread.sleep(30);
            assertSuggested("READY",7800L);
            end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
            while (!Long.valueOf(10550L).equals(suggestedState().get("effective_price_cents")) && System.nanoTime()<end) Thread.sleep(30);
            assertSuggested("READY",10550L);
        } finally { engine.stop(); }
        transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(tx -> {
            var changed=context.getBean(PlatformSkuMapper.class).selectByIdForUpdate(1L);
            changed.setSuggestedSalePriceRuleJson(SuggestedSalePriceRule.fixed(1234L)); changed.setSuggestedSalePrice(1234L);
            context.getBean(PlatformSkuMapper.class).updateById(changed);
            pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(1L));
        });
        context.getBean(SuggestedPriceBoundaryTimerHandler.class).handle(null,new ObjectMapper().createObjectNode().put("platformSkuId",1L).put("offerVersionId",version.getId()));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_sku_suggested_price_state",Long.class)).isZero();
        assertThat(context.getBean(SuggestedSalePriceResolver.class).resolve(context.getBean(PlatformSkuMapper.class).selectById(1L),context.getBean(SupplyChainDatabaseClock.class).now()).amountCents()).isEqualTo(1234L);
    }

    @Test void formulaWithoutPricingIdentityCreatesUniqueRootAndPendingState() {
        jdbc.update("UPDATE sc_supplier_offer SET status=? WHERE offer_no=?", OfferStatus.SUSPENDED.getCode(), offerNo);
        jdbc.update("DELETE FROM sc_platform_sku_pricing"); jdbc.update("DELETE FROM sc_platform_sku_pricing_version");
        supplyRule("110",SuggestedSalePriceRule.Operator.ADD,"1");
        assertSuggested("DEPENDENCY_MISSING",null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing",Long.class)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT current_version_id FROM sc_platform_sku_pricing",Long.class)).isNull();
        pricing.initializePlatformDefaults(new PlatformSkuPricingInitializationEvent(List.of("SKU_1"),1L));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version",Long.class)).isEqualTo(1L);
        assertSuggested("DEPENDENCY_MISSING",null);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"BUYER_MISSING","BUYER_FOREIGN","PROJECT_MISSING","PROJECT_FOREIGN"})
    void dependencyRebuildNeverRepairsCorruptPublishedChildPointers(String damage) {
        supplyRule("110",SuggestedSalePriceRule.Operator.ADD,"1");
        pricing.savePlatform(List.of("SKU_1"),suggestedConfig(),1L); seedBuyerAndProjectPricing();
        String root=damage.startsWith("BUYER")?"sc_buyer_sku_pricing":"sc_project_sku_pricing";
        if(damage.endsWith("MISSING")) jdbc.update("UPDATE "+root+" SET current_version_id=999999");
        else jdbc.update("UPDATE "+root+"_version SET pricing_id=999999 WHERE id=(SELECT current_version_id FROM "+root+")");
        var state=suggestedState(); Long pointer=offer().getCurrentVersionId();
        Long current=jdbc.queryForObject("SELECT current_version_id FROM "+root,Long.class);
        Long count=jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version",Long.class);
        assertThatThrownBy(() -> cooperative.updateCommercial("SUP_1",offerNo,line(9000L),1L)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("missing or mismatched");
        assertThat(suggestedState()).isEqualTo(state);
        assertThat(offer().getCurrentVersionId()).isEqualTo(pointer);
        assertThat(jdbc.queryForObject("SELECT current_version_id FROM "+root,Long.class)).isEqualTo(current);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version",Long.class)).isEqualTo(count);
    }

    @Test void concurrentFirstStateRefreshUsesOneUniqueRootAndOnePendingRevision() throws Exception {
        jdbc.update("UPDATE sc_supplier_offer SET status=? WHERE offer_no=?", OfferStatus.SUSPENDED.getCode(), offerNo);
        supplyRule("110",SuggestedSalePriceRule.Operator.ADD,"1");
        jdbc.update("DELETE FROM sc_sku_suggested_price_state"); jdbc.update("DELETE FROM sc_platform_sku_pricing");
        var ready=new CountDownLatch(2); var start=new CountDownLatch(1); var pool=Executors.newFixedThreadPool(2);
        try {
            java.util.List<Future<?>> tasks=new java.util.ArrayList<>();
            for(int i=0;i<2;i++) tasks.add(pool.submit(() -> { ready.countDown(); await(start);
                pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(1L)); }));
            assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue(); start.countDown();
            for(var task:tasks) task.get(20,TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing",Long.class)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_sku_suggested_price_state",Long.class)).isEqualTo(1L);
            assertThat(suggestedState().get("revision")).isEqualTo(1L);
            assertSuggested("DEPENDENCY_MISSING",null);
        } finally { start.countDown(); pool.shutdownNow(); }
    }

    @Test void firstQuoteWaitsForBoundaryRootAndCannotFreezePreBoundaryAmount() throws Exception {
        legacyPublishedFixture(); supplyRule("110",SuggestedSalePriceRule.Operator.ADD,"1");
        pricing.savePlatform(List.of("SKU_1"),suggestedConfig(),1L); seedBuyerAndProjectPricing();
        var held=new CountDownLatch(1); var waiting=new CountDownLatch(1); independentInitializerReachedRoot=waiting;
        var pool=Executors.newFixedThreadPool(2);
        try {
            var boundary=pool.submit(() -> transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(tx -> {
                context.getBean(PlatformSkuPricingMapper.class).selectBySkuIdForUpdate(1L);
                jdbc.update("UPDATE sc_supplier_offer_version SET valid_from=NOW(3)-INTERVAL 2 SECOND,valid_to=NOW(3)-INTERVAL 1 SECOND WHERE id=?",offer().getCurrentVersionId());
                pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(1L)); held.countDown(); await(waiting);
            }));
            assertThat(held.await(10,TimeUnit.SECONDS)).isTrue();
            var quote=pool.submit(() -> { Thread.currentThread().setName("independent-buyer-refresh");
                return catchThrowable(() -> context.getBean(StandardPricingQuoteService.class)
                        .freezeForProject(new ProjectQuoteKeyContext(1L,1L,1L,"WAITING",1))); });
            boundary.get(20,TimeUnit.SECONDS);
            assertThat(quote.get(20,TimeUnit.SECONDS)).isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class);
            assertSuggested("DEPENDENCY_MISSING",null);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote",Long.class)).isZero();
        } finally { waiting.countDown(); independentInitializerReachedRoot=null; pool.shutdownNow(); }
    }

    @Test void realZeroSupplyCalculatesSuggestedAmountButTransactionPriceRemainsUnavailable() {
        legacyPublishedFixture(); supplyRule("110",SuggestedSalePriceRule.Operator.ADD,"1");
        jdbc.update("UPDATE sc_supplier_offer_version SET supplier_settlement_unit_price=0 WHERE id=?",offer().getCurrentVersionId());
        pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(1L));
        assertSuggested("READY",100L);
        assertThat(jdbc.queryForObject("SELECT pricing_status FROM sc_platform_sku_pricing",String.class)).isEqualTo("DEPENDENCY_MISSING");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void corruptNonNullOfferPointerRollsBackTriggerAndPreservesLastValidFact(boolean foreign) {
        supplyRule("110",SuggestedSalePriceRule.Operator.ADD,"1");
        var before=suggestedState(); Long pointer=offer().getCurrentVersionId();
        if (foreign) jdbc.update("UPDATE sc_supplier_offer_version SET offer_id=999999 WHERE id=?",pointer);
        else jdbc.update("DELETE FROM sc_supplier_offer_version WHERE id=?",pointer);
        assertThatThrownBy(() -> transaction(TransactionDefinition.ISOLATION_READ_COMMITTED).executeWithoutResult(tx -> {
            jdbc.update("UPDATE sc_supplier SET status=? WHERE id=1",SupplierStatus.SUSPENDED.getCode());
            pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(1L));
        })).isInstanceOf(IllegalStateException.class).hasMessageContaining("version");
        assertThat(suggestedState()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT status FROM sc_supplier WHERE id=1",Integer.class)).isEqualTo((int)SupplierStatus.ACTIVE.getCode());
    }

    @Test void timerSystemFailureRetriesToDeadLetterWithoutCommittingPartialPriceState() throws Exception {
        supplyRule("110",SuggestedSalePriceRule.Operator.ADD,"1");
        var before=suggestedState(); Long count=jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version",Long.class);
        jdbc.update("DELETE FROM sc_supplier_offer_version WHERE id=?",offer().getCurrentVersionId());
        var task=context.getBean(PersistentTimer.class).scheduleOnce(SuggestedPriceBoundaryTimerHandler.TASK_TYPE,
                "integrity-probe",new ObjectMapper().createObjectNode().put("platformSkuId",1L),java.time.Instant.now().minusSeconds(1));
        var properties=context.getBean(TimerEngineProperties.class);
        properties.setEnabled(true); properties.setScanInterval(java.time.Duration.ofMillis(30));
        properties.setBackoffBase(java.time.Duration.ofMillis(10)); properties.setBackoffMax(java.time.Duration.ofMillis(30));
        var engine=context.getBean(TimerEngineLifecycle.class); engine.start();
        try {
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while (jdbc.queryForObject("SELECT status FROM sc_timer_task WHERE id=?",Integer.class,task.taskId())!=com.aifuli.module.supplychain.infrastructure.timer.dal.mysql.TimerTaskMapper.STATUS_DEAD && System.nanoTime()<end) Thread.sleep(30);
            assertThat(jdbc.queryForObject("SELECT status FROM sc_timer_task WHERE id=?",Integer.class,task.taskId())).isEqualTo((int)com.aifuli.module.supplychain.infrastructure.timer.dal.mysql.TimerTaskMapper.STATUS_DEAD);
            int attempts=context.getBean(PersistentTimerHandlerRegistry.class).maxAttempts(SuggestedPriceBoundaryTimerHandler.TASK_TYPE);
            assertThat(jdbc.queryForObject("SELECT attempt_count FROM sc_timer_task WHERE id=?",Integer.class,task.taskId())).isEqualTo(attempts);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_timer_execution WHERE task_id=?",Integer.class,task.taskId())).isEqualTo(attempts);
            assertThat(suggestedState()).isEqualTo(before);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version",Long.class)).isEqualTo(count);
        } finally { engine.stop(); }
    }

    @Test void onlyCommercialSupplierExitInvalidatesCostWhileSkuAndTechnologyRemainIndependent() {
        supplyRule("110",SuggestedSalePriceRule.Operator.ADD,"1");
        var suppliers=context.getBean(SupplierProfileCommandService.class);
        suppliers.changeStatus("SUP_1",SupplierStatus.SUSPENDED,1L); assertSuggested("DEPENDENCY_MISSING",null);
        suppliers.changeStatus("SUP_1",SupplierStatus.ACTIVE,1L); assertSuggested("READY",10550L);
        suppliers.changeStatus("SUP_1",SupplierStatus.BLACKLIST,1L); assertSuggested("DEPENDENCY_MISSING",null);
        suppliers.changeStatus("SUP_1",SupplierStatus.ACTIVE,1L); assertSuggested("READY",10550L);
        var products=context.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService.class);
        products.changeSpuStatus("SPU_1",com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus.INACTIVE,1L);
        assertSuggested("READY",10550L);
        products.changeSpuStatus("SPU_1",com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus.ACTIVE,1L);
        assertSuggested("READY",10550L);
        products.changeSkuStatus("SKU_1",com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus.INACTIVE,1L);
        assertSuggested("READY",10550L);
        products.changeSkuStatus("SKU_1",com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus.ACTIVE,1L);
        assertSuggested("READY",10550L);
        Long sourceId=context.getBean(SupplierOfferVersionMapper.class).selectById(offer().getCurrentVersionId()).getInventorySourceId();
        jdbc.update("UPDATE sc_inventory_source SET status=? WHERE id=?",InventorySourceStatus.DRAFT.getCode(),sourceId);
        pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(1L)); assertSuggested("READY",10550L);
        assertThat(eligibility.resolveEligibleCandidates(1L, context.getBean(SupplyChainDatabaseClock.class).now())).isEmpty();
        var source=context.getBean(InventorySourceMapper.class).selectById(sourceId);
        publication.activateInventorySource(source.getSourceNo(),source.getVersion(),1L); assertSuggested("READY",10550L);
        context.getBean(ConnectorPublicationService.class).retire(new ConnectorPublicationService.RetireConnectorVersionCommand(
                "CON_1",1L,1L,"退役联动","trace","corr","cause"));
        assertSuggested("READY",10550L);
        assertThat(eligibility.resolveEligibleCandidates(1L, context.getBean(SupplyChainDatabaseClock.class).now())).isEmpty();
        connector(2);
        assertSuggested("READY",10550L);
        assertThat(eligibility.resolveEligibleCandidates(1L, context.getBean(SupplyChainDatabaseClock.class).now())).hasSize(1);
    }

    private void seedBuyerAndProjectPricing() {
        jdbc.update("INSERT INTO sc_buyer(id,buyer_code,buyer_name,short_name,buyer_type,status,version,created_at,updated_at) VALUES(1,'BUY_1','分销商','分销商','SAAS_MALL',10,0,NOW(3),NOW(3))");
        jdbc.update("INSERT INTO sc_buyer_project(id,project_code,project_name,buyer_id,catalog_mode,status,version,created_at,updated_at) VALUES(1,'PRJ_1','项目',1,'MANAGED',10,0,NOW(3),NOW(3))");
        jdbc.update("INSERT INTO sc_buyer_product(id,buyer_product_code,buyer_id,platform_sku_id,status,version,created_at,updated_at) VALUES(1,'BP_1',1,1,10,0,NOW(3),NOW(3))");
        pricing.saveBuyer("BUY_1", List.of("BP_1"), GenericBatchPricingService.ProjectOverrides.allInherited(), 1L);
        jdbc.update("INSERT INTO sc_project_listing(id,listing_code,project_id,buyer_product_id,status,version,created_at,updated_at) VALUES(1,'PL_1',1,1,10,0,NOW(3),NOW(3))");
        pricing.saveProject("PRJ_1", List.of("PL_1"), GenericBatchPricingService.ProjectOverrides.allInherited(), 1L);
    }
    private PricingConfig config() {
        var direct = new FormulaRule(PriceMode.DIRECT_MARKET_PRICE, null, null, null, null);
        return new PricingConfig(direct, direct, new ServiceFeeRule(BigDecimal.ONE, FixedOperator.MULTIPLY, BigDecimal.ZERO, true, null),
                new HideRule(null, null), new TaxMetadata(false, PricingTaxRateCodes.NON_TAXABLE, null));
    }
    private static void await(CountDownLatch latch) {
        try { if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("barrier timeout"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
    }

    TransactionTemplate transaction(int isolation) {
        var tx = new TransactionTemplate(context.getBean("supplyChainTransactionManager",PlatformTransactionManager.class));
        tx.setIsolationLevel(isolation); return tx;
    }
    @Configuration(proxyBeanMethods = false)
    @Import({SupplyChainDataSourceConfiguration.class, UlidGenerator.class, BusinessNoGenerator.class,
            OutboxEventRepository.class, ProductCenterTestConfiguration.class, ClosedJsonSchemaValidator.class,
            SupplierCooperativeProductService.class, SupplierSupplyScopeService.class,
            SupplierOfferPublicationService.class, GenericBatchPricingService.class,
            StandardPricingQuoteService.class, ProjectPricingAdmissionService.class,
            SupplierProfileCommandService.class, com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService.class,
            com.aifuli.module.supplychain.tradecore.buyer.application.BuyerResolver.class,
            DatabasePersistentTimer.class, PersistentTimerHandlerRegistry.class, TimerClaimService.class,
            TimerEngineLifecycle.class, DefaultAppendScheduleIdentityLedgerService.class,
            ConnectorPublicationService.class, ConnectorCredentialBindingValidator.class,
            com.aifuli.module.supplychain.infrastructure.security.AdapterTypeAllowList.class,
            com.aifuli.module.supplychain.supplieradapter.metadata.QnmGameOrderV1Metadata.class,
            com.aifuli.module.supplychain.supplieradapter.metadata.AdapterMetadataRegistry.class})
    static class TestConfiguration {
        /** 仅观察真实Mapper进入SKU/定价根锁的时刻，不替换SQL、价格或事务。 */
        @Bean static org.springframework.beans.factory.config.BeanPostProcessor pricingLockProbe() {
            return new org.springframework.beans.factory.config.BeanPostProcessor() {
                @Override public Object postProcessAfterInitialization(Object bean, String name) {
                    if (bean instanceof PlatformSkuMapper) {
                        return java.lang.reflect.Proxy.newProxyInstance(bean.getClass().getClassLoader(), new Class[]{PlatformSkuMapper.class},
                                (proxy, method, args) -> {
                                    if (((method.getName().equals("selectByIdForUpdate") && Long.valueOf(1L).equals(args[0]))
                                            || (method.getName().equals("selectByCodeForUpdate") && "SKU_1".equals(args[0])))
                                            && Thread.currentThread().getName().equals("waiting-supply-writer") && supplyWriterReachedSku != null) {
                                        supplyWriterReachedSku.countDown();
                                    }
                                    try { return method.invoke(bean, args); }
                                    catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                                });
                    }
                    if (!(bean instanceof PlatformSkuPricingMapper)) return bean;
                    return java.lang.reflect.Proxy.newProxyInstance(bean.getClass().getClassLoader(), new Class[]{PlatformSkuPricingMapper.class},
                            (proxy, method, args) -> {
                                if (method.getName().equals("selectBySkuIdForUpdate") && Long.valueOf(1L).equals(args[0])
                                        && Thread.currentThread().getName().equals("reverse-price-batch") && reverseBatchReachedFirstRoot != null) {
                                    reverseBatchReachedFirstRoot.countDown();
                                }
                                if (method.getName().equals("selectBySkuIdForUpdate") && Long.valueOf(1L).equals(args[0])
                                        && Thread.currentThread().getName().equals("independent-buyer-refresh") && independentInitializerReachedRoot != null) {
                                    independentInitializerReachedRoot.countDown();
                                }
                                try { return method.invoke(bean, args); }
                                catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                            });
                }
            };
        }
        @Bean ScopePricingFailure scopePricingFailure() { return new ScopePricingFailure(); }
        static class ScopePricingFailure {
            @org.springframework.context.event.EventListener
            @org.springframework.core.annotation.Order(org.springframework.core.Ordered.LOWEST_PRECEDENCE)
            public void onPricing(PricingDependencyChangedEvent event) {
                if (failScopePricing) throw new IllegalStateException("fixture pricing failure");
            }
        }
        @Bean com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort envelopeCrypto() {
            return mock(com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort.class);
        }
        @Bean ObjectMapper objectMapper() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean TaxRateDictionaryAdapter dictionary() {
            TaxRateDictionaryAdapter dictionary = mock(TaxRateDictionaryAdapter.class);
            when(dictionary.requireEnabled(any(),anyString())).thenAnswer(call -> new TaxMetadata(call.getArgument(0),call.getArgument(1),null));
            return dictionary;
        }
    }
}
