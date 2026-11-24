package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 事实装载器的冻结结果。场次编码和整单数量在各个价格区之间保持一致。
 * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md §3.1、§3.3。
 */
public record PricingFactInput(PricingScene scene, Map<String, Object> conditionFacts, List<Zone> zones) {
    /** 构造时检查场景的两级事实规格，后续匹配无需再次装载业务对象。 */
    public PricingFactInput {
        PricingSceneSchema schema = PricingSceneSchema.forScene(scene);
        conditionFacts = Collections.unmodifiableMap(new HashMap<>(conditionFacts));
        schema.validateConditionFacts(conditionFacts);
        zones = List.copyOf(zones);
        for (Zone zone : zones) {
            schema.validatePriceFacts(zone.withPrices(conditionFacts));
        }
    }

    /** 内部供给标识、分区和张数用于回填结果；仅两项金额投影至脚本。无分区时保留装载方的顶层定位。 */
    public record Zone(String area, long seatCount, BigDecimal marketPrice, BigDecimal supplyPrice, String offerKey) {
        /** 每个参与计算的分区必须有正数张数，列表的候选区可各以单张计。 */
        public Zone {
            if (seatCount < 1) {
                throw new IllegalArgumentException("分区数量必须为正整数");
            }
        }

        /** 未知成本原样保留 null，确保与真实零成本可区分。 */
        private Map<String, Object> withPrices(Map<String, Object> common) {
            Map<String, Object> values = new HashMap<>(common);
            values.put(PricingSceneSchema.MARKET_PRICE, marketPrice);
            values.put(PricingSceneSchema.SUPPLY_PRICE, supplyPrice);
            return values;
        }
    }

    /** 只叠加本条规则的参数；null 视为无参数，cfg 命名空间与场景事实在注册时互斥。 */
    public Map<String, Object> conditionContextWithRuleParams(Map<String, Object> ruleParams) {
        return context(null, PricingRule.freezeParams(ruleParams));
    }

    /**
     * 公共入口复检传入分区的场景事实，允许合法的新分区；null 参数视为无参数，仅投影当前区价格。
     * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#31-request--input--output-三域上下文与多场景扩展点。
     */
    public Map<String, Object> priceContextWithRuleParams(Zone zone, Map<String, Object> ruleParams) {
        Objects.requireNonNull(zone, "价格上下文必须指定分区");
        PricingSceneSchema.forScene(scene).validatePriceFacts(zone.withPrices(conditionFacts));
        return context(zone, PricingRule.freezeParams(ruleParams));
    }

    /** 热路径仅使用 input.zones 中已校验的分区与规则构造时冻结的参数，避免逐场次、逐区重复验证。 */
    Map<String, Object> contextForRule(Zone zone, PricingRule rule) {
        return context(zone, rule.params());
    }

    /** 分区为空时仅投影场次事实，两级上下文均为调用独占的只读 Map。 */
    private Map<String, Object> context(Zone zone, Map<String, Object> frozenParams) {
        Map<String, Object> values = zone == null ? new HashMap<>(conditionFacts) : zone.withPrices(conditionFacts);
        values.putAll(frozenParams);
        return Collections.unmodifiableMap(values);
    }
}
