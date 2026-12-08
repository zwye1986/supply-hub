package com.aifuli.module.supplychain.infrastructure.configuration;

import com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentAssetStatus;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.MySQLContainer;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.aifuli.module.supplychain.testsupport.LiquibaseLedgerAssertions.assertMasterChangeSetsApplied;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SupplyChainLiquibaseIntegrationTest {

    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain")
            .withUsername("supply_chain")
            .withPassword("supply_chain");

    private static final String EXTERNAL_JDBC_URL =
            System.getProperty("supply-chain.test.jdbc-url");

    @BeforeAll
    static void startContainer() {
        if (EXTERNAL_JDBC_URL == null) {
            MYSQL.start();
        }
    }

    @AfterAll
    static void stopContainer() {
        if (EXTERNAL_JDBC_URL == null && MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Test
    void migratesAnEmptyDatabaseAndIsIdempotentOnSecondStartup() throws Exception {
        DatabaseSnapshot firstStartup;
        try (ConfigurableApplicationContext firstContext = applicationContext()) {
            var dataSource = firstContext.getBean("supplyChainDataSource", DataSource.class);
            assertMasterChangeSetsApplied(new JdbcTemplate(dataSource));
            firstStartup = snapshot(dataSource);
        }

        assertThat(firstStartup.tableNames())
                .contains("sc_buyer", "sc_supply_chain_order", "sc_timer_task",
                        "sc_sensitive_access_audit", "sc_instore_entry_credential",
                        "sc_buyer_project", "sc_project_capability",
                        "sc_project_application", "sc_project_app_credential_version",
                        "sc_project_auth_nonce",                         "sc_supplier_contact", "sc_supplier_delivery_region",
                        "sc_supplier_supply_scope",
                        "sc_supplier_supply_scope_mode", "sc_supplier_integration_mode",
                        "sc_supplier_file_ref", "sc_buyer_contact", "sc_buyer_product",
                        "sc_project_listing", "sc_platform_settlement_price_version",
                        "sc_platform_sku_pricing", "sc_platform_sku_pricing_version",
                        "sc_buyer_sku_pricing", "sc_buyer_sku_pricing_version",
                        "sc_project_sku_pricing", "sc_project_sku_pricing_version",
                        "sc_standard_pricing_quote",
                        "sc_supplier_settlement_account", "sc_supplier_settlement_ledger",
                        "sc_supplier_invoice", "sc_buyer_invoice", "sc_product_type",
                        "sc_std_routing_rule", "sc_std_routing_rule_scope", "sc_std_routing_candidate",
                        "sc_supplier_sku_daily_quota", "sc_recharge_frequency_queue",
                        "sc_recharge_frequency_entry", "sc_recharge_frequency_action_audit",
                        "sc_order_no_sequence", "sc_order_no_segment", "sc_fulfillment_case_action",
                        "sc_movie_pricing_template", "sc_movie_pricing_template_version",
                        "sc_movie_pricing_expression_rule", "sc_movie_project_pricing",
                        "sc_movie_project_pricing_version")
                .doesNotContain("sc_inventory_asset", "sc_supply_reservation",
                        "sc_standard_product_routing_rule", "sc_standard_product_routing_candidate",
                        "sc_movie_pricing_rule");
        assertThat(firstStartup.columnNames())
                .contains("sc_sensitive_access_audit.project_id",
                        "sc_sensitive_access_audit.order_no",
                        "sc_sensitive_access_audit.app_key_version",
                        "sc_instore_channel_user_binding.source_system",
                        "sc_instore_channel_user_binding.external_tenant_id",
                        "sc_instore_channel_user_binding.project_id",
                        "sc_instore_channel_order.source_system",
                        "sc_instore_channel_order.external_tenant_id",
                        "sc_instore_channel_order.project_id",
                        "sc_instore_channel_order.cashier_profile_version_id",
                        "sc_instore_entry_credential.project_id",
                        "sc_instore_entry_credential.member_profile_version_id",
                        "sc_instore_entry_credential.company_code",
                        "sc_instore_entry_credential.revoked_at",
                        "sc_instore_entry_credential.revoke_reason",
                        "sc_buyer_integration_profile.project_id",
                        "sc_buyer_integration_capability.source_system",
                        "sc_buyer_integration_capability.external_tenant_id",
                        "sc_outbox_event.version",
                        "sc_supplier.credit_code",
                        "sc_supplier_offer.supply_scope_id",
                        "sc_supplier_offer.commercial_revision",
                        "sc_supplier_offer_version.commercial_revision",
                        "sc_platform_sku.unshelve_mode",
                        "sc_platform_sku.unshelve_reason",
                        "sc_buyer.parent_buyer_id",
                        "sc_buyer_project.settlement_party_type",
                        "sc_supplier_supply_scope.sellable_category",
                        "sc_platform_spu.product_classification",
                        "sc_platform_spu.secondary_category_ids",
                        "sc_platform_spu.slider_image_urls",
                        "sc_platform_spu.delivery_type",
                        "sc_platform_spu.min_quantity",
                        "sc_platform_sku.suggested_sale_price",
                        "sc_platform_sku.suggested_sale_price_rule_json",
                        "sc_platform_sku.user_limit_enabled",
                        "sc_platform_sku.user_limit_period",
                        "sc_platform_sku.user_limit_quantity",
                        "sc_platform_sku.order_limit_enabled",
                        "sc_platform_sku.phone_bind_limit_enabled",
                        "sc_platform_sku.phone_bind_limit_period",
                        "sc_platform_sku.phone_bind_limit_quantity",
                        "sc_platform_sku.sku_inventory",
                        "sc_supplier_offer.stability_score",
                        "sc_supplier_offer.timeliness_score",
                        "sc_supplier_routing_policy.stability_weight",
                        "sc_supplier_routing_policy.price_weight",
                        "sc_supplier_routing_policy.timeliness_weight",
                        "sc_supplier_routing_policy_version.stability_weight",
                        "sc_supplier_routing_policy_version.price_weight",
                        "sc_supplier_routing_policy_version.timeliness_weight",
                        "sc_std_routing_rule.product_mode",
                        "sc_supply_chain_order.project_code_snapshot",
                        "sc_supply_chain_order.project_name_snapshot",
                        "sc_std_routing_rule.rule_code",
                        "sc_std_routing_rule.route_mode",
                        "sc_std_routing_rule_scope.scope_kind",
                        "sc_std_routing_candidate.candidate_priority",
                        "sc_supplier_sku_daily_quota.daily_limit",
                        "sc_platform_sku.main_image_url",
                        "sc_platform_sku.detail_image_urls",
                        "sc_platform_sku.description",
                        "sc_product_category.product_type",
                        "sc_product_category.description",
                        "sc_product_category.type_codes",
                        "sc_fulfillment_acceptance_receipt.project_id",
                        "sc_supply_chain_order.project_id",
                        "sc_supply_chain_order.pricing_quote_id",
                        "sc_supply_chain_order.pricing_version_id",
                        "sc_supply_chain_order.sales_unit_price_cents",
                        "sc_supply_chain_order.product_subtotal_cents",
                        "sc_supply_chain_order.service_fee_cents",
                        "sc_supply_chain_order.user_payable_amount_cents",
                        "sc_supply_chain_order.refundable_service_fee_cents",
                        "sc_supply_chain_order.tax_metadata_json",
                        "sc_platform_sku_pricing_version.effective_config_json",
                        "sc_buyer_sku_pricing_version.platform_pricing_version_id",
                        "sc_buyer_sku_pricing_version.override_json",
                        "sc_buyer_sku_pricing_version.effective_config_json",
                        "sc_supply_chain_order.fulfillment_account_value",
                        "sc_product_category.visible",
                        "sc_recharge_frequency_queue.mobile_digest",
                        "sc_recharge_frequency_queue.holder_entry_id",
                        "sc_recharge_frequency_queue.occupied_alert_active",
                        "sc_recharge_frequency_queue.backlog_alert_active",
                        "sc_recharge_frequency_queue.last_occupied_alert_at",
                        "sc_recharge_frequency_queue.last_backlog_alert_at",
                        "sc_recharge_frequency_entry.enqueue_sequence",
                        "sc_recharge_frequency_entry.dispatch_phase",
                        "sc_recharge_frequency_action_audit.request_fingerprint",
                        "sc_recharge_frequency_action_audit.operator_user_id",
                        "sc_fulfillment_acceptance_receipt.fingerprint_version",
                        "sc_fulfillment_acceptance_receipt.target_schema_version",
                        "sc_fulfillment_acceptance_receipt.platform_sku_id",
                        "sc_fulfillment_acceptance_receipt.requested_platform_sku_code",
                        "sc_fulfillment_acceptance_receipt.pricing_quote_id",
                        "sc_fulfillment_acceptance_receipt.standard_project_key",
                        "sc_fulfillment_acceptance_receipt.legacy_buyer_key",
                        "sc_supply_chain_order.fulfillment_account_type",
                        "sc_supply_chain_order.remark",
                        "sc_supply_chain_order.standard_project_key",
                        "sc_supply_chain_order.legacy_buyer_key",
                        "sc_order_no_sequence.last_reserved_value",
                        "sc_order_no_segment.owner_id",
                        "sc_b_order.terminal_reason_code",
                        "sc_fulfillment_call_log.evidence_ciphertext",
                        "sc_fulfillment_operation.side_effect_free",
                        "sc_fulfillment_case_action.request_fingerprint",
                        "sc_buyer_project.settlement_buyer_id",
                        "sc_fulfillment_request.settlement_buyer_id",
                        "sc_fulfillment_case_action.target_b_order_id",
                        "sc_fulfillment_case_action.target_operation_no",
                        "sc_fulfillment_case_action.target_routing_round_id",
                        "sc_fulfillment_case_action.resolution_source",
                        "sc_fulfillment_case_action.resolution_snapshot_schema_version",
                        "sc_fulfillment_case_action.resolution_snapshot_json",
                        "sc_fulfillment_case_action.completed_at",
                        "sc_platform_spu.order_limit_enabled", "sc_platform_spu.order_limit_quantity",
                        "sc_platform_spu.user_limit_enabled", "sc_platform_spu.user_limit_period", "sc_platform_spu.user_limit_quantity")
                .doesNotContain("sc_standard_pricing_quote.buyer_user_id",
                        "sc_fulfillment_acceptance_receipt.buyer_user_id",
                        "sc_fulfillment_asset.buyer_user_id");
        assertThat(firstStartup.projectAuthNonceColumnDefinitions()).containsExactly(
                "app_id:VARCHAR:128:-:NO",
                "nonce:VARCHAR:128:-:NO",
                "created_at:DATETIME:-:3:NO",
                "expire_at:DATETIME:-:3:NO");
        assertThat(firstStartup.projectAuthNoncePrimaryKeyColumns())
                .containsExactly("app_id", "nonce");
        assertThat(firstStartup.uniqueIndexes())
                .contains("sc_instore_payment_flow.uk_sc_instore_flow_order",
                        "sc_instore_channel_user_binding.uk_sc_instore_user_binding_project",
                        "sc_brand.uk_sc_brand_name",
                        "sc_product_category.uk_sc_category_live_parent_name",
                        "sc_product_type.uk_sc_product_type_name",
                        "sc_platform_sku_pricing_version.uk_sc_platform_sku_pricing_version",
                        "sc_buyer_sku_pricing.uk_sc_buyer_sku_pricing_product",
                        "sc_project_sku_pricing.uk_sc_project_sku_pricing_listing",
                        "sc_standard_pricing_quote.uk_sc_standard_quote_token",
                        "sc_standard_pricing_quote.uk_sc_standard_quote_project_order",
                        "sc_std_routing_rule.uk_sc_std_rule_code",
                        "sc_std_routing_rule_scope.uk_sc_std_rule_scope",
                        "sc_std_routing_candidate.uk_sc_std_candidate_supplier",
                        "sc_supplier_sku_daily_quota.uk_sc_supplier_sku_daily_quota",
                        "sc_recharge_frequency_queue.uk_sc_recharge_frequency_queue_identity",
                        "sc_recharge_frequency_entry.uk_sc_recharge_frequency_entry_order",
                        "sc_recharge_frequency_entry.uk_sc_recharge_frequency_entry_sequence",
                        "sc_recharge_frequency_action_audit.uk_sc_recharge_frequency_action_no",
                        "sc_fulfillment_acceptance_receipt.uk_sc_fulfillment_receipt_project",
                        "sc_fulfillment_acceptance_receipt.uk_sc_fulfillment_receipt_legacy",
                        "sc_supply_chain_order.uk_sc_order_project_key",
                        "sc_supply_chain_order.uk_sc_order_legacy_key",
                        "sc_supplier_merchant_quota.uk_sc_merchant_quota_identity",
                        "sc_supplier_merchant_call_lease.uk_sc_merchant_call_operation",
                        "sc_movie_pricing_template.uk_sc_movie_pricing_template_code",
                        "sc_movie_pricing_template.uk_sc_movie_pricing_template_scope",
                        "sc_movie_pricing_template_version.uk_sc_movie_pricing_version_no",
                        "sc_movie_pricing_expression_rule.uk_sc_movie_expr_rule_code",
                        "sc_movie_pricing_expression_rule.uk_sc_movie_expr_rule_priority",
                        "sc_movie_project_pricing.uk_sc_movie_project_pricing_listing",
                        "sc_movie_project_pricing_version.uk_sc_movie_project_pricing_version_no");
        assertThat(firstStartup.indexes())
                .contains("sc_buyer.idx_sc_buyer_parent_created",
                        "sc_product_category.idx_sc_category_product_type",
                        "sc_supply_chain_order.idx_sc_order_phone_bind_limit",
                        "sc_supply_chain_order.idx_sc_order_supplier_sku_day",
                        "sc_recharge_frequency_queue.idx_sc_recharge_frequency_queue_check",
                        "sc_recharge_frequency_entry.idx_sc_recharge_frequency_entry_head",
                        "sc_recharge_frequency_entry.idx_sc_recharge_frequency_entry_owner_time",
                        "sc_recharge_frequency_entry.idx_sc_recharge_frequency_entry_time",
                        "sc_recharge_frequency_action_audit.idx_sc_recharge_frequency_action_queue_time",
                        "sc_movie_project_pricing.idx_sc_movie_project_pricing_project_sku");
        assertThat(firstStartup.collations()).containsOnly("utf8mb4_0900_ai_ci");
        assertThat(firstStartup.importedKeys()).isEmpty();
        assertThat(firstStartup.duplicateChangeSets()).isEmpty();

        try (ConfigurableApplicationContext secondContext = applicationContext()) {
            DatabaseSnapshot secondStartup = snapshot(
                    secondContext.getBean("supplyChainDataSource", DataSource.class));
            assertThat(secondStartup.tableNames()).containsExactlyElementsOf(firstStartup.tableNames());
            assertThat(secondStartup.changeSetCount()).isEqualTo(firstStartup.changeSetCount());
            assertThat(secondStartup.duplicateChangeSets()).isEmpty();
            assertThat(secondStartup.changeSetChecksums()).containsExactlyElementsOf(firstStartup.changeSetChecksums());
        }
    }

    /**
     * 锁定供应链连接会话、数据库时钟与全部时间列的新契约。
     * 设计见
     * {@code docs/superpowers/specs/2026-09-04-supply-chain-database-local-time-design.md#6-验收标准}。
     */
    @Test
    void usesShanghaiDatabaseClockAndDatetime3Columns() throws SQLException {
        try (ConfigurableApplicationContext context = applicationContext()) {
            SupplyChainDatabaseClock databaseClock = context.getBean(SupplyChainDatabaseClock.class);
            Instant before = Instant.now().minusSeconds(1);
            Instant databaseNow = databaseClock.toInstant(databaseClock.now());
            Instant after = Instant.now().plusSeconds(1);
            assertThat(databaseNow).isBetween(before, after);

            DataSource dataSource = context.getBean("supplyChainDataSource", DataSource.class);
            try (Connection connection = dataSource.getConnection()) {
                assertThat(queryLong(connection,
                        "SELECT TIMESTAMPDIFF(SECOND, UTC_TIMESTAMP(), CURRENT_TIMESTAMP())"))
                        .isEqualTo(28_800L);
                // 先列出缺少时区语义的具体字段，避免总数断言掩盖新增列的契约缺失。
                assertThat(queryStrings(connection, """
                        SELECT CONCAT(TABLE_NAME, '.', COLUMN_NAME)
                        FROM information_schema.COLUMNS
                        WHERE TABLE_SCHEMA = DATABASE()
                          AND TABLE_NAME LIKE 'sc\\_%'
                          AND DATA_TYPE = 'datetime'
                          AND COLUMN_COMMENT NOT LIKE '%Asia/Shanghai%'
                        ORDER BY TABLE_NAME, ORDINAL_POSITION
                        """)).isEmpty();
                assertThat(queryLong(connection, """
                        SELECT COUNT(DISTINCT TABLE_NAME)
                        FROM information_schema.COLUMNS
                        WHERE TABLE_SCHEMA = DATABASE()
                          AND TABLE_NAME LIKE 'sc\\_%'
                        """)).isEqualTo(148L);
                // 075 两张外呼表增加三个时间列，076 项目类型关联表没有时间列。
                assertThat(queryLong(connection, """
                        SELECT COUNT(*)
                        FROM information_schema.COLUMNS
                        WHERE TABLE_SCHEMA = DATABASE()
                          AND TABLE_NAME LIKE 'sc\\_%'
                          AND DATA_TYPE = 'datetime'
                        """)).isEqualTo(360L);
                assertThat(queryLong(connection, """
                        SELECT COUNT(*)
                        FROM information_schema.COLUMNS
                        WHERE TABLE_SCHEMA = DATABASE()
                          AND TABLE_NAME LIKE 'sc\\_%'
                          AND DATA_TYPE = 'datetime'
                          AND DATETIME_PRECISION <> 3
                        """)).isZero();
                assertThat(queryLong(connection, """
                        SELECT COUNT(*)
                        FROM information_schema.COLUMNS
                        WHERE TABLE_SCHEMA = DATABASE()
                          AND TABLE_NAME LIKE 'sc\\_%'
                          AND DATA_TYPE = 'datetime'
                          AND UPPER(COLUMN_COMMENT) LIKE '%UTC%'
                        """)).isZero();
            }
        }
    }

    /**
     * 040 将 {@code sc_fulfillment_asset.lifecycle_status} 与 {@link FulfillmentAssetStatus} 对齐，允许 50 已过期。
     */
    @Test
    void fulfillmentAssetLifecycleStatusAllowsExpiredAndRejectsUnknown() throws Exception {
        try (ConfigurableApplicationContext context = applicationContext()) {
            DataSource dataSource = context.getBean("supplyChainDataSource", DataSource.class);
            try (Connection connection = dataSource.getConnection()) {
                List<String> comments = queryStrings(connection, """
                        SELECT COLUMN_COMMENT
                        FROM information_schema.COLUMNS
                        WHERE TABLE_SCHEMA = DATABASE()
                          AND TABLE_NAME = 'sc_fulfillment_asset'
                          AND COLUMN_NAME = 'lifecycle_status'
                        """);
                assertThat(comments).hasSize(1);
                assertThat(comments.get(0)).contains("50已过期");

                List<String> checkClauses = queryStrings(connection, """
                        SELECT CHECK_CLAUSE
                        FROM information_schema.CHECK_CONSTRAINTS
                        WHERE CONSTRAINT_SCHEMA = DATABASE()
                          AND CONSTRAINT_NAME = 'ck_sc_fulfillment_asset_status'
                        """);
                assertThat(checkClauses).hasSize(1);
                assertThat(checkClauses.get(0)).contains("50");

                try (PreparedStatement insertExpired = connection.prepareStatement("""
                        INSERT INTO sc_fulfillment_asset (
                            asset_no, fulfillment_request_id, b_order_id, operation_id, supplier_id, buyer_id,
                            sequence_no, unit_quantity, asset_type, encrypted_payload, masked_value,
                            fingerprint, key_version, lifecycle_status, version, created_at, updated_at)
                        VALUES ('FA_IT_EXPIRED_50', 1, 1, 1, 1, 1, 1, 1, 'VOUCHER_CODE', ?, '****',
                            ?, '1', ?, 0, CURRENT_TIMESTAMP(3), CURRENT_TIMESTAMP(3))
                        """)) {
                    insertExpired.setBytes(1, new byte[]{1});
                    insertExpired.setBytes(2, new byte[32]);
                    insertExpired.setShort(3, FulfillmentAssetStatus.EXPIRED.getCode());
                    assertThat(insertExpired.executeUpdate()).isEqualTo(1);
                }

                try (PreparedStatement insertInvalid = connection.prepareStatement("""
                        INSERT INTO sc_fulfillment_asset (
                            asset_no, fulfillment_request_id, b_order_id, operation_id, supplier_id, buyer_id,
                            sequence_no, unit_quantity, asset_type, encrypted_payload, masked_value,
                            fingerprint, key_version, lifecycle_status, version, created_at, updated_at)
                        VALUES ('FA_IT_INVALID_60', 1, 1, 1, 1, 1, 2, 1, 'VOUCHER_CODE', ?, '****',
                            ?, '1', 60, 0, CURRENT_TIMESTAMP(3), CURRENT_TIMESTAMP(3))
                        """)) {
                    insertInvalid.setBytes(1, new byte[]{2});
                    byte[] fingerprint = new byte[32];
                    fingerprint[0] = 2;
                    insertInvalid.setBytes(2, fingerprint);
                    assertThatThrownBy(insertInvalid::executeUpdate).isInstanceOf(SQLException.class);
                }
            }
        }
    }

    private ConfigurableApplicationContext applicationContext() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("aifuli.supply-chain.enabled", true);
        properties.put("aifuli.supply-chain.datasource.url", jdbcUrl());
        properties.put("aifuli.supply-chain.datasource.username", username());
        properties.put("aifuli.supply-chain.datasource.password", password());
        properties.put("aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver");
        return new SpringApplicationBuilder(SupplyChainDataSourceConfiguration.class)
                .web(WebApplicationType.NONE)
                .properties(properties)
                .run();
    }

    private static String jdbcUrl() {
        return EXTERNAL_JDBC_URL != null ? EXTERNAL_JDBC_URL : MYSQL.getJdbcUrl();
    }

    private static String username() {
        return EXTERNAL_JDBC_URL != null
                ? System.getProperty("supply-chain.test.jdbc-username", "root")
                : MYSQL.getUsername();
    }

    private static String password() {
        return EXTERNAL_JDBC_URL != null
                ? System.getProperty("supply-chain.test.jdbc-password", "")
                : MYSQL.getPassword();
    }

    private DatabaseSnapshot snapshot(DataSource dataSource) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            List<String> tableNames = queryStrings(connection, """
                    SELECT LOWER(TABLE_NAME)
                    FROM information_schema.TABLES
                    WHERE TABLE_SCHEMA = DATABASE()
                      AND TABLE_NAME NOT IN ('DATABASECHANGELOG', 'DATABASECHANGELOGLOCK')
                    ORDER BY TABLE_NAME
                    """);
            List<String> columnNames = queryStrings(connection, """
                    SELECT CONCAT(LOWER(TABLE_NAME), '.', LOWER(COLUMN_NAME))
                    FROM information_schema.COLUMNS
                    WHERE TABLE_SCHEMA = DATABASE()
                    ORDER BY TABLE_NAME, ORDINAL_POSITION
                    """);
            // Schema 019 防重放表契约：列类型、长度/毫秒精度、非空性及复合主键顺序必须精确稳定。
            // 详见 docs/superpowers/specs/2026-08-23-project-app-auth-design.md#64-noncestore-mysql-防重放。
            List<String> projectAuthNonceColumnDefinitions = queryStrings(connection, """
                    SELECT CONCAT(
                            LOWER(COLUMN_NAME), ':', UPPER(DATA_TYPE), ':',
                            COALESCE(CAST(CHARACTER_MAXIMUM_LENGTH AS CHAR), '-'), ':',
                            COALESCE(CAST(DATETIME_PRECISION AS CHAR), '-'), ':',
                            UPPER(IS_NULLABLE))
                    FROM information_schema.COLUMNS
                    WHERE TABLE_SCHEMA = DATABASE()
                      AND TABLE_NAME = 'sc_project_auth_nonce'
                    ORDER BY ORDINAL_POSITION
                    """);
            List<String> projectAuthNoncePrimaryKeyColumns = queryStrings(connection, """
                    SELECT LOWER(COLUMN_NAME)
                    FROM information_schema.KEY_COLUMN_USAGE
                    WHERE CONSTRAINT_SCHEMA = DATABASE()
                      AND TABLE_NAME = 'sc_project_auth_nonce'
                      AND CONSTRAINT_NAME = 'PRIMARY'
                    ORDER BY ORDINAL_POSITION
                    """);
            List<String> uniqueIndexes = queryStrings(connection, """
                    SELECT DISTINCT CONCAT(LOWER(TABLE_NAME), '.', LOWER(INDEX_NAME)) AS index_name
                    FROM information_schema.STATISTICS
                    WHERE TABLE_SCHEMA = DATABASE()
                      AND NON_UNIQUE = 0
                    ORDER BY index_name
                    """);
            List<String> indexes = queryStrings(connection, """
                    SELECT DISTINCT CONCAT(LOWER(TABLE_NAME), '.', LOWER(INDEX_NAME)) AS index_name
                    FROM information_schema.STATISTICS
                    WHERE TABLE_SCHEMA = DATABASE()
                    ORDER BY index_name
                    """);
            List<String> collations = queryStrings(connection, """
                    SELECT DISTINCT TABLE_COLLATION
                    FROM information_schema.TABLES
                    WHERE TABLE_SCHEMA = DATABASE()
                      AND TABLE_NAME NOT IN ('DATABASECHANGELOG', 'DATABASECHANGELOGLOCK')
                    """);
            List<String> importedKeys = queryStrings(connection, """
                    SELECT CONSTRAINT_NAME
                    FROM information_schema.REFERENTIAL_CONSTRAINTS
                    WHERE CONSTRAINT_SCHEMA = DATABASE()
                    """);
            List<String> duplicateChangeSets = queryStrings(connection, """
                    SELECT CONCAT(ID, ':', AUTHOR, ':', FILENAME)
                    FROM DATABASECHANGELOG
                    GROUP BY ID, AUTHOR, FILENAME
                    HAVING COUNT(*) > 1
                    """);
            List<String> changeSetChecksums = queryStrings(connection,
                    "SELECT CONCAT(ID, ':', MD5SUM) FROM DATABASECHANGELOG ORDER BY ORDEREXECUTED");
            long changeSetCount = queryLong(connection, "SELECT COUNT(*) FROM DATABASECHANGELOG");
            return new DatabaseSnapshot(tableNames, columnNames,
                    projectAuthNonceColumnDefinitions, projectAuthNoncePrimaryKeyColumns, uniqueIndexes,
                    indexes,
                    collations, importedKeys,
                    duplicateChangeSets, changeSetChecksums, changeSetCount);
        }
    }

    private static List<String> queryStrings(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet resultSet = statement.executeQuery()) {
            List<String> results = new java.util.ArrayList<>();
            while (resultSet.next()) {
                results.add(resultSet.getString(1));
            }
            return results;
        }
    }

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet resultSet = statement.executeQuery()) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getLong(1);
        }
    }

    private record DatabaseSnapshot(
            List<String> tableNames,
            List<String> columnNames,
            List<String> projectAuthNonceColumnDefinitions,
            List<String> projectAuthNoncePrimaryKeyColumns,
            List<String> uniqueIndexes,
            List<String> indexes,
            List<String> collations,
            List<String> importedKeys,
            List<String> duplicateChangeSets,
            List<String> changeSetChecksums,
            long changeSetCount) {
    }

}
