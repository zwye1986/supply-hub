package com.aifuli.module.supplychain.supplieradapter.hncsw;

import com.aifuli.module.supplychain.border.fulfillment.domain.ResolvedCredentialMaterial;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.TreeMap;

/** 湖南 v1.6 的报文与签名边界，不授予订单或资金终态。设计：docs/superpowers/specs/2026-12-01-hn-csw-direct-recharge-design.md#3-四个交互有不同的成功条件。 */
public final class HnCswProtocol {
    public static final int MAX_BODY_BYTES = 16 * 1024;
    static final String SECRET_KEY = "secretKey";
    static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    private HnCswProtocol() {}

    /** 解析有界 UTF-8 对象。解析错误可能携带业务报文，只对外给固定拒绝原因。 */
    public static ObjectNode readObject(byte[] bytes) {
        if (bytes.length <= MAX_BODY_BYTES) {
            try {
                var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
                if (JSON.readTree(text.toString()) instanceof ObjectNode node) return node;
            } catch (IOException invalid) {
                throw new IllegalArgumentException("湖南响应或通知格式错误");
            }
        }
        throw new IllegalArgumentException("湖南报文超限或非 JSON 对象");
    }

    /** 按原始标量值签名，不把受保护密钥拼入不可擦除的字符串。 */
    static String sign(ObjectNode fields, ResolvedCredentialMaterial material) {
        final MessageDigest digest;
        try { digest = MessageDigest.getInstance("MD5"); }
        catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException("缺少协议 MD5 支持", unavailable); }
        var sorted = new TreeMap<String, String>();
        fields.properties().forEach(entry -> {
            JsonNode value = entry.getValue();
            if (!entry.getKey().equals("sign") && !value.isNull()) {
                if (!value.isValueNode()) throw new IllegalArgumentException("湖南签名字段必须为标量");
                if (!value.asText().isEmpty()) sorted.put(entry.getKey(), value.asText());
            }
        });
        digest.update(String.join("&", sorted.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList())
                .getBytes(StandardCharsets.UTF_8));
        digest.update("&key=".getBytes(StandardCharsets.US_ASCII));
        return material.use(SECRET_KEY, key -> {
            var encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(key));
            try { digest.update(encoded); return HexFormat.of().formatHex(digest.digest()); }
            finally { Arrays.fill(encoded.array(), (byte) 0); }
        });
    }

    /** 签名字段必须为小写十六进制；不清洗原始字段或对大小写作兼容。 */
    public static boolean verify(ObjectNode fields, ResolvedCredentialMaterial material) {
        var actual = fields.path("sign");
        return actual.isTextual() && actual.textValue().length() == 32 && MessageDigest.isEqual(
                sign(fields, material).getBytes(StandardCharsets.US_ASCII), actual.textValue().getBytes(StandardCharsets.UTF_8));
    }

    /** 余额单位由供应商确认，不能用该结果推断订单扣款。 */
    public record Balance(BigDecimal amount, boolean enabled) {}

    static Balance balance(ObjectNode response) {
        var state = response.path("state");
        if (!"0".equals(response.path("code").asText()) || !("0".equals(state.asText()) || "1".equals(state.asText())))
            throw new IllegalArgumentException("湖南余额查询未成功");
        try { return new Balance(new BigDecimal(response.path("balance").asText()), "0".equals(state.asText())); }
        catch (NumberFormatException invalid) { throw new IllegalArgumentException("湖南余额格式无效"); }
    }
}
