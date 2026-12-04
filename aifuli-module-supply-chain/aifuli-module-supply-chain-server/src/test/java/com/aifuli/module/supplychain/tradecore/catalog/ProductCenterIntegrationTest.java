package com.aifuli.module.supplychain.tradecore.catalog;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.UlidGenerator;
import com.aifuli.module.supplychain.testsupport.ProductCenterTestConfiguration;
import com.aifuli.module.supplychain.tradecore.account.domain.Money;
import com.aifuli.module.supplychain.tradecore.catalog.application.BrandAdminService;
import com.aifuli.module.supplychain.tradecore.catalog.application.CategoryCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.CategoryQueryService;
import com.aifuli.module.supplychain.tradecore.catalog.application.PlatformSkuQueryService;
import com.aifuli.module.supplychain.tradecore.catalog.application.PlatformSkuQueryService.SkuPageQuery;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService.SaveSkuLine;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService.SaveSpuCommand;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogQueryService;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSettlementPriceDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSettlementPriceVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuPricingDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuPricingVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BrandMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSettlementPriceMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSettlementPriceVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuPricingMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuPricingVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.catalog.domain.BuyerListingStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProductStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.ProjectListingStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProjectStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplierStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus;
import com.aifuli.module.supplychain.interfaceapi.admin.ProductAdminController;
import com.aifuli.framework.web.core.handler.GlobalExceptionHandler;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import com.aifuli.module.supplychain.tradecore.catalog.domain.SuggestedSalePriceRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.PricingStatus;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.PricingConfig;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.TaxMetadata;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericBatchPricingService;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.PricingTaxRateCodes;
import com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.testcontainers.containers.MySQLContainer;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.*;

/**
 * 商品中心核心链路真实 MySQL 回归。
 * 设计见 {@code docs/superpowers/specs/2026-09-11-supply-chain-product-center-design.md#6-测试策略}。
 */
class ProductCenterIntegrationTest {

    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain")
            .withUsername("supply_chain")
            .withPassword("supply_chain");

    private static final String EXTERNAL_JDBC_URL = System.getProperty("supply-chain.test.jdbc-url");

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

    /**
     * 同 SPU 的合作关系按 SKU 隔离：暂停 Offer 仍展示，非正常供应商和退役 Offer 不展示。
     * HTTP 响应必须包含供应商数组，不能仅靠前端类型声明；夹具在独占 MySQL 事务中回滚。
     * 设计见 docs/superpowers/specs/2026-09-11-supply-chain-product-center-design.md §4.1.2。
     */
    @Test
    void detailReturnsOnlyNormalCooperativeSuppliersPerSku() throws Exception {
        try (ConfigurableApplicationContext context = applicationContext()) {
            var manager = context.getBean("supplyChainTransactionManager",
                    org.springframework.transaction.PlatformTransactionManager.class);
            var definition = new org.springframework.transaction.support.DefaultTransactionDefinition();
            definition.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
            var transaction = manager.getTransaction(definition);
            try {
                JdbcTemplate jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
                jdbc.update("""
                        INSERT INTO sc_platform_spu(id,spu_code,spu_name,brand_id,primary_category_id,
                            sellable_category,product_type,product_classification,status,created_at,updated_at)
                        VALUES(9301,'SPU_DETAIL_SUPPLIERS','详情供应商回归',1,1,'EQUITY','EQUITY_PRODUCT','VIRTUAL_CARD',?,NOW(3),NOW(3)),
                              (9302,'SPU_DETAIL_EMPTY','无规格详情回归',1,1,'EQUITY','EQUITY_PRODUCT','VIRTUAL_CARD',?,NOW(3),NOW(3))
                        """, CatalogEntityStatus.ACTIVE.getCode(), CatalogEntityStatus.ACTIVE.getCode());
                jdbc.update("""
                        INSERT INTO sc_platform_sku(id,sku_code,spu_id,sku_name,fulfillment_type,face_value,
                            market_price,suggested_sale_price,currency,target_schema_code,target_schema_version,
                            result_schema_code,result_schema_version,status,created_at,updated_at,suggested_sale_price_rule_json)
                        VALUES(9301,'SKU_DETAIL_A',9301,'规格甲','VOUCHER_CODE',10000,10000,10000,'CNY',
                            'VOUCHER_DELIVERY_TARGET',1,'VOUCHER_CODE_RESULT',1,?,NOW(3),NOW(3),'{"mode":"EQUAL_MARKET_PRICE"}'),
                              (9302,'SKU_DETAIL_B',9301,'规格乙','VOUCHER_CODE',10000,10000,10000,'CNY',
                            'VOUCHER_DELIVERY_TARGET',1,'VOUCHER_CODE_RESULT',1,?,NOW(3),NOW(3),'{"mode":"EQUAL_MARKET_PRICE"}'),
                              (9303,'SKU_DETAIL_EMPTY',9301,'无合作规格','VOUCHER_CODE',10000,10000,10000,'CNY',
                            'VOUCHER_DELIVERY_TARGET',1,'VOUCHER_CODE_RESULT',1,?,NOW(3),NOW(3),'{"mode":"EQUAL_MARKET_PRICE"}')
                        """, CatalogEntityStatus.ACTIVE.getCode(), CatalogEntityStatus.ACTIVE.getCode(),
                        CatalogEntityStatus.DRAFT.getCode());
                jdbc.update("""
                        INSERT INTO sc_supplier(id,supplier_code,supplier_name,short_name,supplier_type,status,created_at,updated_at)
                        VALUES(9301,'SUP_DETAIL_A','正常甲','正常甲','STANDARD_SUPPLIER',?,NOW(3),NOW(3)),
                              (9302,'SUP_DETAIL_B','正常乙','正常乙','STANDARD_SUPPLIER',?,NOW(3),NOW(3)),
                              (9303,'SUP_DETAIL_RETIRED','仅退役合作','仅退役合作','STANDARD_SUPPLIER',?,NOW(3),NOW(3)),
                              (9304,'SUP_DETAIL_PAUSED','暂停供应商','暂停供应商','STANDARD_SUPPLIER',?,NOW(3),NOW(3)),
                              (9305,'SUP_DETAIL_BLACK','黑名单供应商','黑名单供应商','STANDARD_SUPPLIER',?,NOW(3),NOW(3)),
                              (9306,'SUP_DETAIL_ARCHIVED','归档供应商','归档供应商','STANDARD_SUPPLIER',?,NOW(3),NOW(3))
                        """, SupplierStatus.ACTIVE.getCode(), SupplierStatus.ACTIVE.getCode(), SupplierStatus.ACTIVE.getCode(),
                        SupplierStatus.SUSPENDED.getCode(), SupplierStatus.BLACKLIST.getCode(), SupplierStatus.ARCHIVED.getCode());
                jdbc.update("""
                        INSERT INTO sc_supplier_offer(id,offer_no,offer_code,supplier_id,platform_sku_id,status,created_at,updated_at)
                        VALUES(9301,'OFR_DETAIL_A','OFR_DETAIL_A',9301,9301,?,NOW(3),NOW(3)),
                              (9302,'OFR_DETAIL_B','OFR_DETAIL_B',9302,9301,?,NOW(3),NOW(3)),
                              (9303,'OFR_DETAIL_RETIRED','OFR_DETAIL_RETIRED',9303,9301,?,NOW(3),NOW(3)),
                              (9304,'OFR_DETAIL_PAUSED','OFR_DETAIL_PAUSED',9304,9301,?,NOW(3),NOW(3)),
                              (9305,'OFR_DETAIL_BLACK','OFR_DETAIL_BLACK',9305,9301,?,NOW(3),NOW(3)),
                              (9306,'OFR_DETAIL_ARCHIVED','OFR_DETAIL_ARCHIVED',9306,9301,?,NOW(3),NOW(3)),
                              (9307,'OFR_DETAIL_OTHER_SKU','OFR_DETAIL_OTHER_SKU',9302,9302,?,NOW(3),NOW(3))
                        """, OfferStatus.PUBLISHED.getCode(), OfferStatus.SUSPENDED.getCode(), OfferStatus.RETIRED.getCode(),
                        OfferStatus.PUBLISHED.getCode(), OfferStatus.PUBLISHED.getCode(), OfferStatus.PUBLISHED.getCode(),
                        OfferStatus.PUBLISHED.getCode());
                // 正常甲是唯一有效成本；更低的暂停/退役/非正常供给不能改变最低有效供货价。
                jdbc.update("""
                        UPDATE sc_supplier_offer SET commercial_revision=1,price_mode='FIXED',
                            draft_unit_price=CASE WHEN id=9301 THEN 8700 ELSE 100 END,
                            external_sku_code=offer_code,offer_supply_mode='API_DIRECT',draft_min_quantity=1,draft_max_quantity=10
                        WHERE id IN (9301,9302,9303,9304,9305,9306)
                        """);

                ProductCatalogQueryService queries = context.getBean(ProductCatalogQueryService.class);
                MockMvc mvc = MockMvcBuilders.standaloneSetup(new ProductAdminController(queries,
                        context.getBean(ProductCatalogCommandService.class), null)).build();
                ObjectMapper json = context.getBean(ObjectMapper.class);
                JsonNode detail = json.readTree(mvc.perform(MockMvcRequestBuilders.get(
                                "/supply-chain/products/spus/SPU_DETAIL_SUPPLIERS"))
                        .andExpect(MockMvcResultMatchers.status().isOk())
                        .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(0))
                        .andReturn().getResponse().getContentAsString()).get("data");
                JsonNode expectedA = json.readTree("""
                        [{"supplierCode":"SUP_DETAIL_A","supplierName":"正常甲"},
                         {"supplierCode":"SUP_DETAIL_B","supplierName":"正常乙"}]
                        """);
                JsonNode expectedB = json.readTree("""
                        [{"supplierCode":"SUP_DETAIL_B","supplierName":"正常乙"}]
                        """);
                assertThat(detail.get("skus")).hasSize(3);
                assertThat(detail.get("skus").get(0).get("suppliers"))
                        .as("详情必须返回正常合作供应商，包括暂停但未退役的 Offer")
                        .isNotNull();
                for (JsonNode sku : detail.get("skus")) {
                    String code = sku.get("skuCode").asText();
                    JsonNode expected = switch (code) {
                        case "SKU_DETAIL_A" -> expectedA;
                        case "SKU_DETAIL_B" -> expectedB;
                        default -> json.createArrayNode();
                    };
                    assertThat(sku.get("suppliers").isArray()).isTrue();
                    assertThat(sku.get("suppliers")).containsExactlyInAnyOrderElementsOf(expected);
                    if (code.equals("SKU_DETAIL_A")) {
                        assertThat(sku.get("supplyPrice").asLong()).isEqualTo(8700L);
                    } else {
                        assertThat(sku.get("supplyPrice").isNull()).isTrue();
                    }
                }
                JsonNode page = json.readTree(mvc.perform(MockMvcRequestBuilders.get(
                                "/supply-chain/products/management-page").param("keyword", "SPU_DETAIL_SUPPLIERS"))
                        .andExpect(MockMvcResultMatchers.status().isOk())
                        .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(0))
                        .andReturn().getResponse().getContentAsString()).get("data");
                assertThat(page.get("total").asInt()).isEqualTo(1);
                assertThat(page.get("list").get(0).get("skus")).hasSize(3);
                for (int i = 0; i < 3; i++) {
                    assertThat(page.get("list").get(0).get("skus").get(i).get("suppliers"))
                            .containsExactlyInAnyOrderElementsOf(detail.get("skus").get(i).get("suppliers"));
                    assertThat(page.get("list").get(0).get("skus").get(i).get("supplyPrice"))
                            .isEqualTo(detail.get("skus").get(i).get("supplyPrice"));
                }
                mvc.perform(MockMvcRequestBuilders.get("/supply-chain/products/spus/SPU_DETAIL_EMPTY"))
                        .andExpect(MockMvcResultMatchers.status().isOk())
                        .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(0))
                        .andExpect(MockMvcResultMatchers.jsonPath("$.data.skus").isEmpty());
            } finally {
                manager.rollback(transaction);
            }
        }
    }

    /**
     * 编码与主键、更新时间反序：SPU 分页不能截断嵌套 SKU，SKU 也必须按编码而非主键排列。
     * 夹具事务回滚，不占用其它商品中心用例的编号和主数据。
     * 设计见 docs/superpowers/specs/2026-09-11-supply-chain-product-center-design.md#419-管理端商品列表聚合查询get-supply-chainproductsmanagement-page。
     */
    @Test
    void managementPageSortsSpuAndSkuCodesBeforeSpuPagination() {
        try (ConfigurableApplicationContext context = applicationContext()) {
            var transaction = new org.springframework.transaction.support.TransactionTemplate(
                    context.getBean("supplyChainTransactionManager", org.springframework.transaction.PlatformTransactionManager.class));
            transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
            transaction.executeWithoutResult(status -> {
                status.setRollbackOnly();
                JdbcTemplate jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
                jdbc.update("""
                        INSERT INTO sc_platform_spu(id,spu_code,spu_name,brand_id,primary_category_id,
                            sellable_category,product_type,product_classification,status,created_at,updated_at)
                        VALUES(9101,'SPU_SORT_020','目录排序乙',1,1,'EQUITY','EQUITY_PRODUCT','VIRTUAL_CARD',?,NOW(3),NOW(3)),
                              (9102,'SPU_SORT_010','目录排序甲',1,1,'EQUITY','EQUITY_PRODUCT','VIRTUAL_CARD',?,NOW(3),'2026-01-01')
                        """, CatalogEntityStatus.ACTIVE.getCode(), CatalogEntityStatus.ACTIVE.getCode());
                jdbc.update("""
                        INSERT INTO sc_platform_sku(id,sku_code,spu_id,sku_name,fulfillment_type,face_value,
                            market_price,suggested_sale_price,currency,target_schema_code,target_schema_version,
                            result_schema_code,result_schema_version,status,created_at,updated_at,suggested_sale_price_rule_json)
                        VALUES(9101,'Z_SORT_002',9102,'目录排序甲二','VOUCHER_CODE',10000,10000,10000,'CNY',
                            'VOUCHER_DELIVERY_TARGET',1,'VOUCHER_CODE_RESULT',1,?,NOW(3),NOW(3),'{"mode":"EQUAL_MARKET_PRICE"}'),
                              (9102,'A_SORT_001',9101,'目录排序乙一','VOUCHER_CODE',10000,10000,10000,'CNY',
                            'VOUCHER_DELIVERY_TARGET',1,'VOUCHER_CODE_RESULT',1,?,NOW(3),NOW(3),'{"mode":"EQUAL_MARKET_PRICE"}'),
                              (9103,'Z_SORT_001',9102,'目录排序甲一','VOUCHER_CODE',10000,10000,10000,'CNY',
                            'VOUCHER_DELIVERY_TARGET',1,'VOUCHER_CODE_RESULT',1,?,NOW(3),NOW(3),'{"mode":"EQUAL_MARKET_PRICE"}')
                        """, CatalogEntityStatus.ACTIVE.getCode(), CatalogEntityStatus.ACTIVE.getCode(),
                        CatalogEntityStatus.DRAFT.getCode());
                var queries = context.getBean(ProductCatalogQueryService.class);
                var first = queries.managementPage(new ProductCatalogQueryService.ProductManagementPageQuery(
                        null, "目录排序", null, null, null, null, null, null,
                        null, null, null, null, null, null, null, 1, 1, null, null));
                assertThat(first.getTotal()).isEqualTo(2);
                assertThat(first.getList()).extracting(ProductCatalogQueryService.ProductManagementSpuItem::spuCode)
                        .containsExactly("SPU_SORT_010");
                assertThat(first.getList().getFirst().skus())
                        .extracting(ProductCatalogQueryService.ProductManagementSkuItem::skuCode)
                        .containsExactly("Z_SORT_001", "Z_SORT_002");
                var second = queries.managementPage(new ProductCatalogQueryService.ProductManagementPageQuery(
                        null, "目录排序", List.of("EQUITY_PRODUCT"), null, null, null, null, null,
                        null, null, null, null, null, null, null, 2, 1, null, null));
                assertThat(second.getTotal()).isEqualTo(2);
                assertThat(second.getList()).extracting(ProductCatalogQueryService.ProductManagementSpuItem::spuCode)
                        .containsExactly("SPU_SORT_020");
                var all = queries.managementPage(new ProductCatalogQueryService.ProductManagementPageQuery(
                        null, "目录排序", null, null, null, null, null, null,
                        null, null, null, null, null, null, null, 1, -1, null, null));
                assertThat(all.getTotal()).isEqualTo(2);
                assertThat(all.getList()).flatExtracting(ProductCatalogQueryService.ProductManagementSpuItem::skus)
                        .extracting(ProductCatalogQueryService.ProductManagementSkuItem::skuCode)
                        .containsExactly("Z_SORT_001", "Z_SORT_002", "A_SORT_001");
                jdbc.update("UPDATE sc_platform_spu SET updated_at='2099-01-01' WHERE id=9101");
                var filtered = queries.managementPage(new ProductCatalogQueryService.ProductManagementPageQuery(
                        null, "目录排序", null, null, null, CatalogEntityStatus.ACTIVE.getCode(), null, null,
                        null, null, null, null, null, null, null, 1, 20, null, null));
                assertThat(filtered.getTotal()).isEqualTo(2);
                assertThat(filtered.getList()).flatExtracting(ProductCatalogQueryService.ProductManagementSpuItem::skus)
                        .extracting(ProductCatalogQueryService.ProductManagementSkuItem::skuCode)
                        .containsExactly("Z_SORT_002", "A_SORT_001");
                var empty = queries.managementPage(new ProductCatalogQueryService.ProductManagementPageQuery(
                        null, "目录排序", null, null, null, null, null, null,
                        null, null, null, null, null, null, null, 3, 1, null, null));
                assertThat(empty.getTotal()).isEqualTo(2);
                assertThat(empty.getList()).isEmpty();
            });
        }
    }

    @Test
    void persistsCompositeProductAndReadsStableManagementProjections() throws Exception {
        try (ConfigurableApplicationContext context = applicationContext()) {
            BrandAdminService brandService = context.getBean(BrandAdminService.class);
            CategoryCommandService categoryService = context.getBean(CategoryCommandService.class);
            CategoryQueryService categoryQueryService = context.getBean(CategoryQueryService.class);
            ProductCatalogCommandService commandService = context.getBean(ProductCatalogCommandService.class);
            ProductCatalogQueryService queryService = context.getBean(ProductCatalogQueryService.class);
            PlatformSkuQueryService platformSkuQueryService = context.getBean(PlatformSkuQueryService.class);
            BrandMapper brandMapper = context.getBean(BrandMapper.class);
            PlatformSkuMapper skuMapper = context.getBean(PlatformSkuMapper.class);
            PlatformSkuPricingMapper platformPricingMapper = context.getBean(PlatformSkuPricingMapper.class);
            PlatformSkuPricingVersionMapper platformPricingVersionMapper =
                    context.getBean(PlatformSkuPricingVersionMapper.class);
            PlatformSettlementPriceMapper priceMapper = context.getBean(PlatformSettlementPriceMapper.class);
            PlatformSettlementPriceVersionMapper priceVersionMapper =
                    context.getBean(PlatformSettlementPriceVersionMapper.class);
            ObjectMapper objectMapper = context.getBean(ObjectMapper.class);

            String brandCode = brandService.create(new BrandAdminService.CreateCommand(
                    "BRD_001", "商品中心测试品牌", "PC品牌", null, "https://example.com/logo.png",
                    "商品中心测试品牌说明", 0, CatalogEntityStatus.ACTIVE.getCode(), 1L));
            String categoryCode = categoryService.create(new CategoryCommandService.CreateCommand(
                    "CAT_001", "商品中心测试分类", null, List.of("EQUITY_PRODUCT", "MOVIE", "DINING"),
                    "商品中心测试分类描述", null, 0, (short) 1,
                    CatalogEntityStatus.ACTIVE.getCode(), 1L));
            Long brandId = brandMapper.selectByCode(brandCode).getId();
            Long categoryId = categoryService.detail(categoryCode).getId();

            CategoryQueryService.CategoryDetail categoryDetail = categoryQueryService.detail(categoryCode);
            assertThat(categoryDetail.categoryCode()).isEqualTo(categoryCode);
            assertThat(categoryDetail.categoryNodeNo()).isEqualTo((short) 1);
            assertThat(categoryDetail.categoryName()).isEqualTo("商品中心测试分类");
            assertThat(categoryDetail.productType()).isEqualTo("EQUITY_PRODUCT");
            assertThat(categoryDetail.typeCodes()).containsExactly("EQUITY_PRODUCT", "MOVIE", "DINING");
            assertThat(categoryDetail.description()).isEqualTo("商品中心测试分类描述");
            assertThat(categoryDetail.remark()).isEqualTo("商品中心测试分类描述");
            JsonNode categoryJson = objectMapper.valueToTree(categoryDetail);
            Set<String> categoryFields = new HashSet<>();
            categoryJson.fieldNames().forEachRemaining(categoryFields::add);
            assertThat(categoryFields).containsExactlyInAnyOrder(
                    "categoryCode", "categoryNodeNo", "categoryName", "productType", "typeCodes", "description", "remark", "parentId",
                    "categoryLevel", "sort", "visible", "status", "createdAt", "updatedAt");
            assertThat(categoryFields).doesNotContain("id", "version", "createdBy", "updatedBy");

            List<CategoryQueryService.ManagementCategoryNode> treeNodes = categoryQueryService.managementTree();
            assertThat(treeNodes).extracting(CategoryQueryService.ManagementCategoryNode::categoryCode)
                    .contains(categoryCode);
            CategoryQueryService.ManagementCategoryNode treeNode = treeNodes.stream()
                    .filter(n -> categoryCode.equals(n.categoryCode())).findFirst().orElseThrow();
            assertThat(treeNode.productType()).isEqualTo("EQUITY_PRODUCT");
            assertThat(treeNode.categoryNodeNo()).isEqualTo((short) 1);
            assertThat(treeNode.typeCodes()).containsExactly("EQUITY_PRODUCT", "MOVIE", "DINING");
            assertThat(treeNode.remark()).isEqualTo("商品中心测试分类描述");
            assertThat(treeNode.createdAt()).isNotNull();
            assertThat(treeNode.updatedAt()).isNotNull();

            // 新建子分类可省略类型，完整继承父级 JSON 列和首项，不依赖前端提交默认值。
            String childCode = categoryService.create(new CategoryCommandService.CreateCommand(
                    null, "继承类型子分类", null, null, null, categoryCode, 0, (short) 1,
                    CatalogEntityStatus.ACTIVE.getCode(), 1L));
            CategoryQueryService.CategoryDetail childDetail = categoryQueryService.detail(childCode);
            assertThat(childDetail.productType()).isEqualTo("EQUITY_PRODUCT");
            assertThat(childDetail.typeCodes()).containsExactly("EQUITY_PRODUCT", "MOVIE", "DINING");
            assertThat(childDetail.parentId()).isEqualTo(categoryId);

            // 测试编辑多商品类型与清空描述
            categoryService.update(categoryCode, new CategoryCommandService.UpdateCommand(
                    "商品中心测试分类已更新", null, List.of("MOVIE", "DINING"), "更新后备注", null, 1, (short) 1, 1L));
            CategoryQueryService.CategoryDetail updatedDetail = categoryQueryService.detail(categoryCode);
            assertThat(updatedDetail.categoryName()).isEqualTo("商品中心测试分类已更新");
            assertThat(updatedDetail.productType()).isEqualTo("MOVIE");
            assertThat(updatedDetail.typeCodes()).containsExactly("MOVIE", "DINING");
            assertThat(updatedDetail.remark()).isEqualTo("更新后备注");

            categoryService.update(categoryCode, new CategoryCommandService.UpdateCommand(
                    "商品中心测试分类已更新", null, null, null, null, null, null, 1L));
            CategoryQueryService.CategoryDetail clearedDescDetail = categoryQueryService.detail(categoryCode);
            assertThat(clearedDescDetail.description()).isNull();
            assertThat(clearedDescDetail.remark()).isNull();
            assertThat(clearedDescDetail.typeCodes()).containsExactly("MOVIE", "DINING");

            // 根分类编辑不级联；孙分类继承直接父级快照，忽略请求中的类型子集和异值单选。
            String grandchildCode = categoryService.create(new CategoryCommandService.CreateCommand(
                    null, "继承类型孙分类", "MOVIE", List.of("DINING"), null, childCode, 0, (short) 1,
                    CatalogEntityStatus.ACTIVE.getCode(), 1L));
            CategoryQueryService.CategoryDetail grandchildDetail = categoryQueryService.detail(grandchildCode);
            assertThat(grandchildDetail.productType()).isEqualTo("EQUITY_PRODUCT");
            assertThat(grandchildDetail.typeCodes()).containsExactly("EQUITY_PRODUCT", "MOVIE", "DINING");
            assertThat(grandchildDetail.parentId()).isEqualTo(categoryService.detail(childCode).getId());
            assertThat(grandchildDetail.categoryLevel()).isEqualTo((short) 3);
            assertThat(categoryQueryService.detail(childCode).typeCodes())
                    .containsExactly("EQUITY_PRODUCT", "MOVIE", "DINING");

            String spuCode = commandService.createProduct(new SaveSpuCommand(
                    "SPU_001", "商品中心虚拟直充", "复合保存回归", brandId, categoryId, List.of(),
                    "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD", null, List.of(), "测试说明",
                    "测试详情", "VIRTUAL", 1L, 100L, CatalogEntityStatus.ACTIVE.getCode(),
                    List.of(new SaveSkuLine("SKU_001_100", "商品中心直充100元",
                            "https://example.com/sku-main.png",
                            List.of("https://example.com/sku-detail-1.png", "https://example.com/sku-detail-2.png"),
                            "SKU商品描述", "DIRECT_RECHARGE",
                            10_000L, 12_000L, 9_900L, SuggestedSalePriceRule.fixed(9_900L),
                            true, new BigDecimal("0.0600"), 1L, 1L,
                            true, "MONTH", 2L, true, true, "DAY", 2L, 1000L,
                            CatalogEntityStatus.DRAFT.getCode())), 1L));

            PlatformSkuDO platformSku = skuMapper.selectByCode("SKU_001_100");
            assertThat(platformSku.getStatus()).isEqualTo(CatalogEntityStatus.DRAFT.getCode());
            assertThat(platformSku.getFaceValue()).isEqualTo(10_000L);
            assertThat(platformSku.getMarketPrice()).isEqualTo(12_000L);
            assertThat(platformSku.getSuggestedSalePrice()).isEqualTo(9_900L);
            assertThat(platformSku.getSuggestedSalePriceRuleJson().mode())
                    .isEqualTo(com.aifuli.module.supplychain.tradecore.catalog.domain.SuggestedSalePriceRule.Mode.FIXED);
            assertThat(platformSku.getSuggestedSalePriceRuleJson().fixedPriceCents()).isEqualTo(9_900L);
            assertThat(platformSku.getMainImageUrl()).isEqualTo("https://example.com/sku-main.png");
            assertThat(platformSku.getDetailImageUrls()).containsExactly(
                    "https://example.com/sku-detail-1.png", "https://example.com/sku-detail-2.png");
            assertThat(platformSku.getDescription()).isEqualTo("SKU商品描述");
            assertThat(platformSku.getTaxIncluded()).isTrue();
            assertThat(platformSku.getTaxRate()).isEqualByComparingTo("0.0600");
            assertThat(platformSku.getUserLimitEnabled()).isTrue();
            assertThat(platformSku.getUserLimitPeriod()).isEqualTo("MONTH");
            assertThat(platformSku.getUserLimitQuantity()).isEqualTo(2L);
            assertThat(platformSku.getOrderLimitEnabled()).isTrue();
            assertThat(platformSku.getPhoneBindLimitEnabled()).isTrue();
            assertThat(platformSku.getPhoneBindLimitPeriod()).isEqualTo("DAY");
            assertThat(platformSku.getPhoneBindLimitQuantity()).isEqualTo(2L);
            assertThat(platformSku.getSkuInventory()).isEqualTo(1000L);
            assertThat(platformSku.getTargetSchemaCode()).isEqualTo("DIRECT_RECHARGE_TARGET");
            assertThat(platformSku.getTargetSchemaVersion()).isEqualTo(1);
            assertThat(platformSku.getResultSchemaCode()).isEqualTo("DIRECT_RECHARGE_RESULT");
            assertThat(platformSku.getResultSchemaVersion()).isEqualTo(1);
            PlatformSkuPricingDO defaultPricing = platformPricingMapper.selectById(platformSku.getId());
            assertThat(defaultPricing.getPricingStatus()).isEqualTo(PricingStatus.DEPENDENCY_MISSING.name());
            assertThat(defaultPricing.getCurrentVersionId()).isNotNull();
            PlatformSkuPricingVersionDO defaultVersion =
                    platformPricingVersionMapper.selectById(defaultPricing.getCurrentVersionId());
            assertThat(defaultVersion.getDistributionPriceCents()).isEqualTo(12_000L);
            assertThat(defaultVersion.getSalesPriceCents()).isEqualTo(12_000L);
            PricingConfig defaultConfig = objectMapper.readValue(
                    defaultVersion.getEffectiveConfigJson(), PricingConfig.class);
            assertThat(defaultConfig.hideRule().distributionThresholdPercent()).isEqualByComparingTo("0");
            assertThat(defaultConfig.hideRule().salesThresholdPercent()).isEqualByComparingTo("0");
            assertThat(defaultConfig.taxMetadata()).isEqualTo(
                    new TaxMetadata(false, PricingTaxRateCodes.NON_TAXABLE, "不征税"));
            // 后续资料/定价回归使用独占库中的存量已上架规格；首次合作激活另由供给生命周期真实入口覆盖。
            // 父SPU仍为草稿，证明其不再是第二个销售开关。
            new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class)).update(
                    "UPDATE sc_platform_sku SET status=? WHERE id=?", CatalogEntityStatus.ACTIVE.getCode(), platformSku.getId());
            platformSku = skuMapper.selectById(platformSku.getId());
            assertManualPricingBatchAtomicity(context, platformSku, defaultConfig);
            LocalDateTime now = LocalDateTime.now();
            PlatformSettlementPriceVersionDO priceVersion = PlatformSettlementPriceVersionDO.builder()
                    .platformSkuId(platformSku.getId())
                    .versionNo(1)
                    .unitPriceCents(8_800L)
                    .currency(Money.CURRENCY_CNY)
                    .publishedBy(1L)
                    .publishedAt(now)
                    .createdAt(now)
                    .build();
            priceVersionMapper.insert(priceVersion);
            priceMapper.insert(PlatformSettlementPriceDO.builder()
                    .platformSkuId(platformSku.getId())
                    .currentVersionId(priceVersion.getId())
                    .version(0L)
                    .updatedAt(now)
                    .build());

            PlatformSkuQueryService.SkuListItem skuListItem = platformSkuQueryService.page(new SkuPageQuery(
                    "商品中心直充100元", null, null, null, null, null, null, 1, 20)).getList().getFirst();
            assertThat(skuListItem.suggestPriceCents()).isEqualTo(8_800L);
            assertThat(skuListItem.marketPriceCents()).isEqualTo(9_900L);

            commandService.batchUpdateSkuTaxMetadata(new ProductCatalogCommandService.SkuTaxMetadataBatchCommand(
                    List.of("SKU_001_100"), false, new BigDecimal("0.1300"), 1L));
            PlatformSkuDO taxUpdatedSku = skuMapper.selectByCode("SKU_001_100");
            assertThat(taxUpdatedSku.getTaxIncluded()).isFalse();
            assertThat(taxUpdatedSku.getTaxRate()).isEqualByComparingTo("0.1300");
            assertThat(taxUpdatedSku.getMarketPrice()).isEqualTo(12_000L);
            assertThat(taxUpdatedSku.getSuggestedSalePrice()).isEqualTo(9_900L);
            assertThat(priceVersionMapper.selectById(priceVersion.getId()).getUnitPriceCents()).isEqualTo(8_800L);

            ProductCatalogQueryService.SpuDetail created = queryService.detail(spuCode);
            assertThat(created.userLimitEnabled()).isTrue();
            assertThat(created.userLimitPeriod()).isEqualTo("MONTH");
            assertThat(created.userLimitQuantity()).isEqualTo(2L);
            assertThat(created.orderLimitEnabled()).isTrue();
            assertThat(created.phoneBindLimitEnabled()).isTrue();
            assertThat(created.phoneBindLimitPeriod()).isEqualTo("DAY");
            assertThat(created.phoneBindLimitQuantity()).isEqualTo(2L);
            JsonNode createdJson = objectMapper.valueToTree(created);
            assertThat(createdJson.get("status").isTextual()).isTrue();
            assertThat(createdJson.get("status").asText())
                    .isEqualTo(String.valueOf(CatalogEntityStatus.DRAFT.getCode()));
            assertThat(createdJson.get("skus").get(0).get("status").isTextual()).isTrue();
            assertThat(created.skus()).singleElement().satisfies(sku -> {
                assertThat(sku.skuCode()).isEqualTo("SKU_001_100");
                assertThat(sku.mainImageUrl()).isEqualTo("https://example.com/sku-main.png");
                assertThat(sku.detailImageUrls()).containsExactly(
                        "https://example.com/sku-detail-1.png", "https://example.com/sku-detail-2.png");
                assertThat(sku.description()).isEqualTo("SKU商品描述");
                assertThat(sku.suggestedSalePriceRule().mode()).isEqualTo("FIXED");
                assertThat(sku.suggestedSalePriceRule().fixedPriceCents()).isEqualTo(9_900L);
                assertThat(sku.effectiveSellable()).isTrue();
                assertThat(sku.taxIncluded()).isFalse();
                assertThat(sku.taxRate()).isEqualByComparingTo("0.1300");
                assertThat(sku.userLimitEnabled()).isTrue();
                assertThat(sku.userLimitPeriod()).isEqualTo("MONTH");
                assertThat(sku.userLimitQuantity()).isEqualTo(2L);
                assertThat(sku.orderLimitEnabled()).isTrue();
                assertThat(sku.phoneBindLimitEnabled()).isTrue();
                assertThat(sku.phoneBindLimitPeriod()).isEqualTo("DAY");
                assertThat(sku.phoneBindLimitQuantity()).isEqualTo(2L);
                assertThat(sku.skuInventory()).isEqualTo(1000L);
            });

            SuggestedSalePriceRule customRule = new SuggestedSalePriceRule(
                    SuggestedSalePriceRule.Mode.CUSTOM,
                    SuggestedSalePriceRule.Base.MARKET_PRICE,
                    new BigDecimal("50"),
                    SuggestedSalePriceRule.Operator.ADD,
                    new BigDecimal("1.00"), null, null);
            SaveSkuLine validNewSku = new SaveSkuLine(
                    "SKU_001_200", "商品中心直充200元", "DIRECT_RECHARGE",
                    20_000L, 20_000L, null, SuggestedSalePriceRule.equalMarketPrice(),
                    1L, 10L, CatalogEntityStatus.DRAFT.getCode());
            SaveSkuLine mismatchedExistingSku = new SaveSkuLine(
                    "SKU_001_100", "商品中心直充100元",
                    "https://example.com/sku-main.png",
                    List.of("https://example.com/sku-detail-1.png", "https://example.com/sku-detail-2.png"),
                    "SKU商品描述", "DIRECT_RECHARGE",
                    10_000L, 12_000L, 6_099L, customRule,
                    false, new BigDecimal("0.1300"), 1L, 1L,
                    true, "MONTH", 2L, true, true, "DAY", 2L,
                    CatalogEntityStatus.ACTIVE.getCode());

            assertThatThrownBy(() -> commandService.updateProduct(spuCode, new SaveSpuCommand(
                    spuCode, "商品中心虚拟直充", "本次修改必须回滚", brandId, categoryId, List.of(),
                    "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD", null, List.of(), "测试说明",
                    "测试详情", "VIRTUAL", "DIRECT_RECHARGE", 1L, 100L,
                    CatalogEntityStatus.ACTIVE.getCode(),
                    List.of(validNewSku, mismatchedExistingSku), 1L)))
                    .isInstanceOf(ServiceException.class);
            PlatformSkuDO rolledBackSku = skuMapper.selectByCode("SKU_001_100");
            assertThat(rolledBackSku.getSuggestedSalePrice()).isEqualTo(9_900L);
            assertThat(rolledBackSku.getSuggestedSalePriceRuleJson().mode())
                    .isEqualTo(SuggestedSalePriceRule.Mode.FIXED);
            assertThat(skuMapper.selectByCode("SKU_001_200")).isNull();
            assertThat(queryService.detail(spuCode).subtitle()).isEqualTo("复合保存回归");

            SaveSkuLine validExistingSku = new SaveSkuLine(
                    "SKU_001_100", "商品中心直充100元",
                    "https://example.com/sku-main.png",
                    List.of("https://example.com/sku-detail-1.png", "https://example.com/sku-detail-2.png"),
                    "SKU商品描述", "DIRECT_RECHARGE",
                    10_000L, 12_000L, null, customRule,
                    false, new BigDecimal("0.1300"), 1L, 1L,
                    true, "MONTH", 2L, true, true, "DAY", 2L,
                    CatalogEntityStatus.ACTIVE.getCode());
            commandService.updateProduct(spuCode, new SaveSpuCommand(
                    spuCode, "商品中心虚拟直充", "复合保存回归已更新", brandId, categoryId, List.of(),
                    "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD", null, List.of(), "测试说明",
                    "测试详情", "VIRTUAL", "DIRECT_RECHARGE", 1L, 100L,
                    CatalogEntityStatus.ACTIVE.getCode(), List.of(validExistingSku), 1L));
            PlatformSkuDO repricedSku = skuMapper.selectByCode("SKU_001_100");
            assertThat(repricedSku.getSuggestedSalePrice()).isEqualTo(6_100L);
            assertThat(repricedSku.getSuggestedSalePriceRuleJson()).satisfies(persistedRule -> {
                assertThat(persistedRule.mode()).isEqualTo(customRule.mode());
                assertThat(persistedRule.base()).isEqualTo(customRule.base());
                assertThat(persistedRule.percentage()).isEqualByComparingTo(customRule.percentage());
                assertThat(persistedRule.operator()).isEqualTo(customRule.operator());
                assertThat(persistedRule.operand()).isEqualByComparingTo(customRule.operand());
            });
            assertThat(queryService.detail(spuCode).skus()).singleElement().satisfies(sku -> {
                assertThat(sku.suggestedSalePrice()).isEqualTo(6_100L);
                assertThat(sku.suggestedSalePriceRule().mode()).isEqualTo("CUSTOM");
                assertThat(sku.suggestedSalePriceRule().operator()).isEqualTo("ADD");
            });

            // 历史基数仍支持旧客户端显式改价；新版页面无关编辑省略规则，不得把4980再次代入80%+1元。
            // 设计见 docs/superpowers/specs/2026-09-11-supply-chain-product-center-design.md#531-销售建议价基准来源字典与历史规则兼容2026-10-18。
            SuggestedSalePriceRule historicalRule = new SuggestedSalePriceRule(
                    SuggestedSalePriceRule.Mode.CUSTOM, SuggestedSalePriceRule.Base.SUGGESTED_SALE_PRICE,
                    new BigDecimal("80"), SuggestedSalePriceRule.Operator.ADD,
                    new BigDecimal("1.00"), null, null);
            SaveSkuLine historicalLine = new SaveSkuLine(
                    "SKU_001_100", "商品中心直充100元", "DIRECT_RECHARGE",
                    10_000L, 12_000L, null, historicalRule, 1L, null, CatalogEntityStatus.ACTIVE.getCode());
            commandService.updateProduct(spuCode, new SaveSpuCommand(
                    spuCode, "商品中心虚拟直充", "兼容历史建议价", brandId, categoryId, List.of(),
                    "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD", null, List.of(), "测试说明",
                    "测试详情", "VIRTUAL", "DIRECT_RECHARGE", 1L, 100L,
                    CatalogEntityStatus.ACTIVE.getCode(), List.of(historicalLine), 1L));
            PlatformSkuDO historicalSku = skuMapper.selectByCode("SKU_001_100");
            assertThat(historicalSku.getSuggestedSalePrice()).isEqualTo(4_980L);
            assertThat(historicalSku.getSuggestedSalePriceRuleJson().basePriceSnapshotCents()).isEqualTo(6_100L);

            SaveSkuLine keepHistoricalLine = new SaveSkuLine(
                    "SKU_001_100", "修改规格名称", "DIRECT_RECHARGE",
                    10_000L, 13_000L, null, 1L, null, CatalogEntityStatus.ACTIVE.getCode());
            commandService.updateProduct(spuCode, new SaveSpuCommand(
                    spuCode, "修改商品名称", "无关编辑保留价格", brandId, categoryId, List.of(),
                    "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD", null, List.of(), "测试说明",
                    "测试详情", "VIRTUAL", "DIRECT_RECHARGE", 1L, 100L,
                    CatalogEntityStatus.ACTIVE.getCode(), List.of(keepHistoricalLine), 1L));
            PlatformSkuDO preservedSku = skuMapper.selectByCode("SKU_001_100");
            assertThat(preservedSku.getMarketPrice()).isEqualTo(13_000L);
            assertThat(preservedSku.getSuggestedSalePrice()).isEqualTo(4_980L);
            assertThat(preservedSku.getSuggestedSalePriceRuleJson()).isEqualTo(historicalSku.getSuggestedSalePriceRuleJson());
            assertThat(queryService.detail(spuCode).skus()).singleElement().satisfies(sku -> {
                assertThat(sku.suggestedSalePrice()).isEqualTo(4_980L);
                assertThat(sku.suggestedSalePriceRule().base()).isEqualTo("SUGGESTED_SALE_PRICE");
                assertThat(sku.suggestedSalePriceRule().basePriceSnapshotCents()).isEqualTo(6_100L);
            });

            // 真实复合保存与HTTP读：无供给也保存公式，当前金额必须NULL，兼容列旧金额不能泄漏。
            var supplyRule = new SuggestedSalePriceRule(SuggestedSalePriceRule.Mode.CUSTOM,
                    SuggestedSalePriceRule.Base.SUPPLY_PRICE,new BigDecimal("110"),
                    SuggestedSalePriceRule.Operator.ADD,BigDecimal.ONE,null,99999L);
            var dynamicLine = new SaveSkuLine("SKU_001_100","供应价公式规格","DIRECT_RECHARGE",10000L,
                    13000L,null,supplyRule,1L,null,CatalogEntityStatus.ACTIVE.getCode());
            commandService.updateProduct(spuCode,new SaveSpuCommand(spuCode,"供应价公式商品",null,
                    brandId,categoryId,List.of(),"EQUITY","EQUITY_PRODUCT","VIRTUAL_CARD",null,List.of(),"说明",
                    "详情","VIRTUAL","DIRECT_RECHARGE",1L,100L,CatalogEntityStatus.ACTIVE.getCode(),List.of(dynamicLine),1L));
            assertThat(queryService.detail(spuCode).skus()).singleElement().satisfies(item -> {
                assertThat(item.suggestedSalePrice()).isNull();
                assertThat(item.suggestedSalePriceStatus()).isEqualTo("DEPENDENCY_MISSING");
                assertThat(item.suggestedSalePriceRule().base()).isEqualTo("SUPPLY_PRICE");
                assertThat(item.suggestedSalePriceRule().basePriceSnapshotCents()).isNull();
            });
            var stateMapper=context.getBean(com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.SkuSuggestedPriceStateMapper.class);
            var beforeGet=stateMapper.selectById(preservedSku.getId());
            var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                    new com.aifuli.module.supplychain.interfaceapi.admin.ProductAdminController(queryService,commandService,
                            mock(com.aifuli.module.supplychain.tradecore.supply.application.OfferFulfillmentScoreService.class)))
                    .setMessageConverters(new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(objectMapper)).build();
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/supply-chain/products/spus/"+spuCode))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.skus[0].suggestedSalePrice").isEmpty())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.skus[0].suggestedSalePriceStatus").value("DEPENDENCY_MISSING"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.skus[0].suggestedPriceResolution").doesNotExist());
            assertThat(stateMapper.selectById(preservedSku.getId())).isEqualTo(beforeGet);
            String pendingSpu=commandService.createProduct(new SaveSpuCommand("SPU_002","无供给商品",null,
                    brandId,categoryId,List.of(),"EQUITY","EQUITY_PRODUCT","VIRTUAL_CARD",null,List.of(),"说明",
                    "详情","VIRTUAL","DIRECT_RECHARGE",1L,100L,CatalogEntityStatus.ACTIVE.getCode(),
                    List.of(new SaveSkuLine("SKU_002_001","无供给规格","DIRECT_RECHARGE",10000L,13000L,
                            null,supplyRule,1L,10L,CatalogEntityStatus.DRAFT.getCode())),1L));
            assertThat(queryService.detail(pendingSpu).skus()).singleElement().satisfies(item -> {
                assertThat(item.suggestedSalePrice()).isNull();
                assertThat(item.suggestedSalePriceStatus()).isEqualTo("DEPENDENCY_MISSING");
            });
            var newSku=skuMapper.selectByCode("SKU_002_001");
            assertThat(newSku.getSuggestedSalePrice()).isZero();
            assertThat(stateMapper.selectById(newSku.getId()).getEffectivePriceCents()).isNull();


            commandService.changeSkuStatus("SKU_001_100", CatalogEntityStatus.INACTIVE, 1L);
            commandService.changeSpuStatus(spuCode, CatalogEntityStatus.INACTIVE, 1L);
            assertThatThrownBy(() -> commandService.changeSpuStatus(spuCode, CatalogEntityStatus.ACTIVE, 1L))
                    .isInstanceOf(ServiceException.class).hasMessageContaining("正常合作供应商");
            assertThat(queryService.detail(spuCode).skus()).singleElement().satisfies(sku -> {
                assertThat(sku.status()).isEqualTo(CatalogEntityStatus.INACTIVE.getCode());
                assertThat(sku.effectiveSellable()).isFalse();
            });
            PlatformSkuDO inactiveSku = skuMapper.selectByCode("SKU_001_100");
            assertThat(inactiveSku.getUnshelveMode()).isEqualTo("MANUAL_UNSHELVE");
            assertThat(inactiveSku.getUnshelveReason()).isEqualTo("MANUAL");

            assertThatThrownBy(() -> brandService.changeStatus(
                    brandCode, CatalogEntityStatus.ARCHIVED, 1L))
                    .isInstanceOf(RuntimeException.class);

            assertThatThrownBy(() -> commandService.deleteSku("SKU_001_100", 1L))
                    .isInstanceOf(ServiceException.class);
            assertDeletionReferences(context, pendingSpu, newSku);
        }
    }

    /** 每单限购仅允许一件：验证复合保存的 HTTP 文案、真实回滚和每人限购独立生效。 */
    @Test
    void compositeSaveRejectsMultipleItemsWhenOrderLimitIsEnabled() throws Exception {
        try (ConfigurableApplicationContext context = applicationContext()) {
            String brandCode = context.getBean(BrandAdminService.class).create(new BrandAdminService.CreateCommand(
                    "BRD_981", "每单限购测试品牌", "限购品牌", null, "https://example.com/logo.png",
                    null, 0, CatalogEntityStatus.ACTIVE.getCode(), 1L));
            var categories = context.getBean(CategoryCommandService.class);
            String categoryCode = categories.create(new CategoryCommandService.CreateCommand(
                    "CAT_981", "每单限购测试分类", null, List.of("EQUITY_PRODUCT"), null, null,
                    0, (short) 1, CatalogEntityStatus.ACTIVE.getCode(), 1L));
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new ProductAdminController(
                            context.getBean(ProductCatalogQueryService.class),
                            context.getBean(ProductCatalogCommandService.class), null))
                    .setControllerAdvice(new GlobalExceptionHandler("supply-chain-test", null)).build();
            ObjectMapper json = context.getBean(ObjectMapper.class);
            var request = json.createObjectNode().put("spuCode", "SPU_981").put("spuName", "独立限购商品")
                    .put("brandCode", brandCode).put("primaryCategoryId", categories.detail(categoryCode).getId())
                    .put("sellableCategory", "EQUITY").put("productType", "EQUITY_PRODUCT")
                    .put("productClassification", "VIRTUAL_CARD").put("fulfillmentType", "DIRECT_RECHARGE")
                    .put("maxQuantity", 10).put("orderLimitEnabled", true).put("userLimitEnabled", false);
            var sku = request.putArray("skus").addObject().put("skuName", "独立限购 SKU").put("faceValue", 100);
            String collection = "/supply-chain/products/spus";
            String detail = collection + "/SPU_981";
            String message = "当前未开放一个订单购买多个商品";

            request.put("orderLimitQuantity", 2);
            mvc.perform(MockMvcRequestBuilders.post(collection).contentType("application/json").content(json.writeValueAsBytes(request)))
                    .andExpect(MockMvcResultMatchers.status().isOk())
                    .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(1050001208))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.msg").value(message));

            request.remove("orderLimitQuantity");
            sku.put("maxQuantity", 2);
            mvc.perform(MockMvcRequestBuilders.post(collection).contentType("application/json").content(json.writeValueAsBytes(request)))
                    .andExpect(MockMvcResultMatchers.status().isOk())
                    .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(1050001208))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.msg").value(message));

            sku.remove("maxQuantity");
            mvc.perform(MockMvcRequestBuilders.post(collection).contentType("application/json").content(json.writeValueAsBytes(request)))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(0));
            String detailResponse = mvc.perform(MockMvcRequestBuilders.get(detail))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.maxQuantity").value(10))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.orderLimitQuantity").value(1))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.orderLimitReviewRequired").value(false))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.skus[0].orderLimitEnabled").value(true))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.skus[0].maxQuantity").value(1))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.skus[0].userLimitEnabled").value(false))
                    .andReturn().getResponse().getContentAsString();
            sku.put("skuCode", json.readTree(detailResponse).at("/data/skus/0/skuCode").asText());

            request.remove("orderLimitEnabled");
            request.put("spuName", "不应持久化的标题");
            sku.put("maxQuantity", 2);
            mvc.perform(MockMvcRequestBuilders.put(detail).contentType("application/json").content(json.writeValueAsBytes(request)))
                    .andExpect(MockMvcResultMatchers.status().isOk())
                    .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(1050001208))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.msg").value(message));
            mvc.perform(MockMvcRequestBuilders.get(detail))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.spuName").value("独立限购商品"))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.skus[0].maxQuantity").value(1));

            request.put("orderLimitEnabled", true).put("userLimitEnabled", true)
                    .put("orderLimitQuantity", 1).put("userLimitPeriod", "WEEK").put("userLimitQuantity", 6);
            sku.put("maxQuantity", 7);
            request.withArray("skus").addObject().put("skuName", "第二规格").put("faceValue", 200)
                    .put("userLimitEnabled", false).put("orderLimitEnabled", false);
            mvc.perform(MockMvcRequestBuilders.put(detail).contentType("application/json").content(json.writeValueAsBytes(request)))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(0));
            mvc.perform(MockMvcRequestBuilders.get(detail))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.orderLimitEnabled").value(true))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.orderLimitQuantity").value(1))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.skus[0].maxQuantity").value(1))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.userLimitQuantity").value(6));
            String secondarySkuCode = context.getBean(ProductCatalogQueryService.class).detail("SPU_981").skus().stream()
                    .filter(line -> line.skuName().equals("第二规格")).findFirst().orElseThrow().skuCode();
            ((com.fasterxml.jackson.databind.node.ObjectNode) request.withArray("skus").get(1)).put("skuCode", secondarySkuCode);
            // 商品详情读取 SPU，另核对原有 SKU 消费者能读取到明确保存的兼容值。
            var skuMapper = context.getBean(PlatformSkuMapper.class);
            for (String code : List.of(sku.path("skuCode").asText(), secondarySkuCode)) {
                var stored = skuMapper.selectByCode(code);
                assertThat(stored.getOrderLimitEnabled()).isTrue();
                assertThat(stored.getMaxQuantity()).isEqualTo(1L);
                assertThat(stored.getUserLimitPeriod()).isEqualTo("WEEK");
                assertThat(stored.getUserLimitQuantity()).isEqualTo(6L);
            }

            request.put("orderLimitEnabled", false);
            sku.put("maxQuantity", 2);
            mvc.perform(MockMvcRequestBuilders.put(detail).contentType("application/json").content(json.writeValueAsBytes(request)))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(0));
            mvc.perform(MockMvcRequestBuilders.get(detail))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.skus[0].orderLimitEnabled").value(false))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.skus[0].maxQuantity").value(2))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.skus[0].userLimitPeriod").value("WEEK"))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.data.skus[0].userLimitQuantity").value(6));

            // 构造升级前的分歧：每单一致、每人周期不同。执行同一份 Liquibase 回填 SQL。
            var dataSource = context.getBean("supplyChainDataSource", DataSource.class);
            var jdbc = new JdbcTemplate(dataSource);
            jdbc.update("UPDATE sc_platform_sku SET order_limit_enabled=1, max_quantity=1, user_limit_enabled=1, "
                    + "user_limit_period='DAY', user_limit_quantity=2 WHERE sku_code IN (?, ?)", sku.path("skuCode").asText(), secondarySkuCode);
            jdbc.update("UPDATE sc_platform_sku SET user_limit_period='MONTH' WHERE sku_code=?", secondarySkuCode);
            new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new org.springframework.core.io.ClassPathResource(
                    "db/changelog/releases/1.0.0/078-promote-consistent-spu-purchase-limits.sql")).execute(dataSource);
            var query = context.getBean(ProductCatalogQueryService.class);
            assertThat(query.detail("SPU_981").orderLimitQuantity()).isEqualTo(1L);
            assertThat(query.detail("SPU_981").userLimitReviewRequired()).isTrue();
            assertThat(query.detail("SPU_981").skus()).extracting(ProductCatalogQueryService.SkuDetail::userLimitPeriod)
                    .containsExactlyInAnyOrder("DAY", "MONTH");

            request.remove(List.of("orderLimitEnabled", "orderLimitQuantity", "userLimitPeriod", "userLimitQuantity"));
            request.put("userLimitEnabled", false);
            request.withArray("skus").forEach(row -> ((com.fasterxml.jackson.databind.node.ObjectNode) row)
                    .remove(List.of("orderLimitEnabled", "maxQuantity", "userLimitEnabled")));
            mvc.perform(MockMvcRequestBuilders.put(detail).contentType("application/json").content(json.writeValueAsBytes(request)))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(0));
            assertThat(query.detail("SPU_981").userLimitReviewRequired()).isTrue();
            assertThat(query.detail("SPU_981").skus()).extracting(ProductCatalogQueryService.SkuDetail::userLimitPeriod)
                    .containsExactlyInAnyOrder("DAY", "MONTH");

            jdbc.update("UPDATE sc_platform_sku SET order_limit_enabled=0, max_quantity=7 WHERE sku_code=?", secondarySkuCode);
            new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new org.springframework.core.io.ClassPathResource(
                    "db/changelog/releases/1.0.0/078-promote-consistent-spu-purchase-limits.sql")).execute(dataSource);
            assertThat(query.detail("SPU_981").orderLimitReviewRequired()).isTrue();
            request.put("orderLimitEnabled", true).put("orderLimitQuantity", 2);
            mvc.perform(MockMvcRequestBuilders.put(detail).contentType("application/json").content(json.writeValueAsBytes(request)))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(1050001208));
            request.remove(List.of("orderLimitEnabled", "orderLimitQuantity"));

            request.put("confirmPurchaseLimits", true);
            mvc.perform(MockMvcRequestBuilders.put(detail).contentType("application/json").content(json.writeValueAsBytes(request)))
                    .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(0));
            var confirmed = query.detail("SPU_981");
            assertThat(confirmed.userLimitReviewRequired()).isFalse();
            assertThat(confirmed.userLimitEnabled()).isFalse();
            assertThat(confirmed.orderLimitReviewRequired()).isTrue();
            assertThat(confirmed.skus()).extracting(ProductCatalogQueryService.SkuDetail::maxQuantity)
                    .containsExactlyInAnyOrder(1L, 7L);
        }
    }

    /**
     * 真实 MySQL + Spring 事务 + HTTP 异常渲染：所有有效引用拒绝删除且状态/版本不变，解除后才归档。
     * 档案暂停/归档以及分销商品已移除，均不能掩盖仍有效的关联；仅使用本测试独占数据库夹具。
     * 设计见 docs/superpowers/specs/2026-09-11-supply-chain-product-center-design.md#32-删除强校验规则4-表物理主键与关联路径检查。
     */
    private void assertDeletionReferences(ConfigurableApplicationContext context, String spuCode, PlatformSkuDO sku) throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
        ProductCatalogQueryService queries = context.getBean(ProductCatalogQueryService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ProductAdminController(queries,
                        context.getBean(ProductCatalogCommandService.class), null))
                .setControllerAdvice(new GlobalExceptionHandler("supply-chain-test", null)).build();
        ObjectMapper json = context.getBean(ObjectMapper.class);
        String path = "/supply-chain/products/skus/" + sku.getSkuCode();
        jdbc.update("""
                INSERT INTO sc_supplier(id,supplier_code,supplier_name,short_name,supplier_type,status,created_at,updated_at)
                VALUES(8001,'SUP_DELETE','删除保护供应商','删除保护供应商','STANDARD_SUPPLIER',?,NOW(3),NOW(3))
                """, SupplierStatus.SUSPENDED.getCode());
        jdbc.update("""
                INSERT INTO sc_buyer(id,buyer_code,buyer_name,short_name,buyer_type,status,created_at,updated_at)
                VALUES(8001,'BYR_DELETE','删除保护分销商','删除保护分销商','SAAS_MALL',?,NOW(3),NOW(3))
                """, com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerStatus.ARCHIVED.getCode());
        jdbc.update("""
                INSERT INTO sc_buyer_project(id,project_code,project_name,buyer_id,catalog_mode,status,created_at,updated_at)
                VALUES(8001,'PRJ_DELETE','删除保护项目',8001,'MANAGED',?,NOW(3),NOW(3))
                """, BuyerProjectStatus.ARCHIVED.getCode());
        jdbc.update("""
                INSERT INTO sc_supplier_offer(id,offer_no,offer_code,supplier_id,platform_sku_id,status,created_at,updated_at)
                VALUES(8001,'OFR_RETIRED','OFR_RETIRED',8001,?,?,NOW(3),NOW(3)),
                      (8002,'OFR_DELETE','OFR_DELETE',8001,?,?,NOW(3),NOW(3))
                """, sku.getId(), OfferStatus.RETIRED.getCode(), sku.getId(), OfferStatus.DRAFT.getCode());
        for (OfferStatus status : List.of(OfferStatus.DRAFT, OfferStatus.PUBLISHED, OfferStatus.SUSPENDED)) {
            jdbc.update("UPDATE sc_supplier_offer SET status=? WHERE id=8002", status.getCode());
            assertDeleteRejected(mvc, json, path, PRODUCT_CANNOT_DELETE_HAS_SUPPLIER_OFFER.getCode(),
                    sku, context, "删除保护供应商", "SUP_DELETE", "OFR_DELETE");
        }
        // 整个 SPU 删除也必须复用相同保护，并给出实际阻塞的子 SKU。
        assertDeleteRejected(mvc, json, "/supply-chain/products/spus/" + spuCode,
                PRODUCT_CANNOT_DELETE_HAS_SUPPLIER_OFFER.getCode(), sku, context, "OFR_DELETE");
        jdbc.update("UPDATE sc_supplier_offer SET status=? WHERE id=8002", OfferStatus.RETIRED.getCode());
        jdbc.update("""
                INSERT INTO sc_buyer_listing(id,listing_no,buyer_id,platform_sku_id,buyer_sku_code,status,created_at,updated_at)
                VALUES(8001,'LST_DELETE',8001,?,'SKU_DELETE',?,NOW(3),NOW(3))
                """, sku.getId(), BuyerListingStatus.DRAFT.getCode());
        for (BuyerListingStatus status : List.of(BuyerListingStatus.DRAFT, BuyerListingStatus.PUBLISHED, BuyerListingStatus.SUSPENDED)) {
            jdbc.update("UPDATE sc_buyer_listing SET status=? WHERE id=8001", status.getCode());
            assertDeleteRejected(mvc, json, path, PRODUCT_CANNOT_DELETE_HAS_BUYER_LISTING.getCode(),
                    sku, context, "删除保护分销商", "BYR_DELETE", "LST_DELETE");
        }
        jdbc.update("UPDATE sc_buyer_listing SET status=? WHERE id=8001", BuyerListingStatus.RETIRED.getCode());
        jdbc.update("""
                INSERT INTO sc_buyer_product(id,buyer_product_code,buyer_id,platform_sku_id,status,created_at,updated_at)
                VALUES(8001,'BPD_DELETE',8001,?,?,NOW(3),NOW(3))
                """, sku.getId(), BuyerProductStatus.ACTIVE.getCode());
        assertDeleteRejected(mvc, json, path, PRODUCT_CANNOT_DELETE_HAS_BUYER_PRODUCT.getCode(),
                sku, context, "删除保护分销商", "BYR_DELETE", "BPD_DELETE");
        jdbc.update("UPDATE sc_buyer_product SET status=? WHERE id=8001", BuyerProductStatus.REMOVED.getCode());
        jdbc.update("""
                INSERT INTO sc_project_listing(id,listing_code,project_id,buyer_product_id,status,created_at,updated_at)
                VALUES(8001,'PL_DELETE',8001,8001,?,NOW(3),NOW(3))
                """, ProjectListingStatus.AVAILABLE.getCode());
        assertDeleteRejected(mvc, json, path, PRODUCT_CANNOT_DELETE_HAS_PROJECT_LISTING.getCode(),
                sku, context, "删除保护项目", "PRJ_DELETE", "PL_DELETE");
        jdbc.update("UPDATE sc_project_listing SET status=? WHERE id=8001", ProjectListingStatus.REMOVED.getCode());
        mvc.perform(MockMvcRequestBuilders.delete(path))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(0))
                .andExpect(MockMvcResultMatchers.jsonPath("$.data").value(true));
        assertThat(context.getBean(PlatformSkuMapper.class).selectById(sku.getId()).getStatus())
                .isEqualTo(CatalogEntityStatus.ARCHIVED.getCode());
        assertThat(queries.detail(spuCode).skus()).isEmpty();
        var page = queries.managementPage(new ProductCatalogQueryService.ProductManagementPageQuery(
                null, spuCode, null, null, null, null, null, null, null, null, null, null, null, null, null, 1, 20, null, null));
        assertThat(page.getList()).flatExtracting(ProductCatalogQueryService.ProductManagementSpuItem::skus)
                .extracting(ProductCatalogQueryService.ProductManagementSkuItem::skuCode).doesNotContain(sku.getSkuCode());
    }

    private void assertDeleteRejected(MockMvc mvc, ObjectMapper json, String path, int expectedCode,
                                      PlatformSkuDO sku, ConfigurableApplicationContext context,
                                      String... details) throws Exception {
        var before = context.getBean(PlatformSkuMapper.class).selectById(sku.getId());
        var parentMapper = context.getBean(com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSpuMapper.class);
        var parentBefore = parentMapper.selectById(sku.getSpuId());
        String response = mvc.perform(MockMvcRequestBuilders.delete(path))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.code").value(expectedCode))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(json.readTree(response).path("msg").asText())
                .contains(sku.getSkuCode(), sku.getSkuName(), "禁止删除").contains(details);
        var after = context.getBean(PlatformSkuMapper.class).selectById(sku.getId());
        assertThat(after.getStatus()).isEqualTo(before.getStatus());
        assertThat(after.getVersion()).isEqualTo(before.getVersion());
        var parentAfter = parentMapper.selectById(sku.getSpuId());
        assertThat(parentAfter.getStatus()).isEqualTo(parentBefore.getStatus());
        assertThat(parentAfter.getVersion()).isEqualTo(parentBefore.getVersion());
    }

    /**
     * 隔离 MySQL 中以真实 Spring 事务验证混合批次零发布；无供货依赖的有效商品仍可保存规则。
     * 设计见 docs/superpowers/specs/2026-09-15-generic-batch-pricing-design.md#6-管理端接口。
     */
    private void assertManualPricingBatchAtomicity(ConfigurableApplicationContext context,
                                                  PlatformSkuDO activeSku, PricingConfig config) {
        PlatformSkuMapper skuMapper = context.getBean(PlatformSkuMapper.class);
        PlatformSkuPricingMapper identityMapper = context.getBean(PlatformSkuPricingMapper.class);
        PlatformSkuPricingVersionMapper versionMapper = context.getBean(PlatformSkuPricingVersionMapper.class);
        GenericBatchPricingService pricing = context.getBean(GenericBatchPricingService.class);
        var versions = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<PlatformSkuPricingVersionDO>()
                .eq(PlatformSkuPricingVersionDO::getPlatformSkuId, activeSku.getId());
        Long beforeCount = versionMapper.selectCount(versions);
        Long beforePointer = identityMapper.selectById(activeSku.getId()).getCurrentVersionId();
        PlatformSkuDO draft = new PlatformSkuDO();
        org.springframework.beans.BeanUtils.copyProperties(activeSku, draft);
        draft.setId(null);
        draft.setSkuCode("SKU_001_101");
        draft.setSkuName("人工定价准入草稿夹具");
        draft.setStatus(CatalogEntityStatus.DRAFT.getCode());
        skuMapper.insert(draft);
        try {
            assertThatThrownBy(() -> pricing.savePlatform(List.of(activeSku.getSkuCode(), draft.getSkuCode()), config, 1L))
                    .isInstanceOf(ServiceException.class).hasMessageContaining(draft.getSkuCode())
                    .hasMessageContaining("先上架");
            assertThat(versionMapper.selectCount(versions)).isEqualTo(beforeCount);
            assertThat(identityMapper.selectById(activeSku.getId()).getCurrentVersionId()).isEqualTo(beforePointer);
            assertThat(identityMapper.selectById(draft.getId())).isNull();
            assertThat(pricing.previewPlatform(List.of(activeSku.getSkuCode()), config)).singleElement()
                    .satisfies(preview -> assertThat(preview.status()).isEqualTo(PricingStatus.DEPENDENCY_MISSING));
            pricing.savePlatform(List.of(activeSku.getSkuCode()), config, 1L);
            PlatformSkuPricingDO saved = identityMapper.selectById(activeSku.getId());
            assertThat(saved.getCurrentVersionId()).isNotEqualTo(beforePointer);
            assertThat(saved.getPricingStatus()).isEqualTo(PricingStatus.DEPENDENCY_MISSING.name());
            assertThat(versionMapper.selectCount(versions)).isEqualTo(beforeCount + 1);
        } finally {
            // 只清理本测试的临时夹具，避免污染后续管理列表断言；不操作任何真实业务库。
            skuMapper.deleteById(draft.getId());
        }
    }

    private ConfigurableApplicationContext applicationContext() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("aifuli.supply-chain.enabled", true);
        properties.put("aifuli.supply-chain.datasource.url", jdbcUrl());
        properties.put("aifuli.supply-chain.datasource.username", username());
        properties.put("aifuli.supply-chain.datasource.password", password());
        properties.put("aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver");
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
            ProductCatalogCommandService.class, ProductCatalogQueryService.class, CategoryQueryService.class,
            PlatformSkuQueryService.class, GenericBatchPricingService.class,
            ProductCenterTestConfiguration.class})
    static class TestConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper().findAndRegisterModules();
        }

        @Bean
        TaxRateDictionaryAdapter taxRateDictionaryAdapter() {
            TaxRateDictionaryAdapter adapter = mock(TaxRateDictionaryAdapter.class);
            when(adapter.requireEnabled(false, PricingTaxRateCodes.NON_TAXABLE))
                    .thenReturn(new TaxMetadata(false, PricingTaxRateCodes.NON_TAXABLE, "不征税"));
            return adapter;
        }
    }
}
