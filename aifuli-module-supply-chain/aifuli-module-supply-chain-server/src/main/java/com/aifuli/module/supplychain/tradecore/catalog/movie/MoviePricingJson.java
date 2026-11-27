package com.aifuli.module.supplychain.tradecore.catalog.movie;

import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.DraftCommand;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.PublishCommand;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicAncillaryConfig;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicHideRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicServiceFeeRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicTaxMetadata;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingConditionOperator;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingRuleException;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingSceneSchema;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVariableType;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.ConditionGroup;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.ConditionLeaf;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.ConditionMode;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.FormulaMode;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.LogicalJoin;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.PriceFormula;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.exc.ValueInstantiationException;
import com.fasterxml.jackson.databind.type.LogicalType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_RULE_INVALID;

/**
 * 电影定价专用 JSON 协议。直接读取正文以检测重复字段并保留录入文本，持久化往返保留十进制精度。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#23-json-列协议与持久化边界。
 */
public final class MoviePricingJson {
    private static final ObjectMapper JSON = createMapper();

    private MoviePricingJson() { }

    /** 固定电影定价协议，应用全局 Jackson 配置继续服务其它接口。 */
    private static ObjectMapper createMapper() {
        ObjectMapper mapper = new ObjectMapper()
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                        DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,
                        DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                        DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                        DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS);
        mapper.coercionConfigFor(LogicalType.Textual)
                .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
        return mapper;
    }

    /** 解码草稿写入命令，嵌套配置留待规则校验器根据模式严格解析。 */
    public static DraftCommand readDraft(byte[] body) {
        return readCommand(body, DraftCommand.class);
    }

    /** 解码发布请求，严格拒绝数字字符串、非整数版本与未知字段。 */
    public static PublishCommand readPublish(byte[] body) {
        return readCommand(body, PublishCommand.class);
    }

    private static <T> T readCommand(byte[] body, Class<T> type) {
        try {
            T command = JSON.readValue(body, type);
            if (command == null) {
                throw new IllegalArgumentException("请求体必须为对象");
            }
            return command;
        } catch (IOException | IllegalArgumentException ex) {
            var failure = exception(MOVIE_PRICING_RULE_INVALID, "请求 JSON 字段或类型不符合模板协议");
            failure.initCause(ex);
            throw failure;
        }
    }

    /** 读取持久化的可视化原稿，保留数组顺序及数值类型。 */
    static JsonNode readVisual(String encoded) throws JsonProcessingException {
        return requireObject(JSON.readTree(encoded));
    }

    /** 将原稿解码为 T03 模型，因子目录决定 JSON 数字应作为长整数还是精确十进制值。 */
    static PricingVisualRule decodeVisual(JsonNode original, PricingSceneSchema schema) throws JsonProcessingException {
        VisualFields visual = JSON.treeToValue(requireObject(original), VisualFields.class);
        List<ConditionGroup> groups = null;
        if (visual.groups() != null) {
            groups = new ArrayList<>(visual.groups().size());
            for (GroupFields group : visual.groups()) {
                if (group == null || group.conditions() == null) {
                    throw new IllegalArgumentException("条件组或条件列表缺失");
                }
                List<ConditionLeaf> leaves = new ArrayList<>(group.conditions().size());
                for (LeafFields leaf : group.conditions()) {
                    leaves.add(decodeLeaf(leaf, schema));
                }
                groups.add(new ConditionGroup(group.join(), leaves));
            }
        }
        return new PricingVisualRule(visual.conditionMode(), visual.groupJoin(), groups,
                decodeFormula(visual.distributionFormula()), decodeFormula(visual.salesFormula()));
    }

    /** 条件叶子按目录保留真实类型，多选项按收到的顺序交给引擎。 */
    private static ConditionLeaf decodeLeaf(LeafFields leaf, PricingSceneSchema schema) {
        var factor = leaf == null || leaf.field() == null ? null : schema.variable(leaf.field());
        if (factor == null || leaf.value() == null || leaf.value().isNull()) {
            throw new IllegalArgumentException("条件因子或取值缺失，或因子未注册");
        }
        JsonNode node = leaf.value();
        if (!node.isArray()) {
            return new ConditionLeaf(leaf.field(), leaf.op(), decodeScalar(node, factor.type()));
        }
        List<Object> values = new ArrayList<>(node.size());
        for (JsonNode item : node) {
            values.add(decodeScalar(item, factor.type()));
        }
        return new ConditionLeaf(leaf.field(), leaf.op(), values);
    }

    private static Object decodeScalar(JsonNode value, PricingVariableType type) {
        Object scalar = switch (type) {
            case STRING -> value.isTextual() ? value.textValue() : null;
            case LONG -> value.isIntegralNumber() && value.canConvertToLong() ? value.longValue() : null;
            case DECIMAL -> value.isNumber() ? value.decimalValue() : null;
            case BOOLEAN -> value.isBoolean() ? value.booleanValue() : null;
        };
        if (scalar == null) {
            throw new IllegalArgumentException("条件取值类型与因子目录不匹配");
        }
        return scalar;
    }

    /** 直取市场价仅接受 mode 键，避免未参与计算的参数进入原稿。 */
    private static PriceFormula decodeFormula(JsonNode node) throws JsonProcessingException {
        PriceFormula formula = JSON.treeToValue(requireObject(node), PriceFormula.class);
        if (formula.mode() == FormulaMode.DIRECT_MARKET_PRICE && node.size() != 1) {
            throw new IllegalArgumentException("直接市场价公式只允许填写模式");
        }
        return formula;
    }

    /** 使用 T04 不可变值对象校验服务费、隐藏阈值与税务。 */
    static DynamicAncillaryConfig decodeAncillary(JsonNode fee, JsonNode hide, JsonNode tax) throws JsonProcessingException {
        if (!requireObject(fee).path("hideCopy").isBoolean()) {
            throw new IllegalArgumentException("服务费必须显式提供是否隐藏文案");
        }
        try {
            return new DynamicAncillaryConfig(DynamicAncillaryConfig.VERSION,
                    JSON.treeToValue(fee, DynamicServiceFeeRule.class),
                    JSON.treeToValue(requireObject(hide), DynamicHideRule.class),
                    JSON.treeToValue(requireObject(tax), DynamicTaxMetadata.class));
        } catch (ValueInstantiationException wrapped) {
            // 领域构造器的中文原因可回显；其余映射错误继续按严格 JSON 协议处理。
            if (wrapped.getCause() instanceof PricingRuleException rejected) {
                throw rejected;
            }
            throw wrapped;
        }
    }

    /** 从版本读取三组附属配置，按存储协议版本解码。 */
    static DynamicAncillaryConfig readAncillary(String encoded) throws JsonProcessingException {
        AncillaryFields fields = JSON.readValue(encoded, AncillaryFields.class);
        if (fields == null || fields.ancillarySchemaVersion() != DynamicAncillaryConfig.VERSION) {
            throw new IllegalArgumentException("附属配置结构版本不支持");
        }
        return decodeAncillary(fields.serviceFeeRule(), fields.hideRule(), fields.taxMetadata());
    }

    /** 读取五组基础公式快照，必须显式保存服务费的文案开关，字段值由 T04 配置模型校验。 */
    static DynamicPricingConfig readBaseConfig(String encoded) throws JsonProcessingException {
        JsonNode config = requireObject(JSON.readTree(encoded));
        if (!config.path("serviceFeeRule").path("hideCopy").isBoolean()) {
            throw new IllegalArgumentException("服务费必须显式提供是否隐藏文案");
        }
        return JSON.treeToValue(config, DynamicPricingConfig.class);
    }

    /** 仅编码通过规则校验的原稿或定价配置。 */
    static String write(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("电影定价配置序列化失败", ex);
        }
    }

    private static JsonNode requireObject(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("规则配置必须为 JSON 对象");
        }
        return node;
    }

    /** v1 可视化 JSON 字段，叶子的 op 与纯域的 operator 分开映射。 */
    private record VisualFields(ConditionMode conditionMode, LogicalJoin groupJoin, List<GroupFields> groups,
                                JsonNode distributionFormula, JsonNode salesFormula) { }
    private record GroupFields(LogicalJoin join, List<LeafFields> conditions) { }
    private record LeafFields(String field, PricingConditionOperator op, JsonNode value) { }

    /** v1 附属 JSON 字段。 */
    private record AncillaryFields(int ancillarySchemaVersion, JsonNode serviceFeeRule, JsonNode hideRule,
                                   JsonNode taxMetadata) { }
}
