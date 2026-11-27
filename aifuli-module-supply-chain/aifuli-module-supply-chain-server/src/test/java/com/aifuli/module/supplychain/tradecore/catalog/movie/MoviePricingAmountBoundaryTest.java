package com.aifuli.module.supplychain.tradecore.catalog.movie;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.*;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.*;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingAmount;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingAmountCalculator;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.ExplainMode;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingEngineLimits;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingFactInput;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingRuleEngine;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingScene;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_RULE_INVALID;
import static org.assertj.core.api.Assertions.*;

/** 电影单票舍入与整单金额边界，复用现有五组公式；设计见电影定价模板设计 §7.1。 */
class MoviePricingAmountBoundaryTest {
    /** 样例 B 贯通 T03 实际表达式和 T04。见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md §8.2。 */
    @Test
    void settlesThreeSelectedSeatsFromTheMatchedMovieRule() {
        // 冻结两个区的同源价格，场次条件中的 quantity 使用整单张数。
        var facts = new PricingFactInput(PricingScene.MOVIE, Map.of("cityCode", "110100", "cinemaCode", "0101",
                "filmCode", "F01", "platformSkuCode", "FAST", "quantity", 3L), List.of(
                new PricingFactInput.Zone("0", 2, new BigDecimal("60"), new BigDecimal("45"), "LX"),
                new PricingFactInput.Zone("1", 1, new BigDecimal("80"), new BigDecimal("60"), "LX")));
        var rule = new PricingRule("BJ_MULTI_TICKET", 10, "cityCode == '110100' && quantity >= 3",
                "marketPrice * 0.85 + 2", "marketPrice * 0.90 + 3", Map.of());
        var engine = new PricingRuleEngine(PricingScene.MOVIE, new PricingEngineLimits(5000, 4096, 32, 100, 2));
        var artifact = engine.compilePublished(1L, List.of(rule)).evaluate(facts, ExplainMode.NONE).artifact();
        assertThat(artifact.matchedRuleCode()).isEqualTo(rule.ruleCode());

        // 将命中规则的费用与税务快照整组交给金额内核，直接消费 T03 的分区原始单价。
        var fee = new DynamicPricingConfig.DynamicServiceFeeRule(BigDecimal.ONE, DynamicPricingConfig.FixedOperator.ADD,
                BigDecimal.ZERO, true, null);
        var terms = new DynamicPricingConfig.DynamicAncillaryConfig(DynamicPricingConfig.DynamicAncillaryConfig.VERSION,
                fee, new DynamicPricingConfig.DynamicHideRule(BigDecimal.ZERO, null),
                new DynamicPricingConfig.DynamicTaxMetadata(false, "NON_TAXABLE", "不征税"));
        var order = DynamicPricingAmountCalculator.calculateOrder(artifact.zones(), terms);
        assertThat(order.pricingStatus()).isEqualTo(DynamicPricingAmount.Status.READY);
        assertThat(order.zones()).extracting(DynamicPricingAmount.ZoneAmount::distributionSubtotalCents).containsExactly(10600L, 7000L);
        assertThat(order.zones()).extracting(DynamicPricingAmount.ZoneAmount::salesSubtotalCents).containsExactly(11400L, 7500L);
        assertThat(order.distributionSubtotalCents()).isEqualTo(17600L);
        assertThat(order.salesSubtotalCents()).isEqualTo(18900L);
        assertThat(order.serviceFeeCents()).isEqualTo(189L);
        assertThat(order.salesPayableCents()).isEqualTo(19089L);
    }

    /** 单票0.5分先舍入成1分，再乘3；整单50%服务费1.5分舍入2分，不是逐票收费3分。 */
    @Test
    void roundsUnitBeforeMultiplicationAndCalculatesServiceFeeOncePerOrder() {
        PricingConfig config = config(new FormulaRule(PriceMode.CUSTOM, PriceBase.MARKET_PRICE,
                new BigDecimal("50"), FixedOperator.ADD, BigDecimal.ZERO),
                new ServiceFeeRule(new BigDecimal("50"), FixedOperator.ADD, BigDecimal.ZERO, true, null), new HideRule(null, null));
        PreviewResult result = preview(config, new PriceDependencies(1, 1L, 1L), 3);
        assertThat(result.unitPricing().distributionPriceCents()).isEqualTo(1L);
        assertThat(result.unitPricing().salesPriceCents()).isEqualTo(1L);
        assertThat(result.distributionSubtotalCents()).isEqualTo(3L);
        assertThat(result.salesSubtotalCents()).isEqualTo(3L);
        assertThat(result.serviceFeeCents()).isEqualTo(2L);
        assertThat(result.payableCents()).isEqualTo(5L);
    }

    /** 销售与分销规则可分开，服务费始终只取销售小计。 */
    @Test
    void serviceFeeUsesSalesSubtotalAndDoesNotChangeMarginHiding() {
        FormulaRule distribution = new FormulaRule(PriceMode.CUSTOM, PriceBase.SUPPLY_PRICE, new BigDecimal("101"), FixedOperator.ADD, BigDecimal.ZERO);
        PricingConfig config = config(distribution, new ServiceFeeRule(new BigDecimal("25"), FixedOperator.ADD, BigDecimal.ONE, true, null),
                new HideRule(new BigDecimal("1"), null));
        PreviewResult result = preview(config, new PriceDependencies(200L, null, 100L), 3);
        assertThat(result.distributionSubtotalCents()).isEqualTo(303L);
        assertThat(result.salesSubtotalCents()).isEqualTo(600L);
        assertThat(result.serviceFeeCents()).isEqualTo(250L);
        assertThat(result.unitPricing().status()).isEqualTo(PricingStatus.READY);
        assertThat(result.unitPricing().distributionMarginPercent()).isEqualByComparingTo("1");
    }

    /** 隐藏阈值恰好相等放行，低于阈值隐藏，不以服务费补利润。 */
    @Test
    void marginThresholdUsesUnroundedComparisonAndLargestConfiguredThreshold() {
        FormulaRule distribution = new FormulaRule(PriceMode.CUSTOM, PriceBase.SUPPLY_PRICE, new BigDecimal("101"), FixedOperator.ADD, BigDecimal.ZERO);
        ServiceFeeRule fee = new ServiceFeeRule(BigDecimal.ONE, FixedOperator.ADD, new BigDecimal("100"), true, null);
        assertThat(preview(config(distribution, fee, new HideRule(new BigDecimal("1"), null)),
                new PriceDependencies(200, 200L, 100L), 1).unitPricing().status()).isEqualTo(PricingStatus.READY);
        assertThat(preview(config(distribution, fee, new HideRule(new BigDecimal("1"), new BigDecimal("1.01"))),
                new PriceDependencies(200, 200L, 100L), 1).unitPricing().status()).isEqualTo(PricingStatus.MARGIN_HIDDEN);
    }

    /** 缺建议价或缺/零供应成本必须保留缺价状态，整单金额和费用全部为空。 */
    @Test
    void missingDependenciesNeverProduceSuccessfulOrderTotals() {
        FormulaRule suggested = new FormulaRule(PriceMode.CUSTOM, PriceBase.SUGGESTED_SALE_PRICE, new BigDecimal("100"), FixedOperator.ADD, BigDecimal.ZERO);
        PricingConfig config = config(suggested, new ServiceFeeRule(BigDecimal.ONE, FixedOperator.ADD, BigDecimal.ZERO, true, null), new HideRule(null, null));
        for (PriceDependencies dependency : new PriceDependencies[]{new PriceDependencies(100, null, 50L),
                new PriceDependencies(100, 80L, null), new PriceDependencies(100, 80L, 0L)}) {
            PreviewResult result = preview(config, dependency, 2);
            assertThat(result.unitPricing().status()).isEqualTo(PricingStatus.DEPENDENCY_MISSING);
            assertThat(result.distributionSubtotalCents()).isNull();
            assertThat(result.salesSubtotalCents()).isNull();
            assertThat(result.serviceFeeCents()).isNull();
            assertThat(result.payableCents()).isNull();
        }
    }

    /** 输入负数或无效票数必须拒绝，不能乘出负销售小计。 */
    @Test
    void rejectsNegativeDependenciesAndNonpositiveQuantities() {
        PricingConfig config = basic();
        for (PriceDependencies dependency : new PriceDependencies[]{new PriceDependencies(-1, 100L, 50L),
                new PriceDependencies(100, -1L, 50L), new PriceDependencies(100, 100L, -1L)}) {
            assertInvalid(() -> preview(config, dependency, 1));
        }
        assertInvalid(() -> preview(config, new PriceDependencies(100, null, 50L), 0));
        assertInvalid(() -> preview(config, new PriceDependencies(100, null, 50L), -1));
    }

    /** 单价、数量乘积、服务费和合计四个溢出位置均以稳定错误拒绝并保留原因。 */
    @Test
    void rejectsEveryAmountOverflowWithoutWrappingLong() {
        assertInvalid(() -> preview(basic(), new PriceDependencies(Long.MAX_VALUE, null, 1L), 2));
        FormulaRule huge = new FormulaRule(PriceMode.CUSTOM, PriceBase.MARKET_PRICE, new BigDecimal("200"), FixedOperator.ADD, BigDecimal.ZERO);
        assertInvalid(() -> preview(config(huge, basic().serviceFeeRule(), new HideRule(null, null)),
                new PriceDependencies(Long.MAX_VALUE, null, 1L), 1));
        ServiceFeeRule hugeFee = new ServiceFeeRule(new BigDecimal("200"), FixedOperator.ADD, BigDecimal.ZERO, true, null);
        assertInvalid(() -> preview(config(basic().distributionRule(), hugeFee, new HideRule(null, null)),
                new PriceDependencies(Long.MAX_VALUE, null, 1L), 1));
        assertInvalid(() -> preview(basic(), new PriceDependencies(Long.MAX_VALUE, null, 1L), 1));
    }

    /** 负公式结果与除零不能伪装成缺价。 */
    @Test
    void rejectsNegativeFormulaResultAndDivisionByZeroWithOriginalCause() {
        FormulaRule negative = new FormulaRule(PriceMode.CUSTOM, PriceBase.MARKET_PRICE, new BigDecimal("100"), FixedOperator.SUBTRACT, BigDecimal.ONE);
        assertInvalid(() -> preview(config(negative, basic().serviceFeeRule(), new HideRule(null, null)), new PriceDependencies(1, null, 1L), 1));
        FormulaRule zeroDivisor = new FormulaRule(PriceMode.CUSTOM, PriceBase.MARKET_PRICE, new BigDecimal("100"), FixedOperator.DIVIDE, BigDecimal.ZERO);
        assertThatThrownBy(() -> preview(config(zeroDivisor, basic().serviceFeeRule(), new HideRule(null, null)), new PriceDependencies(100, null, 1L), 1))
                .isInstanceOf(ServiceException.class).hasCauseInstanceOf(IllegalArgumentException.class);
    }

    /** 通用完整配置。 */
    private static PricingConfig basic() {
        return config(new FormulaRule(PriceMode.DIRECT_MARKET_PRICE, null, null, null, null),
                new ServiceFeeRule(BigDecimal.ONE, FixedOperator.ADD, BigDecimal.ZERO, true, null), new HideRule(null, null));
    }

    /** 销售价始终直接市场价，便于分离分销公式与整单费用。 */
    private static PricingConfig config(FormulaRule distribution, ServiceFeeRule fee, HideRule hide) {
        return new PricingConfig(distribution, new FormulaRule(PriceMode.DIRECT_MARKET_PRICE, null, null, null, null),
                fee, hide, new TaxMetadata(false, "NON_TAXABLE", "不征税"));
    }

    /** 只调用生产整单计算入口，不复制公式。 */
    private static PreviewResult preview(PricingConfig config, PriceDependencies dependencies, long quantity) {
        return MoviePricingService.calculatePreview(null, 1L, new RegionRule(RegionType.NATIONAL, null, config), dependencies, quantity);
    }

    /** 错误码保持稳定。 */
    private static void assertInvalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ServiceException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(MOVIE_PRICING_RULE_INVALID.getCode()));
    }
}
