package com.aifuli.module.supplychain.border.fulfillment.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aifuli.module.supplychain.border.fulfillment.application.cardshop.CardshopAssetCodec;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.*;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentAssetMapper;
import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.order.dal.dataobject.SupplyChainOrderDO;
import com.aifuli.module.supplychain.border.order.domain.CardOrderSummaryPolicy;
import com.aifuli.module.supplychain.infrastructure.identity.*;
import com.aifuli.module.supplychain.infrastructure.security.AesGcmEnvelopeCrypto;
import com.aifuli.module.supplychain.supplieradapter.cardshop.CardshopProtocol;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 真实MySQL/AES-GCM/HMAC与公开授权查询往返；持久基础通过既有聚合私有入口执行，
 * 不冒充T9受控资金入口。设计：2026-11-13-cardshop-aggregate-supplier-integration-design.md §8。
 */
class CardshopAssetIntegrationTest {
    static ProjectStandardQueryIntegrationSupport db;
    final ObjectMapper json = new ObjectMapper();
    AesGcmEnvelopeCrypto crypto;
    SupplierOrderLifecycle lifecycle;
    FulfillmentAssetMapper mapper;

    @BeforeAll
    static void start() {
        db = new ProjectStandardQueryIntegrationSupport();
    }

    @AfterAll
    static void stop() {
        if (db != null) db.close();
    }

    @BeforeEach
    void setup() {
        db.resetData();
        crypto =
                spy(
                        new AesGcmEnvelopeCrypto(
                                "cardshop-it-v1",
                                Base64.getEncoder().encodeToString(new byte[32]),
                                Base64.getEncoder().encodeToString(new byte[32])));
        when(db.crypto().decrypt(any(), any(), any()))
                .thenAnswer(
                        call ->
                                crypto.decrypt(
                                        call.getArgument(0),
                                        call.getArgument(1),
                                        call.getArgument(2)));
        mapper = db.context.getBean(FulfillmentAssetMapper.class);
        lifecycle =
                new SupplierOrderLifecycle(
                        null,
                        null,
                        null,
                        null,
                        mapper,
                        null,
                        null,
                        null,
                        null,
                        null,
                        new CardOrderSummaryPolicy(),
                        crypto,
                        crypto,
                        new BusinessNoGenerator(new UlidGenerator()),
                        null,
                        json,
                        null,
                        null);
    }

    @Test
    void threeTypesRoundTripThroughPublicAuthorizedQueryWithoutTrimmingOrUrlChanges() {
        for (String type : List.of("CARD_CODE_SECRET", "VOUCHER_CODE", "VOUCHER_URL")) {
            db.resetData();
            when(db.crypto().decrypt(any(), any(), any()))
                    .thenAnswer(
                            call ->
                                    crypto.decrypt(
                                            call.getArgument(0),
                                            call.getArgument(1),
                                            call.getArgument(2)));
            seed();
            var fact = fact(type, false);
            persist(fact);
            var result = db.assets().query(db.assetContext(3, 2), "order").getAssets().getFirst();
            assertThat(result.getAssetType()).isEqualTo(type);
            assertThat(result.getCardCode())
                    .isEqualTo(type.equals("CARD_CODE_SECRET") ? "  SYNTHETIC-001 \n" : null);
            assertThat(result.getCardSecret())
                    .isEqualTo(type.equals("CARD_CODE_SECRET") ? " PASS-002  " : null);
            assertThat(result.getVoucherCode())
                    .isEqualTo(type.equals("VOUCHER_CODE") ? " SYNTHETIC-003 \n" : null);
            assertThat(result.getVoucherUrl())
                    .isEqualTo(
                            type.equals("VOUCHER_URL")
                                    ? "HTTPS://example.invalid/redeem?a=1&sig=a%2Bb%3D"
                                    : null);
            assertThat(result.getValidUntil().toInstant())
                    .isEqualTo(java.time.Instant.parse("2099-11-13T15:59:59Z"));
            assertThat(result.getValidTimeRaw()).isEqualTo(" 原认证有效期规则 ");
            assertThatThrownBy(() -> db.assets().query(db.assetContext(3, 99), "order"))
                    .isInstanceOf(RuntimeException.class);
            var row = row();
            byte[] aad = ("10|1|" + type).getBytes(StandardCharsets.UTF_8);
            byte[] plain = crypto.decrypt(row.getEncryptedPayload(), row.getKeyVersion(), aad);
            try {
                assertThat(json.readTree(plain)).isEqualTo(json.readTree(fact.protectedPayload()));
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
            assertThatThrownBy(
                            () ->
                                    crypto.decrypt(
                                            row.getEncryptedPayload(),
                                            row.getKeyVersion(),
                                            "other".getBytes(StandardCharsets.UTF_8)))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(fact.toString()).doesNotContain("SYNTHETIC", "PASS", "example.invalid");
        }
    }

    @Test
    void unknownValidityRetainsCertifiedOriginalRuleAndNoGuessedExpiry() {
        seed();
        persist(fact("VOUCHER_CODE", true));
        var result = db.assets().query(db.assetContext(3, 2), "order").getAssets().getFirst();
        assertThat(result.getValidUntil()).isNull();
        assertThat(result.getValidTimeRaw()).isEqualTo(" 原认证有效期规则 ");
        assertThat(result.getValidTimeState().name()).isEqualTo("VALUE");
    }

    @Test
    void
            repeatsDoNotOverwriteButChangedMetadataOrCredentialsConflictAndTemporaryBuffersAreErased() {
        seed();
        var original = fact("CARD_CODE_SECRET", true);
        persist(original);
        byte[] ciphertext = row().getEncryptedPayload();
        persist(original);
        assertThat(mapper.selectCount(null)).isEqualTo(1);
        assertThat(row().getEncryptedPayload()).containsExactly(ciphertext);
        var changed = fact("CARD_CODE_SECRET", false);
        assertThatThrownBy(() -> persist(changed)).isInstanceOf(IllegalStateException.class);
        assertThat(row().getEncryptedPayload()).containsExactly(ciphertext);
        var encryption = ArgumentCaptor.forClass(byte[].class);
        verify(crypto).encrypt(encryption.capture(), any());
        assertThat(encryption.getValue()).containsOnly((byte) 0);
        var fingerprints = ArgumentCaptor.forClass(byte[].class);
        verify(crypto, times(3)).fingerprint(eq("FULFILLMENT_ASSET"), fingerprints.capture());
        for (byte[] bytes : fingerprints.getAllValues()) assertThat(bytes).containsOnly((byte) 0);
    }

    @Test
    void duplicateCredentialsAcrossOrdersHitRealUniqueConstraint() {
        seed();
        var original = fact("CARD_CODE_SECRET", true);
        persist(original);
        assertThatThrownBy(
                        () -> db.transaction().executeWithoutResult(status -> invoke(11, original)))
                .isInstanceOf(DuplicateKeyException.class);
        assertThat(mapper.selectCount(null)).isEqualTo(1);
    }

    @Test
    void changedIdentityRuleAndCredentialsNeverOverwriteExistingCiphertext() throws Exception {
        seed();
        var original = fact("CARD_CODE_SECRET", true);
        persist(original);
        byte[] ciphertext = row().getEncryptedPayload();
        for (String field : List.of("asset_id", "card_code", "card_secret", "validity_rule")) {
            var asset =
                    (ObjectNode) json.readTree(original.protectedPayload()).get("cardshopAsset");
            asset.put(field, "DIFFERENT_VALUE");
            var changed = new CardshopAssetCodec().toFact(asset);
            assertThatThrownBy(() -> persist(changed))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("卡管资产事实冲突");
            assertThat(row().getEncryptedPayload()).containsExactly(ciphertext);
        }
        assertThat(mapper.selectCount(null)).isEqualTo(1);
    }

    @Test
    void expiredAssetOrNoAggregateTransactionCannotInsert() throws Exception {
        seed();
        var original = fact("CARD_CODE_SECRET", true);
        var asset = (ObjectNode) json.readTree(original.protectedPayload()).get("cardshopAsset");
        asset.put("validity_unknown", false).put("valid_until", "2020-01-01T00:00:00+08:00");
        var expired = new CardshopAssetCodec().toFact(asset);
        assertThatThrownBy(() -> persist(expired)).hasMessage("卡管资产已过期");
        assertThatThrownBy(() -> invoke(10, original)).hasMessage("卡管资产持久化必须处于聚合事务内");
        assertThat(mapper.selectCount(null)).isZero();
    }

    private void seed() {
        db.accepted(1, 3L, 2, "order", "VOUCHER_DELIVERY_TARGET");
        db.asset(10, 1, 2, "VOUCHER_CODE", (short) 10);
        mapper.deleteById(10L);
        db.jdbc.update(
                "UPDATE sc_fulfillment_request SET status=40,fulfilled_quantity=1 WHERE id=1");
    }

    private OperationAssetFact fact(String type, boolean unknown) {
        ObjectNode a =
                json.createObjectNode()
                        .put("sequence_no", 1)
                        .put("asset_id", "ASSET_1")
                        .put("asset_type", type)
                        .put("delivery_schema_version", "1")
                        .putNull("card_code")
                        .putNull("card_secret")
                        .putNull("voucher_code")
                        .putNull("voucher_url")
                        .put("validity_unknown", unknown)
                        .put("validity_rule", " 原认证有效期规则 ");
        if (unknown) a.putNull("valid_until");
        else a.put("valid_until", "2099-11-13T23:59:59+08:00");
        switch (type) {
            case "CARD_CODE_SECRET" -> {
                a.put("card_code", "  SYNTHETIC-001 \n");
                a.put("card_secret", " PASS-002  ");
            }
            case "VOUCHER_CODE" -> a.put("voucher_code", " SYNTHETIC-003 \n");
            case "VOUCHER_URL" ->
                    a.put("voucher_url", "HTTPS://example.invalid/redeem?a=1&sig=a%2Bb%3D");
        }
        // 公共协议入口构造事实，而非在测试中伪造领域投影。
        ObjectNode order =
                json.createObjectNode()
                        .put("order_sn", "ORDER_1")
                        .put("out_order_sn", "BILL_1")
                        .put("product_id", "100")
                        .put("quantity", 1)
                        .put("currency", "CNY")
                        .put("version", "1")
                        .put("updated_at", "2026-11-13T00:00:00+08:00")
                        .put("state", "SUCCEEDED")
                        .put("charge_state", "CHARGED")
                        .put("delivery_closed", true)
                        .put("delivered_quantity", 1)
                        .put("charged_amount_fen", "10300")
                        .put("refunded_amount_fen", "0")
                        .put("payment_record_id", "PAY_1")
                        .putNull("refund_record_id")
                        .put("unit_price_fen", "10300")
                        .put("total_price_fen", "10300");
        order.putArray("assets").add(a);
        order.put("protocol_version", "1");
        var result =
                json.createObjectNode()
                        .put("protocol_version", "1")
                        .put("out_order_sn", "BILL_1")
                        .put("result_code", "OK");
        result.set("order", order);
        var outcome =
                new CardshopProtocol()
                        .parse(
                                OperationTicket.builder()
                                        .operationNo("OP_1")
                                        .adapterType("CARDSHOP_ORDER_V1")
                                        .billno("BILL_1")
                                        .externalSkuCode("100")
                                        .quantity(1)
                                        .expectedSupplierSettlementAmount(10300L)
                                        .build(),
                                result);
        assertThat(outcome.outcomeClass()).isEqualTo(OperationOutcomeClass.SUCCEEDED);
        return outcome.assets().getFirst();
    }

    private FulfillmentAssetDO row() {
        return mapper.selectList(null).getFirst();
    }

    private void persist(OperationAssetFact fact) {
        db.transaction().executeWithoutResult(status -> invoke(10, fact));
    }

    private void invoke(long bOrder, OperationAssetFact fact) {
        try {
            var method =
                    SupplierOrderLifecycle.class.getDeclaredMethod(
                            "persistAssets",
                            BOrderDO.class,
                            FulfillmentOperationDO.class,
                            FulfillmentRequestDO.class,
                            SupplyChainOrderDO.class,
                            OperationOutcome.class,
                            LocalDateTime.class);
            method.setAccessible(true);
            method.invoke(
                    lifecycle,
                    BOrderDO.builder().id(bOrder).supplierId(9L).build(),
                    FulfillmentOperationDO.builder().id(bOrder).build(),
                    FulfillmentRequestDO.builder().id(1L).buyerId(2L).build(),
                    SupplyChainOrderDO.builder().id(1L).build(),
                    OperationOutcome.builder()
                            .outcomeClass(OperationOutcomeClass.SUCCEEDED)
                            .assets(List.of(fact))
                            .build(),
                    LocalDateTime.of(2026, 11, 14, 0, 0));
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException failure) throw failure;
            throw new AssertionError(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
