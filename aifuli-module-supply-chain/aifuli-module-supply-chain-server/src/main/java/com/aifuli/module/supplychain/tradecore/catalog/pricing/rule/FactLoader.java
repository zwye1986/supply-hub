package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

/**
 * 场景事实装载口。实现方校验权威数据或模拟入参，在此完成单位转换并冻结事实。
 * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md §3.1。
 */
@FunctionalInterface
public interface FactLoader<P> {
    /** 按请求场景和已注册的变量规格生成只读输入。 */
    PricingFactInput loadAndValidate(PricingRequest<P> request, PricingSceneSchema schema);
}
