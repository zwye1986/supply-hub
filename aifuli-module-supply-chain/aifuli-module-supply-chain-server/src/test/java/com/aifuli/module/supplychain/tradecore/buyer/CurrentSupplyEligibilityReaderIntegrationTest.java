package com.aifuli.module.supplychain.tradecore.buyer;

import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.routing.application.CurrentSupplyEligibilityReader;
import com.aifuli.module.supplychain.routing.application.SupplierRoutingApplicationService;
import com.aifuli.module.supplychain.testsupport.DeterministicSqlInterceptor;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerCommandService;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProductDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProductMapper;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerStatus;
import com.aifuli.module.supplychain.tradecore.catalog.application.BuyerProductCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BuyerSkuPricingMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.catalog.domain.ListingAvailability;
import com.aifuli.module.supplychain.tradecore.catalog.domain.SuggestedSalePriceRule;
import com.aifuli.module.supplychain.tradecore.supply.application.*;
import com.aifuli.module.supplychain.supplieradapter.metadata.QnmGameOrderV1Metadata;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.*;

/**
 * 真实MySQL、Mapper、Spring事务代理证明reader新RR与无锁；只做负向资格，不注册供应商通信。
 * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#51-reader-分步实现与失败关闭检查点。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CurrentSupplyEligibilityReaderIntegrationTest {
    private final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4").withDatabaseName("bc01_reader");
    private final DeterministicSqlInterceptor sql = new DeterministicSqlInterceptor();
    private final AtomicInteger sequence = new AtomicInteger();
    private ConfigurableApplicationContext context;
    private JdbcTemplate jdbc;
    private TransactionTemplate outer;
    private TransactionTemplate independent;
    private CurrentSupplyEligibilityReader reader;
    private Long skuId;

    @BeforeAll
    void start() {
        mysql.start();
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        context = new SpringApplicationBuilder(Config.class).web(WebApplicationType.NONE).run(
                "--aifuli.supply-chain.enabled=true",
                "--aifuli.supply-chain.datasource.url=" + mysql.getJdbcUrl(),
                "--aifuli.supply-chain.datasource.username=" + mysql.getUsername(),
                "--aifuli.supply-chain.datasource.password=" + mysql.getPassword(),
                "--aifuli.supply-chain.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
                "--aifuli.supply-chain.security.key-version=test-v1",
                "--aifuli.supply-chain.security.envelope-key-base64=" + key,
                "--aifuli.supply-chain.security.fingerprint-key-base64=" + key,
                "--aifuli.supply-chain.connector.allowed-hosts=api.qinameng.com",
                "--aifuli.supply-chain.connector.allowed-adapter-types=" + QnmGameOrderV1Metadata.TYPE,
                "--BC01_READER_KEY=isolated-test-not-real",
                "--aifuli.supply-chain.outbox.enabled=false", "--aifuli.supply-chain.timer.enabled=false");
        jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
        var manager = context.getBean("supplyChainTransactionManager", PlatformTransactionManager.class);
        outer = new TransactionTemplate(manager);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        independent = new TransactionTemplate(manager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        reader = context.getBean(CurrentSupplyEligibilityReader.class);
        context.getBean("supplyChainSqlSessionFactory", org.apache.ibatis.session.SqlSessionFactory.class)
                .getConfiguration().addInterceptor(sql);
        seedRealProduct();
        seedRealPublishedSupply();
        // Liquibase自带默认路由；负向事务场景显式停用策略，不能把默认路由的正向TODO当本轮RED。
        // 仅隔离测试数据故障注入，不补商业价、LST或AVAILABLE。
        com.aifuli.module.supplychain.testsupport.RoutingPolicyPresetFixture.deactivatePresetPolicy(jdbc);
    }

    @AfterEach void reset() { sql.reset(); }
    @AfterAll void stop() { if (context != null) context.close(); mysql.stop(); }

    @Test
    void standaloneTypedAbsenceCommitsReadOnlyRepeatableReadWithoutLockSql() {
        BuyerProductDO product = newSelection();
        AtomicInteger reads = new AtomicInteger();
        sql.use(new DeterministicSqlInterceptor.Hook() {
            public void before(String statement, String query, Object parameters) {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
                assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                        .isEqualTo(Connection.TRANSACTION_REPEATABLE_READ);
                assertThat(query.toUpperCase()).doesNotContain("FOR UPDATE", "FOR SHARE", "LOCK IN SHARE MODE");
                reads.incrementAndGet();
            }
        });
        var result = reader.evaluate(product.getBuyerId(), skuId);
        assertThat(result.availability()).isEqualTo(ListingAvailability.UNKNOWN);
        assertThat(result.reasonCode()).isEqualTo("NO_ACTIVE_POLICY");
        assertThat(reads.get()).isGreaterThan(5);
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
    }

    @Test
    void newReaderRejectsIndependentCommittedDisableEvenWhenOuterRrStillSeesActive() {
        BuyerProductDO product = newSelection();
        var buyers = context.getBean(BuyerMapper.class);
        outer.executeWithoutResult(status -> {
            var old = buyers.selectById(product.getBuyerId());
            assertThat(old.getStatus()).isEqualTo(BuyerStatus.ACTIVE.getCode());
            independent.executeWithoutResult(inner -> context.getBean(BuyerCommandService.class)
                    .changeStatus(old.getBuyerCode(), BuyerStatus.SUSPENDED, 1L));
            assertThat(buyers.selectById(product.getBuyerId()).getStatus()).isEqualTo(BuyerStatus.ACTIVE.getCode());
            assertThat(reader.evaluate(product.getBuyerId(), skuId).reasonCode()).isEqualTo("BUYER_NOT_ACTIVE");
            assertThat(status.isRollbackOnly()).isFalse();
        });
    }

    @Test
    void readerDoesNotWaitForOuterUncommittedBuyerProductLockOrConsumeItsRemoval() {
        BuyerProductDO product = newSelection();
        try (var executor = Executors.newSingleThreadExecutor()) {
            outer.executeWithoutResult(status -> {
                assertThat(jdbc.update("UPDATE sc_buyer_product SET status=90 WHERE id=?", product.getId())).isEqualTo(1);
                var future = executor.submit(() -> reader.evaluate(product.getBuyerId(), skuId));
                try {
                    assertThat(future.get(10, TimeUnit.SECONDS).reasonCode()).isEqualTo("NO_ACTIVE_POLICY");
                } catch (Exception failure) {
                    throw new AssertionError("reader 应普通读已提交BPD，不等待外层行锁或读取未提交移除", failure);
                } finally {
                    status.setRollbackOnly();
                }
            });
        }
        assertThat(context.getBean(BuyerProductMapper.class).selectById(product.getId()).getStatus())
                .isEqualTo((short) 10);
    }

    @Test
    void danglingCurrentConnectorVersionIsTechnicalFailureInRealNewReadView() {
        BuyerProductDO product = newSelection();
        Long connectorId = jdbc.queryForObject("SELECT id FROM sc_supplier_connector LIMIT 1", Long.class);
        Long current = jdbc.queryForObject("SELECT current_version_id FROM sc_supplier_connector WHERE id=?",
                Long.class, connectorId);
        var commercialVersionsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_buyer_listing_version", Long.class);
        try {
            jdbc.update("UPDATE sc_supplier_routing_policy SET status=10, active_flag=1 WHERE policy_code=?",
                    com.aifuli.module.supplychain.testsupport.RoutingPolicyPresetFixture.PRESET_POLICY_CODE);
            // 仅真实MySQL隔离故障注入：破坏逻辑引用，不能被route过滤后当普通无供给。
            assertThat(jdbc.update("UPDATE sc_supplier_connector SET current_version_id=? WHERE id=?",
                    Long.MAX_VALUE, connectorId)).isEqualTo(1);
            assertThatThrownBy(() -> reader.evaluate(product.getBuyerId(), skuId))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("current connector version");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_buyer_listing_version", Long.class))
                    .isEqualTo(commercialVersionsBefore);
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        } finally {
            jdbc.update("UPDATE sc_supplier_connector SET current_version_id=? WHERE id=?", current, connectorId);
            com.aifuli.module.supplychain.testsupport.RoutingPolicyPresetFixture.deactivatePresetPolicy(jdbc);
        }
    }

    @Test
    void publishedUnknownSchemaFieldIsNotDowngradedToUnknownInRealMysql() {
        BuyerProductDO product = newSelection();
        Long versionId = jdbc.queryForObject("SELECT current_version_id FROM sc_supplier_connector LIMIT 1", Long.class);
        String original = jdbc.queryForObject("SELECT adapter_config_json FROM sc_supplier_connector_version WHERE id=?",
                String.class, versionId);
        try {
            activatePolicy();
            // JSON列保证语法合法，本负例真实损坏封闭Schema，不把SQL拒绝非法JSON冒称reader验证。
            jdbc.update("UPDATE sc_supplier_connector_version SET adapter_config_json=? WHERE id=?",
                    "{\"unexpected\":true}", versionId);
            assertThatThrownBy(() -> reader.evaluate(product.getBuyerId(), skuId))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("unknown field");
        } finally {
            jdbc.update("UPDATE sc_supplier_connector_version SET adapter_config_json=? WHERE id=?", original, versionId);
            com.aifuli.module.supplychain.testsupport.RoutingPolicyPresetFixture.deactivatePresetPolicy(jdbc);
        }
    }

    @Test
    void missingRegisteredExecutorProducesUnknownWithOnlyReadSqlAndZeroExecute() {
        BuyerProductDO product = newSelection();
        var executor = context.getBean(ReaderExecutor.class);
        try {
            activatePolicy(); executor.ready.set(false);
            sql.use(new DeterministicSqlInterceptor.Hook() {
                public void before(String statement, String query, Object parameters) {
                    assertThat(query.toUpperCase()).doesNotContain("FOR UPDATE", "FOR SHARE", "LOCK IN SHARE MODE");
                    assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
                }
            });
            var result = reader.evaluate(product.getBuyerId(), skuId);
            assertThat(result.availability()).isEqualTo(ListingAvailability.UNKNOWN);
            assertThat(result.reasonCode()).isEqualTo("OPERATION_EXECUTOR_NOT_READY");
            assertThat(result.basisJson()).doesNotContain("BC01_READER_KEY", "test-merchant", "credential", "https:");
            assertThat(executor.executions.get()).isZero();
        } finally {
            sql.reset(); executor.ready.set(true);
            com.aifuli.module.supplychain.testsupport.RoutingPolicyPresetFixture.deactivatePresetPolicy(jdbc);
        }
    }

    private void activatePolicy() {
        jdbc.update("UPDATE sc_supplier_routing_policy SET status=10, active_flag=1 WHERE policy_code=?",
                com.aifuli.module.supplychain.testsupport.RoutingPolicyPresetFixture.PRESET_POLICY_CODE);
    }

    /** 真实选品／价格保存；未以SQL补价或补商业目录。 */
    private BuyerProductDO newSelection() {
        var clock = context.getBean(SupplyChainDatabaseClock.class);
        int n = sequence.incrementAndGet();
        String buyer = context.getBean(BuyerCommandService.class).createBuyer(new BuyerCommandService.CreateBuyerCommand(
                null, "reader买家" + n, "reader" + n, null, null, "AIFULI_MALL", "reader-" + n,
                clock.now().minusMinutes(1), 1L));
        String product = context.getBean(BuyerProductCommandService.class).addProducts(buyer,
                List.of(new BuyerProductCommandService.ProductLine("SKU_001_100", null, null, null, null, null)), 1L).getFirst();
        var row = context.getBean(BuyerProductMapper.class).selectByCode(product);
        assertThat(context.getBean(BuyerSkuPricingMapper.class).selectByBuyerProductId(row.getId()).getPricingStatus())
                .as("市场价通过真实入口保存，fixture必须确实READY").isEqualTo("READY");
        return row;
    }

    private void seedRealProduct() {
        var catalog = context.getBean(ProductCatalogCommandService.class);
        catalog.createBrand(new ProductCatalogCommandService.CreateBrandCommand("BRD_001", "reader品牌", null, null, 0, 1L));
        catalog.changeBrandStatus("BRD_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createCategory(new ProductCatalogCommandService.CreateCategoryCommand("CAT_001", "reader类目", null, 0, 1L));
        catalog.changeCategoryStatus("CAT_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createSpu(new ProductCatalogCommandService.CreateSpuCommand("SPU_001", "BRD_001", "CAT_001",
                "MOVIE", "MOVIE", "MOVIE_TICKET", "reader商品", null, null, null, 1L));
        catalog.changeSpuStatus("SPU_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand("SKU_001_100", "SPU_001", "reader规格",
                "DIRECT_RECHARGE", 10_000L, "CNY", 1L));
        catalog.changeSkuStatus("SKU_001_100", CatalogEntityStatus.ACTIVE, 1L);
        catalog.updateProduct("SPU_001", new ProductCatalogCommandService.SaveSpuCommand("SPU_001", "reader商品", null,
                jdbc.queryForObject("SELECT id FROM sc_brand WHERE brand_code='BRD_001'", Long.class),
                jdbc.queryForObject("SELECT id FROM sc_product_category WHERE category_code='CAT_001'", Long.class),
                List.of(), "MOVIE", "MOVIE", "MOVIE_TICKET", "reader商品", List.of(), null, null, "VIRTUAL",
                1L, 1L, CatalogEntityStatus.ACTIVE.getCode(), List.of(new ProductCatalogCommandService.SaveSkuLine(
                "SKU_001_100", "reader规格", "DIRECT_RECHARGE", 10_000L, 10_000L, null,
                SuggestedSalePriceRule.equalMarketPrice(), 1L, 1L, CatalogEntityStatus.ACTIVE.getCode())), 1L));
        skuId = context.getBean(PlatformSkuMapper.class).selectByCode("SKU_001_100").getId();
    }

    /** 真实发布服务配置本地供货价；只校验本地配置，不调用供应商，不伪造READY。 */
    private void seedRealPublishedSupply() {
        var config = context.getBean(SupplierConfigurationCommandService.class);
        String supplier = config.createSupplier(new SupplierConfigurationCommandService.CreateSupplierCommand(
                null, "reader隔离供货", "reader供货", "STANDARD_SUPPLIER", null, 1L));
        context.getBean(SupplierSupplyScopeService.class).replaceAll(supplier, List.of(
                new SupplierSupplyScopeService.ScopeLine("MOVIE", "MOVIE", "MOVIE_TICKET", List.of("API_DIRECT"), 1L, 1L)), 1L);
        String slot = config.createCredentialSlot(new SupplierConfigurationCommandService.CreateCredentialSlotCommand(
                "ENV", "env:BC01_READER_KEY", "test-****", "v1", 1L));
        var connector = config.createConnectorDraft(new SupplierConfigurationCommandService.CreateConnectorDraftCommand(
                supplier, "PRIMARY", QnmGameOrderV1Metadata.TYPE, "https://api.qinameng.com", "test-merchant", slot,
                "V1", "/callbacks/qnm/game-order/v1", 3_000, 10_000, 100, 20, "{}", 1L));
        config.initializeMappings(connector.connectorVersionId(), 1L);
        context.getBean(ConnectorValidationService.class).validate(new ConnectorValidationService.ValidateConnectorCommand(
                connector.connectorVersionId(), Set.of("ISSUE_ASSET", "CREATE_RECHARGE", "QUERY_ORDER", "RECEIVE_CALLBACK", "QUERY_BALANCE"),
                java.time.Duration.ofMinutes(10), 1L, "reader本地校验", "reader-validation"));
        context.getBean(ConnectorPublicationService.class).publish(new ConnectorPublicationService.PublishConnectorCommand(
                connector.connectorNo(), connector.connectorVersionId(), 0L, 1L, "reader本地发布", "reader-connector", null, null));
        String offer = context.getBean(SupplierCooperativeProductService.class).createPublished(supplier, List.of(
                new SupplierCooperativeProductService.DraftLine("SKU_001_100", "FIXED", 6_000L, null, null,
                        "API_DIRECT", 1L, 1L, "READER-100")), 1L).getFirst();
        context.getBean(SupplierOfferPublicationService.class).listOnShelf(new SupplierOfferPublicationService.ListOnShelfCommand(
                supplier, offer, null, 1L, "reader-list", null, null));
    }

    @Configuration(proxyBeanMethods = false)
    @Import({BuyerAcceptanceCatalogBridgeIntegrationTest.Config.class,
            CurrentSupplyEligibilityReader.class, SupplierRoutingApplicationService.class})
    static class Config {
        /** 仅隔离fixture检查注册；任何execute都证明reader越界，立即失败。 */
        @org.springframework.context.annotation.Bean
        ReaderExecutor readerExecutor() { return new ReaderExecutor(); }
    }

    static final class ReaderExecutor implements com.aifuli.module.supplychain.border.fulfillment.domain.OperationExecutorPort {
        final AtomicBoolean ready = new AtomicBoolean(true);
        final AtomicInteger executions = new AtomicInteger();
        public boolean supports(String adapterType) { return ready.get() && QnmGameOrderV1Metadata.TYPE.equals(adapterType); }
        public com.aifuli.module.supplychain.border.fulfillment.domain.OperationOutcome execute(
                com.aifuli.module.supplychain.border.fulfillment.domain.OperationTicket ticket) {
            executions.incrementAndGet();
            throw new AssertionError("reader不能execute供应商");
        }
    }
}
