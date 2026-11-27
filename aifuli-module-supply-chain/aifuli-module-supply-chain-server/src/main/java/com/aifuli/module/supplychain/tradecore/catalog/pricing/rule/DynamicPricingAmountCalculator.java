package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingAmount.Status;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingAmount.UnavailableReason;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingAmount.ZoneAmount;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicAncillaryConfig;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicHideRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingArtifact.ZonePrice;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingFactInput.Zone;

/**
 * 将模板或基础公式的原始单价统一结算为人民币分。只依赖冻结的分区事实和本次唯一配置。
 * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#5-金额计算整单服务费逐区利润隐藏与列表起价口径。
 */
public final class DynamicPricingAmountCalculator {
    /** 纯计算工具，无实例状态。 */
    private DynamicPricingAmountCalculator() {
    }

    /** 用项目公式结算单区，保留与 T03 同构的原始元值；列表和整单均可复用。 */
    public static ZoneAmount calculateBaseZone(Zone zone, DynamicPricingConfig config) {
        requireArgument(zone, "分区事实不能为空");
        requireArgument(config, "基础定价配置不能为空");
        BigDecimal marketPrice = zone.marketPrice();
        validateMarketPrice(marketPrice);
        try {
            ZonePrice raw = new ZonePrice(zone, config.distributionRule().evaluate(marketPrice),
                    config.salesRule().evaluate(marketPrice));
            return settleZone(raw, config.hideRule());
        } catch (ArithmeticException ex) {
            throw new PricingRuleException(PricingRuleException.Kind.EXECUTION_FAILED, "基础公式运算失败", ex);
        }
    }

    /** 使用同一项目公式版本逐区求原始价，再复用模板的整单结算顺序。 */
    public static DynamicPricingAmount calculateBaseOrder(List<Zone> zones, DynamicPricingConfig config) {
        requireArgument(zones, "分区列表不能为空");
        requireArgument(config, "基础定价配置不能为空");
        List<ZoneAmount> amounts = zones.stream().map(zone -> calculateBaseZone(zone, config)).toList();
        return summarize(amounts, config.ancillaryConfig());
    }

    /**
     * 结算一个分区；列表也可以单独调用本方法获得各候选区的可售单价。
     * 缺成本时保留各自已算出的单价和小计；成本充足时任何空单价都属于执行错误。
     */
    public static ZoneAmount calculateZone(ZonePrice price, DynamicHideRule hideRule) {
        requireArgument(price, "分区原始价格不能为空");
        requireArgument(hideRule, "利润隐藏规则不能为空");
        requireArgument(price.zone(), "分区事实不能为空");
        validateMarketPrice(price.zone().marketPrice());
        return settleZone(price, hideRule);
    }

    /** 两种单价来源均先校验市场价，再判断成本依赖并按分区结算。 */
    private static ZoneAmount settleZone(ZonePrice price, DynamicHideRule hideRule) {
        Zone zone = price.zone();
        BigDecimal supplyPrice = zone.supplyPrice();
        // 分区可以直接传入金额内核。先拒绝非法成本，仅对未知成本和真实零成本保留依赖缺失状态。
        if (supplyPrice != null && (supplyPrice.signum() < 0 || supplyPrice.stripTrailingZeros().scale() > 2)) {
            throw PricingRuleException.failed("供应成本必须非负且精确到分");
        }
        BigDecimal threshold = hideRule.effectiveThreshold();
        boolean missingCost = supplyPrice == null || supplyPrice.signum() == 0;
        try {
            // 先检查两条原始公式的结果，再按单票舍入到分，最后乘本区数量。
            Long distribution = unitCents(price.rawDistributionPriceYuan(), missingCost);
            Long sales = unitCents(price.rawSalesPriceYuan(), missingCost);
            Long distributionSubtotal = distribution == null ? null : Math.multiplyExact(distribution, zone.seatCount());
            Long salesSubtotal = sales == null ? null : Math.multiplyExact(sales, zone.seatCount());

            if (missingCost) {
                UnavailableReason reason = supplyPrice == null ? UnavailableReason.EFFECTIVE_SUPPLY_PRICE_MISSING
                        : UnavailableReason.EFFECTIVE_SUPPLY_PRICE_ZERO;
                return new ZoneAmount(price, distribution, sales, distributionSubtotal, salesSubtotal,
                        null, threshold, Status.DEPENDENCY_MISSING, reason);
            }

            // 成本事实为精确的分；用十进制交叉相乘比较，阈值相等时可售。
            BigDecimal supplyCents = BigDecimal.valueOf(supplyPrice.movePointRight(2).longValueExact());
            BigDecimal profitTimes100 = BigDecimal.valueOf(distribution).subtract(supplyCents).movePointRight(2);
            boolean hidden = threshold != null && profitTimes100.compareTo(threshold.multiply(supplyCents)) < 0;
            BigDecimal marginPercent = profitTimes100.divide(supplyCents, 4, RoundingMode.HALF_UP);
            return new ZoneAmount(price, distribution, sales, distributionSubtotal, salesSubtotal, marginPercent, threshold,
                    hidden ? Status.MARGIN_HIDDEN : Status.READY, hidden ? UnavailableReason.DISTRIBUTION_MARGIN_BELOW_THRESHOLD : null);
        } catch (ArithmeticException ex) {
            throw new PricingRuleException(PricingRuleException.Kind.EXECUTION_FAILED, "分区金额无法精确表示为人民币分", ex);
        }
    }

    /**
     * 接收已选分区的原始价格（模板直接使用 PricingArtifact.zones），按唯一配置结算。
     * 整单缺成本优先于利润隐藏，利润隐藏时保留金额，整单费用仅以销售小计计算一次。
     */
    public static DynamicPricingAmount calculateOrder(List<ZonePrice> prices, DynamicAncillaryConfig config) {
        requireArgument(prices, "分区原始价格列表不能为空");
        requireArgument(config, "附属配置不能为空");
        List<ZoneAmount> amounts = prices.stream().map(price -> calculateZone(price, config.hideRule())).toList();
        return summarize(amounts, config);
    }

    /** 两条路径均在完成逐区验算后进入此处，按选区状态决定是否结算整单费用。 */
    private static DynamicPricingAmount summarize(List<ZoneAmount> zones, DynamicAncillaryConfig config) {
        if (zones.isEmpty()) {
            throw PricingRuleException.failed("金额汇总至少需要一个选中分区");
        }
        // 先得到所有分区的状态和诊断。只要有一处缺成本，整单便没有可结算的小计。
        if (zones.stream().anyMatch(zone -> zone.zoneStatus() == Status.DEPENDENCY_MISSING)) {
            return new DynamicPricingAmount(Status.DEPENDENCY_MISSING, zones, null, null, null, null,
                    config.serviceFeeRule(), config.taxMetadata());
        }
        try {
            long distributionSubtotal = 0;
            long salesSubtotal = 0;
            Status status = Status.READY;
            for (ZoneAmount zone : zones) {
                distributionSubtotal = Math.addExact(distributionSubtotal, zone.distributionSubtotalCents());
                salesSubtotal = Math.addExact(salesSubtotal, zone.salesSubtotalCents());
                if (zone.zoneStatus() == Status.MARGIN_HIDDEN) {
                    status = Status.MARGIN_HIDDEN;
                }
            }
            // 税务和文案仅随单冻结，均不改变本次实收费用和前面的利润判断。
            long serviceFee = roundedCents(config.serviceFeeRule().evaluate(salesSubtotal));
            long salesPayable = Math.addExact(salesSubtotal, serviceFee);
            return new DynamicPricingAmount(status, zones, distributionSubtotal, salesSubtotal, serviceFee, salesPayable,
                    config.serviceFeeRule(), config.taxMetadata());
        } catch (ArithmeticException ex) {
            throw new PricingRuleException(PricingRuleException.Kind.EXECUTION_FAILED, "整单金额超出人民币分表示范围", ex);
        }
    }

    /** 分区市场价必填且须能精确到分，见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#52-单区与跨价格区整单计算顺序。 */
    private static void validateMarketPrice(BigDecimal marketPrice) {
        if (marketPrice == null || marketPrice.signum() < 0 || marketPrice.stripTrailingZeros().scale() > 2) {
            throw PricingRuleException.failed("分区市场价必须非负且精确到分");
        }
    }

    /** 必需参数缺失属于本次调用的执行错误，保留中文上下文供入口定位。 */
    private static void requireArgument(Object value, String message) {
        if (value == null) {
            throw PricingRuleException.failed(message);
        }
    }

    /** 只有成本依赖短路才允许原始单价为空，另一条已求出的单价仍需正常验算。 */
    private static Long unitCents(BigDecimal rawYuan, boolean missingCost) {
        if (rawYuan == null) {
            if (missingCost) {
                return null;
            }
            throw PricingRuleException.failed("成本有效时分区原始单价不能为空");
        }
        return roundedCents(rawYuan);
    }

    /** 先拒绝负元值（包括负的不足半分钱），再舍入到分并检查 long 上界。 */
    private static long roundedCents(BigDecimal rawYuan) {
        if (rawYuan.signum() < 0) {
            throw PricingRuleException.failed("原始单价或服务费不能为负数");
        }
        return rawYuan.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }
}
