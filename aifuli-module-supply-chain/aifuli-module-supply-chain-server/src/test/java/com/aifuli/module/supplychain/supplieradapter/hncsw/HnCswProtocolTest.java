package com.aifuli.module.supplychain.supplieradapter.hncsw;

import com.aifuli.module.supplychain.border.fulfillment.domain.ResolvedCredentialMaterial;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import static org.assertj.core.api.Assertions.*;

class HnCswProtocolTest {
    @Test void publishedCardshopFixtureSignsOriginalScalarsAndAllExtensions() {
        var fields = object("""
                {"z":"last","state":0,"notify_url":"https://callback.example/回调?x=1&y=中文+值",
                 "sign":"old","empty":"","account":"中文 + 0","space":" ","A":"first","missing":null,"agt_sn":"ORD-001"}
                """);
        try (var material = key()) {
            assertThat(HnCswProtocol.sign(fields, material)).isEqualTo("afeb00f7453e5208dc8e7f72ffadb019");
            fields.put("sign", "afeb00f7453e5208dc8e7f72ffadb019");
            assertThat(HnCswProtocol.verify(fields, material)).isTrue();
            fields.put("extra", false);
            assertThat(HnCswProtocol.verify(fields, material)).isFalse();
        }
    }

    @Test void boundedUtf8ObjectRejectsAmbiguousEnvelopes() {
        assertThat(object(" ".repeat(16382) + "{}")).isEmpty();
        for (String bad : new String[]{" ".repeat(16383) + "{}", "{} {}", "[]", "null", "{\"state\":1,\"state\":2}"})
            assertThatIllegalArgumentException().isThrownBy(() -> object(bad));
        assertThatIllegalArgumentException().isThrownBy(() -> HnCswProtocol.readObject("{}".getBytes(StandardCharsets.UTF_16)));
    }

    @Test void balanceRequiresAgentStateAndPreservesDecimalWithoutAssigningUnits() {
        var active = HnCswProtocol.balance(object("{\"code\":0,\"state\":0,\"balance\":9007199254740993.01}"));
        assertThat(active.enabled()).isTrue();
        assertThat(active.amount()).isEqualByComparingTo("9007199254740993.01");
        assertThat(HnCswProtocol.balance(object("{\"code\":0,\"state\":1,\"balance\":\"0.00\"}")).enabled()).isFalse();
        assertThatIllegalArgumentException().isThrownBy(() -> HnCswProtocol.balance(object("{\"code\":3,\"state\":0,\"balance\":1}")));
    }

    static ResolvedCredentialMaterial key() {
        return ResolvedCredentialMaterial.takeOwnership(Set.of("secretKey"), Map.of("secretKey", "fixture-key-测试".toCharArray()));
    }
    private static ObjectNode object(String json) { return HnCswProtocol.readObject(json.getBytes(StandardCharsets.UTF_8)); }
}
