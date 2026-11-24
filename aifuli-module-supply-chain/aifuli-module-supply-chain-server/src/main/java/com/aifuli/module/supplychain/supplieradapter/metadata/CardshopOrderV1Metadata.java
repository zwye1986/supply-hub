package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.CharBuffer;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 卡管首期封闭协议元数据：只下单发资产与查原单，不提供脚本或可配置资金状态映射。
 * 无自动注册注解，由默认关闭的配置显式装配。
 * 设计见 docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#61-元数据和冻结执行参数。
 */
public final class CardshopOrderV1Metadata implements AdapterMetadata {
    public static final String TYPE = "CARDSHOP_ORDER_V1";
    public static final String APP_SECRET = "appSecret";
    public static final String AES_KEY = "aesKey";
    public static final String PROTOCOL_VERSION = "1";
    /** 商品编码（externalSkuCode/协议product_id）字符集与长度单点契约：执行票据装配与供给发布共用。
     * 设计见 docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#61-元数据和冻结执行参数。 */
    public static final String EXTERNAL_SKU_CODE_PATTERN = "[A-Za-z0-9_-]{1,32}";
    public static final Set<String> OUTBOUND_KEYS = Set.of(APP_SECRET, AES_KEY);
    private static final int SCHEMA_VERSION = 1;
    private static final int AES_KEY_ASCII_BYTES = 16;
    private static final String SCHEMA_ROOT = "supply-chain/adapter-schemas/cardshop-order-v1-";

    @Override public String adapterType() { return TYPE; }
    @Override public CredentialBindingMode credentialBindingMode() { return CredentialBindingMode.CREDENTIAL_SET; }
    @Override public Set<String> credentialKeys() { return Set.of(APP_SECRET, AES_KEY); }
    @Override public Set<Capability> capabilities() { return Set.of(Capability.ISSUE_ASSET, Capability.QUERY_ORDER); }
    @Override public String connectorSchemaResource() { return SCHEMA_ROOT + "connector.schema.json"; }
    @Override public String offerSchemaResource() { return SCHEMA_ROOT + "offer.schema.json"; }
    @Override public int connectorSchemaVersion() { return SCHEMA_VERSION; }
    @Override public int offerSchemaVersion() { return SCHEMA_VERSION; }
    @Override public void validateConnectorConfig(int version, JsonNode config) { empty(version, config); }
    @Override public void validateOfferConfig(int version, JsonNode config) { empty(version, config); }
    @Override public void validateExtraConfig(JsonNode config) { empty(SCHEMA_VERSION, config); }
    @Override public void validateConnectorIdentity(String connectorCode, String protocolVersion, JsonNode config) {
        require(PROTOCOL_VERSION.equals(protocolVersion));
    }
    @Override public void validateMerchantAccount(String merchantAccount) {
        require(merchantAccount != null && !merchantAccount.isBlank()
                && merchantAccount.chars().noneMatch(Character::isISOControl));
    }
    @Override public ExecutionProfileDefaults defaultExecutionProfile() {
        return new ExecutionProfileDefaults(CompletionMode.QUERY, CreateIdempotencyMode.DEDUP_ONLY,
                UnknownResultPolicy.QUERY_ORDER, PartialDeliveryMode.FORBIDDEN, ResultMultiplicity.SINGLE, "{}");
    }
    @Override public boolean requiresOrderMappings() { return false; }
    @Override public boolean statusMappingAppendAllowed() { return false; }
    @Override public boolean errorMappingAppendAllowed() { return false; }
    @Override public MappingTemplates mappingTemplates() { return new MappingTemplates(List.of(), List.of()); }
    @Override public void validateMappings(List<StatusMappingDefinitionDO> statuses, List<SupplierErrorCodeMapDO> errors) {
        require(statuses != null && statuses.isEmpty() && errors != null && errors.isEmpty());
    }
    @Override public String mappingDescription() {
        return "卡管首期不允许配置状态或错误映射；完整身份、金额、凭证和订单/资金语义由封闭协议代码校验，不支持退款或重放创建。";
    }

    /** 材料只在既有解析边界检查；使用字符视图避免为管理端验证复制不可擦除的秘密字符串。设计同§6.1。 */
    @Override public void validateCredentialMaterial(Map<String, char[]> material) {
        require(material != null && material.keySet().equals(credentialKeys()));
        char[] appSecret = material.get(APP_SECRET), aesKey = material.get(AES_KEY);
        validateSecretCharacters(appSecret == null ? null : CharBuffer.wrap(appSecret),
                aesKey == null ? null : CharBuffer.wrap(aesKey));
    }

    /**
     * Ticket材料与发布验证共用的秘密格式契约；不trim、不接受私钥占位，不回显错误材料。
     * AES协议要求恰16个ASCII字节，而非16个Unicode字符；设计同§6.1。
     */
    public static void validateSecrets(String appSecret, String aesKey) {
        validateSecretCharacters(appSecret, aesKey);
    }

    private static void validateSecretCharacters(CharSequence appSecret, CharSequence aesKey) {
        require(appSecret != null && appSecret.chars().anyMatch(value -> !Character.isWhitespace(value)));
        require(aesKey != null && aesKey.length() == AES_KEY_ASCII_BYTES
                && aesKey.chars().allMatch(value -> value <= 0x7f));
    }
    private static void empty(int version, JsonNode config) {
        require(version == SCHEMA_VERSION && config != null && config.isObject() && config.isEmpty());
    }
    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("卡管配置不符合封闭契约");
    }
}
