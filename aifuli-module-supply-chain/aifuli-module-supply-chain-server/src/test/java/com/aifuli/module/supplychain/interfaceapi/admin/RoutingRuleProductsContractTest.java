package com.aifuli.module.supplychain.interfaceapi.admin;

import com.aifuli.framework.security.core.service.SecurityFrameworkService;
import com.aifuli.framework.common.pojo.PageResult;
import com.aifuli.framework.web.core.handler.GlobalExceptionHandler;
import com.aifuli.module.supplychain.routing.application.RoutingRuleAdminCommandService;
import com.aifuli.module.supplychain.routing.application.RoutingRuleAdminQueryService;
import com.aifuli.module.supplychain.routing.application.RoutingRuleScopeMode;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogQueryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.validation.beanvalidation.MethodValidationPostProcessor;
import jakarta.annotation.Resource;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 两个路由商品GET的真实HTTP绑定及方法权限契约。
 * 设计见 docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#4-http-契约。
 */
@SpringJUnitConfig(RoutingRuleProductsContractTest.Config.class)
class RoutingRuleProductsContractTest {
    @Resource
    private RoutingRuleAdminController controller;
    @Resource
    private RoutingRuleAdminQueryService queries;
    @Resource
    private ProductCatalogQueryService catalog;
    @Resource
    private SecurityFrameworkService security;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        reset(queries, catalog, security);
        when(security.hasAnyPermissions(any(String[].class))).thenReturn(true);
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler("supply-chain-server", null)).build();
    }

    @Test
    void exposesConfiguredProductsResource() throws Exception {
        when(queries.products("RR_A", 12L, 2, 5)).thenReturn(new RoutingRuleAdminQueryService.RoutingRuleProductsView(
                "RR_A", 12L, RoutingRuleScopeMode.SPECIFIED, 7L, List.of()));
        mvc.perform(get("/supply-chain/routing-rules/RR_A/products").param("policyVersionId", "12")
                        .param("pageNo", "2").param("pageSize", "5"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.ruleCode").value("RR_A"))
                .andExpect(jsonPath("$.data.policyVersionId").value(12))
                .andExpect(jsonPath("$.data.productMode").value("SPECIFIED"))
                .andExpect(jsonPath("$.data.total").value(7));
        when(queries.products("GLOBAL_DEFAULT", null, null, null)).thenReturn(
                new RoutingRuleAdminQueryService.RoutingRuleProductsView(
                        "GLOBAL_DEFAULT", 13L, RoutingRuleScopeMode.ALL, null, List.of()));
        var response = mvc.perform(get("/supply-chain/routing-rules/GLOBAL_DEFAULT/products"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.productMode").value("ALL"))
                .andExpect(jsonPath("$.data.list").isEmpty()).andReturn();
        var json = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(response.getResponse().getContentAsByteArray()).get("data");
        assertThat(json.has("total")).isTrue();
        assertThat(json.get("total").isNull()).isTrue();
        verify(queries).products("GLOBAL_DEFAULT", null, null, null);
    }

    @Test
    void repeatedFiltersBindWithoutFallingThroughToRuleDetail() throws Exception {
        when(catalog.routingProductOptions(any())).thenAnswer(invocation -> {
            var query = invocation.getArgument(0, ProductCatalogQueryService.RoutingProductQuery.class);
            assertThat(query.distributorCodes()).containsExactly("A", "B");
            assertThat(query.projectCodes()).containsExactly("P", "P2");
            assertThat(query.productTypeCodes()).containsExactly("VOUCHER", "RECHARGE");
            assertThat(query.keyword()).isEqualTo("名称");
            assertThat(query.pageNo()).isEqualTo(2);
            assertThat(query.pageSize()).isEqualTo(1);
            return new PageResult<>(List.of(), 3L);
        });
        mvc.perform(get("/supply-chain/routing-rules/product-options")
                        .param("distributorCodes", "A", "B").param("projectCodes", "P", "P2")
                        .param("productTypeCodes", "VOUCHER", "RECHARGE").param("keyword", "名称")
                        .param("pageNo", "2").param("pageSize", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.list").isArray());
        verifyNoInteractions(queries);
    }

    @Test
    void bothResourcesRejectOutOfRangePagination() throws Exception {
        for (String resource : List.of("product-options", "RR_A/products")) {
            for (String[] invalid : List.of(new String[]{"pageNo", "0"}, new String[]{"pageSize", "0"},
                    new String[]{"pageSize", "101"})) {
                mvc.perform(get("/supply-chain/routing-rules/" + resource).param(invalid[0], invalid[1]))
                        .andExpect(jsonPath("$.code").value(400));
            }
        }
        verifyNoInteractions(queries, catalog);
    }

    @Test
    void routingQueryPermissionIsRequiredForBothResources() throws Exception {
        when(security.hasAnyPermissions(any(String[].class))).thenReturn(false);
        for (String resource : List.of("product-options", "RR_A/products")) {
            mvc.perform(get("/supply-chain/routing-rules/" + resource))
                    .andExpect(jsonPath("$.code").value(403));
        }
        verifyNoInteractions(queries, catalog);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    @Import(RoutingRuleAdminController.class)
    static class Config {
        @Bean
        static MethodValidationPostProcessor methodValidationPostProcessor() {
            return new MethodValidationPostProcessor();
        }

        @Bean
        RoutingRuleAdminCommandService commands() {
            return mock(RoutingRuleAdminCommandService.class);
        }

        @Bean
        RoutingRuleAdminQueryService queries() {
            return mock(RoutingRuleAdminQueryService.class);
        }

        @Bean
        ProductCatalogQueryService catalog() {
            return mock(ProductCatalogQueryService.class);
        }

        @Bean
        com.aifuli.module.supplychain.tradecore.catalog.pricing.SuggestedSalePriceResolver prices() {
            return mock(com.aifuli.module.supplychain.tradecore.catalog.pricing.SuggestedSalePriceResolver.class);
        }

        @Bean
        com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProjectMapper projects() {
            return mock(com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProjectMapper.class);
        }

        @Bean("ss")
        SecurityFrameworkService security() {
            var service = mock(SecurityFrameworkService.class);
            when(service.hasAnyPermissions(any(String[].class))).thenReturn(true);
            return service;
        }
    }
}
