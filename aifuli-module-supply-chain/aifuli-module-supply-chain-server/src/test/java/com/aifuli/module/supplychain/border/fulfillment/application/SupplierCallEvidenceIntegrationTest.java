package com.aifuli.module.supplychain.border.fulfillment.application;

import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService;
import com.aifuli.module.supplychain.infrastructure.security.AesGcmEnvelopeCrypto;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;

import java.time.LocalDateTime;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SupplierCallEvidenceIntegrationTest {

    @Test
    void migrationStoresBothPayloadDirectionsWithoutOverwritingEither() throws Exception {
        try (var mysql = new MySQLContainer<>("mysql:8.4")) {
            mysql.start();
            var source = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            try (var connection = source.getConnection();
                 var migration = new Liquibase("db/changelog/db.changelog-master.yaml",
                         new ClassLoaderResourceAccessor(), new JdbcConnection(connection))) {
                migration.update(new Contexts(), new LabelExpression());
            }
            var jdbc = new JdbcTemplate(source);
            jdbc.update("""
                    INSERT INTO sc_supplier_call_evidence
                        (call_id, authorization_scope, order_id, attempt_ref, operation_ref, action, started_at)
                    VALUES ('call-1', 'scope-1', 17, 'attempt-1', 'op-1', 'CREATE', CURRENT_TIMESTAMP(3))
                    """);
            String insert = """
                    INSERT INTO sc_supplier_call_payload
                        (call_id, direction, payload_status, original_size_bytes, key_version, ciphertext)
                    VALUES ('call-1', ?, 'AVAILABLE', 3, 'test-v1', ?)
                    """;
            jdbc.update(insert, "REQUEST", new byte[]{1, 2, 3});
            jdbc.update(insert, "RESPONSE", new byte[]{4, 5, 6});
            assertThatThrownBy(() -> jdbc.update(insert, "REQUEST", new byte[]{7, 8, 9}))
                    .isInstanceOf(DuplicateKeyException.class);
            assertThat(jdbc.queryForList("""
                    SELECT HEX(ciphertext) FROM sc_supplier_call_payload
                    WHERE call_id = 'call-1' ORDER BY direction
                    """, String.class)).containsExactly("010203", "040506");

            var manager = new DataSourceTransactionManager(source);
            String testKey = Base64.getEncoder().encodeToString(new byte[32]);
            var crypto = new AesGcmEnvelopeCrypto("test-v1", testKey, testKey);
            var service = new SupplierCallEvidenceService(source, manager, crypto, 2, 30);
            var startedAt = LocalDateTime.of(2026, 11, 29, 12, 0);
            var call = new SupplierCallEvidenceService.Call("call-2", "scope-1", 17L,
                    "attempt-1", "op-1", 1L, 2L, "CREATE", "trace-1", startedAt);
            var request = new SupplierCallEvidenceService.Body(new byte[]{11, 12}, "application/json", "UTF-8");
            new TransactionTemplate(manager).executeWithoutResult(transaction -> {
                service.prepare(call, request);
                transaction.setRollbackOnly();
            });
            assertThatThrownBy(() -> service.prepare(call, request)).isInstanceOf(DuplicateKeyException.class);
            var completedAt = startedAt.plusSeconds(1);
            var response = new SupplierCallEvidenceService.Body(new byte[]{21, 22}, "text/plain", "UTF-8");
            service.complete(call, completedAt, 1000, 200, "RECEIVED", response);
            service.complete(call, completedAt, 1001, 500, "REPLAY", request);
            byte[] ciphertext = jdbc.queryForObject("""
                    SELECT ciphertext FROM sc_supplier_call_payload WHERE call_id = 'call-2' AND direction = 'RESPONSE'
                    """, byte[].class);
            assertThat(crypto.decrypt(ciphertext, "test-v1", "call-2|scope-1|RESPONSE".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                    .containsExactly(21, 22);
            assertThatThrownBy(() -> crypto.decrypt(ciphertext, "test-v1",
                    "call-2|scope-2|RESPONSE".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(jdbc.queryForObject("SELECT http_status FROM sc_supplier_call_evidence WHERE call_id = 'call-2'", Integer.class))
                    .isEqualTo(200);
            var oversized = new SupplierCallEvidenceService.Call("call-3", "scope-1", 17L,
                    "attempt-1", "op-1", 1L, 2L, "QUERY", "trace-1", startedAt);
            service.prepare(oversized, new SupplierCallEvidenceService.Body(new byte[]{1, 2, 3}, "text/plain", "UTF-8"));
            assertThat(jdbc.queryForMap("""
                    SELECT payload_status, ciphertext FROM sc_supplier_call_payload WHERE call_id = 'call-3'
                    """)).containsEntry("payload_status", "OVER_LIMIT").containsEntry("ciphertext", null);
            assertThat(service.purgeExpired(startedAt.plusDays(30), 10)).isEqualTo(1);
            assertThat(jdbc.queryForList("""
                    SELECT payload_status FROM sc_supplier_call_payload WHERE call_id = 'call-2' ORDER BY direction
                    """, String.class)).containsExactly("EXPIRED", "AVAILABLE");

            var failed = new SupplierCallEvidenceService.Call("call-4", "scope-1", 17L,
                    "attempt-1", "op-1", 1L, 2L, "CREATE", "trace-1", startedAt);
            var invalid = new SupplierCallEvidenceService.Body(new byte[]{11, 12}, "x".repeat(129), "UTF-8");
            assertThatThrownBy(() -> service.prepare(failed, invalid))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_call_evidence WHERE call_id = 'call-4'", Integer.class))
                    .isZero();
            service.prepare(failed, request);
            assertThatThrownBy(() -> service.complete(failed, completedAt, 1000, 200, "RECEIVED", invalid))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(jdbc.queryForObject("SELECT finished_at FROM sc_supplier_call_evidence WHERE call_id = 'call-4'", LocalDateTime.class))
                    .isNull();
            service.complete(failed, completedAt, 1000, 200, "RECEIVED", response);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_call_payload WHERE call_id = 'call-4'", Integer.class))
                    .isEqualTo(2);

            var readable = new SupplierCallEvidenceService.Call("call-5", "order:18", 18L,
                    "attempt-2", "op-2", 1L, 2L, "QUERY", "trace-2", LocalDateTime.now());
            service.prepare(readable, request);
            service.complete(readable, 20, 200, "HTTP_RESPONSE", response);
            assertThat(service.listForOrder(18)).singleElement().satisfies(summary -> {
                assertThat(summary.attemptRef()).isEqualTo("attempt-2");
                assertThat(summary.responseStatus()).isEqualTo("AVAILABLE");
            });
            assertThat(service.readPayload(17, readable.id())).isEmpty();
            assertThat(service.readPayload(18, readable.id())).satisfiesExactly(
                    part -> assertThat(part.bytes()).containsExactly(11, 12),
                    part -> assertThat(part.bytes()).containsExactly(21, 22));
        }
    }
}
