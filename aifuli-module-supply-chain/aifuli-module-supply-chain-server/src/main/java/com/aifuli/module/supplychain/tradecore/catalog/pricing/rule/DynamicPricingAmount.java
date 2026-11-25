package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.math.BigDecimal;
import java.util.List;

import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicServiceFeeRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicTaxMetadata;

/**
 * 选中分区的整单金额（人民币分）。缺依赖时四个整单金额为空，利润隐藏时保留金额供试算核查。
 * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#52-单区与跨价格区整单计算顺序。
 */
public record DynamicPricingAmount(Status pricingStatus, List<ZoneAmount> zones, Long distributionSubtotalCents,
                                   Long salesSubtotalCents, Long serviceFeeCents, Long salesPayableCents,
                                   DynamicServiceFeeRule serviceFeeRuleSnapshot, DynamicTaxMetadata taxMetadataSnapshot) {
    /** 冻结本次实际选中的分区顺序，保留各自的供给身份。 */
    public DynamicPricingAmount {
        zones = List.copyOf(zones);
    }

    /** 单区和整单共用的内部定价状态。 */
    public enum Status { READY, MARGIN_HIDDEN, DEPENDENCY_MISSING }

    /** 缺成本、零成本及利润不足分别回传给试算与交易编排。 */
    public enum UnavailableReason {
        EFFECTIVE_SUPPLY_PRICE_MISSING, EFFECTIVE_SUPPLY_PRICE_ZERO, DISTRIBUTION_MARGIN_BELOW_THRESHOLD
    }

    /** source 保留同源分区事实、张数及两项原始元值；单价和小计单位为分，利润率为四位小数的展示百分数。 */
    public record ZoneAmount(PricingArtifact.ZonePrice source, Long distributionUnitPriceCents, Long salesUnitPriceCents,
                             Long distributionSubtotalCents, Long salesSubtotalCents, BigDecimal distributionMarginPercent,
                             BigDecimal effectiveHideThresholdPercent, Status zoneStatus, UnavailableReason zoneUnavailableReason) {
    }
}
