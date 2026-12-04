package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.*;

class HnCswMetadataTest {
    @Test void metadataDeclaresOnlySingleRechargeAndVersionedLookup() {
        var metadata = new HnCswRechargeV1Metadata();
        assertThat(metadata.adapterType()).isEqualTo("HN_CSW_RECHARGE_V1");
        assertThat(metadata.capabilities()).containsExactlyInAnyOrder(Capability.CREATE_RECHARGE, Capability.QUERY_ORDER, Capability.RECEIVE_CALLBACK);
        assertThat(metadata.credentialBindingMode()).isEqualTo(CredentialBindingMode.SINGLE_SLOT);
        assertThat(metadata.credentialKeys()).containsExactly("secretKey");
        assertThat(metadata.merchantQuotaPlatform().name()).isEqualTo("HN_CSW");
        assertThat(metadata.singleStepRecoveryContract().policyCode()).isEqualTo("HN_CSW_LOOKUP_ONLY_V1");
        assertThat(metadata.defaultExecutionProfile()).isEqualTo(new ExecutionProfileDefaults(CompletionMode.QUERY_OR_CALLBACK,
                CreateIdempotencyMode.NONE, UnknownResultPolicy.QUERY_ORDER, PartialDeliveryMode.FORBIDDEN, ResultMultiplicity.SINGLE, "{}"));
        assertThatThrownBy(() -> metadata.validateMerchantAccount(" ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void mappingsCannotPromoteUnconfirmedResponsesOrGrantRefunds() {
        var meta = new HnCswRechargeV1Metadata();
        assertThat(meta.statusMappingAppendAllowed()).isFalse();
        assertThat(meta.errorMappingAppendAllowed()).isFalse();
        var rows = meta.mappingTemplates().statusMappings().stream().map(m -> StatusMappingDefinitionDO.builder()
                .externalStatus(m.externalStatus()).externalSubStatus(m.externalSubStatus()).businessPhase(m.businessPhase())
                .factType(m.factType()).terminalFlag((short) (m.terminal() ? 1 : 0)).build()).toList();
        meta.validateMappings(rows, List.of());
        assertThat(rows).filteredOn(r -> r.getTerminalFlag() == 1).singleElement().satisfies(r -> {
            assertThat(r.getBusinessPhase()).isEqualTo("CALLBACK");
            assertThat(r.getExternalStatus()).isEqualTo("state=1");
        });
        assertThatThrownBy(() -> meta.validateMappings(rows, List.of(SupplierErrorCodeMapDO.builder().actionType("REJECT").build())))
                .isInstanceOf(IllegalArgumentException.class);
        var notFound = rows.stream().filter(r -> r.getExternalStatus().equals("code=11") && r.getBusinessPhase().equals("QUERY")).findFirst().orElseThrow();
        assertThat(notFound.getFactType()).isEqualTo("RESULT_UNKNOWN");
        notFound.setFactType("REJECTED");
        assertThatThrownBy(() -> meta.validateMappings(rows, List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void threePublishedSchemasOnlyAllowEmptyObjects() {
        var json = new ObjectMapper();
        var validator = new ClosedJsonSchemaValidator(json);
        for (String part : List.of("connector", "offer", "extra")) {
            String resource = "supply-chain/adapter-schemas/hn-csw-recharge-v1-" + part + ".schema.json";
            validator.validate(resource, json.createObjectNode());
            assertThatThrownBy(() -> validator.validate(resource, json.createObjectNode().put("refundCode", 11)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
