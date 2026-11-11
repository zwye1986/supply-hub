package com.aifuli.module.supplychain.tradecore.catalog;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductTypeAdminService;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;

import javax.sql.DataSource;
import java.util.Map;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.BUSINESS_CODE_CAPACITY_EXHAUSTED;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.PRODUCT_TYPE_DUPLICATE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 通过真实供应链事务、Liquibase 与 MySQL 验证商品类型自动短编号。
 * 独占容器内清理夹具，禁止访问共享业务库。
 * 设计见 {@code docs/superpowers/specs/2026-10-25-product-type-short-code-design.md#4-测试与验收}。
 */
class ProductTypeCodeIntegrationTest {
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain").withUsername("supply_chain").withPassword("supply_chain");
    private static ConfigurableApplicationContext context;
    private static ProductTypeAdminService service;
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void start() {
        MYSQL.start();
        context = openContext();
        service = context.getBean(ProductTypeAdminService.class);
        jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
    }

    @AfterAll
    static void stop() {
        if (context != null) context.close();
        MYSQL.stop();
    }

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM sc_product_type");
        jdbc.update("DELETE FROM sc_business_code_claim");
        jdbc.update("DELETE FROM sc_business_code_scope");
    }

    @Test
    void automaticallyCreatesConsecutiveSixCharacterCodes() {
        assertThat(service.create(command(null, "首个类型"))).isEqualTo("PT_001");
        assertThat(service.create(command("  ", "第二个类型"))).isEqualTo("PT_002");
        assertThat(jdbc.queryForList("SELECT type_code FROM sc_product_type ORDER BY id", String.class))
                .containsExactly("PT_001", "PT_002");
    }

    @Test
    void skipsArchivedHistoricalShortCodesCaseInsensitively() {
        service.create(command("PT_001", "历史短号"));
        service.delete("PT_001", 1L);
        // 模拟早期直接落库的小写编号，查询须遵守现有 MySQL 排序规则的防重语义。
        jdbc.update("UPDATE sc_product_type SET type_code='pt_001' WHERE type_code='PT_001'");
        assertThat(service.create(command(null, "自动类型"))).isEqualTo("PT_002");
        assertThat(jdbc.queryForObject("SELECT status FROM sc_product_type WHERE type_code='pt_001'", Short.class))
                .isEqualTo(CatalogEntityStatus.ARCHIVED.getCode());
    }

    @Test
    void oldLongAndSemanticCodesRemainReadableAndDoNotConsumeShortNumbers() {
        String oldCode = "PT_01JAAAAAAAAAAAAAAAAAAAAAAA";
        assertThat(service.create(command(" " + oldCode.toLowerCase(java.util.Locale.ROOT) + " ", "旧长编号")))
                .isEqualTo(oldCode);
        service.create(command("EQUITY_PRODUCT", "内置类型"));
        assertThat(service.create(command(null, "新短编号"))).isEqualTo("PT_001");
        service.update(oldCode, new ProductTypeAdminService.UpdateCommand("更新旧类型", "https://example.com/new.png",
                1, null, "新描述", null, 1L));
        assertThat(service.detail(oldCode).typeCode()).isEqualTo(oldCode);
        assertThat(service.detail(oldCode).typeName()).isEqualTo("更新旧类型");
        assertThat(service.detail("EQUITY_PRODUCT").typeCode()).isEqualTo("EQUITY_PRODUCT");
    }

    @Test
    void duplicateNameRollsBackTheNewClaim() {
        service.create(command(null, "同名类型"));
        assertThatThrownBy(() -> service.create(command(null, "同名类型")))
                .isInstanceOf(ServiceException.class)
                .extracting(error -> ((ServiceException) error).getCode())
                .isEqualTo(PRODUCT_TYPE_DUPLICATE.getCode());
        assertThat(service.create(command(null, "不同类型"))).isEqualTo("PT_002");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_business_code_claim", Long.class)).isEqualTo(2L);
    }

    @Test
    void outerTransactionRollsBackBothTypeAndClaim() {
        var tx = new TransactionTemplate(context.getBean("supplyChainTransactionManager", PlatformTransactionManager.class));
        tx.executeWithoutResult(status -> {
            assertThat(service.create(command(null, "回滚类型"))).isEqualTo("PT_001");
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_product_type", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_business_code_claim", Long.class)).isZero();
        assertThat(service.create(command(null, "提交类型"))).isEqualTo("PT_001");
    }

    @Test
    void committedNumberIsNotReusedAfterArchivalOrBusinessRowRemoval() {
        String code = service.create(command(null, "待归档类型"));
        service.delete(code, 1L);
        assertThat(service.create(command(null, "归档后类型"))).isEqualTo("PT_002");
        jdbc.update("DELETE FROM sc_product_type WHERE type_code=?", code);
        assertThat(service.create(command(null, "移除后类型"))).isEqualTo("PT_003");
    }

    @Test
    void lastNumberIsAvailableAndExhaustionDoesNotFallBackToUlid() {
        service.create(command(null, "首个类型"));
        Long scopeId = jdbc.queryForObject("SELECT id FROM sc_business_code_scope WHERE code_kind='PT' AND owner_id=0",
                Long.class);
        jdbc.batchUpdate("INSERT INTO sc_business_code_claim (scope_id, serial_no, created_at) VALUES (?, ?, NOW(3))",
                IntStream.rangeClosed(2, 998).boxed().toList(), 200, (statement, number) -> {
                    statement.setLong(1, scopeId);
                    statement.setInt(2, number);
                });
        assertThat(service.create(command(null, "最后类型"))).isEqualTo("PT_999");
        assertThatThrownBy(() -> service.create(command(null, "容量外类型")))
                .isInstanceOf(ServiceException.class)
                .extracting(error -> ((ServiceException) error).getCode())
                .isEqualTo(BUSINESS_CODE_CAPACITY_EXHAUSTED.getCode());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_product_type", Long.class)).isEqualTo(2L);
    }

    @Test
    void independentInstancesCommitDistinctCodesDuringConcurrentCreation() throws Exception {
        try (var another = openContext(); var pool = Executors.newFixedThreadPool(2)) {
            var other = another.getBean(ProductTypeAdminService.class);
            var start = new CountDownLatch(1);
            var first = pool.submit(() -> {
                start.await();
                return service.create(command(null, "并发甲"));
            });
            var second = pool.submit(() -> {
                start.await();
                return other.create(command(null, "并发乙"));
            });
            start.countDown();
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("PT_001", "PT_002");
            assertThat(jdbc.queryForList("SELECT type_code FROM sc_product_type ORDER BY type_code", String.class))
                    .containsExactly("PT_001", "PT_002");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_business_code_claim", Long.class)).isEqualTo(2L);
        }
    }

    private static ProductTypeAdminService.CreateCommand command(String code, String name) {
        return new ProductTypeAdminService.CreateCommand(code, name, "https://example.com/icon.png", 0,
                CatalogEntityStatus.ACTIVE.getCode(), "类型描述", null, 1L);
    }

    private static ConfigurableApplicationContext openContext() {
        return new SpringApplicationBuilder(TestConfiguration.class).web(WebApplicationType.NONE)
                .properties(Map.of("aifuli.supply-chain.enabled", true,
                        "aifuli.supply-chain.datasource.url", MYSQL.getJdbcUrl(),
                        "aifuli.supply-chain.datasource.username", MYSQL.getUsername(),
                        "aifuli.supply-chain.datasource.password", MYSQL.getPassword(),
                        "aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver"))
                .run();
    }

    @Configuration(proxyBeanMethods = false)
    @Import({SupplyChainDataSourceConfiguration.class, ProductTypeAdminService.class})
    static class TestConfiguration {
    }
}
