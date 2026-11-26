package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

/** Java 写入的计算结果与可选解释；NONE 模式下 explanation 恒为空。 */
public record PricingOutput(PricingArtifact artifact, PricingExplanation explanation) {
}
