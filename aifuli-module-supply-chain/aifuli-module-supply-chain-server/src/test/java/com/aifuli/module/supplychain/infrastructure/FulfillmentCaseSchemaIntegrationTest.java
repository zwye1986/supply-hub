package com.aifuli.module.supplychain.infrastructure;

import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.MySQLContainer;
import javax.sql.DataSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 设计 §7：真实 Liquibase 从既有 065 升级，保留历史未知事实并验证命令唯一约束。 */
class FulfillmentCaseSchemaIntegrationTest {
    @Test
    void evidenceKeyVersionSupportsLocalKeyAndActiveIntentUniqueness() throws Exception {
        try (var mysql = new MySQLContainer<>("mysql:8.4").withDatabaseName("case_schema")) {
            mysql.start();
            // 既有 065 基线含两个额外 changeset；只在一次性容器建立旧库，不触及共享库。
            try (var connection = java.sql.DriverManager.getConnection(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
                 var liquibase = new liquibase.Liquibase("db/changelog/db.changelog-master.yaml",
                         new liquibase.resource.ClassLoaderResourceAccessor(),
                         new liquibase.database.jvm.JdbcConnection(connection))) {
                liquibase.update(67, new liquibase.Contexts(), new liquibase.LabelExpression());
                var jdbc = new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true));
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID='065-order-number-segments'", Long.class)).isEqualTo(1L);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='sc_fulfillment_case_action'", Long.class)).isZero();
                jdbc.update("""
                        INSERT INTO sc_fulfillment_call_log (call_no,operation_id,b_order_id,attempt_no,direction,
                        connector_version_id,endpoint_code,started_at,duration_ms,result_class,request_digest,redaction_version,trace_id,created_at)
                        VALUES ('legacy-call',1,1,1,'OUTBOUND',1,'PLACE',CURRENT_TIMESTAMP(3),0,'RESULT_UNKNOWN',UNHEX(REPEAT('00',32)),1,'fixture',CURRENT_TIMESTAMP(3))
                        """);
                connection.commit();
                // 先保留070核实审计，再在073保留旧处置命令，最后由应用升级074；历史事实不回填。
                liquibase.update(5, new liquibase.Contexts(), new liquibase.LabelExpression());
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID='070-sku-shelf-commercial-offer'", Long.class)).isEqualTo(1L);
                jdbc.update("""
                        INSERT INTO sc_fulfillment_case_action (action_no,case_no,case_id,b_order_id,operation_no,command_type,
                        request_fingerprint,actor_id,expected_case_version,expected_generation,execution_status,created_at,updated_at)
                        VALUES ('legacy-verify','legacy-case',99,99,'legacy-operation','VERIFY_ORIGIN',UNHEX(REPEAT('00',32)),7,0,1,
                        'UNKNOWN',CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))
                        """);
                connection.commit();
                liquibase.update(3, new liquibase.Contexts(), new liquibase.LabelExpression());
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID='073-movie-pricing-template'", Long.class)).isEqualTo(1L);
                for (String command : java.util.List.of("CONFIRM_FAILURE", "RETRY_TAKE")) {
                    jdbc.update("""
                            INSERT INTO sc_fulfillment_case_action (action_no,case_no,case_id,b_order_id,operation_no,command_type,
                            request_fingerprint,actor_id,verify_action_no,expected_case_version,expected_generation,
                            execution_status,created_at,updated_at)
                            VALUES (?,'legacy-case',99,99,'legacy-operation',?,UNHEX(REPEAT('00',32)),7,'legacy-verify',0,1,
                            'UNKNOWN',CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))
                            """, "legacy-" + command, command);
                }
                connection.commit();

                // 模拟功能分支已落库，随后由应用加载合并后的完整清单。
                liquibase.getDatabaseChangeLog().getChangeSets().stream()
                        .filter(change -> java.util.Set.of("072-routing-sku-version-weights", "074-yangshipin-scenic-ticket")
                                .contains(change.getId()))
                        .forEach(change -> change.setIgnore(true));
                liquibase.update(new liquibase.Contexts(), new liquibase.LabelExpression());
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID='074-manual-failure-and-refulfillment'", Long.class)).isEqualTo(1L);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID='074-yangshipin-scenic-ticket'", Long.class)).isZero();
            }
            try (var context = new SpringApplicationBuilder(Fixture.class).web(WebApplicationType.NONE).run(
                    "--aifuli.supply-chain.enabled=true",
                    "--aifuli.supply-chain.datasource.url=" + mysql.getJdbcUrl(),
                    "--aifuli.supply-chain.datasource.username=" + mysql.getUsername(),
                    "--aifuli.supply-chain.datasource.password=" + mysql.getPassword(),
                    "--aifuli.supply-chain.datasource.driver-class-name=com.mysql.cj.jdbc.Driver")) {
                var jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID='074-yangshipin-scenic-ticket'", Long.class)).isEqualTo(1L);
                assertThat(jdbc.queryForObject("SELECT DATA_TYPE FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='sc_fulfillment_case_action' AND column_name='evidence_key_version'", String.class)).isEqualTo("varchar");
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_call_log WHERE call_no='legacy-call' AND remote_code IS NULL AND business_send_started IS NULL AND evidence_ciphertext IS NULL", Long.class)).isEqualTo(1L);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='sc_fulfillment_case_action' AND column_name='take_started_flag'", Long.class)).isEqualTo(1L);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE action_no='legacy-verify' AND take_started_flag IS NULL", Long.class)).isEqualTo(1L);
                assertThat(jdbc.queryForObject("SELECT DATA_TYPE FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='sc_fulfillment_case_action' AND column_name='evidence_ciphertext'", String.class)).isEqualTo("longblob");
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE action_no='legacy-verify' AND request_reason IS NULL", Long.class)).isEqualTo(1L);
                String offlineInsert = """
                        INSERT INTO sc_fulfillment_case_action (action_no,case_no,case_id,b_order_id,operation_no,command_type,
                        request_fingerprint,actor_id,expected_case_version,expected_generation,execution_status,created_at,updated_at)
                        VALUES (?,'offline-case',3,1,'fixture-operation',?,UNHEX(REPEAT('00',32)),7,0,1,
                        'SUCCEEDED',CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))
                        """;
                for (String command : java.util.List.of("OFFLINE_CONFIRM_FAILURE", "REFULFILL_SAME_SUPPLIER", "REFULFILL_REROUTE")) {
                    String actionNo = command;
                    jdbc.update(offlineInsert, actionNo, command);
                    assertThatThrownBy(() -> jdbc.update(
                            "UPDATE sc_fulfillment_case_action SET verify_action_no='legacy-verify' WHERE action_no=?", actionNo))
                            .isInstanceOf(org.springframework.dao.DataAccessException.class).hasMessageContaining("ck_sc_case_action_verify_ref");
                    assertThatThrownBy(() -> jdbc.update(
                            "UPDATE sc_fulfillment_case_action SET query_started_flag=1 WHERE action_no=?", actionNo))
                            .isInstanceOf(org.springframework.dao.DataAccessException.class).hasMessageContaining("ck_sc_case_action_offline_marker");
                    assertThatThrownBy(() -> jdbc.update(
                            "UPDATE sc_fulfillment_case_action SET take_started_flag=1 WHERE action_no=?", actionNo))
                            .isInstanceOf(org.springframework.dao.DataAccessException.class);
                }
                jdbc.update("""
                        UPDATE sc_fulfillment_case_action SET target_b_order_id=2,target_operation_no='new-operation',
                        target_routing_round_id=3,resolution_source='OFFLINE',resolution_snapshot_schema_version=1,
                        resolution_snapshot_json=JSON_OBJECT('sourceBOrderId',1,'targetBOrderId',2,
                            'before',JSON_OBJECT('reservedCents',2002),'after',JSON_OBJECT('reservedCents',2002)),
                        completed_at=CURRENT_TIMESTAMP(3) WHERE command_type='REFULFILL_REROUTE'
                        """);
                assertThat(jdbc.queryForObject("""
                        SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE command_type='REFULFILL_REROUTE'
                        AND target_b_order_id=2 AND target_operation_no='new-operation' AND target_routing_round_id=3
                        AND resolution_source='OFFLINE' AND resolution_snapshot_schema_version=1 AND completed_at IS NOT NULL
                        AND JSON_EXTRACT(resolution_snapshot_json,'$.before.reservedCents')=2002
                        AND JSON_EXTRACT(resolution_snapshot_json,'$.after.reservedCents')=2002
                        """, Long.class)).isEqualTo(1L);
                assertThat(jdbc.queryForObject("""
                        SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE case_id=99
                        AND target_b_order_id IS NULL AND target_operation_no IS NULL AND target_routing_round_id IS NULL
                        AND resolution_source IS NULL AND resolution_snapshot_schema_version IS NULL
                        AND resolution_snapshot_json IS NULL AND completed_at IS NULL
                        """, Long.class)).isEqualTo(3L);
                assertThat(jdbc.queryForObject("""
                        SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE case_id=99
                        AND command_type IN ('CONFIRM_FAILURE','RETRY_TAKE') AND verify_action_no='legacy-verify'
                        """, Long.class)).isEqualTo(2L);
                assertThatThrownBy(() -> jdbc.update("""
                        UPDATE sc_fulfillment_case_action SET verify_action_no=NULL WHERE action_no='legacy-CONFIRM_FAILURE'
                        """))
                        .isInstanceOf(org.springframework.dao.DataAccessException.class).hasMessageContaining("ck_sc_case_action_verify_ref");
                String takeInsert = """
                        INSERT INTO sc_fulfillment_case_action (action_no,case_no,case_id,b_order_id,operation_no,command_type,
                        active_intent_flag,request_fingerprint,actor_id,verify_action_no,expected_case_version,expected_generation,
                        execution_status,take_started_flag,created_at,updated_at)
                        VALUES (?,'take-case',2,1,'fixture-operation','RETRY_TAKE',NULL,UNHEX(REPEAT('00',32)),7,?,0,1,
                        'UNKNOWN',1,CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))
                        """;
                jdbc.update(takeInsert, "valid-take", "verify-source");
                jdbc.update("UPDATE sc_fulfillment_case_action SET request_reason=? WHERE action_no='valid-take'", "核实成功后恢复原单取卡");
                assertThat(jdbc.queryForObject("SELECT request_reason FROM sc_fulfillment_case_action WHERE action_no='valid-take'", String.class)).isEqualTo("核实成功后恢复原单取卡");
                assertThatThrownBy(() -> jdbc.update(takeInsert, "missing-take-ref", null))
                        .isInstanceOf(org.springframework.dao.DataAccessException.class).hasMessageContaining("ck_sc_case_action_verify_ref");
                assertThatThrownBy(() -> jdbc.update(takeInsert, "self-take-ref", "self-take-ref"))
                        .isInstanceOf(org.springframework.dao.DataAccessException.class).hasMessageContaining("ck_sc_case_action_verify_ref");
                assertThatThrownBy(() -> jdbc.update("UPDATE sc_fulfillment_case_action SET query_started_flag=1 WHERE action_no='valid-take'"))
                        .isInstanceOf(org.springframework.dao.DataAccessException.class).hasMessageContaining("ck_sc_case_action_take_marker");
                String insert = """
                        INSERT INTO sc_fulfillment_case_action (action_no,case_no,case_id,b_order_id,operation_no,command_type,
                        active_intent_flag,request_fingerprint,actor_id,expected_case_version,expected_generation,execution_status,
                        evidence_schema_version,evidence_key_version,evidence_ciphertext,created_at,updated_at)
                        VALUES (?,'fixture-case',1,1,'fixture-operation','VERIFY_ORIGIN',?,UNHEX(REPEAT('00',32)),7,0,1,?,1,'local-v1',X'01',CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))
                        """;
                jdbc.update(insert, "active-one", 1, "RECEIVED");
                assertThat(jdbc.queryForObject("SELECT take_started_flag FROM sc_fulfillment_case_action WHERE action_no='active-one'", Integer.class)).isNull();
                assertThatThrownBy(() -> jdbc.update("UPDATE sc_fulfillment_case_action SET take_started_flag=1 WHERE action_no='active-one'"))
                        .isInstanceOf(org.springframework.dao.DataAccessException.class).hasMessageContaining("ck_sc_case_action_take_marker");
                assertThatThrownBy(() -> jdbc.update(insert, "active-two", 1, "STARTED"))
                        .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
                jdbc.update("UPDATE sc_fulfillment_case_action SET active_intent_flag=NULL,execution_status='UNKNOWN' WHERE action_no='active-one'");
                jdbc.update(insert, "active-two", 1, "STARTED");
                jdbc.update(insert, "completed-one", null, "SUCCEEDED");
                jdbc.update(insert, "completed-two", null, "UNKNOWN");
                assertThatThrownBy(() -> jdbc.update(insert, "completed-one", null, "UNKNOWN"))
                        .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
                assertThatThrownBy(() -> jdbc.update(insert, "invalid-combination", 1, "SUCCEEDED"))
                        .isInstanceOf(org.springframework.dao.DataAccessException.class)
                        .hasMessageContaining("ck_sc_case_action_active");
                assertThatThrownBy(() -> jdbc.update(insert, "missing-active-intent", null, "STARTED"))
                        .isInstanceOf(org.springframework.dao.DataAccessException.class)
                        .hasMessageContaining("ck_sc_case_action_active");
                assertThat(jdbc.queryForObject("SELECT evidence_key_version FROM sc_fulfillment_case_action WHERE action_no='completed-one'", String.class)).isEqualTo("local-v1");
            }
            // 再次启动时Liquibase不重复执行人工处置迁移，不改变既有人工审计。
            try (var connection = java.sql.DriverManager.getConnection(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
                 var liquibase = new liquibase.Liquibase("db/changelog/db.changelog-master.yaml",
                         new liquibase.resource.ClassLoaderResourceAccessor(), new liquibase.database.jvm.JdbcConnection(connection))) {
                liquibase.update(new liquibase.Contexts(), new liquibase.LabelExpression());
                var jdbc = new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true));
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID='074-manual-failure-and-refulfillment'", Long.class)).isEqualTo(1L);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE command_type='REFULFILL_REROUTE' AND target_b_order_id=2", Long.class)).isEqualTo(1L);
            }
        }
    }
    @Configuration(proxyBeanMethods = false)
    @Import(SupplyChainDataSourceConfiguration.class)
    static class Fixture { }
}
