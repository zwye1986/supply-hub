package com.aifuli.module.supplychain.supplieradapter.hncsw;

import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.SingleStepCheckpoint;
import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService;
import com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy;
import okhttp3.mockwebserver.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.List;
import java.util.concurrent.TimeUnit;
import static com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentOperationKind.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class HnCswSupplierAdapterContractTest {
    private static final String BILL = "202612010001000000000001";
    private static final String CALLBACK = "https://callback.invalid/callbacks/suppliers/hn-csw/5";
    private final MockWebServer server = new MockWebServer();
    private final SupplierCallEvidenceService audit = mock(SupplierCallEvidenceService.class);
    private final SupplierEndpointPolicy policy = mock(SupplierEndpointPolicy.class);
    @BeforeEach void start() throws Exception {
        server.start();
        when(audit.prepareOperation(anyString(), anyString(), anyString(), any())).thenReturn(
                new SupplierCallEvidenceService.Call("call", "scope", 1, "bo", "op", 1L, 5L, "action", "trace", null));
    }
    @AfterEach void stop() throws Exception { server.close(); }

    @ParameterizedTest @CsvSource({"FULFILL,0,ACCEPTED", "FULFILL,1,RESPONSE_UNKNOWN", "FULFILL,2,RESPONSE_UNKNOWN",
            "FULFILL,5,FAILURE", "FULFILL,10,FAILURE", "FULFILL,11,RESPONSE_UNKNOWN", "FULFILL,12,FAILURE", "FULFILL,15,FAILURE",
            "QUERY_ORDER,0,RESPONSE_UNKNOWN", "QUERY_ORDER,1,EXISTS_UNKNOWN", "QUERY_ORDER,2,FAILURE",
            "QUERY_ORDER,3,PROCESSING", "QUERY_ORDER,11,NOT_FOUND"})
    void usesFrozenRequestAndPhaseSpecificResults(FulfillmentOperationKind kind, int code, String expected) throws Exception {
        server.enqueue(new MockResponse().setBody("{\"code\":" + code + ",\"price\":\"12.019\"}"));
        try (var ticket = ticket(kind)) {
            var result = new HnCswSupplierAdapter(policy, audit).execute(ticket, deadline());
            var fact = (SingleStepSupplierFact) result.protocolFact();
            assertThat(fact.observation().name()).isEqualTo(expected);
            assertThat(fact.verification()).isNotEqualTo(SingleStepSupplierFact.Verification.VERIFIED);
            assertThat(fact.zeroDeliveryConfirmed()).isFalse();
            assertThat(result.reportedSettlementAmount()).isNull();
            var req = server.takeRequest(1, TimeUnit.SECONDS);
            assertThat(req.getPath()).isEqualTo(kind == FULFILL ? "/huafei/buy" : "/huafei/query/order");
            var body = HnCswProtocol.readObject(req.getBody().readByteArray());
            assertThat(body.path("agt_sn").asText()).isEqualTo(BILL);
            assertThat(body.path("agt_id").asText()).isEqualTo("merchant-fixture");
            assertThat(HnCswProtocol.verify(body, ticket.resolvedCredentialMaterial())).isTrue();
            if (kind == FULFILL) {
                assertThat(body.path("agt_pdt_id").asText()).isEqualTo("0SKU-甲");
                assertThat(body.path("notify_url").asText()).isEqualTo(CALLBACK);
                assertThat(body.path("account").asText()).isEqualTo(ticket.rechargeAccount());
            } else assertThat(body.properties()).hasSize(4);
        }
    }

    @Test void retryableHttpStatusNeverReplaysPurchaseNorBecomesBusinessSuccess() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(503).setHeader("Retry-After", "0").setBody("{\"code\":0}"));
        server.enqueue(new MockResponse().setBody("{\"code\":0}"));
        try (var ticket = ticket(FULFILL)) {
            assertThat(new HnCswSupplierAdapter(policy, audit).execute(ticket, deadline()).outcomeClass()).isEqualTo(OperationOutcomeClass.RESULT_UNKNOWN);
        }
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test void balanceIsASignedReadOnlyDiagnosticWithoutOrderFields() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"code\":0,\"state\":0,\"balance\":\"12.3456\"}"));
        try (var key = HnCswProtocolTest.key()) {
            var balance = new HnCswSupplierAdapter(policy, audit).queryBalance(server.url("/huafei").toString(), "merchant-fixture", key);
            assertThat(balance.amount()).isEqualByComparingTo("12.3456");
            var req = server.takeRequest(1, TimeUnit.SECONDS);
            assertThat(req.getPath()).isEqualTo("/huafei/query/balance");
            var fields = HnCswProtocol.readObject(req.getBody().readByteArray());
            assertThat(fields.properties()).hasSize(3);
            assertThat(HnCswProtocol.verify(fields, key)).isTrue();
            verifyNoInteractions(audit);
        }
    }

    private long deadline() { return System.nanoTime() + TimeUnit.SECONDS.toNanos(5); }
    private OperationTicket ticket(FulfillmentOperationKind kind) throws Exception {
        var frozen = new SingleStepCheckpoint(1, new SingleStepCheckpoint.Binding("OP-test", 2, HnCswSupplierAdapter.TYPE, AdapterStepCode.SEND, 3, 5, 6, "a".repeat(64)),
                new SingleStepCheckpoint.Business(BILL, "0SKU-甲", 1, "DIRECT_RECHARGE_TARGET",
                        new SingleStepCheckpoint.TargetReference(7, "REQ", 1, "b".repeat(64), "v1"), CALLBACK, 884, "CNY"),
                new SingleStepCheckpoint.CredentialIdentity(new FrozenCredentialSlotIdentity(8L,"ENV","01"), null, List.of()),
                SingleStepCheckpoint.RecoveryContract.hnCsw());
        return OperationTicket.builder().billno(BILL).operationNo("OP-test").adapterType(HnCswSupplierAdapter.TYPE).connectorVersionId(5L).offerVersionId(6L)
                .merchantAccount("merchant-fixture").resolvedCredentialMaterial(HnCswProtocolTest.key()).externalSkuCode("0SKU-甲").operationKind(kind)
                .rechargeAccount("test-mobile").quantity(1).executionGeneration(kind == FULFILL ? 1 : 2).callbackUrl(CALLBACK)
                .baseUrl(server.url("/huafei/").toString()).checkpointPayload(HnCswProtocol.JSON.writeValueAsBytes(frozen)).build();
    }
}
