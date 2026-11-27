package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 项目基础公式的五组不可变配置。两个单价分别求值，费用、隐藏阈值和税务随同一版本冻结。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#23-json-列协议与持久化边界。
 */
public record DynamicPricingConfig(DynamicFormulaRule distributionRule, DynamicFormulaRule salesRule,
                                   DynamicServiceFeeRule serviceFeeRule, DynamicHideRule hideRule,
                                   DynamicTaxMetadata taxMetadata) {
    /** 基础公式必须显式提供全部五组配置。 */
    public DynamicPricingConfig {
        if (distributionRule == null || salesRule == null || serviceFeeRule == null || hideRule == null || taxMetadata == null) {
            throw PricingRuleException.invalid("基础定价必须提供分销、销售、服务费、利润隐藏和税务配置");
        }
    }

    /** 抽取当前版本的三项附属配置，基础公式与模板使用同一金额汇总入口。 */
    public DynamicAncillaryConfig ancillaryConfig() {
        return new DynamicAncillaryConfig(DynamicAncillaryConfig.VERSION, serviceFeeRule, hideRule, taxMetadata);
    }

    /** 模板的附属配置与 ancillary_config_json 同构，版本及三组配置一次校验。 */
    public record DynamicAncillaryConfig(int ancillarySchemaVersion, DynamicServiceFeeRule serviceFeeRule,
                                         DynamicHideRule hideRule, DynamicTaxMetadata taxMetadata) {
        /** 当前支持的附属配置结构版本。 */
        public static final int VERSION = 1;

        /** 已发布配置禁止缺组或按未知版本解释。 */
        public DynamicAncillaryConfig {
            if (ancillarySchemaVersion != VERSION || serviceFeeRule == null || hideRule == null || taxMetadata == null) {
                throw PricingRuleException.invalid("附属配置版本不支持或缺少服务费、利润隐藏、税务配置");
            }
        }
    }

    /** 基础公式支持显式直接市场价或自定义运算。 */
    public enum PriceMode { DIRECT_MARKET_PRICE, CUSTOM }

    /** 项目基础公式只支持市场价基数，成本型模板由规则内核求值。 */
    public enum PriceBase { MARKET_PRICE }

    /** 百分数作用于基数后执行的固定运算。 */
    public enum FixedOperator {
        ADD, SUBTRACT, MULTIPLY, DIVIDE;

        /**
         * 百分数与固定值的无损持久化上界（确保在 MySQL JSON double 存储下无损往返），
         * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#23-json-列协议与持久化边界、#51-单票来源与舍入前负值拦截。
         */
        public static final BigDecimal MAX_PERCENTAGE = new BigDecimal("100000000");
        public static final BigDecimal MAX_AMOUNT_OPERAND = new BigDecimal("1000000000");
        public static final BigDecimal MAX_COEFFICIENT_OPERAND = new BigDecimal("1000000");

        /** 校验百分数与固定值的上界和精度，加减的单位为元，乘除的单位为系数。 */
        private static void validate(BigDecimal percentage, FixedOperator operator, BigDecimal operand) {
            if (percentage == null || percentage.signum() <= 0 || percentage.compareTo(MAX_PERCENTAGE) > 0
                    || percentage.stripTrailingZeros().scale() > 2) {
                throw PricingRuleException.invalid("百分比必须为正数、不超过 " + MAX_PERCENTAGE + " 且最多两位小数");
            }
            if (operator == null || operand == null || operand.signum() < 0) {
                throw PricingRuleException.invalid("必须指定运算符与非负固定值");
            }
            boolean amountMode = operator == ADD || operator == SUBTRACT;
            int allowedScale = amountMode ? 2 : 4;
            BigDecimal maxOperand = amountMode ? MAX_AMOUNT_OPERAND : MAX_COEFFICIENT_OPERAND;
            if (operand.compareTo(maxOperand) > 0
                    || operand.stripTrailingZeros().scale() > allowedScale
                    || (operator == DIVIDE && operand.signum() == 0)) {
                throw PricingRuleException.invalid("固定值超出允许范围、运算精度或除数为零");
            }
        }

        /** 百分数 95 只换算一次；除法保留十二位小数，金额舍入统一在单价或整单费用边界执行。 */
        BigDecimal apply(BigDecimal baseYuan, BigDecimal percentage, BigDecimal operand) {
            BigDecimal scaledYuan = baseYuan.multiply(percentage).movePointLeft(2);
            return switch (this) {
                case ADD -> scaledYuan.add(operand);
                case SUBTRACT -> scaledYuan.subtract(operand);
                case MULTIPLY -> scaledYuan.multiply(operand);
                case DIVIDE -> scaledYuan.divide(operand, 12, RoundingMode.HALF_UP);
            };
        }
    }

    /** 单项基础公式，percentage 使用管理端百分数协议。 */
    public record DynamicFormulaRule(PriceMode mode, PriceBase base, BigDecimal percentage,
                                     FixedOperator operator, BigDecimal operand) {
        /**
         * 直接市场价只保存模式，防止未参与计算的参数进入版本快照；自定义公式校验基数及运算参数。
         * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#51-单票来源与舍入前负值拦截。
         */
        public DynamicFormulaRule {
            if (mode == null) {
                throw PricingRuleException.invalid("必须显式指定基础公式模式");
            }
            if (mode == PriceMode.DIRECT_MARKET_PRICE) {
                if (base != null || percentage != null || operator != null || operand != null) {
                    throw PricingRuleException.invalid("直接市场价模式的基数、百分比、运算符和固定值必须为空");
                }
            } else {
                if (base != PriceBase.MARKET_PRICE) {
                    throw PricingRuleException.invalid("自定义基础公式必须指定市场价基数");
                }
                FixedOperator.validate(percentage, operator, operand);
            }
        }

        /** 返回未舍入的元值，保持与模板原始单价一致的输入单位。 */
        BigDecimal evaluate(BigDecimal marketPrice) {
            return mode == PriceMode.DIRECT_MARKET_PRICE ? marketPrice : operator.apply(marketPrice, percentage, operand);
        }
    }

    /** 整单服务费公式；hideCopy 只控制随单展示的文案。 */
    public record DynamicServiceFeeRule(BigDecimal percentage, FixedOperator operator, BigDecimal operand,
                                        boolean hideCopy, String copy) {
        /** 费用沿用单价的固定运算精度，展示自定义文案时必须提供内容。 */
        public DynamicServiceFeeRule {
            FixedOperator.validate(percentage, operator, operand);
            if (!hideCopy && (copy == null || copy.isBlank())) {
                throw PricingRuleException.invalid("显示服务费文案时必须提供内容");
            }
        }

        /** 只接收已汇总的销售小计，先还原为元再求出原始费用。 */
        BigDecimal evaluate(long salesSubtotalCents) {
            return operator.apply(BigDecimal.valueOf(salesSubtotalCents, 2), percentage, operand);
        }
    }

    /** 两项阈值均比较分销利润率，任一阈值均可留空。 */
    public record DynamicHideRule(BigDecimal distributionThresholdPercent, BigDecimal salesThresholdPercent) {
        /** 有效阈值为 0 到 100 的百分数，最多两位小数。 */
        public DynamicHideRule {
            validateThreshold(distributionThresholdPercent);
            validateThreshold(salesThresholdPercent);
        }

        /** 单侧缺省不补零，两侧都缺省时禁用阈值拦截。 */
        BigDecimal effectiveThreshold() {
            if (distributionThresholdPercent == null) {
                return salesThresholdPercent;
            }
            return salesThresholdPercent == null ? distributionThresholdPercent : distributionThresholdPercent.max(salesThresholdPercent);
        }

        /** 配置入域即校验，算价只读取冻结后的阈值。 */
        private static void validateThreshold(BigDecimal threshold) {
            if (threshold != null && (threshold.signum() < 0 || threshold.compareTo(BigDecimal.valueOf(100)) > 0
                    || threshold.stripTrailingZeros().scale() > 2)) {
                throw PricingRuleException.invalid("利润隐藏阈值必须在 0 至 100 之间且最多两位小数");
            }
        }
    }

    /** 税务编码和展示标签属于发布快照，金额计算无需依赖字典。 */
    public record DynamicTaxMetadata(Boolean taxIncluded, String taxRateCode, String taxRateLabel) {
        /** 不含税快照使用的固定税务编码，其他有效编码由发布侧字典决定。 */
        private static final String NON_TAXABLE = "NON_TAXABLE";

        /** 允许写入侧在发布前补齐标签，算价时按已提供的快照原样传递。 */
        public DynamicTaxMetadata {
            if (taxIncluded == null || taxRateCode == null || taxRateCode.isBlank()
                    || (!taxIncluded && !NON_TAXABLE.equals(taxRateCode))) {
                throw PricingRuleException.invalid("含税标记与税务编码不完整或不匹配");
            }
        }
    }
}
