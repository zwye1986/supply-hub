package com.aifuli.module.supplychain.interfaceapi.admin;

import com.aifuli.framework.web.core.handler.GlobalExceptionHandler;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminCommandService;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminQueryService;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminQueryService.ProjectDetail;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminQueryService.ProjectDetailV2;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminQueryService.ProjectListItem;
import com.aifuli.module.supplychain.interfaceapi.admin.ProjectAdminController.ProjectProductsPageResponse;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingQueryService.ProjectListingListItem;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingQueryService.ProjectPricingConfigView;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericBatchPricingService.ProjectOverrides;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.FormulaRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.HideRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.ServiceFeeRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.TaxMetadata;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.models.media.Schema;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.lang.reflect.Method;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ENUM_NOT_OPEN;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * 项目管理端 REST：名词资源、无开票/create/page、详情不返回 app 密钥。
 * 设计见 {@code docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#71-档案}。
 */
class ProjectAdminRestContractTest {

    @Test
    void oldArchiveWritesAreDeprecated() throws Exception {
        assertThat(ProjectAdminController.class.getMethod("create", ProjectAdminController.ProjectSaveReqVO.class)
                .getAnnotation(Operation.class).deprecated()).isTrue();
        assertThat(ProjectAdminController.class.getMethod("update", String.class,
                ProjectAdminController.ProjectSaveReqVO.class).getAnnotation(Operation.class).deprecated()).isTrue();
    }

    /** 项目商品的类型筛选必须由服务端分页接口接收，不能只过滤当前页。 */
    @Test
    void projectProductsAcceptProductTypeFilter() {
        Method method = Arrays.stream(ProjectAdminController.class.getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals("pageProducts"))
                .findFirst().orElseThrow();
        assertThat(method.getParameters()).anySatisfy(parameter -> {
            assertThat(parameter.getType()).isEqualTo(List.class);
            assertThat(parameter.getAnnotation(RequestParam.class)).isNotNull();
        });
    }

    /** view=simple 分支必须把 buyerCode 透传给查询服务，不得提前返回时丢参（2026-11-17 修复）。 */
    @Test
    void simpleViewPassesBuyerCodeToQueryService() {
        com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminQueryService queries =
                mock(com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminQueryService.class);
        ProjectAdminController controller = new ProjectAdminController(
                mock(com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminCommandService.class),
                queries,
                mock(com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService.class),
                mock(com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingQueryService.class),
                mock(com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericBatchPricingService.class),
                mock(com.aifuli.module.supplychain.tradecore.catalog.application.BuyerSelectionCatalogAdminCoordinator.class));

        controller.page(null, null, null, "BYR_012", null, null, null, "simple", null, null);

        verify(queries).listSimple(null, null, "BYR_012");
    }

    private static final Set<String> FORBIDDEN_FRAGMENTS =
            Set.of("invoice", "create", "page", "appKey");
    private static final List<String> ALLOWED_PREFIXES = List.of(
            "", "/{projectCode}",
            "/{projectCode}/products", "/{projectCode}/products/{listingCode}",
            "/{projectCode}/products/pricing/preview", "/{projectCode}/products/pricing");

    @Test
    void mappingsAreNounsUnderProjects() {
        assertThat(ProjectAdminController.class.getAnnotation(RequestMapping.class).value())
                .containsExactly("/supply-chain/projects");
        Tag tag = ProjectAdminController.class.getAnnotation(Tag.class);
        assertThat(tag).isNotNull();
        assertThat(tag.name()).isEqualTo("管理后台 - 供应链项目");
        for (Method method : ProjectAdminController.class.getDeclaredMethods()) {
            if (method.isSynthetic() || !hasHttpMapping(method)) {
                continue;
            }
            assertThat(method.getAnnotation(Operation.class))
                    .as("%s 必须有 @Operation", method.getName())
                    .isNotNull();
            String path = joinedPaths(method);
            for (String fragment : FORBIDDEN_FRAGMENTS) {
                assertThat(path)
                        .as("%s 路径不得含 %s", method.getName(), fragment)
                        .doesNotContain(fragment);
            }
            assertThat(path).doesNotContain("buyers");
            if (!path.isEmpty()) {
                assertThat(ALLOWED_PREFIXES)
                        .as("%s 路径 %s 必须是允许的名词子资源", method.getName(), path)
                        .contains(path);
            }
        }
        boolean hasBuyerProjects = Arrays.stream(ProjectAdminController.class.getDeclaredMethods())
                .anyMatch(method -> joinedPaths(method).contains("/buyers/"));
        assertThat(hasBuyerProjects).isFalse();
    }

    @Test
    void detailJsonDoesNotContainAppSecrets() throws Exception {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        ProjectDetail detail = new ProjectDetail(
                1L, "PRJ_1", "福利项目", "ACTIVE", "BYR_A", "一级",
                "EMPLOYEE_BENEFIT", LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30),
                "DISTRIBUTOR", "说明", "MANAGED", 0, 0, List.of(), "BYR_A", "一级");
        String json = mapper.writeValueAsString(detail);
        assertThat(json).doesNotContain("appKey", "appId");
        assertThat(json).contains("projectCode").contains("skuCount").contains("projectPriceSkuCount");
        assertThat(json).doesNotContain("invoice").doesNotContain("\"create\"").doesNotContain("\"page\"");
    }

    @Test
    void v2DetailSerializesOnlyTheArrayType() throws Exception {
        ObjectMapper mapper = new ObjectMapper().enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        ProjectDetail detail = new ProjectDetail(1L, "PRJ_1", "多选项目", "ACTIVE", "BYR_A", "一级",
                "POINTS_REDEMPTION", null, null, "DISTRIBUTOR", null, "MANAGED", 0, 0, List.of(), "BYR_A", "一级");
        var types = List.of("POINTS_REDEMPTION", "HOLIDAY_BENEFIT");
        var json = mapper.readTree(mapper.writeValueAsString(new ProjectDetailV2(detail, types)));
        assertThat(json.path("projectCode").asText()).isEqualTo("PRJ_1");
        assertThat(json.path("projectType")).isEqualTo(mapper.<com.fasterxml.jackson.databind.JsonNode>valueToTree(types));
    }

    @Test
    void v2RequestDistinguishesOmissionFromClearing() throws Exception {
        var reader = new ObjectMapper().readerFor(ProjectArchiveV2Controller.SaveRequest.class);
        ProjectArchiveV2Controller.SaveRequest omitted = reader.readValue("{}");
        ProjectArchiveV2Controller.SaveRequest cleared = reader.readValue("{\"projectType\":[]}");
        assertThat(omitted.getProjectType()).isNull();
        assertThat(cleared.getProjectType()).isEmpty();
    }

    @Test
    void v2WritesReturnEnumErrorForMalformedProjectTypes() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new ProjectArchiveV2Controller(
                        mock(ProjectAdminCommandService.class), mock(ProjectAdminQueryService.class)))
                .setControllerAdvice(new GlobalExceptionHandler("supply-chain-server", null)).build();
        for (String invalid : List.of("null", "\"OTHER\"", "[1]", "[null]")) {
            String body = """
                    {"projectName":"福利项目","buyerCode":"BYR_A","projectType":%s}
                    """.formatted(invalid);
            for (var request : List.of(post("/supply-chain/v2/projects"), put("/supply-chain/v2/projects/PRJ_A"))) {
                mvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(body))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(ENUM_NOT_OPEN.getCode()));
            }
        }
    }

    @Test
    void projectPageRowsExposeSkuAndPricingCoverageCounts() {
        ObjectMapper mapper = new ObjectMapper();
        Set<String> propertyNames = mapper.getSerializationConfig()
                .introspect(mapper.constructType(ProjectListItem.class))
                .findProperties().stream().map(property -> property.getName())
                .collect(Collectors.toSet());
        assertThat(propertyNames).contains("skuCount", "projectPriceSkuCount");
    }

    /** 项目查询权限即可获取关联分销商的类型按钮选项。 */
    @Test
    void projectDetailExposesBuyerProductTypes() {
        ObjectMapper mapper = new ObjectMapper();
        Set<String> propertyNames = mapper.getSerializationConfig()
                .introspect(mapper.constructType(ProjectDetail.class))
                .findProperties().stream().map(property -> property.getName())
                .collect(Collectors.toSet());
        assertThat(propertyNames).contains("productTypes");
    }

    /** 项目商品列表将 SKU 销售建议价与 B 端项目调价基数分开回显。 */
    @Test
    void productPageHasDistinctSaleSuggestionAndPlatformBaseFields() {
        ObjectMapper mapper = new ObjectMapper();
        Set<String> propertyNames = mapper.getSerializationConfig()
                .introspect(mapper.constructType(ProjectListingListItem.class))
                .findProperties().stream().map(property -> property.getName())
                .collect(Collectors.toSet());

        assertThat(propertyNames).contains("spuCode", "spuName", "productType", "productTypeName",
                "productClassification", "categoryName", "marketPriceCents",
                "suggestPriceCents", "suggestedSalePriceCents",
                "platformBasePriceCents", "distPriceCents", "finalPriceCents", "priceSourceName", "projectPricingConfig", "pricingRule");
    }

    /** 验证 Knife4j 能从接口响应一路展开到五组配置及子字段，且文档字段与实际 JSON 一致。 */
    @Test
    @SuppressWarnings("rawtypes")
    void productPageDocumentsConcreteResponseAndEveryNestedField() throws Exception {
        Method method = ProjectAdminController.class.getDeclaredMethod("pageProducts",
                String.class, Integer.class, Integer.class, List.class);
        Operation operation = method.getAnnotation(Operation.class);
        assertThat(operation.responses()).hasSize(1);
        assertThat(operation.responses()[0].content()[0].schema().implementation())
                .isEqualTo(ProjectProductsPageResponse.class);

        Map<String, Schema> schemas = ModelConverters.getInstance().readAll(ProjectProductsPageResponse.class);
        Schema<?> response = schemas.get("ProjectProductsPageResponse");
        assertDescriptions(schemas, response, "code", "msg", "data");
        Schema<?> page = referencedSchema(schemas, response.getProperties().get("data"));
        assertDescriptions(schemas, page, "total", "list");
        Schema<?> row = referencedSchema(schemas, page.getProperties().get("list").getItems());
        assertThat(row.getProperties()).containsKeys("listingCode", "platformSkuCode", "skuName",
                "spuCode", "spuName", "productType", "productTypeName",
                "productClassification", "categoryName", "marketPriceCents",
                "suggestPriceCents", "suggestedSalePriceCents", "platformBasePriceCents",
                "distPriceCents", "projectPriceCents", "finalPriceCents", "priceSource", "priceSourceName",
                "projectPriceCovered", "projectPricingConfig");
        assertThat(row.getProperties().get("priceSourceName").getType()).isEqualTo("string");
        assertThat(row.getProperties().get("priceSourceName").getDescription()).contains("项目", "分销商");
        assertThat(row.getProperties()).containsKey("pricingRule");
        assertThat(row.getProperties().get("pricingRule").getType()).isEqualTo("string");
        assertThat(row.getProperties().get("pricingRule").getReadOnly()).isTrue();
        assertThat(row.getProperties().get("pricingRule").getNullable()).isTrue();
        assertThat(row.getProperties().get("pricingRule").getDescription()).contains("固定为空", "distributionInherited=false");
        assertThat(row.getProperties().keySet())
                .containsExactlyInAnyOrderElementsOf(jsonProperties(ProjectListingListItem.class));
        row.getProperties().forEach((name, property) -> assertDescriptions(schemas, row, name));

        Schema<?> config = referencedSchema(schemas, row.getProperties().get("projectPricingConfig"));
        assertThat(row.getProperties().get("projectPricingConfig").getType()).isNotEqualTo("null");
        assertThat(config.getDescription()).contains("Inherited=true", "null", "覆盖规则");
        assertThat(Arrays.stream(ProjectListingListItem.class.getRecordComponents())
                .filter(component -> component.getName().equals("projectPricingConfig"))
                .findFirst().orElseThrow().getType()).isEqualTo(ProjectPricingConfigView.class);
        assertDescriptions(schemas, config, "distributionInherited", "distributionRule", "salesInherited", "salesRule",
                "serviceFeeInherited", "serviceFeeRule", "hideInherited", "hideRule",
                "taxInherited", "taxMetadata");
        assertThat(((Schema<?>) config.getProperties().get("distributionInherited")).getDescription())
                .contains("true", "false", "distributionRule");
        assertThat(referencedSchema(schemas, config.getProperties().get("taxMetadata")).getDescription())
                .contains("null", "不参与价格计算");
        assertThat(config.getProperties().keySet())
                .containsExactlyInAnyOrderElementsOf(jsonProperties(ProjectOverrides.class));
        for (String field : List.of("distributionRule", "salesRule", "serviceFeeRule", "hideRule", "taxMetadata")) {
            assertThat(config.getProperties().get(field).getType()).as(field + " OpenAPI type")
                    .isNotEqualTo("null");
            Schema<?> nested = referencedSchema(schemas, config.getProperties().get(field));
            nested.getProperties().forEach((name, property) -> assertDescriptions(schemas, nested, name));
            Class<?> persistedType = switch (field) {
                case "distributionRule", "salesRule" -> FormulaRule.class;
                case "serviceFeeRule" -> ServiceFeeRule.class;
                case "hideRule" -> HideRule.class;
                case "taxMetadata" -> TaxMetadata.class;
                default -> throw new IllegalStateException("unexpected pricing group " + field);
            };
            assertThat(nested.getProperties().keySet())
                    .containsExactlyInAnyOrderElementsOf(jsonProperties(persistedType));
        }
        Schema<?> formula = referencedSchema(schemas, config.getProperties().get("distributionRule"));
        assertThat(formula.getDescription()).contains("percentage", "operator", "operand", "DIRECT_MARKET_PRICE");
        assertThat(((Schema<?>) formula.getProperties().get("base")).getDescription())
                .contains("MARKET_PRICE", "SUGGESTED_SALE_PRICE", "SUPPLY_PRICE");
        assertThat(((Schema<?>) formula.getProperties().get("operand")).getDescription())
                .contains("元", "系数", "DIVIDE");
        Schema<?> serviceFee = referencedSchema(schemas, config.getProperties().get("serviceFeeRule"));
        assertThat(serviceFee.getDescription()).contains("商品小计");
        assertThat(((Schema<?>) serviceFee.getProperties().get("hideCopy")).getDescription())
                .contains("不影响费用金额");
        Schema<?> hide = referencedSchema(schemas, config.getProperties().get("hideRule"));
        assertThat(((Schema<?>) hide.getProperties().get("distributionThresholdPercent")).getDescription())
                .contains("0 到 100");
        Schema<?> tax = referencedSchema(schemas, config.getProperties().get("taxMetadata"));
        assertThat(((Schema<?>) tax.getProperties().get("taxRateCode")).getDescription())
                .contains("supply_chain_tax_rate", "NON_TAXABLE");
        assertThat(schemas).containsKey(ProjectPricingConfigView.class.getSimpleName());
    }


    private static Set<String> jsonProperties(Class<?> type) {
        ObjectMapper mapper = new ObjectMapper();
        return mapper.getSerializationConfig().introspect(mapper.constructType(type))
                .findProperties().stream().map(property -> property.getName())
                .collect(Collectors.toSet());
    }

    @SuppressWarnings("rawtypes")
    private static void assertDescriptions(Map<String, Schema> schemas, Schema<?> schema, String... names) {
        assertThat(schema).isNotNull();
        assertThat(schema.getProperties()).containsKeys(names);
        for (String name : names) {
            Schema<?> property = (Schema<?>) schema.getProperties().get(name);
            String description = property.getDescription();
            if ((description == null || description.isBlank()) && property.get$ref() != null) {
                description = referencedSchema(schemas, property).getDescription();
            }
            assertThat(description)
                    .as("%s.%s", schema.getName(), name).isNotBlank();
        }
    }

    @SuppressWarnings("rawtypes")
    private static Schema<?> referencedSchema(Map<String, Schema> schemas, Schema<?> reference) {
        assertThat(reference).isNotNull();
        assertThat(reference.get$ref()).isNotBlank();
        String name = reference.get$ref().substring(reference.get$ref().lastIndexOf('/') + 1);
        Schema<?> schema = schemas.get(name);
        assertThat(schema).as("OpenAPI schema %s", name).isNotNull();
        return schema;
    }

    private static boolean hasHttpMapping(Method method) {
        return method.getAnnotation(RequestMapping.class) != null
                || method.getAnnotation(GetMapping.class) != null
                || method.getAnnotation(PostMapping.class) != null
                || method.getAnnotation(PatchMapping.class) != null
                || method.getAnnotation(PutMapping.class) != null
                || method.getAnnotation(DeleteMapping.class) != null;
    }

    private static String joinedPaths(Method method) {
        GetMapping get = method.getAnnotation(GetMapping.class);
        if (get != null) {
            return String.join(",", get.value());
        }
        PostMapping post = method.getAnnotation(PostMapping.class);
        if (post != null) {
            return String.join(",", post.value());
        }
        PatchMapping patch = method.getAnnotation(PatchMapping.class);
        if (patch != null) {
            return String.join(",", patch.value());
        }
        PutMapping put = method.getAnnotation(PutMapping.class);
        if (put != null) {
            return String.join(",", put.value());
        }
        DeleteMapping delete = method.getAnnotation(DeleteMapping.class);
        if (delete != null) {
            return String.join(",", delete.value());
        }
        return "";
    }
}
