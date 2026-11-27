package com.aifuli.module.supplychain.infrastructure.token.cardshop;

import com.aifuli.module.supplychain.supplieradapter.cardshop.CardshopHttpClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.HttpUrl;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * 按环境和appId共享唯一Token权威；不按secret/冻结版本分锁，无本地缓存或故障回退。
 * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#61-元数据和冻结执行参数。
 */
public final class CardshopTokenManager {
    private static final String TOKEN_PATH = "/cardapi/auth/getToken";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DefaultRedisScript<String> READ = new DefaultRedisScript<>(
            "if redis.call('pttl',KEYS[1]) > 0 then return redis.call('get',KEYS[1]) end return nil", String.class);
    private static final DefaultRedisScript<Long> REDIS_TIME = new DefaultRedisScript<>(
            "local t=redis.call('time'); return t[1]*1000+math.floor(t[2]/1000)", Long.class);
    private static final DefaultRedisScript<Long> STORE = new DefaultRedisScript<>(
            "local t=redis.call('time'); local now=t[1]*1000+math.floor(t[2]/1000); "
                    + "if tonumber(ARGV[2]) <= now then return 0 end; "
                    + "redis.call('set',KEYS[1],ARGV[1]); redis.call('pexpireat',KEYS[1],ARGV[2]); return 1", Long.class);
    private static final DefaultRedisScript<Long> INVALIDATE = new DefaultRedisScript<>(
            "if redis.call('get',KEYS[1]) == ARGV[1] then return redis.call('del',KEYS[1]) end return 0", Long.class);
    private final StringRedisTemplate redis;
    private final RedissonClient redisson;
    private final CardshopHttpClient http;

    public CardshopTokenManager(StringRedisTemplate redis, RedissonClient redisson, CardshopHttpClient http) {
        this.redis = redis;
        this.redisson = redisson;
        this.http = http;
    }

    /** 锁内double-check；Redis/锁故障直接上抛，不调用第二次认证或重放任何业务请求。 */
    public String acquire(String baseUrl, String appId, String appSecret, String traceId,
                          int connectTimeoutMs, int readTimeoutMs) throws IOException {
        String identity = identity(baseUrl, appId);
        String key = "sc:cardshop:token:" + identity;
        String cached = redis.execute(READ, List.of(key));
        if (cached != null) return cached;
        var lock = redisson.getLock("sc:cardshop:token-lock:" + identity);
        lock.lock();
        try {
            cached = redis.execute(READ, List.of(key));
            if (cached != null) return cached;
            // 用认证前Redis时钟建立保守绝对截止点，覆盖HTTP、序列化和Redis写入往返耗时。
            // 不能在收到响应后简单SET PX完整秒数，否则会越过服务端有效期。
            Long startedAtRedisMs = redis.execute(REDIS_TIME, List.of());
            if (startedAtRedisMs == null) throw new IllegalStateException("Cardshop Redis clock is unavailable");
            var request = JSON.createObjectNode().put("app_id", appId).put("app_secret", appSecret);
            var exchange = http.post(baseUrl, TOKEN_PATH, request, null, traceId, connectTimeoutMs, readTimeoutMs);
            var root = exchange.body();
            var code = root.path("code");
            var token = root.path("data").path("token");
            var ttl = root.path("data").path("expires_in_seconds");
            if (exchange.httpStatus() != 200 || !code.isIntegralNumber() || !code.canConvertToInt() || code.intValue() != 200
                    || !token.isTextual() || token.textValue().isBlank() || !ttl.isIntegralNumber()
                    || !ttl.canConvertToLong() || ttl.longValue() <= 0) {
                throw new IOException("Cardshop authentication response is invalid");
            }
            long expiresAtRedisMs;
            try {
                expiresAtRedisMs = Math.addExact(startedAtRedisMs, Math.multiplyExact(ttl.longValue(), 1000L));
            } catch (ArithmeticException invalidTtl) {
                throw new IOException("Cardshop token lifetime is invalid");
            }
            Long stored = redis.execute(STORE, List.of(key), token.textValue(), Long.toString(expiresAtRedisMs));
            if (!Long.valueOf(1).equals(stored)) throw new IOException("Cardshop token lifetime has elapsed");
            return token.textValue();
        } finally {
            lock.unlock();
        }
    }

    /** 401只淘汰实际被拒绝的旧Token；迟到401不能删除其它节点已刷新的新Token。 */
    public void invalidate(String baseUrl, String appId, String rejectedToken) {
        redis.execute(INVALIDATE, List.of("sc:cardshop:token:" + identity(baseUrl, appId)), rejectedToken);
    }

    private static String identity(String baseUrl, String appId) {
        var parsed = HttpUrl.get(baseUrl);
        String environment = parsed.newBuilder().encodedPath(parsed.encodedPath().replaceAll("/+$", "") + "/").build().toString();
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(environment.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            return HexFormat.of().formatHex(digest.digest(appId.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
