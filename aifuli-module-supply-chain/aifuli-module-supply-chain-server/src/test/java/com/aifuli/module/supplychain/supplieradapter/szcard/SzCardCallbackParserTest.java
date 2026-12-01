package com.aifuli.module.supplychain.supplieradapter.szcard;

import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.SingleStepCheckpoint;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SzCardCallbackParserTest {
    private static final String BILL = "1".repeat(24);
    @Test void verifiesEveryFieldAndKeepsOnlyProtectedAssetObservation() {
        var ticket = mock(OperationTicket.class);
        var frozen = mock(SingleStepCheckpoint.class, RETURNS_DEEP_STUBS);
        when(ticket.billno()).thenReturn(BILL);
        when(frozen.business().protectedTargetReference().targetDigest()).thenReturn("a".repeat(64));
        var fields = new HashMap<>(Map.of("euserOrderNo", BILL, "orderNo", "ext", "timestamp", "1", "orderStatus", "success", "resultMsg", "ok"));
        try (var material = ResolvedCredentialMaterial.takeOwnership(Set.of("md5Key"), Map.of("md5Key", "fixture".toCharArray()))) {
            when(ticket.resolvedCredentialMaterial()).thenReturn(material);
            for (String asset : List.of("", "opaque")) {
                fields.put("cardInfo", asset);
                fields.put("sign", SzCardProtocol.signature(fields, "fixture"));
                var fact = SzCardCallbackParser.parse(fields, ticket, frozen, LocalDateTime.now());
                assertThat(fact.observation()).isEqualTo(asset.isEmpty() ? SingleStepSupplierFact.Observation.SUCCESS : SingleStepSupplierFact.Observation.EXISTS_UNKNOWN);
                assertThat(fact.zeroDeliveryConfirmed()).isFalse();
            }
            fields.put("resultMsg", "changed");
            assertThatThrownBy(() -> SzCardCallbackParser.parse(fields, ticket, frozen, LocalDateTime.now())).isInstanceOf(SingleStepCallbackException.class);
            fields.put("sign", SzCardProtocol.signature(fields, "fixture"));
            when(ticket.externalOrderNo()).thenReturn("another");
            assertThatThrownBy(() -> SzCardCallbackParser.parse(fields, ticket, frozen, LocalDateTime.now())).isInstanceOf(SingleStepCallbackException.class);
        }
    }

    @Test void rejectsDuplicateKeysCoercionAndTrailingContent() {
        String json = "{\"euserOrderNo\":\"" + BILL + "\",\"orderNo\":\"ext\",\"orderStatus\":\"success\",\"timestamp\":\"1\",\"sign\":\"" + "0".repeat(32) + "\"}";
        assertThat(read(json)).containsEntry("orderNo", "ext");
        for (String invalid : List.of(json.replace("\"ext\"", "\"ext\",\"orderNo\":\"ext\""), json + "{}", json.replace("\"1\"", "1"))) {
            assertThatThrownBy(() -> read(invalid)).isInstanceOf(SingleStepCallbackException.class);
        }
    }

    private Map<String, String> read(String body) {
        return SzCardCallbackParser.readJson(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
    }
}
