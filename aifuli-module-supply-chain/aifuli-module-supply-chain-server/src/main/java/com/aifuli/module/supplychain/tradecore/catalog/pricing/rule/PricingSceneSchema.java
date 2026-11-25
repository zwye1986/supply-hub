package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 代码注册的场景变量表。编译、可视化条件构建、因子目录与事实装载共同使用这份不可变规格，防止白名单漂移。
 * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md §3.1、§3.3、§7.1。
 */
public final class PricingSceneSchema {
    /** 四个公共标量编码；金额单位统一为人民币元。 */
    public static final String MARKET_PRICE = "marketPrice";
    public static final String SUPPLY_PRICE = "supplyPrice";
    public static final String QUANTITY = "quantity";
    public static final String PLATFORM_SKU_CODE = "platformSkuCode";

    /** 当前仅电影变量有已定稿的规格。 */
    private static final Map<PricingScene, PricingSceneSchema> REGISTERED =
            Map.of(PricingScene.MOVIE, MoviePricingSceneSchema.create());

    private final List<PricingVariableSpec> orderedVariables;
    private final Map<String, PricingVariableSpec> variables;
    private final Set<String> conditionNames;
    /** 由注册元数据派生，AST 与可视化叶子编译共享同一权限集合。 */
    private final Set<String> textConditionNames;

    /** 按注册展示顺序冻结场景全部变量，并校验四大公共标量契约与唯一命名。 */
    PricingSceneSchema(List<PricingVariableSpec> registeredVariables) {
        if (registeredVariables == null || registeredVariables.isEmpty()) {
            throw new IllegalArgumentException("场景变量目录不能为空");
        }
        Map<String, PricingVariableSpec> byCode = new LinkedHashMap<>();
        for (PricingVariableSpec spec : registeredVariables) {
            if (spec == null || byCode.putIfAbsent(spec.code(), spec) != null) {
                throw new IllegalArgumentException("场景变量为空或重复：" + (spec == null ? "null" : spec.code()));
            }
        }
        requireCommonContract(byCode);
        this.orderedVariables = List.copyOf(registeredVariables);
        this.variables = Collections.unmodifiableMap(byCode);
        this.conditionNames = orderedVariables.stream()
                .filter(spec -> spec.scope() == PricingVariableScope.CONDITION_AND_PRICE)
                .map(PricingVariableSpec::code)
                .collect(Collectors.toUnmodifiableSet());
        this.textConditionNames = orderedVariables.stream()
                .filter(PricingVariableSpec::textSearchable)
                .map(PricingVariableSpec::code)
                .collect(Collectors.toUnmodifiableSet());
    }

    /** 校验任何场景都必须包含四个公共变量且契约不退化。 */
    private static void requireCommonContract(Map<String, PricingVariableSpec> byCode) {
        requireSpec(byCode, PLATFORM_SKU_CODE, PricingVariableType.STRING, PricingVariableScope.CONDITION_AND_PRICE, false);
        requireSpec(byCode, QUANTITY, PricingVariableType.LONG, PricingVariableScope.CONDITION_AND_PRICE, false);
        requireSpec(byCode, MARKET_PRICE, PricingVariableType.DECIMAL, PricingVariableScope.PRICE_ONLY, false);
        requireSpec(byCode, SUPPLY_PRICE, PricingVariableType.DECIMAL, PricingVariableScope.PRICE_ONLY, true);
    }

    private static void requireSpec(Map<String, PricingVariableSpec> byCode, String code,
                                    PricingVariableType expectedType, PricingVariableScope expectedScope,
                                    boolean expectedNullable) {
        PricingVariableSpec spec = byCode.get(code);
        if (spec == null || spec.type() != expectedType || spec.scope() != expectedScope
                || spec.nullable() != expectedNullable) {
            throw new IllegalArgumentException("场景缺少公共变量或契约不符：" + code);
        }
    }

    /** 查找静态注册项，预留场景不能误用电影的变量表。 */
    public static PricingSceneSchema forScene(PricingScene scene) {
        PricingSceneSchema schema = REGISTERED.get(scene);
        if (schema == null) {
            throw new IllegalArgumentException("定价场景尚未注册：" + scene);
        }
        return schema;
    }

    /** 按注册展示顺序返回全部不可变因子元数据，供 GET /factors 与目录检查使用。 */
    public List<PricingVariableSpec> variables() {
        return orderedVariables;
    }

    /** 按编码查询因子规格；未知编码返回 null。 */
    public PricingVariableSpec variable(String code) {
        return code == null ? null : variables.get(code);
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

    /** 校验场次事实，拒绝未知键、必填缺失、错型和越界值；可空字段允许缺省。 */
    public void validateConditionFacts(Map<String, Object> facts) {
        validateFacts(facts, conditionNames);
    }

    /** 校验合并场次与当前分区后的全量事实；未知成本显式传 null。 */
    public void validatePriceFacts(Map<String, Object> facts) {
        validateFacts(facts, priceVariableNames());
    }

    /** 统一委托给各因子的强类型与范围/精度校验器，消除硬编码分支。 */
    private void validateFacts(Map<String, Object> facts, Set<String> expected) {
        if (facts == null || !expected.containsAll(facts.keySet())) {
            throw new IllegalArgumentException("定价事实字段与场景规格不一致");
        }
        for (String name : expected) {
            PricingVariableSpec spec = variables.get(name);
            spec.validateFactValue(facts.get(name));
        }
    }
}
