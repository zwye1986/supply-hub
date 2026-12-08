package com.aifuli.module.supplychain.infrastructure.configuration;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;

import java.sql.DriverManager;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static com.aifuli.module.supplychain.testsupport.LiquibaseLedgerAssertions.assertMasterChangeSetsApplied;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 两条已发布迁移链合并后都保留原校验和与命令事实，最终注释遵守dev的原单取卡合同。
 * 设计：docs/superpowers/specs/2026-10-31-dev-merge-compatibility-design.md#3-迁移身份与前向对齐。
 */
class DevMergeMigrationIntegrationTest {
    private static final String MASTER = "db/changelog/db.changelog-master.yaml";
    private static final String HISTORICAL_COMMON_TAIL = "077-supplier-call-table-metadata";
    private static final String ALIGNMENT = "072-merge-case-action-time-comments-alignment";
    private static final Set<String> BRANCH_ADDITIONS = Set.of(ALIGNMENT, "068-case-action-time-comments",
            "069-single-step-merchant-quota", "070-merchant-quota-audit");
    private static final Set<String> DEV_ADDITIONS = Set.of("072-project-movie-capability", "073-movie-pricing-template",
            "072-routing-sku-version-weights", "074-yangshipin-scenic-ticket", "074-manual-failure-and-refulfillment");

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void upgradesEitherPublishedHistoryWithoutChangingChecksumsOrCommandTimes(boolean fromDev) throws Exception {
        try (var mysql = new MySQLContainer<>("mysql:8.4").withDatabaseName("merge_upgrade")) {
            mysql.start();
            migrate(mysql, fromDev ? BRANCH_ADDITIONS : DEV_ADDITIONS);
            var jdbc = new JdbcTemplate(new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword()));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG", Long.class)).isEqualTo(fromDev ? 82L : 81L);
            Map<String, String> oldChecksums = checksums(jdbc);
            LocalDateTime originalTime = LocalDateTime.of(2026, 10, 20, 12, 34, 56, 123_000_000);
            jdbc.update("""
                    INSERT INTO sc_fulfillment_case_action(action_no,case_no,case_id,b_order_id,operation_no,command_type,
                        request_fingerprint,actor_id,expected_case_version,expected_generation,execution_status,
                        fresh_until,created_at,updated_at)
                    VALUES ('merge-old-action','merge-case',1,1,'merge-op','VERIFY_ORIGIN',UNHEX(REPEAT('00',32)),1,0,1,
                        'UNKNOWN',?,?,?)
                    """, originalTime, originalTime, originalTime);
            migrate(mysql, Set.of());
            assertThat(jdbc.queryForObject("""
                    SELECT COLUMN_COMMENT FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE()
                      AND TABLE_NAME='sc_fulfillment_case_action' AND COLUMN_NAME='fresh_until'
                    """, String.class)).isEqualTo("核实结果可用于失败确认或原单取卡的截止时间，Asia/Shanghai");
            assertMasterChangeSetsApplied(jdbc);
            assertThat(checksums(jdbc)).containsAllEntriesOf(oldChecksums);
            assertThat(jdbc.queryForObject("SELECT fresh_until FROM sc_fulfillment_case_action WHERE action_no='merge-old-action'", LocalDateTime.class))
                    .isEqualTo(originalTime);
            assertThat(jdbc.queryForObject("SELECT created_at FROM sc_fulfillment_case_action WHERE action_no='merge-old-action'", LocalDateTime.class))
                    .isEqualTo(originalTime);
            assertThat(jdbc.queryForObject("SELECT take_started_flag FROM sc_fulfillment_case_action WHERE action_no='merge-old-action'", Integer.class)).isNull();
            var after = checksums(jdbc);
            migrate(mysql, Set.of());
            assertThat(checksums(jdbc)).isEqualTo(after);
        }
    }

    /** 只在一次性库过滤合并清单构建各分支真实旧基线，保留每个原始changeSet路径/ID/SQL。 */
    private static void migrate(MySQLContainer<?> mysql, Set<String> excluded) throws Exception {
        try (var connection = DriverManager.getConnection(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
             var resources = new ClassLoaderResourceAccessor();
             var migration = new Liquibase(MASTER, resources, new JdbcConnection(connection))) {
            if (!excluded.isEmpty()) {
                // 077 后追加的变更可能依赖合并后的表，不能混入尚未合并的历史分支。
                var changeSets = migration.getDatabaseChangeLog().getChangeSets();
                var tail = changeSets.stream().filter(change -> HISTORICAL_COMMON_TAIL.equals(change.getId()))
                        .findFirst().orElseThrow();
                changeSets.subList(changeSets.indexOf(tail) + 1, changeSets.size()).clear();
                changeSets.removeIf(change -> excluded.contains(change.getId()));
            }
            migration.update(new Contexts(), new LabelExpression());
        }
    }

    private static Map<String, String> checksums(JdbcTemplate jdbc) {
        Map<String, String> result = new LinkedHashMap<>();
        jdbc.query("SELECT ID,MD5SUM FROM DATABASECHANGELOG ORDER BY ID", rs -> {
            result.put(rs.getString("ID"), rs.getString("MD5SUM"));
        });
        return result;
    }
}
