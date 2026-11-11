package com.aifuli.module.supplychain.interfaceapi.admin;

import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerAdminCommandService.UpdateBuyerCommand;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerAdminCommandService;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerAdminQueryService;
import com.aifuli.framework.jackson.config.AifuliJacksonAutoConfiguration;
import com.aifuli.framework.common.enums.UserTypeEnum;
import com.aifuli.framework.security.core.LoginUser;
import com.aifuli.framework.security.core.util.SecurityFrameworkUtils;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.mockito.ArgumentCaptor;
import com.aifuli.module.supplychain.interfaceapi.admin.BuyerAdminController.BuyerPageResponse;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerAdminQueryService.BuyerChildItem;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerAdminQueryService.BuyerDetail;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerAdminQueryService.BuyerListItem;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerAdminQueryService.ProductTypeItem;
import com.aifuli.module.supplychain.tradecore.catalog.application.BuyerProductQueryService.BuyerProductListItem;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.models.media.Schema;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/**
 * 分销商管理端 REST：名词资源、开票为 /{buyerCode}/invoice、无 create/page/get/status/batch 路径、无 projects 子资源。
 * 设计见 {@code docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#62-列表与档案}
 * 与 {@code docs/superpowers/specs/2026-09-07-供应链管理端开票信息设计.md}。
 */
class BuyerAdminRestContractTest {

    /** 原 PUT JSON 无需新增版本字段；同时校验登录操作人和链路编号进入内部命令。 */
    @ParameterizedTest
    @ValueSource(strings = {"9999900", "0", "null", "ABSENT"})
    void updateKeepsBalanceJsonContract(String balance) throws Exception {
        var commands = mock(BuyerAdminCommandService.class);
        var controller = new BuyerAdminController(commands, null, null, null, null, null, null);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        var user = new LoginUser();
        user.setId(8L);
        user.setUserType(UserTypeEnum.ADMIN.getValue());
        SecurityFrameworkUtils.setLoginUser(user, new MockHttpServletRequest());
        try {
            String body = "{\"buyerName\":\"测试分销商\""
                    + ("ABSENT".equals(balance) ? "" : ",\"openingBalanceCents\":" + balance) + "}";
            mvc.perform(put("/supply-chain/buyers/BYR_011")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data").value(true));
            var captured = ArgumentCaptor.forClass(UpdateBuyerCommand.class);
            verify(commands).update(captured.capture());
            var command = captured.getValue();
            assertThat(command.buyerCode()).isEqualTo("BYR_011");
            assertThat(command.openingBalanceCents()).isEqualTo(
                    "null".equals(balance) || "ABSENT".equals(balance) ? null : Long.valueOf(balance));
            assertThat(command.operatorId()).isEqualTo(8L);
            assertThat(command.traceId()).isNotBlank();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void updateRejectsNegativeTargetAtHttpBoundary() throws Exception {
        var commands = mock(BuyerAdminCommandService.class);
        var mvc = MockMvcBuilders
                .standaloneSetup(new BuyerAdminController(commands, null, null, null, null, null, null)).build();
        mvc.perform(put("/supply-chain/buyers/BYR_011")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"buyerName\":\"测试分销商\",\"openingBalanceCents\":-1}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(commands);
    }

    /** 项目选品搜索框与类目下拉均由服务端分页接口接收。 */
    @Test
    void buyerProductPageAcceptsKeywordAndCategoryCode() {
        Method method = Arrays.stream(BuyerAdminController.class.getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals("pageProducts"))
                .findFirst().orElseThrow();
        assertThat(Arrays.stream(method.getParameters()).map(parameter -> parameter.getName()).toList())
                .contains("keyword", "categoryCode");
    }

    private static final Set<String> FORBIDDEN_FRAGMENTS =
            Set.of("create", "page", "get", "status", "batch", "projects");
    private static final List<String> ALLOWED_PREFIXES = List.of(
            "", "/{buyerCode}", "/{buyerCode}/children",
            "/{buyerCode}/products", "/{buyerCode}/products/{buyerProductCode}",
            "/{buyerCode}/products/pricing/preview", "/{buyerCode}/products/pricing",
            "/{buyerCode}/invoice", "/{buyerCode}/products/{buyerProductCode}/acceptance-catalog/recalculate");

    @Test
    void acceptanceCatalogFieldsAreReadOnlyAndRecalculationUsesBuyerUpdatePermission() {
        var mapper = new ObjectMapper();
        var fields = mapper.getSerializationConfig().introspect(mapper.constructType(BuyerProductListItem.class))
                .findProperties().stream().map(property -> property.getName()).collect(Collectors.toSet());
        assertThat(fields).contains("canonicalBuyerSkuCode", "acceptanceListingNo", "managementMode",
                "publicationState", "availabilityStatus", "catalogRefreshReason", "sourceBuyerPricingVersionId",
                "lastEvaluatedAt", "nextEvaluateAt");
        var methods = Arrays.stream(BuyerAdminController.class.getDeclaredMethods())
                .filter(method -> method.getAnnotation(PostMapping.class) != null)
                .filter(method -> Arrays.asList(method.getAnnotation(PostMapping.class).value()).contains(
                        "/{buyerCode}/products/{buyerProductCode}/acceptance-catalog/recalculate")).toList();
        assertThat(methods).hasSize(1);
        assertThat(methods.getFirst().getAnnotation(org.springframework.security.access.prepost.PreAuthorize.class).value())
                .isEqualTo(SupplyChainAdminPermissions.BUYER_UPDATE_EXPRESSION);
        assertThat(methods.getFirst().getParameterCount()).isEqualTo(2);
    }

    @Test
    void mappingsAreNounsUnderBuyers() {
        assertThat(BuyerAdminController.class.getAnnotation(RequestMapping.class).value())
                .containsExactly("/supply-chain/buyers");
        Tag tag = BuyerAdminController.class.getAnnotation(Tag.class);
        assertThat(tag).isNotNull();
        assertThat(tag.name()).isEqualTo("管理后台 - 供应链分销商");
        boolean invoiceGet = false;
        boolean invoicePut = false;
        for (Method method : BuyerAdminController.class.getDeclaredMethods()) {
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
            if (!path.isEmpty()) {
                boolean allowed = ALLOWED_PREFIXES.contains(path);
                assertThat(allowed)
                        .as("%s 路径 %s 必须是允许的名词子资源", method.getName(), path)
                        .isTrue();
            }
            if ("/{buyerCode}/invoice".equals(path)) {
                if (method.getAnnotation(GetMapping.class) != null) {
                    invoiceGet = true;
                }
                if (method.getAnnotation(PutMapping.class) != null) {
                    invoicePut = true;
                }
            }
        }
        assertThat(invoiceGet).isTrue();
        assertThat(invoicePut).isTrue();
    }

    @Test
    void listJsonExposesFrontendAggregationFields() {
        ObjectMapper mapper = new ObjectMapper();
        Set<String> propertyNames = mapper.getSerializationConfig()
                .introspect(mapper.constructType(BuyerListItem.class))
                .findProperties().stream()
                .map(property -> property.getName())
                .collect(Collectors.toSet());

        assertThat(propertyNames).contains(
                "sellableCategories", "productTypes", "projectCount", "skuCount", "cooperationTime", "children");
    }

    /** 项目选品新增销售建议价与 B 端基价时，旧 L1 字段仍留在 JSON 契约中。 */
    @Test
    void productPageKeepsLegacyPriceAndExposesSeparateSaleAndPlatformBasePrices() {
        ObjectMapper mapper = new ObjectMapper();
        Set<String> propertyNames = mapper.getSerializationConfig()
                .introspect(mapper.constructType(BuyerProductListItem.class))
                .findProperties().stream().map(property -> property.getName())
                .collect(Collectors.toSet());

        assertThat(propertyNames).contains("suggestPriceCents", "suggestedSalePriceCents",
                "platformBasePriceCents", "distPriceCents");
    }

    @Test
    void descendantsJsonExposesDistributionHierarchyFields() {
        ObjectMapper mapper = new ObjectMapper();
        Set<String> propertyNames = mapper.getSerializationConfig()
                .introspect(mapper.constructType(BuyerChildItem.class))
                .findProperties().stream()
                .map(property -> property.getName())
                .collect(Collectors.toSet());

        assertThat(propertyNames).containsExactlyInAnyOrder(
                "buyerCode", "buyerName", "distributionLevel", "cooperationModes",
                "projectCount", "status", "createdAt");
    }

    @Test
    void detailJsonUsesOriginalSensitiveFieldNames() {
        ObjectMapper mapper = new ObjectMapper();
        Set<String> propertyNames = mapper.getSerializationConfig()
                .introspect(mapper.constructType(BuyerDetail.class))
                .findProperties().stream()
                .map(property -> property.getName())
                .collect(Collectors.toSet());

        assertThat(propertyNames).contains(
                "legalPersonMobile", "bankAccount", "contacts", "primaryContactMobile");
        assertThat(propertyNames).doesNotContain("legalPersonMobileMasked", "bankAccountMasked");
    }

    /**
     * 详情新增名称不替换编码，真实 HTTP 序列化仍返回毫秒时间戳。
     * 设计见 {@code docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#62-列表与档案}。
     */
    @Test
    void detailHttpReturnsParentNameAndPreservesCodeAndEpochMillis() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules()
                .registerModule(new AifuliJacksonAutoConfiguration().timestampSupportModuleBean());
        BuyerDetail detail = mapper.convertValue(Map.of(
                "buyerCode", "BYR_CHILD", "parentBuyerCode", "BYR_PARENT",
                "parentBuyerName", "直属上级名称", "cooperationStartedAt", 1792488521812L,
                "idFrontFileKey", "identity/front-a.png", "idBackFileKey", "identity/back-b.jpg"), BuyerDetail.class);
        var queries = mock(BuyerAdminQueryService.class);
        when(queries.get("BYR_CHILD")).thenReturn(detail);
        var controller = new BuyerAdminController(null, queries, null, null, null, null, null);
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper)).build();

        mvc.perform(get("/supply-chain/buyers/BYR_CHILD"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parentBuyerName").value("直属上级名称"))
                .andExpect(jsonPath("$.data.parentBuyerCode").value("BYR_PARENT"))
                .andExpect(jsonPath("$.data.idFrontFileKey").value("identity/front-a.png"))
                .andExpect(jsonPath("$.data.idBackFileKey").value("identity/back-b.jpg"))
                .andExpect(jsonPath("$.data.cooperationStartedAt").value(1792488521812L));
        Schema<?> schema = ModelConverters.getInstance().readAll(BuyerDetail.class).get("BuyerDetail");
        Schema<?> parentName = schema.getProperties().get("parentBuyerName");
        assertThat(parentName.getType()).isEqualTo("string");
        assertThat(parentName.getReadOnly()).isTrue();
        assertThat(schema.getProperties().get("idFrontFileKey").getType()).isEqualTo("string");
        assertThat(schema.getProperties().get("idBackFileKey").getType()).isEqualTo("string");
    }

    @Test
    void detailJsonExposesProjectAndSkuCounts() {
        ObjectMapper mapper = new ObjectMapper();
        Set<String> propertyNames = mapper.getSerializationConfig()
                .introspect(mapper.constructType(BuyerDetail.class)).findProperties().stream()
                .map(property -> property.getName()).collect(Collectors.toSet());

        assertThat(propertyNames).contains("projectCount", "skuCount");
    }

    @Test
    @SuppressWarnings("rawtypes")
    void detailDocumentsCurrentBuyerReadOnlyCountsForSwagger() throws Exception {
        Operation operation = BuyerAdminController.class.getDeclaredMethod("get", String.class)
                .getAnnotation(Operation.class);
        assertThat(operation.description()).contains("projectCount", "skuCount", "不含下级");
        Schema<?> detailSchema = ModelConverters.getInstance().readAll(BuyerDetail.class).get("BuyerDetail");
        assertThat(detailSchema).isNotNull();
        assertThat(detailSchema.getProperties()).containsKeys("projectCount", "skuCount");
        Schema<?> projectCount = detailSchema.getProperties().get("projectCount");
        Schema<?> skuCount = detailSchema.getProperties().get("skuCount");
        assertThat(projectCount.getDescription()).isEqualTo("当前分销商未归档关联项目数，不含下级，无关联时为0，只读");
        assertThat(skuCount.getDescription()).isEqualTo("当前分销商有效分销商品SKU数，已移除不计入，不含下级，无关联时为0，只读");
        for (Schema<?> count : List.of(projectCount, skuCount)) {
            assertThat(count.getType()).isEqualTo("integer");
            assertThat(count.getFormat()).isEqualTo("int64");
            assertThat(count.getReadOnly()).isTrue();
        }
    }

    @Test
    void detailProductTypesExposeIdAndName() {
        ObjectMapper mapper = new ObjectMapper();
        Set<String> propertyNames = mapper.getSerializationConfig()
                .introspect(mapper.constructType(ProductTypeItem.class))
                .findProperties().stream()
                .map(property -> property.getName())
                .collect(Collectors.toSet());

        assertThat(propertyNames).containsExactlyInAnyOrder("id", "name");
    }

    @Test
    @SuppressWarnings("rawtypes")
    void pageDocumentsConcreteBuyerListResponseForSwagger() {
        Method pageMethod = Arrays.stream(BuyerAdminController.class.getDeclaredMethods())
                .filter(method -> method.getName().equals("page"))
                .findFirst()
                .orElseThrow();
        Operation operation = pageMethod.getAnnotation(Operation.class);
        assertThat(operation.responses()).hasSize(1);
        assertThat(operation.responses()[0].content()).hasSize(1);
        assertThat(operation.responses()[0].content()[0].schema().implementation())
                .isEqualTo(BuyerPageResponse.class);

        Map<String, Schema> schemas = ModelConverters.getInstance().readAll(BuyerPageResponse.class);
        Schema<?> responseSchema = schemas.get("BuyerPageResponse");
        assertThat(responseSchema).isNotNull();
        Schema<?> pageSchema = referencedSchema(schemas, responseSchema.getProperties().get("data"));
        Schema<?> itemSchema = referencedSchema(schemas, pageSchema.getProperties().get("list").getItems());

        assertThat(itemSchema.getProperties()).containsKeys(
                "productTypes", "projectCount", "skuCount", "cooperationTime", "children");
        assertThat(itemSchema.getProperties().get("productTypes").getDescription()).isEqualTo("本级及可见下级商品类型并集");
        assertThat(itemSchema.getProperties().get("projectCount").getDescription())
                .isEqualTo("当前分销商未归档关联项目数，不含下级，无关联时为0，只读");
        assertThat(itemSchema.getProperties().get("skuCount").getDescription()).isEqualTo("本级及可见下级有效分销商品数合计");
        assertThat(itemSchema.getProperties().get("children").getDescription())
                .isEqualTo("直属下级。一级包含二级，二级包含三级，三级为空列表");
        assertThat(itemSchema.getProperties().get("cooperationTime").getDescription())
                .isEqualTo("合作时间，取档案合作开始时间；未填或年份不晚于1970时回落创建时间，Asia/Shanghai");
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
