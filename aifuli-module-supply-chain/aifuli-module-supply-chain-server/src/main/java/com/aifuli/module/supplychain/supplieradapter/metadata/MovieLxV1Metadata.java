package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.aifuli.module.supplychain.api.movie.MovieSupplierChannel;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * 影乐星 LX 只读供给采集账号的配置适配器，由供应链管理配置、独立电影进程执行协议。
 *
 * <p>凭据只接受加密集中的唯一 appSecret；账号 JSON 与电影配置读取契约一致。
 * 当前没有通用订单履约能力，不能把采集成功配置成订单成功，也不能生成商品履约画像。
 * 设计见 docs/superpowers/specs/2026-09-16-movie-supply-schedule-design.md#84-lx-配置适配器与管理契约2026-11-04。</p>
 */
@Component
public final class MovieLxV1Metadata implements AdapterMetadata {

    /** 类型复用电影公开契约，避免管理端登记与配置 RPC 筛选发生漂移。 */
    public static final String TYPE = MovieSupplierChannel.LX.adapterType();
    /** LX 签名所需的唯一秘密项，不得写入非秘密账号 JSON。 */
    public static final String APP_SECRET = "appSecret";
    /** 与电影读取服务一致，必须使用平台信封加密提供方。 */
    private static final String CREDENTIAL_PROVIDER = "ENVELOPE";
    /** 当前连接器和占位履约 Schema 均为第一版。 */
    private static final int SCHEMA_VERSION = 1;
    /** 当前电影账号读取支持的协议版本，大小写必须一致。 */
    private static final String PROTOCOL_VERSION = "v1";
    /** 账号应用标识的最大字符数，与电影配置读取约束一致。 */
    private static final int MAX_APP_ID_LENGTH = 128;
    /** 采集请求最小间隔的最大值，单位毫秒。 */
    private static final int MAX_REQUEST_INTERVAL_MS = 60_000;
    /** 配置字段封闭集合；不接受密钥及其它渠道的参数。 */
    private static final Set<String> CONNECTOR_FIELDS = Set.of(
            "channel", "accountRef", "appId", "minRequestIntervalMs");
    /** 独立资源前缀，extra 配置不能复用含必填账号字段的连接器 Schema。 */
    private static final String SCHEMA_ROOT = "supply-chain/adapter-schemas/movie-lx-v1-";

    @Override
    public String adapterType() { return TYPE; }

    @Override
    public CredentialBindingMode credentialBindingMode() { return CredentialBindingMode.CREDENTIAL_SET; }

    @Override
    public Set<String> credentialKeys() { return Set.of(APP_SECRET); }

    /** 所有已定义 Capability 均属于交易能力，不能用 QUERY_ORDER 冒充排期查询。 */
    @Override
    public Set<Capability> capabilities() { return Set.of(); }

    @Override
    public String connectorSchemaResource() { return SCHEMA_ROOT + "connector.schema.json"; }

    @Override
    public String offerSchemaResource() { return SCHEMA_ROOT + "offer.schema.json"; }

    @Override
    public String extraConfigSchemaResource() { return SCHEMA_ROOT + "extra.schema.json"; }

    @Override
    public int connectorSchemaVersion() { return SCHEMA_VERSION; }

    @Override
    public int offerSchemaVersion() { return SCHEMA_VERSION; }

    /**
     * 校验封闭字段、类型及受限 Schema 无法表达的范围，禁止宽松数值转换。
     * 账号引用与连接器编码、协议版本的对应由 validateConnectorIdentity 单独核验。
     */
    @Override
    public void validateConnectorConfig(int schemaVersion, JsonNode config) {
        require(schemaVersion == SCHEMA_VERSION, "LX 连接器 Schema 版本不受支持");
        require(config != null && config.isObject(), "LX 连接器配置必须为 JSON 对象");
        config.fieldNames().forEachRemaining(field ->
                require(CONNECTOR_FIELDS.contains(field), "LX 连接器配置包含未知字段"));
        require(config.size() == CONNECTOR_FIELDS.size(), "LX 连接器配置缺少必填字段");
        require(config.path("channel").isTextual()
                && MovieSupplierChannel.LX.name().equals(config.path("channel").textValue()), "LX 渠道必须为 LX");
        // 账号引用用于快照隔离，只接受既有电影读取服务允许的稳定编码。
        JsonNode accountRef = config.path("accountRef");
        require(accountRef.isTextual() && accountRef.textValue().matches("[A-Za-z0-9_-]{1,64}"),
                "LX accountRef 格式不符合电影账号契约");
        JsonNode appId = config.path("appId");
        require(appId.isTextual() && !appId.textValue().isBlank()
                && appId.textValue().length() <= MAX_APP_ID_LENGTH
                && appId.textValue().chars().noneMatch(Character::isISOControl), "LX appId 格式不符合电影账号契约");
        JsonNode interval = config.path("minRequestIntervalMs");
        require(interval.isIntegralNumber() && interval.canConvertToInt()
                && interval.intValue() >= 0 && interval.intValue() <= MAX_REQUEST_INTERVAL_MS,
                "LX minRequestIntervalMs 必须为 0 至 60000 的整数");
    }

    /** 采集快照按连接器编码隔离账号，不能发布一份读取时才暴露身份冲突的配置。 */
    @Override
    public void validateConnectorIdentity(String connectorCode, String protocolVersion, JsonNode config) {
        require(config != null && config.path("accountRef").isTextual()
                && config.path("accountRef").textValue().equals(connectorCode), "LX accountRef 必须与连接器编码一致");
        require(PROTOCOL_VERSION.equals(protocolVersion), "LX 协议版本必须为 v1");
    }

    /** 额外参数保留空对象，避免同一个账号参数同时存在于两个配置位置。 */
    @Override
    public void validateExtraConfig(JsonNode config) {
        require(config != null && config.isObject() && config.isEmpty(), "LX 额外配置必须为空 JSON 对象");
    }

    /** 只读采集没有商品履约协议；显式拒绝，不能默认套用发码或充值画像。 */
    @Override
    public void validateOfferConfig(int schemaVersion, JsonNode config) {
        throw new IllegalArgumentException("LX 当前仅支持电影供给采集，不支持通用商品履约配置");
    }

    @Override
    public ExecutionProfileDefaults defaultExecutionProfile() {
        throw new IllegalArgumentException("LX 当前仅支持电影供给采集，没有通用订单执行画像");
    }

    @Override
    public boolean requiresOrderMappings() { return false; }

    @Override
    public boolean statusMappingAppendAllowed() { return false; }

    @Override
    public boolean errorMappingAppendAllowed() { return false; }

    @Override
    public MappingTemplates mappingTemplates() { return new MappingTemplates(List.of(), List.of()); }

    @Override
    public String mappingDescription() {
        return "影乐星 LX 当前仅支持城市、影院、影片和排期采集，状态映射与错误映射必须为空；"
                + "不支持追加订单映射，采集响应不代表锁座、出票或订单资金结果。";
    }

    /** 校验、发布及运行时均拒绝伪造的订单映射，保持只读采集边界。 */
    @Override
    public void validateMappings(List<StatusMappingDefinitionDO> statuses, List<SupplierErrorCodeMapDO> errors) {
        require(statuses != null && statuses.isEmpty() && errors != null && errors.isEmpty(),
                "LX 只读采集不允许配置订单状态或错误映射");
    }

    /** 在通用绑定和重校验阶段提前拒绝电影读取路径不会接受的秘密项身份。 */
    @Override
    public void validateCredentialItem(String itemKey, String providerType, Integer activeSecretVersion) {
        require(APP_SECRET.equals(itemKey) && CREDENTIAL_PROVIDER.equals(providerType)
                && activeSecretVersion != null && activeSecretVersion > 0,
                "LX 凭据必须为 ENVELOPE appSecret 且秘密版本为正整数");
    }

    /** 配置错误只描述约束，不将账号配置或秘密材料拼入异常消息。 */
    private static void require(boolean valid, String message) {
        if (!valid) {
            throw new IllegalArgumentException(message);
        }
    }
}
