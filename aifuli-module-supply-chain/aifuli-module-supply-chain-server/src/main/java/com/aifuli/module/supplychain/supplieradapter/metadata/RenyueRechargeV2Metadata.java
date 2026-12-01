package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.aifuli.module.supplychain.border.fulfillment.application.singlestep.RenyueCallbackUrl;

import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.SingleStepCheckpoint.RecoveryContract;
import com.aifuli.module.supplychain.supplieradapter.renyue.RenyueSupplierAdapter;
import com.aifuli.module.supplychain.tradecore.supply.domain.MerchantQuotaPlatform;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 仁跃普通直充的封闭配置声明；仅由启用的生产装配配置注册，供给仍须单独发布。
 * 失败映射不授权零交付、退款或补发；成功仍须协议认证与原单资金编排核实。
 * 设计：docs/superpowers/specs/2026-10-21-renyue-recharge-metadata-preparation-design.md#3-元数据与配置合同。
 */
public final class RenyueRechargeV2Metadata implements AdapterMetadata {
    private static final int SCHEMA_VERSION = 1;
    private static final int FIRST_QUERY_DELAY_SECONDS = 600;
    private static final String SCHEMA_ROOT = "supply-chain/adapter-schemas/renyue-recharge-v2-";
    private static final MappingTemplates MAPPINGS = new MappingTemplates(List.of(
            new MappingTemplates.StatusMappingTemplate("CodeRes=1000", "", "CREATE", "ACCEPTED", false),
            new MappingTemplates.StatusMappingTemplate("RegState=01", "", "QUERY", "ACCEPTED", false),
            new MappingTemplates.StatusMappingTemplate("RegState=02", "", "QUERY", "SUCCEEDED", true),
            new MappingTemplates.StatusMappingTemplate("RegState=03", "", "QUERY", "RESULT_UNKNOWN", false),
            new MappingTemplates.StatusMappingTemplate("RegState=04", "", "QUERY", "RESULT_UNKNOWN", false),
            new MappingTemplates.StatusMappingTemplate("RechargeStatus=2", "", "CALLBACK", "SUCCEEDED", true),
            new MappingTemplates.StatusMappingTemplate("RechargeStatus=3", "", "CALLBACK", "RESULT_UNKNOWN", false)), List.of());

    @Override public String adapterType() { return RenyueSupplierAdapter.TYPE; }
    @Override public Set<Capability> capabilities() { return Set.of(Capability.CREATE_RECHARGE, Capability.QUERY_ORDER, Capability.RECEIVE_CALLBACK); }
    @Override public CredentialBindingMode credentialBindingMode() { return CredentialBindingMode.CREDENTIAL_SET; }
    @Override public Set<String> credentialKeys() { return Set.of("merchantKey", "privateKey"); }
    @Override public ExecutionProfileDefaults defaultExecutionProfile() {
        return new ExecutionProfileDefaults(CompletionMode.QUERY_OR_CALLBACK, CreateIdempotencyMode.NONE,
                UnknownResultPolicy.QUERY_ORDER, PartialDeliveryMode.FORBIDDEN, ResultMultiplicity.SINGLE, "{}");
    }
    @Override public RecoveryContract singleStepRecoveryContract() { return RecoveryContract.initial(FIRST_QUERY_DELAY_SECONDS); }
    @Override public MerchantQuotaPlatform merchantQuotaPlatform() { return MerchantQuotaPlatform.RENYUE; }
    @Override public String connectorSchemaResource() { return SCHEMA_ROOT + "connector.schema.json"; }
    @Override public String offerSchemaResource() { return SCHEMA_ROOT + "offer.schema.json"; }
    @Override public String extraConfigSchemaResource() { return SCHEMA_ROOT + "extra.schema.json"; }
    @Override public int connectorSchemaVersion() { return SCHEMA_VERSION; }
    @Override public int offerSchemaVersion() { return SCHEMA_VERSION; }
    @Override public void validateConnectorConfig(int version, JsonNode config) { require(version == SCHEMA_VERSION); empty(config); }
    @Override public void validateOfferConfig(int version, JsonNode config) { require(version == SCHEMA_VERSION); empty(config); }
    @Override public void validateExtraConfig(JsonNode config) { empty(config); }
    @Override public void validateCallbackPath(Long connectorVersionId, String callbackPath) {
        RenyueCallbackUrl.resolvePath(callbackPath, connectorVersionId);
    }
    @Override public MappingTemplates mappingTemplates() { return MAPPINGS; }
    @Override public boolean statusMappingAppendAllowed() { return false; }
    @Override public boolean errorMappingAppendAllowed() { return false; }
    @Override public String mappingDescription() {
        return "仁跃仅支持手机号单份直充：七行封闭状态模板，错误映射表必须为空，不允许逐条追加。"
                + "失败不等于可退款；认证和原单资格由履约流程核实，不得配置补发或切供。";
    }

    /**
     * 验证、发布和运行时均核七个协议元组；不把DAO状态/审计字段混为协议以免拒绝可恢复退役原单。
     * 设计：docs/superpowers/specs/2026-10-21-renyue-recharge-metadata-preparation-design.md#42-模板校验与生命周期。
     */
    @Override public void validateMappings(List<StatusMappingDefinitionDO> statuses, List<SupplierErrorCodeMapDO> errors) {
        var remaining = new HashSet<>(MAPPINGS.statusMappings());
        require(statuses != null && statuses.size() == remaining.size() && errors != null && errors.isEmpty());
        for (var row : statuses) {
            require(row != null && row.getTerminalFlag() != null && (row.getTerminalFlag() == 0 || row.getTerminalFlag() == 1));
            require(remaining.remove(new MappingTemplates.StatusMappingTemplate(row.getExternalStatus(), row.getExternalSubStatus(),
                    row.getBusinessPhase(), row.getFactType(), row.getTerminalFlag() == 1)));
        }
        require(remaining.isEmpty());
    }
    private static void empty(JsonNode config) { require(config != null && config.isObject() && config.isEmpty()); }
    private static void require(boolean valid) { if (!valid) throw new IllegalArgumentException("仁跃配置不符合封闭直充契约"); }
}
