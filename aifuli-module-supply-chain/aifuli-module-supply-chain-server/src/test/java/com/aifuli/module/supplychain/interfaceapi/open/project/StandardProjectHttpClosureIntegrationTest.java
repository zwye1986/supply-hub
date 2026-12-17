package com.aifuli.module.supplychain.interfaceapi.open.project;

import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.module.supplychain.SupplyChainServerApplication;
import com.aifuli.module.supplychain.api.auth.ProjectAppAuthCredentials;
import com.aifuli.module.supplychain.api.auth.ProjectAppAuthSigner;
import com.aifuli.module.supplychain.api.auth.ProjectAuthOperations;
import com.aifuli.module.supplychain.api.pricing.dto.StandardPricingQuoteReqDTO;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationExecuteHandler;
import com.aifuli.module.supplychain.border.fulfillment.application.RechargeFrequencyMigrationGateService;
import com.aifuli.module.supplychain.infrastructure.auth.LocalEnvelopeAppKeyCodec;
import com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort;
import com.aifuli.module.supplychain.infrastructure.security.RechargeFrequencyIdentityKeyProvider;
import com.aifuli.module.supplychain.infrastructure.timer.TimerTaskContext;
import com.aifuli.module.supplychain.supplieradapter.metadata.Capability;
import com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityDO;
import com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityMapper;
import com.aifuli.module.supplychain.supplieradapter.metadata.PublishedConnectorConfigurationResolver;
import com.aifuli.module.supplychain.testsupport.RoutingPolicyPresetFixture;
import com.aifuli.module.supplychain.tradecore.account.application.BuyerAccountOpeningService;
import com.aifuli.module.supplychain.tradecore.account.domain.Money;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerCommandService;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProjectDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProjectMapper;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProjectStatus;
import com.aifuli.module.supplychain.tradecore.catalog.application.BuyerListingPublicationService;
import com.aifuli.module.supplychain.tradecore.catalog.application.BuyerCatalogProperties;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.BuyerListingAvailabilityDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.BuyerListingDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.ProjectSkuPricingVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BuyerListingAvailabilityMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BuyerListingMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.StandardPricingQuoteMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.BuyerListingManagementMode;
import com.aifuli.module.supplychain.tradecore.catalog.domain.BuyerListingStatus;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.catalog.domain.FulfillmentType;
import com.aifuli.module.supplychain.tradecore.catalog.domain.ListingAvailability;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericBatchPricingService;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericBatchPricingService.CurrentProjectPricing;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.FixedOperator;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.FormulaRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.HideRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.PriceMode;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.PricingConfig;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.PricingStatus;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.ServiceFeeRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.TaxMetadata;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.PricingTaxRateCodes;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.StandardPricingQuoteService;
import com.aifuli.module.supplychain.routing.application.RoutingPolicyPublicationService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierCooperativeProductService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierSupplyScopeService;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.CredentialSlotDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.InventorySourceDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.CredentialSlotMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.InventorySourceMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.ConnectorVersionStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.InventorySourceStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferPriceMode;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplyMode;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplierStatus;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestTemplate;
import org.testcontainers.containers.MySQLContainer;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ASSET_QUERY_ORDER_NOT_ACCEPTED;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ASSET_QUERY_ORDER_TERMINATED;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ASSET_QUERY_UNSUPPORTED_PRODUCT_TYPE;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.BUYER_AUTH_INVALID;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SUPPLY_CHAIN_ORDER_NOT_FOUND;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 标准项目 HTTP 接入与自动化闭环集成测试。
 * 真实 MySQL + Liquibase、真实 WebServer、真实 HMAC 签名与 Filter、生产 Controller 与 Facade。
 * 设计依据：
 * {@code docs/superpowers/specs/2026-10-02-standard-project-http-transport-design.md#5-自动化http闭环与完成判定}。
 */
class StandardProjectHttpClosureIntegrationTest {

    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain")
            .withUsername("supply_chain")
            .withPassword("supply_chain");
    private static final String EXTERNAL_JDBC_URL = System.getProperty("supply-chain.test.jdbc-url");

    private static final byte[] MASTER_KEY = Base64.getDecoder()
            .decode("MDEyMzQ1Njc4OWFiY2RlZmdoaWprbG1ub3BxcnN0dXY=");

    private static final long BUYER_ID = 9_500_001L;
    private static final String BUYER_CODE = "BUYER_CLOSURE_IT";
    private static final long PROJECT_A_ID = 9_510_001L;
    private static final String PROJECT_A_CODE = "PRJ_CLOSURE_A";
    private static final long PROJECT_B_ID = 9_510_002L;
    private static final String PROJECT_B_CODE = "PRJ_CLOSURE_B";

    private static final String APP_A = "app-closure-a";
    private static final String APP_B = "app-closure-b";
    private static final String APP_KEY = "test-closure-app-key-secret-32-chars-long";
    private static final int KEY_VERSION = 1;

    private static final String SKU_VOUCHER_CODE = "SKU_001_001";
    private static final String BUYER_SKU_VOUCHER = "BUYER_SKU_VOUCHER_100";
    private static final String SKU_DIRECT_CODE = "SKU_002_001";
    private static final String BUYER_SKU_DIRECT = "BUYER_SKU_DIRECT_100";

    private static final String SOURCE_SYSTEM = "AIFULI_MALL";
    private static final String EXTERNAL_TENANT_ID = "tenant-closure";

    /** 供应商 HTTP 挡板凭证（EnvironmentCredentialProvider 经命令行注入的 env:QNM_CREDENTIAL）。 */
    private static final String QNM_CREDENTIAL = "qnm-closure-credential";
    /** 轮换后的项目应用密钥（keyVersion=2）。 */
    private static final String APP_KEY_V2 = "test-closure-app-key-v2-secret-32ch";

    private static final String ORDERS_PATH = ProjectAuthOperations.STANDARD_ORDERS_PATH;
    private static final String QUERY_PATH = ORDERS_PATH + "/query";
    private static final String ASSETS_PATH = ORDERS_PATH + "/assets/query";

    private static final AtomicLong UNIQUE_SEQ = new AtomicLong(1000);
    private static final RestTemplate REST = new RestTemplate();
    /** 本地 QNM 供应商 HTTP 挡板：履约外呼不再被 JDBC 模拟替代，走真实适配器与状态机。 */
    private static final MockWebServer MOCK_SUPPLIER = new MockWebServer();

    private static final String V2_PATH = "/open-api/supply-chain/project/v2/orders";

    private static final org.testcontainers.containers.GenericContainer<?> ORDER_REDIS =
            new org.testcontainers.containers.GenericContainer<>("redis:7.4").withExposedPorts(6379);
    private static org.redisson.api.RedissonClient orderRedisClient;
    private static ConfigurableApplicationContext server;
    private static String baseUrl;
    private static JdbcTemplate jdbc;
    private static ObjectMapper objectMapper;
    private static StandardPricingQuoteService quoteService;
    private static EnvelopeCryptoPort envelopeCrypto;

    @BeforeAll
    static void start() throws Throwable {
        if (EXTERNAL_JDBC_URL == null) {
            MYSQL.start();
        }
        MOCK_SUPPLIER.start();
        ORDER_REDIS.start();
        var redisConfig = new org.redisson.config.Config();
        redisConfig.useSingleServer().setAddress("redis://" + ORDER_REDIS.getHost() + ":" + ORDER_REDIS.getMappedPort(6379));
        orderRedisClient = org.redisson.Redisson.create(redisConfig);
        server = new SpringApplicationBuilder(SupplyChainServerApplication.class, TestOverrides.class)
                // 真实进程只扫描生产组件；其它测试的裸 @Configuration 不得污染 HTTP fixture。
                .initializers(context -> context.getBeanFactory().registerSingleton("httpFixtureTypeExcludeFilter",
                        new org.springframework.boot.context.TypeExcludeFilter() {
                            @Override
                            public boolean match(org.springframework.core.type.classreading.MetadataReader reader,
                                                 org.springframework.core.type.classreading.MetadataReaderFactory factory) {
                                return reader.getResource().toString().contains("/test-classes/");
                            }
                        }))
                .run(commandLineArguments());
        WebServerApplicationContext webContext = (WebServerApplicationContext) server;
        int port = webContext.getWebServer().getPort();
        baseUrl = "http://127.0.0.1:" + port;

        DataSource dataSource = server.getBean("supplyChainDataSource", DataSource.class);
        jdbc = new JdbcTemplate(dataSource);
        objectMapper = server.getBean(ObjectMapper.class);
        quoteService = server.getBean(StandardPricingQuoteService.class);
        envelopeCrypto = server.getBean(EnvelopeCryptoPort.class);

        seedFixtures();
        // 供应商连接版本指向本地挡板，履约外呼 /GameOrder/Send(SendKm)/Query 全部进入测试闭环
        String mockBaseUrl = MOCK_SUPPLIER.url("/").toString();
        jdbc.update("UPDATE sc_supplier_connector_version SET base_url = ?",
                mockBaseUrl.endsWith("/") ? mockBaseUrl.substring(0, mockBaseUrl.length() - 1) : mockBaseUrl);
    }

    @AfterAll
    static void stop() throws Exception {
        if (server != null) {
            server.close();
        }
        MOCK_SUPPLIER.shutdown();
        if (orderRedisClient != null) orderRedisClient.shutdown();
        ORDER_REDIS.stop();
        if (EXTERNAL_JDBC_URL == null && MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    private enum PauseStage { BEFORE_ACCEPT, AFTER_ADMISSION }
    private static volatile AcceptancePause acceptancePause;
    private record AcceptancePause(String buyerOrderNo, PauseStage stage,
                                   java.util.concurrent.CountDownLatch reached,
                                   java.util.concurrent.CountDownLatch release) { }
    /** 首冻独立事务已提交、最终受理事务尚未开启时的一次性中断标记，用于复现进程中断后的同参续跑。 */
    private static volatile String interruptBeforeAcceptance;
    /** 首冻独立事务已提交、最终受理事务执行时的一次性可重试拒绝标记，用于模拟最终受理阶段失败保留报价。 */
    private static volatile String failAcceptanceOnce;

    private static final String ENTRY_PATH = "/admin-api/supply-chain/orders/entry/projects";
    private static final long ENTRY_USER = 81L;
    private static final long READ_USER = 82L;
    private static final long ADMIN_USER = 83L;

    @Test
    void adminNumberAllocationRequiresCreatePermissionAndDoesNotCreateBusinessOrder() {
        String path = ENTRY_PATH + "/order-numbers";
        for (Long user : new Long[]{null, READ_USER}) {
            assertThat(adminHttp(HttpMethod.POST, path, null, user).getCode())
                    .isEqualTo(user == null ? 401 : 403);
        }
        long orders = jdbc.queryForObject("SELECT COUNT(*) FROM sc_supply_chain_order", Long.class);
        long reservations = jdbc.queryForObject("SELECT COUNT(*) FROM sc_fund_reservation", Long.class);
        var allocated = new java.util.HashSet<String>();
        for (long user : new long[]{ENTRY_USER, ADMIN_USER}) {
            HttpHeaders headers = httpHeadersWithJsonOnly();
            String login = "{\"id\":" + user + ",\"userType\":2,\"tenantId\":1,\"visitTenantId\":1}";
            headers.set("login-user", java.net.URLEncoder.encode(login, StandardCharsets.UTF_8));
            var result = REST.exchange(baseUrl + path, HttpMethod.POST, new HttpEntity<>(headers),
                    new ParameterizedTypeReference<CommonResult<String>>() {}).getBody();
            assertThat(result.getCode()).isZero();
            assertThat(result.getData()).matches("PO_[0-9]{24}");
            allocated.add(result.getData());
        }
        assertThat(allocated).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supply_chain_order", Long.class)).isEqualTo(orders);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fund_reservation", Long.class)).isEqualTo(reservations);
    }

    /**
     * 管理端沿真实 HTTP/方法权限及格式3受理链路，双向跨入口回放不重复冻结、资金与 Outbox。
     * 设计见 docs/superpowers/specs/2026-10-14-admin-order-entry-design.md#6-验证与联调。
     */
    @Test
    void adminEntryAcceptsAndSharesV2PermanentIdentity() {
        String buyerOrderNo = "ADMIN-ENTRY-" + UNIQUE_SEQ.incrementAndGet();
        String body = v2VoucherBody(buyerOrderNo, SKU_VOUCHER_CODE);
        long reservationsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_fund_reservation", Long.class);
        long outboxBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event", Long.class);
        long quotesBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote", Long.class);
        var first = adminHttp(HttpMethod.POST, ENTRY_PATH + "/" + PROJECT_A_CODE, body, ENTRY_USER);
        assertThat(first.getCode()).isZero();
        assertThat(first.getData().get("receiptStatus")).isEqualTo("ACCEPTED");
        var identities = jdbc.queryForMap("SELECT o.order_no,b.billno,b.b_order_no FROM sc_supply_chain_order o "
                + "JOIN sc_b_order b ON b.order_id=o.id WHERE o.order_no=?", first.getData().get("orderNo"));
        String attemptNo = (String) identities.get("b_order_no");
        assertThat(attemptNo).matches("BO_[0-9]{24}");
        assertThat(attemptNo.substring(3)).isNotEqualTo(identities.get("order_no"))
                .isNotEqualTo(identities.get("billno"));
        long reservations = jdbc.queryForObject("SELECT COUNT(*) FROM sc_fund_reservation", Long.class);
        long outbox = jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event", Long.class);
        long quotes = jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote", Long.class);
        assertThat(reservations).isEqualTo(reservationsBefore + 1);
        assertThat(outbox).isGreaterThan(outboxBefore);
        assertThat(quotes).isEqualTo(quotesBefore + 1);
        var replay = adminHttp(HttpMethod.POST, ENTRY_PATH + "/" + PROJECT_A_CODE, body, ENTRY_USER);
        assertThat(replay.getCode()).isZero();
        assertThat(replay.getData().get("idempotentReplay")).isEqualTo(true);
        assertThat(replay.getData().get("requestId")).isEqualTo(first.getData().get("requestId"));
        assertThat(jdbc.queryForObject("SELECT b_order_no FROM sc_b_order WHERE b_order_no=?", String.class, attemptNo))
                .isEqualTo(attemptNo);
        assertThat(postSignedForBody(V2_PATH, body, "admin-v2-" + UNIQUE_SEQ.incrementAndGet()).get("orderNo"))
                .isEqualTo(first.getData().get("orderNo"));
        var conflict = adminHttp(HttpMethod.POST, ENTRY_PATH + "/" + PROJECT_A_CODE,
                body.replace("BUYER_ASSET_QUERY", "OTHER_DELIVERY"), ENTRY_USER);
        assertThat(conflict.getCode()).isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.IDEMPOTENCY_CONFLICT.getCode());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fund_reservation", Long.class)).isEqualTo(reservations);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event", Long.class)).isEqualTo(outbox);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote", Long.class)).isEqualTo(quotes);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supply_chain_order WHERE project_id=? AND buyer_order_no=?",
                Long.class, PROJECT_A_ID, buyerOrderNo)).isEqualTo(1);

        String openBody = v2VoucherBody("OPEN-ADMIN-" + UNIQUE_SEQ.incrementAndGet(), SKU_VOUCHER_CODE);
        var open = postSignedForBody(V2_PATH, openBody, "open-admin-" + UNIQUE_SEQ.incrementAndGet());
        var adminReplay = adminHttp(HttpMethod.POST, ENTRY_PATH + "/" + PROJECT_A_CODE, openBody, ADMIN_USER);
        assertThat(adminReplay.getCode()).isZero();
        assertThat(adminReplay.getData().get("orderNo")).isEqualTo(open.get("orderNo"));
        assertThat(adminReplay.getData().get("idempotentReplay")).isEqualTo(true);
        String legacyNo = "LEGACY-ADMIN-" + UNIQUE_SEQ.incrementAndGet();
        assertThat(postVoucherCreate(legacyNo, null).getCode()).isZero();
        assertThat(adminHttp(HttpMethod.POST, ENTRY_PATH + "/" + PROJECT_A_CODE,
                v2VoucherBody(legacyNo, SKU_VOUCHER_CODE), ENTRY_USER).getCode())
                .isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.IDEMPOTENCY_CONFLICT.getCode());
        assertThat(adminHttp(HttpMethod.POST, ENTRY_PATH + "/" + PROJECT_A_CODE,
                v2VoucherBody("SUPERSET-" + UNIQUE_SEQ.incrementAndGet(), SKU_VOUCHER_CODE), ADMIN_USER)
                .getData().get("receiptStatus")).isEqualTo("ACCEPTED");
    }

    /** 独立结算只改变资金方，不改变项目关联分销商的目录、订单归属或永久键，见管理录入设计 §2、§6。 */
    @Test
    void adminEntryUsesProjectSettlementBuyerForFundsOnly() {
        String settlementCode = server.getBean(BuyerCommandService.class).createBuyer(
                new BuyerCommandService.CreateBuyerCommand(null, "录入独立结算方", "录入独立结算方", null, null,
                        SOURCE_SYSTEM, "admin-settlement-" + UNIQUE_SEQ.incrementAndGet(), LocalDateTime.now(ZoneOffset.UTC), 1L));
        Long settlementId = server.getBean(BuyerMapper.class).selectByBuyerCode(settlementCode).getId();
        server.getBean(BuyerAccountOpeningService.class).open(new BuyerAccountOpeningService.OpeningBalanceCommand(
                settlementCode, Money.cny(25_000L), 1L, "evidence://admin-entry", new byte[32],
                "管理录入独立结算方测试", "trace-admin-settlement", null));
        long buyerFrozen = jdbc.queryForObject("SELECT frozen FROM sc_buyer_account WHERE buyer_id=?", Long.class, BUYER_ID);
        jdbc.update("UPDATE sc_buyer_project SET settlement_buyer_id=? WHERE id=?", settlementId, PROJECT_B_ID);
        try {
            String body = v2VoucherBody("ADMIN-SETTLE-" + UNIQUE_SEQ.incrementAndGet(), SKU_VOUCHER_CODE);
            var result = adminHttp(HttpMethod.POST, ENTRY_PATH + "/" + PROJECT_B_CODE, body, ENTRY_USER);
            assertThat(result.getCode()).isZero();
            assertThat(result.getData().get("receiptStatus")).isEqualTo("ACCEPTED");
            String orderNo = (String) result.getData().get("orderNo");
            assertThat(jdbc.queryForObject("SELECT buyer_id FROM sc_supply_chain_order WHERE order_no=?", Long.class, orderNo)).isEqualTo(BUYER_ID);
            var request = jdbc.queryForMap("SELECT r.request_no,r.settlement_buyer_id FROM sc_fulfillment_request r JOIN sc_supply_chain_order o ON o.id=r.order_id WHERE o.order_no=?", orderNo);
            assertThat(((Number) request.get("settlement_buyer_id")).longValue()).isEqualTo(settlementId);
            var reservation = jdbc.queryForMap("SELECT buyer_id,total_amount FROM sc_fund_reservation WHERE reference_no=?", request.get("request_no"));
            assertThat(((Number) reservation.get("buyer_id")).longValue()).isEqualTo(settlementId);
            long amount = ((Number) reservation.get("total_amount")).longValue();
            assertThat(amount).isPositive();
            assertThat(jdbc.queryForObject("SELECT frozen FROM sc_buyer_account WHERE buyer_id=?", Long.class, settlementId)).isEqualTo(amount);
            assertThat(jdbc.queryForObject("SELECT frozen FROM sc_buyer_account WHERE buyer_id=?", Long.class, BUYER_ID)).isEqualTo(buyerFrozen);
            var replay = adminHttp(HttpMethod.POST, ENTRY_PATH + "/" + PROJECT_B_CODE, body, ENTRY_USER);
            assertThat(replay.getData().get("idempotentReplay")).isEqualTo(true);
            assertThat(jdbc.queryForObject("SELECT frozen FROM sc_buyer_account WHERE buyer_id=?", Long.class, settlementId)).isEqualTo(amount);
            var page = adminHttp(HttpMethod.GET, ENTRY_PATH + "?projectName=" + PROJECT_B_CODE, null, ENTRY_USER);
            assertThat(((Map<?, ?>) ((List<?>) page.getData().get("list")).getFirst()).get("settlementBuyerCode")).isEqualTo(settlementCode);
        } finally {
            jdbc.update("UPDATE sc_buyer_project SET settlement_buyer_id=NULL WHERE id=?", PROJECT_B_ID);
        }
    }

    @Test
    void adminEntryCandidatesRequireCreatePermissionAndUseRealSkuSchemas() {
        for (Long user : new Long[]{null, READ_USER}) {
            int expected = user == null ? 401 : 403;
            assertThat(adminHttp(HttpMethod.GET, ENTRY_PATH, null, user).getCode()).isEqualTo(expected);
            assertThat(adminHttp(HttpMethod.GET, ENTRY_PATH + "/" + PROJECT_A_CODE + "/products", null, user).getCode()).isEqualTo(expected);
            assertThat(adminHttp(HttpMethod.POST, ENTRY_PATH + "/" + PROJECT_A_CODE,
                    v2VoucherBody("DENIED-" + UNIQUE_SEQ.incrementAndGet(), SKU_VOUCHER_CODE), user).getCode()).isEqualTo(expected);
        }
        jdbc.update("UPDATE sc_buyer_project SET status=20 WHERE id=?", PROJECT_B_ID);
        try {
            var page = adminHttp(HttpMethod.GET, ENTRY_PATH + "?projectName=PRJ_CLOSURE&pageNo=1&pageSize=1", null, ENTRY_USER);
            assertThat(page.getCode()).isZero();
            assertThat(((Number) page.getData().get("total")).intValue()).isEqualTo(1);
            var rows = (List<?>) page.getData().get("list");
            assertThat(rows).hasSize(1);
            assertThat(((Map<?, ?>) rows.getFirst()).get("projectCode")).isEqualTo(PROJECT_A_CODE);
            assertThat(((Map<?, ?>) rows.getFirst()).get("status")).isEqualTo("ACTIVE");
        } finally {
            jdbc.update("UPDATE sc_buyer_project SET status=10 WHERE id=?", PROJECT_B_ID);
        }
        var second = adminHttp(HttpMethod.GET, ENTRY_PATH + "?projectName=PRJ_CLOSURE&pageNo=2&pageSize=1", null, ENTRY_USER);
        assertThat(((Number) second.getData().get("total")).intValue()).isEqualTo(2);
        assertThat((List<?>) second.getData().get("list")).hasSize(1);
        var products = adminHttp(HttpMethod.GET, ENTRY_PATH + "/" + PROJECT_A_CODE + "/products?pageNo=1&pageSize=20", null, ENTRY_USER);
        assertThat(products.getCode()).isZero();
        assertThat((List<?>) products.getData().get("list")).hasSize(2);
        for (Object row : (List<?>) products.getData().get("list")) {
            Map<?, ?> item = (Map<?, ?>) row;
            var sku = server.getBean(PlatformSkuMapper.class).selectByCode((String) item.get("platformSkuCode"));
            assertThat(item.get("targetSchemaCode")).isEqualTo(sku.getTargetSchemaCode());
            assertThat(((Number) item.get("targetSchemaVersion")).intValue()).isEqualTo(sku.getTargetSchemaVersion());
            for (String secret : List.of("appId", "appKey", "secretRef")) {
                assertThat(item.containsKey(secret)).isFalse();
            }
        }
        // 同商品 classification 不同目标 Schema：直充不能从分类 VIRTUAL_CARD 猜成卡券。
        assertThat(server.getBean(PlatformSkuMapper.class).selectByCode(SKU_DIRECT_CODE).getTargetSchemaCode())
                .isEqualTo("DIRECT_RECHARGE_TARGET");
        assertThat(adminHttp(HttpMethod.GET, "/admin-api/supply-chain/projects", null, ENTRY_USER).getCode()).isEqualTo(403);
    }

    @Test
    void adminEntryRejectsInactiveProjectAndDisabledOrMissingCapability() {
        String body = v2VoucherBody("ADMIN-STATE-" + UNIQUE_SEQ.incrementAndGet(), SKU_VOUCHER_CODE);
        String path = ENTRY_PATH + "/" + PROJECT_A_CODE;
        jdbc.update("UPDATE sc_buyer_project SET status=20 WHERE id=?", PROJECT_A_ID);
        try {
            assertThat(adminHttp(HttpMethod.POST, path, body, ENTRY_USER).getCode()).isEqualTo(
                    com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.PROJECT_NOT_FOUND.getCode());
            assertThat(adminHttp(HttpMethod.GET, path + "/products", null, ENTRY_USER).getCode()).isEqualTo(
                    com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.PROJECT_NOT_FOUND.getCode());
        } finally {
            jdbc.update("UPDATE sc_buyer_project SET status=10 WHERE id=?", PROJECT_A_ID);
        }
        jdbc.update("UPDATE sc_project_capability SET status=20 WHERE project_id=? AND capability_code='STANDARD_PRODUCT'", PROJECT_A_ID);
        try {
            assertThat(adminHttp(HttpMethod.POST, path, body, ENTRY_USER).getCode()).isEqualTo(BUYER_AUTH_INVALID.getCode());
            assertThat(adminHttp(HttpMethod.GET, path + "/products", null, ENTRY_USER).getCode()).isEqualTo(BUYER_AUTH_INVALID.getCode());
            jdbc.update("DELETE FROM sc_project_capability WHERE project_id=? AND capability_code='STANDARD_PRODUCT'", PROJECT_A_ID);
            assertThat(adminHttp(HttpMethod.POST, path, body, ENTRY_USER).getCode()).isEqualTo(BUYER_AUTH_INVALID.getCode());
        } finally {
            jdbc.update("DELETE FROM sc_project_capability WHERE project_id=? AND capability_code='STANDARD_PRODUCT'", PROJECT_A_ID);
            jdbc.update("INSERT INTO sc_project_capability(project_id,capability_code,status,version,created_at,updated_at) VALUES (?,'STANDARD_PRODUCT',10,0,NOW(3),NOW(3))", PROJECT_A_ID);
        }
    }

    @Test
    void adminEntryStrictJsonRejectsBeforeClaimOrFreeze() {
        String body = v2VoucherBody("ADMIN-JSON-" + UNIQUE_SEQ.incrementAndGet(), SKU_VOUCHER_CODE);
        long receipts = jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_acceptance_receipt", Long.class);
        long quotes = jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote", Long.class);
        for (String invalid : List.of(
                body.replace("\"quantity\":1", "\"quantity\":\"1\""),
                body.replace("\"quantity\":1", "\"quantity\":2"),
                body.replace("\"quantity\":1", "\"quantity\":1.0"),
                body.replace("\"quantity\":1", "\"quantity\":1,\"quantity\":1"),
                body.replace("\"quantity\":1", "\"quantity\":1,\"buyerId\":9500001"),
                body.replace("\"platformSkuCode\"", "\"buyerSkuCode\""),
                body.replace("\"quantity\":1", "\"quantity\":1,\"previousReceiptVersion\":\"1\""),
                body.replace("\"quantity\":1", "\"quantity\":1,\"previousReceiptVersion\":0"),
                body.replace("\"BUYER_ASSET_QUERY\"", "null"),
                body.replace("\"deliveryMode\":\"BUYER_ASSET_QUERY\"", "\"deliveryMode\":\"BUYER_ASSET_QUERY\",\"deliveryMode\":\"BUYER_ASSET_QUERY\""),
                body + "{}", body.replace("\"BUYER_ASSET_QUERY\"", "123"))) {
            assertThat(adminHttp(HttpMethod.POST, ENTRY_PATH + "/" + PROJECT_A_CODE, invalid, ENTRY_USER).getCode())
                    .as(invalid).isEqualTo(400);
        }
        assertThat(adminHttp(HttpMethod.POST, ENTRY_PATH + "/" + PROJECT_A_CODE + "?unexpected=1", body, ENTRY_USER).getCode()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_acceptance_receipt", Long.class)).isEqualTo(receipts);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote", Long.class)).isEqualTo(quotes);
    }

    /** 经真实认证 Filter 读取网关透传管理员，租户相同且由真实 ss 组件执行 RBAC，不能用跨租户免权限。 */
    private static CommonResult<Map<String, Object>> adminHttp(HttpMethod method, String path, String body, Long userId) {
        HttpHeaders headers = httpHeadersWithJsonOnly();
        if (userId != null) {
            String login = "{\"id\":" + userId + ",\"userType\":2,\"tenantId\":1,\"visitTenantId\":1}";
            headers.set("login-user", java.net.URLEncoder.encode(login, StandardCharsets.UTF_8));
        }
        try {
            return REST.exchange(baseUrl + path, method,
                    new HttpEntity<>(body == null ? null : body.getBytes(StandardCharsets.UTF_8), headers),
                    new ParameterizedTypeReference<CommonResult<Map<String, Object>>>() {}).getBody();
        } catch (org.springframework.web.client.HttpStatusCodeException ex) {
            try {
                return objectMapper.readValue(ex.getResponseBodyAsByteArray(), new com.fasterxml.jackson.core.type.TypeReference<>() {});
            } catch (java.io.IOException parseFailure) {
                throw new IllegalStateException("无法解析管理端HTTP响应", parseFailure);
            }
        }
    }

    @Test
    void platformSkuV2FreezesIdentityAndSharesPermanentKeyWithV1() {
        String orderNo = "V2-IDENTITY-" + UNIQUE_SEQ.incrementAndGet();
        String json = v2VoucherBody(orderNo, SKU_VOUCHER_CODE);
        var first = postSignedForBody(V2_PATH, json, "v2-first-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(first.get("receiptStatus")).isEqualTo("ACCEPTED");
        assertThat(first).doesNotContainKeys("supplierCode", "supplierName", "platformSkuId");
        var product = server.getBean(com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProductMapper.class)
                .selectByBuyerAndSku(BUYER_ID, server.getBean(PlatformSkuMapper.class).selectByCode(SKU_VOUCHER_CODE).getId());
        var receipt = jdbc.queryForMap("SELECT fingerprint_version, requested_platform_sku_code, buyer_sku_code FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?", PROJECT_A_ID, orderNo);
        assertThat(((Number) receipt.get("fingerprint_version")).intValue()).isEqualTo(3);
        assertThat(receipt.get("requested_platform_sku_code")).isEqualTo(SKU_VOUCHER_CODE);
        assertThat(receipt.get("buyer_sku_code")).isEqualTo(product.getBuyerProductCode());
        var replay = postSignedForBody(V2_PATH, json, "v2-replay-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(replay.get("requestId")).isEqualTo(first.get("requestId"));
        assertThat(replay.get("idempotentReplay")).isEqualTo(true);
        assertThat(postBridgeCreate(orderNo, product.getBuyerProductCode(), null).getCode())
                .isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.IDEMPOTENCY_CONFLICT.getCode());
        assertThat(postSignedCapturingFailure(V2_PATH,
                v2VoucherBody(orderNo, SKU_VOUCHER_CODE.toLowerCase(java.util.Locale.ROOT)), "v2-raw-" + UNIQUE_SEQ.incrementAndGet()).getCode())
                .isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.IDEMPOTENCY_CONFLICT.getCode());
        String query = "{\"buyerOrderNo\":\"" + orderNo + "\"}";
        assertThat(postSignedForBody(QUERY_PATH, query, "v1-query-v2-" + UNIQUE_SEQ.incrementAndGet()).get("orderNo"))
                .isEqualTo(first.get("orderNo"));
        assertThat(postSignedForBody(V2_PATH + "/query", query, "v2-query-" + UNIQUE_SEQ.incrementAndGet()).get("orderNo"))
                .isEqualTo(first.get("orderNo"));
        var waitingAsset = postSignedRaw(V2_PATH + "/assets/query", query.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "v2-asset-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(waitingAsset.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
        assertThat(waitingAsset.getBody().getCode()).isZero();
        @SuppressWarnings("unchecked")
        var waiting = (Map<String, Object>) waitingAsset.getBody().getData();
        assertThat(waiting.get("assets")).isEqualTo(List.of());

        HttpHeaders wrongOperation = httpHeadersWithJsonOnly();
        ProjectAppAuthSigner.sign(credentialsA(), "POST", QUERY_PATH, query.getBytes(StandardCharsets.UTF_8),
                System.currentTimeMillis(), "v2-wrong-op-" + UNIQUE_SEQ.incrementAndGet()).forEach(wrongOperation::add);
        wrongOperation.add("trace-id", "v2-operation-isolation");
        var rejectedSignature = REST.exchange(baseUrl + V2_PATH + "/query", HttpMethod.POST,
                new HttpEntity<>(query.getBytes(StandardCharsets.UTF_8), wrongOperation),
                new ParameterizedTypeReference<CommonResult<Object>>() {});
        assertThat(rejectedSignature.getBody().getCode()).isEqualTo(BUYER_AUTH_INVALID.getCode());
        assertThat(rejectedSignature.getHeaders().get("trace-id")).containsExactly("v2-operation-isolation");
        assertThat(rejectedSignature.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supply_chain_order WHERE project_id=? AND buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo)).isEqualTo(1);

        String oldNo = "V1-V2-CONFLICT-" + UNIQUE_SEQ.incrementAndGet();
        var old = postVoucherCreate(oldNo, null);
        assertThat(old.getCode()).isZero();
        assertThat(postSignedCapturingFailure(V2_PATH, v2VoucherBody(oldNo, SKU_VOUCHER_CODE), "v2-on-v1-" + UNIQUE_SEQ.incrementAndGet()).getCode())
                .isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.IDEMPOTENCY_CONFLICT.getCode());
        assertThat(postSignedForBody(V2_PATH + "/query", "{\"buyerOrderNo\":\"" + oldNo + "\"}", "v2-query-v1-" + UNIQUE_SEQ.incrementAndGet()).get("orderNo"))
                .isEqualTo(old.getData().get("orderNo"));
        var beforeMigration = jdbc.queryForMap("SELECT fingerprint_version, requested_platform_sku_code, request_fingerprint FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?", PROJECT_A_ID, orderNo);
        var tx = new org.springframework.transaction.support.TransactionTemplate(server.getBean("supplyChainTransactionManager", org.springframework.transaction.PlatformTransactionManager.class));
        tx.executeWithoutResult(status -> server.getBean(com.aifuli.module.supplychain.border.fulfillment.application.StandardOrderIdentityMigrationService.class).migrateIdentitySnapshots());
        assertThat(jdbc.queryForMap("SELECT fingerprint_version, requested_platform_sku_code, request_fingerprint FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?", PROJECT_A_ID, orderNo))
                .usingRecursiveComparison().isEqualTo(beforeMigration);
    }

    @Test
    void platformSkuV2RejectsAliasesAndMissingSelectionBeforeClaim() {
        for (String code : List.of(BUYER_SKU_VOUCHER, "BPD_DOES_NOT_EXIST", "PLT_001", "LST_001", "SKU_MISSING")) {
            String orderNo = "V2-MISSING-" + UNIQUE_SEQ.incrementAndGet();
            var result = postSignedCapturingFailure(V2_PATH, v2VoucherBody(orderNo, code), "v2-missing-" + UNIQUE_SEQ.incrementAndGet());
            assertThat(result.getCode()).isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SKU_NOT_SALEABLE.getCode());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo)).isZero();
        }
        String noSelection = "SKU_001_799";
        var catalog = server.getBean(ProductCatalogCommandService.class);
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(noSelection, "SPU_001", "未选品规格", FulfillmentType.VOUCHER_CODE.code(), 10000L, "CNY", 1L));
        String orderNo = "V2-NO-BPD-" + UNIQUE_SEQ.incrementAndGet();
        assertThat(postSignedCapturingFailure(V2_PATH, v2VoucherBody(orderNo, noSelection), "v2-no-bpd-" + UNIQUE_SEQ.incrementAndGet()).getCode())
                .isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SKU_NOT_SALEABLE.getCode());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo)).isZero();
    }

    @Test
    void platformSkuV2StrictClosureAndFrozenReplayIgnoreCurrentSchema() {
        String orderNo = "V2-SCHEMA-" + UNIQUE_SEQ.incrementAndGet();
        String json = v2VoucherBody(orderNo, SKU_VOUCHER_CODE);
        var first = postSignedForBody(V2_PATH, json, "v2-schema-first-" + UNIQUE_SEQ.incrementAndGet());
        var sku = server.getBean(PlatformSkuMapper.class).selectByCode(SKU_VOUCHER_CODE);
        try {
            jdbc.update("UPDATE sc_platform_sku SET target_schema_code='DIRECT_RECHARGE_TARGET', target_schema_version=1 WHERE id=?", sku.getId());
            var replay = postSignedForBody(V2_PATH, json, "v2-schema-replay-" + UNIQUE_SEQ.incrementAndGet());
            assertThat(replay.get("requestId")).isEqualTo(first.get("requestId"));
            assertThat(replay.get("idempotentReplay")).isEqualTo(true);
        } finally {
            jdbc.update("UPDATE sc_platform_sku SET target_schema_code=?, target_schema_version=? WHERE id=?", sku.getTargetSchemaCode(), sku.getTargetSchemaVersion(), sku.getId());
        }
        for (String invalid : List.of(json.replace("\"quantity\":1", "\"quantity\":1.0"),
                json.replace("platformSkuCode", "buyerSkuCode"), json.replace("\"quantity\":1", "\"quantity\":1,\"supplierCode\":\"QINAMENG\""),
                json.replace("\"quantity\":1", "\"quantity\":1,\"quantity\":1"), json + " {}")) {
            assertThat(postSignedCapturingFailure(V2_PATH, invalid, "v2-strict-" + UNIQUE_SEQ.incrementAndGet()).getCode())
                    .isEqualTo(com.aifuli.framework.common.exception.enums.GlobalErrorCodeConstants.BAD_REQUEST.getCode());
        }
    }

    private static String v2VoucherBody(String orderNo, String skuCode) {
        return "{\"buyerOrderNo\":\"" + orderNo + "\",\"platformSkuCode\":\"" + skuCode
                + "\",\"quantity\":1,\"target\":{\"deliveryMode\":\"BUYER_ASSET_QUERY\"}}";
    }

    @Test
    void platformSkuV2ConcurrentCrossVersionHasOneWinner() throws Exception {
        String orderNo = "CROSS-VERSION-" + UNIQUE_SEQ.incrementAndGet();
        var start = new java.util.concurrent.CountDownLatch(1);
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var v1 = executor.submit(() -> {
                assertThat(start.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                return postVoucherCreate(orderNo, null);
            });
            var v2 = executor.submit(() -> {
                assertThat(start.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                return postSignedCapturingFailure(V2_PATH, v2VoucherBody(orderNo, SKU_VOUCHER_CODE), "cross-v2-" + UNIQUE_SEQ.incrementAndGet());
            });
            start.countDown();
            var a = v1.get(20, java.util.concurrent.TimeUnit.SECONDS);
            var b = v2.get(20, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(List.of(a.getCode(), b.getCode())).containsExactlyInAnyOrder(0,
                    com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.IDEMPOTENCY_CONFLICT.getCode());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supply_chain_order WHERE project_id=? AND buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void platformSkuV2DatabaseRejectsIncompleteIdentity() {
        String orderNo = "V2-CHECK-" + UNIQUE_SEQ.incrementAndGet();
        postSignedForBody(V2_PATH, v2VoucherBody(orderNo, SKU_VOUCHER_CODE), "check-v2-" + UNIQUE_SEQ.incrementAndGet());
        for (String code : java.util.Arrays.asList(null, "", "  ", "\t\r\n", "\u3000")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(
                    "UPDATE sc_fulfillment_acceptance_receipt SET requested_platform_sku_code=? WHERE project_id=? AND buyer_order_no=?", code, PROJECT_A_ID, orderNo))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class).hasMessageContaining("ck_sc_fulfillment_receipt_platform_sku_request");
        }
        for (String assignment : List.of("platform_sku_id=NULL", "platform_sku_id=0", "target_schema_code=NULL", "target_schema_version=0", "fingerprint_version=2", "fingerprint_version=1")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(
                    "UPDATE sc_fulfillment_acceptance_receipt SET " + assignment + " WHERE project_id=? AND buyer_order_no=?", PROJECT_A_ID, orderNo))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class)
                    .satisfies(error -> assertThat(((java.sql.SQLException) error.getCause()).getErrorCode()).isIn(3819, 1048));
        }
        assertThat(jdbc.queryForObject("SELECT requested_platform_sku_code FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?", String.class, PROJECT_A_ID, orderNo)).isEqualTo(SKU_VOUCHER_CODE);
    }

    @Test
    void platformSkuV2SelectsOneSupplierFromAsymmetricOffersByCurrentRule() {
        var draft = createBridgeDraft(false);
        Long skuId = jdbc.queryForObject("SELECT platform_sku_id FROM sc_buyer_product WHERE buyer_product_code=?", Long.class, draft.bpdCode());
        var sku = server.getBean(PlatformSkuMapper.class).selectById(skuId);
        createSupplierOffer(sku, server.getBean(com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock.class).now(), "V2_ALTERNATIVE", 7_300L);
        // 草稿夹具在Offer创建前计算出DEPENDENCY_MISSING；按真实管理定价重算并发布，不能SQL造READY。
        var saved = server.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.BuyerSelectionCatalogAdminCoordinator.class)
                .saveBuyerPricing(BUYER_CODE, List.of(draft.bpdCode()), GenericBatchPricingService.ProjectOverrides.allInherited(), 1L);
        assertThat(saved.getCatalogResults().getFirst().getPublicationState()).isEqualTo("PUBLISHED");
        Long ruleId = jdbc.queryForObject("SELECT id FROM sc_std_routing_rule WHERE rule_code='WS_TELCO'", Long.class);
        Long primary = jdbc.queryForObject("SELECT primary_supplier_id FROM sc_std_routing_rule WHERE id=?", Long.class, ruleId);
        Long alternative = jdbc.queryForObject("SELECT id FROM sc_supplier WHERE supplier_code='V2_ALTERNATIVE'", Long.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_std_routing_candidate WHERE rule_id=?", Long.class, ruleId)).isZero();
        try {
            // AUTO+SPECIFIED必须四维全指定且至少两家候选；不构造管理端本来就禁止发布的规则。
            for (Long supplierId : List.of(primary, alternative)) {
                jdbc.update("""
                        INSERT INTO sc_std_routing_candidate(rule_id,supplier_id,candidate_priority,
                            inventory_check_mode,balance_check_mode,health_check_mode,created_at,updated_at)
                        VALUES (?,?,10,'UNSUPPORTED','UNSUPPORTED','UNSUPPORTED',NOW(3),NOW(3))
                        """, ruleId, supplierId);
            }
            for (String mode : List.of("FIXED", "SPECIFIED", "ALL")) {
                if (!"FIXED".equals(mode)) {
                    jdbc.update("UPDATE sc_std_routing_rule SET route_mode='AUTO',primary_supplier_id=NULL,project_mode='SPECIFIED',supplier_mode=?,strategy_priority_1='PRICE',strategy_priority_2='STABLE' WHERE id=?", mode, ruleId);
                }
                String orderNo = "V2-ROUTING-" + UNIQUE_SEQ.incrementAndGet();
                var result = postSignedForBody(V2_PATH, v2VoucherBody(orderNo, sku.getSkuCode()), "v2-route-" + UNIQUE_SEQ.incrementAndGet());
                assertThat(result.get("receiptStatus")).isEqualTo("ACCEPTED");
                assertThat(result).doesNotContainKeys("supplierId", "supplierCode", "bOrderNo");
                var selected = jdbc.queryForMap("SELECT s.supplier_code,b.expected_supplier_settlement_amount FROM sc_b_order b JOIN sc_supply_chain_order o ON o.id=b.order_id JOIN sc_supplier s ON s.id=b.supplier_id WHERE o.order_no=?", result.get("orderNo"));
                assertThat(selected.get("supplier_code")).as(mode).isEqualTo("FIXED".equals(mode) ? "QINAMENG" : "V2_ALTERNATIVE");
                assertThat(((Number) selected.get("expected_supplier_settlement_amount")).longValue()).as(mode).isEqualTo("FIXED".equals(mode) ? 9_000L : 7_300L);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_b_order WHERE order_id=(SELECT id FROM sc_supply_chain_order WHERE order_no=?)", Long.class, result.get("orderNo"))).isEqualTo(1);
            }
        } finally {
            jdbc.update("UPDATE sc_std_routing_rule SET route_mode='FIXED',primary_supplier_id=?,project_mode='SPECIFIED',supplier_mode='SPECIFIED',strategy_priority_1='STABLE',strategy_priority_2='PRICE' WHERE id=?", primary, ruleId);
            jdbc.update("DELETE FROM sc_std_routing_candidate WHERE rule_id=? AND supplier_id IN (?,?)", ruleId, primary, alternative);
        }
    }

    @Test
    void projectRetireCommittedBeforeFinalAcceptRejectsWithoutSideEffects() throws Exception {
        verifyRetirementLinearization(true, PauseStage.BEFORE_ACCEPT);
    }

    @Test
    void buyerProductRetireCommittedBeforeFinalAcceptRejectsWithoutSideEffects() throws Exception {
        verifyRetirementLinearization(false, PauseStage.BEFORE_ACCEPT);
    }

    @Test
    void projectRetireWaitsForAcceptanceAdmissionLocks() throws Exception {
        verifyRetirementLinearization(true, PauseStage.AFTER_ADMISSION);
    }

    @Test
    void buyerProductRetireWaitsForAcceptanceAdmissionLocks() throws Exception {
        verifyRetirementLinearization(false, PauseStage.AFTER_ADMISSION);
    }

    /**
     * 用事务外协调器和事务内准入出口两处latch验证真实retire与真实HTTP接受的线性化顺序。
     * AFTER_ADMISSION通过MySQL实际data_lock_waits证明阻塞，不以sleep或Future尚未结束当作锁证据。
     * 设计见 docs/superpowers/specs/2026-10-03-standard-project-direct-order-price-freeze-design.md#5-验证与影响。
     */
    private void verifyRetirementLinearization(boolean projectListing, PauseStage stage) throws Exception {
        String buyerOrderNo = "LOCK-" + projectListing + "-" + stage + "-" + UNIQUE_SEQ.incrementAndGet();
        var sku = server.getBean(PlatformSkuMapper.class).selectByCode(SKU_VOUCHER_CODE);
        var product = server.getBean(com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProductMapper.class)
                .selectByBuyerAndSku(BUYER_ID, sku.getId());
        var listing = server.getBean(com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.ProjectListingMapper.class)
                .selectByProjectAndBuyerProduct(PROJECT_A_ID, product.getId());
        AcceptancePause pause = new AcceptancePause(buyerOrderNo, stage,
                new java.util.concurrent.CountDownLatch(1), new java.util.concurrent.CountDownLatch(1));
        acceptancePause = pause;
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        long reservationsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_fund_reservation", Long.class);
        long outboxBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event", Long.class);
        try {
            var accepted = executor.submit(() -> postVoucherCreate(buyerOrderNo, null));
            assertThat(pause.reached().await(15, java.util.concurrent.TimeUnit.SECONDS)).as("到达真实受理暂停点").isTrue();
            assertThat(jdbc.queryForObject("SELECT status FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                    String.class, PROJECT_A_ID, buyerOrderNo)).isEqualTo("ISSUED");
            Runnable retire = () -> {
                if (projectListing) {
                    server.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService.class)
                            .retire(PROJECT_A_CODE, listing.getListingCode(), 1L);
                } else {
                    server.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.BuyerProductCommandService.class)
                            .retire(BUYER_CODE, product.getBuyerProductCode(), 1L);
                }
            };
            if (stage == PauseStage.BEFORE_ACCEPT) {
                retire.run();
                pause.release().countDown();
                var result = accepted.get(15, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(result.getCode()).isZero();
                assertThat(result.getData().get("receiptStatus")).isEqualTo("REJECTED_RETRYABLE");
                assertThat(result.getData().get("rejectionCode")).isEqualTo("SKU_NOT_SALEABLE");
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supply_chain_order WHERE project_id=? AND buyer_order_no=?",
                        Long.class, PROJECT_A_ID, buyerOrderNo)).isZero();
                assertThat(jdbc.queryForObject("SELECT status FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                        String.class, PROJECT_A_ID, buyerOrderNo)).isEqualTo("ISSUED");
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fund_reservation", Long.class)).isEqualTo(reservationsBefore);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event", Long.class)).isEqualTo(outboxBefore);
            } else {
                var retired = executor.submit(retire);
                String table = projectListing ? "sc_project_listing" : "sc_buyer_product";
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
                boolean blocked = false;
                while (System.nanoTime() < deadline && !blocked) {
                    blocked = hasAdmissionLockWait(table);
                    if (!blocked) { Thread.sleep(25); }
                }
                assertThat(blocked).as("真实retire必须等待订单事务的准入行锁 table=%s", table).isTrue();
                assertThat(retired.isDone()).isFalse();
                pause.release().countDown();
                assertThat(accepted.get(15, java.util.concurrent.TimeUnit.SECONDS).getData().get("receiptStatus")).isEqualTo("ACCEPTED");
                retired.get(15, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(jdbc.queryForObject("SELECT status FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                        String.class, PROJECT_A_ID, buyerOrderNo)).isEqualTo("CONSUMED");
            }
        } finally {
            acceptancePause = null;
            pause.release().countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            // 通过真实管理命令复活目录，防止状态污染其它生产HTTP闭环用例。
            if (!projectListing) {
                server.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.BuyerProductCommandService.class).addProducts(
                        BUYER_CODE, List.of(new com.aifuli.module.supplychain.tradecore.catalog.application.BuyerProductCommandService.ProductLine(
                                SKU_VOUCHER_CODE, com.aifuli.module.supplychain.tradecore.profile.domain.L2AdjustMode.FOLLOW_TEMPLATE,
                                null, null, null, null)), 1L);
            }
            server.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService.class).addProducts(
                    PROJECT_A_CODE, List.of(new com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService.ListingLine(
                            SKU_VOUCHER_CODE, com.aifuli.module.supplychain.tradecore.profile.domain.L3AdjustMode.FOLLOW_L2, null, null)), 1L);
        }
    }

    private static boolean hasAdmissionLockWait(String table) throws java.sql.SQLException {
        // performance_schema读取需要PROCESS；仅使用测试容器root连接，不修改或授予生产应用权限。
        try (var connection = java.sql.DriverManager.getConnection(jdbcUrl(),
                EXTERNAL_JDBC_URL == null ? "root" : jdbcUsername(), jdbcPassword());
             var statement = connection.prepareStatement("""
                     SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                     JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                     WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME=?
                     """)) {
            statement.setString(1, table);
            try (var result = statement.executeQuery()) { result.next(); return result.getLong(1) > 0; }
        }
    }

    private static volatile RrPause rrPause;
    private record RrPause(java.util.concurrent.CountDownLatch resolved,
                           java.util.concurrent.CountDownLatch release) { }

    @Test
    void rpcBuyerResolverOldRepeatableReadSnapshotReusesCommittedPermanentQuote() throws Exception {
        String orderNo = "RR-OLD-" + UNIQUE_SEQ.incrementAndGet();
        StandardPricingQuoteReqDTO request = rpcQuoteRequest(PROJECT_A_CODE, orderNo, SKU_VOUCHER_CODE);
        var manager = server.getBean("supplyChainTransactionManager", org.springframework.transaction.PlatformTransactionManager.class);
        var transaction = new org.springframework.transaction.support.TransactionTemplate(manager);
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        var oldSnapshotTransaction = new org.springframework.transaction.support.TransactionTemplate(manager);
        oldSnapshotTransaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThat(jdbc.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
        RrPause pause = new RrPause(new java.util.concurrent.CountDownLatch(1), new java.util.concurrent.CountDownLatch(1));
        rrPause = pause;
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor(task -> new Thread(task, "rr-old-snapshot"));
        var rpcError = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        var second = new java.util.concurrent.atomic.AtomicReference<com.aifuli.module.supplychain.api.pricing.dto.StandardPricingQuoteRespDTO>();
        var future = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Future<?>>();
        try {
            var first = transaction.execute(status -> {
                server.getBean(BuyerProjectMapper.class).selectByIdForUpdate(PROJECT_A_ID);
                var issued = quoteService.quote(request);
                future.set(executor.submit(() -> {
                    try { second.set(oldSnapshotTransaction.execute(ignored -> quoteService.quote(request))); }
                    catch (Throwable failure) { rpcError.set(failure); }
                }));
                try { assertThat(pause.resolved().await(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
                return issued;
            }); // 首次签发遵循RC写协议；并发重放仍保留真实BuyerResolver建立的旧RR一致性快照。
            pause.release().countDown();
            future.get().get(15, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(rpcError.get()).as("RPC当前读不能漏掉已提交永久报价").isNull();
            assertThat(second.get().getQuoteToken()).isEqualTo(first.getQuoteToken());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                    Long.class, PROJECT_A_ID, orderNo)).isEqualTo(1L);
        } finally {
            rrPause = null;
            pause.release().countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void trustedFreezeCommitsThroughRealProxyEvenWhenCallerRollsBack() {
        String orderNo = "FREEZE-INDEPENDENT-" + UNIQUE_SEQ.incrementAndGet();
        Long skuId = server.getBean(PlatformSkuMapper.class).selectByCode(SKU_VOUCHER_CODE).getId();
        var transaction = new org.springframework.transaction.support.TransactionTemplate(server.getBean(
                "supplyChainTransactionManager", org.springframework.transaction.PlatformTransactionManager.class));
        var frozen = transaction.execute(status -> {
            var quote = quoteService.freezeForProject(new com.aifuli.module.supplychain.tradecore.catalog.pricing.ProjectQuoteKeyContext(
                    BUYER_ID, PROJECT_A_ID, skuId, orderNo, 1L));
            status.setRollbackOnly();
            return quote;
        });
        assertThat(org.springframework.aop.support.AopUtils.isAopProxy(quoteService)).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM sc_standard_pricing_quote WHERE id=?", String.class, frozen.quoteId())).isEqualTo("ISSUED");
        assertThat(jdbc.queryForObject("SELECT source_system FROM sc_standard_pricing_quote WHERE id=?", String.class, frozen.quoteId())).isNull();
        assertThat(jdbc.queryForObject("SELECT external_tenant_id FROM sc_standard_pricing_quote WHERE id=?", String.class, frozen.quoteId())).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedAcceptanceRetainsIssuedQuoteAndCasRetryUsesOriginalPriceWhileNewOrderUsesNewPrice(boolean v2) {
        String orderNo = "CAS-PRICE-" + UNIQUE_SEQ.incrementAndGet();
        failAcceptanceOnce = orderNo;
        try {
            var rejected = postVoucherCreate(orderNo, null, v2);
            assertThat(rejected.getCode()).isZero();
            assertThat(rejected.getData().get("receiptStatus")).isEqualTo("REJECTED_RETRYABLE");
            assertThat(jdbc.queryForObject("SELECT status FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                    String.class, PROJECT_A_ID, orderNo)).isEqualTo("ISSUED");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supply_chain_order WHERE project_id=? AND buyer_order_no=?",
                    Long.class, PROJECT_A_ID, orderNo)).isZero();
            String token = jdbc.queryForObject("SELECT quote_token FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                    String.class, PROJECT_A_ID, orderNo);
            saveVoucherPricing(new BigDecimal("90"));
            var replay = postVoucherCreate(orderNo, null, v2);
            assertThat(replay.getData().get("receiptStatus")).isEqualTo("REJECTED_RETRYABLE");
            assertThat(replay.getData().get("idempotentReplay")).isEqualTo(true);
            var accepted = postVoucherCreate(orderNo, ((Number) rejected.getData().get("receiptVersion")).longValue(), v2);
            assertThat(accepted.getCode()).isZero();
            assertThat(accepted.getData().get("receiptStatus")).isEqualTo("ACCEPTED");
            assertThat(jdbc.queryForObject("SELECT buyer_settlement_amount FROM sc_supply_chain_order WHERE project_id=? AND buyer_order_no=?",
                    Long.class, PROJECT_A_ID, orderNo)).isEqualTo(9_800L);
            assertThat(jdbc.queryForObject("SELECT quote_token FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                    String.class, PROJECT_A_ID, orderNo)).isEqualTo(token);
            String newOrderNo = orderNo + "-NEW";
            assertThat(postVoucherCreate(newOrderNo, null, v2).getData().get("receiptStatus")).isEqualTo("ACCEPTED");
            assertThat(jdbc.queryForObject("SELECT buyer_settlement_amount FROM sc_supply_chain_order WHERE project_id=? AND buyer_order_no=?",
                    Long.class, PROJECT_A_ID, newOrderNo)).isEqualTo(9_000L);
        } finally {
            failAcceptanceOnce = null;
            saveVoucherPricing(new BigDecimal("98"));
        }
    }

    @Test
    void danglingProjectPricingVersionDoesNotRepairOrCreateQuote() {
        verifyProjectPricingIntegrity(true);
    }

    @Test
    void projectPricingVersionOwnedByAnotherProjectDoesNotReuseOrCreateQuote() {
        verifyProjectPricingIntegrity(false);
    }

    private void verifyProjectPricingIntegrity(boolean dangling) {
        String orderNo = "PROJECT-PRICING-INTEGRITY-" + dangling + "-" + UNIQUE_SEQ.incrementAndGet();
        Long identityId = jdbc.queryForObject("""
                SELECT p.id FROM sc_project_sku_pricing p JOIN sc_project_listing l ON l.id=p.listing_id
                JOIN sc_buyer_product b ON b.id=l.buyer_product_id JOIN sc_platform_sku s ON s.id=b.platform_sku_id
                WHERE l.project_id=? AND s.sku_code=?
                """, Long.class, PROJECT_A_ID, SKU_VOUCHER_CODE);
        Long originalVersion = jdbc.queryForObject("SELECT current_version_id FROM sc_project_sku_pricing WHERE id=?", Long.class, identityId);
        Long invalidVersion = dangling ? Long.MAX_VALUE : jdbc.queryForObject("""
                SELECT p.current_version_id FROM sc_project_sku_pricing p JOIN sc_project_listing l ON l.id=p.listing_id
                JOIN sc_buyer_product b ON b.id=l.buyer_product_id JOIN sc_platform_sku s ON s.id=b.platform_sku_id
                WHERE l.project_id=? AND s.sku_code=?
                """, Long.class, PROJECT_B_ID, SKU_VOUCHER_CODE);
        Long versionCount = jdbc.queryForObject("SELECT COUNT(*) FROM sc_project_sku_pricing_version", Long.class);
        try {
            jdbc.update("UPDATE sc_project_sku_pricing SET current_version_id=? WHERE id=?", invalidVersion, identityId);
            assertThat(postVoucherCreate(orderNo, null).getCode()).isEqualTo(500);
            assertThat(jdbc.queryForObject("SELECT current_version_id FROM sc_project_sku_pricing WHERE id=?", Long.class, identityId)).isEqualTo(invalidVersion);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_project_sku_pricing_version", Long.class)).isEqualTo(versionCount);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                    Long.class, PROJECT_A_ID, orderNo)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supply_chain_order WHERE project_id=? AND buyer_order_no=?",
                    Long.class, PROJECT_A_ID, orderNo)).isZero();
        } finally {
            jdbc.update("UPDATE sc_project_sku_pricing SET current_version_id=? WHERE id=?", originalVersion, identityId);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unconfiguredPricingKeepsProcessingReceiptAndSameRequestResumesAfterConfigurationRestored(boolean v2) {
        String orderNo = "NO-CONFIG-" + UNIQUE_SEQ.incrementAndGet();
        Long pricingId = jdbc.queryForObject("""
                SELECT p.id FROM sc_buyer_sku_pricing p JOIN sc_buyer_product b ON b.id=p.buyer_product_id
                JOIN sc_platform_sku s ON s.id=b.platform_sku_id WHERE b.buyer_id=? AND s.sku_code=?
                """, Long.class, BUYER_ID, SKU_VOUCHER_CODE);
        Long versionId = jdbc.queryForObject("SELECT current_version_id FROM sc_buyer_sku_pricing WHERE id=?", Long.class, pricingId);
        try {
            // 模拟未配置当前规则与悬空引用分别覆盖161业务条件和500系统异常，不能混为不可售。
            jdbc.update("UPDATE sc_buyer_sku_pricing SET current_version_id=NULL WHERE id=?", pricingId);
            var missing = postVoucherCreate(orderNo, null, v2);
            assertThat(missing.getCode()).isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.STANDARD_PRICING_QUOTE_MISSING.getCode());
            assertThat(jdbc.queryForObject("SELECT status FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?",
                    Integer.class, PROJECT_A_ID, orderNo)).isEqualTo((int) com.aifuli.module.supplychain.border.fulfillment.domain.AcceptanceReceiptStatus.PROCESSING.getCode());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                    Long.class, PROJECT_A_ID, orderNo)).isZero();
            jdbc.update("UPDATE sc_buyer_sku_pricing SET current_version_id=? WHERE id=?", Long.MAX_VALUE, pricingId);
            var corrupted = postVoucherCreate(orderNo, null, v2);
            assertThat(corrupted.getCode()).isEqualTo(500);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                    Long.class, PROJECT_A_ID, orderNo)).isZero();
        } finally {
            jdbc.update("UPDATE sc_buyer_sku_pricing SET current_version_id=? WHERE id=?", versionId, pricingId);
        }
        assertThat(postVoucherCreate(orderNo, null, v2).getData().get("receiptStatus")).isEqualTo("ACCEPTED");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentDirectHttpAttemptsCreateOnePermanentQuoteOrderAndReservation(boolean v2) throws Exception {
        String orderNo = "DIRECT-CONCURRENT-" + UNIQUE_SEQ.incrementAndGet();
        var start = new java.util.concurrent.CountDownLatch(1);
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<CommonResult<Map<String, Object>>> attempt = () -> {
                assertThat(start.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                return postVoucherCreate(orderNo, null, v2);
            };
            var first = executor.submit(attempt); var second = executor.submit(attempt);
            start.countDown();
            var a = first.get(20, java.util.concurrent.TimeUnit.SECONDS);
            var b = second.get(20, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(a.getCode()).isZero(); assertThat(b.getCode()).isZero();
            assertThat(a.getData().get("orderNo")).isEqualTo(b.getData().get("orderNo")).isNotNull();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                    Long.class, PROJECT_A_ID, orderNo)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supply_chain_order WHERE project_id=? AND buyer_order_no=?",
                    Long.class, PROJECT_A_ID, orderNo)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM sc_fund_reservation r JOIN sc_fulfillment_request q ON q.request_no=r.reference_no
                    JOIN sc_supply_chain_order o ON o.id=q.order_id WHERE o.order_no=?
                    """, Long.class, a.getData().get("orderNo"))).isEqualTo(1L);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void saveVoucherPricing(BigDecimal distributionPercent) {
        FormulaRule distribution = new FormulaRule(PriceMode.CUSTOM,
                com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.PriceBase.MARKET_PRICE,
                distributionPercent, FixedOperator.MULTIPLY, BigDecimal.ONE);
        FormulaRule sales = new FormulaRule(PriceMode.DIRECT_MARKET_PRICE, null, null, null, null);
        server.getBean(GenericBatchPricingService.class).savePlatform(List.of(SKU_VOUCHER_CODE),
                new PricingConfig(distribution, sales,
                        new ServiceFeeRule(BigDecimal.ONE, FixedOperator.MULTIPLY, BigDecimal.ZERO, true, null),
                        new HideRule(null, null), new TaxMetadata(false, PricingTaxRateCodes.NON_TAXABLE, "不征税")), 1L);
    }

    private static volatile String contendedHttpOrder;
    private static volatile java.util.concurrent.CountDownLatch contendedHttpFreezeEntered;

    @Test
    void rpcAndHttpRaceShareOnePermanentQuoteAndPreserveRealRpcSource() throws Exception {
        String orderNo = "RPC-HTTP-RACE-" + UNIQUE_SEQ.incrementAndGet();
        contendedHttpOrder = orderNo;
        contendedHttpFreezeEntered = new java.util.concurrent.CountDownLatch(1);
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        var future = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Future<CommonResult<Map<String, Object>>>>();
        var transaction = new org.springframework.transaction.support.TransactionTemplate(server.getBean(
                "supplyChainTransactionManager", org.springframework.transaction.PlatformTransactionManager.class));
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        try {
            var rpc = transaction.execute(status -> {
                server.getBean(BuyerProjectMapper.class).selectByIdForUpdate(PROJECT_A_ID);
                var quote = quoteService.quote(rpcQuoteRequest(PROJECT_A_CODE, orderNo, SKU_VOUCHER_CODE));
                future.set(executor.submit(() -> postVoucherCreate(orderNo, null)));
                try { assertThat(contendedHttpFreezeEntered.await(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
                return quote;
            });
            var http = future.get().get(20, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(http.getCode()).isZero();
            assertThat(http.getData().get("receiptStatus")).isEqualTo("ACCEPTED");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                    Long.class, PROJECT_A_ID, orderNo)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT quote_token FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                    String.class, PROJECT_A_ID, orderNo)).isEqualTo(rpc.getQuoteToken());
            assertThat(jdbc.queryForObject("SELECT source_system FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                    String.class, PROJECT_A_ID, orderNo)).isEqualTo(SOURCE_SYSTEM);
            assertThat(jdbc.queryForObject("SELECT external_tenant_id FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                    String.class, PROJECT_A_ID, orderNo)).isEqualTo(EXTERNAL_TENANT_ID);
        } finally {
            contendedHttpOrder = null; contendedHttpFreezeEntered = null;
            executor.shutdownNow();
            assertThat(executor.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void invalidTargetAndSavedRejectionReplayDoNotFreeze() {
        String orderNo = "INVALID-FREEZE-" + UNIQUE_SEQ.incrementAndGet();
        String request = "{\"buyerOrderNo\":\"" + orderNo + "\",\"buyerSkuCode\":\"" + BUYER_SKU_VOUCHER
                + "\",\"quantity\":1,\"target\":{\"deliveryMode\":\"INVALID\"}}";
        for (int attempt = 0; attempt < 2; attempt++) {
            var result = postSigned(ORDERS_PATH, request.getBytes(StandardCharsets.UTF_8), credentialsA(),
                    System.currentTimeMillis(), "invalid-nonce-" + UNIQUE_SEQ.incrementAndGet()).getBody();
            assertThat(result.getCode()).isZero();
            assertThat(result.getData().get("receiptStatus")).isEqualTo("REJECTED_FINAL");
            assertThat(result.getData().get("idempotentReplay")).isEqualTo(attempt > 0);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                Long.class, PROJECT_A_ID, orderNo)).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void acceptedReplayBypassesFreezeAndCurrentAdmissionAfterProjectListingRetired(boolean v2) {
        String orderNo = "ACCEPTED-REPLAY-" + UNIQUE_SEQ.incrementAndGet();
        var accepted = postVoucherCreate(orderNo, null, v2);
        assertThat(accepted.getData().get("receiptStatus")).isEqualTo("ACCEPTED");
        var product = server.getBean(com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProductMapper.class)
                .selectByBuyerAndSku(BUYER_ID, server.getBean(PlatformSkuMapper.class).selectByCode(SKU_VOUCHER_CODE).getId());
        var listing = server.getBean(com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.ProjectListingMapper.class)
                .selectByProjectAndBuyerProduct(PROJECT_A_ID, product.getId());
        var projects = server.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService.class);
        try {
            projects.retire(PROJECT_A_CODE, listing.getListingCode(), 1L);
            var replay = postVoucherCreate(orderNo, null, v2);
            assertThat(replay.getCode()).isZero();
            assertThat(replay.getData().get("orderNo")).isEqualTo(accepted.getData().get("orderNo"));
            assertThat(replay.getData().get("idempotentReplay")).isEqualTo(true);
        } finally {
            projects.addProducts(PROJECT_A_CODE, List.of(
                    new com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService.ListingLine(
                            SKU_VOUCHER_CODE, com.aifuli.module.supplychain.tradecore.profile.domain.L3AdjustMode.FOLLOW_L2, null, null)), 1L);
        }
    }

    /**
     * 冻结回执身份优先：已受理同参在平台SKU目标Schema变化后仍回放——用冻结SKU/Schema算格式2指纹，
     * 不重新解析当前Schema；改商品编码仍属异参冲突。设计 §8「冻结事实回放与兼容边界」。
     */
    @Test
    void manualUnknownProjectionUsesCurrentHttpQualificationButOldRpcStillRejects() {
        String orderNo = "MANUAL-UNKNOWN-" + UNIQUE_SEQ.incrementAndGet();
        var listing = server.getBean(BuyerListingMapper.class).selectByBuyerAndSku(BUYER_ID,
                server.getBean(PlatformSkuMapper.class).selectByCode(SKU_VOUCHER_CODE).getId());
        setAvailability(BUYER_SKU_VOUCHER, ListingAvailability.UNKNOWN, "NOT_EVALUATED");
        try {
            var response = postVoucherCreate(orderNo, null);
            assertThat(response.getData().get("receiptStatus")).isEqualTo("ACCEPTED");
            String rpcNo = orderNo + "-RPC";
            quoteService.quote(rpcQuoteRequest(PROJECT_A_CODE, rpcNo, SKU_VOUCHER_CODE));
            var request = new com.aifuli.module.supplychain.api.fulfillment.dto.AcceptFulfillmentReqDTO();
            request.setSourceSystem(SOURCE_SYSTEM); request.setExternalTenantId(EXTERNAL_TENANT_ID);
            request.setProjectCode(PROJECT_A_CODE); request.setBuyerOrderNo(rpcNo);
            request.setBuyerSkuCode(BUYER_SKU_VOUCHER); request.setQuantity(1L);
            var target = new com.aifuli.module.supplychain.api.fulfillment.dto.FulfillmentTargetDTO();
            target.setValues(Map.of("deliveryMode", "BUYER_ASSET_QUERY")); request.setTarget(target);
            var rpc = server.getBean(com.aifuli.module.supplychain.application.facade.BuyerFulfillmentCommandFacade.class)
                    .acceptFulfillment(request);
            assertThat(rpc.getRejectionCode()).isEqualTo("INVENTORY_INSUFFICIENT");
            assertThat(jdbc.queryForObject("SELECT availability FROM sc_buyer_listing_availability WHERE listing_id=?",
                    Integer.class, listing.getId())).isEqualTo((int) ListingAvailability.UNKNOWN.getCode());
        } finally {
            setAvailability(BUYER_SKU_VOUCHER, ListingAvailability.AVAILABLE, "SUPPLY_READY");
        }
    }

    @Test
    void currentProjectUnavailableRejectsBeforeFreezeEvenWhenOtherProjectConfirmed() {
        String orderNo = "PROJECT-NO-SUPPLY-" + UNIQUE_SEQ.incrementAndGet();
        Long ruleId = jdbc.queryForObject("SELECT id FROM sc_std_routing_rule WHERE rule_code='WS_TELCO'", Long.class);
        try {
            // 合法默认必须保留；用项目 A 的显式价格门槛拒绝供给，不依赖删除默认或规则未命中。
            jdbc.update("DELETE FROM sc_std_routing_rule_scope WHERE rule_id=? AND scope_kind='PROJECT' AND scope_code=?", ruleId, PROJECT_B_CODE);
            jdbc.update("UPDATE sc_std_routing_rule SET max_supply_price_cents=1 WHERE id=?", ruleId);
            var response = postVoucherCreate(orderNo, null);
            assertThat(response.getData().get("receiptStatus")).isEqualTo("REJECTED_RETRYABLE");
            assertThat(response.getData().get("rejectionCode")).isEqualTo("NO_ROUTABLE_SUPPLIER");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo)).isZero();
            assertThat(jdbc.queryForObject("SELECT result_fulfillment_request_no FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?", String.class, PROJECT_A_ID, orderNo)).isNull();

            // 规则恢复后以 CAS 版本重试正常受理
            jdbc.update("UPDATE sc_std_routing_rule SET max_supply_price_cents=NULL WHERE id=?", ruleId);
            long cas = ((Number) response.getData().get("receiptVersion")).longValue();
            var accepted = postVoucherCreate(orderNo, cas);
            assertThat(accepted.getCode()).isZero();
            assertThat(accepted.getData().get("receiptStatus")).isEqualTo("ACCEPTED");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo)).isEqualTo(1);
        } finally {
            jdbc.update("UPDATE sc_std_routing_rule SET max_supply_price_cents=NULL WHERE id=?", ruleId);
            jdbc.update("INSERT INTO sc_std_routing_rule_scope(rule_id,scope_kind,scope_code,created_at) VALUES (?,'PROJECT',?,NOW(3))",
                    ruleId, PROJECT_B_CODE);
        }
    }

    /**
     * 合作新增和改价都在返回前提交履约快照；管理端首单使用 AUTO 目录的首冻前刷新，不依赖后台任务。
     * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#52-履约版本与历史冻结。
     */
    @Test
    void cooperativeOfferSaveAndRepriceImmediatelySupplyAdminEntryWithoutBackgroundJobs() {
        var draft = createBridgeCatalog(false);
        var listing = server.getBean(BuyerListingMapper.class).selectByListingNo(draft.listingNo());
        String projectListingCode = jdbc.queryForObject("""
                SELECT listing_code FROM sc_project_listing WHERE project_id=? AND buyer_product_id=?
                """, String.class, PROJECT_A_ID, listing.getBuyerProductId());
        var catalogProperties = server.getBean(BuyerCatalogProperties.class);
        Long originalSystemOperator = catalogProperties.getSystemOperatorId();
        // 仅给本用例的下单入口配置 AUTO 目录发布审计操作人，不启用后台扫描。
        catalogProperties.setSystemOperatorId(1L);
        try {
            assertThat(listing.getManagementMode()).isEqualTo(BuyerListingManagementMode.AUTO_SELECTION.name());
            assertThat(listing.getStatus()).isEqualTo(BuyerListingStatus.DRAFT.getCode());
            assertThat(listing.getCurrentVersionId()).isNull();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_offer WHERE platform_sku_id=?",
                    Long.class, listing.getPlatformSkuId())).isZero();

            // 共用已发布的 QNM 技术配置；不准备该 SKU 的 Offer、版本或库存来源。
            String supplierCode = "QINAMENG";
            String supplyMode = SupplyMode.API_DIRECT.name();
            server.getBean(SupplierSupplyScopeService.class).replaceAll(supplierCode,
                    List.of(new SupplierSupplyScopeService.ScopeLine("EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD",
                            List.of(supplyMode), 1L, 1L)), 1L);
            var supplier = server.getBean(SupplierMapper.class).selectByCode(supplierCode);
            Long connectorVersionId = server.getBean(SupplierConnectorMapper.class)
                    .selectPublishedBySupplier(supplier.getId()).getCurrentVersionId();
            String skuCode = draft.skuCode();
            String externalSkuCode = "QNM-COOP-" + skuCode;
            String priceMode = OfferPriceMode.FIXED.name();
            long openingCostCents = 9_000L;
            long revisedCostCents = 9_200L;
            long projectSettlementCents = 10_000L;
            var cooperation = server.getBean(SupplierCooperativeProductService.class);
            String offerNo = cooperation.createPublished(supplierCode,
                    List.of(new SupplierCooperativeProductService.DraftLine(skuCode, priceMode, openingCostCents,
                            null, null, supplyMode, 1L, 1L, externalSkuCode)), 1L).getFirst();
            var firstVersion = assertCommittedOfferVersion(offerNo, 1L, openingCostCents, connectorVersionId);
            assertThat(server.getBean(InventorySourceMapper.class).selectActiveBySupplierSkuAndType(
                    supplier.getId(), listing.getPlatformSkuId(), "REMOTE_ON_DEMAND").getId())
                    .isEqualTo(firstVersion.getInventorySourceId());
            assertThat(server.getBean(BuyerListingMapper.class).selectById(listing.getId()).getStatus())
                    .as("合作保存提交供给，首冻前仍由受理入口刷新 AUTO 目录")
                    .isEqualTo(BuyerListingStatus.DRAFT.getCode());

            String path = ENTRY_PATH + "/" + PROJECT_A_CODE;
            String firstBuyerOrderNo = "COOP-SAVE-" + UNIQUE_SEQ.incrementAndGet();
            String firstBody = v2VoucherBody(firstBuyerOrderNo, skuCode);
            var first = adminHttp(HttpMethod.POST, path, firstBody, ENTRY_USER);
            assertThat(first.getCode()).as("首单录入：%s", first.getMsg()).isZero();
            assertThat(first.getData()).containsEntry("receiptStatus", "ACCEPTED");
            String firstOrderNo = (String) first.getData().get("orderNo");
            assertFrozenSupplierOrder(firstOrderNo, firstVersion, projectSettlementCents);
            var quoteMapper = server.getBean(StandardPricingQuoteMapper.class);
            var firstQuote = quoteMapper.selectByProjectOrder(PROJECT_A_ID, firstBuyerOrderNo);
            assertThat(firstQuote.getStatus()).isEqualTo("CONSUMED");
            assertThat(firstQuote.getDistributionUnitPriceCents()).isEqualTo(projectSettlementCents);

            cooperation.updateCommercial(supplierCode, offerNo,
                    new SupplierCooperativeProductService.DraftLine(skuCode, priceMode, revisedCostCents,
                            null, null, supplyMode, 1L, 1L, externalSkuCode), 1L);
            var secondVersion = assertCommittedOfferVersion(offerNo, 2L, revisedCostCents, connectorVersionId);
            assertThat(secondVersion.getId()).isNotEqualTo(firstVersion.getId());
            assertThat(secondVersion.getInventorySourceId()).isEqualTo(firstVersion.getInventorySourceId());

            String secondBuyerOrderNo = "COOP-REPRICE-" + UNIQUE_SEQ.incrementAndGet();
            var second = adminHttp(HttpMethod.POST, path, v2VoucherBody(secondBuyerOrderNo, skuCode), ENTRY_USER);
            assertThat(second.getCode()).as("改价后的新单录入：%s", second.getMsg()).isZero();
            assertThat(second.getData()).containsEntry("receiptStatus", "ACCEPTED");
            String secondOrderNo = (String) second.getData().get("orderNo");
            assertThat(secondOrderNo).isNotEqualTo(firstOrderNo);
            assertFrozenSupplierOrder(secondOrderNo, secondVersion, projectSettlementCents);
            assertThat(quoteMapper.selectByProjectOrder(PROJECT_A_ID, secondBuyerOrderNo).getDistributionUnitPriceCents())
                    .isEqualTo(projectSettlementCents);

            var replay = adminHttp(HttpMethod.POST, path, firstBody, ENTRY_USER);
            assertThat(replay.getCode()).isZero();
            assertThat(replay.getData()).containsEntry("idempotentReplay", true).containsEntry("orderNo", firstOrderNo);
            assertFrozenSupplierOrder(firstOrderNo, firstVersion, projectSettlementCents);
            assertThat(quoteMapper.selectByProjectOrder(PROJECT_A_ID, firstBuyerOrderNo)).isEqualTo(firstQuote);
            assertThat(server.getBean(SupplierOfferVersionMapper.class).selectById(firstVersion.getId()))
                    .isEqualTo(firstVersion);
        } finally {
            catalogProperties.setSystemOperatorId(originalSystemOperator);
            // 仅移除本用例的项目选品，避免污染现有项目候选分页；不清除订单及报价证据。
            server.getBean(ProjectListingCommandService.class).retire(PROJECT_A_CODE, projectListingCode, 1L);
        }
    }

    private static SupplierOfferVersionDO assertCommittedOfferVersion(String offerNo, long revision,
                                                                      long costCents, Long connectorVersionId) {
        var offer = server.getBean(SupplierOfferMapper.class).selectByNo(offerNo);
        assertThat(offer.getCommercialRevision()).isEqualTo(revision);
        assertThat(offer.getCurrentVersionId()).as("合作保存返回前已提交的履约版本指针（商业修订 %s）", revision).isNotNull();
        var version = server.getBean(SupplierOfferVersionMapper.class).selectById(offer.getCurrentVersionId());
        assertThat(version).as("指针指向已提交的真实履约版本").isNotNull();
        assertThat(version.getOfferId()).isEqualTo(offer.getId());
        assertThat(version.getCommercialRevision()).isEqualTo(revision);
        assertThat(version.getConnectorVersionId()).isEqualTo(connectorVersionId);
        assertThat(version.getSupplierSettlementUnitPrice()).isEqualTo(costCents);
        return version;
    }

    private static void assertFrozenSupplierOrder(String orderNo, SupplierOfferVersionDO version, long projectSettlementCents) {
        assertThat(jdbc.queryForMap("""
                SELECT b.offer_version_id, b.connector_version_id, b.inventory_source_id,
                       b.supplier_settlement_unit_price, o.buyer_settlement_amount
                FROM sc_b_order b JOIN sc_supply_chain_order o ON o.id=b.order_id
                WHERE o.order_no=?
                """, orderNo)).containsEntry("offer_version_id", version.getId())
                .containsEntry("connector_version_id", version.getConnectorVersionId())
                .containsEntry("inventory_source_id", version.getInventorySourceId())
                .containsEntry("supplier_settlement_unit_price", version.getSupplierSettlementUnitPrice())
                .containsEntry("buyer_settlement_amount", projectSettlementCents);
    }

    @Test
    void adminPricingAutomaticallyPublishesCatalogAndSignedHttpAcceptsWithoutSqlProjectionRepair() {
        var draft = createBridgeDraft(false);
        var coordinator = server.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.BuyerSelectionCatalogAdminCoordinator.class);
        var saved = coordinator.saveBuyerPricing(BUYER_CODE, List.of(draft.bpdCode()),
                GenericBatchPricingService.ProjectOverrides.allInherited(), 1L);
        assertThat(saved.getCatalogResults().getFirst().getPublicationState()).isEqualTo("PUBLISHED");
        assertThat(saved.getCatalogResults().getFirst().getAvailabilityStatus()).isEqualTo("AVAILABLE");
        String orderNo = "AUTO-SIGNED-SUCCESS-" + UNIQUE_SEQ.incrementAndGet();
        var accepted = postBridgeCreate(orderNo, draft.bpdCode(), null);
        assertThat(accepted.getData().get("receiptStatus")).isEqualTo("ACCEPTED");
        String realOrderNo = (String) accepted.getData().get("orderNo");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=? AND status='CONSUMED'",
                Long.class, PROJECT_A_ID, orderNo)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_routing_round WHERE order_id=(SELECT id FROM sc_supply_chain_order WHERE order_no=?)",
                Long.class, realOrderNo)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT buyer_settlement_amount FROM sc_supply_chain_order WHERE order_no=?", Long.class, realOrderNo)).isEqualTo(10000L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fund_reservation WHERE reference_no=(SELECT result_fulfillment_request_no FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?)", Long.class, PROJECT_A_ID, orderNo)).isEqualTo(1);
        Long listingId = server.getBean(BuyerListingMapper.class).selectByListingNo(draft.listingNo()).getId();
        Long productId = jdbc.queryForObject("SELECT buyer_product_id FROM sc_buyer_listing WHERE id=?", Long.class, listingId);
        try {
            jdbc.update("UPDATE sc_buyer_listing SET buyer_product_id=999999999 WHERE id=?", listingId);
            var replay = postBridgeCreate(orderNo, draft.bpdCode(), null);
            assertThat(replay.getData().get("idempotentReplay")).isEqualTo(true);
            assertThat(replay.getData().get("orderNo")).isEqualTo(realOrderNo);
        } finally {
            jdbc.update("UPDATE sc_buyer_listing SET buyer_product_id=? WHERE id=?", productId, listingId);
        }
    }

    @Test
    void acceptedReplayUsesFrozenSchemaAfterPlatformSkuSchemaChange() {
        String orderNo = "FROZEN-SCHEMA-" + UNIQUE_SEQ.incrementAndGet();
        var accepted = postVoucherCreate(orderNo, null);
        assertThat(accepted.getData().get("receiptStatus")).isEqualTo("ACCEPTED");
        String originalSchema = jdbc.queryForObject(
                "SELECT target_schema_code FROM sc_platform_sku WHERE sku_code=?", String.class, SKU_VOUCHER_CODE);
        Integer originalVersion = jdbc.queryForObject(
                "SELECT target_schema_version FROM sc_platform_sku WHERE sku_code=?", Integer.class, SKU_VOUCHER_CODE);
        try {
            // 当前Schema编号变化：无冻结身份时指纹将不同而冲突；冻结身份下同参仍回放。
            jdbc.update("UPDATE sc_platform_sku SET target_schema_code='FROZEN_REPLAY_SCHEMA', "
                    + "target_schema_version=99 WHERE sku_code=?", SKU_VOUCHER_CODE);
            var replay = postVoucherCreate(orderNo, null);
            assertThat(replay.getCode()).isZero();
            assertThat(replay.getData().get("orderNo")).isEqualTo(accepted.getData().get("orderNo"));
            assertThat(replay.getData().get("idempotentReplay")).isEqualTo(true);
            // 改商品编码同商品仍异参：原请求编码参与指纹比较。
            String changedCode = "{\"buyerOrderNo\":\"" + orderNo + "\",\"buyerSkuCode\":\"SKU_ALIAS_CHANGED_"
                    + UNIQUE_SEQ.incrementAndGet() + "\",\"quantity\":1,\"target\":{\"deliveryMode\":\"BUYER_ASSET_QUERY\"}}";
            var conflict = postSigned(ORDERS_PATH, changedCode.getBytes(StandardCharsets.UTF_8), credentialsA(),
                    System.currentTimeMillis(), "frozen-nonce-" + UNIQUE_SEQ.incrementAndGet()).getBody();
            assertThat(conflict.getCode()).isEqualTo(
                    com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.IDEMPOTENCY_CONFLICT.getCode());
        } finally {
            jdbc.update("UPDATE sc_platform_sku SET target_schema_code=?, target_schema_version=? WHERE sku_code=?",
                    originalSchema, originalVersion, SKU_VOUCHER_CODE);
        }
    }

    /**
     * 首冻前准备：AUTO目录暂停时不创建报价，保存可重试拒绝；恢复后同参按原冻结键续跑。
     * 设计 §7.2「首冻前准备」。
     */
    @Test
    void suspendedAutoCatalogRejectsBeforeFreezeWithoutQuote() {
        String orderNo = "SUSPENDED-AUTO-" + UNIQUE_SEQ.incrementAndGet();
        Long skuId = server.getBean(PlatformSkuMapper.class).selectByCode(SKU_VOUCHER_CODE).getId();
        var listing = server.getBean(BuyerListingMapper.class).selectByBuyerAndSku(BUYER_ID, skuId);
        server.getBean(BuyerListingPublicationService.class).changeStatus(
                new BuyerListingPublicationService.ChangeListingStatusCommand(
                        listing.getListingNo(), listing.getVersion(),
                        com.aifuli.module.supplychain.tradecore.catalog.domain.BuyerListingStatus.SUSPENDED,
                        1L, "trace-suspend", null, null));
        try {
            var response = postVoucherCreate(orderNo, null);
            assertThat(response.getCode()).isZero();
            assertThat(response.getData().get("receiptStatus")).isEqualTo("REJECTED_RETRYABLE");
            assertThat(response.getData().get("rejectionCode")).isEqualTo("LISTING_VERSION_EXPIRED");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote "
                    + "WHERE project_id=? AND buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo)).isZero();
        } finally {
            var fresh = server.getBean(BuyerListingMapper.class).selectById(listing.getId());
            server.getBean(BuyerListingPublicationService.class).changeStatus(
                    new BuyerListingPublicationService.ChangeListingStatusCommand(
                            fresh.getListingNo(), fresh.getVersion(),
                            com.aifuli.module.supplychain.tradecore.catalog.domain.BuyerListingStatus.PUBLISHED,
                            1L, "trace-resume", null, null));
        }
    }

    /**
     * 首冻阶段发现已有报价但当前项目选品已停用时，必须返回稳定 CommonResult SKU_NOT_SALEABLE，
     * 报价保持 ISSUED、回执保持 PROCESSING 且不写 rejection_code，不得伪造已保存的拒绝回执；
     * 因此选品恢复后同一 buyerOrderNo 无需 previousReceiptVersion 即可按原冻结价续跑受理。
     * 与「最终受理阶段停用 → 保存 REJECTED_RETRYABLE、后续必须 CAS」形成对照。
     * 设计见 docs/superpowers/specs/2026-10-03-standard-project-direct-order-price-freeze-design.md#3-定价身份与当前准入。
     */
    @Test
    void retiredListingOnResumedFreezeKeepsReceiptProcessingInsteadOfSavingRejection() {
        String orderNo = "FREEZE-ADMISSION-" + UNIQUE_SEQ.incrementAndGet();
        Long skuId = server.getBean(PlatformSkuMapper.class).selectByCode(SKU_VOUCHER_CODE).getId();
        var product = server.getBean(com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProductMapper.class)
                .selectByBuyerAndSku(BUYER_ID, skuId);
        var listing = server.getBean(com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.ProjectListingMapper.class)
                .selectByProjectAndBuyerProduct(PROJECT_A_ID, product.getId());
        var projects = server.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService.class);
        long reservationsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_fund_reservation", Long.class);
        long outboxBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event", Long.class);
        // 首冻 REQUIRES_NEW 已提交、最终受理事务尚未开启时中断，复现设计 §2 的进程中断：报价留下、回执仍可续跑。
        interruptBeforeAcceptance = orderNo;
        try {
            assertThat(postVoucherCreate(orderNo, null).getCode()).isEqualTo(500);
        } finally {
            interruptBeforeAcceptance = null;
        }
        assertFrozenButUnaccepted(orderNo, reservationsBefore, outboxBefore);
        boolean revived = false;
        try {
            projects.retire(PROJECT_A_CODE, listing.getListingCode(), 1L);
            var resumed = postVoucherCreate(orderNo, null);
            assertThat(resumed.getCode()).isEqualTo(
                    com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SKU_NOT_SALEABLE.getCode());
            assertFrozenButUnaccepted(orderNo, reservationsBefore, outboxBefore);
            projects.addProducts(PROJECT_A_CODE, List.of(
                    new com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService.ListingLine(
                            SKU_VOUCHER_CODE, com.aifuli.module.supplychain.tradecore.profile.domain.L3AdjustMode.FOLLOW_L2, null, null)), 1L);
            revived = true;
            var accepted = postVoucherCreate(orderNo, null);
            assertThat(accepted.getCode()).isZero();
            assertThat(accepted.getData().get("receiptStatus")).isEqualTo("ACCEPTED");
            assertThat(jdbc.queryForObject("SELECT status FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                    String.class, PROJECT_A_ID, orderNo)).isEqualTo("CONSUMED");
        } finally {
            if (!revived) {
                projects.addProducts(PROJECT_A_CODE, List.of(
                        new com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService.ListingLine(
                                SKU_VOUCHER_CODE, com.aifuli.module.supplychain.tradecore.profile.domain.L3AdjustMode.FOLLOW_L2, null, null)), 1L);
            }
        }
    }

    /** 报价已冻结但受理未发生：ISSUED 报价、PROCESSING 回执、无拒绝码、无订单、无资金与 Outbox 增量。 */
    private void assertFrozenButUnaccepted(String orderNo, long reservationsBefore, long outboxBefore) {
        assertThat(jdbc.queryForObject("SELECT status FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?",
                String.class, PROJECT_A_ID, orderNo)).isEqualTo("ISSUED");
        assertThat(jdbc.queryForObject("SELECT status FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?",
                Integer.class, PROJECT_A_ID, orderNo)).isEqualTo(
                (int) com.aifuli.module.supplychain.border.fulfillment.domain.AcceptanceReceiptStatus.PROCESSING.getCode());
        assertThat(jdbc.queryForObject("SELECT rejection_code FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?",
                String.class, PROJECT_A_ID, orderNo)).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supply_chain_order WHERE project_id=? AND buyer_order_no=?",
                Long.class, PROJECT_A_ID, orderNo)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fund_reservation", Long.class)).isEqualTo(reservationsBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event", Long.class)).isEqualTo(outboxBefore);
    }

    private static StandardPricingQuoteReqDTO rpcQuoteRequest(String projectCode, String orderNo, String skuCode) {
        var request = new StandardPricingQuoteReqDTO();
        request.setSourceSystem(SOURCE_SYSTEM); request.setExternalTenantId(EXTERNAL_TENANT_ID);
        request.setProjectCode(projectCode); request.setPlatformSkuCode(skuCode);
        request.setBuyerOrderNo(orderNo); request.setQuantity(1L);
        return request;
    }

    @Test
    void autoDraftRejectsTwiceWithCorrectCasWithoutQuote() {
        var draft = createBridgeDraft(false);
        String orderNo = "AUTO-DRAFT-" + UNIQUE_SEQ.incrementAndGet();
        var first = postBridgeCreate(orderNo, draft.bpdCode(), null);
        assertThat(first.getCode()).isZero();
        assertThat(first.getData().get("receiptStatus")).isEqualTo("REJECTED_RETRYABLE");
        assertThat(first.getData().get("rejectionCode")).isEqualTo("LISTING_VERSION_EXPIRED");
        assertNoDraftQuote(orderNo);
        long cas = ((Number) first.getData().get("receiptVersion")).longValue();
        var wrong = postBridgeCreate(orderNo, draft.bpdCode(), cas + 99);
        // 原CAS契约：错误版本同参仅回放拒绝，不重开，不改写为新的错误语义。
        assertThat(wrong.getCode()).isZero();
        assertThat(wrong.getData().get("idempotentReplay")).isEqualTo(true);
        assertThat(jdbc.queryForObject("SELECT version FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo)).isEqualTo(cas);
        var second = postBridgeCreate(orderNo, draft.bpdCode(), cas);
        assertThat(second.getCode()).isZero();
        assertThat(second.getData().get("receiptStatus")).isEqualTo("REJECTED_RETRYABLE");
        assertThat(second.getData().get("rejectionCode")).isEqualTo("LISTING_VERSION_EXPIRED");
        assertNoDraftQuote(orderNo);
        assertThat(jdbc.queryForObject("SELECT attempt_no FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?", Integer.class, PROJECT_A_ID, orderNo)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supply_chain_order WHERE project_id=? AND buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo)).isZero();
    }

    @Test
    void manualDraftRejectsBeforeFreezeThenContinuesAfterRealPublish() {
        // 经真实商品命令创建未选品对照SKU，使SKU/LST自增主键不偶然同数；不修改任何目录主键。
        String controlSku = String.format("SKU_001_%03d", BRIDGE_SKU_SEQUENCE.incrementAndGet());
        server.getBean(ProductCatalogCommandService.class).createSku(new ProductCatalogCommandService.CreateSkuCommand(
                controlSku, "SPU_001", "身份隔离对照SKU", FulfillmentType.VOUCHER_CODE.code(), 10000L, "CNY", 1L));
        var draft = createBridgeDraft(true);
        String orderNo = "MANUAL-DRAFT-" + UNIQUE_SEQ.incrementAndGet();
        var first = postBridgeCreate(orderNo, draft.bpdCode(), null);
        assertThat(first.getCode()).isZero();
        assertThat(first.getData().get("receiptStatus")).isEqualTo("REJECTED_RETRYABLE");
        assertThat(first.getData().get("rejectionCode")).isEqualTo("LISTING_VERSION_EXPIRED");
        assertNoDraftQuote(orderNo);
        long cas = ((Number) first.getData().get("receiptVersion")).longValue();
        var second = postBridgeCreate(orderNo, draft.bpdCode(), cas);
        assertThat(second.getCode()).isZero();
        assertThat(second.getData().get("receiptStatus")).isEqualTo("REJECTED_RETRYABLE");
        assertNoDraftQuote(orderNo);
        // 使用业务实际数据库时钟，避免容器与宿主时钟偏差把已发布fixture误构造成尚未生效。
        LocalDateTime databaseNow = server.getBean(com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock.class).now();
        server.getBean(BuyerListingPublicationService.class).publish(new BuyerListingPublicationService.PublishListingCommand(
                draft.listingNo(), 0L, 9800L, "真实手工发布", databaseNow.minusMinutes(1), null,
                "修复真实未发布条件", 1L, "trace-manual-repair", null, null));
        Long realPltId = jdbc.queryForObject("SELECT l.id FROM sc_project_listing l JOIN sc_buyer_product p ON p.id=l.buyer_product_id WHERE l.project_id=? AND p.buyer_product_code=?", Long.class, PROJECT_A_ID, draft.bpdCode());
        Long realLstId = server.getBean(BuyerListingMapper.class).selectByListingNo(draft.listingNo()).getId();
        Long realSkuId = jdbc.queryForObject("SELECT platform_sku_id FROM sc_buyer_product WHERE buyer_product_code=?", Long.class, draft.bpdCode());
        // 要求本fixture物理主键互异，确保错误写PLT/SKU不会因数字巧合通过LST引用断言。
        assertThat(realLstId).isNotEqualTo(realPltId).isNotEqualTo(realSkuId);
        /* 原手工发布完成，旧fixture继续设置RPC原投影；此处不表示C从零可售已交付。 */
        setAvailability(draft.alias(), ListingAvailability.AVAILABLE, "SUPPLY_READY");
        var repaired = postBridgeCreate(orderNo, draft.bpdCode(), ((Number) second.getData().get("receiptVersion")).longValue());
        assertThat(repaired.getCode()).isZero();
        assertThat(repaired.getData().get("receiptStatus")).isEqualTo("ACCEPTED");
        Long quoteId = jdbc.queryForObject("SELECT id FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo);
        // 052原重开保留尝试版本列；最终已接受绑定必须指向真实新商业版本，不补假版本号。
        assertThat(jdbc.queryForObject("SELECT v.version_no FROM sc_fulfillment_acceptance_receipt r JOIN sc_buyer_listing_version v ON v.id=r.listing_version_id WHERE r.project_id=? AND r.buyer_order_no=?", Integer.class, PROJECT_A_ID, orderNo)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM sc_standard_pricing_quote WHERE id=?", String.class, quoteId)).isEqualTo("CONSUMED");
        // 报价引用真实PLT，履约引用真实LST，分别按归属定位，不把平台SKU/PLT主键写入LST列。
        assertThat(jdbc.queryForObject("SELECT listing_id FROM sc_standard_pricing_quote WHERE id=?", Long.class, quoteId)).isEqualTo(realPltId);
        assertThat(jdbc.queryForObject("SELECT f.listing_id FROM sc_fulfillment_request f JOIN sc_supply_chain_order o ON o.id=f.order_id WHERE o.project_id=? AND o.buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo)).isEqualTo(realLstId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_request f JOIN sc_supply_chain_order o ON o.id=f.order_id JOIN sc_buyer_listing l ON l.id=f.listing_id WHERE o.project_id=? AND o.buyer_order_no=? AND l.listing_no=?", Long.class, PROJECT_A_ID, orderNo, draft.listingNo())).isEqualTo(1);
        assertThat(postBridgeCreate(orderNo, draft.alias(), null).getCode()).isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.IDEMPOTENCY_CONFLICT.getCode());
    }

    /** 草稿目录首冻前拒绝后不得创建报价；未发布目录 listing_version_no 保持空。 */
    private void assertNoDraftQuote(String orderNo) {
        assertThat(jdbc.queryForObject("SELECT listing_version_no FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?", Integer.class, PROJECT_A_ID, orderNo)).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_standard_pricing_quote WHERE project_id=? AND buyer_order_no=?", Long.class, PROJECT_A_ID, orderNo)).isZero();
    }

    private record BridgeDraft(String skuCode, String bpdCode, String listingNo, String alias) { }
    private static final java.util.concurrent.atomic.AtomicInteger BRIDGE_SKU_SEQUENCE = new java.util.concurrent.atomic.AtomicInteger(800);
    private BridgeDraft createBridgeDraft(boolean manual) {
        var draft = createBridgeCatalog(manual);
        createSupplierOffer(server.getBean(PlatformSkuMapper.class).selectByCode(draft.skuCode()), LocalDateTime.now());
        return draft;
    }

    /** 无SQL预置目录/价格/可售；真实管理Controller创建BPD/PLT，A仍只生成DRAFT，见桥接设计§10/§13。 */
    private BridgeDraft createBridgeCatalog(boolean manual) {
        String skuCode = String.format("SKU_001_%03d", BRIDGE_SKU_SEQUENCE.incrementAndGet());
        var catalog = server.getBean(ProductCatalogCommandService.class);
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(skuCode, "SPU_001", "真实DRAFT卡券", FulfillmentType.VOUCHER_CODE.code(), 10000L, "CNY", 1L));
        // 准备存量ACTIVE SKU，不预置受理目录或价格；DRAFT在此指尚未发布的受理目录。
        jdbc.update("UPDATE sc_platform_sku SET status=10 WHERE sku_code=?", skuCode);
        var sku = server.getBean(PlatformSkuMapper.class).selectByCode(skuCode);
        // 同原fixture明确设置真实商品市场价输入；目录与定价版本全部由应用命令生成。
        sku.setMarketPrice(10000L); server.getBean(PlatformSkuMapper.class).updateById(sku);
        var direct = new FormulaRule(PriceMode.DIRECT_MARKET_PRICE, null, null, null, null);
        var config = new PricingConfig(direct, direct,
                new ServiceFeeRule(BigDecimal.ONE, FixedOperator.MULTIPLY, BigDecimal.ZERO, true, null),
                new HideRule(null, null), new TaxMetadata(false, PricingTaxRateCodes.NON_TAXABLE, "不征税"));
        server.getBean(GenericBatchPricingService.class).savePlatform(List.of(skuCode), config, 1L);
        String alias = "手工原编码-" + skuCode;
        String listingNo = manual ? catalog.createBuyerListing(new ProductCatalogCommandService.CreateBuyerListingCommand(BUYER_CODE, skuCode, alias, 1L)) : null;
        var item = new com.aifuli.module.supplychain.interfaceapi.admin.BuyerAdminController.BuyerProductItemReqVO(); item.setPlatformSkuCode(skuCode);
        var request = new com.aifuli.module.supplychain.interfaceapi.admin.BuyerAdminController.AddBuyerProductsReqVO(); request.setItems(List.of(item));
        String bpd = withSyntheticAdmin(() -> server.getBean(com.aifuli.module.supplychain.interfaceapi.admin.BuyerAdminController.class).addProducts(BUYER_CODE, request).getData().getSavedCodes().getFirst());
        var projectItem = new com.aifuli.module.supplychain.interfaceapi.admin.ProjectAdminController.ProjectProductItemReqVO(); projectItem.setPlatformSkuCode(skuCode);
        var projectRequest = new com.aifuli.module.supplychain.interfaceapi.admin.ProjectAdminController.AddProjectProductsReqVO(); projectRequest.setItems(List.of(projectItem));
        withSyntheticAdmin(() -> server.getBean(com.aifuli.module.supplychain.interfaceapi.admin.ProjectAdminController.class).addProducts(PROJECT_A_CODE, projectRequest));
        if (!manual) listingNo = server.getBean(BuyerListingMapper.class).selectByBuyerAndSku(BUYER_ID, sku.getId()).getListingNo();
        // 这些动态 SKU 继续使用同一普通 FIXED 夹具；只增普通规则商品范围，不触碰默认保护身份。
        jdbc.update("""
                INSERT INTO sc_std_routing_rule_scope(rule_id,scope_kind,scope_code,created_at)
                SELECT id,'PLATFORM_SKU',?,NOW(3) FROM sc_std_routing_rule WHERE rule_code='WS_TELCO'
                """, skuCode);
        return new BridgeDraft(skuCode, bpd, listingNo, alias);
    }
    /** 仅本线程的隔离管理员fixture；沿框架既有跨租户权限策略，不请求真实system权限RPC。 */
    private static <T> T withSyntheticAdmin(java.util.function.Supplier<T> action) {
        var security = org.springframework.security.core.context.SecurityContextHolder.getContext();
        var original = security.getAuthentication();
        var user = new com.aifuli.framework.security.core.LoginUser(); user.setId(1L);
        user.setUserType(com.aifuli.framework.common.enums.UserTypeEnum.ADMIN.getValue());
        user.setTenantId(1L); user.setVisitTenantId(2L);
        security.setAuthentication(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(user, null, List.of()));
        try { return action.get(); } finally { security.setAuthentication(original); }
    }
    private static CommonResult<Map<String, Object>> postBridgeCreate(String orderNo, String code, Long previous) {
        String request = "{\"buyerOrderNo\":\"" + orderNo + "\",\"buyerSkuCode\":\"" + code + "\",\"quantity\":1,\"target\":{\"deliveryMode\":\"BUYER_ASSET_QUERY\"}"
                + (previous == null ? "" : ",\"previousReceiptVersion\":" + previous) + "}";
        return postSigned(ORDERS_PATH, request.getBytes(StandardCharsets.UTF_8), credentialsA(), System.currentTimeMillis(), "bridge-nonce-" + UNIQUE_SEQ.incrementAndGet()).getBody();
    }

    private static CommonResult<Map<String, Object>> postVoucherCreate(String buyerOrderNo, Long previousVersion) {
        return postVoucherCreate(buyerOrderNo, previousVersion, false);
    }

    private static CommonResult<Map<String, Object>> postVoucherCreate(String buyerOrderNo, Long previousVersion, boolean v2) {
        String request = "{\"buyerOrderNo\":\"" + buyerOrderNo + "\",\"buyerSkuCode\":\"" + BUYER_SKU_VOUCHER
                + "\",\"quantity\":1,\"target\":{\"deliveryMode\":\"BUYER_ASSET_QUERY\"}"
                + (previousVersion == null ? "" : ",\"previousReceiptVersion\":" + previousVersion) + "}";
        if (v2) { request = request.replace("buyerSkuCode", "platformSkuCode").replace(BUYER_SKU_VOUCHER, SKU_VOUCHER_CODE); }
        return postSigned(v2 ? V2_PATH : ORDERS_PATH, request.getBytes(StandardCharsets.UTF_8), credentialsA(),
                System.currentTimeMillis(), "freeze-nonce-" + UNIQUE_SEQ.incrementAndGet()).getBody();
    }

    /** 仅测试latch，所有业务实现、Mapper和Spring事务代理仍为生产对象。 */
    @org.aspectj.lang.annotation.Aspect
    public static class AcceptanceLockProbe {
        @org.aspectj.lang.annotation.Around("execution(* com.aifuli.module.supplychain.tradecore.catalog.pricing.StandardPricingQuoteService.freezeForProject(..))")
        public Object beforeContendedFreeze(org.aspectj.lang.ProceedingJoinPoint joinPoint) throws Throwable {
            var key = (com.aifuli.module.supplychain.tradecore.catalog.pricing.ProjectQuoteKeyContext) joinPoint.getArgs()[0];
            var entered = contendedHttpFreezeEntered;
            if (entered != null && key.buyerOrderNo().equals(contendedHttpOrder)) { entered.countDown(); }
            return joinPoint.proceed();
        }
        @org.aspectj.lang.annotation.Around("execution(* com.aifuli.module.supplychain.tradecore.buyer.application.BuyerResolver.resolve(..))")
        public Object afterRealBuyerResolver(org.aspectj.lang.ProceedingJoinPoint joinPoint) throws Throwable {
            Object resolved = joinPoint.proceed();
            RrPause pause = rrPause;
            if (pause != null && Thread.currentThread().getName().equals("rr-old-snapshot")) {
                pause.resolved().countDown();
                if (!pause.release().await(20, java.util.concurrent.TimeUnit.SECONDS)) {
                    throw new IllegalStateException("RR snapshot test latch timeout");
                }
            }
            return resolved;
        }
        @org.aspectj.lang.annotation.Around("execution(* com.aifuli.module.supplychain.border.fulfillment.application.RechargeFrequencyAcceptanceCoordinator.accept*(..))")
        public Object beforeAcceptance(org.aspectj.lang.ProceedingJoinPoint joinPoint) throws Throwable {
            long receiptId = ((Number) joinPoint.getArgs()[0]).longValue();
            var command = (com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentAcceptanceLifecycle.PreparedAcceptance) joinPoint.getArgs()[1];
            if (command.buyerOrderNo().equals(interruptBeforeAcceptance)) {
                throw new IllegalStateException("simulated process interruption after price freeze commit");
            }
            if (command.buyerOrderNo().equals(failAcceptanceOnce)) {
                failAcceptanceOnce = null;
                throw new com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentAcceptanceLifecycle.BusinessRejection(
                        receiptId, null,
                        com.aifuli.module.supplychain.border.fulfillment.domain.AcceptanceReceiptStatus.REJECTED_RETRYABLE,
                        com.aifuli.module.supplychain.border.fulfillment.domain.AcceptanceRejectionCode.NO_ROUTABLE_SUPPLIER,
                        null);
            }
            awaitPause(command.buyerOrderNo(), PauseStage.BEFORE_ACCEPT);
            return joinPoint.proceed();
        }
        @org.aspectj.lang.annotation.Around("execution(* com.aifuli.module.supplychain.tradecore.catalog.pricing.StandardPricingQuoteService.requireCurrentProjectAdmission(..))")
        public Object afterAdmission(org.aspectj.lang.ProceedingJoinPoint joinPoint) throws Throwable {
            Object result = joinPoint.proceed();
            var context = (com.aifuli.module.supplychain.tradecore.catalog.pricing.ProjectQuoteKeyContext) joinPoint.getArgs()[0];
            awaitPause(context.buyerOrderNo(), PauseStage.AFTER_ADMISSION);
            return result;
        }
        private static void awaitPause(String orderNo, PauseStage stage) throws InterruptedException {
            AcceptancePause pause = acceptancePause;
            if (pause != null && pause.stage() == stage && pause.buyerOrderNo().equals(orderNo)) {
                pause.reached().countDown();
                if (!pause.release().await(20, java.util.concurrent.TimeUnit.SECONDS)) {
                    throw new IllegalStateException("acceptance lock test latch timeout");
                }
            }
        }
    }

    /**
     * 场景一：虚拟卡券标准订单全流程闭环：
     * 内部报价 -> 签名下单成功 -> 同参新nonce重放返回相同orderNo且不重扣 -> 签名查单返回PROCESSING+未就绪 ->
     * 供应商HTTP挡板返回SendKm成功报文并由真实履约执行处理器完成状态机与加密资产闭环 ->
     * 查单返回SUCCEEDED+就绪 -> 资产查询返回解密明文卡密与独立审计。
     */
    @Test
    void testVoucherOrderFullClosure() throws Exception {
        String buyerOrderNo = "VOUCHER-ORDER-" + UNIQUE_SEQ.incrementAndGet();

        // 项目首次有效下单直接冻结配置报价，无预签RPC。
        // 1. 签名下单
        String createJson = """
                {
                    "buyerOrderNo": "%s",
                    "buyerSkuCode": "%s",
                    "quantity": 1,
                    "target": {
                        "deliveryMode": "BUYER_ASSET_QUERY"
                    }
                }
                """.formatted(buyerOrderNo, BUYER_SKU_VOUCHER);
        String createNonce = "nonce-create-" + UNIQUE_SEQ.incrementAndGet();
        ResponseEntity<CommonResult<Map<String, Object>>> createResp = postSigned(
                ORDERS_PATH, createJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), createNonce);

        assertThat(createResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(createResp.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
        CommonResult<Map<String, Object>> createResult = createResp.getBody();
        assertThat(createResult).isNotNull();
        assertThat(createResult.getCode()).isZero();
        Map<String, Object> createData = createResult.getData();
        assertThat(createData).isNotNull();
        String orderNo = (String) createData.get("orderNo");
        String requestId = (String) createData.get("requestId");
        assertThat(orderNo).isNotBlank();
        assertThat(requestId).isNotBlank();
        assertThat(createData.get("buyerOrderNo")).isEqualTo(buyerOrderNo);
        // 封闭响应白名单：绝不暴露供应商或履约号
        assertThat(createData).doesNotContainKeys("supplierId", "supplierCode", "bOrderNo", "fulfillmentRequestNo");

        // 3. 同参新 nonce 重放：必须返回相同 requestId 与 orderNo，不重复扣款
        String replayNonce = "nonce-create-replay-" + UNIQUE_SEQ.incrementAndGet();
        ResponseEntity<CommonResult<Map<String, Object>>> replayResp = postSigned(
                ORDERS_PATH, createJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), replayNonce);
        assertThat(replayResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replayResp.getBody()).isNotNull();
        assertThat(replayResp.getBody().getCode()).isZero();
        Map<String, Object> replayData = replayResp.getBody().getData();
        assertThat(replayData.get("orderNo")).isEqualTo(orderNo);
        assertThat(replayData.get("requestId")).isEqualTo(requestId);
        assertThat(replayData.get("idempotentReplay")).isEqualTo(true);

        // 4. 签名查单：PROCESSING，未就绪资产
        String queryJson = """
                {"buyerOrderNo": "%s"}
                """.formatted(buyerOrderNo);
        String queryNonce = "nonce-query-" + UNIQUE_SEQ.incrementAndGet();
        ResponseEntity<CommonResult<Map<String, Object>>> queryResp = postSigned(
                QUERY_PATH, queryJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), queryNonce);
        assertThat(queryResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(queryResp.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
        CommonResult<Map<String, Object>> queryResult = queryResp.getBody();
        assertThat(queryResult).isNotNull();
        assertThat(queryResult.getCode()).isZero();
        Map<String, Object> queryData = queryResult.getData();
        assertThat(queryData.get("orderNo")).isEqualTo(orderNo);
        assertThat(queryData.get("assetAvailable")).isEqualTo(false);

        // 5. 供应商HTTP挡板返回 SendKm 成功报文；受理事务已创建 BOrder 与 SEND_KM 操作，
        //    由真实 FulfillmentOperationExecuteHandler（与生产 Timer 同一入口）完成凭证解析、
        //    QNM 协议外呼、状态机推进与信封加密资产持久化
        enqueueQnmResponse(200, """
                {"ResCode":"OK","ResMsg":"出单成功","orderSn":"QNM_KM_CLOSURE_1","sumPrice":9000,
                 "cards":[{"cardNo":"CARD_CLOSURE_123","cardPwd":"SECRET_CLOSURE_999",
                 "expireTime":"2028-06-30 23:59:59"}]}
                """);
        driveOperationHandler(latestOperationNo(orderNo), "SUCCEEDED");

        // 6. 再次查单：SUCCEEDED，且 assetAvailable == true
        ResponseEntity<CommonResult<Map<String, Object>>> queryResp2 = postSigned(
                QUERY_PATH, queryJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "nonce-query-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(queryResp2.getBody()).isNotNull();
        assertThat(queryResp2.getBody().getData().get("orderStatus")).isEqualTo("SUCCEEDED");
        assertThat(queryResp2.getBody().getData().get("assetAvailable")).isEqualTo(true);

        // 7. 查询资产：返回解密明文卡密，并落独立审计记录
        long auditCountBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_sensitive_access_audit", Long.class);
        String assetNonce = "nonce-asset-" + UNIQUE_SEQ.incrementAndGet();
        ResponseEntity<CommonResult<Map<String, Object>>> assetResp = postSigned(
                ASSETS_PATH, queryJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), assetNonce);

        assertThat(assetResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(assetResp.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
        CommonResult<Map<String, Object>> assetResult = assetResp.getBody();
        assertThat(assetResult).isNotNull();
        assertThat(assetResult.getCode()).isZero();
        Map<String, Object> assetData = assetResult.getData();
        assertThat(assetData).isNotNull();
        assertThat(assetData.get("buyerOrderNo")).isEqualTo(buyerOrderNo);
        assertThat(assetData.get("orderNo")).isEqualTo(orderNo);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> assets = (List<Map<String, Object>>) assetData.get("assets");
        assertThat(assets).hasSize(1);
        Map<String, Object> assetItem = assets.get(0);
        assertThat(assetItem.get("cardCode")).isEqualTo("CARD_CLOSURE_123");
        assertThat(assetItem.get("cardSecret")).isEqualTo("SECRET_CLOSURE_999");
        assertThat(assetItem.get("assetType")).isEqualTo("CARD_CODE_SECRET");

        // 验证独立审计写入（包含 ASSET_DECRYPT 与 ASSET_QUERY 2条记录）
        long auditCountAfter = jdbc.queryForObject("SELECT COUNT(*) FROM sc_sensitive_access_audit", Long.class);
        assertThat(auditCountAfter).isEqualTo(auditCountBefore + 2);
        var v2Assets = postSigned(V2_PATH + "/assets/query", queryJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "v2-old-asset-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(v2Assets.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
        assertThat(v2Assets.getBody().getData()).isEqualTo(assetData);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_sensitive_access_audit WHERE scope_code=? AND order_no=?",
                Long.class, ProjectAuthOperations.STANDARD_ORDER_ASSET_QUERY_V2, orderNo)).isEqualTo(2);
    }

    /**
     * 场景二：MOBILE 直充标准订单闭环：
     * 报价 -> 签名下单成功（限频入队+门禁READY）-> 资产查询明确拒绝非券类 ->
     * 供应商挡板返回 Send 受理成功，真实处理器经限频认领与发送边界推进 ->
     * 插入 QUERY_ORDER 补偿操作并由真实处理器查单收敛 ->
     * 直充终态：查单 SUCCEEDED + assetAvailable=false（直充无卡券资产）。
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testDirectRechargeOrderClosure(boolean v2) throws Exception {
        String buyerOrderNo = "DIRECT-ORDER-" + UNIQUE_SEQ.incrementAndGet();

        // 首次直充项目下单由HTTP门面自动冻结，不预签RPC报价。


        // 2. 签名下单
        String createJson = """
                {
                    "buyerOrderNo": "%s",
                    "buyerSkuCode": "%s",
                    "quantity": 1,
                    "target": {
                        "accountType": "MOBILE",
                        "accountValue": "13800138000"
                    }
                }
                """.formatted(buyerOrderNo, BUYER_SKU_DIRECT);
        if (v2) { createJson = createJson.replace("buyerSkuCode", "platformSkuCode").replace(BUYER_SKU_DIRECT, SKU_DIRECT_CODE)
                .replace("13800138000", "13900139000"); }
        String createNonce = "nonce-direct-" + UNIQUE_SEQ.incrementAndGet();
        ResponseEntity<CommonResult<Map<String, Object>>> createResp = postSigned(
                v2 ? V2_PATH : ORDERS_PATH, createJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), createNonce);

        assertThat(createResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(createResp.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
        assertThat(createResp.getBody()).isNotNull();
        assertThat(createResp.getBody().getCode()).isZero();
        String orderNo = (String) createResp.getBody().getData().get("orderNo");
        assertThat(orderNo).isNotBlank();
        assertThat(jdbc.queryForObject("SELECT fingerprint_version FROM sc_fulfillment_acceptance_receipt WHERE project_id=? AND buyer_order_no=?",
                Integer.class, PROJECT_A_ID, buyerOrderNo)).isEqualTo(v2 ? 3 : 2);

        // 3. 查单
        String queryJson = """
                {"buyerOrderNo": "%s"}
                """.formatted(buyerOrderNo);
        ResponseEntity<CommonResult<Map<String, Object>>> queryResp = postSigned(
                QUERY_PATH, queryJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "nonce-dq-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(queryResp.getBody()).isNotNull();
        assertThat(queryResp.getBody().getCode()).isZero();
        assertThat(queryResp.getBody().getData().get("assetAvailable")).isEqualTo(false);

        // 4. 资产查询：直充不支持卡券资产，返回业务错误或不支持提示
        ResponseEntity<CommonResult<Object>> assetResp = postSignedRaw(
                ASSETS_PATH, queryJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "nonce-da-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(assetResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(assetResp.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
        // 直充订单查询资产契约：返回业务错误或不支持提示
        assertThat(assetResp.getBody()).isNotNull();
        assertThat(assetResp.getBody().getCode()).isEqualTo(ASSET_QUERY_UNSUPPORTED_PRODUCT_TYPE.getCode());

        // 5. 供应商挡板返回 Send 受理成功：真实处理器走限频认领（READY门禁+MOBILE入队）
        //    -> PREPARED/SEND_POSSIBLE 发送边界 -> QNM /GameOrder/Send -> ACCEPTED 等待回调或查单
        String supplierOrderNo = "QNM_DIRECT_" + buyerOrderNo;
        enqueueQnmResponse(200, """
                {"ResCode":"OK","ResMsg":"充值受理成功","orderSn":"%s","sumPrice":9000}
                """.formatted(supplierOrderNo));
        driveOperationHandler(latestOperationNo(orderNo), "ACCEPTED");

        // 6. 受理后订单未终态：查单仍 PROCESSING 且资产不可用
        Map<String, Object> processingResp = postSignedForBody(
                QUERY_PATH, queryJson, "nonce-dq2-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(processingResp.get("orderStatus")).isEqualTo("PROCESSING");
        assertThat(processingResp.get("assetAvailable")).isEqualTo(false);

        // 7. 模拟补偿主动查单：与生产补偿流程同形态插入 QUERY_ORDER 操作（非充值副作用，
        //    走普通认领）。生产上续查操作经受控续履约切换为频控当前持有操作，测试同构地
        //    把 active_operation_no 切到该操作，否则可信结论只落观察记录不收敛终态
        Long bOrderId = jdbc.queryForObject("""
                SELECT b.id FROM sc_b_order b
                JOIN sc_supply_chain_order o ON b.order_id = o.id
                WHERE o.order_no = ?
                """, Long.class, orderNo);
        String queryOpNo = "OPIT-Q-" + UNIQUE_SEQ.incrementAndGet();
        jdbc.update("""
                INSERT INTO sc_fulfillment_operation(id, operation_no, b_order_id, operation_kind,
                    adapter_step_code, sequence_no, idempotency_key, config_digest, status, attempt_count,
                    created_at, updated_at, version)
                VALUES (?, ?, ?, 'QUERY_ORDER', 'SEND', 2, ?, UNHEX(REPEAT('06', 32)), 0, 0,
                    UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), 0)
                """, UNIQUE_SEQ.incrementAndGet(), queryOpNo, bOrderId, "OPKEY-Q-" + queryOpNo);
        jdbc.update("""
                UPDATE sc_recharge_frequency_entry SET active_operation_no = ?
                WHERE order_id = (SELECT id FROM sc_supply_chain_order WHERE order_no = ?)
                """, queryOpNo, orderNo);
        enqueueQnmResponse(200, """
                {"ResCode":"1","ResMsg":"成功","orderSn":"%s","sumPrice":9000,
                 "orderStatus":1,"cards":[]}
                """.formatted(supplierOrderNo));
        driveOperationHandler(queryOpNo, "SUCCEEDED");

        // 8. 直充终态：查单 SUCCEEDED + assetAvailable=false；资产查询仍明确拒绝
        Map<String, Object> terminalResp = postSignedForBody(
                QUERY_PATH, queryJson, "nonce-dq3-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(terminalResp.get("orderStatus")).isEqualTo("SUCCEEDED");
        assertThat(terminalResp.get("assetAvailable")).isEqualTo(false);
    }

    /**
     * 场景三：同分销商跨项目同订单号隔离：
     * 项目 A 和项目 B 共享相同 buyerOrderNo，各自独立签发、独立建单，互不干扰；未建单返回不存在。
     */
    @Test
    void testCrossProjectOrderIsolation() {
        String sharedOrderNo = "SHARED-ORDER-" + UNIQUE_SEQ.incrementAndGet();

        // 为项目 A 和项目 B 各自签发报价
        issueQuote(PROJECT_A_CODE, sharedOrderNo, SKU_VOUCHER_CODE);
        issueQuote(PROJECT_B_CODE, sharedOrderNo, SKU_VOUCHER_CODE);

        String createJson = """
                {
                    "buyerOrderNo": "%s",
                    "buyerSkuCode": "%s",
                    "quantity": 1,
                    "target": {
                        "deliveryMode": "BUYER_ASSET_QUERY"
                    }
                }
                """.formatted(sharedOrderNo, BUYER_SKU_VOUCHER);

        // 项目 A 下单
        ResponseEntity<CommonResult<Map<String, Object>>> respA = postSigned(
                ORDERS_PATH, createJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "nonce-iso-a-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(respA.getBody()).isNotNull();
        assertThat(respA.getBody().getCode()).isZero();
        String orderNoA = (String) respA.getBody().getData().get("orderNo");

        // 项目 B 下单
        ResponseEntity<CommonResult<Map<String, Object>>> respB = postSigned(
                ORDERS_PATH, createJson.getBytes(StandardCharsets.UTF_8),
                credentialsB(), System.currentTimeMillis(), "nonce-iso-b-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(respB.getBody()).isNotNull();
        assertThat(respB.getBody().getCode()).isZero();
        String orderNoB = (String) respB.getBody().getData().get("orderNo");

        // 订单号必须互相独立
        assertThat(orderNoA).isNotEqualTo(orderNoB);

        // 项目 A 查单只返回 orderNoA
        String queryJson = """
                {"buyerOrderNo": "%s"}
                """.formatted(sharedOrderNo);
        ResponseEntity<CommonResult<Map<String, Object>>> queryA = postSigned(
                QUERY_PATH, queryJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "nonce-q-a-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(queryA.getBody().getData().get("orderNo")).isEqualTo(orderNoA);

        // 项目 B 查单只返回 orderNoB
        ResponseEntity<CommonResult<Map<String, Object>>> queryB = postSigned(
                QUERY_PATH, queryJson.getBytes(StandardCharsets.UTF_8),
                credentialsB(), System.currentTimeMillis(), "nonce-q-b-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(queryB.getBody().getData().get("orderNo")).isEqualTo(orderNoB);

        // 查询不存在的订单号返回统一错误
        String notFoundJson = """
                {"buyerOrderNo": "NON-EXISTENT-ORDER"}
                """;
        ResponseEntity<CommonResult<Map<String, Object>>> notFoundResp = postSigned(
                QUERY_PATH, notFoundJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "nonce-nf-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(notFoundResp.getBody().getCode()).isEqualTo(SUPPLY_CHAIN_ORDER_NOT_FOUND.getCode());
    }

    /**
     * 场景四：传输层严格解析与安全防护矩阵：
     * 非空 Query String、非法数量、重复 JSON key、尾随字符、篡改签名、未授权访问等全部被安全拦截。
     */
    @Test
    void testSecurityAndStrictValidationMatrix() {
        // 1. 非空 Query String 拦截：必须返回 400，带 Cache-Control: no-store
        String validBody = "{\"buyerOrderNo\":\"SEC-01\"}";
        ResponseEntity<CommonResult<Object>> queryParamResp = postSignedRaw(
                QUERY_PATH + "?tamper=1", validBody.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "nonce-sec-1-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(queryParamResp.getBody().getCode()).isEqualTo(400);
        assertThat(queryParamResp.getBody().getMsg()).isEqualTo("请求参数不正确");
        assertThat(queryParamResp.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");

        // 2. 数量不为 1 拦截：浮点数、字符串、大于 1
        String[] invalidQuantityBodies = {
                """
                {"buyerOrderNo":"SEC-02","buyerSkuCode":"%s","quantity":2,"target":{"account":"a"}}
                """.formatted(BUYER_SKU_VOUCHER),
                """
                {"buyerOrderNo":"SEC-02","buyerSkuCode":"%s","quantity":1.0,"target":{"account":"a"}}
                """.formatted(BUYER_SKU_VOUCHER),
                """
                {"buyerOrderNo":"SEC-02","buyerSkuCode":"%s","quantity":"1","target":{"account":"a"}}
                """.formatted(BUYER_SKU_VOUCHER)
        };
        for (String body : invalidQuantityBodies) {
            ResponseEntity<CommonResult<Object>> resp = postSignedRaw(
                    ORDERS_PATH, body.getBytes(StandardCharsets.UTF_8),
                    credentialsA(), System.currentTimeMillis(), "nonce-sec-q-" + UNIQUE_SEQ.incrementAndGet());
            assertThat(resp.getBody().getCode()).isEqualTo(400);
            assertThat(resp.getBody().getMsg()).isEqualTo("请求参数不正确");
        }

        // 3. 重复 JSON 键拦截
        String duplicateKeyBody = """
                {"buyerOrderNo":"SEC-03","buyerOrderNo":"SEC-03-DUP","buyerSkuCode":"%s","quantity":1,"target":{"account":"a"}}
                """.formatted(BUYER_SKU_VOUCHER);
        ResponseEntity<CommonResult<Object>> dupResp = postSignedRaw(
                ORDERS_PATH, duplicateKeyBody.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "nonce-sec-dup-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(dupResp.getBody().getCode()).isEqualTo(400);

        // 4. 尾随非法字符拦截
        String trailingBody = """
                {"buyerOrderNo":"SEC-04","buyerSkuCode":"%s","quantity":1,"target":{"account":"a"}} trailing-junk
                """.formatted(BUYER_SKU_VOUCHER);
        ResponseEntity<CommonResult<Object>> trailResp = postSignedRaw(
                ORDERS_PATH, trailingBody.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "nonce-sec-tr-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(trailResp.getBody().getCode()).isEqualTo(400);

        // 5. 篡改 body 签名拦截：修改 body 发送原签名，必须被拒绝且 nonce 不写入
        byte[] originalBody = validBody.getBytes(StandardCharsets.UTF_8);
        byte[] tamperedBody = "{\"buyerOrderNo\":\"SEC-TAMPERED\"}".getBytes(StandardCharsets.UTF_8);
        String tamperedNonce = "nonce-tampered-" + UNIQUE_SEQ.incrementAndGet();
        Map<String, String> signedHeaders = ProjectAppAuthSigner.sign(
                credentialsA(), HttpMethod.POST.name(), QUERY_PATH, originalBody,
                System.currentTimeMillis(), tamperedNonce);

        HttpHeaders httpHeaders = new HttpHeaders();
        httpHeaders.setContentType(MediaType.APPLICATION_JSON);
        signedHeaders.forEach(httpHeaders::add);

        ResponseEntity<CommonResult<Object>> tamperedResp = REST.exchange(
                baseUrl + QUERY_PATH, HttpMethod.POST,
                new HttpEntity<>(tamperedBody, httpHeaders),
                new ParameterizedTypeReference<>() {});

        assertThat(tamperedResp.getBody().getCode()).isEqualTo(BUYER_AUTH_INVALID.getCode());
        long nonceCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sc_project_auth_nonce WHERE nonce = ?", Long.class, tamperedNonce);
        assertThat(nonceCount).isZero();

        // 6. 缺少签名头拦截
        ResponseEntity<CommonResult<Object>> noAuthResp = REST.exchange(
                baseUrl + QUERY_PATH, HttpMethod.POST,
                new HttpEntity<>(originalBody, httpHeadersWithJsonOnly()),
                new ParameterizedTypeReference<>() {});
        assertThat(noAuthResp.getBody().getCode()).isEqualTo(BUYER_AUTH_INVALID.getCode());
    }

    /**
     * 场景五：直充迁移发布门禁未就绪不受理：
     * 门禁置非 READY 后 MOBILE 直充下单被安全拒绝（不泄露内部原因），回执与订单均不落库。
     */
    @Test
    void testDirectRechargeRejectedWhenMigrationGateNotReady() {
        String buyerOrderNo = "DIRECT-NOTREADY-" + UNIQUE_SEQ.incrementAndGet();
        issueQuote(PROJECT_A_CODE, buyerOrderNo, SKU_DIRECT_CODE);
        jdbc.update("UPDATE sc_recharge_frequency_migration_gate SET state = 'CLOSED' WHERE id = 1");
        try {
            String createJson = """
                    {
                        "buyerOrderNo": "%s",
                        "buyerSkuCode": "%s",
                        "quantity": 1,
                        "target": {
                            "accountType": "MOBILE",
                            "accountValue": "13900001111"
                        }
                    }
                    """.formatted(buyerOrderNo, BUYER_SKU_DIRECT);
            ResponseEntity<CommonResult<Object>> resp = postSignedRaw(
                    ORDERS_PATH, createJson.getBytes(StandardCharsets.UTF_8),
                    credentialsA(), System.currentTimeMillis(), "nonce-nr-" + UNIQUE_SEQ.incrementAndGet());
            // 门禁异常走脱敏兜底路径：统一 500 报文（HTTP 200 + 内部错误码），不暴露"迁移门禁"字样
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(resp.getHeaders().getFirst("Cache-Control")).isEqualTo("no-store");
            assertThat(resp.getBody()).isNotNull();
            assertThat(resp.getBody().getCode()).isEqualTo(500);

            // 未受理：查单返回统一不存在错误，回执与订单均未创建
            String queryJson = """
                    {"buyerOrderNo": "%s"}
                    """.formatted(buyerOrderNo);
            ResponseEntity<CommonResult<Object>> queryResp = postSignedRaw(
                    QUERY_PATH, queryJson.getBytes(StandardCharsets.UTF_8),
                    credentialsA(), System.currentTimeMillis(), "nonce-nrq-" + UNIQUE_SEQ.incrementAndGet());
            assertThat(queryResp.getBody()).isNotNull();
            assertThat(queryResp.getBody().getCode()).isEqualTo(SUPPLY_CHAIN_ORDER_NOT_FOUND.getCode());
        } finally {
            restoreMigrationGateReady();
        }
    }

    /**
     * 场景六：限购跳过仅写入订单内部备注：
     * 启用每人限购但卡券目标无可用手机号时，订单创建成功且内部备注追加一次跳过记录，
     * 跳过不向项目响应说明，也不影响下单结果。
     */
    @Test
    void testVoucherPersonalLimitSkipRecordedAsInternalRemarkOnly() {
        jdbc.update("UPDATE sc_platform_sku SET user_limit_enabled = 1 WHERE sku_code = ?", SKU_VOUCHER_CODE);
        try {
            String buyerOrderNo = "VOUCHER-LIMITSKIP-" + UNIQUE_SEQ.incrementAndGet();
            String orderNo = createVoucherOrder(buyerOrderNo);
            String remark = jdbc.queryForObject(
                    "SELECT remark FROM sc_supply_chain_order WHERE order_no = ?", String.class, orderNo);
            assertThat(remark).isEqualTo("该商品无可用手机号，本单未执行每人每周期限购");
        } finally {
            jdbc.update("UPDATE sc_platform_sku SET user_limit_enabled = 0 WHERE sku_code = ?", SKU_VOUCHER_CODE);
        }
    }

    /**
     * 场景七：鉴权矩阵：能力停用、凭证吊销、密钥轮换（GRACE过渡）与项目暂停下的操作级放行策略，
     * 全部在签名通过后的凭证链阶段以统一 BUYER_AUTH_INVALID 拒绝，不区分具体失败阶段。
     */
    @Test
    void testProjectAuthMatrix() {
        String queryJson = "{\"buyerOrderNo\":\"AUTH-MATRIX\"}";

        // 1. 已开通过的能力停用：仅保留摘要查单，不允许新订单或卡密读取。
        // 设计见 docs/superpowers/specs/2026-10-12-project-standard-product-capability-design.md#1-已确认范围。
        jdbc.update("UPDATE sc_project_capability SET status = 20 "
                + "WHERE project_id = ? AND capability_code = 'STANDARD_PRODUCT'", PROJECT_A_ID);
        try {
            for (String path : List.of(QUERY_PATH, V2_PATH + "/query")) {
                var query = postSignedRaw(path, queryJson.getBytes(StandardCharsets.UTF_8),
                        credentialsA(), System.currentTimeMillis(), "nonce-cap-" + UNIQUE_SEQ.incrementAndGet());
                assertThat(query.getBody().getCode()).isEqualTo(SUPPLY_CHAIN_ORDER_NOT_FOUND.getCode());
            }
            for (String path : List.of(ORDERS_PATH, ASSETS_PATH, V2_PATH, V2_PATH + "/assets/query")) {
                var denied = postSignedRaw(path, queryJson.getBytes(StandardCharsets.UTF_8),
                        credentialsA(), System.currentTimeMillis(), "nonce-cap-deny-" + UNIQUE_SEQ.incrementAndGet());
                assertThat(denied.getBody().getCode()).isEqualTo(BUYER_AUTH_INVALID.getCode());
            }
        } finally {
            jdbc.update("UPDATE sc_project_capability SET status = 10 "
                    + "WHERE project_id = ? AND capability_code = 'STANDARD_PRODUCT'", PROJECT_A_ID);
        }

        // 从未开通的项目不能因有应用凭证而获得历史查单权。
        jdbc.update("DELETE FROM sc_project_capability WHERE project_id = ? AND capability_code = 'STANDARD_PRODUCT'",
                PROJECT_A_ID);
        try {
            for (String path : List.of(ORDERS_PATH, QUERY_PATH, ASSETS_PATH, V2_PATH, V2_PATH + "/query", V2_PATH + "/assets/query")) {
                var denied = postSignedRaw(path, queryJson.getBytes(StandardCharsets.UTF_8),
                        credentialsA(), System.currentTimeMillis(), "nonce-never-" + UNIQUE_SEQ.incrementAndGet());
                assertThat(denied.getBody().getCode()).isEqualTo(BUYER_AUTH_INVALID.getCode());
            }
        } finally {
            jdbc.update("""
                    INSERT INTO sc_project_capability(project_id, capability_code, status, version, created_at, updated_at)
                    VALUES (?, 'STANDARD_PRODUCT', 10, 0, NOW(3), NOW(3))
                    """, PROJECT_A_ID);
        }

        // 2. 凭证吊销：v1 置 REVOKED 后验签拒绝
        jdbc.update("UPDATE sc_project_app_credential_version SET status = 'REVOKED', active_slot = NULL "
                + "WHERE id = 9540001");
        try {
            for (String path : List.of(ORDERS_PATH, QUERY_PATH, ASSETS_PATH, V2_PATH, V2_PATH + "/query", V2_PATH + "/assets/query")) {
                var denied = postSignedRaw(path, queryJson.getBytes(StandardCharsets.UTF_8),
                        credentialsA(), System.currentTimeMillis(), "nonce-rev-" + UNIQUE_SEQ.incrementAndGet());
                assertThat(denied.getBody().getCode()).isEqualTo(BUYER_AUTH_INVALID.getCode());
            }
        } finally {
            jdbc.update("UPDATE sc_project_app_credential_version SET status = 'CURRENT', active_slot = 'CURRENT' "
                    + "WHERE id = 9540001");
        }

        // 3. 密钥轮换：按 uk_sc_project_app_credential_slot 唯一键约束，旧 v1 先降为 GRACE
        //    腾出 CURRENT 位后再插入 v2；GRACE 过渡期 v1 仍可用，吊销 v1 后仅 v2 可用
        jdbc.update("UPDATE sc_project_app_credential_version SET status = 'GRACE', active_slot = 'GRACE' "
                + "WHERE id = 9540001");
        insertCredential(9540003L, 9530001L, APP_A, 2, APP_KEY_V2);
        try {
            // v2（新密钥）验签通过
            ResponseEntity<CommonResult<Map<String, Object>>> v2Resp = postSigned(
                    QUERY_PATH, queryJson.getBytes(StandardCharsets.UTF_8),
                    new ProjectAppAuthCredentials(APP_A, APP_KEY_V2, 2, null, null),
                    System.currentTimeMillis(), "nonce-v2-" + UNIQUE_SEQ.incrementAndGet());
            assertThat(v2Resp.getBody().getCode()).isEqualTo(SUPPLY_CHAIN_ORDER_NOT_FOUND.getCode());
            // v1（GRACE 过渡）验签仍通过
            ResponseEntity<CommonResult<Map<String, Object>>> v1Resp = postSigned(
                    QUERY_PATH, queryJson.getBytes(StandardCharsets.UTF_8),
                    credentialsA(), System.currentTimeMillis(), "nonce-v1g-" + UNIQUE_SEQ.incrementAndGet());
            assertThat(v1Resp.getBody().getCode()).isEqualTo(SUPPLY_CHAIN_ORDER_NOT_FOUND.getCode());
            // v1 吊销后仅 v2 可用
            jdbc.update("UPDATE sc_project_app_credential_version SET status = 'REVOKED', active_slot = NULL "
                    + "WHERE id = 9540001");
            assertQueryRejected(queryJson, "nonce-v1r-" + UNIQUE_SEQ.incrementAndGet());
        } finally {
            // 先删除 v2 腾出 CURRENT 位（uk_sc_project_app_credential_slot），再恢复 v1，保证后续测试用例凭证链可用
            jdbc.update("DELETE FROM sc_project_app_credential_version WHERE id = 9540003");
            jdbc.update("UPDATE sc_project_app_credential_version SET status = 'CURRENT', active_slot = 'CURRENT' "
                    + "WHERE id = 9540001");
        }

        // 4. 项目暂停：查询类操作按 ACTIVE_OR_SUSPENDED 策略放行，下单与资产查询仍拒绝
        jdbc.update("UPDATE sc_buyer_project SET status = 20 WHERE id = ?", PROJECT_A_ID);
        try {
            for (String path : List.of(V2_PATH, V2_PATH + "/query", V2_PATH + "/assets/query")) {
                var result = postSignedRaw(path, queryJson.getBytes(StandardCharsets.UTF_8), credentialsA(),
                        System.currentTimeMillis(), "nonce-v2-susp-" + UNIQUE_SEQ.incrementAndGet());
                assertThat(result.getBody().getCode()).isEqualTo(path.endsWith("/orders/query")
                        ? SUPPLY_CHAIN_ORDER_NOT_FOUND.getCode() : BUYER_AUTH_INVALID.getCode());
            }
            ResponseEntity<CommonResult<Map<String, Object>>> queryResp = postSigned(
                    QUERY_PATH, queryJson.getBytes(StandardCharsets.UTF_8),
                    credentialsA(), System.currentTimeMillis(), "nonce-susp-q-" + UNIQUE_SEQ.incrementAndGet());
            assertThat(queryResp.getBody().getCode()).isEqualTo(SUPPLY_CHAIN_ORDER_NOT_FOUND.getCode());
            // 下单（ACTIVE_ONLY）拒绝
            String createJson = """
                    {
                        "buyerOrderNo": "AUTH-SUSPEND-CREATE",
                        "buyerSkuCode": "%s",
                        "quantity": 1,
                        "target": {"deliveryMode": "BUYER_ASSET_QUERY"}
                    }
                    """.formatted(BUYER_SKU_VOUCHER);
            ResponseEntity<CommonResult<Object>> createResp = postSignedRaw(
                    ORDERS_PATH, createJson.getBytes(StandardCharsets.UTF_8),
                    credentialsA(), System.currentTimeMillis(), "nonce-susp-c-" + UNIQUE_SEQ.incrementAndGet());
            assertThat(createResp.getBody().getCode()).isEqualTo(BUYER_AUTH_INVALID.getCode());
            // 资产查询（ACTIVE_ONLY）拒绝
            ResponseEntity<CommonResult<Object>> assetResp = postSignedRaw(
                    ASSETS_PATH, queryJson.getBytes(StandardCharsets.UTF_8),
                    credentialsA(), System.currentTimeMillis(), "nonce-susp-a-" + UNIQUE_SEQ.incrementAndGet());
            assertThat(assetResp.getBody().getCode()).isEqualTo(BUYER_AUTH_INVALID.getCode());
        } finally {
            jdbc.update("UPDATE sc_buyer_project SET status = 10 WHERE id = ?", PROJECT_A_ID);
        }
    }

    /**
     * 场景八：资产异常矩阵：等待/人工处理返回提示不泄露资产；终态与未受理返回明确业务错误；
     * 缺资产、解密失败与载荷解析失败按脱敏内部错误安全拒绝，且均落独立审计（审计写入故障
     * 分支依赖存储层故障注入，无法在真实链路中直接模拟，由审计服务单测覆盖）。
     */
    @Test
    void testProjectAssetQueryFailureMatrix() {
        // 1. 等待提示：卡券订单创建后未履约，资产查询返回 code 0 + 等待提示 + 空资产
        String waitingBuyerOrderNo = "ASSET-WAIT-" + UNIQUE_SEQ.incrementAndGet();
        createVoucherOrder(waitingBuyerOrderNo);
        String waitingJson = "{\"buyerOrderNo\":\"" + waitingBuyerOrderNo + "\"}";
        long auditBefore = countAudit();
        ResponseEntity<CommonResult<Map<String, Object>>> waitingResp = postSigned(
                ASSETS_PATH, waitingJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "nonce-aw-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(waitingResp.getBody().getCode()).isZero();
        assertThat(waitingResp.getBody().getData().get("hint")).isEqualTo("请等待，稍后重新获卡");
        assertThat((List<?>) waitingResp.getBody().getData().get("assets")).isEmpty();
        assertThat(countAudit()).isEqualTo(auditBefore + 1);

        // 2. 人工处理提示：订单与履约请求置 MANUAL
        mutateOrderState(waitingBuyerOrderNo, 90, 90);
        ResponseEntity<CommonResult<Map<String, Object>>> manualResp = postSigned(
                ASSETS_PATH, waitingJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "nonce-am-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(manualResp.getBody().getCode()).isZero();
        assertThat(manualResp.getBody().getData().get("hint"))
                .isEqualTo("订单正在人工处理中，请通过查单接口查看进度");

        // 3. 终态订单拒绝：FAILED 订单返回 ASSET_QUERY_ORDER_TERMINATED
        String terminatedBuyerOrderNo = "ASSET-TERM-" + UNIQUE_SEQ.incrementAndGet();
        createVoucherOrder(terminatedBuyerOrderNo);
        String terminatedJson = "{\"buyerOrderNo\":\"" + terminatedBuyerOrderNo + "\"}";
        mutateOrderState(terminatedBuyerOrderNo, 40, 50);
        ResponseEntity<CommonResult<Object>> terminatedResp = postSignedRaw(
                ASSETS_PATH, terminatedJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "nonce-at-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(terminatedResp.getBody().getCode()).isEqualTo(ASSET_QUERY_ORDER_TERMINATED.getCode());

        // 4. 未受理订单拒绝：路由不可用导致受理拒绝（回执 REJECTED_RETRYABLE 且无订单），
        //    资产查询返回 ASSET_QUERY_ORDER_NOT_ACCEPTED
        String rejectedOrderNo = "ASSET-REJ-" + UNIQUE_SEQ.incrementAndGet();
        issueQuote(PROJECT_A_CODE, rejectedOrderNo, SKU_VOUCHER_CODE);
        jdbc.update("UPDATE sc_supplier_routing_policy SET status = 20, active_flag = NULL "
                + "WHERE policy_code = ?", RoutingPolicyPresetFixture.PRESET_POLICY_CODE);
        String rejectedCreateJson = """
                {
                    "buyerOrderNo": "%s",
                    "buyerSkuCode": "%s",
                    "quantity": 1,
                    "target": {"deliveryMode": "BUYER_ASSET_QUERY"}
                }
                """.formatted(rejectedOrderNo, BUYER_SKU_VOUCHER);
        try {
            ResponseEntity<CommonResult<Map<String, Object>>> rejectedCreate = postSigned(
                    ORDERS_PATH, rejectedCreateJson.getBytes(StandardCharsets.UTF_8),
                    credentialsA(), System.currentTimeMillis(), "nonce-ar-c-" + UNIQUE_SEQ.incrementAndGet());
            assertThat(rejectedCreate.getBody().getCode()).isZero();
            assertThat(rejectedCreate.getBody().getData().get("orderNo")).isNull();
            assertThat(rejectedCreate.getBody().getData().get("rejectionCode")).isEqualTo("NO_ROUTABLE_SUPPLIER");
            String rejectedJson = "{\"buyerOrderNo\":\"" + rejectedOrderNo + "\"}";
            ResponseEntity<CommonResult<Object>> rejectedAsset = postSignedRaw(
                    ASSETS_PATH, rejectedJson.getBytes(StandardCharsets.UTF_8),
                    credentialsA(), System.currentTimeMillis(), "nonce-ar-a-" + UNIQUE_SEQ.incrementAndGet());
            assertThat(rejectedAsset.getBody().getCode()).isEqualTo(ASSET_QUERY_ORDER_NOT_ACCEPTED.getCode());
        } finally {
            jdbc.update("UPDATE sc_supplier_routing_policy SET status = 10, active_flag = 1 "
                    + "WHERE policy_code = ?", RoutingPolicyPresetFixture.PRESET_POLICY_CODE);
        }

        // 5. 成功订单缺资产：SUCCEEDED 但无任何资产行，按参考不一致安全拒绝（脱敏500）
        String missingBuyerOrderNo = "ASSET-MISS-" + UNIQUE_SEQ.incrementAndGet();
        createVoucherOrder(missingBuyerOrderNo);
        String missingJson = "{\"buyerOrderNo\":\"" + missingBuyerOrderNo + "\"}";
        mutateOrderState(missingBuyerOrderNo, 30, 40);
        auditBefore = countAudit();
        CommonResult<Object> missingResp = postSignedCapturingFailure(
                ASSETS_PATH, missingJson, "nonce-amiss-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(missingResp.getCode()).isEqualTo(500);
        assertThat(countAudit()).isEqualTo(auditBefore + 1);

        // 6. 解密失败：资产密文以错误 AAD 写入，GCM 校验失败，明文不落响应（脱敏500）
        String decryptBuyerOrderNo = "ASSET-DEC-" + UNIQUE_SEQ.incrementAndGet();
        createVoucherOrder(decryptBuyerOrderNo);
        String decryptJson = "{\"buyerOrderNo\":\"" + decryptBuyerOrderNo + "\"}";
        insertCorruptedAsset(decryptBuyerOrderNo, "wrong-aad");
        auditBefore = countAudit();
        CommonResult<Object> decryptResp = postSignedCapturingFailure(
                ASSETS_PATH, decryptJson, "nonce-adec-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(decryptResp.getCode()).isEqualTo(500);
        // 解密失败先落 ASSET_DECRYPT 失败事件、再落外层 ASSET_QUERY 失败事件，共 2 条审计
        assertThat(countAudit()).isEqualTo(auditBefore + 2);

        // 7. 载荷解析失败：密文可解密但载荷非对象，按 PAYLOAD_FAILED 安全拒绝（脱敏500）
        String parseBuyerOrderNo = "ASSET-PARSE-" + UNIQUE_SEQ.incrementAndGet();
        createVoucherOrder(parseBuyerOrderNo);
        String parseJson = "{\"buyerOrderNo\":\"" + parseBuyerOrderNo + "\"}";
        insertCorruptedAsset(parseBuyerOrderNo, "not-json-object");
        auditBefore = countAudit();
        CommonResult<Object> parseResp = postSignedCapturingFailure(
                ASSETS_PATH, parseJson, "nonce-ap-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(parseResp.getCode()).isEqualTo(500);
        assertThat(countAudit()).isEqualTo(auditBefore + 2);
    }

    /** 查单被 BUYER_AUTH_INVALID 拒绝的断言（能力/凭证/项目状态阶段统一错误）。 */
    private static void assertQueryRejected(String queryJson, String nonce) {
        ResponseEntity<CommonResult<Object>> resp = postSignedRaw(
                QUERY_PATH, queryJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), nonce);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().getCode()).isEqualTo(BUYER_AUTH_INVALID.getCode());
    }

    /** 签发报价并完成卡券签名下单，返回平台订单号。 */
    private static String createVoucherOrder(String buyerOrderNo) {
        issueQuote(PROJECT_A_CODE, buyerOrderNo, SKU_VOUCHER_CODE);
        String createJson = """
                {
                    "buyerOrderNo": "%s",
                    "buyerSkuCode": "%s",
                    "quantity": 1,
                    "target": {"deliveryMode": "BUYER_ASSET_QUERY"}
                }
                """.formatted(buyerOrderNo, BUYER_SKU_VOUCHER);
        ResponseEntity<CommonResult<Map<String, Object>>> resp = postSigned(
                ORDERS_PATH, createJson.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), "nonce-cvo-" + UNIQUE_SEQ.incrementAndGet());
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().getCode()).isZero();
        return (String) resp.getBody().getData().get("orderNo");
    }

    /** 将订单与履约请求置为指定状态（P3 矩阵构造等待/人工/终态/缺资产场景）；入参为买家订单号。 */
    private static void mutateOrderState(String buyerOrderNo, int orderStatus, int requestStatus) {
        String orderNo = jdbc.queryForObject(
                "SELECT order_no FROM sc_supply_chain_order WHERE buyer_order_no = ?", String.class, buyerOrderNo);
        jdbc.update("UPDATE sc_supply_chain_order SET order_status = ?, updated_at = UTC_TIMESTAMP(3) "
                + "WHERE order_no = ?", orderStatus, orderNo);
        jdbc.update("""
                UPDATE sc_fulfillment_request r
                JOIN sc_supply_chain_order o ON r.order_id = o.id
                SET r.status = ?, r.updated_at = UTC_TIMESTAMP(3)
                WHERE o.order_no = ?
                """, requestStatus, orderNo);
    }

    /** 向指定卡券订单写入一条损坏资产：AAD 错误（解密失败）或明文非法（载荷解析失败）；入参为买家订单号。 */
    private static void insertCorruptedAsset(String buyerOrderNo, String corruptionMode) {
        String orderNo = jdbc.queryForObject(
                "SELECT order_no FROM sc_supply_chain_order WHERE buyer_order_no = ?", String.class, buyerOrderNo);
        Long orderId = jdbc.queryForObject(
                "SELECT id FROM sc_supply_chain_order WHERE order_no = ?", Long.class, orderNo);
        Long requestId = jdbc.queryForObject(
                "SELECT id FROM sc_fulfillment_request WHERE order_id = ?", Long.class, orderId);
        Long bOrderId = jdbc.queryForObject(
                "SELECT id FROM sc_b_order WHERE fulfillment_request_id = ?", Long.class, requestId);
        Long operationId = jdbc.queryForObject(
                "SELECT id FROM sc_fulfillment_operation WHERE b_order_id = ? ORDER BY sequence_no DESC LIMIT 1",
                Long.class, bOrderId);
        Long supplierId = jdbc.queryForObject(
                "SELECT supplier_id FROM sc_b_order WHERE id = ?", Long.class, bOrderId);
        byte[] plaintext = "not-json-object".equals(corruptionMode)
                ? "[\"not-an-object\"]".getBytes(StandardCharsets.UTF_8)
                : "{\"cardCode\":\"CARD_X\",\"cardSecret\":\"SECRET_X\"}".getBytes(StandardCharsets.UTF_8);
        byte[] aad = "not-json-object".equals(corruptionMode)
                ? (bOrderId + "|1|CARD_CODE_SECRET").getBytes(StandardCharsets.UTF_8)
                : "wrong|aad".getBytes(StandardCharsets.UTF_8);
        EnvelopeCryptoPort.EncryptedPayload encrypted = envelopeCrypto.encrypt(plaintext, aad);
        Long assetId = UNIQUE_SEQ.incrementAndGet();
        // 指纹必须由 assetId 派生出全局唯一值：sc_fulfillment_asset 上存在
        // uk_sc_fulfillment_asset_fingerprint(supplier_id, fingerprint)，固定占位指纹会让同一供应商的
        // 多条损坏资产相互冲突，使「解密失败」与「载荷解析失败」两个分支无法在同一测试里都写入。
        String fingerprintHex = String.format("%064x", assetId);
        jdbc.update("""
                INSERT INTO sc_fulfillment_asset(id, asset_no, fulfillment_request_id, b_order_id,
                    operation_id, supplier_id, buyer_id, sequence_no, unit_quantity,
                    asset_type, encrypted_payload, masked_value, fingerprint, key_version,
                    lifecycle_status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 1, 1, 'CARD_CODE_SECRET', ?, 'CAR***',
                    UNHEX(?), ?, 10, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, assetId, "FA-" + assetId, requestId, bOrderId, operationId, supplierId, BUYER_ID,
                encrypted.ciphertext(), fingerprintHex, encrypted.keyVersion());
    }

    private static long countAudit() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sc_sensitive_access_audit", Long.class);
    }

    /** 敏感路径内部错误可能以非2xx返回；捕获后解析脱敏响应体的统一错误码。 */
    private static CommonResult<Object> postSignedCapturingFailure(String path, String json, String nonce) {
        try {
            ResponseEntity<CommonResult<Object>> resp = postSignedRaw(
                    path, json.getBytes(StandardCharsets.UTF_8),
                    credentialsA(), System.currentTimeMillis(), nonce);
            return resp.getBody();
        } catch (HttpServerErrorException ex) {
            try {
                return objectMapper.readValue(ex.getResponseBodyAsString(),
                        new com.fasterxml.jackson.core.type.TypeReference<CommonResult<Object>>() {});
            } catch (JsonProcessingException parseFailure) {
                throw new IllegalStateException("无法解析脱敏错误响应体", parseFailure);
            }
        }
    }

    /** 签名查询并以 Map 形式返回 data 字段（供直充终态断言复用）。 */
    private static Map<String, Object> postSignedForBody(String path, String json, String nonce) {
        ResponseEntity<CommonResult<Map<String, Object>>> resp = postSigned(
                path, json.getBytes(StandardCharsets.UTF_8),
                credentialsA(), System.currentTimeMillis(), nonce);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().getCode()).isZero();
        return resp.getBody().getData();
    }

    /** 供应商挡板入队一个 QNM 响应报文。 */
    private static void enqueueQnmResponse(int status, String body) {
        MOCK_SUPPLIER.enqueue(new MockResponse().setResponseCode(status).setBody(body));
    }

    /** 与生产 Timer 同一入口驱动真实履约执行处理器，并校验返回的结局类。 */
    private static void driveOperationHandler(String operationNo, String expectedOutcomeClass) throws Exception {
        FulfillmentOperationExecuteHandler handler = server.getBean(FulfillmentOperationExecuteHandler.class);
        String outcome = handler.handle(
                new TimerTaskContext("TIMER-CLOSURE-IT", 9_900_001L, 1, 1L, "closure-it-worker"),
                objectMapper.readTree("{\"operationNo\":\"" + operationNo + "\"}"));
        assertThat(outcome).isEqualTo(expectedOutcomeClass);
    }

    /** 按总单号取最新履约操作号（受理事务内已创建）。 */
    private static String latestOperationNo(String orderNo) {
        return jdbc.queryForObject("""
                SELECT op.operation_no FROM sc_fulfillment_operation op
                JOIN sc_b_order b ON op.b_order_id = b.id
                JOIN sc_supply_chain_order o ON b.order_id = o.id
                WHERE o.order_no = ? ORDER BY op.sequence_no DESC LIMIT 1
                """, String.class, orderNo);
    }

    /** 恢复直充迁移发布门禁 READY（与 seedFixtures 相同的制品与密钥指纹）。 */
    private static void restoreMigrationGateReady() {
        byte[] gateFingerprint = server.getBean(RechargeFrequencyMigrationGateService.class).currentKeyFingerprint();
        jdbc.update("UPDATE sc_recharge_frequency_migration_gate SET state='READY', verified_artifact=?, "
                + "identity_key_fingerprint=?, verified_at=NOW(3) WHERE id=1",
                "a".repeat(40), gateFingerprint);
    }

    private static void issueQuote(String projectCode, String buyerOrderNo, String platformSkuCode) {
        StandardPricingQuoteReqDTO req = new StandardPricingQuoteReqDTO();
        req.setSourceSystem(SOURCE_SYSTEM);
        req.setExternalTenantId(EXTERNAL_TENANT_ID);
        req.setProjectCode(projectCode);
        req.setPlatformSkuCode(platformSkuCode);
        req.setBuyerOrderNo(buyerOrderNo);
        req.setQuantity(1L);
        quoteService.quote(req);
    }

    private static ProjectAppAuthCredentials credentialsA() {
        return new ProjectAppAuthCredentials(APP_A, APP_KEY, KEY_VERSION, null, null);
    }

    private static ProjectAppAuthCredentials credentialsB() {
        return new ProjectAppAuthCredentials(APP_B, APP_KEY, KEY_VERSION, null, null);
    }

    private static ResponseEntity<CommonResult<Map<String, Object>>> postSigned(
            String path, byte[] body, ProjectAppAuthCredentials credentials, long timestamp, String nonce) {
        Map<String, String> headers = ProjectAppAuthSigner.sign(
                credentials, HttpMethod.POST.name(), path, body, timestamp, nonce);
        HttpHeaders httpHeaders = new HttpHeaders();
        httpHeaders.setContentType(MediaType.APPLICATION_JSON);
        headers.forEach(httpHeaders::add);

        return REST.exchange(
                baseUrl + path, HttpMethod.POST,
                new HttpEntity<>(body, httpHeaders),
                new ParameterizedTypeReference<>() {});
    }

    private static ResponseEntity<CommonResult<Object>> postSignedRaw(
            String path, byte[] body, ProjectAppAuthCredentials credentials, long timestamp, String nonce) {
        // 签名 path 使用注册路径（不含 query string）
        String registeredPath = path.contains("?") ? path.substring(0, path.indexOf("?")) : path;
        Map<String, String> headers = ProjectAppAuthSigner.sign(
                credentials, HttpMethod.POST.name(), registeredPath, body, timestamp, nonce);
        HttpHeaders httpHeaders = new HttpHeaders();
        httpHeaders.setContentType(MediaType.APPLICATION_JSON);
        headers.forEach(httpHeaders::add);

        return REST.exchange(
                baseUrl + path, HttpMethod.POST,
                new HttpEntity<>(body, httpHeaders),
                new ParameterizedTypeReference<>() {});
    }

    private static HttpHeaders httpHeadersWithJsonOnly() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private static void seedFixtures() {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).withNano(0);

        // 1. 采购商与项目
        BuyerCommandService buyers = server.getBean(BuyerCommandService.class);
        String assignedBuyerCode = buyers.createBuyer(new BuyerCommandService.CreateBuyerCommand(
                null, "闭环分销商", "闭环分销商", null, null,
                SOURCE_SYSTEM, EXTERNAL_TENANT_ID, now.minusMinutes(5), 1L));
        jdbc.update("UPDATE sc_buyer_tenant_binding SET buyer_id = ? WHERE buyer_id = (SELECT id FROM sc_buyer WHERE buyer_code = ?)",
                BUYER_ID, assignedBuyerCode);
        jdbc.update("UPDATE sc_buyer SET id = ?, buyer_code = ? WHERE buyer_code = ?",
                BUYER_ID, BUYER_CODE, assignedBuyerCode);

        BuyerProjectMapper projectMapper = server.getBean(BuyerProjectMapper.class);
        insertProject(projectMapper, PROJECT_A_ID, PROJECT_A_CODE, BUYER_ID, now);
        insertProject(projectMapper, PROJECT_B_ID, PROJECT_B_CODE, BUYER_ID, now);

        // 2. 项目能力开通 (STANDARD_PRODUCT)
        jdbc.update("""
                INSERT INTO sc_project_capability(
                    id, project_id, capability_code, status, version, created_at, updated_at)
                VALUES (9520001, ?, 'STANDARD_PRODUCT', 10, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, PROJECT_A_ID);
        jdbc.update("""
                INSERT INTO sc_project_capability(
                    id, project_id, capability_code, status, version, created_at, updated_at)
                VALUES (9520002, ?, 'STANDARD_PRODUCT', 10, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, PROJECT_B_ID);

        // 3. 项目应用与凭证
        jdbc.update("""
                INSERT INTO sc_project_application(
                    id, project_id, app_id, status, version, created_at, updated_at)
                VALUES (9530001, ?, ?, 10, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, PROJECT_A_ID, APP_A);
        jdbc.update("""
                INSERT INTO sc_project_application(
                    id, project_id, app_id, status, version, created_at, updated_at)
                VALUES (9530002, ?, ?, 10, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, PROJECT_B_ID, APP_B);

        insertCredential(9540001L, 9530001L, APP_A, KEY_VERSION, APP_KEY);
        insertCredential(9540002L, 9530002L, APP_B, KEY_VERSION, APP_KEY);

        // 4. 账户充值
        BuyerAccountOpeningService accounts = server.getBean(BuyerAccountOpeningService.class);
        accounts.open(new BuyerAccountOpeningService.OpeningBalanceCommand(
                BUYER_CODE, Money.cny(10_000_000L), 1L, "evidence://closure",
                new byte[32], "标准HTTP闭环测试充值", "trace-closure", null));

        // 5. 商品、SPU、SKU、Listing
        ProductCatalogCommandService catalog = server.getBean(ProductCatalogCommandService.class);
        catalog.createBrand(new ProductCatalogCommandService.CreateBrandCommand("BRD_001", "闭环品牌", null, null, 0, 1L));
        catalog.changeBrandStatus("BRD_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createCategory(new ProductCatalogCommandService.CreateCategoryCommand("CAT_001", "闭环类目", null, 0, 1L));
        catalog.changeCategoryStatus("CAT_001", CatalogEntityStatus.ACTIVE, 1L);

        // 卡券 SPU & SKU
        catalog.createSpu(new ProductCatalogCommandService.CreateSpuCommand(
                "SPU_001", "BRD_001", "CAT_001", "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD",
                "闭环卡券SPU", null, null, "测试卡券", FulfillmentType.VOUCHER_CODE.code(), 1L));
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(
                SKU_VOUCHER_CODE, "SPU_001", "闭环卡券100", FulfillmentType.VOUCHER_CODE.code(),
                10_000L, Money.CURRENCY_CNY, 1L));
        jdbc.update("UPDATE sc_platform_sku SET status=10 WHERE sku_code=?", SKU_VOUCHER_CODE);

        String listingVoucher = catalog.createBuyerListing(new ProductCatalogCommandService.CreateBuyerListingCommand(
                BUYER_CODE, SKU_VOUCHER_CODE, BUYER_SKU_VOUCHER, 1L));
        server.getBean(BuyerListingPublicationService.class).publish(
                new BuyerListingPublicationService.PublishListingCommand(
                        listingVoucher, 0L, 9_800L, "闭环卡券100", now.minusMinutes(1), null,
                        "首次发布", 1L, "trace-v", null, null));
        setAvailability(BUYER_SKU_VOUCHER, ListingAvailability.AVAILABLE, "SUPPLY_READY");

        // 直充 SPU & SKU
        catalog.createSpu(new ProductCatalogCommandService.CreateSpuCommand(
                "SPU_002", "BRD_001", "CAT_001", "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD",
                "闭环直充SPU", null, null, "测试直充", FulfillmentType.DIRECT_RECHARGE.code(), 1L));
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(
                SKU_DIRECT_CODE, "SPU_002", "闭环直充100", FulfillmentType.DIRECT_RECHARGE.code(),
                10_000L, Money.CURRENCY_CNY, 1L));
        jdbc.update("UPDATE sc_platform_sku SET status=10 WHERE sku_code=?", SKU_DIRECT_CODE);

        String listingDirect = catalog.createBuyerListing(new ProductCatalogCommandService.CreateBuyerListingCommand(
                BUYER_CODE, SKU_DIRECT_CODE, BUYER_SKU_DIRECT, 1L));
        server.getBean(BuyerListingPublicationService.class).publish(
                new BuyerListingPublicationService.PublishListingCommand(
                        listingDirect, 0L, 9_800L, "闭环直充100", now.minusMinutes(1), null,
                        "首次发布", 1L, "trace-d", null, null));
        setAvailability(BUYER_SKU_DIRECT, ListingAvailability.AVAILABLE, "SUPPLY_READY");

        // 6. 供应商与主路由
        PlatformSkuDO voucherSku = server.getBean(PlatformSkuMapper.class).selectByCode(SKU_VOUCHER_CODE);
        PlatformSkuDO directSku = server.getBean(PlatformSkuMapper.class).selectByCode(SKU_DIRECT_CODE);
        // createSku旧精简入口只设置面值，显式设置真实Generic规则依赖的市场价测试输入。
        voucherSku.setMarketPrice(10_000L);
        directSku.setMarketPrice(10_000L);
        server.getBean(PlatformSkuMapper.class).updateById(voucherSku);
        server.getBean(PlatformSkuMapper.class).updateById(directSku);
        createSupplierOffer(voucherSku, now);
        createSupplierOffer(directSku, now);
        // 真实通用定价与两种目录身份：项目选品不能借用sc_buyer_listing主键。
        FormulaRule distribution = new FormulaRule(PriceMode.CUSTOM,
                com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.PriceBase.MARKET_PRICE, new BigDecimal("98"), FixedOperator.MULTIPLY, BigDecimal.ONE);
        FormulaRule sales = new FormulaRule(PriceMode.DIRECT_MARKET_PRICE, null, null, null, null);
        PricingConfig config = new PricingConfig(distribution, sales,
                new ServiceFeeRule(BigDecimal.ONE, FixedOperator.MULTIPLY, BigDecimal.ZERO, true, null),
                new HideRule(null, null), new TaxMetadata(false, PricingTaxRateCodes.NON_TAXABLE, "不征税"));
        server.getBean(GenericBatchPricingService.class).savePlatform(List.of(SKU_VOUCHER_CODE, SKU_DIRECT_CODE), config, 1L);
        var products = server.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.BuyerProductCommandService.class);
        products.addProducts(BUYER_CODE, List.of(
                new com.aifuli.module.supplychain.tradecore.catalog.application.BuyerProductCommandService.ProductLine(
                        SKU_VOUCHER_CODE, com.aifuli.module.supplychain.tradecore.profile.domain.L2AdjustMode.FOLLOW_TEMPLATE, null, null, null, null),
                new com.aifuli.module.supplychain.tradecore.catalog.application.BuyerProductCommandService.ProductLine(
                        SKU_DIRECT_CODE, com.aifuli.module.supplychain.tradecore.profile.domain.L2AdjustMode.FOLLOW_TEMPLATE, null, null, null, null)), 1L);
        var projects = server.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService.class);
        for (String projectCode : List.of(PROJECT_A_CODE, PROJECT_B_CODE)) {
            projects.addProducts(projectCode, List.of(
                    new com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService.ListingLine(
                            SKU_VOUCHER_CODE, com.aifuli.module.supplychain.tradecore.profile.domain.L3AdjustMode.FOLLOW_L2, null, null),
                    new com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingCommandService.ListingLine(
                            SKU_DIRECT_CODE, com.aifuli.module.supplychain.tradecore.profile.domain.L3AdjustMode.FOLLOW_L2, null, null)), 1L);
        }

        RoutingPolicyPublicationService routing = server.getBean(RoutingPolicyPublicationService.class);
        RoutingPolicyPresetFixture.publishSuccessor(jdbc, routing, List.of(
                        new RoutingPolicyPublicationService.RuleDraft(
                                "WS_TELCO", "吾盛话费路由", "FIXED", "QINAMENG",
                                "SPECIFIED", List.of(BUYER_CODE),
                                "SPECIFIED", List.of(PROJECT_A_CODE, PROJECT_B_CODE),
                                "SPECIFIED", List.of("EQUITY_PRODUCT"),
                                "SPECIFIED", List.of(),
                                "SPECIFIED", List.of(SKU_VOUCHER_CODE, SKU_DIRECT_CODE),
                                null, "STABLE", "PRICE", "COMPOSITE",
                                10, (short) 10, false, List.of())),
                jdbc.queryForObject("SELECT NOW(3)", LocalDateTime.class));

        // 7. 直充限频门禁置 READY
        byte[] gateFingerprint = server.getBean(RechargeFrequencyMigrationGateService.class).currentKeyFingerprint();
        jdbc.update("UPDATE sc_recharge_frequency_migration_gate SET state='READY', verified_artifact=?, "
                + "identity_key_fingerprint=?, verified_at=NOW(3) WHERE id=1",
                "a".repeat(40), gateFingerprint);
    }

    private static void insertProject(BuyerProjectMapper mapper, Long id, String projectCode, Long buyerId, LocalDateTime now) {
        BuyerProjectDO project = BuyerProjectDO.builder()
                .id(id)
                .projectCode(projectCode)
                .projectName(projectCode)
                .buyerId(buyerId)
                .catalogMode("MANAGED")
                .status(BuyerProjectStatus.ACTIVE.getCode())
                .version(0L)
                .createdBy(1L)
                .createdAt(now)
                .updatedBy(1L)
                .updatedAt(now)
                .build();
        mapper.insert(project);
    }

    private static void insertCredential(long id, long applicationId, String appId, int keyVersion, String appKey) {
        String secretRef = LocalEnvelopeAppKeyCodec.encrypt(MASTER_KEY, appId, keyVersion, appKey);
        jdbc.update("""
                INSERT INTO sc_project_app_credential_version(
                    id, application_id, key_version, secret_ref, masked_hint, status,
                    valid_from, valid_to, active_slot, created_at)
                VALUES (?, ?, ?, ?, 'pro***key', 'CURRENT',
                    UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE, NULL, 'CURRENT', UTC_TIMESTAMP(3))
                """, id, applicationId, keyVersion, secretRef);
    }

    private static void setAvailability(String buyerSkuCode, ListingAvailability value, String reason) {
        BuyerListingMapper listingMapper = server.getBean(BuyerListingMapper.class);
        BuyerListingDO listing = listingMapper.selectByBuyerAndSkuCode(BUYER_ID, buyerSkuCode);
        BuyerListingAvailabilityMapper mapper = server.getBean(BuyerListingAvailabilityMapper.class);
        BuyerListingAvailabilityDO availability = mapper.selectByListingId(listing.getId());
        availability.setAvailability(value.getCode());
        availability.setReasonCode(reason);
        availability.setEvaluatedAt(LocalDateTime.now(ZoneOffset.UTC));
        availability.setBasisVersion(availability.getBasisVersion() + 1);
        availability.setUpdatedAt(LocalDateTime.now(ZoneOffset.UTC));
        mapper.updateById(availability);
    }

    private static void createSupplierOffer(PlatformSkuDO sku, LocalDateTime now) {
        createSupplierOffer(sku, now, "QINAMENG", 9_000L);
    }

    private static void createSupplierOffer(PlatformSkuDO sku, LocalDateTime now, String supplierCode, long supplyPrice) {
        SupplierMapper supplierMapper = server.getBean(SupplierMapper.class);
        SupplierDO supplier = supplierMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<SupplierDO>()
                .eq(SupplierDO::getSupplierCode, supplierCode));
        if (supplier == null) {
            supplier = SupplierDO.builder().supplierCode(supplierCode).supplierName(supplierCode)
                    .shortName("奇那梦").supplierType("STANDARD_SUPPLIER")
                    .status(SupplierStatus.ACTIVE.getCode()).version(0L)
                    .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
            supplierMapper.insert(supplier);

            CredentialSlotDO credential = CredentialSlotDO.builder().slotNo("CRD_" + supplierCode)
                    .providerType("ENV").secretRef("env:QNM_CREDENTIAL")
                    .maskedHint("qnm-****").activeSecretVersion("v1").status((short) 10).version(0L)
                    .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
            server.getBean(CredentialSlotMapper.class).insert(credential);

            SupplierConnectorDO connector = SupplierConnectorDO.builder().connectorNo("CON_" + supplierCode)
                    .supplierId(supplier.getId()).connectorCode("GAME_ORDER")
                    .adapterType("QNM_GAME_ORDER_V1").status((short) 10).version(0L)
                    .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
            SupplierConnectorMapper connectorMapper = server.getBean(SupplierConnectorMapper.class);
            connectorMapper.insert(connector);

            SupplierConnectorVersionDO connectorVersion = SupplierConnectorVersionDO.builder()
                    .connectorId(connector.getId()).versionNo(1).baseUrl("https://qnm.invalid")
                    .merchantAccount("fixture").credentialSlotId(credential.getId()).protocolVersion("V1")
                    .callbackPath("/callback").connectTimeoutMs(1000).readTimeoutMs(3000)
                    .rateLimit(10).concurrencyLimit(2).adapterConfigSchemaVersion(1)
                    .adapterConfigJson("{}").validationStatus((short) 10).validatedAt(now)
                    .validationExpiresAt(now.plusDays(1)).publishedAt(now).configDigest(new byte[32])
                    .status(ConnectorVersionStatus.PUBLISHED.getCode()).version(0L)
                    .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
            server.getBean(SupplierConnectorVersionMapper.class).insert(connectorVersion);
            // 共享结构有效性守卫要求主能力及执行画像所需查询/回调能力启用（生命周期设计 §3.2）。
            SupplierConnectorCapabilityMapper capabilityMapper = server.getBean(SupplierConnectorCapabilityMapper.class);
            for (String capabilityCode : List.of("ISSUE_ASSET", "CREATE_RECHARGE", "QUERY_ORDER", "RECEIVE_CALLBACK")) {
                capabilityMapper.insert(SupplierConnectorCapabilityDO.builder()
                        .connectorVersionId(connectorVersion.getId()).capabilityCode(capabilityCode)
                        .enabled((short) 1).metadataVersion(1).createdAt(now).build());
            }

            connector.setCurrentVersionId(connectorVersion.getId());
            connector.setUpdatedAt(now);
            connectorMapper.updateById(connector);
        }

        Long connectorVersionId = server.getBean(SupplierConnectorMapper.class).selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<SupplierConnectorDO>()
                        .eq(SupplierConnectorDO::getSupplierId, supplier.getId())).getCurrentVersionId();

        InventorySourceDO inventory = InventorySourceDO.builder().sourceNo("INV_" + supplierCode + "_" + sku.getSkuCode())
                .supplierId(supplier.getId()).platformSkuId(sku.getId())
                .sourceType("REMOTE_ON_DEMAND").externalSourceCode("QNM_REMOTE_" + sku.getSkuCode())
                .ownerType("SUPPLIER").status(InventorySourceStatus.ACTIVE.getCode()).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        server.getBean(InventorySourceMapper.class).insert(inventory);

        SupplierOfferDO offer = SupplierOfferDO.builder().offerNo("OFR_" + supplierCode + "_" + sku.getSkuCode())
                .offerCode(sku.getSkuCode()).supplierId(supplier.getId()).platformSkuId(sku.getId())
                .status(OfferStatus.PUBLISHED.getCode()).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        SupplierOfferMapper offerMapper = server.getBean(SupplierOfferMapper.class);
        offerMapper.insert(offer);

        SupplierOfferVersionDO version = SupplierOfferVersionDO.builder().offerId(offer.getId())
                .versionNo(1).externalSkuCode("QNM-" + sku.getSkuCode()).supplierSettlementUnitPrice(supplyPrice)
                .currency("CNY").connectorVersionId(connectorVersionId)
                .inventorySourceId(inventory.getId()).minQuantity(1L).maxQuantity(1L).quantityStep(1L)
                .primaryCapabilityCode(com.aifuli.module.supplychain.tradecore.supply.application.SupplierOfferPublicationService
                        .derivePrimaryCapability(sku.getFulfillmentType()).name()).completionMode("QUERY_OR_CALLBACK")
                .createIdempotencyMode("DEDUP_ONLY").unknownResultPolicy("QUERY_ORDER")
                .partialDeliveryMode("FORBIDDEN").resultMultiplicity("NONE")
                .fulfillmentConfigSchemaVersion(1).fulfillmentConfigJson("{}")
                .validFrom(now.minusHours(1)).publishReason("标准受理项目键联调")
                .publishedBy(1L).publishedAt(now).createdAt(now).build();
        server.getBean(SupplierOfferVersionMapper.class).insert(version);

        offer.setCurrentVersionId(version.getId());
        offer.setUpdatedAt(now);
        offerMapper.updateById(offer);
    }

    private static String[] commandLineArguments() {
        String masterKeyBase64 = Base64.getEncoder().encodeToString(MASTER_KEY);
        return new String[]{
                "--spring.profiles.active=project-http-closure-it",
                "--spring.config.import=optional:classpath:application-project-http-closure-it.yaml",
                "--server.port=0",
                "--spring.main.allow-bean-definition-overriding=true",
                "--spring.cloud.bootstrap.enabled=false",
                "--spring.cloud.nacos.discovery.enabled=false",
                "--spring.cloud.nacos.config.enabled=false",
                "--spring.cloud.nacos.config.import-check.enabled=false",
                "--spring.boot.admin.client.enabled=false",
                "--aifuli.tenant.enable=false",
                "--aifuli.supply-chain.order-no.env=test",
                "--aifuli.supply-chain.order-no.scope=http-closure",
"--aifuli.supply-chain.connector.allowed-adapter-types=QNM_GAME_ORDER_V1",
                "--spring.data.redis.repositories.enabled=false",
                "--spring.autoconfigure.exclude="
                        + "org.redisson.spring.starter.RedissonAutoConfigurationV2,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration,"
                        + "com.aifuli.framework.redis.config.AifuliRedisAutoConfiguration,"
                        + "com.aifuli.framework.redis.config.AifuliCacheAutoConfiguration",
                "--springdoc.api-docs.enabled=false",
                "--springdoc.swagger-ui.enabled=false",
                "--knife4j.enable=false",
                "--aifuli.supply-chain.openapi.enabled=false",
                "--aifuli.supply-chain.timer.enabled=false",
                "--aifuli.supply-chain.outbox.enabled=false",
                "--aifuli.supply-chain.catalog.sweep-enabled=false",
                "--tbsg.channel.rpc.enabled=false",
                "--aifuli.tracer.enable=true",
                "--aifuli.metrics.enable=false",
                "--aifuli.access-log.enable=false",
                "--aifuli.xss.enable=false",
                "--aifuli.web.admin-ui.url=http://127.0.0.1/project-http-closure-it",
                "--aifuli.supply-chain.enabled=true",
                "--aifuli.supply-chain.datasource.url=" + jdbcUrl(),
                "--aifuli.supply-chain.datasource.username=" + jdbcUsername(),
                "--aifuli.supply-chain.datasource.password=" + jdbcPassword(),
                "--aifuli.supply-chain.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
                "--aifuli.supply-chain.security.key-version=test-v1",
                "--aifuli.supply-chain.security.envelope-key-base64=" + masterKeyBase64,
                "--aifuli.supply-chain.security.fingerprint-key-base64=" + masterKeyBase64,
                "--aifuli.supply-chain.auth.enabled=true",
                "--aifuli.supply-chain.auth.master-key=" + masterKeyBase64,
                "--aifuli.supply-chain.auth.nonce-cleanup-interval=PT24H",
                "--QNM_CREDENTIAL=" + QNM_CREDENTIAL,
                "--logging.level.org.springframework.web=DEBUG",
                "--logging.level.com.aifuli=DEBUG"
        };
    }

    private static String jdbcUrl() {
        return EXTERNAL_JDBC_URL != null ? EXTERNAL_JDBC_URL : MYSQL.getJdbcUrl();
    }

    private static String jdbcUsername() {
        return EXTERNAL_JDBC_URL != null
                ? System.getProperty("supply-chain.test.jdbc-username", "root") : MYSQL.getUsername();
    }

    private static String jdbcPassword() {
        return EXTERNAL_JDBC_URL != null
                ? System.getProperty("supply-chain.test.jdbc-password", "") : MYSQL.getPassword();
    }

    @Profile("project-http-closure-it")
    @Configuration(proxyBeanMethods = false)
    static class TestOverrides {
        @Bean
        @Primary
        com.aifuli.framework.common.biz.system.permission.PermissionCommonApi adminPermissions() {
            var api = mock(com.aifuli.framework.common.biz.system.permission.PermissionCommonApi.class);
            when(api.hasAnyPermissions(anyLong(), org.mockito.ArgumentMatchers.any(String[].class)))
                    .thenAnswer(invocation -> {
                        long id = invocation.getArgument(0, Long.class);
                        String grant = id == ENTRY_USER ? "supply-chain:order:create"
                                : id == ADMIN_USER ? "supply-chain:admin" : "supply-chain:order:query";
                        return CommonResult.success(java.util.Arrays.stream((String[]) invocation.getRawArguments()[1])
                                .anyMatch(grant::equals));
                    });
            return api;
        }

        /** 明确提供真实隔离Redis，生产发号配置仍复用此Bean；不加入生产降级。 */
        @Bean
        org.redisson.api.RedissonClient orderNoRedisClient() { return orderRedisClient; }

        @Bean
        AcceptanceLockProbe acceptanceLockProbe() { return new AcceptanceLockProbe(); }
        @Bean
        @Primary
        com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter taxRateDictionaryAdapter() {
            var adapter = mock(com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter.class);
            when(adapter.requireEnabled(false, PricingTaxRateCodes.NON_TAXABLE))
                    .thenReturn(new TaxMetadata(false, PricingTaxRateCodes.NON_TAXABLE, "不征税"));
            return adapter;
        }

        @Bean
        RechargeFrequencyIdentityKeyProvider rechargeFrequencyIdentityKeyProvider() {
            byte[] key = new byte[32];
            return () -> key.clone();
        }

        /**
         * 履约执行链路的连接器元数据解析按既有集成测试模式打桩（同
         * RechargeFrequencyExecutionIntegrationTest）：capability/状态映射等发布元数据
         * 由发布流程保障，闭环测试关注凭证解析、QNM 协议外呼、状态机与加密资产落库，
         * 因此直接给出指向本地挡板的连接器配置与真实 credential_slot_id。
         */
        @Bean
        @Primary
        PublishedConnectorConfigurationResolver publishedConnectorConfigurationResolver(DataSource supplyChainDataSource) {
            var resolver = mock(PublishedConnectorConfigurationResolver.class);
            when(resolver.resolve(anyLong())).thenAnswer(invocation -> {
                Long connectorVersionId = invocation.getArgument(0, Long.class);
                Long credentialSlotId = new JdbcTemplate(supplyChainDataSource).queryForObject(
                        "SELECT credential_slot_id FROM sc_supplier_connector_version WHERE id = ?",
                        Long.class, connectorVersionId);
                String mockBaseUrl = MOCK_SUPPLIER.url("/").toString();
                return new PublishedConnectorConfigurationResolver.PublishedConnectorConfiguration(
                        "CON_QNM", connectorVersionId, 1, "QNM_GAME_ORDER_V1",
                        mockBaseUrl.endsWith("/") ? mockBaseUrl.substring(0, mockBaseUrl.length() - 1) : mockBaseUrl,
                        "fixture", credentialSlotId,
                        null, Set.of(Capability.CREATE_RECHARGE, Capability.QUERY_ORDER));
            });
            return resolver;
        }
    }
}
