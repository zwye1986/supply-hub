package com.aifuli.module.supplychain.interfaceapi.admin;

import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.framework.common.pojo.PageResult;
import com.aifuli.framework.excel.core.util.ExcelUtils;
import com.aifuli.module.supplychain.border.order.application.OrderViewQueryService;
import com.aifuli.module.supplychain.border.order.application.OrderViewQueryService.OrderRouteRecordView;
import com.aifuli.module.supplychain.border.order.application.OrderViewQueryService.OrderView;
import com.aifuli.module.supplychain.border.order.application.OrderViewQueryService.OrderViewPageQuery;
import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService.PayloadView;
import com.aifuli.module.supplychain.interfaceapi.admin.vo.OrderViewExcelVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;

import static com.aifuli.framework.common.pojo.CommonResult.success;
import static com.aifuli.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static com.aifuli.module.supplychain.interfaceapi.admin.SupplyChainAdminPermissions.ORDER_EXPORT_EXPRESSION;
import static com.aifuli.module.supplychain.interfaceapi.admin.SupplyChainAdminPermissions.ORDER_QUERY_EXPRESSION;

/**
 * 订单管理前端契约 REST（order-views）：对齐前端 OrderVO / OrderRouteRecordVO。
 * 旧 /supply-chain/orders、/supply-chain/supplier-orders 端点完全不动（设计 §3.1）。
 *
 * <p>设计见
 * {@code docs/superpowers/specs/2026-09-23-order-frontend-alignment-and-routing-prd-model-design.md#3-订单管理端对齐设计}。</p>
 */
@Slf4j
@Tag(name = "管理后台 - 供应链订单(前端契约)")
@RestController
@RequestMapping("/supply-chain/order-views")
@Validated
@RequiredArgsConstructor
public class OrderViewController {

    // 成对的 Swagger 示例使用同一组模拟编号，不对应实际订单或外呼。
    private static final String EXAMPLE_ORDER_NO = "202601010000000000000001";
    private static final String EXAMPLE_CALL_ID = "00000000-0000-4000-8000-000000000001";

    private final OrderViewQueryService queryService;

    @GetMapping
    @PreAuthorize(ORDER_QUERY_EXPRESSION)
    @Operation(summary = "分页查询订单(前端契约)",
            description = "对齐前端 OrderVO 结构；金额单位为分，前端展示层换算；"
                    + "不支持解密资产，资产仅详情接口返回。")
    public CommonResult<PageResult<OrderView>> page(
            @Parameter(description = "供应链中台订单号，精确匹配")
            @Size(max = 32) @RequestParam(required = false) String orderNo,
            @Parameter(description = "采购商订单号，精确匹配")
            @Size(max = 128) @RequestParam(required = false) String buyerOrderNo,
            @Parameter(description = "受理时采购商编码快照，精确匹配")
            @Size(max = 32) @RequestParam(required = false) String buyerCode,
            @Parameter(description = "列表展示供应商编码快照，精确匹配")
            @Size(max = 32) @RequestParam(required = false) String supplierCode,
            @Parameter(description = "标准SKU编码快照，精确匹配")
            @Size(max = 32) @RequestParam(required = false) String skuCode,
            @Parameter(description = "当前SPU商品类型编码（typeCode），支持重复参数多选，与bizTypes取交集", example = "EQUITY_PRODUCT")
            @RequestParam(name = "orderType", required = false) List<@Size(max = 32) String> productTypeCodes,
            @Parameter(description = "业务类型多选：VIRTUAL_CARD/VIRTUAL_RECHARGE/DINING/MOVIE/HEMA/INSTORE")
            @Size(max = 6) @RequestParam(required = false) List<String> bizTypes,
            @Parameter(description = "平台订单状态多选：WAIT_PAY/PROCESSING/SUCCESS/FAILED/CLOSED")
            @Size(max = 5) @RequestParam(required = false) List<String> statuses,
            @Parameter(description = "供应商名称快照，多选 IN")
            @Size(max = 20) @RequestParam(required = false) List<String> supplierNames,
            @Parameter(description = "分销商名称快照，多选 IN")
            @Size(max = 20) @RequestParam(required = false) List<String> distributorNames,
            @Parameter(description = "商品名称，模糊匹配")
            @Size(max = 128) @RequestParam(required = false) String productName,
            @Parameter(description = "下单人手机号，模糊匹配")
            @Size(max = 32) @RequestParam(required = false) String buyerKeyword,
            @Parameter(description = "B端供应商订单号，精确匹配（按子单反查总单）")
            @Size(max = 32) @RequestParam(required = false) String supplierOrderNo,
            @Parameter(description = "分销商订单号，精确匹配")
            @Size(max = 128) @RequestParam(required = false) String distributorOrderNo,
            @Parameter(description = "订单受理时间下界，包含（前端参数名）")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            @RequestParam(required = false) LocalDateTime createFrom,
            @Parameter(description = "订单受理时间上界，包含（前端参数名）")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            @RequestParam(required = false) LocalDateTime createTo,
            @Parameter(description = "页码，从1开始")
            @Min(1) @RequestParam(required = false) Integer pageNo,
            @Parameter(description = "每页条数，最大100")
            @Min(1) @Max(100) @RequestParam(required = false) Integer pageSize) {
        log.info("订单前端契约分页入口 userId={} orderNo={} bizTypes={} statuses={} createFrom={} createTo={}",
                getLoginUserId(), orderNo, bizTypes, statuses, createFrom, createTo);
        OrderViewPageQuery query = new OrderViewPageQuery(orderNo, buyerOrderNo, buyerCode, supplierCode,
                skuCode, bizTypes, statuses, supplierNames, distributorNames, productName, buyerKeyword,
                supplierOrderNo, distributorOrderNo, createFrom, createTo, pageNo, pageSize, productTypeCodes);
        return success(queryService.page(query));
    }

    @GetMapping("/{orderNo}")
    @PreAuthorize(ORDER_QUERY_EXPRESSION)
    @Operation(summary = "查询订单详情(前端契约)",
            description = "source=PLATFORM(默认)按平台总单号；source=SUPPLIER按B端供应商订单号。"
                    + "详情会解密交付资产并返回明文（卡号卡密/券码/直充信息），每次明文返回均记录敏感访问审计；"
                    + "TODO(安全)：明文返回为过渡方案，后续版本将改为授权查询 + 默认脱敏。金额单位为分。")
    public CommonResult<OrderView> get(
            @Parameter(description = "source=PLATFORM时为平台总单号；source=SUPPLIER时为B端供应商订单号")
            @Size(max = 32) @PathVariable String orderNo,
            @Parameter(description = "视角：PLATFORM平台总单（默认）/ SUPPLIER供应商子单")
            @RequestParam(required = false, defaultValue = "PLATFORM") String source) {
        log.info("订单前端契约详情入口 userId={} orderNo={} source={}", getLoginUserId(), orderNo, source);
        return success(queryService.get(orderNo, source, getLoginUserId()));
    }

    @GetMapping("/{orderNo}/route-record")
    @PreAuthorize(ORDER_QUERY_EXPRESSION)
    @Operation(summary = "查询订单路由记录和外呼摘要", description = """
            打开订单路由记录时，用订单列表的中台 `orderNo` 请求本接口。响应为 `CommonResult`，`code=0` 时读取 `data`。

            1. 保留订单概要；按 `data.steps` 展示路由尝试。步骤按尝试序号升序，供货单价单位为分。
            2. 在每个步骤下展示 `steps[].calls`，按返回顺序逐条展示外呼动作、耗时、HTTP 状态和两侧原文状态。
               一次尝试可以有多次外呼。`request`、`response` 是旧兼容字段，在本接口固定为 `null`，不能据此判断有没有原文。
            3. 有 `supply-chain:order-route-payload:query` 权限时显示「查看原文」。点击后才用同一 `orderNo` 和该条 `callId`
               请求 `GET /admin-api/supply-chain/order-views/{orderNo}/route-record/calls/{callId}/payload`。

            对接现有前端时，在 `mapRouteRecord` 中透传 `step.calls`，将 `RouteRecordDialog` 的旧请求/响应页签改为逐次外呼列表。
            `steps=[]` 表示未进入标准路由或没有尝试记录；某步骤 `calls=[]` 时提示该步骤暂无外呼原文记录。
            仅有订单查询权限的用户仍可看摘要。示例编号仅用于说明字段关系，不用于直接联调。
            """)
    @ApiResponse(responseCode = "200", description = "订单路由概要及外呼摘要；示例不含原文", useReturnTypeSchema = true,
            content = @Content(examples = @ExampleObject(name = "单次外呼摘要", summary = "单次外呼摘要", value = """
                    {
                      "code": 0, "msg": "", "data": {
                        "orderNo": "202601010000000000000001", "productName": "示例商品", "productType": "VIRTUAL_CARD",
                        "tryCount": 1, "failCount": 0, "status": "SUCCESS", "finalSupplierName": "示例供应商",
                        "supplierOrderNo": "BO_DEMO_001", "durationSec": 2, "steps": [{
                          "attemptNo": 1, "supplierName": "示例供应商", "result": "SUCCESS", "time": 1767225600000,
                          "supplyPrice": 20000, "assignQty": 1, "failReason": null, "remark": "SUCCEEDED",
                          "request": null, "response": null, "calls": [{
                            "callId": "00000000-0000-4000-8000-000000000001", "attemptRef": "BO_DEMO_001",
                            "action": "PLACE", "startedAt": 1767225601000,
                            "elapsedMs": 154, "httpStatus": 200, "resultCode": "RECEIVED",
                            "requestStatus": "AVAILABLE", "responseStatus": "AVAILABLE"
                          }]
                        }]
                      }
                    }
                    """)))
    public CommonResult<OrderRouteRecordView> getRouteRecord(
            @Parameter(description = "供应链中台订单号，取订单列表的 orderNo，不是供应商子单号", example = EXAMPLE_ORDER_NO)
            @Size(max = 32) @PathVariable String orderNo) {
        log.info("订单前端契约路由记录入口 userId={} orderNo={}", getLoginUserId(), orderNo);
        return success(queryService.routeRecord(orderNo));
    }

    @GetMapping("/{orderNo}/route-record/calls/{callId}/payload")
    @PreAuthorize("!T(com.aifuli.framework.security.core.util.SecurityFrameworkUtils).skipPermissionCheck() and ("
            + ORDER_QUERY_EXPRESSION + ") and @ss.hasPermission('supply-chain:order-route-payload:query')")
    @com.aifuli.framework.apilog.core.annotation.ApiAccessLog(requestEnable = false, responseEnable = false)
    @Operation(summary = "授权查看供应商单次外呼原文", description = """
            先查询同一订单的路由记录；点击某条「查看原文」时，从概要 `data.orderNo` 取中台订单号，
            从该步骤的 `steps[].calls[].callId` 取调用编号，不要用 `attemptRef` 或 `supplierOrderNo` 替代。
            需要订单查询权限及 `supply-chain:order-route-payload:query`；服务端校验调用归属并记录敏感访问审计。

            - `code=0` 时按 `data[]` 中的 `direction` 区分 `REQUEST` 和 `RESPONSE`，不要依赖数组下标；终态未记录时可能只有请求一侧。
            - 以本次返回的 `status` 为准。`AVAILABLE` 时将 `bytes` 从 Base64 解码为字节，再按 `charset` 解码并以纯文本展示。
              `charset` 未提供时可尝试 UTF-8，无法解码时保留 Base64。其他状态按原因显示，不作为接口报错处理。
            - 业务错误读 `code` 和 `msg`：没有权限为 `403`；订单不存在、调用不属于该订单或没有可定位的载荷记录时，
              返回 `1050001104`。不要把错误显示成「空正文」。
            - 成功响应带 `Cache-Control: no-store`。前端不写持久缓存或日志；关闭弹窗和切换调用或订单时清除上一条原文，
              并忽略已切换或关闭后的迟到响应。
            """)
    @ApiResponse(responseCode = "200", description = "CommonResult 包装的单次外呼载荷；示例为模拟内容", useReturnTypeSchema = true,
            headers = @Header(name = "Cache-Control", description = "成功响应禁止缓存", schema = @Schema(example = "no-store")),
            content = @Content(examples = @ExampleObject(name = "按方向返回载荷", summary = "按方向返回载荷", value = """
                    {"code": 0, "msg": "", "data": [
                      {"direction": "REQUEST", "status": "AVAILABLE", "mediaType": "text/plain",
                       "charset": "UTF-8", "bytes": "ZGVtby1yZXF1ZXN0"},
                      {"direction": "RESPONSE", "status": "AVAILABLE", "mediaType": "text/plain",
                       "charset": "UTF-8", "bytes": "ZGVtby1yZXNwb25zZQ=="}
                    ]}
                    """)))
    public CommonResult<List<PayloadView>> getRouteCallPayload(
            @Parameter(description = "与概要 data.orderNo 相同的中台订单号", example = EXAMPLE_ORDER_NO)
            @Size(max = 32) @PathVariable String orderNo,
            @Parameter(description = "概要 steps[].calls[].callId，须属于该订单", example = EXAMPLE_CALL_ID)
            @Size(max = 64) @PathVariable String callId,
            HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return success(queryService.routeCallPayload(orderNo, callId, getLoginUserId()));
    }

    @GetMapping("/export")
    @PreAuthorize(ORDER_EXPORT_EXPRESSION)
    @Operation(summary = "导出订单Excel(前端契约)",
            description = "复用分页全部筛选条件；导出上限 10000 行，超限报错提示缩小范围；"
                    + "金额单位为分；导出行为会记录入口日志（筛选参数脱敏 + 导出行数）。")
    public void export(
            @Parameter(description = "供应链中台订单号，精确匹配")
            @Size(max = 32) @RequestParam(required = false) String orderNo,
            @Parameter(description = "采购商订单号，精确匹配")
            @Size(max = 128) @RequestParam(required = false) String buyerOrderNo,
            @Parameter(description = "受理时采购商编码快照，精确匹配")
            @Size(max = 32) @RequestParam(required = false) String buyerCode,
            @Parameter(description = "列表展示供应商编码快照，精确匹配")
            @Size(max = 32) @RequestParam(required = false) String supplierCode,
            @Parameter(description = "标准SKU编码快照，精确匹配")
            @Size(max = 32) @RequestParam(required = false) String skuCode,
            @Parameter(description = "当前SPU商品类型编码（typeCode），支持重复参数多选，与bizTypes取交集", example = "EQUITY_PRODUCT")
            @RequestParam(name = "orderType", required = false) List<@Size(max = 32) String> productTypeCodes,
            @Parameter(description = "业务类型多选：VIRTUAL_CARD/VIRTUAL_RECHARGE/DINING/MOVIE/HEMA/INSTORE")
            @Size(max = 6) @RequestParam(required = false) List<String> bizTypes,
            @Parameter(description = "平台订单状态多选：WAIT_PAY/PROCESSING/SUCCESS/FAILED/CLOSED")
            @Size(max = 5) @RequestParam(required = false) List<String> statuses,
            @Parameter(description = "供应商名称快照，多选 IN")
            @Size(max = 20) @RequestParam(required = false) List<String> supplierNames,
            @Parameter(description = "分销商名称快照，多选 IN")
            @Size(max = 20) @RequestParam(required = false) List<String> distributorNames,
            @Parameter(description = "商品名称，模糊匹配")
            @Size(max = 128) @RequestParam(required = false) String productName,
            @Parameter(description = "下单人手机号，模糊匹配")
            @Size(max = 32) @RequestParam(required = false) String buyerKeyword,
            @Parameter(description = "B端供应商订单号，精确匹配（按子单反查总单）")
            @Size(max = 32) @RequestParam(required = false) String supplierOrderNo,
            @Parameter(description = "分销商订单号，精确匹配")
            @Size(max = 128) @RequestParam(required = false) String distributorOrderNo,
            @Parameter(description = "订单受理时间下界，包含（前端参数名）")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            @RequestParam(required = false) LocalDateTime createFrom,
            @Parameter(description = "订单受理时间上界，包含（前端参数名）")
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            @RequestParam(required = false) LocalDateTime createTo,
            HttpServletResponse response) throws IOException {
        log.info("订单前端契约导出入口 userId={} orderNo={} bizTypes={} statuses={} createFrom={} createTo={}",
                getLoginUserId(), orderNo, bizTypes, statuses, createFrom, createTo);
        OrderViewPageQuery query = new OrderViewPageQuery(orderNo, buyerOrderNo, buyerCode, supplierCode,
                skuCode, bizTypes, statuses, supplierNames, distributorNames, productName, buyerKeyword,
                supplierOrderNo, distributorOrderNo, createFrom, createTo, null, null, productTypeCodes);
        List<OrderViewExcelVO> rows = queryService.exportRows(query).stream()
                .map(view -> new OrderViewExcelVO(view.orderNo(), view.bizType(), view.status(),
                        view.supplierName(), view.distributorName(),
                        view.items().isEmpty() ? null : view.items().get(0).skuName(),
                        view.amount(), view.qty(), view.createdAt()))
                .toList();
        ExcelUtils.write(response, "供应链订单导出.xlsx", "订单", OrderViewExcelVO.class, rows);
    }
}
