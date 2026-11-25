package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

/**
 * 可视化规则确定性编译产出的三条 QLExpress 表达式。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#34-可视化条件组与手写表达式。
 */
public record PricingVisualExpressions(
        String conditionExpression,
        String distributionPriceExpression,
        String salesPriceExpression) {
}
