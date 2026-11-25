package com.aifuli.module.supplychain.interfaceapi.open.yangshipin;

import com.aifuli.module.supplychain.border.scenicticket.application.ScenicTicketLifecycle;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicCatalog;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/** 对外协议组装器；展示时间以协议秒级Unix时间戳输出。 */
@Component
@RequiredArgsConstructor
public class YangshipinProtocolAssembler {
    private static final ZoneId DATABASE_ZONE = ZoneId.of("Asia/Shanghai");
    private final ObjectMapper objectMapper;

    public Map<String, Object> catalog(ScenicCatalog catalog) {
        List<Map<String, Object>> items = catalog.items().stream().map(site -> Map.<String, Object>ofEntries(
                Map.entry("project_id", site.scenicCode()), Map.entry("name", site.name()),
                Map.entry("image", site.image()), Map.entry("city_id", site.cityId()),
                Map.entry("city_name", site.cityName()), Map.entry("city_address", site.cityAddress()),
                Map.entry("project_desc", site.projectDesc()), Map.entry("ticket_notice", notices(site.ticketNotice())),
                Map.entry("price_min", site.priceMin()), Map.entry("price_info", site.priceInfo()),
                Map.entry("start_time", epoch(site.startTime())), Map.entry("end_time", epoch(site.endTime())),
                Map.entry("repertoire", site.repertoire().stream().map(this::product).toList())
        )).toList();
        return Map.of("total", items.size(), "items", items);
    }

    private Map<String, Object> product(ScenicCatalog.Product product) {
        return Map.ofEntries(Map.entry("repertoire_id", product.repertoireCode()), Map.entry("name", product.name()),
                Map.entry("image", product.image()), Map.entry("repertoire_desc", product.repertoireDesc()),
                Map.entry("repertoire_notice", product.repertoireNotice()), Map.entry("use_mode", product.useMode()),
                Map.entry("ticket_mode", product.ticketMode()), Map.entry("start_time", epoch(product.startTime())),
                Map.entry("end_time", epoch(product.endTime())), Map.entry("sessions", product.sessions().stream()
                        .map(date -> Map.of("date", date.date().toString(), "items", date.items().stream()
                                .map(this::session).toList())).toList()));
    }

    private Map<String, Object> session(ScenicCatalog.Session session) {
        return Map.ofEntries(Map.entry("session_id", session.sessionCode()), Map.entry("name", session.name()),
                Map.entry("drama_remark", session.dramaRemark()), Map.entry("start_time", epoch(session.startTime())),
                Map.entry("end_time", epoch(session.endTime())), Map.entry("prices", session.prices().stream()
                        .map(price -> Map.<String, Object>of("price_id", price.priceCode(), "name", price.name(),
                                "price", price.price(), "total", price.total())).toList()));
    }

    public Map<String, Object> lock(String orderNo) {
        return Map.of("order_no", orderNo);
    }

    public Map<String, Object> orderInfo(ScenicTicketLifecycle.OrderView view) {
        var order = Map.<String, Object>of("order_no", view.orderNo(), "electronic_code", view.electronicCode(),
                "status", view.status());
        var tickets = view.tickets().stream().map(ticket -> Map.<String, Object>of("id", ticket.id(),
                "price_id", ticket.priceCode(), "price", ticket.price(), "code_image", ticket.codeImage(),
                "ticket_status", ticket.status())).toList();
        return Map.of("order_info", order, "ticket_info", tickets);
    }

    private List<Object> notices(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() { });
        } catch (Exception exception) {
            throw new IllegalStateException("景区购票须知不是有效JSON数组", exception);
        }
    }

    private static long epoch(java.time.LocalDateTime time) {
        return time.atZone(DATABASE_ZONE).toEpochSecond();
    }
}
