package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.assertj.core.api.Assertions.*;

/** 卡管封闭元数据契约，设计见 docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#61-元数据和冻结执行参数。 */
class CardshopOrderV1MetadataTest {
    private final CardshopOrderV1Metadata metadata = new CardshopOrderV1Metadata();
    private final ObjectMapper json = new ObjectMapper();
    private final ClosedJsonSchemaValidator schema = new ClosedJsonSchemaValidator(json);

    @Test void closedIdentityCapabilitiesAndProfile() {
        assertThat(metadata.adapterType()).isEqualTo("CARDSHOP_ORDER_V1");
        assertThat(metadata.credentialBindingMode()).isEqualTo(CredentialBindingMode.CREDENTIAL_SET);
        assertThat(metadata.credentialKeys()).isEqualTo(Set.of("appSecret", "aesKey"));
        assertThat(metadata.capabilities()).isEqualTo(Set.of(Capability.ISSUE_ASSET, Capability.QUERY_ORDER));
        assertThat(metadata.defaultExecutionProfile()).isEqualTo(new ExecutionProfileDefaults(CompletionMode.QUERY,
                CreateIdempotencyMode.DEDUP_ONLY, UnknownResultPolicy.QUERY_ORDER,
                PartialDeliveryMode.FORBIDDEN, ResultMultiplicity.SINGLE, "{}"));
        metadata.validateConnectorIdentity("any", "1", json.createObjectNode());
        assertThatThrownBy(() -> metadata.validateConnectorIdentity("any", "2", json.createObjectNode()))
                .isInstanceOf(IllegalArgumentException.class);
        metadata.validateMerchantAccount("app-id");
        for (String account : new String[]{null, "", " ", "app\n", "app\u007f"}) {
            assertThatThrownBy(() -> metadata.validateMerchantAccount(account)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test void onlyEmptyV1ConfigurationAndNoMappings() throws Exception {
        metadata.validateConnectorConfig(1, json.readTree("{}"));
        metadata.validateOfferConfig(1, json.readTree("{}"));
        metadata.validateExtraConfig(json.readTree("{}"));
        for (String resource : List.of(metadata.connectorSchemaResource(), metadata.offerSchemaResource(), metadata.extraConfigSchemaResource())) {
            schema.validate(resource, json.readTree("{}"));
            for (String invalid : List.of("null", "[]", "{\"aesKey\":\"secret\"}", "{\"script\":\"code\"}")) {
                assertThatThrownBy(() -> schema.validate(resource, json.readTree(invalid))).isInstanceOf(IllegalArgumentException.class);
            }
        }
        assertThatThrownBy(() -> metadata.validateConnectorConfig(2, json.readTree("{}"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.validateOfferConfig(1, json.readTree("{\"x\":1}"))).isInstanceOf(IllegalArgumentException.class);
        assertThat(metadata.requiresOrderMappings()).isFalse();
        assertThat(metadata.statusMappingAppendAllowed()).isFalse();
        assertThat(metadata.errorMappingAppendAllowed()).isFalse();
        assertThat(metadata.mappingTemplates().statusMappings()).isEmpty();
        assertThat(metadata.mappingTemplates().errorCodeMappings()).isEmpty();
        metadata.validateMappings(List.of(), List.of());
        assertThatThrownBy(() -> metadata.validateMappings(List.of(StatusMappingDefinitionDO.builder().build()), List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.validateMappings(List.of(), List.of(SupplierErrorCodeMapDO.builder().build()))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void secretsRequireAppSecretAndExactlySixteenAsciiBytesWithoutTrimming() {
        CardshopOrderV1Metadata.validateSecrets("secret", "0123456789abcdef");
        metadata.validateCredentialMaterial(Map.of("appSecret", "secret".toCharArray(), "aesKey", "0123456789abcdef".toCharArray()));
        for (String aes : new String[]{null, "", "0123456789abcde", "0123456789abcdefg", "密密密密密密密密密密密密密密密密"}) {
            assertThatThrownBy(() -> CardshopOrderV1Metadata.validateSecrets("secret", aes)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> CardshopOrderV1Metadata.validateSecrets(" ", "0123456789abcdef")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.validateCredentialMaterial(Map.of("appSecret", "secret".toCharArray(),
                "privateKey", "0123456789abcdef".toCharArray()))).isInstanceOf(IllegalArgumentException.class);
    }
}
