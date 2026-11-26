package com.aifuli.module.supplychain.tradecore.catalog.application;

import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.domain.SuggestedSalePriceRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.SuggestedSalePriceResolver;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierOfferEligibilityService;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogQueryService.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.MySQLContainer;
import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.*;

/** 真实MySQL目录集合、稳定SKU分页与当前商品投影；设计见2026-11-09详细设计§4.2/§5。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RoutingProductOptionsIntegrationTest {
    final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain").withUsername("supply_chain").withPassword("supply_chain");
    ConfigurableApplicationContext context;
    JdbcTemplate jdbc;
    ProductCatalogQueryService service;
    SupplierOfferEligibilityService eligibility;

    @BeforeAll
    void start() {
        mysql.start();
        context = new SpringApplicationBuilder(Config.class).web(WebApplicationType.NONE).properties(Map.of(
                "aifuli.supply-chain.enabled", true,
                "aifuli.supply-chain.datasource.url", mysql.getJdbcUrl(),
                "aifuli.supply-chain.datasource.username", mysql.getUsername(),
                "aifuli.supply-chain.datasource.password", mysql.getPassword(),
                "aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver")).run();
        jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
        eligibility = mock(SupplierOfferEligibilityService.class);
        when(eligibility.resolveMinimumSupplyPrices(any(), any())).thenReturn(Map.of());
        service = new ProductCatalogQueryService(context.getBean(PlatformSpuMapper.class),
                context.getBean(PlatformSkuMapper.class), context.getBean(BrandMapper.class),
                context.getBean(ProductCategoryMapper.class), context.getBean(ProductTypeMapper.class),
                mock(SupplierOfferMapper.class), mock(SupplierOfferVersionMapper.class), mock(SupplierMapper.class),
                mock(ProductTypeValidationService.class), mock(ProductSellabilityService.class),
                context.getBean(BuyerMapper.class), context.getBean(BuyerProductMapper.class),
                context.getBean(SupplyChainDatabaseClock.class), eligibility,
                mock(SupplierSupplyScopeMapper.class), mock(ProductCategoryCoverageService.class));
        ReflectionTestUtils.setField(service, "buyerProjectMapper", context.getBean(BuyerProjectMapper.class));
        ReflectionTestUtils.setField(service, "suggestedSalePriceResolver", new SuggestedSalePriceResolver(
                eligibility, context.getBean(SkuSuggestedPriceStateMapper.class)));
    }

    @AfterAll
    void stop() {
        if (context != null) context.close();
        mysql.stop();
    }

    @BeforeEach
    void seed() {
        for (String table : List.of("sc_project_listing", "sc_buyer_product", "sc_buyer_project", "sc_buyer",
                "sc_platform_sku", "sc_platform_spu", "sc_brand", "sc_product_category", "sc_product_type")) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("INSERT INTO sc_product_type(type_code,type_name,status,created_at,updated_at) VALUES('VOUCHER','券类型',20,NOW(),NOW()),('RECHARGE','直充类型',10,NOW(),NOW())");
        jdbc.update("INSERT INTO sc_brand(id,brand_code,brand_name,status,created_at,updated_at) VALUES(1,'BRAND','品牌',10,NOW(),NOW())");
        jdbc.update("INSERT INTO sc_product_category(id,category_code,category_name,category_level,status,created_at,updated_at) VALUES(1,'CATEGORY','主分类',1,10,NOW(),NOW())");
        jdbc.update("INSERT INTO sc_platform_spu(id,spu_code,spu_name,brand_id,primary_category_id,product_type,status,created_at,updated_at) VALUES(1,'SPU_A','共同名称',1,1,'VOUCHER',20,NOW(),NOW()),(2,'SPU_B','另一商品',1,1,'RECHARGE',10,NOW(),NOW()),(3,'SPU_ARCH','归档',1,1,'VOUCHER',90,NOW(),NOW())");
        for (int i = 1; i <= 8; i++) {
            int status = switch (i) { case 4 -> 0; case 5 -> 20; case 6 -> 90; default -> 10; };
            int spuId = i == 3 ? 2 : i == 7 ? 3 : i == 8 ? 999 : 1;
            jdbc.update("INSERT INTO sc_platform_sku(id,sku_code,sku_name,spu_id,fulfillment_type,face_value,currency,result_schema_code,result_schema_version,status,market_price,suggested_sale_price,suggested_sale_price_rule_json,sku_inventory,created_at,updated_at) VALUES(?,?,?,?, 'DIRECT_RECHARGE',10000,'CNY','DIRECT_RECHARGE_RESULT',1,?,10000,1234,JSON_OBJECT('mode','FIXED','fixedPriceCents',1234),0,NOW(),NOW())",
                    i, "SKU_" + i, "单品" + i, spuId, status);
        }
        jdbc.update("INSERT INTO sc_buyer(id,buyer_code,buyer_name,short_name,buyer_type,status,created_at,updated_at) VALUES(1,'A','甲','甲','SAAS_MALL',10,NOW(),NOW()),(2,'B','乙','乙','SAAS_MALL',10,NOW(),NOW()),(3,'EMPTY','空','空','SAAS_MALL',10,NOW(),NOW()),(4,'OFF','停','停','SAAS_MALL',20,NOW(),NOW())");
        jdbc.update("INSERT INTO sc_buyer_project(id,project_code,project_name,buyer_id,catalog_mode,status,created_at,updated_at) VALUES(1,'P','项目',1,'INDEPENDENT',20,NOW(),NOW()),(2,'P2','重复项目',1,'INDEPENDENT',10,NOW(),NOW()),(3,'EMPTY_P','空项目',2,'INDEPENDENT',10,NOW(),NOW())");
        jdbc.update("INSERT INTO sc_buyer_product(id,buyer_product_code,buyer_id,platform_sku_id,status,created_at,updated_at) VALUES(1,'A1',1,1,10,NOW(),NOW()),(2,'A2',1,2,10,NOW(),NOW()),(3,'B2',2,2,10,NOW(),NOW()),(4,'B3',2,3,10,NOW(),NOW()),(5,'REMOVED',1,3,90,NOW(),NOW())");
        jdbc.update("INSERT INTO sc_project_listing(listing_code,project_id,buyer_product_id,status,created_at,updated_at) VALUES('P_SKU2',1,2,10,NOW(),NOW()),('P2_SKU2',2,2,10,NOW(),NOW()),('REMOVED',1,1,90,NOW(),NOW()),('INVALID_OWNER',1,4,10,NOW(),NOW())");
    }

    @Test
    void asymmetricUnionIntersectionAndEmptyCatalogs() {
        assertCodes(query(List.of(" A ", "A", " B "), List.of(), List.of(), null, 1, 20), "SKU_1", "SKU_2", "SKU_3");
        assertCodes(query(List.of("A", "B"), List.of(" P ", "P"), List.of(), null, 1, 20), "SKU_2");
        assertCodes(query(List.of(), List.of("P", "P2"), List.of(), null, 1, 20), "SKU_2");
        assertCodes(query(List.of("EMPTY"), List.of(), List.of(), null, 1, 20));
        assertCodes(query(List.of(), List.of("EMPTY_P"), List.of(), null, 1, 20));
        assertCodes(query(List.of("A"), List.of(), List.of("RECHARGE"), null, 1, 20));
        assertCodes(query(List.of("B"), List.of(), List.of("RECHARGE"), null, 1, 20), "SKU_3");
    }

    @Test
    void stableSkuPaginationKeywordAndCandidateStatuses() {
        var defaults = service.routingProductOptions(new RoutingProductQuery(null, null, null, null, null, null));
        assertThat(defaults.getTotal()).isEqualTo(3);
        assertThat(defaults.getList()).extracting(RoutingProductView::skuCode).containsExactly("SKU_1", "SKU_2", "SKU_3");
        assertCodes(query(List.of(), List.of(), List.of(), null, 1, 20), "SKU_1", "SKU_2", "SKU_3");
        var first = service.routingProductOptions(query(List.of(), List.of(), List.of(), null, 1, 1));
        var second = service.routingProductOptions(query(List.of(), List.of(), List.of(), null, 2, 1));
        assertThat(first.getTotal()).isEqualTo(3);
        assertThat(first.getList()).extracting(RoutingProductView::skuCode).containsExactly("SKU_1");
        assertThat(second.getList()).extracting(RoutingProductView::skuCode).containsExactly("SKU_2");
        var beyond = service.routingProductOptions(query(List.of(), List.of(), List.of(), null, 4, 1));
        assertThat(beyond.getList()).isEmpty();
        assertThat(beyond.getTotal()).isEqualTo(3);
        assertCodes(query(List.of(), List.of(), List.of(), " 共同名称 ", 1, 20), "SKU_1", "SKU_2");
        assertCodes(query(List.of(), List.of(), List.of(), "SKU_2", 1, 20), "SKU_2");
        assertCodes(query(List.of(), List.of(), List.of(), "单品3", 1, 20), "SKU_3");
        assertCodes(query(List.of(), List.of(), List.of(), "SPU_B", 1, 20), "SKU_3");
    }

    @Test
    void existingRowsPreserveStateMissingIdentityAndCurrentSuggestedPrice() throws Exception {
        PlatformSkuMapper skus = context.getBean(PlatformSkuMapper.class);
        PlatformSkuDO dynamic = skus.selectById(2L);
        dynamic.setSuggestedSalePriceRuleJson(new SuggestedSalePriceRule(SuggestedSalePriceRule.Mode.CUSTOM,
                SuggestedSalePriceRule.Base.SUPPLY_PRICE, new BigDecimal("110"),
                SuggestedSalePriceRule.Operator.ADD, BigDecimal.ONE, null, 88888L));
        skus.updateById(dynamic);
        List<String> codes = List.of("SKU_5", "MISSING", "SKU_6", "SKU_4", "SKU_7", "SKU_8", "SKU_1", "SKU_2");
        var rows = service.routingProducts(codes);
        assertThat(rows).extracting(RoutingProductView::skuCode).containsExactlyElementsOf(codes);
        assertThat(rows).extracting(RoutingProductView::unavailableReason).containsExactly(
                RoutingProductUnavailableReason.SKU_INACTIVE, RoutingProductUnavailableReason.SKU_MISSING,
                RoutingProductUnavailableReason.SKU_ARCHIVED, RoutingProductUnavailableReason.SKU_DRAFT,
                RoutingProductUnavailableReason.SPU_UNAVAILABLE, RoutingProductUnavailableReason.SPU_UNAVAILABLE, null, null);
        assertThat(rows.get(1).totalInventory()).isNull();
        assertThat(rows.get(1).status()).isNull();
        assertThat(rows.get(5).spuCode()).isNull();
        assertThat(rows.get(6).totalInventory()).isZero();
        assertThat(rows.get(6).productTypeName()).isEqualTo("券类型");
        assertThat(rows.get(6).brandName()).isEqualTo("品牌");
        assertThat(rows.get(6).primaryCategoryName()).isEqualTo("主分类");
        assertThat(rows.get(6).suggestedSalePrice()).isEqualTo(1234);
        assertThat(rows.get(7).suggestedSalePrice()).isNull();
        assertThat(rows.get(7).suggestedSalePriceStatus()).isEqualTo("DEPENDENCY_MISSING");
        assertThat(rows.get(7).suggestedSalePriceRule().basePriceSnapshotCents()).isNull();
        var json = new ObjectMapper().readTree(new ObjectMapper().writeValueAsString(rows.getFirst()));
        assertThat(json.get("status").isTextual()).isTrue();
        assertThat(json.get("status").asText()).isEqualTo("20");
        assertThat(service.routingProductOptions(query(List.of(), List.of(), List.of(), null, 1, 20)).getTotal()).isEqualTo(3);
    }

    @Test
    void validationRetainsInactiveOnlyFromTrustedSameRulePredecessor() {
        var all = query(List.of(), List.of(), List.of(), null, 1, 1);
        assertThatCode(() -> service.validateRoutingProducts(List.of("SKU_5"), List.of("SKU_5"), all))
                .doesNotThrowAnyException();
        // 从规则A复制到规则B时，B的可信前驱不包含该SKU，不能获得下架保留资格。
        assertInvalid("SKU_5", List.of("SKU_1"), all, "SKU_INACTIVE");
        for (String code : List.of("SKU_4", "SKU_6", "SKU_7", "SKU_8", "MISSING")) {
            assertInvalid(code, List.of(code), all, code.equals("SKU_4") ? "SKU_DRAFT"
                    : code.equals("SKU_6") ? "SKU_ARCHIVED"
                    : code.equals("MISSING") ? "SKU_MISSING" : "SPU_UNAVAILABLE");
        }
    }

    @Test
    void validationUsesCurrentCatalogIntersectionEvenForRetainedProducts() {
        var scoped = query(List.of("A", "B"), List.of("P", "P2"), List.of("VOUCHER"), null, 1, 1);
        assertThatCode(() -> service.validateRoutingProducts(List.of("SKU_2"), List.of(), scoped))
                .doesNotThrowAnyException();
        assertInvalid("SKU_1", List.of("SKU_1"), scoped, "CATALOG_MISMATCH");
        assertInvalid("SKU_3", List.of(), query(List.of("B"), List.of(), List.of("VOUCHER"), null, 1, 1),
                "CATALOG_MISMATCH");
        jdbc.update("UPDATE sc_platform_sku SET status=20 WHERE sku_code='SKU_2'");
        assertThatCode(() -> service.validateRoutingProducts(List.of("SKU_2"), List.of("SKU_2"), scoped))
                .doesNotThrowAnyException();
        jdbc.update("UPDATE sc_buyer_product SET status=90 WHERE id=2");
        assertInvalid("SKU_2", List.of("SKU_2"), scoped, "CATALOG_MISMATCH");
        assertInvalid("SKU_1", List.of(), query(List.of("EMPTY"), List.of(), List.of(), null, 1, 1),
                "CATALOG_MISMATCH");
        assertInvalid("SKU_1", List.of(), query(List.of(), List.of("EMPTY_P"), List.of(), null, 1, 1),
                "CATALOG_MISMATCH");
    }

    @Test
    void validationChecksWholeBatchBeyondCandidateFirstPageWithoutPriceOrStockRequirements() {
        for (int i = 10; i < 40; i++) {
            jdbc.update("INSERT INTO sc_platform_sku(id,sku_code,sku_name,spu_id,fulfillment_type,face_value,currency,result_schema_code,result_schema_version,status,suggested_sale_price_rule_json,sku_inventory,created_at,updated_at) VALUES(?,?,?,1,'DIRECT_RECHARGE',10000,'CNY','DIRECT_RECHARGE_RESULT',1,10,JSON_OBJECT('mode','CUSTOM','base','SUPPLY_PRICE','percentage',100,'operator','ADD','operand',0),0,NOW(),NOW())",
                    i, "SKU_" + i, "批量商品" + i);
        }
        List<String> codes = java.util.stream.IntStream.range(10, 40).mapToObj(i -> "SKU_" + i).toList();
        assertThat(service.routingProducts(List.of("SKU_39")).getFirst().suggestedSalePrice()).isNull();
        assertThatCode(() -> service.validateRoutingProducts(codes, List.of(),
                query(List.of(), List.of(), List.of("VOUCHER"), null, 1, 1))).doesNotThrowAnyException();
        List<String> withMissing = new ArrayList<>(codes);
        withMissing.add("MISSING");
        assertThatThrownBy(() -> service.validateRoutingProducts(withMissing, List.of(),
                query(List.of(), List.of(), List.of(), null, 1, 1)))
                .hasMessageContaining("MISSING");
    }

    void assertInvalid(String code, List<String> retained, RoutingProductQuery query, String reason) {
        assertThatThrownBy(() -> service.validateRoutingProducts(List.of(code), retained, query))
                .isInstanceOfSatisfying(com.aifuli.framework.common.exception.ServiceException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ROUTING_RULE_PRODUCT_INVALID.getCode()))
                .hasMessageContaining(code).hasMessageContaining(reason);
    }

    @Test
    void invalidReferencesFailExplicitly() {
        assertError(query(List.of("NO"), List.of(), List.of(), null, 1, 20), BUYER_NOT_FOUND.getCode());
        assertError(query(List.of("OFF"), List.of(), List.of(), null, 1, 20), BUYER_DISABLED.getCode());
        assertError(query(List.of(), List.of("NO"), List.of(), null, 1, 20), PROJECT_NOT_FOUND.getCode());
        assertError(query(List.of(), List.of(), List.of("NO"), null, 1, 20), PRODUCT_TYPE_NOT_FOUND.getCode());
        assertError(query(List.of("B"), List.of("P"), List.of(), null, 1, 20), ROUTING_RULE_PROJECT_BUYER_MISMATCH.getCode());
    }

    void assertError(RoutingProductQuery query, int code) {
        assertThatThrownBy(() -> service.routingProductOptions(query))
                .isInstanceOfSatisfying(com.aifuli.framework.common.exception.ServiceException.class,
                        error -> assertThat(error.getCode()).isEqualTo(code));
    }

    void assertCodes(RoutingProductQuery query, String... codes) {
        var page = service.routingProductOptions(query);
        assertThat(page.getList()).extracting(RoutingProductView::skuCode).containsExactly(codes);
        assertThat(page.getTotal()).isEqualTo(codes.length);
    }

    RoutingProductQuery query(List<String> buyers, List<String> projects, List<String> types,
                              String keyword, int pageNo, int pageSize) {
        return new RoutingProductQuery(buyers, projects, types, keyword, pageNo, pageSize);
    }

    @Configuration(proxyBeanMethods = false)
    @Import(SupplyChainDataSourceConfiguration.class)
    static class Config { }
}
