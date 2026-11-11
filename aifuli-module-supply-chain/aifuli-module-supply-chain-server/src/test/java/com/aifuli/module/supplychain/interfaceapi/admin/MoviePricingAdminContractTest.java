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
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.PricingConfig;
import com.fasterxml.jackson.databind.JsonNode;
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
 * 真实 HTTP JSON、方法安全、生产模板服务及 MySQL 合同，只有系统字典和权限 RPC 使用边界夹具。
 * 验证草稿不生效、项目继承、城市快照、管理权限、显式价格输入和陈旧编辑拒绝。
 * 设计见 docs/superpowers/specs/2026-11-10-movie-pricing-template-design.md#75-管理端-http-与试算。
 */
class MoviePricingAdminContractTest extends MoviePricingMySqlTestSupport {

    /** 请求在同线程执行，按测试显式授予功能权限，避免依赖外部账号数据。 */
    private static final ThreadLocal<Set<String>> GRANTED = ThreadLocal.withInitial(Set::of);
    private static final String ROOT = "/supply-chain/movie/pricing";
    private static final long OPERATOR = 9L;
    /** 生产权限缓存按账号保留一分钟，每例使用独立账号，避免沿用上一例的授权结果。 */
    private static final AtomicLong USER_SEQUENCE = new AtomicLong(OPERATOR);
    private MockMvc mvc;
    private ObjectMapper mapper;

    /** 用真实方法安全代理和生产数据库配置启动 HTTP 合同上下文。 */
    @Override
    protected Class<?> contextConfiguration() { return HttpConfiguration.class; }

    /** 复用应用金额、长整型及时间的序列化约定。 */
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
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .setControllerAdvice(new GlobalExceptionHandler("supply-chain-server", null)).build();
    }

    /** 清理调用方身份，不污染同进程其他测试。 */
    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
        GRANTED.remove();
    }

    /** 采购商全国定价落为模板，项目继承时专属引用明确为空。 */
    @Test
    void buyerNationalPublicationExposesNullProjectBindingAndBuyerSource() throws Exception {
        Fixture fixture = fixture();
        mvc.perform(put(buyerPath(fixture)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new MoviePricingAdminController.NationalRequest(null, config("120")))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        String response = mvc.perform(get(projectPath(fixture)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.template.scope").value("BUYER"))
                .andExpect(jsonPath("$.data.nationalConfig.distributionRule.percentage").value(120))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode resolved = mapper.readTree(response).path("data");
        assertThat(resolved.has("projectTemplateId")).isTrue();
        assertThat(resolved.path("projectTemplateId").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_movie_pricing_template WHERE project_id=?",
                Long.class, fixture.projectId())).isZero();
    }

    /** 草稿不能满足上级模板要求，显式发布后才能作为项目继承来源。 */
    @Test
    void buyerDraftDoesNotEnableInheritanceUntilPublished() throws Exception {
        Fixture fixture = fixture();
        var request = new MoviePricingAdminController.DraftRequest(Scope.BUYER, fixture.buyerId(), null,
                fixture.spuId(), null, null, null,
                List.of(new MoviePricingAdminController.RuleRequest(RegionType.NATIONAL, null, config("120"))));
        String body = mvc.perform(post(ROOT + "/templates/drafts").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.currentVersion").doesNotExist())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode data = mapper.readTree(body).path("data");
        mvc.perform(get(projectPath(fixture))).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(MOVIE_PRICING_PARENT_REQUIRED.getCode()));
        var publish = new MoviePricingAdminController.PublishRequest(data.path("drafts").get(0).path("id").asLong(),
                data.path("template").path("version").asLong());
        mvc.perform(post(ROOT + "/templates/" + data.path("template").path("templateCode").asText() + "/publish")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(publish)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        mvc.perform(get(projectPath(fixture))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.template.scope").value("BUYER"));
    }

    /** 首次专属复制城市规则，采购商后续改价不能改变项目已经复制的城市配置。 */
    @Test
    void exclusiveNationalEditCopiesCityAndRemainsIndependentFromLaterBuyerPublication() throws Exception {
        Fixture fixture = fixture();
        TemplateDetail buyer = publishBuyer(fixture, List.of(new RegionRule(RegionType.NATIONAL, null, config("120")),
                new RegionRule(RegionType.CITY, "110100", config("130"))));
        mvc.perform(put(projectPath(fixture) + "/national").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new MoviePricingAdminController.NationalRequest(null, config("140")))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        TemplateDetail changed = service.saveDraft(new DraftCommand(Scope.BUYER, fixture.buyerId(), null,
                fixture.spuId(), null, buyer.template().version(), null,
                List.of(new RegionRule(RegionType.NATIONAL, null, config("170")),
                        new RegionRule(RegionType.CITY, "110100", config("190")))), OPERATOR);
        service.publish(new PublishCommand(changed.template().id(), changed.drafts().get(0).id(),
                changed.template().version()), OPERATOR);
        var request = new MoviePricingAdminController.PreviewRequest(Scope.PROJECT, fixture.buyerId(),
                fixture.projectId(), fixture.spuId(), null, "110100", 10000L, null, 8000L, 2L);
        mvc.perform(post(ROOT + "/preview").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.resolved.template.scope").value("PROJECT"))
                .andExpect(jsonPath("$.data.matchedRegionType").value("CITY"))
                .andExpect(jsonPath("$.data.unitPricing.distributionPriceCents").value(13000))
                .andExpect(jsonPath("$.data.distributionSubtotalCents").value(26000))
                .andExpect(jsonPath("$.data.serviceFeeCents").value(200));
    }

    /** 只读权限不能修改模板，拒绝后当前发布版本和乐观锁都保持原样。 */
    @Test
    void queryPermissionCannotPublishOrEdit() throws Exception {
        Fixture fixture = fixture();
        TemplateDetail before = publishBuyer(fixture, List.of(new RegionRule(RegionType.NATIONAL, null, config("120"))));
        GRANTED.set(Set.of(MOVIE_PRICING_QUERY));
        mvc.perform(put(buyerPath(fixture)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new MoviePricingAdminController.NationalRequest(
                                before.template().version(), config("140")))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(403));
        assertThat(service.getDetail(Scope.BUYER, fixture.buyerId(), null, fixture.spuId()).template())
                .isEqualTo(before.template());
    }

    /** 即使调用者有电影权限，也不能用别的采购商身份试算本项目。 */
    @Test
    void projectPreviewRejectsForeignBuyer() throws Exception {
        Fixture fixture = fixture();
        Fixture other = fixture();
        publishBuyer(fixture, List.of(new RegionRule(RegionType.NATIONAL, null, config("120"))));
        var request = new MoviePricingAdminController.PreviewRequest(Scope.PROJECT, other.buyerId(),
                fixture.projectId(), fixture.spuId(), null, null, 10000L, null, 8000L, 1L);
        mvc.perform(post(ROOT + "/preview").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(MOVIE_PRICING_SCOPE_INVALID.getCode()));
    }

    /** 市场价缺失不能被 Java primitive 默认值静默解释成零价。 */
    @Test
    void previewRequiresExplicitMarketPriceAndPositiveQuantity() throws Exception {
        Fixture fixture = fixture();
        Map<String, Object> request = Map.of("scope", "PROJECT", "buyerId", fixture.buyerId(),
                "projectId", fixture.projectId(), "platformSpuId", fixture.spuId(), "quantity", 1);
        mvc.perform(post(ROOT + "/preview").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(400));
        var invalidQuantity = new MoviePricingAdminController.PreviewRequest(Scope.PROJECT, fixture.buyerId(),
                fixture.projectId(), fixture.spuId(), null, null, 10000L, null, 8000L, 0L);
        mvc.perform(post(ROOT + "/preview").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(invalidQuantity)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(400));
    }

    /** 陈旧编辑返回明确冲突，不能覆盖已经发布的新全国规则。 */
    @Test
    void staleNationalEditCannotReplaceCurrentPublication() throws Exception {
        Fixture fixture = fixture();
        TemplateDetail first = publishBuyer(fixture, List.of(new RegionRule(RegionType.NATIONAL, null, config("120"))));
        service.publishBuyerNational(fixture.buyerCode(), fixture.spuId(), first.template().version(), config("130"), OPERATOR);
        mvc.perform(put(buyerPath(fixture)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new MoviePricingAdminController.NationalRequest(
                                first.template().version(), config("140")))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(MOVIE_PRICING_VERSION_CONFLICT.getCode()));
        assertThat(service.findBuyerPricing(fixture.buyerId(), fixture.spuId()).nationalConfig()
                .distributionRule().percentage()).isEqualByComparingTo("130");
    }

    /** 反复试算只读现有规则，不能增加模板、版本或规则记录。 */
    @Test
    void previewDoesNotPersistPerRequestRecords() throws Exception {
        Fixture fixture = fixture();
        publishBuyer(fixture, List.of(new RegionRule(RegionType.NATIONAL, null, config("120"))));
        List<Long> before = rowCounts();
        var request = new MoviePricingAdminController.PreviewRequest(Scope.PROJECT, fixture.buyerId(),
                fixture.projectId(), fixture.spuId(), null, null, 10000L, null, 8000L, 2L);
        mvc.perform(post(ROOT + "/preview").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.payableCents").value(20200));
        assertThat(rowCounts()).isEqualTo(before);
    }

    /** 通过生产应用服务建立测试初始版本，HTTP 用例不模拟服务或 Mapper。 */
    private TemplateDetail publishBuyer(Fixture fixture, List<RegionRule> rules) {
        TemplateDetail draft = service.saveDraft(new DraftCommand(Scope.BUYER, fixture.buyerId(), null,
                fixture.spuId(), null, null, null, rules), OPERATOR);
        return service.publish(new PublishCommand(draft.template().id(), draft.drafts().get(0).id(),
                draft.template().version()), OPERATOR);
    }

    /** 记录全部定价配置表的行数，验证试算没有隐藏写入。 */
    private List<Long> rowCounts() {
        return List.of(jdbc.queryForObject("SELECT COUNT(*) FROM sc_movie_pricing_template", Long.class),
                jdbc.queryForObject("SELECT COUNT(*) FROM sc_movie_pricing_template_version", Long.class),
                jdbc.queryForObject("SELECT COUNT(*) FROM sc_movie_pricing_rule", Long.class));
    }

    /** 构造稳定的采购商及项目业务编码路径。 */
    private static String buyerPath(Fixture fixture) {
        return ROOT + "/buyers/" + fixture.buyerCode() + "/spus/" + fixture.spuId() + "/national";
    }
    private static String projectPath(Fixture fixture) {
        return ROOT + "/projects/" + fixture.projectCode() + "/spus/" + fixture.spuId();
    }

    /** 真实方法安全执行生产 @ss 表达式，只有权限 RPC 返回来自测试授予集合。 */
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
                    if (arguments[index] instanceof String[] values) requested.addAll(List.of(values));
                    else if (arguments[index] instanceof String value) requested.add(value);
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
