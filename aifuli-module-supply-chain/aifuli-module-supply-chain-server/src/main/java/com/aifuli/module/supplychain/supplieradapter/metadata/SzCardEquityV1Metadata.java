package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.SingleStepCheckpoint.RecoveryContract;
import com.aifuli.module.supplychain.supplieradapter.szcard.SzCardSupplierAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 深圳年年卡单份手机号权益直充配置。设计见 docs/superpowers/specs/2026-10-15-renyue-qnm-szcard-detailed-design.md §5.3。 */
@Component
public final class SzCardEquityV1Metadata implements AdapterMetadata {
    public static final String TYPE = SzCardSupplierAdapter.TYPE;
    private static final int VERSION = 1;
    private static final int FIRST_QUERY_DELAY_SECONDS = 180;
    private static final String EMPTY_SCHEMA = "supply-chain/adapter-schemas/sz-card-equity-v1.schema.json";
    private static final MappingTemplates MAPPINGS = new MappingTemplates(List.of(
            new MappingTemplates.StatusMappingTemplate("retCode=0", "", "CREATE", "ACCEPTED", false),
            new MappingTemplates.StatusMappingTemplate("retCode=2", "", "CREATE", "RESULT_UNKNOWN", false),
            new MappingTemplates.StatusMappingTemplate("retCode=3", "", "QUERY", "RESULT_UNKNOWN", false),
            new MappingTemplates.StatusMappingTemplate("orderStatus=processing", "", "QUERY", "ACCEPTED", false),
            new MappingTemplates.StatusMappingTemplate("orderStatus=success", "", "QUERY", "SUCCEEDED", true),
            new MappingTemplates.StatusMappingTemplate("orderStatus=fail", "", "QUERY", "RESULT_UNKNOWN", false),
            new MappingTemplates.StatusMappingTemplate("orderStatus=success", "", "CALLBACK", "SUCCEEDED", true),
            new MappingTemplates.StatusMappingTemplate("orderStatus=fail", "", "CALLBACK", "RESULT_UNKNOWN", false)), List.of());

    @Override public String adapterType() { return TYPE; }
    @Override public Set<String> credentialKeys() { return Set.of(SzCardSupplierAdapter.MD5_KEY); }
    @Override public Set<Capability> capabilities() { return Set.of(Capability.CREATE_RECHARGE, Capability.QUERY_ORDER, Capability.RECEIVE_CALLBACK); }
    @Override public ExecutionProfileDefaults defaultExecutionProfile() {
        return new ExecutionProfileDefaults(CompletionMode.QUERY_OR_CALLBACK, CreateIdempotencyMode.NONE,
                UnknownResultPolicy.QUERY_ORDER, PartialDeliveryMode.FORBIDDEN, ResultMultiplicity.SINGLE, "{}");
    }
    @Override public RecoveryContract singleStepRecoveryContract() { return RecoveryContract.initial(FIRST_QUERY_DELAY_SECONDS); }
    @Override public String connectorSchemaResource() { return EMPTY_SCHEMA; }
    @Override public String offerSchemaResource() { return EMPTY_SCHEMA; }
    @Override public int connectorSchemaVersion() { return VERSION; }
    @Override public int offerSchemaVersion() { return VERSION; }
    @Override public void validateConnectorConfig(int version, JsonNode config) { require(version == VERSION); validateExtraConfig(config); }
    @Override public void validateOfferConfig(int version, JsonNode config) { require(version == VERSION); validateExtraConfig(config); }
    @Override public void validateExtraConfig(JsonNode config) { require(config != null && config.isObject() && config.isEmpty()); }
    @Override public MappingTemplates mappingTemplates() { return MAPPINGS; }
    @Override public boolean statusMappingAppendAllowed() { return false; }
    @Override public boolean errorMappingAppendAllowed() { return false; }
    @Override public String mappingDescription() { return "单份手机号直充。下单成功仅代表受理；终态须经原单核实。"; }
    @Override public void validateMappings(List<StatusMappingDefinitionDO> statuses, List<SupplierErrorCodeMapDO> errors) {
        var remaining = new HashSet<>(MAPPINGS.statusMappings());
        require(statuses != null && statuses.size() == remaining.size() && errors != null && errors.isEmpty());
        for (var row : statuses) {
            require(row != null && row.getTerminalFlag() != null && (row.getTerminalFlag() == 0 || row.getTerminalFlag() == 1));
            require(remaining.remove(new MappingTemplates.StatusMappingTemplate(row.getExternalStatus(), row.getExternalSubStatus(),
                    row.getBusinessPhase(), row.getFactType(), row.getTerminalFlag() == 1)));
        }
    }
    private static void require(boolean valid) { if (!valid) throw new IllegalArgumentException("年年卡配置不符合直充契约"); }
}
