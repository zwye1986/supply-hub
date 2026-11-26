package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

/** 单个场景标量的名称、精确 Java 类型、位置、可空性、单位及业务含义。 */
public record PricingVariableSpec(String name, Class<?> valueType, PricingVariableScope scope,
                                  boolean nullable, String unit, String description) {
}
