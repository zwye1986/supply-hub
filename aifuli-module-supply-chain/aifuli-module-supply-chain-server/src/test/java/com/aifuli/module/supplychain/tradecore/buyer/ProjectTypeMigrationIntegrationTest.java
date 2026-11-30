package com.aifuli.module.supplychain.tradecore.buyer;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;

import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** 验证项目类型真实升级，见 docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#711-项目类型多选禅道-247。 */
class ProjectTypeMigrationIntegrationTest {

    @Test
    void backfillsCurrentAndHistoricalProjectTypesAtPositionZero() throws Exception {
        try (var mysql = new MySQLContainer<>("mysql:8.4").withDatabaseName("project_type_migration")) {
            mysql.start();
            var connection = DriverManager.getConnection(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            try (connection;
                 var liquibase = new Liquibase("db/changelog/db.changelog-master.yaml", new ClassLoaderResourceAccessor(),
                         DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection)))) {
                var changes = liquibase.getDatabaseChangeLog().getChangeSets();
                int throughPreviousRelease = IntStream.range(0, changes.size())
                        .filter(i -> changes.get(i).getId().equals("075-supplier-call-evidence"))
                        .findFirst().orElseThrow() + 1;
                liquibase.update(throughPreviousRelease, new Contexts(), new LabelExpression());
                try (var statement = connection.createStatement()) {
                    statement.executeUpdate("""
                            INSERT INTO sc_buyer_project (id, project_code, project_name, buyer_id, catalog_mode,
                                project_type, status, created_at, updated_at)
                            VALUES (501, 'PRJ_CURRENT', '现行类型项目', 51, 'MANAGED', 'HOLIDAY_BENEFIT', 10, NOW(3), NOW(3)),
                                   (502, 'PRJ_HISTORICAL', '历史类型归档项目', 51, 'MANAGED', 'WELFARE', 90, NOW(3), NOW(3)),
                                   (503, 'PRJ_UNTYPED', '无类型项目', 51, 'MANAGED', NULL, 10, NOW(3), NOW(3))
                            """);
                }

                liquibase.update(new Contexts(), new LabelExpression());

                try (var statement = connection.createStatement()) {
                    try (var rows = statement.executeQuery("""
                            SELECT p.id, p.project_type, t.project_type, t.`position`
                            FROM sc_buyer_project p LEFT JOIN sc_buyer_project_type t ON t.project_id = p.id
                            ORDER BY p.id, t.`position`
                            """)) {
                        assertThat(rows.next()).isTrue();
                        assertThat(rows.getLong(1)).isEqualTo(501L);
                        assertThat(rows.getString(2)).isEqualTo("HOLIDAY_BENEFIT");
                        assertThat(rows.getString(3)).isEqualTo("HOLIDAY_BENEFIT");
                        assertThat(rows.getObject(4, Integer.class)).isZero();
                        assertThat(rows.next()).isTrue();
                        assertThat(rows.getLong(1)).isEqualTo(502L);
                        assertThat(rows.getString(2)).isEqualTo("WELFARE");
                        assertThat(rows.getString(3)).isEqualTo("WELFARE");
                        assertThat(rows.getObject(4, Integer.class)).isZero();
                        assertThat(rows.next()).isTrue();
                        assertThat(rows.getLong(1)).isEqualTo(503L);
                        assertThat(rows.getString(2)).isNull();
                        assertThat(rows.getString(3)).isNull();
                        assertThat(rows.getObject(4)).isNull();
                        assertThat(rows.next()).isFalse();
                    }
                    try (var rows = statement.executeQuery("""
                            SELECT index_name, GROUP_CONCAT(column_name ORDER BY seq_in_index) AS columns_in_order
                            FROM information_schema.statistics
                            WHERE table_schema = DATABASE() AND table_name = 'sc_buyer_project_type'
                            GROUP BY index_name
                            """)) {
                        var indexes = new ArrayList<String>();
                        while (rows.next()) {
                            indexes.add(rows.getString(1) + " (" + rows.getString(2) + ")");
                        }
                        assertThat(indexes).contains("PRIMARY (project_id,project_type)",
                                "idx_sc_buyer_project_type_filter (project_type,project_id)");
                    }
                }
            }
        }
    }
}
