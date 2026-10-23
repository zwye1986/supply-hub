package com.aifuli.module.supplychain.tradecore.catalog.pricing;

import java.util.Objects;

/**
 * 新建或复活项目商品后的通用定价同步初始化事件。
 * 监听器与目录写入处于同一事务：分销商层已有版本时立即发布项目全继承版本，否则保留 UNPRICED。
 * restoreInheritance 仅表示已移除商品在未传行内定价时恢复五组继承，不能由有效商品重复添加触发。
 * 设计见 {@code docs/superpowers/specs/2026-09-15-generic-batch-pricing-design.md#52-项目商品移除后重新添加的五组继承恢复2026-10-23}。
 */
public record ProjectListingPricingInitializationEvent(Long listingId, Long operatorId, boolean restoreInheritance) {

    public ProjectListingPricingInitializationEvent {
        Objects.requireNonNull(listingId, "listingId is required");
    }
}
