package com.aifuli.module.supplychain.border.fulfillment.application.cardshop;

import com.aifuli.module.supplychain.border.fulfillment.application.SupplierOrderLifecycle;
import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;

class CardshopSettlementIntegrationTest {
    static CardshopIntegrationSupport db;
    @BeforeAll static void start() { db = new CardshopIntegrationSupport(); }
    @AfterAll static void stop() { if (db != null) db.close(); }

    @Test void genericRejectionCannotReleaseCardshopRefundPending() {
        var f = db.seed();
        var pending = new CardshopOrderFact("CS_1", f.bo().getBillno(), 1, "FAILED_FINAL", true, 0,
                "REFUND_PENDING", 10300, 0, "PAY_1", null);
        var falseRejection = OperationOutcome.builder().outcomeClass(OperationOutcomeClass.REJECTED).protocolFact(pending).build();
        assertThatThrownBy(() -> db.context.getBean(SupplierOrderLifecycle.class)
                .transition(f.op().getOperationNo(), falseRejection, "it")).isInstanceOf(IllegalStateException.class);
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
        assertThat(db.amount(f, "released_amount")).isZero();
    }

    @Test void refundPendingRetainsFullReservationThenFullReceiptReleasesExactlyOnce() {
        var f = db.seed();
        var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
        var first = flow.claim(f.op().getOperationNo(), db.ticket(f), false, null);
        flow.apply(first, failed(f, 1, "REFUND_PENDING", 0, null, "CS_1"), "it");
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
        assertThat(db.amount(f, "released_amount")).isZero();
        due(f);
        var second = flow.claim(f.op().getOperationNo(), db.ticket(f), true, first.generation());
        var receipt = failed(f, 2, "REFUNDED", 10300, "REFUND_1", "CS_1");
        flow.apply(second, receipt, "it");
        flow.apply(second, receipt, "it-repeat");
        assertThat(db.amount(f, "remaining_amount")).isZero();
        assertThat(db.amount(f, "released_amount")).isEqualTo(12000);
        assertThat(db.amount(f, "committed_amount")).isZero();
        assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM sc_account_ledger WHERE reference_no=? AND entry_type='RELEASE'",
                Long.class, f.request().getRequestNo())).isEqualTo(1);
    }

    @Test void partialMissingOrWrongOriginalRefundCannotRelease() {
        for (int variant = 0; variant < 3; variant++) {
            var f = db.seed();
            var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
            var permit = flow.claim(f.op().getOperationNo(), db.ticket(f), false, null);
            if (variant == 2) {
                flow.apply(permit, failed(f, 1, "REFUND_PENDING", 0, null, "CS_ORIGINAL"), "it");
                due(f);
                permit = flow.claim(f.op().getOperationNo(), db.ticket(f), true, permit.generation());
            }
            flow.apply(permit, failed(f, 2, "REFUNDED", variant == 0 ? 10299 : 10300,
                    variant == 1 ? null : "REFUND_1", variant == 2 ? "CS_WRONG" : "CS_ORIGINAL"), "it");
            assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
            assertThat(db.amount(f, "released_amount")).isZero();
            assertThat(db.operation(f).getStatus()).isEqualTo(com.aifuli.module.supplychain.border.order.domain.SupplierOrderOperationStatus.MANUAL.getCode());
            assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_exception_case WHERE operation_id=? AND active_case_flag=1",
                    Long.class, f.op().getId())).isEqualTo(1);
        }
    }

    @Test void closedUnchargedRejectionReleasesBuyerAmountNotSupplierAmount() {
        var f = db.seed(); var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
        var permit = flow.claim(f.op().getOperationNo(), db.ticket(f), false, null);
        var fact = new CardshopOrderFact("CS_REJECT", f.bo().getBillno(), 1, "REJECTED", true, 0, "NOT_CHARGED", 0, 0, null, null);
        flow.apply(permit, OperationOutcome.builder().outcomeClass(OperationOutcomeClass.REJECTED)
                .externalOrderNo(fact.orderSn()).protocolFact(fact).build(), "it");
        assertThat(db.amount(f, "released_amount")).isEqualTo(12000);
        assertThat(db.amount(f, "remaining_amount")).isZero();
    }

    @Test void paidOriginalCannotChangePaymentIdentityOrBecomeUnchargedOnNewerVersion() {
        for (boolean uncharged : new boolean[]{false, true}) {
            var f = db.seed(); var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
            var first = flow.claim(f.op().getOperationNo(), db.ticket(f), false, null);
            flow.apply(first, failed(f, 1, "REFUND_PENDING", 0, null, "CS_1"), "paid");
            due(f);
            var second = flow.claim(f.op().getOperationNo(), db.ticket(f), true, first.generation());
            var fact = new CardshopOrderFact("CS_1_" + f.op().getId(), f.bo().getBillno(), 2,
                    uncharged ? "REJECTED" : "FAILED_FINAL", true, 0, uncharged ? "NOT_CHARGED" : "REFUNDED",
                    uncharged ? 0 : 10300, uncharged ? 0 : 10300, uncharged ? null : "PAY_OTHER",
                    uncharged ? null : "REFUND_1");
            flow.apply(second, OperationOutcome.builder().outcomeClass(OperationOutcomeClass.REJECTED)
                    .externalOrderNo(fact.orderSn()).protocolFact(fact).build(), "changed-payment");
            assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
            assertThat(db.amount(f, "released_amount")).isZero();
            assertThat(db.operation(f).getStatus()).isEqualTo(com.aifuli.module.supplychain.border.order.domain.SupplierOrderOperationStatus.MANUAL.getCode());
        }
    }

    @Test void completeSuccessCommitsBuyerAmountAndPreservesAllThreeEncryptedAssetTypes() {
        for (String type : java.util.List.of("CARD_CODE_SECRET", "VOUCHER_CODE", "VOUCHER_URL")) {
            var f = db.seed(); var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
            var permit = flow.claim(f.op().getOperationNo(), db.ticket(f), false, null);
            var asset = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()
                    .put("sequence_no", 1).put("asset_id", "ASSET_" + f.op().getId()).put("asset_type", type)
                    .put("delivery_schema_version", "1").putNull("card_code").putNull("card_secret")
                    .putNull("voucher_code").putNull("voucher_url").put("validity_unknown", true)
                    .putNull("valid_until").put("validity_rule", " 原规则 ");
            switch (type) {
                case "CARD_CODE_SECRET" -> { asset.put("card_code", "  SYNTHETIC-001 \n"); asset.put("card_secret", " PASS-002  "); }
                case "VOUCHER_CODE" -> asset.put("voucher_code", " SYNTHETIC-003 \n");
                case "VOUCHER_URL" -> asset.put("voucher_url", "https://example.invalid/redeem?a=1&sig=a%2Bb%3D");
            }
            var credential = new CardshopAssetCodec().toFact(asset);
            var success = OperationOutcome.builder().outcomeClass(OperationOutcomeClass.SUCCEEDED)
                    .externalOrderNo("CS_1_" + f.op().getId()).reportedSettlementAmount(10300L).assets(java.util.List.of(credential))
                    .protocolFact(new CardshopOrderFact("CS_1_" + f.op().getId(), f.bo().getBillno(), 1, "SUCCEEDED", true, 1,
                            "CHARGED", 10300, 0, "PAY_1", null)).build();
            flow.apply(permit, success, "success");
            flow.apply(permit, success, "duplicate-success");
            assertThat(db.amount(f, "committed_amount")).isEqualTo(12000);
            assertThat(db.amount(f, "released_amount")).isZero();
            var rows = db.context.getBean(com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentAssetMapper.class)
                    .selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentAssetDO>()
                            .eq(com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentAssetDO::getBOrderId, f.bo().getId()));
            assertThat(rows).hasSize(1);
            var decoded = new com.aifuli.module.supplychain.border.fulfillment.application.ProjectStandardAssetPayloadDecoder(
                    db.context.getBean(com.aifuli.module.supplychain.infrastructure.security.AesGcmEnvelopeCrypto.class),
                    new com.fasterxml.jackson.databind.ObjectMapper(), db.clock).decode(rows.getFirst());
            assertThat(switch (type) {
                case "CARD_CODE_SECRET" -> decoded.getCardCode();
                case "VOUCHER_CODE" -> decoded.getVoucherCode();
                default -> decoded.getVoucherUrl();
            }).isEqualTo(credential.cardNo());
            assertThat(decoded.getCardSecret()).isEqualTo(credential.cardSecret());
            assertThat(decoded.getValidTimeRaw()).isEqualTo(" 原规则 ");
            assertThat(decoded.getValidUntil()).isNull();
            assertThat(flow.apply(permit, failed(f, 2, "REFUNDED", 10300, "REFUND_1", "CS_1"), "opposite-terminal"))
                    .isEqualTo("CARDSHOP_SNAPSHOT_CONFLICT");
            assertThat(db.amount(f, "committed_amount")).isEqualTo(12000);
            assertThat(db.amount(f, "released_amount")).isZero();
            assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_exception_case WHERE operation_id=? AND active_case_flag=1",
                    Long.class, f.op().getId())).isEqualTo(1);
        }
    }

    @Test void fundsFailureRollsBackCheckpointAndBusinessTerminalTogether() {
        var f = db.seed(); var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
        var permit = flow.claim(f.op().getOperationNo(), db.ticket(f), false, null);
        byte[] checkpoint = db.operation(f).getCheckpointCiphertext();
        db.jdbc.execute("ALTER TABLE sc_account_ledger ADD CONSTRAINT ck_cs_release_test CHECK (entry_type <> 'RELEASE' OR reference_no <> '" + f.request().getRequestNo() + "')");
        try {
            assertThatThrownBy(() -> flow.apply(permit, failed(f, 1, "REFUNDED", 10300, "REFUND", "CS_1"), "it"))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(db.operation(f).getCheckpointCiphertext()).containsExactly(checkpoint);
            assertThat(db.operation(f).getStatus()).isEqualTo((short) 20);
            assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
        } finally { db.jdbc.execute("ALTER TABLE sc_account_ledger DROP CHECK ck_cs_release_test"); }
    }

    static OperationOutcome failed(CardshopIntegrationSupport.Fixture f, long version, String charge, long refunded, String receipt, String orderSn) {
        orderSn = orderSn + "_" + f.op().getId();
        return OperationOutcome.builder().outcomeClass(OperationOutcomeClass.REJECTED).externalOrderNo(orderSn)
                .protocolFact(new CardshopOrderFact(orderSn, f.bo().getBillno(), version, "FAILED_FINAL", true, 0,
                        charge, 10300, refunded, "PAY_1", receipt)).build();
    }
    static void due(CardshopIntegrationSupport.Fixture f) {
        db.jdbc.update("UPDATE sc_fulfillment_operation SET execution_lease_until=DATE_SUB(NOW(3),INTERVAL 1 SECOND),next_recover_at=DATE_SUB(NOW(3),INTERVAL 1 SECOND) WHERE id=?", f.op().getId());
    }
}
