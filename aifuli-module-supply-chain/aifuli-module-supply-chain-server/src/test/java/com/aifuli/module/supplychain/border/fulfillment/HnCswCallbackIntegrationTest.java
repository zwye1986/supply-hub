package com.aifuli.module.supplychain.border.fulfillment;

import com.aifuli.module.supplychain.application.facade.BuyerFulfillmentCommandFacade;
import com.aifuli.module.supplychain.border.fulfillment.application.singlestep.*;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentOperationMapper;
import com.aifuli.module.supplychain.border.fulfillment.domain.AdapterStepCode;
import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.*;
import com.aifuli.module.supplychain.interfaceapi.callback.HnCswCallbackController;
import com.aifuli.module.supplychain.supplieradapter.hncsw.HnCswSupplierAdapter;
import com.aifuli.module.supplychain.supplieradapter.metadata.*;
import com.aifuli.module.supplychain.tradecore.supply.application.MerchantQuotaService;
import com.aifuli.module.supplychain.tradecore.supply.domain.MerchantQuotaPlatform;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 仅用隔离库、夹具映射与合成槽；验原始通知直到 Inbox / 资金提交，不发真实购买。 */
class HnCswCallbackIntegrationTest {
    private final SingleStepFrozenConfigurationIntegrationTest fixture = new SingleStepFrozenConfigurationIntegrationTest();
    private MockMvc mvc;
    private String path, bill;

    @BeforeEach void start() {
        fixture.startWith(SingleStepRecoveryIntegrationTest.ExecutionConfig.class, Config.class);
        var jdbc = fixture.jdbc;
        jdbc.update("UPDATE sc_supplier_connector SET adapter_type=?", HnCswSupplierAdapter.TYPE);
        jdbc.update("UPDATE sc_supplier_connector_version SET callback_path='/callbacks/suppliers/hn-csw/{connectorVersionId}'");
        var quota = fixture.context.getBean(MerchantQuotaService.class);
        quota.configure(new MerchantQuotaService.Configure(MerchantQuotaPlatform.HN_CSW, "fixture", 100, 10, null, 1L, "本地回调测试"));
        fixture.context.getBean(BuyerFulfillmentCommandFacade.class).acceptFulfillment(FulfillmentAcceptanceIntegrationTest.request("HN-CALLBACK"));
        var op = fixture.context.getBean(FulfillmentOperationMapper.class).selectList(null).getFirst();
        var bo = fixture.context.getBean(com.aifuli.module.supplychain.border.fulfillment.dal.mysql.BOrderMapper.class).selectById(op.getBOrderId());
        var binding = new SingleStepCheckpoint.Binding(op.getOperationNo(), bo.getId(), HnCswSupplierAdapter.TYPE, AdapterStepCode.SEND,
                bo.getSupplierId(), bo.getConnectorVersionId(), bo.getOfferVersionId(), HexFormat.of().formatHex(op.getConfigDigest()));
        fixture.context.getBean(SingleStepFulfillmentLifecycle.class).claim(op.getOperationNo(), SingleStepAction.CREATE, 0, binding, "hn-marker");
        path = "/callbacks/suppliers/hn-csw/" + bo.getConnectorVersionId();
        bill = bo.getBillno();
        mvc = MockMvcBuilders.standaloneSetup(fixture.context.getBean(HnCswCallbackController.class))
                .addFilters(new com.aifuli.framework.tracer.core.filter.TraceFilter()).build();
    }
    @AfterEach void stop() { fixture.stop(); }

    @Test void onlyCommittedSuccessAndItsReplayCanAck() throws Exception {
        String success = signed(1, "20261201143000", "external-1");
        fixture.jdbc.execute("ALTER TABLE sc_inbox_event ADD CONSTRAINT reject_hn_completion CHECK (status<>20)");
        send(success).andExpect(status().is5xxServerError());
        assertThat(number("SELECT COUNT(*) FROM sc_inbox_event")).isZero();
        assertThat(number("SELECT frozen FROM sc_buyer_account")).isEqualTo(1000);
        fixture.jdbc.execute("ALTER TABLE sc_inbox_event DROP CHECK reject_hn_completion");
        for (String valid : List.of(success, signed(1, "20261201143100", "external-1"))) {
            send(valid).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(content().string("{\"code\":0}"));
        }
        assertThat(number("SELECT COUNT(*) FROM sc_inbox_event WHERE status=20")).isOne();
        assertThat(number("SELECT committed_amount FROM sc_fund_reservation")).isEqualTo(1000);
        for (int i = 0; i < 2; i++) send(signed(2, "20261201143200", "external-1")).andExpect(status().isConflict());
        assertThat(number("SELECT COUNT(*) FROM sc_inbox_event WHERE status=90")).isOne();
        assertThat(fixture.jdbc.queryForObject("SELECT last_error_code FROM sc_inbox_event WHERE status=90", String.class))
                .isEqualTo("SINGLE_STEP_TERMINAL_CONFLICT");
        assertThat(number("SELECT COUNT(*) FROM sc_fulfillment_exception_case")).isOne();
        assertThat(number("SELECT COUNT(*) FROM sc_account_ledger WHERE entry_type='COMMIT'")).isOne();
        assertThat(number("SELECT released_amount FROM sc_fund_reservation")).isZero();
    }

    @Test void concurrentOppositeNotificationsCannotReleaseOrDoubleCommit() throws Exception {
        String success = signed(1, "20261201143000", "external-1");
        String failure = signed(2, "20261201143000", "external-1");
        var ready = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var accepted = pool.submit(() -> {
                ready.await();
                return send(success).andExpect(status().isOk()).andExpect(content().string("{\"code\":0}"));
            });
            var rejected = pool.submit(() -> {
                ready.await();
                return send(failure).andExpect(status().isConflict());
            });
            accepted.get(10, java.util.concurrent.TimeUnit.SECONDS);
            rejected.get(10, java.util.concurrent.TimeUnit.SECONDS);
        }
        assertThat(number("SELECT committed_amount FROM sc_fund_reservation")).isEqualTo(1000);
        assertThat(number("SELECT released_amount FROM sc_fund_reservation")).isZero();
        assertThat(number("SELECT COUNT(*) FROM sc_account_ledger WHERE entry_type='COMMIT'")).isOne();
        assertThat(number("SELECT COUNT(*) FROM sc_inbox_event WHERE status=20")).isOne();
        assertThat(number("SELECT COUNT(*) FROM sc_inbox_event WHERE status=90")).isOne();
    }

    @Test void badJsonAndUnauthenticatedExtensionsCannotClaimAndUnconfirmedFailureCannotAck() throws Exception {
        String failure = signed(2, "20261201143000", "external-1");
        for (String bad : List.of(failure.replace("extension-value", "tampered"), failure + "{}", "{}", "x".repeat(16385),
                failure.replace("\"state\":2", "\"state\":1,\"state\":2"))) {
            send(bad).andExpect(status().is4xxClientError());
        }
        assertThat(number("SELECT COUNT(*) FROM sc_inbox_event")).isZero();
        for (int i = 0; i < 2; i++) send(failure).andExpect(status().isConflict());
        assertThat(number("SELECT COUNT(*) FROM sc_fulfillment_exception_case")).isOne();
        assertThat(number("SELECT COUNT(*) FROM sc_inbox_event WHERE status=90")).isOne();
        assertThat(number("SELECT frozen FROM sc_buyer_account")).isEqualTo(1000);
        send(signed(1, "20261201143100", "external-other")).andExpect(status().isConflict());
        assertThat(fixture.jdbc.queryForObject("SELECT external_order_no FROM sc_b_order", String.class)).isEqualTo("external-1");
        assertThat(number("SELECT COUNT(*) FROM sc_account_ledger WHERE entry_type IN ('COMMIT','RELEASE')")).isZero();
    }

    private long number(String sql) { return fixture.jdbc.queryForObject(sql, Long.class); }
    private ResultActions send(String body) throws Exception { return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)); }
    private String signed(int state, String timestamp, String trade) throws Exception {
        var fields = new ObjectMapper().createObjectNode().put("trade_sn", trade).put("state", state).put("timestamp", timestamp)
                .put("agt_sn", bill).put("ext", "extension-value");
        String canonical = "agt_sn=" + bill + "&ext=extension-value&state=" + state + "&timestamp=" + timestamp + "&trade_sn=" + trade + "&key=test-secret";
        return fields.put("sign", HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(canonical.getBytes(StandardCharsets.UTF_8)))).toString();
    }

    @Configuration(proxyBeanMethods = false)
    @Import({SingleStepCallbackApplicationService.class, HnCswCallbackController.class})
    static class Config {
        @Bean @Primary com.aifuli.module.supplychain.infrastructure.security.AdapterTypeAllowList hnCallbackAllowList() {
            return new com.aifuli.module.supplychain.infrastructure.security.AdapterTypeAllowList(new org.springframework.mock.env.MockEnvironment()
                    .withProperty("aifuli.supply-chain.connector.allowed-adapter-types", HnCswSupplierAdapter.TYPE + ",TEST_SINGLE_STEP,QNM_GAME_ORDER_V1"));
        }

        @Bean @Primary AdapterMetadataRegistry callbackRegistry() {
            var testHunan = new SingleStepFrozenConfigurationIntegrationTest.TestMetadata() {
                @Override public String adapterType() { return HnCswSupplierAdapter.TYPE; }
                @Override public Set<String> credentialKeys() { return Set.of("secretKey"); }
                @Override public SingleStepCheckpoint.RecoveryContract singleStepRecoveryContract() { return SingleStepCheckpoint.RecoveryContract.hnCsw(); }
            };
            return new AdapterMetadataRegistry(List.of(new QnmGameOrderV1Metadata(), new SingleStepFrozenConfigurationIntegrationTest.TestMetadata(), testHunan));
        }
    }
}
