package com.aifuli.module.supplychain.interfaceapi.rpc;

import com.aifuli.framework.apilog.core.annotation.ApiAccessLog;
import com.aifuli.framework.apilog.core.util.SensitiveExceptionLogUtils;
import com.aifuli.module.supplychain.border.fulfillment.application.SupplierCallbackRouteQuery;
import com.aifuli.module.supplychain.border.fulfillment.application.SupplierCallbackRouteQuery.Decision;
import com.aifuli.module.supplychain.border.fulfillment.application.SupplierCallbackRouteQuery.Supplier;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;
import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * 仅对内网专用服务身份提供归属判断，不接收供应商回调或返回回调 ACK。
 * 设计见 docs/superpowers/plans/2026-12-03-supplier-callback-route-resolution.md#首期部署边界与配置。
 */
@RestController
@RequiredArgsConstructor
@Slf4j
public class SupplierCallbackRouteController {
    private static final String TOKEN_HEADER = "X-Supplier-Callback-Route-Token";
    private static final int MIN_TOKEN_LENGTH = 32;
    private static final int MAX_TOKEN_LENGTH = 512;
    private static final int MAX_MERCHANT_ORDER_LENGTH = 64;
    private static final int MAX_SUPPLIER_ORDER_LENGTH = 128;
    private static final ObjectReader STRICT_JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build().readerFor(JsonNode.class);

    private final SupplierCallbackRouteQuery query;
    private final Environment environment;

    /** 只免除用户登录；必须使用可信 HTTPS 和专用令牌才能查询。请求与响应不写入平台访问日志。 */
    @PermitAll
    @ApiAccessLog(enable = false)
    @PostMapping("/internal/supplier-callback-routes/resolve")
    public ResponseEntity<?> resolve(HttpServletRequest request) {
        var tokens = request.getHeaders(TOKEN_HEADER);
        if (!request.isSecure() || !tokens.hasMoreElements()) {
            return empty(HttpStatus.FORBIDDEN);
        }
        String token = tokens.nextElement();
        if (token.length() < MIN_TOKEN_LENGTH || token.length() > MAX_TOKEN_LENGTH || tokens.hasMoreElements()) {
            return empty(HttpStatus.FORBIDDEN);
        }
        JsonNode body;
        try {
            String contentType = request.getContentType();
            if (contentType == null || !MediaType.APPLICATION_JSON.isCompatibleWith(MediaType.parseMediaType(contentType))) {
                return empty(HttpStatus.BAD_REQUEST);
            }
            body = STRICT_JSON.readValue(request.getInputStream());
        } catch (IOException | IllegalArgumentException invalid) {
            return empty(HttpStatus.BAD_REQUEST);
        }
        Supplier supplier;
        try {
            supplier = Supplier.valueOf(body.path("supplier").asText(""));
        } catch (IllegalArgumentException invalid) {
            return empty(HttpStatus.BAD_REQUEST);
        }
        String expected = environment.getProperty(supplier.propertyPrefix() + "token", "");
        Supplier other = supplier == Supplier.SZ_CARD ? Supplier.RENYUE : Supplier.SZ_CARD;
        if (expected.isBlank() || expected.length() < MIN_TOKEN_LENGTH || expected.length() > MAX_TOKEN_LENGTH
                || expected.equals(environment.getProperty(other.propertyPrefix() + "token"))
                || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            return empty(HttpStatus.FORBIDDEN);
        }
        var merchant = body.path("merchantOrderNo");
        var external = body.path("supplierOrderNo");
        if (body.size() != (external.isMissingNode() ? 2 : 3) || !isOrderNumber(merchant, MAX_MERCHANT_ORDER_LENGTH)
                || (!external.isMissingNode() && !isOrderNumber(external, MAX_SUPPLIER_ORDER_LENGTH))) {
            return empty(HttpStatus.BAD_REQUEST);
        }

        var resolution = query.resolve(supplier, merchant.textValue(), external.textValue());
        return switch (resolution.decision()) {
            case CONFLICT -> empty(HttpStatus.CONFLICT);
            case NOT_FOUND -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(Map.of("decision", Decision.NOT_FOUND));
            case MATCHED -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(Map.of("decision", Decision.MATCHED, "connectorVersionId", resolution.connectorVersionId()));
        };
    }

    /** 查询故障必须以 HTTP 5xx 区分于未命中；异常消息可能含 SQL 参数，不记录诊断订单键。 */
    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<Void> lookupUnavailable(RuntimeException failure) {
        log.error("[supplierCallbackRoute][归属查询失败] types={}", SensitiveExceptionLogUtils.types(failure));
        return empty(HttpStatus.SERVICE_UNAVAILABLE);
    }

    private static boolean isOrderNumber(JsonNode node, int maxLength) {
        if (!node.isTextual()) {
            return false;
        }
        String value = node.textValue();
        return !value.isEmpty() && value.codePointCount(0, value.length()) <= maxLength
                && !space(value.codePointAt(0)) && !space(value.codePointBefore(value.length()));
    }

    private static boolean space(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) || codePoint == 0x85; // Unicode NEL
    }

    private static ResponseEntity<Void> empty(HttpStatus status) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).build();
    }
}
