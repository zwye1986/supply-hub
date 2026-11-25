package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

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
}
