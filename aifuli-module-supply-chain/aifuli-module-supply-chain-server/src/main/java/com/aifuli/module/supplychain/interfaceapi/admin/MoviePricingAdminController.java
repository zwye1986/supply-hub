package com.aifuli.module.supplychain.interfaceapi.admin;

import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingJson;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.*;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static com.aifuli.framework.common.pojo.CommonResult.success;
import static com.aifuli.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static com.aifuli.module.supplychain.interfaceapi.admin.SupplyChainAdminPermissions.MOVIE_PRICING_QUERY_EXPRESSION;
import static com.aifuli.module.supplychain.interfaceapi.admin.SupplyChainAdminPermissions.MOVIE_PRICING_UPDATE_EXPRESSION;

/**
 * 电影模板草稿、发布和版本查询。操作人来自登录态，归属、选品及并发校验由应用服务完成。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#71-接口一管理端配置项目基础公式与-preview-试算。
 */
@Tag(name = "管理后台 - 电影定价模板")
@RestController
@RequestMapping("/supply-chain/movie/pricing")
@Validated
@RequiredArgsConstructor
public class MoviePricingAdminController {
    private final MoviePricingService service;

    /** 按采购商查询模板，可按所属项目或电影 SPU 收窄。 */
    @GetMapping("/templates")
    @PreAuthorize(MOVIE_PRICING_QUERY_EXPRESSION)
    @Operation(summary = "查询采购商及项目电影模板")
    public CommonResult<List<TemplateDetail>> list(@RequestParam @Positive Long buyerId,
                                                   @RequestParam(required = false) @Positive Long projectId,
                                                   @RequestParam(required = false) @Positive Long platformSpuId) {
        return success(service.listTemplates(buyerId, projectId, platformSpuId));
    }

    /** 读取当前发布版本、草稿和已发布历史索引。 */
    @GetMapping("/templates/{templateCode}")
    @PreAuthorize(MOVIE_PRICING_QUERY_EXPRESSION)
    @Operation(summary = "查询电影模板及版本详情")
    public CommonResult<TemplateDetail> detail(@PathVariable String templateCode) {
        return success(service.getDetailByCode(templateCode));
    }

    /** 查询版本自己的三式、原稿和税务等冻结配置。 */
    @GetMapping("/templates/{templateCode}/versions/{versionId}")
    @PreAuthorize(MOVIE_PRICING_QUERY_EXPRESSION)
    @Operation(summary = "查询指定电影模板版本")
    public CommonResult<VersionSnapshot> version(@PathVariable String templateCode, @PathVariable @Positive Long versionId) {
        return success(service.getVersionByCode(templateCode, versionId));
    }

    /** 从原始正文解码，表达式和条件文本保持原值，重复键及标量错型直接拒绝。 */
    @PostMapping(value = "/templates/drafts", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize(MOVIE_PRICING_UPDATE_EXPRESSION)
    @Operation(summary = "保存电影模板草稿",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = DraftCommand.class))))
    public CommonResult<DraftSaved> saveDraft(@RequestBody byte[] body) {
        return success(service.saveDraft(MoviePricingJson.readDraft(body), getLoginUserId()));
    }

    /** 发布指定草稿；陈旧版本由服务拒绝并提示刷新。 */
    @PostMapping(value = "/templates/{templateCode}/publish", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize(MOVIE_PRICING_UPDATE_EXPRESSION)
    @Operation(summary = "发布电影模板草稿",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = PublishCommand.class))))
    public CommonResult<TemplateDetail> publish(@PathVariable String templateCode, @RequestBody byte[] body) {
        return success(service.publishByCode(templateCode, MoviePricingJson.readPublish(body), getLoginUserId()));
    }

    /** 读既有项目模板摘要，完整基础公式状态随后续管理端接口接入。 */
    @GetMapping("/projects/{projectCode}/spus/{spuId}")
    @PreAuthorize(MOVIE_PRICING_QUERY_EXPRESSION)
    @Operation(summary = "查询项目电影生效模板摘要")
    public CommonResult<ResolvedPricing> resolve(@PathVariable String projectCode, @PathVariable @Positive Long spuId) {
        return success(service.resolveProjectPricingByCode(projectCode, spuId));
    }
}
