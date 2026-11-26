package com.aifuli.module.supplychain.supplieradapter.cardshop;

import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.fulfillment.application.cardshop.CardshopAssetCodec;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.*;
import static com.aifuli.module.supplychain.border.fulfillment.domain.CardshopOrderFact.*;

/**
 * 普通机构卡券V1的信任边界：精确签名、加密封装和完整原单事实校验；不访问订单或资金存储。
 * AES/ECB仅兼容卡管既有协议，不作为新的密码协议。错误结果不附带报文或Jackson正文因果。
 * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#4-卡管新增三个版本化业务接口。
 */
public final class CardshopProtocol {
    public static final String CREATE_PATH = "/cardapi/supply/v1/order/create";
    public static final String QUERY_PATH = "/cardapi/supply/v1/order/query";
    public static final int AUTH_REJECTED = 401;
    private static final String VERSION = "1";
    private static final String CURRENCY = "CNY";
    private static final int SUCCESS_CODE = 200;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> STATES = Set.of(STATE_REJECTED, STATE_ACCEPTED, STATE_PROCESSING, STATE_SUCCEEDED, STATE_FAILED_FINAL, STATE_MANUAL);
    private static final Set<String> CHARGES = Set.of(CHARGE_NOT_CHARGED, CHARGE_CHARGED, CHARGE_REFUND_PENDING, CHARGE_REFUNDED, CHARGE_RECONCILE_REQUIRED);

    /** 所有请求字段参与ASCII字段名排序；数量为JSON整数，金额和时间为十进制字符串。 */
    public ObjectNode request(OperationTicket ticket, boolean query, long timestampSeconds, String nonce) {
        require(ticket.cardshopCredentialMaterial() != null && ticket.quantity() == 1
                && ticket.expectedSupplierSettlementAmount() != null && ticket.expectedSupplierSettlementAmount() >= 0);
        identifier(ticket.billno(),64);
        require(nonce != null && nonce.matches("[0-9a-f]{32}") && timestampSeconds >= 0);
        var body = JSON.createObjectNode().put("protocol_version",VERSION).put("operation",query ? "ORDER_QUERY" : "ORDER_CREATE")
                .put("timestamp",Long.toString(timestampSeconds)).put("nonce_str",nonce).put("out_order_sn",ticket.billno());
        if (!query) {
            identifier(ticket.externalSkuCode(),32);
            body.put("product_id",ticket.externalSkuCode()).put("quantity",1).put("currency",CURRENCY)
                    .put("expected_unit_price_fen",ticket.expectedSupplierSettlementAmount().toString())
                    .put("expected_total_price_fen",ticket.expectedSupplierSettlementAmount().toString());
        }
        TreeMap<String,String> signed = new TreeMap<>();
        body.fields().forEachRemaining(field -> signed.put(field.getKey(),field.getValue().asText()));
        signed.put("aesKey",ticket.cardshopCredentialMaterial().aesKey());
        var joiner = new StringJoiner(","); signed.forEach((key,value) -> joiner.add(key + "=" + value));
        try {
            body.put("sign",Base64.getEncoder().encodeToString(crypt(Cipher.ENCRYPT_MODE,
                    joiner.toString().getBytes(StandardCharsets.UTF_8),ticket.cardshopCredentialMaterial().aesKey())));
            return body;
        } catch (GeneralSecurityException failure) { throw new IllegalStateException("卡管请求签名失败"); }
    }

    /** 非成功HTTP业务封装或损坏密文不构成明确拒绝；中台只能继续核实原单。 */
    public OperationOutcome decodeEnvelope(OperationTicket ticket, JsonNode envelope) {
        byte[] plaintext = null;
        try {
            if (envelope == null || !envelope.isObject() || !envelope.path("code").isIntegralNumber()
                    || !envelope.path("code").canConvertToInt()
                    || envelope.path("code").intValue()!=SUCCESS_CODE || !envelope.path("data").isTextual()) return unknown();
            plaintext = crypt(Cipher.DECRYPT_MODE,Base64.getDecoder().decode(envelope.get("data").textValue()),
                    ticket.cardshopCredentialMaterial().aesKey());
            JsonNode body = JSON.reader().with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(plaintext);
            return parse(ticket,body);
        } catch (GeneralSecurityException | java.io.IOException | IllegalArgumentException failure) {
            return unknown();
        } finally { if (plaintext != null) Arrays.fill(plaintext,(byte)0); }
    }

    /** 仅解析可信解密后的快照；缺字段/矛盾进入人工，不按HTTP200或单一state释放资金。 */
    public OperationOutcome parse(OperationTicket ticket, JsonNode result) {
        try {
            require(result != null && result.isObject() && VERSION.equals(text(result,"protocol_version"))
                    && ticket.billno().equals(text(result,"out_order_sn")));
            String resultCode = text(result,"result_code");
            if (RESULT_NOT_FOUND.equals(resultCode)) {
                require(result.has("order") && result.get("order").isNull());
                return OperationOutcome.builder().outcomeClass(OperationOutcomeClass.RESULT_UNKNOWN)
                        .externalErrorCode(RESULT_NOT_FOUND).build();
            }
            require("OK".equals(resultCode));
            var order = result.get("order");
            require(order != null && order.isObject() && VERSION.equals(text(order,"protocol_version"))
                    && ticket.billno().equals(text(order,"out_order_sn")) && ticket.externalSkuCode().equals(text(order,"product_id"))
                    && integer(order,"quantity")==ticket.quantity() && CURRENCY.equals(text(order,"currency")));
            String orderSn = text(order,"order_sn"); identifier(orderSn,128);
            require(ticket.externalOrderNo()==null || ticket.externalOrderNo().isBlank() || ticket.externalOrderNo().equals(orderSn));
            long version = decimal(order,"version"); date(text(order,"updated_at"));
            String state = text(order,"state"), charge = text(order,"charge_state");
            require(STATES.contains(state) && CHARGES.contains(charge));
            boolean closed = bool(order,"delivery_closed"); int delivered = integer(order,"delivered_quantity");
            require(delivered==0 || delivered==1);
            long charged = decimal(order,"charged_amount_fen"), refunded = decimal(order,"refunded_amount_fen");
            String paymentId = nullableText(order,"payment_record_id"), refundId = nullableText(order,"refund_record_id");
            var assets = order.get("assets"); require(assets!=null && assets.isArray());
            var fact = new CardshopOrderFact(orderSn,ticket.billno(),version,state,closed,delivered,charge,charged,refunded,paymentId,refundId);
            long expected = Objects.requireNonNull(ticket.expectedSupplierSettlementAmount());
            if (STATE_REJECTED.equals(state)) {
                require(closed && delivered==0 && assets.isEmpty() && CHARGE_NOT_CHARGED.equals(charge)
                        && charged==0 && refunded==0 && paymentId==null && refundId==null
                        && nullableText(order,"unit_price_fen")==null && nullableText(order,"total_price_fen")==null);
                return outcome(OperationOutcomeClass.REJECTED,fact,List.of(),null);
            }
            require(decimal(order,"unit_price_fen")==expected && decimal(order,"total_price_fen")==expected
                    && charged==expected && paymentId!=null && !paymentId.isBlank());
            if (STATE_SUCCEEDED.equals(state)) {
                require(closed && delivered==1 && CHARGE_CHARGED.equals(charge) && refunded==0 && refundId==null && assets.size()==1);
                return outcome(OperationOutcomeClass.SUCCEEDED,fact,List.of(asset(assets.get(0))),expected);
            }
            require(delivered==0 && assets.isEmpty());
            if (STATE_FAILED_FINAL.equals(state)) {
                require(closed);
                if (CHARGE_REFUNDED.equals(charge)) {
                    require(refunded==charged && refundId!=null && !refundId.isBlank());
                    return outcome(OperationOutcomeClass.REJECTED,fact,List.of(),null);
                }
                // 账证冲突未退款：保留完整原单事实转人工对账，管理端经supplierChargeState持续可见，
                // 不得按无协议事实丢弃观察。设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#45-中台结果映射。
                if (CHARGE_RECONCILE_REQUIRED.equals(charge)) {
                    require(refunded==0 && refundId==null);
                    return outcome(OperationOutcomeClass.MANUAL_REQUIRED,fact,List.of(),null);
                }
                require(CHARGE_REFUND_PENDING.equals(charge) && refunded==0 && refundId==null);
                return outcome(OperationOutcomeClass.RESULT_UNKNOWN,fact,List.of(),null);
            }
            if (STATE_MANUAL.equals(state)) return outcome(OperationOutcomeClass.MANUAL_REQUIRED,fact,List.of(),null);
            require(!closed && CHARGE_CHARGED.equals(charge) && refunded==0 && refundId==null);
            return outcome(OperationOutcomeClass.ACCEPTED,fact,List.of(),null);
        } catch (IllegalArgumentException | NullPointerException failure) {
            return manual();
        }
    }

    private static OperationAssetFact asset(JsonNode asset) {
        // 解析与持久/授权查询共用封闭schema，额外必需凭证不能被悄悄丢弃。
        // 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md §8。
        return new CardshopAssetCodec().toFact(asset);
    }
    private static byte[] crypt(int mode, byte[] bytes, String key) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
        cipher.init(mode,new SecretKeySpec(key.getBytes(StandardCharsets.US_ASCII),"AES")); return cipher.doFinal(bytes);
    }
    public static OperationOutcome unknown() { return OperationOutcome.builder().outcomeClass(OperationOutcomeClass.RESULT_UNKNOWN).build(); }
    public static OperationOutcome manual() { return OperationOutcome.builder().outcomeClass(OperationOutcomeClass.MANUAL_REQUIRED).build(); }
    private static OperationOutcome outcome(OperationOutcomeClass result, CardshopOrderFact fact,List<OperationAssetFact> assets,Long settlement) {
        return OperationOutcome.builder().outcomeClass(result).externalOrderNo(fact.orderSn()).reportedSettlementAmount(settlement)
                .protocolFact(fact).assets(assets).build();
    }
    private static String text(JsonNode node,String field) { var value=node.get(field); require(value!=null && value.isTextual()); return value.textValue(); }
    private static String nullableText(JsonNode node,String field) { require(node.has(field)); return node.get(field).isNull()?null:text(node,field); }
    private static boolean bool(JsonNode node,String field) { var value=node.get(field); require(value!=null && value.isBoolean()); return value.booleanValue(); }
    private static int integer(JsonNode node,String field) { var value=node.get(field); require(value!=null && value.isIntegralNumber() && value.canConvertToInt()); return value.intValue(); }
    private static long decimal(JsonNode node,String field) { String value=text(node,field); require(value.matches("0|[1-9][0-9]{0,18}")); return Long.parseLong(value); }
    private static OffsetDateTime date(String value) { try { return OffsetDateTime.parse(value); } catch (DateTimeParseException failure) { throw new IllegalArgumentException("卡管日期格式错误"); } }
    private static void identifier(String value,int max) { require(value!=null && value.length()<=max && value.matches("[A-Za-z0-9_-]+")); }
    private static boolean nonblank(String value) { return value!=null && !value.isBlank(); }
    private static void require(boolean valid) { if (!valid) throw new IllegalArgumentException("卡管原单事实不完整或冲突"); }
}
