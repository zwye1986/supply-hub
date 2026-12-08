package com.aifuli.module.supplychain.interfaceapi.open.project;

import com.aifuli.module.supplychain.api.auth.ProjectAuthOperations;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationExecuteHandler;
import com.aifuli.module.supplychain.border.fulfillment.application.cardshop.CardshopRecoveryTimerHandler;
import com.aifuli.module.supplychain.border.order.domain.BOrderSettlementStatus;
import com.aifuli.module.supplychain.infrastructure.timer.TimerTaskContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 两个独立JDK/数据库的真实HTTP闭环，不以adapter或资金/资产写库替代下单。
 * 手动投递生产Timer入口只控制执行时序；生产验签、路由、执行器、卡管controller/service/stock均保留。
 * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#12-必须验证的场景。
 */
class CardshopEndToEndIntegrationTest {
    private static final long BUYER_SETTLEMENT_FEN = 12_000;
    private static final long SUPPLIER_SETTLEMENT_FEN = 10_300;
    private static final long CARD_SHOP_OPENING_FEN = 50_000;
    private static final String ORDERS = ProjectAuthOperations.STANDARD_ORDERS_PATH;
    private CardshopEndToEndFixture fixture;

    private void start(long frozenSupplierQuoteFen) throws Exception {
        fixture = new CardshopEndToEndFixture();
        fixture.start(frozenSupplierQuoteFen);
    }

    @AfterEach
    void stop() throws Exception {
        if (fixture != null) fixture.close();
    }

    @ParameterizedTest
    @ValueSource(longs = {10_000, 10_500})
    void signedOrderDeliversOriginalStockAssetAndSettlesOnceAcrossRestartAndDuplicateMessages(long frozenSupplierQuoteFen) throws Exception {
        start(frozenSupplierQuoteFen);
        // 两端均使用合成卡；比较只断言boolean，失败报告也不能回显卡原值。
        String cardCode = "  T11-CARD-001 \n";
        String cardSecret = " T11-SECRET-001  ";
        fixture.control("/__test/stock", Map.of("productId", "child-1", "cardCode", cardCode, "cardSecret", cardSecret));
        Order order = create("T11-SUCCESS");
        assertReservation(order, BUYER_SETTLEMENT_FEN, 0, 0);
        execute(order);
        fixture.recoverCardshop();
        recover(order);

        assertReservation(order, 0, BUYER_SETTLEMENT_FEN, 0);
        assertThat(fixture.scalar("SELECT buyer_settlement_amount FROM sc_supply_chain_order WHERE order_no=?", order.orderNo()))
                .isEqualTo(BUYER_SETTLEMENT_FEN);
        assertThat(fixture.scalar("SELECT expected_supplier_settlement_amount FROM sc_b_order WHERE order_id=?", order.orderId()))
                .isEqualTo(frozenSupplierQuoteFen);
        assertThat(fixture.scalar("SELECT reported_supplier_settlement_amount FROM sc_b_order WHERE order_id=?", order.orderId()))
                .isEqualTo(SUPPLIER_SETTLEMENT_FEN);
        assertThat(fixture.scalar("SELECT confirmed_supplier_settlement_amount FROM sc_b_order WHERE order_id=?", order.orderId()))
                .isEqualTo(SUPPLIER_SETTLEMENT_FEN);
        assertThat(fixture.scalar("SELECT settlement_status FROM sc_b_order WHERE order_id=?", order.orderId()))
                .isEqualTo(BOrderSettlementStatus.MATCHED.getCode());
        assertCardshopMoney(CARD_SHOP_OPENING_FEN - SUPPLIER_SETTLEMENT_FEN, 1, 0, 1);
        assertOriginalIdentity(order);
        assertAuthorizedAsset(order, cardCode, cardSecret);
        byte[] ciphertext = fixture.jdbc.queryForObject("SELECT a.encrypted_payload FROM sc_fulfillment_asset a "
                + "JOIN sc_b_order b ON a.b_order_id=b.id WHERE b.order_id=?", byte[].class, order.orderId());
        String stored = new String(ciphertext, StandardCharsets.ISO_8859_1);
        assertThat(stored.contains(cardCode) || stored.contains(cardSecret)).as("资产必须加密落库").isFalse();

        fixture.restartSupplyChain();
        for (int duplicate = 0; duplicate < 2; duplicate++) {
            execute(order);
            fixture.recoverCardshop();
            recover(order);
            fixture.signed(ORDERS + "/query", Map.of("buyerOrderNo", order.buyerOrderNo()));
            assertAuthorizedAsset(order, cardCode, cardSecret);
        }
        assertReservation(order, 0, BUYER_SETTLEMENT_FEN, 0);
        assertLedger(order, "COMMIT", 1);
        assertLedger(order, "RELEASE", 0);
        assertCardshopMoney(CARD_SHOP_OPENING_FEN - SUPPLIER_SETTLEMENT_FEN, 1, 0, 1);
        assertThat(assetCount(order)).isEqualTo(1);
        assertThat(fixture.createCalls()).as("重复任务不能重发create").isEqualTo(1);
    }

    @Test
    void failedStockOrderKeepsBuyerReservationUntilRealRefundTransactionAndReceiptCommit() throws Exception {
        start(10_000);
        // 卡管初始无库存，两条真实stock候选均失败；退款worker由卡管测试进程暂停。
        Order order = create("T11-REFUND");
        execute(order);
        fixture.recoverCardshop();
        recover(order);
        assertThat(fixture.state().path("refundPaused").asBoolean()).isTrue();
        assertCardshopMoney(CARD_SHOP_OPENING_FEN - SUPPLIER_SETTLEMENT_FEN, 1, 0, 0);
        assertReservation(order, BUYER_SETTLEMENT_FEN, 0, 0);
        assertLedger(order, "RELEASE", 0);
        assertThat(assetCount(order)).isZero();
        assertOriginalIdentity(order);

        // 重启后继续查同一原单，暂停退款时不能因FAILED_FINAL先释放采购商预占。
        fixture.restartSupplyChain();
        recover(order);
        assertReservation(order, BUYER_SETTLEMENT_FEN, 0, 0);
        fixture.control("/__test/refund/resume", Map.of());
        fixture.recoverCardshop();
        recover(order);
        assertCardshopMoney(CARD_SHOP_OPENING_FEN, 1, 1, 0);
        JsonNode refunded = fixture.supplierIdentity();
        assertThat(refunded.path("charge_state").asText()).isEqualTo("REFUNDED");
        assertThat(refunded.path("refunded_amount_fen").asLong()).isEqualTo(SUPPLIER_SETTLEMENT_FEN);
        assertThat(refunded.path("payment_record_id").asText()).isNotBlank();
        assertThat(refunded.path("refund_record_id").asText()).isNotBlank();
        assertReservation(order, 0, 0, BUYER_SETTLEMENT_FEN);
        assertLedger(order, "RELEASE", 1);
        assertLedger(order, "COMMIT", 0);

        fixture.restartSupplyChain();
        for (int duplicate = 0; duplicate < 2; duplicate++) {
            fixture.recoverCardshop();
            execute(order);
            recover(order);
            fixture.signed(ORDERS + "/query", Map.of("buyerOrderNo", order.buyerOrderNo()));
        }
        assertReservation(order, 0, 0, BUYER_SETTLEMENT_FEN);
        assertLedger(order, "RELEASE", 1);
        assertCardshopMoney(CARD_SHOP_OPENING_FEN, 1, 1, 0);
        assertThat(assetCount(order)).isZero();
        assertThat(fixture.createCalls()).isEqualTo(1);
    }

    @Test
    void lostCreateResponseOnlyQueriesOriginalOrderAndNeverPurchasesASecondCard() throws Exception {
        start(SUPPLIER_SETTLEMENT_FEN);
        fixture.control("/__test/stock", Map.of("productId", "child-1", "cardCode", "T11-LOST-CARD", "cardSecret", "T11-LOST-SECRET"));
        fixture.dropNextCreateResponse();
        Order order = create("T11-LOST");
        execute(order);
        assertReservation(order, BUYER_SETTLEMENT_FEN, 0, 0);
        fixture.recoverCardshop();
        fixture.restartSupplyChain();
        recover(order);
        assertReservation(order, 0, BUYER_SETTLEMENT_FEN, 0);
        assertAuthorizedAsset(order, "T11-LOST-CARD", "T11-LOST-SECRET");
        assertOriginalIdentity(order);
        recover(order);
        execute(order);
        assertThat(fixture.createCalls()).isEqualTo(1);
        assertThat(fixture.queryCalls()).isGreaterThanOrEqualTo(1);
        assertLedger(order, "COMMIT", 1);
        assertThat(assetCount(order)).isEqualTo(1);
        assertCardshopMoney(CARD_SHOP_OPENING_FEN - SUPPLIER_SETTLEMENT_FEN, 1, 0, 1);
    }

    @Test
    void definiteFirstStockFailureMovesToSecondRealStockCandidateWithoutSecondCharge() throws Exception {
        start(SUPPLIER_SETTLEMENT_FEN);
        // 两条候选都是真实stock实现，不是第二个外部渠道的认证或灰度证据。
        fixture.control("/__test/stock", Map.of("productId", "child-2", "cardCode", "T11-FALLBACK-CARD", "cardSecret", "T11-FALLBACK-SECRET"));
        Order order = create("T11-FALLBACK");
        execute(order);
        fixture.recoverCardshop();
        recover(order);
        assertThat(fixture.state().path("attemptCount").asLong()).isEqualTo(2);
        assertOriginalIdentity(order);
        assertAuthorizedAsset(order, "T11-FALLBACK-CARD", "T11-FALLBACK-SECRET");
        assertReservation(order, 0, BUYER_SETTLEMENT_FEN, 0);
        assertCardshopMoney(CARD_SHOP_OPENING_FEN - SUPPLIER_SETTLEMENT_FEN, 1, 0, 1);
        fixture.recoverCardshop();
        recover(order);
        assertLedger(order, "COMMIT", 1);
        assertThat(fixture.createCalls()).isEqualTo(1);
        assertThat(assetCount(order)).isEqualTo(1);
    }

    private Order create(String buyerOrderNo) {
        fixture.quote(buyerOrderNo);
        JsonNode data = fixture.signed(ORDERS, Map.of("buyerOrderNo", buyerOrderNo,
                "buyerSkuCode", CardshopEndToEndFixture.BUYER_SKU, "quantity", 1,
                "target", Map.of("deliveryMode", "BUYER_ASSET_QUERY")));
        assertThat(data.path("orderNo").isTextual()).as("签名HTTP订单必须真实受理").isTrue();
        String orderNo = data.path("orderNo").asText();
        long orderId = fixture.scalar("SELECT id FROM sc_supply_chain_order WHERE order_no=?", orderNo);
        Map<String, Object> row = fixture.jdbc.queryForMap("""
                SELECT op.operation_no, r.request_no FROM sc_fulfillment_operation op
                JOIN sc_b_order b ON op.b_order_id=b.id
                JOIN sc_fulfillment_request r ON b.fulfillment_request_id=r.id
                WHERE b.order_id=? ORDER BY op.sequence_no DESC LIMIT 1
                """, orderId);
        return new Order(buyerOrderNo, orderNo, orderId, (String) row.get("operation_no"), (String) row.get("request_no"));
    }

    private void execute(Order order) throws Exception {
        fixture.server.getBean(FulfillmentOperationExecuteHandler.class).handle(timerContext(),
                fixture.json.createObjectNode().put("operationNo", order.operationNo()));
    }

    private void recover(Order order) {
        // 仅让真实持久租约/退避到期，不写入业务状态、金额、资产或协议结果。
        fixture.jdbc.update("UPDATE sc_fulfillment_operation SET execution_lease_until=DATE_SUB(NOW(3),INTERVAL 1 SECOND), "
                + "next_recover_at=DATE_SUB(NOW(3),INTERVAL 1 SECOND) WHERE operation_no=?", order.operationNo());
        long generation = fixture.scalar("SELECT execution_generation FROM sc_fulfillment_operation WHERE operation_no=?", order.operationNo());
        fixture.server.getBean(CardshopRecoveryTimerHandler.class).handle(timerContext(), fixture.json.createObjectNode()
                .put("operationNo", order.operationNo()).put("generation", generation).put("originTraceId", "t11"));
    }

    private TimerTaskContext timerContext() { return new TimerTaskContext("T11", 1L, 1, 1L, "t11-worker"); }

    private void assertAuthorizedAsset(Order order, String code, String secret) {
        JsonNode data = fixture.signed(ORDERS + "/assets/query", Map.of("buyerOrderNo", order.buyerOrderNo()));
        JsonNode assets = data.path("assets");
        assertThat(assets.size()).isEqualTo(1);
        assertThat(assets.get(0).path("cardCode").asText().equals(code)).as("卡号字节原值保真，不在报告中输出原值").isTrue();
        assertThat(assets.get(0).path("cardSecret").asText().equals(secret)).as("卡密字节原值保真，不在报告中输出原值").isTrue();
    }

    private void assertReservation(Order order, long remaining, long committed, long released) {
        Map<String, Object> row = fixture.jdbc.queryForMap("SELECT remaining_amount, committed_amount, released_amount "
                + "FROM sc_fund_reservation WHERE reference_no=?", order.requestNo());
        assertThat(((Number) row.get("remaining_amount")).longValue()).isEqualTo(remaining);
        assertThat(((Number) row.get("committed_amount")).longValue()).isEqualTo(committed);
        assertThat(((Number) row.get("released_amount")).longValue()).isEqualTo(released);
    }

    private void assertLedger(Order order, String entryType, long expectedCount) {
        assertThat(fixture.scalar("SELECT COUNT(*) FROM sc_account_ledger WHERE reference_no=? AND entry_type=?",
                order.requestNo(), entryType)).isEqualTo(expectedCount);
    }

    private long assetCount(Order order) {
        return fixture.scalar("SELECT COUNT(*) FROM sc_fulfillment_asset a JOIN sc_b_order b ON a.b_order_id=b.id WHERE b.order_id=?", order.orderId());
    }

    private void assertCardshopMoney(long balance, long payments, long refunds, long outbound) {
        JsonNode state = fixture.state();
        assertThat(state.has("balanceFen")).as("卡管最终fixture契约必须提供余额分").isTrue();
        assertThat(state.path("balanceFen").asLong()).isEqualTo(balance);
        assertThat(state.path("paymentCount").asLong()).isEqualTo(payments);
        assertThat(state.path("refundCount").asLong()).isEqualTo(refunds);
        assertThat(state.path("outputCount").asLong()).isEqualTo(outbound);
        assertThat(state.path("rootCount").asLong()).isEqualTo(1);
        assertThat(state.path("ownerCount").asLong()).isEqualTo(1);
    }

    private void assertOriginalIdentity(Order order) {
        String billno = fixture.jdbc.queryForObject("SELECT billno FROM sc_b_order WHERE order_id=?", String.class, order.orderId());
        JsonNode identity = fixture.supplierIdentity();
        assertThat(identity.path("out_order_sn").asText()).isEqualTo(billno);
        String external = fixture.jdbc.queryForObject("SELECT external_order_no FROM sc_b_order WHERE order_id=?", String.class, order.orderId());
        assertThat(identity.path("order_sn").asText()).isEqualTo(external);
        assertThat(fixture.scalar("SELECT COUNT(*) FROM sc_b_order WHERE order_id=?", order.orderId())).isEqualTo(1);
    }

    private record Order(String buyerOrderNo, String orderNo, long orderId, String operationNo, String requestNo) { }
}
