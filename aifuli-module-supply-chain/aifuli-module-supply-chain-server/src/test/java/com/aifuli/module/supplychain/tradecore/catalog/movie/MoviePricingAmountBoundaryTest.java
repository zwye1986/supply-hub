package com.aifuli.module.supplychain.tradecore.catalog.movie;

import com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.RuleSnapshot;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingAmount;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingAmountCalculator;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.ExplainMode;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingEngineLimits;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingFactInput;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingRuleEngine;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingScene;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingMySqlTestSupport.beijingVisual;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 电影模板固化配置接入 T03/04 纯域的金额边界。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#8-端到端完整-json-样例样例-a-与样例-b。
 */
class MoviePricingAmountBoundaryTest {
    /** 样例 A 使用模板快照的三式和五项配置，销售侧合计 151.50 元。 */
    @Test
    void pricesTwoTicketsFromTheVisualTemplateSnapshot() {
        var order = priceBeijing(2, List.of(zone("0", 2, "80", "60")));
        assertThat(order.pricingStatus()).isEqualTo(DynamicPricingAmount.Status.READY);
        assertThat(order.distributionSubtotalCents()).isEqualTo(14_000L);
        assertThat(order.salesSubtotalCents()).isEqualTo(15_000L);
        assertThat(order.serviceFeeCents()).isEqualTo(150L);
        assertThat(order.salesPayableCents()).isEqualTo(15_150L);
        assertThat(order.taxMetadataSnapshot().taxRateLabel()).isEqualTo("不征税");
    }

    /** 样例 B 用整单三张匹配一次，分别计算两区单票，整单服务费只算一次。 */
    @Test
    void settlesThreeSelectedSeatsFromTheMatchedMovieRule() {
        var order = priceBeijing(3, List.of(zone("0", 2, "60", "45"), zone("1", 1, "80", "60")));
        assertThat(order.pricingStatus()).isEqualTo(DynamicPricingAmount.Status.READY);
        assertThat(order.zones()).extracting(DynamicPricingAmount.ZoneAmount::distributionSubtotalCents).containsExactly(10_600L, 7_000L);
        assertThat(order.zones()).extracting(DynamicPricingAmount.ZoneAmount::salesSubtotalCents).containsExactly(11_400L, 7_500L);
        assertThat(order.distributionSubtotalCents()).isEqualTo(17_600L);
        assertThat(order.salesSubtotalCents()).isEqualTo(18_900L);
        assertThat(order.serviceFeeCents()).isEqualTo(189L);
        assertThat(order.salesPayableCents()).isEqualTo(19_089L);
    }

    /** 成本缺失时保留不可售原因，不把金额或服务费补成零。 */
    @Test
    void missingCostDoesNotProduceASaleableOrder() {
        var order = priceBeijing(2, List.of(zone("0", 2, "80", null)));
        assertThat(order.pricingStatus()).isEqualTo(DynamicPricingAmount.Status.DEPENDENCY_MISSING);
        assertThat(order.zones().getFirst().zoneUnavailableReason())
                .isEqualTo(DynamicPricingAmount.UnavailableReason.EFFECTIVE_SUPPLY_PRICE_MISSING);
        assertThat(order.salesPayableCents()).isNull();
        assertThat(order.serviceFeeCents()).isNull();
    }

    /** 费用及税务始终从同一命中规则的冻结配置读取。 */
    private static DynamicPricingAmount priceBeijing(long quantity, List<PricingFactInput.Zone> zones) {
        var engine = new PricingRuleEngine(PricingScene.MOVIE, new PricingEngineLimits(5_000, 4_096, 32, 100, 2));
        TaxRateDictionaryAdapter dictionary = mock(TaxRateDictionaryAdapter.class);
        when(dictionary.requireEnabledLabel("NON_TAXABLE")).thenReturn("不征税");
        List<RuleSnapshot> rules = MoviePricingTemplateRules.forDraft(List.of(beijingVisual(quantity)), engine, dictionary);
        var compiled = engine.compileDraft(rules.stream().map(RuleSnapshot::expressionRule).toList());
        var facts = new PricingFactInput(PricingScene.MOVIE, Map.of("cityCode", "110100", "cinemaCode", "0101",
                "filmCode", "F01", "platformSkuCode", "FAST", "quantity", quantity), zones);
        var artifact = compiled.evaluate(facts, ExplainMode.NONE).artifact();
        var matched = rules.getFirst();
        assertThat(artifact.matchedRuleCode()).isEqualTo(matched.ruleCode());
        return DynamicPricingAmountCalculator.calculateOrder(artifact.zones(), matched.ancillaryConfig());
    }

    /** 构造同一 LX 候选的分区事实。 */
    private static PricingFactInput.Zone zone(String areaId, int quantity, String market, String cost) {
        return new PricingFactInput.Zone(areaId, quantity, new BigDecimal(market), cost == null ? null : new BigDecimal(cost), "LX");
    }
}
