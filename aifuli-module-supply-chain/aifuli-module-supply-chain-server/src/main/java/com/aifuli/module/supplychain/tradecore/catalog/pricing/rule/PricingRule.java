package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.math.BigDecimal;
import java.util.Map;
import java.util.regex.Pattern;

/** 本条规则的三条表达式与已解码的预设参数。业务附属配置由 T07 按唯一规则编码取得。 */
public record PricingRule(String ruleCode, int priority, String conditionExpression,
                          String distributionPriceExpression, String salesPriceExpression, Map<String, Object> params) {
    private static final Pattern CODE = Pattern.compile("[A-Z0-9][A-Z0-9_-]{0,63}");
    private static final Pattern PARAM = Pattern.compile("cfg[A-Za-z0-9_]+");

    /** 固化规则级参数，确保缓存版本和轨迹不持有调用方的可变对象。 */
    public PricingRule {
        if (ruleCode == null || !CODE.matcher(ruleCode).matches() || priority < 1) {
            throw PricingRuleException.invalid("规则编码或优先级非法");
        }
        params = freezeParams(params);
    }

    /**
     * 统一将空参数视为无预设参数，其余仅接受不能与事实重名的 cfg 标量；具体参数约束由预设目录负责。
     * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#31-request--input--output-三域上下文与多场景扩展点。
     */
    static Map<String, Object> freezeParams(Map<String, Object> params) {
        if (params == null) {
            return Map.of();
        }
        for (var entry : params.entrySet()) {
            Object value = entry.getValue();
            if (entry.getKey() == null || !PARAM.matcher(entry.getKey()).matches()
                    || !(value instanceof String || value instanceof Long || value != null && value.getClass() == BigDecimal.class)) {
                throw PricingRuleException.invalid("规则参数必须是 cfg 前缀的字符串、长整数或十进制数");
            }
        }
        return Map.copyOf(params);
    }
}
