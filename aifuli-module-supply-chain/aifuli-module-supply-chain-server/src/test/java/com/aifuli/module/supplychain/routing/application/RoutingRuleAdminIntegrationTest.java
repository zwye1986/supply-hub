package com.aifuli.module.supplychain.routing.application;

import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.UlidGenerator;
import com.aifuli.module.supplychain.routing.dal.dataobject.StdRoutingCandidateDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.StdRoutingRuleDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.StdRoutingRuleScopeDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.SupplierRoutingPolicyDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.SupplierRoutingPolicyVersionDO;
import com.aifuli.module.supplychain.routing.dal.mysql.StdRoutingCandidateMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.StdRoutingRuleMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.StdRoutingRuleScopeMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.SupplierRoutingPolicyMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.SupplierRoutingPolicyVersionMapper;
import com.aifuli.module.supplychain.routing.domain.RoutingType;
import com.aifuli.module.supplychain.testsupport.RoutingPolicyPresetFixture;
import com.aifuli.module.supplychain.testsupport.ProductCenterTestConfiguration;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogQueryService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogQueryService.RoutingProductView;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogQueryService.RoutingProductUnavailableReason;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplierStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.MySQLContainer;

import javax.sql.DataSource;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实 MySQL/Liquibase 验证当前生效标准路由规则只读投影（PRD 四级范围模型）。
 * 设计见 {@code docs/superpowers/specs/2026-09-23-order-frontend-alignment-and-routing-prd-model-design.md#7-测试计划}。
 */
class RoutingRuleAdminIntegrationTest {

    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain")
            .withUsername("supply_chain")
            .withPassword("supply_chain");

    private static final String EXTERNAL_JDBC_URL = System.getProperty("supply-chain.test.jdbc-url");

    @BeforeAll
    static void startContainer() {
        if (EXTERNAL_JDBC_URL == null) {
            MYSQL.start();
        }
    }

    @AfterAll
    static void stopContainer() {
        if (EXTERNAL_JDBC_URL == null && MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Test
    void pageAndGetReadPublishedStandardRule() {
        try (ConfigurableApplicationContext context = applicationContext()) {
            RoutingRuleAdminQueryService service = context.getBean(RoutingRuleAdminQueryService.class);
            var presetPage = service.page(new RoutingRuleAdminQueryService.RoutingRulePageQuery(
                    null, List.of(), List.of(), List.of(), List.of(), null, List.of(), null, null, 1, 20));
            assertThat(presetPage.getList()).extracting(RoutingRuleAdminQueryService.RoutingRuleView::ruleCode)
                    .containsExactly("GLOBAL_DEFAULT");
            assertThat(presetPage.getList().getFirst().supplierCodes()).isEmpty();
            assertThat(service.get("GLOBAL_DEFAULT").supplierNames()).isEmpty();
            var presetPolicy = context.getBean(SupplierRoutingPolicyMapper.class)
                    .selectByCode(RoutingPolicyPresetFixture.PRESET_POLICY_CODE);
            var presetVersion = context.getBean(SupplierRoutingPolicyVersionMapper.class)
                    .selectLatest(presetPolicy.getId());
            var presetRule = context.getBean(StdRoutingRuleMapper.class)
                    .selectByPolicyVersionId(presetVersion.getId()).getFirst();
            assertThat(presetRule.getProductMode()).isEqualTo("ALL");
            assertThat(List.of(presetVersion.getStabilityWeight(), presetVersion.getPriceWeight(),
                    presetVersion.getTimelinessWeight())).containsExactly(40, 30, 30);

            LocalDateTime now = LocalDateTime.now().withNano(0);
            BuyerDO buyer = BuyerDO.builder().buyerCode("BYR_ROUTE").buyerName("路由分销商")
                    .shortName("路由").buyerType("SAAS_MALL").status((short) 10).version(0L)
                    .createdAt(now).updatedAt(now).build();
            context.getBean(BuyerMapper.class).insert(buyer);
            SupplierDO first = supplier("SPL_ROUTE_A", "甲路由供应商", now);
            SupplierDO second = supplier("SPL_ROUTE_B", "乙路由供应商", now);
            SupplierMapper supplierMapper = context.getBean(SupplierMapper.class);
            supplierMapper.insert(first);
            supplierMapper.insert(second);

            // 044 预置引导策略占用同类型唯一 active 位，先停用再插入测试自有活动策略。
            RoutingPolicyPresetFixture.deactivatePresetPolicy(new JdbcTemplate(
                    context.getBean("supplyChainDataSource", DataSource.class)));
            SupplierRoutingPolicyDO policy = SupplierRoutingPolicyDO.builder()
                    .policyCode("STANDARD_PRODUCT_VIEW").policyName("管理端只读投影")
                    .routingType(RoutingType.STANDARD_PRODUCT.code())
                    .status((short) 10).activeFlag((short) 1).version(0L)
                    .stabilityWeight(40).priceWeight(30).timelinessWeight(30)
                    .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
            context.getBean(SupplierRoutingPolicyMapper.class).insert(policy);
            SupplierRoutingPolicyVersionDO version = SupplierRoutingPolicyVersionDO.builder()
                    .policyId(policy.getId()).versionNo(1).versionName("生效版")
                    .validFrom(now.minusHours(1)).configDigest(new byte[32])
                    .stabilityWeight(60).priceWeight(25).timelinessWeight(15)
                    .status((short) 10).publishReason("admin-readonly")
                    .publishedBy(1L).publishedAt(now).version(0L)
                    .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
            context.getBean(SupplierRoutingPolicyVersionMapper.class).insert(version);
            StdRoutingRuleDO rule = StdRoutingRuleDO.builder()
                    .policyVersionId(version.getId()).ruleCode("RR_ADMIN_1")
                    .ruleName("管理端双候选").routeMode("AUTO")
                    .distributorMode("SPECIFIED").projectMode("ALL")
                    .productTypeMode("ALL").supplierMode("SPECIFIED")
                    .productMode("SPECIFIED")
                    .strategyPriority1("STABLE").strategyPriority2("PRICE").strategyPriority3("COMPOSITE")
                    .rulePriority(100).status((short) 10).protectedRule(false).version(0L)
                    .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
            context.getBean(StdRoutingRuleMapper.class).insert(rule);
            assertThat(context.getBean(StdRoutingRuleMapper.class).selectById(rule.getId()).getProductMode())
                    .isEqualTo("SPECIFIED");
            var storedVersion = context.getBean(SupplierRoutingPolicyVersionMapper.class).selectById(version.getId());
            assertThat(List.of(storedVersion.getStabilityWeight(), storedVersion.getPriceWeight(),
                    storedVersion.getTimelinessWeight())).containsExactly(60, 25, 15);
            StdRoutingRuleScopeMapper scopeMapper = context.getBean(StdRoutingRuleScopeMapper.class);
            scopeMapper.insert(StdRoutingRuleScopeDO.builder()
                    .ruleId(rule.getId()).scopeKind("DISTRIBUTOR").scopeCode("BYR_ROUTE")
                    .createdAt(now).build());
            StdRoutingCandidateMapper candidateMapper =
                    context.getBean(StdRoutingCandidateMapper.class);
            candidateMapper.insert(candidate(rule.getId(), first.getId(), 0, now));
            candidateMapper.insert(candidate(rule.getId(), second.getId(), 10, now));

            var page = service.page(new RoutingRuleAdminQueryService.RoutingRulePageQuery(
                    null, List.of(), List.of(), List.of(), List.of(), null, List.of(), null, null, 1, 20));
            assertThat(page.getList()).hasSize(1);
            assertThat(page.getList().getFirst().ruleCode()).isEqualTo("RR_ADMIN_1");
            assertThat(page.getList().getFirst().routeMode()).isEqualTo(RoutingRuleRouteMode.AUTO);
            assertThat(page.getList().getFirst().supplierCodes())
                    .containsExactly("SPL_ROUTE_A", "SPL_ROUTE_B");
            assertThat(page.getList().getFirst().distributorCodes()).containsExactly("BYR_ROUTE");
            assertThat(page.getList().getFirst().priorities().getFirst().strategy())
                    .isEqualTo(RoutingRuleStrategy.STABLE);
            assertThat(page.getList().getFirst().weights())
                    .isEqualTo(new RoutingRuleAdminQueryService.WeightView(60, 25, 15));
            var detail = service.get("RR_ADMIN_1");
            assertThat(detail.name()).isEqualTo("管理端双候选");
            assertThat(detail.supplierNames()).containsExactly("甲路由供应商", "乙路由供应商");

            // 当前版本关联包含失效商品，不能使用候选选品查询来填充配置分页。
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
            jdbc.update("INSERT INTO sc_brand(id,brand_code,brand_name,status,created_at,updated_at) "
                    + "VALUES(90001,'BRAND_CONFIG','商品查询品牌',10,NOW(),NOW())");
            jdbc.update("INSERT INTO sc_product_category(id,category_code,category_name,category_level,status,created_at,updated_at) "
                    + "VALUES(90001,'CATEGORY_CONFIG','商品查询分类',1,10,NOW(),NOW())");
            jdbc.update("INSERT INTO sc_platform_spu(id,spu_code,spu_name,brand_id,primary_category_id,product_type,status,created_at,updated_at) "
                    + "VALUES(90001,'SPU_CONFIG','原商品名称',90001,90001,'VOUCHER',20,NOW(),NOW())");
            jdbc.update("INSERT INTO sc_platform_sku(sku_code,sku_name,spu_id,fulfillment_type,face_value,currency,"
                    + "result_schema_code,result_schema_version,status,suggested_sale_price_rule_json,created_at,updated_at) VALUES"
                    + "('CONFIG_A','下架SKU',90001,'DIRECT_RECHARGE',10000,'CNY','DIRECT_RECHARGE_RESULT',1,20,JSON_OBJECT('mode','FIXED','fixedPriceCents',1234),NOW(),NOW()),"
                    + "('CONFIG_Z','归档SKU',90001,'DIRECT_RECHARGE',10000,'CNY','DIRECT_RECHARGE_RESULT',1,90,JSON_OBJECT('mode','FIXED','fixedPriceCents',1234),NOW(),NOW())");
            for (String code : List.of("CONFIG_Z", "CONFIG_MISSING", "CONFIG_A")) {
                scopeMapper.insert(StdRoutingRuleScopeDO.builder().ruleId(rule.getId())
                        .scopeKind(StdRoutingRuleScopeMapper.SCOPE_KIND_PLATFORM_SKU).scopeCode(code).createdAt(now).build());
            }
            var firstPage = service.products("RR_ADMIN_1", null, 1, 2);
            assertThat(firstPage.policyVersionId()).isEqualTo(version.getId());
            assertThat(firstPage.productMode()).isEqualTo(RoutingRuleScopeMode.SPECIFIED);
            assertThat(firstPage.total()).isEqualTo(3);
            assertThat(firstPage.list()).extracting(RoutingProductView::skuCode)
                    .containsExactly("CONFIG_A", "CONFIG_MISSING");
            assertThat(firstPage.list()).extracting(RoutingProductView::unavailableReason)
                    .containsExactly(RoutingProductUnavailableReason.SKU_INACTIVE, RoutingProductUnavailableReason.SKU_MISSING);
            assertThat(firstPage.list().get(1).skuName()).isNull();
            var lastPage = service.products("RR_ADMIN_1", version.getId(), 2, 2);
            assertThat(lastPage.total()).isEqualTo(3);
            assertThat(lastPage.list()).extracting(RoutingProductView::skuCode).containsExactly("CONFIG_Z");
            assertThat(lastPage.list().getFirst().unavailableReason()).isEqualTo(RoutingProductUnavailableReason.SKU_ARCHIVED);
            assertThat(service.products("RR_ADMIN_1", version.getId(), 3, 2).list()).isEmpty();

            SupplierRoutingPolicyVersionMapper versions = context.getBean(SupplierRoutingPolicyVersionMapper.class);
            SupplierRoutingPolicyVersionDO historical = productVersion(policy.getId(), 2, (short) 10,
                    now.minusDays(2), now.minusDays(1), now);
            versions.insert(historical);
            SupplierRoutingPolicyVersionDO future = productVersion(policy.getId(), 3, (short) 10,
                    now.plusDays(1), null, now);
            versions.insert(future);
            SupplierRoutingPolicyVersionDO draft = productVersion(policy.getId(), 4, (short) 0,
                    now.plusDays(2), null, now);
            versions.insert(draft);
            for (var other : List.of(historical, future, draft)) {
                rule.setId(null);
                rule.setPolicyVersionId(other.getId());
                context.getBean(StdRoutingRuleMapper.class).insert(rule);
                scopeMapper.insert(StdRoutingRuleScopeDO.builder().ruleId(rule.getId())
                        .scopeKind(StdRoutingRuleScopeMapper.SCOPE_KIND_PLATFORM_SKU).scopeCode("CONFIG_Z").createdAt(now).build());
            }
            jdbc.update("UPDATE sc_platform_sku SET sku_name=? WHERE sku_code=?", "修改后的当前名称", "CONFIG_Z");
            for (var fixedVersion : List.of(historical, future)) {
                var fixed = service.products("RR_ADMIN_1", fixedVersion.getId(), null, null);
                assertThat(fixed.policyVersionId()).isEqualTo(fixedVersion.getId());
                assertThat(fixed.total()).isEqualTo(1);
                assertThat(fixed.list()).extracting(RoutingProductView::skuName).containsExactly("修改后的当前名称");
            }
            for (Long invalidVersion : List.of(draft.getId(), Long.MAX_VALUE)) {
                assertThatThrownBy(() -> service.products("RR_ADMIN_1", invalidVersion, 1, 20))
                        .isInstanceOfSatisfying(com.aifuli.framework.common.exception.ServiceException.class,
                                error -> assertThat(error.getCode()).isEqualTo(
                                        com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ROUTING_RULE_NOT_FOUND.getCode()));
            }
            assertThatThrownBy(() -> service.products("MISSING_RULE", historical.getId(), 1, 20))
                    .isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class);
            // 即便策略现已停用，显式已发布历史仍可查；ALL不展开商品。
            var oldDefault = service.products("GLOBAL_DEFAULT", presetVersion.getId(), 1, 20);
            assertThat(oldDefault.productMode()).isEqualTo(RoutingRuleScopeMode.ALL);
            assertThat(oldDefault.total()).isNull();
            assertThat(oldDefault.list()).isEmpty();
        }
    }

    private static SupplierRoutingPolicyVersionDO productVersion(Long policyId, int number, short status,
                                                                 LocalDateTime from, LocalDateTime to, LocalDateTime now) {
        return SupplierRoutingPolicyVersionDO.builder().policyId(policyId).versionNo(number).versionName("商品查询版本" + number)
                .validFrom(from).validTo(to).configDigest(new byte[32]).status(status).version(0L)
                .publishedBy(status == 0 ? null : 1L).publishedAt(status == 0 ? null : now)
                .publishReason(status == 0 ? null : "配置商品查询测试")
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
    }

    private static SupplierDO supplier(String code, String name, LocalDateTime now) {
        return SupplierDO.builder().supplierCode(code).supplierName(name).shortName(name)
                .supplierType("STANDARD_SUPPLIER").status(SupplierStatus.ACTIVE.getCode()).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
    }

    private static StdRoutingCandidateDO candidate(Long ruleId, Long supplierId,
                                                   int priority, LocalDateTime now) {
        return StdRoutingCandidateDO.builder().ruleId(ruleId).supplierId(supplierId)
                .candidatePriority(priority).inventoryCheckMode("UNSUPPORTED")
                .balanceCheckMode("UNSUPPORTED").healthCheckMode("OPTIONAL").healthMaxAgeSeconds(60)
                .version(0L).createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
    }

    private ConfigurableApplicationContext applicationContext() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("aifuli.supply-chain.enabled", true);
        properties.put("aifuli.supply-chain.datasource.url", jdbcUrl());
        properties.put("aifuli.supply-chain.datasource.username", username());
        properties.put("aifuli.supply-chain.datasource.password", password());
        properties.put("aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver");
        return new SpringApplicationBuilder(TestConfiguration.class)
                .web(WebApplicationType.NONE)
                .properties(properties)
                .run();
    }

    private static String jdbcUrl() {
        return EXTERNAL_JDBC_URL != null ? EXTERNAL_JDBC_URL : MYSQL.getJdbcUrl();
    }

    private static String username() {
        return EXTERNAL_JDBC_URL != null
                ? System.getProperty("supply-chain.test.jdbc-username", "root") : MYSQL.getUsername();
    }

    private static String password() {
        return EXTERNAL_JDBC_URL != null
                ? System.getProperty("supply-chain.test.jdbc-password", "") : MYSQL.getPassword();
    }

    @Configuration(proxyBeanMethods = false)
    @Import({SupplyChainDataSourceConfiguration.class, RoutingRuleAdminQueryService.class,
            BusinessNoGenerator.class, UlidGenerator.class,
            ProductCatalogQueryService.class, ProductCenterTestConfiguration.class})
    static class TestConfiguration {
    }
}
