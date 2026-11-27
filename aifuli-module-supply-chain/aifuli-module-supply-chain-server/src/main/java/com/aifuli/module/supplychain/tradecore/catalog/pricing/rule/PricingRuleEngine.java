package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import com.alibaba.qlexpress4.Express4Runner;
import com.alibaba.qlexpress4.InitOptions;
import com.alibaba.qlexpress4.aparser.InterpolationMode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.LongSupplier;

/**
 * 每个场景独立装配。缓存键只指向不可变发布版本；短生命周期草稿也执行完整的编译检查。
 * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md §3.5。
 */
public final class PricingRuleEngine {
    /** 变量、函数或语法策略发生不兼容变化时递增（v3: 18 项电影宽因子与 VISUAL 确定性编译器）。 */
    public static final int ENGINE_POLICY_VERSION = 3;
    private record CacheKey(long templateVersionId, int enginePolicyVersion) {}

    private final PricingScene scene;
    private final PricingSceneSchema schema;
    private final PricingEngineLimits limits;
    private final LongSupplier nanoTime;
    /** 访问顺序 LRU；锁只保护目录，编译与执行均在锁外。 */
    private final LinkedHashMap<CacheKey, FutureTask<CompiledPricingRules>> published =
            new LinkedHashMap<>(16, 0.75f, true);

    /** 绑定场景和执行预算。 */
    public PricingRuleEngine(PricingScene scene, PricingEngineLimits limits) {
        this(scene, limits, System::nanoTime);
    }

    /** 使用单调时钟衡量短表达式的完整耗时，测试可控制预算边界。 */
    PricingRuleEngine(PricingScene scene, PricingEngineLimits limits, LongSupplier nanoTime) {
        this.scene = scene;
        this.schema = PricingSceneSchema.forScene(scene);
        this.limits = Objects.requireNonNull(limits);
        this.nanoTime = Objects.requireNonNull(nanoTime);
    }

    /** 返回当前引擎绑定的场景变量目录。 */
    public PricingSceneSchema schema() {
        return schema;
    }

    /** 返回当前引擎的资源与预算上限。 */
    public PricingEngineLimits limits() {
        return limits;
    }

    /**
     * 确定性编译 VISUAL 规则原稿，并以隔离 Runner 走完整词法、AST 白名单、实测深度与预编译校验。
     * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#34-可视化条件组与手写表达式。
     */
    public PricingVisualExpressions compileVisual(Integer visualSchemaVersion, PricingVisualRule config) {
        PricingVisualExpressions compiled = PricingVisualRuleCompiler.compile(schema, visualSchemaVersion, config, limits);
        Express4Runner runner = newIsolatedRunner();
        try {
            PricingExpressionCompiler.compile(runner, compiled.conditionExpression(),
                    schema.conditionVariableNames(), java.util.Set.of(), schema.textConditionVariableNames(), limits);
            PricingExpressionCompiler.compile(runner, compiled.distributionPriceExpression(),
                    schema.priceVariableNames(), java.util.Set.of(), schema.textConditionVariableNames(), limits);
            PricingExpressionCompiler.compile(runner, compiled.salesPriceExpression(),
                    schema.priceVariableNames(), java.util.Set.of(), schema.textConditionVariableNames(), limits);
        } catch (PricingRuleException rejected) {
            throw rejected;
        } catch (RuntimeException failure) {
            throw new PricingRuleException(PricingRuleException.Kind.INVALID_RULE,
                    "可视化规则编译校验失败", failure);
        }
        return compiled;
    }

    /** 编译 VISUAL 规则并装配为可直接参与版本编译的无参数 PricingRule。 */
    public PricingRule toPricingRule(String ruleCode, int priority,
                                    Integer visualSchemaVersion, PricingVisualRule config) {
        PricingVisualExpressions compiled = compileVisual(visualSchemaVersion, config);
        return new PricingRule(ruleCode, priority, compiled.conditionExpression(),
                compiled.distributionPriceExpression(), compiled.salesPriceExpression(), java.util.Map.of());
    }

    /** 保存、发布前校验以及草稿试算均使用隔离 Runner。 */
    public CompiledPricingRules compileDraft(List<PricingRule> rules) {
        return compile(null, rules);
    }

    /** 仅接受服务端已确认发布的版本快照；同键冷装载只执行一次，不阻塞其他版本命中。 */
    public CompiledPricingRules compilePublished(long templateVersionId, List<PricingRule> rules) {
        if (templateVersionId <= 0) {
            throw PricingRuleException.invalid("已发布模板版本编号必须为正整数");
        }
        CacheKey key = new CacheKey(templateVersionId, ENGINE_POLICY_VERSION);
        FutureTask<CompiledPricingRules> task;
        synchronized (published) {
            task = published.get(key);
            if (task == null) {
                task = new FutureTask<>(() -> compile(templateVersionId, rules));
                published.put(key, task);
                if (published.size() > limits.compiledCacheMaxSize()) {
                    // 只释放缓存引用，不清空在途调用仍在使用的 Runner 内部指令表。
                    published.pollFirstEntry();
                }
            }
        }
        task.run();
        try {
            return task.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待定价规则编译被中断", interrupted);
        } catch (ExecutionException failure) {
            synchronized (published) {
                published.remove(key, task);
            }
            // 失败编译不能污染缓存，保留原始错误类型和因果。
            if (failure.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (failure.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("定价规则编译失败", failure.getCause());
        }
    }

    /** 一个版本独占默认隔离 Runner，仅注册纯除法与文本包含函数，参数权限由 AST 保证。 */
    private CompiledPricingRules compile(Long versionId, List<PricingRule> rules) {
        if (rules == null || rules.size() > limits.maxRulesPerVersion() || rules.stream().anyMatch(Objects::isNull)) {
            throw PricingRuleException.invalid("版本规则列表为空值、含空规则或超出条数限制");
        }
        var sorted = rules.stream().sorted(Comparator.comparingInt(PricingRule::priority)).toList();
        var runner = newIsolatedRunner();
        var compiled = new ArrayList<CompiledPricingRules.Rule>(sorted.size());
        var codes = new HashSet<String>();
        var priorities = new HashSet<Integer>();
        for (var rule : sorted) {
            if (!codes.add(rule.ruleCode()) || !priorities.add(rule.priority())) {
                throw PricingRuleException.invalid("版本内规则编码与优先级必须各自唯一");
            }
            try {
                var params = rule.params().keySet();
                var condition = PricingExpressionCompiler.compile(runner, rule.conditionExpression(),
                        schema.conditionVariableNames(), params, schema.textConditionVariableNames(), limits);
                if (condition.unconditional() && rule != sorted.getLast()) {
                    throw PricingRuleException.invalid("常量 true 规则必须位于最后");
                }
                var distribution = PricingExpressionCompiler.compile(runner, rule.distributionPriceExpression(),
                        schema.priceVariableNames(), params, schema.textConditionVariableNames(), limits);
                var sales = PricingExpressionCompiler.compile(runner, rule.salesPriceExpression(),
                        schema.priceVariableNames(), params, schema.textConditionVariableNames(), limits);
                compiled.add(new CompiledPricingRules.Rule(rule, condition, distribution, sales));
            } catch (PricingRuleException rejected) {
                throw rejected;
            } catch (RuntimeException failure) {
                throw new PricingRuleException(PricingRuleException.Kind.INVALID_RULE,
                        "规则表达式语法非法：" + rule.ruleCode(), failure);
            }
        }
        return new CompiledPricingRules(scene, versionId, runner, compiled, limits.expressionTimeoutMs(), nanoTime);
    }

    private static Express4Runner newIsolatedRunner() {
        var runner = new Express4Runner(InitOptions.builder().classSupplier(name -> null)
                .interpolationMode(InterpolationMode.DISABLE).build());
        runner.addVarArgsFunction(PricingExpressionCompiler.DIVIDE_MONEY, CompiledPricingRules::divideMoney);
        runner.addVarArgsFunction(PricingExpressionCompiler.CONTAINS_TEXT, CompiledPricingRules::containsText);
        return runner;
    }
}
