package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

/** 变量允许出现的位置。价格区事实只能在场次匹配结束后使用。 */
public enum PricingVariableScope {
    CONDITION_AND_PRICE, PRICE_ONLY
}
