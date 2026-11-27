package com.aifuli.module.supplychain.interfaceapi.admin;

import com.aifuli.framework.common.biz.system.permission.PermissionCommonApi;
import com.aifuli.framework.common.enums.UserTypeEnum;
import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.framework.jackson.config.AifuliJacksonAutoConfiguration;
import com.aifuli.framework.security.core.LoginUser;
import com.aifuli.framework.security.core.service.SecurityFrameworkService;
import com.aifuli.framework.security.core.service.SecurityFrameworkServiceImpl;
import com.aifuli.framework.security.core.util.SecurityFrameworkUtils;
import com.aifuli.framework.web.core.handler.GlobalExceptionHandler;
import com.aifuli.module.supplychain.testsupport.DeterministicSqlInterceptor;
import com.aifuli.module.supplychain.testsupport.ProductCenterTestConfiguration;
import com.aifuli.module.supplychain.tradecore.catalog.application.BrandAdminService;
import com.aifuli.module.supplychain.tradecore.catalog.application.CategoryCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogQueryService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingPriceSource;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingQueryService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductSupplyShelfService;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BrandMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProductCategoryMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingMySqlTestSupport;
import com.aifuli.module.supplychain.tradecore.supply.application.OfferFulfillmentScoreService;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferPriceMode;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplierStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_TYPE_CHANGE_BLOCKED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 真实 MySQL、生产商品 HTTP 控制器与事务服务的电影类型边界回归。
 * 设计见 docs/superpowers/specs/2026-11-10-movie-pricing-template-design.md §7.4。
 */
class MovieProductTypeChangeIntegrationTest extends MoviePricingMySqlTestSupport {
    /** 供应商建档已有标准类型，夹具不另设新的业务类型。 */
    private static final String STANDARD_SUPPLIER_TYPE = "STANDARD_SUPPLIER";
    /** 请求与响应复用生产金额、长整型和时间序列化约定。 */
    private ObjectMapper mapper;
    /** HTTP 只替换权限 RPC，商品保存、引用校验与查询均调用真实服务。 */
    private MockMvc mvc;
    /** 只控制真实SQL交错，不替换Mapper查询结果。 */
    private final DeterministicSqlInterceptor sqlBarrier = new DeterministicSqlInterceptor();

    /** 父类已启动真实上下文，在任何并发事务前安装一次SQL屏障。 */
    @BeforeAll
    void installSqlBarrier() {
        context.getBean("supplyChainSqlSessionFactory", SqlSessionFactory.class)
                .getConfiguration().addInterceptor(sqlBarrier);
    }

    /** 补齐商品编辑及项目列表的真实应用依赖。 */
    @Override
    protected Class<?> contextConfiguration() {
        return HttpConfiguration.class;
    }

    /** 为生产方法安全建立管理端身份，并使用真实全局业务异常响应。 */
    @BeforeEach
    void configureHttp() {
        LoginUser user = new LoginUser();
        user.setId(9L);
        user.setUserType(UserTypeEnum.ADMIN.getValue());
        SecurityFrameworkUtils.setLoginUser(user, new MockHttpServletRequest());
        mapper = context.getBean(ObjectMapper.class);
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(ProductAdminController.class))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .setControllerAdvice(new GlobalExceptionHandler("supply-chain-server", null)).build();
    }

    /** 清理线程身份，避免影响其他 HTTP 用例。 */
    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
        sqlBarrier.reset();
    }

    /** 已有 AVAILABLE 项目商品不能变成电影；完整保存失败后主数据及列表都保持原状。 */
    @Test
    void availableProjectReferenceRejectsWholeHttpUpdateAndKeepsListsQueryable() throws Exception {
        Fixture fixture = fixture();
        String brandCode = context.getBean(BrandAdminService.class).create(new BrandAdminService.CreateCommand(
                null, "类型边界品牌", null, null, null, null, 0, CatalogEntityStatus.ACTIVE.getCode(), 9L));
        String categoryCode = context.getBean(CategoryCommandService.class).create(new CategoryCommandService.CreateCommand(
                null, "类型边界分类", null, List.of("EQUITY_PRODUCT", "MOVIE"), null, null,
                0, (short) 1, CatalogEntityStatus.ACTIVE.getCode(), 9L));
        Long brandId = context.getBean(BrandMapper.class).selectByCode(brandCode).getId();
        Long categoryId = context.getBean(ProductCategoryMapper.class).selectByCode(categoryCode).getId();
        // 将独立夹具设为已有项目标准商品，移除采购商有效状态以单独证明项目引用保护。
        jdbc.update("UPDATE sc_platform_spu SET product_type='EQUITY_PRODUCT',sellable_category='EQUITY',"
                        + "product_classification='VIRTUAL_CARD',fulfillment_type='DIRECT_RECHARGE',brand_id=?,primary_category_id=? WHERE id=?",
                brandId, categoryId, fixture.spuId());
        jdbc.update("UPDATE sc_buyer_product SET status=? WHERE buyer_id=?",
                com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProductStatus.REMOVED.getCode(), fixture.buyerId());
        Map<String, Object> oldSpu = jdbc.queryForMap("SELECT * FROM sc_platform_spu WHERE id=?", fixture.spuId());
        Map<String, Object> oldSku = jdbc.queryForMap("SELECT * FROM sc_platform_sku WHERE id=?", fixture.sku().getId());
        Map<String, Object> oldListing = jdbc.queryForMap("SELECT * FROM sc_project_listing WHERE project_id=?", fixture.projectId());
        assertThat(((Number) oldListing.get("status")).shortValue()).isEqualTo((short) 10);
        String spuCode = oldSpu.get("spu_code").toString();
        // 同一完整请求同时编辑 SPU 与 SKU，引用校验失败必须拒绝全部资料修改。
        Map<String, Object> request = Map.of("spuName", "不得保存的新名称", "brandId", brandId,
                "primaryCategoryId", categoryId, "sellableCategory", "MOVIE", "productType", "MOVIE",
                "productClassification", "VIRTUAL_CARD", "fulfillmentType", "DIRECT_RECHARGE",
                "skus", List.of(Map.of("skuCode", fixture.sku().getSkuCode(), "skuName", "不得保存的新规格",
                        "faceValue", 100L, "marketPrice", 100L, "suggestedSalePrice", 100L)));

        mvc.perform(put("/supply-chain/products/spus/{spuCode}", spuCode)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(MOVIE_PRICING_TYPE_CHANGE_BLOCKED.getCode()));

        assertThat(jdbc.queryForMap("SELECT * FROM sc_platform_spu WHERE id=?", fixture.spuId())).isEqualTo(oldSpu);
        assertThat(jdbc.queryForMap("SELECT * FROM sc_platform_sku WHERE id=?", fixture.sku().getId())).isEqualTo(oldSku);
        assertThat(jdbc.queryForMap("SELECT * FROM sc_project_listing WHERE project_id=?", fixture.projectId())).isEqualTo(oldListing);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_movie_pricing_template WHERE platform_spu_id=?",
                Long.class, fixture.spuId())).isZero();
        mvc.perform(get("/supply-chain/products/spus").param("keyword", spuCode))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.list[0].spuCode").value(spuCode))
                .andExpect(jsonPath("$.data.list[0].productType").value("EQUITY_PRODUCT"));
        // 项目列表调用真实应用查询，仍按标准分支回显，不因缺少电影模板抛异常。
        var listings = context.getBean(ProjectListingQueryService.class).page(fixture.projectCode(), 1, 20);
        assertThat(listings.getTotal()).isEqualTo(1L);
        assertThat(listings.getList()).singleElement().satisfies(item -> {
            assertThat(item.platformSkuCode()).isEqualTo(fixture.sku().getSkuCode());
            assertThat(item.productType()).isEqualTo("EQUITY_PRODUCT");
            assertThat(item.moviePricing()).isNull();
        });
    }

    /** 双向跨界等待供给SKU锁后，必须拒绝整个HTTP保存且保留独立提交的供给。 */
    @ParameterizedTest
    @CsvSource({"EQUITY_PRODUCT,MOVIE", "MOVIE,EQUITY_PRODUCT"})
    void concurrentSupplyCommitRejectsMovieBoundaryChangeAndRollsBackAllFields(
            String sourceType, String targetType) throws Exception {
        Fixture fixture = fixture();
        // 独立夹具先清除项目及采购商引用，防止提前命中旧引用掩盖锁前漏读供给的问题。
        jdbc.update("DELETE FROM sc_project_listing WHERE project_id=?", fixture.projectId());
        jdbc.update("DELETE FROM sc_buyer_product WHERE buyer_id=?", fixture.buyerId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_buyer_listing WHERE platform_sku_id=?",
                Long.class, fixture.sku().getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_offer WHERE platform_sku_id=?",
                Long.class, fixture.sku().getId())).isZero();
        // 参数化用例共享数据库，名称按独立SPU隔离，避免先触发品牌或分类重名校验。
        String brandCode = context.getBean(BrandAdminService.class).create(new BrandAdminService.CreateCommand(
                null, "并发类型边界品牌" + fixture.spuId(), null, null, null, null, 0, CatalogEntityStatus.ACTIVE.getCode(), 9L));
        String categoryCode = context.getBean(CategoryCommandService.class).create(new CategoryCommandService.CreateCommand(
                null, "并发类型边界分类" + fixture.spuId(), null, List.of("EQUITY_PRODUCT", "MOVIE"), null, null,
                0, (short) 1, CatalogEntityStatus.ACTIVE.getCode(), 9L));
        Long brandId = context.getBean(BrandMapper.class).selectByCode(brandCode).getId();
        Long categoryId = context.getBean(ProductCategoryMapper.class).selectByCode(categoryCode).getId();
        jdbc.update("UPDATE sc_platform_spu SET product_type=?,sellable_category=?,"
                        + "product_classification='VIRTUAL_CARD',fulfillment_type='DIRECT_RECHARGE',brand_id=?,primary_category_id=? WHERE id=?",
                sourceType, "MOVIE".equals(sourceType) ? "MOVIE" : "EQUITY", brandId, categoryId, fixture.spuId());
        Map<String, Object> oldSpu = jdbc.queryForMap("SELECT * FROM sc_platform_spu WHERE id=?", fixture.spuId());
        Map<String, Object> oldSku = jdbc.queryForMap("SELECT * FROM sc_platform_sku WHERE id=?", fixture.sku().getId());
        String spuCode = oldSpu.get("spu_code").toString();
        var now = context.getBean(com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock.class).now();
        var supplier = SupplierDO.builder().supplierCode("SUP_TYPE_" + fixture.sku().getId())
                .supplierName("并发供给供应商").shortName("并发供给").supplierType(STANDARD_SUPPLIER_TYPE)
                .status(SupplierStatus.ACTIVE.getCode()).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(SupplierMapper.class).insert(supplier);
        var offer = SupplierOfferDO.builder().offerNo("OFR_TYPE_" + fixture.sku().getId())
                .offerCode("TYPE_" + fixture.sku().getId()).supplierId(supplier.getId()).platformSkuId(fixture.sku().getId())
                .externalSkuCode("EXT_TYPE_" + fixture.sku().getId()).priceMode(OfferPriceMode.FIXED.name()).draftUnitPrice(8_800L)
                .draftMinQuantity(1L).draftMaxQuantity(20L).status(OfferStatus.DRAFT.getCode()).version(0L)
                .createdBy(9L).createdAt(now).updatedBy(9L).updatedAt(now).build();
        // 供给事务与商品编辑均为生产READ_COMMITTED协议；真实服务取得SKU行锁后才写供给引用。
        var supplyTransaction = new TransactionTemplate(context.getBean("supplyChainTransactionManager", PlatformTransactionManager.class));
        supplyTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var supplyInserted = new CountDownLatch(1);
        var editingAtSkuLock = new CountDownLatch(1);
        var supplyExecutor = Executors.newSingleThreadExecutor();
        Thread editingThread = Thread.currentThread();
        sqlBarrier.use(new DeterministicSqlInterceptor.Hook() {
            @Override
            public void before(String statement, String sql, Object parameters) {
                if (Thread.currentThread() == editingThread
                        && statement.startsWith(PlatformSkuMapper.class.getName() + ".")
                        && sql.toUpperCase(Locale.ROOT).contains("FOR UPDATE")) {
                    // 只在真实SKU加锁SQL前释放屏障，默认Mapper方法最终调用selectList。
                    editingAtSkuLock.countDown();
                }
            }
        });
        try {
            var committedSupply = supplyExecutor.submit(() -> supplyTransaction.execute(transaction -> {
                context.getBean(ProductSupplyShelfService.class).lockSkus(List.of(fixture.sku().getId()));
                context.getBean(SupplierOfferMapper.class).insert(offer);
                Map<String, Object> inserted = jdbc.queryForMap("SELECT * FROM sc_supplier_offer WHERE id=?", offer.getId());
                supplyInserted.countDown();
                try {
                    DeterministicSqlInterceptor.await(editingAtSkuLock);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("供给提交屏障被中断", interrupted);
                }
                return inserted;
            }));
            DeterministicSqlInterceptor.await(supplyInserted);
            // 另一个连接看不到尚未提交的引用，确保用例确实覆盖锁前读取空结果的窗口。
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_offer WHERE platform_sku_id=?",
                    Long.class, fixture.sku().getId())).isZero();
            Map<String, Object> request = Map.of("spuName", "不得提交的并发名称", "brandId", brandId,
                    "primaryCategoryId", categoryId, "sellableCategory", "MOVIE".equals(targetType) ? "MOVIE" : "EQUITY",
                    "productType", targetType, "productClassification", "VIRTUAL_CARD", "fulfillmentType", "DIRECT_RECHARGE",
                    "skus", List.of(Map.of("skuCode", fixture.sku().getSkuCode(), "skuName", "不得提交的并发规格",
                            "faceValue", 100L, "marketPrice", 100L, "suggestedSalePrice", 100L)));

            mvc.perform(put("/supply-chain/products/spus/{spuCode}", spuCode)
                            .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(MOVIE_PRICING_TYPE_CHANGE_BLOCKED.getCode()));

            Map<String, Object> expectedSupply = committedSupply.get(20, TimeUnit.SECONDS);
            assertThat(editingAtSkuLock.getCount()).isZero();
            assertThat(jdbc.queryForMap("SELECT * FROM sc_platform_spu WHERE id=?", fixture.spuId())).isEqualTo(oldSpu);
            assertThat(jdbc.queryForMap("SELECT * FROM sc_platform_sku WHERE id=?", fixture.sku().getId())).isEqualTo(oldSku);
            assertThat(jdbc.queryForMap("SELECT * FROM sc_supplier_offer WHERE id=?", offer.getId())).isEqualTo(expectedSupply);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_offer WHERE platform_sku_id=?",
                    Long.class, fixture.sku().getId())).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_movie_pricing_template WHERE platform_spu_id=?",
                    Long.class, fixture.spuId())).isZero();
            // 消费者仍能读到原类型与原名称，失败的类型编辑不会改变列表分支。
            mvc.perform(get("/supply-chain/products/spus").param("keyword", spuCode))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data.list[0].spuCode").value(spuCode))
                    .andExpect(jsonPath("$.data.list[0].productType").value(sourceType))
                    .andExpect(jsonPath("$.data.list[0].spuName").value(oldSpu.get("spu_name")));
        } finally {
            sqlBarrier.reset();
            editingAtSkuLock.countDown();
            supplyInserted.countDown();
            supplyExecutor.shutdownNow();
            assertThat(supplyExecutor.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    /** 真实数据库迁移、商品写入与列表服务，权限和未调用的评分功能只提供边界依赖。 */
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    @Import({DatabaseConfiguration.class, ProductCenterTestConfiguration.class, ProductCatalogCommandService.class,
            ProductCatalogQueryService.class, ProjectListingQueryService.class, ProjectListingPriceSource.class,
            ProductAdminController.class})
    static class HttpConfiguration {
        /** 使用应用统一序列化，避免测试伪造 HTTP 金额或时间格式。 */
        @Bean
        ObjectMapper objectMapper() {
            AifuliJacksonAutoConfiguration appJackson = new AifuliJacksonAutoConfiguration();
            var builder = Jackson2ObjectMapperBuilder.json();
            appJackson.ldtEpochMillisCustomizer().customize(builder);
            ObjectMapper result = builder.build();
            result.registerModule(appJackson.timestampSupportModuleBean());
            return result;
        }

        /** 外部权限 RPC 授权管理端商品查询与编辑，实际方法安全仍由生产表达式执行。 */
        @Bean
        PermissionCommonApi permissionCommonApi() {
            PermissionCommonApi api = mock(PermissionCommonApi.class);
            when(api.hasAnyPermissions(anyLong(), any(String[].class))).thenReturn(CommonResult.success(true));
            return api;
        }

        /** 复用生产权限服务解析控制器的 @ss 表达式。 */
        @Bean("ss")
        SecurityFrameworkService securityFrameworkService(PermissionCommonApi api) {
            return new SecurityFrameworkServiceImpl(api);
        }

        /** 评分接口不参与类型编辑场景，不为其引入无关应用依赖。 */
        @Bean
        OfferFulfillmentScoreService offerFulfillmentScoreService() {
            return mock(OfferFulfillmentScoreService.class);
        }
    }
}
