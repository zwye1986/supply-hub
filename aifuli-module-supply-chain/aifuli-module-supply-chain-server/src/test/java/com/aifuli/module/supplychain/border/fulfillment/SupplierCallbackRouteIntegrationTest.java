package com.aifuli.module.supplychain.border.fulfillment;

import com.aifuli.module.supplychain.border.fulfillment.application.SupplierCallbackRouteQuery;
import com.aifuli.module.supplychain.border.fulfillment.application.SupplierCallbackRouteQuery.Decision;
import com.aifuli.module.supplychain.border.fulfillment.application.SupplierCallbackRouteQuery.Resolution;
import com.aifuli.module.supplychain.border.fulfillment.application.SupplierCallbackRouteQuery.Supplier;
import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.interfaceapi.rpc.SupplierCallbackRouteController;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.testcontainers.containers.MySQLContainer;

import javax.sql.DataSource;
import java.sql.Timestamp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

/** 真 MySQL 与生产迁移，只有合成数据；不关联共享环境或供应商。 */
class SupplierCallbackRouteIntegrationTest {
    @Test
    void resolvesExactHistoricalOrdersAndFailsClosedOnInsufficientEvidence() throws Exception {
        try (var mysql = new MySQLContainer<>("mysql:8.4").withDatabaseName("callback_route");
             var context = new AnnotationConfigApplicationContext()) {
            mysql.start();
            var env = new MockEnvironment().withProperty("aifuli.supply-chain.enabled", "true")
                    .withProperty("aifuli.supply-chain.datasource.url", mysql.getJdbcUrl())
                    .withProperty("aifuli.supply-chain.datasource.username", mysql.getUsername())
                    .withProperty("aifuli.supply-chain.datasource.password", mysql.getPassword())
                    .withProperty("supplier-callback-route.sz-card.supplier-code", "SZ_FIXTURE")
                    .withProperty("supplier-callback-route.sz-card.merchant-account", "merchant-sz")
                    .withProperty("supplier-callback-route.renyue.supplier-code", "RY_FIXTURE")
                    .withProperty("supplier-callback-route.renyue.merchant-account", "merchant-ry")
                    .withProperty("supplier-callback-route.sz-card.token", "synthetic-integration-credential-1234");
            context.setEnvironment(env);
            context.register(SupplyChainDataSourceConfiguration.class, SupplierCallbackRouteQuery.class);
            context.refresh();
            var jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
            seed(jdbc);

            var application = context.getBean(SupplierCallbackRouteQuery.class);
            var mvc = standaloneSetup(new SupplierCallbackRouteController(application, env)).build();
            mvc.perform(post("/internal/supplier-callback-routes/resolve").secure(true)
                    .header("X-Supplier-Callback-Route-Token", "synthetic-integration-credential-1234")
                    .contentType("application/json").content("""
                            {"supplier":"SZ_CARD","merchantOrderNo":"0007","supplierOrderNo":"SZ-ext"}
                            """)).andExpect(status().isOk()).andExpect(jsonPath("$.connectorVersionId").value("12"));
            assertThat(application.resolve(Supplier.RENYUE, "0007", "RY-ext"))
                    .isEqualTo(new Resolution(Decision.MATCHED, "32"));
            assertThat(application.resolve(Supplier.SZ_CARD, "0007", null))
                    .isEqualTo(new Resolution(Decision.MATCHED, "12"));
            assertThat(application.resolve(Supplier.SZ_CARD, "0007", "sz-ext").decision()).isEqualTo(Decision.CONFLICT);
            for (String key : new String[] {"7", "case-key", "ry-only"}) {
                assertThat(application.resolve(Supplier.SZ_CARD, key, null).decision()).isEqualTo(Decision.NOT_FOUND);
            }
            for (String key : new String[] {"no-marker", "generation-zero", "duplicate-send", "wrong-merchant", "wrong-adapter", "no-checkpoint"}) {
                assertThat(application.resolve(Supplier.SZ_CARD, key, null).decision()).as(key).isEqualTo(Decision.CONFLICT);
            }
            assertThat(jdbc.queryForObject("SELECT fulfillment_status FROM sc_b_order WHERE id=401", Integer.class)).isEqualTo(40);
            assertThat(jdbc.queryForObject("SELECT current_version_id FROM sc_supplier_connector WHERE id=101", Long.class)).isEqualTo(21L);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_inbox_event", Long.class)).isZero();
        }
    }

    private static void seed(JdbcTemplate jdbc) {
        jdbc.update("""
                INSERT INTO sc_supplier (id,supplier_code,supplier_name,short_name,supplier_type,status,created_at,updated_at)
                VALUES (51,'SZ_FIXTURE','SZ','SZ','STANDARD_SUPPLIER',10,NOW(3),NOW(3)),
                       (52,'RY_FIXTURE','RY','RY','STANDARD_SUPPLIER',10,NOW(3),NOW(3))
                """);
        jdbc.update("""
                INSERT INTO sc_supplier_connector (id,connector_no,supplier_id,connector_code,adapter_type,current_version_id,status,created_at,updated_at)
                VALUES (101,'SC-SZ',51,'SZ','SZ_CARD_EQUITY_V1',21,10,NOW(3),NOW(3)),
                       (102,'SC-RY',52,'RY','RENYUE_RECHARGE_V2',32,10,NOW(3),NOW(3)),
                       (103,'SC-WRONG',51,'WRONG','RENYUE_RECHARGE_V2',NULL,90,NOW(3),NOW(3))
                """);
        for (var row : new Object[][] {{12, 101, 1, "merchant-sz", 90}, {21, 101, 2, "merchant-sz", 10},
                {22, 101, 3, "merchant-other", 90}, {32, 102, 1, "merchant-ry", 10}, {33, 103, 1, "merchant-sz", 90}}) {
            jdbc.update("""
                    INSERT INTO sc_supplier_connector_version (id,connector_id,version_no,base_url,merchant_account,credential_slot_id,
                      protocol_version,connect_timeout_ms,read_timeout_ms,adapter_config_schema_version,adapter_config_json,
                      validation_status,config_digest,status,created_at,updated_at)
                    VALUES (?,?,?,'https://fixture.invalid',?,1,'V1',1000,2000,1,'{}',10,UNHEX(REPEAT('00',32)),?,NOW(3),NOW(3))
                    """, row);
        }
        order(jdbc, 401, 51, 12, "0007", "SZ-ext");
        order(jdbc, 402, 52, 32, "0007", "RY-ext");
        order(jdbc, 403, 51, 12, "Case-Key", null);
        order(jdbc, 404, 52, 32, "ry-only", null);
        order(jdbc, 405, 51, 12, "no-marker", null);
        order(jdbc, 406, 51, 12, "generation-zero", null);
        order(jdbc, 407, 51, 12, "duplicate-send", null);
        order(jdbc, 408, 51, 22, "wrong-merchant", null);
        order(jdbc, 409, 51, 33, "wrong-adapter", null);
        order(jdbc, 410, 51, 12, "no-checkpoint", null);
        send(jdbc, 406, 1, true, 0);
        send(jdbc, 405, 1, false, 1);
        for (int orderId : new int[] {401, 402, 403, 404, 407, 408, 409, 410}) {
            send(jdbc, orderId, 1, true, 1);
        }
        send(jdbc, 407, 2, true, 1);
        // 归属查询只确认原 SEND 存在冻结材料，不解密也不验证供应商回调签名。
        jdbc.update("""
                UPDATE sc_fulfillment_operation SET checkpoint_schema_version=1,checkpoint_key_version='fixture-key',
                  checkpoint_ciphertext=UNHEX('00') WHERE b_order_id BETWEEN 401 AND 409
                """);
    }

    private static void order(JdbcTemplate jdbc, int id, int supplier, int version, String billno, String externalNo) {
        jdbc.update("""
                INSERT INTO sc_b_order (id,b_order_no,fulfillment_request_id,order_id,attempt_no,supplier_id,offer_id,
                  offer_version_id,connector_version_id,inventory_source_id,billno,idempotency_key,external_order_no,
                  requested_quantity,supplier_settlement_unit_price,expected_supplier_settlement_amount,currency,
                  fulfillment_status,settlement_status,active_flag,created_at,updated_at)
                VALUES (?,CONCAT('BO-',?),?,?,1,?,1,1,?,1,?,CONCAT('idempotent-',?),?,1,100,100,'CNY',40,0,NULL,NOW(3),NOW(3))
                """, id, id, id, id, supplier, version, billno, id, externalNo);
    }

    private static void send(JdbcTemplate jdbc, int orderId, int sequence, boolean marked, int generation) {
        String operationNo = "SEND-" + orderId + "-" + sequence;
        jdbc.update("""
                INSERT INTO sc_fulfillment_operation (operation_no,b_order_id,operation_kind,adapter_step_code,sequence_no,
                  idempotency_key,config_digest,status,business_send_possible_at,execution_generation,created_at,updated_at)
                VALUES (?,?,'FULFILL','SEND',?,?,UNHEX(REPEAT('00',32)),40,?,?,NOW(3),NOW(3))
                """, operationNo, orderId, sequence, operationNo, marked ? new Timestamp(1_700_000_000_000L) : null, generation);
    }
}
