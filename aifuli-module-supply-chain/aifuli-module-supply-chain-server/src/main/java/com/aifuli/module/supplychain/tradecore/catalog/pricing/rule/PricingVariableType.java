package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.math.BigDecimal;

/**
 * 定价因子目录的封闭标量类型，用于输入校验、可视化编译与管理端目录元数据。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#71-接口一管理端配置项目基础公式与-preview-试算。
 */
public enum PricingVariableType {
    /** 非空编码或可空文本原串。 */
    STRING(String.class),
    /** 精确有界长整数。 */
    LONG(Long.class),
    /** 精确十进制小数（金额或评分）。 */
    DECIMAL(BigDecimal.class),
    /** 强类型布尔标志，不接受数字或字符串隐式转换。 */
    BOOLEAN(Boolean.class);

    private final Class<?> javaType;

    PricingVariableType(Class<?> javaType) {
        this.javaType = javaType;
    }

    /** 返回运行时事实与条件字面量严格匹配的 Java 类型。 */
    public Class<?> javaType() {
        return javaType;
    }
}
