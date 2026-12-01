package com.aifuli.module.supplychain.supplieradapter.szcard;

import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.SingleStepCheckpoint;
import com.fasterxml.jackson.core.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.*;
import static com.aifuli.module.supplychain.border.fulfillment.domain.SingleStepCallbackException.Code.*;

/** 年年卡原始 JSON 认证边界，字段契约见 docs/superpowers/specs/2026-10-15-renyue-qnm-szcard-detailed-design.md §5.3。 */
public final class SzCardCallbackParser {
    public static final String TYPE = SzCardSupplierAdapter.TYPE;
    private static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final Set<String> FIELDS = Set.of("euserOrderNo", "orderNo", "orderStatus", "timestamp", "sign", "resultMsg", "cardInfo");
    private static final JsonFactory JSON = new JsonFactory();
    private SzCardCallbackParser() { }

    public static Map<String, String> readJson(InputStream input) {
        byte[] bytes = null;
        try {
            bytes = input.readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) throw new SingleStepCallbackException(INVALID_CALLBACK);
            try (var json = JSON.createParser(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString())) {
                if (json.nextToken() != JsonToken.START_OBJECT) throw new SingleStepCallbackException(INVALID_CALLBACK);
                var fields = new HashMap<String, String>();
                while (json.nextToken() == JsonToken.FIELD_NAME) {
                    var name = json.currentName();
                    if (!FIELDS.contains(name) || json.nextToken() != JsonToken.VALUE_STRING
                            || fields.putIfAbsent(name, json.getText()) != null) throw new SingleStepCallbackException(INVALID_CALLBACK);
                }
                String orderNo = fields.getOrDefault("orderNo", "");
                if (json.currentToken() != JsonToken.END_OBJECT || json.nextToken() != null
                        || !fields.getOrDefault("euserOrderNo", "").matches("[0-9]{24}") || orderNo.isBlank() || orderNo.length() > 128
                        || !Set.of("success", "fail").contains(fields.getOrDefault("orderStatus", ""))
                        || !fields.getOrDefault("timestamp", "").matches("[0-9]{1,20}")
                        || !fields.getOrDefault("sign", "").matches("[0-9a-f]{32}")
                        || fields.getOrDefault("resultMsg", "").length() > 4096) throw new SingleStepCallbackException(INVALID_CALLBACK);
                return fields;
            }
        } catch (IOException invalid) { throw new SingleStepCallbackException(INVALID_CALLBACK); }
        finally { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    }

    /** 仅使用原单单槽密钥，意外卡密保留摘要并转人工，不向订单或日志传播资产正文。 */
    public static SingleStepSupplierFact parse(Map<String, String> fields, OperationTicket ticket, SingleStepCheckpoint frozen, LocalDateTime now) {
        var material = ticket.resolvedCredentialMaterial();
        if (frozen.credentialIdentity().slot() == null || material == null || !material.use(SzCardSupplierAdapter.MD5_KEY,
                key -> MessageDigest.isEqual(SzCardProtocol.signature(fields, key).getBytes(StandardCharsets.US_ASCII),
                        fields.get("sign").getBytes(StandardCharsets.US_ASCII)))) throw new SingleStepCallbackException(AUTHENTICATION_FAILED);
        String external = fields.get("orderNo");
        if (!ticket.billno().equals(fields.get("euserOrderNo")) || ticket.externalOrderNo() != null && !ticket.externalOrderNo().equals(external))
            throw new SingleStepCallbackException(IDENTITY_CONFLICT);
        String asset = fields.getOrDefault("cardInfo", "");
        var observation = !asset.isEmpty() ? SingleStepSupplierFact.Observation.EXISTS_UNKNOWN : "success".equals(fields.get("orderStatus"))
                ? SingleStepSupplierFact.Observation.SUCCESS : SingleStepSupplierFact.Observation.FAILURE;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((fields.get("orderStatus") + "\0" + asset).getBytes(StandardCharsets.UTF_8));
            return new SingleStepSupplierFact(frozen.binding(), SingleStepSupplierFact.Source.CALLBACK, ticket.billno(),
                    frozen.business().protectedTargetReference().targetDigest(), 1, SingleStepSupplierFact.Verification.VERIFIED,
                    observation, external, now, digest, null, false);
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
