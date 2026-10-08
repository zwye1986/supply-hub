package com.aifuli.module.supplychain.infrastructure.outbox;

import com.aifuli.module.supplychain.infrastructure.ledger.LedgerJsonEncoding;
import com.aifuli.module.supplychain.infrastructure.ledger.SystemIntegrityException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Objects;
import java.util.Set;

/**
 * BC-01 封闭刷新协议；不引用商业 DAL、不接受外部价格。
 * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#31-封闭载荷和幂等身份。
 */
public record CatalogRefreshMessage(String buyerProductCode, SourceType sourceType,
                                    String sourceIdentity, long sourceVersion, Cause cause, Long operatorId) {
    public enum SourceType { BUYER_PRICING, BUYER_PRODUCT, REFRESH_REQUEST }
    public enum Cause { PRICING_CHANGED, SELECTION_CHANGED, MANAGEMENT_RECALCULATE }
    public static final String TARGET = "buyer-selection-catalog-refresh";
    public static final String EVENT_TYPE = "BUYER_SELECTION_CATALOG_REFRESH_REQUESTED";
    public static final String PROTOCOL = "BCS_JSON_V1";
    public static final String TARGET_TYPE = "LOCAL";
    public static final int PAYLOAD_VERSION = 1;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> FIELDS = Set.of("buyerProductCode", "sourceType", "sourceIdentity",
            "sourceVersion", "cause", "operatorId");

    /** 构造路径同样封闭来源组合，避免Java调用者绕过JSON入口生成不合法生产意图。 */
    public CatalogRefreshMessage {
        requireText(buyerProductCode, "buyerProductCode", 32);
        requireText(sourceIdentity, "sourceIdentity", 64);
        if (sourceType == null || cause == null || sourceVersion < 0 || (operatorId != null && operatorId <= 0)) {
            throw new IllegalArgumentException("目录刷新来源、原因或数值非法");
        }
        boolean valid = switch (sourceType) {
            case BUYER_PRICING -> cause == Cause.PRICING_CHANGED && sourceVersion > 0
                    && isCanonicalPrimaryKey(sourceIdentity);
            case BUYER_PRODUCT -> cause == Cause.SELECTION_CHANGED && sourceIdentity.equals(buyerProductCode);
            case REFRESH_REQUEST -> cause == Cause.MANAGEMENT_RECALCULATE && sourceVersion == 0
                    && sourceIdentity.startsWith("REQ_") && !sourceIdentity.substring(4).isBlank();
        };
        if (!valid) {
            throw new IllegalArgumentException("目录刷新来源与原因、身份或版本不匹配");
        }
    }

    /**
     * 原始JSON先经现有有界编码器准入，再保留原数字token类型做封闭字段检查。
     * 不把规范化后的2.0/2e0当整数，不输出完整JSON，解析及预算失败保留因果链。
     */
    public static CatalogRefreshMessage parse(String json) {
        try {
            LedgerJsonEncoding.canonicalBytes(json);
            JsonNode node = MAPPER.readTree(json);
            if (!node.isObject() || node.size() != FIELDS.size()) {
                throw new IllegalArgumentException("目录刷新载荷必须完整包含六个封闭字段");
            }
            var names = node.fieldNames();
            while (names.hasNext()) {
                if (!FIELDS.contains(names.next())) {
                    throw new IllegalArgumentException("目录刷新载荷包含未注册字段");
                }
            }
            return new CatalogRefreshMessage(text(node, "buyerProductCode"),
                    SourceType.valueOf(text(node, "sourceType")), text(node, "sourceIdentity"),
                    integer(node, "sourceVersion"), Cause.valueOf(text(node, "cause")),
                    node.get("operatorId").isNull() ? null : integer(node, "operatorId"));
        } catch (SystemIntegrityException | JsonProcessingException failure) {
            throw new IllegalArgumentException("目录刷新载荷无法通过有界JSON解析", failure);
        }
    }

    public String aggregateType() {
        return switch (sourceType) {
            case BUYER_PRICING -> "BUYER_PRICING_VERSION";
            case BUYER_PRODUCT -> "BUYER_PRODUCT";
            case REFRESH_REQUEST -> "BUYER_CATALOG_REFRESH_REQUEST";
        };
    }

    /** 六字段全量投影，复用账本规范编码；每次返回独立字节数组。 */
    public byte[] canonicalBytes() {
        return LedgerJsonEncoding.canonicalBytes(toJson());
    }

    /** 仅序列化当前不可变值，不使用应用共享ObjectMapper。 */
    public String toJson() {
        var node = MAPPER.createObjectNode().put("buyerProductCode", buyerProductCode)
                .put("sourceType", sourceType.name()).put("sourceIdentity", sourceIdentity)
                .put("sourceVersion", sourceVersion).put("cause", cause.name());
        if (operatorId == null) {
            node.putNull("operatorId");
        } else {
            node.put("operatorId", operatorId);
        }
        return node.toString();
    }

    /** 价格来源或状态来源身份必须与真实四列聚合信封相符，未注册组合不能复用该Schema。 */
    public void validateEnvelope(String aggregateType, String aggregateId, Long aggregateVersion,
                                 String eventType, String targetType, String targetName,
                                 Integer payloadVersion, String comparisonProtocol) {
        if (!Objects.equals(aggregateType(), aggregateType) || !Objects.equals(sourceIdentity, aggregateId)
                || !Objects.equals(sourceVersion, aggregateVersion) || !EVENT_TYPE.equals(eventType)
                || !TARGET_TYPE.equals(targetType) || !TARGET.equals(targetName)
                || !Objects.equals(PAYLOAD_VERSION, payloadVersion) || !PROTOCOL.equals(comparisonProtocol)) {
            throw new IllegalArgumentException("目录刷新信封与已注册协议或载荷来源不匹配");
        }
    }

    private static String text(JsonNode node, String field) {
        if (!node.get(field).isTextual()) {
            throw new IllegalArgumentException("目录刷新字段必须为字符串: " + field);
        }
        return node.get(field).textValue();
    }

    private static long integer(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong()) {
            throw new IllegalArgumentException("目录刷新字段必须为Long范围整数token: " + field);
        }
        return value.longValue();
    }

    private static boolean isCanonicalPrimaryKey(String value) {
        if (value.length() > 19 || value.charAt(0) < '1' || value.charAt(0) > '9') {
            return false;
        }
        for (int i = 1; i < value.length(); i++) {
            if (value.charAt(i) < '0' || value.charAt(i) > '9') {
                return false;
            }
        }
        return value.length() < 19 || value.compareTo(Long.toString(Long.MAX_VALUE)) <= 0;
    }

    private static void requireText(String value, String field, int maxCodePoints) {
        if (value == null || value.isBlank() || value.codePointCount(0, value.length()) > maxCodePoints) {
            throw new IllegalArgumentException("目录刷新字段为空或超过DDL长度: " + field);
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) {
                    throw new IllegalArgumentException("目录刷新字段含未配对Unicode代理项: " + field);
                }
            } else if (Character.isLowSurrogate(c)) {
                throw new IllegalArgumentException("目录刷新字段含未配对Unicode代理项: " + field);
            }
        }
    }
}
