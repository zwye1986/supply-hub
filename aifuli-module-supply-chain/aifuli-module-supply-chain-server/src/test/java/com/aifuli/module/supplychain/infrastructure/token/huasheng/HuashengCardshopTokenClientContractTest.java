package com.aifuli.module.supplychain.infrastructure.token.huasheng;

import com.aifuli.module.supplychain.border.fulfillment.application.huasheng.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.OperationTicket;
import com.aifuli.module.supplychain.infrastructure.configuration.HuashengTokenProperties;
import com.aifuli.module.supplychain.supplieradapter.huasheng.protocol.HuashengCallContext;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 真实loopback HTTP验证内部契约；不请求正式Token。设计：单一Token管理设计§5。 */
class HuashengCardshopTokenClientContractTest {
    private MockWebServer server;
    private HuashengCardshopTokenClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        client = new HuashengCardshopTokenClient(server.url("/internal/huasheng/token"),
                new OkHttpClient.Builder().connectTimeout(200, TimeUnit.MILLISECONDS)
                        .readTimeout(200, TimeUnit.MILLISECONDS).build(), Clock.systemUTC(), System::nanoTime);
    }

    @AfterEach
    void close() throws Exception { server.shutdown(); }

    @Test
    void readsEveryAttemptAndCarriesFrozenTargetAndRejectedVersion() throws Exception {
        // SHA256("abc")的固定向量，避免由被测实现计算期望值。
        String version = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        server.enqueue(snapshot("abc", version));
        server.enqueue(snapshot("abc", version));
        server.enqueue(snapshot("abc", version));
        HuashengTokenEntry entry = client.getToken(context());
        assertEquals("abc", entry.accessToken());
        assertTrue(entry.isUsable(Clock.systemUTC(), System::nanoTime));
        assertTrue(entry.tokenEvidence().isEmpty(), "内部HTTP不是供应商TOKEN通信证据");
        client.getToken(context());
        client.refreshAfterRejection(context(), entry);
        var first = server.takeRequest(1, TimeUnit.SECONDS);
        assertNotNull(first);
        assertEquals("POST", first.getMethod());
        assertEquals("/internal/huasheng/token", first.getPath());
        assertNull(first.getHeader("X-Huasheng-Token-Key"), "仅依赖来源IP，不新增服务密钥");
        assertEquals("1234567890abcdef", first.getHeader("X-Huasheng-App-Id"));
        assertEquals("https://vendor.example", first.getHeader("X-Huasheng-Base-Url"));
        assertEquals("fixture-trace", first.getHeader("trace-id"));
        assertEquals(0, first.getBodySize());
        assertNull(first.getHeader("X-Huasheng-Rejected-Version"));
        assertNull(server.takeRequest().getHeader("X-Huasheng-Rejected-Version"));
        assertEquals(version, server.takeRequest().getHeader("X-Huasheng-Rejected-Version"));
        assertEquals(3, server.getRequestCount());
    }

    @Test
    void rejectsMalformedExpiredMismatchedAndOversizedResponses() {
        long future = Instant.now().plusSeconds(60).toEpochMilli();
        String version = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        List<String> invalid = List.of("{}", "[]", "not-json",
                "{\"accessToken\":true,\"expiresAtEpochMs\":" + future + ",\"version\":\"x\"}",
                "{\"accessToken\":\"abc\",\"expiresAtEpochMs\":\"" + future + "\",\"version\":\"" + version + "\"}",
                "{\"accessToken\":\"abc\",\"expiresAtEpochMs\":0,\"version\":\"" + version + "\"}",
                "{\"accessToken\":\"abc\",\"expiresAtEpochMs\":" + Instant.now().plusSeconds(7300).toEpochMilli() + ",\"version\":\"" + version + "\"}",
                "{\"accessToken\":\"abc\",\"expiresAtEpochMs\":" + future + ",\"version\":\"wrong\"}",
                "{\"accessToken\":\"abc\",\"expiresAtEpochMs\":" + future + ",\"version\":\"" + version
                        + "\",\"padding\":\"" + "x".repeat(16 * 1024) + "\"}");
        for (String body : invalid) {
            server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(body));
            HuashengProtocolException failure = assertThrows(HuashengProtocolException.class, () -> client.getToken(context()));
            assertNull(failure.getCause());
            assertFalse(failure.toString().contains(body));
        }
        assertEquals(invalid.size(), server.getRequestCount());
        server.enqueue(snapshot("abc", version).setHeader("Content-Type", "text/plain"));
        assertThrows(HuashengProtocolException.class, () -> client.getToken(context()));
    }

    @Test
    void doesNotFollowRedirectOrRetryFailureAndNeverCachesAsFallback() {
        server.enqueue(new MockResponse().setResponseCode(307).setHeader("Location", server.url("/leak")));
        assertThrows(HuashengProtocolException.class, () -> client.getToken(context()));
        assertEquals(1, server.getRequestCount());
        server.enqueue(snapshot("abc", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));
        client.getToken(context());
        server.enqueue(new MockResponse().setResponseCode(503).setBody("fixture-sensitive-error"));
        assertThrows(HuashengProtocolException.class, () -> client.getToken(context()));
        server.enqueue(new MockResponse().setBodyDelay(1, TimeUnit.SECONDS).setBody("{}"));
        assertThrows(HuashengProtocolException.class, () -> client.getToken(context()));
        assertEquals(4, server.getRequestCount());
    }

    @Test
    void productionConstructorRejectsUnsupportedOrAmbiguousEndpointWithoutRequiringServiceKey() {
        for (String url : List.of("ftp://broker.example/internal/huasheng/token",
                "http://broker.example/wrong", "http://user:pass@broker.example/internal/huasheng/token",
                "http://broker.example/internal/huasheng/token?secret=x",
                "http://broker.example/internal/huasheng/token#fragment",
                "https://broker.example/wrong", "https://user:pass@broker.example/internal/huasheng/token",
                "https://broker.example/internal/huasheng/token?secret=x",
                "https://broker.example/internal/huasheng/token#fragment")) {
            HuashengTokenProperties properties = new HuashengTokenProperties();
            properties.setTokenBrokerUrl(url);
            assertThrows(IllegalArgumentException.class, () -> new HuashengCardshopTokenClient(properties));
        }
        HuashengTokenProperties properties = new HuashengTokenProperties();
        properties.setTokenBrokerUrl("https://broker.example/internal/huasheng/token");
        assertDoesNotThrow(() -> new HuashengCardshopTokenClient(properties));
    }

    @Test
    void productionConstructorCanFetchTokenOverHttp() throws Exception {
        HuashengTokenProperties properties = new HuashengTokenProperties();
        properties.setTokenBrokerUrl(server.url("/internal/huasheng/token").toString());
        client = new HuashengCardshopTokenClient(properties);
        server.enqueue(snapshot("abc", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));

        assertEquals("abc", client.getToken(context()).accessToken());
        var request = server.takeRequest(1, TimeUnit.SECONDS);
        assertNotNull(request);
        assertEquals("POST", request.getMethod());
        assertEquals("/internal/huasheng/token", request.getPath());
        assertEquals("1234567890abcdef", request.getHeader("X-Huasheng-App-Id"));
        assertEquals("https://vendor.example", request.getHeader("X-Huasheng-Base-Url"));
        assertEquals(1, server.getRequestCount());
    }

    private MockResponse snapshot(String token, String version) {
        return new MockResponse().setHeader("Content-Type", "application/json")
                .setBody("{\"accessToken\":\"" + token + "\",\"expiresAtEpochMs\":"
                        + Instant.now().plusSeconds(60).toEpochMilli() + ",\"version\":\"" + version + "\"}");
    }

    private HuashengAuthorizedCallContext context() {
        return new HuashengAuthorizedCallContext(new HuashengCallContext("SPL_001", 1L,
                "https://vendor.example", "1234567890abcdef",
                new OperationTicket.CredentialMaterial("fixture-secret", "fixture-pem"),
                1000, 1000, "fixture-operation", "fixture-trace"), new HuashengCredentialIdentity(1L, List.of()));
    }
}
