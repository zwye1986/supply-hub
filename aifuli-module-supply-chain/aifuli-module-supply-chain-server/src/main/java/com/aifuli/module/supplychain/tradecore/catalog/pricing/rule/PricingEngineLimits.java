package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

/** 单表达式预算、最大字符数、语义嵌套深度、版本规则数以及发布版本缓存容量。 */
public record PricingEngineLimits(int expressionTimeoutMs, int maxExpressionLength, int maxAstDepth,
                                  int maxRulesPerVersion, int compiledCacheMaxSize) {
    /** 详细设计 §3.5 默认值，配置层可逐项覆盖。 */
    public static final PricingEngineLimits DEFAULT = new PricingEngineLimits(20, 4096, 32, 100, 512);

    /** 禁止因零或负值意外取消资源限制。 */
    public PricingEngineLimits {
        if (expressionTimeoutMs <= 0 || maxExpressionLength <= 0 || maxAstDepth <= 0
                || maxRulesPerVersion <= 0 || compiledCacheMaxSize <= 0) {
            throw new IllegalArgumentException("定价引擎的五项资源限制必须为正整数");
        }
    }
}
