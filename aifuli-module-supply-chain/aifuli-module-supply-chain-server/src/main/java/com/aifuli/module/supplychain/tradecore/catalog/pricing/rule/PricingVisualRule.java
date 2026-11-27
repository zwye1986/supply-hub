package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 可视化条件组与两项单票公式的纯域不可变配置模型（visual_schema_version = 1）。
 * 列表拷贝保留潜在空元素，由确定性编译器统一返回 INVALID_RULE。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#34-可视化条件组与手写表达式。
 */
public record PricingVisualRule(
        ConditionMode conditionMode,
        LogicalJoin groupJoin,
        List<ConditionGroup> groups,
        PriceFormula distributionFormula,
        PriceFormula salesFormula) {

    /** 当前唯一支持的可视化配置结构版本号。 */
    public static final int CURRENT_SCHEMA_VERSION = 1;

    public PricingVisualRule {
        groups = freezeAllowingNullElements(groups);
    }

    /** 条件匹配模式：按条件组组合或末位兜底常真。 */
    public enum ConditionMode {
        CONDITIONS,
        ALWAYS_TRUE
    }

    /** 组间及组内逻辑连接词。 */
    public enum LogicalJoin {
        AND("&&"),
        OR("||");

        private final String symbol;

        LogicalJoin(String symbol) {
            this.symbol = symbol;
        }

        /** 返回 QLExpress 逻辑运算符。 */
        public String symbol() {
            return symbol;
        }
    }

    /** 第一层条件组，最多 8 组，每组 1..8 个条件叶子。 */
    public record ConditionGroup(LogicalJoin join, List<ConditionLeaf> conditions) {
        public ConditionGroup {
            conditions = freezeAllowingNullElements(conditions);
        }
    }

    /** 单个条件叶子；IN/NOT_IN 传列表（1..50 项），其余运算符传单值标量。 */
    public record ConditionLeaf(String field, PricingConditionOperator operator, Object value) {
        public ConditionLeaf {
            if (value instanceof List<?> list) {
                value = freezeAllowingNullElements(list);
            }
        }
    }

    /** 单票公式模式：直接市场价或基价乘系数加减固定元金额。 */
    public enum FormulaMode {
        DIRECT_MARKET_PRICE,
        FORMULA
    }

    /** 自定义公式基价变量。 */
    public enum PriceBase {
        MARKET_PRICE(PricingSceneSchema.MARKET_PRICE),
        SUPPLY_PRICE(PricingSceneSchema.SUPPLY_PRICE);

        private final String variableName;

        PriceBase(String variableName) {
            this.variableName = variableName;
        }

        /** 返回对应的表达式变量名。 */
        public String variableName() {
            return variableName;
        }
    }

    /** 自定义公式固定金额加减方向。 */
    public enum FormulaOperator {
        ADD("+"),
        SUBTRACT("-");

        private final String symbol;

        FormulaOperator(String symbol) {
            this.symbol = symbol;
        }

        /** 返回算术运算符文本。 */
        public String symbol() {
            return symbol;
        }
    }

    /** 分销或销售单票公式定义。 */
    public record PriceFormula(
            FormulaMode mode,
            PriceBase base,
            BigDecimal factor,
            FormulaOperator operator,
            BigDecimal operand) {

        /** 构造直接按市场价出价的公式。 */
        public static PriceFormula directMarketPrice() {
            return new PriceFormula(FormulaMode.DIRECT_MARKET_PRICE, null, null, null, null);
        }

        /** 构造基价乘正系数加减非负固定金额的公式。 */
        public static PriceFormula formula(PriceBase base, BigDecimal factor,
                                           FormulaOperator operator, BigDecimal operand) {
            return new PriceFormula(FormulaMode.FORMULA, base, factor, operator, operand);
        }
    }

    private static <T> List<T> freezeAllowingNullElements(List<T> source) {
        if (source == null) {
            return null;
        }
        return Collections.unmodifiableList(new ArrayList<>(source));
    }
}
