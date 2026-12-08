package com.aifuli.module.supplychain.border.fulfillment.application.cardshop;

import com.aifuli.module.supplychain.border.fulfillment.domain.OperationAssetFact;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.time.*;
import java.util.*;

/**
 * 卡管三类资产封闭载荷的持久/授权查询边界；不访问DAL、资金或网络，不改变凭证原值。
 * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#8-卡密须完整落库并能从中台标准接口取回。
 */
public final class CardshopAssetCodec {
    private static final String INVALID = "卡管资产无效";
    private static final Set<String> ROOT = Set.of("cardshopPayloadVersion", "cardshopAsset");
    private static final List<String> FIELDS =
            List.of(
                    "sequence_no",
                    "asset_id",
                    "asset_type",
                    "delivery_schema_version",
                    "card_code",
                    "card_secret",
                    "voucher_code",
                    "voucher_url",
                    "validity_unknown",
                    "valid_until",
                    "validity_rule");
    private static final ObjectMapper JSON =
            new ObjectMapper(
                    JsonFactory.builder()
                            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                            .streamReadConstraints(
                                    StreamReadConstraints.builder()
                                            .maxNestingDepth(16)
                                            .maxStringLength(16384)
                                            .build())
                            .build());

    /** 任一版本标记出现即走严格卡管解码，禁止损坏载荷降级成旧格式。 */
    public static boolean hasStoredPayloadMarker(JsonNode payload) {
        return payload.has("cardshopPayloadVersion") || payload.has("cardshopAsset");
    }

    /** 校验原始资产并生成显式卡管事实；payload副本由本方法擦除，不承担资金终结资格。 */
    public OperationAssetFact toFact(JsonNode asset) {
        ObjectNode root = JSON.createObjectNode().put("cardshopPayloadVersion", 1);
        root.set("cardshopAsset", asset);
        byte[] payload = bytes(root);
        try {
            StoredAsset value = read(payload);
            return new OperationAssetFact(
                    1,
                    value.type(),
                    value.id(),
                    value.primary(),
                    value.secret(),
                    null,
                    value.until(),
                    payload,
                    OperationAssetFact.ProtectedPayloadType.CARDSHOP);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    /** 返回固定字段顺序的受保护载荷；调用者必须finally清零。 */
    public byte[] validate(OperationAssetFact fact) {
        check(
                fact != null
                        && fact.protectedPayloadType()
                                == OperationAssetFact.ProtectedPayloadType.CARDSHOP);
        byte[] payload = fact.protectedPayload();
        try {
            return validateStoredPayload(fact, payload);
        } finally {
            if (payload != null) Arrays.fill(payload, (byte) 0);
        }
    }

    /** 不修改调用方解密缓冲区；校验事实投影与封闭载荷一致，返回可比较规范字节。 */
    public byte[] validateStoredPayload(OperationAssetFact fact, byte[] plaintext) {
        StoredAsset value =
                readStoredPayload(
                        plaintext,
                        fact.sequenceNo(),
                        fact.assetType(),
                        fact.externalAssetId(),
                        fact.validFrom(),
                        fact.validUntil());
        check(
                Objects.equals(value.primary(), fact.cardNo())
                        && Objects.equals(value.secret(), fact.cardSecret()));
        return bytes(canonical(plaintext));
    }

    /** 授权查询只读投影，未知有效期由null结束时间和原规则表达，不猜测时间。 */
    public StoredAsset readStoredPayload(
            byte[] plaintext,
            int sequence,
            String type,
            String id,
            LocalDateTime from,
            LocalDateTime until) {
        StoredAsset value = read(plaintext);
        check(
                sequence == 1
                        && Objects.equals(type, value.type())
                        && Objects.equals(id, value.id())
                        && from == null
                        && Objects.equals(until, value.until()));
        return value;
    }

    /** 指纹只绑定供应商、类型及凭证，不随asset_id或有效期变化而允许同一卡跨单重复写入。 */
    public byte[] fingerprintInput(long supplierId, OperationAssetFact fact) {
        check(supplierId > 0);
        byte[] verified = validate(fact);
        try {
            ObjectNode input =
                    JSON.createObjectNode()
                            .put("supplierId", supplierId)
                            .put("adapterType", "CARDSHOP_ORDER_V1")
                            .put("assetType", fact.assetType())
                            .put("primary", fact.cardNo());
            if (fact.cardSecret() == null) input.putNull("secret");
            else input.put("secret", fact.cardSecret());
            return bytes(input);
        } finally {
            Arrays.fill(verified, (byte) 0);
        }
    }

    /** 内部授权字段，诊断输出不得携带卡密和有效期原文。 */
    public record StoredAsset(
            String type,
            String id,
            String primary,
            String secret,
            LocalDateTime until,
            String validityRule,
            OffsetDateTime validUntil) {
        @Override
        public String toString() {
            return "CardshopStoredAsset[redacted]";
        }
    }

    private StoredAsset read(byte[] payload) {
        ObjectNode a = (ObjectNode) canonical(payload).get("cardshopAsset");
        String type = text(a, "asset_type"),
                primary =
                        switch (type) {
                            case "CARD_CODE_SECRET" -> text(a, "card_code");
                            case "VOUCHER_CODE" -> text(a, "voucher_code");
                            case "VOUCHER_URL" -> text(a, "voucher_url");
                            default -> throw new IllegalArgumentException(INVALID);
                        };
        OffsetDateTime offset =
                a.get("valid_until").isNull() ? null : OffsetDateTime.parse(text(a, "valid_until"));
        LocalDateTime until =
                offset == null
                        ? null
                        : offset.atZoneSameInstant(SupplyChainDatabaseClock.DATABASE_ZONE)
                                .toLocalDateTime();
        return new StoredAsset(
                type,
                text(a, "asset_id"),
                primary,
                type.equals("CARD_CODE_SECRET") ? text(a, "card_secret") : null,
                until,
                text(a, "validity_rule"),
                offset);
    }

    private ObjectNode canonical(byte[] payload) {
        try {
            check(payload != null && payload.length > 0 && payload.length <= 1_048_576);
            JsonNode parsed;
            try (var parser = JSON.createParser(payload)) {
                parsed = JSON.readTree(parser);
                check(parser.nextToken() == null);
            }
            object(parsed, ROOT);
            var version = parsed.get("cardshopPayloadVersion");
            check(
                    version != null
                            && version.isIntegralNumber()
                            && version.canConvertToInt()
                            && version.intValue() == 1);
            JsonNode a = parsed.get("cardshopAsset");
            object(a, Set.copyOf(FIELDS));
            check(
                    a.size() == FIELDS.size()
                            && a.path("sequence_no").isIntegralNumber()
                            && a.path("sequence_no").canConvertToInt()
                            && a.path("sequence_no").intValue() == 1
                            && "1".equals(text(a, "delivery_schema_version")));
            check(text(a, "asset_id").matches("[A-Za-z0-9_:-]{1,128}"));
            for (String field :
                    List.of(
                            "card_code",
                            "card_secret",
                            "voucher_code",
                            "voucher_url",
                            "valid_until")) {
                check(a.has(field));
                if (!a.get(field).isNull()) text(a, field);
            }
            switch (text(a, "asset_type")) {
                case "CARD_CODE_SECRET" -> {
                    credential(a, "card_code");
                    credential(a, "card_secret");
                    absent(a, "voucher_code", "voucher_url");
                }
                case "VOUCHER_CODE" -> {
                    credential(a, "voucher_code");
                    absent(a, "card_code", "card_secret", "voucher_url");
                }
                case "VOUCHER_URL" -> {
                    credential(a, "voucher_url");
                    absent(a, "card_code", "card_secret", "voucher_code");
                    var uri = java.net.URI.create(text(a, "voucher_url"));
                    check(
                            ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                                    && uri.getHost() != null);
                }
                default -> throw new IllegalArgumentException(INVALID);
            }
            credential(a, "validity_rule");
            check(a.path("validity_unknown").isBoolean());
            if (a.get("validity_unknown").booleanValue()) check(a.get("valid_until").isNull());
            else {
                OffsetDateTime until = OffsetDateTime.parse(text(a, "valid_until"));
                // MySQL DATETIME(3)只能精确表达毫秒；拒绝无法往返的精度，不静默截断。
                check(until.getNano() % 1_000_000 == 0);
            }
            ObjectNode ordered = JSON.createObjectNode();
            FIELDS.forEach(field -> ordered.set(field, a.get(field)));
            ObjectNode root = JSON.createObjectNode().put("cardshopPayloadVersion", 1);
            root.set("cardshopAsset", ordered);
            return root;
        } catch (IOException | RuntimeException failure) {
            throw new IllegalArgumentException(INVALID);
        }
    }

    private static void object(JsonNode node, Set<String> keys) {
        check(node != null && node.isObject());
        node.fieldNames().forEachRemaining(field -> check(keys.contains(field)));
    }

    private static String text(JsonNode node, String field) {
        var value = node.get(field);
        check(value != null && value.isTextual() && value.textValue().length() <= 16384);
        return value.textValue();
    }

    private static void credential(JsonNode node, String field) {
        check(!text(node, field).isBlank());
    }

    private static void absent(JsonNode node, String... fields) {
        for (String field : fields) check(node.get(field).isNull());
    }

    private static byte[] bytes(JsonNode node) {
        try {
            return JSON.writeValueAsBytes(node);
        } catch (IOException failure) {
            throw new IllegalArgumentException(INVALID);
        }
    }

    private static void check(boolean valid) {
        if (!valid) throw new IllegalArgumentException(INVALID);
    }
}
