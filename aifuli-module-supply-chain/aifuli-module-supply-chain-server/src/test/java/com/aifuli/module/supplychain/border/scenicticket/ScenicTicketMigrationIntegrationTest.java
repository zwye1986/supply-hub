package com.aifuli.module.supplychain.border.scenicticket;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.DriverManager;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 真实 MySQL 验证景区订单不占用 CARD 或其他场景的永久键。 */
@Testcontainers(disabledWithoutDocker = true)
class ScenicTicketMigrationIntegrationTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain").withUsername("supply_chain").withPassword("supply_chain");

    @Test
    void migratesSixTablesAndSeparatesProjectIdentity() throws Exception {
        try (var connection = DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (Liquibase liquibase = new Liquibase("db/changelog/db.changelog-master.yaml",
                    new ClassLoaderResourceAccessor(), database)) {
                liquibase.update(new Contexts(), new LabelExpression());
            }
        }
        try (var connection = DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
             Statement statement = connection.createStatement()) {
            for (String table : new String[]{"sc_scenic_site", "sc_scenic_product", "sc_scenic_session_price",
                    "sc_scenic_order", "sc_scenic_ticket", "sc_scenic_operation"}) {
                try (var result = statement.executeQuery("SHOW TABLES LIKE '" + table + "'")) {
                    assertThat(result.next()).as(table).isTrue();
                }
            }
            insertScenicOrder(statement, 1, "ORDER-A", 101, "YSP-SAME");
            insertScenicOrder(statement, 2, "ORDER-B", 102, "YSP-SAME");
            assertThatThrownBy(() -> insertScenicOrder(statement, 3, "ORDER-C", 101, "YSP-SAME"))
                    .hasMessageContaining("uk_sc_order_scenic_project_key");
            statement.executeUpdate("""
                    INSERT INTO sc_supply_chain_order (order_no, order_type, buyer_id, project_id,
                      buyer_code_snapshot, buyer_name_snapshot, buyer_order_no,
                      buyer_settlement_amount, currency, order_status, aftersale_status,
                      business_stage, detail_type, detail_version, request_fingerprint, created_at, updated_at,
                      display_supplier_id)
                    VALUES ('LEGACY-A', 'INSTORE', 1, NULL, 'B', 'B', 'YSP-SAME', 1, 'CNY', 10, 0,
                      'INSTORE_AWAITING_PAYMENT', 'INSTORE_CHANNEL', 0, UNHEX(SHA2('legacy-a', 256)), NOW(3), NOW(3), 1)
                    """);
            try (var result = statement.executeQuery("""
                    SELECT scenic_project_key, legacy_buyer_key FROM sc_supply_chain_order WHERE order_no = 'ORDER-A'
                    """)) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString(1)).isEqualTo("101:YSP-SAME");
                assertThat(result.getString(2)).isNull();
            }
        }
    }

    private static void insertScenicOrder(Statement statement, long id, String orderNo,
                                          long projectId, String buyerOrderNo) throws Exception {
        statement.executeUpdate("""
                INSERT INTO sc_supply_chain_order (id, order_no, order_type, buyer_id, project_id,
                  buyer_code_snapshot, buyer_name_snapshot, buyer_order_no, platform_sku_id,
                  buyer_settlement_amount, sales_unit_price_cents, product_subtotal_cents,
                  service_fee_cents, user_payable_amount_cents, quantity, currency,
                  order_status, aftersale_status, business_stage, detail_type, detail_version,
                  request_fingerprint, created_at, updated_at)
                VALUES (%d, '%s', 'SCENIC_TICKET', 1, %d, 'B', 'B', '%s', 500,
                  12000, 6000, 12000, 0, 12000, 2, 'CNY', 10, 0,
                  'SCENIC_LOCKING', 'SCENIC_TICKET', 0, UNHEX(SHA2('%s', 256)), NOW(3), NOW(3))
                """.formatted(id, orderNo, projectId, buyerOrderNo, orderNo));
    }
}
