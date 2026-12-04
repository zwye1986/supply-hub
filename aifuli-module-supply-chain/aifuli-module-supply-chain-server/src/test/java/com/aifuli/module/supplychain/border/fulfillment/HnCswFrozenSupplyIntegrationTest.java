package com.aifuli.module.supplychain.border.fulfillment;

import com.aifuli.module.supplychain.api.fulfillment.dto.FulfillmentReceiptStatus;
import com.aifuli.module.supplychain.application.facade.BuyerFulfillmentCommandFacade;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentCallbackProperties;
import com.aifuli.module.supplychain.border.fulfillment.application.singlestep.SingleStepCheckpointCodec;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.BOrderMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentOperationMapper;
import com.aifuli.module.supplychain.border.fulfillment.domain.AdapterStepCode;
import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.SingleStepCheckpoint;
import com.aifuli.module.supplychain.infrastructure.security.AdapterTypeAllowList;
import com.aifuli.module.supplychain.supplieradapter.metadata.*;
import com.aifuli.module.supplychain.tradecore.supply.application.ConnectorPublicationService;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.mock.env.MockEnvironment;

import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

/** 真实受理事务与冻结版本门禁；不启动执行器，不访问供应商。 */
class HnCswFrozenSupplyIntegrationTest {
    private static final String TYPE = "HN_CSW_RECHARGE_V1";
    private static final String PATH = "/callbacks/suppliers/hn-csw/";
    private final SingleStepFrozenConfigurationIntegrationTest fixture = new SingleStepFrozenConfigurationIntegrationTest();
    private long version;

    @BeforeEach void start() {
        fixture.startWith(Config.class);
        var db = fixture.jdbc;
        version = db.queryForObject("SELECT id FROM sc_supplier_connector_version", Long.class);
        db.update("UPDATE sc_supplier_connector SET adapter_type=? WHERE current_version_id=?", TYPE, version);
        db.update("UPDATE sc_supplier_connector_version SET callback_path=? WHERE id=?", PATH + "{connectorVersionId}", version);
        db.update("DELETE FROM sc_status_mapping_definition WHERE connector_version_id=?", version);
        for (var row : fixture.context.getBean(AdapterMetadataRegistry.class).require(TYPE).mappingTemplates().statusMappings()) {
            db.update("INSERT INTO sc_status_mapping_definition(connector_version_id,mapping_version,external_status,external_sub_status,business_phase,fact_type,terminal_flag,priority,status,published_at,created_by,created_at) VALUES(?,1,?,?,?,?,?,0,10,NOW(3),1,NOW(3))",
                    version, row.externalStatus(), row.externalSubStatus(), row.businessPhase(), row.factType(), row.terminal());
        }
    }

    @AfterEach void stop() { fixture.stop(); }

    @Test void acceptanceFreezesActualVersionAndRetirementOnlyStopsNewSupply() {
        var facade = fixture.context.getBean(BuyerFulfillmentCommandFacade.class);
        assertThat(facade.acceptFulfillment(FulfillmentAcceptanceIntegrationTest.request("HN-FROZEN")).getReceiptStatus())
                .isEqualTo(FulfillmentReceiptStatus.ACCEPTED);
        var op = fixture.context.getBean(FulfillmentOperationMapper.class).selectList(null).getFirst();
        var order = fixture.context.getBean(BOrderMapper.class).selectById(op.getBOrderId());
        var binding = new SingleStepCheckpoint.Binding(op.getOperationNo(), order.getId(), TYPE, AdapterStepCode.SEND,
                order.getSupplierId(), version, order.getOfferVersionId(), HexFormat.of().formatHex(op.getConfigDigest()));
        var checkpoint = fixture.context.getBean(SingleStepCheckpointCodec.class).decrypt(new SingleStepCheckpointCodec.Stored(
                op.getCheckpointSchemaVersion(), op.getCheckpointKeyVersion(), op.getCheckpointCiphertext()), binding);
        assertThat(checkpoint.business().callbackUrl()).isEqualTo("https://platform.invalid" + PATH + version);
        assertThat(checkpoint.credentialIdentity().slot().activeSecretVersion()).isEqualTo("01");
        assertThat(checkpoint.recoveryContract().policyCode()).isEqualTo("HN_CSW_LOOKUP_ONLY_V1");

        fixture.context.getBean(ConnectorPublicationService.class).retire(new ConnectorPublicationService.RetireConnectorVersionCommand(
                "CON_QNM", version, 1L, "隔离停供", "hn-freeze", null, null));
        fixture.context.getBean(FulfillmentCallbackProperties.class).setPublicCallbackBaseUrl("https://new-origin.invalid");
        var resolver = fixture.context.getBean(PublishedConnectorConfigurationResolver.class);
        assertThatThrownBy(() -> resolver.resolveForSingleStepAcceptance(version, order.getOfferVersionId()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(resolver.resolveForExistingOrder(checkpoint).credentials()).isEqualTo(checkpoint.credentialIdentity());
    }

    @Test void incorrectVersionRollsBackOrderReservationAndOperation() {
        fixture.jdbc.update("UPDATE sc_supplier_connector_version SET callback_path=? WHERE id=?", PATH + (version + 1), version);
        assertThatThrownBy(() -> fixture.context.getBean(BuyerFulfillmentCommandFacade.class)
                .acceptFulfillment(FulfillmentAcceptanceIntegrationTest.request("HN-BAD-VERSION"))).isInstanceOf(IllegalStateException.class);
        assertThat(fixture.jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_operation", Long.class)).isZero();
        assertThat(fixture.jdbc.queryForObject("SELECT COUNT(*) FROM sc_fund_reservation", Long.class)).isZero();
        assertThat(fixture.jdbc.queryForObject("SELECT COUNT(*) FROM sc_b_order", Long.class)).isZero();
    }

    @Configuration(proxyBeanMethods = false)
    static class Config {
        @Bean @Primary AdapterMetadataRegistry hnRegistry() {
            return new AdapterMetadataRegistry(List.of(new QnmGameOrderV1Metadata(), new HnCswRechargeV1Metadata(),
                    new SingleStepFrozenConfigurationIntegrationTest.TestMetadata()));
        }
        @Bean @Primary AdapterTypeAllowList hnTestAllowList() {
            return new AdapterTypeAllowList(new MockEnvironment().withProperty("aifuli.supply-chain.connector.allowed-adapter-types",
                    TYPE + ",TEST_SINGLE_STEP,QNM_GAME_ORDER_V1"));
        }
    }
}
