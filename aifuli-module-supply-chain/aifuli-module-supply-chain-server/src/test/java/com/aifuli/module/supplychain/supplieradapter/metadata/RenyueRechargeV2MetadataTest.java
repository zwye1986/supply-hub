package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.SingleStepCheckpoint.RecoveryContract;
import com.aifuli.module.supplychain.tradecore.supply.domain.MerchantQuotaPlatform;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.function.Consumer;
import static org.assertj.core.api.Assertions.*;

/** 仁跃封闭配置合同；设计：docs/superpowers/specs/2026-10-21-renyue-recharge-metadata-preparation-design.md#3-元数据与配置合同。 */
class RenyueRechargeV2MetadataTest {
    private final RenyueRechargeV2Metadata metadata = new RenyueRechargeV2Metadata();
    private final ObjectMapper json = new ObjectMapper();
    private final ClosedJsonSchemaValidator schema = new ClosedJsonSchemaValidator(json);

    @Test void onlyMobileRechargeCapabilitiesAndFrozenProfileAreDeclared() {
        assertThat(metadata.adapterType()).isEqualTo("RENYUE_RECHARGE_V2");
        assertThat(metadata.capabilities()).isEqualTo(Set.of(Capability.CREATE_RECHARGE, Capability.QUERY_ORDER, Capability.RECEIVE_CALLBACK));
        assertThat(metadata.credentialBindingMode()).isEqualTo(CredentialBindingMode.CREDENTIAL_SET);
        assertThat(metadata.credentialKeys()).isEqualTo(Set.of("merchantKey", "privateKey"));
        assertThat(metadata.defaultExecutionProfile()).isEqualTo(new ExecutionProfileDefaults(CompletionMode.QUERY_OR_CALLBACK,
                CreateIdempotencyMode.NONE, UnknownResultPolicy.QUERY_ORDER, PartialDeliveryMode.FORBIDDEN, ResultMultiplicity.SINGLE, "{}"));
        assertThat(metadata.fulfillmentSteps()).isEmpty();
        assertThat(metadata.singleStepRecoveryContract()).isEqualTo(RecoveryContract.initial(600));
        assertThat(metadata.merchantQuotaPlatform()).isEqualTo(MerchantQuotaPlatform.RENYUE);
    }

    @Test void threeRealSchemasAndExplicitChecksAcceptOnlyEmptyObjects() throws Exception {
        assertThat(metadata.connectorSchemaVersion()).isEqualTo(1);
        assertThat(metadata.offerSchemaVersion()).isEqualTo(1);
        assertThat(List.of(metadata.connectorSchemaResource(), metadata.offerSchemaResource(), metadata.extraConfigSchemaResource()))
                .containsExactly("supply-chain/adapter-schemas/renyue-recharge-v2-connector.schema.json",
                        "supply-chain/adapter-schemas/renyue-recharge-v2-offer.schema.json", "supply-chain/adapter-schemas/renyue-recharge-v2-extra.schema.json");
        for (String resource : List.of(metadata.connectorSchemaResource(), metadata.offerSchemaResource(), metadata.extraConfigSchemaResource())) {
            schema.validate(resource, json.readTree("{}"));
            for (String invalid : List.of("[]", "null", "\"{}\"", "{\"ExpandParams\":{}}", "{\"merchantKey\":\"not-a-secret\"}", "{\"CallbackUrl\":\"override\"}")) {
                var node = json.readTree(invalid);
                assertThatThrownBy(() -> schema.validate(resource, node)).isInstanceOf(IllegalArgumentException.class);
            }
        }
        metadata.validateConnectorConfig(1, json.readTree("{}")); metadata.validateOfferConfig(1, json.readTree("{}")); metadata.validateExtraConfig(json.readTree("{}"));
        for (int version : List.of(0, 2, -1)) {
            assertThatThrownBy(() -> metadata.validateConnectorConfig(version, json.readTree("{}"))).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> metadata.validateOfferConfig(version, json.readTree("{}"))).isInstanceOf(IllegalArgumentException.class);
        }
        for (String invalid : List.of("null", "[]", "1", "{\"SignSecret\":\"x\"}", "{\"MobileNo\":\"x\"}", "{\"TimeStamp\":1}", "{\"unknown\":true}")) {
            var node = json.readTree(invalid);
            assertThatThrownBy(() -> metadata.validateConnectorConfig(1, node)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> metadata.validateOfferConfig(1, node)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> metadata.validateExtraConfig(node)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> metadata.validateExtraConfig(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.validateConnectorConfig(1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.validateOfferConfig(1, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void sevenMappingsAreFixedAndFailureNeverBecomesRefundAuthorization() {
        assertThat(metadata.mappingTemplates().statusMappings()).containsExactly(
                expected("CodeRes=1000", "CREATE", "ACCEPTED", false),
                expected("RegState=01", "QUERY", "ACCEPTED", false),
                expected("RegState=02", "QUERY", "SUCCEEDED", true),
                expected("RegState=03", "QUERY", "RESULT_UNKNOWN", false),
                expected("RegState=04", "QUERY", "RESULT_UNKNOWN", false),
                expected("RechargeStatus=2", "CALLBACK", "SUCCEEDED", true),
                expected("RechargeStatus=3", "CALLBACK", "RESULT_UNKNOWN", false));
        assertThat(metadata.mappingTemplates().errorCodeMappings()).isEmpty();
        assertThat(metadata.statusMappingAppendAllowed()).isFalse(); assertThat(metadata.errorMappingAppendAllowed()).isFalse();
        assertThat(metadata.mappingDescription()).contains("直充", "七行", "错误", "退款", "切供");
    }

    @Test void mappingValidationIgnoresRowOrderAndAuditButRejectsEveryProtocolDrift() {
        var rows = rows(); Collections.reverse(rows);
        rows.forEach(row -> { row.setId(123L); row.setPriority(99); row.setStatus((short) 90); });
        metadata.validateMappings(rows, List.of());
        List<Consumer<StatusMappingDefinitionDO>> mutations = List.of(row -> row.setExternalStatus("CodeRes=1018"),
                row -> row.setExternalSubStatus("unexpected"), row -> row.setBusinessPhase("INVALID"),
                row -> row.setFactType("REJECTED"), row -> row.setTerminalFlag((short) (row.getTerminalFlag() == 0 ? 1 : 0)),
                row -> row.setTerminalFlag(null), row -> row.setTerminalFlag((short) 2));
        for (int index = 0; index < rows.size(); index++) {
            for (var mutate : mutations) {
                var changed = rows(); mutate.accept(changed.get(index));
                assertThatThrownBy(() -> metadata.validateMappings(changed, List.of())).isInstanceOf(IllegalArgumentException.class);
            }
        }
        var duplicated = rows(); duplicated.set(1, duplicated.getFirst());
        assertThatThrownBy(() -> metadata.validateMappings(duplicated, List.of())).isInstanceOf(IllegalArgumentException.class);
        var nullRow = rows(); nullRow.set(0, null);
        assertThatThrownBy(() -> metadata.validateMappings(nullRow, List.of())).isInstanceOf(IllegalArgumentException.class);
        var more = rows(); more.add(more.getFirst());
        assertThatThrownBy(() -> metadata.validateMappings(more, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.validateMappings(rows().subList(0, 6), List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.validateMappings(null, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.validateMappings(rows(), null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.validateMappings(rows(), List.of(SupplierErrorCodeMapDO.builder().externalErrorCode("1018").build())))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static MappingTemplates.StatusMappingTemplate expected(String external, String phase, String fact, boolean terminal) {
        return new MappingTemplates.StatusMappingTemplate(external, "", phase, fact, terminal);
    }
    private static List<StatusMappingDefinitionDO> rows() {
        // 人工固定协议期望，不能调用被测模板生成自己的校验输入。
        var rows = new ArrayList<StatusMappingDefinitionDO>();
        rows.add(row("CodeRes=1000", "CREATE", "ACCEPTED", false)); rows.add(row("RegState=01", "QUERY", "ACCEPTED", false));
        rows.add(row("RegState=02", "QUERY", "SUCCEEDED", true)); rows.add(row("RegState=03", "QUERY", "RESULT_UNKNOWN", false));
        rows.add(row("RegState=04", "QUERY", "RESULT_UNKNOWN", false)); rows.add(row("RechargeStatus=2", "CALLBACK", "SUCCEEDED", true));
        rows.add(row("RechargeStatus=3", "CALLBACK", "RESULT_UNKNOWN", false)); return rows;
    }
    private static StatusMappingDefinitionDO row(String external, String phase, String fact, boolean terminal) {
        return StatusMappingDefinitionDO.builder().externalStatus(external).externalSubStatus("").businessPhase(phase).factType(fact).terminalFlag((short) (terminal ? 1 : 0)).build();
    }
}
