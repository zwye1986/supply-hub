package com.aifuli.module.supplychain.supplieradapter.cardshop;

import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.infrastructure.token.cardshop.CardshopTokenManager;
import com.fasterxml.jackson.databind.*;
import okhttp3.mockwebserver.*;
import org.junit.jupiter.api.Test;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 执行真实HTTP和密码协议；服务端只使用独立T1向量，不启动业务应用或访问共享环境。 */
class CardshopHttpContractTest {
    private final ObjectMapper json = new ObjectMapper();
    private OperationTicket ticket() { return CardshopProtocolTest.ticket().toBuilder().baseUrl("https://cardshop.example")
            .merchantAccount("APP").connectTimeoutMs(500).readTimeoutMs(500).traceId("TRACE").build(); }
    private CardshopTokenManager tokens() throws Exception {
        var manager = mock(CardshopTokenManager.class);
        when(manager.acquire(anyString(),anyString(),anyString(),anyString(),anyInt(),anyInt())).thenReturn("TOKEN");
        return manager;
    }
    private Cipher cipher(int mode) throws Exception {
        var cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
        cipher.init(mode,new SecretKeySpec("0123456789abcdef".getBytes(StandardCharsets.US_ASCII),"AES"));
        return cipher;
    }

    @Test void sendsExactOriginalIdentityAndSignedFieldsAndReadsAllIndependentEncryptedStates() throws Exception {
        try (var server = new MockWebServer(); var input = getClass().getResourceAsStream("/cardshop/coupon-v1-vectors.json")) {
            var executor = new CardshopOperationExecutor(CardshopHttpClientTest.localClient(server),tokens(),new CardshopProtocol());
            var orders = json.readTree(input).get("orders");
            for (var vector : orders) {
                byte[] plaintext = json.writeValueAsBytes(vector.get("response"));
                server.enqueue(new MockResponse().setBody(json.createObjectNode().put("code",200)
                        .put("data",Base64.getEncoder().encodeToString(cipher(Cipher.ENCRYPT_MODE).doFinal(plaintext))).toString()));
                boolean query = !vector.path("name").asText().equals("accepted");
                var result = executor.execute(ticket().toBuilder().operationKind(query?FulfillmentOperationKind.QUERY_ORDER:FulfillmentOperationKind.FULFILL).build());
                assertThat(result.outcomeClass().name()).as(vector.path("name").asText()).isEqualTo(vector.path("expected_outcome").asText());
                assertThat(result.callDigest().httpStatus()).isEqualTo(200);
                var request = server.takeRequest(1,TimeUnit.SECONDS);
                assertThat(request.getPath()).isEqualTo(query?CardshopProtocol.QUERY_PATH:CardshopProtocol.CREATE_PATH);
                assertThat(request.getHeader("Authorization")).isEqualTo("Bearer TOKEN");
                assertThat(request.getHeader("trace-id")).isEqualTo("TRACE");
                JsonNode body = json.readTree(request.getBody().readUtf8());
                assertThat(body.path("out_order_sn").asText()).isEqualTo("BO_Test-1");
                var expected = new TreeMap<String,String>();
                body.fields().forEachRemaining(field -> { if (!field.getKey().equals("sign")) expected.put(field.getKey(),field.getValue().asText()); });
                expected.put("aesKey","0123456789abcdef");
                String signed = new String(cipher(Cipher.DECRYPT_MODE).doFinal(Base64.getDecoder().decode(body.path("sign").asText())),StandardCharsets.UTF_8);
                assertThat(signed).isEqualTo(String.join(",",expected.entrySet().stream().map(e -> e.getKey()+"="+e.getValue()).toList()));
                assertThat(body.path("nonce_str").asText()).matches("[0-9a-f]{32}");
                if (!query) {
                    assertThat(body.path("quantity").intValue()).isEqualTo(1);
                    assertThat(body.path("expected_total_price_fen").textValue()).isEqualTo("10300");
                }
            }
            assertThat(server.getRequestCount()).isEqualTo(orders.size());
        }
    }

    @Test void unauthorizedCreateIsNotReplayedAndOnlyNextQueryUsesReplacementToken() throws Exception {
        try (var server = new MockWebServer()) {
            var tokens = tokens();
            when(tokens.acquire(anyString(),anyString(),anyString(),anyString(),anyInt(),anyInt())).thenReturn("OLD","NEW");
            var executor = new CardshopOperationExecutor(CardshopHttpClientTest.localClient(server),tokens,new CardshopProtocol());
            server.enqueue(new MockResponse().setResponseCode(401).setBody("{}"));
            assertThat(executor.execute(ticket()).outcomeClass()).isEqualTo(OperationOutcomeClass.RESULT_UNKNOWN);
            assertThat(server.getRequestCount()).isEqualTo(1);
            verify(tokens).invalidate("https://cardshop.example","APP","OLD");
            server.enqueue(new MockResponse().setBody("{\"code\":200,\"data\":\"damaged\"}"));
            assertThat(executor.execute(ticket().toBuilder().operationKind(FulfillmentOperationKind.QUERY_ORDER).build()).outcomeClass())
                    .isEqualTo(OperationOutcomeClass.RESULT_UNKNOWN);
            assertThat(server.takeRequest().getPath()).isEqualTo(CardshopProtocol.CREATE_PATH);
            var query = server.takeRequest();
            assertThat(query.getPath()).isEqualTo(CardshopProtocol.QUERY_PATH);
            assertThat(query.getHeader("Authorization")).isEqualTo("Bearer NEW");
            assertThat(server.getRequestCount()).isEqualTo(2);
        }
    }

    @Test void timeoutAfterCreateReachedServerReturnsUnknownWithNoSecondSend() throws Exception {
        try (var server = new MockWebServer()) {
            server.enqueue(new MockResponse().setBody("{}").setBodyDelay(250,TimeUnit.MILLISECONDS));
            var executor = new CardshopOperationExecutor(CardshopHttpClientTest.localClient(server),tokens(),new CardshopProtocol());
            assertThat(executor.execute(ticket().toBuilder().readTimeoutMs(40).build()).outcomeClass()).isEqualTo(OperationOutcomeClass.RESULT_UNKNOWN);
            assertThat(server.takeRequest().getPath()).isEqualTo(CardshopProtocol.CREATE_PATH);
            assertThat(server.getRequestCount()).isEqualTo(1);
        }
    }
}
