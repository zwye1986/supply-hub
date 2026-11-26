package com.aifuli.module.supplychain.infrastructure.auth;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * PDF候选MD5原文签名工具，只实现候选算法，不宣称Q6已确认。
 * 动作绑定仍需双方确认；禁用默认装配避免未绑定的同Body跨动作重放。
 */
public final class YangshipinCandidateSigner {
    private YangshipinCandidateSigner() { }

    public static String sign(String secret, String rawQuery, byte[] rawBody, long timestampSeconds) {
        try {
            byte[] input = (secret + canonicalQuery(rawQuery)
                    + new String(rawBody, StandardCharsets.UTF_8) + timestampSeconds).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(input));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK不支持MD5", exception);
        }
    }

    /** 按键ASCII升序；重复键及无'='项失败关闭，不猜供应商编码。 */
    public static String canonicalQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) return "";
        Map<String, String> values = new TreeMap<>();
        for (String pair : rawQuery.split("&")) {
            int separator = pair.indexOf('=');
            if (separator <= 0) throw new IllegalArgumentException("央视频Query格式无效");
            String key = URLDecoder.decode(pair.substring(0, separator), StandardCharsets.UTF_8);
            String value = URLDecoder.decode(pair.substring(separator + 1), StandardCharsets.UTF_8);
            if (values.putIfAbsent(key, value) != null) throw new IllegalArgumentException("央视频Query重复键");
        }
        var builder = new StringBuilder();
        values.forEach((key, value) -> {
            if (!builder.isEmpty()) builder.append('&');
            builder.append(key).append('=').append(value);
        });
        return builder.toString();
    }

    public static boolean matches(String expected, String actual) {
        return expected != null && actual != null
                && MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), actual.getBytes(StandardCharsets.US_ASCII));
    }
}
