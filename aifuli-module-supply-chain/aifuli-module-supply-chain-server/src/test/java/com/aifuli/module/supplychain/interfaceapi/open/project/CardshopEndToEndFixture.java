package com.aifuli.module.supplychain.interfaceapi.open.project;

import com.aifuli.module.supplychain.SupplyChainServerApplication;
import com.aifuli.module.supplychain.api.auth.ProjectAppAuthCredentials;
import com.aifuli.module.supplychain.api.auth.ProjectAppAuthSigner;
import com.aifuli.module.supplychain.api.pricing.dto.StandardPricingQuoteReqDTO;
import com.aifuli.module.supplychain.infrastructure.auth.LocalEnvelopeAppKeyCodec;
import com.aifuli.module.supplychain.infrastructure.security.*;
import com.aifuli.module.supplychain.supplieradapter.metadata.*;
import com.aifuli.module.supplychain.testsupport.RoutingPolicyPresetFixture;
import com.aifuli.module.supplychain.routing.application.RoutingPolicyPublicationService;
import com.aifuli.module.supplychain.tradecore.account.application.BuyerAccountOpeningService;
import com.aifuli.module.supplychain.tradecore.account.domain.Money;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerCommandService;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProjectDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.application.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.domain.*;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.*;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.*;
import com.aifuli.module.supplychain.tradecore.supply.application.ConnectorCredentialBindingValidator;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.redisson.api.RedissonClient;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.redisson.spring.data.connection.RedissonConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import javax.sql.DataSource;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T11独占资源fixture；沿用StandardProjectHttpClosureIntegrationTest的真实Boot HTTP/项目凭据/目录和报价方式。
 * 不接受外部数据库地址；卡管classpath必须先以JDK8编译，子进程只连接本fixture拥有的loopback MySQL。
 * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#12-必须验证的场景。
 */
final class CardshopEndToEndFixture implements AutoCloseable {
    static final String BUYER_SKU = "BUYER_SKU_VOUCHER_120";
    private static final String SKU = "SKU_001_001";
    private static final String PROJECT = "PRJ_CARDSHOP_T11";
    private static final String SOURCE = "AIFULI_MALL";
    private static final String TENANT = "t11-private";
    private static final String APP = "app-cardshop-t11";
    private static final String APP_KEY = "synthetic-project-t11-application-key";
    private static final byte[] MASTER_KEY = new byte[32];
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(20);
    private static final int CARD_SHOP_RECOVERY_ROUNDS = 2;
    private static final String PROFILE = "cardshop-end-to-end-it";
    private final MySQLContainer<?> supplyMysql = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain").withUsername("supply_chain").withPassword("supply_chain");
    private static final String OWNER_THREAD = "T-01a1dafa-2f74-77cb-9d91-c41e60650185";
    private final GenericContainer<?> cardshopMysql = new GenericContainer<>("mysql:8.4")
            .withEnv("MYSQL_ALLOW_EMPTY_PASSWORD", "yes").withExposedPorts(3306)
            .withLabel("amp.purpose", "cardshop-supply-isolated-test")
            // X Plugin和临时port=0服务也打印ready，必须等正式3306监听后才启动JDK8 JDBC。
            .waitingFor(Wait.forLogMessage(".*mysqld: ready for connections.*port: 3306 .*\\n", 1));
    private final GenericContainer<?> redisContainer = new GenericContainer<>("redis:7.4").withExposedPorts(6379);
    private final RestTemplate rest = new RestTemplate();
    final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    ConfigurableApplicationContext server;
    JdbcTemplate jdbc;
    private Process cardshop;
    private JsonNode ready;
    private HttpServer proxy;
    private ExecutorService proxyExecutor;
    private RedissonClient redisson;
    private StringRedisTemplate redis;
    private String supplierUrl;
    private String supplyUrl;
    private String buyerCode;
    private long buyerId;
    private long projectId;
    private final AtomicInteger creates = new AtomicInteger();
    private final AtomicInteger queries = new AtomicInteger();
    private final AtomicBoolean dropCreate = new AtomicBoolean();
    private volatile JsonNode supplierIdentity;

    void start(long frozenSupplierQuoteFen) throws Exception {
        if (Runtime.version().feature() != 21) throw new IllegalStateException("T11中台必须使用JDK21");
        if (System.getProperty("supply-chain.test.jdbc-url") != null) {
            throw new IllegalStateException("T11禁止连接外部或共享数据库");
        }
        var requestFactory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(HTTP_TIMEOUT);
        requestFactory.setReadTimeout(HTTP_TIMEOUT);
        rest.setRequestFactory(requestFactory);
        Path classpathFile = Path.of(required("cardshop.test.classpath-file"));
        if (!Files.isRegularFile(classpathFile)) throw new IllegalStateException("先生成卡管JDK8测试classpath文件");
        supplyMysql.start();
        cardshopMysql.withLabel("amp.thread", OWNER_THREAD).withCreateContainerCmdModifier(cmd ->
                cmd.getHostConfig().withPortBindings(new com.github.dockerjava.api.model.PortBinding(
                        com.github.dockerjava.api.model.Ports.Binding.bindIp("127.0.0.1"),
                        new com.github.dockerjava.api.model.ExposedPort(3306))));
        cardshopMysql.start();
        redisContainer.start();
        var redisConfig = new org.redisson.config.Config();
        redisConfig.useSingleServer().setAddress("redis://" + redisContainer.getHost() + ":" + redisContainer.getMappedPort(6379));
        redisson = org.redisson.Redisson.create(redisConfig);
        redis = new StringRedisTemplate(new RedissonConnectionFactory(redisson));
        launchCardshop(classpathFile);
        startProxy();
        restartSupplyChain();
        seed(frozenSupplierQuoteFen);
    }

    private void launchCardshop(Path classpathFile) throws Exception {
        Path home = Path.of(System.getProperty("cardshop.test.jdk8-home",
                "/Library/Java/JavaVirtualMachines/jdk-1.8.jdk/Contents/Home"));
        Path repository = Path.of(required("cardshop.test.repository")).toAbsolutePath();
        String classpath = repository.resolve("cardShop-admin/target/test-classes") + ":"
                + repository.resolve("cardShop-admin/target/classes") + ":" + Files.readString(classpathFile).trim();
        cardshop = new ProcessBuilder(home.resolve("bin/java").toString(),
                "-Dlogback.configurationFile=fulfillment/logback-test.xml",
                "-Dsupply.coupon.mysql.port=" + cardshopMysql.getMappedPort(3306),
                "-Dsupply.coupon.mysql.container=" + cardshopMysql.getContainerId(),
                "-Dsupply.coupon.mysql.thread=" + OWNER_THREAD, "-cp", classpath,
                "com.ruoyi.web.mc.supply.SupplyCouponHttpTestServer")
                .directory(repository.toFile()).redirectErrorStream(true).start();
        var announced = new CompletableFuture<JsonNode>();
        // stdout可能含合成JWT/卡密；只解析就绪行，不把原文转发到日志或异常。
        Thread reader = new Thread(() -> {
            var diagnostics = new StringBuilder();
            var throwableType = java.util.regex.Pattern.compile("([a-zA-Z_$][\\w$]*(?:\\.[a-zA-Z_$][\\w$]*)+(?:Exception|Error))(?::|$)");
            try (var lines = new BufferedReader(new InputStreamReader(cardshop.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = lines.readLine()) != null) {
                    if (line.startsWith("SUPPLY_COUPON_HTTP_READY ")) {
                        announced.complete(json.readTree(line.substring("SUPPLY_COUPON_HTTP_READY ".length())));
                    }
                    var match = throwableType.matcher(line);
                    if (match.find()) diagnostics.append(match.group(1)).append(';');
                }
                if (!announced.isDone()) announced.completeExceptionally(new IllegalStateException("卡管未就绪即退出；异常类型=" + diagnostics));
            } catch (Exception failure) {
                announced.completeExceptionally(new IllegalStateException("读取卡管就绪标识失败（已脱敏）"));
            }
        }, "t11-cardshop-stdout");
        reader.setDaemon(true);
        reader.start();
        ready = announced.get(90, TimeUnit.SECONDS);
        URI origin = URI.create(ready.path("baseUrl").asText());
        if (!"127.0.0.1".equals(origin.getHost()) || origin.getPort() <= 0) {
            throw new IllegalStateException("卡管测试进程必须返回动态loopback端口");
        }
    }

    /** 透明转发真实加密协议，仅在卡管已返回完整响应之后丢弃一次create响应，模拟提交后断线。 */
    private void startProxy() throws Exception {
        proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        proxyExecutor = Executors.newCachedThreadPool();
        proxy.setExecutor(proxyExecutor);
        HttpClient client = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build();
        proxy.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().toString();
                boolean create = path.equals("/cardapi/supply/v1/order/create");
                if (create) creates.incrementAndGet();
                if (path.equals("/cardapi/supply/v1/order/query")) queries.incrementAndGet();
                var request = HttpRequest.newBuilder(URI.create(ready.path("baseUrl").asText() + path))
                        .timeout(HTTP_TIMEOUT).method(exchange.getRequestMethod(), HttpRequest.BodyPublishers.ofByteArray(exchange.getRequestBody().readAllBytes()));
                exchange.getRequestHeaders().forEach((name, values) -> {
                    if (!Set.of("host", "content-length", "connection", "upgrade", "http2-settings").contains(name.toLowerCase(Locale.ROOT))) {
                        values.forEach(value -> request.header(name, value));
                    }
                });
                var response = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
                // 只保留生产响应中无资产的资金/原单投影供交叉断言，不保留或打印卡正文。
                if ((create || path.equals("/cardapi/supply/v1/order/query")) && response.statusCode() == 200) {
                    recordSupplierIdentity(response.body());
                }
                if (create && dropCreate.compareAndSet(true, false)) return;
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(response.statusCode(), response.body().length);
                exchange.getResponseBody().write(response.body());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        proxy.start();
        supplierUrl = "http://127.0.0.1:" + proxy.getAddress().getPort();
    }

    private void recordSupplierIdentity(byte[] response) {
        byte[] plaintext = null;
        try {
            JsonNode envelope = json.readTree(response);
            if (!envelope.path("data").isTextual()) return;
            var cipher = javax.crypto.Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, new javax.crypto.spec.SecretKeySpec(
                    ready.path("aesKey").asText().getBytes(StandardCharsets.US_ASCII), "AES"));
            plaintext = cipher.doFinal(Base64.getDecoder().decode(envelope.path("data").asText()));
            JsonNode order = json.readTree(plaintext).path("order");
            if (!order.isObject()) return;
            var projection = json.createObjectNode();
            for (String field : List.of("order_sn", "out_order_sn", "state", "charge_state", "payment_record_id",
                    "refund_record_id", "charged_amount_fen", "refunded_amount_fen", "version", "updated_at",
                    "delivery_closed", "delivered_quantity")) projection.set(field, order.path(field));
            supplierIdentity = projection;
        } catch (Exception failure) {
            throw new IllegalStateException("T11生产响应证据解密失败（正文已脱敏）");
        } finally { if (plaintext != null) Arrays.fill(plaintext, (byte) 0); }
    }

    void restartSupplyChain() {
        if (server != null) server.close();
        TestOverrides.fixture = this;
        server = new SpringApplicationBuilder(SupplyChainServerApplication.class, TestOverrides.class)
                .initializers(context -> context.getBeanFactory().registerSingleton("httpFixtureTypeExcludeFilter",
                        new org.springframework.boot.context.TypeExcludeFilter() {
                            @Override public boolean match(org.springframework.core.type.classreading.MetadataReader reader,
                                    org.springframework.core.type.classreading.MetadataReaderFactory factory) {
                                return reader.getResource().toString().contains("/test-classes/");
                            }
                        }))
                .run(arguments());
        supplyUrl = "http://127.0.0.1:" + ((WebServerApplicationContext) server).getWebServer().getPort();
        jdbc = new JdbcTemplate(server.getBean("supplyChainDataSource", DataSource.class));
    }

    JsonNode signed(String path, Map<String, ?> payload) {
        try {
            byte[] body = json.writeValueAsBytes(payload);
            var signed = ProjectAppAuthSigner.sign(new ProjectAppAuthCredentials(APP, APP_KEY, 1, null, null),
                    "POST", path, body, System.currentTimeMillis(), UUID.randomUUID().toString());
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            signed.forEach(headers::add);
            JsonNode response = rest.exchange(supplyUrl + path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class).getBody();
            assertThat(response).isNotNull();
            // 不把整个含卡资产响应作为断言actual。
            assertThat(response.path("code").asInt(-1)).as("项目签名HTTP统一业务码").isZero();
            return response.path("data");
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("测试请求序列化失败", failure);
        }
    }

    void quote(String buyerOrderNo) {
        var request = new StandardPricingQuoteReqDTO();
        request.setSourceSystem(SOURCE); request.setExternalTenantId(TENANT); request.setProjectCode(PROJECT);
        request.setPlatformSkuCode(SKU); request.setBuyerOrderNo(buyerOrderNo); request.setQuantity(1L);
        server.getBean(StandardPricingQuoteService.class).quote(request);
    }

    JsonNode control(String path, Map<String, ?> body) {
        return rest.postForObject(ready.path("baseUrl").asText() + path, body, JsonNode.class);
    }
    JsonNode state() { return rest.getForObject(ready.path("baseUrl").asText() + "/__test/state", JsonNode.class); }
    void recoverCardshop() {
        // 最终卡管fixture契约：两轮耗尽两条真实stock候选；退款暂停时每轮都跳过REFUND。
        for (int round = 0; round < CARD_SHOP_RECOVERY_ROUNDS; round++) control("/__test/recover", Map.of());
    }
    long scalar(String sql, Object... args) { return jdbc.queryForObject(sql, Long.class, args); }
    void dropNextCreateResponse() { dropCreate.set(true); }
    int createCalls() { return creates.get(); }
    int queryCalls() { return queries.get(); }
    JsonNode supplierIdentity() { return Objects.requireNonNull(supplierIdentity, "尚无卡管原单HTTP响应"); }

    private void seed(long frozenSupplierQuoteFen) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).withNano(0);
        buyerCode = server.getBean(BuyerCommandService.class).createBuyer(new BuyerCommandService.CreateBuyerCommand(
                null, "T11采购商", "T11采购商", null, null, SOURCE, TENANT, now.minusMinutes(5), 1L));
        buyerId = server.getBean(BuyerMapper.class).selectByBuyerCodeForUpdate(buyerCode).getId();
        var project = BuyerProjectDO.builder().projectCode(PROJECT).projectName("T11项目").buyerId(buyerId)
                .catalogMode("MANAGED").status((short) 10).version(0L).createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        server.getBean(BuyerProjectMapper.class).insert(project);
        projectId = project.getId();
        jdbc.update("INSERT INTO sc_project_capability(project_id,capability_code,status,version,created_at,updated_at) "
                + "VALUES(?,'STANDARD_PRODUCT',10,0,NOW(3),NOW(3))", projectId);
        jdbc.update("INSERT INTO sc_project_application(id,project_id,app_id,status,version,created_at,updated_at) "
                + "VALUES(9530001,?,?,10,0,NOW(3),NOW(3))", projectId, APP);
        jdbc.update("""
                INSERT INTO sc_project_app_credential_version(application_id,key_version,secret_ref,masked_hint,status,
                    valid_from,active_slot,created_at)
                VALUES(9530001,1,?,'t11***','CURRENT',DATE_SUB(NOW(3),INTERVAL 1 MINUTE),'CURRENT',NOW(3))
                """, LocalEnvelopeAppKeyCodec.encrypt(MASTER_KEY, APP, 1, APP_KEY));
        server.getBean(BuyerAccountOpeningService.class).open(new BuyerAccountOpeningService.OpeningBalanceCommand(
                buyerCode, Money.cny(10_000_000L), 1L, "evidence://t11", new byte[32], "T11独占测试充值", "t11", null));

        var catalog = server.getBean(ProductCatalogCommandService.class);
        catalog.createBrand(new ProductCatalogCommandService.CreateBrandCommand("BRD_001", "T11品牌", null, null, 0, 1L));
        catalog.changeBrandStatus("BRD_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createCategory(new ProductCatalogCommandService.CreateCategoryCommand("CAT_001", "T11类目", null, 0, 1L));
        catalog.changeCategoryStatus("CAT_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createSpu(new ProductCatalogCommandService.CreateSpuCommand("SPU_001", "BRD_001", "CAT_001", "EQUITY",
                "EQUITY_PRODUCT", "VIRTUAL_CARD", "T11卡券", null, null, "T11", FulfillmentType.VOUCHER_CODE.code(), 1L));
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(SKU, "SPU_001", "T11卡券120",
                FulfillmentType.VOUCHER_CODE.code(), 12_000L, Money.CURRENCY_CNY, 1L));
        jdbc.update("UPDATE sc_platform_sku SET status=10,market_price=12000 WHERE sku_code=?", SKU);
        String listingNo = catalog.createBuyerListing(new ProductCatalogCommandService.CreateBuyerListingCommand(buyerCode, SKU, BUYER_SKU, 1L));
        server.getBean(BuyerListingPublicationService.class).publish(new BuyerListingPublicationService.PublishListingCommand(
                listingNo, 0L, 12_000L, "T11卡券120", now.minusMinutes(1), null, "T11首次发布", 1L, "t11", null, null));
        var listing = server.getBean(BuyerListingMapper.class).selectByBuyerAndSkuCode(buyerId, BUYER_SKU);
        var availabilityMapper = server.getBean(BuyerListingAvailabilityMapper.class);
        var availability = availabilityMapper.selectByListingId(listing.getId());
        availability.setAvailability(ListingAvailability.AVAILABLE.getCode()); availability.setReasonCode("SUPPLY_READY");
        availability.setEvaluatedAt(now); availability.setBasisVersion(availability.getBasisVersion() + 1); availability.setUpdatedAt(now);
        availabilityMapper.updateById(availability);

        seedSupplier(server.getBean(PlatformSkuMapper.class).selectByCode(SKU), now, frozenSupplierQuoteFen);
        FormulaRule direct = new FormulaRule(PriceMode.DIRECT_MARKET_PRICE, null, null, null, null);
        PricingConfig prices = new PricingConfig(direct, direct,
                new ServiceFeeRule(BigDecimal.ONE, FixedOperator.MULTIPLY, BigDecimal.ZERO, true, null),
                new HideRule(null, null), new TaxMetadata(false, PricingTaxRateCodes.NON_TAXABLE, "不征税"));
        server.getBean(GenericBatchPricingService.class).savePlatform(List.of(SKU), prices, 1L);
        server.getBean(BuyerProductCommandService.class).addProducts(buyerCode, List.of(new BuyerProductCommandService.ProductLine(
                SKU, com.aifuli.module.supplychain.tradecore.profile.domain.L2AdjustMode.FOLLOW_TEMPLATE, null, null, null, null)), 1L);
        server.getBean(ProjectListingCommandService.class).addProducts(PROJECT, List.of(new ProjectListingCommandService.ListingLine(
                SKU, com.aifuli.module.supplychain.tradecore.profile.domain.L3AdjustMode.FOLLOW_L2, null, null)), 1L);
        RoutingPolicyPresetFixture.publishSuccessor(jdbc, server.getBean(RoutingPolicyPublicationService.class), List.of(
                new RoutingPolicyPublicationService.RuleDraft("CARDSHOP_T11", "T11卡管", "FIXED", "CARDSHOP_T11",
                        "SPECIFIED", List.of(buyerCode), "SPECIFIED", List.of(PROJECT), "SPECIFIED", List.of("EQUITY_PRODUCT"),
                        "SPECIFIED", List.of(), "SPECIFIED", List.of(SKU), null, "STABLE", "PRICE", "COMPOSITE", 10, (short) 10, false, List.of())),
                jdbc.queryForObject("SELECT NOW(3)", LocalDateTime.class));
    }

    private void seedSupplier(PlatformSkuDO sku, LocalDateTime now, long frozenSupplierQuoteFen) {
        var supplier = SupplierDO.builder().supplierCode("CARDSHOP_T11").supplierName("T11卡管").shortName("T11")
                .supplierType("STANDARD_SUPPLIER").status((short) 10).version(0L).createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        server.getBean(SupplierMapper.class).insert(supplier);
        var credentials = CredentialSetDO.builder().supplierId(supplier.getId()).setCode("T11_KEYS")
                .status((short) 10).createdAt(now).updatedAt(now).build();
        server.getBean(CredentialSetMapper.class).insert(credentials);
        for (var material : Map.of("appSecret", "synthetic-app-secret", "aesKey", ready.path("aesKey").asText()).entrySet()) {
            var encrypted = server.getBean(EnvelopeCryptoPort.class).encrypt(material.getValue().getBytes(StandardCharsets.UTF_8),
                    EnvelopeCredentialItemResolver.aad(credentials.getId(), material.getKey()));
            server.getBean(CredentialItemMapper.class).insert(CredentialItemDO.builder().credentialSetId(credentials.getId())
                    .itemKey(material.getKey()).providerType("ENVELOPE").secretRef("envelope:" + encrypted.keyVersion() + ":"
                            + Base64.getEncoder().encodeToString(encrypted.ciphertext()))
                    .maskedHint("t11***").activeSecretVersion(1).status((short) 10).createdAt(now).updatedAt(now).build());
        }
        var binding = server.getBean(ConnectorCredentialBindingValidator.class).bindDraft(new CardshopOrderV1Metadata(), supplier.getId(), null, "T11_KEYS");
        var connector = SupplierConnectorDO.builder().connectorNo("CON_CARDSHOP_T11").supplierId(supplier.getId()).connectorCode("ORDER")
                .adapterType(CardshopOrderV1Metadata.TYPE).status((short) 10).version(0L).createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        server.getBean(SupplierConnectorMapper.class).insert(connector);
        var version = SupplierConnectorVersionDO.builder().connectorId(connector.getId()).versionNo(1).baseUrl(supplierUrl)
                .merchantAccount(ready.path("appId").asText()).credentialSetId(credentials.getId()).credentialItemSnapshot(binding.itemSnapshot())
                .protocolVersion("1").connectTimeoutMs(1000).readTimeoutMs(5000).rateLimit(10).concurrencyLimit(2)
                .adapterConfigSchemaVersion(1).adapterConfigJson("{}").extraConfig("{}").validationStatus((short) 10)
                .validatedAt(now).validationExpiresAt(now.plusDays(1)).publishedAt(now).configDigest(new byte[32])
                .status((short) 20).version(0L).createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        // PUBLISHED枚举，避免测试fixture依赖发布状态的隐式数字含义。
        version.setStatus(com.aifuli.module.supplychain.tradecore.supply.domain.ConnectorVersionStatus.PUBLISHED.getCode());
        server.getBean(SupplierConnectorVersionMapper.class).insert(version);
        for (String capability : List.of("ISSUE_ASSET", "QUERY_ORDER")) server.getBean(SupplierConnectorCapabilityMapper.class)
                .insert(SupplierConnectorCapabilityDO.builder().connectorVersionId(version.getId()).capabilityCode(capability)
                        .enabled((short) 1).metadataVersion(1).createdAt(now).build());
        connector.setCurrentVersionId(version.getId()); server.getBean(SupplierConnectorMapper.class).updateById(connector);
        var inventory = InventorySourceDO.builder().sourceNo("INV_CARDSHOP_T11").supplierId(supplier.getId()).platformSkuId(sku.getId())
                .sourceType("REMOTE_ON_DEMAND").externalSourceCode("STOCK").ownerType("SUPPLIER").status((short) 10).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        server.getBean(InventorySourceMapper.class).insert(inventory);
        var offer = SupplierOfferDO.builder().offerNo("OFR_CARDSHOP_T11").offerCode(SKU).supplierId(supplier.getId()).platformSkuId(sku.getId())
                .status((short) 20).version(0L).createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        offer.setStatus(com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus.PUBLISHED.getCode());
        server.getBean(SupplierOfferMapper.class).insert(offer);
        var offerVersion = SupplierOfferVersionDO.builder().offerId(offer.getId()).versionNo(1).externalSkuCode(ready.path("productId").asText())
                .supplierSettlementUnitPrice(frozenSupplierQuoteFen).currency("CNY").connectorVersionId(version.getId()).inventorySourceId(inventory.getId())
                .minQuantity(1L).maxQuantity(1L).quantityStep(1L).primaryCapabilityCode("ISSUE_ASSET").completionMode("QUERY")
                .createIdempotencyMode("DEDUP_ONLY").unknownResultPolicy("QUERY_ORDER").partialDeliveryMode("FORBIDDEN").resultMultiplicity("SINGLE")
                .fulfillmentConfigSchemaVersion(1).fulfillmentConfigJson("{}").validFrom(now.minusHours(1)).publishReason("T11独占HTTP联调")
                .publishedBy(1L).publishedAt(now).createdAt(now).build();
        server.getBean(SupplierOfferVersionMapper.class).insert(offerVersion);
        offer.setCurrentVersionId(offerVersion.getId()); server.getBean(SupplierOfferMapper.class).updateById(offer);
    }

    private String[] arguments() {
        String key = Base64.getEncoder().encodeToString(MASTER_KEY);
        return new String[]{"--spring.profiles.active=" + PROFILE, "--spring.config.import=optional:classpath:application-" + PROFILE + ".yaml",
                "--server.port=0", "--spring.main.allow-bean-definition-overriding=true", "--spring.cloud.bootstrap.enabled=false",
                "--spring.cloud.nacos.discovery.enabled=false", "--spring.cloud.nacos.config.enabled=false", "--spring.cloud.nacos.config.import-check.enabled=false",
                "--spring.boot.admin.client.enabled=false", "--aifuli.tenant.enable=false", "--aifuli.supply-chain.order-no.env=test",
                "--aifuli.supply-chain.order-no.scope=cardshop-t11", "--aifuli.supply-chain.connector.allowed-adapter-types=CARDSHOP_ORDER_V1",
                "--spring.data.redis.repositories.enabled=false", "--spring.autoconfigure.exclude=org.redisson.spring.starter.RedissonAutoConfigurationV2,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration,"
                        + "com.aifuli.framework.redis.config.AifuliRedisAutoConfiguration,com.aifuli.framework.redis.config.AifuliCacheAutoConfiguration",
                "--springdoc.api-docs.enabled=false", "--springdoc.swagger-ui.enabled=false", "--knife4j.enable=false", "--aifuli.supply-chain.openapi.enabled=false",
                "--aifuli.supply-chain.timer.enabled=false", "--aifuli.supply-chain.outbox.enabled=false", "--aifuli.supply-chain.catalog.sweep-enabled=false",
                "--tbsg.channel.rpc.enabled=false", "--aifuli.metrics.enable=false", "--aifuli.access-log.enable=false", "--aifuli.xss.enable=false",
                "--aifuli.web.admin-ui.url=http://127.0.0.1/t11", "--aifuli.supply-chain.enabled=true", "--aifuli.supply-chain.cardshop-fulfillment.enabled=true",
                "--aifuli.supply-chain.datasource.url=" + supplyMysql.getJdbcUrl(), "--aifuli.supply-chain.datasource.username=" + supplyMysql.getUsername(),
                "--aifuli.supply-chain.datasource.password=" + supplyMysql.getPassword(), "--aifuli.supply-chain.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
                "--aifuli.supply-chain.security.key-version=test-v1", "--aifuli.supply-chain.security.envelope-key-base64=" + key,
                "--aifuli.supply-chain.security.fingerprint-key-base64=" + key, "--aifuli.supply-chain.auth.enabled=true", "--aifuli.supply-chain.auth.master-key=" + key,
                "--aifuli.supply-chain.auth.nonce-cleanup-interval=PT24H", "--logging.level.com.aifuli=INFO", "--logging.level.org.springframework.web=INFO",
                "--logging.level.org.mybatis=WARN", "--logging.level.com.baomidou=WARN"};
    }

    private static String required(String name) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("缺少独占测试配置: " + name);
        return value;
    }

    @Override public void close() throws Exception {
        try {
            if (server != null) server.close();
        } finally {
            try {
                if (cardshop != null && cardshop.isAlive()) {
                    try { if (ready != null) control("/__test/stop", Map.of()); }
                    finally {
                        if (!cardshop.waitFor(15, TimeUnit.SECONDS)) {
                            cardshop.destroy();
                            if (!cardshop.waitFor(15, TimeUnit.SECONDS)) { cardshop.destroyForcibly(); cardshop.waitFor(); }
                        }
                    }
                }
            } finally {
                if (proxy != null) proxy.stop(0);
                if (proxyExecutor != null) proxyExecutor.shutdownNow();
                if (redisson != null) redisson.shutdown();
                redisContainer.stop(); cardshopMysql.stop(); supplyMysql.stop();
                TestOverrides.fixture = null;
            }
        }
    }

    @Profile(PROFILE)
    @Configuration(proxyBeanMethods = false)
    static class TestOverrides {
        static CardshopEndToEndFixture fixture;
        @Bean(destroyMethod = "") RedissonClient orderNoRedisClient() { return fixture.redisson; }
        @Bean StringRedisTemplate stringRedisTemplate() { return fixture.redis; }
        @Bean RechargeFrequencyIdentityKeyProvider rechargeFrequencyIdentityKeyProvider() { return () -> MASTER_KEY.clone(); }
        @Bean @Primary SupplierEndpointPolicy t11SupplierEndpointPolicy(org.springframework.core.env.Environment environment) {
            return new SupplierEndpointPolicy(environment) {
                @Override public void validate(String rawUrl) {
                    URI url = URI.create(rawUrl);
                    if (!fixture.supplierUrl.equals(url.getScheme() + "://" + url.getAuthority())) {
                        throw new IllegalArgumentException("T11只允许本次动态loopback代理");
                    }
                }
            };
        }
        /** 只替换本机传输的DNS保护，保留生产CardshopHttpClient的一次性POST/超时/解析/日志行为。 */
        @Bean @Primary com.aifuli.module.supplychain.supplieradapter.cardshop.CardshopHttpClient t11CardshopHttpClient(
                SupplierEndpointPolicy policy) throws Exception {
            var constructor = com.aifuli.module.supplychain.supplieradapter.cardshop.CardshopHttpClient.class
                    .getDeclaredConstructor(SupplierEndpointPolicy.class, okhttp3.OkHttpClient.class);
            constructor.setAccessible(true);
            return constructor.newInstance(policy, new okhttp3.OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).build());
        }
        @Bean @Primary com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter taxRateDictionaryAdapter() {
            var adapter = mock(com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter.class);
            when(adapter.requireEnabled(false, PricingTaxRateCodes.NON_TAXABLE))
                    .thenReturn(new TaxMetadata(false, PricingTaxRateCodes.NON_TAXABLE, "不征税"));
            return adapter;
        }
    }
}
