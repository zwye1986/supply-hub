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
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.*;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingMySqlTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.*;
import static com.aifuli.module.supplychain.interfaceapi.admin.SupplyChainAdminPermissions.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 真实 HTTP JSON、方法权限、模板服务与 MySQL 合同，仅替换系统字典和权限 RPC。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#71-接口一管理端配置项目基础公式与-preview-试算。
 */
class MoviePricingAdminContractTest extends MoviePricingMySqlTestSupport {
    private static final String ROOT = "/supply-chain/movie/pricing";
    private static final ThreadLocal<Set<String>> GRANTED = ThreadLocal.withInitial(Set::of);
    /** 权限服务按账号缓存，测试用不同登录账号隔离各用例。 */
    private static final AtomicLong USER_SEQUENCE = new AtomicLong(9L);
    private MockMvc mvc;
    private ObjectMapper mapper;

    @Override
    protected Class<?> contextConfiguration() {
        return HttpConfiguration.class;
    }

    /** 使用生产 Jackson 时间协议及真实权限代理，模板写入由原始正文解码。 */
    @BeforeEach
    void configureHttp() {
        LoginUser user = new LoginUser();
        user.setId(USER_SEQUENCE.incrementAndGet());
        user.setUserType(UserTypeEnum.ADMIN.getValue());
        SecurityFrameworkUtils.setLoginUser(user, new MockHttpServletRequest());
        GRANTED.set(Set.of(MOVIE_PRICING_QUERY, MOVIE_PRICING_UPDATE));
        AifuliJacksonAutoConfiguration appJackson = new AifuliJacksonAutoConfiguration();
        var builder = Jackson2ObjectMapperBuilder.json();
        appJackson.ldtEpochMillisCustomizer().customize(builder);
        mapper = builder.build();
        mapper.registerModule(appJackson.timestampSupportModuleBean());
        mvc = MockMvcBuilders.standaloneSetup(context.getBean(MoviePricingAdminController.class))
                .setMessageConverters(new ByteArrayHttpMessageConverter(), new MappingJackson2HttpMessageConverter(mapper))
                .setControllerAdvice(new GlobalExceptionHandler("supply-chain-server", null)).build();
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
        GRANTED.remove();
    }

    /** 样例 A 的写入和历史查询保留 VISUAL 原稿、固化三式、官方税率标签及发布审计。 */
    @Test
    void savesAndPublishesVisualRulesAndReadsTheHistoricalVersion() throws Exception {
        Fixture f = fixture();
        JsonNode saved = parseData(postJson(ROOT + "/templates/drafts", draft(f, Scope.PROJECT, null, null, List.of(beijingVisual(2))))
                .andExpect(jsonPath("$.data.version").value(1))
                .andExpect(jsonPath("$.data.draftVersion.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.draftVersion.rules[0].distributionPriceExpression").value("marketPrice * 0.85 + 2"))
                .andExpect(jsonPath("$.data.draftVersion.rules[0].taxMetadata.taxRateLabel").value("不征税")));
        String templatePath = templatePath(saved.path("templateCode").asText());
        long draftId = saved.path("draftVersion").path("id").asLong();
        String versionPath = templatePath + "/versions/" + draftId;
        mvc.perform(get(versionPath)).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.rules[0].visualConfig.groups[0].conditions[1].value").value(2));
        postJson(templatePath + "/publish", new PublishCommand(draftId, 1L))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.template.version").value(2))
                .andExpect(jsonPath("$.data.currentVersion.schemaVersion").value(1))
                .andExpect(jsonPath("$.data.currentVersion.publishedAt").isNumber())
                .andExpect(jsonPath("$.data.publishedVersions[0].id").value(draftId))
                .andExpect(jsonPath("$.data.drafts").isEmpty());
        mvc.perform(get(ROOT + "/templates").param("buyerId", f.buyerId().toString())
                        .param("projectId", f.projectId().toString()))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data[0].currentVersion.id").value(draftId));

        JsonNode next = parseData(postJson(ROOT + "/templates/drafts", draft(f, Scope.PROJECT, 2L, null, List.of())));
        postJson(templatePath + "/publish", new PublishCommand(next.path("draftVersion").path("id").asLong(), 3L))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.currentVersion.rules").isEmpty());
        mvc.perform(get(versionPath)).andExpect(jsonPath("$.data.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.data.rules[0].conditionExpression").value("(cityCode == \"110100\" && quantity >= 2)"))
                .andExpect(jsonPath("$.data.rules[0].visualConfig.groups[0].conditions[1].value").value(2));
    }

    /** 手写表达式原样回显，旧期望版本的发布返回冲突。 */
    @Test
    void keepsExpressionTextAndRejectsStalePublication() throws Exception {
        Fixture f = fixture();
        String condition = "quantity < 3 && cityCode == '110100'";
        JsonNode saved = parseData(postJson(ROOT + "/templates/drafts",
                draft(f, Scope.BUYER, null, null, List.of(expression("SMALL_ORDER", 10, condition)))));
        JsonNode rule = saved.path("draftVersion").path("rules").get(0);
        assertThat(rule.path("conditionExpression").asText()).isEqualTo(condition);
        assertThat(rule.path("visualConfig").isNull()).isTrue();
        assertThat(rule.path("visualSchemaVersion").isNull()).isTrue();
        String publishPath = templatePath(saved.path("templateCode").asText()) + "/publish";
        var command = new PublishCommand(saved.path("draftVersion").path("id").asLong(), saved.path("version").asLong());
        postJson(publishPath, command).andExpect(jsonPath("$.code").value(0));
        postJson(publishPath, command).andExpect(jsonPath("$.code").value(MOVIE_PRICING_VERSION_CONFLICT.getCode()));
    }

    /** 同一超长名称在版本陈旧时提示刷新，版本匹配时才报告字段错误，两者均保留草稿。 */
    @Test
    void staleVersionTakesPrecedenceOverInvalidTemplateName() throws Exception {
        Fixture f = fixture();
        DraftSaved saved = service.saveDraft(draft(f, Scope.PROJECT, null, null, List.of(beijingVisual(2))), 9L);
        var original = service.getDetailByCode(saved.templateCode());
        String path = ROOT + "/templates/drafts";
        ObjectNode edit = mapper.valueToTree(draft(f, Scope.PROJECT, saved.version(), saved.draftVersion().id(), List.of()));
        edit.put("templateName", "名".repeat(256));
        // 先以旧页面版本提交，再仅更换期望版本。
        postJson(path, edit.put("expectedVersion", saved.version() - 1))
                .andExpect(jsonPath("$.code").value(MOVIE_PRICING_VERSION_CONFLICT.getCode()));
        postJson(path, edit.put("expectedVersion", saved.version()))
                .andExpect(jsonPath("$.code").value(MOVIE_PRICING_RULE_INVALID.getCode()));
        assertThat(service.getDetailByCode(saved.templateCode())).isEqualTo(original);
    }

    /** 成功写入前拒绝表达式覆盖、未知及重复键、标量错型、无效版本和附属配置。 */
    @Test
    void rejectsInvalidModeAndStrictJsonShape() throws Exception {
        Fixture f = fixture();
        String valid = mapper.writeValueAsString(draft(f, Scope.PROJECT, null, null, List.of(beijingVisual(2))));
        List<String> invalid = List.of(
                valid.replace("\"conditionExpression\":null", "\"conditionExpression\":\"true\""),
                valid.replace("\"ruleMode\":\"VISUAL\"", "\"ruleMode\":\"EXPRESSION\""),
                valid.replace("\"ruleMode\":\"VISUAL\"", "\"ruleMode\":\"PRESET\""),
                valid.replace("\"visualSchemaVersion\":1", "\"visualSchemaVersion\":2"),
                valid.replace("\"priority\":10", "\"priority\":10,\"priority\":20"),
                valid.replace("\"priority\":10", "\"priority\":10.5"),
                valid.replace("\"ruleName\":\"北京多张票优惠\"", "\"ruleName\":123"),
                valid.replace("\"value\":2", "\"value\":\"2\""),
                valid.replace("\"op\":\"EQ\"", "\"op\":\"EQ\",\"script\":null"),
                valid.replace("\"hideCopy\":true", "\"hideCopy\":\"true\""),
                valid.replace("\"operator\":\"ADD\",\"operand\":0", "\"operator\":\"DIVIDE\",\"operand\":0"),
                valid.replace("\"distributionThresholdPercent\":0", "\"distributionThresholdPercent\":101"),
                valid.replace("\"NON_TAXABLE\"", "\"UNKNOWN\""),
                valid + "{}");
        for (String body : invalid) {
            assertThat(body).isNotEqualTo(valid);
            mvc.perform(post(ROOT + "/templates/drafts").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(MOVIE_PRICING_RULE_INVALID.getCode()));
        }
        assertThat(service.getDetail(Scope.PROJECT, f.buyerId(), f.projectId(), f.spuId())).isNull();
    }

    /** T04 构造器拒绝不完整或非法配置时，HTTP 保留具体的中文业务原因。 */
    @Test
    void returnsSpecificAncillaryValidationReasons() throws Exception {
        Fixture f = fixture();
        String valid = mapper.writeValueAsString(draft(f, Scope.PROJECT, null, null, List.of(beijingVisual(2))));
        Map<String, String> invalid = Map.of(
                valid.replace("\"hideCopy\":true", "\"hideCopy\":false"), "显示服务费文案时必须提供内容",
                valid.replace("\"operator\":\"ADD\",\"operand\":0", "\"operator\":\"DIVIDE\",\"operand\":0"),
                "固定值超出允许范围、运算精度或除数为零",
                valid.replace("\"distributionThresholdPercent\":0", "\"distributionThresholdPercent\":101"),
                "利润隐藏阈值必须在 0 至 100 之间且最多两位小数");
        for (var rejection : invalid.entrySet()) {
            assertThat(rejection.getKey()).isNotEqualTo(valid);
            mvc.perform(post(ROOT + "/templates/drafts").contentType(MediaType.APPLICATION_JSON).content(rejection.getKey()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(MOVIE_PRICING_RULE_INVALID.getCode()))
                    .andExpect(jsonPath("$.msg").value("电影定价规则不合法：" + rejection.getValue()));
        }
    }

    /** 规则级白名单及版本内唯一性同时生效，只有末位才允许常真兜底。 */
    @Test
    void enforcesConditionWhitelistAndVersionOrdering() throws Exception {
        Fixture f = fixture();
        var regional = expression("REGIONAL", 10, "cityCode == '110100'");
        for (List<RuleDraft> rules : List.of(
                List.of(expression("PRICE_IN_CONDITION", 1, "marketPrice < 100")),
                List.of(regional, expression("REGIONAL", 20, "quantity > 2")),
                List.of(regional, expression("SAME_PRIORITY", 10, "quantity > 2")),
                List.of(regional, expression("EARLY_FALLBACK", 1, "(true)")))) {
            postJson(ROOT + "/templates/drafts", draft(f, Scope.BUYER, null, null, rules))
                    .andExpect(jsonPath("$.code").value(MOVIE_PRICING_RULE_INVALID.getCode()));
        }
        postJson(ROOT + "/templates/drafts", draft(f, Scope.BUYER, null, null,
                List.of(regional, expression("FALLBACK", 20, "true"))))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.draftVersion.rules[1].conditionExpression").value("true"));
    }

    /** 查询授权不能执行草稿写入或发布。 */
    @Test
    void queryPermissionCannotWrite() throws Exception {
        Fixture f = fixture();
        var request = draft(f, Scope.BUYER, null, null, List.of());
        DraftSaved saved = service.saveDraft(request, 9L);
        GRANTED.set(Set.of(MOVIE_PRICING_QUERY));
        postJson(ROOT + "/templates/drafts", request).andExpect(jsonPath("$.code").value(403));
        postJson(templatePath(saved.templateCode()) + "/publish", new PublishCommand(saved.draftVersion().id(), saved.version()))
                .andExpect(jsonPath("$.code").value(403));
        assertThat(service.getDetailByCode(saved.templateCode()).currentVersion()).isNull();
    }

    /** 历史版本读取沿用查询授权；更新授权单独存在时不可读取。 */
    @Test
    void versionQueryRequiresQueryPermission() throws Exception {
        Fixture f = fixture();
        DraftSaved saved = service.saveDraft(draft(f, Scope.BUYER, null, null, List.of()), 9L);
        GRANTED.set(Set.of(MOVIE_PRICING_UPDATE));
        mvc.perform(get(templatePath(saved.templateCode()) + "/versions/" + saved.draftVersion().id()))
                .andExpect(jsonPath("$.code").value(403));
    }

    /** 新模板服务切换后，旧区域接口不会继续写入已经移除的表。 */
    @Test
    void legacyNationalAndSingleZonePreviewRoutesAreRemoved() throws Exception {
        Fixture f = fixture();
        mvc.perform(put(ROOT + "/buyers/" + f.buyerCode() + "/spus/" + f.spuId() + "/national"))
                .andExpect(result -> assertThat(result.getHandler()).isNull());
        mvc.perform(put(ROOT + "/projects/" + f.projectCode() + "/spus/" + f.spuId() + "/national"))
                .andExpect(result -> assertThat(result.getHandler()).isNull());
        mvc.perform(post(ROOT + "/preview")).andExpect(result -> assertThat(result.getHandler()).isNull());
    }

    private ResultActions postJson(String path, Object body) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                .andExpect(status().isOk());
    }

    private JsonNode parseData(ResultActions request) throws Exception {
        String body = request.andExpect(jsonPath("$.code").value(0)).andReturn()
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
        return mapper.readTree(body).path("data");
    }

    private static String templatePath(String templateCode) {
        return ROOT + "/templates/" + templateCode;
    }

    /** 用真实权限表达式与方法代理执行查询和更新鉴权。 */
    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    @Import({DatabaseConfiguration.class, MoviePricingAdminController.class})
    static class HttpConfiguration {
        @Bean
        PermissionCommonApi permissionCommonApi() {
            PermissionCommonApi api = mock(PermissionCommonApi.class);
            when(api.hasAnyPermissions(anyLong(), any(String[].class))).thenAnswer(invocation -> {
                List<String> requested = new ArrayList<>();
                Object[] arguments = invocation.getArguments();
                for (int index = 1; index < arguments.length; index++) {
                    if (arguments[index] instanceof String[] values) {
                        requested.addAll(List.of(values));
                    } else if (arguments[index] instanceof String value) {
                        requested.add(value);
                    }
                }
                return CommonResult.success(requested.stream().anyMatch(GRANTED.get()::contains));
            });
            return api;
        }

        @Bean("ss")
        SecurityFrameworkService securityFrameworkService(PermissionCommonApi api) {
            return new SecurityFrameworkServiceImpl(api);
        }
    }
}
