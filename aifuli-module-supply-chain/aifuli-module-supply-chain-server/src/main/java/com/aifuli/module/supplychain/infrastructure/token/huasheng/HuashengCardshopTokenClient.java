package com.aifuli.module.supplychain.infrastructure.token.huasheng;

import com.aifuli.module.supplychain.border.fulfillment.application.huasheng.HuashengAuthorizedCallContext;
import com.aifuli.module.supplychain.border.fulfillment.application.huasheng.HuashengProtocolException;
import com.aifuli.module.supplychain.border.fulfillment.application.huasheng.HuashengTokenEntry;
import com.aifuli.module.supplychain.border.fulfillment.application.huasheng.HuashengTokenPolicy;
import com.aifuli.module.supplychain.border.fulfillment.application.huasheng.HuashengTokenProvider;
import com.aifuli.module.supplychain.infrastructure.configuration.HuashengTokenProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * 从旧卡管唯一授权方按需获取Token，不缓存、不直接授权，也不在故障时回退。
 * 内部响应是新的信任边界，校验类型、有效期及Token版本后才交给履约应用。
 * 设计：docs/superpowers/specs/2026-11-12-huasheng-single-token-authority-design.md#3-内部http契约与安全。
 */
@Slf4j
public final class HuashengCardshopTokenClient implements HuashengTokenProvider {
    private static final String TOKEN_PATH = "/internal/huasheng/token";
    private static final int MAX_RESPONSE_BYTES = 16 * 1024;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final HttpUrl url;
    private final OkHttpClient client;
    private final Clock clock;
    private final LongSupplier nanoTicker;
    private final AtomicLong generations = new AtomicLong();

    /** 生产入口强制HTTPS和固定路径，保留默认系统TLS验证；无重定向或隐式网络重试。 */
    public HuashengCardshopTokenClient(HuashengTokenProperties properties) {
        this(validatedUrl(properties),
                new OkHttpClient.Builder()
                        .connectTimeout(properties.getTokenBrokerConnectTimeoutMs(), TimeUnit.MILLISECONDS)
                        .readTimeout(properties.getTokenBrokerReadTimeoutMs(), TimeUnit.MILLISECONDS)
                        .build(), Clock.systemUTC(), System::nanoTime);
    }

    HuashengCardshopTokenClient(HttpUrl url, OkHttpClient client, Clock clock, LongSupplier nanoTicker) {
        this.url = url;
        this.client = client.newBuilder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).build();
        this.clock = clock;
        this.nanoTicker = nanoTicker;
    }

    private static HttpUrl validatedUrl(HuashengTokenProperties properties) {
        HttpUrl url = properties.getTokenBrokerUrl() == null ? null : HttpUrl.parse(properties.getTokenBrokerUrl());
        if (url == null || !url.isHttps() || !TOKEN_PATH.equals(url.encodedPath())
                || !url.username().isEmpty() || !url.password().isEmpty()
                || url.query() != null || url.fragment() != null) {
            throw new IllegalArgumentException("华昇Token接口必须是无用户信息、查询及片段的固定HTTPS路径");
        }
        if (properties.getTokenBrokerConnectTimeoutMs() <= 0 || properties.getTokenBrokerReadTimeoutMs() <= 0) {
            throw new IllegalArgumentException("华昇Token接口连接及读取超时必须为正整数毫秒");
        }
        return url;
    }

    @Override
    public HuashengTokenEntry getToken(HuashengAuthorizedCallContext context) {
        return fetch(context, null);
    }

    @Override
    public HuashengTokenEntry refreshAfterRejection(
            HuashengAuthorizedCallContext context, HuashengTokenEntry rejectedEntry) {
        return fetch(context, rejectedEntry);
    }

    private HuashengTokenEntry fetch(
            HuashengAuthorizedCallContext context, HuashengTokenEntry rejectedEntry) {
        String callId = UUID.randomUUID().toString();
        long startNanos = nanoTicker.getAsLong();
        Integer httpStatus = null;
        log.info("[huashengTokenBrokerRequest][请求统一Token接口] remoteSystem=CARDSHOP, remoteAction=TOKEN, callId={}, attempt=1, operationNo={}, traceId={}",
                callId, context.callContext().operationNo(), context.callContext().traceId());
        try {
            Request.Builder request = new Request.Builder().url(url)
                    .post(RequestBody.create(new byte[0], null))
                    .header("X-Huasheng-App-Id", context.callContext().appId())
                    .header("X-Huasheng-Base-Url", context.callContext().baseUrl())
                    .header("trace-id", context.callContext().traceId());
            if (rejectedEntry != null) {
                request.header("X-Huasheng-Rejected-Version", version(rejectedEntry.accessToken()));
            }
            try (Response response = client.newCall(request.build()).execute()) {
                httpStatus = response.code();
                ResponseBody body = response.body();
                if (httpStatus != 200 || body == null || body.contentType() == null
                        || !"application".equals(body.contentType().type()) || !"json".equals(body.contentType().subtype())) {
                    throw new IOException("统一Token接口状态或响应类型不合法");
                }
                var source = body.source();
                source.request(MAX_RESPONSE_BYTES + 1L);
                if (source.getBuffer().size() > MAX_RESPONSE_BYTES) throw new IOException("统一Token响应超限");
                JsonNode root = MAPPER.readTree(source.readByteArray());
                if (root == null || !root.isObject() || !root.path("accessToken").isTextual()
                        || !root.path("version").isTextual() || !root.path("expiresAtEpochMs").isIntegralNumber()
                        || !root.path("expiresAtEpochMs").canConvertToLong()) {
                    throw new IOException("统一Token响应字段不合法");
                }
                String token = root.get("accessToken").textValue();
                if (!version(token).equals(root.get("version").textValue())) throw new IOException("统一Token版本不匹配");
                long expiresAtEpochMs = root.get("expiresAtEpochMs").longValue();
                long remainingMs = Math.subtractExact(expiresAtEpochMs, clock.millis());
                if (remainingMs <= 0 || remainingMs > TimeUnit.SECONDS.toMillis(HuashengTokenPolicy.MAX_ACCEPTED_TTL_SECONDS)) {
                    throw new IOException("统一Token有效期不合法");
                }
                HuashengTokenEntry entry = new HuashengTokenEntry(token, generations.incrementAndGet(),
                        Instant.ofEpochMilli(expiresAtEpochMs), nanoTicker.getAsLong() + TimeUnit.MILLISECONDS.toNanos(remainingMs));
                log.info("[huashengTokenBrokerResponse][统一Token接口完成] remoteSystem=CARDSHOP, remoteAction=TOKEN, callId={}, attempt=1, httpStatus={}, outcome=SUCCESS, elapsedMs={}",
                        callId, httpStatus, TimeUnit.NANOSECONDS.toMillis(nanoTicker.getAsLong() - startNanos));
                return entry;
            }
        } catch (Exception failure) {
            // 只输出固定摘要；原始异常进入既有受保护载体，不把内部HTTP伪造成供应商TOKEN证据。
            String action = httpStatus == null ? "huashengTokenBrokerFailure" : "huashengTokenBrokerResponse";
            log.warn("[{}][统一Token接口失败] remoteSystem=CARDSHOP, remoteAction=TOKEN, callId={}, attempt=1, httpStatus={}, outcome=FAILED, elapsedMs={}",
                    action, callId, httpStatus, TimeUnit.NANOSECONDS.toMillis(nanoTicker.getAsLong() - startNanos));
            throw HuashengProtocolException.fromTokenFailure(failure);
        }
    }

    private static String version(String token) throws java.security.NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
    }

    @Override public String toString() { return "HuashengCardshopTokenClient[redacted]"; }
}
