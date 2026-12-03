package com.aifuli.module.supplychain.interfaceapi.admin;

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

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 通过实际生成的 Swagger 文档校验订单外呼摘要与授权原文可以独立对接。 */
class OrderRouteRecordOpenApiContractTest {

    @Test
    void generatedDocumentGuidesSummaryToAuthorizedPayloadAndMatchesWireTypes() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(OrderRouteOpenApiConfiguration.class);
            context.refresh();
            var mvc = MockMvcBuilders.webAppContextSetup(context).build();
            var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
            var document = new ObjectMapper().readTree(result.getResponse().getContentAsByteArray());
            String routePath = "/supply-chain/order-views/{orderNo}/route-record";
            var summary = document.path("paths").path(routePath).path("get");
            var payload = document.path("paths").path(routePath + "/calls/{callId}/payload").path("get");
            assertThat(summary.path("description").asText()).contains("steps[].calls", "固定为 `null`", "查看原文");
            assertThat(payload.path("description").asText())
                    .contains("steps[].calls[].callId", "supply-chain:order-route-payload:query", "Base64", "no-store");

            var summaryResponse = summary.at("/responses/200/content/*~1*");
            var payloadResponse = payload.at("/responses/200/content/*~1*");
            String summaryRef = summaryResponse.at("/schema/$ref").asText();
            String payloadRef = payloadResponse.at("/schema/$ref").asText();
            assertThat(summaryRef).as("路由概要响应：%s", summary.at("/responses/200"))
                    .isEqualTo("#/components/schemas/CommonResultOrderRouteRecordView");
            assertThat(payloadRef).as("外呼原文响应：%s", payload.at("/responses/200"))
                    .isEqualTo("#/components/schemas/CommonResultListPayloadView");
            assertThat(document.at(summaryRef.substring(1)).at("/properties/data/$ref").asText()).endsWith("/OrderRouteRecordView");
            var payloadData = document.at(payloadRef.substring(1)).at("/properties/data");
            assertThat(payloadData.path("type").asText()).isEqualTo("array");
            assertThat(payloadData.at("/items/$ref").asText()).endsWith("/PayloadView");

            var schemas = document.at("/components/schemas");
            assertThat(schemas.at("/RouteStep/properties/time/format").asText()).isEqualTo("int64");
            assertThat(schemas.at("/CallSummary/properties/startedAt/format").asText()).isEqualTo("int64");
            assertThat(schemas.at("/PayloadView/properties/bytes/format").asText()).isEqualTo("byte");

            // Knife4j 4.5.0 忽略未设置 summary 的命名示例，导致操作详情渲染中断。
            assertThat(summaryResponse.at("/examples/单次外呼摘要/summary").asText()).isNotBlank();
            assertThat(payloadResponse.at("/examples/按方向返回载荷/summary").asText()).isNotBlank();
            var summaryExample = summaryResponse.at("/examples/单次外呼摘要/value");
            var call = summaryExample.at("/data/steps/0/calls/0");
            assertThat(summaryExample.at("/data/steps/0/request").isNull()).isTrue();
            assertThat(call.path("startedAt").isIntegralNumber()).isTrue();
            assertThat(payload.path("parameters").findValuesAsText("example"))
                    .containsExactlyInAnyOrder(summaryExample.at("/data/orderNo").asText(), call.path("callId").asText());
            var payloadExample = payloadResponse.at("/examples/按方向返回载荷/value/data");
            assertThat(payloadExample.findValuesAsText("direction")).containsExactly("REQUEST", "RESPONSE");
            assertThat(new String(Base64.getDecoder().decode(payloadExample.get(0).path("bytes").asText()),
                    StandardCharsets.UTF_8)).isEqualTo("demo-request");
            assertThat(payloadExample.get(1).path("status").asText()).isEqualTo(call.path("responseStatus").asText());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import({SpringDocConfiguration.class, SpringDocConfigProperties.class, SpringDocWebMvcConfiguration.class})
    static class OrderRouteOpenApiConfiguration {
        @Bean
        OrderViewController orderViewController() {
            return new OrderViewController(null);
        }
    }
}
