package com.aifuli.module.supplychain.routing.application;

import com.aifuli.module.supplychain.routing.dal.dataobject.StdRoutingRuleDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.StdRoutingRuleScopeDO;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 已发布规则裁决的纯逻辑测试：SKU特异性、七级顺序、停用跳过与同层裁决。
 * 设计见 {@code docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#81-匹配算法}。
 */
class SupplierRoutingRuleMatchingTest {

    private static final String BUYER = "BUYER_A";
    private static final String PROJECT = "PROJECT_A";
    private static final String PRODUCT_TYPE = "EQUITY_PRODUCT";
    private static final String SKU = "SKU_A";

    @Test
    void specifiedSkuWinsBeforeAllProductHigherTier() {
        StdRoutingRuleDO allFull = rule(1L, "FULL_ALL", "SPECIFIED", "SPECIFIED",
                "SPECIFIED", "SPECIFIED", 0, (short) 10);
        StdRoutingRuleDO skuType = rule(2L, "SKU_TYPE", "ALL", "ALL",
                "SPECIFIED", "ALL", 100, (short) 10);
        skuType.setProductMode("SPECIFIED");
        assertThat(select(List.of(allFull, skuType))).isEqualTo(skuType);
    }

    @Test
    void specifiedSkuStillRequiresOtherDimensionsAndEnabledStatus() {
        StdRoutingRuleDO specified = rule(1L, "SKU_PROJECT", "ALL", "SPECIFIED",
                "SPECIFIED", "ALL", 0, (short) 10);
        specified.setProductMode("SPECIFIED");
        StdRoutingRuleDO global = rule(2L, "GLOBAL_DEFAULT", "ALL", "ALL",
                "ALL", "ALL", 0, (short) 10);
        List<StdRoutingRuleDO> rules = List.of(specified, global);
        List<StdRoutingRuleScopeDO> scopes = scopesFor(rules);
        assertThat(SupplierRoutingApplicationService.selectMatchedRule(
                rules, scopes, BUYER, "OTHER_PROJECT", PRODUCT_TYPE, SKU)).isEqualTo(global);
        specified.setStatus((short) 20);
        assertThat(select(rules)).isEqualTo(global);
    }

    @Test
    void sameSpuOtherSkuFallsBackAndSameSpecificityRetainsTierPriorityAndCode() {
        StdRoutingRuleDO specified = rule(1L, "SKU_TYPE", "ALL", "ALL",
                "SPECIFIED", "ALL", 0, (short) 10);
        specified.setProductMode("SPECIFIED");
        StdRoutingRuleDO global = rule(2L, "GLOBAL_DEFAULT", "ALL", "ALL",
                "ALL", "ALL", 0, (short) 10);
        List<StdRoutingRuleScopeDO> otherSkuScopes = List.of(
                scope(1L, "PRODUCT_TYPE", PRODUCT_TYPE), scope(1L, "PLATFORM_SKU", "OTHER_SKU"));
        assertThat(SupplierRoutingApplicationService.selectMatchedRule(
                List.of(specified, global), otherSkuScopes, BUYER, PROJECT, PRODUCT_TYPE, SKU)).isEqualTo(global);

        StdRoutingRuleDO skuFull = rule(3L, "SKU_FULL", "SPECIFIED", "SPECIFIED",
                "SPECIFIED", "SPECIFIED", 99, (short) 10);
        skuFull.setProductMode("SPECIFIED");
        assertThat(select(List.of(specified, skuFull, global))).isEqualTo(skuFull);
        StdRoutingRuleDO earlier = rule(4L, "AAA", "ALL", "ALL",
                "SPECIFIED", "ALL", 0, (short) 10);
        earlier.setProductMode("SPECIFIED");
        assertThat(select(List.of(specified, earlier))).isEqualTo(earlier);
        earlier.setRulePriority(10);
        assertThat(select(List.of(specified, earlier))).isEqualTo(specified);
    }

    @Test
    void conflictKeyIncludesProductSpecificity() {
        StdRoutingRuleDO all = rule(1L, "SAME_CODE", "ALL", "ALL",
                "SPECIFIED", "ALL", 0, (short) 10);
        StdRoutingRuleDO specified = rule(2L, "SAME_CODE", "ALL", "ALL",
                "SPECIFIED", "ALL", 0, (short) 10);
        specified.setProductMode("SPECIFIED");
        assertThat(select(List.of(all, specified))).isEqualTo(specified);
        all.setProductMode("SPECIFIED");
        assertThatThrownBy(() -> select(List.of(all, specified)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("conflicting rules");
    }

    @Test
    void fourDimensionWinsBeforeOtherTiersRegardlessOfRulePriority() {
        StdRoutingRuleDO full = rule(1L, "FULL", "SPECIFIED", "SPECIFIED",
                "SPECIFIED", "SPECIFIED", 100, (short) 10);
        StdRoutingRuleDO buyerProjectType = rule(2L, "BUYER_PROJECT_TYPE", "SPECIFIED", "SPECIFIED",
                "SPECIFIED", "ALL", 0, (short) 10);
        StdRoutingRuleDO buyerType = rule(3L, "BUYER_TYPE", "SPECIFIED", "ALL",
                "SPECIFIED", "ALL", 0, (short) 10);
        StdRoutingRuleDO projectType = rule(4L, "PROJECT_TYPE", "ALL", "SPECIFIED",
                "SPECIFIED", "ALL", 0, (short) 10);
        StdRoutingRuleDO type = rule(5L, "TYPE", "ALL", "ALL",
                "SPECIFIED", "ALL", 0, (short) 10);
        StdRoutingRuleDO global = rule(6L, "GLOBAL_DEFAULT", "ALL", "ALL",
                "ALL", "ALL", 0, (short) 10);
        assertThat(select(List.of(global, type, projectType, buyerType, buyerProjectType, full))).isEqualTo(full);
    }

    @Test
    void distributorProjectProductTypeWinsBeforeDistributorProductType() {
        StdRoutingRuleDO buyerProjectType = rule(1L, "BUYER_PROJECT_TYPE", "SPECIFIED", "SPECIFIED",
                "SPECIFIED", "ALL", 100, (short) 10);
        StdRoutingRuleDO buyerType = rule(2L, "BUYER_TYPE", "SPECIFIED", "ALL",
                "SPECIFIED", "ALL", 0, (short) 10);
        assertThat(select(List.of(buyerType, buyerProjectType))).isEqualTo(buyerProjectType);
    }

    @Test
    void disabledRuleIsSkippedBeforeTryingSameAndLowerTiers() {
        StdRoutingRuleDO disabledFull = rule(1L, "FULL", "SPECIFIED", "SPECIFIED",
                "SPECIFIED", "SPECIFIED", 0, (short) 20);
        StdRoutingRuleDO buyerType = rule(2L, "BUYER_TYPE", "SPECIFIED", "ALL",
                "SPECIFIED", "ALL", 20, (short) 10);
        StdRoutingRuleDO buyerTypeFirst = rule(3L, "BUYER_TYPE_FIRST", "SPECIFIED", "ALL",
                "SPECIFIED", "ALL", 10, (short) 10);
        StdRoutingRuleDO type = rule(4L, "TYPE", "ALL", "ALL",
                "SPECIFIED", "ALL", 0, (short) 10);
        assertThat(select(List.of(type, buyerType, disabledFull, buyerTypeFirst)))
                .isEqualTo(buyerTypeFirst);
    }

    @Test
    void projectThenProductTypeThenEnabledGlobalFallback() {
        StdRoutingRuleDO projectType = rule(1L, "PROJECT_TYPE", "ALL", "SPECIFIED",
                "SPECIFIED", "ALL", 0, (short) 10);
        StdRoutingRuleDO type = rule(2L, "TYPE", "ALL", "ALL",
                "SPECIFIED", "ALL", 0, (short) 10);
        StdRoutingRuleDO global = rule(3L, "GLOBAL_DEFAULT", "ALL", "ALL",
                "ALL", "ALL", 0, (short) 10);
        List<StdRoutingRuleDO> rules = List.of(global, type, projectType);
        List<StdRoutingRuleScopeDO> scopes = scopesFor(rules);
        assertThat(SupplierRoutingApplicationService.selectMatchedRule(
                rules, scopes, "OTHER", PROJECT, PRODUCT_TYPE, SKU)).isEqualTo(projectType);
        assertThat(SupplierRoutingApplicationService.selectMatchedRule(
                rules, scopes, "OTHER", "OTHER", PRODUCT_TYPE, SKU)).isEqualTo(type);
        assertThat(SupplierRoutingApplicationService.selectMatchedRule(
                rules, scopes, "OTHER", "OTHER", "OTHER", SKU)).isEqualTo(global);
        global.setStatus((short) 20);
        assertThatThrownBy(() -> SupplierRoutingApplicationService.selectMatchedRule(
                rules, scopes, "OTHER", "OTHER", "OTHER", SKU))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("matched enabled rule");
    }

    @Test
    void productTypeRuleWinsOverDistributorProjectRule() {
        StdRoutingRuleDO type = rule(1L, "TYPE", "ALL", "ALL",
                "SPECIFIED", "ALL", 100, (short) 10);
        StdRoutingRuleDO buyerProject = rule(2L, "BUYER_PROJECT", "SPECIFIED", "SPECIFIED",
                "ALL", "ALL", 0, (short) 10);
        assertThat(select(List.of(buyerProject, type))).isEqualTo(type);
    }

    @Test
    void distributorProjectRuleMatchesAnyProductTypeBeforeGlobalFallback() {
        StdRoutingRuleDO buyerProject = rule(1L, "BUYER_PROJECT", "SPECIFIED", "SPECIFIED",
                "ALL", "ALL", 100, (short) 10);
        StdRoutingRuleDO global = rule(2L, "GLOBAL_DEFAULT", "ALL", "ALL",
                "ALL", "ALL", 0, (short) 10);
        List<StdRoutingRuleDO> rules = List.of(global, buyerProject);
        List<StdRoutingRuleScopeDO> scopes = scopesFor(rules);
        assertThat(SupplierRoutingApplicationService.selectMatchedRule(
                rules, scopes, BUYER, PROJECT, "OTHER", SKU)).isEqualTo(buyerProject);
        assertThat(SupplierRoutingApplicationService.selectMatchedRule(
                rules, scopes, BUYER, "OTHER", "OTHER", SKU)).isEqualTo(global);
        buyerProject.setStatus((short) 20);
        assertThat(SupplierRoutingApplicationService.selectMatchedRule(
                rules, scopes, BUYER, PROJECT, "OTHER", SKU)).isEqualTo(global);
    }

    @Test
    void invalidPublishedScopeFailsClosed() {
        StdRoutingRuleDO unsupported = rule(1L, "BUYER_ONLY", "SPECIFIED", "ALL",
                "ALL", "ALL", 0, (short) 10);
        assertThatThrownBy(() -> select(List.of(unsupported)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("unsupported scope");
    }

    private static StdRoutingRuleDO select(List<StdRoutingRuleDO> rules) {
        return SupplierRoutingApplicationService.selectMatchedRule(
                rules, scopesFor(rules), BUYER, PROJECT, PRODUCT_TYPE, SKU);
    }

    private static List<StdRoutingRuleScopeDO> scopesFor(List<StdRoutingRuleDO> rules) {
        return rules.stream().flatMap(rule -> {
            java.util.ArrayList<StdRoutingRuleScopeDO> result = new java.util.ArrayList<>();
            if ("SPECIFIED".equals(rule.getDistributorMode())) {
                result.add(scope(rule.getId(), "DISTRIBUTOR", BUYER));
            }
            if ("SPECIFIED".equals(rule.getProjectMode())) {
                result.add(scope(rule.getId(), "PROJECT", PROJECT));
            }
            if ("SPECIFIED".equals(rule.getProductTypeMode())) {
                result.add(scope(rule.getId(), "PRODUCT_TYPE", PRODUCT_TYPE));
            }
            if ("SPECIFIED".equals(rule.getProductMode())) {
                result.add(scope(rule.getId(), "PLATFORM_SKU", SKU));
            }
            return result.stream();
        }).toList();
    }

    private static StdRoutingRuleScopeDO scope(Long ruleId, String kind, String code) {
        return StdRoutingRuleScopeDO.builder()
                .ruleId(ruleId).scopeKind(kind).scopeCode(code).build();
    }

    private static StdRoutingRuleDO rule(Long id, String code, String distributor,
                                         String project, String productType, String supplier,
                                         int priority, short status) {
        return StdRoutingRuleDO.builder().id(id).ruleCode(code)
                .distributorMode(distributor).projectMode(project)
                .productTypeMode(productType).supplierMode(supplier).productMode("ALL")
                .rulePriority(priority).status(status).build();
    }
}
