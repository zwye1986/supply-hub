package com.aifuli.module.supplychain.border.fulfillment;

import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.*;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import com.aifuli.module.supplychain.infrastructure.security.*;
import com.aifuli.module.supplychain.supplieradapter.metadata.*;
import com.aifuli.module.supplychain.supplieradapter.renyue.RenyueSupplierAdapter;
import com.aifuli.module.supplychain.tradecore.supply.application.*;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.CredentialItemDO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.MySQLContainer;
import java.time.Duration;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/**
 * 一次性MySQL中通过公开命令验证封闭合同的完整生命周期，不请求供应商、不伪造VALIDATED状态。
 * 设计：docs/superpowers/specs/2026-10-21-renyue-recharge-metadata-preparation-design.md#52-真实mysql配置生命周期。
 */
class RenyueMetadataIntegrationTest {
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("renyue_metadata").withUsername("supply_chain").withPassword("supply_chain");
    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    @BeforeAll static void start() {
        MYSQL.start();
        var properties = new LinkedHashMap<String, Object>();
        properties.put("aifuli.supply-chain.enabled", true);
        properties.put("aifuli.supply-chain.datasource.url", MYSQL.getJdbcUrl());
        properties.put("aifuli.supply-chain.datasource.username", MYSQL.getUsername());
        properties.put("aifuli.supply-chain.datasource.password", MYSQL.getPassword());
        properties.put("aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver");
        properties.put("aifuli.supply-chain.connector.allowed-hosts", "renyue.example.com");
        properties.put("aifuli.supply-chain.connector.allowed-adapter-types", "RENYUE_RECHARGE_V2,QNM_GAME_ORDER_V1");
        properties.put("aifuli.supply-chain.security.key-version", "v1");
        properties.put("aifuli.supply-chain.security.envelope-key-base64", Base64.getEncoder().encodeToString(new byte[32]));
        properties.put("aifuli.supply-chain.security.fingerprint-key-base64", Base64.getEncoder().encodeToString(new byte[32]));
        context = new SpringApplicationBuilder(Config.class).web(WebApplicationType.NONE).properties(properties).run();
        jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", javax.sql.DataSource.class));
    }
    @AfterAll static void stop() { if (context != null) context.close(); MYSQL.stop(); }

    @Test void validDraftBindsTwoKeysAndPublishesSevenClosedMappings() {
        var fixture = draft(); validate(fixture.draft()); publish(fixture.draft());
        var runtime = context.getBean(PublishedConnectorConfigurationResolver.class).resolve(fixture.draft().connectorVersionId());
        assertThat(runtime.adapterType()).isEqualTo(RenyueSupplierAdapter.TYPE);
        assertThat(runtime.credentialBindingMode()).isEqualTo(CredentialBindingMode.CREDENTIAL_SET);
        assertThat(runtime.credentialSlotId()).isNull(); assertThat(runtime.credentialSetId()).isEqualTo(fixture.setId());
        assertThat(runtime.frozenCredentialItems()).extracting(value -> value.itemKey()).containsExactly("merchantKey", "privateKey");
        assertThat(runtime.capabilities()).containsExactlyInAnyOrder(Capability.CREATE_RECHARGE, Capability.QUERY_ORDER, Capability.RECEIVE_CALLBACK);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_status_mapping_definition WHERE connector_version_id=? AND status=10", Long.class, fixture.draft().connectorVersionId())).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_error_code_map WHERE connector_version_id=?", Long.class, fixture.draft().connectorVersionId())).isZero();
        assertThat(runtime.extraParameters()).isEmpty();
    }
    @Test void bothMappingAppendOperationsAreForbiddenWithoutChangingRows() {
        var fixture = draft(); var configuration = context.getBean(SupplierConfigurationCommandService.class);
        long version = jdbc.queryForObject("SELECT version FROM sc_supplier_connector_version WHERE id=?", Long.class, fixture.draft().connectorVersionId());
        assertThatThrownBy(() -> configuration.addStatusMapping(new SupplierConfigurationCommandService.AddStatusMappingCommand(
                fixture.draft().connectorVersionId(), "CodeRes=1018", "", "QUERY", "REJECTED", true, 1L))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> configuration.addErrorCodeMapping(new SupplierConfigurationCommandService.AddErrorCodeMappingCommand(
                fixture.draft().connectorVersionId(), "1018", "", "BUSINESS_REJECTED", "REJECT", false, 1L))).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_status_mapping_definition WHERE connector_version_id=?", Long.class, fixture.draft().connectorVersionId())).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT version FROM sc_supplier_connector_version WHERE id=?", Long.class, fixture.draft().connectorVersionId())).isEqualTo(version);
    }
    @Test void mappingDriftBeforeValidationCannotCreateSuccessfulValidationOrPublication() {
        var fixture = draft(); drift(fixture);
        assertThatThrownBy(() -> validate(fixture.draft())).isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("SELECT status FROM sc_supplier_connector_version WHERE id=?", Short.class, fixture.draft().connectorVersionId())).isZero();
        assertUnpublished(fixture);
    }
    @Test void mappingDriftAfterValidationRollsBackPublicationAndItsSideEffects() {
        var fixture = draft(); validate(fixture.draft()); drift(fixture);
        long outbox = jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event", Long.class);
        assertThatThrownBy(() -> publish(fixture.draft())).isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("SELECT status FROM sc_supplier_connector_version WHERE id=?", Short.class, fixture.draft().connectorVersionId())).isEqualTo((short) 5);
        assertUnpublished(fixture);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event", Long.class)).isEqualTo(outbox);
    }
    @Test void publishedMappingAndCredentialVersionDriftAreRejectedAtRuntime() {
        var fixture = draft(); validate(fixture.draft()); publish(fixture.draft()); drift(fixture);
        var resolver = context.getBean(PublishedConnectorConfigurationResolver.class);
        assertThatThrownBy(() -> resolver.resolve(fixture.draft().connectorVersionId())).isInstanceOf(IllegalArgumentException.class);
        jdbc.update("UPDATE sc_status_mapping_definition SET fact_type='RESULT_UNKNOWN' WHERE connector_version_id=? AND external_status='RechargeStatus=3'", fixture.draft().connectorVersionId());
        assertThat(resolver.resolve(fixture.draft().connectorVersionId()).credentialSetId()).isEqualTo(fixture.setId());
        jdbc.update("UPDATE sc_credential_item SET active_secret_version=2 WHERE credential_set_id=? AND item_key='privateKey'", fixture.setId());
        assertThatThrownBy(() -> resolver.resolve(fixture.draft().connectorVersionId())).isInstanceOf(IllegalStateException.class);
    }
    @Test void missingAndExtraActiveCredentialItemsCannotBindDraft() {
        var identity = credentials(Set.of("merchantKey"));
        assertThatThrownBy(() -> connector(identity)).isInstanceOf(IllegalArgumentException.class);
        var complete = credentials(Set.of("merchantKey", "privateKey", "secretKey"));
        assertThatThrownBy(() -> connector(complete)).isInstanceOf(IllegalArgumentException.class);
        String slot = context.getBean(SupplierConfigurationCommandService.class).createCredentialSlot(
                new SupplierConfigurationCommandService.CreateCredentialSlotCommand("ENV", "env:SYNTHETIC", "***", "1", 1L));
        assertThatThrownBy(() -> context.getBean(SupplierConfigurationCommandService.class).createConnectorDraft(
                new SupplierConfigurationCommandService.CreateConnectorDraftCommand(identity.supplier(), "SLOT", RenyueSupplierAdapter.TYPE,
                        "https://renyue.example.com", "fixture", slot, "V2", "/callbacks/suppliers/renyue/{connectorVersionId}", 1000, 2000, null, null, "{}", 1L)))
                .isInstanceOf(IllegalArgumentException.class);
    }
    @Test void credentialVersionChangeAfterValidationCannotPublish() {
        var fixture = draft(); validate(fixture.draft());
        jdbc.update("UPDATE sc_credential_item SET active_secret_version=2 WHERE credential_set_id=? AND item_key='privateKey'", fixture.setId());
        assertThatThrownBy(() -> publish(fixture.draft())).isInstanceOf(IllegalStateException.class);
        assertUnpublished(fixture);
    }
    @Test void invalidCallbackPathCannotValidateOrPublish() {
        var fixture = draft();
        long version = fixture.draft().connectorVersionId();
        for (String path : Arrays.asList("/callbacks/suppliers/renyue/" + (version + 1),
                "/api/renyue/recharge/callback", "/callbacks/suppliers/renyue/{connectorVersionId}/extra", "", null)) {
            jdbc.update("UPDATE sc_supplier_connector_version SET callback_path=? WHERE id=?", path, version);
            assertThatThrownBy(() -> validate(fixture.draft())).isInstanceOf(IllegalStateException.class);
            assertThat(jdbc.queryForObject("SELECT status FROM sc_supplier_connector_version WHERE id=?", Short.class, version)).isZero();
            assertThatThrownBy(() -> publish(fixture.draft())).isInstanceOf(IllegalStateException.class);
            assertUnpublished(fixture);
        }
    }

    @Test void concretePathMatchingOwnVersionValidates() {
        var fixture = draft();
        long version = fixture.draft().connectorVersionId();
        jdbc.update("UPDATE sc_supplier_connector_version SET callback_path=? WHERE id=?",
                "/callbacks/suppliers/renyue/" + version, version);
        validate(fixture.draft());
    }

    private static Identity credentials(Set<String> keys) {
        var configuration = context.getBean(SupplierConfigurationCommandService.class);
        String supplier = configuration.createSupplier(new SupplierConfigurationCommandService.CreateSupplierCommand(null, "仁跃隔离元数据", "仁跃", "STANDARD_SUPPLIER", null, 1L));
        var service = context.getBean(SupplierCredentialCommandService.class);
        long setId = service.createCredentialSet(new SupplierCredentialCommandService.CreateCredentialSetCommand(supplier, "SYNTHETIC", 1L));
        for (String key : new TreeSet<>(keys)) service.addCredentialItem(new SupplierCredentialCommandService.AddCredentialItemCommand(
                supplier, "SYNTHETIC", key, "ENV", "env:SYNTHETIC_" + key, null, "***", 1, 1L));
        return new Identity(supplier, setId);
    }
    private static SupplierConfigurationCommandService.DraftConnectorResult connector(Identity identity) {
        return context.getBean(SupplierConfigurationCommandService.class).createConnectorDraft(new SupplierConfigurationCommandService.CreateConnectorDraftCommand(
                identity.supplier(), "PRIMARY", RenyueSupplierAdapter.TYPE, "https://renyue.example.com", "fixture", null, "V2",
                "/callbacks/suppliers/renyue/{connectorVersionId}", 1000, 2000, null, null, "{}", 1L, "SYNTHETIC", "{}"));
    }
    private static Fixture draft() {
        var identity = credentials(Set.of("merchantKey", "privateKey")); var draft = connector(identity);
        assertThat(context.getBean(SupplierConfigurationCommandService.class).initializeMappings(draft.connectorVersionId(), 1L)).isEqualTo(7);
        return new Fixture(identity.setId(), draft);
    }
    private static void validate(SupplierConfigurationCommandService.DraftConnectorResult draft) {
        var result = context.getBean(ConnectorValidationService.class).validate(new ConnectorValidationService.ValidateConnectorCommand(draft.connectorVersionId(),
                Set.of("CREATE_RECHARGE", "QUERY_ORDER", "RECEIVE_CALLBACK"), Duration.ofMinutes(10), 1L, "隔离验收", "metadata-test"));
        assertThat(result.connectorVersionId()).isEqualTo(draft.connectorVersionId());
    }
    private static void publish(SupplierConfigurationCommandService.DraftConnectorResult draft) {
        context.getBean(ConnectorPublicationService.class).publish(new ConnectorPublicationService.PublishConnectorCommand(
                draft.connectorNo(), draft.connectorVersionId(), 0, 1L, "隔离验收", "metadata-test", null, null));
    }
    private static void drift(Fixture fixture) {
        jdbc.update("UPDATE sc_status_mapping_definition SET fact_type='REJECTED' WHERE connector_version_id=? AND external_status='RechargeStatus=3'", fixture.draft().connectorVersionId());
    }
    private static void assertUnpublished(Fixture fixture) {
        assertThat(jdbc.queryForObject("SELECT current_version_id FROM sc_supplier_connector WHERE connector_no=?", Long.class, fixture.draft().connectorNo())).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_config_publish_record WHERE target_version_id=? AND action_type='PUBLISH'", Long.class, fixture.draft().connectorVersionId())).isZero();
    }
    private record Identity(String supplier, long setId) { }
    private record Fixture(long setId, SupplierConfigurationCommandService.DraftConnectorResult draft) { }

    @Configuration(proxyBeanMethods = false)
    @Import({SupplyChainDataSourceConfiguration.class, UlidGenerator.class, BusinessNoGenerator.class, OutboxEventRepository.class,
            SupplierConfigurationCommandService.class, SupplierCredentialCommandService.class, ConnectorCredentialBindingValidator.class,
            ConnectorValidationService.class, ConnectorValidationRecordService.class, ConnectorPublicationService.class,
            PublishedConnectorConfigurationResolver.class, AdapterMetadataRegistry.class, ClosedJsonSchemaValidator.class,
            RenyueRechargeV2Metadata.class, QnmGameOrderV1Metadata.class, AesGcmEnvelopeCrypto.class,
            DefaultCredentialSetResolver.class, SupplierEndpointPolicy.class,
            // dev发布流程登记真实物化任务，补齐夹具依赖，不把生产依赖改成可选。
            // 设计：docs/superpowers/specs/2026-10-31-dev-merge-compatibility-design.md#4-验收与兼容修复边界。
            AdapterTypeAllowList.class,
            com.aifuli.module.supplychain.testsupport.SupplierEligibilityTestConfiguration.class,
            com.aifuli.module.supplychain.tradecore.catalog.application.ProductSellabilityService.class,
            SupplierOfferPublicationService.class,
            com.aifuli.module.supplychain.infrastructure.timer.DatabasePersistentTimer.class,
            com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandlerRegistry.class,
            com.aifuli.module.supplychain.infrastructure.ledger.DefaultAppendScheduleIdentityLedgerService.class})
    static class Config {
        @Bean ObjectMapper json() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean CredentialItemResolver syntheticProvider() { return new CredentialItemResolver() {
            public boolean supports(String type) { return "ENV".equals(type); }
            public char[] resolve(CredentialItemDO item) { return ("synthetic-" + item.getItemKey()).toCharArray(); }
        }; }
    }
}
