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
import com.aifuli.module.supplychain.testsupport.ProductCenterTestConfiguration;
import com.aifuli.module.supplychain.tradecore.catalog.application.BrandAdminService;
import com.aifuli.module.supplychain.tradecore.catalog.application.CategoryCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogQueryService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingPriceSource;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingQueryService;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BrandMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProductCategoryMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingMySqlTestSupport;
import com.aifuli.module.supplychain.tradecore.supply.application.OfferFulfillmentScoreService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

import java.util.List;
import java.util.Map;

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
    /** 请求与响应复用生产金额、长整型和时间序列化约定。 */
    private ObjectMapper mapper;
    /** HTTP 只替换权限 RPC，商品保存、引用校验与查询均调用真实服务。 */
    private MockMvc mvc;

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
