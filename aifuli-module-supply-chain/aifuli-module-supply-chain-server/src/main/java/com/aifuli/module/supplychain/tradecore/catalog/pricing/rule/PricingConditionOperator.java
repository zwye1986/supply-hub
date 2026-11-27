package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

/**
 * 可视化条件叶子与因子目录的封闭运算符枚举。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#34-可视化条件组与手写表达式。
 */
public enum PricingConditionOperator {
    EQ("=="),
    NE("!="),
    IN("=="),
    NOT_IN("!="),
    CONTAINS(null),
    NOT_CONTAINS(null),
    GT(">"),
    GE(">="),
    LT("<"),
    LE("<=");

    private final String comparisonSymbol;

    PricingConditionOperator(String comparisonSymbol) {
        this.comparisonSymbol = comparisonSymbol;
    }

    /** 是否接收 1..50 项多选集合。 */
    public boolean isMultiValue() {
        return this == IN || this == NOT_IN;
    }

    /** 是否为受控文本子串包含运算。 */
    public boolean isTextSearch() {
        return this == CONTAINS || this == NOT_CONTAINS;
    }

    /** 转换为既有文本包含运算符。 */
    public PricingTextOperator toTextOperator() {
        return switch (this) {
            case CONTAINS -> PricingTextOperator.CONTAINS;
            case NOT_CONTAINS -> PricingTextOperator.NOT_CONTAINS;
            default -> throw PricingRuleException.invalid("非文本包含运算符：" + this);
        };
    }

    /** 返回二元比较符文本（用于单值比较与多选展开）。 */
    public String comparisonSymbol() {
        if (comparisonSymbol == null) {
            throw PricingRuleException.invalid("运算符无对应比较符号：" + this);
        }
        return comparisonSymbol;
    }

    /** 校验该因子类型是否允许注册该运算符。 */
    public boolean isSupportedBy(PricingVariableType type) {
        return switch (type) {
            case STRING -> this == EQ || this == NE || this == IN || this == NOT_IN
                    || this == CONTAINS || this == NOT_CONTAINS;
            case BOOLEAN -> this == EQ || this == NE;
            case LONG, DECIMAL -> this == EQ || this == NE || this == IN || this == NOT_IN
                    || this == GT || this == GE || this == LT || this == LE;
        };
    }
}
