package com.aifuli.module.supplychain.routing.application;

import java.util.List;

/**
 * 启用规则的五维范围身份；集合顺序不参与判重，供应商执行顺序由候选配置另行保留。
 * 设计见 docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#62-同范围判重。
 */
public record RoutingRuleScopeKey(String distributorMode, List<String> distributorCodes,
                                  String projectMode, List<String> projectCodes,
                                  String productTypeMode, List<String> productTypeCodes,
                                  String productMode, List<String> skuCodes,
                                  String supplierMode, List<String> supplierCodes) {

    public static RoutingRuleScopeKey of(String distributorMode, List<String> distributorCodes,
            String projectMode, List<String> projectCodes, String productTypeMode, List<String> productTypeCodes,
            String productMode, List<String> skuCodes, String routeMode, String supplierMode,
            List<String> supplierCodes, String primarySupplierCode) {
        boolean fixed = "FIXED".equals(routeMode);
        return new RoutingRuleScopeKey(distributorMode, canonical(distributorCodes),
                projectMode, canonical(projectCodes), productTypeMode, canonical(productTypeCodes),
                productMode, canonical(skuCodes), fixed ? RoutingRuleScopeMode.SPECIFIED.name() : supplierMode,
                canonical(fixed ? List.of(primarySupplierCode) : supplierCodes));
    }

    private static List<String> canonical(List<String> codes) {
        return codes == null ? List.of() : codes.stream().distinct().sorted().toList();
    }
}
