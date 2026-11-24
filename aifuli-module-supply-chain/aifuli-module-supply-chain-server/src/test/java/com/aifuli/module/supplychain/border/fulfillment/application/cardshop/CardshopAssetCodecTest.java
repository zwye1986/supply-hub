package com.aifuli.module.supplychain.border.fulfillment.application.cardshop;

import static org.assertj.core.api.Assertions.*;

import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** 卡管封闭schema、身份绑定及原值保真；设计：卡管接入设计 §8。 */
class CardshopAssetCodecTest {
    final ObjectMapper json = new ObjectMapper();
    final CardshopAssetCodec codec = new CardshopAssetCodec();

    ObjectNode asset() throws Exception {
        try (var stream = getClass().getResourceAsStream("/cardshop/coupon-v1-vectors.json")) {
            return (ObjectNode)
                    json.readTree(stream)
                            .path("orders")
                            .get(5)
                            .path("response")
                            .path("order")
                            .path("assets")
                            .get(0);
        }
    }

    @Test
    void stockAssetIdentityKeepsOrderSequenceSeparator() throws Exception {
        var fact = codec.toFact(asset().put("asset_id", "SC-stock_order-9:1"));
        assertThat(fact.externalAssetId()).isEqualTo("SC-stock_order-9:1");
        byte[] canonical = codec.validate(fact);
        try {
            assertThat(json.readTree(canonical).path("cardshopAsset").path("asset_id").asText())
                    .isEqualTo("SC-stock_order-9:1");
        } finally { Arrays.fill(canonical, (byte) 0); }
    }

    @Test
    void explicitTypeAndOriginalCredentialValuesSurviveCanonicalization() throws Exception {
        var fact = codec.toFact(asset());
        assertThat(fact.protectedPayloadType())
                .isEqualTo(OperationAssetFact.ProtectedPayloadType.CARDSHOP);
        assertThat(fact.cardNo()).isEqualTo("  SYNTHETIC-001 ");
        assertThat(fact.cardSecret()).isEqualTo(" PASS-002  ");
        byte[] canonical = codec.validate(fact);
        try {
            assertThat(json.readTree(canonical)).isEqualTo(json.readTree(fact.protectedPayload()));
            var value =
                    codec.readStoredPayload(
                            canonical,
                            1,
                            fact.assetType(),
                            fact.externalAssetId(),
                            null,
                            fact.validUntil());
            assertThat(value.validUntil().getOffset().getTotalSeconds()).isEqualTo(8 * 3600);
            assertThat(value.toString()).doesNotContain("SYNTHETIC", "PASS");
        } finally {
            Arrays.fill(canonical, (byte) 0);
        }
        assertThatThrownBy(() -> json.writeValueAsString(fact))
                .hasMessageNotContaining("SYNTHETIC-001")
                .hasMessageNotContaining("PASS-002");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "card_code",
                "card_secret",
                "validity_rule",
                "asset_id",
                "delivery_schema_version"
            })
    void mandatoryFieldsCannotBeNullBlankOrOmitted(String field) throws Exception {
        for (int variant = 0; variant < 3; variant++) {
            var a = asset();
            switch (variant) {
                case 0 -> a.putNull(field);
                case 1 -> a.put(field, " ");
                case 2 -> a.remove(field);
            }
            assertThatThrownBy(() -> codec.toFact(a))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("卡管资产无效")
                    .hasNoCause();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"url_pass", "check_code", "verification_code", "extra"})
    void unexpressedRequiredCredentialsAreNotSilentlyDropped(String field) throws Exception {
        var a = asset().put(field, "EXTRA_SECRET");
        assertThatThrownBy(() -> codec.toFact(a)).hasMessage("卡管资产无效").hasNoCause();
    }

    @Test
    void closedVersionAndScalarTypesAndDuplicateKeysRejectWithoutSensitiveCause() throws Exception {
        var original = codec.toFact(asset());
        String raw = new String(original.protectedPayload(), StandardCharsets.UTF_8);
        for (String bad :
                List.of(
                        raw.replace("\"cardshopPayloadVersion\":1", "\"cardshopPayloadVersion\":2"),
                        raw.replace(
                                "\"cardshopPayloadVersion\":1", "\"cardshopPayloadVersion\":1.0"),
                        raw.replace("\"cardshopPayloadVersion\":1,", ""),
                        raw.replace(
                                "\"cardshopPayloadVersion\":1",
                                "\"cardshopPayloadVersion\":1,\"cardshopPayloadVersion\":1"),
                        raw.replace("\"sequence_no\":1", "\"sequence_no\":4294967297"),
                        raw.replace("\"sequence_no\":1", "\"sequence_no\":2"),
                        raw.replace("\"validity_unknown\":false", "\"validity_unknown\":\"false\""),
                        raw.replace("2027-11-13T23:59:59+08:00", "2027-11-13T23:59:59"),
                        raw + " {}")) {
            var forged =
                    new OperationAssetFact(
                            1,
                            original.assetType(),
                            original.externalAssetId(),
                            original.cardNo(),
                            original.cardSecret(),
                            null,
                            original.validUntil(),
                            bad.getBytes(StandardCharsets.UTF_8),
                            OperationAssetFact.ProtectedPayloadType.CARDSHOP);
            assertThatThrownBy(() -> codec.validate(forged)).hasMessage("卡管资产无效").hasNoCause();
        }
    }

    @Test
    void expiryUnknownAndKnownHaveMutuallyExclusiveRepresentations() throws Exception {
        var a = asset().put("validity_unknown", true);
        assertThatThrownBy(() -> codec.toFact(a)).hasMessage("卡管资产无效");
        a.putNull("valid_until");
        var unknown = codec.toFact(a);
        assertThat(unknown.validUntil()).isNull();
        a.put("validity_unknown", false);
        assertThatThrownBy(() -> codec.toFact(a)).hasMessage("卡管资产无效");
        a.put("valid_until", "not-a-date-secret");
        assertThatThrownBy(() -> codec.toFact(a)).hasMessage("卡管资产无效").hasNoCause();
    }

    @Test
    void metadataAndProjectionCannotBeForgedAndLegacyPayloadTypeIsUnchanged() throws Exception {
        var original = codec.toFact(asset());
        var forged =
                new OperationAssetFact(
                        1,
                        original.assetType(),
                        original.externalAssetId(),
                        "OTHER",
                        original.cardSecret(),
                        null,
                        original.validUntil(),
                        original.protectedPayload(),
                        OperationAssetFact.ProtectedPayloadType.CARDSHOP);
        assertThatThrownBy(() -> codec.validate(forged)).hasMessage("卡管资产无效");
        var legacy =
                new OperationAssetFact(
                        1,
                        original.assetType(),
                        null,
                        " C ",
                        " P ",
                        null,
                        null,
                        original.protectedPayload());
        assertThat(legacy.protectedPayloadType())
                .isEqualTo(OperationAssetFact.ProtectedPayloadType.HUASHENG);
        assertThatThrownBy(() -> codec.validate(legacy)).hasMessage("卡管资产无效");
        assertThat(
                        new OperationAssetFact(1, "VOUCHER_CODE", null, " C ", null, null, null)
                                .cardNo())
                .isEqualTo("C");
    }

    @Test
    void fingerprintUsesOriginalCredentialsNotMutableSupplierAssetMetadata() throws Exception {
        var a = asset();
        var first = codec.toFact(a);
        a.put("asset_id", "OTHER_ID").put("validity_rule", "OTHER_RULE");
        byte[] input = codec.fingerprintInput(9, first),
                same = codec.fingerprintInput(9, codec.toFact(a));
        try {
            assertThat(input).containsExactly(same);
        } finally {
            Arrays.fill(input, (byte) 0);
            Arrays.fill(same, (byte) 0);
        }
    }
}
