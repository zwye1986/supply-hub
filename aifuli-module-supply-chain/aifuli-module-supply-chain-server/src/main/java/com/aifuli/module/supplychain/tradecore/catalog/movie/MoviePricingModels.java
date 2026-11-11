package com.aifuli.module.supplychain.tradecore.catalog.movie;

import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericBatchPricingService.ProjectOverrides;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.*;
import io.swagger.v3.oas.annotations.media.Schema;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;
import java.util.List;

/** 电影模板管理与解析模型。设计见 docs/superpowers/specs/2026-11-10-movie-pricing-template-design.md §7。 */
public final class MoviePricingModels {
    private MoviePricingModels() { }

    /** 模板归属范围。 */
    public enum Scope { BUYER, PROJECT }
    /** 完整配置命中区域。 */
    public enum RegionType { NATIONAL, CITY }
    /** 草稿不生效，发布版本只读。 */
    public enum VersionStatus { DRAFT, PUBLISHED }

    /** 每个区域独立保存完整五组规则，不跨区域合并。 */
    public record RegionRule(@Schema(description = "区域类型") RegionType regionType,
                             @Schema(description = "城市编码，全国为空") String cityCode,
                             @Schema(description = "完整五组定价") PricingConfig config) { }
    /** 模板身份和乐观锁版本。 */
    public record TemplateSnapshot(@Schema(description = "模板主键") Long id,
            @Schema(description = "模板编码") String templateCode,
            @Schema(description = "模板名称") String templateName,
            @Schema(description = "归属范围") Scope scope,
            @Schema(description = "采购商主键") Long buyerId,
            @Schema(description = "项目主键") Long projectId,
            @Schema(description = "电影SPU主键") Long platformSpuId,
            @Schema(description = "当前发布版本") Long currentVersionId,
            @Schema(description = "乐观锁版本") Long version) { }
    /** 不可变发布快照或可编辑草稿。 */
    public record VersionSnapshot(@Schema(description = "版本主键") Long id,
            @Schema(description = "所属模板") Long templateId,
            @Schema(description = "模板内版本号") Integer versionNo,
            @Schema(description = "版本状态") VersionStatus status,
            @Schema(description = "完整区域规则") List<RegionRule> rules,
            @Schema(description = "发布人") Long publishedBy,
            @Schema(description = "发布时间") LocalDateTime publishedAt) { }
    /** 当前发布版本与全部草稿。 */
    public record TemplateDetail(@Schema(description = "模板身份") TemplateSnapshot template,
            @Schema(description = "当前发布版本，未发布为空") VersionSnapshot currentVersion,
            @Schema(description = "草稿列表") List<VersionSnapshot> drafts) { }
    /** 专属绑定与实际生效来源分别表达。 */
    public record ResolvedPricing(@JsonInclude(JsonInclude.Include.ALWAYS)
            @Schema(description = "项目专属模板主键，继承时为空") Long projectTemplateId,
            @Schema(description = "实际生效模板，scope表示来源") TemplateSnapshot template,
            @Schema(description = "实际生效版本主键") Long templateVersionId,
            @Schema(description = "实际生效版本号") Integer versionNo,
            @Schema(description = "完整全国配置") PricingConfig nationalConfig) { }
    /** 保存完整草稿，已有模板必须精确匹配期望版本。 */
    public record DraftCommand(@Schema(description = "作用域") Scope scope,
            @Schema(description = "采购商主键") Long buyerId,
            @Schema(description = "项目主键") Long projectId,
            @Schema(description = "电影SPU主键") Long platformSpuId,
            @Schema(description = "模板名称") String templateName,
            @Schema(description = "期望乐观锁版本，新建为空") Long expectedVersion,
            @Schema(description = "待修改草稿，新增草稿为空") Long draftVersionId,
            @Schema(description = "完整区域规则") List<RegionRule> rules) { }
    /** 发布指定草稿。 */
    public record PublishCommand(@Schema(description = "模板主键") Long templateId,
            @Schema(description = "草稿版本主键") Long draftVersionId,
            @Schema(description = "期望乐观锁版本") Long expectedVersion) { }
    /** 全国快捷编辑保留城市规则，首次项目专属复制上级完整快照。 */
    public record NationalCommand(@Schema(description = "作用域") Scope scope,
            @Schema(description = "采购商主键") Long buyerId,
            @Schema(description = "项目主键") Long projectId,
            @Schema(description = "电影SPU主键") Long platformSpuId,
            @Schema(description = "模板名称") String templateName,
            @Schema(description = "期望乐观锁版本，新建为空") Long expectedVersion,
            @Schema(description = "全国配置覆盖") ProjectOverrides pricing) { }
    /** 仅使用管理端显式提供的价格基数试算。 */
    public record PreviewCommand(@Schema(description = "作用域") Scope scope,
            @Schema(description = "采购商主键") Long buyerId,
            @Schema(description = "项目主键") Long projectId,
            @Schema(description = "电影SPU主键") Long platformSpuId,
            @Schema(description = "指定本来源版本，省略则当前生效") Long templateVersionId,
            @Schema(description = "城市编码") String cityCode,
            @Schema(description = "显式价格基数，单位分") PriceDependencies dependencies,
            @Schema(description = "票数") long quantity) { }
    /** 单票先舍入到分，服务费基于整单销售小计；缺价时整单金额为空。 */
    public record PreviewResult(@Schema(description = "实际来源") ResolvedPricing resolved,
            @Schema(description = "试算版本") Long templateVersionId,
            @Schema(description = "命中区域类型") RegionType matchedRegionType,
            @Schema(description = "命中城市，全国为空") String matchedCityCode,
            @Schema(description = "单票计算及利润隐藏结果") PricingResult unitPricing,
            @Schema(description = "票数") long quantity,
            @Schema(description = "分销小计，分") Long distributionSubtotalCents,
            @Schema(description = "销售小计，分") Long salesSubtotalCents,
            @Schema(description = "整单服务费，分") Long serviceFeeCents,
            @Schema(description = "销售小计加整单服务费，分") Long payableCents) { }
}
