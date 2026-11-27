package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 用真实 QLExpress 验证文本包含的业务语义和 AST 权限，覆盖草稿与发布两个入口。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#movie-pricing-text-contains。
 */
class PricingTextConditionTest {
    /** 功能验证使用宽超时预算，正式运行继续使用配置中的默认值。 */
    private final PricingRuleEngine engine = new PricingRuleEngine(PricingScene.MOVIE,
            new PricingEngineLimits(5000, 4096, 32, 100, 2));
    private final PricingSceneSchema schema = PricingSceneSchema.forScene(PricingScene.MOVIE);

    /** 复用五字段旧输入，再按用例补可空原串；冻结器负责默认未知值。 */
    private static PricingFactInput facts(String field, Object value) {
        Map<String, Object> values = new HashMap<>(Map.of("cityCode", "110100", "cinemaCode", "0101",
                "filmCode", "F01", "platformSkuCode", "FAST", "quantity", 3L));
        values.put(field, value);
        return new PricingFactInput(PricingScene.MOVIE, values, List.of(
                new PricingFactInput.Zone("0", 2, new BigDecimal("60"), new BigDecimal("45"), "LX"),
                new PricingFactInput.Zone("1", 1, new BigDecimal("80"), new BigDecimal("60"), "LX")));
    }

    /** 单价由命中的同一条规则计算，供各个正反包含条件复用。 */
    private static PricingRule rule(String condition) {
        return new PricingRule("TEXT", 10, condition, "marketPrice * 0.85 + 2",
                "marketPrice * 0.9 + 3", Map.of());
    }

    /** 拼接标签和制式、影厅原串都能命中单个关键词，避免枚举排列组合。 */
    @ParameterizedTest
    @CsvSource({"filmType,科幻/动作/剧情,科幻", "versionType,英语IMAX 3D,IMAX",
            "hallName,1号IMAX激光巨幕厅,IMAX", "hallName,激光.*巨幕厅,.*"})
    void matchesRawTextWithSameRuleAcrossZones(String field, String source, String keyword) {
        String expression = PricingTextOperator.CONTAINS.compileCondition(schema, field, keyword);
        var compiled = engine.compilePublished(11, List.of(rule(expression)));
        var result = compiled.evaluate(facts(field, source), ExplainMode.TRACE);
        assertEquals("TEXT", result.artifact().matchedRuleCode());
        assertEquals(1, result.explanation().ruleTraces().size());
        assertEquals(new BigDecimal("53.00"), result.artifact().zones().getFirst().rawDistributionPriceYuan());
        assertEquals(new BigDecimal("75.0"), result.artifact().zones().getLast().rawSalesPriceYuan());
    }

    /** 未知值在包含和不包含两种可视化叶子中均不命中，空值保护不能被否定吃掉。 */
    @ParameterizedTest
    @ValueSource(strings = {"filmType", "versionType", "hallName"})
    void nullNeverMatchesEitherVisualOperator(String field) {
        for (PricingTextOperator operator : PricingTextOperator.values()) {
            String condition = operator.compileCondition(schema, field, "IMAX");
            var compiled = engine.compileDraft(List.of(rule(condition)));
            assertNull(compiled.evaluate(facts(field, null), ExplainMode.NONE).artifact().matchedRuleCode());
        }
    }

    /** 不包含原串、普通子串和大小写语义一致，手写函数对 null 也安全。 */
    @Test
    void preservesCaseAndPunctuationWithoutRegex() {
        var notContains = engine.compileDraft(List.of(rule(
                PricingTextOperator.NOT_CONTAINS.compileCondition(schema, "versionType", "IMAX"))));
        assertEquals("TEXT", notContains.evaluate(facts("versionType", "国语2D"), ExplainMode.NONE)
                .artifact().matchedRuleCode());
        assertNull(notContains.evaluate(facts("versionType", "英语IMAX 3D"), ExplainMode.NONE)
                .artifact().matchedRuleCode());
        assertEquals("TEXT", notContains.evaluate(facts("versionType", "英语imax 3D"), ExplainMode.NONE)
                .artifact().matchedRuleCode());
        var raw = engine.compileDraft(List.of(rule("containsText(hallName, '.*')")));
        assertNull(raw.evaluate(facts("hallName", "1号IMAX厅"), ExplainMode.NONE).artifact().matchedRuleCode());
        assertNull(raw.evaluate(facts("hallName", null), ExplainMode.NONE).artifact().matchedRuleCode());
    }

    /** 字面量转义必须经真实解析和执行验证，字符串内容不能变为表达式语法。 */
    @Test
    void preservesQuotesBackslashesWhitespaceAndSupplementaryCharacters() {
        String keyword = " \"IMAX\"\\激光🎬 ";
        String condition = PricingTextOperator.CONTAINS.compileCondition(schema, "hallName", keyword);
        var compiled = engine.compileDraft(List.of(rule(condition)));
        assertEquals("TEXT", compiled.evaluate(facts("hallName", "1号" + keyword + "巨幕厅"), ExplainMode.NONE)
                .artifact().matchedRuleCode());
    }

    /** 价格与编码、参数、复合表达式均不能借 containsText 绕过字段白名单。 */
    @ParameterizedTest
    @ValueSource(strings = {
            "containsText(cityCode, '11')", "containsText(cinemaCode, '01')",
            "containsText(filmCode, 'F')", "containsText(platformSkuCode, 'FAST')",
            "containsText(quantity, '3')", "containsText(marketPrice, '60')",
            "containsText(supplyPrice, '45')", "containsText(cfgText, 'IMAX')",
            "containsText('英语IMAX', 'IMAX')", "containsText(null, 'IMAX')",
            "containsText(filmType + '', '科幻')",
            "containsText(true ? filmType : hallName, 'IMAX')",
            "containsText((hallName), 'IMAX')", "containsText(hallName, filmType)",
            "containsText(hallName, cfgText)", "containsText(hallName, 'IM' + 'AX')",
            "containsText(hallName, null)", "containsText(hallName, true)",
            "containsText(hallName, 1)", "containsText(hallName, '')",
            "containsText(hallName, \" \")", "containsText(hallName, '\\t')",
            "containsText(hallName)", "containsText(hallName, 'IMAX', '3D')",
            "hallName.contains('IMAX')", "matches(hallName, '.*')",
            "false && containsText(filmCode, 'F')"
    })
    void rejectsInvalidTextCallsInDraftAndPublishedPaths(String expression) {
        var invalid = new PricingRule("TEXT", 10, expression, "1", "1", Map.of("cfgText", "IMAX"));
        assertEquals(PricingRuleException.Kind.INVALID_RULE,
                assertThrows(PricingRuleException.class, () -> engine.compileDraft(List.of(invalid))).kind());
        assertEquals(PricingRuleException.Kind.INVALID_RULE,
                assertThrows(PricingRuleException.class, () -> engine.compilePublished(12, List.of(invalid))).kind());
    }

    /** 单价内可按原串选公式，其他 source 仍被同一套 AST 拒绝。 */
    @Test
    void enforcesSameFieldScopeInsidePriceExpressions() {
        var conditional = new PricingRule("TEXT", 10, "true",
                "containsText(hallName, 'IMAX') ? marketPrice : supplyPrice", "marketPrice", Map.of());
        var compiled = engine.compileDraft(List.of(conditional));
        assertEquals(0, new BigDecimal("60").compareTo(compiled.evaluate(facts("hallName", "1号IMAX厅"),
                ExplainMode.NONE).artifact().zones().getFirst().rawDistributionPriceYuan()));
        var invalid = new PricingRule("TEXT", 10, "true",
                "containsText(marketPrice, '60') ? 1 : 2", "marketPrice", Map.of());
        assertThrows(PricingRuleException.class, () -> engine.compileDraft(List.of(invalid)));
    }

    /** 旧五字段输入可省略三个新字段，补齐后不可变，错类型和未知键仍会失败。 */
    @Test
    void exposesOnlyThreeSearchableFieldsAndRetainsOldFactInputs() {
        assertEquals(Set.of("filmType", "versionType", "hallName"), schema.textConditionVariableNames());
        Map<String, Object> old = Map.of("cityCode", "110100", "cinemaCode", "0101",
                "filmCode", "F01", "platformSkuCode", "FAST", "quantity", 1L);
        var completed = new PricingFactInput(PricingScene.MOVIE, old, List.of());
        assertTrue(completed.conditionFacts().containsKey("filmType"));
        assertNull(completed.conditionFacts().get("filmType"));
        assertThrows(UnsupportedOperationException.class, () -> completed.conditionFacts().put("filmType", "科幻"));
        assertThrows(IllegalArgumentException.class, () -> facts("hallName", 1L));
        assertThrows(IllegalArgumentException.class, () -> facts("unknownField", "IMAX"));
        var missing = new HashMap<>(old);
        missing.remove("cityCode");
        assertThrows(IllegalArgumentException.class, () -> new PricingFactInput(PricingScene.MOVIE, missing, List.of()));
        assertThrows(PricingRuleException.class,
                () -> PricingTextOperator.CONTAINS.compileCondition(schema, "cityCode", "11"));
        assertThrows(PricingRuleException.class,
                () -> PricingTextOperator.CONTAINS.compileCondition(schema, "hallName", " \t"));
    }

    /** 同一已发布 Runner 在并发线程与前后请求之间不会串联原串或关键词。 */
    @Test
    void sharedRunnerKeepsTextFactsIsolated() {
        var compiled = engine.compilePublished(13, List.of(rule(
                PricingTextOperator.CONTAINS.compileCondition(schema, "filmType", "科幻"))));
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(4)) {
            var tasks = java.util.stream.IntStream.range(0, 24)
                    .<java.util.concurrent.Callable<Boolean>>mapToObj(index -> () -> {
                        boolean expected = index % 2 == 0;
                        var result = compiled.evaluate(facts("filmType", expected ? "科幻/剧情" : "喜剧"),
                                ExplainMode.NONE);
                        return expected == ("TEXT".equals(result.artifact().matchedRuleCode()));
                    }).toList();
            for (var result : workers.invokeAll(tasks)) {
                assertTrue(result.get());
            }
        } catch (Exception failure) {
            throw new AssertionError("文本查找并发验证失败", failure);
        }
    }
}
