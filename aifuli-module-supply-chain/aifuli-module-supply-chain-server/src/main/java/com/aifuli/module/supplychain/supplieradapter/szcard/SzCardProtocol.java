package com.aifuli.module.supplychain.supplieradapter.szcard;

import java.nio.charset.StandardCharsets;
import java.nio.CharBuffer;
import java.util.Arrays;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/** 年年卡单份权益直充报文。协议见 docs/superpowers/specs/2026-10-15-renyue-qnm-szcard-detailed-design.md §5.3。 */
public final class SzCardProtocol {
    public static final String CREATE_PATH = "/api/apiCharge";
    public static final String QUERY_PATH = "/api/queryOrder";

    private SzCardProtocol() { }

    public static Map<String, String> create(String merchant, String billno, String productCode,
            String accountNo, String callbackUrl, long timestampMillis, String key) {
        char[] chars = key.toCharArray();
        try { return create(merchant, billno, productCode, accountNo, callbackUrl, timestampMillis, chars); }
        finally { Arrays.fill(chars, '\0'); }
    }

    public static Map<String, String> create(String merchant, String billno, String productCode,
            String accountNo, String callbackUrl, long timestampMillis, char[] key) {
        var fields = common(merchant, billno, timestampMillis);
        fields.put("accountNo", accountNo);
        fields.put("buyNum", "1");
        fields.put("callbackUrl", callbackUrl);
        fields.put("productCode", productCode);
        fields.put("sign", signature(fields, key));
        return Map.copyOf(fields);
    }

    public static Map<String, String> query(String merchant, String billno, long timestampMillis, String key) {
        char[] chars = key.toCharArray();
        try { return query(merchant, billno, timestampMillis, chars); }
        finally { Arrays.fill(chars, '\0'); }
    }

    public static Map<String, String> query(String merchant, String billno, long timestampMillis, char[] key) {
        var fields = common(merchant, billno, timestampMillis);
        fields.put("sign", signature(fields, key));
        return Map.copyOf(fields);
    }

    private static TreeMap<String, String> common(String merchant, String billno, long timestampMillis) {
        var fields = new TreeMap<String, String>();
        fields.put("euserId", merchant);
        fields.put("euserOrderNo", billno);
        fields.put("timestamp", Long.toString(timestampMillis));
        return fields;
    }

    /** 按字段名排序后仅拼接非空值，回调中的 sign 本身不参与计算。 */
    public static String signature(Map<String, String> fields, String key) {
        char[] chars = key.toCharArray();
        try { return signature(fields, chars); }
        finally { Arrays.fill(chars, '\0'); }
    }

    public static String signature(Map<String, String> fields, char[] key) {
        try {
            var digest = MessageDigest.getInstance("MD5");
            new TreeMap<>(fields).forEach((name, value) -> {
                if (!name.equals("sign") && value != null && !value.isEmpty()) {
                    digest.update(value.getBytes(StandardCharsets.UTF_8));
                }
            });
            var bytes = StandardCharsets.UTF_8.encode(CharBuffer.wrap(key));
            try {
                digest.update(bytes);
                return HexFormat.of().formatHex(digest.digest());
            } finally { Arrays.fill(bytes.array(), (byte) 0); }
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("运行环境缺少年年卡协议要求的 MD5", unavailable);
        }
    }
}
