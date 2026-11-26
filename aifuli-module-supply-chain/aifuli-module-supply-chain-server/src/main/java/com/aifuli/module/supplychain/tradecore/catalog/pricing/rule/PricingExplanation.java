package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.util.List;

/** 规则阶段的内部解释。复用已冻结的输入和规则快照，供成交摘要与管理端详细试算使用。 */
public record PricingExplanation(ExplainMode explainMode, PricingFactInput inputSnapshot, PricingRule matchedRule,
                                 List<RuleTraceEntry> ruleTraces) {
    /** 只有 TRACE 持有规则列表；SUMMARY 仅保留实际生效规则。 */
    public PricingExplanation {
        ruleTraces = ruleTraces == null ? null : List.copyOf(ruleTraces);
    }

    /** 条件返回的确定性结果；执行错误向入口抛出。 */
    public enum Outcome { MATCHED, SKIPPED }

    /** 已执行条件的原文、优先级和参数均由不可变 rule 提供。 */
    public record RuleTraceEntry(PricingRule rule, Outcome outcome) {
    }
}
