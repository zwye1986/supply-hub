package com.aifuli.module.supplychain.tradecore.buyer;

import com.aifuli.module.supplychain.tradecore.account.domain.FundReferenceType;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProjectStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerStatus;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProjectMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper;
import com.aifuli.module.supplychain.tradecore.account.dal.mysql.BuyerAccountMapper;
import com.aifuli.module.supplychain.tradecore.account.application.BuyerAccountReturnService;
import com.aifuli.module.supplychain.tradecore.account.application.FundReservationService;
import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.framework.common.pojo.PageParam;
import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.UlidGenerator;
import com.aifuli.module.supplychain.infrastructure.security.AesGcmEnvelopeCrypto;
import com.aifuli.module.supplychain.tradecore.account.application.BuyerAccountOpeningService;
import com.aifuli.module.supplychain.tradecore.account.application.BuyerAccountAdjustmentService;
import com.aifuli.module.supplychain.tradecore.account.domain.Money;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerAdminCommandService;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerAdminCommandService.ContactLine;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerAdminCommandService.CreateBuyerCommand;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerAdminQueryService;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminCommandService;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminCommandService.CreateProjectCommand;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminCommandService.UpdateProjectCommand;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminQueryService;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProductDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.ProjectListingDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProductMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.ProjectListingMapper;
import com.aifuli.module.supplychain.tradecore.buyer.domain.ProjectListingStatus;
import com.aifuli.module.supplychain.tradecore.catalog.application.BuyerProductCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.BuyerProductCommandService.ProductLine;
import com.aifuli.module.supplychain.tradecore.catalog.application.BuyerProductQueryService;
import com.aifuli.module.supplychain.tradecore.catalog.application.CategoryCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService.ListingLine;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingQueryService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingPriceSource;
import com.aifuli.module.supplychain.tradecore.catalog.application.SettlementPriceResolver;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.BuyerProductL2OverrideDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.BuyerProductL2OverrideVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSettlementPriceDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSettlementPriceVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.ProjectListingVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BuyerProductL2OverrideMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BuyerProductL2OverrideVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSettlementPriceMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSettlementPriceVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectListingVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSpuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSpuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingService;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.Scope;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CategoryVisibility;
import com.aifuli.module.supplychain.tradecore.catalog.domain.FulfillmentType;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericBatchPricingService;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.PricingDependencyChangedEvent;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.*;
import com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter;
import com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityDO;
import com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.CredentialSlotDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.InventorySourceDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.CredentialSlotMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.InventorySourceMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplierStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.aifuli.module.supplychain.tradecore.ledger.application.AccountLedgerWriter;
import com.aifuli.module.supplychain.tradecore.profile.domain.L2AdjustMode;
import com.aifuli.module.supplychain.tradecore.profile.domain.L3AdjustMode;
import com.aifuli.module.supplychain.tradecore.profile.domain.ListingPriceSource;
import com.aifuli.module.supplychain.tradecore.profile.domain.PriceSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Bean;
import com.aifuli.module.supplychain.testsupport.ProductCenterTestConfiguration;
import org.testcontainers.containers.MySQLContainer;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.math.BigDecimal;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.apache.ibatis.session.SqlSessionFactory;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.BUYER_PRODUCT_NOT_FOUND;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.PROJECT_BUYER_IMMUTABLE;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.PROJECT_LISTING_NOT_FOUND;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.PROJECT_SKU_NOT_IN_BUYER_CATALOG;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 项目商品归属、L2/L3 批量定价、冻结版本、事务回滚与并发行锁的真实 MySQL 集成门禁。
 * 设计见 {@code docs/superpowers/specs/2026-09-11-supply-chain-product-center-design.md#6-测试策略}。
 */
class ProjectAdminIntegrationTest {

    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain")
            .withUsername("supply_chain")
            .withPassword("supply_chain");

    private static final long L1_CENTS = 9800L;
    private static final int L2_PERCENT = 85;
    private static final long L2_AMOUNT_CENTS = 170L;
    private static final long L2_CENTS = 8500L;
    private static final String EXTERNAL_JDBC_URL = System.getProperty("supply-chain.test.jdbc-url");
    private static final String KEY_BASE64 = Base64.getEncoder().encodeToString(new byte[32]);

    @BeforeAll
    static void startContainer() {
        if (EXTERNAL_JDBC_URL == null) {
            MYSQL.start();
        }
    }

    @AfterAll
    static void stopContainer() {
        if (EXTERNAL_JDBC_URL == null && MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Test
    void multiTypeArchiveSupportsLegacyEditsAndAnyTypePagination() throws Exception {
        try (ConfigurableApplicationContext context = applicationContext()) {
            var buyers = context.getBean(BuyerAdminCommandService.class);
            var commands = context.getBean(ProjectAdminCommandService.class);
            var queries = context.getBean(ProjectAdminQueryService.class);
            String buyer = buyers.create(createBuyer("多选联调", "多选联调有限公司", "91110000000000003X"));
            var types = List.of("POINTS_REDEMPTION", "HOLIDAY_BENEFIT");
            String code = commands.create(new CreateProjectCommand("多选项目", buyer, null,
                    null, null, null, null, "DRAFT", 1L), types);
            assertThat(queries.get(code).projectType()).isEqualTo(types.getFirst());
            var legacyEdit = new UpdateProjectCommand(code, "改名", buyer, types.getFirst(),
                    null, null, null, null, null, 1L);
            commands.update(legacyEdit);
            assertThat(queries.getV2(code).projectType()).containsExactlyElementsOf(types);
            var both = new ProjectAdminQueryService.ProjectPageQuery(null, code, List.of(), null,
                    types, null, null, 1, 1);
            var secondOnly = new ProjectAdminQueryService.ProjectPageQuery(null, code, List.of(), null,
                    List.of(types.getLast()), null, null, 1, 1);
            assertThat(queries.pageV2(both).getTotal()).isEqualTo(1L);
            assertThat(queries.pageV2(secondOnly).getList()).hasSize(1);
            assertThat(queries.page(secondOnly).getTotal()).isZero();
            assertThatThrownBy(() -> commands.update(new UpdateProjectCommand(code, "禁止改名", buyer, "OTHER",
                    null, null, null, null, null, 1L))).isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class);
            assertThat(queries.get(code).projectName()).isEqualTo("改名");
            commands.update(legacyEdit, null);
            assertThat(queries.getV2(code).projectType()).containsExactlyElementsOf(types);
            commands.update(legacyEdit, List.of());
            assertThat(queries.getV2(code).projectType()).isEmpty();
            assertThat(queries.get(code).projectType()).isNull();
        }
    }

    @Test
    void projectAndBatchPricingPersistIsolationRollbackAndConcurrency() throws Exception {
        try (ConfigurableApplicationContext context = applicationContext()) {
            BuyerAdminCommandService buyers = context.getBean(BuyerAdminCommandService.class);
            BuyerAdminQueryService buyerQueries = context.getBean(BuyerAdminQueryService.class);
            ProjectAdminQueryService projectQueries = context.getBean(ProjectAdminQueryService.class);
            BuyerProductCommandService products = context.getBean(BuyerProductCommandService.class);
            ProjectAdminCommandService projects = context.getBean(ProjectAdminCommandService.class);
            ProjectListingCommandService listings = context.getBean(ProjectListingCommandService.class);
            ProjectListingQueryService listingQuery = context.getBean(ProjectListingQueryService.class);
            ProjectListingMapper listingMapper = context.getBean(ProjectListingMapper.class);
            ProjectListingVersionMapper listingVersionMapper =
                    context.getBean(ProjectListingVersionMapper.class);

            String buyerA = buyers.create(createBuyer("一级", "一级科技有限公司", "91110000000000001X"));
            String buyerB = buyers.create(createBuyer("另一级", "另一级科技有限公司", "91110000000000002X"));
            seedCatalog(context.getBean(ProductCatalogCommandService.class), context.getBean(CategoryCommandService.class));
            // 项目回归准备存量ACTIVE规格；不通过已废弃的父开关和草稿人工上架绕过新业务契约。
            new org.springframework.jdbc.core.JdbcTemplate(context.getBean("supplyChainDataSource", javax.sql.DataSource.class))
                    .update("UPDATE sc_platform_sku SET status=10 WHERE sku_code IN ('SKU_001_100','SKU_001_200')");
            insertL1(context, "SKU_001_100", L1_CENTS);

            List<String> buyerProductCodes = products.addProducts(buyerA, List.of(
                    new ProductLine("SKU_001_100", L2AdjustMode.FOLLOW_TEMPLATE, null, null, null, null)), 1L);
            assertThat(buyerProductCodes).hasSize(1);

            String projectCode = projects.create(new CreateProjectCommand(
                    "福利项目", buyerA, "WELFARE",
                    LocalDate.of(2026, 9, 1), LocalDate.of(2026, 12, 31),
                    null, "说明", "DRAFT", 1L, buyerB));
            assertThat(projectCode).startsWith("PRJ_");
            assertThat(projectQueries.get(projectCode).settlementBuyerCode()).isEqualTo(buyerB);
            assertThat(projectQueries.get(projectCode).settlementBuyerName()).isEqualTo("另一级");
            var settlementRow = projectQueries.page(new ProjectAdminQueryService.ProjectPageQuery(
                    null, projectCode, List.of(), null, List.of(), null, null, 1, 12)).getList().getFirst();
            assertThat(settlementRow.settlementBuyerCode()).isEqualTo(buyerB);
            assertThat(settlementRow.settlementBuyerName()).isEqualTo("另一级");
            projects.update(new UpdateProjectCommand(
                    projectCode, "福利项目", buyerA, "WELFARE",
                    LocalDate.of(2026, 9, 1), LocalDate.of(2026, 12, 31),
                    null, "说明", "ACTIVE", 1L));
            assertThat(projectQueries.get(projectCode).status()).isEqualTo("ACTIVE");
            assertThat(projectQueries.get(projectCode).settlementBuyerCode()).isEqualTo(buyerB);
            assertThatThrownBy(() -> projects.update(new UpdateProjectCommand(projectCode, "福利项目", buyerA,
                    "WELFARE", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 12, 31),
                    null, "说明", null, 1L, buyerA))).isInstanceOf(ServiceException.class)
                    .extracting(ex -> ((ServiceException) ex).getCode())
                    .isEqualTo(SupplyChainErrorCodeConstants.PROJECT_SETTLEMENT_BUYER_IMMUTABLE.getCode());
            verifyIndependentSettlementFunds(context, projectCode, buyerA, buyerB);
            assertThat(projectQueries.get(projectCode).productTypes())
                    .containsExactlyElementsOf(buyerQueries.get(buyerA).productTypes());

            var buyerPage = buyerQueries.page(new BuyerAdminQueryService.BuyerPageQuery(
                    null, buyerA, List.of(), List.of(), List.of(), List.of(), null, null, 1, 20));
            assertThat(buyerPage.getTotal()).isEqualTo(1L);
            var buyerRow = buyerPage.getList().getFirst();
            assertThat(buyerRow.sellableCategories()).containsExactly("MOVIE");
            assertThat(buyerRow.productTypes()).containsExactly("EQUITY_PRODUCT");
            assertThat(buyerRow.projectCount()).isEqualTo(1L);
            assertThat(buyerRow.skuCount()).isEqualTo(1L);
            assertThat(buyerRow.cooperationTime()).isEqualTo(LocalDateTime.of(2026, 9, 1, 9, 30));
            assertThat(buyerQueries.get(buyerA).sellableCategories()).containsExactly("MOVIE");

            assertThatThrownBy(() -> listings.addProducts(projectCode, List.of(
                    new ListingLine("SKU_001_200", L3AdjustMode.FOLLOW_L2, null, null)), 1L))
                    .isInstanceOf(ServiceException.class)
                    .extracting(ex -> ((ServiceException) ex).getCode())
                    .isEqualTo(PROJECT_SKU_NOT_IN_BUYER_CATALOG.getCode());

            List<String> listingCodes = listings.addProducts(projectCode, List.of(
                    new ListingLine("SKU_001_100", L3AdjustMode.FOLLOW_L2, null, null)), 1L);
            assertThat(listingCodes).hasSize(1);
            String listingCode = listingCodes.getFirst();
            assertThat(listingCode).startsWith("PLT_");
            ProjectListingDO listing = listingMapper.selectByCode(listingCode);
            assertThat(listing.getStatus()).isEqualTo(ProjectListingStatus.AVAILABLE.getCode());
            assertThat(listing.getCurrentVersionId()).isNotNull();
            ProjectListingVersionDO version1 = listingVersionMapper.selectById(listing.getCurrentVersionId());
            assertThat(version1.getBuyerSettlementUnitPrice()).isEqualTo(L1_CENTS);
            assertThat(version1.getSettlementPriceLevel()).isEqualTo(PriceSource.L1.name());
            assertThat(version1.getPriceSource()).isEqualTo(ListingPriceSource.INHERITED.name());
            assertThat(version1.getVersionNo()).isEqualTo(1);
            BuyerProductQueryService buyerProductQuery = context.getBean(BuyerProductQueryService.class);
            assertThat(buyerProductQuery.page(buyerA, List.of(), 1, 20).getTotal()).isEqualTo(1L);
            assertThat(buyerProductQuery.page(buyerA, List.of(), projectCode, 1, 1).getTotal()).isZero();
            var initialListingPage = listingQuery.page(projectCode, 1, 20).getList();
            assertThat(initialListingPage).hasSize(1);
            var displayRow = initialListingPage.getFirst();
            // 来源取关联方而非独立结算方；设计见管理端 API 详细设计 §7.2 项目商品。
            assertThat(displayRow.priceSourceName()).isEqualTo("一级");
            assertThat(displayRow.spuCode()).isEqualTo("SPU_001");
            assertThat(displayRow.spuName()).isEqualTo("电影票");
            assertThat(displayRow.productType()).isEqualTo("EQUITY_PRODUCT");
            assertThat(displayRow.productTypeName()).isNotBlank();
            assertThat(displayRow.productClassification()).isEqualTo("MOVIE_TICKET");
            assertThat(displayRow.categoryName()).isEqualTo("电影快充");
            assertThat(displayRow.marketPriceCents()).isEqualTo(0L);
            var moviePage = listingQuery.page(projectCode, List.of("EQUITY_PRODUCT"), 1, 1);
            assertThat(moviePage.getTotal()).isEqualTo(1L);
            assertThat(moviePage.getList()).extracting(ProjectListingQueryService.ProjectListingListItem::listingCode)
                    .containsExactly(listingCode);
            assertThat(listingQuery.page(projectCode, List.of("DINING"), 1, 1).getTotal())
                    .isZero();
            assertThat(listingQuery.page(projectCode, List.of("  ", "DINING,EQUITY_PRODUCT"), 1, 1)
                    .getTotal()).isEqualTo(1L);
            assertThat(listingQuery.page(projectCode, List.of("EQUITY_PRODUCT"), 2, 1).getList()).isEmpty();
            assertThat(listingQuery.page(projectCode, List.of("EQUITY_PRODUCT"), 1, PageParam.PAGE_SIZE_NONE)
                    .getTotal()).isEqualTo(1L);
            assertThat(initialListingPage.getFirst().distPriceCents()).isEqualTo(L1_CENTS);
            assertThat(initialListingPage.getFirst().finalPriceCents()).isEqualTo(L1_CENTS);
            assertThat(initialListingPage.getFirst().priceSource()).isEqualTo(PriceSource.L1.name());
            Long version1Id = version1.getId();

            products.patchL2(buyerA, buyerProductCodes.getFirst(), L2AdjustMode.CUSTOM,
                    L2_PERCENT, L2_AMOUNT_CENTS, null, 1L);
            ProjectListingVersionDO afterL2 = listingVersionMapper.selectById(version1Id);
            assertThat(afterL2.getBuyerSettlementUnitPrice()).isEqualTo(L1_CENTS);
            ProjectListingDO stillSamePointer = listingMapper.selectByCode(listingCode);
            assertThat(stillSamePointer.getCurrentVersionId()).isEqualTo(version1Id);
            var listingPageAfterL2 = listingQuery.page(projectCode, 1, 20).getList();
            assertThat(listingPageAfterL2).hasSize(1);
            assertThat(listingPageAfterL2.getFirst().finalPriceCents()).isEqualTo(L2_CENTS);
            assertThat(listingPageAfterL2.getFirst().distPriceCents()).isEqualTo(L2_CENTS);
            assertThat(listingPageAfterL2.getFirst().projectPriceCovered()).isFalse();
            assertThat(listingPageAfterL2.getFirst().priceSourceName()).isEqualTo("一级");

            listings.patchL3(projectCode, listingCode, L3AdjustMode.CUSTOM, 90, 0L, 1L);
            ProjectListingDO afterL3 = listingMapper.selectByCode(listingCode);
            assertThat(afterL3.getCurrentVersionId()).isNotEqualTo(version1Id);
            ProjectListingVersionDO version2 = listingVersionMapper.selectById(afterL3.getCurrentVersionId());
            assertThat(version2.getVersionNo()).isEqualTo(2);
            assertThat(version2.getSettlementPriceLevel()).isEqualTo(PriceSource.L3.name());
            assertThat(version2.getPriceSource()).isEqualTo(ListingPriceSource.PROJECT_OVERRIDE.name());
            assertThat(listingQuery.page(projectCode, 1, 20).getList().getFirst().priceSourceName())
                    .isEqualTo("福利项目");
            assertThat(listingVersionMapper.selectById(version1Id).getBuyerSettlementUnitPrice())
                    .isEqualTo(L1_CENTS);

            verifyBatchPricingDatabaseSemantics(context, buyerA, buyerB, projectCode,
                    buyerProductCodes.getFirst(), listingCode);

            // 历史 L1/L2 的事务与冻结测试完成后，再发布通用版本，验证当前版本优先且旧冻结价不回放。
            Long frozenBeforeGeneric = listingVersionMapper.selectById(
                    listingMapper.selectByCode(listingCode).getCurrentVersionId()).getBuyerSettlementUnitPrice();
            verifyGenericBatchPricing(context, buyerA, projectCode,
                    buyerProductCodes.getFirst(), listingCode);
            var genericBuyerRow = context.getBean(BuyerProductQueryService.class)
                    .page(buyerA, List.of(), 1, 20).getList().stream()
                    .filter(row -> buyerProductCodes.getFirst().equals(row.buyerProductCode())).findFirst().orElseThrow();
            assertThat(genericBuyerRow.suggestedSalePriceCents()).isEqualTo(10_000L);
            assertThat(genericBuyerRow.platformBasePriceCents()).isEqualTo(10_000L);
            assertThat(genericBuyerRow.distPriceCents()).isEqualTo(10_000L);
            var genericProjectRow = listingQuery.page(projectCode, 1, 20).getList().getFirst();
            assertThat(genericProjectRow.distPriceCents()).isEqualTo(10_000L);
            assertThat(genericProjectRow.finalPriceCents()).isEqualTo(10_000L);
            assertThat(genericProjectRow.projectPriceCovered()).isFalse();
            assertThat(genericProjectRow.projectPriceCents()).isNull();
            assertThat(projectQueries.get(projectCode).projectPriceSkuCount()).isZero();
            assertThat(listingVersionMapper.selectById(listingMapper.selectByCode(listingCode)
                    .getCurrentVersionId()).getBuyerSettlementUnitPrice()).isEqualTo(frozenBeforeGeneric);
            listings.patchL3(projectCode, listingCode, L3AdjustMode.FOLLOW_L2, null, null, 1L);
            assertThat(listingQuery.page(projectCode, 1, 20).getList().getFirst().finalPriceCents())
                    .isEqualTo(10_000L);

            // 模拟现场新 SKU：只有通用定价版本，没有旧 L1；新增项目仍须成功并展示真正的 SKU 建议价。
            PlatformSkuDO genericSku = context.getBean(PlatformSkuMapper.class).selectByCode("SKU_001_100");
            context.getBean(PlatformSettlementPriceMapper.class).deleteById(genericSku.getId());
            String genericOnlyProject = projects.create(new CreateProjectCommand(
                    "通用定价项目", buyerA, "WELFARE",
                    LocalDate.of(2026, 9, 1), LocalDate.of(2026, 12, 31),
                    null, "验证无旧L1", "ACTIVE", 1L));
            long genericCandidateCount = buyerProductQuery.page(buyerA, List.of(), genericOnlyProject, 1, 1)
                    .getTotal();
            assertThat(genericCandidateCount).isPositive();
            String genericOnlyListing = listings.addProducts(genericOnlyProject,
                    List.of(new ListingLine("SKU_001_100", L3AdjustMode.FOLLOW_L2, null, null)), 1L).getFirst();
            assertThat(buyerProductQuery.page(buyerA, List.of(), genericOnlyProject, 1, 1).getTotal())
                    .isEqualTo(genericCandidateCount - 1);
            assertThat(listingQuery.page(genericOnlyProject, 1, 20).getList().getFirst())
                    .satisfies(row -> {
                        assertThat(row.listingCode()).isEqualTo(genericOnlyListing);
                        assertThat(row.suggestPriceCents()).isNull();
                        assertThat(row.suggestedSalePriceCents()).isEqualTo(10_000L);
                        assertThat(row.platformBasePriceCents()).isEqualTo(10_000L);
                        assertThat(row.distPriceCents()).isEqualTo(10_000L);
                        assertThat(row.finalPriceCents()).isEqualTo(10_000L);
                    });
            listings.retire(genericOnlyProject, genericOnlyListing, 1L);
            assertThat(buyerProductQuery.page(buyerA, List.of(), genericOnlyProject, 1, 1).getTotal())
                    .isEqualTo(genericCandidateCount);
            var retiredProjectRow = projectQueries.page(new ProjectAdminQueryService.ProjectPageQuery(
                    null, genericOnlyProject, List.of(), null, List.of(), null, null, 1, 20))
                    .getList().getFirst();
            assertThat(retiredProjectRow.skuCount()).isZero();
            assertThat(retiredProjectRow.projectPriceSkuCount()).isZero();

            assertThatThrownBy(() -> projects.update(new UpdateProjectCommand(
                    projectCode, "福利项目", buyerB, "WELFARE",
                    LocalDate.of(2026, 9, 1), LocalDate.of(2026, 12, 31),
                    null, "说明", null, 1L)))
                    .isInstanceOf(ServiceException.class)
                    .extracting(ex -> ((ServiceException) ex).getCode())
                    .isEqualTo(PROJECT_BUYER_IMMUTABLE.getCode());
            verifySettlementStartRace(projects, projectQueries, buyerA, buyerB);
            buyers.changeStatus(buyerB, BuyerStatus.SUSPENDED, 1L);
            assertThat(buyerQueries.listSimple(null, null, List.of(
                    BuyerStatus.ACTIVE)))
                    .extracting(row -> row.buyerCode()).doesNotContain(buyerB).contains(buyerA);
            assertThat(buyerQueries.listSimple(null, null)).extracting(row -> row.buyerCode()).contains(buyerB);
            // 项目 simple 下拉与分页共用 buyerCode 过滤口径（2026-11-17 修复：simple 视图 buyerCode 不生效）。
            assertThat(projectQueries.listSimple(null, null, buyerA))
                    .extracting(row -> row.projectCode()).contains(projectCode, genericOnlyProject);
            assertThat(projectQueries.listSimple(null, null, " " + buyerA + " "))
                    .extracting(row -> row.projectCode()).contains(projectCode, genericOnlyProject);
            assertThat(projectQueries.listSimple(null, null, buyerB)).isEmpty();
            assertThat(projectQueries.listSimple(null, null, null))
                    .extracting(row -> row.projectCode()).contains(projectCode, genericOnlyProject);
            assertThatThrownBy(() -> projectQueries.listSimple(null, null, "BYR_NOT_EXIST"))
                    .isInstanceOf(ServiceException.class)
                    .extracting(ex -> ((ServiceException) ex).getCode())
                    .isEqualTo(SupplyChainErrorCodeConstants.BUYER_PROFILE_NOT_FOUND.getCode());
            assertThat(L2_CENTS).isEqualTo(Math.round(L1_CENTS * (L2_PERCENT / 100.0d)) + L2_AMOUNT_CENTS);
            verifyProjectCatalogOrder(context, buyerA);
            verifyMixedMovieSelectionWithConcurrentStandardBatch(context, buyerA);
        }
    }

    /**
     * 真实项目锁强制纯标准批次先占项目，再让混合批次进入；旧根锁→项目锁会在此确定成环。
     * 设计见 docs/superpowers/specs/2026-11-10-movie-pricing-template-design.md §7.3。
     */
    private static void verifyMixedMovieSelectionWithConcurrentStandardBatch(
            ConfigurableApplicationContext context, String buyerCode) throws Exception {
        var now = context.getBean(com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock.class).now();
        var buyer = context.getBean(BuyerMapper.class).selectByBuyerCode(buyerCode);
        var projects = context.getBean(BuyerProjectMapper.class);
        var listingMapper = context.getBean(ProjectListingMapper.class);
        var listingVersions = context.getBean(ProjectListingVersionMapper.class);
        var listings = context.getBean(ProjectListingCommandService.class);
        var moviePricing = context.getBean(MoviePricingService.class);
        // 使用独立电影身份；标准SKU复用本用例已建立的真实供给与采购商定价。
        var movieSpu = PlatformSpuDO.builder().spuCode("SPU_MIXED_LOCK").spuName("混合并发电影")
                .brandId(1L).productType("MOVIE").sellableCategory("MOVIE").status((short) 10)
                .version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(PlatformSpuMapper.class).insert(movieSpu);
        var movieSku = PlatformSkuDO.builder().skuCode("SKU_MIXED_LOCK").spuId(movieSpu.getId())
                .skuName("在线选座").fulfillmentType("DIRECT_RECHARGE").faceValue(0L).currency("CNY")
                // 电影目录身份同样必须满足平台SKU建议价人工公式的数据库必填约束。
                .suggestedSalePriceRuleJson(com.aifuli.module.supplychain.tradecore.catalog.domain.SuggestedSalePriceRule.fixed(0L))
                .resultSchemaCode("MOVIE").resultSchemaVersion(1).status((short) 10).version(0L)
                .createdAt(now).updatedAt(now).build();
        context.getBean(PlatformSkuMapper.class).insert(movieSku);
        var movieProduct = BuyerProductDO.builder().buyerProductCode("BPD_MIXED_LOCK").buyerId(buyer.getId())
                .platformSkuId(movieSku.getId()).status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(BuyerProductMapper.class).insert(movieProduct);
        var movieConfig = new PricingConfig(directMarket(), directMarket(),
                new ServiceFeeRule(BigDecimal.ONE, FixedOperator.ADD, BigDecimal.ZERO, true, null),
                new HideRule(null, null), new TaxMetadata(false, "NON_TAXABLE", "不征税"));
        var movieOverrides = new GenericBatchPricingService.ProjectOverrides(false, movieConfig.distributionRule(),
                false, movieConfig.salesRule(), false, movieConfig.serviceFeeRule(), false, movieConfig.hideRule(),
                false, movieConfig.taxMetadata());
        moviePricing.onBuyerProductSelected(buyer.getId(), movieSku, movieOverrides, 1L);
        var parentPricing = moviePricing.findBuyerPricing(buyer.getId(), movieSpu.getId());
        String projectCode = context.getBean(ProjectAdminCommandService.class).create(new CreateProjectCommand(
                "混合并发项目", buyerCode, "WELFARE", null, null, null, "电影与标品并发锁序", "ACTIVE", 1L));
        var standardRule = new FormulaRule(PriceMode.CUSTOM, PriceBase.MARKET_PRICE,
                new BigDecimal("90"), FixedOperator.ADD, BigDecimal.ZERO);
        var standardOverrides = new GenericBatchPricingService.ProjectOverrides(false, standardRule,
                true, null, true, null, true, null, true, null);
        var standardLine = new ListingLine("SKU_001_100", L3AdjustMode.FOLLOW_L2, null, null);
        var projectHeld = new CountDownLatch(1);
        var gate = new MixedSelectionProjectLockGate();
        // 只观察真实SQL即将申请项目锁的时刻，查询和结果仍完整交由MySQL执行。
        context.getBean("supplyChainSqlSessionFactory", SqlSessionFactory.class).getConfiguration().addInterceptor(gate);
        var transaction = new TransactionTemplate(context.getBean(
                "supplyChainTransactionManager", PlatformTransactionManager.class));
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        var executor = Executors.newFixedThreadPool(2);
        try {
            Future<List<String>> standard = executor.submit(() -> transaction.execute(status -> {
                projects.selectByProjectCodeForUpdate(projectCode);
                projectHeld.countDown();
                await(gate.mixedProjectRequested);
                return listings.addProducts(projectCode, List.of(standardLine), 1L);
            }));
            Future<List<String>> mixed = executor.submit(() -> {
                await(projectHeld);
                gate.mixedThread.set(true);
                try {
                    return listings.addProducts(projectCode, List.of(
                            new ListingLine(movieSku.getSkuCode(), null, null, null, movieOverrides),
                            new ListingLine(standardLine.platformSkuCode(), null, null, null, standardOverrides)), 1L);
                } finally {
                    gate.mixedThread.remove();
                }
            });
            var standardCodes = standard.get(20, TimeUnit.SECONDS);
            var mixedCodes = mixed.get(20, TimeUnit.SECONDS);
            assertThat(standardCodes).hasSize(1);
            assertThat(mixedCodes).hasSize(2);
            assertThat(mixedCodes.get(1)).isEqualTo(standardCodes.getFirst());
            var standardListing = listingMapper.selectByCode(standardCodes.getFirst());
            var staticVersions = listingVersions.selectByListingId(standardListing.getId());
            assertThat(staticVersions).hasSize(2);
            assertThat(staticVersions).extracting(com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.ProjectListingVersionDO::getVersionNo)
                    .containsExactly(1, 2);
            assertThat(staticVersions).allSatisfy(version -> assertThat(version.getBuyerSettlementUnitPrice()).isEqualTo(10_000L));
            assertThat(standardListing.getCurrentVersionId()).isEqualTo(staticVersions.getLast().getId());
            var projectIdentity = context.getBean(com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectSkuPricingMapper.class)
                    .selectByListingId(standardListing.getId());
            var standardPricing = context.getBean(com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectSkuPricingVersionMapper.class)
                    .selectById(projectIdentity.getCurrentVersionId());
            assertThat(standardPricing.getDistributionPriceCents()).isEqualTo(9_000L);
            assertThat(context.getBean(ObjectMapper.class).readTree(standardPricing.getOverrideJson())
                    .get("distributionInherited").asBoolean()).isFalse();
            var movieListing = listingMapper.selectByCode(mixedCodes.getFirst());
            assertThat(movieListing.getCurrentVersionId()).isNull();
            assertThat(listingVersions.selectByListingId(movieListing.getId())).isEmpty();
            assertThat(context.getBean(com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectSkuPricingMapper.class)
                    .selectByListingId(movieListing.getId())).isNull();
            var projectPricing = moviePricing.resolveProjectPricing(movieListing.getProjectId(), movieSpu.getId());
            assertThat(projectPricing.projectTemplateId()).isNotNull();
            assertThat(projectPricing.template().scope()).isEqualTo(Scope.PROJECT);
            assertThat(projectPricing.template().buyerId()).isEqualTo(buyer.getId());
            assertThat(projectPricing.nationalConfig().distributionRule()).isEqualTo(movieConfig.distributionRule());
            assertThat(moviePricing.findBuyerPricing(buyer.getId(), movieSpu.getId()).templateVersionId())
                    .isEqualTo(parentPricing.templateVersionId());
        } finally {
            gate.mixedProjectRequested.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    /** 按当前线程观察项目FOR UPDATE，不替换Mapper、不伪造事务或数据库结果。 */
    @Intercepts(@Signature(type = Executor.class, method = "query",
            args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}))
    private static final class MixedSelectionProjectLockGate implements Interceptor {
        /** 混合批次首次申请项目锁时，允许持锁的纯标准批次继续申请标准根锁。 */
        private final CountDownLatch mixedProjectRequested = new CountDownLatch(1);
        /** 只标记本次混合任务，避免采购商/项目模板的普通查询触发交错。 */
        private final ThreadLocal<Boolean> mixedThread = new ThreadLocal<>();

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            var statement = (MappedStatement) invocation.getArgs()[0];
            if (Boolean.TRUE.equals(mixedThread.get())
                    && statement.getId().startsWith(BuyerProjectMapper.class.getName() + ".")
                    && statement.getBoundSql(invocation.getArgs()[1]).getSql()
                    .toUpperCase(java.util.Locale.ROOT).contains("FOR UPDATE")) {
                mixedProjectRequested.countDown();
            }
            return invocation.proceed();
        }
    }

    /** 编码顺序与插入、更新时间反向，验证全局排序后按 listing 行分页，而非只排序当前页。 */
    private static void verifyProjectCatalogOrder(ConfigurableApplicationContext context, String buyerCode) {
        var catalog = context.getBean(ProductCatalogCommandService.class);
        catalog.createSpu(new ProductCatalogCommandService.CreateSpuCommand(
                "SPU_002", "BRD_001", "CAT_002_001", "MOVIE", "EQUITY_PRODUCT", "MOVIE_TICKET",
                "排序对照商品", null, null, null, 1L));
        for (String code : List.of("SKU_002_200", "SKU_002_100")) {
            catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(
                    code, "SPU_002", code, FulfillmentType.DIRECT_RECHARGE.name(),
                    12_000L, Money.CURRENCY_CNY, 1L));
        }
        var projects = context.getBean(ProjectAdminCommandService.class);
        String projectCode = projects.create(new CreateProjectCommand(
                "目录排序项目", buyerCode, "WELFARE", LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 12, 31), null, "排序回归", "DRAFT", 1L));
        long projectId = context.getBean(BuyerProjectMapper.class).selectByProjectCode(projectCode).getId();
        long buyerId = context.getBean(BuyerMapper.class).selectByBuyerCode(buyerCode).getId();
        var products = context.getBean(BuyerProductMapper.class);
        var listings = context.getBean(ProjectListingMapper.class);
        var skus = context.getBean(PlatformSkuMapper.class);
        var now = LocalDateTime.of(2026, 11, 5, 12, 0);
        for (String code : List.of("SKU_002_200", "SKU_001_200", "SKU_002_100", "SKU_001_100")) {
            var sku = skus.selectByCode(code);
            var product = products.selectByBuyerAndSku(buyerId, sku.getId());
            if (product == null) {
                product = BuyerProductDO.builder().buyerProductCode("BPR_ORDER_" + code)
                        .buyerId(buyerId).platformSkuId(sku.getId()).status((short) 90).version(0L)
                        .createdBy(1L).updatedBy(1L).createdAt(now).updatedAt(now).build();
                products.insert(product);
            }
            listings.insert(ProjectListingDO.builder().listingCode("PLT_ORDER_" + code)
                    .projectId(projectId).buyerProductId(product.getId())
                    .status(ProjectListingStatus.AVAILABLE.getCode()).version(0L)
                    .createdBy(1L).updatedBy(1L).createdAt(now).updatedAt(now).build());
            now = now.minusMinutes(1);
        }
        var query = context.getBean(ProjectListingQueryService.class);
        for (List<String> types : List.of(List.<String>of(), List.of("EQUITY_PRODUCT"),
                List.of(" ", "DINING,EQUITY_PRODUCT", "EQUITY_PRODUCT"))) {
            var first = query.page(projectCode, types, 1, 3);
            assertThat(first.getTotal()).isEqualTo(4L);
            assertThat(first.getList()).extracting(row -> row.platformSkuCode())
                    .containsExactly("SKU_001_100", "SKU_001_200", "SKU_002_100");
            var second = query.page(projectCode, types, 2, 3);
            assertThat(second.getTotal()).isEqualTo(4L);
            assertThat(second.getList()).extracting(row -> row.platformSkuCode()).containsExactly("SKU_002_200");
            assertThat(query.page(projectCode, types, 3, 3).getList()).isEmpty();
            var all = query.page(projectCode, types, 1, PageParam.PAGE_SIZE_NONE);
            assertThat(all.getTotal()).isEqualTo(4L);
            assertThat(all.getList()).extracting(row -> row.platformSkuCode())
                    .containsExactly("SKU_001_100", "SKU_001_200", "SKU_002_100", "SKU_002_200");
        }
        assertThat(query.page(projectCode, List.of("MOVIE"), 1, 3).getTotal()).isZero();
        // 存量业务编码与内部主键、SKU 前缀反序，防止误用 SPU 主键或只按 SKU 排序。
        var spus = context.getBean(com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSpuMapper.class);
        var earlierSpu = spus.selectByCode("SPU_002");
        earlierSpu.setSpuCode("SPU_000");
        assertThat(spus.updateById(earlierSpu)).isEqualTo(1);
        for (List<String> types : List.of(List.<String>of(), List.of("EQUITY_PRODUCT"))) {
            assertThat(query.page(projectCode, types, 1, 3).getList()).extracting(row -> row.platformSkuCode())
                    .containsExactly("SKU_002_100", "SKU_002_200", "SKU_001_100");
        }
        // 无关联的历史 listing 不能因新增排序 JOIN 消失，类型筛选仍排除无法命中类型的行。
        listings.insert(ProjectListingDO.builder().listingCode("PLT_ORDER_MISSING")
                .projectId(projectId).buyerProductId(Long.MAX_VALUE)
                .status(ProjectListingStatus.AVAILABLE.getCode()).version(0L)
                .createdBy(1L).updatedBy(1L).createdAt(now).updatedAt(now).build());
        var historical = query.page(projectCode, 1, PageParam.PAGE_SIZE_NONE);
        assertThat(historical.getTotal()).isEqualTo(5L);
        assertThat(historical.getList().getFirst().listingCode()).isEqualTo("PLT_ORDER_MISSING");
        assertThat(historical.getList().getFirst().platformSkuCode()).isNull();
        assertThat(query.page(projectCode, List.of("EQUITY_PRODUCT"), 1, 3).getTotal()).isEqualTo(4L);
    }

    /**
     * 在真实 MySQL 上验证通用规则的原子保存、项目继承/覆盖、最低供货价重算及利润隐藏自动恢复。
     * 设计见 {@code docs/superpowers/specs/2026-09-15-generic-batch-pricing-design.md#8-自动化测试与联调门禁}。
     */
    private static void verifyGenericBatchPricing(ConfigurableApplicationContext context,
                                                   String buyerA, String projectCode,
                                                   String buyerProductCode, String listingCode) throws Exception {
        PlatformSkuDO sku = context.getBean(PlatformSkuMapper.class).selectByCode("SKU_001_100");
        sku.setMarketPrice(10_000L);
        sku.setSuggestedSalePrice(10_000L);
        assertThat(context.getBean(PlatformSkuMapper.class).updateById(sku)).isEqualTo(1);
        SupplierOfferDO offer = insertEffectiveOffer(context, sku, 8_000L);
        GenericBatchPricingService pricing = context.getBean(GenericBatchPricingService.class);
        PricingConfig config = new PricingConfig(directMarket(), directMarket(),
                new ServiceFeeRule(new BigDecimal("2"), FixedOperator.ADD,
                        new BigDecimal("1.00"), false, "服务费："),
                new HideRule(new BigDecimal("10"), new BigDecimal("5")),
                new TaxMetadata(false, "NON_TAXABLE", null));
        pricing.savePlatform(List.of(sku.getSkuCode()), config, 1L);
        GenericBatchPricingService.PlatformPricingDetail platformDetail =
                pricing.getPlatformPricing(sku.getSkuCode());
        assertThat(platformDetail.currentVersionId()).isNotNull();
        assertThat(platformDetail.versionNo()).isEqualTo(1);
        assertThat(platformDetail.pricingStatus()).isEqualTo(PricingStatus.READY.name());
        assertThat(platformDetail.distributionRule()).isEqualTo(config.distributionRule());
        assertThat(platformDetail.salesRule()).isEqualTo(config.salesRule());
        assertThat(platformDetail.serviceFeeRule().percentage())
                .isEqualByComparingTo(config.serviceFeeRule().percentage());
        assertThat(platformDetail.serviceFeeRule().operator()).isEqualTo(config.serviceFeeRule().operator());
        assertThat(platformDetail.serviceFeeRule().operand())
                .isEqualByComparingTo(config.serviceFeeRule().operand());
        assertThat(platformDetail.serviceFeeRule().hideCopy()).isEqualTo(config.serviceFeeRule().hideCopy());
        assertThat(platformDetail.serviceFeeRule().copy()).isEqualTo(config.serviceFeeRule().copy());
        assertThat(platformDetail.hideRule()).isEqualTo(config.hideRule());
        assertThat(platformDetail.taxMetadata().taxIncluded()).isFalse();
        assertThat(platformDetail.taxMetadata().taxRateCode()).isEqualTo("NON_TAXABLE");
        assertThat(platformDetail.taxMetadata().taxRateLabel()).isEqualTo("不征税");
        assertThat(platformDetail.marketPriceCents()).isEqualTo(10_000L);
        assertThat(platformDetail.supplyPriceCents()).isEqualTo(8_000L);
        assertThat(platformDetail.distributionPriceCents()).isEqualTo(10_000L);
        pricing.saveBuyer(buyerA, List.of(buyerProductCode),
                GenericBatchPricingService.ProjectOverrides.allInherited(), 1L);

        var buyerProduct = context.getBean(BuyerProductMapper.class).selectByCode(buyerProductCode);
        var buyerIdentity = context.getBean(com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BuyerSkuPricingMapper.class)
                .selectByBuyerProductId(buyerProduct.getId());
        var buyerVersion = context.getBean(com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BuyerSkuPricingVersionMapper.class)
                .selectById(buyerIdentity.getCurrentVersionId());
        assertThat(buyerVersion.getSupplyPriceCents()).isEqualTo(8_000L);
        assertThat(buyerVersion.getDistributionPriceCents()).isEqualTo(10_000L);
        assertThat(buyerIdentity.getPricingStatus()).isEqualTo(PricingStatus.READY.name());

        // 新增项目商品行内覆盖须在同一事务落成项目版本，列表与详情按项目当前分销价回显。
        String inlineProjectCode = context.getBean(ProjectAdminCommandService.class).create(new CreateProjectCommand(
                "行内专属价项目", buyerA, "WELFARE",
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 12, 31),
                null, "行内定价回归", "ACTIVE", 1L));
        FormulaRule inlineRule = new FormulaRule(PriceMode.CUSTOM, PriceBase.MARKET_PRICE,
                new BigDecimal("90"), FixedOperator.ADD, BigDecimal.ZERO);
        var inlineOverrides = new GenericBatchPricingService.ProjectOverrides(false, inlineRule,
                true, null, true, null, true, null, true, null);
        String inlineListingCode = context.getBean(ProjectListingCommandService.class).addProducts(
                inlineProjectCode, List.of(new ListingLine(sku.getSkuCode(), L3AdjustMode.FOLLOW_L2,
                        null, null, inlineOverrides)), 1L).getFirst();
        ProjectListingDO inlineListing = context.getBean(ProjectListingMapper.class).selectByCode(inlineListingCode);
        var inlinePricingMapper = context.getBean(
                com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectSkuPricingMapper.class);
        var inlineVersionMapper = context.getBean(
                com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectSkuPricingVersionMapper.class);
        var inlineIdentity = inlinePricingMapper.selectByListingId(inlineListing.getId());
        assertThat(inlineVersionMapper.selectById(inlineIdentity.getCurrentVersionId()).getDistributionPriceCents())
                .isEqualTo(9_000L);
        var inlineRow = context.getBean(ProjectListingQueryService.class)
                .page(inlineProjectCode, 1, 20).getList().getFirst();
        assertThat(inlineRow.projectPriceCents()).isEqualTo(9_000L);
        assertThat(inlineRow.finalPriceCents()).isEqualTo(9_000L);
        assertThat(inlineRow.priceSource()).isEqualTo(PriceSource.L3.name());
        assertThat(inlineRow.projectPriceCovered()).isTrue();
        assertThat(inlineRow.priceSourceName()).isEqualTo("行内专属价项目");
        assertThat(context.getBean(ProjectAdminQueryService.class).get(inlineProjectCode).projectPriceSkuCount())
                .isEqualTo(1);
        var projectPage = context.getBean(ProjectAdminQueryService.class).page(
                new ProjectAdminQueryService.ProjectPageQuery(
                        null, null, List.of(), null, List.of(), null, null, 1, 50));
        var inlineProjectRow = projectPage.getList().stream()
                .filter(row -> inlineProjectCode.equals(row.projectCode())).findFirst().orElseThrow();
        assertThat(inlineProjectRow.skuCount()).isEqualTo(1);
        assertThat(inlineProjectRow.projectPriceSkuCount()).isEqualTo(1);

        ProjectListingDO listing = context.getBean(ProjectListingMapper.class).selectByCode(listingCode);
        var projectPricingMapper = context.getBean(
                com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectSkuPricingMapper.class);
        var projectVersionMapper = context.getBean(
                com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectSkuPricingVersionMapper.class);
        var inheritedIdentity = projectPricingMapper.selectByListingId(listing.getId());
        var inheritedVersion = projectVersionMapper.selectById(inheritedIdentity.getCurrentVersionId());
        assertThat(inheritedVersion.getBuyerPricingVersionId()).isEqualTo(buyerVersion.getId());
        assertThat(inheritedVersion.getSalesPriceCents()).isEqualTo(10_000L);
        ObjectMapper responseMapper = context.getBean(ObjectMapper.class);
        JsonNode inheritedConfig = responseMapper.valueToTree(context.getBean(ProjectListingQueryService.class)
                .page(projectCode, 1, 20).getList().getFirst().projectPricingConfig());
        assertThat(inheritedConfig)
                .isEqualTo(responseMapper.valueToTree(GenericBatchPricingService.ProjectOverrides.allInherited()));

        Long currentBeforeRejectedBatch = buyerIdentity.getCurrentVersionId();
        assertThatThrownBy(() -> pricing.saveBuyer(buyerA,
                List.of(buyerProductCode, "BPD_NOT_BELONG_TO_CURRENT_BUYER"),
                GenericBatchPricingService.ProjectOverrides.allInherited(), 1L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(context.getBean(com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BuyerSkuPricingMapper.class)
                .selectByBuyerProductId(buyerProduct.getId()).getCurrentVersionId())
                .isEqualTo(currentBeforeRejectedBatch);

        FormulaRule projectSales = new FormulaRule(PriceMode.CUSTOM, PriceBase.MARKET_PRICE,
                new BigDecimal("120"), FixedOperator.ADD, BigDecimal.ZERO);
        var savedOverrides = new GenericBatchPricingService.ProjectOverrides(true, null, false, projectSales,
                true, null, true, null, true, null);
        pricing.saveProject(projectCode, List.of(listingCode), savedOverrides, 2L);
        var overriddenIdentity = projectPricingMapper.selectByListingId(listing.getId());
        assertThat(projectVersionMapper.selectById(overriddenIdentity.getCurrentVersionId()).getSalesPriceCents())
                .isEqualTo(12_000L);
        JsonNode savedConfig = responseMapper.valueToTree(context.getBean(ProjectListingQueryService.class)
                .page(projectCode, 1, 20).getList().getFirst().projectPricingConfig());
        assertThat(savedConfig).isEqualTo(responseMapper.valueToTree(savedOverrides));

        long supplyConnectorVersionId = firstSupplyConnectorVersionId(context, offer);
        long supplyInventorySourceId = firstSupplyInventorySourceId(context, offer);
        publishSupplyPrice(context, offer, 9_500L, 2, supplyConnectorVersionId, supplyInventorySourceId);
        pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(sku.getId()));
        assertThat(projectPricingMapper.selectByListingId(listing.getId()).getPricingStatus())
                .isEqualTo(PricingStatus.MARGIN_HIDDEN.name());

        publishSupplyPrice(context, offer, 7_000L, 3, supplyConnectorVersionId, supplyInventorySourceId);
        pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(sku.getId()));
        assertThat(projectPricingMapper.selectByListingId(listing.getId()).getPricingStatus())
                .isEqualTo(PricingStatus.READY.name());
        JsonNode recalculatedConfig = responseMapper.valueToTree(context.getBean(ProjectListingQueryService.class)
                .page(projectCode, 1, 20).getList().getFirst().projectPricingConfig());
        assertThat(recalculatedConfig).isEqualTo(responseMapper.valueToTree(savedOverrides));

        verifyRevivalRestoresAllInheritance(context, sku, inlineProjectCode, inlineListingCode, projectCode);
    }

    /**
     * 五组覆盖必须在移除重加时一起失效；有效重复添加、显式新定价和失败事务不能被误当成清空操作。
     * 设计见 docs/superpowers/specs/2026-09-15-generic-batch-pricing-design.md#52-项目商品移除后重新添加的五组继承恢复2026-10-23。
     */
    private static void verifyRevivalRestoresAllInheritance(ConfigurableApplicationContext context, PlatformSkuDO sku,
                                                           String projectCode, String listingCode,
                                                           String otherProjectCode) throws Exception {
        var pricing = context.getBean(GenericBatchPricingService.class);
        var listings = context.getBean(ProjectListingCommandService.class);
        var query = context.getBean(ProjectListingQueryService.class);
        var listingMapper = context.getBean(ProjectListingMapper.class);
        var identityMapper = context.getBean(
                com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectSkuPricingMapper.class);
        var versionMapper = context.getBean(
                com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectSkuPricingVersionMapper.class);
        var json = context.getBean(ObjectMapper.class);
        var distribution = new FormulaRule(PriceMode.CUSTOM, PriceBase.SUGGESTED_SALE_PRICE,
                new BigDecimal("100"), FixedOperator.SUBTRACT, new BigDecimal("40"));
        var overrides = new GenericBatchPricingService.ProjectOverrides(false, distribution,
                false, new FormulaRule(PriceMode.CUSTOM, PriceBase.MARKET_PRICE,
                        new BigDecimal("115"), FixedOperator.ADD, BigDecimal.ZERO),
                false, new ServiceFeeRule(new BigDecimal("3"), FixedOperator.ADD,
                        new BigDecimal("2"), false, "项目服务费"),
                false, new HideRule(new BigDecimal("30"), new BigDecimal("25")),
                false, new TaxMetadata(true, "NON_TAXABLE", "不征税"));
        pricing.saveProject(projectCode, List.of(listingCode), overrides, 1L);
        JsonNode otherConfig = json.valueToTree(query.page(otherProjectCode, 1, 20)
                .getList().getFirst().projectPricingConfig());
        var withoutPricing = new ListingLine(sku.getSkuCode(), null, null, null);

        // 对照：尚未移除的同一商品重复添加，不能丢失原五组配置。
        assertThat(listings.addProducts(projectCode, List.of(withoutPricing), 1L)).containsExactly(listingCode);
        assertThat(json.<JsonNode>valueToTree(query.page(projectCode, 1, 20).getList().getFirst().projectPricingConfig()))
                .isEqualTo(json.valueToTree(overrides));
        var listing = listingMapper.selectByCode(listingCode);
        var oldVersion = versionMapper.selectById(identityMapper.selectByListingId(listing.getId()).getCurrentVersionId());
        listings.retire(projectCode, listingCode, 1L);
        assertThat(listings.addProducts(projectCode, List.of(withoutPricing), 1L)).containsExactly(listingCode);

        // 独立写出五组预期，避免用生产 allInherited() 构造预期而漏掉某组回归。
        JsonNode inherited = json.readTree("""
                {"distributionInherited":true,"distributionRule":null,"salesInherited":true,"salesRule":null,
                 "serviceFeeInherited":true,"serviceFeeRule":null,"hideInherited":true,"hideRule":null,
                 "taxInherited":true,"taxMetadata":null}
                """);
        var row = query.page(projectCode, 1, 20).getList().getFirst();
        assertThat(json.<JsonNode>valueToTree(row.projectPricingConfig())).isEqualTo(inherited);
        assertThat(row.projectPriceCovered()).isFalse();
        assertThat(row.projectPriceCents()).isNull();
        assertThat(json.valueToTree(row).path("pricingRule").isNull()).isTrue();
        assertThat(row.finalPriceCents()).isEqualTo(10_000L);
        assertThat(row.priceSource()).isEqualTo(PriceSource.L1.name());
        assertThat(row.priceSourceName()).isEqualTo(context.getBean(BuyerMapper.class)
                .selectById(context.getBean(BuyerProjectMapper.class).selectByProjectCode(projectCode).getBuyerId())
                .getBuyerName());
        assertThat(context.getBean(ProjectAdminQueryService.class).get(projectCode).projectPriceSkuCount()).isZero();
        var restored = versionMapper.selectById(identityMapper.selectByListingId(listing.getId()).getCurrentVersionId());
        PricingConfig effective = json.readValue(restored.getEffectiveConfigJson(), PricingConfig.class);
        assertThat(restored.getDistributionPriceCents()).isEqualTo(10_000L);
        assertThat(restored.getSalesPriceCents()).isEqualTo(10_000L);
        assertThat(effective.serviceFeeRule().percentage()).isEqualByComparingTo("2");
        assertThat(effective.serviceFeeRule().operand()).isEqualByComparingTo("1");
        assertThat(effective.serviceFeeRule().copy()).isEqualTo("服务费：");
        assertThat(effective.hideRule().distributionThresholdPercent()).isEqualByComparingTo("10");
        assertThat(effective.hideRule().salesThresholdPercent()).isEqualByComparingTo("5");
        assertThat(effective.taxMetadata().taxIncluded()).isFalse();
        assertThat(versionMapper.selectById(oldVersion.getId())).isEqualTo(oldVersion);
        assertThat(listingMapper.selectByCode(listingCode).getId()).isEqualTo(listing.getId());
        assertThat(json.<JsonNode>valueToTree(query.page(otherProjectCode, 1, 20).getList().getFirst().projectPricingConfig()))
                .isEqualTo(otherConfig);

        // 对照：移除后显式传新配置，按本次五组请求生效，而不是强制全继承或恢复旧配置。
        listings.retire(projectCode, listingCode, 1L);
        assertThat(listings.addProducts(projectCode, List.of(new ListingLine(sku.getSkuCode(), null,
                null, null, overrides)), 1L)).containsExactly(listingCode);
        assertThat(json.<JsonNode>valueToTree(query.page(projectCode, 1, 20).getList().getFirst().projectPricingConfig()))
                .isEqualTo(json.valueToTree(overrides));
        var beforeRollback = identityMapper.selectByListingId(listing.getId());
        listings.retire(projectCode, listingCode, 1L);
        assertThatThrownBy(() -> listings.addProducts(projectCode, List.of(withoutPricing,
                new ListingLine("SKU_NOT_IN_BUYER", null, null, null)), 1L)).isInstanceOf(ServiceException.class);
        assertThat(listingMapper.selectByCode(listingCode).getStatus()).isEqualTo(ProjectListingStatus.REMOVED.getCode());
        assertThat(identityMapper.selectByListingId(listing.getId()).getCurrentVersionId())
                .isEqualTo(beforeRollback.getCurrentVersionId());

        // 模拟恢复前依赖事实变化：旧建议价减40元变负。必须先清旧覆盖，不能让级联执行旧规则而阻断恢复。
        Long originalSuggestedPrice = sku.getSuggestedSalePrice();
        sku.setSuggestedSalePrice(3_000L);
        assertThat(context.getBean(PlatformSkuMapper.class).updateById(sku)).isEqualTo(1);
        listings.addProducts(projectCode, List.of(withoutPricing), 1L);
        assertThat(json.<JsonNode>valueToTree(query.page(projectCode, 1, 20).getList().getFirst().projectPricingConfig()))
                .isEqualTo(inherited);
        assertThat(query.page(projectCode, 1, 20).getList().getFirst().finalPriceCents()).isEqualTo(10_000L);
        assertThat(versionMapper.selectById(oldVersion.getId())).isEqualTo(oldVersion);
        // 恢复共享场景的基础事实，后续旧价格链与通用定价回显断言继续使用原建议价。
        sku.setSuggestedSalePrice(originalSuggestedPrice);
        assertThat(context.getBean(PlatformSkuMapper.class).updateById(sku)).isEqualTo(1);
        pricing.recalculatePlatformSku(new PricingDependencyChangedEvent(sku.getId()));
    }

    private static FormulaRule directMarket() {
        return new FormulaRule(PriceMode.DIRECT_MARKET_PRICE, null, null, null, null);
    }

    private static SupplierOfferDO insertEffectiveOffer(ConfigurableApplicationContext context,
                                                         PlatformSkuDO sku, long price) {
        LocalDateTime now = context.getBean(com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock.class).now();
        SupplierDO supplier = SupplierDO.builder().supplierCode("PRICING_SUPPLIER")
                .supplierName("定价供应商").shortName("定价供应商").supplierType("STANDARD_SUPPLIER")
                .status(SupplierStatus.ACTIVE.getCode()).version(0L).createdBy(1L).createdAt(now)
                .updatedBy(1L).updatedAt(now).build();
        context.getBean(SupplierMapper.class).insert(supplier);
        CredentialSlotDO credential = CredentialSlotDO.builder().slotNo("CRD_PRICING").providerType("ENV")
                .secretRef("env:PRICING").maskedHint("fixture-****").activeSecretVersion("v1").status((short) 10)
                .version(0L).createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        context.getBean(CredentialSlotMapper.class).insert(credential);
        SupplierConnectorDO connector = SupplierConnectorDO.builder().connectorNo("CON_PRICING")
                .supplierId(supplier.getId()).connectorCode("PRIMARY").adapterType("QNM_GAME_ORDER_V1")
                .status((short) 10).version(0L).createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        context.getBean(SupplierConnectorMapper.class).insert(connector);
        SupplierConnectorVersionDO connectorVersion = SupplierConnectorVersionDO.builder()
                .connectorId(connector.getId()).versionNo(1).baseUrl("https://pricing.invalid")
                .merchantAccount("fixture").credentialSlotId(credential.getId()).protocolVersion("V1")
                .callbackPath("/callback").connectTimeoutMs(1000).readTimeoutMs(3000)
                .rateLimit(10).concurrencyLimit(2).adapterConfigSchemaVersion(1)
                .adapterConfigJson("{}").validationStatus((short) 10).validatedAt(now)
                .validationExpiresAt(now.plusDays(1)).publishedAt(now).configDigest(new byte[32])
                .status((short) 10).version(0L).createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        context.getBean(SupplierConnectorVersionMapper.class).insert(connectorVersion);
        connector.setCurrentVersionId(connectorVersion.getId());
        connector.setUpdatedAt(now);
        context.getBean(SupplierConnectorMapper.class).updateById(connector);
        // 共享结构有效性守卫要求主能力及执行画像所需查询/回调能力启用（生命周期设计 §3.2）。
        SupplierConnectorCapabilityMapper capabilities = context.getBean(SupplierConnectorCapabilityMapper.class);
        for (String capabilityCode : java.util.List.of("CREATE_RECHARGE", "QUERY_ORDER", "RECEIVE_CALLBACK")) {
            capabilities.insert(SupplierConnectorCapabilityDO.builder()
                    .connectorVersionId(connectorVersion.getId()).capabilityCode(capabilityCode)
                    .enabled((short) 1).metadataVersion(1).createdAt(now).build());
        }
        InventorySourceDO inventory = InventorySourceDO.builder().sourceNo("INV_PRICING")
                .supplierId(supplier.getId()).platformSkuId(sku.getId())
                .sourceType("REMOTE_ON_DEMAND").externalSourceCode("EXT_PRICING")
                .ownerType("SUPPLIER").status((short) 10).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        context.getBean(InventorySourceMapper.class).insert(inventory);
        SupplierOfferDO offer = SupplierOfferDO.builder().offerNo("OFR_PRICING")
                .offerCode("SKU_001_100_PRICING").supplierId(supplier.getId()).platformSkuId(sku.getId())
                .status(OfferStatus.PUBLISHED.getCode()).version(0L).createdBy(1L).createdAt(now)
                .updatedBy(1L).updatedAt(now).build();
        context.getBean(SupplierOfferMapper.class).insert(offer);
        publishSupplyPrice(context, offer, price, 1, connectorVersion.getId(), inventory.getId());
        return offer;
    }

    private static long firstSupplyConnectorVersionId(ConfigurableApplicationContext context, SupplierOfferDO offer) {
        return context.getBean(SupplierOfferVersionMapper.class)
                .selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<SupplierOfferVersionDO>()
                        .eq(SupplierOfferVersionDO::getOfferId, offer.getId())
                        .eq(SupplierOfferVersionDO::getVersionNo, 1)).getFirst().getConnectorVersionId();
    }

    private static long firstSupplyInventorySourceId(ConfigurableApplicationContext context, SupplierOfferDO offer) {
        return context.getBean(SupplierOfferVersionMapper.class)
                .selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<SupplierOfferVersionDO>()
                        .eq(SupplierOfferVersionDO::getOfferId, offer.getId())
                        .eq(SupplierOfferVersionDO::getVersionNo, 1)).getFirst().getInventorySourceId();
    }

    private static void publishSupplyPrice(ConfigurableApplicationContext context, SupplierOfferDO offer,
                                           long price, int versionNo, Long connectorVersionId, Long inventorySourceId) {
        LocalDateTime now = context.getBean(com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock.class).now();
        SupplierOfferVersionDO version = SupplierOfferVersionDO.builder().offerId(offer.getId())
                .versionNo(versionNo).externalSkuCode("EXT-MOVIE-100-V" + versionNo)
                .supplierSettlementUnitPrice(price).currency("CNY").connectorVersionId(connectorVersionId)
                .inventorySourceId(inventorySourceId).minQuantity(1L).maxQuantity(100L).quantityStep(1L)
                .primaryCapabilityCode(com.aifuli.module.supplychain.tradecore.supply.application.SupplierOfferPublicationService
                        .derivePrimaryCapability(context.getBean(PlatformSkuMapper.class).selectById(offer.getPlatformSkuId()).getFulfillmentType()).name())
                .completionMode("SYNCHRONOUS")
                .createIdempotencyMode("DEDUP_ONLY").unknownResultPolicy("MANUAL")
                .partialDeliveryMode("FORBIDDEN").resultMultiplicity("SINGLE")
                .fulfillmentConfigSchemaVersion(1).fulfillmentConfigJson("{}")
                .validFrom(now.minusMinutes(1)).validTo(null).publishReason("定价集成测试")
                .publishedBy(1L).publishedAt(now).createdAt(now).build();
        context.getBean(SupplierOfferVersionMapper.class).insert(version);
        offer.setCurrentVersionId(version.getId());
        offer.setUpdatedAt(now);
        context.getBean(SupplierOfferMapper.class).updateById(offer);
    }

    /**
     * 在真实 MySQL 事务与行锁上验证 L2/L3 批量定价，不以 Mock Mapper 代替数据库原子性。
     * 设计见 {@code docs/superpowers/specs/2026-09-11-supply-chain-product-center-design.md#6-测试策略}。
     */
    private static void verifyBatchPricingDatabaseSemantics(ConfigurableApplicationContext context,
                                                             String buyerA, String buyerB,
                                                             String projectA, String buyerProductA100Code,
                                                             String listingA) throws Exception {
        BuyerProductCommandService products = context.getBean(BuyerProductCommandService.class);
        BuyerProductMapper productMapper = context.getBean(BuyerProductMapper.class);
        BuyerProductL2OverrideMapper l2OverrideMapper = context.getBean(BuyerProductL2OverrideMapper.class);
        BuyerProductL2OverrideVersionMapper l2VersionMapper =
                context.getBean(BuyerProductL2OverrideVersionMapper.class);
        ProjectAdminCommandService projects = context.getBean(ProjectAdminCommandService.class);
        ProjectListingCommandService listings = context.getBean(ProjectListingCommandService.class);
        ProjectListingQueryService listingQuery = context.getBean(ProjectListingQueryService.class);
        ProjectListingMapper listingMapper = context.getBean(ProjectListingMapper.class);
        ProjectListingVersionMapper listingVersionMapper = context.getBean(ProjectListingVersionMapper.class);

        insertL1(context, "SKU_001_200", 19_800L);
        String buyerProductA200Code = products.addProducts(buyerA, List.of(
                new ProductLine("SKU_001_200", L2AdjustMode.FOLLOW_TEMPLATE, null, null, null, null)), 1L).getFirst();
        String buyerProductB100Code = products.addProducts(buyerB, List.of(
                new ProductLine("SKU_001_100", L2AdjustMode.FOLLOW_TEMPLATE, null, null, null, null)), 1L).getFirst();
        BuyerProductQueryService buyerProductQuery = context.getBean(BuyerProductQueryService.class);
        var selection = buyerProductQuery.page(buyerA, List.of("EQUITY_PRODUCT"), projectA,
                "电影票", "CAT_001", 1, 1);
        assertThat(selection.getTotal()).isEqualTo(1L);
        assertThat(selection.getList()).extracting(BuyerProductQueryService.BuyerProductListItem::buyerProductCode)
                .containsExactly(buyerProductA200Code);
        assertThat(buyerProductQuery.page(buyerA, List.of("EQUITY_PRODUCT"), projectA,
                "SKU_001_200", "CAT_002_001", 1, 1).getTotal()).isEqualTo(1L);
        assertThat(buyerProductQuery.page(buyerA, List.of("EQUITY_PRODUCT"), projectA,
                "电影票", "CAT_001", 2, 1).getList()).isEmpty();
        assertThat(buyerProductQuery.page(buyerA, List.of("EQUITY_PRODUCT"), projectA,
                "电影票", "UNKNOWN", 1, 1).getTotal()).isZero();
        BuyerProductDO buyerProductA100 = productMapper.selectByCode(buyerProductA100Code);
        BuyerProductDO buyerProductA200 = productMapper.selectByCode(buyerProductA200Code);

        BuyerProductL2OverrideDO l2BeforePreview =
                l2OverrideMapper.selectByBuyerProductId(buyerProductA100.getId());
        int l2VersionCountBeforePreview = l2VersionMapper
                .selectByBuyerProductId(buyerProductA100.getId()).size();
        var l2Previews = products.previewL2Batch(buyerA,
                List.of(buyerProductA100Code, buyerProductA200Code), L2AdjustMode.CUSTOM, 80, 20L);
        assertThat(l2Previews).hasSize(2);
        assertThat(l2Previews.getFirst().currentL2PriceCents()).isEqualTo(L2_CENTS);
        assertThat(l2Previews.getFirst().previewL2PriceCents()).isEqualTo(7_860L);
        assertThat(l2Previews.get(1).currentL2PriceCents()).isEqualTo(19_800L);
        assertThat(l2Previews.get(1).previewL2PriceCents()).isEqualTo(15_860L);
        assertThat(l2VersionMapper.selectByBuyerProductId(buyerProductA100.getId()))
                .hasSize(l2VersionCountBeforePreview);
        assertThat(l2OverrideMapper.selectByBuyerProductId(buyerProductA100.getId()).getCurrentVersionId())
                .isEqualTo(l2BeforePreview.getCurrentVersionId());
        assertThat(l2OverrideMapper.selectByBuyerProductId(buyerProductA200.getId())).isNull();

        Integer thresholdBeforeRollback = buyerProductA100.getDisplayThresholdPercent();
        assertThatThrownBy(() -> products.patchL2Batch(buyerA,
                List.of(buyerProductA100Code, buyerProductB100Code),
                L2AdjustMode.CUSTOM, 70, 0L, 9, 1L))
                .isInstanceOf(ServiceException.class)
                .extracting(ex -> ((ServiceException) ex).getCode())
                .isEqualTo(BUYER_PRODUCT_NOT_FOUND.getCode());
        assertThat(l2VersionMapper.selectByBuyerProductId(buyerProductA100.getId()))
                .hasSize(l2VersionCountBeforePreview);
        assertThat(l2OverrideMapper.selectByBuyerProductId(buyerProductA100.getId()).getCurrentVersionId())
                .isEqualTo(l2BeforePreview.getCurrentVersionId());
        assertThat(productMapper.selectByCode(buyerProductA100Code).getDisplayThresholdPercent())
                .isEqualTo(thresholdBeforeRollback);

        products.patchL2Batch(buyerA, List.of(buyerProductA100Code, buyerProductA200Code),
                L2AdjustMode.CUSTOM, 80, 20L, 7, 1L);
        assertCurrentL2(l2OverrideMapper, l2VersionMapper, productMapper.selectByCode(buyerProductA100Code),
                L2AdjustMode.CUSTOM, 7_860L);
        assertCurrentL2(l2OverrideMapper, l2VersionMapper, productMapper.selectByCode(buyerProductA200Code),
                L2AdjustMode.CUSTOM, 15_860L);
        assertThat(productMapper.selectByCode(buyerProductA100Code).getDisplayThresholdPercent()).isEqualTo(7);
        assertThat(productMapper.selectByCode(buyerProductA200Code).getDisplayThresholdPercent()).isEqualTo(7);

        products.patchL2Batch(buyerA, List.of(buyerProductA200Code),
                L2AdjustMode.EQUAL_L1, null, null, null, 1L);
        assertCurrentL2(l2OverrideMapper, l2VersionMapper, productMapper.selectByCode(buyerProductA200Code),
                L2AdjustMode.EQUAL_L1, 19_800L);
        int a200HistorySize = l2VersionMapper.selectByBuyerProductId(buyerProductA200.getId()).size();
        products.patchL2Batch(buyerA, List.of(buyerProductA200Code),
                L2AdjustMode.FOLLOW_TEMPLATE, null, null, null, 1L);
        assertThat(l2OverrideMapper.selectByBuyerProductId(buyerProductA200.getId()).getCurrentVersionId()).isNull();
        assertThat(l2VersionMapper.selectByBuyerProductId(buyerProductA200.getId())).hasSize(a200HistorySize);

        String projectB = projects.create(new CreateProjectCommand(
                "福利项目B", buyerA, "WELFARE",
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 12, 31),
                null, "说明", "ACTIVE", 1L));
        String listingB = listings.addProducts(projectB, List.of(
                new ListingLine("SKU_001_100", L3AdjustMode.FOLLOW_L2, null, null)), 1L).getFirst();
        ProjectListingDO listingABeforePreview = listingMapper.selectByCode(listingA);
        int listingAVersionCountBeforePreview = listingVersionMapper
                .selectByListingId(listingABeforePreview.getId()).size();
        var l3Previews = listings.previewL3Batch(projectA, List.of(listingA),
                L3AdjustMode.EQUAL_L1, null, null);
        assertThat(l3Previews).singleElement().satisfies(preview -> {
            assertThat(preview.currentFinalPriceCents()).isEqualTo(8_820L);
            assertThat(preview.previewFinalPriceCents()).isEqualTo(L1_CENTS);
            assertThat(preview.previewPriceSource()).isEqualTo(PriceSource.L3);
        });
        assertThat(listingVersionMapper.selectByListingId(listingABeforePreview.getId()))
                .hasSize(listingAVersionCountBeforePreview);
        assertThat(listingMapper.selectByCode(listingA).getCurrentVersionId())
                .isEqualTo(listingABeforePreview.getCurrentVersionId());

        ProjectListingDO listingBBeforeRollback = listingMapper.selectByCode(listingB);
        assertThatThrownBy(() -> listings.patchL3Batch(projectA, List.of(listingA, listingB),
                L3AdjustMode.CUSTOM, 70, 0L, 1L))
                .isInstanceOf(ServiceException.class)
                .extracting(ex -> ((ServiceException) ex).getCode())
                .isEqualTo(PROJECT_LISTING_NOT_FOUND.getCode());
        assertThat(listingVersionMapper.selectByListingId(listingABeforePreview.getId()))
                .hasSize(listingAVersionCountBeforePreview);
        assertThat(listingMapper.selectByCode(listingA).getCurrentVersionId())
                .isEqualTo(listingABeforePreview.getCurrentVersionId());
        assertThat(listingMapper.selectByCode(listingB).getCurrentVersionId())
                .isEqualTo(listingBBeforeRollback.getCurrentVersionId());

        listings.patchL3Batch(projectA, List.of(listingA), L3AdjustMode.CUSTOM, 75, 0L, 1L);
        listings.patchL3Batch(projectB, List.of(listingB), L3AdjustMode.EQUAL_L1, null, null, 1L);
        assertThat(listingQuery.page(projectA, 1, 20).getList().getFirst().finalPriceCents()).isEqualTo(7_350L);
        assertThat(listingQuery.page(projectB, 1, 20).getList().getFirst().finalPriceCents()).isEqualTo(L1_CENTS);

        listings.patchL3Batch(projectB, List.of(listingB), L3AdjustMode.FOLLOW_L2, null, null, 1L);
        ProjectListingDO frozenListingB = listingMapper.selectByCode(listingB);
        Long frozenListingBVersionId = frozenListingB.getCurrentVersionId();
        assertThat(listingVersionMapper.selectById(frozenListingBVersionId).getBuyerSettlementUnitPrice())
                .isEqualTo(7_860L);
        products.patchL2Batch(buyerA, List.of(buyerProductA100Code),
                L2AdjustMode.CUSTOM, 70, 0L, null, 1L);
        assertThat(listingMapper.selectByCode(listingB).getCurrentVersionId()).isEqualTo(frozenListingBVersionId);
        assertThat(listingVersionMapper.selectById(frozenListingBVersionId).getBuyerSettlementUnitPrice())
                .isEqualTo(7_860L);
        var projectBRow = listingQuery.page(projectB, 1, 20).getList().getFirst();
        assertThat(projectBRow.distPriceCents()).isEqualTo(6_860L);
        assertThat(projectBRow.finalPriceCents()).isEqualTo(6_860L);
        assertThat(projectBRow.priceSource()).isEqualTo(PriceSource.L2.name());

        verifyConcurrentProjectPricing(listings, listingMapper, listingVersionMapper, projectA, listingA);
    }

    private static void assertCurrentL2(BuyerProductL2OverrideMapper overrideMapper,
                                        BuyerProductL2OverrideVersionMapper versionMapper,
                                        BuyerProductDO product, L2AdjustMode expectedMode,
                                        long expectedPriceCents) {
        BuyerProductL2OverrideDO identity = overrideMapper.selectByBuyerProductId(product.getId());
        BuyerProductL2OverrideVersionDO version = versionMapper.selectById(identity.getCurrentVersionId());
        assertThat(version.getAdjustMode()).isEqualTo(expectedMode.name());
        assertThat(version.getResolvedUnitPriceCents()).isEqualTo(expectedPriceCents);
    }

    private static void verifyConcurrentProjectPricing(ProjectListingCommandService listings,
                                                       ProjectListingMapper listingMapper,
                                                       ProjectListingVersionMapper listingVersionMapper,
                                                       String projectCode, String listingCode) throws Exception {
        ProjectListingDO before = listingMapper.selectByCode(listingCode);
        List<ProjectListingVersionDO> beforeVersions = listingVersionMapper.selectByListingId(before.getId());
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = executor.submit(() -> {
                ready.countDown();
                await(start);
                listings.patchL3Batch(projectCode, List.of(listingCode),
                        L3AdjustMode.CUSTOM, 60, 0L, 11L);
            });
            Future<?> second = executor.submit(() -> {
                ready.countDown();
                await(start);
                listings.patchL3Batch(projectCode, List.of(listingCode),
                        L3AdjustMode.CUSTOM, 55, 0L, 12L);
            });
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            first.get(30, TimeUnit.SECONDS);
            second.get(30, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }

        List<ProjectListingVersionDO> afterVersions = listingVersionMapper.selectByListingId(before.getId());
        assertThat(afterVersions).hasSize(beforeVersions.size() + 2);
        for (int index = 0; index < afterVersions.size(); index++) {
            assertThat(afterVersions.get(index).getVersionNo()).isEqualTo(index + 1);
        }
        ProjectListingDO after = listingMapper.selectByCode(listingCode);
        ProjectListingVersionDO current = listingVersionMapper.selectById(after.getCurrentVersionId());
        assertThat(current.getId()).isEqualTo(afterVersions.getLast().getId());
        assertThat(current.getBuyerSettlementUnitPrice()).isIn(5_390L, 5_880L);
        assertThat(current.getSettlementPriceLevel()).isEqualTo(PriceSource.L3.name());
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("等待并发定价起跑信号超时");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待并发定价起跑信号被中断", interrupted);
        }
    }

    private static void insertL1(ConfigurableApplicationContext context, String skuCode, long cents) {
        PlatformSkuMapper skuMapper = context.getBean(PlatformSkuMapper.class);
        PlatformSettlementPriceMapper l1Mapper = context.getBean(PlatformSettlementPriceMapper.class);
        PlatformSettlementPriceVersionMapper l1VersionMapper =
                context.getBean(PlatformSettlementPriceVersionMapper.class);
        PlatformSkuDO sku = skuMapper.selectByCode(skuCode);
        assertThat(sku).isNotNull();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        PlatformSettlementPriceDO identity = PlatformSettlementPriceDO.builder()
                .platformSkuId(sku.getId())
                .version(0L)
                .updatedAt(now)
                .build();
        l1Mapper.insert(identity);
        PlatformSettlementPriceVersionDO version = PlatformSettlementPriceVersionDO.builder()
                .platformSkuId(sku.getId())
                .versionNo(1)
                .unitPriceCents(cents)
                .currency(Money.CURRENCY_CNY)
                .publishedBy(1L)
                .publishedAt(now)
                .createdAt(now)
                .build();
        l1VersionMapper.insert(version);
        identity.setCurrentVersionId(version.getId());
        identity.setUpdatedAt(now);
        l1Mapper.updateById(identity);
    }

    private static void seedCatalog(ProductCatalogCommandService catalog, CategoryCommandService categories) {
        catalog.createBrand(new ProductCatalogCommandService.CreateBrandCommand(
                "BRD_001", "影院品牌", null, null, 0, 1L));
        catalog.changeBrandStatus("BRD_001", CatalogEntityStatus.ACTIVE, 1L);
        // 根分类显式配置当前必填类型，子分类继续按正式规则继承，不放松分类校验。
        categories.create(new CategoryCommandService.CreateCommand(
                "CAT_001", "权益商品", "EQUITY_PRODUCT", null, null, 0,
                CategoryVisibility.VISIBLE.getCode(), CatalogEntityStatus.DRAFT.getCode(), 1L));
        catalog.changeCategoryStatus("CAT_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createCategory(new ProductCatalogCommandService.CreateCategoryCommand(
                "CAT_001_001", "卡券", "CAT_001", 0, 1L));
        catalog.changeCategoryStatus("CAT_001_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createCategory(new ProductCatalogCommandService.CreateCategoryCommand(
                "CAT_002_001", "电影快充", "CAT_001_001", 0, 1L));
        catalog.changeCategoryStatus("CAT_002_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createSpu(new ProductCatalogCommandService.CreateSpuCommand(
                "SPU_001", "BRD_001", "CAT_002_001",
                "MOVIE", "EQUITY_PRODUCT", "MOVIE_TICKET",
                "电影票", null, null, null, 1L));
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(
                "SKU_001_100", "SPU_001", "电影票 100", FulfillmentType.DIRECT_RECHARGE.name(),
                10_000L, Money.CURRENCY_CNY, 1L));
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(
                "SKU_001_200", "SPU_001", "电影票 200", FulfillmentType.DIRECT_RECHARGE.name(),
                20_000L, Money.CURRENCY_CNY, 1L));
    }

    /** 真实 MySQL：项目归属不变，冻结/扣款/释放/返还只影响结算方账户。 */
    private void verifyIndependentSettlementFunds(ConfigurableApplicationContext context, String code,
                                                  String ownerCode, String settlementCode) {
        var buyers = context.getBean(BuyerMapper.class);
        var projects = context.getBean(BuyerProjectMapper.class);
        var accounts = context.getBean(BuyerAccountMapper.class);
        var funds = context.getBean(FundReservationService.class);
        var returns = context.getBean(BuyerAccountReturnService.class);
        long owner = buyers.selectByBuyerCode(ownerCode).getId();
        long settlement = buyers.selectByBuyerCode(settlementCode).getId();
        long project = projects.selectByProjectCode(code).getId();
        var reservation = funds.freeze(new FundReservationService.FreezeCommand(
                owner, FundReferenceType.CARD_ORDER.code(), "REQ_SETTLEMENT", Money.cny(100L), "ORDER_SETTLEMENT", "trace-settlement", "cause", project));
        assertThat(reservation.buyerId()).isEqualTo(settlement);
        assertThat(accounts.selectByBuyerId(owner).getFrozen()).isZero();
        assertThat(accounts.selectByBuyerId(settlement).getFrozen()).isEqualTo(100L);
        funds.commitByReference(settlement, FundReferenceType.CARD_ORDER.code(), "REQ_SETTLEMENT", "ORDER_SETTLEMENT", "trace-settlement", "cause");
        assertThat(accounts.selectByBuyerId(settlement).getBalance()).isEqualTo(-100L);
        var tx = new TransactionTemplate(context.getBean(
                "supplyChainTransactionManager", PlatformTransactionManager.class));
        tx.executeWithoutResult(status -> returns.returnFunds(new BuyerAccountReturnService.ReturnCommand(
                funds.requireBuyerIdForReservation(reservation.reservationNo()), "REFUND_SETTLEMENT", 100L,
                "ORDER_SETTLEMENT", FundReferenceType.INSTORE_ORDER.code(), "FLOW_SETTLEMENT", "trace-settlement", "cause")));
        var released = funds.freeze(new FundReservationService.FreezeCommand(
                owner, FundReferenceType.CARD_ORDER.code(), "REQ_RELEASE_SETTLEMENT", Money.cny(50L), "ORDER_RELEASE", "trace-settlement", "cause", project));
        funds.releaseByReference(settlement, FundReferenceType.CARD_ORDER.code(), "REQ_RELEASE_SETTLEMENT", "ORDER_RELEASE", "trace-settlement", "cause");
        assertThat(released.buyerId()).isEqualTo(settlement);
        assertThat(accounts.selectByBuyerId(settlement).getBalance()).isZero();
        assertThat(accounts.selectByBuyerId(settlement).getFrozen()).isZero();
        assertThat(accounts.selectByBuyerId(owner).getBalance()).isZero();
        assertThat(projects.selectByProjectCode(code).getBuyerId()).isEqualTo(owner);
    }

    /** 项目同一行锁串行化启动与草稿改结算方，启动后不可被并发更新覆盖。 */
    private void verifySettlementStartRace(ProjectAdminCommandService projects, ProjectAdminQueryService queries,
                                           String owner, String other) throws Exception {
        String code = projects.create(new CreateProjectCommand("结算方并发项目", owner, "OTHER", null, null,
                null, null, "DRAFT", 1L, owner));
        var latch = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var start = executor.submit(() -> { latch.await(); projects.changeStatus(code,
                    BuyerProjectStatus.ACTIVE, 1L); return true; });
            var change = executor.submit(() -> {
                latch.await();
                try { projects.update(new UpdateProjectCommand(code, "结算方并发项目", owner, "OTHER", null, null,
                        null, null, null, 1L, other)); return true; }
                catch (ServiceException ex) {
                    assertThat(ex.getCode()).isEqualTo(SupplyChainErrorCodeConstants.PROJECT_SETTLEMENT_BUYER_IMMUTABLE.getCode());
                    return false;
                }
            });
            latch.countDown();
            assertThat(start.get(20, TimeUnit.SECONDS)).isTrue();
            boolean changed = change.get(20, TimeUnit.SECONDS);
            assertThat(queries.get(code).status()).isEqualTo("ACTIVE");
            assertThat(queries.get(code).settlementBuyerCode()).isEqualTo(changed ? other : owner);
        } finally { executor.shutdownNow(); }
    }

    private static CreateBuyerCommand createBuyer(String name, String legalEntity, String creditCode) {
        return new CreateBuyerCommand(
                name, List.of(new ContactLine("张三", "13800138000", "a@b.c")),
                null, 1, "ENTERPRISE", null, "MONTHLY", 7, List.of(), List.of(),
                LocalDateTime.of(2026, 9, 1, 9, 30), null, legalEntity, creditCode, "李四", "13900139000",
                "上海市浦东新区", "测试银行", "6222021234567890",
                null, null, null, null, List.of(), List.of(), List.of("MOVIE"), List.of("EQUITY_PRODUCT"),
                0L, 1L, "project-admin-it");
    }

    private ConfigurableApplicationContext applicationContext() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("aifuli.supply-chain.enabled", true);
        // 结构有效性守卫 fail-closed：测试种子连接器必须显式进入白名单（生命周期设计 §3.2）。
        properties.put("aifuli.supply-chain.connector.allowed-adapter-types", "QNM_GAME_ORDER_V1");
        properties.put("aifuli.supply-chain.datasource.url", jdbcUrl());
        properties.put("aifuli.supply-chain.datasource.username", username());
        properties.put("aifuli.supply-chain.datasource.password", password());
        properties.put("aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver");
        properties.put("aifuli.supply-chain.security.key-version", "test-v1");
        properties.put("aifuli.supply-chain.security.envelope-key-base64", KEY_BASE64);
        properties.put("aifuli.supply-chain.security.fingerprint-key-base64", KEY_BASE64);
        return new SpringApplicationBuilder(TestConfiguration.class)
                .web(WebApplicationType.NONE)
                .properties(properties)
                .run();
    }

    private static String jdbcUrl() {
        return EXTERNAL_JDBC_URL != null ? EXTERNAL_JDBC_URL : MYSQL.getJdbcUrl();
    }

    private static String username() {
        return EXTERNAL_JDBC_URL != null
                ? System.getProperty("supply-chain.test.jdbc-username", "root") : MYSQL.getUsername();
    }

    private static String password() {
        return EXTERNAL_JDBC_URL != null
                ? System.getProperty("supply-chain.test.jdbc-password", "") : MYSQL.getPassword();
    }

    @Configuration(proxyBeanMethods = false)
    @Import({SupplyChainDataSourceConfiguration.class, UlidGenerator.class, BusinessNoGenerator.class,
            AesGcmEnvelopeCrypto.class, ProductCatalogCommandService.class, ProductCenterTestConfiguration.class,
            SettlementPriceResolver.class,
            BuyerAccountOpeningService.class, BuyerAccountAdjustmentService.class, AccountLedgerWriter.class,
            FundReservationService.class,
            BuyerAccountReturnService.class,
            BuyerAdminCommandService.class, BuyerAdminQueryService.class,
            BuyerProductCommandService.class, BuyerProductQueryService.class,
            com.aifuli.module.supplychain.tradecore.catalog.application.BuyerAcceptanceCatalogReadService.class,
            com.aifuli.module.supplychain.tradecore.catalog.application.BuyerProductSelectionBatchTransactionalWorker.class,
            com.aifuli.module.supplychain.tradecore.catalog.application.BuyerAcceptanceCatalogIdentityWriter.class,
            com.aifuli.module.supplychain.tradecore.catalog.application.BuyerAcceptanceCatalogIdentityProbe.class,
            ProjectAdminCommandService.class, ProjectAdminQueryService.class,
            ProjectListingCommandService.class, ProjectListingQueryService.class, ProjectListingPriceSource.class,
            GenericBatchPricingService.class, MoviePricingService.class})
    static class TestConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper().findAndRegisterModules();
        }

        @Bean
        TaxRateDictionaryAdapter taxRateDictionaryAdapter() {
            TaxRateDictionaryAdapter adapter = mock(TaxRateDictionaryAdapter.class);
            when(adapter.requireEnabled(any(), anyString())).thenAnswer(invocation ->
                    new TaxMetadata(invocation.getArgument(0), invocation.getArgument(1), "不征税"));
            return adapter;
        }
    }
}
