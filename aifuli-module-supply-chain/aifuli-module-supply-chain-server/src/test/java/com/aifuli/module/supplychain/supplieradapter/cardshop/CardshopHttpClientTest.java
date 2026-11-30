package com.aifuli.module.supplychain.supplieradapter.cardshop;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy;
import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class CardshopHttpClientTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void auditFailuresBeforeAndAfterSendingDoNotCreateExtraRequests() throws Exception {
        try (var server = new MockWebServer()) {
            var client = localClient(server);
            var audit = org.mockito.Mockito.mock(SupplierCallEvidenceService.class);
            var call = new SupplierCallEvidenceService.Call("call", "order:17", 17, "B1", "OP1", 1L, 2L,
                    "CREATE", "trace", java.time.LocalDateTime.now());
            String path = CardshopProtocol.CREATE_PATH;
            org.mockito.Mockito.when(audit.prepareOperation(org.mockito.ArgumentMatchers.eq("OP1"),
                    org.mockito.ArgumentMatchers.eq(path), org.mockito.ArgumentMatchers.eq("trace"),
                    org.mockito.ArgumentMatchers.any())).thenThrow(new IllegalStateException()).thenReturn(call);
            assertThatThrownBy(() -> client.post("https://cardshop.example", path, JSON.createObjectNode(),
                    "bearer", "trace", 1000, 1000, audit, "OP1")).isInstanceOf(IOException.class);
            assertThat(server.getRequestCount()).isZero();

            server.enqueue(new MockResponse().setBody("{\"code\":0}"));
            org.mockito.Mockito.doThrow(new IllegalStateException()).when(audit).complete(
                    org.mockito.ArgumentMatchers.eq(call), org.mockito.ArgumentMatchers.anyLong(),
                    org.mockito.ArgumentMatchers.eq(200), org.mockito.ArgumentMatchers.eq("HTTP_RESPONSE"),
                    org.mockito.ArgumentMatchers.argThat(body -> java.util.Arrays.equals(body.bytes(),
                            "{\"code\":0}".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
            assertThat(client.post("https://cardshop.example", path, JSON.createObjectNode(),
                    "bearer", "trace", 1000, 1000, audit, "OP1").httpStatus()).isEqualTo(200);
            assertThat(server.getRequestCount()).isEqualTo(1);
            org.mockito.Mockito.verify(audit).complete(org.mockito.ArgumentMatchers.eq(call),
                    org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.eq(200),
                    org.mockito.ArgumentMatchers.eq("HTTP_RESPONSE"), org.mockito.ArgumentMatchers.any());
        }
    }

    /** 只在测试反射注入本机路由；生产构造器不提供关闭策略/TLS的入口。 */
    public static CardshopHttpClient localClient(MockWebServer server) throws Exception {
        var policy = new SupplierEndpointPolicy(new MockEnvironment().withProperty(
                "aifuli.supply-chain.connector.allowed-hosts", "cardshop.example"));
        var client = new OkHttpClient.Builder().addInterceptor(chain -> chain.proceed(
                chain.request().newBuilder().url(server.url(chain.request().url().encodedPath())).build())).build();
        var constructor = CardshopHttpClient.class.getDeclaredConstructor(SupplierEndpointPolicy.class, OkHttpClient.class);
        constructor.setAccessible(true);
        return constructor.newInstance(policy, client);
    }

    @Test void postsExactPathHeadersAndRedactsExchange() throws Exception {
        try (var server = new MockWebServer()) {
            server.enqueue(new MockResponse().setBody("{\"secret\":\"card-secret\"}"));
            var result = localClient(server).post("https://cardshop.example", "/cardapi/auth/getToken",
                    JSON.readTree("{\"app_secret\":\"credential\"}"), "bearer-secret", "trace-1", 500, 500);
            var request = server.takeRequest();
            assertThat(request.getPath()).isEqualTo("/cardapi/auth/getToken");
            assertThat(request.getMethod()).isEqualTo("POST");
            assertThat(request.getHeader("Authorization")).isEqualTo("Bearer bearer-secret");
            assertThat(request.getHeader("trace-id")).isEqualTo("trace-1");
            assertThat(JSON.readTree(request.getBody().readUtf8()).path("app_secret").asText()).isEqualTo("credential");
            assertThat(result.body().path("secret").asText()).isEqualTo("card-secret");
            assertThat(result.digest().httpStatus()).isEqualTo(200);
            assertThat(result.digest().requestDigest()).hasSize(32);
            assertThat(result.toString()).doesNotContain("card-secret", "credential", "bearer-secret");
        }
    }

    @Test void doesNotFollowRedirectOrReplayUnauthorized() throws Exception {
        try (var server = new MockWebServer(); var destination = new MockWebServer()) {
            destination.start();
            var client = localClient(server);
            for (int status : new int[]{301, 302, 303, 307, 308, 401}) {
                server.enqueue(new MockResponse().setResponseCode(status)
                        .setHeader("Location", destination.url("/leak")).setBody("{}"));
                assertThat(client.post("https://cardshop.example", "/cardapi/supply-coupon/v1/create",
                        JSON.createObjectNode(), "secret", "trace", 500, 500).httpStatus()).isEqualTo(status);
            }
            assertThat(server.getRequestCount()).isEqualTo(6);
            assertThat(destination.getRequestCount()).isZero();
        }
    }

    @Test void rejectsAmbiguousJsonWithoutRetainingSensitiveParserCause() throws Exception {
        try (var server = new MockWebServer()) {
            var client = localClient(server);
            for (String body : new String[]{"{\"secret\":1,\"secret\":\"sensitive\"}", "{} {}", "{sensitive:", ""}) {
                server.enqueue(new MockResponse().setBody(body));
                assertThatThrownBy(() -> client.post("https://cardshop.example", "/cardapi/test",
                        JSON.createObjectNode(), null, "trace", 500, 500))
                        .isInstanceOf(IOException.class).hasMessage("Cardshop response JSON is invalid")
                        .hasNoCause();
            }
        }
    }

    @Test void readTimeoutRetainsNetworkCauseAndNeverRetries() throws Exception {
        try (var server = new MockWebServer()) {
            server.enqueue(new MockResponse().setBody("{}").setBodyDelay(300, TimeUnit.MILLISECONDS));
            var client = localClient(server);
            assertThatThrownBy(() -> client.post("https://cardshop.example", "/cardapi/test",
                    JSON.createObjectNode(), null, "trace", 100, 50))
                    .isInstanceOf(IOException.class).hasCauseInstanceOf(IOException.class);
            assertThat(server.getRequestCount()).isEqualTo(1);
        }
    }

    @Test void emitsExactlyOneSafeTerminalAndWarnsOnHttpRejection() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(CardshopHttpClient.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try (var server = new MockWebServer()) {
            var client = localClient(server);
            server.enqueue(new MockResponse().setResponseCode(401).setBody("{\"secret\":\"response-secret\"}"));
            client.post("https://cardshop.example", "/cardapi/test", JSON.readTree("{\"secret\":\"request-secret\"}"),
                    "bearer-secret", "trace", 500, 500);
            server.enqueue(new MockResponse().setBody("{parser-secret"));
            assertThatThrownBy(() -> client.post("https://cardshop.example", "/cardapi/test", JSON.createObjectNode(),
                    null, "trace", 500, 500)).isInstanceOf(IOException.class);
            assertThat(appender.list).hasSize(4);
            assertThat(appender.list.get(1).getLevel()).isEqualTo(Level.WARN);
            assertThat(appender.list.get(3).getLevel()).isEqualTo(Level.WARN);
            for (int i = 0; i < appender.list.size(); i += 2) {
                String start = appender.list.get(i).getFormattedMessage();
                String terminal = appender.list.get(i + 1).getFormattedMessage();
                String callId = start.substring(start.indexOf("callId=") + 7, start.indexOf(", attempt="));
                assertThat(terminal).contains("callId=" + callId, "attempt=1", "elapsedMs=");
            }
            assertThat(appender.list).allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).doesNotContain("request-secret", "response-secret", "bearer-secret", "parser-secret", "https://");
                assertThat(event.getThrowableProxy()).isNull();
            });
        } finally { logger.detachAppender(appender); appender.stop(); }
    }

    @Test void neverReplaysRetryableHttpStatusAndRejectsOversizeBody() throws Exception {
        try (var server = new MockWebServer()) {
            var client = localClient(server);
            for (int status : new int[]{408, 503}) {
                server.enqueue(new MockResponse().setResponseCode(status).setHeader("Retry-After", "0").setBody("{}"));
                assertThat(client.post("https://cardshop.example", "/cardapi/test", JSON.createObjectNode(),
                        "secret", "trace", 500, 500).httpStatus()).isEqualTo(status);
            }
            server.enqueue(new MockResponse().setBody("x".repeat(1024 * 1024 + 1)));
            assertThatThrownBy(() -> client.post("https://cardshop.example", "/cardapi/test", JSON.createObjectNode(),
                    null, "trace", 500, 500)).isInstanceOf(IOException.class).hasMessage("Cardshop response exceeds size limit");
            assertThat(server.getRequestCount()).isEqualTo(3);
        }
    }

    @Test void publicClientRejectsPrivateDnsWithoutSendingCredentials() throws Exception {
        var client = new CardshopHttpClient(new SupplierEndpointPolicy(new MockEnvironment().withProperty(
                "aifuli.supply-chain.connector.allowed-hosts", "localhost.localdomain")));
        assertThatThrownBy(() -> client.post("https://localhost.localdomain", "/cardapi/test", JSON.createObjectNode(),
                "secret", "trace", 100, 100)).isInstanceOf(IOException.class).hasCauseInstanceOf(IOException.class);
    }

    @Test void validatesOriginPathAndTimeoutBeforeSending() throws Exception {
        try (var server = new MockWebServer()) {
            var client = localClient(server);
            for (String path : new String[]{"//evil.example/leak", "https://evil.example", "/x?secret=1", "/../leak", "/x#secret"}) {
                assertThatThrownBy(() -> client.post("https://cardshop.example", path,
                        JSON.createObjectNode(), "secret", "trace", 100, 100)).isInstanceOf(IllegalArgumentException.class);
            }
            assertThatThrownBy(() -> client.post("https://127.0.0.1", "/x", JSON.createObjectNode(),
                    null, "trace", 100, 100)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> client.post("https://cardshop.example", "/x", JSON.createObjectNode(),
                    null, "trace", 0, 100)).isInstanceOf(IllegalArgumentException.class);
            assertThat(server.getRequestCount()).isZero();
        }
    }
}
