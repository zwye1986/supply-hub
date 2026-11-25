package com.aifuli.module.supplychain.border.scenicticket.application;

import com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort;
import com.aifuli.module.supplychain.infrastructure.security.HmacFingerprintPort;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketException;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketFailure;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketSaleRequest;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketVisitor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** 游客与票码的受保护编解码；AAD绑定订单和逐票身份，避免密文跨单复制。 */
@Component
@RequiredArgsConstructor
public class ScenicTicketSensitiveCodec {
    private static final String FINGERPRINT_PURPOSE = "SCENIC_TICKET_LOCK";
    private final EnvelopeCryptoPort crypto;
    private final HmacFingerprintPort hmac;
    private final ObjectMapper objectMapper;

    public byte[] fingerprint(ScenicTicketSaleRequest request) {
        if (request == null) {
            throw new ScenicTicketException(ScenicTicketFailure.INVALID_ARGUMENT, "锁票请求不能为空");
        }
        return hmac.fingerprint(FINGERPRINT_PURPOSE, json(request));
    }

    public EncryptedValue encryptVisitor(long orderId, int sequence, ScenicTicketVisitor visitor) {
        var payload = crypto.encrypt(json(visitor), aad("VISITOR", orderId, sequence));
        return new EncryptedValue(payload.ciphertext(), payload.keyVersion());
    }

    public ScenicTicketVisitor decryptVisitor(long orderId, int sequence, byte[] ciphertext, String keyVersion) {
        return read(crypto.decrypt(ciphertext, keyVersion, aad("VISITOR", orderId, sequence)), ScenicTicketVisitor.class);
    }

    public EncryptedValue encryptDelivery(long orderId, int sequence, String value) {
        var payload = crypto.encrypt(value.getBytes(StandardCharsets.UTF_8), aad("DELIVERY", orderId, sequence));
        return new EncryptedValue(payload.ciphertext(), payload.keyVersion());
    }

    public String decryptDelivery(long orderId, int sequence, byte[] ciphertext, String keyVersion) {
        return new String(crypto.decrypt(ciphertext, keyVersion, aad("DELIVERY", orderId, sequence)), StandardCharsets.UTF_8);
    }

    public record EncryptedValue(byte[] ciphertext, String keyVersion) { }

    private static byte[] aad(String kind, long orderId, int sequence) {
        return (kind + ":" + orderId + ":" + sequence).getBytes(StandardCharsets.UTF_8);
    }

    private byte[] json(Object value) {
        try {
            return objectMapper.writeValueAsBytes(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("景区敏感数据无法规范化", exception);
        }
    }

    private <T> T read(byte[] value, Class<T> type) {
        try {
            return objectMapper.readValue(value, type);
        } catch (java.io.IOException exception) {
            throw new IllegalStateException("景区敏感数据格式损坏", exception);
        }
    }
}
