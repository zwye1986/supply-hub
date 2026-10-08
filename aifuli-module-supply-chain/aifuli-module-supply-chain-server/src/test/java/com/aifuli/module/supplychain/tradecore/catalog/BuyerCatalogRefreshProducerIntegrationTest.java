package com.aifuli.module.supplychain.tradecore.catalog;

import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.UlidGenerator;
import com.aifuli.module.supplychain.infrastructure.ledger.LocalLedgerIntentCollector;
import com.aifuli.module.supplychain.infrastructure.ledger.SystemIntegrityException;
import com.aifuli.module.supplychain.infrastructure.outbox.CatalogRefreshMessage;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import com.aifuli.module.supplychain.infrastructure.timer.DatabasePersistentTimer;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandlerRegistry;
import com.aifuli.module.supplychain.testsupport.DeterministicSqlInterceptor;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * BC-01 真实生产追加通道和事务收尾。使用生产repository/collector/manager/Mapper，禁止反射底座。
 * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#32-生产追加通道。
 * 此阶段的来源只验证协议，尚不代替真实定价Controller产生来源版本的下一组测试。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BuyerCatalogRefreshProducerIntegrationTest {
    private final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("bc01_producer");
    private ConfigurableApplicationContext context;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private OutboxEventRepository repository;
    private LocalLedgerIntentCollector collector;
    private final DeterministicSqlInterceptor sql = new DeterministicSqlInterceptor();

    @BeforeAll
    void start() {
        mysql.start();
        context = new SpringApplicationBuilder(Fixture.class).web(WebApplicationType.NONE).run(
                "--aifuli.supply-chain.enabled=true",
                "--aifuli.supply-chain.datasource.url=" + mysql.getJdbcUrl(),
                "--aifuli.supply-chain.datasource.username=" + mysql.getUsername(),
                "--aifuli.supply-chain.datasource.password=" + mysql.getPassword(),
                "--aifuli.supply-chain.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
                "--aifuli.supply-chain.outbox.enabled=false", "--aifuli.supply-chain.timer.enabled=false");
        jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
        tx = new TransactionTemplate(context.getBean("supplyChainTransactionManager", PlatformTransactionManager.class));
        repository = context.getBean(OutboxEventRepository.class);
        collector = context.getBean(LocalLedgerIntentCollector.class);
        context.getBean("supplyChainSqlSessionFactory", org.apache.ibatis.session.SqlSessionFactory.class)
                .getConfiguration().addInterceptor(sql);
    }

    @AfterEach
    void reset() { sql.reset(); }

    @AfterAll
    void stop() {
        if (context != null) context.close();
        mysql.stop();
    }

    @Test
    void registeredPricingEnvelopeCommitsOneBoundSourceAndDuplicateNeverLocksSource() {
        var message = price("101");
        AtomicReference<String> event = new AtomicReference<>();
        assertThatCode(() -> tx.executeWithoutResult(status -> event.set(append(message))))
                .doesNotThrowAnyException();
        assertThat(event.get()).startsWith("EVT_");
        assertThat(jdbc.queryForObject("SELECT binding_status FROM sc_outbox_append_identity WHERE event_id=?", Integer.class, event.get())).isEqualTo(20);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE event_id=?", Long.class, event.get())).isEqualTo(1);
        AtomicInteger sourceCalls = new AtomicInteger();
        sql.use(new DeterministicSqlInterceptor.Hook() {
            public void before(String statement, String query, Object parameters) {
                if (statement.contains("OutboxEventMapper")) sourceCalls.incrementAndGet();
            }
        });
        String duplicate = tx.execute(status -> repository.appendLocalIdempotent(message.aggregateType(), message.sourceIdentity(), message.sourceVersion(),
                CatalogRefreshMessage.EVENT_TYPE, CatalogRefreshMessage.TARGET, 1, CatalogRefreshMessage.PROTOCOL,
                "{\"operatorId\":1,\"cause\":\"PRICING_CHANGED\",\"sourceVersion\":1,\"sourceIdentity\":\"101\",\"sourceType\":\"BUYER_PRICING\",\"buyerProductCode\":\"BPD_TEST\"}", "new-trace", LocalDateTime.now()));
        assertThat(duplicate).isEqualTo(event.get());
        assertThat(sourceCalls).hasValue(0);
    }

    @Test
    void collectorFlushPersistsOnlyRegisteredBusinessMessages() {
        var message = price("102");
        assertThatCode(() -> tx.executeWithoutResult(status -> {
            collector.recordOutboxIntent(intent(message));
            collector.recordOutboxIntent(intent(message));
            collector.flush();
        })).doesNotThrowAnyException();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE aggregate_type=? AND aggregate_id=?", Long.class,
                message.aggregateType(), message.sourceIdentity())).isEqualTo(1);
    }

    @Test
    void unregisteredIntentRejectsWholeSetBeforeOrderingOrSourceSql() {
        AtomicInteger calls = new AtomicInteger();
        sql.use(new DeterministicSqlInterceptor.Hook() {
            public void before(String statement, String query, Object parameters) {
                if (statement.contains("CollationOrderingMapper") || statement.contains("OutboxAppendIdentityMapper")
                        || statement.contains("OutboxEventMapper")) calls.incrementAndGet();
            }
        });
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            collector.recordOutboxIntent(intent(price("103")));
            collector.recordOutboxIntent(new LocalLedgerIntentCollector.OutboxIntent("A", "unknown", 1,
                    "E", "unregistered", new ObjectMapper().createObjectNode(), "trace", LocalDateTime.now()));
            collector.flush();
        })).isInstanceOf(SystemIntegrityException.class);
        assertThat(calls).hasValue(0);
    }

    @Test
    void missingFlushRejectsCommitWithoutWritingSource() {
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> collector.recordOutboxIntent(intent(price("104")))))
                .isInstanceOf(SystemIntegrityException.class).hasMessageContaining("未flush");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE aggregate_id='104'", Long.class)).isZero();
    }

    @Test
    void boundSourceRejectsOperatorConflictAndMalformedStoredIntegerInsteadOfLegacyCoercion() {
        var message = price("105");
        String event = tx.execute(status -> append(message));
        var conflicting = new CatalogRefreshMessage(message.buyerProductCode(), message.sourceType(), message.sourceIdentity(),
                message.sourceVersion(), message.cause(), 2L);
        assertThatThrownBy(() -> tx.execute(status -> append(conflicting))).isInstanceOf(SystemIntegrityException.class);
        // MySQL对JSON数值相等的UPDATE可能保留原INTEGER表示；先写不同数值以确实形成DOUBLE，
        // 再写1.0。只有JSON_TYPE和真实读回都证明非整数token时才测试拒绝，不能伪造负例。
        String malformed = message.toJson().replace("\"sourceVersion\":1", "\"sourceVersion\":1.0");
        assertThat(malformed).isNotEqualTo(message.toJson());
        assertThat(jdbc.queryForObject("SELECT JSON_TYPE(JSON_EXTRACT(CAST(? AS JSON),'$.sourceVersion'))", String.class, malformed)).isEqualTo("DOUBLE");
        assertThat(jdbc.update("UPDATE sc_outbox_append_identity SET payload_json=? WHERE event_id=?",
                message.toJson().replace("\"sourceVersion\":1", "\"sourceVersion\":1.5"), event)).isEqualTo(1);
        assertThat(jdbc.update("UPDATE sc_outbox_append_identity SET payload_json=? WHERE event_id=?", malformed, event)).isEqualTo(1);
        String stored = jdbc.queryForObject("SELECT payload_json FROM sc_outbox_append_identity WHERE event_id=?", String.class, event);
        assertThat(jdbc.queryForObject("SELECT JSON_TYPE(JSON_EXTRACT(payload_json,'$.sourceVersion')) FROM sc_outbox_append_identity WHERE event_id=?", String.class, event)).isEqualTo("DOUBLE");
        assertThatThrownBy(() -> CatalogRefreshMessage.parse(stored)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tx.execute(status -> append(message))).isInstanceOf(SystemIntegrityException.class);
    }

    @Test
    void anyFailureAfterRealAppendRollsBackBothLedgerAndSource() {
        var message = price("106");
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            append(message);
            throw new IllegalStateException("受控业务后续失败");
        })).isInstanceOf(IllegalStateException.class).hasMessage("受控业务后续失败");
        for (String table : List.of("sc_outbox_append_identity", "sc_outbox_event")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE aggregate_id='106'", Long.class)).isZero();
        }
    }

    @Test
    void conditionalEndFlushDoesNothingWithoutContextAndCannotReopenCompletedContext() {
        AtomicInteger calls = new AtomicInteger();
        sql.use(new DeterministicSqlInterceptor.Hook() {
            public void before(String statement, String query, Object params) { calls.incrementAndGet(); }
        });
        assertThatCode(() -> tx.executeWithoutResult(status -> {
            collector.flushIfPresentAtTransactionEnd();
            collector.flushIfPresentAtTransactionEnd();
        })).doesNotThrowAnyException();
        assertThat(calls).hasValue(0);
        sql.reset();
        assertThatCode(() -> tx.executeWithoutResult(status -> {
            collector.recordOutboxIntent(intent(price("107")));
            collector.flushIfPresentAtTransactionEnd();
            collector.flushIfPresentAtTransactionEnd();
            assertThatThrownBy(() -> collector.recordOutboxIntent(intent(price("108"))))
                    .isInstanceOf(SystemIntegrityException.class).hasMessageContaining("已flush");
        })).doesNotThrowAnyException();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE aggregate_id='107'", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE aggregate_id='108'", Long.class)).isZero();
    }

    private static CatalogRefreshMessage price(String id) {
        return new CatalogRefreshMessage("BPD_TEST", CatalogRefreshMessage.SourceType.BUYER_PRICING,
                id, 1, CatalogRefreshMessage.Cause.PRICING_CHANGED, 1L);
    }

    private static LocalLedgerIntentCollector.OutboxIntent intent(CatalogRefreshMessage message) {
        return new LocalLedgerIntentCollector.OutboxIntent(message.aggregateType(), message.sourceIdentity(), message.sourceVersion(),
                CatalogRefreshMessage.EVENT_TYPE, "LOCAL", CatalogRefreshMessage.TARGET, 1, CatalogRefreshMessage.PROTOCOL,
                message.toJson(), "trace", LocalDateTime.now());
    }

    private String append(CatalogRefreshMessage message) {
        return repository.appendLocalIdempotent(message.aggregateType(), message.sourceIdentity(), message.sourceVersion(),
                CatalogRefreshMessage.EVENT_TYPE, CatalogRefreshMessage.TARGET, 1, CatalogRefreshMessage.PROTOCOL,
                message.toJson(), "trace", LocalDateTime.now());
    }

    @Configuration(proxyBeanMethods = false)
    @Import({SupplyChainDataSourceConfiguration.class, UlidGenerator.class, BusinessNoGenerator.class,
            OutboxEventRepository.class, LocalLedgerIntentCollector.class, DatabasePersistentTimer.class,
            PersistentTimerHandlerRegistry.class})
    static class Fixture {
        @Bean ObjectMapper objectMapper() { return new ObjectMapper().findAndRegisterModules(); }
    }
}
