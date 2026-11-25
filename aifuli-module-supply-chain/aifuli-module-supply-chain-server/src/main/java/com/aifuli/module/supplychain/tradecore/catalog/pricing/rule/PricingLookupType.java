package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

/**
 * 管理端远程选择器的封闭查找数据源类型（仅当 control == REMOTE_SELECT 时非空）。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#movie-pricing-factor-lookup。
 */
public enum PricingLookupType {
    /** 标准城市编码检索。 */
    CITY,
    /** 标准影院编码检索。 */
    CINEMA,
    /** 标准影片编码检索。 */
    FILM,
    /** 供应链电影服务 SKU 编码检索。 */
    MOVIE_SKU
}
