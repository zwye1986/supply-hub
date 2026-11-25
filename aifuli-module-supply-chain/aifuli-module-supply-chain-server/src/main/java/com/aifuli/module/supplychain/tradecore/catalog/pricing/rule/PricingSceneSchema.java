package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 代码注册的场景变量表。编译和事实装载共同使用这份不可变规格，防止白名单漂移。
 * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md §3.1、§3.3。
 */
public final class PricingSceneSchema {
    /** 四个公共标量由各场景复用；金额单位统一为人民币元。 */
    public static final String MARKET_PRICE = "marketPrice";
    public static final String SUPPLY_PRICE = "supplyPrice";
    public static final String QUANTITY = "quantity";
    public static final String PLATFORM_SKU_CODE = "platformSkuCode";

    private static final List<PricingVariableSpec> COMMON = List.of(
            code(PLATFORM_SKU_CODE, "服务 SKU 编码"),
            new PricingVariableSpec(QUANTITY, Long.class, PricingVariableScope.CONDITION_AND_PRICE, false, "份", "整单数量"),
            new PricingVariableSpec(MARKET_PRICE, BigDecimal.class, PricingVariableScope.PRICE_ONLY, false, "元", "市场价"),
            new PricingVariableSpec(SUPPLY_PRICE, BigDecimal.class, PricingVariableScope.PRICE_ONLY, true, "元", "含税供应成本"));

    /** 当前仅电影变量有已定稿的规格。 */
    private static final Map<PricingScene, PricingSceneSchema> REGISTERED =
            Map.of(PricingScene.MOVIE, MoviePricingSceneSchema.create());

    private final Map<String, PricingVariableSpec> variables;
    private final Set<String> conditionNames;
    /** 由注册元数据派生，AST 与可视化叶子编译共享同一权限集合。 */
    private final Set<String> textConditionNames;

    /** 公共变量和场景专属变量在注册时合并并检查重名。 */
    PricingSceneSchema(List<PricingVariableSpec> sceneVariables) {
        Map<String, PricingVariableSpec> specs = new LinkedHashMap<>();
        for (PricingVariableSpec spec : COMMON) {
            specs.put(spec.name(), spec);
        }
        for (PricingVariableSpec spec : sceneVariables) {
            if (spec.name().startsWith("cfg") || specs.putIfAbsent(spec.name(), spec) != null) {
                throw new IllegalArgumentException("场景变量命名冲突：" + spec.name());
            }
        }
        variables = Map.copyOf(specs);
        conditionNames = variables.values().stream()
                .filter(spec -> spec.scope() == PricingVariableScope.CONDITION_AND_PRICE)
                .map(PricingVariableSpec::name).collect(Collectors.toUnmodifiableSet());
        textConditionNames = variables.values().stream().filter(PricingVariableSpec::textSearchable)
                .map(PricingVariableSpec::name).collect(Collectors.toUnmodifiableSet());
    }

    /** 建立场次与价格公式共用的非空编码规格。 */
    static PricingVariableSpec code(String name, String description) {
        return new PricingVariableSpec(name, String.class, PricingVariableScope.CONDITION_AND_PRICE, false, "", description);
    }

    /** 查找静态注册项，预留场景不能误用电影的变量表。 */
    public static PricingSceneSchema forScene(PricingScene scene) {
        PricingSceneSchema schema = REGISTERED.get(scene);
        if (schema == null) {
            throw new IllegalArgumentException("定价场景尚未注册：" + scene);
        }
        return schema;
    }

    /** 条件表达式只能访问这些变量及本条参数。 */
    public Set<String> conditionVariableNames() {
        return conditionNames;
    }

    /** 目录据此为三个原串字段开放 CONTAINS / NOT_CONTAINS，其余字段返回无权限。 */
    public Set<String> textConditionVariableNames() {
        return textConditionNames;
    }

    /** 旧输入可以省略新增可空字段，冻结前补 null，显式未知与缺省的求值语义一致。 */
    Map<String, Object> completeConditionFacts(Map<String, Object> facts) {
        validateConditionFacts(facts);
        Map<String, Object> completed = new LinkedHashMap<>(facts);
        for (String name : conditionNames) {
            completed.putIfAbsent(name, null);
        }
        return completed;
    }

    /** 价格表达式可以访问当前场景全部事实变量。 */
    public Set<String> priceVariableNames() {
        return variables.keySet();
    }

    /** 校验场次事实，拒绝未知键、必填缺失和错型；可空字段允许缺省。 */
    public void validateConditionFacts(Map<String, Object> facts) {
        validateFacts(facts, conditionNames);
    }

    /** 校验合并场次与当前分区后的全量事实；未知成本显式传 null。 */
    public void validatePriceFacts(Map<String, Object> facts) {
        validateFacts(facts, priceVariableNames());
    }

    /** 已知金额按两位小数精确表示，允许无意义的尾随零。 */
    private void validateFacts(Map<String, Object> facts, Set<String> expected) {
        if (!expected.containsAll(facts.keySet())) {
            throw new IllegalArgumentException("定价事实字段与场景规格不一致");
        }
        for (String name : expected) {
            PricingVariableSpec spec = variables.get(name);
            Object value = facts.get(name);
            if (value == null && spec.nullable()) {
                continue;
            }
            if (value == null || value.getClass() != spec.valueType()
                    || value instanceof String code && code.isBlank()
                    || QUANTITY.equals(name) && (Long) value < 1
                    || value instanceof BigDecimal price && (price.signum() < 0 || price.stripTrailingZeros().scale() > 2)) {
                throw new IllegalArgumentException("定价事实类型或取值非法：" + name);
            }
        }
    }
}
