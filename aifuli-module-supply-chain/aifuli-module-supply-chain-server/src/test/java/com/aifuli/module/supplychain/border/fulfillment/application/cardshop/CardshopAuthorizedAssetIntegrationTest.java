package com.aifuli.module.supplychain.border.fulfillment.application.cardshop;

import static org.assertj.core.api.Assertions.*;

import com.aifuli.module.supplychain.api.auth.ProjectAuthOperations;
import com.aifuli.module.supplychain.border.fulfillment.application.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.infrastructure.security.ProjectCallContextAccessor.StandardProductContext;
import com.aifuli.module.supplychain.supplieradapter.cardshop.CardshopProtocol;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/** 真实受控claim/apply、资金提交后由公开标准授权入口取回资产，不用反射推进业务状态。 */
class CardshopAuthorizedAssetIntegrationTest {
    static CardshopIntegrationSupport db;
    static AnnotationConfigApplicationContext queryContext;
    static final ObjectMapper JSON = new ObjectMapper();

    @BeforeAll
    static void start() {
        db = new CardshopIntegrationSupport();
        queryContext = new AnnotationConfigApplicationContext();
        queryContext.setParent(db.context);
        queryContext.register(QueryConfig.class);
        queryContext.refresh();
    }

    @AfterAll
    static void stop() {
        if (queryContext != null) queryContext.close();
        if (db != null) db.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"CARD_CODE_SECRET", "VOUCHER_CODE", "VOUCHER_URL"})
    void publicControlledSuccessRoundTripsAllFieldsAndRejectsOtherBuyer(String type)
            throws Exception {
        var fixture = db.seed();
        receipt(fixture);
        var ticket = db.ticket(fixture);
        var lifecycle = db.context.getBean(CardshopFulfillmentLifecycle.class);
        var permit = lifecycle.claim(ticket.operationNo(), ticket, false, null);
        assertThat(permit).isNotNull();
        ObjectNode response;
        try (var input = getClass().getResourceAsStream("/cardshop/coupon-v1-vectors.json")) {
            response = (ObjectNode) JSON.readTree(input).path("orders").get(5).path("response");
        }
        response.put("out_order_sn", ticket.billno());
        ObjectNode order = (ObjectNode) response.get("order");
        order.put("out_order_sn", ticket.billno())
                .put("product_id", ticket.externalSkuCode())
                .put("order_sn", "EXTERNAL_" + fixture.bo().getId());
        ObjectNode a = (ObjectNode) order.path("assets").get(0);
        a.put("asset_id", "ASSET_" + fixture.bo().getId())
                .put("asset_type", type)
                .putNull("card_code")
                .putNull("card_secret")
                .putNull("voucher_code")
                .putNull("voucher_url")
                .put("validity_unknown", true)
                .putNull("valid_until")
                .put("validity_rule", " 原规则：按激活日生效，无法确定到期日 ");
        String primary = "  SYNTHETIC-" + fixture.bo().getId() + " \n";
        String secret = " PASS-002  ";
        String url = "https://example.invalid/redeem?a=" + fixture.bo().getId() + "&sig=a%2Bb%3D";
        switch (type) {
            case "CARD_CODE_SECRET" -> {
                a.put("card_code", primary);
                a.put("card_secret", secret);
            }
            case "VOUCHER_CODE" -> a.put("voucher_code", primary);
            case "VOUCHER_URL" -> a.put("voucher_url", url);
        }
        var outcome = new CardshopProtocol().parse(ticket, response);
        assertThat(outcome.outcomeClass()).isEqualTo(OperationOutcomeClass.SUCCEEDED);
        lifecycle.apply(permit, outcome, "asset-it");
        assertThat(db.amount(fixture, "committed_amount")).isEqualTo(12000);
        var queries = queryContext.getBean(ProjectStandardAssetQueryService.class);
        var context =
                new StandardProductContext(
                        1L,
                        db.buyerId,
                        "project-app",
                        7,
                        ProjectAuthOperations.STANDARD_ORDER_ASSET_QUERY);
        var result =
                queries.query(context, fixture.order().getBuyerOrderNo()).getAssets().getFirst();
        assertThat(result.getAssetType()).isEqualTo(type);
        assertThat(result.getCardCode())
                .isEqualTo(type.equals("CARD_CODE_SECRET") ? primary : null);
        assertThat(result.getCardSecret())
                .isEqualTo(type.equals("CARD_CODE_SECRET") ? secret : null);
        assertThat(result.getVoucherCode()).isEqualTo(type.equals("VOUCHER_CODE") ? primary : null);
        assertThat(result.getVoucherUrl()).isEqualTo(type.equals("VOUCHER_URL") ? url : null);
        assertThat(result.getValidUntil()).isNull();
        assertThat(result.getValidTimeRaw()).isEqualTo(" 原规则：按激活日生效，无法确定到期日 ");
        assertThatThrownBy(
                        () ->
                                queries.query(
                                        new StandardProductContext(
                                                1L,
                                                db.buyerId + 1,
                                                "project-app",
                                                7,
                                                ProjectAuthOperations.STANDARD_ORDER_ASSET_QUERY),
                                        fixture.order().getBuyerOrderNo()))
                .isInstanceOf(ProjectStandardAssetQueryFailure.class);
        lifecycle.apply(permit, outcome, "asset-it-repeat");
        assertThat(queries.query(context, fixture.order().getBuyerOrderNo()).getAssets())
                .hasSize(1);
        assertThat(db.amount(fixture, "committed_amount")).isEqualTo(12000);
    }

    private void receipt(CardshopIntegrationSupport.Fixture f) {
        db.jdbc.update(
                "INSERT INTO"
                    + " sc_fulfillment_acceptance_receipt(id,receipt_no,project_id,buyer_id,buyer_order_no,buyer_sku_code,quantity,target_schema_code,target_digest,invariant_fingerprint,request_fingerprint,listing_version_no,listing_version_id,status,result_order_id,result_order_no,result_fulfillment_request_no,accepted_at,created_at,updated_at,version)"
                    + " VALUES(?,?,?,?,?,'sku',1,'VOUCHER_DELIVERY_TARGET',UNHEX(REPEAT('00',32)),UNHEX(REPEAT('00',32)),UNHEX(REPEAT('00',32)),1,1,10,?,?,?,CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3),1)",
                f.order().getAcceptanceReceiptId(),
                "AR_" + f.order().getId(),
                1,
                db.buyerId,
                f.order().getBuyerOrderNo(),
                f.order().getId(),
                f.order().getOrderNo(),
                f.request().getRequestNo());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @Import({
        ProjectStandardOrderQueryService.class,
        ProjectStandardAssetQueryService.class,
        ProjectStandardAssetAuditService.class,
        ProjectStandardAssetPayloadDecoder.class
    })
    static class QueryConfig {}
}
