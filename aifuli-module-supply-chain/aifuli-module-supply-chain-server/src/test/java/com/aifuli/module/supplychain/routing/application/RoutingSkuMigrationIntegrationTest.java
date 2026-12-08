package com.aifuli.module.supplychain.routing.application;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Arrays;
import java.util.List;

import static com.aifuli.module.supplychain.testsupport.LiquibaseLedgerAssertions.assertMasterChangeSetsApplied;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 在可销毁 MySQL 中验证 SKU 范围与版本权重的增量约束，不连接外部 JDBC。
 * 设计见 docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#3-数据模型与增量迁移。
 */
@Testcontainers
class RoutingSkuMigrationIntegrationTest {

    // 001～071 含两项历史追加变更；从真实已注册清单升级，而非手工拼旧表。
    private static final int CHANGESETS_THROUGH_071 = 73;
    private static final String MASTER = "db/changelog/db.changelog-master.yaml";

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain").withUsername("root").withPassword("test");

    @Test
    void freshDatabaseHasOneDefaultFrozenSeedWeightsAndEnforcedConstraints() throws Exception {
        JdbcTemplate jdbc = createSchema("routing_fresh");
        migrate("routing_fresh", null);
        assertSeed(jdbc);
        long ruleId = jdbc.queryForObject("SELECT id FROM sc_std_routing_rule", Long.class);
        long versionId = jdbc.queryForObject("SELECT id FROM sc_supplier_routing_policy_version", Long.class);
        assertThat(jdbc.queryForObject("SELECT product_mode FROM sc_std_routing_rule", String.class))
                .isEqualTo("ALL");
        jdbc.update("UPDATE sc_std_routing_rule SET product_mode=? WHERE id=?", "SPECIFIED", ruleId);
        assertThatThrownBy(() -> jdbc.update("UPDATE sc_std_routing_rule SET product_mode=? WHERE id=?",
                "SPU", ruleId)).isInstanceOf(DataAccessException.class);
        jdbc.update("INSERT INTO sc_std_routing_rule_scope(rule_id,scope_kind,scope_code,created_at) "
                + "VALUES (?,?,?,NOW(3)),(?,?,?,NOW(3))", ruleId, "PLATFORM_SKU", "SKU_A",
                ruleId, "PLATFORM_SKU", "SKU_B");
        assertThat(jdbc.queryForList("SELECT scope_code FROM sc_std_routing_rule_scope ORDER BY scope_code",
                String.class)).containsExactly("SKU_A", "SKU_B");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO sc_std_routing_rule_scope"
                + "(rule_id,scope_kind,scope_code,created_at) VALUES (?,?,?,NOW(3))",
                ruleId, "PLATFORM_SKU", "SKU_A")).isInstanceOf(DataAccessException.class);
        for (String kind : List.of("DISTRIBUTOR", "PROJECT", "PRODUCT_TYPE")) {
            jdbc.update("INSERT INTO sc_std_routing_rule_scope(rule_id,scope_kind,scope_code,created_at) "
                    + "VALUES (?,?,?,NOW(3))", ruleId, kind, "LEGACY_CODE");
        }
        for (Integer[] weights : List.of(new Integer[]{null, 30, 70}, new Integer[]{40, null, 60},
                new Integer[]{40, 60, null}, new Integer[]{-1, 50, 51}, new Integer[]{101, 0, -1},
                new Integer[]{40, 30, 29})) {
            assertThatThrownBy(() -> updateWeights(jdbc, versionId, weights))
                    .as("非法权重 %s", Arrays.toString(weights)).isInstanceOf(DataAccessException.class);
        }
        for (Integer[] weights : List.of(new Integer[]{60, 20, 20}, new Integer[]{0, 0, 100},
                new Integer[]{100, 0, 0}, new Integer[]{null, null, null})) {
            updateWeights(jdbc, versionId, weights);
            assertThat(jdbc.queryForMap("SELECT stability_weight,price_weight,timeliness_weight "
                    + "FROM sc_supplier_routing_policy_version WHERE id=?", versionId).values())
                    .containsExactly(weights);
        }
        migrate("routing_fresh", null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_std_routing_rule", Long.class)).isEqualTo(1L);
        // 已执行的迁移不在第二次启动时用种子值覆盖历史未知值。
        assertThat(jdbc.queryForObject("SELECT stability_weight FROM sc_supplier_routing_policy_version",
                Integer.class)).isNull();
    }

    @ParameterizedTest
    @EnumSource(SeedMutation.class)
    void upgrades071WithoutInventingHistoricalWeights(SeedMutation mutation) throws Exception {
        String schema = "routing_upgrade_" + mutation.name().toLowerCase(java.util.Locale.ROOT);
        JdbcTemplate jdbc = createSchema(schema);
        migrate(schema, CHANGESETS_THROUGH_071);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG", Long.class))
                .isEqualTo(CHANGESETS_THROUGH_071);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS "
                + "WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='sc_std_routing_rule' "
                + "AND COLUMN_NAME='product_mode'", Long.class)).isZero();
        if (mutation.sql != null) {
            jdbc.update(mutation.sql);
        }
        byte[] digest = jdbc.queryForObject("SELECT config_digest FROM sc_supplier_routing_policy_version "
                + "WHERE version_no=1", byte[].class);
        var rulesBefore = jdbc.queryForList("SELECT id,rule_code,rule_name,status,protected_rule,"
                + "created_at,updated_at FROM sc_std_routing_rule ORDER BY id");
        migrate(schema, null);
        assertThat(jdbc.queryForMap("SELECT stability_weight,price_weight,timeliness_weight "
                + "FROM sc_supplier_routing_policy_version WHERE version_no=1").values())
                .containsExactly(mutation == SeedMutation.NONE
                        ? new Integer[]{40, 30, 30} : new Integer[]{null, null, null});
        assertThat(jdbc.queryForObject("SELECT config_digest FROM sc_supplier_routing_policy_version "
                + "WHERE version_no=1", byte[].class)).isEqualTo(digest);
        assertThat(jdbc.queryForList("SELECT id,rule_code,rule_name,status,protected_rule,"
                + "created_at,updated_at FROM sc_std_routing_rule ORDER BY id")).isEqualTo(rulesBefore);
        assertThat(jdbc.queryForList("SELECT DISTINCT product_mode FROM sc_std_routing_rule", String.class))
                .containsExactly("ALL");
        migrate(schema, null);
        assertMasterChangeSetsApplied(jdbc);
    }

    private static void assertSeed(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_std_routing_rule "
                + "WHERE rule_code='GLOBAL_DEFAULT' AND status=10 AND protected_rule=1", Long.class))
                .isEqualTo(1L);
        assertThat(jdbc.queryForMap("SELECT stability_weight,price_weight,timeliness_weight "
                + "FROM sc_supplier_routing_policy_version").values()).containsExactly(40, 30, 30);
    }

    private static void updateWeights(JdbcTemplate jdbc, long versionId, Integer[] weights) {
        jdbc.update("UPDATE sc_supplier_routing_policy_version SET stability_weight=?,"
                + "price_weight=?,timeliness_weight=? WHERE id=?", weights[0], weights[1], weights[2], versionId);
    }

    private static JdbcTemplate createSchema(String schema) {
        // schema 仅来自本测试定义的固定枚举及常量，不接受外部输入；DDL 标识符不能参数绑定。
        new JdbcTemplate(new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()))
                .execute("CREATE DATABASE " + schema);
        return new JdbcTemplate(new DriverManagerDataSource(
                MYSQL.getJdbcUrl().replace("/supply_chain", "/" + schema), MYSQL.getUsername(), MYSQL.getPassword()));
    }

    private static void migrate(String schema, Integer count) throws Exception {
        try (var connection = MYSQL.createConnection(""); var resources = new ClassLoaderResourceAccessor()) {
            connection.setCatalog(schema);
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (Liquibase liquibase = new Liquibase(MASTER, resources, database)) {
                if (count == null) liquibase.update(new Contexts(), new LabelExpression());
                else liquibase.update(count, new Contexts(), new LabelExpression());
            }
        }
    }

    enum SeedMutation {
        NONE(null),
        WEIGHTS("UPDATE sc_supplier_routing_policy SET stability_weight=60,price_weight=20,timeliness_weight=20"),
        POLICY_CODE("UPDATE sc_supplier_routing_policy SET policy_code='NOT_THE_SEED'"),
        VERSION_NAME("UPDATE sc_supplier_routing_policy_version SET version_name='业务版本'"),
        REASON("UPDATE sc_supplier_routing_policy_version SET publish_reason='业务发布'"),
        DIGEST("UPDATE sc_supplier_routing_policy_version SET config_digest=UNHEX(REPEAT('a',64))"),
        DISABLED("UPDATE sc_std_routing_rule SET status=20"),
        RENAMED("UPDATE sc_std_routing_rule SET rule_name='改过的默认规则'"),
        UNPROTECTED("UPDATE sc_std_routing_rule SET protected_rule=0"),
        RANGE_MODE("UPDATE sc_std_routing_rule SET distributor_mode='SPECIFIED'"),
        PRIORITY("UPDATE sc_std_routing_rule SET rule_priority=100"),
        STRATEGIES("UPDATE sc_std_routing_rule SET strategy_priority_1='PRICE',strategy_priority_2='STABLE'"),
        SCOPE("INSERT INTO sc_std_routing_rule_scope(rule_id,scope_kind,scope_code,created_at) "
                + "SELECT id,'DISTRIBUTOR','BYR_OLD',NOW(3) FROM sc_std_routing_rule"),
        CANDIDATE("INSERT INTO sc_std_routing_candidate(rule_id,supplier_id,candidate_priority,inventory_check_mode,"
                + "balance_check_mode,health_check_mode,created_at,updated_at) "
                + "SELECT id,1,0,'UNSUPPORTED','UNSUPPORTED','UNSUPPORTED',NOW(3),NOW(3) FROM sc_std_routing_rule"),
        SECOND_RULE("INSERT INTO sc_std_routing_rule(policy_version_id,rule_code,rule_name,route_mode,"
                + "distributor_mode,project_mode,product_type_mode,supplier_mode,strategy_priority_1,"
                + "strategy_priority_2,strategy_priority_3,status,created_at,updated_at) "
                + "SELECT policy_version_id,'RR_OLD','旧运营规则','AUTO','ALL','ALL','ALL','ALL',"
                + "'STABLE','PRICE','COMPOSITE',10,NOW(3),NOW(3) FROM sc_std_routing_rule"),
        SECOND_VERSION("INSERT INTO sc_supplier_routing_policy_version(policy_id,version_no,version_name,valid_from,"
                + "config_digest,status,created_at,updated_at) SELECT policy_id,2,'旧草稿',NOW(3),"
                + "UNHEX(REPEAT('b',64)),0,NOW(3),NOW(3) FROM sc_supplier_routing_policy_version");

        final String sql;

        SeedMutation(String sql) {
            this.sql = sql;
        }
    }
}
