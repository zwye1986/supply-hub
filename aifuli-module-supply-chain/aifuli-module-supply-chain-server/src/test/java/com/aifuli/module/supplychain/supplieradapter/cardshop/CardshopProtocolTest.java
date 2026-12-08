package com.aifuli.module.supplychain.supplieradapter.cardshop;

import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** 独立合成向量与不对称金额检验卡管协议，不引用卡管实现包。 */
class CardshopProtocolTest {
    private final ObjectMapper json = new ObjectMapper();
    private final CardshopProtocol protocol = new CardshopProtocol();
    private JsonNode vectors() throws Exception {
        try (var input = getClass().getResourceAsStream("/cardshop/coupon-v1-vectors.json")) {
            return json.readTree(input);
        }
    }
    static OperationTicket ticket() {
        return OperationTicket.builder().operationNo("OP_Test-1").bOrderNo("BO_Test-1").billno("BO_Test-1")
                .adapterType("CARDSHOP_ORDER_V1").operationKind(FulfillmentOperationKind.FULFILL)
                .externalSkuCode("STOCK_01").quantity(1).expectedSupplierSettlementAmount(10300L)
                .cardshopCredentialMaterial(new OperationTicket.CardshopCredentialMaterial("synthetic-app", "0123456789abcdef"))
                .build();
    }
    @Test void signingMatchesIndependentCardshopVectorIncludingIntegerQuantity() throws Exception {
        var expected = vectors().get("signed_create").get("request");
        var actual = protocol.request(ticket(), false, 1800000000L, "0123456789abcdef0123456789abcdef");
        assertThat(actual).isEqualTo(expected);
        assertThat(actual.get("quantity").isIntegralNumber()).isTrue();
        var query = protocol.request(ticket(), true, 1800000000L, "0123456789abcdef0123456789abcdef");
        assertThat(query.get("operation").textValue()).isEqualTo("ORDER_QUERY");
        assertThat(query.has("product_id")).isFalse(); assertThat(query.has("expected_total_price_fen")).isFalse();
    }
    @Test void allIndependentOrderVectorsKeepRefundPendingAndNotFoundNonTerminal() throws Exception {
        for (var vector : vectors().get("orders")) {
            var result = protocol.parse(ticket(), vector.get("response"));
            assertThat(result.outcomeClass().name()).as(vector.get("name").asText()).isEqualTo(vector.get("expected_outcome").asText());
            assertThat(result.toString()).doesNotContain("SYNTHETIC-001", "PASS-002");
            if (result.rawObservation() != null) assertThat(result.rawObservation().rawPayload()).isNull();
        }
    }
    /** 账证冲突必须保留完整协议事实供管理端持续可见，不得按无事实manual()丢弃观察。设计§4.5。 */
    @Test void reconcileRequiredKeepsProtocolFactForManualReconciliation() throws Exception {
        JsonNode response = null;
        for (var vector : vectors().get("orders")) {
            if ("failed_final_reconcile_required".equals(vector.get("name").asText())) response = vector.get("response");
        }
        assertThat(response).as("对账冲突向量存在").isNotNull();
        var result = protocol.parse(ticket(), response);
        assertThat(result.outcomeClass()).isEqualTo(OperationOutcomeClass.MANUAL_REQUIRED);
        assertThat(result.protocolFact()).isInstanceOf(CardshopOrderFact.class);
        var fact = (CardshopOrderFact) result.protocolFact();
        assertThat(fact.state()).isEqualTo(CardshopOrderFact.STATE_FAILED_FINAL);
        assertThat(fact.chargeState()).isEqualTo(CardshopOrderFact.CHARGE_RECONCILE_REQUIRED);
        assertThat(fact.refundedAmountFen()).isZero();
        assertThat(fact.refundRecordId()).isNull();
        // 已退款金额与对账冲突矛盾时仍转人工，但不得伪造退款凭证事实。
        var conflicting = response.deepCopy();
        ((ObjectNode) conflicting.get("order")).put("refunded_amount_fen", "10300");
        var rejected = protocol.parse(ticket(), conflicting);
        assertThat(rejected.outcomeClass()).isEqualTo(OperationOutcomeClass.MANUAL_REQUIRED);
        assertThat(rejected.protocolFact()).isNull();
    }
    private ObjectNode success() throws Exception { return (ObjectNode) vectors().get("orders").get(5).get("response").deepCopy(); }
    @Test void higherAndLowerCardshopChargesAreAcceptedWithoutChangingTheReferencePrice() throws Exception {
        for (long charged : new long[]{9800, 10900}) {
            var response = success();
            var order = (ObjectNode) response.get("order");
            String amount = Long.toString(charged);
            order.put("unit_price_fen", amount).put("total_price_fen", amount).put("charged_amount_fen", amount);
            var outcome = protocol.parse(ticket(), response);
            assertThat(outcome.outcomeClass()).as("actual charge %s", charged).isEqualTo(OperationOutcomeClass.SUCCEEDED);
            assertThat(outcome.reportedSettlementAmount()).isEqualTo(charged);
        }
    }
    @Test void initialCommittedAcceptanceUsesVersionZeroAndStillRequiresAllFundingFacts() throws Exception {
        var body = success();
        var order = (ObjectNode) body.get("order");
        order.put("state", "ACCEPTED").put("version", "0").put("delivery_closed", false)
                .put("delivered_quantity", 0).set("assets", json.createArrayNode());
        assertThat(protocol.parse(ticket(), body).outcomeClass()).isEqualTo(OperationOutcomeClass.ACCEPTED);
        order.put("version", "-1");
        assertThat(protocol.parse(ticket(), body).outcomeClass()).isEqualTo(OperationOutcomeClass.MANUAL_REQUIRED);
    }
    @Test void missingUnknownAndConflictingFieldsNeverBecomeBusinessRejection() throws Exception {
        for (String field : List.of("delivery_closed", "delivered_quantity", "version", "charged_amount_fen", "payment_record_id", "state")) {
            var body = success(); ((ObjectNode) body.get("order")).remove(field);
            assertThat(protocol.parse(ticket(), body).outcomeClass()).as(field).isEqualTo(OperationOutcomeClass.MANUAL_REQUIRED);
        }
        for (var entry : Map.of("state", "NEW_STATE", "quantity", "1", "total_price_fen", "10299",
                "currency", "USD", "product_id", "OTHER", "out_order_sn", "OTHER", "order_sn", "").entrySet()) {
            var body = success(); ((ObjectNode) body.get("order")).put(entry.getKey(), entry.getValue());
            assertThat(protocol.parse(ticket(), body).outcomeClass()).as(entry.getKey()).isEqualTo(OperationOutcomeClass.MANUAL_REQUIRED);
        }
        var pinned = ticket().toBuilder().externalOrderNo("ORIGINAL").build();
        assertThat(protocol.parse(pinned, success()).outcomeClass()).isEqualTo(OperationOutcomeClass.MANUAL_REQUIRED);
    }
    @Test void incompleteAssetsAndInvalidDatesAreManualAndOriginalBytesAreRetained() throws Exception {
        var body = success(); var asset = (ObjectNode) body.get("order").get("assets").get(0);
        asset.remove("card_secret");
        assertThat(protocol.parse(ticket(), body).outcomeClass()).isEqualTo(OperationOutcomeClass.MANUAL_REQUIRED);
        body = success(); asset = (ObjectNode) body.get("order").get("assets").get(0);
        asset.put("valid_until", "2027-11-13T23:59:59");
        assertThat(protocol.parse(ticket(), body).outcomeClass()).isEqualTo(OperationOutcomeClass.MANUAL_REQUIRED);
        var outcome = protocol.parse(ticket(), success());
        assertThat(outcome.assets()).hasSize(1);
        assertThat(outcome.assets().getFirst().cardNo()).isEqualTo("  SYNTHETIC-001 ");
        assertThat(outcome.assets().getFirst().cardSecret()).isEqualTo(" PASS-002  ");
        assertThat(outcome.assets().getFirst().protectedPayload()).isNotEmpty();
        assertThat(new String(outcome.assets().getFirst().protectedPayload(), StandardCharsets.UTF_8)).contains("cardshopAsset");
        assertThatThrownBy(() -> json.writeValueAsString(outcome.protocolFact())).isInstanceOf(Exception.class);
    }
    @Test void voucherCodeAndUrlKeepOriginalValueAndExplicitUnknownValidity() throws Exception {
        for (var type : Map.of("VOUCHER_CODE","voucher_code","VOUCHER_URL","voucher_url").entrySet()) {
            var body = success(); var asset = (ObjectNode)body.get("order").get("assets").get(0);
            String original = type.getKey().equals("VOUCHER_URL")?"HTTPS://example.invalid/redeem?x=A%2FB&y=+":"  voucher-原值  ";
            asset.put("asset_type",type.getKey()).putNull("card_code").putNull("card_secret")
                    .putNull("voucher_code").putNull("voucher_url").put(type.getValue(),original)
                    .put("validity_unknown",true).putNull("valid_until");
            var result = protocol.parse(ticket(),body);
            assertThat(result.outcomeClass()).isEqualTo(OperationOutcomeClass.SUCCEEDED);
            assertThat(result.assets().getFirst().cardNo()).isEqualTo(original);
            assertThat(result.assets().getFirst().cardSecret()).isNull();
            assertThat(result.assets().getFirst().validUntil()).isNull();
            JsonNode payload = json.readTree(result.assets().getFirst().protectedPayload());
            assertThat(payload.path("cardshopAsset").path(type.getValue()).asText()).isEqualTo(original);
            asset.put("validity_unknown",false);
            assertThat(protocol.parse(ticket(),body).outcomeClass()).isEqualTo(OperationOutcomeClass.MANUAL_REQUIRED);
        }
    }
    @Test void boundNotFoundPreservesSupplierResultWithoutAuthorizingClosure() {
        var body = json.createObjectNode().put("protocol_version", "1").put("out_order_sn", ticket().billno())
                .put("result_code", "NOT_FOUND").putNull("order");
        var result = protocol.parse(ticket(), body);
        assertThat(result.outcomeClass()).isEqualTo(OperationOutcomeClass.RESULT_UNKNOWN);
        assertThat(result.externalErrorCode()).isEqualTo("NOT_FOUND");
        assertThat(CardshopProtocol.unknown().externalErrorCode()).isNull();
        body.put("out_order_sn", "OTHER");
        assertThat(protocol.parse(ticket(), body).externalErrorCode()).isNull();
    }

    @Test void encryptedEnvelopeUsesEcbAndRejectsMalformedPayloadWithoutLeakingIt() throws Exception {
        String text = json.writeValueAsString(success());
        var cipher = javax.crypto.Cipher.getInstance("AES/ECB/PKCS5Padding");
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, new javax.crypto.spec.SecretKeySpec("0123456789abcdef".getBytes(StandardCharsets.US_ASCII), "AES"));
        String encrypted = Base64.getEncoder().encodeToString(cipher.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        assertThat(protocol.decodeEnvelope(ticket(), json.createObjectNode().put("code", 200).put("data", encrypted)).outcomeClass())
                .isEqualTo(OperationOutcomeClass.SUCCEEDED);
        assertThat(protocol.decodeEnvelope(ticket(), json.createObjectNode().put("code", 511).put("msg", "secret")).outcomeClass())
                .isEqualTo(OperationOutcomeClass.RESULT_UNKNOWN);
        assertThat(protocol.decodeEnvelope(ticket(), json.createObjectNode().put("code", 200).put("data", "damaged-secret")).outcomeClass())
                .isEqualTo(OperationOutcomeClass.RESULT_UNKNOWN);
        assertThat(protocol.decodeEnvelope(ticket(), json.createObjectNode().put("code", 4294967496L).put("data", encrypted)).outcomeClass())
                .isEqualTo(OperationOutcomeClass.RESULT_UNKNOWN);
    }
}
