package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;

import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingAmount.Status;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingAmount.UnavailableReason;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.*;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingArtifact.ZonePrice;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingFactInput.Zone;

import static com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingAmountCalculator.*;
import static org.assertj.core.api.Assertions.*;
import static org.assertj.core.api.ThrowableAssert.ThrowingCallable;

/** 动态金额验收，见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md §5.1–§5.3、§8。 */
class DynamicPricingAmountCalculatorTest {
    /** 市场价、无阈值、隐藏收费文案与已发布税务标签分别显式配置。 */
    private static final DynamicFormulaRule DIRECT = new DynamicFormulaRule(PriceMode.DIRECT_MARKET_PRICE, null, null, null, null);
    private static final DynamicHideRule NO_THRESHOLD = new DynamicHideRule(null, null);
    private static final DynamicServiceFeeRule ONE_PERCENT = new DynamicServiceFeeRule(BigDecimal.ONE, FixedOperator.ADD,
            BigDecimal.ZERO, true, null);
    private static final DynamicTaxMetadata TAX = new DynamicTaxMetadata(true, "RATE_6", "发布时的税率标签");

    /** 项目基础公式样例 A，销售和分销分别取配置百分数，隐藏文案时仍收费。 */
    @Test
    void calculatesProjectFormulaAndKeepsPublishedSnapshots() {
        var config = new DynamicPricingConfig(formula("92", FixedOperator.ADD, "1"), formula("95", FixedOperator.ADD, "2"),
                ONE_PERCENT, NO_THRESHOLD, TAX);
        var order = calculateBaseOrder(List.of(zone("0", 2, "80", "60")), config);
        var seat = order.zones().getFirst();
        assertThat(seat.distributionUnitPriceCents()).isEqualTo(7460L);
        assertThat(seat.salesUnitPriceCents()).isEqualTo(7800L);
        assertThat(order.distributionSubtotalCents()).isEqualTo(14920L);
        assertThat(order.salesSubtotalCents()).isEqualTo(15600L);
        assertThat(order.serviceFeeCents()).isEqualTo(156L);
        assertThat(order.salesPayableCents()).isEqualTo(15756L);
        assertThat(order.serviceFeeRuleSnapshot()).isSameAs(ONE_PERCENT);
        assertThat(order.taxMetadataSnapshot()).isSameAs(TAX);
    }

    /** 分销直接取市场价，销售 20.01 × 50% 得 10.005；表达到同样原始值时，两条路径逐分一致。 */
    @Test
    void roundsEachUnitBeforeMultiplicationForBothSources() {
        var zone = zone("普通", 3, "20.01", "5");
        var config = new DynamicPricingConfig(DIRECT, formula("50", FixedOperator.ADD, "0"), ONE_PERCENT, NO_THRESHOLD, TAX);
        var base = calculateBaseOrder(List.of(zone), config);
        var raw = new ZonePrice(zone, new BigDecimal("20.01"), new BigDecimal("10.005"));
        var template = calculateOrder(List.of(raw), config.ancillaryConfig());
        assertThat(base.zones().getFirst().source().rawSalesPriceYuan()).isEqualByComparingTo("10.005");
        for (var order : List.of(base, template)) {
            assertThat(order.zones().getFirst().distributionUnitPriceCents()).isEqualTo(2001L);
            assertThat(order.zones().getFirst().salesUnitPriceCents()).isEqualTo(1001L);
            assertThat(order.salesSubtotalCents()).isEqualTo(3003L);
            assertThat(order.serviceFeeCents()).isEqualTo(30L);
        }
    }

    /** 确认运算从左到右，除法的十二位精度在原始元值中保留。 */
    @Test
    void appliesFixedOperatorsAfterThePercentage() {
        var config = new DynamicPricingConfig(formula("50", FixedOperator.MULTIPLY, "3"),
                formula("50", FixedOperator.DIVIDE, "3"), ONE_PERCENT, NO_THRESHOLD, TAX);
        var raw = calculateBaseZone(zone("顶层", 1, "10", "1"), config).source();
        assertThat(raw.rawDistributionPriceYuan()).isEqualByComparingTo("15");
        assertThat(raw.rawSalesPriceYuan()).isEqualByComparingTo("1.666666666667");
    }

    /** 逐区、逐票分别收取费用都会产生不同结果；整单固定调整只执行一次。 */
    @Test
    void chargesOnceAfterAddingAllZones() {
        var fee = new DynamicServiceFeeRule(new BigDecimal("50"), FixedOperator.ADD, BigDecimal.ONE, false, "整单服务费");
        var config = new DynamicPricingConfig(DIRECT, DIRECT, fee, NO_THRESHOLD, TAX);
        var order = calculateBaseOrder(List.of(zone("0", 1, "0.01", "1"), zone("1", 1, "0.01", "1")), config);
        assertThat(order.pricingStatus()).isEqualTo(Status.READY);
        assertThat(order.salesSubtotalCents()).isEqualTo(2L);
        assertThat(order.serviceFeeCents()).isEqualTo(101L);
        assertThat(order.salesPayableCents()).isEqualTo(103L);
    }

    /** 分销、销售或费用得到负 0.001 元时均为执行失败，缺成本也不得掩盖非法单价。 */
    @Test
    void rejectsNegativeRawPricesAndFeesBeforeRounding() {
        var zone = zone("0", 1, "0.01", "1");
        var negative = new BigDecimal("-0.001");
        assertExecutionFailure(() -> calculateZone(new ZonePrice(zone, negative, BigDecimal.ONE), NO_THRESHOLD));
        assertExecutionFailure(() -> calculateZone(new ZonePrice(zone("0", 1, "1", null), null, negative), NO_THRESHOLD));
        var config = new DynamicPricingConfig(formula("90", FixedOperator.SUBTRACT, "0.01"), DIRECT, ONE_PERCENT, NO_THRESHOLD, TAX);
        assertExecutionFailure(() -> calculateBaseOrder(List.of(zone), config));

        var fee = new DynamicServiceFeeRule(new BigDecimal("90"), FixedOperator.SUBTRACT, new BigDecimal("0.01"), true, null);
        assertExecutionFailure(() -> calculateOrder(List.of(new ZonePrice(zone, BigDecimal.ONE, zone.marketPrice())), terms(fee, NO_THRESHOLD)));
    }

    /** 两个非空阈值取较大者。仅差不到展示精度时仍应隐藏；严格相等时可售。 */
    @ParameterizedTest
    @CsvSource({"33000.01, 30000.01, MARGIN_HIDDEN", "33000.00, 30000.00, READY"})
    void comparesUnroundedProfitEvenWhenDisplayedMarginsAreEqual(String distribution, String cost, Status expected) {
        var hide = new DynamicHideRule(BigDecimal.ONE, BigDecimal.TEN);
        var raw = new ZonePrice(zone("0", 1, "1", cost), new BigDecimal(distribution), BigDecimal.ZERO);
        var amount = calculateZone(raw, hide);
        assertThat(amount.zoneStatus()).isEqualTo(expected);
        assertThat(amount.distributionMarginPercent()).isEqualTo(new BigDecimal("10.0000"));
        assertThat(amount.effectiveHideThresholdPercent()).isEqualByComparingTo("10");
    }

    /** 合法零价依旧依赖正成本，没有阈值可售，配置零阈值时按负利润隐藏。 */
    @Test
    void checksDependenciesAndMarginForZeroPrices() {
        var raw = new ZonePrice(zone("0", 1, "1", "1"), BigDecimal.ZERO, BigDecimal.ZERO);
        assertThat(calculateZone(raw, NO_THRESHOLD).zoneStatus()).isEqualTo(Status.READY);
        var hidden = calculateZone(raw, new DynamicHideRule(null, BigDecimal.ZERO));
        assertThat(hidden.zoneUnavailableReason()).isEqualTo(UnavailableReason.DISTRIBUTION_MARGIN_BELOW_THRESHOLD);
        assertThat(hidden.distributionMarginPercent()).isEqualByComparingTo("-100");
        var missing = new ZonePrice(zone("0", 1, "1", null), BigDecimal.ZERO, BigDecimal.ZERO);
        assertThat(calculateZone(missing, NO_THRESHOLD).zoneStatus()).isEqualTo(Status.DEPENDENCY_MISSING);
    }

    /** 缺依赖优先于已隐藏的分区。缺成本时独立保留另一公式的零价与小计，整单四项金额为空。 */
    @ParameterizedTest
    @CsvSource(nullValues = "缺", value = {"缺, EFFECTIVE_SUPPLY_PRICE_MISSING", "0, EFFECTIVE_SUPPLY_PRICE_ZERO"})
    void missingCostOverridesHiddenAndKeepsPerFormulaDiagnostics(String cost, UnavailableReason reason) {
        var hidden = new ZonePrice(zone("0", 1, "1", "1"), BigDecimal.ZERO, BigDecimal.TEN);
        var missing = new ZonePrice(zone("1", 2, "1", cost), null, BigDecimal.ZERO);
        var terms = terms(ONE_PERCENT, new DynamicHideRule(BigDecimal.ZERO, null));
        for (var inputs : List.of(List.of(hidden, missing), List.of(missing, hidden))) {
            var order = calculateOrder(inputs, terms);
            assertThat(order.pricingStatus()).isEqualTo(Status.DEPENDENCY_MISSING);
            assertThat(order.distributionSubtotalCents()).isNull();
            assertThat(order.salesSubtotalCents()).isNull();
            assertThat(order.serviceFeeCents()).isNull();
            assertThat(order.salesPayableCents()).isNull();
            var zone = order.zones().get(inputs.indexOf(missing));
            assertThat(zone.zoneUnavailableReason()).isEqualTo(reason);
            assertThat(zone.distributionUnitPriceCents()).isNull();
            assertThat(zone.distributionSubtotalCents()).isNull();
            assertThat(zone.salesUnitPriceCents()).isZero();
            assertThat(zone.salesSubtotalCents()).isZero();
        }
    }

    /** 直接传入分区也要执行成本事实校验，模板与基础公式两条入口均拒绝负数和不足一分的精度。 */
    @ParameterizedTest
    @ValueSource(strings = {"-1", "-0.001", "1.001"})
    void rejectsInvalidSupplyPriceAtTheAmountBoundary(String cost) {
        var zone = zone("0", 1, "2", cost);
        var raw = new ZonePrice(zone, BigDecimal.ONE, BigDecimal.ONE);
        var config = new DynamicPricingConfig(DIRECT, DIRECT, ONE_PERCENT, NO_THRESHOLD, TAX);
        assertExecutionFailureWithContext(() -> calculateZone(raw, NO_THRESHOLD), "供应成本");
        assertExecutionFailureWithContext(() -> calculateBaseOrder(List.of(zone), config), "供应成本");
    }

    /** 模板单区及整单都要拒绝非法市场价，成本缺失或为零也不能掩盖市场价错误。 */
    @ParameterizedTest
    @CsvSource(nullValues = "缺", value = {"缺, 1", "-1, 1", "1.001, 1", "-1, 缺", "1.001, 0"})
    void rejectsInvalidMarketPriceBeforeCostDependency(String market, String cost) {
        // 使用合法的原始单价，确保错误只来自分区事实。
        var zone = zone("普通", 1, market, cost);
        var raw = new ZonePrice(zone, BigDecimal.TWO, BigDecimal.TWO);
        var config = new DynamicPricingConfig(DIRECT, DIRECT, ONE_PERCENT, NO_THRESHOLD, TAX);
        assertExecutionFailureWithContext(() -> calculateZone(raw, NO_THRESHOLD), "市场价");
        assertExecutionFailureWithContext(() -> calculateOrder(List.of(raw), config.ancillaryConfig()), "市场价");
        assertExecutionFailureWithContext(() -> calculateBaseZone(zone, config), "市场价");
        assertExecutionFailureWithContext(() -> calculateBaseOrder(List.of(zone), config), "市场价");
    }

    /** 零市场价和带末尾零的整分市场价均可用于模板结算。 */
    @ParameterizedTest
    @ValueSource(strings = {"0.000", "1.2300"})
    void acceptsMarketPricesRepresentableInCents(String market) {
        var raw = new ZonePrice(zone("普通", 1, market, "1"), BigDecimal.TWO, BigDecimal.TWO);
        assertThat(calculateZone(raw, NO_THRESHOLD).zoneStatus()).isEqualTo(Status.READY);
        assertThat(calculateOrder(List.of(raw), terms(ONE_PERCENT, NO_THRESHOLD)).pricingStatus()).isEqualTo(Status.READY);
    }

    /** 额外的十进制末尾零不影响成本精度，真实零成本仍走缺依赖状态。 */
    @Test
    void acceptsSupplyPricesWithInsignificantTrailingZeros() {
        var config = new DynamicPricingConfig(DIRECT, DIRECT, ONE_PERCENT, NO_THRESHOLD, TAX);
        assertThat(calculateBaseZone(zone("0", 1, "2", "1.2300"), config).zoneStatus()).isEqualTo(Status.READY);
        assertThat(calculateBaseZone(zone("0", 1, "2", "0.000"), config).zoneUnavailableReason())
                .isEqualTo(UnavailableReason.EFFECTIVE_SUPPLY_PRICE_ZERO);
    }

    /** 缺少必需参数、原始价格内分区缺失或列表含空项时，四个公开入口均给出参数上下文。 */
    @Test
    void reportsMissingArgumentsAtPublicEntryPoints() {
        var zone = zone("0", 1, "2", "1");
        var raw = new ZonePrice(zone, BigDecimal.ONE, BigDecimal.ONE);
        var config = new DynamicPricingConfig(DIRECT, DIRECT, ONE_PERCENT, NO_THRESHOLD, TAX);
        var ancillary = config.ancillaryConfig();
        assertExecutionFailureWithContext(() -> calculateBaseZone(null, config), "分区事实");
        assertExecutionFailureWithContext(() -> calculateBaseZone(zone, null), "基础定价配置");
        assertExecutionFailureWithContext(() -> calculateBaseOrder(null, config), "分区列表");
        assertExecutionFailureWithContext(() -> calculateBaseOrder(List.of(), null), "基础定价配置");
        assertExecutionFailureWithContext(() -> calculateZone(null, NO_THRESHOLD), "分区原始价格");
        assertExecutionFailureWithContext(() -> calculateZone(new ZonePrice(null, null, null), NO_THRESHOLD), "分区事实");
        assertExecutionFailureWithContext(() -> calculateZone(raw, null), "利润隐藏规则");
        assertExecutionFailureWithContext(() -> calculateOrder(null, ancillary), "分区原始价格列表");
        assertExecutionFailureWithContext(() -> calculateOrder(List.of(), null), "附属配置");
        assertExecutionFailureWithContext(() -> calculateOrder(Collections.singletonList(null), ancillary), "分区原始价格");
        assertExecutionFailureWithContext(() -> calculateBaseOrder(Collections.singletonList(null), config), "分区事实");
    }

    /** 税务设计允许含税时选择已启用的不征税编码，核价沿用发布时的标签。 */
    @Test
    void preservesPublishedNonTaxableCodeForTaxIncludedPricing() {
        var tax = new DynamicTaxMetadata(true, "NON_TAXABLE", "不征税");
        var config = new DynamicPricingConfig(DIRECT, DIRECT, ONE_PERCENT, NO_THRESHOLD, tax);
        assertThat(calculateBaseOrder(List.of(zone("0", 1, "2", "1")), config).taxMetadataSnapshot()).isEqualTo(tax);
    }

    /** 分区独立判断：任一分区利润不足则整单不可售，试算仍可查看小计及整单费用。 */
    @Test
    void keepsAmountsForHiddenOrderWithAnotherReadyZone() {
        var config = new DynamicPricingConfig(DIRECT, DIRECT, ONE_PERCENT, new DynamicHideRule(BigDecimal.ZERO, null), TAX);
        var order = calculateBaseOrder(List.of(zone("0", 1, "1", "2"), zone("1", 1, "100", "1")), config);
        assertThat(order.pricingStatus()).isEqualTo(Status.MARGIN_HIDDEN);
        assertThat(order.zones()).extracting(DynamicPricingAmount.ZoneAmount::zoneStatus).containsExactly(Status.MARGIN_HIDDEN, Status.READY);
        assertThat(order.distributionSubtotalCents()).isEqualTo(10100L);
        assertThat(order.salesSubtotalCents()).isEqualTo(10100L);
        assertThat(order.serviceFeeCents()).isEqualTo(101L);
        assertThat(order.salesPayableCents()).isEqualTo(10201L);
    }

    /** 原始金额转分、单区数量乘积、跨区累加、服务费及最终合计均须精确检查 long 上界。 */
    @Test
    void detectsOverflowAtEveryAmountBoundary() {
        var max = BigDecimal.valueOf(Long.MAX_VALUE, 2);
        var zone = zone("0", 1, "1", "0.01");
        var maxBoth = new ZonePrice(zone, max, max);
        var one = new ZonePrice(zone("1", 1, "1", "0.01"), BigDecimal.ONE, BigDecimal.ONE);
        var free = new DynamicServiceFeeRule(BigDecimal.ONE, FixedOperator.MULTIPLY, BigDecimal.ZERO, true, null);
        var noFee = terms(free, NO_THRESHOLD);
        assertThat(calculateOrder(List.of(maxBoth), noFee).salesPayableCents()).isEqualTo(Long.MAX_VALUE);
        assertOverflow(() -> calculateZone(new ZonePrice(zone, max.add(new BigDecimal("0.005")), max), NO_THRESHOLD));
        assertOverflow(() -> calculateZone(new ZonePrice(zone("0", 2, "1", "1"), BigDecimal.ONE, max), NO_THRESHOLD));
        assertOverflow(() -> calculateOrder(List.of(maxBoth, one), noFee));
        assertOverflow(() -> calculateOrder(List.of(new ZonePrice(zone, BigDecimal.ONE, max), one), noFee));
        var hugeFee = new DynamicServiceFeeRule(new BigDecimal("200"), FixedOperator.ADD, BigDecimal.ZERO, true, null);
        assertOverflow(() -> calculateOrder(List.of(maxBoth), terms(hugeFee, NO_THRESHOLD)));
        assertOverflow(() -> calculateOrder(List.of(maxBoth), terms(ONE_PERCENT, NO_THRESHOLD)));
    }

    /** 成本有效时不能缺单价；基础市场价必须为整分，空分区集不能结算为零元订单。 */
    @Test
    void rejectsMissingRawPriceOrEmptySelection() {
        var zone = zone("0", 1, "1", "1");
        assertExecutionFailure(() -> calculateZone(new ZonePrice(zone, BigDecimal.TEN, null), NO_THRESHOLD));
        var config = new DynamicPricingConfig(DIRECT, DIRECT, ONE_PERCENT, NO_THRESHOLD, TAX);
        assertExecutionFailure(() -> calculateBaseZone(zone("0", 1, "1.001", "1"), config));
        assertExecutionFailure(() -> calculateOrder(List.of(), terms(ONE_PERCENT, NO_THRESHOLD)));
    }

    /** 直接市场价只接受模式本身，回归会在版本 JSON 中丢失一分钱的原始固定金额。 */
    @ParameterizedTest
    @CsvSource({
            "MARKET_PRICE,,,",
            ",100,,",
            ",,ADD,",
            ",,,0",
            ",,,140737488355328.01"
    })
    void rejectsExtraDirectMarketPriceParameters(PriceBase base, BigDecimal percentage,
                                                FixedOperator operator, BigDecimal operand) {
        // 每次只提供一个多余字段，断言在构造配置时就收到规则错误。
        assertInvalid(() -> new DynamicFormulaRule(PriceMode.DIRECT_MARKET_PRICE, base, percentage, operator, operand));
    }

    /** 校验发布配置的模式、不可为零的除数、百分数与固定值无损上界及精度、阈值、服务费文案及快照结构。 */
    @Test
    void rejectsIncompleteOrInvalidConfiguration() {
        assertInvalid(() -> new DynamicFormulaRule(null, null, null, null, null));
        assertInvalid(() -> new DynamicFormulaRule(PriceMode.CUSTOM, null, BigDecimal.ONE, FixedOperator.ADD, BigDecimal.ZERO));
        assertInvalid(() -> formula("100", FixedOperator.DIVIDE, "0"));
        assertInvalid(() -> formula("0.001", FixedOperator.ADD, "0"));
        assertInvalid(() -> formula("100000000.01", FixedOperator.ADD, "0"));
        assertInvalid(() -> formula("100", FixedOperator.ADD, "140737488355328.01"));
        assertInvalid(() -> formula("100", FixedOperator.SUBTRACT, "1000000000.01"));
        assertInvalid(() -> formula("100", FixedOperator.MULTIPLY, "1000000.0001"));
        assertInvalid(() -> formula("100", FixedOperator.DIVIDE, "1000001"));
        assertInvalid(() -> new DynamicHideRule(null, new BigDecimal("100.01")));
        assertInvalid(() -> new DynamicServiceFeeRule(BigDecimal.ONE, FixedOperator.ADD, BigDecimal.ZERO, false, null));
        assertInvalid(() -> new DynamicServiceFeeRule(new BigDecimal("100000000.01"), FixedOperator.ADD, BigDecimal.ZERO, true, null));
        assertInvalid(() -> new DynamicTaxMetadata(false, "RATE_6", "税率"));
        assertInvalid(() -> new DynamicAncillaryConfig(2, ONE_PERCENT, NO_THRESHOLD, TAX));

        // 无损上界内最大精度值应允许构造
        var maxConfig = new DynamicPricingConfig(
                formula("99999999.99", FixedOperator.ADD, "999999999.99"),
                formula("99999999.99", FixedOperator.MULTIPLY, "999999.9999"),
                new DynamicServiceFeeRule(FixedOperator.MAX_PERCENTAGE, FixedOperator.ADD, FixedOperator.MAX_AMOUNT_OPERAND, true, null),
                new DynamicHideRule(new BigDecimal("99.99"), new BigDecimal("100")),
                TAX);
        assertThat(maxConfig.distributionRule().operand()).isEqualByComparingTo("999999999.99");
    }

    /** 构造本次发布的三组附属快照。 */
    private static DynamicAncillaryConfig terms(DynamicServiceFeeRule fee, DynamicHideRule hide) {
        return new DynamicAncillaryConfig(DynamicAncillaryConfig.VERSION, fee, hide, TAX);
    }

    /** 基础公式按百分数和十进制固定值构造。 */
    private static DynamicFormulaRule formula(String percent, FixedOperator operator, String operand) {
        return new DynamicFormulaRule(PriceMode.CUSTOM, PriceBase.MARKET_PRICE, new BigDecimal(percent), operator, new BigDecimal(operand));
    }

    /** 构造人民币元事实，保留空值以覆盖市场价缺失与成本未知两种语义。 */
    private static Zone zone(String area, long count, String market, String cost) {
        return new Zone(area, count, market == null ? null : new BigDecimal(market),
                cost == null ? null : new BigDecimal(cost), "同源供给");
    }

    /** 错误种类直接供 T07 映射业务错误码。 */
    private static void assertExecutionFailure(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(PricingRuleException.class,
                ex -> assertThat(ex.kind()).isEqualTo(PricingRuleException.Kind.EXECUTION_FAILED));
    }

    /** 既校验执行错误类型，也校验调用者能从异常中定位输入项。 */
    private static void assertExecutionFailureWithContext(ThrowingCallable call, String context) {
        assertThatThrownBy(call).hasMessageContaining(context).isInstanceOfSatisfying(PricingRuleException.class,
                ex -> assertThat(ex.kind()).isEqualTo(PricingRuleException.Kind.EXECUTION_FAILED));
    }

    /** 保留底层算术异常用于定位溢出边界。 */
    private static void assertOverflow(ThrowingCallable call) {
        assertThatThrownBy(call).hasCauseInstanceOf(ArithmeticException.class).isInstanceOfSatisfying(PricingRuleException.class,
                ex -> assertThat(ex.kind()).isEqualTo(PricingRuleException.Kind.EXECUTION_FAILED));
    }

    /** 发布配置错误和真实金额执行失败应可区分。 */
    private static void assertInvalid(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(PricingRuleException.class,
                ex -> assertThat(ex.kind()).isEqualTo(PricingRuleException.Kind.INVALID_RULE));
    }
}
