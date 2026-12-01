package com.aifuli.module.supplychain.interfaceapi.admin;

import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.framework.common.pojo.PageResult;
import com.aifuli.module.supplychain.infrastructure.identity.ScopedBusinessCodeService;
import com.aifuli.module.supplychain.infrastructure.identity.SystemAssignedBusinessCodeGuard;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminCommandService;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminCommandService.CreateProjectCommand;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminCommandService.UpdateProjectCommand;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminQueryService;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminQueryService.ProjectDetailV2;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminQueryService.ProjectListItemV2;
import com.aifuli.module.supplychain.tradecore.buyer.application.ProjectAdminQueryService.ProjectPageQuery;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.aifuli.framework.common.pojo.CommonResult.success;
import static com.aifuli.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ENUM_NOT_OPEN;
import static com.aifuli.module.supplychain.interfaceapi.admin.SupplyChainAdminPermissions.PROJECT_CREATE_EXPRESSION;
import static com.aifuli.module.supplychain.interfaceapi.admin.SupplyChainAdminPermissions.PROJECT_QUERY_EXPRESSION;
import static com.aifuli.module.supplychain.interfaceapi.admin.SupplyChainAdminPermissions.PROJECT_UPDATE_EXPRESSION;

/**
 * 管理端项目档案多选接口，权限与档案业务规则沿用旧版。
 * 设计见 {@code docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#711-项目类型多选禅道-247}。
 */
@Tag(name = "管理后台 - 供应链项目档案 V2")
@RestController
@RequestMapping("/supply-chain/v2/projects")
@RequiredArgsConstructor
public class ProjectArchiveV2Controller {
    private final ProjectAdminCommandService commandService;
    private final ProjectAdminQueryService queryService;

    @PostMapping
    @PreAuthorize(PROJECT_CREATE_EXPRESSION)
    @Operation(summary = "新增项目档案，支持多个项目类型")
    public CommonResult<String> create(@Valid @RequestBody SaveRequest request) {
        SystemAssignedBusinessCodeGuard.rejectSubmitted(ScopedBusinessCodeService.Kind.PRJ,
                request.isProjectCodeSubmitted());
        return success(commandService.create(new CreateProjectCommand(request.getProjectName(), request.getBuyerCode(),
                null, request.getStartDate(), request.getEndDate(), request.getSettlementPartyType(),
                request.getDescription(), request.getStatus(), getLoginUserId(), request.getSettlementBuyerCode()),
                request.getProjectType()));
    }

    @PutMapping("/{projectCode}")
    @PreAuthorize(PROJECT_UPDATE_EXPRESSION)
    @Operation(summary = "编辑项目档案，省略项目类型时保留，空数组清空")
    public CommonResult<Boolean> update(@PathVariable String projectCode, @Valid @RequestBody SaveRequest request) {
        commandService.update(new UpdateProjectCommand(projectCode, request.getProjectName(), request.getBuyerCode(),
                null, request.getStartDate(), request.getEndDate(), request.getSettlementPartyType(),
                request.getDescription(), request.getStatus(), getLoginUserId(), request.getSettlementBuyerCode()),
                request.getProjectType());
        return success(true);
    }

    @GetMapping("/{projectCode}")
    @PreAuthorize(PROJECT_QUERY_EXPRESSION)
    @Operation(summary = "查询项目详情及完整类型数组")
    public CommonResult<ProjectDetailV2> get(@PathVariable String projectCode) {
        return success(queryService.getV2(projectCode));
    }

    @GetMapping
    @PreAuthorize(PROJECT_QUERY_EXPRESSION)
    @Operation(summary = "分页查询项目，匹配任一所选项目类型")
    public CommonResult<PageResult<ProjectListItemV2>> page(
            @RequestParam(required = false) String projectName,
            @RequestParam(required = false) String projectCode,
            @RequestParam(required = false) List<String> status,
            @RequestParam(required = false) String buyerCode,
            @RequestParam(required = false) List<String> projectType,
            @RequestParam(required = false) LocalDate periodFrom,
            @RequestParam(required = false) LocalDate periodTo,
            @RequestParam(required = false) Integer pageNo,
            @RequestParam(required = false) Integer pageSize) {
        return success(queryService.pageV2(new ProjectPageQuery(projectName, projectCode,
                status == null ? List.of() : status.stream().map(ProjectAdminController::parseProjectStatus).toList(),
                buyerCode, ProjectAdminController.parseProjectTypes(projectType), periodFrom, periodTo, pageNo, pageSize)));
    }

    @Schema(description = "新版项目档案保存")
    public static class SaveRequest extends ProjectAdminController.ProjectArchiveFields {
        private JsonNode rawProjectType;

        /** 在控制器调用时校验，让参数错误沿业务异常路径返回；Java null 表示字段省略。 */
        @Schema(description = "有序项目类型，省略保留，空数组清空")
        public List<String> getProjectType() {
            if (rawProjectType == null) {
                return null;
            }
            if (!rawProjectType.isArray()) {
                throw exception(ENUM_NOT_OPEN);
            }
            List<String> types = new ArrayList<>();
            for (JsonNode element : rawProjectType) {
                if (!element.isTextual()) {
                    throw exception(ENUM_NOT_OPEN);
                }
                types.add(element.textValue());
            }
            return types;
        }

        @JsonSetter("projectType")
        public void acceptProjectType(JsonNode value) {
            rawProjectType = value == null ? NullNode.getInstance() : value;
        }
    }
}
