package com.aifuli.module.supplychain.interfaceapi.admin;

import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.*;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingService;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.PriceDependencies;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.PricingConfig;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_USE_TEMPLATE;
import io.swagger.v3.oas.annotations.Operation;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_USE_TEMPLATE;
import io.swagger.v3.oas.annotations.media.Schema;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_USE_TEMPLATE;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static com.aifuli.framework.common.pojo.CommonResult.success;
import static com.aifuli.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static com.aifuli.module.supplychain.interfaceapi.admin.SupplyChainAdminPermissions.*;

/**
 * 电影模板管理与管理端试算入口。采购商默认与项目专属共用模板及版本，不产生独立报价记录。
 * 操作人只取登录态，归属、选品和发布并发校验统一在应用服务完成，Controller 不访问持久化层。
 * 设计见 docs/superpowers/specs/2026-11-10-movie-pricing-template-design.md#75-管理端-http-与试算。
 */
@Tag(name = "管理后台 - 电影定价模板")
@RestController
@RequestMapping("/supply-chain/movie/pricing")
@Validated
@RequiredArgsConstructor
public class MoviePricingAdminController {

    /** 电影模板生命周期、继承解析与纯金额计算的统一应用入口。 */
    private final MoviePricingService service;

    /** 按确定采购商查询模板，项目及电影 SPU 可进一步收窄范围。 */
    @GetMapping("/templates")
    @PreAuthorize(MOVIE_PRICING_QUERY_EXPRESSION)
    @Operation(summary = "查询采购商及项目电影模板")
    public CommonResult<List<TemplateDetail>> list(@RequestParam @Positive Long buyerId,
                                                   @RequestParam(required = false) @Positive Long projectId,
                                                   @RequestParam(required = false) @Positive Long platformSpuId) {
        return success(service.listTemplates(buyerId, projectId, platformSpuId));
    }

    /** 查询同一模板的当前发布版本与草稿，读取不会触发规则重算或发布。 */
    @GetMapping("/templates/{templateCode}")
    @PreAuthorize(MOVIE_PRICING_QUERY_EXPRESSION)
    @Operation(summary = "查询电影模板及版本详情")
    public CommonResult<TemplateDetail> detail(@PathVariable String templateCode) {
        return success(service.getDetailByCode(templateCode));
    }

    /** 保存完整草稿；草稿不会改变项目当前规则来源。 */
    @PostMapping("/templates/drafts")
    @PreAuthorize(MOVIE_PRICING_UPDATE_EXPRESSION)
    @Operation(summary = "保存电影模板草稿")
    public CommonResult<TemplateDetail> saveDraft(@Valid @RequestBody DraftRequest request) {
        List<RegionRule> rules = request.rules().stream()
                .map(rule -> new RegionRule(rule.regionType(), rule.cityCode(), rule.config())).toList();
        return success(service.saveDraft(new DraftCommand(request.scope(), request.buyerId(), request.projectId(),
                request.platformSpuId(), request.templateName(), request.expectedVersion(), request.draftVersionId(),
                rules), getLoginUserId()));
    }

    /** 按模板业务编码发布指定草稿，陈旧编辑版本由服务拒绝。 */
    @PostMapping("/templates/{templateCode}/publish")
    @PreAuthorize(MOVIE_PRICING_UPDATE_EXPRESSION)
    @Operation(summary = "发布电影模板草稿")
    public CommonResult<TemplateDetail> publish(@PathVariable String templateCode,
                                               @Valid @RequestBody PublishRequest request) {
        return success(service.publishByCode(templateCode, request.draftVersionId(), request.expectedVersion(),
                getLoginUserId()));
    }

    /** 新版已废止；保留路径仅返回明确业务拒绝，不再写区域规则表。 */
    @Deprecated(forRemoval = true)
    /** 采购商快捷入口只替换全国规则，已有城市例外保留在新发布版本中。 */
    @PutMapping("/buyers/{buyerCode}/spus/{spuId}/national")
    @PreAuthorize(MOVIE_PRICING_UPDATE_EXPRESSION)
    @Operation(summary = "保存并发布采购商电影全国定价")
    public CommonResult<TemplateDetail> saveBuyerNational(@PathVariable String buyerCode,
                                                          @PathVariable @Positive Long spuId,
                                                          @Valid @RequestBody NationalRequest request) {
        throw com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception(MOVIE_PRICING_USE_TEMPLATE);
    }

    /** 新版已废止；保留路径仅返回明确业务拒绝，不再写区域规则表。 */
    @Deprecated(forRemoval = true)
    /** 项目首次专属价复制上级完整模板；之后只修改项目自己的全国规则。 */
    @PutMapping("/projects/{projectCode}/spus/{spuId}/national")
    @PreAuthorize(MOVIE_PRICING_UPDATE_EXPRESSION)
    @Operation(summary = "保存并发布项目电影专属全国定价")
    public CommonResult<TemplateDetail> saveProjectNational(@PathVariable String projectCode,
                                                            @PathVariable @Positive Long spuId,
                                                            @Valid @RequestBody NationalRequest request) {
        throw com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception(MOVIE_PRICING_USE_TEMPLATE);
    }

    /** 专属引用为空时仍返回实际生效的采购商模板，两个含义不能混为同一字段。 */
    @GetMapping("/projects/{projectCode}/spus/{spuId}")
    @PreAuthorize(MOVIE_PRICING_QUERY_EXPRESSION)
    @Operation(summary = "查询项目电影专属绑定与实际生效模板")
    public CommonResult<ResolvedPricing> resolve(@PathVariable String projectCode,
                                                 @PathVariable @Positive Long spuId) {
        return success(service.resolveProjectPricingByCode(projectCode, spuId));
    }

    /** 仅管理端提供显式模拟基数，不把本接口输出当作真实场次成交报价。 */
    @PostMapping("/preview")
    @PreAuthorize(MOVIE_PRICING_QUERY_EXPRESSION)
    @Operation(summary = "电影模板价格试算，不保存报价")
    public CommonResult<PreviewResult> preview(@Valid @RequestBody PreviewRequest request) {
        PriceDependencies dependencies = new PriceDependencies(request.marketPriceCents(),
                request.suggestedSalePriceCents(), request.supplyPriceCents());
        return success(service.preview(new PreviewCommand(request.scope(), request.buyerId(), request.projectId(),
                request.platformSpuId(), request.templateVersionId(), request.cityCode(), dependencies,
                request.quantity())));
    }

    /** 全国或城市的完整五组配置；字段语义对应三表迁移的区域及配置 COMMENT。 */
    public record RuleRequest(
            @NotNull @Schema(description = "区域类型：NATIONAL全国，CITY城市") RegionType regionType,
            @Size(max = 64) @Schema(description = "城市编码，全国规则为空") String cityCode,
            @NotNull @Schema(description = "完整五组定价配置JSON") PricingConfig config) { }

    /** 作用域和真实电影 SPU 定位模板，不通过模板名称或供应商推断身份。 */
    public record DraftRequest(
            @NotNull @Schema(description = "作用域：BUYER采购商，PROJECT项目") Scope scope,
            @NotNull @Positive @Schema(description = "采购商主键，逻辑引用采购商") Long buyerId,
            @Positive @Schema(description = "项目主键，采购商模板为空") Long projectId,
            @NotNull @Positive @Schema(description = "平台SPU主键，逻辑引用sc_platform_spu.id") Long platformSpuId,
            @Size(max = 255) @Schema(description = "模板名称；省略时使用归属主体生成默认名称") String templateName,
            @PositiveOrZero @Schema(description = "期望乐观锁版本号；新建模板为空，已有模板必填") Long expectedVersion,
            @Positive @Schema(description = "待编辑的草稿版本主键；新草稿为空") Long draftVersionId,
            @NotEmpty @Schema(description = "完整全国及城市规则，必须包含一条全国兜底")
            List<@NotNull @Valid RuleRequest> rules) { }

    /** 发布只接收草稿和期望版本，不接受调用者自报操作人。 */
    public record PublishRequest(
            @NotNull @Positive @Schema(description = "待发布的草稿版本主键") Long draftVersionId,
            @NotNull @PositiveOrZero @Schema(description = "期望乐观锁版本号") Long expectedVersion) { }

    /** 快捷编辑显式提交完整全国配置，不清空其他城市规则。 */
    public record NationalRequest(
            @PositiveOrZero @Schema(description = "期望乐观锁版本号；首次建立模板为空") Long expectedVersion,
            @NotNull @Schema(description = "全国规则的完整五组定价配置JSON") PricingConfig config) { }

    /** 试算输入均为管理端显式事实，缺失可选依赖不能被伪装成零价格。 */
    public record PreviewRequest(
            @NotNull @Schema(description = "作用域：BUYER采购商，PROJECT项目") Scope scope,
            @NotNull @Positive @Schema(description = "采购商主键，逻辑引用采购商") Long buyerId,
            @Positive @Schema(description = "项目主键，采购商模板为空") Long projectId,
            @NotNull @Positive @Schema(description = "平台SPU主键，逻辑引用sc_platform_spu.id") Long platformSpuId,
            @Positive @Schema(description = "指定试算版本主键；省略时解析当前生效版本") Long templateVersionId,
            @Size(max = 64) @Schema(description = "匹配城市编码；省略时使用全国规则") String cityCode,
            @NotNull @Min(0) @Schema(description = "显式市场价，单位CNY分") Long marketPriceCents,
            @Min(0) @Schema(description = "显式销售建议价，单位CNY分；未知为空") Long suggestedSalePriceCents,
            @Min(0) @Schema(description = "显式供应商单票成本，单位CNY分；未知为空") Long supplyPriceCents,
            @NotNull @Positive @Schema(description = "试算购票数量，必须大于零") Long quantity) { }
}
