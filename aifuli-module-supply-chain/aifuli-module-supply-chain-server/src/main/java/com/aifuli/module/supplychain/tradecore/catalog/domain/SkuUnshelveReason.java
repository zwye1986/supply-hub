package com.aifuli.module.supplychain.tradecore.catalog.domain;

/**
 * SKU 全局下架原因，不承载分销商/项目利润状态。
 * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#4-sku-状态迁移与供给联动。
 */
public enum SkuUnshelveReason {
    MANUAL,
    NO_NORMAL_SUPPLIER,
    LEGACY_PARENT_BLOCKED
}
