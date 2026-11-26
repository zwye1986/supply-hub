package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.ConditionGroup;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.ConditionLeaf;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.ConditionMode;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.FormulaMode;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.LogicalJoin;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.PriceFormula;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 纯域可视化条件组与价格公式确定性编译器。
 * 保持输入顺序构造平衡二叉树，对所有可空因子自动包一层非空短路保护，并检查单表达式字符预算。
 * 编译结果还须经 PricingRuleEngine（QLExpress 4.1.4 AST 白名单、实际嵌套深度与预编译）校验。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#34-可视化条件组与手写表达式。
 */
public final class PricingVisualRuleCompiler {
    private static final int MAX_GROUPS = 8;
    private static final int MAX_CONDITIONS_PER_GROUP = 8;
    private static final int MAX_IN_ITEMS = 50;
    private static final int MAX_FACTOR_SCALE = 4;
    private static final int MAX_OPERAND_SCALE = 2;
    /**
     * 系数与固定金额无损持久化上界（远低于 MySQL JSON double 约 15 位有效数字精度上限），
     * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#23-json-列协议与持久化边界、#34-可视化条件组与手写表达式。
     */
    public static final BigDecimal MAX_FACTOR = new BigDecimal("1000000");
    public static final BigDecimal MAX_OPERAND = new BigDecimal("1000000000");

    private PricingVisualRuleCompiler() {
    }

    /** 使用默认运行预算编译可视化配置。 */
    public static PricingVisualExpressions compile(PricingSceneSchema schema, Integer visualSchemaVersion,
                                                   PricingVisualRule config) {
        return compile(schema, visualSchemaVersion, config, PricingEngineLimits.DEFAULT);
    }

    /** 校验结构、因子作用域、标量类型/精度并确定性编译三条表达式。 */
    public static PricingVisualExpressions compile(PricingSceneSchema schema, Integer visualSchemaVersion,
                                                   PricingVisualRule config, PricingEngineLimits limits) {
        Objects.requireNonNull(schema, "场景变量目录不能为空");
        Objects.requireNonNull(limits, "定价引擎资源限制不能为空");
        if (visualSchemaVersion == null || visualSchemaVersion != PricingVisualRule.CURRENT_SCHEMA_VERSION) {
            throw PricingRuleException.invalid("可视化配置结构版本号必须为 1");
        }
        if (config == null || config.conditionMode() == null) {
            throw PricingRuleException.invalid("可视化规则配置与条件模式不能为空");
        }

        int maxExpressionLength = limits.maxExpressionLength();
        String conditionExpression = compileConditions(schema, config, maxExpressionLength);
        String distributionExpression = compileFormula("分销公式", config.distributionFormula(), maxExpressionLength);
        String salesExpression = compileFormula("销售公式", config.salesFormula(), maxExpressionLength);

        enforceLengthBudget("条件表达式", conditionExpression, maxExpressionLength);
        enforceLengthBudget("分销价表达式", distributionExpression, maxExpressionLength);
        enforceLengthBudget("销售价表达式", salesExpression, maxExpressionLength);
        return new PricingVisualExpressions(conditionExpression, distributionExpression, salesExpression);
    }

    private static String compileConditions(PricingSceneSchema schema, PricingVisualRule config,
                                            int maxExpressionLength) {
        if (config.conditionMode() == ConditionMode.ALWAYS_TRUE) {
            if (config.groupJoin() != LogicalJoin.AND || config.groups() == null || !config.groups().isEmpty()) {
                throw PricingRuleException.invalid("ALWAYS_TRUE 模式仅允许 groupJoin=AND 且 groups 为空列表");
            }
            return "true";
        }
        if (config.groupJoin() == null || config.groups() == null
                || config.groups().isEmpty() || config.groups().size() > MAX_GROUPS) {
            throw PricingRuleException.invalid("CONDITIONS 模式需要 1 至 8 个条件组且组间关系不能为空");
        }
        List<String> compiledGroups = new ArrayList<>(config.groups().size());
        for (ConditionGroup group : config.groups()) {
            compiledGroups.add(compileGroup(schema, group, maxExpressionLength));
        }
        return joinBalanced(compiledGroups, config.groupJoin());
    }

    private static String compileGroup(PricingSceneSchema schema, ConditionGroup group, int maxExpressionLength) {
        if (group == null || group.join() == null || group.conditions() == null
                || group.conditions().isEmpty() || group.conditions().size() > MAX_CONDITIONS_PER_GROUP) {
            throw PricingRuleException.invalid("每个条件组须包含组内关系与 1 至 8 个条件");
        }
        List<String> compiledLeaves = new ArrayList<>(group.conditions().size());
        for (ConditionLeaf leaf : group.conditions()) {
            compiledLeaves.add(compileLeaf(schema, leaf, maxExpressionLength));
        }
        return joinBalanced(compiledLeaves, group.join());
    }

    private static String compileLeaf(PricingSceneSchema schema, ConditionLeaf leaf, int maxExpressionLength) {
        if (leaf == null || leaf.field() == null || leaf.operator() == null) {
            throw PricingRuleException.invalid("条件叶子缺少字段或运算符");
        }
        PricingVariableSpec spec = schema.variable(leaf.field());
        if (spec == null || spec.scope() != PricingVariableScope.CONDITION_AND_PRICE) {
            throw PricingRuleException.invalid("可视化条件仅允许已注册的条件因子：" + leaf.field());
        }
        PricingConditionOperator operator = leaf.operator();
        if (!spec.supportsOperator(operator)) {
            throw PricingRuleException.invalid("因子 " + spec.code() + " 不支持运算符 " + operator);
        }

        if (operator.isTextSearch()) {
            if (!(leaf.value() instanceof String keyword)) {
                throw PricingRuleException.invalid("文本包含条件必须传入单个字符串关键词：" + spec.code());
            }
            // PricingTextOperator 内部会强制包装 (field != null && ...)，与可空保护口径完全一致。
            return operator.toTextOperator().compileCondition(schema, spec.code(), keyword);
        }

        String coreExpression;
        if (operator.isMultiValue()) {
            coreExpression = compileMultiValueLeaf(spec, operator, leaf.value(), maxExpressionLength);
        } else {
            if (leaf.value() instanceof List<?>) {
                throw PricingRuleException.invalid("单值运算符不接受列表取值：" + spec.code());
            }
            spec.validateConditionScalar(leaf.value());
            coreExpression = spec.code() + " " + operator.comparisonSymbol() + " "
                    + formatScalarLiteral(spec, leaf.value(), maxExpressionLength);
        }

        // 所有可空因子（包括 NE、NOT_IN）统一包一层非空短路保护，确保未知事实永不误命中。
        return spec.nullable() ? "(" + spec.code() + " != null && " + coreExpression + ")" : coreExpression;
    }

    private static String compileMultiValueLeaf(PricingVariableSpec spec, PricingConditionOperator operator,
                                                Object rawValue, int maxExpressionLength) {
        if (!(rawValue instanceof List<?> items) || items.isEmpty() || items.size() > MAX_IN_ITEMS) {
            throw PricingRuleException.invalid("多选条件需要 1 至 50 项非空列表：" + spec.code());
        }
        Set<Object> distinct = new HashSet<>(items.size());
        List<String> comparisons = new ArrayList<>(items.size());
        String symbol = operator.comparisonSymbol();
        for (Object item : items) {
            spec.validateConditionScalar(item);
            Object dedupKey = normalizeDedupKey(item);
            if (!distinct.add(dedupKey)) {
                throw PricingRuleException.invalid("多选条件列表包含重复项：" + spec.code());
            }
            comparisons.add(spec.code() + " " + symbol + " " + formatScalarLiteral(spec, item, maxExpressionLength));
        }
        LogicalJoin innerJoin = operator == PricingConditionOperator.IN ? LogicalJoin.OR : LogicalJoin.AND;
        return joinBalanced(comparisons, innerJoin);
    }

    private static Object normalizeDedupKey(Object item) {
        if (item instanceof BigDecimal decimal) {
            return decimal.signum() == 0 ? BigDecimal.ZERO : decimal.stripTrailingZeros();
        }
        return item;
    }

    /** 保持输入顺序构造平衡二叉树，避免 50 项多选展开成线性 AST 深度。 */
    private static String joinBalanced(List<String> parts, LogicalJoin join) {
        if (parts.size() == 1) {
            return parts.getFirst();
        }
        int middle = parts.size() / 2;
        String left = joinBalanced(parts.subList(0, middle), join);
        String right = joinBalanced(parts.subList(middle, parts.size()), join);
        return "(" + left + " " + join.symbol() + " " + right + ")";
    }

    private static String compileFormula(String label, PriceFormula formula, int maxExpressionLength) {
        if (formula == null || formula.mode() == null) {
            throw PricingRuleException.invalid(label + "不能为空");
        }
        if (formula.mode() == FormulaMode.DIRECT_MARKET_PRICE) {
            if (formula.base() != null || formula.factor() != null
                    || formula.operator() != null || formula.operand() != null) {
                throw PricingRuleException.invalid(label + "在直接市场价模式下不允许附加基价、系数或金额字段");
            }
            return PricingSceneSchema.MARKET_PRICE;
        }
        if (formula.base() == null || formula.operator() == null
                || formula.factor() == null || formula.factor().getClass() != BigDecimal.class
                || formula.operand() == null || formula.operand().getClass() != BigDecimal.class) {
            throw PricingRuleException.invalid(label + "缺少基价、系数、运算符或固定金额");
        }
        BigDecimal factor = formula.factor();
        BigDecimal operand = formula.operand();
        // 先比较数值上界（O(1) 数量级对比）再校验小数位，杜绝超大指数 BigDecimal 触发无谓尾零剥离或展开分配。
        if (factor.signum() <= 0 || factor.compareTo(MAX_FACTOR) > 0
                || factor.stripTrailingZeros().scale() > MAX_FACTOR_SCALE) {
            throw PricingRuleException.invalid(label + "系数必须为正数、不超过 " + MAX_FACTOR + " 且最多保留四位小数");
        }
        if (operand.signum() < 0 || operand.compareTo(MAX_OPERAND) > 0
                || operand.stripTrailingZeros().scale() > MAX_OPERAND_SCALE) {
            throw PricingRuleException.invalid(label + "固定金额必须非负、不超过 " + MAX_OPERAND + " 且最多保留两位小数");
        }
        // 固定保留乘一与加零结构，保证下游独立提取两条公式各自的 supplyPrice 依赖。
        return formula.base().variableName() + " * " + formatDecimal(factor, maxExpressionLength)
                + " " + formula.operator().symbol() + " " + formatDecimal(operand, maxExpressionLength);
    }

    private static String formatScalarLiteral(PricingVariableSpec spec, Object value, int maxExpressionLength) {
        return switch (spec.type()) {
            case STRING -> PricingTextOperator.formatStringLiteral((String) value, spec.code());
            case BOOLEAN -> Boolean.toString((Boolean) value);
            case LONG -> Long.toString((Long) value);
            case DECIMAL -> formatDecimal((BigDecimal) value, maxExpressionLength);
        };
    }

    /** 规范化定点十进制文本：零统一为 "0"，展开前先按 precision/scale 估算长度，超限直接拒绝，避免超大内存分配。 */
    private static String formatDecimal(BigDecimal value, int maxExpressionLength) {
        if (value.signum() == 0) {
            return "0";
        }
        BigDecimal normalized = value.stripTrailingZeros();
        if (plainDecimalLength(normalized) > maxExpressionLength) {
            throw PricingRuleException.invalid("数值字面量展开后超出最大字符长度上限（" + maxExpressionLength + "）");
        }
        return normalized.toPlainString();
    }

    /** 使用 long 精确计算 BigDecimal.toPlainString() 展开后的字符长度，避免在调用 toPlainString() 前分配大数组。 */
    private static long plainDecimalLength(BigDecimal normalized) {
        long signLength = normalized.signum() < 0 ? 1L : 0L;
        long precision = normalized.precision();
        long scale = normalized.scale();
        if (scale <= 0) {
            return signLength + precision - scale;
        }
        if (scale < precision) {
            return signLength + precision + 1L;
        }
        return signLength + 2L + scale;
    }

    private static void enforceLengthBudget(String label, String expression, int maxLength) {
        if (expression.length() > maxLength) {
            throw PricingRuleException.invalid(label + "超出最大字符长度上限（" + maxLength + "），请减少选项或条件");
        }
    }
}
