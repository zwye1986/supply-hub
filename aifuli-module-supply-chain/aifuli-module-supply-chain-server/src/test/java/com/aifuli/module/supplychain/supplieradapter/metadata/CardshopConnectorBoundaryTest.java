package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.aifuli.module.supplychain.infrastructure.security.*;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.tradecore.supply.application.*;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.supply.domain.ConnectorVersionStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 通过实际公开验证/解析入口检查卡管封闭契约；外部凭据与持久层只作为边界替身。 */
class CardshopConnectorBoundaryTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AdapterMetadataRegistry registry = new AdapterMetadataRegistry(List.of(new CardshopOrderV1Metadata()));
    private final SupplierConnectorMapper connectors = mock(SupplierConnectorMapper.class);
    private final SupplierConnectorVersionMapper versions = mock(SupplierConnectorVersionMapper.class);
    private final StatusMappingDefinitionMapper statuses = mock(StatusMappingDefinitionMapper.class);
    private final SupplierErrorCodeMapMapper errors = mock(SupplierErrorCodeMapMapper.class);
    private final ConnectorCredentialBindingValidator binding = mock(ConnectorCredentialBindingValidator.class);
    private final ConnectorValidationRecordService records = mock(ConnectorValidationRecordService.class);
    private final CredentialSetResolver secrets = mock(CredentialSetResolver.class);
    private final SupplyChainDatabaseClock clock = mock(SupplyChainDatabaseClock.class);
    private final SupplierConnectorVersionDO version = SupplierConnectorVersionDO.builder().id(2L).connectorId(1L)
            .status(ConnectorVersionStatus.DRAFT.getCode()).adapterConfigJson("{}").adapterConfigSchemaVersion(1)
            .version(0L).versionNo(1).configDigest(new byte[]{1})
            .protocolVersion("1").merchantAccount("app-id").credentialSetId(3L)
            .connectTimeoutMs(1000).readTimeoutMs(1000).build();

    private ConnectorValidationService service() {
        when(versions.selectById(2L)).thenReturn(version);
        when(connectors.selectById(1L)).thenReturn(SupplierConnectorDO.builder().id(1L).supplierId(7L)
                .adapterType(CardshopOrderV1Metadata.TYPE).build());
        when(statuses.selectByConnectorVersionId(2L)).thenReturn(List.of());
        when(errors.selectByConnectorVersionId(2L)).thenReturn(List.of());
        when(clock.now()).thenReturn(LocalDateTime.of(2026, 11, 14, 0, 0));
        return new ConnectorValidationService(clock, connectors, versions, mock(CredentialSlotMapper.class), statuses,
                errors, registry, new ClosedJsonSchemaValidator(json), List.of(), mock(SupplierEndpointPolicy.class),
                records, json, binding, List.of(secrets));
    }

    private ConnectorValidationService.ValidateConnectorCommand command(Set<String> capabilities) {
        return new ConnectorValidationService.ValidateConnectorCommand(2L, capabilities, Duration.ofMinutes(5), 9L, "test", "trace");
    }

    private Map<String, char[]> material(String key, String value) {
        return Map.of("appSecret", "secret".toCharArray(), key, value.toCharArray());
    }

    @Test void validationRejectsMalformedAesAndPrivateKeyPlaceholderAndErasesMaterials() {
        var service = service();
        for (var values : List.of(material("aesKey", "short"), material("aesKey", "密".repeat(16)),
                material("privateKey", "0123456789abcdef"), material("aesKey", "0123456789abcdefg"))) {
            when(secrets.resolveSet(3L)).thenReturn(values);
            assertThatThrownBy(() -> service.validate(command(Set.of("ISSUE_ASSET", "QUERY_ORDER"))))
                    .isInstanceOfAny(IllegalArgumentException.class, IllegalStateException.class);
            values.values().forEach(chars -> assertThat(chars).containsOnly('\0'));
        }
        verifyNoInteractions(records);
    }

    @Test void validationAcceptsExactMaterialsAndCapabilitiesButNotMissingOrExtraCapabilities() {
        var service = service();
        when(secrets.resolveSet(3L)).thenAnswer(ignored -> material("aesKey", "0123456789abcdef"));
        service.validate(command(Set.of("ISSUE_ASSET", "QUERY_ORDER")));
        verify(records).record(any());
        for (var capabilities : List.of(Set.of("ISSUE_ASSET"), Set.of("ISSUE_ASSET", "QUERY_ORDER", "RECEIVE_CALLBACK"))) {
            assertThatThrownBy(() -> service.validate(command(capabilities))).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test void runtimeResolverRequiresExactlyTheDeclaredCapabilitiesAndNoMappings() {
        service();
        version.setStatus(ConnectorVersionStatus.PUBLISHED.getCode());
        var caps = mock(SupplierConnectorCapabilityMapper.class);
        when(binding.extraParameters(any(), any())).thenReturn(Map.of());
        when(binding.frozenItems(version)).thenReturn(List.of());
        var resolver = new PublishedConnectorConfigurationResolver(versions, connectors, caps, statuses, errors,
                registry, new ClosedJsonSchemaValidator(json), json, binding, null, null, null);
        when(caps.selectByConnectorVersionId(2L)).thenReturn(capabilities("ISSUE_ASSET", "QUERY_ORDER"));
        assertThat(resolver.resolve(2L).capabilities()).isEqualTo(Set.of(Capability.ISSUE_ASSET, Capability.QUERY_ORDER));
        for (String[] codes : List.of(new String[]{"ISSUE_ASSET"}, new String[]{"ISSUE_ASSET", "QUERY_ORDER", "RECEIVE_CALLBACK"})) {
            when(caps.selectByConnectorVersionId(2L)).thenReturn(capabilities(codes));
            assertThatThrownBy(() -> resolver.resolve(2L)).isInstanceOf(IllegalStateException.class);
        }
        when(caps.selectByConnectorVersionId(2L)).thenReturn(capabilities("ISSUE_ASSET", "QUERY_ORDER"));
        when(statuses.selectByConnectorVersionId(2L)).thenReturn(List.of(StatusMappingDefinitionDO.builder().status((short)10).build()));
        assertThatThrownBy(() -> resolver.resolve(2L)).isInstanceOf(IllegalArgumentException.class);
    }

    private List<SupplierConnectorCapabilityDO> capabilities(String... codes) {
        return Arrays.stream(codes).map(code -> SupplierConnectorCapabilityDO.builder().capabilityCode(code).enabled((short)1).build()).toList();
    }

    /** 退役连接器不得接收新单，但在途恢复/人工核实仍可读原冻结快照；DRAFT两入口均拒绝。设计§6.2第8条。 */
    @Test void retiredVersionIsFrozenReadableForRecoveryButNotForNewOrders() {
        service();
        version.setStatus(ConnectorVersionStatus.RETIRED.getCode());
        var caps = mock(SupplierConnectorCapabilityMapper.class);
        when(binding.extraParameters(any(), any())).thenReturn(Map.of());
        when(binding.frozenItems(version)).thenReturn(List.of());
        var resolver = new PublishedConnectorConfigurationResolver(versions, connectors, caps, statuses, errors,
                registry, new ClosedJsonSchemaValidator(json), json, binding, null, null, null);
        when(caps.selectByConnectorVersionId(2L)).thenReturn(capabilities("ISSUE_ASSET", "QUERY_ORDER"));
        assertThatThrownBy(() -> resolver.resolve(2L)).isInstanceOf(IllegalStateException.class);
        var frozen = resolver.resolveFrozenSnapshot(2L);
        assertThat(frozen.connectorVersionId()).isEqualTo(2L);
        assertThat(frozen.capabilities()).isEqualTo(Set.of(Capability.ISSUE_ASSET, Capability.QUERY_ORDER));
        version.setStatus(ConnectorVersionStatus.DRAFT.getCode());
        assertThatThrownBy(() -> resolver.resolveFrozenSnapshot(2L)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> resolver.resolve(2L)).isInstanceOf(IllegalStateException.class);
    }

    /** 真实凭据绑定校验（非mock）对RETIRED版本不隐含拒绝：verify不读版本状态，退役不触碰凭据集/项。 */
    @Test void retiredVersionPassesRealCredentialBindingVerification() {
        service();
        version.setStatus(ConnectorVersionStatus.RETIRED.getCode());
        version.setCredentialItemSnapshot("[{\"itemId\":12,\"itemKey\":\"aesKey\",\"providerType\":\"GENERIC\",\"activeSecretVersion\":1},"
                + "{\"itemId\":11,\"itemKey\":\"appSecret\",\"providerType\":\"GENERIC\",\"activeSecretVersion\":1}]");
        var sets = mock(CredentialSetMapper.class);
        var items = mock(CredentialItemMapper.class);
        when(sets.selectById(3L)).thenReturn(CredentialSetDO.builder().id(3L).supplierId(7L).status((short) 10).build());
        when(items.selectListBySetId(3L)).thenReturn(List.of(
                CredentialItemDO.builder().id(11L).itemKey("appSecret").providerType("GENERIC").activeSecretVersion(1).status((short) 10).build(),
                CredentialItemDO.builder().id(12L).itemKey("aesKey").providerType("GENERIC").activeSecretVersion(1).status((short) 10).build()));
        var realBinding = new ConnectorCredentialBindingValidator(mock(CredentialSlotMapper.class), sets, items,
                new ClosedJsonSchemaValidator(json), json);
        var caps = mock(SupplierConnectorCapabilityMapper.class);
        when(caps.selectByConnectorVersionId(2L)).thenReturn(capabilities("ISSUE_ASSET", "QUERY_ORDER"));
        var resolver = new PublishedConnectorConfigurationResolver(versions, connectors, caps, statuses, errors,
                registry, new ClosedJsonSchemaValidator(json), json, realBinding, null, null, null);
        var frozen = resolver.resolveFrozenSnapshot(2L);
        assertThat(frozen.connectorVersionId()).isEqualTo(2L);
        assertThat(frozen.frozenCredentialItems()).hasSize(2);
        assertThatThrownBy(() -> resolver.resolve(2L)).isInstanceOf(IllegalStateException.class);
    }
}
