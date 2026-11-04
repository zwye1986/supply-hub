package com.aifuli.module.supplychain.supplieradapter.metadata;

import com.aifuli.module.supplychain.api.movie.MovieSupplierChannel;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Component;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * LX 配置元数据的注册、封闭字段和只读边界回归。
 * 设计见 docs/superpowers/specs/2026-09-16-movie-supply-schedule-design.md#84-lx-配置适配器与管理契约2026-11-04。
 */
class MovieLxV1MetadataTest {

    /** 真实 JSON 校验链，不以 mock 替代协议约束。 */
    private final ObjectMapper json = new ObjectMapper();
    private final MovieLxV1Metadata metadata = new MovieLxV1Metadata();
    private final ClosedJsonSchemaValidator schema = new ClosedJsonSchemaValidator(json);

    /** 验证普通组件扫描能发现 LX，且列表注入后能够按数据库类型解析。 */
    @Test
    void componentDiscoveryAndRegistryResolveMovieChannelType() {
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        assertThat(scanner.findCandidateComponents(MovieLxV1Metadata.class.getPackageName()))
                .extracting(definition -> definition.getBeanClassName())
                .contains(MovieLxV1Metadata.class.getName());
        try (var context = new AnnotationConfigApplicationContext(MovieLxV1Metadata.class, AdapterMetadataRegistry.class)) {
            var registered = context.getBean(AdapterMetadataRegistry.class).require(MovieSupplierChannel.LX.adapterType());
            assertThat(registered).isInstanceOf(MovieLxV1Metadata.class);
            assertThat(registered.credentialBindingMode()).isEqualTo(CredentialBindingMode.CREDENTIAL_SET);
            assertThat(registered.credentialKeys()).containsExactly(MovieLxV1Metadata.APP_SECRET);
        }
    }

    /** 数值边界须由 Java 补充；受限 Schema 不支持 minimum/maximum。 */
    @Test
    void acceptsCurrentAccountContractAndIntervalBoundaries() {
        for (int interval : List.of(0, 1100, 60_000)) {
            ObjectNode config = validConfig().put("minRequestIntervalMs", interval);
            schema.validate(metadata.connectorSchemaResource(), config);
            metadata.validateConnectorConfig(1, config);
            metadata.validateConnectorIdentity("lx-default", "v1", config);
        }
        ObjectNode extra = json.createObjectNode();
        schema.validate(metadata.extraConfigSchemaResource(), extra);
        metadata.validateExtraConfig(extra);
    }

    /** 缺字段、错误渠道、错类型、秘密及 JC 参数均不得进入 LX 账号配置。 */
    @Test
    void rejectsMissingUnknownSecretAndWrongTypeFields() throws Exception {
        for (String invalid : List.of("null", "[]", "{}",
                validConfig().put("channel", "JC").toString(),
                validConfig().put("appSecret", "test-only-secret").toString(),
                validConfig().put("deliverMinutes", "8").toString(),
                validConfig().put("minRequestIntervalMs", "1100").toString(),
                validConfig().put("minRequestIntervalMs", 1.5).toString(),
                validConfig().put("appId", 1).toString())) {
            var config = json.readTree(invalid);
            assertThatThrownBy(() -> {
                schema.validate(metadata.connectorSchemaResource(), config);
                metadata.validateConnectorConfig(1, config);
            }).isInstanceOf(IllegalArgumentException.class);
        }
        for (String field : List.of("channel", "accountRef", "appId", "minRequestIntervalMs")) {
            ObjectNode config = validConfig();
            config.remove(field);
            assertThatThrownBy(() -> metadata.validateConnectorConfig(1, config))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    /** 使用真实边界值，防止 JSON 数值截断、溢出或文本隐式清洗。 */
    @Test
    void rejectsInvalidRangesCharactersAndIdentity() {
        for (ObjectNode invalid : List.of(validConfig().put("appId", " "),
                validConfig().put("appId", "x".repeat(129)), validConfig().put("appId", "app\n"),
                validConfig().put("accountRef", "lx default"), validConfig().put("accountRef", "x".repeat(65)),
                validConfig().put("minRequestIntervalMs", -1), validConfig().put("minRequestIntervalMs", 60_001),
                validConfig().put("minRequestIntervalMs", Long.MAX_VALUE))) {
            assertThatThrownBy(() -> metadata.validateConnectorConfig(1, invalid))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> metadata.validateConnectorConfig(2, validConfig())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.validateConnectorIdentity("another-account", "v1", validConfig()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.validateConnectorIdentity("lx-default", "V1", validConfig()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.validateExtraConfig(validConfig())).isInstanceOf(IllegalArgumentException.class);
    }

    /** 采集适配器不能凭借注册项获得尚未实现的订单能力。 */
    @Test
    void readOnlyContractRejectsOrderMappingsAndExecutionProfiles() {
        assertThat(metadata.capabilities()).isEmpty();
        assertThat(metadata.requiresOrderMappings()).isFalse();
        assertThat(metadata.statusMappingAppendAllowed()).isFalse();
        assertThat(metadata.errorMappingAppendAllowed()).isFalse();
        assertThat(metadata.mappingTemplates().statusMappings()).isEmpty();
        assertThat(metadata.mappingTemplates().errorCodeMappings()).isEmpty();
        metadata.validateMappings(List.of(), List.of());
        assertThatThrownBy(() -> metadata.validateMappings(List.of(StatusMappingDefinitionDO.builder().build()), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.validateMappings(List.of(), List.of(SupplierErrorCodeMapDO.builder().build())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(metadata::defaultExecutionProfile).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> metadata.validateOfferConfig(1, json.createObjectNode()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new QnmGameOrderV1Metadata().requiresOrderMappings()).isTrue();
        assertThat(new HuashengOrderV1Metadata().requiresOrderMappings()).isTrue();
    }

    /** 构造无真实秘密的 LX 账号，用于正反例变体。 */
    private ObjectNode validConfig() {
        return json.createObjectNode().put("channel", "LX").put("accountRef", "lx-default")
                .put("appId", "test-app").put("minRequestIntervalMs", 1100);
    }
}
