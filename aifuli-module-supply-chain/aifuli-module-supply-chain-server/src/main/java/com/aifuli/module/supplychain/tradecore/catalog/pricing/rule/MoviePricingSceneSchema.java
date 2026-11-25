package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.util.List;

/**
 * 电影专属的场次事实，与公共数量、SKU、市场价及成本组成电影变量白名单。
 * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md §3.3。
 */
final class MoviePricingSceneSchema {
    /** 保留主数据类型标签、排期制式及影厅原串，统一作为条件字段使用。 */
    static final String FILM_TYPE = "filmType";
    static final String VERSION_TYPE = "versionType";
    static final String HALL_NAME = "hallName";

    /** 仅在场景注册表初始化时创建，供编译和事实验证共享。 */
    static PricingSceneSchema create() {
        return new PricingSceneSchema(List.of(PricingSceneSchema.code("cityCode", "城市编码"),
                PricingSceneSchema.code("cinemaCode", "影院编码"), PricingSceneSchema.code("filmCode", "影片编码"),
                searchableText(FILM_TYPE, "影片类型标签原串"), searchableText(VERSION_TYPE, "放映制式原串"),
                searchableText(HALL_NAME, "影厅全名")));
    }

    /**
     * 仅上述三个可空字段开放包含运算；真实来源由电影服务装配。
     * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#movie-pricing-text-contains。
     */
    private static PricingVariableSpec searchableText(String name, String description) {
        return new PricingVariableSpec(name, String.class, PricingVariableScope.CONDITION_AND_PRICE,
                true, "", description, true);
    }

    private MoviePricingSceneSchema() {
    }
}
