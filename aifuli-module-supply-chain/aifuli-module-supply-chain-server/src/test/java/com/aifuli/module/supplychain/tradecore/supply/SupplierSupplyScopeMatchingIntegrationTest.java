package com.aifuli.module.supplychain.tradecore.supply;

import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.UlidGenerator;
import com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter;
import com.aifuli.module.supplychain.testsupport.CommercialOfferTestConfiguration;
import com.aifuli.module.supplychain.tradecore.catalog.application.*;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService.SaveSkuLine;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService.SaveSpuCommand;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BrandMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSpuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericBatchPricingService;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.TaxMetadata;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.PricingTaxRateCodes;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierCooperativeProductService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierCooperativeProductService.DraftLine;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierSupplyScopeService;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierSupplyScopeDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierSupplyScopeMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplierStatus;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.MySQLContainer;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SUPPLIER_OFFER_OUT_OF_SCOPE;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SUPPLIER_SCOPE_CONFLICT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 三入口供货范围一致性：独占MySQL8.4/完整Liquibase，真实Mapper分页与Spring事务。
 * 使用真实履约版本发布；只替代外部税率字典，不使用业务库、不调用供应商。
 * 设计见 docs/superpowers/specs/2026-10-20-supplier-supply-scope-matching-design.md#5-自动化门禁与人工验收。
 */
class SupplierSupplyScopeMatchingIntegrationTest {
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain").withUsername("supply_chain").withPassword("supply_chain");
    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    private static SupplierCooperativeProductService offers;
    private static ProductCatalogQueryService products;
    private static PlatformSkuQueryService skus;
    private static Long brandId;
    private static Category root;
    private static Category leaf;
    private static Category other;

    private record Category(String code, Long id) { }
    private record Fixture(SupplierDO supplier, String keyword) { }

    @BeforeAll
    static void start() {
        MYSQL.start();
        context = new SpringApplicationBuilder(TestConfiguration.class).web(WebApplicationType.NONE)
                .properties(CommercialOfferTestConfiguration.connectorProperties()).properties(Map.of(
                "aifuli.supply-chain.enabled", true,
                "aifuli.supply-chain.datasource.url", MYSQL.getJdbcUrl(),
                "aifuli.supply-chain.datasource.username", MYSQL.getUsername(),
                "aifuli.supply-chain.datasource.password", MYSQL.getPassword(),
                "aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver")).run();
        jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
        offers = context.getBean(SupplierCooperativeProductService.class);
        products = context.getBean(ProductCatalogQueryService.class);
        skus = context.getBean(PlatformSkuQueryService.class);
        var brands = context.getBean(BrandAdminService.class);
        String brand = brands.create(new BrandAdminService.CreateCommand(null, "范围匹配品牌", "范围匹配",
                null, null, null, 0, CatalogEntityStatus.ACTIVE.getCode(), 1L));
        brandId = context.getBean(BrandMapper.class).selectByCode(brand).getId();
        root = category("范围父分类", null);
        leaf = category("范围子分类", root.code());
        other = category("范围其他分类", null);
    }

    @AfterAll
    static void stop() {
        if (context != null) context.close();
        if (MYSQL.isRunning()) MYSQL.stop();
    }

    @Test
    void differentSellableCategoryAllowsSelectionsAndImmediateCommercialSaveWithExecutionVersions() {
        Fixture f = fixture();
        var scope = scope(f, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        var sku = sku(f, "EQUITY_PRODUCT", leaf);
        assertThat(aggregate(f, 1, 20).getTotal()).isEqualTo(1L);
        assertThat(pool(f, 1, 20).getTotal()).isEqualTo(1L);
        long pricingBefore = pricingVersions(sku);
        String offerNo = offers.createPublished(f.supplier().getSupplierCode(), List.of(line(sku)), 1L).getFirst();
        var created = context.getBean(SupplierOfferMapper.class).selectByNo(offerNo);
        assertThat(created.getCurrentVersionId()).isNotNull();
        offers.updateCommercial(f.supplier().getSupplierCode(), offerNo, line(sku), 1L);
        var saved = context.getBean(SupplierOfferMapper.class).selectByNo(offerNo);
        assertThat(saved.getSupplyScopeId()).isEqualTo(scope.getId());
        assertThat(saved.getDraftMaxQuantity()).isEqualTo(100L);
        assertThat(saved.getStatus()).isEqualTo(OfferStatus.PUBLISHED.getCode());
        assertThat(saved.getCommercialRevision()).isEqualTo(2L);
        assertThat(saved.getCurrentVersionId()).isNotNull().isNotEqualTo(created.getCurrentVersionId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_offer_version WHERE offer_id=?", Long.class, saved.getId()))
                .isEqualTo(2L);
        assertThat(pricingVersions(sku)).isGreaterThan(pricingBefore);
        assertThat(aggregate(f, 1, 20).getTotal()).isZero();
        assertThat(pool(f, 1, 20).getTotal()).isZero();
    }

    /** 同一 SPU 跨可售品类、只配父分类，整批商业保存与执行快照一起生效。 */
    @Test
    void batchCreatesAllThreeSkusInOneSpuUsingCrossCategoryParentScope() {
        Fixture f = fixture();
        var scope = scope(f, "PHYSICAL", "EQUITY_PRODUCT", root, 500L);
        var selected = productSkus(f, "EQUITY_PRODUCT", leaf, 3);
        assertThat(aggregate(f, 1, 20).getList().getFirst().skus()).hasSize(3);
        assertThat(pool(f, 1, 20).getTotal()).isEqualTo(3L);
        var offerNos = offers.createPublished(f.supplier().getSupplierCode(), selected.stream()
                .map(SupplierSupplyScopeMatchingIntegrationTest::line).toList(), 1L);
        assertThat(offerNos).hasSize(3);
        assertThat(offerCount(f)).isEqualTo(3L);
        for (String no : offerNos) {
            var offer = context.getBean(SupplierOfferMapper.class).selectByNo(no);
            assertThat(offer.getSupplyScopeId()).isEqualTo(scope.getId());
            assertThat(offer.getDraftMaxQuantity()).isEqualTo(500L);
            assertThat(offer.getStatus()).isEqualTo(OfferStatus.PUBLISHED.getCode());
            assertThat(offer.getCurrentVersionId()).isNotNull();
        }
        // 退役后只恢复该SKU的选品资格，不改变其余两个已有合作商品的排除规则。
        offers.retire(f.supplier().getSupplierCode(), offerNos.getFirst(), 1L);
        assertThat(aggregate(f, 1, 20).getList().getFirst().skus()).hasSize(1);
        assertThat(pool(f, 1, 20).getTotal()).isEqualTo(1L);
    }

    @Test
    void parentScopeCoversChildAndMostSpecificScopeDeterminesInheritedLimit() {
        Fixture f = fixture();
        scope(f, "PHYSICAL", "EQUITY_PRODUCT", root, 500L);
        var sku = sku(f, "EQUITY_PRODUCT", leaf);
        assertThat(aggregate(f, 1, 20).getTotal()).isEqualTo(1L);
        assertThat(pool(f, 1, 20).getTotal()).isEqualTo(1L);
        var specific = scope(f, "MOVIE", "EQUITY_PRODUCT", leaf, 50L);
        String no = offers.createPublished(f.supplier().getSupplierCode(), List.of(line(sku)), 1L).getFirst();
        var offer = context.getBean(SupplierOfferMapper.class).selectByNo(no);
        assertThat(offer.getSupplyScopeId()).isEqualTo(specific.getId());
        assertThat(offer.getDraftMaxQuantity()).isEqualTo(50L);
    }

    @Test
    void scopePairsAndPaginationAreAppliedBeforeCountingAndPaging() {
        Fixture f = fixture();
        scope(f, "PHYSICAL", "EQUITY_PRODUCT", root, 100L);
        scope(f, "PHYSICAL", "MOVIE", other, 100L);
        var acceptedA = sku(f, "EQUITY_PRODUCT", leaf);
        var acceptedB = sku(f, "MOVIE", other);
        sku(f, "MOVIE", leaf);
        sku(f, "EQUITY_PRODUCT", other);
        var aggregateCodes = new HashSet<String>();
        var poolCodes = new HashSet<String>();
        for (int page = 1; page <= 2; page++) {
            var aggregate = aggregate(f, page, 1);
            var pool = pool(f, page, 1);
            assertThat(aggregate.getTotal()).isEqualTo(2L);
            assertThat(pool.getTotal()).isEqualTo(2L);
            assertThat(aggregate.getList()).hasSize(1);
            assertThat(pool.getList()).hasSize(1);
            aggregate.getList().forEach(spu -> spu.skus().forEach(sku -> aggregateCodes.add(sku.skuCode())));
            pool.getList().forEach(sku -> poolCodes.add(sku.skuCode()));
        }
        assertThat(aggregateCodes).containsExactlyInAnyOrder(acceptedA.getSkuCode(), acceptedB.getSkuCode());
        assertThat(poolCodes).isEqualTo(aggregateCodes);
        assertThat(aggregate(f, 3, 1).getList()).isEmpty();
        assertThat(pool(f, 3, 1).getList()).isEmpty();
    }

    @Test
    void deepestConflictIsHiddenByBothSelectionsAndRejectsCreateAndEdit() {
        Fixture f = fixture();
        scope(f, "PHYSICAL", "EQUITY_PRODUCT", root, 500L);
        scope(f, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        var sku = sku(f, "EQUITY_PRODUCT", leaf);
        String no = offers.createPublished(f.supplier().getSupplierCode(), List.of(line(sku)), 1L).getFirst();
        var original = context.getBean(SupplierOfferMapper.class).selectByNo(no);
        scope(f, "EQUITY", "EQUITY_PRODUCT", leaf, 200L);
        var unadded = sku(f, "EQUITY_PRODUCT", leaf);
        assertThat(aggregate(f, 1, 20).getTotal()).isZero();
        assertThat(pool(f, 1, 20).getTotal()).isZero();
        assertThatThrownBy(() -> offers.createPublished(f.supplier().getSupplierCode(), List.of(line(unadded)), 1L))
                .hasFieldOrPropertyWithValue("code", SUPPLIER_SCOPE_CONFLICT.getCode());
        assertThatThrownBy(() -> offers.updateCommercial(f.supplier().getSupplierCode(), no, line(sku), 1L))
                .hasFieldOrPropertyWithValue("code", SUPPLIER_SCOPE_CONFLICT.getCode());
        assertThat(context.getBean(SupplierOfferMapper.class).selectByNo(no)).isEqualTo(original);
        assertThat(offerCount(f)).isEqualTo(1L);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void invalidSecondTypeOrClassificationRollsBackFirstCrossCategoryOffer(boolean wrongType) {
        Fixture f = fixture();
        scope(f, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        var valid = sku(f, "EQUITY_PRODUCT", leaf);
        var invalid = sku(f, wrongType ? "MOVIE" : "EQUITY_PRODUCT", wrongType ? leaf : other);
        long before = pricingVersions(valid);
        assertThatThrownBy(() -> offers.createPublished(f.supplier().getSupplierCode(), List.of(line(valid), line(invalid)), 1L))
                .hasFieldOrPropertyWithValue("code", SUPPLIER_OFFER_OUT_OF_SCOPE.getCode());
        assertThat(offerCount(f)).isZero();
        assertThat(pricingVersions(valid)).isEqualTo(before);
        assertThat(aggregate(f, 1, 20).getTotal()).isEqualTo(1L);
        assertThat(pool(f, 1, 20).getTotal()).isEqualTo(1L);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void parentAndChildArchiveGuardsRemainEnforced(boolean parentArchived) {
        Fixture f = fixture();
        scope(f, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        var sku = sku(f, "EQUITY_PRODUCT", leaf);
        if (parentArchived) {
            jdbc.update("UPDATE sc_platform_spu SET status=? WHERE id=?", CatalogEntityStatus.ARCHIVED.getCode(), sku.getSpuId());
        } else {
            jdbc.update("UPDATE sc_platform_sku SET status=? WHERE id=?", CatalogEntityStatus.ARCHIVED.getCode(), sku.getId());
        }
        assertThat(aggregate(f, 1, 20).getTotal()).isZero();
        assertThat(pool(f, 1, 20).getTotal()).isZero();
        assertThatThrownBy(() -> offers.createPublished(f.supplier().getSupplierCode(), List.of(line(sku)), 1L))
                .hasFieldOrPropertyWithValue("code", SUPPLIER_OFFER_OUT_OF_SCOPE.getCode());
        assertThat(offerCount(f)).isZero();
    }

    @Test
    void noScopesReturnsEmptyButOrdinaryManagementStillListsProduct() {
        Fixture f = fixture();
        sku(f, "EQUITY_PRODUCT", leaf);
        assertThat(aggregate(f, 1, 20).getTotal()).isZero();
        assertThat(pool(f, 1, 20).getTotal()).isZero();
        var normal = products.managementPage(new ProductCatalogQueryService.ProductManagementPageQuery(
                null, f.keyword(), null, null, null, null, null, null,
                null, null, null, null, null, null, null, 1, 20, null, false));
        assertThat(normal.getTotal()).isEqualTo(1L);
    }

    /** 真实保存配置造成旧引用失效后，列表重匹配当前配置，分页前过滤且查询不写Offer。 */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void configuredOffersSurviveScopeReplacementAndKeepPaginationAndCommercialValues(boolean useParent) {
        Fixture f = fixture();
        var original = scope(f, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        var selected = productSkus(f, "EQUITY_PRODUCT", leaf, 3);
        offers.createPublished(f.supplier().getSupplierCode(), selected.stream()
                .map(SupplierSupplyScopeMatchingIntegrationTest::line).toList(), 1L);
        var before = offerRows(f);
        var versionsBefore = offerVersionRows(f);
        Category replacement = useParent ? root : leaf;
        replaceScopes(f, "MOVIE", "EQUITY_PRODUCT", replacement);
        assertThat(context.getBean(SupplierSupplyScopeMapper.class).selectById(original.getId())).isNull();
        var current = context.getBean(SupplierSupplyScopeMapper.class).selectBySupplierId(f.supplier().getId()).getFirst();
        assertThat(current.getId()).isNotEqualTo(original.getId());
        var seen = new HashSet<String>();
        for (int page = 1; page <= 3; page++) {
            var result = offers.page(f.supplier().getSupplierCode(), "MOVIE", "EQUITY_PRODUCT", replacement.code(), page, 1);
            assertThat(result.getTotal()).isEqualTo(3L);
            assertThat(result.getList()).singleElement().satisfies(row -> {
                seen.add(row.platformSkuCode());
                assertThat(row.sellableCategory()).isEqualTo("MOVIE");
                assertThat(row.productType()).isEqualTo("EQUITY_PRODUCT");
                assertThat(row.productClassification()).isEqualTo(replacement.code());
                assertThat(row.maxQuantity()).isEqualTo(100L);
                assertThat(row.status()).isEqualTo("PUBLISHED");
            });
        }
        assertThat(seen).containsExactlyInAnyOrderElementsOf(selected.stream().map(PlatformSkuDO::getSkuCode).toList());
        assertThat(offers.page(f.supplier().getSupplierCode(), null, "EQUITY_PRODUCT", null, 4, 1).getList()).isEmpty();
        assertThat(offers.page(f.supplier().getSupplierCode(), "PHYSICAL", null, null, 1, 20).getTotal()).isZero();
        assertThat(offers.page(f.supplier().getSupplierCode(), null, null, null, 1, 20).getList())
                .allSatisfy(row -> assertThat(row.productClassification()).isEqualTo(replacement.code()));
        assertThat(aggregate(f, 1, 20).getTotal()).isZero();
        assertThat(pool(f, 1, 20).getTotal()).isZero();
        assertThat(offerRows(f)).isEqualTo(before);
        assertThat(offerVersionRows(f)).isEqualTo(versionsBefore);
    }

    /** 尚未删除的旧配置也不能替代当前最具体匹配；筛选不得先裁配置再回退浅层。 */
    @Test
    void configuredOfferFiltersUseMostSpecificCurrentScopeBeforeApplyingRequestFilters() {
        Fixture f = fixture();
        scope(f, "PHYSICAL", "EQUITY_PRODUCT", root, 100L);
        var sku = sku(f, "EQUITY_PRODUCT", leaf);
        offers.createPublished(f.supplier().getSupplierCode(), List.of(line(sku)), 1L);
        scope(f, "MOVIE", "EQUITY_PRODUCT", leaf, 50L);
        var result = offers.page(f.supplier().getSupplierCode(), null, "EQUITY_PRODUCT", null, 1, 20);
        assertThat(result.getTotal()).isEqualTo(1L);
        assertThat(result.getList().getFirst().productClassification()).isEqualTo(leaf.code());
        assertThat(result.getList().getFirst().sellableCategory()).isEqualTo("MOVIE");
        assertThat(offers.page(f.supplier().getSupplierCode(), "PHYSICAL", null, root.code(), 1, 20).getTotal()).isZero();
        assertThat(offers.page(f.supplier().getSupplierCode(), "MOVIE", null, leaf.code(), 1, 20).getTotal()).isEqualTo(1L);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void configuredOffersOutsideNewTypeOrClassificationStayHiddenOnlyWhenFiltered(boolean wrongType) {
        Fixture f = fixture();
        scope(f, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        var sku = sku(f, "EQUITY_PRODUCT", leaf);
        offers.createPublished(f.supplier().getSupplierCode(), List.of(line(sku)), 1L);
        var before = offerRows(f);
        replaceScopes(f, "PHYSICAL", wrongType ? "MOVIE" : "EQUITY_PRODUCT", wrongType ? leaf : other);
        assertThat(offers.page(f.supplier().getSupplierCode(), null, "EQUITY_PRODUCT", null, 1, 20).getTotal()).isZero();
        assertThat(offers.page(f.supplier().getSupplierCode(), null, "MOVIE", null, 1, 20).getTotal()).isZero();
        assertThat(offers.page(f.supplier().getSupplierCode(), null, null, null, 1, 20).getTotal()).isEqualTo(1L);
        assertThat(offerRows(f)).isEqualTo(before);
    }

    @Test
    void configuredOffersWithNoCurrentScopeOrAmbiguityRemainInUnfilteredManagement() {
        Fixture f = fixture();
        scope(f, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        var sku = sku(f, "EQUITY_PRODUCT", leaf);
        offers.createPublished(f.supplier().getSupplierCode(), List.of(line(sku)), 1L);
        var before = offerRows(f);
        // 显式构造旧版本删除后遗留的关系，不能用当前保存入口制造历史悬空引用。
        context.getBean(SupplierSupplyScopeMapper.class).deleteBySupplierId(f.supplier().getId());
        assertThat(offers.page(f.supplier().getSupplierCode(), null, "EQUITY_PRODUCT", null, 1, 20).getTotal()).isZero();
        assertThat(offers.page(f.supplier().getSupplierCode(), null, null, null, 1, 20).getTotal()).isEqualTo(1L);
        scope(f, "PHYSICAL", "EQUITY_PRODUCT", root, 100L);
        scope(f, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        scope(f, "MOVIE", "EQUITY_PRODUCT", leaf, 100L);
        assertThat(offers.page(f.supplier().getSupplierCode(), null, "EQUITY_PRODUCT", null, 1, 20).getTotal()).isZero();
        assertThat(offers.page(f.supplier().getSupplierCode(), "PHYSICAL", null, root.code(), 1, 20).getTotal()).isZero();
        assertThat(offers.page(f.supplier().getSupplierCode(), null, null, null, 1, 20).getTotal()).isEqualTo(1L);
        assertThat(offerRows(f)).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void configuredInactiveProductsRemainManageableAfterScopeReplacement(boolean inactiveParent) {
        Fixture f = fixture();
        scope(f, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        var sku = sku(f, "EQUITY_PRODUCT", leaf);
        offers.createPublished(f.supplier().getSupplierCode(), List.of(line(sku)), 1L);
        replaceScopes(f, "PHYSICAL", "EQUITY_PRODUCT", root);
        if (inactiveParent) {
            jdbc.update("UPDATE sc_platform_spu SET status=? WHERE id=?", CatalogEntityStatus.INACTIVE.getCode(), sku.getSpuId());
        } else {
            jdbc.update("UPDATE sc_platform_sku SET status=? WHERE id=?", CatalogEntityStatus.INACTIVE.getCode(), sku.getId());
        }
        assertThat(offers.page(f.supplier().getSupplierCode(), null, "EQUITY_PRODUCT", null, 1, 20).getTotal()).isEqualTo(1L);
    }

    /** 只构造旧版本删除重建留下的历史数据；新保存语义不得用来制造这一历史夹具。 */
    private static void replaceScopes(Fixture f, String sellableCategory, String type, Category category) {
        var mapper = context.getBean(SupplierSupplyScopeMapper.class);
        mapper.deleteBySupplierId(f.supplier().getId());
        scope(f, sellableCategory, type, category, 999L);
    }

    /** 新配置仍覆盖商品也须移除原关系，不是仅在读取时隐藏。 */
    @Test
    void editingClassificationRetiresOriginalOffersEvenIfNewParentStillCoversThem() {
        Fixture f = fixture();
        var original = scope(f, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        var selected = productSkus(f, "EQUITY_PRODUCT", leaf, 3);
        var numbers = offers.createPublished(f.supplier().getSupplierCode(), selected.stream()
                .map(SupplierSupplyScopeMatchingIntegrationTest::line).toList(), 1L);
        var mapper = new ObjectMapper().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        var edited = mapper.convertValue(Map.of("id", original.getId(), "sellableCategory", "PHYSICAL",
                "productType", "EQUITY_PRODUCT", "productClassification", root.code(),
                "supplyModes", List.of("API_DIRECT"), "maxQuantity", 100L, "minQuantity", 1L),
                SupplierSupplyScopeService.ScopeLine.class);
        context.getBean(SupplierSupplyScopeService.class).replaceAll(f.supplier().getSupplierCode(), List.of(edited), 1L);
        assertThat(numbers).allSatisfy(no -> assertThat(context.getBean(SupplierOfferMapper.class)
                .selectByNo(no).getStatus()).isEqualTo(OfferStatus.RETIRED.getCode()));
        assertThat(offers.page(f.supplier().getSupplierCode(), null, null, null, 1, 20).getTotal()).isZero();
        assertThat(pool(f, 1, 20).getTotal()).isEqualTo(3L);
        assertThat(aggregate(f, 1, 20).getTotal()).isEqualTo(1L);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void editingTypeOrClassificationRetiresDanglingOffersDespiteOtherMatchingConfiguration(boolean typeChanged) {
        Fixture f = fixture();
        var stale = scope(f, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        var sku = sku(f, "EQUITY_PRODUCT", leaf);
        String no = offers.createPublished(f.supplier().getSupplierCode(), List.of(line(sku)), 1L).getFirst();
        replaceScopes(f, "PHYSICAL", "EQUITY_PRODUCT", leaf);
        var current = context.getBean(SupplierSupplyScopeMapper.class).selectBySupplierId(f.supplier().getId()).getFirst();
        var fallback = scope(f, "MOVIE", "EQUITY_PRODUCT", root, 100L);
        context.getBean(SupplierSupplyScopeService.class).replaceAll(f.supplier().getSupplierCode(), List.of(
                scopeLine(current, typeChanged ? "MOVIE" : "EQUITY_PRODUCT", typeChanged ? leaf : root),
                scopeLine(fallback, "EQUITY_PRODUCT", root)), 7L);
        var saved = context.getBean(SupplierOfferMapper.class).selectByNo(no);
        assertThat(saved.getStatus()).isEqualTo(OfferStatus.RETIRED.getCode());
        assertThat(saved.getSupplyScopeId()).isEqualTo(stale.getId());
        assertThat(saved.getUpdatedBy()).isEqualTo(7L);
        assertThat(saved.getDraftUnitPrice()).isEqualTo(9500L);
        assertThat(offers.page(f.supplier().getSupplierCode(), null, null, null, 1, 20).getTotal()).isZero();
        // 分类改父层后两条父配置会歧义，选品仍按既有规则隐藏；不为重新添加放宽准入。
        assertThat(pool(f, 1, 20).getTotal()).isEqualTo(typeChanged ? 1L : 0L);
        context.getBean(SupplierSupplyScopeService.class).replaceAll(f.supplier().getSupplierCode(), List.of(
                scopeLine(current, "EQUITY_PRODUCT", leaf), scopeLine(fallback, "EQUITY_PRODUCT", root)), 7L);
        assertThat(offers.page(f.supplier().getSupplierCode(), null, null, null, 1, 20).getTotal()).isZero();
        String newNo = offers.createPublished(f.supplier().getSupplierCode(), List.of(line(sku)), 1L).getFirst();
        assertThat(newNo).isNotEqualTo(no);
        assertThat(context.getBean(SupplierOfferMapper.class).selectByNo(newNo).getStatus()).isEqualTo(OfferStatus.PUBLISHED.getCode());
    }

    @Test
    void unchangedIdentitySurvivesRepeatedSaveAndNonMatchingEditsDoNotRetireOtherRows() {
        Fixture f = fixture();
        var original = scope(f, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        var unrelated = scope(f, "MOVIE", "MOVIE", other, 100L);
        var sku = sku(f, "EQUITY_PRODUCT", leaf);
        String no = offers.createPublished(f.supplier().getSupplierCode(), List.of(line(sku)), 1L).getFirst();
        var before = offerRows(f);
        var service = context.getBean(SupplierSupplyScopeService.class);
        var keep = new SupplierSupplyScopeService.ScopeLine(original.getId(), "MOVIE", "EQUITY_PRODUCT", leaf.code(),
                List.of("H5"), 200L, 2L);
        service.replaceAll(f.supplier().getSupplierCode(), List.of(scopeLine(unrelated, "MOVIE", root), keep), 1L);
        service.replaceAll(f.supplier().getSupplierCode(), List.of(keep, scopeLine(unrelated, "MOVIE", root)), 1L);
        assertThat(offerRows(f)).isEqualTo(before);
        assertThat(context.getBean(SupplierSupplyScopeMapper.class).selectById(original.getId()).getMaxQuantity()).isEqualTo(200L);
        assertThat(offers.page(f.supplier().getSupplierCode(), "MOVIE", "EQUITY_PRODUCT", null, 1, 20).getTotal()).isEqualTo(1L);
        service.replaceAll(f.supplier().getSupplierCode(), List.of(scopeLine(original, "MOVIE", other),
                scopeLine(unrelated, "MOVIE", root)), 1L);
        assertThat(context.getBean(SupplierOfferMapper.class).selectByNo(no).getStatus()).isEqualTo(OfferStatus.RETIRED.getCode());
    }

    @Test
    void danglingAmbiguousOldOwnershipRejectsChangeAndRollsBackEverything() {
        Fixture f = fixture();
        scope(f, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        var sku = sku(f, "EQUITY_PRODUCT", leaf);
        offers.createPublished(f.supplier().getSupplierCode(), List.of(line(sku)), 1L);
        replaceScopes(f, "PHYSICAL", "EQUITY_PRODUCT", leaf);
        var current = context.getBean(SupplierSupplyScopeMapper.class).selectBySupplierId(f.supplier().getId()).getFirst();
        var duplicate = scope(f, "MOVIE", "EQUITY_PRODUCT", leaf, 100L);
        var before = offerRows(f);
        assertThatThrownBy(() -> context.getBean(SupplierSupplyScopeService.class).replaceAll(
                f.supplier().getSupplierCode(), List.of(scopeLine(current, "EQUITY_PRODUCT", root),
                        scopeLine(duplicate, "EQUITY_PRODUCT", leaf)), 1L))
                .hasMessageContaining(SUPPLIER_SCOPE_CONFLICT.getMsg());
        assertThat(offerRows(f)).isEqualTo(before);
        assertThat(context.getBean(SupplierSupplyScopeMapper.class).selectById(current.getId()).getProductClassification()).isEqualTo(leaf.code());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void validOldReferenceWinsOverOtherMoreSpecificConfiguration(boolean delete) {
        Fixture f = fixture();
        var original = scope(f, "PHYSICAL", "EQUITY_PRODUCT", root, 100L);
        var sku = sku(f, "EQUITY_PRODUCT", leaf);
        String no = offers.createPublished(f.supplier().getSupplierCode(), List.of(line(sku)), 1L).getFirst();
        var specific = scope(f, "MOVIE", "EQUITY_PRODUCT", leaf, 100L);
        var anotherSku = sku(f, "EQUITY_PRODUCT", leaf);
        String retained = offers.createPublished(f.supplier().getSupplierCode(), List.of(line(anotherSku)), 1L).getFirst();
        var mapper = context.getBean(SupplierOfferMapper.class);
        var before = mapper.selectByNo(retained);
        var service = context.getBean(SupplierSupplyScopeService.class);
        service.replaceAll(f.supplier().getSupplierCode(), delete
                ? List.of(scopeLine(specific, "EQUITY_PRODUCT", leaf))
                : List.of(scopeLine(original, "MOVIE", root), scopeLine(specific, "EQUITY_PRODUCT", leaf)), 1L);
        assertThat(context.getBean(SupplierOfferMapper.class).selectByNo(no).getStatus()).isEqualTo(OfferStatus.RETIRED.getCode());
        assertThat(mapper.selectByNo(retained)).usingRecursiveComparison().isEqualTo(before);
        assertThat(offers.page(f.supplier().getSupplierCode(), null, null, null, 1, 20).getList())
                .extracting(SupplierCooperativeProductService.OfferListItem::offerNo).containsExactly(retained);
    }

    @Test
    void foreignScopeIdentityIsRejectedAndDoesNotAffectEitherSupplier() {
        Fixture first = fixture();
        Fixture second = fixture();
        var own = scope(first, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        var foreign = scope(second, "PHYSICAL", "EQUITY_PRODUCT", leaf, 100L);
        var sku = sku(first, "EQUITY_PRODUCT", leaf);
        offers.createPublished(first.supplier().getSupplierCode(), List.of(line(sku)), 1L);
        offers.createPublished(second.supplier().getSupplierCode(), List.of(line(sku)), 1L);
        var firstBefore = offerRows(first);
        var secondBefore = offerRows(second);
        assertThatThrownBy(() -> context.getBean(SupplierSupplyScopeService.class).replaceAll(
                first.supplier().getSupplierCode(), List.of(scopeLine(foreign, "MOVIE", root)), 1L))
                .hasMessageContaining(SUPPLIER_SCOPE_CONFLICT.getMsg());
        assertThat(offerRows(first)).isEqualTo(firstBefore);
        assertThat(offerRows(second)).isEqualTo(secondBefore);
        context.getBean(SupplierSupplyScopeService.class).replaceAll(first.supplier().getSupplierCode(),
                List.of(scopeLine(own, "MOVIE", root)), 1L);
        assertThat(offerRows(second)).isEqualTo(secondBefore);
    }

    private static SupplierSupplyScopeService.ScopeLine scopeLine(SupplierSupplyScopeDO original, String type, Category category) {
        return new SupplierSupplyScopeService.ScopeLine(original.getId(), original.getSellableCategory(), type,
                category.code(), List.of("API_DIRECT"), 100L, 1L);
    }

    private static List<Map<String, Object>> offerRows(Fixture f) {
        return jdbc.queryForList("SELECT * FROM sc_supplier_offer WHERE supplier_id=? ORDER BY id", f.supplier().getId());
    }

    private static List<Map<String, Object>> offerVersionRows(Fixture f) {
        return jdbc.queryForList("SELECT v.* FROM sc_supplier_offer_version v JOIN sc_supplier_offer o ON o.id=v.offer_id "
                + "WHERE o.supplier_id=? ORDER BY v.id", f.supplier().getId());
    }

    private static Fixture fixture() {
        int id = SEQUENCE.incrementAndGet();
        LocalDateTime now = LocalDateTime.now();
        var supplier = SupplierDO.builder().supplierCode("SPL_SCOPE_" + id).supplierName("范围供应商" + id)
                .shortName("范围").supplierType("STANDARD_SUPPLIER").status(SupplierStatus.ACTIVE.getCode())
                .version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(SupplierMapper.class).insert(supplier);
        CommercialOfferTestConfiguration.publishDirectRechargeConnector(context, supplier.getSupplierCode());
        return new Fixture(supplier, "范围组" + id + "#");
    }

    private static SupplierSupplyScopeDO scope(Fixture f, String sellableCategory, String type, Category category, long max) {
        LocalDateTime now = LocalDateTime.now();
        var scope = SupplierSupplyScopeDO.builder().supplierId(f.supplier().getId()).sellableCategory(sellableCategory)
                .productType(type).productClassification(category.code()).maxQuantity(max).minQuantity(1L)
                .version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(SupplierSupplyScopeMapper.class).insert(scope);
        return scope;
    }

    private static Category category(String name, String parent) {
        var categories = context.getBean(CategoryCommandService.class);
        String code = categories.create(new CategoryCommandService.CreateCommand(null, name, null,
                List.of("EQUITY_PRODUCT", "MOVIE"), null, parent, 0, (short) 1, CatalogEntityStatus.ACTIVE.getCode(), 1L));
        return new Category(code, categories.detail(code).getId());
    }

    private static PlatformSkuDO sku(Fixture f, String type, Category category) {
        return productSkus(f, type, category, 1).getFirst();
    }

    private static List<PlatformSkuDO> productSkus(Fixture f, String type, Category category, int count) {
        var lines = java.util.stream.IntStream.range(0, count).mapToObj(index ->
                new SaveSkuLine(null, "范围规格" + index, "DIRECT_RECHARGE", 10000L, 10000L,
                        10000L, 1L, 100L, CatalogEntityStatus.DRAFT.getCode())).toList();
        String spuCode = context.getBean(ProductCatalogCommandService.class).createProduct(new SaveSpuCommand(
                null, f.keyword() + SEQUENCE.incrementAndGet(), null, brandId, category.id(), List.of(), "EQUITY", type,
                category.code(), null, List.of(), null, null, "VIRTUAL", 1L, 100L, CatalogEntityStatus.ACTIVE.getCode(),
                lines, 1L));
        Long spuId = context.getBean(PlatformSpuMapper.class).selectByCode(spuCode).getId();
        return context.getBean(PlatformSkuMapper.class).selectList(new LambdaQueryWrapper<PlatformSkuDO>()
                .eq(PlatformSkuDO::getSpuId, spuId).orderByAsc(PlatformSkuDO::getId));
    }

    private static DraftLine line(PlatformSkuDO sku) {
        return new DraftLine(sku.getSkuCode(), "FIXED", 9500L, null, null, "API_DIRECT", null, null, "ext-" + sku.getSkuCode());
    }

    private static long offerCount(Fixture f) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_offer WHERE supplier_id=?", Long.class, f.supplier().getId());
    }

    private static long pricingVersions(PlatformSkuDO sku) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing_version WHERE platform_sku_id=?", Long.class, sku.getId());
    }

    private static com.aifuli.framework.common.pojo.PageResult<ProductCatalogQueryService.ProductManagementSpuItem> aggregate(Fixture f, int page, int size) {
        // 供应商选品覆盖未归档三态，不再以旧的已上架限定掩盖范围结果。
        // 见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#41-首次自动上架。
        return products.managementPage(new ProductCatalogQueryService.ProductManagementPageQuery(null, f.keyword(), null,
                null, null, null, null, null, null, null, null, null,
                f.supplier().getSupplierCode(), null, null, page, size, null, true));
    }

    private static com.aifuli.framework.common.pojo.PageResult<PlatformSkuQueryService.SkuListItem> pool(Fixture f, int page, int size) {
        return skus.page(new PlatformSkuQueryService.SkuPageQuery(f.keyword(), null, null, null,
                f.supplier().getSupplierCode(), null, null, page, size));
    }

    @Configuration(proxyBeanMethods = false)
    @Import({SupplyChainDataSourceConfiguration.class, UlidGenerator.class, BusinessNoGenerator.class,
            ProductCatalogCommandService.class, ProductCatalogQueryService.class, PlatformSkuQueryService.class,
            GenericBatchPricingService.class, SupplierCooperativeProductService.class,
            SupplierSupplyScopeService.class, CommercialOfferTestConfiguration.class})
    static class TestConfiguration {
        @Bean ObjectMapper objectMapper() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean TaxRateDictionaryAdapter taxRateDictionaryAdapter() {
            var adapter = mock(TaxRateDictionaryAdapter.class);
            when(adapter.requireEnabled(false, PricingTaxRateCodes.NON_TAXABLE))
                    .thenReturn(new TaxMetadata(false, PricingTaxRateCodes.NON_TAXABLE, "不征税"));
            return adapter;
        }
    }
}
