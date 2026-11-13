package com.aifuli.module.supplychain.tradecore.catalog.movie;

import com.aifuli.framework.common.biz.system.dict.DictDataCommonApi;
import com.aifuli.framework.common.biz.system.dict.dto.DictDataRespDTO;
import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.UlidGenerator;
import com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericBatchPricingService.ProjectOverrides;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.*;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 独占MySQL、生产迁移及真实服务共用支持；仅替换外部字典RPC。设计见电影模板设计 §7。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class MoviePricingMySqlTestSupport {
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

    /** 子类可导入额外HTTP控制器及权限配置。 */
    protected Class<?> contextConfiguration() { return DatabaseConfiguration.class; }

    /** 只启动独立容器并执行生产Liquibase迁移。 */
    @BeforeAll
    protected void startContext() {
        mysql.start();
        context = new SpringApplicationBuilder(contextConfiguration()).web(WebApplicationType.NONE)
                .properties(Map.of("aifuli.supply-chain.enabled", true,
                        "aifuli.supply-chain.datasource.url", mysql.getJdbcUrl(),
                        "aifuli.supply-chain.datasource.username", mysql.getUsername(),
                        "aifuli.supply-chain.datasource.password", mysql.getPassword(),
                        "aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver"))
                .run();
        jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
        service = context.getBean(MoviePricingService.class);
    }

    /** 始终释放独占容器。 */
    @AfterAll
    protected void stopContext() {
        if (context != null) context.close();
        mysql.stop();
    }

    /** 每个场景创建独立采购商、项目、电影SPU/SKU与已选品身份。 */
    protected Fixture fixture() {
        String suffix = Long.toString(sequence.incrementAndGet());
        LocalDateTime now = context.getBean(com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock.class).now();
        BuyerDO buyer = BuyerDO.builder().buyerCode("BUY_" + suffix).buyerName("电影采购商").shortName("电影采购商")
                .buyerType("SAAS_MALL").status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(BuyerMapper.class).insert(buyer);
        BuyerProjectDO project = BuyerProjectDO.builder().projectCode("PRJ_" + suffix).projectName("电影项目")
                .buyerId(buyer.getId()).catalogMode("MANAGED").status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(BuyerProjectMapper.class).insert(project);
        PlatformSpuDO spu = PlatformSpuDO.builder().spuCode("SPU_" + suffix).spuName("电影快票").brandId(1L)
                .productType("MOVIE").sellableCategory("MOVIE").status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(PlatformSpuMapper.class).insert(spu);
        PlatformSkuDO sku = PlatformSkuDO.builder().skuCode("SKU_" + suffix).spuId(spu.getId()).skuName("电影票")
                .fulfillmentType("DIRECT_RECHARGE").faceValue(0L).currency("CNY").resultSchemaCode("MOVIE")
                // 平台SKU即使只作为电影服务身份，也必须满足建议价人工公式非空约束。
                .suggestedSalePriceRuleJson(com.aifuli.module.supplychain.tradecore.catalog.domain.SuggestedSalePriceRule.fixed(0L))
                .resultSchemaVersion(1).status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(PlatformSkuMapper.class).insert(sku);
        BuyerProductDO product = BuyerProductDO.builder().buyerProductCode("BPD_" + suffix).buyerId(buyer.getId())
                .platformSkuId(sku.getId()).status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(BuyerProductMapper.class).insert(product);
        ProjectListingDO listing = ProjectListingDO.builder().listingCode("PLT_" + suffix).projectId(project.getId())
                .buyerProductId(product.getId()).status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(ProjectListingMapper.class).insert(listing);
        return new Fixture(buyer.getId(), project.getId(), spu.getId(), sku, buyer.getBuyerCode(), project.getProjectCode());
    }

    /** 参数只改变分销百分比，其余分组固定并完整。 */
    protected static PricingConfig config(String percentage) {
        return new PricingConfig(new FormulaRule(PriceMode.CUSTOM, PriceBase.MARKET_PRICE, new BigDecimal(percentage), FixedOperator.ADD, BigDecimal.ZERO),
                new FormulaRule(PriceMode.DIRECT_MARKET_PRICE, null, null, null, null),
                new ServiceFeeRule(BigDecimal.ONE, FixedOperator.ADD, BigDecimal.ZERO, true, null),
                new HideRule(null, null), new TaxMetadata(false, "NON_TAXABLE", "不征税"));
    }

    /** 五组配置全部显式覆盖。 */
    protected static ProjectOverrides overrides(PricingConfig config) {
        return new ProjectOverrides(false, config.distributionRule(), false, config.salesRule(), false, config.serviceFeeRule(),
                false, config.hideRule(), false, config.taxMetadata());
    }

    /** 测试归属与编码。 */
    public record Fixture(Long buyerId, Long projectId, Long spuId, PlatformSkuDO sku, String buyerCode, String projectCode) { }

    /** 生产数据库与服务装配，字典只在RPC边界替换。 */
    @Configuration(proxyBeanMethods = false)
    @Import({SupplyChainDataSourceConfiguration.class, MoviePricingService.class, BusinessNoGenerator.class,
            UlidGenerator.class, TaxRateDictionaryAdapter.class})
    public static class DatabaseConfiguration {
        /** 不模拟模板服务或持久化，仅提供系统字典RPC返回。 */
        @Bean
        DictDataCommonApi dictDataCommonApi() {
            DictDataCommonApi api = mock(DictDataCommonApi.class);
            DictDataRespDTO row = new DictDataRespDTO();
            row.setValue("NON_TAXABLE");
            row.setLabel("不征税");
            row.setStatus(0);
            when(api.getDictDataList(TaxRateDictionaryAdapter.DICT_TYPE)).thenReturn(CommonResult.success(List.of(row)));
            return api;
        }
    }
}
