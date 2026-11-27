package com.aifuli.module.supplychain.tradecore.catalog.movie;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MoviePricingExpressionRuleDO;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.RuleDraft;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.RuleMode;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.RuleSnapshot;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicAncillaryConfig;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicTaxMetadata;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingRuleEngine;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingRuleException;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingSceneSchema;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualExpressions;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRuleCompiler;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_RULE_INVALID;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_VERSION_INVALID;

/**
 * 将模板规则原稿转换为电影配置快照。写入阶段共用内核校验，读取阶段只解码各版本保存的字段。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#34-可视化条件组与手写表达式。
 */
final class MoviePricingTemplateRules {
    /** 规则名称长度对应 sc_movie_pricing_expression_rule.rule_name。 */
    private static final int MAX_RULE_NAME_LENGTH = 128;

    private MoviePricingTemplateRules() { }

    /** 校验请求模式互斥，VISUAL 三式只从服务器端编译产生。 */
    static List<RuleSnapshot> forDraft(List<RuleDraft> drafts, PricingRuleEngine engine,
                                       TaxRateDictionaryAdapter taxDictionary) {
        requireRuleList(drafts, engine);
        List<RuleSnapshot> rules = new ArrayList<>(drafts.size());
        for (RuleDraft draft : drafts) {
            if (draft.ruleMode() == null || draft.priority() == null) {
                throw exception(MOVIE_PRICING_RULE_INVALID, "规则录入方式及优先级不能为空");
            }
            requireRuleName(draft.ruleName());
            try {
                DynamicAncillaryConfig ancillary = MoviePricingJson.decodeAncillary(
                        draft.serviceFeeRule(), draft.hideRule(), draft.taxMetadata());
                boolean hasVisual = draft.visualConfig() != null && !draft.visualConfig().isNull();
                PricingVisualExpressions expressions;
                if (draft.ruleMode() == RuleMode.VISUAL) {
                    if (!hasVisual || draft.conditionExpression() != null || draft.distributionPriceExpression() != null
                            || draft.salesPriceExpression() != null) {
                        throw exception(MOVIE_PRICING_RULE_INVALID, "可视化模式仅接受原稿和可视化版本号");
                    }
                    expressions = compileVisual(engine, draft.visualSchemaVersion(), draft.visualConfig());
                } else {
                    if (hasVisual || draft.visualSchemaVersion() != null) {
                        throw exception(MOVIE_PRICING_RULE_INVALID, "手写模式仅接受三条表达式");
                    }
                    expressions = new PricingVisualExpressions(draft.conditionExpression(),
                            draft.distributionPriceExpression(), draft.salesPriceExpression());
                }
                rules.add(snapshot(draft.ruleCode(), draft.ruleName(), draft.priority(), draft.ruleMode(),
                        draft.visualSchemaVersion(), hasVisual ? draft.visualConfig() : null, expressions, ancillary));
            } catch (JsonProcessingException | IllegalArgumentException ex) {
                throw rejected("可视化条件、公式或附属配置字段非法", ex);
            } catch (PricingRuleException ex) {
                throw rejected(ex.getMessage(), ex);
            }
        }
        return validateAndFreezeTax(rules, engine, taxDictionary);
    }

    /** 发布重新从库存原稿生成 VISUAL 三式，手写文本逐字保留。 */
    static List<RuleSnapshot> forPublication(List<RuleSnapshot> stored, PricingRuleEngine engine,
                                             TaxRateDictionaryAdapter taxDictionary) {
        requireRuleList(stored, engine);
        List<RuleSnapshot> rules = new ArrayList<>(stored.size());
        for (RuleSnapshot rule : stored) {
            if (rule.ruleMode() == RuleMode.EXPRESSION) {
                rules.add(rule);
                continue;
            }
            try {
                JsonNode original = rule.visualConfig();
                var expressions = compileVisual(engine, rule.visualSchemaVersion(), original);
                rules.add(snapshot(rule.ruleCode(), rule.ruleName(), rule.priority(), rule.ruleMode(),
                        rule.visualSchemaVersion(), original, expressions, rule.ancillaryConfig()));
            } catch (JsonProcessingException | IllegalArgumentException ex) {
                throw rejected("草稿可视化原稿无法重新编译", ex);
            } catch (PricingRuleException ex) {
                throw rejected(ex.getMessage(), ex);
            }
        }
        return validateAndFreezeTax(rules, engine, taxDictionary);
    }

    /** 内核校验整个版本的两级白名单、唯一性及兜底优先级，通过后再刷新税务标签。 */
    private static List<RuleSnapshot> validateAndFreezeTax(List<RuleSnapshot> rules, PricingRuleEngine engine,
                                                          TaxRateDictionaryAdapter taxDictionary) {
        try {
            engine.compileDraft(rules.stream().map(RuleSnapshot::expressionRule).toList());
        } catch (PricingRuleException ex) {
            throw rejected(ex.getMessage(), ex);
        }

        // 同次保存或发布，同一税率编码只读一次字典，空规则集无需查字典。
        Map<String, String> labels = new HashMap<>();
        return rules.stream().sorted(Comparator.comparingInt(RuleSnapshot::priority)).map(rule -> {
            DynamicTaxMetadata tax = rule.taxMetadata();
            String label = labels.computeIfAbsent(tax.taxRateCode(), code -> requireTaxLabel(taxDictionary, code));
            return new RuleSnapshot(rule.ruleCode(), rule.ruleName(), rule.priority(), rule.ruleMode(),
                    rule.visualSchemaVersion(), rule.visualConfig(), rule.conditionExpression(),
                    rule.distributionPriceExpression(), rule.salesPriceExpression(), rule.serviceFeeRule(),
                    rule.hideRule(), new DynamicTaxMetadata(tax.taxIncluded(), tax.taxRateCode(), label));
        }).toList();
    }

    private static String requireTaxLabel(TaxRateDictionaryAdapter dictionary, String taxRateCode) {
        try {
            String label = dictionary.requireEnabledLabel(taxRateCode);
            if (label == null || label.isBlank()) {
                throw new IllegalArgumentException("启用的税率缺少标签");
            }
            return label;
        } catch (IllegalArgumentException ex) {
            throw rejected("税率编码未启用或缺少字典标签", ex);
        }
    }

    /** 从持久化快照读取原稿和固化文本，历史读取无需查税率字典或重编三式。 */
    static RuleSnapshot fromRow(MoviePricingExpressionRuleDO row, PricingSceneSchema schema) {
        try {
            RuleMode mode = RuleMode.valueOf(row.getRuleMode());
            JsonNode visual = null;
            if (mode == RuleMode.VISUAL) {
                if (!Objects.equals(row.getVisualSchemaVersion(), PricingVisualRule.CURRENT_SCHEMA_VERSION)) {
                    throw new IllegalArgumentException("可视化配置结构版本不支持");
                }
                visual = MoviePricingJson.readVisual(row.getVisualConfigJson());
                MoviePricingJson.decodeVisual(visual, schema);
            } else if (row.getVisualSchemaVersion() != null || row.getVisualConfigJson() != null) {
                throw new IllegalArgumentException("手写规则含可视化配置");
            }
            checkStoredFields(row);
            var ancillary = MoviePricingJson.readAncillary(row.getAncillaryConfigJson());
            if (ancillary.taxMetadata().taxRateLabel() == null || ancillary.taxMetadata().taxRateLabel().isBlank()) {
                throw new IllegalArgumentException("税务快照缺少字典标签");
            }
            var expressions = new PricingVisualExpressions(row.getConditionExpression(),
                    row.getDistributionPriceExpression(), row.getSalesPriceExpression());
            var rule = snapshot(row.getRuleCode(), row.getRuleName(), row.getPriority(), mode,
                    row.getVisualSchemaVersion(), visual, expressions, ancillary);
            rule.expressionRule();
            return rule;
        } catch (JsonProcessingException | IllegalArgumentException | PricingRuleException ex) {
            var failure = exception(MOVIE_PRICING_VERSION_INVALID);
            failure.initCause(ex);
            throw failure;
        }
    }

    /** 编译器生成文本，整版 AST 统一在 compileDraft 中执行一次。 */
    private static PricingVisualExpressions compileVisual(PricingRuleEngine engine, Integer schemaVersion,
                                                           JsonNode visual) throws JsonProcessingException {
        return PricingVisualRuleCompiler.compile(engine.schema(), schemaVersion,
                MoviePricingJson.decodeVisual(visual, engine.schema()), engine.limits());
    }

    private static void requireRuleList(List<?> rules, PricingRuleEngine engine) {
        if (rules == null || rules.size() > engine.limits().maxRulesPerVersion() || rules.stream().anyMatch(Objects::isNull)) {
            throw exception(MOVIE_PRICING_RULE_INVALID, "规则列表不能为空值、包含空项或超过条数上限");
        }
    }

    private static void requireRuleName(String name) {
        if (name == null || name.isBlank() || name.codePointCount(0, name.length()) > MAX_RULE_NAME_LENGTH) {
            throw exception(MOVIE_PRICING_RULE_INVALID, "规则名称缺失或超出长度上限");
        }
    }

    private static void checkStoredFields(MoviePricingExpressionRuleDO row) {
        if (row.getPriority() == null || row.getRuleName() == null || row.getRuleName().isBlank()
                || missingText(row.getConditionExpression()) || missingText(row.getDistributionPriceExpression())
                || missingText(row.getSalesPriceExpression())) {
            throw new IllegalArgumentException("规则身份或固化表达式缺失");
        }
    }

    private static boolean missingText(String text) {
        return text == null || text.isBlank();
    }

    /** 业务错误保留因果，由入口统一记录，不输出配置 JSON。 */
    private static ServiceException rejected(String reason, Throwable cause) {
        var failure = exception(MOVIE_PRICING_RULE_INVALID, reason);
        failure.initCause(cause);
        return failure;
    }

    private static RuleSnapshot snapshot(String code, String name, int priority, RuleMode mode,
                                         Integer visualVersion, JsonNode visual, PricingVisualExpressions expressions,
                                         DynamicAncillaryConfig ancillary) {
        return new RuleSnapshot(code, name, priority, mode, visualVersion, visual, expressions.conditionExpression(),
                expressions.distributionPriceExpression(), expressions.salesPriceExpression(), ancillary.serviceFeeRule(),
                ancillary.hideRule(), ancillary.taxMetadata());
    }
}
