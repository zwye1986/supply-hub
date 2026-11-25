package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

/**
 * 可视化文本叶子的确定性编译入口，权限来自场景元数据；原始关键词按字面量保真。
 * 编译结果仍须进入 PricingRuleEngine 的 AST 与预编译路径。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#movie-pricing-text-contains。
 */
public enum PricingTextOperator {
    /** 原串包含连续关键词。 */
    CONTAINS,
    /** 原串已知且不包含连续关键词；未知原串不能因否定而命中。 */
    NOT_CONTAINS;

    /** 字段与关键词均验证后编译，禁止将字段名或关键词注入为表达式语法。 */
    public String compileCondition(PricingSceneSchema schema, String field, String keyword) {
        if (!schema.textConditionVariableNames().contains(field)) {
            throw PricingRuleException.invalid("该字段未开放文本包含：" + field);
        }
        validateKeyword(keyword);
        String literal = keyword.replace("\\", "\\\\").replace("\"", "\\\"");
        String call = PricingExpressionCompiler.CONTAINS_TEXT + "(" + field + ", \"" + literal + "\")";
        return "(" + field + " != null && " + (this == NOT_CONTAINS ? "!" : "") + call + ")";
    }

    /** 编译期检查关键词，保留有意义的空格、标点及大小写，拒绝空白和控制字符。 */
    static void validateKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            throw PricingRuleException.invalid("文本包含关键词须为非空白字符串");
        }
        for (int index = 0; index < keyword.length(); index++) {
            char current = keyword.charAt(index);
            if (Character.isISOControl(current)) {
                throw PricingRuleException.invalid("文本包含关键词不能含控制字符");
            }
            if (Character.isHighSurrogate(current)) {
                if (index + 1 >= keyword.length() || !Character.isLowSurrogate(keyword.charAt(++index))) {
                    throw PricingRuleException.invalid("文本包含关键词含无效代理字符");
                }
            } else if (Character.isLowSurrogate(current)) {
                throw PricingRuleException.invalid("文本包含关键词含无效代理字符");
            }
        }
    }
}
