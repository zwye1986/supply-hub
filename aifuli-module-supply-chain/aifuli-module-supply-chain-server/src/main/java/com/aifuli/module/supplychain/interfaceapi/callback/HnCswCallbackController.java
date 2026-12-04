package com.aifuli.module.supplychain.interfaceapi.callback;

import com.aifuli.module.supplychain.border.fulfillment.application.singlestep.SingleStepCallbackApplicationService;
import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.border.fulfillment.domain.SingleStepCallbackException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import static com.aifuli.module.supplychain.border.fulfillment.domain.SingleStepCallbackException.Code.CALLBACK_PROCESSING_FAILED;

/** 湖南通知的精确 HTTP 入口；认证、事务提交与 ACK 不在此控制器混用。设计：docs/superpowers/specs/2026-12-01-hn-csw-direct-recharge-design.md#5-回调-ack采购资金和供应商成本分别判断。 */
@RestController
@RequiredArgsConstructor
@Slf4j
public class HnCswCallbackController {
    private final SingleStepCallbackApplicationService application;

    @PostMapping("/callbacks/suppliers/hn-csw/{connectorVersionId}")
    public ResponseEntity<String> callback(@PathVariable("connectorVersionId") String connectorVersionId, HttpServletRequest request) {
        try {
            long version;
            try {
                if (!connectorVersionId.matches("[1-9][0-9]{0,18}")) throw new IllegalArgumentException();
                version = Long.parseLong(connectorVersionId);
                MediaType type = MediaType.parseMediaType(request.getContentType());
                if (!MediaType.APPLICATION_JSON.isCompatibleWith(type) || !type.isConcrete()
                        || type.getCharset() != null && !StandardCharsets.UTF_8.equals(type.getCharset())
                        || request.getQueryString() != null) throw new IllegalArgumentException();
            } catch (IllegalArgumentException invalid) {
                throw new SingleStepCallbackException(SingleStepCallbackException.Code.INVALID_CALLBACK);
            }
            var result = application.handleHnCsw(version, request.getInputStream(), traceId());
            return switch (result) {
                case CONSUMED, DUPLICATE -> ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                        .cacheControl(CacheControl.noStore()).body("{\"code\":0}");
                case REJECTED -> failure(409);
            };
        } catch (SingleStepCallbackException rejected) {
            log.warn("[hnCswCallbackRejected][湖南通知未接管] errorCode={}", rejected.code());
            return failure(switch (rejected.code()) {
                case INVALID_CALLBACK, AUTHENTICATION_FAILED -> 400;
                case CALLBACK_NOT_FOUND, IDENTITY_CONFLICT -> 409;
                case CALLBACK_PROCESSING_FAILED -> 500;
            });
        } catch (ServiceException rejected) {
            log.warn("[hnCswCallbackRejected][湖南通知业务拒绝] businessCode={}", rejected.getCode());
            return failure(500);
        } catch (Exception failure) {
            log.error("[hnCswCallbackFailed][湖南通知处理失败] errorCode={}", CALLBACK_PROCESSING_FAILED,
                    SingleStepSupplierCallbackController.safeCause(failure));
            return failure(500);
        }
    }

    private String traceId() {
        return java.util.Objects.requireNonNullElse(org.slf4j.MDC.get(
                com.aifuli.framework.common.util.monitor.TracerUtils.MDC_KEY_TRACE_ID), "");
    }

    private static ResponseEntity<String> failure(int status) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore()).body("{\"code\":1}");
    }

}
