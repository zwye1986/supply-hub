package com.aifuli.module.supplychain.infrastructure.configuration;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实 MySQL 验证电影模板的作用域、区域和发布约束，防止 NULL 唯一键漏掉采购商默认模板。
 * 每个测试类使用独立容器，不写共享数据库。完整迁移与应用事务由电影定价服务集成测试覆盖。
 * 设计见 docs/superpowers/specs/2026-11-10-movie-pricing-template-design.md#72-三表字段与唯一性。
 */
@Testcontainers(disabledWithoutDocker = true)
class MoviePricingSchemaIntegrationTest {

    /** MySQL 对唯一约束及 CHECK 的稳定错误编号，仅用于验证真实数据库完整性。 */
    private static final int DUPLICATE_KEY = 1062;
    private static final int CHECK_VIOLATED = 3819;
    /** 顺序生成唯一夹具编码，保持测试可重复且不依赖随机数。 */
    private static final AtomicLong CODE_SEQUENCE = new AtomicLong();

    /** 隔离测试数据库，不依赖本机已有业务库。 */
    @Container
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("movie_pricing_schema").withUsername("test").withPassword("test");

    /** 直接执行新增前向 DDL，真实验证生成列、唯一键及 CHECK。 */
    @BeforeAll
    static void migrate() throws SQLException {
        try (Connection connection = connection()) {
            ScriptUtils.executeSqlScript(connection,
                    new ClassPathResource("db/changelog/releases/1.0.0/073-movie-pricing-template.sql"));
        }
    }

    /** project_id=NULL 不能允许同采购商、同 SPU 出现第二份默认模板。 */
    @Test
    void buyerDefaultIsUniqueDespiteNullProject() throws SQLException {
        try (Connection connection = connection()) {
            insertTemplate(connection, "BUYER", 101L, null, 1001L);
            assertDuplicate(() -> insertTemplate(connection, "BUYER", 101L, null, 1001L));
            insertTemplate(connection, "BUYER", 102L, null, 1001L);
            insertTemplate(connection, "BUYER", 101L, null, 1002L);
        }
    }

    /** 项目专属模板以项目及 SPU 隔离，同一采购商下不同项目不会互相覆盖。 */
    @Test
    void exclusiveTemplateIsUniquePerProjectAndSpu() throws SQLException {
        try (Connection connection = connection()) {
            insertTemplate(connection, "PROJECT", 201L, 211L, 2001L);
            assertDuplicate(() -> insertTemplate(connection, "PROJECT", 201L, 211L, 2001L));
            insertTemplate(connection, "PROJECT", 201L, 212L, 2001L);
            insertTemplate(connection, "PROJECT", 201L, 211L, 2002L);
        }
    }

    /** 非法作用域或与 project_id 不匹配的模板不能进入数据库。 */
    @Test
    void scopeMustAgreeWithProjectPresence() throws SQLException {
        try (Connection connection = connection()) {
            assertCheck(() -> insertTemplate(connection, "PROJECT", 301L, null, 3001L));
            assertCheck(() -> insertTemplate(connection, "BUYER", 301L, 311L, 3001L));
            assertCheck(() -> insertTemplate(connection, "UNKNOWN", 301L, null, 3001L));
        }
    }

    /** 每个版本全国仅一条，同一城市仅一条；不同版本允许保留原城市快照。 */
    @Test
    void nationalAndCityRulesAreUniqueWithinVersion() throws SQLException {
        try (Connection connection = connection()) {
            insertRule(connection, 4001L, "NATIONAL", null);
            assertDuplicate(() -> insertRule(connection, 4001L, "NATIONAL", null));
            insertRule(connection, 4001L, "CITY", "110100");
            assertDuplicate(() -> insertRule(connection, 4001L, "CITY", "110100"));
            insertRule(connection, 4001L, "CITY", "310100");
            insertRule(connection, 4002L, "CITY", "110100");
        }
    }

    /** 全国不能带城市编码，城市规则不能用空编码冒充全国。 */
    @Test
    void regionMustAgreeWithCityPresence() throws SQLException {
        try (Connection connection = connection()) {
            assertCheck(() -> insertRule(connection, 5001L, "NATIONAL", "110100"));
            assertCheck(() -> insertRule(connection, 5001L, "CITY", null));
            assertCheck(() -> insertRule(connection, 5001L, "CITY", ""));
            assertCheck(() -> insertRule(connection, 5001L, "UNKNOWN", null));
        }
    }

    /** 版本序号与配置结构版本必须为正，草稿和发布元信息不能互相混用。 */
    @Test
    void versionNumbersAndPublicationFactsAreConstrained() throws SQLException {
        try (Connection connection = connection()) {
            assertCheck(() -> insertVersion(connection, 6001L, 0, 1, "DRAFT", false));
            assertCheck(() -> insertVersion(connection, 6001L, 1, 0, "DRAFT", false));
            assertCheck(() -> insertVersion(connection, 6001L, 1, 1, "PUBLISHED", false));
            assertCheck(() -> insertVersion(connection, 6001L, 1, 1, "DRAFT", true));
            insertVersion(connection, 6001L, 1, 1, "DRAFT", false);
            assertDuplicate(() -> insertVersion(connection, 6001L, 1, 1, "DRAFT", false));
            insertVersion(connection, 6001L, 2, 1, "PUBLISHED", true);
        }
    }

    /** 模板编码按大小写区分：两种大小写可各自存在，同样的编码仍不能重复。 */
    @Test
    void templateBusinessCodeDistinguishesCaseAndRejectsExactDuplicate() throws SQLException {
        try (Connection connection = connection(); PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO sc_movie_pricing_template "
                        + "(template_code,template_name,scope_type,buyer_id,platform_spu_id,created_at,updated_at) "
                        + "VALUES (?, '编码边界测试', 'BUYER', ?, 7001, NOW(3), NOW(3))")) {
            statement.setString(1, "MPT_CASE_BOUNDARY");
            statement.setLong(2, 701L);
            statement.executeUpdate();
            statement.setString(1, "mpt_case_boundary");
            statement.setLong(2, 702L);
            statement.executeUpdate();
            statement.setString(1, "MPT_CASE_BOUNDARY");
            statement.setLong(2, 703L);
            assertDuplicate(statement::executeUpdate);
        }
    }

    /** 插入作用域最小事实；无物理外键允许本测试专注于本表自身约束。 */
    private static void insertTemplate(Connection connection, String scope, long buyerId,
                                       Long projectId, long spuId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO sc_movie_pricing_template "
                        + "(template_code,template_name,scope_type,buyer_id,project_id,platform_spu_id,created_at,updated_at) "
                        + "VALUES (?, '模板约束测试', ?, ?, ?, ?, NOW(3), NOW(3))")) {
            statement.setString(1, "MPT_" + CODE_SEQUENCE.incrementAndGet());
            statement.setString(2, scope);
            statement.setLong(3, buyerId);
            statement.setObject(4, projectId);
            statement.setLong(5, spuId);
            statement.executeUpdate();
        }
    }

    /** JSON 内容的完整业务校验归应用服务；本测试只验证区域唯一性与枚举约束。 */
    private static void insertRule(Connection connection, long versionId, String region, String city) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO sc_movie_pricing_rule "
                        + "(template_version_id,region_type,city_code,pricing_config_json,created_at) VALUES (?,?,?,'{}',NOW(3))")) {
            statement.setLong(1, versionId);
            statement.setString(2, region);
            statement.setString(3, city);
            statement.executeUpdate();
        }
    }

    /** 发布事实必须一次写全，草稿没有发布人和发布时间。 */
    private static void insertVersion(Connection connection, long templateId, int versionNo,
                                      int schemaVersion, String status, boolean published) throws SQLException {
        String publication = published ? "1,NOW(3)" : "NULL,NULL";
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO sc_movie_pricing_template_version "
                        + "(template_id,version_no,status,schema_version,published_by,published_at,created_at) "
                        + "VALUES (?,?,?, ?," + publication + ",NOW(3))")) {
            statement.setLong(1, templateId);
            statement.setInt(2, versionNo);
            statement.setString(3, status);
            statement.setInt(4, schemaVersion);
            statement.executeUpdate();
        }
    }

    /** 断言失败来自唯一键，防止连接、语法或其它错误造成假通过。 */
    private static void assertDuplicate(SqlAction action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(SQLException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(DUPLICATE_KEY));
    }

    /** 断言失败来自数据库 CHECK，而不是测试夹具本身发生异常。 */
    private static void assertCheck(SqlAction action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(SQLException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(CHECK_VIOLATED));
    }

    /** 每次测试连接都落在独立容器库。 */
    private static Connection connection() throws SQLException {
        return DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
    }

    /** 可抛出 JDBC 异常的最小测试动作。 */
    @FunctionalInterface
    private interface SqlAction {
        void run() throws SQLException;
    }
}
