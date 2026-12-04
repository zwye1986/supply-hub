package com.aifuli.module.supplychain.border.fulfillment;

import com.aifuli.module.supplychain.api.fulfillment.dto.FulfillmentReceiptStatus;
import com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus;
import com.aifuli.module.supplychain.application.facade.BuyerFulfillmentCommandFacade;
import com.aifuli.module.supplychain.border.fulfillment.application.singlestep.*;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentOperationDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.BOrderMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentOperationMapper;
import com.aifuli.module.supplychain.border.fulfillment.domain.AdapterStepCode;
import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.SingleStepAction;
import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.SingleStepCheckpoint;
import com.aifuli.module.supplychain.border.order.domain.BOrderSettlementStatus;
import com.aifuli.module.supplychain.border.order.domain.SupplierOrderOperationStatus;
import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService;
import com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy;
import com.aifuli.module.supplychain.interfaceapi.callback.HnCswCallbackController;
import com.aifuli.module.supplychain.supplieradapter.hncsw.HnCswSupplierAdapter;
import com.aifuli.module.supplychain.supplieradapter.metadata.AdapterMetadataRegistry;
import com.aifuli.module.supplychain.supplieradapter.metadata.PublishedConnectorConfigurationResolver;
import com.aifuli.module.supplychain.tradecore.supply.application.ConnectorPublicationService;
import com.aifuli.module.supplychain.tradecore.supply.application.MerchantQuotaService;
import com.aifuli.module.supplychain.tradecore.supply.domain.MerchantQuotaPlatform;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.sql.DataSource;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 隔离 MySQL 与回环湖南商户闭环。受理/认领、审计、资金和回调均使用真实服务；合成报价和槽材料沿用受理夹具。
 * 不将未签名查询、商品售价或通知失败码当作供应商扣费/零交付凭证。
 * 设计：docs/superpowers/specs/2026-12-01-hn-csw-direct-recharge-design.md#5-资金与回执门禁。
 */
class HnCswSingleStepIntegrationTest {
    private static final String CALLBACK_PREFIX = "/callbacks/suppliers/hn-csw/";
    private static final String BUY = "/huafei/buy";
    private static final String QUERY = "/huafei/query/order";
    private static final String TRADE = "HN-OFFLINE-001";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final SingleStepFrozenConfigurationIntegrationTest fixture = new SingleStepFrozenConfigurationIntegrationTest();
    private final MockWebServer server = new MockWebServer();
    private String operationNo;
    private String bill;
    private String callbackPath;
    private long version;

    @BeforeEach void start() throws Exception {
        server.start();
        fixture.startWith(Config.class);
        version = number("SELECT id FROM sc_supplier_connector_version");
        var db = fixture.jdbc;
        db.update("UPDATE sc_supplier_connector SET adapter_type=? WHERE current_version_id=?", HnCswSupplierAdapter.TYPE, version);
        db.update("UPDATE sc_supplier_connector_version SET base_url=?,callback_path=? WHERE id=?",
                server.url("/huafei/").toString(), CALLBACK_PREFIX + "{connectorVersionId}", version);
        db.update("UPDATE sc_supplier_offer_version SET external_sku_code='0SKU-甲',max_quantity=1,quantity_step=1 WHERE connector_version_id=?", version);
        db.update("DELETE FROM sc_status_mapping_definition WHERE connector_version_id=?", version);
        var metadata = fixture.context.getBean(AdapterMetadataRegistry.class).require(HnCswSupplierAdapter.TYPE);
        int priority = 0;
        for (var row : metadata.mappingTemplates().statusMappings()) {
            db.update("""
                    INSERT INTO sc_status_mapping_definition(connector_version_id,mapping_version,external_status,external_sub_status,
                        business_phase,fact_type,terminal_flag,priority,status,published_at,created_by,created_at)
                    VALUES(?,1,?,?,?,?,?,?,10,NOW(3),1,NOW(3))
                    """, version, row.externalStatus(), row.externalSubStatus(), row.businessPhase(), row.factType(), row.terminal(), ++priority);
        }
        fixture.context.getBean(MerchantQuotaService.class).configure(new MerchantQuotaService.Configure(
                MerchantQuotaPlatform.HN_CSW, "fixture", 100, 10, null, 1L, "湖南离线回环测试"));

        var facade = fixture.context.getBean(BuyerFulfillmentCommandFacade.class);
        var request = FulfillmentAcceptanceIntegrationTest.request("HN-OFFLINE");
        assertThat(facade.acceptFulfillment(request).getReceiptStatus()).isEqualTo(FulfillmentReceiptStatus.ACCEPTED);
        assertThat(facade.acceptFulfillment(request).getIdempotentReplay()).isTrue();
        assertThat(number("SELECT COUNT(*) FROM sc_supply_chain_order")).isOne();
        assertThat(number("SELECT COUNT(*) FROM sc_fulfillment_operation")).isOne();
        assertThat(number("SELECT COUNT(*) FROM sc_fund_reservation")).isOne();
        operationNo = db.queryForObject("SELECT operation_no FROM sc_fulfillment_operation", String.class);
        bill = db.queryForObject("SELECT billno FROM sc_b_order", String.class);
        assertThat(bill).matches("[0-9]{24}");
        var op = op();
        var codec = fixture.context.getBean(SingleStepCheckpointCodec.class);
        var frozen = codec.decrypt(new SingleStepCheckpointCodec.Stored(op.getCheckpointSchemaVersion(),
                op.getCheckpointKeyVersion(), op.getCheckpointCiphertext()), binding());
        assertThat(frozen.business().billno()).isEqualTo(bill);
        assertThat(frozen.credentialIdentity().slot().activeSecretVersion()).isEqualTo("01");
        callbackPath = CALLBACK_PREFIX + version;
        assertThat(frozen.business().callbackUrl()).isEqualTo("https://platform.invalid" + callbackPath);
        held();
    }

    @AfterEach void stop() throws Exception {
        try { fixture.stop(); } finally { server.close(); }
    }

    @Test void signedSuccessBeforeBuyResponseIsNotDowngradedByLateAcceptanceOrOppositeCallbacks() throws Exception {
        // 不预排响应：服务端已收到完整 buy，但执行线程尚未取得任何受理事实。
        try (var pool = Executors.newSingleThreadExecutor()) {
            var inFlight = pool.submit(() -> runner().runExecute(operationNo, "hn-create"));
            try {
                var sent = received(BUY);
                assertThat(sent.path("agt_pdt_id").asText()).isEqualTo("0SKU-甲");
                var notify = URI.create(sent.path("notify_url").asText());
                assertThat(notify.toString()).isEqualTo("https://platform.invalid" + callbackPath);
                callbackPath = notify.getRawPath();
                String success = signed(1, "20261201141000");
                send(success.replace("offline-extension", "changed-extension")).andExpect(status().is4xxClientError());
                assertThat(number("SELECT COUNT(*) FROM sc_inbox_event")).isZero();
                held();
                ack(success);
                settled();
                assertThat(inFlight.isDone()).isFalse();
            } finally { server.enqueue(accepted()); }
            assertThat(inFlight.get(10, TimeUnit.SECONDS)).isEqualTo("ALREADY_COMPLETED");
        }
        ack(signed(1, "20261201142000"));
        for (int i = 0; i < 2; i++) send(signed(2, "20261201143000")).andExpect(status().isConflict());
        assertThat(number("SELECT COUNT(*) FROM sc_inbox_event WHERE status=20")).isOne();
        assertThat(number("SELECT COUNT(*) FROM sc_inbox_event WHERE status=90")).isOne();
        assertThat(number("SELECT COUNT(*) FROM sc_fulfillment_exception_case")).isOne();
        assertThat(runner().runExecute(operationNo, "hn-replay")).isEqualTo("ALREADY_COMPLETED");
        settled();
        assertThat(server.getRequestCount()).isOne();
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void interruptedCreateAndRetiredSupplyRecoverOnlyOriginalBill(boolean supplierReceivedBuy) throws Exception {
        if (supplierReceivedBuy) {
            server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST));
            runner().runExecute(operationNo, "lost-buy-response");
            received(BUY);
        } else {
            var permit = lifecycle().claim(operationNo, SingleStepAction.CREATE, 0, binding(), "marker-before-http");
            assertThat(permit).isNotNull();
            assertThat(server.getRequestCount()).isZero();
        }
        held();
        var markedAt = op().getBusinessSendPossibleAt();
        assertThat(markedAt).isNotNull();
        fixture.context.getBean(ConnectorPublicationService.class).retire(new ConnectorPublicationService.RetireConnectorVersionCommand(
                "CON_QNM", version, 1L, "停新供给，不删原凭据", "hn-retire", null, null));
        fixture.reopenWith(Config.class);
        assertThatThrownBy(() -> fixture.context.getBean(PublishedConnectorConfigurationResolver.class)
                .resolveForSingleStepAcceptance(version, number("SELECT offer_version_id FROM sc_b_order"))).isInstanceOf(IllegalStateException.class);
        assertThat(runner().runExecute(operationNo, "mq-redelivery")).isEqualTo("CREATE_ALREADY_MARKED");
        if (!supplierReceivedBuy) {
            clock().fixed = op().getExecutionLeaseUntil();
            lifecycle().watchdog(operationNo, op().getExecutionGeneration(), "restart-watchdog");
        }
        assertThat(op().getNextRecoverAt()).isNotNull();
        clock().fixed = op().getNextRecoverAt();
        // 两种无签名终态各经一次真实 QUERY；均不能确认或释放采购方预留。
        server.enqueue(new MockResponse().setBody(supplierReceivedBuy ? "{\"code\":2}" : "{\"code\":1}"));
        runner().runRecovery(operationNo, op().getExecutionGeneration(), "hn-original-query");
        received(QUERY);
        assertThat(op().getRecoveryCount()).isOne();
        assertThat(op().getBusinessSendPossibleAt()).isEqualTo(markedAt);
        held();
        if (supplierReceivedBuy) {
            send(signed(2, "20261201143000")).andExpect(status().isConflict());
            held();
            assertThat(number("SELECT COUNT(*) FROM sc_fulfillment_exception_case")).isOne();
        } else {
            ack(signed(1, "20261201143000"));
            settled();
        }
        assertThat(server.getRequestCount()).isEqualTo(supplierReceivedBuy ? 2 : 1);
    }

    @ParameterizedTest @ValueSource(strings = {"FUNDS", "OUTBOX", "INBOX"})
    void callbackWriteFailureRollsBackAndOriginalReplayCanAckAfterRestart(String fault) throws Exception {
        server.enqueue(accepted());
        assertThat(runner().runExecute(operationNo, "hn-create")).isEqualTo("ACCEPTED");
        received(BUY);
        String table;
        String condition;
        switch (fault) {
            case "FUNDS" -> { table = "sc_account_ledger"; condition = "entry_type<>'COMMIT'"; }
            case "OUTBOX" -> { table = "sc_outbox_event"; condition = "NOT (event_type='SUPPLY_CHAIN_ORDER_CHANGED' AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.orderStatus'))='SUCCEEDED')"; }
            case "INBOX" -> { table = "sc_inbox_event"; condition = "status<>20"; }
            default -> throw new AssertionError(fault);
        }
        fixture.jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT reject_hn_result CHECK (" + condition + ")");
        String success = signed(1, "20261201143000");
        send(success).andExpect(status().is5xxServerError());
        held();
        assertThat(number("SELECT COUNT(*) FROM sc_inbox_event")).isZero();
        fixture.jdbc.execute("ALTER TABLE " + table + " DROP CHECK reject_hn_result");
        fixture.reopenWith(Config.class);
        ack(success);
        ack(success);
        settled();
        assertThat(server.getRequestCount()).isOne();
    }

    private SingleStepCheckpoint.Binding binding() {
        var op = op();
        var bo = fixture.context.getBean(BOrderMapper.class).selectById(op.getBOrderId());
        return new SingleStepCheckpoint.Binding(operationNo, bo.getId(), HnCswSupplierAdapter.TYPE, AdapterStepCode.SEND,
                bo.getSupplierId(), version, bo.getOfferVersionId(), HexFormat.of().formatHex(op.getConfigDigest()));
    }

    private JsonNode received(String expectedPath) throws Exception {
        var request = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(request).as("回环商户收到 %s", expectedPath).isNotNull();
        assertThat(request.getMethod()).isEqualTo("POST");
        assertThat(request.getPath()).isEqualTo(expectedPath);
        var body = JSON.readTree(request.getBody().readByteArray());
        assertThat(body.path("agt_sn").asText()).isEqualTo(bill);
        assertThat(body.path("agt_id").asText()).isEqualTo("fixture");
        return body;
    }

    private MockResponse accepted() { return new MockResponse().setBody("{\"code\":0,\"trade_sn\":\"" + TRADE + "\",\"price\":\"9.00\"}"); }

    /** 独立组签，不调用生产验签实现；仅使用受理测试夹具的合成槽值。 */
    private String signed(int state, String timestamp) throws Exception {
        var fields = JSON.createObjectNode().put("trade_sn", TRADE).put("state", state).put("timestamp", timestamp)
                .put("agt_sn", bill).put("ext", "offline-extension");
        String material = "agt_sn=" + bill + "&ext=offline-extension&state=" + state + "&timestamp=" + timestamp + "&trade_sn=" + TRADE + "&key=test-secret";
        return fields.put("sign", HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(material.getBytes(StandardCharsets.UTF_8)))).toString();
    }

    private ResultActions send(String body) throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(fixture.context.getBean(HnCswCallbackController.class))
                .addFilters(new com.aifuli.framework.tracer.core.filter.TraceFilter()).build();
        return mvc.perform(post(callbackPath).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private void ack(String body) throws Exception {
        send(body).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().string("{\"code\":0}"));
    }

    private void held() {
        assertThat(number("SELECT frozen FROM sc_buyer_account")).isEqualTo(1000);
        assertThat(number("SELECT committed_amount FROM sc_fund_reservation")).isZero();
        assertThat(number("SELECT released_amount FROM sc_fund_reservation")).isZero();
        assertThat(number("SELECT COUNT(*) FROM sc_account_ledger WHERE entry_type IN ('COMMIT','RELEASE')")).isZero();
    }

    private void settled() {
        assertThat(op().getStatus()).isEqualTo(SupplierOrderOperationStatus.SUCCEEDED.getCode());
        assertThat(op().getNextRecoverAt()).isNull();
        assertThat(number("SELECT order_status FROM sc_supply_chain_order")).isEqualTo(SupplyChainOrderStatus.SUCCEEDED.getCode());
        assertThat(number("SELECT supplier_settlement_unit_price FROM sc_b_order")).isEqualTo(884);
        assertThat(number("SELECT settlement_status FROM sc_b_order")).isEqualTo(BOrderSettlementStatus.PENDING.getCode());
        assertThat(fixture.jdbc.queryForObject("SELECT reported_supplier_settlement_amount FROM sc_b_order", Long.class)).isNull();
        assertThat(number("SELECT frozen FROM sc_buyer_account")).isZero();
        assertThat(number("SELECT balance FROM sc_buyer_account")).isEqualTo(24000);
        assertThat(number("SELECT committed_amount FROM sc_fund_reservation")).isEqualTo(1000);
        assertThat(number("SELECT released_amount FROM sc_fund_reservation")).isZero();
        assertThat(number("SELECT COUNT(*) FROM sc_account_ledger WHERE entry_type='COMMIT'")).isOne();
        assertThat(number("SELECT COUNT(*) FROM sc_account_ledger WHERE entry_type='RELEASE'")).isZero();
        assertThat(number("SELECT COUNT(*) FROM sc_outbox_event WHERE event_type='SUPPLY_CHAIN_ORDER_CHANGED' AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.orderStatus'))='SUCCEEDED'")).isOne();
    }

    private long number(String sql) { return fixture.jdbc.queryForObject(sql, Long.class); }
    private FulfillmentOperationDO op() { return fixture.context.getBean(FulfillmentOperationMapper.class).selectOne(FulfillmentOperationDO::getOperationNo, operationNo); }
    private SingleStepFulfillmentRunner runner() { return fixture.context.getBean(SingleStepFulfillmentRunner.class); }
    private SingleStepFulfillmentLifecycle lifecycle() { return fixture.context.getBean(SingleStepFulfillmentLifecycle.class); }
    private SingleStepRecoveryIntegrationTest.TestClock clock() { return fixture.context.getBean(SingleStepRecoveryIntegrationTest.TestClock.class); }

    @Configuration(proxyBeanMethods = false)
    @Import({HnCswFrozenSupplyIntegrationTest.Config.class, SingleStepCallbackApplicationService.class,
            HnCswCallbackController.class, SupplierCallEvidenceService.class})
    static class Config {
        @Bean @Primary HnCswSupplierAdapter hnExecutor(SupplierEndpointPolicy policy, SupplierCallEvidenceService evidence) {
            return new HnCswSupplierAdapter(policy, evidence);
        }
        @Bean @Primary SingleStepRecoveryIntegrationTest.TestClock hnClock(DataSource supplyChainDataSource) {
            return new SingleStepRecoveryIntegrationTest.TestClock(supplyChainDataSource);
        }
        @Bean @Primary SupplierEndpointPolicy hnLoopbackOnly() {
            return new SupplierEndpointPolicy(new MockEnvironment()) {
                @Override public void validate(String url) {
                    // qnm.invalid 只出现在公共路由种子发布校验；实际出站全部经过回环服务器。
                    assertThat(URI.create(url).getHost()).isIn("qnm.invalid", "localhost");
                }
            };
        }
    }
}
