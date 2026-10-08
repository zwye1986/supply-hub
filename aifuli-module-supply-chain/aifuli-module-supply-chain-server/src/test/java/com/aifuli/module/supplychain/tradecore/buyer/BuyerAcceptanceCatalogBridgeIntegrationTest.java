package com.aifuli.module.supplychain.tradecore.buyer;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerAdminCommandService;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerAdminCommandService.CreateBuyerCommand;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerAdminCommandService.ContactLine;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerCommandService;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.application.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.domain.*;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.*;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.PricingStatus;
import com.aifuli.module.supplychain.tradecore.profile.domain.L3AdjustMode;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierProfileCommandService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierSupplyScopeService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierCooperativeProductService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierConfigurationCommandService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierOfferPublicationService;
import com.aifuli.module.supplychain.tradecore.supply.application.ConnectorPublicationService;
import com.aifuli.module.supplychain.tradecore.supply.application.ConnectorValidationService;
import com.aifuli.module.supplychain.supplieradapter.metadata.QnmGameOrderV1Metadata;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplierStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus;
import com.aifuli.module.supplychain.tradecore.account.domain.Money;
import com.aifuli.module.supplychain.interfaceapi.admin.BuyerAdminController;
import com.aifuli.module.supplychain.interfaceapi.admin.M1MasterDataAdminController;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import javax.sql.DataSource;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.sql.SQLException;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProductDO;
import com.aifuli.module.supplychain.interfaceapi.admin.pricing.GenericPricingAdminVos.FormulaRuleReqVO;
import com.aifuli.module.supplychain.testsupport.DeterministicSqlInterceptor;
import static com.aifuli.module.supplychain.testsupport.DeterministicSqlInterceptor.await;
import java.time.LocalDateTime;
import static org.assertj.core.api.Assertions.*;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.*;

/** 真实管理Controller及MySQL身份/兼容命名空间门禁；见桥接设计§13.2/§13.3。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BuyerAcceptanceCatalogBridgeIntegrationTest {
    private final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain").withUsername("supply_chain").withPassword("supply_chain");
    private ConfigurableApplicationContext context;
    private ProductCatalogCommandService catalog;
    private BuyerProductCommandService selections;
    private JdbcTemplate jdbc;
    private final AtomicInteger buyers = new AtomicInteger();
    private final DeterministicSqlInterceptor sqlBarrier = new DeterministicSqlInterceptor();
    @BeforeAll
    void start() {
        mysql.start();
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        context = new SpringApplicationBuilder(Config.class).web(WebApplicationType.NONE)
                .properties(Map.of("aifuli.supply-chain.enabled", true,
                        "aifuli.supply-chain.datasource.url", mysql.getJdbcUrl(),
                        "aifuli.supply-chain.datasource.username", mysql.getUsername(),
                        "aifuli.supply-chain.datasource.password", mysql.getPassword(),
                        "aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver",
                        "aifuli.supply-chain.security.key-version", "test-v1",
                        "aifuli.supply-chain.security.envelope-key-base64", key,
                        "aifuli.supply-chain.security.fingerprint-key-base64", key,
                        "aifuli.supply-chain.connector.allowed-hosts", "api.qinameng.com",
                        "aifuli.supply-chain.connector.allowed-adapter-types", QnmGameOrderV1Metadata.TYPE))
                .properties("BC01_TEST_KEY=isolated-test-secret-not-real").run();
        catalog = context.getBean(ProductCatalogCommandService.class);
        selections = context.getBean(BuyerProductCommandService.class);
        jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
        context.getBean("supplyChainSqlSessionFactory", org.apache.ibatis.session.SqlSessionFactory.class)
                .getConfiguration().addInterceptor(sqlBarrier);
        seedCatalog(catalog);
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand("SKU_001_101", "SPU_001", "第二SKU",
                FulfillmentType.DIRECT_RECHARGE.name(), 10000L, "CNY", 1L));
        catalog.changeSkuStatus("SKU_001_101", CatalogEntityStatus.ACTIVE, 1L);
        context.getBean(GenericBatchPricingService.class).initializePlatformDefaults(
                new PlatformSkuPricingInitializationEvent(List.of("SKU_001_100", "SKU_001_101"), 1L));
    }
    @AfterAll
    void stop() { if (context != null) context.close(); mysql.stop(); }
    @AfterEach void resetBarrier() { sqlBarrier.reset(); }

    /** BC-01真实选品Controller与代理事务：两个新价格版本分别留来源，不能只留最后一版。 */
    @Test
    void realInlineSelectionCommitsBothPricingRequestsAndCurrentProductStateWithoutEarlyFlush() {
        String buyer = newBuyer();
        AtomicInteger ordering = new AtomicInteger();
        sqlBarrier.use(new DeterministicSqlInterceptor.Hook() {
            public void before(String statement, String sql, Object params) {
                if (statement.contains("CollationOrderingMapper.orderOutboxKeys")) ordering.incrementAndGet();
            }
        });
        var request = new BuyerAdminController.AddBuyerProductsReqVO();
        var item = new BuyerAdminController.BuyerProductItemReqVO(); item.setPlatformSkuCode("SKU_001_100");
        var pricing = new BuyerAdminController.BuyerProductCreatePricingReqVO();
        var rule = new FormulaRuleReqVO(); rule.setMode("DIRECT_MARKET_PRICE");
        pricing.setDistributionInherited(false); pricing.setDistributionRule(rule);
        pricing.setSalesInherited(true); pricing.setServiceFeeInherited(true); pricing.setHideInherited(true); pricing.setTaxInherited(true);
        item.setPricing(pricing); request.setItems(List.of(item));
        String code = withSyntheticAdmin(() -> context.getBean(BuyerAdminController.class).addProducts(buyer, request).getData()).getFirst();
        var product = context.getBean(BuyerProductMapper.class).selectByCode(code);
        var rows = jdbc.queryForList("SELECT * FROM sc_outbox_event WHERE target_name=? AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.buyerProductCode'))=? ORDER BY id",
                com.aifuli.module.supplychain.infrastructure.outbox.CatalogRefreshMessage.TARGET, code);
        assertThat(rows).as("真实选品状态＋初始化价格＋行内价格共三条请求").hasSize(3);
        assertThat(ordering).as("所有领域写后只进行一次整批数据库分组flush").hasValue(1);
        var versions = jdbc.queryForList("SELECT v.id,v.version_no FROM sc_buyer_sku_pricing_version v JOIN sc_buyer_sku_pricing p ON v.pricing_id=p.id WHERE p.buyer_product_id=? ORDER BY v.version_no", product.getId());
        assertThat(versions).hasSize(2);
        for (var row : rows) {
            var message = com.aifuli.module.supplychain.infrastructure.outbox.CatalogRefreshMessage.parse((String) row.get("payload_json"));
            assertThat(message.operatorId()).isEqualTo(1L);
            if (message.sourceType() == com.aifuli.module.supplychain.infrastructure.outbox.CatalogRefreshMessage.SourceType.BUYER_PRICING) {
                assertThat(versions.stream().anyMatch(v -> v.get("id").toString().equals(message.sourceIdentity())
                        && ((Number) v.get("version_no")).longValue() == message.sourceVersion())).isTrue();
            } else {
                assertThat(message.sourceIdentity()).isEqualTo(code);
                assertThat(message.sourceVersion()).isEqualTo(product.getVersion());
            }
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_append_identity WHERE event_id=? AND binding_status=20", Long.class, row.get("event_id"))).isEqualTo(1);
        }
        var listing = context.getBean(BuyerListingMapper.class).selectByBuyerAndSkuCode(product.getBuyerId(), code);
        assertThat(listing.getCurrentVersionId()).isNull();
        assertThat(listing.getStatus()).isEqualTo(BuyerListingStatus.DRAFT.getCode());
    }

    @Test
    void realStandaloneBuyerPricingSaveCommitsOnlyItsNewVersionRequest() {
        String buyer = newBuyer();
        String code = selectThroughController(buyer, "SKU_001_100").getFirst();
        long before = refreshCount(code);
        var request = new BuyerAdminController.BuyerProductBatchPricingReqVO();
        request.setBuyerProductCodes(List.of(code));
        request.setDistributionInherited(true); request.setSalesInherited(true); request.setServiceFeeInherited(true);
        request.setHideInherited(true); request.setTaxInherited(true);
        withSyntheticAdmin(() -> context.getBean(BuyerAdminController.class).updateProductPricing(buyer, request));
        assertThat(refreshCount(code)).as("单独保存真实价格事务必须持久记录新来源").isEqualTo(before + 1);
    }

    @Test
    void removalAndRevivalUsePersistedProductVersions() {
        String buyer = newBuyer();
        String code = selectThroughController(buyer, "SKU_001_100").getFirst();
        long before = refreshCount(code);
        withSyntheticAdmin(() -> context.getBean(BuyerAdminController.class).retireProduct(buyer, code));
        var removed = context.getBean(BuyerProductMapper.class).selectByCode(code);
        assertThat(refreshCount(code)).isEqualTo(before + 1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE target_name=? AND aggregate_type='BUYER_PRODUCT' AND aggregate_id=? AND aggregate_version=?", Long.class,
                com.aifuli.module.supplychain.infrastructure.outbox.CatalogRefreshMessage.TARGET, code, removed.getVersion())).isEqualTo(1);
        assertThat(selectThroughController(buyer, "SKU_001_100")).containsExactly(code);
        var revived = context.getBean(BuyerProductMapper.class).selectByCode(code);
        assertThat(revived.getVersion()).isGreaterThan(removed.getVersion());
        assertThat(refreshCount(code)).isEqualTo(before + 3);
    }

    @Test
    void platformRebuildAndJoinedMasterDataUpdateFlushOnlyAfterAllDomainWrites() {
        saveRealPositiveMarketPrices();
        String buyer = newBuyer();
        var codes = selectThroughController(buyer, "SKU_001_100", "SKU_001_101");
        var projects = context.getBean(com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminCommandService.class);
        var projectListings = context.getBean(ProjectListingCommandService.class);
        for (int number = 0; number < 2; number++) {
            String project = projects.create(new com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminCommandService.CreateProjectCommand(
                    "BC01继承项目-" + number, buyer, "WELFARE", java.time.LocalDate.of(2026, 9, 1),
                    java.time.LocalDate.of(2026, 12, 31), null, "真实项目后写测试", "ACTIVE", 1L));
            projectListings.addProducts(project, List.of(
                    new ProjectListingCommandService.ListingLine("SKU_001_100", L3AdjustMode.FOLLOW_L2, null, null),
                    new ProjectListingCommandService.ListingLine("SKU_001_101", L3AdjustMode.FOLLOW_L2, null, null)), 1L);
        }
        var pricing = context.getBean(GenericBatchPricingService.class);
        long before = codes.stream().mapToLong(this::refreshCount).sum();
        AtomicInteger ordering = new AtomicInteger();
        AtomicInteger projectWrites = new AtomicInteger();
        sqlBarrier.use(new DeterministicSqlInterceptor.Hook() {
            public void before(String statement, String sql, Object params) {
                if (statement.endsWith("ProjectSkuPricingVersionMapper.insert")) projectWrites.incrementAndGet();
                if (statement.contains("CollationOrderingMapper.orderOutboxKeys")) {
                    assertThat(projectWrites).as("两SKU、各两项目全部版本写完后才flush").hasValue(4);
                    ordering.incrementAndGet();
                }
            }
        });
        pricing.savePlatform(List.of("SKU_001_100", "SKU_001_101"), PlatformDefaultPricingPolicy.create(), 1L);
        assertThat(codes.stream().mapToLong(this::refreshCount).sum()).isEqualTo(before + 2);
        assertThat(ordering).hasValue(1);
        ordering.set(0);
        projectWrites.set(0);
        assertThatCode(() -> catalog.updateProduct("SPU_001", new ProductCatalogCommandService.SaveSpuCommand(
                "SPU_001", "电影票", null,
                jdbc.queryForObject("SELECT id FROM sc_brand WHERE brand_code='BRD_001'", Long.class),
                jdbc.queryForObject("SELECT id FROM sc_product_category WHERE category_code='CAT_002_001'", Long.class),
                List.of(), "MOVIE", "MOVIE", "MOVIE_TICKET", "电影票",
                List.of(), null, null, "VIRTUAL", 1L, 100L, CatalogEntityStatus.ACTIVE.getCode(),
                List.of(new ProductCatalogCommandService.SaveSkuLine("SKU_001_100", "电影票100更新", "DIRECT_RECHARGE",
                        10_000L, 12_000L, null, SuggestedSalePriceRule.equalMarketPrice(), 1L, 1L,
                        CatalogEntityStatus.ACTIVE.getCode()),
                        new ProductCatalogCommandService.SaveSkuLine("SKU_001_101", "电影票101更新", "DIRECT_RECHARGE",
                                10_000L, 13_000L, null, SuggestedSalePriceRule.equalMarketPrice(), 1L, 1L,
                                CatalogEntityStatus.ACTIVE.getCode())), 1L)))
                .doesNotThrowAnyException();
        assertThat(codes.stream().mapToLong(this::refreshCount).sum()).isEqualTo(before + 4);
        assertThat(ordering).hasValue(1);
    }

    @Test
    void unknownLargerPricingTransactionCannotCommitWithoutOwnerEndFlush() {
        String buyer = newBuyer();
        String code = selectThroughController(buyer, "SKU_001_100").getFirst();
        var before = selectionSnapshot();
        var tx = new TransactionTemplate(context.getBean("supplyChainTransactionManager", PlatformTransactionManager.class));
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            context.getBean(GenericBatchPricingService.class).saveBuyer(buyer, List.of(code),
                    GenericBatchPricingService.ProjectOverrides.allInherited(), 1L);
            // 此未知更大事务没有约定的领域收尾；joined pricing不得自己提前flush。
        })).isInstanceOf(com.aifuli.module.supplychain.infrastructure.ledger.SystemIntegrityException.class)
                .hasMessageContaining("未flush");
        assertThat(selectionSnapshot()).isEqualTo(before);
    }

    @Test
    void realControllerFlushFailureAfterFirstBoundSourceRollsBackEntireTwoRowBatch() {
        String buyer = newBuyer();
        var before = selectionSnapshot();
        long boundBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_append_identity WHERE binding_status=20", Long.class);
        long sourceBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE target_name=?", Long.class,
                com.aifuli.module.supplychain.infrastructure.outbox.CatalogRefreshMessage.TARGET);
        AtomicInteger identities = new AtomicInteger();
        sqlBarrier.use(new DeterministicSqlInterceptor.Hook() {
            public void before(String statement, String sql, Object params) {
                if (statement.endsWith("OutboxAppendIdentityMapper.insertSlotOnDuplicateKeyUpdate") && identities.incrementAndGet() == 2) {
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_append_identity WHERE binding_status=20", Long.class))
                            .as("必须是本批第一槽已BOUND，不能借历史账本绿灯").isEqualTo(boundBefore + 1);
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE target_name=?", Long.class,
                            com.aifuli.module.supplychain.infrastructure.outbox.CatalogRefreshMessage.TARGET))
                            .as("故障前本批第一条真实源已写入").isEqualTo(sourceBefore + 1);
                    throw new IllegalStateException("BC01隔离第二账本槽失败");
                }
            }
        });
        assertThatThrownBy(() -> selectWithInlinePricingThroughController(buyer, "SKU_001_100", "SKU_001_101"))
                .hasStackTraceContaining("BC01隔离第二账本槽失败");
        assertThat(identities).hasValue(2);
        sqlBarrier.reset();
        assertThat(selectionSnapshot()).isEqualTo(before);
    }

    private long refreshCount(String code) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE target_name=? AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.buyerProductCode'))=?", Long.class,
                com.aifuli.module.supplychain.infrastructure.outbox.CatalogRefreshMessage.TARGET, code);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"initializePlatformDefaults", "initializeBuyerProduct", "recalculatePlatformSku"})
    void standalonePricingListenerCommitsItsRealVersionRequestWithOneEndFlush(String entry) {
        String skuCode = "SKU_001_100";
        if (entry.equals("initializePlatformDefaults")) {
            catalog.createSpu(new ProductCatalogCommandService.CreateSpuCommand("SPU_002", "BRD_001", "CAT_002_001",
                    "MOVIE", "MOVIE", "MOVIE_TICKET", "独立监听fixture", null, null, null, 1L));
            catalog.changeSpuStatus("SPU_002", CatalogEntityStatus.ACTIVE, 1L);
            skuCode = catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand("SKU_002_100", "SPU_002",
                    "未初始化SKU", FulfillmentType.DIRECT_RECHARGE.name(), 10_000L, Money.CURRENCY_CNY, 1L));
            catalog.changeSkuStatus(skuCode, CatalogEntityStatus.ACTIVE, 1L);
        }
        String buyer = newBuyer();
        String code = selectThroughController(buyer, skuCode).getFirst();
        var product = context.getBean(BuyerProductMapper.class).selectByCode(code);
        long before = refreshCount(code);
        var pricing = context.getBean(GenericBatchPricingService.class);
        AtomicInteger ordering = new AtomicInteger();
        sqlBarrier.use(new DeterministicSqlInterceptor.Hook() {
            public void before(String statement, String sql, Object params) {
                if (statement.contains("CollationOrderingMapper.orderOutboxKeys")) ordering.incrementAndGet();
            }
        });
        switch (entry) {
            case "initializePlatformDefaults" -> pricing.initializePlatformDefaults(
                    new PlatformSkuPricingInitializationEvent(List.of(skuCode), 1L));
            case "initializeBuyerProduct" -> pricing.initializeBuyerProduct(new BuyerProductPricingInitializationEvent(product.getId(), 1L));
            case "recalculatePlatformSku" -> pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(product.getPlatformSkuId()));
            default -> throw new AssertionError("未知监听入口: " + entry);
        }
        assertThat(refreshCount(code)).isEqualTo(before + 1);
        assertThat(ordering).hasValue(1);
        var identity = context.getBean(BuyerSkuPricingMapper.class).selectByBuyerProductId(product.getId());
        var version = context.getBean(BuyerSkuPricingVersionMapper.class).selectById(identity.getCurrentVersionId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE target_name=? AND aggregate_id=? AND aggregate_version=?", Long.class,
                com.aifuli.module.supplychain.infrastructure.outbox.CatalogRefreshMessage.TARGET, version.getId().toString(), version.getVersionNo())).isEqualTo(1);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void offerPublicationAndSelfCalledListOnShelfCommitReadyPricingRequest(boolean listOnShelf) {
        saveRealPositiveMarketPrices();
        String buyer = newBuyer();
        String code = selectThroughController(buyer, "SKU_001_100").getFirst();
        var config = context.getBean(SupplierConfigurationCommandService.class);
        String supplier = config.createSupplier(new SupplierConfigurationCommandService.CreateSupplierCommand(
                null, "BC01本地发布fixture", "BC01", "STANDARD_SUPPLIER", null, 1L));
        context.getBean(SupplierSupplyScopeService.class).replaceAll(supplier, List.of(
                new SupplierSupplyScopeService.ScopeLine("MOVIE", "MOVIE", "MOVIE_TICKET", List.of("API_DIRECT"), 100L, 1L)), 1L);
        String slot = config.createCredentialSlot(new SupplierConfigurationCommandService.CreateCredentialSlotCommand(
                "ENV", "env:BC01_TEST_KEY", "test-****", "v1", 1L));
        var connector = config.createConnectorDraft(new SupplierConfigurationCommandService.CreateConnectorDraftCommand(
                supplier, "PRIMARY", QnmGameOrderV1Metadata.TYPE, "https://api.qinameng.com", "test-merchant", slot,
                "V1", "/callbacks/qnm/game-order/v1", 3_000, 10_000, 100, 20, "{}", 1L));
        config.initializeMappings(connector.connectorVersionId(), 1L);
        context.getBean(ConnectorValidationService.class).validate(new ConnectorValidationService.ValidateConnectorCommand(
                connector.connectorVersionId(), Set.of("ISSUE_ASSET", "CREATE_RECHARGE", "QUERY_ORDER", "RECEIVE_CALLBACK", "QUERY_BALANCE"),
                java.time.Duration.ofMinutes(10), 1L, "隔离本地配置校验", "bc01-validation"));
        context.getBean(ConnectorPublicationService.class).publish(new ConnectorPublicationService.PublishConnectorCommand(
                connector.connectorNo(), connector.connectorVersionId(), 0L, 1L, "隔离连接器发布", "bc01-connector", null, null));
        var tx = new TransactionTemplate(context.getBean("supplyChainTransactionManager", PlatformTransactionManager.class));
        String offerNo = tx.execute(status -> {
            String no = context.getBean(SupplierCooperativeProductService.class).createPublished(supplier, List.of(
                    new SupplierCooperativeProductService.DraftLine("SKU_001_100", "FIXED", 6_000L, null, null, "API_DIRECT", 100L, 1L, "TEST-100")), 1L).getFirst();
            context.getBean(com.aifuli.module.supplychain.infrastructure.ledger.LocalLedgerIntentCollector.class).flush();
            return no;
        });
        var publication = context.getBean(SupplierOfferPublicationService.class);
        String source = publication.createRemoteOnDemandInventory(new SupplierOfferPublicationService.CreateInventorySourceCommand(
                supplier, "SKU_001_100", "isolated-source", 1L));
        publication.activateInventorySource(source, 0L, 1L);
        var offer = context.getBean(com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper.class).selectByNo(offerNo);
        var profile = new QnmGameOrderV1Metadata().defaultExecutionProfile();
        long before = refreshCount(code);
        AtomicInteger ordering = new AtomicInteger();
        sqlBarrier.use(new DeterministicSqlInterceptor.Hook() {
            public void before(String statement, String sql, Object params) {
                if (statement.contains("CollationOrderingMapper.orderOutboxKeys")) ordering.incrementAndGet();
            }
        });
        assertThatCode(() -> {
            if (listOnShelf) {
                publication.listOnShelf(new SupplierOfferPublicationService.ListOnShelfCommand(supplier, offerNo, null, 1L, "bc01-list", null, null));
            } else {
                publication.publish(new SupplierOfferPublicationService.PublishOfferCommand(offerNo, offer.getVersion(),
                        "TEST-100", 6_000L, connector.connectorVersionId(), source, 1L, 100L, 1L, "CREATE_RECHARGE",
                        profile.completionMode().code(), profile.createIdempotencyMode().code(), profile.unknownResultPolicy().code(),
                        profile.partialDeliveryMode().code(), profile.resultMultiplicity().code(), profile.fulfillmentConfigJson(),
                        context.getBean(com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock.class).now(),
                        null, "BC01隔离发布", 1L, "bc01-publish", null, null));
            }
        }).doesNotThrowAnyException();
        assertThat(refreshCount(code)).isEqualTo(before + 1);
        assertThat(ordering).hasValue(1);
        var product = context.getBean(BuyerProductMapper.class).selectByCode(code);
        var identity = context.getBean(BuyerSkuPricingMapper.class).selectByBuyerProductId(product.getId());
        var current = context.getBean(BuyerSkuPricingVersionMapper.class).selectById(identity.getCurrentVersionId());
        assertThat(identity.getPricingStatus()).isEqualTo(PricingStatus.READY.name());
        assertThat(current.getPricingStatus()).isEqualTo(PricingStatus.READY.name());
        assertThat(current.getDistributionPriceCents()).isPositive();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE target_name=? AND aggregate_type='BUYER_PRICING_VERSION' AND aggregate_id=? AND aggregate_version=?", Long.class,
                com.aifuli.module.supplychain.infrastructure.outbox.CatalogRefreshMessage.TARGET, current.getId().toString(), current.getVersionNo())).isEqualTo(1);
    }

    /** 真实供货代理及同步定价监听；全程仅隔离MySQL，未注册或调用任何供应商通信。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"createPublished", "createDrafts", "supplierStatus", "commercial", "offerStatus", "retire"})
    void cooperativeCreateDraftsAliasFlushesOnceAndSupplierStatusRebuildsAllSkus(String action) {
        String buyer = newBuyer();
        var codes = selectThroughController(buyer, "SKU_001_100", "SKU_001_101");
        var profiles = context.getBean(SupplierProfileCommandService.class);
        String supplier = profiles.create(new SupplierProfileCommandService.CreateSupplierProfileCommand(
                "BC01隔离供应商", List.of(new SupplierProfileCommandService.ContactLine("测试", "13800138000", null)),
                "NATIONWIDE", List.of(), false, null, null, null, 7, null, LocalDateTime.of(1970, 1, 1, 0, 0),
                SupplierStatus.ACTIVE, null, "测试公司-" + action, "91110000000000099X", "测试", "0005", "13900139000",
                "测试地址", "测试银行", "6222021234567890", null, null, null, null, List.of(), List.of(),
                0L, 1L, "bc01-supplier"));
        context.getBean(SupplierSupplyScopeService.class).replaceAll(supplier, List.of(
                new SupplierSupplyScopeService.ScopeLine("MOVIE", "MOVIE", "MOVIE_TICKET", List.of("API_DIRECT"), 100L, 1L)), 1L);
        var offers = context.getBean(SupplierCooperativeProductService.class);
        long before = codes.stream().mapToLong(this::refreshCount).sum();
        AtomicInteger ordering = new AtomicInteger();
        sqlBarrier.use(new DeterministicSqlInterceptor.Hook() {
            public void before(String statement, String sql, Object params) {
                if (statement.contains("CollationOrderingMapper.orderOutboxKeys")) ordering.incrementAndGet();
            }
        });
        var draftA = new SupplierCooperativeProductService.DraftLine("SKU_001_100", "FIXED", 8_000L, null, null, "API_DIRECT", 100L, 1L, "TEST-100");
        var draftB = new SupplierCooperativeProductService.DraftLine("SKU_001_101", "FIXED", 9_000L, null, null, "API_DIRECT", 100L, 1L, "TEST-101");
        if (action.startsWith("create")) {
            assertThatCode(() -> {
                var numbers = action.equals("createPublished")
                        ? offers.createPublished(supplier, List.of(draftA, draftB), 1L)
                        : offers.createDrafts(supplier, List.of(draftA, draftB), 1L);
                assertThat(numbers).hasSize(2);
            }).doesNotThrowAnyException();
            assertThat(codes.stream().mapToLong(this::refreshCount).sum()).isEqualTo(before + 2);
        } else {
            // 前置由明确拥有事务的测试编排调用真实代理并显式最终flush；受测入口仍单独走真实新事务。
            var tx = new TransactionTemplate(context.getBean("supplyChainTransactionManager", PlatformTransactionManager.class));
            var numbers = tx.execute(status -> {
                var result = offers.createPublished(supplier, List.of(draftA, draftB), 1L);
                context.getBean(com.aifuli.module.supplychain.infrastructure.ledger.LocalLedgerIntentCollector.class).flush();
                return result;
            });
            ordering.set(0);
            long afterSetup = codes.stream().mapToLong(this::refreshCount).sum();
            assertThatCode(() -> {
                switch (action) {
                    case "supplierStatus" -> profiles.changeStatus(supplier, SupplierStatus.SUSPENDED, 1L);
                    case "commercial" -> offers.updateCommercial(supplier, numbers.getFirst(),
                            new SupplierCooperativeProductService.DraftLine("SKU_001_100", "FIXED", 7_000L, null, null, "API_DIRECT", 100L, 1L, "TEST-100"), 1L);
                    case "offerStatus" -> offers.changeOfferStatus(supplier, numbers.getFirst(), OfferStatus.SUSPENDED, 1L);
                    case "retire" -> offers.retire(supplier, numbers.getFirst(), 1L);
                    default -> throw new AssertionError("未定义受测入口: " + action);
                }
            }).doesNotThrowAnyException();
            assertThat(codes.stream().mapToLong(this::refreshCount).sum()).isEqualTo(afterSetup + (action.equals("supplierStatus") ? 2 : 1));
        }
        assertThat(ordering).as("%s真实最外层事务只flush一次", action).hasValue(1);
    }

    @Test
    void reservedPrefixUsesDatabaseCollationIncludingCombiningCharacterLength() {
        for (String code : List.of("BPD_x", "bpd_x", "  bpd_x  ", "B\u0301PD_x", "bṕd_x")) {
            String buyer = newBuyer();
            assertThatThrownBy(() -> catalog.createBuyerListing(new ProductCatalogCommandService.CreateBuyerListingCommand(
                    buyer, "SKU_001_100", code, 1L))).isInstanceOf(ServiceException.class)
                    .extracting(e -> ((ServiceException) e).getCode()).isEqualTo(BUYER_CATALOG_CODE_CONFLICT.getCode());
            assertThat(count("sc_buyer_listing", buyer)).isZero();
        }
    }
    @Test
    void realMapperConvertsBothBindingsUnderUtf8mb3AndUtf8mb4ConnectionCharsets() throws Exception {
        var factory = context.getBean("supplyChainSqlSessionFactory", org.apache.ibatis.session.SqlSessionFactory.class);
        for (String charset : List.of("utf8mb3", "utf8mb4")) {
            // 两种真实连接字符集均能表示组合字符；不以手写等价SQL代替受测XML Mapper。
            try (var session = factory.openSession(); var statement = session.getConnection().createStatement()) {
                String originalCharset, originalCollation;
                try (var result = statement.executeQuery("SELECT @@character_set_connection,@@collation_connection")) {
                    assertThat(result.next()).isTrue();
                    originalCharset = result.getString(1); originalCollation = result.getString(2);
                }
                try {
                    statement.execute("SET NAMES " + charset);
                    try (var result = statement.executeQuery("SELECT @@character_set_connection")) {
                        assertThat(result.next()).isTrue();
                        assertThat(result.getString(1)).isEqualTo(charset);
                    }
                    var mapper = session.getMapper(BuyerListingMapper.class);
                    for (String code : List.of("BPD_x", "bpd_x", "B\u0301PD_x", "bṕd_x")) {
                        assertThat(mapper.isReservedBuyerProductCode(code, "BPD_")).as("%s / %s", charset, code).isTrue();
                    }
                    assertThat(mapper.isReservedBuyerProductCode("外部-é—编码", "BPD_")).isFalse();
                } finally {
                    // 归还池连接之前恢复数据库返回的原始设置，避免影响其它真实SQL测试。
                    statement.execute("SET NAMES " + originalCharset + " COLLATE " + originalCollation);
                }
            }
        }
    }
    @Test
    void concurrentManualReuseRejectsAnotherSkuBindingOfActualBpdAndCaseTrimVariants() throws Exception {
        for (int variant = 0; variant < 3; variant++) {
            String buyer = newBuyer();
            String no = catalog.createBuyerListing(new ProductCatalogCommandService.CreateBuyerListingCommand(
                    buyer, "SKU_001_101", "并发旧别名", 1L));
            var manual = context.getBean(BuyerListingMapper.class).selectByListingNo(no);
            var commercialBefore = commercialSnapshot();
            var attemptedCode = new AtomicReference<String>();
            CountDownLatch reusingManual = new CountDownLatch(1), competingRequestFinished = new CountDownLatch(1);
            AtomicBoolean paused = new AtomicBoolean();
            sqlBarrier.use(new DeterministicSqlInterceptor.Hook() {
                public void after(String statement, String sql, Object params) throws Exception {
                    if (!Thread.currentThread().getName().equals("manual-reuse")) return;
                    if (statement.endsWith("BuyerProductMapper.insert")) attemptedCode.set(row(params, BuyerProductDO.class).getBuyerProductCode());
                    if (statement.contains("BuyerListingMapper") && sql.contains("platform_sku_id")
                            && sql.contains("WHERE") && !sql.toUpperCase().contains("FOR UPDATE")
                            && paused.compareAndSet(false, true)) {
                        assertThat(attemptedCode.get()).isNotBlank();
                        assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                        reusingManual.countDown(); await(competingRequestFinished);
                    }
                }
            });
            try (var executor = Executors.newSingleThreadExecutor(r -> new Thread(r, "manual-reuse"))) {
                var selection = executor.submit(() -> selectThroughController(buyer, "SKU_001_101"));
                try {
                    await(reusingManual);
                    String code = switch (variant) {
                        case 0 -> attemptedCode.get();
                        case 1 -> attemptedCode.get().toLowerCase(Locale.ROOT);
                        default -> "  " + attemptedCode.get().toLowerCase(Locale.ROOT) + "  ";
                    };
                    var request = new M1MasterDataAdminController.CreateListingReqVO();
                    request.setBuyerCode(buyer); request.setPlatformSkuCode("SKU_001_100"); request.setBuyerSkuCode(code);
                    assertThatThrownBy(() -> context.getBean(M1MasterDataAdminController.class).createListing(request))
                            .isInstanceOf(ServiceException.class).extracting(e -> ((ServiceException) e).getCode())
                            .isEqualTo(BUYER_CATALOG_CODE_CONFLICT.getCode());
                } finally { competingRequestFinished.countDown(); }
                assertThat(selection.get(30, TimeUnit.SECONDS)).containsExactly(attemptedCode.get());
            }
            sqlBarrier.reset();
            var product = context.getBean(BuyerProductMapper.class).selectByCode(attemptedCode.get());
            assertThat(context.getBean(BuyerListingMapper.class).selectByListingNo(no)).isEqualTo(manual);
            assertThat(context.getBean(BuyerAcceptanceCatalogResolver.class).resolve(product.getBuyerId(), attemptedCode.get()).listingId()).isEqualTo(manual.getId());
            assertThat(count("sc_buyer_listing", buyer)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_buyer_listing WHERE buyer_id=? AND platform_sku_id<>?", Long.class, manual.getBuyerId(), manual.getPlatformSkuId())).isZero();
            assertThat(commercialSnapshot()).isEqualTo(commercialBefore);
        }
    }
    @Test
    void newNonAsciiExternalCodeIsTrimmedAndSavedWithoutAsciiRestriction() {
        String buyer = newBuyer();
        String no = catalog.createBuyerListing(new ProductCatalogCommandService.CreateBuyerListingCommand(
                buyer, "SKU_001_100", "  外部-é—编码  ", 1L));
        assertThat(context.getBean(BuyerListingMapper.class).selectByListingNo(no).getBuyerSkuCode())
                .isEqualTo("外部-é—编码");
    }
    @Test
    void realSelectionControllerCreatesDraftUnknownAndOldPublishControllerRejectsExternalPrice() {
        String buyer = newBuyer();
        String code = selectThroughController(buyer, "SKU_001_100").getFirst();
        var product = context.getBean(BuyerProductMapper.class).selectByCode(code);
        var listing = context.getBean(BuyerListingMapper.class).selectByBuyerAndSkuCode(product.getBuyerId(), code);
        assertThat(listing.getBuyerProductId()).isEqualTo(product.getId());
        assertThat(listing.getManagementMode()).isEqualTo("AUTO_SELECTION");
        assertThat(listing.getStatus()).isEqualTo(BuyerListingStatus.DRAFT.getCode());
        assertThat(listing.getCurrentVersionId()).isNull();
        var projection = context.getBean(BuyerListingAvailabilityMapper.class).selectByListingId(listing.getId());
        assertThat(projection.getAvailability()).isEqualTo(ListingAvailability.UNKNOWN.getCode());
        assertThat(projection.getReasonCode()).isEqualTo("NOT_EVALUATED");
        var price = context.getBean(BuyerSkuPricingMapper.class).selectByBuyerProductId(product.getId());
        assertThat(price.getCurrentVersionId()).isNotNull();
        var commercialBefore = commercialSnapshot();
        var request = new M1MasterDataAdminController.PublishListingReqVO();
        request.setListingNo(listing.getListingNo()); request.setExpectedListingVersion(0L);
        request.setBuyerSettlementUnitPrice(999L); request.setDisplayName("外部价");
        request.setValidFrom(LocalDateTime.of(2026, 10, 4, 0, 0)); request.setPublishReason("测试");
        assertThatThrownBy(() -> context.getBean(M1MasterDataAdminController.class).publishListing(request))
                .isInstanceOf(ServiceException.class).extracting(e -> ((ServiceException) e).getCode())
                .isEqualTo(BUYER_CATALOG_AUTO_MANAGED.getCode());
        var status = new M1MasterDataAdminController.ChangeListingStatusReqVO();
        status.setListingNo(listing.getListingNo()); status.setExpectedListingVersion(0L); status.setTargetStatus("PUBLISHED");
        assertThatThrownBy(() -> context.getBean(M1MasterDataAdminController.class).changeListingStatus(status))
                .isInstanceOf(ServiceException.class).extracting(e -> ((ServiceException) e).getCode())
                .isEqualTo(BUYER_CATALOG_NOT_READY.getCode());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_buyer_listing_version WHERE listing_id=?", Long.class, listing.getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_buyer_catalog_change WHERE listing_id=?", Long.class, listing.getId())).isZero();
        assertThat(refreshCount(code)).as("BC-01真实价格与状态请求存在，但不冒称商业已发布").isEqualTo(2);
        assertThat(commercialSnapshot()).isEqualTo(commercialBefore);
    }
    @Test
    void manualListingIsReadOnlyReusedAndBpdRevivalKeepsSameIdentities() {
        String buyer = newBuyer();
        String no = catalog.createBuyerListing(new ProductCatalogCommandService.CreateBuyerListingCommand(buyer, "SKU_001_100", "原别名", 1L));
        var before = context.getBean(BuyerListingMapper.class).selectByListingNo(no);
        String code = selectThroughController(buyer, "SKU_001_100").getFirst();
        selections.retire(buyer, code, 1L);
        assertThat(selectThroughController(buyer, "SKU_001_100")).containsExactly(code);
        var after = context.getBean(BuyerListingMapper.class).selectByListingNo(no);
        assertThat(after).isEqualTo(before);
        assertThat(context.getBean(BuyerAcceptanceCatalogResolver.class).resolve(before.getBuyerId(), code).listingId()).isEqualTo(before.getId());
    }
    @Test
    void autoRemovalAndRevivalKeepOriginalProductCodeIdAndDraftListing() {
        String buyer = newBuyer();
        String code = selectThroughController(buyer, "SKU_001_100").getFirst();
        var product = context.getBean(BuyerProductMapper.class).selectByCode(code);
        var listing = context.getBean(BuyerListingMapper.class).selectByBuyerAndSku(product.getBuyerId(), product.getPlatformSkuId());
        var commercialBefore = commercialSnapshot();
        Long pricingId = context.getBean(BuyerSkuPricingMapper.class).selectByBuyerProductId(product.getId()).getId();
        long versions = jdbc.queryForObject("SELECT COUNT(*) FROM sc_buyer_sku_pricing_version WHERE pricing_id=?", Long.class, pricingId);
        selections.retire(buyer, code, 1L);
        assertThat(selectThroughController(buyer, "SKU_001_100")).containsExactly(code);
        assertThat(context.getBean(BuyerProductMapper.class).selectByCode(code).getId()).isEqualTo(product.getId());
        assertThat(context.getBean(BuyerListingMapper.class).selectByListingNo(listing.getListingNo())).isEqualTo(listing);
        assertThat(commercialSnapshot()).isEqualTo(commercialBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_buyer_sku_pricing_version WHERE pricing_id=?", Long.class, pricingId)).isEqualTo(versions + 1);
    }
    @Test
    void retiredAutoRejectsRevivalAndEnsureIdentityWithEntireTwoRowBatchRolledBack() {
        String buyer = newBuyer();
        String code = selectThroughController(buyer, "SKU_001_101").getFirst();
        var product = context.getBean(BuyerProductMapper.class).selectByCode(code);
        var listing = context.getBean(BuyerListingMapper.class).selectByBuyerAndSku(product.getBuyerId(), product.getPlatformSkuId());
        changeStatusThroughController(listing, BuyerListingStatus.RETIRED);
        selections.retire(buyer, code, 1L);
        var before = selectionSnapshot();
        assertThatThrownBy(() -> selectThroughController(buyer, "SKU_001_100", "SKU_001_101"))
                .isInstanceOf(ServiceException.class).extracting(e -> ((ServiceException) e).getCode())
                .isEqualTo(BUYER_CATALOG_RETIRED.getCode());
        assertThat(selectionSnapshot()).isEqualTo(before);
        assertThatThrownBy(() -> selections.ensureIdentity(code, 1L))
                .isInstanceOf(ServiceException.class).extracting(e -> ((ServiceException) e).getCode())
                .isEqualTo(BUYER_CATALOG_RETIRED.getCode());
        assertThat(selectionSnapshot()).isEqualTo(before);
    }
    @Test
    void publishedAndSuspendedManualReusePreservesEveryCommercialVersionPriceAndLifecycle() {
        for (boolean suspended : List.of(false, true)) {
            String buyer = newBuyer();
            String no = catalog.createBuyerListing(new ProductCatalogCommandService.CreateBuyerListingCommand(
                    buyer, "SKU_001_100", "人工商业原码", 1L));
            publishManualThroughController(no, 0L, 8123L, "原人工版本一");
            publishManualThroughController(no, 1L, 9234L, "原人工版本二");
            var listing = context.getBean(BuyerListingMapper.class).selectByListingNo(no);
            if (suspended) changeStatusThroughController(listing, BuyerListingStatus.SUSPENDED);
            listing = context.getBean(BuyerListingMapper.class).selectByListingNo(no);
            var before = commercialSnapshot();
            String code = selectThroughController(buyer, "SKU_001_100").getFirst();
            selections.retire(buyer, code, 1L);
            assertThat(selectThroughController(buyer, "SKU_001_100")).containsExactly(code);
            assertThat(context.getBean(BuyerListingMapper.class).selectByListingNo(no)).isEqualTo(listing);
            assertThat(jdbc.queryForList("SELECT buyer_settlement_unit_price FROM sc_buyer_listing_version WHERE listing_id=? ORDER BY version_no", Long.class, listing.getId())).containsExactly(8123L, 9234L);
            assertThat(commercialSnapshot()).isEqualTo(before);
        }
    }
    @Test
    void realStatusControllerCannotResumeIsolatedSuspendedAutoEvenWithCurrentCommercialVersion() {
        String buyer = newBuyer();
        String code = selectThroughController(buyer, "SKU_001_100").getFirst();
        var product = context.getBean(BuyerProductMapper.class).selectByCode(code);
        var listing = context.getBean(BuyerListingMapper.class).selectByBuyerAndSku(product.getBuyerId(), product.getPlatformSkuId());
        // 隔离负例：A没有自动publisher，此未来/异常状态只用于失败关闭，绝非成功可售闭环。
        // 不绕旧publisher发布AUTO外部价；构造非空current指针，防止仅测NULL遗漏恢复漏洞。
        Long sourceVersion = context.getBean(BuyerSkuPricingMapper.class).selectByBuyerProductId(product.getId()).getCurrentVersionId();
        var version = BuyerListingVersionDO.builder().listingId(listing.getId()).versionNo(1)
                .buyerSettlementUnitPrice(777L).currency("CNY").displayName("隔离AUTO恢复负例")
                .minQuantity(1L).maxQuantity(1L).validFrom(LocalDateTime.of(2026, 10, 1, 0, 0))
                .publishReason("仅失败关闭fixture").publishedBy(1L).publishedAt(LocalDateTime.now()).createdAt(LocalDateTime.now())
                .sourceBuyerPricingVersionId(sourceVersion).commercialSnapshotDigest(new byte[32]).build();
        context.getBean(BuyerListingVersionMapper.class).insert(version);
        jdbc.update("UPDATE sc_buyer_listing SET status=?,current_version_id=? WHERE id=?", BuyerListingStatus.SUSPENDED.getCode(), version.getId(), listing.getId());
        var suspended = context.getBean(BuyerListingMapper.class).selectByListingNo(listing.getListingNo());
        var before = commercialSnapshot();
        assertThatThrownBy(() -> changeStatusThroughController(suspended, BuyerListingStatus.PUBLISHED))
                .isInstanceOf(ServiceException.class).extracting(e -> ((ServiceException) e).getCode())
                .isEqualTo(BUYER_CATALOG_NOT_READY.getCode());
        assertThat(commercialSnapshot()).isEqualTo(before);
    }
    @Test
    void activeAndRollbackOnlyOuterTransactionsAreRejectedBeforeWriting() {
        for (boolean rollbackOnly : List.of(false, true)) {
            String buyer = newBuyer();
            var tx = new TransactionTemplate(context.getBean("supplyChainTransactionManager", PlatformTransactionManager.class));
            tx.executeWithoutResult(status -> {
                if (rollbackOnly) status.setRollbackOnly();
                assertThatThrownBy(() -> selectThroughController(buyer, "SKU_001_100"))
                        .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
            });
            assertThat(count("sc_buyer_product", buyer)).isZero();
            assertThat(count("sc_buyer_listing", buyer)).isZero();
        }
    }
    @Test
    void internalRepairCreatesMissingIdentityWithoutRefreshingAndRejectsOuterTransaction() {
        String buyer = newBuyer();
        String code = selectThroughController(buyer, "SKU_001_100").getFirst();
        var product = context.getBean(BuyerProductMapper.class).selectByCode(code);
        var original = context.getBean(BuyerListingMapper.class).selectByBuyerAndSkuCode(product.getBuyerId(), code);
        // 隔离模拟A升级前真实BPD缺失受理关系；仅删除旧关系，修复成功须由真实应用服务写入。
        jdbc.update("DELETE FROM sc_buyer_listing_availability WHERE listing_id=?", original.getId());
        jdbc.update("DELETE FROM sc_buyer_listing WHERE id=?", original.getId());
        String repairedNo = selections.ensureIdentity(code, 1L);
        assertThat(repairedNo).isNotBlank();
        var repaired = context.getBean(BuyerListingMapper.class).selectByListingNo(repairedNo);
        assertThat(repaired.getBuyerProductId()).isEqualTo(product.getId());
        assertThat(repaired.getStatus()).isEqualTo(BuyerListingStatus.DRAFT.getCode());
        assertThat(selections.ensureIdentity(code, 1L)).isEqualTo(repairedNo);
        var tx = new TransactionTemplate(context.getBean("supplyChainTransactionManager", PlatformTransactionManager.class));
        tx.executeWithoutResult(status -> assertThatThrownBy(() -> selections.ensureIdentity(code, 1L))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class));
    }
    @Test
    void secondRowRealUniqueRaceRollsBackWholeBatchBeforeIndependentProbeAndRerunsEverything() throws Exception {
        String buyer = newBuyer();
        Long secondSku = context.getBean(PlatformSkuMapper.class).selectByCode("SKU_001_101").getId();
        CountDownLatch secondInsert = new CountDownLatch(1), winnerCommitted = new CountDownLatch(1);
        AtomicBoolean paused = new AtomicBoolean(), checkedProbe = new AtomicBoolean();
        List<String> rolledBackCodes = new CopyOnWriteArrayList<>();
        sqlBarrier.use(new DeterministicSqlInterceptor.Hook() {
            public void before(String statement, String sql, Object params) throws Exception {
                if (Thread.currentThread().getName().equals("batch-race") && statement.endsWith("BuyerListingMapper.insert")) {
                    var row = params instanceof BuyerListingDO direct ? direct : (BuyerListingDO) ((Map<?, ?>) params).get("et");
                    rolledBackCodes.add(row.getBuyerSkuCode());
                    if (row.getPlatformSkuId().equals(secondSku) && paused.compareAndSet(false, true)) {
                        assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                        secondInsert.countDown(); await(winnerCommitted);
                    }
                }
                if (Thread.currentThread().getName().equals("batch-race") && paused.get()
                        && sql.contains("sc_buyer_listing") && sql.toUpperCase().contains("FOR UPDATE")
                        && checkedProbe.compareAndSet(false, true)) {
                    // worker代理已退出；probe当前连接也只能看见获胜MANUAL，不可看见前半批写入。
                    assertThat(count("sc_buyer_product", buyer)).isZero();
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_buyer_sku_pricing p JOIN sc_buyer_product b ON b.id=p.buyer_product_id WHERE b.buyer_id=(SELECT id FROM sc_buyer WHERE buyer_code=?)", Long.class, buyer)).isZero();
                }
            }
        });
        try (var executor = Executors.newSingleThreadExecutor(r -> new Thread(r, "batch-race"))) {
            Future<List<String>> result = executor.submit(() -> selectThroughController(buyer, "SKU_001_100", "SKU_001_101"));
            try {
                await(secondInsert);
                catalog.createBuyerListing(new ProductCatalogCommandService.CreateBuyerListingCommand(buyer, "SKU_001_101", "获胜旧别名", 1L));
            } finally { winnerCommitted.countDown(); }
            List<String> codes = result.get(30, TimeUnit.SECONDS);
            assertThat(checkedProbe).isTrue();
            assertThat(codes).hasSize(2).doesNotContain(rolledBackCodes.get(0), rolledBackCodes.get(1));
            assertThat(count("sc_buyer_product", buyer)).isEqualTo(2);
            assertThat(count("sc_buyer_listing", buyer)).isEqualTo(2);
            for (String code : codes) {
                var product = context.getBean(BuyerProductMapper.class).selectByCode(code);
                assertThat(product).isNotNull();
                assertThat(context.getBean(BuyerSkuPricingMapper.class).selectByBuyerProductId(product.getId()).getCurrentVersionId()).isNotNull();
            }
        }
    }
    @Test
    void selectionSameSkuCompetitionHasOneCommittedIdentityAndKeepsOrdinaryDuplicateError() throws Exception {
        String buyer = newBuyer();
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<Object> action = () -> { await(start); try { return selectThroughController(buyer, "SKU_001_100"); }
                catch (ServiceException error) { return error; } };
            var first = executor.submit(action); var second = executor.submit(action); start.countDown();
            var results = List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
            assertThat(results.stream().filter(List.class::isInstance)).hasSize(1);
            assertThat(results.stream().filter(ServiceException.class::isInstance).map(ServiceException.class::cast))
                    .singleElement().extracting(ServiceException::getCode).isEqualTo(BUYER_PRODUCT_DUPLICATE.getCode());
            assertThat(count("sc_buyer_product", buyer)).isEqualTo(1);
            assertThat(count("sc_buyer_listing", buyer)).isEqualTo(1);
        }
    }
    @Test
    void projectionTechnicalFailureRollsBackAllProductsPricesAndIdentities() {
        String buyer = newBuyer();
        AtomicInteger inserts = new AtomicInteger();
        sqlBarrier.use(new DeterministicSqlInterceptor.Hook() {
            public void before(String statement, String sql, Object params) {
                if (statement.endsWith("BuyerListingAvailabilityMapper.insert") && inserts.incrementAndGet() == 2) {
                    throw new IllegalStateException("隔离投影技术失败");
                }
            }
        });
        assertThatThrownBy(() -> selectThroughController(buyer, "SKU_001_100", "SKU_001_101"))
                .hasStackTraceContaining("隔离投影技术失败");
        assertThat(count("sc_buyer_product", buyer)).isZero();
        assertThat(count("sc_buyer_listing", buyer)).isZero();
    }
    @Test
    void secondRowInlineSaveBuyerRealSqlFailureRollsBackL2InheritedInlinePricesAndCatalog() {
        seedNegativeL1Fixture();
        String buyer = newBuyer();
        var before = selectionSnapshot();
        List<Long> pricingIds = new ArrayList<>();
        List<Integer> writtenVersionAttempts = new ArrayList<>();
        AtomicInteger products = new AtomicInteger(), probes = new AtomicInteger();
        AtomicBoolean failedInSaveBuyer = new AtomicBoolean();
        sqlBarrier.use(new DeterministicSqlInterceptor.Hook() {
            public void before(String statement, String sql, Object params) {
                if (statement.endsWith("BuyerProductMapper.insert")) products.incrementAndGet();
                if (statement.contains("BuyerListingMapper") && sql.toUpperCase().contains("FOR UPDATE")) probes.incrementAndGet();
                if (statement.endsWith("BuyerSkuPricingVersionMapper.insert")) {
                    var version = row(params, BuyerSkuPricingVersionDO.class);
                    if (!pricingIds.contains(version.getPricingId())) pricingIds.add(version.getPricingId());
                    if (pricingIds.size() == 2 && version.getVersionNo() == 2) {
                        assertThat(version.getOverrideJson()).contains("\"distributionInherited\":false");
                        assertThat(writtenVersionAttempts).containsExactly(1, 2, 1);
                        // 两行L2、继承价格、LST/投影和第一行行内价格已在真实worker事务写入。
                        assertThat(count("sc_buyer_product", buyer)).isEqualTo(2);
                        assertThat(count("sc_buyer_listing", buyer)).isEqualTo(2);
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_buyer_product_l2_override_version WHERE buyer_product_id IN (SELECT id FROM sc_buyer_product WHERE buyer_id=(SELECT id FROM sc_buyer WHERE buyer_code=?))", Long.class, buyer)).isEqualTo(2);
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_buyer_sku_pricing_version WHERE pricing_id IN (?,?)", Long.class, pricingIds.get(0), pricingIds.get(1))).isEqualTo(3);
                        failedInSaveBuyer.set(true);
                        // 只破坏本次SQL入参，真实MySQL返回1406；不伪造异常/worker/probe。
                        version.setCurrency("TOO_LONG");
                    }
                }
            }
            public void after(String statement, String sql, Object params) {
                if (statement.endsWith("BuyerSkuPricingVersionMapper.insert")) writtenVersionAttempts.add(row(params, BuyerSkuPricingVersionDO.class).getVersionNo());
            }
        });
        assertThatThrownBy(() -> selectWithInlinePricingThroughController(buyer, "SKU_001_100", "SKU_001_101"))
                .satisfies(error -> assertSqlError(error, 1406, "currency"));
        assertThat(failedInSaveBuyer).isTrue();
        assertThat(products).hasValue(2); assertThat(probes).hasValue(0);
        sqlBarrier.reset();
        assertThat(selectionSnapshot()).as("包含孤儿版本，所有表完整读回，不以BPD JOIN掩盖残留").isEqualTo(before);
    }
    @Test
    void nonIdentity1062AndOtherRealListingSqlErrorsNeverProbeOrRetryAndRollBackWholeBatch() {
        seedNegativeL1Fixture();
        for (boolean duplicateBusinessNo : List.of(true, false)) {
            String buyer = newBuyer();
            var before = selectionSnapshot();
            AtomicInteger productInserts = new AtomicInteger(), listingInserts = new AtomicInteger(), probes = new AtomicInteger();
            AtomicReference<String> firstListingNo = new AtomicReference<>();
            sqlBarrier.use(new DeterministicSqlInterceptor.Hook() {
                public void before(String statement, String sql, Object params) {
                    if (statement.endsWith("BuyerProductMapper.insert")) productInserts.incrementAndGet();
                    if (statement.contains("BuyerListingMapper") && sql.toUpperCase().contains("FOR UPDATE")) probes.incrementAndGet();
                    if (statement.endsWith("BuyerListingMapper.insert")) {
                        var listing = row(params, BuyerListingDO.class);
                        if (listingInserts.incrementAndGet() == 1) firstListingNo.set(listing.getListingNo());
                        else if (duplicateBusinessNo) listing.setListingNo(firstListingNo.get());
                        else listing.setBuyerSkuCode("x".repeat(65));
                    }
                }
            });
            assertThatThrownBy(() -> selectWithInlinePricingThroughController(buyer, "SKU_001_100", "SKU_001_101"))
                    .satisfies(error -> assertSqlError(error, duplicateBusinessNo ? 1062 : 1406,
                            duplicateBusinessNo ? "uk_sc_listing_no" : "buyer_sku_code"));
            assertThat(productInserts).hasValue(2); assertThat(listingInserts).hasValue(2); assertThat(probes).hasValue(0);
            sqlBarrier.reset();
            assertThat(selectionSnapshot()).isEqualTo(before);
        }
    }
    @Test
    void secondRowRealBuyerProductSkuDuplicatePreservesSqlCauseWithoutProbeOrRetryAndRollsBackWholeBatch() {
        seedNegativeL1Fixture();
        String buyer = newBuyer();
        var before = selectionSnapshot();
        Long firstSku = context.getBean(PlatformSkuMapper.class).selectByCode("SKU_001_100").getId();
        Long secondSku = context.getBean(PlatformSkuMapper.class).selectByCode("SKU_001_101").getId();
        List<Long> attemptedSkus = new ArrayList<>();
        AtomicInteger probes = new AtomicInteger();
        sqlBarrier.use(new DeterministicSqlInterceptor.Hook() {
            public void before(String statement, String sql, Object params) {
                if (statement.contains("BuyerListingMapper") && sql.toUpperCase().contains("FOR UPDATE")) probes.incrementAndGet();
                if (statement.endsWith("BuyerProductMapper.insert")) {
                    var product = row(params, BuyerProductDO.class);
                    attemptedSkus.add(product.getPlatformSkuId());
                    if (attemptedSkus.size() == 2) {
                        assertThat(attemptedSkus).containsExactly(firstSku, secondSku);
                        // 第一行的BPD、L2、继承及行内价格、LST/投影均已由真实worker事务写入。
                        assertThat(count("sc_buyer_product", buyer)).isEqualTo(1);
                        assertThat(count("sc_buyer_listing", buyer)).isEqualTo(1);
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_buyer_product_l2_override_version WHERE buyer_product_id IN (SELECT id FROM sc_buyer_product WHERE buyer_id=(SELECT id FROM sc_buyer WHERE buyer_code=?))", Long.class, buyer)).isEqualTo(1);
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_buyer_sku_pricing_version WHERE pricing_id IN (SELECT p.id FROM sc_buyer_sku_pricing p JOIN sc_buyer_product b ON b.id=p.buyer_product_id WHERE b.buyer_id=(SELECT id FROM sc_buyer WHERE buyer_code=?))", Long.class, buyer)).isEqualTo(2);
                        // 仅破坏第二行SQL绑定，真实MySQL产生1062/uk_sc_buyer_product_sku，不伪造异常。
                        product.setPlatformSkuId(firstSku);
                    }
                }
            }
        });
        Throwable error = catchThrowable(() -> selectWithInlinePricingThroughController(buyer, "SKU_001_100", "SKU_001_101"));
        assertThat(error).isInstanceOf(ServiceException.class);
        assertThat(((ServiceException) error).getCode()).isEqualTo(BUYER_PRODUCT_DUPLICATE.getCode());
        assertThat(attemptedSkus).as("两行各尝试一次，BPD冲突不重试原批次").containsExactly(firstSku, secondSku);
        assertThat(probes).hasValue(0);
        sqlBarrier.reset();
        assertThat(selectionSnapshot()).as("完整14表及孤儿版本必须回滚").isEqualTo(before);
        assertThat(error.getCause()).as("BPD唯一键业务异常直接cause必须保留真实DuplicateKeyException")
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertSqlError(error, 1062, "uk_sc_buyer_product_sku");
    }
    private static <T> T row(Object parameters, Class<T> type) {
        return type.cast(type.isInstance(parameters) ? parameters : ((Map<?, ?>) parameters).get("et"));
    }
    private static void assertSqlError(Throwable error, int code, String keyOrColumn) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                assertThat(sql.getErrorCode()).isEqualTo(code);
                assertThat(sql.getMessage()).contains(keyOrColumn);
                return;
            }
        }
        throw new AssertionError("缺少真实MySQL SQLException", error);
    }
    private Map<String, List<Map<String, Object>>> selectionSnapshot() {
        return tableSnapshot(List.of("sc_buyer_product", "sc_buyer_product_l2_override", "sc_buyer_product_l2_override_version",
                "sc_buyer_product_settlement_price", "sc_buyer_product_settlement_price_version",
                "sc_buyer_sku_pricing", "sc_buyer_sku_pricing_version", "sc_project_sku_pricing", "sc_project_sku_pricing_version",
                "sc_buyer_listing", "sc_buyer_listing_version", "sc_buyer_listing_availability", "sc_buyer_catalog_change", "sc_outbox_event", "sc_outbox_append_identity"));
    }
    private Map<String, List<Map<String, Object>>> commercialSnapshot() {
        var snapshot = tableSnapshot(List.of("sc_buyer_listing", "sc_buyer_listing_version", "sc_buyer_listing_availability", "sc_buyer_catalog_change", "sc_outbox_event"));
        // 本片增加刷新请求，不改变原MANUAL商业、生命周期、共享投影或其它事件；独立请求断言负责BCS。
        snapshot.put("sc_outbox_event", snapshot.get("sc_outbox_event").stream()
                .filter(row -> !com.aifuli.module.supplychain.infrastructure.outbox.CatalogRefreshMessage.TARGET.equals(row.get("target_name"))).toList());
        return snapshot;
    }
    private Map<String, List<Map<String, Object>>> tableSnapshot(List<String> tables) {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : tables) {
            var rows = jdbc.queryForList("SELECT * FROM " + table + " ORDER BY 1");
            rows.forEach(values -> values.replaceAll((key, value) -> value instanceof byte[] bytes ? HexFormat.of().formatHex(bytes) : value));
            result.put(table, rows);
        }
        return result;
    }
    private void seedNegativeL1Fixture() {
        // 旧L1无生产发布应用入口；fixture仅支撑L2写后技术回滚负例，不声称从零可售。
        for (String skuCode : List.of("SKU_001_100", "SKU_001_101")) {
            Long skuId = context.getBean(PlatformSkuMapper.class).selectByCode(skuCode).getId();
            if (context.getBean(PlatformSettlementPriceMapper.class).selectById(skuId) != null) continue;
            var now = LocalDateTime.now();
            var version = PlatformSettlementPriceVersionDO.builder().platformSkuId(skuId).versionNo(1)
                    .unitPriceCents(10000L).currency("CNY").publishedBy(1L).publishedAt(now).createdAt(now).build();
            context.getBean(PlatformSettlementPriceVersionMapper.class).insert(version);
            context.getBean(PlatformSettlementPriceMapper.class).insert(PlatformSettlementPriceDO.builder()
                    .platformSkuId(skuId).currentVersionId(version.getId()).version(0L).updatedAt(now).build());
        }
    }
    private List<String> selectWithInlinePricingThroughController(String buyer, String... skus) {
        var request = new BuyerAdminController.AddBuyerProductsReqVO();
        request.setItems(Arrays.stream(skus).map(sku -> {
            var item = new BuyerAdminController.BuyerProductItemReqVO(); item.setPlatformSkuCode(sku);
            item.setL2AdjustMode("EQUAL_L1");
            var pricing = new BuyerAdminController.BuyerProductCreatePricingReqVO();
            var rule = new FormulaRuleReqVO(); rule.setMode("DIRECT_MARKET_PRICE");
            pricing.setDistributionInherited(false); pricing.setDistributionRule(rule);
            pricing.setSalesInherited(true); pricing.setServiceFeeInherited(true); pricing.setHideInherited(true); pricing.setTaxInherited(true);
            item.setPricing(pricing); return item;
        }).toList());
        return context.getBean(BuyerAdminController.class).addProducts(buyer, request).getData();
    }
    private void publishManualThroughController(String no, long expected, long price, String display) {
        var request = new M1MasterDataAdminController.PublishListingReqVO();
        request.setListingNo(no); request.setExpectedListingVersion(expected); request.setBuyerSettlementUnitPrice(price);
        request.setDisplayName(display); request.setPublishReason("人工真实商业版本");
        request.setValidFrom(LocalDateTime.of(2026, 10, 1, 0, 0)); request.setValidTo(LocalDateTime.of(2027, 10, 1, 0, 0));
        withSyntheticAdmin(() -> context.getBean(M1MasterDataAdminController.class).publishListing(request));
    }
    private void changeStatusThroughController(BuyerListingDO listing, BuyerListingStatus target) {
        var request = new M1MasterDataAdminController.ChangeListingStatusReqVO();
        request.setListingNo(listing.getListingNo()); request.setExpectedListingVersion(listing.getVersion()); request.setTargetStatus(target.name());
        context.getBean(M1MasterDataAdminController.class).changeListingStatus(request);
    }
    private List<String> selectThroughController(String buyer, String... skus) {
        var request = new BuyerAdminController.AddBuyerProductsReqVO();
        request.setItems(Arrays.stream(skus).map(sku -> {
            var item = new BuyerAdminController.BuyerProductItemReqVO(); item.setPlatformSkuCode(sku); return item;
        }).toList());
        return context.getBean(BuyerAdminController.class).addProducts(buyer, request).getData();
    }
    /** 隔离管理员身份，真实Controller取非空operator；不调用外部权限/会员服务。 */
    private static <T> T withSyntheticAdmin(java.util.function.Supplier<T> action) {
        var security = org.springframework.security.core.context.SecurityContextHolder.getContext();
        var original = security.getAuthentication();
        var user = new com.aifuli.framework.security.core.LoginUser(); user.setId(1L);
        user.setUserType(com.aifuli.framework.common.enums.UserTypeEnum.ADMIN.getValue());
        user.setTenantId(1L); user.setVisitTenantId(2L);
        security.setAuthentication(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(user, null, List.of()));
        try { return action.get(); } finally { security.setAuthentication(original); }
    }
    private String newBuyer() {
        int n = buyers.incrementAndGet();
        return context.getBean(BuyerAdminCommandService.class).create(createCommand("桥接" + n, "测试企业" + n,
                String.format("91110000000000%03dX", n), 1, null, 0L));
    }
    private long count(String table, String buyer) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE buyer_id=(SELECT id FROM sc_buyer WHERE buyer_code=?)", Long.class, buyer);
    }

    /**
     * 兼容createSku只提供面值，市场价默认0，不能据面值宣称真实READY。
     * 本片正向价格／项目fixture经真实复合保存入口建立两SKU正数市场价，不SQL补商业价。
     * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#3-生产请求与最外层事务收尾。
     */
    private void saveRealPositiveMarketPrices() {
        catalog.updateProduct("SPU_001", new ProductCatalogCommandService.SaveSpuCommand(
                "SPU_001", "电影票", null,
                jdbc.queryForObject("SELECT id FROM sc_brand WHERE brand_code='BRD_001'", Long.class),
                jdbc.queryForObject("SELECT id FROM sc_product_category WHERE category_code='CAT_002_001'", Long.class),
                List.of(), "MOVIE", "MOVIE", "MOVIE_TICKET", "电影票", List.of(), null, null, "VIRTUAL",
                1L, 100L, CatalogEntityStatus.ACTIVE.getCode(), List.of(
                new ProductCatalogCommandService.SaveSkuLine("SKU_001_100", "电影票100", "DIRECT_RECHARGE",
                        10_000L, 10_000L, null, SuggestedSalePriceRule.equalMarketPrice(), 1L, 1L, CatalogEntityStatus.ACTIVE.getCode()),
                new ProductCatalogCommandService.SaveSkuLine("SKU_001_101", "电影票101", "DIRECT_RECHARGE",
                        10_000L, 10_000L, null, SuggestedSalePriceRule.equalMarketPrice(), 1L, 1L, CatalogEntityStatus.ACTIVE.getCode())), 1L));
    }
    @Configuration(proxyBeanMethods = false)
    @Import({BuyerAdminIntegrationTest.TestConfiguration.class, BuyerAdminController.class,
            M1MasterDataAdminController.class, BuyerCommandService.class, BuyerListingPublicationService.class, OutboxEventRepository.class,
            SupplierProfileCommandService.class, SupplierSupplyScopeService.class, SupplierCooperativeProductService.class,
            com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminCommandService.class,
            ProjectListingCommandService.class, ProjectListingPriceSource.class,
            SupplierOfferPublicationService.class, SupplierConfigurationCommandService.class, ConnectorPublicationService.class,
            ConnectorValidationService.class, QnmGameOrderV1Metadata.class,
            com.aifuli.module.supplychain.tradecore.supply.application.ConnectorValidationRecordService.class,
            com.aifuli.module.supplychain.tradecore.supply.application.ConnectorCredentialBindingValidator.class,
            com.aifuli.module.supplychain.supplieradapter.metadata.AdapterMetadataRegistry.class,
            com.aifuli.module.supplychain.supplieradapter.metadata.ClosedJsonSchemaValidator.class,
            com.aifuli.module.supplychain.infrastructure.security.EnvironmentCredentialProvider.class,
            com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy.class,
            com.aifuli.module.supplychain.infrastructure.security.AdapterTypeAllowList.class,
            com.aifuli.module.supplychain.supplieradapter.metadata.PublishedConnectorConfigurationResolver.class})
    static class Config { }
    private static void seedCatalog(ProductCatalogCommandService catalog) {
        catalog.createBrand(new ProductCatalogCommandService.CreateBrandCommand(
                "BRD_001", "影院品牌", null, null, 0, 1L));
        catalog.changeBrandStatus("BRD_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createCategory(new ProductCatalogCommandService.CreateCategoryCommand(
                "CAT_001", "权益商品", null, 0, 1L));
        catalog.changeCategoryStatus("CAT_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createCategory(new ProductCatalogCommandService.CreateCategoryCommand(
                "CAT_001_001", "卡券", "CAT_001", 0, 1L));
        catalog.changeCategoryStatus("CAT_001_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createCategory(new ProductCatalogCommandService.CreateCategoryCommand(
                "CAT_002_001", "电影快充", "CAT_001_001", 0, 1L));
        catalog.changeCategoryStatus("CAT_002_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createSpu(new ProductCatalogCommandService.CreateSpuCommand(
                "SPU_001", "BRD_001", "CAT_002_001",
                "MOVIE", "MOVIE", "MOVIE_TICKET",
                "电影票", null, null, null, 1L));
        catalog.changeSpuStatus("SPU_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(
                "SKU_001_100", "SPU_001", "电影票 100", FulfillmentType.DIRECT_RECHARGE.name(),
                10_000L, Money.CURRENCY_CNY, 1L));
        catalog.changeSkuStatus("SKU_001_100", CatalogEntityStatus.ACTIVE, 1L);
    }

    private static CreateBuyerCommand createCommand(String name, String legalEntity, String creditCode,
                                                    Integer level, String parentBuyerCode, Long opening) {
        return createCommand(name, legalEntity, creditCode, level, parentBuyerCode, opening, List.of());
    }

    private static CreateBuyerCommand createCommand(String name, String legalEntity, String creditCode,
                                                    Integer level, String parentBuyerCode, Long opening,
                                                    List<String> cooperationModes) {
        return new CreateBuyerCommand(
                name,
                List.of(new ContactLine("张三", "13800138000", "a@b.c")),
                parentBuyerCode,
                level,
                "ENTERPRISE",
                null,
                "MONTHLY",
                7,
                cooperationModes,
                List.of(),
                null,
                null,
                legalEntity,
                creditCode,
                "李四",
                "13900139000",
                "上海市浦东新区",
                "测试银行",
                "6222021234567890",
                null,
                null,
                null,
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                opening,
                1L,
                "buyer-admin-it");
    }

}
