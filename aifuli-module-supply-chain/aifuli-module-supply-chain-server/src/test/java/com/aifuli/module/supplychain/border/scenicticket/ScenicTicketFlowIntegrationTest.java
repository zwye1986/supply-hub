package com.aifuli.module.supplychain.border.scenicticket;

import com.aifuli.module.supplychain.application.facade.ScenicTicketResultRecorder;
import com.aifuli.module.supplychain.application.facade.YangshipinScenicTicketFacade;
import com.aifuli.module.supplychain.border.order.domain.OrderSummaryPolicyRegistry;
import com.aifuli.module.supplychain.border.order.domain.ScenicOrderSummaryPolicy;
import com.aifuli.module.supplychain.border.scenicticket.application.ScenicTicketLifecycle;
import com.aifuli.module.supplychain.border.scenicticket.application.ScenicTicketOrderCreationCoordinator;
import com.aifuli.module.supplychain.border.scenicticket.application.ScenicTicketSensitiveCodec;
import com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction;
import com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationStatus;
import com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOrderStatus;
import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.OrderNoAllocationService;
import com.aifuli.module.supplychain.infrastructure.identity.PreparedOrderNumbers;
import com.aifuli.module.supplychain.infrastructure.identity.UlidGenerator;
import com.aifuli.module.supplychain.infrastructure.security.AesGcmEnvelopeCrypto;
import com.aifuli.module.supplychain.supplieradapter.scenic.ScenicTicketSupplier;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerProjectAccessResolver;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerResolver;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicCatalogService;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketException;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketFailure;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketSaleRequest;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketVisitor;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 真实MySQL + 生产Mapper/事务 + 仅测试供应商；不依赖真实供应商协议。 */
@Testcontainers(disabledWithoutDocker = true)
class ScenicTicketFlowIntegrationTest {
    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain").withUsername("supply_chain").withPassword("supply_chain");

    private ConfigurableApplicationContext context;
    private YangshipinScenicTicketFacade facade;
    private ScenicTicketLifecycle lifecycle;
    private TestSupplier supplier;
    private JdbcTemplate jdbc;
    private AtomicInteger orderSequence;

    @BeforeEach
    void setUp() {
        supplier = new TestSupplier();
        orderSequence = new AtomicInteger();
        context = new SpringApplicationBuilder(Fixture.class).web(WebApplicationType.NONE)
                .properties(Map.of("aifuli.supply-chain.enabled", true,
                        "aifuli.supply-chain.datasource.url", MYSQL.getJdbcUrl(),
                        "aifuli.supply-chain.datasource.username", MYSQL.getUsername(),
                        "aifuli.supply-chain.datasource.password", MYSQL.getPassword(),
                        "aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver",
                        "aifuli.supply-chain.security.key-version", "test-v1",
                        "aifuli.supply-chain.security.envelope-key-base64", "MDEyMzQ1Njc4OWFiY2RlZmdoaWprbG1ub3BxcnN0dXY=",
                        "aifuli.supply-chain.security.fingerprint-key-base64", "MDEyMzQ1Njc4OWFiY2RlZmdoaWprbG1ub3BxcnN0dXY="))
                .run();
        DataSource dataSource = context.getBean("supplyChainDataSource", DataSource.class);
        jdbc = new JdbcTemplate(dataSource);
        lifecycle = context.getBean(ScenicTicketLifecycle.class);
        ObjectProvider<ScenicTicketSupplier> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(supplier);
        ObjectProvider<ScenicTicketResultRecorder> recorderProvider = mock(ObjectProvider.class);
        when(recorderProvider.getObject()).thenReturn(context.getBean(ScenicTicketResultRecorder.class));
        facade = new YangshipinScenicTicketFacade(lifecycle, context.getBean(ScenicCatalogService.class),
                context.getBean(BuyerProjectAccessResolver.class), context.getBean(BuyerResolver.class),
                context.getBean(ScenicTicketSensitiveCodec.class), context.getBean(ScenicTicketOrderCreationCoordinator.class),
                context.getBean(BusinessNoGenerator.class), provider, recorderProvider);
        insertFixture();
    }

    @AfterEach
    void tearDown() {
        if (context != null) context.close();
    }

    @Test
    void locksIssuesAndQueriesSameTwoTicketsWithReplayAndFrozenPrice() {
        assertThat(facade.list(101L, 1L).items()).hasSize(1);
        var request = request("YSP-1");
        String orderNo = facade.lock(101L, 1L, request);
        assertThat(facade.lock(101L, 1L, request)).isEqualTo(orderNo);
        assertThat(supplier.lockCalls).isEqualTo(1);
        jdbc.update("UPDATE sc_scenic_session_price SET unit_price_cents = 9999 WHERE id = 301");
        assertThat(facade.lock(101L, 1L, request)).isEqualTo(orderNo);
        assertThatThrownBy(() -> facade.lock(101L, 1L, new ScenicTicketSaleRequest("SCENIC-A", "REP-A", "SESSION-A",
                "PRICE-A", 2, new BigDecimal("12000"), "YSP-1", List.of(request.visitors().getFirst(),
                new ScenicTicketVisitor("换人", "13900000000", "ID-X", "idcard")))))
                .isInstanceOf(ScenicTicketException.class)
                .extracting(ex -> ((ScenicTicketException) ex).reason())
                .isEqualTo(ScenicTicketFailure.IDEMPOTENCY_CONFLICT);

        facade.complete(101L, 1L, orderNo, "YSP-1");
        var view = facade.info(101L, 1L, orderNo, "YSP-1");
        assertThat(view.status()).isEqualTo(3);
        assertThat(view.electronicCode()).isEqualTo("ELECTRONIC-" + orderNo);
        assertThat(view.tickets()).extracting(ScenicTicketLifecycle.TicketView::id).containsExactly("TICKET-1", "TICKET-2");
        assertThat(view.tickets()).extracting(ScenicTicketLifecycle.TicketView::price).containsOnly(6000L);
        assertThat(view.tickets()).extracting(ScenicTicketLifecycle.TicketView::status).containsOnly("1");
        facade.complete(101L, 1L, orderNo, "YSP-1");
        assertThat(facade.info(101L, 1L, orderNo, "YSP-1").tickets()).extracting(ScenicTicketLifecycle.TicketView::id)
                .containsExactly("TICKET-1", "TICKET-2");
        assertThat(supplier.issueCalls).isEqualTo(1);
        assertThatThrownBy(() -> facade.info(102L, 1L, orderNo, "YSP-1"))
                .isInstanceOf(ScenicTicketException.class)
                .extracting(ex -> ((ScenicTicketException) ex).reason()).isEqualTo(ScenicTicketFailure.INACCESSIBLE);
        assertThat(jdbc.queryForObject("SELECT buyer_settlement_amount FROM sc_supply_chain_order WHERE order_no = ?",
                Long.class, orderNo)).isEqualTo(10000L);
        assertThat(jdbc.queryForObject("SELECT order_status FROM sc_supply_chain_order WHERE order_no = ?",
                Short.class, orderNo)).isEqualTo((short) 30);
    }

    @Test
    void rejectsInvalidAmountBeforeSupplierAndRecoversLostIssueByOriginalRequestNumber() {
        assertThatThrownBy(() -> facade.lock(101L, 1L, new ScenicTicketSaleRequest("SCENIC-A", "REP-A", "SESSION-A",
                "PRICE-A", 2, new BigDecimal("12000.5"), "YSP-BAD", request("YSP-BAD").visitors())))
                .isInstanceOf(ScenicTicketException.class);
        assertThat(supplier.lockCalls).isZero();
        String orderNo = facade.lock(101L, 1L, request("YSP-LOST"));
        supplier.loseIssueResponse = true;
        assertThatThrownBy(() -> facade.complete(101L, 1L, orderNo, "YSP-LOST"))
                .isInstanceOf(ScenicTicketException.class);
        assertThat(supplier.issueCalls).isEqualTo(1);
        facade.complete(101L, 1L, orderNo, "YSP-LOST");
        assertThat(supplier.issueCalls).isEqualTo(1);
        assertThat(supplier.queryCalls).isEqualTo(1);
        assertThat(facade.info(101L, 1L, orderNo, "YSP-LOST").tickets()).hasSize(2);
    }

    @Test
    void releaseAndLatePaymentStayControlledAndCannotResurrectCancelledLock() {
        String orderNo = facade.lock(101L, 1L, request("YSP-CANCEL"));
        facade.unlock(101L, 1L, orderNo, "YSP-CANCEL");
        facade.unlock(101L, 1L, orderNo, "YSP-CANCEL");
        assertThat(supplier.releaseCalls).isEqualTo(1);
        assertThatThrownBy(() -> facade.complete(101L, 1L, orderNo, "YSP-CANCEL"))
                .isInstanceOf(ScenicTicketException.class);
        assertThat(lifecycle.findByProjectAndPayOrderNo(101L, "YSP-CANCEL").getOrderStatus()).isEqualTo((short) 90);
        assertThatThrownBy(() -> facade.lock(101L, 1L, request("YSP-CANCEL")))
                .isInstanceOf(ScenicTicketException.class);
        assertThat(supplier.lockCalls).isEqualTo(1);
    }

    @Test
    void transportFailureAndPartialIssueStayUnknownWithoutFalseSuccess() {
        String orderNo = facade.lock(101L, 1L, request("YSP-UNKNOWN"));
        supplier.failNextIssue = true;
        assertThatThrownBy(() -> facade.complete(101L, 1L, orderNo, "YSP-UNKNOWN"))
                .isInstanceOf(ScenicTicketException.class)
                .extracting(ex -> ((ScenicTicketException) ex).reason()).isEqualTo(ScenicTicketFailure.RESULT_UNKNOWN);
        assertThat(jdbc.queryForObject("SELECT status FROM sc_scenic_operation WHERE order_id = (SELECT id FROM sc_supply_chain_order WHERE order_no = ?) AND action = 'ISSUE'",
                Short.class, orderNo)).isEqualTo(ScenicOperationStatus.UNKNOWN.getCode());
        supplier.partialIssue = true;
        assertThatThrownBy(() -> facade.complete(101L, 1L, orderNo, "YSP-UNKNOWN"))
                .isInstanceOf(ScenicTicketException.class);
        assertThat(jdbc.queryForObject("SELECT status FROM sc_scenic_operation WHERE order_id = (SELECT id FROM sc_supply_chain_order WHERE order_no = ?) AND action = 'ISSUE'",
                Short.class, orderNo)).isEqualTo(ScenicOperationStatus.UNKNOWN.getCode());
        assertThatThrownBy(() -> facade.info(101L, 1L, orderNo, "YSP-UNKNOWN"))
                .isInstanceOf(ScenicTicketException.class);
    }

    @Test
    void onlyOneOfPaymentAndReleaseClaimsLockedOrder() throws Exception {
        String orderNo = facade.lock(101L, 1L, request("YSP-RACE"));
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var pay = executor.submit(() -> { start.await(); facade.complete(101L, 1L, orderNo, "YSP-RACE"); return "PAY"; });
            var release = executor.submit(() -> { start.await(); facade.unlock(101L, 1L, orderNo, "YSP-RACE"); return "RELEASE"; });
            start.countDown();
            int success = 0;
            for (var future : List.of(pay, release)) {
                try { future.get(); success++; } catch (java.util.concurrent.ExecutionException expected) { }
            }
            assertThat(success).isEqualTo(1);
        }
        assertThat(jdbc.queryForObject("SELECT status FROM sc_scenic_order WHERE order_id = (SELECT id FROM sc_supply_chain_order WHERE order_no = ?)",
                Short.class, orderNo)).isIn(ScenicOrderStatus.ISSUED.getCode(), ScenicOrderStatus.CANCELLED.getCode());
    }

    private ScenicTicketSaleRequest request(String payOrderNo) {
        return new ScenicTicketSaleRequest("SCENIC-A", "REP-A", "SESSION-A", "PRICE-A", 2,
                new BigDecimal("12000"), payOrderNo, List.of(new ScenicTicketVisitor("甲", "13800000000", "ID-A", "idcard"),
                new ScenicTicketVisitor("乙", "13900000000", "ID-B", "passport")));
    }

    private void insertFixture() {
        for (String table : List.of("sc_order_status_log", "sc_scenic_operation", "sc_scenic_ticket", "sc_scenic_order",
                "sc_supply_chain_order", "sc_scenic_session_price", "sc_scenic_product", "sc_scenic_site",
                "sc_project_listing_version", "sc_project_listing", "sc_buyer_product", "sc_platform_sku",
                "sc_platform_spu", "sc_buyer_project", "sc_buyer")) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("INSERT INTO sc_buyer (id,buyer_code,buyer_name,short_name,buyer_type,status,created_at,updated_at) VALUES (1,'BYR-A','采购商','采购商','SAAS_MALL',10,NOW(3),NOW(3))");
        jdbc.update("INSERT INTO sc_buyer_project (id,project_code,project_name,buyer_id,catalog_mode,status,created_at,updated_at) VALUES (101,'PRJ-A','项目A',1,'MANAGED',10,NOW(3),NOW(3)),(102,'PRJ-B','项目B',1,'MANAGED',10,NOW(3),NOW(3))");
        jdbc.update("INSERT INTO sc_platform_spu (id,spu_code,brand_id,primary_category_id,spu_name,status,created_at,updated_at) VALUES (201,'SPU-A',1,1,'景区SPU',10,NOW(3),NOW(3))");
        jdbc.update("INSERT INTO sc_platform_sku (id,sku_code,spu_id,sku_name,fulfillment_type,face_value,currency,result_schema_code,result_schema_version,suggested_sale_price_rule_json,status,created_at,updated_at) VALUES (202,'SKU-A',201,'票档','VOUCHER_CODE',6000,'CNY','VOUCHER_CODE',1,JSON_OBJECT('mode','FIXED','fixedPriceCents',6000),10,NOW(3),NOW(3))");
        jdbc.update("INSERT INTO sc_buyer_product (id,buyer_product_code,buyer_id,platform_sku_id,status,created_at,updated_at) VALUES (203,'BPD-A',1,202,10,NOW(3),NOW(3))");
        jdbc.update("INSERT INTO sc_project_listing (id,listing_code,project_id,buyer_product_id,current_version_id,status,created_at,updated_at) VALUES (204,'PLT-A',101,203,205,10,NOW(3),NOW(3))");
        jdbc.update("INSERT INTO sc_project_listing_version (id,listing_id,version_no,buyer_settlement_unit_price,settlement_price_level,price_source,l3_adjust_mode,currency,published_at,created_at) VALUES (205,204,1,5000,'L3','PROJECT_OVERRIDE','FOLLOW_L2','CNY',NOW(3),NOW(3))");
        jdbc.update("INSERT INTO sc_scenic_site (id,scenic_code,name,image,city_id,city_name,city_address,project_desc,ticket_notice,price_min,price_info,start_time,end_time,status,created_at,updated_at) VALUES (1,'SCENIC-A','景区A','image','CITY','城市','地址','介绍',JSON_ARRAY('须知'),'60','说明','2026-01-01','2027-01-01',10,NOW(3),NOW(3))");
        jdbc.update("INSERT INTO sc_scenic_product (id,site_id,repertoire_code,platform_spu_id,name,image,repertoire_desc,repertoire_notice,use_mode,ticket_mode,start_time,end_time,status,created_at,updated_at) VALUES (2,1,'REP-A',201,'门票A','image','介绍','须知',1,1,'2026-01-01','2027-01-01',10,NOW(3),NOW(3))");
        jdbc.update("INSERT INTO sc_scenic_session_price (id,product_id,session_code,price_code,platform_sku_id,business_date,session_name,drama_remark,start_time,end_time,price_name,unit_price_cents,total,status,created_at,updated_at) VALUES (301,2,'SESSION-A','PRICE-A',202,'2026-12-01','下午场','备注','2026-12-01 12:00:00','2026-12-01 18:00:00','成人票',6000,100,10,NOW(3),NOW(3))");
    }

    @Configuration(proxyBeanMethods = false)
    @Import({SupplyChainDataSourceConfiguration.class, ScenicTicketLifecycle.class, ScenicTicketSensitiveCodec.class,
            ScenicCatalogService.class, ScenicOrderSummaryPolicy.class, OrderSummaryPolicyRegistry.class,
            BuyerProjectAccessResolver.class, BuyerResolver.class, BusinessNoGenerator.class, UlidGenerator.class,
            AesGcmEnvelopeCrypto.class, ScenicTicketResultRecorder.class, ScenicTicketOrderCreationCoordinator.class})
    static class Fixture {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        OrderNoAllocationService orderNoAllocationService() {
            var allocation = mock(OrderNoAllocationService.class);
            var sequence = new AtomicInteger();
            when(allocation.prepare(any())).thenAnswer(invocation -> new PreparedOrderNumbers(
                    "2026112500000000%08d".formatted(sequence.incrementAndGet()), null, null));
            return allocation;
        }

        private static com.aifuli.module.supplychain.infrastructure.identity.OrderNoPurpose any() {
            return org.mockito.ArgumentMatchers.any();
        }
    }

    static class TestSupplier implements ScenicTicketSupplier {
        int lockCalls, issueCalls, releaseCalls, queryCalls;
        boolean loseIssueResponse;
        boolean failNextIssue;
        boolean partialIssue;
        final Map<String, LockData> locks = new ConcurrentHashMap<>();
        final Map<String, IssueData> issues = new ConcurrentHashMap<>();

        @Override
        public SupplierResult<LockData> lock(LockRequest request) {
            lockCalls++;
            var result = locks.computeIfAbsent(request.requestNo(), key -> new LockData("LOCK-" + request.orderNo(), null));
            return SupplierResult.success(result);
        }

        @Override
        public SupplierResult<ReleaseData> release(ReleaseRequest request) {
            releaseCalls++;
            return SupplierResult.success(new ReleaseData("RELEASED"));
        }

        @Override
        public SupplierResult<IssueData> issue(IssueRequest request) {
            issueCalls++;
            if (failNextIssue) {
                failNextIssue = false;
                throw new IllegalStateException("synthetic network timeout");
            }
            var result = issues.computeIfAbsent(request.requestNo(), key -> new IssueData("ELECTRONIC-" + request.orderNo(),
                    request.ticketSequences().stream().map(seq -> new IssuedTicket(seq, "TICKET-" + seq, "QR-" + seq)).toList()));
            if (partialIssue) {
                partialIssue = false;
                return SupplierResult.success(new IssueData(result.electronicCode(), result.tickets().subList(0, 1)));
            }
            return loseIssueResponse ? SupplierResult.unknown("LOST_RESPONSE") : SupplierResult.success(result);
        }

        @Override
        public SupplierResult<QueryData> query(QueryRequest request) {
            queryCalls++;
            IssueData issue = issues.get(request.requestNo());
            if (issue != null) return SupplierResult.success(new QueryData(null, null, issue));
            LockData lock = locks.get(request.requestNo());
            if (lock != null) return SupplierResult.success(new QueryData(lock, null, null));
            return SupplierResult.unknown("NOT_FOUND");
        }
    }
}
