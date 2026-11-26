package com.aifuli.module.supplychain.interfaceapi.open.yangshipin;

import com.aifuli.module.supplychain.border.scenicticket.application.ScenicTicketLifecycle;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class YangshipinProtocolContractTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final YangshipinProtocolAssembler assembler = new YangshipinProtocolAssembler(mapper);

    @Test
    void serializesStatusEnvelopeAndNestedSnakeCaseWithoutFrameworkFields() throws Exception {
        var price = new ScenicCatalog.Price("PRICE-A", "成人票", 6000L, 100);
        var session = new ScenicCatalog.Session("SESSION-A", "下午场", "备注",
                LocalDateTime.of(2026, 12, 1, 12, 0), LocalDateTime.of(2026, 12, 1, 18, 0), List.of(price));
        var product = new ScenicCatalog.Product("REP-A", "门票", "image", "介绍", "须知", 1, 1,
                LocalDateTime.of(2026, 1, 1, 0, 0), LocalDateTime.of(2027, 1, 1, 0, 0),
                List.of(new ScenicCatalog.DateSessions(LocalDate.of(2026, 12, 1), List.of(session))));
        var site = new ScenicCatalog.Site("SCENIC-A", "景区", "image", "CITY", "城市", "地址", "介绍",
                "[\"须知\"]", "60", "说明", LocalDateTime.of(2026, 1, 1, 0, 0),
                LocalDateTime.of(2027, 1, 1, 0, 0), List.of(product));
        var response = YangshipinResponse.success(assembler.catalog(new ScenicCatalog(List.of(site))));
        var json = mapper.writeValueAsString(response);
        assertThat(json).contains("\"status\":200", "\"project_id\":\"SCENIC-A\"", "\"repertoire_id\":\"REP-A\"",
                "\"sessions\"", "\"items\"", "\"session_id\":\"SESSION-A\"", "\"price_id\":\"PRICE-A\"",
                "\"price\":6000", "\"ticket_notice\":[\"须知\"]");
        assertThat(json).doesNotContain("\"code\"", "\"msg\"");
        assertThat(mapper.writeValueAsString(YangshipinResponse.success())).isEqualTo("{\"status\":200,\"message\":\"成功\"}");
        assertThat(assembler.orderInfo(new ScenicTicketLifecycle.OrderView("ORDER", "ELECTRONIC", 3,
                List.of(new ScenicTicketLifecycle.TicketView("T1", "PRICE-A", 6000L, "QR", "1")))))
                .containsEntry("order_info", Map.of("order_no", "ORDER", "electronic_code", "ELECTRONIC", "status", 3))
                .extractingByKey("ticket_info").asList().hasSize(1);
    }

    @Test
    void emptyAuthorizedCatalogReturnsEmptyCollection() {
        assertThat(assembler.catalog(new ScenicCatalog(List.of()))).isEqualTo(Map.of("total", 0, "items", List.of()));
    }

    @Test
    void lockRequestPreservesExactAmountAndVisitorFields() throws Exception {
        var request = mapper.readValue("""
                {"project_id":"SCENIC","repertoire_id":"REP","session_id":"SESSION","price_id":"PRICE",
                 "quantity":2,"amount":12000.5,"pay_order_no":"YSP","visitor_infos":[
                 {"name":"甲","mobile":"13800000000","credentials":"ID","credentials_type":"idcard"},
                 {"name":"乙","mobile":"13900000000","credentials":"ID2","credentials_type":"passport"}]}
                """, YangshipinLockRequest.class);
        assertThat(request.amount().toPlainString()).isEqualTo("12000.5");
        assertThat(request.toDomain().visitors()).hasSize(2);
        assertThat(request.toDomain().visitors().getFirst().credentialsType()).isEqualTo("idcard");
    }
}
