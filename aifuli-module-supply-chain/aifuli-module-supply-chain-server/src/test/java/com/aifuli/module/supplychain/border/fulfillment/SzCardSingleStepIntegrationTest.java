package com.aifuli.module.supplychain.border.fulfillment;

import com.aifuli.module.supplychain.application.facade.BuyerFulfillmentCommandFacade;
import com.aifuli.module.supplychain.border.fulfillment.application.singlestep.*;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentOperationMapper;
import com.aifuli.module.supplychain.border.fulfillment.domain.OperationExecutorPort;
import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService;
import com.aifuli.module.supplychain.infrastructure.security.*;
import com.aifuli.module.supplychain.interfaceapi.callback.SingleStepSupplierCallbackController;
import com.aifuli.module.supplychain.supplieradapter.metadata.*;
import com.aifuli.module.supplychain.supplieradapter.szcard.SzCardSupplierAdapter;
import com.aifuli.module.supplychain.tradecore.supply.application.MerchantQuotaService;
import com.aifuli.module.supplychain.tradecore.supply.domain.MerchantQuotaPlatform;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.mockwebserver.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.*;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import javax.net.ssl.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 从正常受理到真实本机 HTTPS、原单补查、回调去重及 MySQL 资金结果。设计见直连详细设计 §5.3。 */
class SzCardSingleStepIntegrationTest {
    @TempDir Path temp;
    @Test void originalHttpsQueryAndSignedCallbackEachSettleOnce() throws Exception {
        var fixture = new SingleStepFrozenConfigurationIntegrationTest();
        var store = temp.resolve("loopback.p12");
        String password = "fixture-only";
        var keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "localhost", "-keyalg", "RSA", "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1",
                "-keystore", store.toString(), "-storetype", "PKCS12", "-storepass", password).start();
        assertThat(keytool.waitFor()).isZero();
        var keys = KeyStore.getInstance(store.toFile(), password.toCharArray());
        var km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys, password.toCharArray());
        var tls = SSLContext.getInstance("TLS"); tls.init(km.getKeyManagers(), null, null);
        var previous = System.getProperty("javax.net.ssl.trustStore");
        var previousPassword = System.getProperty("javax.net.ssl.trustStorePassword");
        System.setProperty("javax.net.ssl.trustStore", store.toString());
        System.setProperty("javax.net.ssl.trustStorePassword", password);
        try (var server = new MockWebServer()) {
            server.useHttps(tls.getSocketFactory(), false); server.start();
            fixture.startWith(Config.class);
            var jdbc = fixture.jdbc;
            long version = jdbc.queryForObject("SELECT id FROM sc_supplier_connector_version", Long.class);
            jdbc.update("UPDATE sc_supplier_connector SET adapter_type=?", SzCardEquityV1Metadata.TYPE);
            jdbc.update("UPDATE sc_supplier_connector_version SET base_url=?,callback_path=? WHERE id=?", server.url("/").toString(), "/callbacks/suppliers/sz-card/{connectorVersionId}", version);
            jdbc.update("DELETE FROM sc_status_mapping_definition WHERE connector_version_id=?", version);
            int priority = 1;
            for (var row : new SzCardEquityV1Metadata().mappingTemplates().statusMappings()) {
                jdbc.update("INSERT INTO sc_status_mapping_definition(connector_version_id,mapping_version,external_status,external_sub_status,business_phase,fact_type,terminal_flag,priority,status,published_at,created_by,created_at) VALUES(?,1,?,?,?,?,?,?,10,NOW(3),1,NOW(3))",
                        version, row.externalStatus(), row.externalSubStatus(), row.businessPhase(), row.factType(), row.terminal() ? 1 : 0, priority++);
            }
            fixture.context.getBean(MerchantQuotaService.class).configure(new MerchantQuotaService.Configure(MerchantQuotaPlatform.SZ_CARD, "fixture", 100, 20, null, 1L, "本机直连夹具"));
            var runner = fixture.context.getBean(SingleStepFulfillmentRunner.class);
            var mvc = MockMvcBuilders.standaloneSetup(new SingleStepSupplierCallbackController(fixture.context.getBean(SingleStepCallbackApplicationService.class)))
                    .addFilters(new com.aifuli.framework.tracer.core.filter.TraceFilter()).build();
            var json = new ObjectMapper();
            for (boolean byQuery : List.of(true, false)) {
                String external = byQuery ? "SZ-Q-42" : "SZ-C-37";
                var command = FulfillmentAcceptanceIntegrationTest.request(external);
                command.getTarget().setValues(Map.of("accountType", "MOBILE", "accountValue", byQuery ? "13800138001" : "13800138002"));
                fixture.context.getBean(BuyerFulfillmentCommandFacade.class).acceptFulfillment(command);
                var op = fixture.context.getBean(FulfillmentOperationMapper.class).selectList(null).stream().max(Comparator.comparingLong(o -> o.getId())).orElseThrow();
                server.enqueue(new MockResponse().setBody(json.writeValueAsString(Map.of("retCode", "0", "orderNo", external))));
                assertThat(runner.runExecute(op.getOperationNo(), "sz-create")).isEqualTo("ACCEPTED");
                var create = server.takeRequest(2, TimeUnit.SECONDS); assertThat(create.getPath()).isEqualTo("/api/apiCharge");
                var fields = json.readTree(create.getBody().readUtf8());
                String bill = fields.get("euserOrderNo").asText();
                String path = "/callbacks/suppliers/sz-card/" + version;
                assertThat(fields.get("callbackUrl").asText()).isEqualTo("https://platform.invalid" + path);
                assertThat(jdbc.queryForObject("SELECT external_order_no FROM sc_b_order WHERE billno=?", String.class, bill)).isEqualTo(external);
                if (byQuery) {
                    jdbc.update("UPDATE sc_fulfillment_operation SET next_recover_at=DATE_SUB(NOW(3), INTERVAL 1 SECOND) WHERE id=?", op.getId());
                    server.enqueue(new MockResponse().setBody(json.writeValueAsString(Map.of("retCode", "0", "orderNo", external, "orderStatus", "success"))));
                    assertThat(runner.runRecovery(op.getOperationNo(), 1L, "sz-query")).isEqualTo("SUCCESS");
                    var query = server.takeRequest(2, TimeUnit.SECONDS); assertThat(query.getPath()).isEqualTo("/api/queryOrder");
                    assertThat(json.readTree(query.getBody().readUtf8()).get("euserOrderNo").asText()).isEqualTo(bill);
                } else {
                    String timestamp = "1695775129000";
                    String digest = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest((bill + external + "success" + timestamp + "test-secret").getBytes(StandardCharsets.UTF_8)));
                    var body = json.writeValueAsString(Map.of("euserOrderNo", bill, "orderNo", external, "orderStatus", "success", "timestamp", timestamp, "sign", digest));
                    for (int i = 0; i < 2; i++) mvc.perform(post(path).contentType("application/json").content(body)).andExpect(content().string("success"));
                }
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_account_ledger WHERE entry_type='COMMIT'", Integer.class)).isEqualTo(byQuery ? 1 : 2);
            }
            assertThat(server.getRequestCount()).isEqualTo(3);
        } finally {
            fixture.stop();
            restore("javax.net.ssl.trustStore", previous); restore("javax.net.ssl.trustStorePassword", previousPassword);
        }
    }
    private static void restore(String key, String value) { if (value == null) System.clearProperty(key); else System.setProperty(key, value); }

    @Configuration(proxyBeanMethods = false)
    @Import({SupplierCallEvidenceService.class, SingleStepCallbackApplicationService.class})
    static class Config {
        @Bean @Primary AdapterMetadataRegistry szRegistry() { return new AdapterMetadataRegistry(List.of(new QnmGameOrderV1Metadata(), new SzCardEquityV1Metadata(), new SingleStepFrozenConfigurationIntegrationTest.TestMetadata())); }
        @Bean @Primary AdapterTypeAllowList szAllowList() { return new AdapterTypeAllowList(new MockEnvironment().withProperty("aifuli.supply-chain.connector.allowed-adapter-types", "QNM_GAME_ORDER_V1,TEST_SINGLE_STEP,SZ_CARD_EQUITY_V1")); }
        @Bean @Primary SupplierEndpointPolicy localEndpoint() { return new SupplierEndpointPolicy(new MockEnvironment()) {
            @Override public void validate(String url) { assertThat(java.net.URI.create(url).getHost()).isIn("localhost", "qnm.invalid"); }
        }; }
        @Bean @Primary OperationExecutorPort szExecutor(SupplierCallEvidenceService evidence) { return new SzCardSupplierAdapter(evidence); }
    }
}
