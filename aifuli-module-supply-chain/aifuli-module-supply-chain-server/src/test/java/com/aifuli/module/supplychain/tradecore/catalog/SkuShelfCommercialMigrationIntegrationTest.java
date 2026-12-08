package com.aifuli.module.supplychain.tradecore.catalog;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;

import static com.aifuli.module.supplychain.testsupport.LiquibaseLedgerAssertions.assertMasterChangeSetsApplied;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 在真实旧模式写入非对称父子组合及交易冻结事实，再执行070并重复启动，防止升级意外复活历史商品。
 * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#7-数据演进与兼容边界。
 */
@Testcontainers
class SkuShelfCommercialMigrationIntegrationTest {
    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain").withUsername("test").withPassword("test");

    @Test
    void preservesManualIntentLegacyCommercialTermsAndFrozenTransactions() throws Exception {
        // 主清单001～069含两个历史追加变更，共71项；只应用070之前的真实累计模式。
        migrate(71);
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG", Long.class)).isEqualTo(71L);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE()
                  AND TABLE_NAME='sc_platform_sku' AND COLUMN_NAME='unshelve_mode'
                """, Long.class)).isZero();
        // 人工下架父、系统下架父、草稿父、已上架父、归档父。
        for (Object[] parent : List.of(new Object[]{1, 20, "MANUAL_UNSHELVE"},
                new Object[]{2, 20, "SYSTEM_UNSHELVE"}, new Object[]{3, 0, null},
                new Object[]{4, 10, null}, new Object[]{5, 90, null})) {
            jdbc.update("""
                    INSERT INTO sc_platform_spu(id,spu_code,brand_id,primary_category_id,spu_name,
                      status,unshelve_mode,created_at,updated_at)
                    VALUES (?, ?, 1, 1, '历史商品', ?, ?, NOW(3), NOW(3))
                    """, parent[0], "SPU_MIG_" + parent[0], parent[1], parent[2]);
        }
        int[][] children = {{11, 1, 10}, {12, 1, 0}, {13, 1, 20}, {14, 1, 90},
                {21, 2, 10}, {31, 3, 10}, {32, 3, 0}, {41, 4, 10}, {42, 4, 20}, {51, 5, 90}};
        for (int[] child : children) {
            jdbc.update("""
                    INSERT INTO sc_platform_sku(id,sku_code,spu_id,sku_name,fulfillment_type,face_value,
                      currency,result_schema_code,result_schema_version,status,version,
                      suggested_sale_price_rule_json,created_at,updated_at)
                    VALUES (?, ?, ?, '历史规格','VOUCHER_CODE',10000,'CNY','STD_RESULT',1,?,7,
                      '{"mode":"FIXED","fixedPriceCents":10000}',NOW(3),NOW(3))
                    """, child[0], "SKU_MIG_" + child[0], child[1], child[2]);
        }
        // 当前已发布价9000与未发布身份草稿13000刻意不同；升级不得隐式发布遗留草稿。
        jdbc.update("""
                INSERT INTO sc_supplier_offer(id,offer_no,offer_code,supplier_id,platform_sku_id,
                  current_version_id,status,price_mode,draft_unit_price,external_sku_code,created_at,updated_at)
                VALUES (1,'OFR_MIG_1','OFR_MIG_1',1,11,1,10,'FIXED',13000,'DRAFT_EXT',NOW(3),NOW(3)),
                       (2,'OFR_MIG_2','OFR_MIG_2',2,11,NULL,20,'FIXED',8000,'SUSP_EXT',NOW(3),NOW(3))
                """);
        jdbc.update("""
                INSERT INTO sc_supplier_offer_version(id,offer_id,version_no,external_sku_code,
                  supplier_settlement_unit_price,currency,connector_version_id,inventory_source_id,
                  min_quantity,max_quantity,quantity_step,primary_capability_code,completion_mode,
                  create_idempotency_mode,unknown_result_policy,partial_delivery_mode,result_multiplicity,
                  fulfillment_config_schema_version,fulfillment_config_json,valid_from,
                  publish_reason,published_by,published_at,created_at)
                VALUES (1,1,1,'LIVE_EXT',9000,'CNY',31,41,1,100,1,'ISSUE_ASSET','SYNCHRONOUS',
                  'DEDUP_ONLY','MANUAL','FORBIDDEN','SINGLE',1,'{}',NOW(3),'历史发布',1,NOW(3),NOW(3))
                """);
        jdbc.update("""
                INSERT INTO sc_b_order(b_order_no,fulfillment_request_id,order_id,attempt_no,supplier_id,
                  offer_id,offer_version_id,connector_version_id,inventory_source_id,billno,idempotency_key,
                  requested_quantity,supplier_settlement_unit_price,expected_supplier_settlement_amount,
                  currency,fulfillment_status,settlement_status,created_at,updated_at)
                VALUES ('BO_MIG',1,1,1,1,1,1,31,41,'BILL_MIG','KEY_MIG',1,9000,9000,'CNY',40,10,NOW(3),NOW(3))
                """);
        jdbc.update("""
                INSERT INTO sc_standard_pricing_quote(quote_token,source_system,external_tenant_id,
                  buyer_id,project_id,listing_id,platform_sku_id,platform_sku_code,project_pricing_version_id,
                  buyer_order_no,quantity,distribution_unit_price_cents,sales_unit_price_cents,
                  product_subtotal_cents,service_fee_cents,user_payable_amount_cents,tax_metadata_json,status,created_at)
                VALUES ('QUOTE_MIG','TEST','TEST',1,1,1,11,'SKU_MIG_11',99,'ORDER_MIG',1,9400,9700,
                  9700,200,9900,'{}','ISSUED',NOW(3))
                """);
        Map<String, List<Map<String, Object>>> frozen = Map.of(
                "sc_platform_spu", jdbc.queryForList("SELECT * FROM sc_platform_spu ORDER BY id"),
                "sc_supplier_offer", jdbc.queryForList("SELECT * FROM sc_supplier_offer ORDER BY id"),
                "sc_supplier_offer_version", jdbc.queryForList("SELECT * FROM sc_supplier_offer_version ORDER BY id"),
                "sc_b_order", jdbc.queryForList("SELECT * FROM sc_b_order ORDER BY id"),
                "sc_standard_pricing_quote", jdbc.queryForList("SELECT * FROM sc_standard_pricing_quote ORDER BY id"));

        migrate(null);
        assertSku(jdbc, 11, 20, "MANUAL_UNSHELVE", "MANUAL", 8);
        assertSku(jdbc, 12, 20, "MANUAL_UNSHELVE", "MANUAL", 8);
        assertSku(jdbc, 13, 20, "MANUAL_UNSHELVE", "MANUAL", 7);
        assertSku(jdbc, 14, 90, null, null, 7);
        assertSku(jdbc, 21, 20, "SYSTEM_UNSHELVE", "LEGACY_PARENT_BLOCKED", 8);
        assertSku(jdbc, 31, 20, "SYSTEM_UNSHELVE", "LEGACY_PARENT_BLOCKED", 8);
        assertSku(jdbc, 32, 0, null, null, 7);
        assertSku(jdbc, 41, 10, null, null, 7);
        assertSku(jdbc, 42, 20, "MANUAL_UNSHELVE", "MANUAL", 7);
        assertSku(jdbc, 51, 90, null, null, 7);
        for (var entry : frozen.entrySet()) {
            List<Map<String, Object>> after = jdbc.queryForList("SELECT * FROM " + entry.getKey() + " ORDER BY id");
            if (entry.getKey().startsWith("sc_supplier_offer")) {
                after.forEach(row -> assertThat(row.remove("commercial_revision")).isNull());
            }
            if (entry.getKey().equals("sc_platform_spu")) {
                for (var row : after) {
                    // 078 只回填未归档父商品；夹具中的旧 SKU 均未开启限购。
                    Boolean expectedEnabled = Long.valueOf(5).equals(row.get("id")) ? null : Boolean.FALSE;
                    assertThat(row).containsKeys("order_limit_enabled", "order_limit_quantity",
                            "user_limit_enabled", "user_limit_period", "user_limit_quantity");
                    assertThat(row.remove("order_limit_enabled")).isEqualTo(expectedEnabled);
                    assertThat(row.remove("user_limit_enabled")).isEqualTo(expectedEnabled);
                    assertThat(row.remove("order_limit_quantity")).isNull();
                    assertThat(row.remove("user_limit_period")).isNull();
                    assertThat(row.remove("user_limit_quantity")).isNull();
                }
            }
            assertThat(after).as("历史事实逐字段不变：%s", entry.getKey()).isEqualTo(entry.getValue());
        }
        List<Map<String, Object>> upgraded = jdbc.queryForList("SELECT * FROM sc_platform_sku ORDER BY id");
        migrate(null);
        assertThat(jdbc.queryForList("SELECT * FROM sc_platform_sku ORDER BY id")).isEqualTo(upgraded);
        assertMasterChangeSetsApplied(jdbc);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE()
                  AND TABLE_NAME='sc_supplier_offer_version' AND IS_NULLABLE='NO'
                  AND COLUMN_NAME IN ('connector_version_id','inventory_source_id','fulfillment_config_json')
                """, Long.class)).isEqualTo(3L);
    }

    private static void assertSku(JdbcTemplate jdbc, long id, int status, String mode, String reason, long version) {
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM sc_platform_sku WHERE id=?", id);
        assertThat(((Number) row.get("status")).intValue()).isEqualTo(status);
        assertThat(row.get("unshelve_mode")).isEqualTo(mode);
        assertThat(row.get("unshelve_reason")).isEqualTo(reason);
        assertThat(((Number) row.get("version")).longValue()).isEqualTo(version);
    }

    private static void migrate(Integer count) throws Exception {
        try (var connection = MYSQL.createConnection(""); var resources = new ClassLoaderResourceAccessor()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (Liquibase liquibase = new Liquibase("db/changelog/db.changelog-master.yaml", resources, database)) {
                if (count == null) liquibase.update(new Contexts(), new LabelExpression());
                else liquibase.update(count, new Contexts(), new LabelExpression());
            }
        }
    }
}
