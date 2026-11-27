package com.aifuli.module.supplychain.tradecore.catalog.movie;

import com.aifuli.framework.common.biz.system.dict.DictDataCommonApi;
import com.aifuli.framework.common.biz.system.dict.dto.DictDataRespDTO;
import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.module.supplychain.infrastructure.configuration.MoviePricingRuleEngineConfiguration;
import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.UlidGenerator;
import com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.MySQLContainer;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

/**
 * 独占 MySQL 和生产迁移，仅替换外部字典 RPC。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#t05-模板版本生命周期。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class MoviePricingMySqlTestSupport {
    /** 外部模式连接调用者准备的独占空库，属性与供应链其它 MySQL 门禁一致。 */
    private static final String EXTERNAL_JDBC_URL = System.getProperty("supply-chain.test.jdbc-url");
    /** 每个测试类独享数据库，禁止使用共享业务库。 */
    private final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain").withUsername("supply_chain").withPassword("supply_chain")
            .withCommand("--log-bin-trust-function-creators=1");
    /** 可供HTTP合同测试复用的真实容器上下文及服务。 */
    protected ConfigurableApplicationContext context;
    protected JdbcTemplate jdbc;
    protected MoviePricingService service;
    /** 独占数据库内确定递增编号，避免随机夹具内容。 */
    private final AtomicLong sequence = new AtomicLong();
    private static final ObjectMapper FIXTURE_JSON = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    /** 子类可导入额外HTTP控制器及权限配置。 */
    protected Class<?> contextConfiguration() { return DatabaseConfiguration.class; }

    /** 使用独占空库执行生产 Liquibase 迁移，外部模式无需启动容器。 */
    @BeforeAll
    protected void startContext() {
        if (EXTERNAL_JDBC_URL == null) {
            mysql.start();
        }
        context = new SpringApplicationBuilder(contextConfiguration()).web(WebApplicationType.NONE)
                .properties(Map.of("aifuli.supply-chain.enabled", true,
                        "aifuli.supply-chain.datasource.url", EXTERNAL_JDBC_URL != null ? EXTERNAL_JDBC_URL : mysql.getJdbcUrl(),
                        "aifuli.supply-chain.datasource.username", EXTERNAL_JDBC_URL != null
                                ? System.getProperty("supply-chain.test.jdbc-username", "root") : mysql.getUsername(),
                        "aifuli.supply-chain.datasource.password", EXTERNAL_JDBC_URL != null
                                ? System.getProperty("supply-chain.test.jdbc-password", "") : mysql.getPassword(),
                        "aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver"))
                .run();
        jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
        service = context.getBean(MoviePricingService.class);
    }

    /** 始终释放独占容器。 */
    @AfterAll
    protected void stopContext() {
        if (context != null) context.close();
        if (EXTERNAL_JDBC_URL == null && mysql.isRunning()) {
            mysql.stop();
        }
    }

    /** 每个用例复位可变字典，避免税率启停与标签测试互相影响。 */
    @BeforeEach
    protected void resetTaxRate() {
        setTaxRate("不征税", true);
    }

    /** 在系统 RPC 边界提供指定状态与标签。 */
    protected void setTaxRate(String label, boolean enabled) {
        DictDataRespDTO row = new DictDataRespDTO();
        row.setValue("NON_TAXABLE");
        row.setLabel(label);
        row.setStatus(enabled ? 0 : 1);
        doReturn(CommonResult.success(List.of(row))).when(context.getBean(DictDataCommonApi.class))
                .getDictDataList(TaxRateDictionaryAdapter.DICT_TYPE);
    }

    /** 每个场景创建独立采购商、项目、电影SPU/SKU与已选品身份。 */
    protected Fixture fixture() {
        String suffix = Long.toString(sequence.incrementAndGet());
        LocalDateTime now = context.getBean(com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock.class).now();
        BuyerDO buyer = BuyerDO.builder().buyerCode("BUY_" + suffix).buyerName("电影采购商").shortName("电影采购商")
                .buyerType("SAAS_MALL").status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(BuyerMapper.class).insert(buyer);
        var product = createMovieProduct(suffix, buyer.getId(), "电影快票", now);
        return createProject(suffix, buyer.getId(), buyer.getBuyerCode(), product.sku(), product.id(), now);
    }

    /** 为同一项目追加独立的慢票商品，与原快票共用采购商和项目身份。 */
    protected Fixture additionalMovieListing(Fixture fixture) {
        String suffix = Long.toString(sequence.incrementAndGet());
        LocalDateTime now = context.getBean(com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock.class).now();
        var product = createMovieProduct(suffix, fixture.buyerId(), "电影慢票", now);
        var project = context.getBean(BuyerProjectMapper.class).selectById(fixture.projectId());
        return createListing(suffix, project, fixture.buyerCode(), product.sku(), product.id(), now);
    }

    /** 真实电影 SPU、SKU 及采购商选品，快慢票各有独立商品身份。 */
    private SelectedProduct createMovieProduct(String suffix, Long buyerId, String name, LocalDateTime now) {
        PlatformSpuDO spu = PlatformSpuDO.builder().spuCode("SPU_" + suffix).spuName(name).brandId(1L)
                .productType("MOVIE").sellableCategory("MOVIE").status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(PlatformSpuMapper.class).insert(spu);
        PlatformSkuDO sku = PlatformSkuDO.builder().skuCode("SKU_" + suffix).spuId(spu.getId()).skuName("电影票")
                .fulfillmentType("DIRECT_RECHARGE").faceValue(0L).currency("CNY").resultSchemaCode("MOVIE")
                // 平台SKU即使只作为电影服务身份，也必须满足建议价人工公式非空约束。
                .suggestedSalePriceRuleJson(com.aifuli.module.supplychain.tradecore.catalog.domain.SuggestedSalePriceRule.fixed(0L))
                .resultSchemaVersion(1).status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(PlatformSkuMapper.class).insert(sku);
        BuyerProductDO product = BuyerProductDO.builder().buyerProductCode("BPD_" + suffix).buyerId(buyerId)
                .platformSkuId(sku.getId()).status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(BuyerProductMapper.class).insert(product);
        return new SelectedProduct(sku, product.getId());
    }

    /** 为同一采购商和电影 SPU 追加项目，使测试可独立移除单个项目的选品。 */
    protected Fixture additionalProject(Fixture fixture) {
        BuyerProductDO product = context.getBean(BuyerProductMapper.class)
                .selectByBuyerAndSku(fixture.buyerId(), fixture.sku().getId());
        LocalDateTime now = context.getBean(com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock.class).now();
        return createProject(Long.toString(sequence.incrementAndGet()), fixture.buyerId(), fixture.buyerCode(),
                fixture.sku(), product.getId(), now);
    }

    /** 创建项目与该项目独立的选品行。 */
    private Fixture createProject(String suffix, Long buyerId, String buyerCode, PlatformSkuDO sku,
                                  Long productId, LocalDateTime now) {
        BuyerProjectDO project = BuyerProjectDO.builder().projectCode("PRJ_" + suffix).projectName("电影项目")
                .buyerId(buyerId).catalogMode("MANAGED").status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(BuyerProjectMapper.class).insert(project);
        return createListing(suffix, project, buyerCode, sku, productId, now);
    }

    /** 按项目和分销商品写入实际 listing。 */
    private Fixture createListing(String suffix, BuyerProjectDO project, String buyerCode, PlatformSkuDO sku,
                                  Long productId, LocalDateTime now) {
        ProjectListingDO listing = ProjectListingDO.builder().listingCode("PLT_" + suffix).projectId(project.getId())
                .buyerProductId(productId).status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(ProjectListingMapper.class).insert(listing);
        return new Fixture(project.getBuyerId(), project.getId(), sku.getSpuId(), sku, buyerCode, project.getProjectCode(),
                listing.getId(), listing.getListingCode());
    }

    /** 从样例 A 组装可视化原稿，使用整数张数和精确十进制公式。 */
    protected static RuleDraft beijingVisual(long quantity) {
        return new RuleDraft("BJ_MULTI_TICKET", "北京多张票优惠", 10, RuleMode.VISUAL, 1, node("""
                {
                  "conditionMode":"CONDITIONS","groupJoin":"AND",
                  "groups":[{"join":"AND","conditions":[
                    {"field":"cityCode","op":"EQ","value":"110100"},
                    {"field":"quantity","op":"GE","value":%d}
                  ]}],
                  "distributionFormula":{"mode":"FORMULA","base":"MARKET_PRICE","factor":0.85,"operator":"ADD","operand":2},
                  "salesFormula":{"mode":"FORMULA","base":"MARKET_PRICE","factor":0.9,"operator":"ADD","operand":3}
                }
                """.formatted(quantity)), null, null, null, fee(), hide(), tax());
    }

    /** 构造手写规则，条件和优先级由场景指定。 */
    protected static RuleDraft expression(String code, int priority, String condition) {
        return new RuleDraft(code, "手写规则", priority, RuleMode.EXPRESSION, null, null, condition,
                "marketPrice * 0.95 + 0.01", "marketPrice", fee(), hide(), tax());
    }

    protected static DraftCommand draft(Fixture fixture, Scope scope, Long version, Long draftId, List<RuleDraft> rules) {
        return new DraftCommand(scope, fixture.buyerId(), scope == Scope.PROJECT ? fixture.projectId() : null,
                fixture.spuId(), null, version, draftId, rules);
    }

    /** 测试配置的共同附属字段。 */
    private static JsonNode fee() {
        return node("""
                {"percentage":1,"operator":"ADD","operand":0,"hideCopy":true,"copy":null}
                """);
    }

    private static JsonNode hide() {
        return node("""
                {"distributionThresholdPercent":0,"salesThresholdPercent":null}
                """);
    }

    private static JsonNode tax() {
        return node("""
                {"taxIncluded":false,"taxRateCode":"NON_TAXABLE","taxRateLabel":"由服务端覆盖的标签"}
                """);
    }

    protected static JsonNode node(String json) {
        try {
            return FIXTURE_JSON.readTree(json);
        } catch (JsonProcessingException ex) {
            throw new AssertionError("测试 JSON 无法解析", ex);
        }
    }

    /** 测试项目、分销货品与 listing 的归属和编码。 */
    public record Fixture(Long buyerId, Long projectId, Long spuId, PlatformSkuDO sku, String buyerCode, String projectCode,
                          Long listingId, String listingCode) { }

    /** 测试分销商品主键及所属平台 SKU。 */
    private record SelectedProduct(PlatformSkuDO sku, Long id) { }

    /** 生产数据库与服务装配，字典只在RPC边界替换。 */
    @Configuration(proxyBeanMethods = false)
    @Import({SupplyChainDataSourceConfiguration.class, MoviePricingService.class, MoviePricingRuleEngineConfiguration.class, BusinessNoGenerator.class,
            UlidGenerator.class, TaxRateDictionaryAdapter.class})
    public static class DatabaseConfiguration {
        /** 不模拟模板服务或持久化，仅提供系统字典RPC返回。 */
        @Bean
        DictDataCommonApi dictDataCommonApi() {
            return mock(DictDataCommonApi.class);
        }
    }
}
