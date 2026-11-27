package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

/** 区分规则配置错误与实际输入触发的执行失败。电影编排层按详细设计 §6.1 映射。 */
public final class PricingRuleException extends RuntimeException {
    /** 对应保存/发布拒绝和线上/试算执行失败。 */
    public enum Kind { INVALID_RULE, EXECUTION_FAILED }

    private final Kind kind;

    /** 保留引擎原始异常因果，内核不重复记录日志。 */
    PricingRuleException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    /** 规则静态约束不满足。 */
    static PricingRuleException invalid(String message) {
        return new PricingRuleException(Kind.INVALID_RULE, message, null);
    }

    /** 求值失败必须终止匹配。 */
    static PricingRuleException failed(String message) {
        return new PricingRuleException(Kind.EXECUTION_FAILED, message, null);
    }

    /** 提供稳定的错误类别供入口映射。 */
    public Kind kind() {
        return kind;
    }
}
