package com.aifuli.module.supplychain.interfaceapi.open.yangshipin;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.application.facade.YangshipinScenicTicketFacade;
import com.aifuli.module.supplychain.infrastructure.auth.YangshipinCallContextHolder;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketException;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/** 央视频五接口薄协议入口；仅使用独立认证上下文，不直接访问DAL。 */
@RestController
@RequestMapping(YangshipinApiPaths.PREFIX)
@RequiredArgsConstructor
public class YangshipinScenicTicketController {
    private final YangshipinScenicTicketFacade facade;
    private final YangshipinProtocolAssembler assembler;
    private final com.aifuli.module.supplychain.border.scenicticket.application.ScenicTicketAccessAuditService auditService;

    @GetMapping(YangshipinApiPaths.PROJECT_LIST)
    public YangshipinResponse<Map<String, Object>> list() {
        var context = YangshipinCallContextHolder.require();
        return YangshipinResponse.success(assembler.catalog(facade.list(context.projectId(), context.buyerId())));
    }

    @PostMapping(value = YangshipinApiPaths.TICKET_LOCK, consumes = MediaType.APPLICATION_JSON_VALUE)
    public YangshipinResponse<Map<String, Object>> lock(@RequestBody YangshipinLockRequest request) {
        var context = YangshipinCallContextHolder.require();
        String orderNo = facade.lock(context.projectId(), context.buyerId(), request.toDomain());
        return YangshipinResponse.success(assembler.lock(orderNo));
    }

    @PostMapping(value = YangshipinApiPaths.TICKET_UNLOCK, consumes = MediaType.APPLICATION_JSON_VALUE)
    public YangshipinResponse<Void> unlock(@RequestBody YangshipinOrderRequest request) {
        var context = YangshipinCallContextHolder.require();
        facade.unlock(context.projectId(), context.buyerId(), request.orderNo(), request.payOrderNo());
        return YangshipinResponse.success();
    }

    @PostMapping(value = YangshipinApiPaths.ORDER_COMPLETE, consumes = MediaType.APPLICATION_JSON_VALUE)
    public YangshipinResponse<Void> complete(@RequestBody YangshipinOrderRequest request) {
        var context = YangshipinCallContextHolder.require();
        facade.complete(context.projectId(), context.buyerId(), request.orderNo(), request.payOrderNo());
        return YangshipinResponse.success();
    }

    @PostMapping(value = YangshipinApiPaths.ORDER_INFO, consumes = MediaType.APPLICATION_JSON_VALUE)
    public YangshipinResponse<Map<String, Object>> info(@RequestBody YangshipinOrderRequest request) {
        var context = YangshipinCallContextHolder.require();
        var view = facade.info(context.projectId(), context.buyerId(), request.orderNo(), request.payOrderNo());
        auditService.recordIssuedRead(context, view);
        return YangshipinResponse.success(assembler.orderInfo(view));
    }

    /** Q8未定的外部状态码集中在此；默认使用标准HTTP语义，便于联调替换。 */
    @RestControllerAdvice(assignableTypes = YangshipinScenicTicketController.class)
    public static class ProtocolExceptionAdvice {
        @ExceptionHandler(ScenicTicketException.class)
        public ResponseEntity<YangshipinResponse<Void>> scenicFailure(ScenicTicketException exception) {
            HttpStatus http = switch (exception.reason()) {
                case INVALID_ARGUMENT -> HttpStatus.BAD_REQUEST;
                case INACCESSIBLE -> HttpStatus.NOT_FOUND;
                case INVENTORY_INSUFFICIENT, STATE_CONFLICT, IDEMPOTENCY_CONFLICT -> HttpStatus.CONFLICT;
                case RESULT_UNKNOWN -> HttpStatus.SERVICE_UNAVAILABLE;
                case ISSUE_REJECTED -> HttpStatus.UNPROCESSABLE_ENTITY;
                case SUPPLIER_NOT_CONFIGURED -> HttpStatus.SERVICE_UNAVAILABLE;
            };
            return ResponseEntity.status(http).body(YangshipinResponse.failure(http.value(), publicMessage(exception.reason())));
        }

        @ExceptionHandler({MethodArgumentNotValidException.class, IllegalArgumentException.class})
        public ResponseEntity<YangshipinResponse<Void>> badRequest() {
            return ResponseEntity.badRequest().body(YangshipinResponse.failure(400, "参数错误"));
        }

        @ExceptionHandler(ServiceException.class)
        public ResponseEntity<YangshipinResponse<Void>> inaccessible() {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(YangshipinResponse.failure(404, "项目或订单不可访问"));
        }

        @ExceptionHandler(SecurityException.class)
        public ResponseEntity<YangshipinResponse<Void>> authentication() {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(YangshipinResponse.failure(401, "认证失败"));
        }

        private static String publicMessage(ScenicTicketFailure failure) {
            return switch (failure) {
                case INVALID_ARGUMENT -> "参数错误";
                case INACCESSIBLE -> "项目或订单不可访问";
                case INVENTORY_INSUFFICIENT -> "库存不足";
                case STATE_CONFLICT, IDEMPOTENCY_CONFLICT -> "订单状态或请求参数冲突";
                case RESULT_UNKNOWN -> "结果待核实，请沿原订单重试";
                case ISSUE_REJECTED -> "出票失败";
                case SUPPLIER_NOT_CONFIGURED -> "景区供应商尚未接入";
            };
        }
    }
}
