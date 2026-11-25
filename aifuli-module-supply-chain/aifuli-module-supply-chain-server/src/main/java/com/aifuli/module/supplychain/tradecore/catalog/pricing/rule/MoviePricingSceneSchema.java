package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.util.List;

/**
 * 电影专属的场次事实，与公共数量、SKU、市场价及成本组成电影变量白名单。
 * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md §3.3。
 */
final class MoviePricingSceneSchema {
    /** 仅在场景注册表初始化时创建，供编译和事实验证共享。 */
    static PricingSceneSchema create() {
        return new PricingSceneSchema(List.of(PricingSceneSchema.code("cityCode", "城市编码"),
                PricingSceneSchema.code("cinemaCode", "影院编码"), PricingSceneSchema.code("filmCode", "影片编码")));
    }

    private MoviePricingSceneSchema() {
    }
}
