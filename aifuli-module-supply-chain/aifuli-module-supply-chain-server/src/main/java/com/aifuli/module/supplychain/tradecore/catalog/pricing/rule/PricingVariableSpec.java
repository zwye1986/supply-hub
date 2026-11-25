package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 单个场景标量的完整元数据与取值边界，统一驱动输入校验、可视化条件编译、AST 白名单与因子目录输出。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#33-电影宽因子目录moviepricingsceneschema、#movie-pricing-factor-lookup。
 */
public record PricingVariableSpec(
        String code,
        String name,
        PricingVariableType type,
        PricingVariableScope scope,
        boolean nullable,
        String unit,
        List<PricingConditionOperator> operators,
        PricingVariableControl control,
        PricingLookupType lookupType,
        List<EnumOption> enumValues,
        ValueConstraint constraint) {

    /** 静态闭合枚举选项，保持有类型原值与中文标签。 */
    public record EnumOption(Object value, String label) {
        public EnumOption {
            if (value == null || label == null || label.isBlank()) {
                throw new IllegalArgumentException("因子枚举选项的值与标签不能为空");
            }
        }
    }

    /** 数值标量的上下界及小数位约束，区分事实域与规则条件阈值边界。 */
    public record ValueConstraint(
            Long minLong,
            Long maxLong,
            BigDecimal factMinDecimal,
            BigDecimal factMaxDecimal,
            boolean factDecimalExclusiveMin,
            BigDecimal conditionMinDecimal,
            BigDecimal conditionMaxDecimal,
            Integer maxDecimalScale) {

        public ValueConstraint {
            if (minLong != null && maxLong != null && minLong > maxLong) {
                throw new IllegalArgumentException("整数上下界非法");
            }
            if (maxDecimalScale != null && maxDecimalScale < 0) {
                throw new IllegalArgumentException("小数位上限不能为负数");
            }
        }

        /** 无额外数值上下界（用于字符串与布尔因子）。 */
        public static ValueConstraint none() {
            return new ValueConstraint(null, null, null, null, false, null, null, null);
        }

        /** 整数闭区间约束，fact 与条件阈值共用同一范围。 */
        public static ValueConstraint longRange(Long min, Long max) {
            return new ValueConstraint(min, max, null, null, false, null, null, null);
        }

        /** 非负金额约束（单位元，最多 scale 位小数）。 */
        public static ValueConstraint nonNegativeMoney(int scale) {
            return new ValueConstraint(null, null, BigDecimal.ZERO, null, false,
                    null, null, scale);
        }

        /**
         * 电影评分 DECIMAL(3,1) 约束：事实仅接受 null 或严格大于 0 且 <= 99.9 的正评分；
         * 条件阈值保留原样字面量（如 0、7.0、8.5），仍限制精度为 DECIMAL(3,1)。
         * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#movie-pricing-score-facts。
         */
        public static ValueConstraint positiveScoreDecimal31() {
            BigDecimal maxScore = new BigDecimal("99.9");
            return new ValueConstraint(null, null, BigDecimal.ZERO, maxScore, true,
                    maxScore.negate(), maxScore, 1);
        }
    }

    /** 静态注册即强制校验 10 键互斥不变量，防止目录元数据漂移。 */
    public PricingVariableSpec {
        if (code == null || code.isBlank() || code.startsWith("cfg")) {
            throw new IllegalArgumentException("因子编码非法：" + code);
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("因子中文名不能为空：" + code);
        }
        Objects.requireNonNull(type, "因子类型不能为空");
        Objects.requireNonNull(scope, "因子作用域不能为空");
        Objects.requireNonNull(control, "因子控件类型不能为空");
        Objects.requireNonNull(constraint, "因子取值约束不能为空");
        if (unit != null && unit.isBlank()) {
            throw new IllegalArgumentException("因子单位为空白时应传 null：" + code);
        }
        operators = List.copyOf(Objects.requireNonNull(operators, "运算符列表不能为空"));
        if (Set.copyOf(operators).size() != operators.size()) {
            throw new IllegalArgumentException("因子运算符存在重复项：" + code);
        }
        enumValues = List.copyOf(Objects.requireNonNull(enumValues, "枚举列表不能为空"));

        if (scope == PricingVariableScope.PRICE_ONLY) {
            if (!operators.isEmpty() || control != PricingVariableControl.NUMBER
                    || lookupType != null || !enumValues.isEmpty()) {
                throw new IllegalArgumentException("仅价格因子只允许 NUMBER 控件且禁止运算符、远程查找与枚举：" + code);
            }
        } else {
            if (operators.isEmpty()) {
                throw new IllegalArgumentException("条件因子必须声明至少一个运算符：" + code);
            }
            for (PricingConditionOperator operator : operators) {
                if (!operator.isSupportedBy(type)) {
                    throw new IllegalArgumentException("因子不支持运算符 " + operator + "：" + code);
                }
            }
            boolean hasContains = operators.contains(PricingConditionOperator.CONTAINS);
            boolean hasNotContains = operators.contains(PricingConditionOperator.NOT_CONTAINS);
            if (hasContains != hasNotContains || (hasContains && type != PricingVariableType.STRING)) {
                throw new IllegalArgumentException("文本包含运算符必须成对开放且仅限字符串：" + code);
            }
        }

        if (control == PricingVariableControl.REMOTE_SELECT) {
            if (lookupType == null || !enumValues.isEmpty()
                    || type != PricingVariableType.STRING || scope != PricingVariableScope.CONDITION_AND_PRICE) {
                throw new IllegalArgumentException("REMOTE_SELECT 控件约束不满足：" + code);
            }
        } else if (lookupType != null) {
            throw new IllegalArgumentException("非 REMOTE_SELECT 控件禁止设置 lookupType：" + code);
        }

        if (control == PricingVariableControl.SELECT) {
            if (enumValues.isEmpty()) {
                throw new IllegalArgumentException("SELECT 控件必须声明闭合枚举项：" + code);
            }
        } else if (!enumValues.isEmpty()) {
            throw new IllegalArgumentException("非 SELECT 控件禁止声明枚举项：" + code);
        }

        if (control == PricingVariableControl.TEXT && type != PricingVariableType.STRING) {
            throw new IllegalArgumentException("TEXT 控件仅允许 STRING 类型：" + code);
        }
        if (control == PricingVariableControl.NUMBER
                && type != PricingVariableType.LONG && type != PricingVariableType.DECIMAL) {
            throw new IllegalArgumentException("NUMBER 控件仅允许数值类型：" + code);
        }

        Set<Object> distinctEnumValues = new HashSet<>();
        for (EnumOption option : enumValues) {
            if (option.value().getClass() != type.javaType()) {
                throw new IllegalArgumentException("因子枚举值类型不匹配：" + code);
            }
            if (!distinctEnumValues.add(option.value())) {
                throw new IllegalArgumentException("因子枚举值重复：" + code);
            }
        }
    }

    /** 兼容旧调用的编码别名。 */
    public String nameKey() {
        return code;
    }

    /** 返回精确 Java 值类型。 */
    public Class<?> valueType() {
        return type.javaType();
    }

    /** 是否开放受控文本包含（CONTAINS / NOT_CONTAINS）。 */
    public boolean textSearchable() {
        return operators.contains(PricingConditionOperator.CONTAINS);
    }

    /** 判断是否允许使用指定条件运算符。 */
    public boolean supportsOperator(PricingConditionOperator operator) {
        return operator != null && operators.contains(operator);
    }

    /** 校验输入域（PricingFactInput）中的运行时标量；拒绝隐式类型转换、错型与越界取值。 */
    public void validateFactValue(Object value) {
        if (value == null) {
            if (nullable) {
                return;
            }
            throw new IllegalArgumentException("定价事实必填字段缺失：" + code);
        }
        if (value.getClass() != type.javaType()) {
            throw new IllegalArgumentException("定价事实类型非法：" + code);
        }
        switch (type) {
            case STRING -> {
                if (((String) value).isBlank()) {
                    throw new IllegalArgumentException("定价事实字符串不能为空白：" + code);
                }
            }
            case LONG -> validateLongRange((Long) value, false);
            case DECIMAL -> validateDecimal((BigDecimal) value, true, false);
            case BOOLEAN -> {
                // 严格 Boolean 类型已由 getClass() == Boolean.class 保证。
            }
        }
    }

    /** 校验可视化条件叶子中的非空标量字面量，不合法直接以 INVALID_RULE 拒绝。 */
    public void validateConditionScalar(Object value) {
        if (value == null || value.getClass() != type.javaType()) {
            throw PricingRuleException.invalid("可视化条件标量缺失或类型不匹配：" + code);
        }
        switch (type) {
            case STRING -> PricingTextOperator.validateStringLiteral((String) value, code);
            case LONG -> {
                validateLongRange((Long) value, true);
                validateEnumMatch(value);
            }
            case DECIMAL -> validateDecimal((BigDecimal) value, false, true);
            case BOOLEAN -> validateEnumMatch(value);
        }
    }

    private void validateLongRange(Long value, boolean ruleError) {
        if ((constraint.minLong() != null && value < constraint.minLong())
                || (constraint.maxLong() != null && value > constraint.maxLong())) {
            String msg = "整数取值超出范围：" + code;
            throw ruleError ? PricingRuleException.invalid(msg) : new IllegalArgumentException(msg);
        }
    }

    private void validateDecimal(BigDecimal value, boolean factMode, boolean ruleError) {
        BigDecimal normalized = value.stripTrailingZeros();
        if (constraint.maxDecimalScale() != null && normalized.scale() > constraint.maxDecimalScale()) {
            String msg = "小数精度超出限制：" + code;
            throw ruleError ? PricingRuleException.invalid(msg) : new IllegalArgumentException(msg);
        }
        BigDecimal min = factMode ? constraint.factMinDecimal() : constraint.conditionMinDecimal();
        BigDecimal max = factMode ? constraint.factMaxDecimal() : constraint.conditionMaxDecimal();
        boolean exclusiveMin = factMode && constraint.factDecimalExclusiveMin();
        if (min != null && (exclusiveMin ? value.compareTo(min) <= 0 : value.compareTo(min) < 0)) {
            String msg = "小数低于允许下限：" + code;
            throw ruleError ? PricingRuleException.invalid(msg) : new IllegalArgumentException(msg);
        }
        if (max != null && value.compareTo(max) > 0) {
            String msg = "小数超出允许上限：" + code;
            throw ruleError ? PricingRuleException.invalid(msg) : new IllegalArgumentException(msg);
        }
    }

    private void validateEnumMatch(Object value) {
        if (enumValues.isEmpty()) {
            return;
        }
        boolean matched = enumValues.stream().anyMatch(option -> option.value().equals(value));
        if (!matched) {
            throw PricingRuleException.invalid("条件取值不在因子闭合选项内：" + code);
        }
    }
}
