package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

/**
 * 单个场景标量的名称、精确 Java 类型、位置、可空性、单位、业务含义与文本搜索权限。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#movie-pricing-text-contains。
 */
public record PricingVariableSpec(String name, Class<?> valueType, PricingVariableScope scope,
                                  boolean nullable, String unit, String description, boolean textSearchable) {
    /** 既有场景注册默认不开放文本包含，保留原六参数调用方式。 */
    public PricingVariableSpec(String name, Class<?> valueType, PricingVariableScope scope,
                               boolean nullable, String unit, String description) {
        this(name, valueType, scope, nullable, unit, description, false);
    }

    /** 只有条件域 String 可以显式获得包含权限，价格域及其他类型不能越权注册。 */
    public PricingVariableSpec {
        if (textSearchable && (valueType != String.class || scope != PricingVariableScope.CONDITION_AND_PRICE)) {
            throw new IllegalArgumentException("文本包含仅支持条件域字符串");
        }
    }
}
