package com.aifuli.module.supplychain.tradecore.supply.application;

import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import com.aifuli.module.supplychain.infrastructure.security.CredentialSetResolver;
import com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.supplieradapter.metadata.*;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductSupplyShelfService;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuPricingMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.supply.domain.ConnectorVersionStatus;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * LX 空能力、空映射的校验、发布和运行时解析回归；Mapper 替代持久化，协议元数据使用真实实现。
 * 事务、锁及 Liquibase 不由本单测证明，真实读取另见 MovieSupplierConfigIntegrationTest。
 * 设计见 docs/superpowers/specs/2026-09-16-movie-supply-schedule-design.md#84-lx-配置适配器与管理契约2026-11-04。
 */
@ExtendWith(MockitoExtension.class)
class MovieLxConnectorLifecycleTest {

    /** 测试固定时间与非秘密账号配置，不依赖运行环境或真实供应商。 */
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 4, 12, 0);
    private static final String CONFIG = """
            {"channel":"LX","accountRef":"lx-default","appId":"test-app","minRequestIntervalMs":1100}
            """;
    private final ObjectMapper json = new ObjectMapper();
    private final MovieLxV1Metadata lx = new MovieLxV1Metadata();
    @Mock private SupplyChainDatabaseClock databaseClock;
    @Mock private SupplierMapper supplierMapper;
    @Mock private SupplierOfferMapper offerMapper;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private SupplierConnectorMapper connectorMapper;
    @Mock private SupplierConnectorVersionMapper versionMapper;
    @Mock private CredentialSlotMapper credentialSlotMapper;
    @Mock private CredentialSetMapper credentialSetMapper;
    @Mock private StatusMappingDefinitionMapper statusMappingMapper;
    @Mock private SupplierErrorCodeMapMapper errorCodeMapMapper;
    @Mock private SupplierConnectorCapabilityMapper capabilityMapper;
    @Mock private SupplierConfigPublishRecordMapper publishRecordMapper;
    @Mock private BusinessNoGenerator businessNoGenerator;
    @Mock private OutboxEventRepository outboxRepository;
    /** 注册表保留真实封闭集，回归不依赖宽松的按类型返回桩。 */
    @Spy private AdapterMetadataRegistry metadataRegistry = new AdapterMetadataRegistry(
            List.of(lx, new QnmGameOrderV1Metadata()));
    @Mock private ConnectorCredentialBindingValidator credentialBindingValidator;
    @Mock private CredentialSetResolver credentialSetResolver;
    @Mock private SupplierEndpointPolicy endpointPolicy;
    @Mock private ConnectorValidationRecordService recordService;
    @Mock private PlatformSkuPricingMapper pricingMapper;
    @Mock private ProductSupplyShelfService shelfService;
    @Mock private SupplierOfferPublicationService offerPublicationService;
    @InjectMocks private ConnectorPublicationService publication;
    /** 校验服务手动装配两类不同凭据解析列表，避免泛型列表的 mock 注入歧义。 */
    private ConnectorValidationService validation;

    @BeforeEach
    void prepareServices() {
        org.mockito.Mockito.lenient().when(pricingMapper.selectProductTypeBySkuId(org.mockito.ArgumentMatchers.any())).thenReturn("EQUITY_PRODUCT");
        // 纯Mockito Mapper不会扫描表元数据，独立运行也必须能构造真实发布Wrapper。
        // 设计见docs/superpowers/specs/2026-09-16-movie-supply-schedule-design.md#pro106-r2独立单测验证2026-11-11已批准。
        var configuration = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        for (Class<?> entity : List.of(StatusMappingDefinitionDO.class,
                SupplierErrorCodeMapDO.class, SupplierConnectorDO.class)) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(configuration, ""), entity);
        }
        validation = new ConnectorValidationService(databaseClock, connectorMapper, versionMapper,
                credentialSlotMapper, statusMappingMapper, errorCodeMapMapper, metadataRegistry,
                new ClosedJsonSchemaValidator(json), List.of(), endpointPolicy, recordService,
                json, credentialBindingValidator, List.of(credentialSetResolver));
        // 构造器注入之外的既有 @Resource 字段显式注入，避免纯测依赖 Spring 全量启动。
        org.springframework.test.util.ReflectionTestUtils.setField(publication, "shelfService", shelfService);
        org.springframework.test.util.ReflectionTestUtils.setField(publication, "pricingMapper", pricingMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(publication, "offerPublicationService", offerPublicationService);
    }

    /** 空映射可以通过 LX 校验，并仍通过现有短事务记录能力与审核结论。 */
    @Test
    void validatesExplicitEmptyCapabilitiesAndErasesResolvedSecret() {
        char[] secret = draftValidation();
        when(databaseClock.now()).thenReturn(NOW);
        validation.validate(validationCommand(Set.of()));
        var recorded = ArgumentCaptor.forClass(ConnectorValidationRecordService.RecordValidationCommand.class);
        verify(recordService).record(recorded.capture());
        assertThat(recorded.getValue().capabilities()).isEmpty();
        assertThat(recorded.getValue().expectedVersion()).isZero();
        assertThat(secret).containsOnly('\0');
    }

    /** 不允许借 LX 配置登记订单查询等尚未实现的能力。 */
    @Test
    void validationRejectsInventedTradingCapability() {
        char[] secret = draftValidation();
        assertThatThrownBy(() -> validation.validate(validationCommand(Set.of(Capability.QUERY_ORDER.name()))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Capability declaration");
        assertThat(secret).containsOnly('\0');
        verifyNoInteractions(recordService);
    }

    /** 即使行本身满足通用事实枚举，LX 也必须拒绝任何订单映射。 */
    @Test
    void validationRejectsSyntheticOrderMappings() {
        draftValidation();
        when(statusMappingMapper.selectByConnectorVersionId(3L)).thenReturn(List.of(
                StatusMappingDefinitionDO.builder().status((short) 0).factType("SUCCEEDED").build()));
        assertThatThrownBy(() -> validation.validate(validationCommand(Set.of())))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不允许配置订单");
        verifyNoInteractions(recordService);
    }

    /** 现有已验证草稿按原发布路径推进状态及记录审计，不要求虚构模板。 */
    @Test
    void publishesValidatedLxWithoutOrderMappings() {
        SupplierConnectorVersionDO version = preparePublication(lx);
        when(versionMapper.updateById(any(SupplierConnectorVersionDO.class))).thenReturn(1);
        when(connectorMapper.update(isNull(), any(Wrapper.class))).thenReturn(1);
        var result = publication.publish(publicationCommand());
        assertThat(result.connectorVersionId()).isEqualTo(3L);
        assertThat(version.getStatus()).isEqualTo(ConnectorVersionStatus.PUBLISHED.getCode());
        var audit = ArgumentCaptor.forClass(SupplierConfigPublishRecordDO.class);
        verify(publishRecordMapper).insert(audit.capture());
        assertThat(audit.getValue().getActionType()).isEqualTo("PUBLISH");
        verify(credentialBindingValidator).verify(lx, 7L, version, true);
        verify(offerPublicationService).requestMaterialization(eq(7L), anyString(), eq(1L));
    }

    /** 发布再次核验映射，不能在验证完成后塞入错误表绕过协议限制。 */
    @Test
    void publicationRejectsAddedErrorMappingBeforeWrites() {
        preparePublication(lx);
        when(errorCodeMapMapper.selectByConnectorVersionId(3L)).thenReturn(List.of(
                SupplierErrorCodeMapDO.builder().status((short) 0).actionType("REJECT").build()));
        assertThatThrownBy(() -> publication.publish(publicationCommand()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不允许配置订单");
        verify(versionMapper, never()).updateById(any(SupplierConnectorVersionDO.class));
        verifyNoInteractions(publishRecordMapper, outboxRepository);
    }

    /** 只读适配器的例外不得使 QNM 空映射也能发布。 */
    @Test
    void tradingAdapterStillRequiresStatusMappingsForPublication() {
        preparePublication(new QnmGameOrderV1Metadata());
        assertThatThrownBy(() -> publication.publish(publicationCommand()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("status mappings");
        verify(versionMapper, never()).updateById(any(SupplierConnectorVersionDO.class));
    }

    /** 通用运行时解析接受显式空能力，但发现能力污染时仍拒绝；电影专用 RPC 不走该解析器。 */
    @Test
    void publishedResolverAcceptsReadOnlyContractAndRejectsUnexpectedCapability() {
        when(versionMapper.selectById(3L)).thenReturn(version(ConnectorVersionStatus.PUBLISHED));
        when(connectorMapper.selectById(3L)).thenReturn(connector(lx));
        var resolver = new PublishedConnectorConfigurationResolver(versionMapper, connectorMapper, capabilityMapper,
                statusMappingMapper, errorCodeMapMapper, metadataRegistry, new ClosedJsonSchemaValidator(json),
                json, credentialBindingValidator, null, null, null);
        assertThat(resolver.resolve(3L).capabilities()).isEmpty();
        when(capabilityMapper.selectByConnectorVersionId(3L)).thenReturn(List.of(
                SupplierConnectorCapabilityDO.builder().capabilityCode(Capability.QUERY_ORDER.name()).enabled((short) 1).build()));
        assertThatThrownBy(() -> resolver.resolve(3L)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("能力声明不完整");
    }

    /** 校验用假秘密仅在内存存在，返回引用用于验证成功和失败路径均会擦除。 */
    private char[] draftValidation() {
        when(versionMapper.selectById(3L)).thenReturn(version(ConnectorVersionStatus.DRAFT));
        when(connectorMapper.selectById(3L)).thenReturn(connector(lx));
        char[] secret = "test-only-secret".toCharArray();
        when(credentialSetResolver.resolveSet(9L)).thenReturn(Map.of(MovieLxV1Metadata.APP_SECRET, secret));
        return secret;
    }

    /** 按真实发布入口准备供应商、凭据集和连接器的当前读，锁与事务由集成门禁另行验证。 */
    private SupplierConnectorVersionDO preparePublication(AdapterMetadata metadata) {
        var version = version(ConnectorVersionStatus.VALIDATED);
        var connector = connector(metadata);
        when(versionMapper.selectById(3L)).thenReturn(version);
        when(versionMapper.selectByIdForUpdate(3L)).thenReturn(version);
        when(connectorMapper.selectByNo("CON_MOVIE_LX_DEFAULT")).thenReturn(connector);
        when(connectorMapper.selectByNoForUpdate("CON_MOVIE_LX_DEFAULT")).thenReturn(connector);
        when(supplierMapper.selectByIdForUpdate(7L)).thenReturn(SupplierDO.builder().id(7L).build());
        when(credentialSetMapper.selectByIdForUpdate(9L)).thenReturn(CredentialSetDO.builder().id(9L).build());
        when(databaseClock.now()).thenReturn(NOW);
        return version;
    }

    /** 统一构造当前账号身份，类型可替换以验证旧适配器的默认约束。 */
    private SupplierConnectorDO connector(AdapterMetadata metadata) {
        return SupplierConnectorDO.builder().id(3L).supplierId(7L).connectorNo("CON_MOVIE_LX_DEFAULT")
                .connectorCode("lx-default").adapterType(metadata.adapterType()).status((short) 10).version(0L).build();
    }

    /** 版本内容只含非秘密配置；绑定守卫的真实身份验证由专用测试覆盖。 */
    private SupplierConnectorVersionDO version(ConnectorVersionStatus status) {
        return SupplierConnectorVersionDO.builder().id(3L).connectorId(3L).versionNo(1).version(0L)
                .status(status.getCode()).baseUrl("https://api.yinglexing.com").protocolVersion("v1")
                .connectTimeoutMs(5000).readTimeoutMs(30000).adapterConfigSchemaVersion(1).adapterConfigJson(CONFIG)
                .credentialSetId(9L).configDigest(new byte[32]).validationStatus((short) 10)
                .validationExpiresAt(NOW.plusMinutes(5)).build();
    }

    /** 空能力集合是显式声明，不能用 null 表示。 */
    private ConnectorValidationService.ValidateConnectorCommand validationCommand(Set<String> capabilities) {
        return new ConnectorValidationService.ValidateConnectorCommand(3L, capabilities, Duration.ofMinutes(5),
                1L, "验证 LX 账号", "test-trace");
    }

    /** 沿用现有发布命令和乐观版本，不直接改当前版本指针。 */
    private ConnectorPublicationService.PublishConnectorCommand publicationCommand() {
        return new ConnectorPublicationService.PublishConnectorCommand("CON_MOVIE_LX_DEFAULT", 3L, 0L,
                1L, "发布 LX 采集账号", "test-trace", null, null);
    }
}
