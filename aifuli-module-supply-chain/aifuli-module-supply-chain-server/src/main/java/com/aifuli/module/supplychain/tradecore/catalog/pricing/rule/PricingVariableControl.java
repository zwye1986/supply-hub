package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

/**
 * 管理端因子目录的封闭前端控件类型。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#movie-pricing-factor-lookup。
 */
public enum PricingVariableControl {
    /** 单行文本输入。 */
    TEXT,
    /** 按因子类型与精度约束的数值输入。 */
    NUMBER,
    /** 静态闭合枚举选择器。 */
    SELECT,
    /** 管理端远程搜索选择器，仅提交标准业务编码，必须配对非空 lookupType。 */
    REMOTE_SELECT
}
