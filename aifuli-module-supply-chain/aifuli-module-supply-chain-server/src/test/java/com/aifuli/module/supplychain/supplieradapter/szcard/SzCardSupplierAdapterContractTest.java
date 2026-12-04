package com.aifuli.module.supplychain.supplieradapter.szcard;

import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.SingleStepCheckpoint;
import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService;
import com.aifuli.module.supplychain.supplieradapter.singlestep.SingleStepHttpCallFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.*;
import okio.Buffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.aifuli.module.supplychain.border.fulfillment.domain.SingleStepSupplierFact.*;

class SzCardSupplierAdapterContractTest {
    private static final String BILL = "202611300001000000000001";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final SingleStepCheckpoint frozen = new SingleStepCheckpoint(1,
            new SingleStepCheckpoint.Binding("OP", 2, SzCardSupplierAdapter.TYPE, AdapterStepCode.SEND, 3, 5, 6, "a".repeat(64)),
            new SingleStepCheckpoint.Business(BILL, "SKU甲", 1, "DIRECT_RECHARGE_TARGET",
                    new SingleStepCheckpoint.TargetReference(7, "REQ", 1, "b".repeat(64), "v1"), "https://cb/?x=+&y=甲", 884, "CNY"),
            new SingleStepCheckpoint.CredentialIdentity(new FrozenCredentialSlotIdentity(8, "ENV", "v1"), null, List.of()),
            SingleStepCheckpoint.RecoveryContract.initial(180));

    @Test void syntheticUtf8VectorsPreserveUnescapedValuesAndExactFieldSet() {
        var key = "密钥".toCharArray();
        assertThat(SzCardProtocol.query("户+", "112", 34, key)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "euserId", "户+", "euserOrderNo", "112", "timestamp", "34", "sign", "3d62303af5e9ac2f7a86d5c2fabd5109"));
        assertThat(SzCardProtocol.create("户+", "112", "SKU甲", "号码", "https://cb/?x=+&y=甲", 34, key))
                .containsExactlyInAnyOrderEntriesOf(Map.of("accountNo", "号码", "buyNum", "1", "callbackUrl", "https://cb/?x=+&y=甲",
                        "euserId", "户+", "euserOrderNo", "112", "productCode", "SKU甲", "timestamp", "34", "sign", "9492d8f4084e0e2e6072bae8ff05ffb1"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "CREATE||{\"retCode\":0,\"orderNo\":\"Ext\"}|ACCEPTED|ACCEPTED|Ext",
            "CREATE||{\"retCode\":0}|RESPONSE_UNKNOWN|MANUAL_REQUIRED|",
            "CREATE||{\"retCode\":2}|RESPONSE_UNKNOWN|RESULT_UNKNOWN|",
            "CREATE||{\"retCode\":1}|RESPONSE_UNKNOWN|RESULT_UNKNOWN|",
            "QUERY|Ext|{\"retCode\":0,\"orderNo\":\"Ext\",\"orderStatus\":\"success\"}|SUCCESS|SUCCEEDED|Ext",
            "QUERY|Ext|{\"retCode\":0,\"orderNo\":\"Ext\",\"orderStatus\":\"fail\"}|FAILURE|MANUAL_REQUIRED|Ext",
            "QUERY|Ext|{\"retCode\":0,\"orderNo\":\"Ext\",\"orderStatus\":\"processing\"}|PROCESSING|ACCEPTED|Ext",
            "QUERY||{\"retCode\":0,\"orderNo\":\"Ext\",\"orderStatus\":\"success\"}|RESPONSE_UNKNOWN|MANUAL_REQUIRED|",
            "QUERY|Ext|{\"retCode\":0,\"orderStatus\":\"success\"}|RESPONSE_UNKNOWN|MANUAL_REQUIRED|Ext",
            "QUERY|Ext|{\"retCode\":0,\"orderNo\":\"ext\",\"orderStatus\":\"success\"}|RESPONSE_UNKNOWN|MANUAL_REQUIRED|Ext",
            "QUERY|Ext|{\"retCode\":0,\"euserId\":\"other\",\"orderNo\":\"Ext\",\"orderStatus\":\"success\"}|RESPONSE_UNKNOWN|MANUAL_REQUIRED|Ext",
            "QUERY||{\"retCode\":3}|NOT_FOUND|NOT_FOUND|",
            "QUERY|Ext|{\"retCode\":0,\"orderNo\":\"Ext\",\"orderStatus\":\"success\",\"cardInfo\":\"opaque\"}|EXISTS_UNKNOWN|MANUAL_REQUIRED|Ext",
            "QUERY||{\"retCode\":3,\"retCode\":3}|RESPONSE_UNKNOWN|RESULT_UNKNOWN|",
            "QUERY||{\"retCode\":3} {}|RESPONSE_UNKNOWN|RESULT_UNKNOWN|"})
    void responseEvidence(Source source, String bound, String json, Observation observation, OperationOutcomeClass result, String expectedNo) {
        var ticket = ticket().externalOrderNo(bound).build();
        var outcome = SzCardSupplierAdapter.parse(200, json.getBytes(StandardCharsets.UTF_8), ticket, frozen, source);
        var fact = (SingleStepSupplierFact) outcome.protocolFact();
        assertThat(fact.observation()).isEqualTo(observation);
        assertThat(outcome.outcomeClass()).isEqualTo(result);
        assertThat(fact.externalOrderNo()).isEqualTo(expectedNo);
        assertThat(fact.zeroDeliveryConfirmed()).isFalse();
        assertThat(outcome.assets()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"QUERY_ORDER,QUERY,/api/queryOrder", "FULFILL,CREATE,/api/apiCharge"})
    void frozenOperationProducesOneHttpsJsonPostAndHttpCannotDispatch(FulfillmentOperationKind kind, Source source, String path) throws Exception {
        var audit = mock(SupplierCallEvidenceService.class);
        var evidence = mock(SupplierCallEvidenceService.Call.class);
        when(evidence.id()).thenReturn("fixture-call");
        when(audit.prepareOperation(eq("OP"), eq(source.name()), anyString(), any())).thenReturn(evidence);
        var calls = mock(SingleStepHttpCallFactory.class);
        when(calls.newCall(any(), eq(frozen.recoveryContract().timeouts()), eq(42L))).thenAnswer(invocation -> {
            Request request = invocation.getArgument(0);
            assertThat(request.url().toString()).isEqualTo("https://original.invalid" + path);
            assertThat(request.method()).isEqualTo("POST");
            assertThat(request.body().contentType().toString()).isEqualTo("application/json;charset=utf-8");
            var buffer = new Buffer(); request.body().writeTo(buffer);
            var fields = JSON.readTree(buffer.readByteArray());
            assertThat(fields.size()).isEqualTo(source == Source.CREATE ? 8 : 4);
            if (source == Source.CREATE) {
                assertThat(fields.get("callbackUrl").textValue()).isEqualTo(frozen.business().callbackUrl());
                assertThat(fields.get("accountNo").textValue()).isEqualTo("fixture-target");
                assertThat(fields.get("productCode").textValue()).isEqualTo(frozen.business().externalSkuCode());
            }
            assertThat(fields.get("euserOrderNo").textValue()).isEqualTo(BILL);
            assertThat(fields.get("euserId").textValue()).isEqualTo("merchant");
            var call = mock(Call.class);
            when(call.execute()).thenReturn(new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(ResponseBody.create("{\"retCode\":3}", MediaType.get("application/json"))).build());
            return call;
        });
        var adapter = new SzCardSupplierAdapter(audit, calls);
        var builder = ticket().operationKind(kind).rechargeAccount("fixture-target").checkpointPayload(JSON.writeValueAsBytes(frozen)).resolvedCredentialMaterial(
                ResolvedCredentialMaterial.takeOwnership(Set.of("md5Key"), Map.of("md5Key", "synthetic".toCharArray())));
        try (var query = builder.baseUrl("https://original.invalid").build()) {
            assertThat(adapter.execute(query, 42L).outcomeClass()).isEqualTo(source == Source.QUERY
                    ? OperationOutcomeClass.NOT_FOUND : OperationOutcomeClass.RESULT_UNKNOWN);
            assertThatThrownBy(() -> adapter.execute(builder.baseUrl("http://original.invalid").build(), 42L))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("HTTPS");
        }
        verify(calls).newCall(any(), any(), eq(42L));
        verify(audit).recordTerminal(eq(evidence), anyLong(), eq(200), eq("HTTP_RESPONSE"), any());
    }

    private OperationTicket.OperationTicketBuilder ticket() {
        return OperationTicket.builder().operationNo("OP").adapterType(SzCardSupplierAdapter.TYPE).billno(BILL)
                .connectorVersionId(5L).offerVersionId(6L).merchantAccount("merchant").operationKind(FulfillmentOperationKind.QUERY_ORDER);
    }
}
