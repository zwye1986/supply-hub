package com.aifuli.module.supplychain.supplieradapter.cardshop;

import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService;
import com.aifuli.module.supplychain.border.fulfillment.domain.CallDigestFact;
import com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.net.InetAddresses;
import com.google.common.net.InternetDomainName;
import okhttp3.Authenticator;
import okhttp3.CookieJar;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSink;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.Proxy;
import java.net.URI;
import java.net.UnknownHostException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 卡管单次POST传输边界：只返回传输事实，不判业务成功、不刷新Token或重放创建。
 * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#6-中台需要适配器也需要持久查单接线。
 */
public final class CardshopHttpClient {
    private static final Logger LOG = LoggerFactory.getLogger(CardshopHttpClient.class);
    private static final String ENDPOINT_CODE = "CARDSHOP_POST";
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final MediaType JSON_TYPE = MediaType.get("application/json; charset=utf-8");
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final SupplierEndpointPolicy policy;
    private final OkHttpClient client;
    private final PrivateRoute privateRoute;

    public CardshopHttpClient(SupplierEndpointPolicy policy) {
        this(policy, null, null);
    }

    /**
     * 两项配置均缺省时保留原出站方式；内网路由配错时拒绝装配，不自动回退。
     * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#611-卡管指定-https-端点内网接入。
     */
    public CardshopHttpClient(SupplierEndpointPolicy policy, String privateEndpoint, String privateIp) {
        this.policy = policy;
        this.privateRoute = privateEndpoint == null && privateIp == null ? null
                : privateRoute(policy, privateEndpoint, privateIp);
        this.client = configured(new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(host -> {
            var addresses = Dns.SYSTEM.lookup(host);
            for (var address : addresses) {
                byte[] bytes = address.getAddress();
                if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                        || address.isSiteLocalAddress() || address.isMulticastAddress()
                        || (bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc)) {
                    throw new UnknownHostException("Supplier DNS resolved to a prohibited address");
                }
            }
            return addresses;
        })).build();
    }

    /** 测试通过反射注入本机传输，不向生产暴露策略、DNS或TLS关闭选项。 */
    private CardshopHttpClient(SupplierEndpointPolicy policy, OkHttpClient fixtureClient) {
        this.policy = policy;
        this.client = configured(fixtureClient.newBuilder()).build();
        this.privateRoute = null;
    }

    private static PrivateRoute privateRoute(SupplierEndpointPolicy policy, String endpoint, String ip) {
        if (endpoint == null || ip == null) {
            throw new IllegalArgumentException("Cardshop private-endpoint and private-ip must be configured together");
        }
        policy.validate(endpoint);
        var uri = URI.create(endpoint);
        if (!InternetDomainName.isValid(uri.getHost()) || uri.getRawAuthority().endsWith(":")
                || !(uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath()))) {
            throw new IllegalArgumentException("Cardshop private-endpoint must be an HTTPS domain origin");
        }
        var origin = HttpUrl.get(endpoint);
        var address = InetAddresses.forString(ip);
        if (!(address instanceof Inet4Address) || !address.isSiteLocalAddress() || !address.getHostAddress().equals(ip)) {
            throw new IllegalArgumentException("Cardshop private-ip must be a canonical RFC 1918 IPv4 literal");
        }
        // 内网客户端只收一个 origin，与常规出口隔离连接池；仅替换拨号地址，仍由原域名完成 Host/SNI 和 TLS 校验。
        var pinnedClient = configured(new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(host -> List.of(address))).build();
        return new PrivateRoute(origin, pinnedClient);
    }

    private record PrivateRoute(HttpUrl origin, OkHttpClient client) {
        boolean matches(HttpUrl url) {
            return origin.scheme().equals(url.scheme()) && origin.host().equals(url.host()) && origin.port() == url.port();
        }
    }

    private static OkHttpClient.Builder configured(OkHttpClient.Builder builder) {
        return builder.followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
                .cookieJar(CookieJar.NO_COOKIES).cache(null);
    }

    /**
     * 执行一次物理调用；trace-id原样透传，凭据和正文不进入日志。
     * JSON错误只抛固定安全信息（不保留可能含原文的解析异常）；网络异常保留cause交安全终结边界。
     */
    public Exchange post(String baseUrl, String path, JsonNode body, String bearerToken, String traceId,
                         int connectTimeoutMs, int readTimeoutMs) throws IOException {
        return post(baseUrl, path, body, bearerToken, traceId, connectTimeoutMs, readTimeoutMs, null, null);
    }

    Exchange post(String baseUrl, String path, JsonNode body, String bearerToken, String traceId,
            int connectTimeoutMs, int readTimeoutMs, SupplierCallEvidenceService audit, String operationNo) throws IOException {
        policy.validate(baseUrl);
        if (connectTimeoutMs <= 0 || readTimeoutMs <= 0) {
            throw new IllegalArgumentException("Cardshop timeouts must be positive milliseconds");
        }
        if (path == null || !path.startsWith("/") || path.startsWith("//") || path.contains("?")
                || path.contains("#") || path.contains("\\") || path.contains("%") || path.contains("..")) {
            throw new IllegalArgumentException("Cardshop path must be an absolute plain path");
        }
        String normalizedBase = baseUrl.replaceAll("/+$", "");
        String url = normalizedBase + path;
        policy.validate(url);
        byte[] requestBytes = JSON.writeValueAsBytes(body);
        // one-shot同时阻止OkHttp对408/503等内部follow-up重发POST，而不只关闭连接重试。
        var requestBody = new RequestBody() {
            @Override public MediaType contentType() { return JSON_TYPE; }
            @Override public long contentLength() { return requestBytes.length; }
            @Override public boolean isOneShot() { return true; }
            @Override public void writeTo(BufferedSink sink) throws IOException { sink.write(requestBytes); }
        };
        var httpUrl = HttpUrl.get(url);
        var request = new Request.Builder().url(httpUrl).post(requestBody).header("trace-id", traceId);
        if (bearerToken != null) request.header("Authorization", "Bearer " + bearerToken);
        var transport = privateRoute != null && privateRoute.matches(httpUrl) ? privateRoute.client() : client;
        var callClient = transport.newBuilder().connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS).writeTimeout(readTimeoutMs, TimeUnit.MILLISECONDS).build();
        SupplierCallEvidenceService.Call evidence;
        try {
            evidence = audit == null ? null : audit.prepareOperation(operationNo, path, traceId,
                    new SupplierCallEvidenceService.Body(requestBytes, "application/json", "UTF-8"));
        } catch (RuntimeException failure) {
            throw new IOException("Cardshop call audit preparation failed before sending", failure);
        }
        String callId = evidence == null ? UUID.randomUUID().toString() : evidence.id();
        long startNanos = System.nanoTime();
        Integer status = null;
        boolean completed = false;
        byte[] responseBytes = null;
        String unavailable = null;
        LOG.info("[cardshopRequest][卡管HTTP请求] remoteSystem=CARDSHOP, remoteAction=POST, callId={}, attempt=1", callId);
        try (Response response = callClient.newCall(request.build()).execute()) {
            status = response.code();
            if (response.body() == null) throw new IOException("Cardshop response body is missing");
            var source = response.body().source();
            source.request(MAX_RESPONSE_BYTES + 1L);
            if (source.getBuffer().size() > MAX_RESPONSE_BYTES) {
                unavailable = "OVER_LIMIT";
                throw new IOException("Cardshop response exceeds size limit");
            }
            responseBytes = source.readByteArray();
            JsonNode responseBody;
            try {
                responseBody = JSON.readTree(responseBytes);
            } catch (JsonProcessingException sensitiveParserFailure) {
                // Jackson异常的字段名、token及位置可能含秘密，不能带cause越过安全边界。
                throw new IOException("Cardshop response JSON is invalid");
            }
            if (responseBody == null || responseBody.isMissingNode()) throw new IOException("Cardshop response JSON is invalid");
            var digest = new CallDigestFact(ENDPOINT_CODE, elapsedMs(startNanos), status,
                    sha256(requestBytes), sha256(responseBytes), "HTTP_RESPONSE", traceId);
            completed = true;
            return new Exchange(status, responseBody, digest);
        } catch (IOException failure) {
            if (failure.getMessage() != null && failure.getMessage().startsWith("Cardshop response")) throw failure;
            throw new IOException("Cardshop HTTP transport failed", failure);
        } finally {
            if (evidence != null) {
                try {
                    audit.complete(evidence, elapsedMs(startNanos), status,
                            completed ? "HTTP_RESPONSE" : responseBytes == null ? "TRANSPORT_FAILURE" : "INVALID_RESPONSE",
                            new SupplierCallEvidenceService.Body(responseBytes, "application/json", "UTF-8", unavailable));
                } catch (RuntimeException failure) {
                    LOG.error("[供应商外呼审计][终态保存失败] callId={}, errorType={}", callId, failure.getClass().getSimpleName());
                }
            }
            if (completed) {
                var terminalLog = status >= 400 ? LOG.atWarn() : LOG.atInfo();
                terminalLog.log("[cardshopResponse][卡管HTTP响应] remoteSystem=CARDSHOP, remoteAction=POST, callId={}, attempt=1, httpStatus={}, outcome=HTTP_RESPONSE, elapsedMs={}",
                        callId, status, elapsedMs(startNanos));
            } else {
                LOG.warn("[cardshopFailure][卡管HTTP交换失败] remoteSystem=CARDSHOP, remoteAction=POST, callId={}, attempt=1, httpStatus={}, outcome=UNKNOWN, elapsedMs={}",
                        callId, status, elapsedMs(startNanos));
            }
        }
    }

    private static long elapsedMs(long startNanos) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos); }

    private static byte[] sha256(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 is unavailable", impossible); }
    }

    /** 内部明文载体禁止默认record输出body；调用方不得将body持久化到普通日志。 */
    public record Exchange(int httpStatus, JsonNode body, CallDigestFact digest) {
        @Override public String toString() { return "Exchange[httpStatus=" + httpStatus + ", body=redacted, digest=redacted]"; }
    }
}
