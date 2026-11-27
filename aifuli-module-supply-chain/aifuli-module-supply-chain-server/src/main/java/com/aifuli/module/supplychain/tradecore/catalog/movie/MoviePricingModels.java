package com.aifuli.module.supplychain.tradecore.catalog.movie;

import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicAncillaryConfig;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicHideRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicServiceFeeRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicTaxMetadata;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingRule;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 电影定价模板写入命令及版本快照，包含项目商品当前基础公式的只读投影。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#71-接口一管理端配置项目基础公式与-preview-试算。
 */
public final class MoviePricingModels {
    private MoviePricingModels() { }

    /** 模板作用域。 */
    public enum Scope { BUYER, PROJECT }

    /** 版本状态。 */
    public enum VersionStatus { DRAFT, PUBLISHED }

    /** 规则录入方式。 */
    public enum RuleMode { VISUAL, EXPRESSION }

    /** 保存草稿的完整请求，规则数组允许为空。 */
    public record DraftCommand(
            @Schema(description = "作用域：BUYER采购商，PROJECT项目") Scope scope,
            @Schema(description = "采购商主键，逻辑引用采购商") Long buyerId,
            @Schema(description = "项目主键，采购商模板为空") Long projectId,
            @Schema(description = "平台SPU主键，逻辑引用sc_platform_spu.id") Long platformSpuId,
            @Schema(description = "模板名称") String templateName,
            @Schema(description = "期望乐观锁版本号，新建为空") Long expectedVersion,
            @Schema(description = "待编辑的草稿版本主键，新草稿为空") Long draftVersionId,
            @Schema(description = "完整草稿规则数组，允许为空数组") List<RuleDraft> rules) { }

    /** 原始规则配置。嵌套 JSON 由电影配置协议严格解码，再进入内核校验。 */
    public record RuleDraft(
            @Schema(description = "规则业务编码，模板版本内唯一") String ruleCode,
            @Schema(description = "规则展示名称") String ruleName,
            @Schema(description = "规则匹配优先级，正整数，数值越小越先匹配，模板版本内唯一") Integer priority,
            @Schema(description = "规则录入方式：VISUAL可视化条件组，EXPRESSION手写表达式") RuleMode ruleMode,
            @Schema(description = "可视化配置结构版本号，VISUAL模式为1，EXPRESSION模式为空") Integer visualSchemaVersion,
            @Schema(description = "可视化条件组与两项单票公式配置JSON，VISUAL模式为对象，EXPRESSION模式为空") JsonNode visualConfig,
            @Schema(description = "QLExpress条件表达式，返回Boolean，仅允许场次与订单级白名单变量") String conditionExpression,
            @Schema(description = "QLExpress单票分销价表达式，返回数值，单位人民币元") String distributionPriceExpression,
            @Schema(description = "QLExpress单票销售价表达式，返回数值，单位人民币元") String salesPriceExpression,
            @Schema(implementation = DynamicServiceFeeRule.class) JsonNode serviceFeeRule,
            @Schema(implementation = DynamicHideRule.class) JsonNode hideRule,
            @Schema(implementation = DynamicTaxMetadata.class) JsonNode taxMetadata) { }

    /** 发布请求由路径定位模板，发布人取服务端登录身份。 */
    public record PublishCommand(
            @Schema(description = "待发布的草稿版本主键") Long draftVersionId,
            @Schema(description = "期望乐观锁版本号") Long expectedVersion) { }

    /** 已固化的规则配置，原稿保留分组及多选顺序。 */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record RuleSnapshot(String ruleCode, String ruleName, int priority, RuleMode ruleMode,
                               Integer visualSchemaVersion, JsonNode visualConfig, String conditionExpression,
                               String distributionPriceExpression, String salesPriceExpression,
                               DynamicServiceFeeRule serviceFeeRule, DynamicHideRule hideRule,
                               DynamicTaxMetadata taxMetadata) {
        public RuleSnapshot {
            visualConfig = visualConfig == null ? null : visualConfig.deepCopy();
        }

        /** 拷贝可变的 Jackson 节点，避免调用方修改已经读取的版本快照。 */
        @Override
        public JsonNode visualConfig() {
            return visualConfig == null ? null : visualConfig.deepCopy();
        }

        /** 只把固化的三条表达式传给引擎，附属配置由唯一命中规则提供。 */
        public PricingRule expressionRule() {
            return new PricingRule(ruleCode, priority, conditionExpression, distributionPriceExpression,
                    salesPriceExpression, Map.of());
        }

        /** 取完整附属配置供持久化和动态金额计算使用。 */
        public DynamicAncillaryConfig ancillaryConfig() {
            return new DynamicAncillaryConfig(DynamicAncillaryConfig.VERSION, serviceFeeRule, hideRule, taxMetadata);
        }
    }

    /** 模板身份及乐观锁版本。 */
    public record TemplateSnapshot(
            @Schema(description = "电影定价模板主键") Long id,
            @Schema(description = "模板业务编码") String templateCode,
            @Schema(description = "模板名称") String templateName,
            @Schema(description = "作用域：BUYER采购商，PROJECT项目") Scope scope,
            @Schema(description = "采购商主键，逻辑引用采购商") Long buyerId,
            @Schema(description = "项目主键，采购商模板为空") Long projectId,
            @Schema(description = "平台SPU主键，逻辑引用sc_platform_spu.id") Long platformSpuId,
            @Schema(description = "当前已发布版本主键，空表示尚未发布") Long currentVersionId,
            @Schema(description = "乐观锁版本号") Long version) { }

    /** 历史索引及指定版本共享的版本元数据。 */
    public record PublishedVersion(Long id, Integer versionNo, VersionStatus status, Integer schemaVersion,
                                   Long publishedBy, LocalDateTime publishedAt) { }

    /** 指定草稿或已发布版本的完整只读快照。 */
    public record VersionSnapshot(
            @Schema(description = "电影定价模板版本主键") Long id,
            @Schema(description = "模板主键，逻辑引用sc_movie_pricing_template.id") Long templateId,
            @Schema(description = "模板内版本号，从1递增") Integer versionNo,
            @Schema(description = "版本状态：DRAFT草稿，PUBLISHED已发布") VersionStatus status,
            @Schema(description = "定价配置结构版本号，当前固定为1") Integer schemaVersion,
            @Schema(description = "按优先级排列的完整规则") List<RuleSnapshot> rules,
            @Schema(description = "发布人用户ID，草稿为空") Long publishedBy,
            @Schema(description = "发布时间，Asia/Shanghai，草稿为空") LocalDateTime publishedAt) {
        public VersionSnapshot {
            rules = List.copyOf(rules);
        }
    }

    /** 模板详情包含当前发布版、工作草稿和已发布历史索引。 */
    public record TemplateDetail(TemplateSnapshot template, VersionSnapshot currentVersion,
                                 List<VersionSnapshot> drafts, List<PublishedVersion> publishedVersions) { }

    /** 保存草稿只返回当次写入版本与下次写入需要的乐观锁。 */
    public record DraftSaved(String templateCode, Long version, DraftVersion draftVersion) { }

    /** 草稿回显不需要发布审计字段。 */
    public record DraftVersion(Long id, Integer versionNo, VersionStatus status, Integer schemaVersion,
                               List<RuleSnapshot> rules) { }

    /** 既有商品列表使用的生效模板摘要，项目专属模板主键在继承时为空。 */
    public record ResolvedPricing(@JsonInclude(JsonInclude.Include.ALWAYS) Long projectTemplateId,
                                  TemplateSnapshot template, Long templateVersionId, Integer versionNo) { }

    /**
     * 项目电影商品的当前基础公式及版本。未配置时，配置和当前版本字段为空。
     * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#t06-项目基础公式版本生命周期。
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ProjectBasePricing(
            @Schema(description = "项目商品稳定业务编码") String listingCode,
            @Schema(description = "平台电影SPU主键，逻辑引用sc_platform_spu.id") Long platformSpuId,
            @Schema(description = "平台SKU业务编码") String platformSkuCode,
            @Schema(description = "是否已配置基础公式") boolean configured,
            @Schema(description = "项目电影商品基础定价主键") Long pricingId,
            @Schema(description = "乐观锁版本号") Long version,
            @Schema(description = "当前生效基础公式版本主键，逻辑引用sc_movie_project_pricing_version.id，空表示未配置")
            Long currentVersionId,
            @Schema(description = "公式版本号，从1递增") Integer currentVersionNo,
            @Schema(description = "完整五组基础定价配置（含分销公式、销售公式、服务费、利润隐藏与税务快照）")
            DynamicPricingConfig config,
            @Schema(description = "发布人用户ID") Long publishedBy,
            @Schema(description = "发布时间，Asia/Shanghai") LocalDateTime publishedAt) { }
}
