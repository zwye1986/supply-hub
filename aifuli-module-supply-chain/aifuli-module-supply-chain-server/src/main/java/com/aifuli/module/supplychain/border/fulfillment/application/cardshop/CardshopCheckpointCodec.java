package com.aifuli.module.supplychain.border.fulfillment.application.cardshop;

import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.infrastructure.security.*;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 卡管恢复检查点的封闭加密边界；冻结原单业务参数，保存版本与完整快照HMAC而非资产明文。
 * AAD只从锁后的原单身份构造，不能用密文自报的绑定解密。
 * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#63-管理端沿用case接口按适配器分派核实。
 */
@Component
@ConditionalOnProperty(name = "aifuli.supply-chain.cardshop-fulfillment.enabled", havingValue = "true")
public class CardshopCheckpointCodec {
    public static final int STORED_SCHEMA_VERSION = 101;
    private static final int PAYLOAD_SCHEMA_VERSION = 1;
    private static final String SNAPSHOT_PURPOSE = "CARDSHOP_ORDER_SNAPSHOT";
    private final EnvelopeCryptoPort crypto;
    private final HmacFingerprintPort hmac;
    private final ObjectMapper json = new ObjectMapper();

    public CardshopCheckpointCodec(EnvelopeCryptoPort crypto, HmacFingerprintPort hmac) {
        this.crypto = crypto; this.hmac = hmac;
    }

    ObjectNode initial(FulfillmentOperationDO op, BOrderDO bo, OperationTicket ticket) {
        return json.createObjectNode().put("schemaVersion", PAYLOAD_SCHEMA_VERSION)
                .set("binding", binding(op, bo, ticket));
    }

    ObjectNode read(FulfillmentOperationDO op, BOrderDO bo, OperationTicket ticket) {
        byte[] plaintext = null;
        try {
            if (!Objects.equals(op.getCheckpointSchemaVersion(), STORED_SCHEMA_VERSION)) throw invalid();
            plaintext = crypto.decrypt(op.getCheckpointCiphertext(), op.getCheckpointKeyVersion(), aad(op, bo));
            JsonNode value = json.reader().with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(plaintext);
            if (!(value instanceof ObjectNode root) || !root.path("schemaVersion").isInt()
                    || root.path("schemaVersion").intValue() != PAYLOAD_SCHEMA_VERSION
                    // 固定字段顺序比较JSON数值，避免数据库小ID由LongNode往返成IntNode而误判。
                    || (ticket != null && !binding(op, bo, ticket).toString().equals(root.path("binding").toString()))) throw invalid();
            root.fieldNames().forEachRemaining(name -> {
                if (!Set.of("schemaVersion", "binding", "observation").contains(name)) throw invalid();
            });
            if (root.has("observation") && (!root.get("observation").isObject()
                    || !root.path("observation").path("version").isIntegralNumber()
                    || !root.path("observation").path("digest").isTextual())) throw invalid();
            return root;
        } catch (java.io.IOException | RuntimeException failure) {
            // Jackson/密钥端口的任意原始message不能把检查点内容带出边界。
            throw invalid();
        } finally { if (plaintext != null) Arrays.fill(plaintext, (byte) 0); }
    }

    /** 管理端仅投影AAD认证后的安全观察，不解析冻结凭据或执行外呼。 */
    public JsonNode readObservation(FulfillmentOperationDO op, BOrderDO bo) {
        return read(op, bo, null).path("observation");
    }

    void write(FulfillmentOperationDO op, BOrderDO bo, ObjectNode checkpoint) {
        byte[] plaintext = null;
        try {
            plaintext = json.writeValueAsBytes(checkpoint);
            var encrypted = crypto.encrypt(plaintext, aad(op, bo));
            op.setCheckpointSchemaVersion(STORED_SCHEMA_VERSION);
            op.setCheckpointKeyVersion(encrypted.keyVersion());
            op.setCheckpointCiphertext(encrypted.ciphertext());
        } catch (java.io.IOException failure) { throw invalid(); }
        finally { if (plaintext != null) Arrays.fill(plaintext, (byte) 0); }
    }

    ObjectNode observation(CardshopOrderFact fact, OperationOutcome outcome) {
        var root = json.createObjectNode().put("orderSn", fact.orderSn()).put("outOrderSn", fact.outOrderSn())
                .put("version", fact.version()).put("state", fact.state()).put("deliveryClosed", fact.deliveryClosed())
                .put("deliveredQuantity", fact.deliveredQuantity()).put("chargeState", fact.chargeState())
                .put("chargedAmountFen", fact.chargedAmountFen()).put("refundedAmountFen", fact.refundedAmountFen())
                .put("paymentRecordId", fact.paymentRecordId()).put("refundRecordId", fact.refundRecordId())
                .put("outcomeClass", outcome.outcomeClass().name()).put("externalOrderNo", outcome.externalOrderNo());
        if (outcome.reportedSettlementAmount() != null) root.put("reportedSettlementAmount", outcome.reportedSettlementAmount());
        var assets = root.putArray("assets");
        for (var asset : outcome.assets()) {
            byte[] payload = asset.protectedPayload();
            try {
                // 正文先转独立用途HMAC，再清零；BinaryNode会引用数组，不能清零后再序列化正文。
                assets.addObject().put("sequenceNo", asset.sequenceNo()).put("assetType", asset.assetType())
                        .put("externalAssetId", asset.externalAssetId())
                        .put("payloadDigest", payload == null ? null : HexFormat.of().formatHex(hmac.fingerprint(SNAPSHOT_PURPOSE, payload)));
            } finally { if (payload != null) Arrays.fill(payload, (byte) 0); }
        }
        byte[] bytes = null;
        try {
            bytes = json.writeValueAsBytes(root);
            byte[] digest = hmac.fingerprint(SNAPSHOT_PURPOSE, bytes);
            root.remove("assets");
            root.put("digest", HexFormat.of().formatHex(digest));
            return root;
        } catch (java.io.IOException failure) { throw invalid(); }
        finally { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    }

    private ObjectNode binding(FulfillmentOperationDO op, BOrderDO bo, OperationTicket t) {
        if (!Objects.equals(op.getOperationNo(), t.operationNo()) || !Objects.equals(bo.getBOrderNo(), t.bOrderNo())
                || !Objects.equals(bo.getBillno(), t.billno()) || !Objects.equals(bo.getConnectorVersionId(), t.connectorVersionId())
                || !Objects.equals(bo.getOfferVersionId(), t.offerVersionId()) || t.quantity() != 1
                || !Objects.equals(bo.getExpectedSupplierSettlementAmount(), t.expectedSupplierSettlementAmount())
                || !Objects.equals(bo.getRequestedQuantity(), 1L) || !"CNY".equals(bo.getCurrency())) throw invalid();
        var root = json.createObjectNode().put("operationNo", op.getOperationNo()).put("bOrderId", bo.getId())
                .put("bOrderNo", bo.getBOrderNo()).put("billno", bo.getBillno()).put("step", op.getAdapterStepCode())
                .put("sequenceNo", op.getSequenceNo()).put("connectorVersionId", bo.getConnectorVersionId())
                .put("offerVersionId", bo.getOfferVersionId()).put("configDigest", HexFormat.of().formatHex(op.getConfigDigest()))
                .put("productId", t.externalSkuCode()).put("quantity", t.quantity()).put("currency", bo.getCurrency())
                .put("expectedAmountFen", t.expectedSupplierSettlementAmount()).put("baseUrl", t.baseUrl())
                .put("merchantAccount", t.merchantAccount()).put("credentialSetId", t.credentialSetId());
        var items = root.putArray("credentialItems");
        t.frozenCredentialItems().forEach(item -> items.add(json.valueToTree(item)));
        return root;
    }

    private byte[] aad(FulfillmentOperationDO op, BOrderDO bo) {
        return String.join("|", "CARDSHOP_CHECKPOINT_V1", op.getOperationNo(), bo.getId().toString(), bo.getBillno(),
                op.getAdapterStepCode(), op.getSequenceNo().toString(), bo.getConnectorVersionId().toString(),
                bo.getOfferVersionId().toString(), HexFormat.of().formatHex(op.getConfigDigest())).getBytes(StandardCharsets.UTF_8);
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("卡管检查点绑定无效"); }
}
