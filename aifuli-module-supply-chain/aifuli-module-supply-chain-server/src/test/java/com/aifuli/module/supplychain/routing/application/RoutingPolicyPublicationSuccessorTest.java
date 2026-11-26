package com.aifuli.module.supplychain.routing.application;

import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.UlidGenerator;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.routing.dal.dataobject.StdRoutingRuleDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.SupplierRoutingPolicyDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.SupplierRoutingPolicyVersionDO;
import com.aifuli.module.supplychain.routing.dal.mysql.StdRoutingRuleMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.SupplierRoutingPolicyMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.SupplierRoutingPolicyVersionMapper;
import com.aifuli.module.supplychain.testsupport.ProductCenterTestConfiguration;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogQueryService;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplierStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import org.testcontainers.containers.MySQLContainer;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实MySQL验证完整SKU后继发布、版本权重冻结及草稿跨时间和摘要防篡改门禁。
 * 设计见 docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#7-草稿后继发布与权重。
 */
class RoutingPolicyPublicationSuccessorTest {

    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain")
            .withUsername("supply_chain")
            .withPassword("supply_chain");

    private static final String EXTERNAL_JDBC_URL = System.getProperty("supply-chain.test.jdbc-url");
    private static final String POLICY_CODE = "STANDARD_PRODUCT_PRIMARY";
    private static final String POLICY_NAME = "标准商品供给路由";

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
    void closesOldVersionThenPublishesSuccessorWithFullRuleSet() {
        try (ConfigurableApplicationContext context = applicationContext()) {
            BuyerCommandService buyerService = context.getBean(BuyerCommandService.class);
            ProductCatalogCommandService catalogService = context.getBean(ProductCatalogCommandService.class);
            RoutingPolicyPublicationService publication =
                    context.getBean(RoutingPolicyPublicationService.class);
            SupplierMapper supplierMapper = context.getBean(SupplierMapper.class);
            SupplierRoutingPolicyMapper policyMapper =
                    context.getBean(SupplierRoutingPolicyMapper.class);
            SupplierRoutingPolicyVersionMapper versionMapper =
                    context.getBean(SupplierRoutingPolicyVersionMapper.class);
            StdRoutingRuleMapper ruleMapper = context.getBean(StdRoutingRuleMapper.class);
            SupplyChainDatabaseClock clock = context.getBean(SupplyChainDatabaseClock.class);

            LocalDateTime seedNow = clock.now().withNano(0);
            String buyerCode = seedBuyerAndSuppliers(buyerService, supplierMapper, seedNow);
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
            seedProducts(jdbc, buyerCode);

            // 044 预置引导：策略已带受保护全局默认规则的开放区间生效版本，后继发布接续它。
            SupplierRoutingPolicyDO policy = policyMapper.selectByCode(POLICY_CODE);
            assertThat(policy).isNotNull();
            List<SupplierRoutingPolicyVersionDO> effectiveBefore =
                    versionMapper.selectEffective(policy.getId(), seedNow);
            assertThat(effectiveBefore).hasSize(1);
            SupplierRoutingPolicyVersionDO firstVersion = effectiveBefore.getFirst();
            assertThat(firstVersion.getValidTo()).isNull();
            assertThat(firstVersion.getVersionNo()).isEqualTo(1);
            assertThat(ruleMapper.selectByPolicyVersionId(firstVersion.getId()))
                    .extracting(StdRoutingRuleDO::getRuleCode)
                    .containsExactly("GLOBAL_DEFAULT");

            LocalDateTime effectiveAt = clock.now();
            assertThat(effectiveAt).isAfter(firstVersion.getValidFrom());

            // 后继规则集：全局默认 + 分销商商品类型层级，避免启用集同范围冲突。
            List<RoutingPolicyPublicationService.RuleDraft> successorRules = List.of(
                    defaultRule(),
                    autoRule("RR_SUCC_1", "后继规则一"),
                    specifiedDistributorRule("RR_SUCC_2", "后继规则二", buyerCode),
                    supplierRule("RR_AUTO_12", buyerCode, List.of("SUCC_S1", "SUCC_S2"), null),
                    supplierRule("RR_AUTO_34", buyerCode, List.of("SUCC_S3", "SUCC_S4"), null),
                    supplierRule("RR_FIXED_1", buyerCode, List.of(), "SUCC_S1"),
                    supplierRule("RR_FIXED_2", buyerCode, List.of(), "SUCC_S2"));

            // 权重冻结到版本，创建草稿与发布均不回写策略身份行。
            RoutingPolicyPublicationService.SuccessorPublishResult successor =
                    publication.publishSuccessorStandardProductRules(
                            new RoutingPolicyPublicationService.SuccessorPublishCommand(
                                    POLICY_CODE, POLICY_NAME, 1L, "trace-succ-publish",
                                    successorRules, firstVersion.getId(),
                                    firstVersion.getVersion(), effectiveAt,
                                    50, 20, 30));

            assertThat(successor.policyCode()).isEqualTo(POLICY_CODE);
            assertThat(successor.versionNo()).isEqualTo(2);
            assertThat(successor.policyVersionId()).isNotEqualTo(firstVersion.getId());

            SupplierRoutingPolicyVersionDO closed = versionMapper.selectById(firstVersion.getId());
            assertThat(closed.getValidTo()).isEqualTo(effectiveAt);
            assertThat(closed.getStatus()).isEqualTo((short) 10);

            List<SupplierRoutingPolicyVersionDO> effective =
                    versionMapper.selectEffective(policy.getId(), effectiveAt);
            assertThat(effective).hasSize(1);
            assertThat(effective.getFirst().getId()).isEqualTo(successor.policyVersionId());
            assertThat(effective.getFirst().getVersionNo()).isEqualTo(2);
            assertThat(ruleMapper.selectByPolicyVersionId(successor.policyVersionId())).hasSize(7);
            assertThat(effective.getFirst().getStabilityWeight()).isEqualTo(50);
            assertThat(policyMapper.selectById(policy.getId()).getStabilityWeight()).isEqualTo(40);
            assertThat(jdbc.queryForList("SELECT scope_code FROM sc_std_routing_rule_scope WHERE scope_kind='PLATFORM_SKU' ORDER BY scope_code", String.class))
                    .containsExactly("SKU_A", "SKU_A", "SKU_A", "SKU_A", "SKU_A", "SKU_B");

            // 既有草稿发布路径仍不自动收口 valid_to：未关闭当前生效版本时重叠发布须失败。
            RoutingPolicyPublicationService.DraftResult overlap = publication.createDraft(
                    new RoutingPolicyPublicationService.CreateDraftCommand(
                            POLICY_CODE, POLICY_NAME, "未收口重叠草稿",
                            effectiveAt, null, successorRules, 1L,
                            50, 20, 30));
            assertThatThrownBy(() -> publication.publish(
                    new RoutingPolicyPublicationService.PublishCommand(
                            overlap.policyVersionId(), 0L, "非法重叠",
                            1L, "trace-succ-overlap", null, null)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("overlaps a published version");

            // 独立草稿跨时间校验：先合法建草稿，再关闭前驱准备非重叠区间；目录归档后禁止发布。
            LocalDateTime nextAt = effectiveAt.plusDays(1).withNano(123_000_000);
            var future = publication.createDraft(new RoutingPolicyPublicationService.CreateDraftCommand(
                    POLICY_CODE, POLICY_NAME, "未来草稿", nextAt, null, successorRules, 1L, 60, 20, 20));
            SupplierRoutingPolicyVersionDO current = versionMapper.selectById(successor.policyVersionId());
            current.setValidTo(nextAt);
            versionMapper.updateById(current);
            jdbc.update("UPDATE sc_project_listing SET status=90 WHERE listing_code=?", "SUCC_LISTING");
            assertThatThrownBy(() -> publication.publish(new RoutingPolicyPublicationService.PublishCommand(
                    future.policyVersionId(), 0L, "目录已移除", 1L, "trace-catalog-removed", null, null)))
                    .isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class)
                    .hasMessageContaining("SKU_A");
            assertThat(versionMapper.selectById(future.policyVersionId()).getStatus()).isZero();
            jdbc.update("UPDATE sc_project_listing SET status=10 WHERE listing_code=?", "SUCC_LISTING");
            jdbc.update("UPDATE sc_platform_sku SET status=90 WHERE sku_code=?", "SKU_A");
            assertThatThrownBy(() -> publication.publish(new RoutingPolicyPublicationService.PublishCommand(
                    future.policyVersionId(), 0L, "目录已归档", 1L, "trace-archive", null, null)))
                    .isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class)
                    .hasMessageContaining("SKU_A");
            assertThat(versionMapper.selectById(future.policyVersionId()).getStatus()).isZero();
            jdbc.update("UPDATE sc_platform_sku SET status=10 WHERE sku_code=?", "SKU_A");

            // 同秒毫秒篡改仍属于有效区间配置篡改，不能因为HTTP显示到秒而漏出摘要。
            jdbc.update("UPDATE sc_supplier_routing_policy_version SET valid_from=? WHERE id=?",
                    nextAt.plusNanos(1_000_000), future.policyVersionId());
            assertThatThrownBy(() -> publication.publish(new RoutingPolicyPublicationService.PublishCommand(
                    future.policyVersionId(), 0L, "篡改生效毫秒", 1L, "trace-time-tamper", null, null)))
                    .isInstanceOfSatisfying(com.aifuli.framework.common.exception.ServiceException.class,
                            error -> assertThat(error.getCode()).isEqualTo(
                                    com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ROUTING_RULE_VERSION_CONFLICT.getCode()));
            assertThat(versionMapper.selectById(future.policyVersionId()).getStatus()).isZero();
            jdbc.update("UPDATE sc_supplier_routing_policy_version SET valid_from=? WHERE id=?",
                    nextAt, future.policyVersionId());

            // SKU篡改即便仍是合法目录项，也不能悄悄重签摘要。
            jdbc.update("UPDATE sc_std_routing_rule_scope s JOIN sc_std_routing_rule r ON r.id=s.rule_id SET s.scope_code=? WHERE r.policy_version_id=? AND r.rule_code=? AND s.scope_kind='PLATFORM_SKU'",
                    "SKU_B", future.policyVersionId(), "RR_SUCC_1");
            assertThatThrownBy(() -> publication.publish(new RoutingPolicyPublicationService.PublishCommand(
                    future.policyVersionId(), 0L, "篡改关联", 1L, "trace-tamper", null, null)))
                    .isInstanceOfSatisfying(com.aifuli.framework.common.exception.ServiceException.class,
                            error -> assertThat(error.getCode()).isEqualTo(
                                    com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ROUTING_RULE_VERSION_CONFLICT.getCode()));
            assertThat(versionMapper.selectById(future.policyVersionId()).getStatus()).isZero();
            assertThat(policyMapper.selectById(policy.getId()).getStabilityWeight()).isEqualTo(40);

            // 关闭旧区间后校验失败，真实事务必须回滚区间、版本、范围和Outbox。
            int versionsBeforeFailure = versionMapper.selectPublished(policy.getId()).size();
            Long outboxBeforeFailure = jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event", Long.class);
            jdbc.update("UPDATE sc_platform_sku SET status=90 WHERE sku_code=?", "SKU_A");
            SupplierRoutingPolicyVersionDO beforeFailure = versionMapper.selectById(successor.policyVersionId());
            assertThatThrownBy(() -> publication.publishSuccessorStandardProductRules(
                    new RoutingPolicyPublicationService.SuccessorPublishCommand(POLICY_CODE, POLICY_NAME,
                            1L, "trace-rollback", successorRules, beforeFailure.getId(),
                            beforeFailure.getVersion(), effectiveAt.plusHours(1), 60, 20, 20)))
                    .isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class);
            assertThat(versionMapper.selectById(beforeFailure.getId()).getValidTo()).isEqualTo(nextAt);
            assertThat(versionMapper.selectPublished(policy.getId())).hasSize(versionsBeforeFailure);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event", Long.class))
                    .isEqualTo(outboxBeforeFailure);
        }
    }

    @Test
    void draftPublicationReconcilesMetadataAgainstItsActualPublishedPredecessor() {
        try (ConfigurableApplicationContext context = applicationContext()) {
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
            var publication = context.getBean(RoutingPolicyPublicationService.class);
            var versionMapper = context.getBean(SupplierRoutingPolicyVersionMapper.class);
            var ruleMapper = context.getBean(StdRoutingRuleMapper.class);
            com.aifuli.module.supplychain.testsupport.RoutingPolicyPresetFixture.resetPresetTimeline(jdbc);
            try {
                LocalDateTime now = context.getBean(SupplyChainDatabaseClock.class).now();
                var policy = context.getBean(SupplierRoutingPolicyMapper.class).selectByCode(POLICY_CODE);
                var seed = versionMapper.selectEffective(policy.getId(), now).getFirst();
                StdRoutingRuleDO original = ruleMapper.selectByPolicyVersionId(seed.getId()).getFirst();
                var firstDraft = publication.createDraft(new RoutingPolicyPublicationService.CreateDraftCommand(
                        POLICY_CODE, POLICY_NAME, "先提交的未来配置", now.plusDays(3), now.plusDays(4),
                        List.of(defaultRule()), 11L, 60, 20, 20));
                var secondDraft = publication.createDraft(new RoutingPolicyPublicationService.CreateDraftCommand(
                        POLICY_CODE, POLICY_NAME, "后续仅权重不同", now.plusDays(4), null,
                        List.of(defaultRule()), 12L, 40, 30, 30));
                var draftRow = ruleMapper.selectByPolicyVersionId(firstDraft.policyVersionId()).getFirst();
                assertThat(draftRow.getCreatedBy()).isEqualTo(original.getCreatedBy());
                assertThat(draftRow.getCreatedAt()).isEqualTo(original.getCreatedAt());
                assertThat(draftRow.getUpdatedBy()).isEqualTo(original.getUpdatedBy());
                assertThat(draftRow.getUpdatedAt()).isEqualTo(original.getUpdatedAt());

                var changedDefault = new RoutingPolicyPublicationService.RuleDraft(
                        "GLOBAL_DEFAULT", original.getRuleName(), "AUTO", null,
                        "ALL", List.of(), "ALL", List.of(), "ALL", List.of(), "ALL", List.of(),
                        "ALL", List.of(), null, "PRICE", "STABLE", "COMPOSITE",
                        original.getRulePriority(), (short) 10, true, List.of());
                var intervening = publication.publishSuccessorStandardProductRules(
                        new RoutingPolicyPublicationService.SuccessorPublishCommand(
                                POLICY_CODE, POLICY_NAME, 22L, "trace-metadata-intervening",
                                List.of(changedDefault), seed.getId(), seed.getVersion(), now.plusDays(1), 50, 20, 30));
                jdbc.update("UPDATE sc_supplier_routing_policy_version SET valid_to=? WHERE id=?",
                        now.plusDays(3), intervening.policyVersionId());

                byte[] digestBefore = versionMapper.selectById(firstDraft.policyVersionId()).getConfigDigest();
                publication.publish(new RoutingPolicyPublicationService.PublishCommand(
                        firstDraft.policyVersionId(), 0L, "另一人发布配置", 33L, "trace-metadata-first", null, null));
                var submittedVersion = versionMapper.selectById(firstDraft.policyVersionId());
                var overwritten = ruleMapper.selectByPolicyVersionId(firstDraft.policyVersionId()).getFirst();
                assertThat(overwritten.getCreatedBy()).isEqualTo(original.getCreatedBy());
                assertThat(overwritten.getCreatedAt()).isEqualTo(original.getCreatedAt());
                assertThat(overwritten.getUpdatedBy()).isEqualTo(11L);
                assertThat(overwritten.getUpdatedAt()).isEqualTo(submittedVersion.getCreatedAt());
                assertThat(submittedVersion.getPublishedBy()).isEqualTo(33L);
                assertThat(submittedVersion.getConfigDigest()).isEqualTo(digestBefore);

                publication.publish(new RoutingPolicyPublicationService.PublishCommand(
                        secondDraft.policyVersionId(), 0L, "发布仅权重后继", 44L, "trace-metadata-second", null, null));
                var unchanged = ruleMapper.selectByPolicyVersionId(secondDraft.policyVersionId()).getFirst();
                assertThat(unchanged.getCreatedBy()).isEqualTo(original.getCreatedBy());
                assertThat(unchanged.getCreatedAt()).isEqualTo(original.getCreatedAt());
                assertThat(unchanged.getUpdatedBy()).isEqualTo(11L);
                assertThat(unchanged.getUpdatedAt()).isEqualTo(submittedVersion.getCreatedAt());
                assertThat(ruleMapper.selectByPolicyVersionId(seed.getId()).getFirst().getUpdatedAt())
                        .isEqualTo(original.getUpdatedAt());
            } finally {
                // 本类独占可销毁库，恢复真实种子时间线，避免用例顺序影响已有发布场景。
                com.aifuli.module.supplychain.testsupport.RoutingPolicyPresetFixture.resetPresetTimeline(jdbc);
            }
        }
    }

    private static void seedProducts(JdbcTemplate jdbc, String buyerCode) {
        jdbc.update("INSERT INTO sc_brand(id,brand_code,brand_name,status,created_at,updated_at) VALUES(99001,'BRAND_SUCC','后继品牌',10,NOW(),NOW())");
        jdbc.update("INSERT INTO sc_product_category(id,category_code,category_name,category_level,status,created_at,updated_at) VALUES(99001,'CATEGORY_SUCC','后继分类',1,10,NOW(),NOW())");
        jdbc.update("INSERT INTO sc_platform_spu(id,spu_code,spu_name,brand_id,primary_category_id,product_type,status,created_at,updated_at) VALUES(99001,'SPU_SUCC','后继商品',99001,99001,'EQUITY_PRODUCT',10,NOW(),NOW())");
        for (String code : List.of("SKU_A", "SKU_B")) {
            jdbc.update("INSERT INTO sc_platform_sku(sku_code,sku_name,spu_id,fulfillment_type,face_value,currency,result_schema_code,result_schema_version,status,market_price,suggested_sale_price,suggested_sale_price_rule_json,sku_inventory,created_at,updated_at) VALUES(?,?,99001,'DIRECT_RECHARGE',10000,'CNY','DIRECT_RECHARGE_RESULT',1,10,10000,10000,JSON_OBJECT('mode','FIXED','fixedPriceCents',10000),0,NOW(),NOW())", code, code);
            jdbc.update("INSERT INTO sc_buyer_product(buyer_product_code,buyer_id,platform_sku_id,status,created_at,updated_at) SELECT ?,b.id,s.id,10,NOW(),NOW() FROM sc_buyer b CROSS JOIN sc_platform_sku s WHERE b.buyer_code=? AND s.sku_code=?", "BP_" + code, buyerCode, code);
        }
        jdbc.update("INSERT INTO sc_buyer_project(id,project_code,project_name,buyer_id,catalog_mode,status,created_at,updated_at) SELECT 99001,'PROJECT_SUCC','后继项目',id,'INDEPENDENT',10,NOW(),NOW() FROM sc_buyer WHERE buyer_code=?", buyerCode);
        jdbc.update("INSERT INTO sc_project_listing(listing_code,project_id,buyer_product_id,status,created_at,updated_at) SELECT 'SUCC_LISTING',99001,id,10,NOW(),NOW() FROM sc_buyer_product WHERE buyer_product_code=?", "BP_SKU_A");
        for (String supplier : List.of("SUCC_S1", "SUCC_S2", "SUCC_S3", "SUCC_S4")) {
            jdbc.update("INSERT INTO sc_supplier(supplier_code,supplier_name,short_name,supplier_type,status,version,created_at,updated_at) VALUES(?,?,?,'STANDARD_SUPPLIER',10,0,NOW(),NOW())", supplier, supplier, supplier);
        }
    }

    private static RoutingPolicyPublicationService.RuleDraft supplierRule(String code, String buyer,
            List<String> suppliers, String primary) {
        List<RoutingPolicyPublicationService.CandidateDraft> candidates = new java.util.ArrayList<>();
        for (int index = 0; index < suppliers.size(); index++) {
            candidates.add(new RoutingPolicyPublicationService.CandidateDraft(suppliers.get(index), index,
                    "UNSUPPORTED", null, "UNSUPPORTED", null, "UNSUPPORTED", null));
        }
        return new RoutingPolicyPublicationService.RuleDraft(code, code, primary == null ? "AUTO" : "FIXED", primary,
                "SPECIFIED", List.of(buyer), "SPECIFIED", List.of("PROJECT_SUCC"),
                "SPECIFIED", List.of("EQUITY_PRODUCT"), "SPECIFIED", suppliers,
                "SPECIFIED", List.of("SKU_A"), null, "STABLE", "PRICE", "COMPOSITE",
                100, (short) 10, false, candidates);
    }

    private static RoutingPolicyPublicationService.RuleDraft defaultRule() {
        return new RoutingPolicyPublicationService.RuleDraft("GLOBAL_DEFAULT", "全局默认规则", "AUTO", null,
                "ALL", List.of(), "ALL", List.of(), "ALL", List.of(), "ALL", List.of(),
                "ALL", List.of(), null, "STABLE", "PRICE", "COMPOSITE", 9999, (short) 10, true, List.of());
    }

    private static String seedBuyerAndSuppliers(
            BuyerCommandService buyerService, SupplierMapper supplierMapper, LocalDateTime now) {
        String buyerCode = buyerService.createBuyer(new BuyerCommandService.CreateBuyerCommand(
                null, "吾盛后继", "吾盛后继", null, null,
                "AIFULI_MALL", "tenant-routing-succ", now.minusMinutes(1), 1L));
        // AUTO+全部供应商不落候选行；供应商仅为范围校验与后续人工配置预留
        supplierMapper.insert(SupplierDO.builder()
                .supplierCode("QINAMENG_SUCC").supplierName("奇那梦后继").shortName("奇那梦后继")
                .supplierType("STANDARD_SUPPLIER").status(SupplierStatus.ACTIVE.getCode()).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build());
        return buyerCode;
    }

    /** AUTO + 全部供应商规则：分销商/项目/商品类型/供应商四级范围全 ALL，无候选行。 */
    private static RoutingPolicyPublicationService.RuleDraft autoRule(String ruleCode, String ruleName) {
        return RoutingPolicyPublicationSuccessorOwnershipTest.autoAllSuppliersRule(ruleCode, ruleName);
    }

    /** AUTO + 分销商商品类型层级：验证 SPECIFIED 范围明细行落库。 */
    private static RoutingPolicyPublicationService.RuleDraft specifiedDistributorRule(
            String ruleCode, String ruleName, String buyerCode) {
        return new RoutingPolicyPublicationService.RuleDraft(
                ruleCode, ruleName, "AUTO", null,
                "SPECIFIED", List.of(buyerCode),
                "ALL", List.of(),
                "SPECIFIED", List.of("EQUITY_PRODUCT"),
                "ALL", List.of(),
                "SPECIFIED", List.of("SKU_B"),
                null,
                "STABLE", "PRICE", "COMPOSITE",
                100, (short) 10, false,
                List.of());
    }

    private ConfigurableApplicationContext applicationContext() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("aifuli.supply-chain.enabled", true);
        properties.put("aifuli.supply-chain.datasource.url", jdbcUrl());
        properties.put("aifuli.supply-chain.datasource.username", username());
        properties.put("aifuli.supply-chain.datasource.password", password());
        properties.put("aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver");
        return new SpringApplicationBuilder(TestConfiguration.class)
                .web(WebApplicationType.NONE).properties(properties).run();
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
    @Import({SupplyChainDataSourceConfiguration.class, UlidGenerator.class, BusinessNoGenerator.class,
            OutboxEventRepository.class, BuyerCommandService.class, ProductCatalogCommandService.class,
            ProductCatalogQueryService.class, ProductCenterTestConfiguration.class, RoutingPolicyPublicationService.class})
    static class TestConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper().findAndRegisterModules();
        }
    }
}
