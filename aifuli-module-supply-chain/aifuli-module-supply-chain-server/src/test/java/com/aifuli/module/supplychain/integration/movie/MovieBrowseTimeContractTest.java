package com.aifuli.module.supplychain.integration.movie;

import com.aifuli.framework.jackson.config.AifuliJacksonAutoConfiguration;
import com.aifuli.module.movie.api.dto.MovieBrowseDTO.ScheduleView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 电影 ISO 时间必须覆盖中台全局 EpochMillis 默认，防止 Feign 静默解析出1970年场次。
 * 设计：docs/superpowers/specs/2026-11-06-movie-toc-query-design.md#2-对外-http-合同
 */
class MovieBrowseTimeContractTest {
    /** 使用实际共享 Jackson 定制验证协议往返，不更改进程默认时区，保证全套测试隔离。 */
    @Test
    void movieTimesRoundTripAsIsoStringsUnderSharedTimestampDefaults() throws Exception {
        Jackson2ObjectMapperBuilder builder = Jackson2ObjectMapperBuilder.json();
        new AifuliJacksonAutoConfiguration().ldtEpochMillisCustomizer().customize(builder);
        ObjectMapper mapper = builder.build();
        LocalDateTime showTime = LocalDateTime.of(2026, 11, 6, 12, 0, 0, 123_000_000);
        ScheduleView expected = new ScheduleView("logical-show", "110100", "11010101", "测试影院",
                "001100012023", "测试影片", null, "1号厅", "国语2D", LocalDate.of(2026, 11, 6),
                showTime, showTime.plusHours(2), showTime.minusMinutes(45), new BigDecimal("38.00"));

        String wire = mapper.writeValueAsString(expected);
        JsonNode json = mapper.readTree(wire);
        assertThat(json.get("showTime").isTextual()).isTrue();
        assertThat(json.get("showTime").textValue()).isEqualTo("2026-11-06T12:00:00.123");
        assertThat(json.get("showDate").textValue()).isEqualTo("2026-11-06");
        assertThat(mapper.readValue(wire, ScheduleView.class)).isEqualTo(expected);
    }
}
