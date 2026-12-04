package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.SingleStepCheckpoint;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 湖南直充的封闭发布合同。只有认证且绑定原单的成功通知可报告终态；未确认的查询或失败不授权动账。
 * 设计：docs/superpowers/specs/2026-12-01-hn-csw-direct-recharge-design.md#2-独立商户连接器和原单。
 */
public final class HnCswRechargeV1Metadata implements AdapterMetadata {
    public static final String TYPE = SingleStepCheckpoint.HN_CSW_ADAPTER_TYPE;
    private static final int VERSION = 1;
    private static final String SCHEMA_ROOT = "supply-chain/adapter-schemas/hn-csw-recharge-v1-";
    private static final ExecutionProfileDefaults PROFILE = new ExecutionProfileDefaults(CompletionMode.QUERY_OR_CALLBACK,
            CreateIdempotencyMode.NONE, UnknownResultPolicy.QUERY_ORDER, PartialDeliveryMode.FORBIDDEN, ResultMultiplicity.SINGLE, "{}");
    private static final MappingTemplates MAPPINGS;
    static {
        var rows = new ArrayList<MappingTemplates.StatusMappingTemplate>();
        rows.add(row("code=0", "CREATE", "ACCEPTED", false));
        for (int code : List.of(5, 6, 7, 8, 9, 10, 12, 13, 14, 15)) {
            rows.add(row("code=" + code, "CREATE", "REJECTED", false));
        }
        rows.add(row("code=4", "CREATE", "RESULT_UNKNOWN", false));
        rows.add(row("code=1", "QUERY", "RESULT_UNKNOWN", false));
        rows.add(row("code=2", "QUERY", "RESULT_UNKNOWN", false));
        rows.add(row("code=3", "QUERY", "ACCEPTED", false));
        rows.add(row("code=11", "QUERY", "RESULT_UNKNOWN", false));
        rows.add(row("state=1", "CALLBACK", "SUCCEEDED", true));
        rows.add(row("state=2", "CALLBACK", "RESULT_UNKNOWN", false));
        MAPPINGS = new MappingTemplates(List.copyOf(rows), List.of());
    }

    @Override public String adapterType() { return TYPE; }
    @Override public Set<Capability> capabilities() { return Set.of(Capability.CREATE_RECHARGE, Capability.QUERY_ORDER, Capability.RECEIVE_CALLBACK); }
    @Override public Set<String> credentialKeys() { return Set.of("secretKey"); }
    @Override public ExecutionProfileDefaults defaultExecutionProfile() { return PROFILE; }
    @Override public SingleStepCheckpoint.RecoveryContract singleStepRecoveryContract() { return SingleStepCheckpoint.RecoveryContract.hnCsw(); }
    @Override public String connectorSchemaResource() { return SCHEMA_ROOT + "connector.schema.json"; }
    @Override public String offerSchemaResource() { return SCHEMA_ROOT + "offer.schema.json"; }
    @Override public String extraConfigSchemaResource() { return SCHEMA_ROOT + "extra.schema.json"; }
    @Override public int connectorSchemaVersion() { return VERSION; }
    @Override public int offerSchemaVersion() { return VERSION; }
    @Override public void validateConnectorConfig(int version, JsonNode config) { require(version == VERSION); validateExtraConfig(config); }
    @Override public void validateOfferConfig(int version, JsonNode config) { require(version == VERSION); validateExtraConfig(config); }
    @Override public void validateExtraConfig(JsonNode config) { require(config != null && config.isObject() && config.isEmpty()); }
    @Override public void validateMerchantAccount(String account) { require(account != null && !account.isBlank()); }
    @Override public MappingTemplates mappingTemplates() { return MAPPINGS; }
    @Override public boolean statusMappingAppendAllowed() { return false; }
    @Override public boolean errorMappingAppendAllowed() { return false; }
    @Override public String mappingDescription() { return "湖南单份手机号直充：按创建、查单、通知区分封闭状态；查无不关单，失败码不授权退款或重投。"; }

    /** 不把审计字段或草稿/退役状态混入协议元组；各入口另核生命周期。 */
    @Override public void validateMappings(List<StatusMappingDefinitionDO> statuses, List<SupplierErrorCodeMapDO> errors) {
        var remaining = new HashSet<>(MAPPINGS.statusMappings());
        require(statuses != null && statuses.size() == remaining.size() && errors != null && errors.isEmpty());
        for (var status : statuses) {
            require(status != null && status.getTerminalFlag() != null && (status.getTerminalFlag() == 0 || status.getTerminalFlag() == 1));
            require(remaining.remove(new MappingTemplates.StatusMappingTemplate(status.getExternalStatus(), status.getExternalSubStatus(),
                    status.getBusinessPhase(), status.getFactType(), status.getTerminalFlag() == 1)));
        }
    }

    private static MappingTemplates.StatusMappingTemplate row(String code, String phase, String fact, boolean terminal) {
        return new MappingTemplates.StatusMappingTemplate(code, "", phase, fact, terminal);
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("湖南直充配置不符合封闭契约");
    }
}
