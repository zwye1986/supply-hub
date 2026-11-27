package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/** 真实 QLExpress 的纯域门禁，覆盖详细设计 §3.3、§3.5 与样例 B。 */
class PricingRuleEngineTest {
    /** 并发与功能测试使用宽预算，超时另以可控时钟精确验证。 */
    private final PricingRuleEngine engine = new PricingRuleEngine(PricingScene.MOVIE,
            new PricingEngineLimits(5000, 4096, 32, 100, 2));

    /** 生成已通过业务装载校验的场次事实，不向表达式暴露身份或供给引用。 */
    private static PricingFactInput input(long quantity, PricingFactInput.Zone... zones) {
        return new PricingFactInput(PricingScene.MOVIE, Map.of("cityCode", "110100", "cinemaCode", "0101",
                "filmCode", "F01", "platformSkuCode", "FAST", "quantity", quantity), List.of(zones));
    }

    /** 数值以十进制元输入，成本缺失时保留 null。 */
    private static PricingFactInput.Zone zone(String area, int count, String market, String supply) {
        return new PricingFactInput.Zone(area, count, new BigDecimal(market),
                supply == null ? null : new BigDecimal(supply), "LX");
    }

    /** 最简手写规则，两个单价独立编译。 */
    private static PricingRule rule(String condition, String price) {
        return new PricingRule("RULE", 1, condition, price, price, Map.of());
    }

    /** 规则排序前可乱序传入，每条绑定自己的同名参数。 */
    private static PricingRule quantityRule(String code, int priority, long threshold) {
        return new PricingRule(code, priority, "cityCode == '110100' && quantity >= cfgMinQuantity",
                "marketPrice * 0.85 + 2", "marketPrice * 0.90 + 3", Map.of("cfgMinQuantity", threshold));
    }

    /** 参数覆盖、跨场景、跨域访问及所有未授权语法均须在两个编译入口被拒。 */
    @ParameterizedTest
    @ValueSource(strings = {"marketPrice > 0", "false && supplyPrice == null", "mealPeriod == 'AM'",
            "unknown", "cfgOther", "request", "output", "offerKey", "seatCount", "quantity = 3",
            "quantity += 1", "quantity++", "++quantity", "while (true) {}", "if (true) { 1 }",
            "new Object()", "import java.util.List; true", "return true", "cityCode.getClass()",
            "cityCode.class", "quantity[0]", "[1, 2]", "{'x':1}", "x -> x", "abs(1)", "true; false",
            "true;", "1 / 2", "1 % 2", "1 << 2", "true & false", "divideMoney(1)",
            "divideMoney(1,2,3)", "1 +", "true ? true : cfgOther", "true /* 注释 */", "true // 注释"})
    void rejectsUnauthorizedExpressionsBeforeExecution(String condition) {
        var rules = List.of(rule(condition, "1"));
        assertEquals(PricingRuleException.Kind.INVALID_RULE,
                assertThrows(PricingRuleException.class, () -> engine.compileDraft(rules)).kind());
        assertEquals(PricingRuleException.Kind.INVALID_RULE,
                assertThrows(PricingRuleException.class, () -> engine.compilePublished(1, rules)).kind());
    }

    /** 只检查实际命中之前的条件；分区 0 两张、分区 1 一张共用整单 3 张的唯一规则。 */
    @Test
    void matchesOnceThenEvaluatesAllZonesAndSeparatesExplanationModes() {
        var later = new PricingRule("LATER", 30, "divideMoney(1, 0) > 0", "1", "1", Map.of());
        var rules = engine.compilePublished(7, List.of(later, quantityRule("THREE", 20, 3), quantityRule("FOUR", 10, 4)));
        var facts = input(3, zone("0", 2, "60", "45"), zone("1", 1, "80", "60"));
        var trace = rules.evaluate(facts, ExplainMode.TRACE);
        assertEquals("THREE", trace.artifact().matchedRuleCode());
        assertEquals(7L, trace.artifact().templateVersionId());
        var zones = trace.artifact().zones();
        assertMoney("53", zones.getFirst().rawDistributionPriceYuan());
        assertMoney("57", zones.getFirst().rawSalesPriceYuan());
        assertMoney("70", zones.getLast().rawDistributionPriceYuan());
        assertMoney("75", zones.getLast().rawSalesPriceYuan());
        var entries = trace.explanation().ruleTraces();
        assertEquals(List.of(PricingExplanation.Outcome.SKIPPED, PricingExplanation.Outcome.MATCHED),
                entries.stream().map(PricingExplanation.RuleTraceEntry::outcome).toList());
        assertEquals(4L, entries.getFirst().rule().params().get("cfgMinQuantity"));
        assertEquals(3L, entries.getLast().rule().params().get("cfgMinQuantity"));
        assertSame(facts, trace.explanation().inputSnapshot());
        var summary = rules.evaluate(facts, ExplainMode.SUMMARY);
        assertEquals(trace.artifact(), summary.artifact());
        assertEquals("THREE", summary.explanation().matchedRule().ruleCode());
        assertNull(summary.explanation().ruleTraces());
        var none = rules.evaluate(facts, ExplainMode.NONE);
        assertEquals(trace.artifact(), none.artifact());
        assertNull(none.explanation());
    }

    /** 单价保留高精度；数字文本、布尔和空值都不能隐式用作价格。 */
    @ParameterizedTest
    @ValueSource(strings = {"'2.0'", "true", "null", "-0.001", "divideMoney(null, 1)", "divideMoney(1, '2')"})
    void rejectsInvalidRuntimePrice(String expression) {
        var rules = engine.compileDraft(List.of(rule("true", expression)));
        var error = assertThrows(PricingRuleException.class,
                () -> rules.evaluate(input(1, zone("0", 1, "80", "60")), ExplainMode.NONE));
        assertEquals(PricingRuleException.Kind.EXECUTION_FAILED, error.kind());
    }

    /** 条件类型错误与依赖输入的除零均为执行失败，不落到下一条规则。 */
    @Test
    void executionFailuresNeverBecomeMisses() {
        var nonBoolean = engine.compileDraft(List.of(rule("1", "0")));
        assertThrows(PricingRuleException.class, () -> nonBoolean.evaluate(input(1), ExplainMode.NONE));
        var division = engine.compileDraft(List.of(rule("true", "divideMoney(marketPrice, quantity - 1)")));
        var error = assertThrows(PricingRuleException.class,
                () -> division.evaluate(input(1, zone("0", 1, "80", "60")), ExplainMode.TRACE));
        assertEquals(PricingRuleException.Kind.EXECUTION_FAILED, error.kind());
        assertEquals("除数为零", error.getMessage());
        assertNotNull(error.getCause());
    }

    /** 验证基本算术、布尔、一元和三元运算，并断言 HALF_UP 第十二位。 */
    @Test
    void supportsDecimalArithmeticAndControlledDivision() {
        var rules = engine.compileDraft(List.of(new PricingRule("MATH", 1,
                "!(quantity < 1) && (filmCode != \"X\" || cinemaCode == null)",
                "quantity == 2 ? divideMoney(1, 8192) : 0", "0.10000000000000000001 + 0.2 - (-0.3)", Map.of())));
        var result = rules.evaluate(input(2, zone("0", 2, "80", "60")), ExplainMode.NONE).artifact().zones().getFirst();
        assertEquals(new BigDecimal("0.000122070313"), result.rawDistributionPriceYuan());
        assertMoney("0.60000000000000000001", result.rawSalesPriceYuan());
    }

    /** 静态依赖包含三元未走到的分支；市场价公式仍应给出诊断单价。 */
    @Test
    void shortCircuitsMissingOrZeroSupplyOnlyForTheDependentFormula() {
        var rules = engine.compileDraft(List.of(new PricingRule("MIX", 1, "true",
                "true ? marketPrice : supplyPrice", "marketPrice", Map.of())));
        var zones = rules.evaluate(input(1, zone("0", 1, "60", null), zone("1", 1, "80", "0"),
                zone("2", 1, "70", "50")), ExplainMode.NONE).artifact().zones();
        assertNull(zones.getFirst().rawDistributionPriceYuan());
        assertNull(zones.get(1).rawDistributionPriceYuan());
        assertMoney("60", zones.getFirst().rawSalesPriceYuan());
        assertMoney("80", zones.get(1).rawSalesPriceYuan());
        assertMoney("70", zones.getLast().rawDistributionPriceYuan());
    }

    /** 接近但不等于二分之一的十进制数仍能精确比较，不能被引擎提升为 double 后误命中。 */
    @Test
    void comparesDecimalLiteralsWithoutFloatingPointPromotion() {
        var rules = engine.compileDraft(List.of(rule("0.50000000000000000001 > 0.5",
                "0.1000000000000000055511151231257827021181583404541015625")));
        var result = rules.evaluate(input(1, zone("0", 1, "80", null)), ExplainMode.NONE);
        assertEquals("RULE", result.artifact().matchedRuleCode());
        assertMoney("0.1000000000000000055511151231257827021181583404541015625",
                result.artifact().zones().getFirst().rawSalesPriceYuan());
    }

    /** 单行、换行及嵌套分组均保留普通加减法与乘法优先级，草稿与发布采用同一归一化。 */
    @ParameterizedTest
    @ValueSource(strings = {"(marketPrice) - 2 * quantity", "(\nmarketPrice\n) - 2 * quantity",
            "(\r\nmarketPrice\r\n) - 2 * quantity", "(\nmarketPrice) - 2 * quantity",
            "(marketPrice\n) - 2 * quantity", "(\nmarketPrice\n) + -2 * quantity",
            "((\nmarketPrice\n)) - 2 * quantity"})
    void subtractsFromGroupedVariableWithUsualPrecedence(String expression) {
        var rows = List.of(rule("true", expression));
        for (var rules : List.of(engine.compileDraft(rows), engine.compilePublished(1, rows))) {
            var result = rules.evaluate(input(3, zone("0", 3, "80", "60")), ExplainMode.NONE);
            assertMoney("74", result.artifact().zones().getFirst().rawSalesPriceYuan());
        }
    }

    /** cfg 参数同样支持组内换行；被消除的分组仍占用原来的 AST 深度。 */
    @Test
    void preservesDepthAndRuleBindingsForMultilineGroups() {
        var rows = List.of(new PricingRule("CFG", 1, "true", "(\ncfgPrice\n) + 2", "(\ncfgPrice\n) - 2",
                Map.of("cfgPrice", new BigDecimal("80"))));
        var limited = new PricingRuleEngine(PricingScene.MOVIE, new PricingEngineLimits(5000, 64, 2, 1, 1));
        var result = limited.compileDraft(rows).evaluate(input(1, zone("0", 1, "80", null)), ExplainMode.NONE);
        assertMoney("82", result.artifact().zones().getFirst().rawDistributionPriceYuan());
        assertMoney("78", result.artifact().zones().getFirst().rawSalesPriceYuan());
        var shallower = new PricingRuleEngine(PricingScene.MOVIE, new PricingEngineLimits(5000, 64, 1, 1, 1));
        assertEquals(PricingRuleException.Kind.INVALID_RULE,
                assertThrows(PricingRuleException.class, () -> shallower.compileDraft(rows)).kind());
    }

    /** 分组归一化不能授权未知变量、方法调用或跨越语句边界，字符串中的括号文本不变。 */
    @Test
    void multilineGroupsDoNotBroadenTheExpressionWhitelist() {
        for (String price : List.of("(\nunknown\n) - 2", "(\nString\n) - 2", "(\nmarketPrice\n).getClass()",
                "(\nmarketPrice\n)\n- 2", "divideMoney(\nmarketPrice\n) - 2")) {
            assertEquals(PricingRuleException.Kind.INVALID_RULE,
                    assertThrows(PricingRuleException.class, () -> engine.compileDraft(List.of(rule("true", price)))).kind());
        }
        var rules = engine.compileDraft(List.of(rule("'(marketPrice) - 2' == '(marketPrice) - 2'", "1")));
        assertEquals("RULE", rules.evaluate(input(1), ExplainMode.NONE).artifact().matchedRuleCode());
    }

    /** 预设参数不能覆盖事实，事实/参数快照不受调用方后续修改。 */
    @Test
    void freezesAndValidatesFactsAndRuleBindings() {
        var facts = new HashMap<>(input(3).conditionFacts());
        var zones = new ArrayList<>(List.of(zone("0", 1, "80", null)));
        var frozen = new PricingFactInput(PricingScene.MOVIE, facts, zones);
        facts.put("quantity", 0L);
        zones.clear();
        assertEquals(3L, frozen.conditionFacts().get("quantity"));
        assertEquals(1, frozen.zones().size());
        assertThrows(IllegalArgumentException.class, () -> new PricingFactInput(PricingScene.MOVIE, facts, List.of()));
        assertThrows(IllegalArgumentException.class, () -> input(1, zone(null, 1, "1.001", null)));
        assertThrows(IllegalArgumentException.class, () -> input(1, zone(null, 1, "1", "-0.01")));
        facts.put("quantity", 3);
        assertThrows(IllegalArgumentException.class, () -> new PricingFactInput(PricingScene.MOVIE, facts, List.of()));
        facts.put("quantity", 3L);
        facts.put("marketPrice", BigDecimal.ONE);
        assertThrows(IllegalArgumentException.class, () -> new PricingFactInput(PricingScene.MOVIE, facts, List.of()));
        assertThrows(PricingRuleException.class, () -> frozen.conditionContextWithRuleParams(Map.of("quantity", 9L)));
        assertThrows(UnsupportedOperationException.class, () ->
                frozen.priceContextWithRuleParams(frozen.zones().getFirst(), Map.of()).put("quantity", 9L));
        Map<String, Object> params = new HashMap<>(Map.of("cfgN", 2L));
        var source = new PricingRule("CFG", 1, "quantity > cfgN", "1", "2", params);
        params.put("cfgN", 100L);
        assertEquals(2L, source.params().get("cfgN"));
        assertThrows(PricingRuleException.class, () -> new PricingRule("CFG", 1, "true", "1", "2", Map.of("cfgN", List.of(1))));
        assertThrows(IllegalArgumentException.class, () -> PricingSceneSchema.forScene(PricingScene.DINING));
    }

    /** 规则构造和两个公共上下文入口统一把 null 参数视为无参数，仍返回只读快照。 */
    @Test
    void treatsNullRuleParamsAsEmptyAcrossPublicEntries() {
        var facts = input(1, zone("0", 1, "80", null));
        var source = new PricingRule("EMPTY", 1, "true", "marketPrice", "marketPrice", null);
        assertEquals(Map.of(), source.params());
        var condition = facts.conditionContextWithRuleParams(null);
        assertEquals(facts.conditionContextWithRuleParams(source.params()), condition);
        assertEquals(facts.conditionFacts(), condition);
        var prices = facts.priceContextWithRuleParams(facts.zones().getFirst(), null);
        assertEquals(facts.priceContextWithRuleParams(facts.zones().getFirst(), source.params()), prices);
        assertMoney("80", (BigDecimal) prices.get("marketPrice"));
        assertTrue(prices.containsKey("supplyPrice"));
        assertNull(prices.get("supplyPrice"));
        assertThrows(UnsupportedOperationException.class, () -> condition.put("cfgN", 1L));
        assertThrows(UnsupportedOperationException.class, () -> prices.put("cfgN", 1L));
    }

    /** 公共价格上下文对外部新分区执行与构造器相同的校验，不能绕过非负、精度和非空约束。 */
    @Test
    void validatesExternalZonesBeforeCreatingPublicPriceContexts() {
        var facts = input(1, zone("0", 1, "80", "60"));
        var external = zone("NEW", 1, "70", null);
        var prices = facts.priceContextWithRuleParams(external, Map.of("cfgN", 2L));
        assertMoney("70", (BigDecimal) prices.get("marketPrice"));
        assertNull(prices.get("supplyPrice"));
        assertEquals(2L, prices.get("cfgN"));
        assertFalse(prices.containsKey("offerKey"));
        assertFalse(prices.containsKey("area"));
        for (var invalid : List.of(zone("NEW", 1, "-0.01", null), zone("NEW", 1, "1.001", null),
                zone("NEW", 1, "1", "-0.01"), zone("NEW", 1, "1", "0.001"),
                new PricingFactInput.Zone("NEW", 1, null, null, "LX"))) {
            assertThrows(IllegalArgumentException.class, () -> facts.priceContextWithRuleParams(invalid, null));
        }
        assertThrows(NullPointerException.class, () -> facts.priceContextWithRuleParams(null, null));
        assertThrows(PricingRuleException.class, () -> facts.priceContextWithRuleParams(external, Map.of("marketPrice", 9L)));
    }

    /** 空版本和全未命中可交由编排兜底；重复身份、优先级和提前的 true 均拒绝。 */
    @Test
    void validatesRuleSetAndReturnsExplicitMiss() {
        var first = quantityRule("FIRST", 10, 2);
        assertThrows(PricingRuleException.class, () -> engine.compileDraft(List.of(first, quantityRule("FIRST", 20, 1))));
        assertThrows(PricingRuleException.class, () -> engine.compileDraft(List.of(first, quantityRule("SECOND", 10, 1))));
        assertThrows(PricingRuleException.class, () -> engine.compileDraft(List.of(rule("((true))", "1"), first)));
        for (var rules : List.of(engine.compileDraft(List.of()), engine.compileDraft(List.of(first)))) {
            var result = rules.evaluate(input(1), ExplainMode.TRACE);
            assertNull(result.artifact().matchedRuleCode());
            assertTrue(result.artifact().zones().isEmpty());
        }
    }

    /** 锁定 4.1.4 的三元语法：真分支嵌套须加括号，假分支右结合链按实际深度限制。 */
    @Test
    void preservesPinnedTernaryGrammarAndDepthLimits() {
        var invalid = List.of(rule("true", "true ? false ? 1 : 2 : true ? 3 : 4"));
        assertEquals(PricingRuleException.Kind.INVALID_RULE,
                assertThrows(PricingRuleException.class, () -> engine.compileDraft(invalid)).kind());
        assertEquals(PricingRuleException.Kind.INVALID_RULE,
                assertThrows(PricingRuleException.class, () -> engine.compilePublished(1, invalid)).kind());
        var twoLevels = new PricingRuleEngine(PricingScene.MOVIE, new PricingEngineLimits(5000, 64, 2, 1, 1));
        var rightChain = twoLevels.compileDraft(List.of(rule("true", "false ? 1 : true ? 3 : 4")));
        assertMoney("3", rightChain.evaluate(input(1, zone("0", 1, "80", null)), ExplainMode.NONE)
                .artifact().zones().getFirst().rawSalesPriceYuan());
        var grouped = List.of(rule("true", "true ? (false ? 1 : 2) : true ? 3 : 4"));
        assertEquals(PricingRuleException.Kind.INVALID_RULE,
                assertThrows(PricingRuleException.class, () -> twoLevels.compileDraft(grouped)).kind());
        var threeLevels = new PricingRuleEngine(PricingScene.MOVIE, new PricingEngineLimits(5000, 64, 3, 1, 1));
        for (var rules : List.of(threeLevels.compileDraft(grouped), threeLevels.compilePublished(1, grouped))) {
            assertMoney("2", rules.evaluate(input(1, zone("0", 1, "80", null)), ExplainMode.NONE)
                    .artifact().zones().getFirst().rawSalesPriceYuan());
        }
    }

    /** 覆盖语义运算树、括号、三元链、规则数和长度上限，以及各自的可接受边界。 */
    @Test
    void enforcesLimitsBeforeExecuting() {
        var limited = new PricingRuleEngine(PricingScene.MOVIE, new PricingEngineLimits(5000, 64, 2, 1, 1));
        limited.compileDraft(List.of(rule("((true))", "1+2+3")));
        for (String price : List.of("(((1)))", "1+2+3+4", "true?1:false?2:true?3:4", "1".repeat(65))) {
            assertThrows(PricingRuleException.class, () -> limited.compileDraft(List.of(rule("true", price))));
        }
        assertThrows(PricingRuleException.class, () -> limited.compileDraft(List.of(rule("false", "1"), quantityRule("B", 2, 2))));
        assertThrows(PricingRuleException.class, () -> engine.compileDraft(List.of(rule("true", "(".repeat(1000) + "1" + ")".repeat(1000)))));
        assertThrows(IllegalArgumentException.class, () -> new PricingEngineLimits(0, 64, 2, 1, 1));
    }

    /** 可控单调时钟覆盖 QL 指令间隔内未触发协作检查的短表达式。 */
    @Test
    void shortExpressionOverBudgetFails() {
        var clock = new AtomicLong();
        var limited = new PricingRuleEngine(PricingScene.MOVIE, PricingEngineLimits.DEFAULT,
                () -> clock.getAndAdd(21_000_000L));
        var rules = limited.compileDraft(List.of(rule("true", "1")));
        var error = assertThrows(PricingRuleException.class, () -> rules.evaluate(input(1), ExplainMode.NONE));
        assertEquals("表达式执行超时", error.getMessage());
    }

    /** 淘汰释放缓存引用，在途持有的旧版本仍可执行；草稿、失败编译均独立。 */
    @Test
    void boundsPublishedCacheAndIsolatesDrafts() {
        var rows = List.of(rule("true", "marketPrice"));
        var first = engine.compilePublished(1, rows);
        var second = engine.compilePublished(2, rows);
        assertSame(first, engine.compilePublished(1, rows));
        assertNotSame(first, engine.compileDraft(rows));
        assertNotSame(engine.compileDraft(rows), engine.compileDraft(rows));
        assertSame(second, engine.compilePublished(2, rows));
        engine.compilePublished(3, rows);
        assertSame(second, engine.compilePublished(2, rows));
        assertNotSame(first, engine.compilePublished(1, rows));
        assertMoney("8", first.evaluate(input(1, zone("0", 1, "8", null)), ExplainMode.NONE)
                .artifact().zones().getFirst().rawSalesPriceYuan());
        assertThrows(PricingRuleException.class, () -> engine.compilePublished(4, List.of(rule("marketPrice", "1"))));
        assertNotNull(engine.compilePublished(4, rows));
    }

    /** 多线程复用同一发布 Runner，各自的数量、分区价格及解释级别互不串值。 */
    @Test
    void concurrentCallsShareCompiledRulesButNeverSharePrices() throws Exception {
        var rows = List.of(rule("true", "marketPrice + quantity"));
        List<Callable<CompiledPricingRules>> calls = new ArrayList<>();
        for (int i = 1; i <= 96; i++) {
            int quantity = i;
            calls.add(() -> {
                var rules = engine.compilePublished(81, rows);
                var facts = input(quantity, zone("0", quantity, Integer.toString(quantity * 3), null));
                var prices = rules.evaluate(facts, ExplainMode.NONE).artifact().zones();
                assertMoney(Integer.toString(quantity * 4), prices.getFirst().rawSalesPriceYuan());
                return rules;
            });
        }
        try (var pool = Executors.newFixedThreadPool(8)) {
            var futures = pool.invokeAll(calls);
            var expected = futures.getFirst().get();
            for (var future : futures) {
                assertSame(expected, future.get());
            }
        }
    }

    /** 比较原始元值时忽略仅用于展示的尾随零。 */
    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), () -> expected + " 与实际金额 " + actual + " 不一致");
    }

    /** 草稿覆盖只允许试算，采购商独立试算容许无项目身份。 */
    @Test
    void onlyPreviewCanOverrideTheVersion() {
        var buyer = new PricingRequest.TrustedSubjectContext(1L, null, null, null, 2L, "FAST");
        var request = new PricingRequest<>(PricingScene.MOVIE, PricingExecutionMode.ADMIN_PREVIEW,
                ExplainMode.TRACE, buyer, 3L, "模拟载荷");
        assertEquals(3L, request.overrideTemplateVersionId());
        for (var mode : List.of(PricingExecutionMode.LIVE_BROWSE, PricingExecutionMode.LIVE_ORDER)) {
            assertThrows(IllegalArgumentException.class,
                    () -> new PricingRequest<>(PricingScene.MOVIE, mode, ExplainMode.NONE, buyer, 3L, "场次定位"));
        }
    }

    /** 构造包含指定条件覆盖字段的完整或扩展电影事实。 */
    private static PricingFactInput movieFacts(Map<String, Object> overrides, PricingFactInput.Zone... zones) {
        Map<String, Object> values = new HashMap<>(Map.of("cityCode", "110100", "cinemaCode", "11010001",
                "filmCode", "001100002026", "platformSkuCode", "SKU_MOVIE_FAST_01", "quantity", 3L));
        values.putAll(overrides);
        return new PricingFactInput(PricingScene.MOVIE, values, List.of(zones));
    }

    private static PricingVisualRule.PriceFormula directFormula() {
        return PricingVisualRule.PriceFormula.directMarketPrice();
    }

    private static PricingVisualRule singleLeafVisual(PricingVisualRule.ConditionLeaf leaf) {
        return new PricingVisualRule(PricingVisualRule.ConditionMode.CONDITIONS,
                PricingVisualRule.LogicalJoin.AND,
                List.of(new PricingVisualRule.ConditionGroup(PricingVisualRule.LogicalJoin.AND, List.of(leaf))),
                directFormula(), directFormula());
    }

    /** 18 项电影宽因子目录、10 键元数据与控件/查找类型互斥约束。 */
    @Nested
    class MovieSchemaAndMetadataTests {

        @Test
        void registersAll18MovieFactorsWithClosedControlsAndLookupTypes() {
            assertEquals(3, PricingRuleEngine.ENGINE_POLICY_VERSION);
            PricingSceneSchema schema = PricingSceneSchema.forScene(PricingScene.MOVIE);
            List<PricingVariableSpec> specs = schema.variables();
            assertEquals(List.of(
                    "platformSkuCode", "quantity", "marketPrice", "supplyPrice",
                    "cityCode", "cinemaCode", "filmCode", "cityIsHot", "regionName",
                    "filmType", "isPresell", "filmScore", "filmDuration", "versionType",
                    "hallName", "dayOfWeek", "isWeekend", "showHour"),
                    specs.stream().map(PricingVariableSpec::code).toList());
            assertEquals(16, schema.conditionVariableNames().size());
            assertEquals(18, schema.priceVariableNames().size());
            assertFalse(schema.conditionVariableNames().contains("marketPrice"));
            assertFalse(schema.conditionVariableNames().contains("supplyPrice"));
            assertEquals(Set.of("filmType", "versionType", "hallName"), schema.textConditionVariableNames());

            Map<String, PricingLookupType> expectedLookups = Map.of(
                    "platformSkuCode", PricingLookupType.MOVIE_SKU,
                    "cityCode", PricingLookupType.CITY,
                    "cinemaCode", PricingLookupType.CINEMA,
                    "filmCode", PricingLookupType.FILM);
            for (PricingVariableSpec spec : specs) {
                PricingLookupType expectedLookup = expectedLookups.get(spec.code());
                if (expectedLookup != null) {
                    assertEquals(PricingVariableControl.REMOTE_SELECT, spec.control());
                    assertEquals(expectedLookup, spec.lookupType());
                    assertTrue(spec.enumValues().isEmpty());
                } else {
                    assertNotEquals(PricingVariableControl.REMOTE_SELECT, spec.control());
                    assertNull(spec.lookupType());
                }
            }

            assertEquals(PricingVariableControl.NUMBER, schema.variable("marketPrice").control());
            assertEquals(PricingVariableScope.PRICE_ONLY, schema.variable("marketPrice").scope());
            assertTrue(schema.variable("marketPrice").operators().isEmpty());
            assertEquals(PricingVariableControl.NUMBER, schema.variable("supplyPrice").control());
            assertTrue(schema.variable("supplyPrice").nullable());
            assertTrue(schema.variable("supplyPrice").operators().isEmpty());

            assertEquals(PricingVariableControl.SELECT, schema.variable("cityIsHot").control());
            assertEquals(2, schema.variable("cityIsHot").enumValues().size());
            assertEquals(PricingVariableControl.SELECT, schema.variable("isPresell").control());
            assertEquals(PricingVariableControl.SELECT, schema.variable("isWeekend").control());
            assertEquals(PricingVariableControl.SELECT, schema.variable("dayOfWeek").control());
            assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L),
                    schema.variable("dayOfWeek").enumValues().stream()
                            .map(PricingVariableSpec.EnumOption::value).toList());
            assertEquals(PricingVariableControl.TEXT, schema.variable("regionName").control());
            assertEquals(PricingVariableControl.NUMBER, schema.variable("filmScore").control());
            assertEquals("分值", schema.variable("filmScore").unit());
            assertEquals(PricingVariableControl.NUMBER, schema.variable("filmDuration").control());
            assertEquals("分钟", schema.variable("filmDuration").unit());
            assertEquals(PricingVariableControl.NUMBER, schema.variable("showHour").control());
            assertEquals("时", schema.variable("showHour").unit());
        }

        @Test
        void enforcesVariableSpecControlAndLookupMutualExclusion() {
            var codeOps = List.of(PricingConditionOperator.EQ);
            var numOps = List.of(PricingConditionOperator.EQ, PricingConditionOperator.GT);
            var none = PricingVariableSpec.ValueConstraint.none();

            assertThrows(IllegalArgumentException.class, () -> new PricingVariableSpec(
                    "cityCode", "城市", PricingVariableType.STRING, PricingVariableScope.CONDITION_AND_PRICE,
                    false, "编码", codeOps, PricingVariableControl.REMOTE_SELECT, null, List.of(), none));
            assertThrows(IllegalArgumentException.class, () -> new PricingVariableSpec(
                    "regionName", "区", PricingVariableType.STRING, PricingVariableScope.CONDITION_AND_PRICE,
                    true, null, codeOps, PricingVariableControl.TEXT, PricingLookupType.CITY, List.of(), none));
            assertThrows(IllegalArgumentException.class, () -> new PricingVariableSpec(
                    "cityCode", "城市", PricingVariableType.STRING, PricingVariableScope.CONDITION_AND_PRICE,
                    false, "编码", codeOps, PricingVariableControl.REMOTE_SELECT, PricingLookupType.CITY,
                    List.of(new PricingVariableSpec.EnumOption("110100", "北京")), none));
            assertThrows(IllegalArgumentException.class, () -> new PricingVariableSpec(
                    "quantity", "张数", PricingVariableType.LONG, PricingVariableScope.CONDITION_AND_PRICE,
                    false, "张", numOps, PricingVariableControl.REMOTE_SELECT, PricingLookupType.CITY, List.of(), none));
            assertThrows(IllegalArgumentException.class, () -> new PricingVariableSpec(
                    "marketPrice", "市场价", PricingVariableType.DECIMAL, PricingVariableScope.PRICE_ONLY,
                    false, "元", numOps, PricingVariableControl.NUMBER, null, List.of(), none));
            assertThrows(IllegalArgumentException.class, () -> new PricingVariableSpec(
                    "marketPrice", "市场价", PricingVariableType.DECIMAL, PricingVariableScope.PRICE_ONLY,
                    false, "元", List.of(), PricingVariableControl.TEXT, null, List.of(), none));
            assertThrows(IllegalArgumentException.class, () -> new PricingVariableSpec(
                    "cityIsHot", "热门", PricingVariableType.BOOLEAN, PricingVariableScope.CONDITION_AND_PRICE,
                    true, null, codeOps, PricingVariableControl.SELECT, null, List.of(), none));
            assertThrows(IllegalArgumentException.class, () -> new PricingVariableSpec(
                    "cityIsHot", "热门", PricingVariableType.BOOLEAN, PricingVariableScope.CONDITION_AND_PRICE,
                    true, null, codeOps, PricingVariableControl.SELECT, null,
                    List.of(new PricingVariableSpec.EnumOption(1L, "是")), none));
            assertThrows(IllegalArgumentException.class, () -> new PricingVariableSpec(
                    "filmType", "类型", PricingVariableType.STRING, PricingVariableScope.CONDITION_AND_PRICE,
                    true, null, List.of(PricingConditionOperator.CONTAINS), PricingVariableControl.TEXT,
                    null, List.of(), none));
            assertThrows(IllegalArgumentException.class, () -> new PricingVariableSpec(
                    "cfgBad", "非法", PricingVariableType.STRING, PricingVariableScope.CONDITION_AND_PRICE,
                    true, null, codeOps, PricingVariableControl.TEXT, null, List.of(), none));
        }
    }

    /** 18 项强类型标量校验、数值边界与金额/评分分离校验。 */
    @Nested
    class WideFactorValidationTests {

        @Test
        void completesAll11NullableConditionFactorsForOldFiveFieldInput() {
            PricingFactInput frozen = movieFacts(Map.of());
            for (String nullableField : List.of("cityIsHot", "regionName", "filmType", "isPresell",
                    "filmScore", "filmDuration", "versionType", "hallName", "dayOfWeek", "isWeekend", "showHour")) {
                assertTrue(frozen.conditionFacts().containsKey(nullableField), nullableField + " 应存在于冻结快照");
                assertNull(frozen.conditionFacts().get(nullableField));
            }
        }

        @Test
        void validatesStrongTypesBoundsAndSeparatesMoneyFromFilmScore() {
            Map<String, Object> validWide = new HashMap<>();
            validWide.put("cityIsHot", Boolean.TRUE);
            validWide.put("regionName", "朝阳区");
            validWide.put("filmType", "科幻/动作/剧情");
            validWide.put("isPresell", Boolean.FALSE);
            validWide.put("filmScore", new BigDecimal("8.50"));
            validWide.put("filmDuration", (long) Integer.MAX_VALUE);
            validWide.put("versionType", "国语2D");
            validWide.put("hallName", "3号厅");
            validWide.put("dayOfWeek", 7L);
            validWide.put("isWeekend", Boolean.TRUE);
            validWide.put("showHour", 0L);
            PricingFactInput frozen = movieFacts(validWide, zone("0", 3, "80.50", "0.00"));
            assertEquals(new BigDecimal("8.50"), frozen.conditionFacts().get("filmScore"));

            for (String score : List.of("0.1", "6.9", "10", "99.9")) {
                assertDoesNotThrow(() -> movieFacts(Map.of("filmScore", new BigDecimal(score))));
            }
            for (Object invalidScore : List.of(BigDecimal.ZERO, new BigDecimal("0.0"), new BigDecimal("-1"),
                    new BigDecimal("-0.1"), new BigDecimal("9.99"), new BigDecimal("100.0"), 8.5d)) {
                assertThrows(IllegalArgumentException.class, () -> movieFacts(Map.of("filmScore", invalidScore)));
            }

            // 金额支持 0 与最多 2 位小数，而评分事实不允许 0 且仅限 1 位小数。
            assertDoesNotThrow(() -> movieFacts(Map.of(), zone("0", 1, "0.00", "0")));
            assertDoesNotThrow(() -> movieFacts(Map.of(), zone("0", 1, "12.34", "9.99")));
            assertThrows(IllegalArgumentException.class, () -> movieFacts(Map.of(), zone("0", 1, "-0.01", "1")));
            assertThrows(IllegalArgumentException.class, () -> movieFacts(Map.of(), zone("0", 1, "1.001", "1")));

            for (Object badBool : List.of(0, 1, 1L, "true")) {
                assertThrows(IllegalArgumentException.class, () -> movieFacts(Map.of("cityIsHot", badBool)));
                assertThrows(IllegalArgumentException.class, () -> movieFacts(Map.of("isPresell", badBool)));
                assertThrows(IllegalArgumentException.class, () -> movieFacts(Map.of("isWeekend", badBool)));
            }
            assertThrows(IllegalArgumentException.class, () -> movieFacts(Map.of("filmDuration", -1L)));
            assertThrows(IllegalArgumentException.class,
                    () -> movieFacts(Map.of("filmDuration", (long) Integer.MAX_VALUE + 1L)));
            assertThrows(IllegalArgumentException.class, () -> movieFacts(Map.of("dayOfWeek", 0L)));
            assertThrows(IllegalArgumentException.class, () -> movieFacts(Map.of("dayOfWeek", 8L)));
            assertThrows(IllegalArgumentException.class, () -> movieFacts(Map.of("showHour", -1L)));
            assertThrows(IllegalArgumentException.class, () -> movieFacts(Map.of("showHour", 24L)));
            assertThrows(IllegalArgumentException.class, () -> movieFacts(Map.of("showHour", 12)));
        }
    }

    /** VISUAL 两层条件组、平衡树多选、空值短路保护与价格公式确定性编译。 */
    @Nested
    class VisualCompilerTests {

        @Test
        void compilesDesignExamplesA2AndB4Deterministically() {
            var a2Visual = new PricingVisualRule(
                    PricingVisualRule.ConditionMode.CONDITIONS,
                    PricingVisualRule.LogicalJoin.AND,
                    List.of(new PricingVisualRule.ConditionGroup(
                            PricingVisualRule.LogicalJoin.AND,
                            List.of(
                                    new PricingVisualRule.ConditionLeaf("cityCode", PricingConditionOperator.EQ, "110100"),
                                    new PricingVisualRule.ConditionLeaf("quantity", PricingConditionOperator.GE, 2L)))),
                    PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.MARKET_PRICE,
                            new BigDecimal("0.85"), PricingVisualRule.FormulaOperator.ADD, new BigDecimal("2.00")),
                    PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.MARKET_PRICE,
                            new BigDecimal("0.90"), PricingVisualRule.FormulaOperator.ADD, new BigDecimal("3")));
            PricingVisualExpressions a2 = engine.compileVisual(1, a2Visual);
            assertEquals("(cityCode == \"110100\" && quantity >= 2)", a2.conditionExpression());
            assertEquals("marketPrice * 0.85 + 2", a2.distributionPriceExpression());
            assertEquals("marketPrice * 0.9 + 3", a2.salesPriceExpression());
            assertEquals(a2, engine.compileVisual(1, a2Visual));

            var b4Visual = new PricingVisualRule(
                    PricingVisualRule.ConditionMode.CONDITIONS,
                    PricingVisualRule.LogicalJoin.AND,
                    List.of(
                            new PricingVisualRule.ConditionGroup(
                                    PricingVisualRule.LogicalJoin.AND,
                                    List.of(
                                            new PricingVisualRule.ConditionLeaf("cityCode", PricingConditionOperator.EQ, "110100"),
                                            new PricingVisualRule.ConditionLeaf("quantity", PricingConditionOperator.GE, 3L))),
                            new PricingVisualRule.ConditionGroup(
                                    PricingVisualRule.LogicalJoin.OR,
                                    List.of(
                                            new PricingVisualRule.ConditionLeaf("versionType", PricingConditionOperator.IN,
                                                    List.of("国语2D", "IMAX")),
                                            new PricingVisualRule.ConditionLeaf("filmScore", PricingConditionOperator.GE,
                                                    new BigDecimal("8.50"))))),
                    a2Visual.distributionFormula(),
                    a2Visual.salesFormula());
            PricingVisualExpressions b4 = engine.compileVisual(1, b4Visual);
            assertEquals("((cityCode == \"110100\" && quantity >= 3) && "
                            + "((versionType != null && (versionType == \"国语2D\" || versionType == \"IMAX\")) "
                            + "|| (filmScore != null && filmScore >= 8.5)))",
                    b4.conditionExpression());

            var compiled = engine.compileDraft(List.of(engine.toPricingRule("BJ_MULTI_TICKET", 10, 1, b4Visual)));
            var scoreOnly = movieFacts(Map.of("filmScore", new BigDecimal("8.5")), zone("0", 2, "60", "45"), zone("1", 1, "80", "60"));
            var hit = compiled.evaluate(scoreOnly, ExplainMode.NONE);
            assertEquals("BJ_MULTI_TICKET", hit.artifact().matchedRuleCode());
            assertMoney("53", hit.artifact().zones().getFirst().rawDistributionPriceYuan());
            assertMoney("75", hit.artifact().zones().getLast().rawSalesPriceYuan());

            var bothUnknown = movieFacts(Map.of(), zone("0", 2, "60", "45"), zone("1", 1, "80", "60"));
            assertNull(compiled.evaluate(bothUnknown, ExplainMode.NONE).artifact().matchedRuleCode());
        }

        @Test
        void compilesDirectMarketPriceAndSupplyFormulaWithIndependentSupplyShortCircuit() {
            var visual = new PricingVisualRule(
                    PricingVisualRule.ConditionMode.ALWAYS_TRUE,
                    PricingVisualRule.LogicalJoin.AND,
                    List.of(),
                    PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.SUPPLY_PRICE,
                            new BigDecimal("1.0000"), PricingVisualRule.FormulaOperator.SUBTRACT, new BigDecimal("2.00")),
                    PricingVisualRule.PriceFormula.directMarketPrice());
            PricingVisualExpressions exprs = engine.compileVisual(1, visual);
            assertEquals("true", exprs.conditionExpression());
            assertEquals("supplyPrice * 1 - 2", exprs.distributionPriceExpression());
            assertEquals("marketPrice", exprs.salesPriceExpression());

            var compiled = engine.compileDraft(List.of(engine.toPricingRule("FALLBACK", 99, 1, visual)));
            var result = compiled.evaluate(movieFacts(Map.of(),
                    zone("0", 1, "60", null),
                    zone("1", 1, "80", "50")), ExplainMode.NONE);
            assertNull(result.artifact().zones().getFirst().rawDistributionPriceYuan());
            assertMoney("60", result.artifact().zones().getFirst().rawSalesPriceYuan());
            assertMoney("48", result.artifact().zones().getLast().rawDistributionPriceYuan());
            assertMoney("80", result.artifact().zones().getLast().rawSalesPriceYuan());
        }

        @Test
        void compilesLowScoreConditionAndPreservesZeroThresholdLiteral() {
            var lt7 = engine.compileVisual(1, singleLeafVisual(
                    new PricingVisualRule.ConditionLeaf("filmScore", PricingConditionOperator.LT, new BigDecimal("7.0"))));
            assertEquals("(filmScore != null && filmScore < 7)", lt7.conditionExpression());
            var compiled = engine.compileDraft(List.of(engine.toPricingRule("LOW_SCORE", 1, 1, singleLeafVisual(
                    new PricingVisualRule.ConditionLeaf("filmScore", PricingConditionOperator.LT, new BigDecimal("7.0"))))));
            assertNull(compiled.evaluate(movieFacts(Map.of()), ExplainMode.NONE).artifact().matchedRuleCode());
            assertEquals("LOW_SCORE", compiled.evaluate(movieFacts(Map.of("filmScore", new BigDecimal("6.9"))),
                    ExplainMode.NONE).artifact().matchedRuleCode());
            assertNull(compiled.evaluate(movieFacts(Map.of("filmScore", new BigDecimal("7.0"))),
                    ExplainMode.NONE).artifact().matchedRuleCode());
            assertNull(compiled.evaluate(movieFacts(Map.of("filmScore", new BigDecimal("8.5"))),
                    ExplainMode.NONE).artifact().matchedRuleCode());

            var eq0 = engine.compileVisual(1, singleLeafVisual(
                    new PricingVisualRule.ConditionLeaf("filmScore", PricingConditionOperator.EQ, new BigDecimal("0.0"))));
            assertEquals("(filmScore != null && filmScore == 0)", eq0.conditionExpression());

            for (BigDecimal badThreshold : List.of(new BigDecimal("9.99"), new BigDecimal("100.0"), new BigDecimal("-100.0"))) {
                assertEquals(PricingRuleException.Kind.INVALID_RULE, assertThrows(PricingRuleException.class,
                        () -> engine.compileVisual(1, singleLeafVisual(new PricingVisualRule.ConditionLeaf(
                                "filmScore", PricingConditionOperator.GE, badThreshold)))).kind());
            }
        }

        @Test
        void protectsAllNullableFieldsAgainstNullMatchingInNeNotInAndTextOperators() {
            List<PricingVisualRule.ConditionLeaf> nullableNegations = List.of(
                    new PricingVisualRule.ConditionLeaf("cityIsHot", PricingConditionOperator.NE, Boolean.TRUE),
                    new PricingVisualRule.ConditionLeaf("isPresell", PricingConditionOperator.NE, Boolean.FALSE),
                    new PricingVisualRule.ConditionLeaf("isWeekend", PricingConditionOperator.NE, Boolean.TRUE),
                    new PricingVisualRule.ConditionLeaf("regionName", PricingConditionOperator.NE, "朝阳区"),
                    new PricingVisualRule.ConditionLeaf("regionName", PricingConditionOperator.NOT_IN, List.of("朝阳区", "海淀区")),
                    new PricingVisualRule.ConditionLeaf("filmType", PricingConditionOperator.NOT_CONTAINS, "科幻"),
                    new PricingVisualRule.ConditionLeaf("versionType", PricingConditionOperator.NOT_CONTAINS, "IMAX"),
                    new PricingVisualRule.ConditionLeaf("hallName", PricingConditionOperator.NOT_IN, List.of("VIP厅")),
                    new PricingVisualRule.ConditionLeaf("filmScore", PricingConditionOperator.NE, new BigDecimal("8.5")),
                    new PricingVisualRule.ConditionLeaf("filmDuration", PricingConditionOperator.LT, 120L),
                    new PricingVisualRule.ConditionLeaf("dayOfWeek", PricingConditionOperator.NOT_IN, List.of(6L, 7L)),
                    new PricingVisualRule.ConditionLeaf("showHour", PricingConditionOperator.NE, 19L));
            PricingFactInput allNulls = movieFacts(Map.of());
            for (PricingVisualRule.ConditionLeaf leaf : nullableNegations) {
                var rule = engine.toPricingRule("NULL_GUARD", 1, 1, singleLeafVisual(leaf));
                assertTrue(rule.conditionExpression().startsWith("(" + leaf.field() + " != null && "),
                        () -> "缺少非空短路保护：" + rule.conditionExpression());
                var compiled = engine.compileDraft(List.of(rule));
                assertNull(compiled.evaluate(allNulls, ExplainMode.NONE).artifact().matchedRuleCode(),
                        () -> "未知值不应命中否定条件：" + leaf);
            }
        }

        @Test
        void integratesTextContainsIntoVisualGroupsAndMatches() {
            var visual = new PricingVisualRule(
                    PricingVisualRule.ConditionMode.CONDITIONS,
                    PricingVisualRule.LogicalJoin.OR,
                    List.of(
                            new PricingVisualRule.ConditionGroup(PricingVisualRule.LogicalJoin.AND, List.of(
                                    new PricingVisualRule.ConditionLeaf("filmType", PricingConditionOperator.CONTAINS, "科幻"),
                                    new PricingVisualRule.ConditionLeaf("versionType", PricingConditionOperator.NOT_CONTAINS, "IMAX"))),
                            new PricingVisualRule.ConditionGroup(PricingVisualRule.LogicalJoin.AND, List.of(
                                    new PricingVisualRule.ConditionLeaf("hallName", PricingConditionOperator.CONTAINS, "激光")))),
                    directFormula(), directFormula());
            PricingVisualExpressions exprs = engine.compileVisual(1, visual);
            assertEquals("(((filmType != null && containsText(filmType, \"科幻\")) "
                            + "&& (versionType != null && !containsText(versionType, \"IMAX\"))) "
                            + "|| (hallName != null && containsText(hallName, \"激光\")))",
                    exprs.conditionExpression());
            var compiled = engine.compileDraft(List.of(engine.toPricingRule("TEXT_VIS", 1, 1, visual)));
            assertEquals("TEXT_VIS", compiled.evaluate(movieFacts(
                    Map.of("filmType", "科幻/动作/剧情", "versionType", "国语2D")), ExplainMode.NONE).artifact().matchedRuleCode());
            assertNull(compiled.evaluate(movieFacts(
                    Map.of("filmType", "科幻/动作/剧情", "versionType", "英语IMAX 3D")), ExplainMode.NONE).artifact().matchedRuleCode());
            assertEquals("TEXT_VIS", compiled.evaluate(movieFacts(
                    Map.of("hallName", "1号激光厅")), ExplainMode.NONE).artifact().matchedRuleCode());
        }

        @Test
        void compiles50OptionBalancedTreeAndRejects51OptionsOrDuplicates() {
            List<String> fiftyCities = IntStream.rangeClosed(1, 50)
                    .mapToObj(i -> String.format("11%04d", i)).toList();
            var compiled50 = engine.compileDraft(List.of(engine.toPricingRule("IN50", 1, 1, singleLeafVisual(
                    new PricingVisualRule.ConditionLeaf("cityCode", PricingConditionOperator.IN, fiftyCities)))));
            assertEquals("IN50", compiled50.evaluate(movieFacts(Map.of("cityCode", "110001")), ExplainMode.NONE)
                    .artifact().matchedRuleCode());
            assertEquals("IN50", compiled50.evaluate(movieFacts(Map.of("cityCode", "110025")), ExplainMode.NONE)
                    .artifact().matchedRuleCode());
            assertEquals("IN50", compiled50.evaluate(movieFacts(Map.of("cityCode", "110050")), ExplainMode.NONE)
                    .artifact().matchedRuleCode());
            assertNull(compiled50.evaluate(movieFacts(Map.of("cityCode", "110051")), ExplainMode.NONE)
                    .artifact().matchedRuleCode());

            // 保持输入顺序
            var ordered = engine.compileVisual(1, singleLeafVisual(
                    new PricingVisualRule.ConditionLeaf("cityCode", PricingConditionOperator.IN,
                            List.of("310100", "110100", "440100"))));
            assertEquals("(cityCode == \"310100\" || (cityCode == \"110100\" || cityCode == \"440100\"))",
                    ordered.conditionExpression());

            List<String> fiftyOneCities = IntStream.rangeClosed(1, 51)
                    .mapToObj(i -> String.format("11%04d", i)).toList();
            assertEquals(PricingRuleException.Kind.INVALID_RULE, assertThrows(PricingRuleException.class,
                    () -> engine.compileVisual(1, singleLeafVisual(
                            new PricingVisualRule.ConditionLeaf("cityCode", PricingConditionOperator.IN, fiftyOneCities))))
                    .kind());
            assertEquals(PricingRuleException.Kind.INVALID_RULE, assertThrows(PricingRuleException.class,
                    () -> engine.compileVisual(1, singleLeafVisual(
                            new PricingVisualRule.ConditionLeaf("cityCode", PricingConditionOperator.IN, List.of())))).kind());

            // 重复项（含小数数值相等 8.5 与 8.50、7 与 7.0）直接拒绝
            for (List<?> dup : List.of(
                    List.of("110100", "110100"),
                    List.of(1L, 1L),
                    List.of(new BigDecimal("8.5"), new BigDecimal("8.50")),
                    List.of(new BigDecimal("7"), new BigDecimal("7.0")))) {
                String field = dup.getFirst() instanceof String ? "cityCode"
                        : dup.getFirst() instanceof Long ? "quantity" : "filmScore";
                assertEquals(PricingRuleException.Kind.INVALID_RULE, assertThrows(PricingRuleException.class,
                        () -> engine.compileVisual(1, singleLeafVisual(
                                new PricingVisualRule.ConditionLeaf(field, PricingConditionOperator.IN, dup)))).kind());
            }
        }

        @Test
        void rejectsInvalidVisualStructuresOperatorsAndFormulas() {
            var leaf = new PricingVisualRule.ConditionLeaf("cityCode", PricingConditionOperator.EQ, "110100");
            var oneGroup = new PricingVisualRule.ConditionGroup(PricingVisualRule.LogicalJoin.AND, List.of(leaf));

            // visualSchemaVersion 错误
            for (Integer badVer : new Integer[]{null, 0, 2}) {
                assertThrows(PricingRuleException.class, () -> engine.compileVisual(badVer,
                        new PricingVisualRule(PricingVisualRule.ConditionMode.ALWAYS_TRUE,
                                PricingVisualRule.LogicalJoin.AND, List.of(), directFormula(), directFormula())));
            }
            // ALWAYS_TRUE 必须 groupJoin=AND 且 groups=[]
            assertThrows(PricingRuleException.class, () -> engine.compileVisual(1,
                    new PricingVisualRule(PricingVisualRule.ConditionMode.ALWAYS_TRUE,
                            PricingVisualRule.LogicalJoin.OR, List.of(), directFormula(), directFormula())));
            assertThrows(PricingRuleException.class, () -> engine.compileVisual(1,
                    new PricingVisualRule(PricingVisualRule.ConditionMode.ALWAYS_TRUE,
                            PricingVisualRule.LogicalJoin.AND, List.of(oneGroup), directFormula(), directFormula())));

            // ALWAYS_TRUE 编译后若非最后一条优先级，仍被引擎拒绝
            var alwaysTrueRule = engine.toPricingRule("ALL", 1, 1,
                    new PricingVisualRule(PricingVisualRule.ConditionMode.ALWAYS_TRUE,
                            PricingVisualRule.LogicalJoin.AND, List.of(), directFormula(), directFormula()));
            var secondRule = engine.toPricingRule("BJ", 2, 1, singleLeafVisual(leaf));
            assertThrows(PricingRuleException.class, () -> engine.compileDraft(List.of(alwaysTrueRule, secondRule)));

            // 组数 0 / 9、每组条件数 0 / 9
            assertThrows(PricingRuleException.class, () -> engine.compileVisual(1,
                    new PricingVisualRule(PricingVisualRule.ConditionMode.CONDITIONS,
                            PricingVisualRule.LogicalJoin.AND, List.of(), directFormula(), directFormula())));
            assertThrows(PricingRuleException.class, () -> engine.compileVisual(1,
                    new PricingVisualRule(PricingVisualRule.ConditionMode.CONDITIONS,
                            PricingVisualRule.LogicalJoin.AND, Collections.nCopies(9, oneGroup), directFormula(), directFormula())));
            assertThrows(PricingRuleException.class, () -> engine.compileVisual(1,
                    new PricingVisualRule(PricingVisualRule.ConditionMode.CONDITIONS,
                            PricingVisualRule.LogicalJoin.AND,
                            List.of(new PricingVisualRule.ConditionGroup(PricingVisualRule.LogicalJoin.AND, List.of())),
                            directFormula(), directFormula())));
            assertThrows(PricingRuleException.class, () -> engine.compileVisual(1,
                    new PricingVisualRule(PricingVisualRule.ConditionMode.CONDITIONS,
                            PricingVisualRule.LogicalJoin.AND,
                            List.of(new PricingVisualRule.ConditionGroup(PricingVisualRule.LogicalJoin.AND,
                                    Collections.nCopies(9, leaf))),
                            directFormula(), directFormula())));

            // 非法字段、越权运算符、公式参数非法
            for (var badLeaf : List.of(
                    new PricingVisualRule.ConditionLeaf("marketPrice", PricingConditionOperator.GT, new BigDecimal("10")),
                    new PricingVisualRule.ConditionLeaf("supplyPrice", PricingConditionOperator.EQ, new BigDecimal("10")),
                    new PricingVisualRule.ConditionLeaf("unknown", PricingConditionOperator.EQ, "1"),
                    new PricingVisualRule.ConditionLeaf("cityIsHot", PricingConditionOperator.GT, Boolean.TRUE),
                    new PricingVisualRule.ConditionLeaf("cityCode", PricingConditionOperator.CONTAINS, "11"),
                    new PricingVisualRule.ConditionLeaf("dayOfWeek", PricingConditionOperator.EQ, 9L),
                    new PricingVisualRule.ConditionLeaf("cityCode", PricingConditionOperator.EQ, ""))) {
                assertThrows(PricingRuleException.class, () -> engine.compileVisual(1, singleLeafVisual(badLeaf)));
            }

            for (var badFormula : List.of(
                    new PricingVisualRule.PriceFormula(PricingVisualRule.FormulaMode.DIRECT_MARKET_PRICE,
                            PricingVisualRule.PriceBase.MARKET_PRICE, null, null, null),
                    PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.MARKET_PRICE,
                            BigDecimal.ZERO, PricingVisualRule.FormulaOperator.ADD, BigDecimal.ZERO),
                    PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.MARKET_PRICE,
                            new BigDecimal("0.85123"), PricingVisualRule.FormulaOperator.ADD, BigDecimal.ZERO),
                    PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.MARKET_PRICE,
                            new BigDecimal("1000000.0001"), PricingVisualRule.FormulaOperator.ADD, BigDecimal.ZERO),
                    PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.MARKET_PRICE,
                            new BigDecimal("1000001"), PricingVisualRule.FormulaOperator.ADD, BigDecimal.ZERO),
                    PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.MARKET_PRICE,
                            BigDecimal.ONE, PricingVisualRule.FormulaOperator.ADD, new BigDecimal("-0.01")),
                    PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.MARKET_PRICE,
                            BigDecimal.ONE, PricingVisualRule.FormulaOperator.ADD, new BigDecimal("1.001")),
                    PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.MARKET_PRICE,
                            BigDecimal.ONE, PricingVisualRule.FormulaOperator.ADD, new BigDecimal("1000000000.01")),
                    PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.MARKET_PRICE,
                            BigDecimal.ONE, PricingVisualRule.FormulaOperator.ADD, new BigDecimal("140737488355328.01")))) {
                assertThrows(PricingRuleException.class, () -> engine.compileVisual(1,
                        new PricingVisualRule(PricingVisualRule.ConditionMode.ALWAYS_TRUE,
                                PricingVisualRule.LogicalJoin.AND, List.of(), badFormula, directFormula())));
            }

            // 正指数超大 BigDecimal 必须在调用 toPlainString() 展开分配大数组之前被上界与长度预算拦截
            for (BigDecimal hugeExponent : List.of(new BigDecimal("1E+100000000"), new BigDecimal("1E+2000000000"))) {
                assertEquals(PricingRuleException.Kind.INVALID_RULE, assertThrows(PricingRuleException.class,
                        () -> engine.compileVisual(1, new PricingVisualRule(PricingVisualRule.ConditionMode.ALWAYS_TRUE,
                                PricingVisualRule.LogicalJoin.AND, List.of(),
                                PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.MARKET_PRICE,
                                        hugeExponent, PricingVisualRule.FormulaOperator.ADD, BigDecimal.ZERO),
                                directFormula()))).kind());
                assertEquals(PricingRuleException.Kind.INVALID_RULE, assertThrows(PricingRuleException.class,
                        () -> engine.compileVisual(1, new PricingVisualRule(PricingVisualRule.ConditionMode.ALWAYS_TRUE,
                                PricingVisualRule.LogicalJoin.AND, List.of(),
                                PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.MARKET_PRICE,
                                        BigDecimal.ONE, PricingVisualRule.FormulaOperator.ADD, hugeExponent),
                                directFormula()))).kind());
            }

            // 紧缩长度预算时，展开前长度估算应直接拒绝超出预算的合法十进制数字
            var tinyLengthEngine = new PricingRuleEngine(PricingScene.MOVIE, new PricingEngineLimits(5000, 10, 32, 100, 2));
            assertEquals(PricingRuleException.Kind.INVALID_RULE, assertThrows(PricingRuleException.class,
                    () -> tinyLengthEngine.compileVisual(1, new PricingVisualRule(PricingVisualRule.ConditionMode.ALWAYS_TRUE,
                            PricingVisualRule.LogicalJoin.AND, List.of(),
                            PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.MARKET_PRICE,
                                    BigDecimal.ONE, PricingVisualRule.FormulaOperator.ADD, new BigDecimal("1E+9")),
                            directFormula()))).kind());

            // 最大无损边界值可正常编译并通过 QLExpress 4.1.4 预编译
            PricingVisualExpressions maxBoundary = engine.compileVisual(1, new PricingVisualRule(
                    PricingVisualRule.ConditionMode.ALWAYS_TRUE, PricingVisualRule.LogicalJoin.AND, List.of(),
                    PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.MARKET_PRICE,
                            new BigDecimal("999999.9999"), PricingVisualRule.FormulaOperator.ADD, new BigDecimal("999999999.99")),
                    PricingVisualRule.PriceFormula.formula(PricingVisualRule.PriceBase.SUPPLY_PRICE,
                            PricingVisualRuleCompiler.MAX_FACTOR, PricingVisualRule.FormulaOperator.SUBTRACT,
                            PricingVisualRuleCompiler.MAX_OPERAND)));
            assertEquals("marketPrice * 999999.9999 + 999999999.99", maxBoundary.distributionPriceExpression());
            assertEquals("supplyPrice * 1000000 - 1000000000", maxBoundary.salesPriceExpression());
        }
    }

    /** 实测 QLExpress 4.1.4 对转义字符串、强类型/null 比较以及长度与 AST 深度上限的真实行为。 */
    @Nested
    class QLExpress4BehaviorTests {

        @Test
        void executesEscapedStringsInQLExpress414AcrossEqInAndContains() {
            List<String> specialStrings = List.of(
                    "\"IMAX\"",
                    "A\\B",
                    "\\\"quoted\\\"",
                    "trailing\\",
                    "O'Brien",
                    "${quantity}",
                    "line1\\nline2",
                    " \"IMAX\"\\激光🎬 ");
            for (String sample : specialStrings) {
                var eqRule = engine.toPricingRule("ESC_EQ", 1, 1, singleLeafVisual(
                        new PricingVisualRule.ConditionLeaf("hallName", PricingConditionOperator.EQ, sample)));
                var inRule = engine.toPricingRule("ESC_IN", 2, 1, singleLeafVisual(
                        new PricingVisualRule.ConditionLeaf("hallName", PricingConditionOperator.IN, List.of("OTHER", sample))));
                var containsRule = engine.toPricingRule("ESC_TXT", 3, 1, singleLeafVisual(
                        new PricingVisualRule.ConditionLeaf("hallName", PricingConditionOperator.CONTAINS, sample)));

                for (PricingRule candidate : List.of(eqRule, inRule, containsRule)) {
                    var compiled = engine.compileDraft(List.of(candidate));
                    assertEquals(candidate.ruleCode(), compiled.evaluate(movieFacts(Map.of("hallName", sample)),
                            ExplainMode.NONE).artifact().matchedRuleCode(), () -> "转义字符串未命中：" + sample);
                    assertNull(compiled.evaluate(movieFacts(Map.of("hallName", "不匹配厅")),
                            ExplainMode.NONE).artifact().matchedRuleCode());
                }
            }
        }

        /** 对 §7.2 的冲突制式事实，分别验证可视化保护与运营手写的空值判断。 */
        @Test
        void evaluatesVisualAndHandwrittenRulesForUnknownVersionType() {
            // 两个 RPC 的共同输入契约是显式 null，真实场次归并由 T09 联调。
            var facts = movieFacts(Collections.singletonMap("versionType", null));
            var visual = engine.toPricingRule("VISUAL_NE", 1, 1, singleLeafVisual(
                    new PricingVisualRule.ConditionLeaf("versionType", PricingConditionOperator.NE, "IMAX")));
            // 逐条独立试算，防止前一条命中使后面的条件跳过求值。
            assertNull(engine.compileDraft(List.of(visual)).evaluate(facts, ExplainMode.NONE).artifact().matchedRuleCode());
            for (String condition : List.of("versionType == null", "versionType != \"IMAX\"")) {
                var compiled = engine.compileDraft(List.of(rule(condition, "marketPrice")));
                assertEquals("RULE", compiled.evaluate(facts, ExplainMode.NONE).artifact().matchedRuleCode(), condition);
            }
            var guarded = engine.compileDraft(List.of(rule("versionType != null && versionType != \"IMAX\"", "marketPrice")));
            assertNull(guarded.evaluate(facts, ExplainMode.NONE).artifact().matchedRuleCode());
        }

        @Test
        void verifiesBooleanBigDecimalLongAndNullComparisonSemanticsInQLExpress414() {
            // 超 32 位 Long 比较
            var bigLong = engine.compileDraft(List.of(engine.toPricingRule("BIG_LONG", 1, 1, singleLeafVisual(
                    new PricingVisualRule.ConditionLeaf("quantity", PricingConditionOperator.EQ, 3_000_000_000L)))));
            assertEquals("BIG_LONG", bigLong.evaluate(movieFacts(Map.of("quantity", 3_000_000_000L)),
                    ExplainMode.NONE).artifact().matchedRuleCode());

            // BigDecimal 精确比较（8.5 == 8.50、7 == 7.0）
            var decimalEq = engine.compileDraft(List.of(engine.toPricingRule("DEC_EQ", 1, 1, singleLeafVisual(
                    new PricingVisualRule.ConditionLeaf("filmScore", PricingConditionOperator.EQ, new BigDecimal("8.50"))))));
            assertEquals("DEC_EQ", decimalEq.evaluate(movieFacts(Map.of("filmScore", new BigDecimal("8.5"))),
                    ExplainMode.NONE).artifact().matchedRuleCode());

            // 手写未判空 filmScore < 7 在 QLExpress 4.1.4 遇 null 明确以 EXECUTION_FAILED 终止；
            // 手写未判空 cityIsHot != false 遇 null 返回 true（故 VISUAL 必须自动加非空保护）。
            var unguardedLt = engine.compileDraft(List.of(rule("filmScore < 7", "1")));
            assertEquals(PricingRuleException.Kind.EXECUTION_FAILED, assertThrows(PricingRuleException.class,
                    () -> unguardedLt.evaluate(movieFacts(Map.of()), ExplainMode.NONE)).kind());
            var unguardedNe = engine.compileDraft(List.of(rule("cityIsHot != false", "1")));
            assertEquals("RULE", unguardedNe.evaluate(movieFacts(Map.of()), ExplainMode.NONE)
                    .artifact().matchedRuleCode());
            var guardedNe = engine.compileDraft(List.of(engine.toPricingRule("VIS_NE", 1, 1, singleLeafVisual(
                    new PricingVisualRule.ConditionLeaf("cityIsHot", PricingConditionOperator.NE, Boolean.FALSE)))));
            assertNull(guardedNe.evaluate(movieFacts(Map.of()), ExplainMode.NONE).artifact().matchedRuleCode());
        }

        @Test
        void enforcesMaxLengthAndRealAstDepthOnWorstCaseVisualRule() {
            // 默认 4096 字符、32 层深度可容纳 8 组 × 8 条件中的 50 项平衡树多选
            List<String> fiftyCities = IntStream.rangeClosed(1, 50)
                    .mapToObj(i -> String.format("11%04d", i)).toList();
            List<PricingVisualRule.ConditionLeaf> eightLeaves = List.of(
                    new PricingVisualRule.ConditionLeaf("cityCode", PricingConditionOperator.IN, fiftyCities),
                    new PricingVisualRule.ConditionLeaf("quantity", PricingConditionOperator.GE, 1L),
                    new PricingVisualRule.ConditionLeaf("cityIsHot", PricingConditionOperator.EQ, Boolean.TRUE),
                    new PricingVisualRule.ConditionLeaf("isPresell", PricingConditionOperator.EQ, Boolean.FALSE),
                    new PricingVisualRule.ConditionLeaf("filmScore", PricingConditionOperator.GE, new BigDecimal("7.0")),
                    new PricingVisualRule.ConditionLeaf("filmDuration", PricingConditionOperator.GE, 60L),
                    new PricingVisualRule.ConditionLeaf("dayOfWeek", PricingConditionOperator.GE, 1L),
                    new PricingVisualRule.ConditionLeaf("showHour", PricingConditionOperator.LE, 23L));
            List<PricingVisualRule.ConditionGroup> eightGroups = Collections.nCopies(8,
                    new PricingVisualRule.ConditionGroup(PricingVisualRule.LogicalJoin.AND, eightLeaves));
            // 但 8 组全部包含 50 项 IN 会超过 4096 字符；验证超长被明确拒绝
            var oversizedVisual = new PricingVisualRule(PricingVisualRule.ConditionMode.CONDITIONS,
                    PricingVisualRule.LogicalJoin.AND, eightGroups, directFormula(), directFormula());
            assertEquals(PricingRuleException.Kind.INVALID_RULE,
                    assertThrows(PricingRuleException.class, () -> engine.compileVisual(1, oversizedVisual)).kind());

            // 单组包含 50 项可空 NOT_IN + 7 个其他条件，完整 8 组（其余 7 组各 8 个单值条件）在 4096 字符与 32 层深度内通过真实 QL 编译
            List<PricingVisualRule.ConditionGroup> realisticMaxGroups = new ArrayList<>();
            realisticMaxGroups.add(new PricingVisualRule.ConditionGroup(PricingVisualRule.LogicalJoin.AND, List.of(
                    new PricingVisualRule.ConditionLeaf("regionName", PricingConditionOperator.NOT_IN, fiftyCities),
                    new PricingVisualRule.ConditionLeaf("quantity", PricingConditionOperator.GE, 1L),
                    new PricingVisualRule.ConditionLeaf("cityIsHot", PricingConditionOperator.EQ, Boolean.TRUE),
                    new PricingVisualRule.ConditionLeaf("isPresell", PricingConditionOperator.EQ, Boolean.FALSE),
                    new PricingVisualRule.ConditionLeaf("filmScore", PricingConditionOperator.GE, new BigDecimal("7.0")),
                    new PricingVisualRule.ConditionLeaf("filmDuration", PricingConditionOperator.GE, 60L),
                    new PricingVisualRule.ConditionLeaf("dayOfWeek", PricingConditionOperator.GE, 1L),
                    new PricingVisualRule.ConditionLeaf("showHour", PricingConditionOperator.LE, 23L))));
            var normalGroup = new PricingVisualRule.ConditionGroup(PricingVisualRule.LogicalJoin.AND,
                    Collections.nCopies(8, new PricingVisualRule.ConditionLeaf("quantity", PricingConditionOperator.GE, 1L)));
            realisticMaxGroups.addAll(Collections.nCopies(7, normalGroup));
            PricingVisualExpressions compiledMax = engine.compileVisual(1, new PricingVisualRule(
                    PricingVisualRule.ConditionMode.CONDITIONS, PricingVisualRule.LogicalJoin.AND,
                    realisticMaxGroups, directFormula(), directFormula()));
            assertTrue(compiledMax.conditionExpression().length() <= 4096);

            // 收紧长度预算拒绝超长表达式
            var tightLengthEngine = new PricingRuleEngine(PricingScene.MOVIE, new PricingEngineLimits(5000, 128, 32, 100, 2));
            assertEquals(PricingRuleException.Kind.INVALID_RULE, assertThrows(PricingRuleException.class,
                    () -> tightLengthEngine.compileVisual(1, singleLeafVisual(
                            new PricingVisualRule.ConditionLeaf("cityCode", PricingConditionOperator.IN, fiftyCities))))
                    .kind());

            // 收紧 AST 深度预算（<= 8）在 QLExpress AST 解析阶段拒绝 50 项平衡树
            var tightDepthEngine = new PricingRuleEngine(PricingScene.MOVIE, new PricingEngineLimits(5000, 4096, 8, 100, 2));
            assertEquals(PricingRuleException.Kind.INVALID_RULE, assertThrows(PricingRuleException.class,
                    () -> tightDepthEngine.compileVisual(1, singleLeafVisual(
                            new PricingVisualRule.ConditionLeaf("regionName", PricingConditionOperator.NOT_IN, fiftyCities))))
                    .kind());
        }
    }
}
