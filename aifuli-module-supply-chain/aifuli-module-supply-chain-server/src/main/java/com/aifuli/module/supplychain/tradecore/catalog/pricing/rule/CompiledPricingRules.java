package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingExpressionCompiler.Expression;
import com.alibaba.qlexpress4.Express4Runner;
import com.alibaba.qlexpress4.QLOptions;
import com.alibaba.qlexpress4.exception.QLTimeoutException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * 编译完毕后只读，同一版本可以同时服务不同项目或场次；每次执行的上下文在调用栈内创建。
 * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md §3.2、§3.5、§5.2。
 */
public final class CompiledPricingRules {
    /** 两条单价表达式分别持有各自的成本依赖。 */
    record Rule(PricingRule source, Expression condition, Expression distribution, Expression sales) {}

    private static final int DIVISION_SCALE = 12;
    private final PricingScene scene;
    private final Long versionId;
    private final Express4Runner runner;
    private final List<Rule> rules;
    private final QLOptions options;
    private final long timeoutNanos;
    private final LongSupplier nanoTime;

    /** 仅允许编译器交付已经校验并排序的规则。 */
    CompiledPricingRules(PricingScene scene, Long versionId, Express4Runner runner, List<Rule> rules,
                         int timeoutMs, LongSupplier nanoTime) {
        this.scene = scene;
        this.versionId = versionId;
        this.runner = runner;
        this.rules = List.copyOf(rules);
        this.options = QLOptions.builder().precise(true).cache(true).polluteUserContext(false)
                .timeoutMillis(timeoutMs).build();
        this.timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        this.nanoTime = nanoTime;
    }

    /** 条件仅按场次/整单匹配一次。NONE 不构造任何解释、输入快照或跳过轨迹。 */
    public PricingOutput evaluate(PricingFactInput input, ExplainMode mode) {
        Objects.requireNonNull(mode);
        if (input.scene() != scene) {
            throw new IllegalArgumentException("规则与事实的定价场景不一致");
        }
        List<PricingExplanation.RuleTraceEntry> traces = mode == ExplainMode.TRACE ? new ArrayList<>() : null;
        Rule matched = null;
        for (Rule rule : rules) {
            Object result = execute(rule.condition(), input.contextForRule(null, rule.source()));
            if (!(result instanceof Boolean hit)) {
                throw PricingRuleException.failed("规则条件必须返回布尔值：" + rule.source().ruleCode());
            }
            if (traces != null) {
                traces.add(new PricingExplanation.RuleTraceEntry(rule.source(),
                        hit ? PricingExplanation.Outcome.MATCHED : PricingExplanation.Outcome.SKIPPED));
            }
            if (hit) {
                matched = rule;
                break;
            }
        }
        PricingRule source = matched == null ? null : matched.source();
        PricingArtifact artifact = new PricingArtifact(versionId, source == null ? null : source.ruleCode(),
                matched == null ? List.of() : priceZones(matched, input));
        return new PricingOutput(artifact, mode == ExplainMode.NONE ? null
                : new PricingExplanation(mode, input, source, traces));
    }

    /** 全部分区只执行同一条规则。上下文只含本区价格，供给标识仅随结果回填。 */
    private List<PricingArtifact.ZonePrice> priceZones(Rule matched, PricingFactInput input) {
        var prices = new ArrayList<PricingArtifact.ZonePrice>(input.zones().size());
        for (var zone : input.zones()) {
            var context = input.contextForRule(zone, matched.source());
            boolean missingCost = zone.supplyPrice() == null || zone.supplyPrice().signum() == 0;
            prices.add(new PricingArtifact.ZonePrice(zone, price(matched.distribution(), context, missingCost),
                    price(matched.sales(), context, missingCost)));
        }
        return prices;
    }

    /** 成本依赖静态短路；求值结果必须是非负数，保留未舍入精度供金额层使用。 */
    private BigDecimal price(Expression expression, Map<String, Object> context, boolean missingCost) {
        if (missingCost && expression.usesSupplyPrice()) {
            return null;
        }
        BigDecimal raw = decimal(execute(expression, context));
        if (raw.signum() < 0) {
            throw PricingRuleException.failed("单价原始元值不能为负数");
        }
        return raw;
    }

    /** 在 QL 协作超时外补查返回边界，短表达式也不能超预算后静默成功。 */
    private Object execute(Expression expression, Map<String, Object> context) {
        long started = nanoTime.getAsLong();
        Object result;
        try {
            result = runner.execute(expression.script(), context, options).getResult();
        } catch (RuntimeException failure) {
            String reason = failure instanceof QLTimeoutException ? "表达式执行超时" : "表达式执行失败";
            if (failure.getCause() instanceof PricingRuleException controlled) {
                reason = controlled.getMessage();
            }
            throw new PricingRuleException(PricingRuleException.Kind.EXECUTION_FAILED, reason, failure);
        }
        if (nanoTime.getAsLong() - started > timeoutNanos) {
            throw PricingRuleException.failed("表达式执行超时");
        }
        return result;
    }

    /**
     * 只做原文子串查找，无正则与隐式类型转换；未知原串返回 false。
     * 字段权限与静态关键词由 AST 检查，此处防御运行参数损坏。
     * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#movie-pricing-text-contains。
     */
    static boolean containsText(Object... operands) {
        if (operands == null || operands.length != 2 || !(operands[1] instanceof String keyword)
                || keyword.isBlank() || operands[0] != null && !(operands[0] instanceof String)) {
            throw PricingRuleException.failed("containsText 仅接受可空原串和非空白关键词");
        }
        return operands[0] instanceof String source && source.contains(keyword);
    }

    /** 受控纯函数，固定十二位小数 HALF_UP；空参、非数值、零除数均终止计算。 */
    static BigDecimal divideMoney(Object... operands) {
        BigDecimal left = decimal(operands[0]);
        BigDecimal right = decimal(operands[1]);
        if (right.signum() == 0) {
            throw PricingRuleException.failed("除数为零");
        }
        return left.divide(right, DIVISION_SCALE, RoundingMode.HALF_UP);
    }

    /** 只接受数值类型；数值按十进制转换，字符串、布尔、空值及非有限数均拒绝。 */
    private static BigDecimal decimal(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            try {
                return new BigDecimal(number.toString());
            } catch (NumberFormatException failure) {
                throw new PricingRuleException(PricingRuleException.Kind.EXECUTION_FAILED, "金额必须为有限数值", failure);
            }
        }
        throw PricingRuleException.failed("金额必须为数值");
    }
}
