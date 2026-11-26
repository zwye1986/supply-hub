package com.aifuli.module.supplychain.infrastructure.configuration;

import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MoviePricingExpressionRuleDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MovieProjectPricingDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MovieProjectPricingVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MoviePricingExpressionRuleMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MovieProjectPricingMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MovieProjectPricingVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingConditionOperator;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingScene;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingSceneSchema;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualExpressions;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.ConditionGroup;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.ConditionLeaf;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.ConditionMode;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.FormulaMode;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.FormulaOperator;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.LogicalJoin;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.PriceBase;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRule.PriceFormula;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVisualRuleCompiler;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实 MySQL 验证电影定价五表结构（073-movie-pricing-template.sql）、唯一索引、CHECK 约束及 MyBatis-Plus Mapper 读写锁。
 * 支持默认 Testcontainers MySQL 8.4 与外部隔离库（{@code -Dsupply-chain.test.jdbc-url}）。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#2-持久化数据模型073-movie-pricing-templatesql。
 */
class MoviePricingSchemaIntegrationTest {

    /** MySQL 对唯一约束及 CHECK 的稳定错误编号，仅用于验证真实数据库完整性。 */
    private static final int DUPLICATE_KEY = 1062;
    private static final int CHECK_VIOLATED = 3819;
    /** 完整主清单变更集数量（含 001～073、两项历史追加与 072 路由变更）。 */
    private static final long EXPECTED_CHANGESET_COUNT = 76L;
    private static final String MASTER_CHANGELOG = "db/changelog/db.changelog-master.yaml";
    /** 必须启用 USE_BIG_DECIMAL_FOR_FLOATS，避免 readTree 把相差一分钱的超大浮点数判为相等。 */
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    /** 顺序生成唯一夹具编码，保持测试可重复且不依赖随机数。 */
    private static final AtomicLong CODE_SEQUENCE = new AtomicLong();

    private static final String EXTERNAL_JDBC_URL = System.getProperty("supply-chain.test.jdbc-url");

    /** 隔离测试数据库，不依赖本机已有业务库。 */
    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("movie_pricing_schema").withUsername("test").withPassword("test");

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;

    /** 通过真实 Liquibase 执行完整迁移并校验二次启动幂等与五表结构存在性。 */
    @BeforeAll
    static void migrateSchema() throws Exception {
        if (EXTERNAL_JDBC_URL == null) {
            MYSQL.start();
        }
        dataSource = new DriverManagerDataSource(jdbcUrl(), username(), password());
        jdbc = new JdbcTemplate(dataSource);
        try (Connection connection = dataSource.getConnection()) {
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (Liquibase liquibase = new Liquibase(MASTER_CHANGELOG, new ClassLoaderResourceAccessor(), database)) {
                liquibase.update(new Contexts(), new LabelExpression());
                liquibase.update(new Contexts(), new LabelExpression());

                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM DATABASECHANGELOG", Long.class))
                        .isEqualTo(EXPECTED_CHANGESET_COUNT);
                assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID='073-movie-pricing-template' AND EXECTYPE='EXECUTED'",
                        Long.class)).isEqualTo(1L);
                assertThat(tableExists("sc_movie_pricing_template")).isTrue();
                assertThat(tableExists("sc_movie_pricing_template_version")).isTrue();
                assertThat(tableExists("sc_movie_pricing_expression_rule")).isTrue();
                assertThat(tableExists("sc_movie_project_pricing")).isTrue();
                assertThat(tableExists("sc_movie_project_pricing_version")).isTrue();
                assertThat(tableExists("sc_movie_pricing_rule")).isFalse();
            }
        }
    }

    @AfterAll
    static void stopContainer() {
        if (EXTERNAL_JDBC_URL == null && MYSQL.isRunning()) {
            MYSQL.stop();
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

    /** 版本序号与配置结构版本必须为正（schema_version=1），草稿和发布元信息不能互相混用。 */
    @Test
    void versionNumbersAndPublicationFactsAreConstrained() throws SQLException {
        try (Connection connection = connection()) {
            assertCheck(() -> insertTemplateVersion(connection, 6001L, 0, 1, "DRAFT", false));
            assertCheck(() -> insertTemplateVersion(connection, 6001L, 1, 0, "DRAFT", false));
            assertCheck(() -> insertTemplateVersion(connection, 6001L, 1, 1, "PUBLISHED", false));
            assertCheck(() -> insertTemplateVersion(connection, 6001L, 1, 1, "DRAFT", true));
            insertTemplateVersion(connection, 6001L, 1, 1, "DRAFT", false);
            assertDuplicate(() -> insertTemplateVersion(connection, 6001L, 1, 1, "DRAFT", false));
            insertTemplateVersion(connection, 6001L, 2, 1, "PUBLISHED", true);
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

    /** 表达式规则表：同版本 rule_code 唯一（大小写敏感）且 priority 唯一，允许同城市多条不同优先级规则，跨版本互不冲突。 */
    @Test
    void expressionRuleCodeAndPriorityAreUniqueWithinVersion() throws SQLException {
        try (Connection connection = connection()) {
            insertExpressionRule(connection, 8001L, "BJ_RULE", 10, "EXPRESSION", null, null);
            assertDuplicate(() -> insertExpressionRule(connection, 8001L, "BJ_RULE", 20, "EXPRESSION", null, null));
            assertDuplicate(() -> insertExpressionRule(connection, 8001L, "BJ_OTHER", 10, "EXPRESSION", null, null));
            insertExpressionRule(connection, 8001L, "bj_rule", 30, "EXPRESSION", null, null);
            insertExpressionRule(connection, 8002L, "BJ_RULE", 10, "EXPRESSION", null, null);
        }
    }

    /** 表达式规则 priority 必须为正整数 >= 1。 */
    @Test
    void expressionRulePriorityMustBePositive() throws SQLException {
        try (Connection connection = connection()) {
            assertCheck(() -> insertExpressionRule(connection, 8101L, "P_ZERO", 0, "EXPRESSION", null, null));
            assertCheck(() -> insertExpressionRule(connection, 8101L, "P_NEG", -1, "EXPRESSION", null, null));
            insertExpressionRule(connection, 8101L, "P_ONE", 1, "EXPRESSION", null, null);
        }
    }

    /** 表达式规则 VISUAL/EXPRESSION 约束：VISUAL 必须带 visual_schema_version=1 与 JSON 对象；EXPRESSION 两列均须为 SQL NULL；rule_mode 区分大小写。 */
    @Test
    void expressionRuleModeAndVisualColumnsAreConstrained() throws SQLException {
        String validVisualConfig = "{\"conditionMode\":\"CONDITIONS\",\"groupJoin\":\"AND\",\"groups\":[{\"join\":\"AND\",\"conditions\":[{\"field\":\"cityCode\",\"op\":\"EQ\",\"value\":\"110100\"}]}],\"distributionFormula\":{\"mode\":\"DIRECT_MARKET_PRICE\"},\"salesFormula\":{\"mode\":\"DIRECT_MARKET_PRICE\"}}";
        try (Connection connection = connection()) {
            assertCheck(() -> insertExpressionRule(connection, 8201L, "VISUAL_NULL_VER", 10,
                    "VISUAL", null, validVisualConfig));
            assertCheck(() -> insertExpressionRule(connection, 8201L, "VISUAL_ZERO_VER", 11,
                    "VISUAL", 0, validVisualConfig));
            assertCheck(() -> insertExpressionRule(connection, 8201L, "VISUAL_NEG_VER", 12,
                    "VISUAL", -1, validVisualConfig));
            assertCheck(() -> insertExpressionRule(connection, 8201L, "VISUAL_V2_VER", 13,
                    "VISUAL", 2, validVisualConfig));
            assertCheck(() -> insertExpressionRule(connection, 8201L, "VISUAL_SQL_NULL_JSON", 14,
                    "VISUAL", 1, null));
            assertCheck(() -> insertExpressionRule(connection, 8201L, "VISUAL_JSON_NULL", 15,
                    "VISUAL", 1, "null"));
            assertCheck(() -> insertExpressionRule(connection, 8201L, "VISUAL_JSON_ARRAY", 16,
                    "VISUAL", 1, "[]"));
            assertCheck(() -> insertExpressionRule(connection, 8201L, "VISUAL_JSON_NUM", 17,
                    "VISUAL", 1, "123"));
            assertCheck(() -> insertExpressionRule(connection, 8201L, "VISUAL_JSON_STR", 18,
                    "VISUAL", 1, "\"str\""));
            assertCheck(() -> insertExpressionRule(connection, 8201L, "VISUAL_JSON_BOOL", 19,
                    "VISUAL", 1, "true"));
            insertExpressionRule(connection, 8201L, "VISUAL_VALID", 20,
                    "VISUAL", 1, validVisualConfig);

            insertExpressionRule(connection, 8201L, "EXPR_VALID", 30,
                    "EXPRESSION", null, null);
            assertCheck(() -> insertExpressionRule(connection, 8201L, "EXPR_HAS_VER", 31,
                    "EXPRESSION", 1, null));
            assertCheck(() -> insertExpressionRule(connection, 8201L, "EXPR_HAS_CONFIG", 32,
                    "EXPRESSION", null, validVisualConfig));
            assertCheck(() -> insertExpressionRule(connection, 8201L, "EXPR_HAS_JSON_NULL", 33,
                    "EXPRESSION", null, "null"));

            assertCheck(() -> insertExpressionRule(connection, 8201L, "OLD_PRESET_MODE", 40,
                    "PRESET", 1, validVisualConfig));
            assertCheck(() -> insertExpressionRule(connection, 8201L, "BAD_MODE", 41,
                    "UNKNOWN", null, null));
            assertCheck(() -> insertExpressionRule(connection, 8201L, "LOWER_VISUAL", 42,
                    "visual", 1, validVisualConfig));
            assertCheck(() -> insertExpressionRule(connection, 8201L, "LOWER_EXPR", 43,
                    "expression", null, null));
        }
    }

    /** 项目基础公式身份表：每个 listing 至多一条基础公式，快慢票各自独立且乐观锁 version >= 0。 */
    @Test
    void projectPricingIsUniquePerListingAndAllowsSeparateFastSlowListings() throws SQLException {
        try (Connection connection = connection()) {
            insertProjectPricing(connection, 9001L, 1001L, 2001L, 3001L, 3101L, 0L);
            assertDuplicate(() -> insertProjectPricing(connection, 9001L, 1001L, 2001L, 3001L, 3101L, 0L));
            insertProjectPricing(connection, 9002L, 1001L, 2001L, 3002L, 3201L, 0L);
            assertCheck(() -> insertProjectPricing(connection, 9003L, 1001L, 2001L, 3001L, 3101L, -1L));
        }
    }

    /** 项目基础公式版本表：version_no 与 schema_version 均须 >= 1，且同一基础公式下 version_no 唯一。 */
    @Test
    void projectPricingVersionNumbersArePositiveAndUniquePerPricing() throws SQLException {
        try (Connection connection = connection()) {
            assertCheck(() -> insertProjectPricingVersion(connection, 9101L, 0, 1));
            assertCheck(() -> insertProjectPricingVersion(connection, 9101L, 1, 0));
            insertProjectPricingVersion(connection, 9101L, 1, 1);
            assertDuplicate(() -> insertProjectPricingVersion(connection, 9101L, 1, 1));
            insertProjectPricingVersion(connection, 9101L, 2, 1);
            insertProjectPricingVersion(connection, 9102L, 1, 1);
        }
    }

    /** 验证五张电影定价表遵循供应链建表规范：无物理外键、InnoDB/utf8mb4_0900_ai_ci、编码列二进制校对、时间列 DATETIME(3) Asia/Shanghai 与金额单位注释。 */
    @Test
    void moviePricingTablesFollowSupplyChainSchemaConventions() {
        List<String> movieTables = List.of(
                "sc_movie_pricing_template",
                "sc_movie_pricing_template_version",
                "sc_movie_pricing_expression_rule",
                "sc_movie_project_pricing",
                "sc_movie_project_pricing_version");

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.REFERENTIAL_CONSTRAINTS "
                        + "WHERE CONSTRAINT_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME IN ('sc_movie_pricing_template','sc_movie_pricing_template_version',"
                        + "'sc_movie_pricing_expression_rule','sc_movie_project_pricing','sc_movie_project_pricing_version')",
                Long.class)).isZero();

        for (String table : movieTables) {
            Map<String, Object> meta = jdbc.queryForMap(
                    "SELECT ENGINE, TABLE_COLLATION FROM information_schema.TABLES "
                            + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?",
                    table);
            assertThat(meta.get("ENGINE")).isEqualTo("InnoDB");
            assertThat(meta.get("TABLE_COLLATION")).isEqualTo("utf8mb4_0900_ai_ci");
        }

        assertThat(jdbc.queryForList(
                "SELECT COLLATION_NAME FROM information_schema.COLUMNS "
                        + "WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND ((TABLE_NAME = 'sc_movie_pricing_template' AND COLUMN_NAME = 'template_code') "
                        + "  OR (TABLE_NAME = 'sc_movie_pricing_expression_rule' AND COLUMN_NAME = 'rule_code'))",
                String.class)).containsOnly("utf8mb4_bin");

        assertThat(jdbc.queryForObject(
                "SELECT COLLATION_NAME FROM information_schema.COLUMNS "
                        + "WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME = 'sc_movie_pricing_expression_rule' AND COLUMN_NAME = 'rule_mode'",
                String.class)).isEqualTo("utf8mb4_0900_as_cs");

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.COLUMNS "
                        + "WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME = 'sc_movie_pricing_expression_rule' "
                        + "AND COLUMN_NAME IN ('preset_code','preset_version','params_json')",
                Long.class)).isZero();

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.COLUMNS "
                        + "WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME IN ('sc_movie_pricing_template','sc_movie_pricing_template_version',"
                        + "'sc_movie_pricing_expression_rule','sc_movie_project_pricing','sc_movie_project_pricing_version') "
                        + "AND DATA_TYPE = 'datetime' AND DATETIME_PRECISION = 3 "
                        + "AND COLUMN_COMMENT LIKE '%Asia/Shanghai%' AND UPPER(COLUMN_COMMENT) NOT LIKE '%UTC%'",
                Long.class)).isEqualTo(9L);

        assertThat(jdbc.queryForList(
                "SELECT COLUMN_COMMENT FROM information_schema.COLUMNS "
                        + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sc_movie_pricing_expression_rule' "
                        + "AND COLUMN_NAME IN ('distribution_price_expression','sales_price_expression')",
                String.class)).allSatisfy(comment -> assertThat(comment).contains("单位人民币元"));
    }

    /** 使用独立 Spring 数据源上下文验证电影定价 Mapper 的读写排序、删除、行锁查询与 @Version 乐观锁递增。 */
    @Test
    void moviePricingMappersPersistReadLockAndEnforceOptimisticLocking() throws Exception {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(SupplyChainDataSourceConfiguration.class)
                .web(WebApplicationType.NONE)
                .properties(Map.of(
                        "aifuli.supply-chain.enabled", true,
                        "aifuli.supply-chain.datasource.url", jdbcUrl(),
                        "aifuli.supply-chain.datasource.username", username(),
                        "aifuli.supply-chain.datasource.password", password(),
                        "aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver"))
                .run()) {
            MoviePricingExpressionRuleMapper ruleMapper = context.getBean(MoviePricingExpressionRuleMapper.class);
            MovieProjectPricingMapper projectPricingMapper = context.getBean(MovieProjectPricingMapper.class);
            MovieProjectPricingVersionMapper projectPricingVersionMapper = context.getBean(MovieProjectPricingVersionMapper.class);
            TransactionTemplate tx = new TransactionTemplate(
                    context.getBean("supplyChainTransactionManager", PlatformTransactionManager.class));

            LocalDateTime now = LocalDateTime.of(2026, 11, 24, 14, 0, 0);
            String ancillaryJson = "{\"ancillarySchemaVersion\":1,\"serviceFeeRule\":{\"percentage\":1,\"operator\":\"ADD\",\"operand\":0,\"hideCopy\":true,\"copy\":null},\"hideRule\":{\"distributionThresholdPercent\":0,\"salesThresholdPercent\":null},\"taxMetadata\":{\"taxIncluded\":false,\"taxRateCode\":\"NON_TAXABLE\",\"taxRateLabel\":\"不征税\"}}";
            String visualConfigJson = "{\"conditionMode\":\"CONDITIONS\",\"groupJoin\":\"AND\",\"groups\":[{\"join\":\"AND\",\"conditions\":[{\"field\":\"cityCode\",\"op\":\"EQ\",\"value\":\"110100\"},{\"field\":\"quantity\",\"op\":\"GE\",\"value\":2}]}],\"distributionFormula\":{\"mode\":\"FORMULA\",\"base\":\"MARKET_PRICE\",\"factor\":0.85,\"operator\":\"ADD\",\"operand\":2},\"salesFormula\":{\"mode\":\"FORMULA\",\"base\":\"MARKET_PRICE\",\"factor\":0.9,\"operator\":\"ADD\",\"operand\":3}}";

            MoviePricingExpressionRuleDO highPriority = MoviePricingExpressionRuleDO.builder()
                    .templateVersionId(70001L)
                    .ruleCode("BJ_MULTI_TICKET")
                    .ruleName("北京满2张优惠")
                    .priority(10)
                    .ruleMode("VISUAL")
                    .visualSchemaVersion(1)
                    .visualConfigJson(visualConfigJson)
                    .conditionExpression("(cityCode == \"110100\" && quantity >= 2)")
                    .distributionPriceExpression("marketPrice * 0.85 + 2")
                    .salesPriceExpression("marketPrice * 0.9 + 3")
                    .ancillaryConfigJson(ancillaryJson)
                    .createdAt(now)
                    .build();
            MoviePricingExpressionRuleDO lowPriority = MoviePricingExpressionRuleDO.builder()
                    .templateVersionId(70001L)
                    .ruleCode("CINEMA_SPECIAL")
                    .ruleName("指定影院一口折扣")
                    .priority(20)
                    .ruleMode("EXPRESSION")
                    .conditionExpression("cinemaCode == '11010002'")
                    .distributionPriceExpression("marketPrice * 0.88 + 1.00")
                    .salesPriceExpression("marketPrice * 0.93 + 2.00")
                    .ancillaryConfigJson(ancillaryJson)
                    .createdAt(now)
                    .build();
            MoviePricingExpressionRuleDO otherVersionRule = MoviePricingExpressionRuleDO.builder()
                    .templateVersionId(70002L)
                    .ruleCode("OTHER_VERSION_RULE")
                    .ruleName("其他版本规则")
                    .priority(10)
                    .ruleMode("EXPRESSION")
                    .conditionExpression("true")
                    .distributionPriceExpression("marketPrice")
                    .salesPriceExpression("marketPrice")
                    .ancillaryConfigJson(ancillaryJson)
                    .createdAt(now)
                    .build();

            ruleMapper.insert(lowPriority);
            ruleMapper.insert(highPriority);
            ruleMapper.insert(otherVersionRule);

            List<MoviePricingExpressionRuleDO> ordered = ruleMapper.selectListByTemplateVersionIdOrderByPriorityAsc(70001L);
            assertThat(ordered).extracting(MoviePricingExpressionRuleDO::getRuleCode)
                    .containsExactly("BJ_MULTI_TICKET", "CINEMA_SPECIAL");
            assertThat(ordered).extracting(MoviePricingExpressionRuleDO::getPriority)
                    .containsExactly(10, 20);
            assertThat(ordered.get(0).getRuleMode()).isEqualTo("VISUAL");
            assertThat(ordered.get(0).getVisualSchemaVersion()).isEqualTo(1);
            assertThat(JSON.readTree(ordered.get(0).getVisualConfigJson())).isEqualTo(JSON.readTree(visualConfigJson));
            assertThat(JSON.readTree(ordered.get(0).getAncillaryConfigJson())).isEqualTo(JSON.readTree(ancillaryJson));
            assertThat(ordered.get(1).getRuleMode()).isEqualTo("EXPRESSION");
            assertThat(ordered.get(1).getVisualSchemaVersion()).isNull();
            assertThat(ordered.get(1).getVisualConfigJson()).isNull();

            assertThat(ruleMapper.deleteByTemplateVersionId(70001L)).isEqualTo(2);
            assertThat(ruleMapper.selectListByTemplateVersionIdOrderByPriorityAsc(70001L)).isEmpty();
            assertThat(ruleMapper.selectListByTemplateVersionIdOrderByPriorityAsc(70002L)).hasSize(1);

            MovieProjectPricingDO identity = MovieProjectPricingDO.builder()
                    .listingId(88001L)
                    .buyerId(1001L)
                    .projectId(2001L)
                    .platformSpuId(3001L)
                    .platformSkuId(3101L)
                    .currentVersionId(null)
                    .version(0L)
                    .createdAt(now)
                    .updatedAt(now)
                    .createdBy(1L)
                    .updatedBy(1L)
                    .build();
            projectPricingMapper.insert(identity);

            String configJsonV1 = "{\"distributionRule\":{\"mode\":\"CUSTOM\",\"base\":\"MARKET_PRICE\",\"percentage\":92,\"operator\":\"ADD\",\"operand\":1.00}}";
            // 同一个合法直接市场价分别用省略参数和显式 null 表示，验证分销与销售版本原稿都可回读。
            String configJsonV2 = """
                    {
                      "distributionRule": {"mode": "DIRECT_MARKET_PRICE"},
                      "salesRule": {"mode": "DIRECT_MARKET_PRICE", "base": null, "percentage": null, "operator": null, "operand": null},
                      "serviceFeeRule": {"percentage": 1, "operator": "ADD", "operand": 0, "hideCopy": true, "copy": null},
                      "hideRule": {"distributionThresholdPercent": 0, "salesThresholdPercent": null},
                      "taxMetadata": {"taxIncluded": false, "taxRateCode": "NON_TAXABLE", "taxRateLabel": "不征税"}
                    }
                    """;
            DynamicPricingConfig directConfig = JSON.readValue(configJsonV2, DynamicPricingConfig.class);
            assertThat(directConfig.distributionRule()).isEqualTo(directConfig.salesRule());
            MovieProjectPricingVersionDO firstVersion = MovieProjectPricingVersionDO.builder()
                    .projectPricingId(identity.getId())
                    .versionNo(1)
                    .schemaVersion(1)
                    .pricingConfigJson(configJsonV1)
                    .publishedBy(1L)
                    .publishedAt(now)
                    .createdAt(now)
                    .build();
            MovieProjectPricingVersionDO secondVersion = MovieProjectPricingVersionDO.builder()
                    .projectPricingId(identity.getId())
                    .versionNo(2)
                    .schemaVersion(1)
                    .pricingConfigJson(configJsonV2)
                    .publishedBy(1L)
                    .publishedAt(now.plusMinutes(1))
                    .createdAt(now.plusMinutes(1))
                    .build();
            projectPricingVersionMapper.insert(firstVersion);
            projectPricingVersionMapper.insert(secondVersion);

            MovieProjectPricingVersionDO latest = projectPricingVersionMapper.selectLatest(identity.getId());
            assertThat(latest.getVersionNo()).isEqualTo(2);
            assertThat(JSON.readTree(latest.getPricingConfigJson())).isEqualTo(JSON.readTree(configJsonV2));
            assertThat(JSON.readValue(latest.getPricingConfigJson(), DynamicPricingConfig.class)).isEqualTo(directConfig);
            assertThat(projectPricingVersionMapper.selectByProjectPricingIdAndVersionNo(identity.getId(), 1).getId())
                    .isEqualTo(firstVersion.getId());
            assertThat(projectPricingVersionMapper.selectListByIds(List.of(firstVersion.getId(), secondVersion.getId())))
                    .hasSize(2);
            assertThat(projectPricingVersionMapper.selectListByIds(List.of())).isEmpty();

            tx.executeWithoutResult(status -> {
                MovieProjectPricingDO locked = projectPricingMapper.selectByListingIdForUpdate(88001L);
                assertThat(locked).isNotNull();
                locked.setCurrentVersionId(secondVersion.getId());
                locked.setUpdatedAt(now.plusMinutes(2));
                locked.setUpdatedBy(2L);
                assertThat(projectPricingMapper.updateById(locked)).isEqualTo(1);
                assertThat(locked.getVersion()).isEqualTo(1L);
            });

            MovieProjectPricingDO stale = MovieProjectPricingDO.builder()
                    .id(identity.getId())
                    .listingId(88001L)
                    .buyerId(1001L)
                    .projectId(2001L)
                    .platformSpuId(3001L)
                    .platformSkuId(3101L)
                    .currentVersionId(firstVersion.getId())
                    .version(0L)
                    .updatedAt(now.plusMinutes(3))
                    .updatedBy(3L)
                    .build();
            assertThat(projectPricingMapper.updateById(stale)).isZero();

            MovieProjectPricingDO refreshed = projectPricingMapper.selectByListingId(88001L);
            assertThat(refreshed.getCurrentVersionId()).isEqualTo(secondVersion.getId());
            assertThat(refreshed.getVersion()).isEqualTo(1L);
            assertThat(projectPricingMapper.selectListByListingIds(List.of(88001L))).hasSize(1);
            assertThat(projectPricingMapper.selectListByListingIds(List.of())).isEmpty();
            assertThat(projectPricingMapper.selectListByProjectIdAndPlatformSkuId(2001L, 3101L))
                    .extracting(MovieProjectPricingDO::getListingId)
                    .contains(88001L);
        }
    }

    /**
     * 验证真实 MySQL JSON 往返无损性：禁止 ObjectMapper 退化为 double 比较漏检 0.01 漂移，
     * 并断言无损上界内的 VISUAL 配置落库读回后重新编译的三条表达式与落库三式逐字一致。
     */
    @Test
    void losslessJsonRoundTripPreservesMaxBoundaryDecimalsAndRecompilesIdentically() throws Exception {
        assertThat(JSON.readTree("{\"operand\":140737488355328.01}"))
                .isNotEqualTo(JSON.readTree("{\"operand\":140737488355328.0}"));

        PricingSceneSchema movieSchema = PricingSceneSchema.forScene(PricingScene.MOVIE);
        PricingVisualRule sourceRule = new PricingVisualRule(
                ConditionMode.CONDITIONS,
                LogicalJoin.AND,
                List.of(new ConditionGroup(LogicalJoin.AND, List.of(
                        new ConditionLeaf("filmScore", PricingConditionOperator.GE, new BigDecimal("99.9")),
                        new ConditionLeaf("cityCode", PricingConditionOperator.IN, List.of("110100", "310100"))))),
                PriceFormula.formula(PriceBase.MARKET_PRICE, new BigDecimal("999999.9999"),
                        FormulaOperator.ADD, new BigDecimal("999999999.99")),
                PriceFormula.formula(PriceBase.SUPPLY_PRICE, new BigDecimal("999999.9999"),
                        FormulaOperator.SUBTRACT, new BigDecimal("999999999.99")));
        PricingVisualExpressions compiled = PricingVisualRuleCompiler.compile(
                movieSchema, PricingVisualRule.CURRENT_SCHEMA_VERSION, sourceRule);

        String visualConfigJson = "{\"conditionMode\":\"CONDITIONS\",\"groupJoin\":\"AND\",\"groups\":[{\"join\":\"AND\",\"conditions\":["
                + "{\"field\":\"filmScore\",\"op\":\"GE\",\"value\":99.9},"
                + "{\"field\":\"cityCode\",\"op\":\"IN\",\"value\":[\"110100\",\"310100\"]}"
                + "]}],"
                + "\"distributionFormula\":{\"mode\":\"FORMULA\",\"base\":\"MARKET_PRICE\",\"factor\":999999.9999,\"operator\":\"ADD\",\"operand\":999999999.99},"
                + "\"salesFormula\":{\"mode\":\"FORMULA\",\"base\":\"SUPPLY_PRICE\",\"factor\":999999.9999,\"operator\":\"SUBTRACT\",\"operand\":999999999.99}}";
        String ancillaryJson = "{\"ancillarySchemaVersion\":1,"
                + "\"serviceFeeRule\":{\"percentage\":99999999.99,\"operator\":\"ADD\",\"operand\":999999999.99,\"hideCopy\":true,\"copy\":null},"
                + "\"hideRule\":{\"distributionThresholdPercent\":99.99,\"salesThresholdPercent\":100},"
                + "\"taxMetadata\":{\"taxIncluded\":false,\"taxRateCode\":\"NON_TAXABLE\",\"taxRateLabel\":\"不征税\"}}";
        String pricingConfigJson = "{\"distributionRule\":{\"mode\":\"CUSTOM\",\"base\":\"MARKET_PRICE\",\"percentage\":99999999.99,\"operator\":\"ADD\",\"operand\":999999999.99},"
                + "\"salesRule\":{\"mode\":\"CUSTOM\",\"base\":\"MARKET_PRICE\",\"percentage\":99999999.99,\"operator\":\"MULTIPLY\",\"operand\":999999.9999},"
                + "\"serviceFeeRule\":{\"percentage\":99999999.99,\"operator\":\"ADD\",\"operand\":999999999.99,\"hideCopy\":true,\"copy\":null},"
                + "\"hideRule\":{\"distributionThresholdPercent\":99.99,\"salesThresholdPercent\":100},"
                + "\"taxMetadata\":{\"taxIncluded\":false,\"taxRateCode\":\"NON_TAXABLE\",\"taxRateLabel\":\"不征税\"}}";

        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(SupplyChainDataSourceConfiguration.class)
                .web(WebApplicationType.NONE)
                .properties(Map.of(
                        "aifuli.supply-chain.enabled", true,
                        "aifuli.supply-chain.datasource.url", jdbcUrl(),
                        "aifuli.supply-chain.datasource.username", username(),
                        "aifuli.supply-chain.datasource.password", password(),
                        "aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver"))
                .run()) {
            MoviePricingExpressionRuleMapper ruleMapper = context.getBean(MoviePricingExpressionRuleMapper.class);
            MovieProjectPricingMapper projectPricingMapper = context.getBean(MovieProjectPricingMapper.class);
            MovieProjectPricingVersionMapper projectPricingVersionMapper = context.getBean(MovieProjectPricingVersionMapper.class);
            LocalDateTime now = LocalDateTime.of(2026, 11, 25, 20, 0, 0);

            ruleMapper.insert(MoviePricingExpressionRuleDO.builder()
                    .templateVersionId(70099L)
                    .ruleCode("BOUNDARY_LOSSLESS")
                    .ruleName("无损边界测试")
                    .priority(10)
                    .ruleMode("VISUAL")
                    .visualSchemaVersion(1)
                    .visualConfigJson(visualConfigJson)
                    .conditionExpression(compiled.conditionExpression())
                    .distributionPriceExpression(compiled.distributionPriceExpression())
                    .salesPriceExpression(compiled.salesPriceExpression())
                    .ancillaryConfigJson(ancillaryJson)
                    .createdAt(now)
                    .build());

            List<MoviePricingExpressionRuleDO> readBack = ruleMapper.selectListByTemplateVersionIdOrderByPriorityAsc(70099L);
            assertThat(readBack).hasSize(1);
            MoviePricingExpressionRuleDO persistedRule = readBack.getFirst();
            JsonNode persistedVisualNode = JSON.readTree(persistedRule.getVisualConfigJson());
            assertThat(persistedVisualNode).isEqualTo(JSON.readTree(visualConfigJson));
            assertThat(JSON.readTree(persistedRule.getAncillaryConfigJson())).isEqualTo(JSON.readTree(ancillaryJson));

            PricingVisualRule reconstructed = reconstructVisualRule(persistedVisualNode);
            PricingVisualExpressions recompiled = PricingVisualRuleCompiler.compile(
                    movieSchema, persistedRule.getVisualSchemaVersion(), reconstructed);
            assertThat(recompiled.conditionExpression()).isEqualTo(persistedRule.getConditionExpression());
            assertThat(recompiled.distributionPriceExpression()).isEqualTo(persistedRule.getDistributionPriceExpression());
            assertThat(recompiled.salesPriceExpression()).isEqualTo(persistedRule.getSalesPriceExpression());

            MovieProjectPricingDO projectPricing = MovieProjectPricingDO.builder()
                    .listingId(88099L)
                    .buyerId(1001L)
                    .projectId(2001L)
                    .platformSpuId(3001L)
                    .platformSkuId(3101L)
                    .currentVersionId(null)
                    .version(0L)
                    .createdAt(now)
                    .updatedAt(now)
                    .createdBy(1L)
                    .updatedBy(1L)
                    .build();
            projectPricingMapper.insert(projectPricing);
            projectPricingVersionMapper.insert(MovieProjectPricingVersionDO.builder()
                    .projectPricingId(projectPricing.getId())
                    .versionNo(1)
                    .schemaVersion(1)
                    .pricingConfigJson(pricingConfigJson)
                    .publishedBy(1L)
                    .publishedAt(now)
                    .createdAt(now)
                    .build());
            MovieProjectPricingVersionDO latestVersion = projectPricingVersionMapper.selectLatest(projectPricing.getId());
            assertThat(JSON.readTree(latestVersion.getPricingConfigJson())).isEqualTo(JSON.readTree(pricingConfigJson));
        }
    }

    private static PricingVisualRule reconstructVisualRule(JsonNode root) {
        List<ConditionGroup> groups = new java.util.ArrayList<>();
        for (JsonNode groupNode : root.path("groups")) {
            List<ConditionLeaf> leaves = new java.util.ArrayList<>();
            for (JsonNode leafNode : groupNode.path("conditions")) {
                String field = leafNode.path("field").asText();
                PricingConditionOperator op = PricingConditionOperator.valueOf(leafNode.path("op").asText());
                JsonNode valNode = leafNode.path("value");
                Object value;
                if (op.isMultiValue()) {
                    List<String> items = new java.util.ArrayList<>();
                    for (JsonNode item : valNode) {
                        items.add(item.asText());
                    }
                    value = items;
                } else if (valNode.isNumber()) {
                    value = valNode.decimalValue();
                } else if (valNode.isBoolean()) {
                    value = valNode.booleanValue();
                } else {
                    value = valNode.asText();
                }
                leaves.add(new ConditionLeaf(field, op, value));
            }
            groups.add(new ConditionGroup(LogicalJoin.valueOf(groupNode.path("join").asText()), leaves));
        }
        return new PricingVisualRule(
                ConditionMode.valueOf(root.path("conditionMode").asText()),
                LogicalJoin.valueOf(root.path("groupJoin").asText()),
                groups,
                reconstructFormula(root.path("distributionFormula")),
                reconstructFormula(root.path("salesFormula")));
    }

    private static PriceFormula reconstructFormula(JsonNode formulaNode) {
        FormulaMode mode = FormulaMode.valueOf(formulaNode.path("mode").asText());
        if (mode == FormulaMode.DIRECT_MARKET_PRICE) {
            return PriceFormula.directMarketPrice();
        }
        return PriceFormula.formula(
                PriceBase.valueOf(formulaNode.path("base").asText()),
                formulaNode.path("factor").decimalValue(),
                FormulaOperator.valueOf(formulaNode.path("operator").asText()),
                formulaNode.path("operand").decimalValue());
    }

    private static boolean tableExists(String tableName) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?",
                Long.class, tableName);
        return count != null && count > 0;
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

    /** 发布事实必须一次写全，草稿没有发布人和发布时间。 */
    private static void insertTemplateVersion(Connection connection, long templateId, int versionNo,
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

    /** 插入表达式规则最小测试行，集中覆盖唯一键与 VISUAL/EXPRESSION CHECK 边界。 */
    private static void insertExpressionRule(Connection connection, long templateVersionId, String ruleCode,
                                             int priority, String ruleMode, Integer visualSchemaVersion,
                                             String visualConfigJson) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO sc_movie_pricing_expression_rule "
                        + "(template_version_id,rule_code,rule_name,priority,rule_mode,visual_schema_version,"
                        + "visual_config_json,condition_expression,distribution_price_expression,sales_price_expression,"
                        + "ancillary_config_json,created_at) "
                        + "VALUES (?, ?, '规则约束测试', ?, ?, ?, ?, 'true', 'marketPrice', 'marketPrice', '{}', NOW(3))")) {
            statement.setLong(1, templateVersionId);
            statement.setString(2, ruleCode);
            statement.setInt(3, priority);
            statement.setString(4, ruleMode);
            statement.setObject(5, visualSchemaVersion);
            statement.setObject(6, visualConfigJson);
            statement.executeUpdate();
        }
    }

    /** 插入项目基础公式身份最小行。 */
    private static void insertProjectPricing(Connection connection, long listingId, long buyerId,
                                             long projectId, long spuId, long skuId, long version) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO sc_movie_project_pricing "
                        + "(listing_id,buyer_id,project_id,platform_spu_id,platform_sku_id,version,created_at,updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, NOW(3), NOW(3))")) {
            statement.setLong(1, listingId);
            statement.setLong(2, buyerId);
            statement.setLong(3, projectId);
            statement.setLong(4, spuId);
            statement.setLong(5, skuId);
            statement.setLong(6, version);
            statement.executeUpdate();
        }
    }

    /** 插入项目基础公式版本最小行。 */
    private static void insertProjectPricingVersion(Connection connection, long projectPricingId,
                                                    int versionNo, int schemaVersion) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO sc_movie_project_pricing_version "
                        + "(project_pricing_id,version_no,schema_version,pricing_config_json,published_by,published_at,created_at) "
                        + "VALUES (?, ?, ?, '{}', 1, NOW(3), NOW(3))")) {
            statement.setLong(1, projectPricingId);
            statement.setInt(2, versionNo);
            statement.setInt(3, schemaVersion);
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

    private static Connection connection() throws SQLException {
        return dataSource.getConnection();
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

    /** 可抛出 JDBC 异常的最小测试动作。 */
    @FunctionalInterface
    private interface SqlAction {
        void run() throws SQLException;
    }
}
