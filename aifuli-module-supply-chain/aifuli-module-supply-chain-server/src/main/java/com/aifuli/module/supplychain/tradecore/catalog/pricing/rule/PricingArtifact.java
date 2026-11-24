package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.math.BigDecimal;
import java.util.List;

/**
 * 规则执行阶段的产物。T04 消费原始元值，T07 依据版本与规则编码装配来源及附属配置。
 * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md §3.2、§5.1。
 */
public record PricingArtifact(Long templateVersionId, String matchedRuleCode, List<ZonePrice> zones) {
    /** 保留输入分区顺序，同名分区可通过供给标识区分。 */
    public PricingArtifact {
        zones = List.copyOf(zones);
    }

    /** 静态引用成本且成本缺失或为零时，相应原始单价为空；另一条公式独立求值。 */
    public record ZonePrice(PricingFactInput.Zone zone, BigDecimal rawDistributionPriceYuan,
                            BigDecimal rawSalesPriceYuan) {
    }
}
