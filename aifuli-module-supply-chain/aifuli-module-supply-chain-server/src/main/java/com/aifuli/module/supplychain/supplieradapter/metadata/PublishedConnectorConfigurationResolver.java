package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.ConnectorVersionStatus;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.stream.Collectors;

/** 运行时按冻结版本 ID 解析已发布配置；校验凭据身份与非秘密参数，不解析凭证明文。
 * 设计见 docs/superpowers/specs/2026-10-02-huasheng-fulfillment-adapter-design.md#123-第二切片显式凭据集绑定与运行时配置。 */
@Component
@lombok.extern.slf4j.Slf4j
@RequiredArgsConstructor
public class PublishedConnectorConfigurationResolver {

    private final SupplierConnectorVersionMapper versionMapper;
    private final SupplierConnectorMapper connectorMapper;
    private final SupplierConnectorCapabilityMapper capabilityMapper;
    private final StatusMappingDefinitionMapper statusMappingMapper;
    private final SupplierErrorCodeMapMapper errorCodeMapMapper;
    private final AdapterMetadataRegistry metadataRegistry;
    private final ClosedJsonSchemaValidator schemaValidator;
    private final ObjectMapper objectMapper;
    private final com.aifuli.module.supplychain.tradecore.supply.application.ConnectorCredentialBindingValidator credentialBindingValidator;

    public PublishedConnectorConfiguration resolve(Long connectorVersionId) {
        return resolve(connectorVersionId, false);
    }

    /**
     * 在途恢复与人工核实只读原冻结版本快照：连接器退役不得切断原单查询与资金核对。
     * 接受PUBLISHED与RETIRED，退役置90的映射不再作为完整性门禁；凭据/schema/身份校验不放宽。
     * 首次FULFILL仍须使用{@link #resolve(Long)}，退役连接器不得接收新单。
     * 设计见 docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#62-原单查询和崩溃恢复。
     */
    public PublishedConnectorConfiguration resolveFrozenSnapshot(Long connectorVersionId) {
        return resolve(connectorVersionId, true);
    }

    private PublishedConnectorConfiguration resolve(Long connectorVersionId, boolean allowRetired) {
        log.debug("[resolveConnector][解析运行时配置] connectorVersionId={}, allowRetired={}",connectorVersionId,allowRetired);
        SupplierConnectorVersionDO version = versionMapper.selectById(connectorVersionId);
        boolean retired = version != null && version.getStatus() == ConnectorVersionStatus.RETIRED.getCode();
        if (version == null || (version.getStatus() != ConnectorVersionStatus.PUBLISHED.getCode() && !(allowRetired && retired))) {
            throw new IllegalStateException("Connector version is not published");
        }
        SupplierConnectorDO connector = connectorMapper.selectById(version.getConnectorId());
        if (connector == null) {
            throw new IllegalStateException("Connector identity does not exist");
        }
        AdapterMetadata metadata = metadataRegistry.require(connector.getAdapterType());
        credentialBindingValidator.verify(metadata, connector.getSupplierId(), version, false);
        var extraParameters = credentialBindingValidator.extraParameters(metadata, version.getExtraConfig());
        try {
            var config = objectMapper.readTree(version.getAdapterConfigJson());
            schemaValidator.validate(metadata.connectorSchemaResource(), config);
            metadata.validateConnectorConfig(version.getAdapterConfigSchemaVersion(), config);
            metadata.validateConnectorIdentity(connector.getConnectorCode(), version.getProtocolVersion(), config);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Published connector config is invalid JSON", exception);
        }
        Set<Capability> capabilities = capabilityMapper.selectByConnectorVersionId(version.getId()).stream()
                .filter(row -> row.getEnabled() == 1)
                .map(row -> Capability.valueOf(row.getCapabilityCode()))
                .collect(Collectors.toUnmodifiableSet());
        var statuses = statusMappingMapper.selectByConnectorVersionId(version.getId());
        // 空能力仅对显式声明空能力的采集适配器有效，不能放宽交易协议的执行能力门禁。
        // 设计见 docs/superpowers/specs/2026-09-16-movie-supply-schedule-design.md#84-lx-配置适配器与管理契约2026-11-04。
        // 退役会把状态/错误映射批量置90；只读快照接受该退役终态，其余非启用状态仍拒绝。
        if ((capabilities.isEmpty() && !metadata.capabilities().isEmpty())
                || statuses.stream().anyMatch(mapping -> mapping.getStatus() != 10 && !(retired && mapping.getStatus() == 90))) {
            throw new IllegalStateException("Published connector metadata is incomplete");
        }
        if (!metadata.requiresOrderMappings() || metadata instanceof HuashengOrderV1Metadata) {
            if (!capabilities.equals(metadata.capabilities())) throw new IllegalStateException("适配器能力声明不完整");
        }
        metadata.validateMappings(statuses, errorCodeMapMapper.selectByConnectorVersionId(version.getId()));
        return new PublishedConnectorConfiguration(connector.getConnectorNo(), version.getId(),
                version.getVersionNo(), connector.getAdapterType(), version.getBaseUrl(),
                version.getMerchantAccount(), version.getCredentialSlotId(), version.getCallbackPath(),
                capabilities, version.getCredentialSetId(), metadata.credentialBindingMode(),
                version.getConnectTimeoutMs(), version.getReadTimeoutMs(), extraParameters,
                credentialBindingValidator.frozenItems(version));
    }

    public record PublishedConnectorConfiguration(String connectorNo, Long connectorVersionId,
                                                   int versionNo, String adapterType, String baseUrl,
                                                   String merchantAccount, Long credentialSlotId,
                                                   String callbackPath,
                                                   Set<Capability> capabilities, Long credentialSetId,
                                                   CredentialBindingMode credentialBindingMode, int connectTimeoutMs,
                                                    int readTimeoutMs, java.util.Map<String,String> extraParameters,
                                                    java.util.List<com.aifuli.module.supplychain.border.fulfillment.domain.FrozenCredentialItemIdentity> frozenCredentialItems) {
        /** 保留旧完整配置构造入口，不伪造冻结身份。 */
        public PublishedConnectorConfiguration(String connectorNo, Long connectorVersionId, int versionNo, String adapterType,
                String baseUrl, String merchantAccount, Long credentialSlotId, String callbackPath, Set<Capability> capabilities,
                Long credentialSetId, CredentialBindingMode credentialBindingMode, int connectTimeoutMs, int readTimeoutMs,
                java.util.Map<String,String> extraParameters) {
            this(connectorNo, connectorVersionId, versionNo, adapterType, baseUrl, merchantAccount, credentialSlotId, callbackPath,
                    capabilities, credentialSetId, credentialBindingMode, connectTimeoutMs, readTimeoutMs, extraParameters, java.util.List.of());
        }
        /** 旧单槽构造入口，绝不猜测集 ID。 */
        public PublishedConnectorConfiguration(String connectorNo, Long connectorVersionId, int versionNo,
                String adapterType, String baseUrl, String merchantAccount, Long credentialSlotId,
                String callbackPath, Set<Capability> capabilities) {
            this(connectorNo,connectorVersionId,versionNo,adapterType,baseUrl,merchantAccount,credentialSlotId,
                    callbackPath,capabilities,null,CredentialBindingMode.SINGLE_SLOT,10000,10000,java.util.Map.of());
        }
        public PublishedConnectorConfiguration {
            capabilities = Set.copyOf(capabilities);
            extraParameters = java.util.Map.copyOf(extraParameters);
            frozenCredentialItems = java.util.List.copyOf(frozenCredentialItems);
        }
    }
}
