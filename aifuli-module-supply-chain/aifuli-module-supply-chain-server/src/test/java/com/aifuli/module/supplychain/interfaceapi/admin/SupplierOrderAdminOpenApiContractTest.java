package com.aifuli.module.supplychain.interfaceapi.admin;

import com.aifuli.module.supplychain.border.order.application.SupplierOrderAdminQueryService.SupplierOrderView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 供应商订单详情主图的实际 OpenAPI 契约，防止只写字段却未进入在线文档。
 * 设计见 docs/superpowers/specs/2026-09-21-supplier-order-admin-readonly-design.md#41-详情商品主图2026-11-30已确认。
 */
class SupplierOrderAdminOpenApiContractTest {

    @Test
    void orderListsAndExportDocumentProductTypeFilter() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(SupplierOrderOpenApiConfiguration.class);
            context.refresh();
            var mvc = MockMvcBuilders.webAppContextSetup(context).build();
            var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
            var paths = new ObjectMapper().readTree(result.getResponse().getContentAsByteArray()).path("paths");
            for (String path : new String[]{"/supply-chain/order-views", "/supply-chain/order-views/export",
                    "/supply-chain/supplier-orders"}) {
                assertThat(paths.path(path).path("get").path("parameters")).as(path).anySatisfy(parameter -> {
                    assertThat(parameter.path("name").asText()).isEqualTo("orderType");
                    assertThat(parameter.path("description").asText()).contains("商品类型", "typeCode");
                    assertThat(parameter.path("required").asBoolean()).isFalse();
                    assertThat(parameter.path("schema").path("type").asText())
                            .isEqualTo(path.endsWith("supplier-orders") ? "string" : "array");
                });
            }
        }
    }

    @Test
    void detailResponseDocumentsCurrentSkuMainImage() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(SupplierOrderOpenApiConfiguration.class);
            context.refresh();
            var mvc = MockMvcBuilders.webAppContextSetup(context).build();
            var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
            var document = new ObjectMapper().readTree(result.getResponse().getContentAsByteArray());
            assertThat(document.path("paths").has("/supply-chain/supplier-orders/{bOrderNo}"))
                    .as("文档路径：%s", document.path("paths").properties().toString()).isTrue();
            var responseSchema = document.path("paths").path("/supply-chain/supplier-orders/{bOrderNo}")
                    .path("get").path("responses").path("200").path("content").path("*/*")
                    .path("schema").path("$ref").asText();
            String viewSchemaName = SupplierOrderView.class.getSimpleName();
            assertThat(responseSchema).as("详情200响应：%s", document.path("paths")
                    .path("/supply-chain/supplier-orders/{bOrderNo}").path("get").path("responses").path("200"))
                    .endsWith("/CommonResult" + viewSchemaName);
            var dataSchema = document.path("components").path("schemas")
                    .path("CommonResult" + viewSchemaName).path("properties").path("data");
            assertThat(dataSchema.path("$ref").asText()).endsWith("/" + viewSchemaName);

            JsonNode mainImage = document.path("components").path("schemas").path(viewSchemaName)
                    .path("properties").path("mainImageUrl");
            assertThat(mainImage.isObject()).as("详情响应必须声明 mainImageUrl").isTrue();
            assertThat(mainImage.path("type").asText()).isEqualTo("string");
            assertThat(mainImage.path("description").asText())
                    .contains("SKU主图地址", "当前平台SKU", "为空");
            assertThat(document.path("paths").path("/supply-chain/supplier-orders/{bOrderNo}")
                    .path("get").path("description").asText()).contains("mainImageUrl");
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import({SpringDocConfiguration.class, SpringDocConfigProperties.class, SpringDocWebMvcConfiguration.class})
    static class SupplierOrderOpenApiConfiguration {
        @Bean
        OrderViewController orderViewController() {
            return new OrderViewController(null);
        }

        @Bean
        SupplierOrderAdminController supplierOrderAdminController() {
            // 仅生成文档，不执行查询或加载数据库。
            return new SupplierOrderAdminController(null);
        }
    }
}
