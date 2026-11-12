package com.aifuli.module.supplychain.infrastructure.auth;

import com.aifuli.module.supplychain.integration.movie.MovieBrowseForwardService;
import com.aifuli.module.supplychain.interfaceapi.open.movie.ProjectMovieBrowseController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.BUYER_AUTH_INVALID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** 关闭认证 Filter 后仍必须由真实可信上下文拒绝全部电影入口；设计见 2026-11-06 电影查询设计 §5。 */
class ProjectMovieBrowseHttpContractTest {

    /** 仅模拟远端转发边界，HTTP 绑定与认证上下文访问器均使用真实实现。 */
    private final MovieBrowseForwardService forwarding = mock(MovieBrowseForwardService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new ProjectMovieBrowseController(new ProjectCallContextAccessorImpl(), forwarding)).build();

    /** 各合同请求的最小合法正文，用于确保失败原因来自可信上下文而不是绑定错误。 */
    private static final Map<String, String> REQUESTS = Map.of(
            "cities/list", "{}",
            "films/hot", "{\"cityCode\":\"110100\"}",
            "films/soon", "{\"cityCode\":\"110100\"}",
            "films/detail", "{\"filmCode\":\"FILM-1\"}",
            "cinemas/list", "{\"cityCode\":\"110100\"}",
            "cinemas/detail", "{\"cinemaCode\":\"CINEMA-1\"}",
            "cinemas/schedules", "{\"cinemaCode\":\"CINEMA-1\",\"showDate\":\"2026-11-07\"}",
            "films/shows", "{\"cityCode\":\"110100\",\"filmCode\":\"FILM-1\",\"showDate\":\"2026-11-07\"}");

    @AfterEach
    void clearContext() {
        ProjectAuthContextHolder.clear();
    }

    /** 不安装 Filter，模拟 auth.enabled=false；外部普通头不能补齐可信项目。 */
    @Test
    void allEightEndpointsFailClosedWithoutAuthenticationFilter() {
        REQUESTS.forEach((suffix, body) -> {
            Throwable failure = catchThrowable(() -> mvc.perform(post("/open-api/movie/v1/" + suffix)
                    .contentType(MediaType.APPLICATION_JSON).content(body)
                    .header("projectId", "1").header("X-Project-Id", "1")
                    .header("X-Movie-Browse-Token", "external-token-must-not-be-used")));
            assertThat(failure).as(suffix).hasRootCauseInstanceOf(com.aifuli.framework.common.exception.ServiceException.class);
            assertThat(((com.aifuli.framework.common.exception.ServiceException) rootCause(failure)).getCode())
                    .isEqualTo(BUYER_AUTH_INVALID.getCode());
        });
        verifyNoInteractions(forwarding);
    }

    /** 包括只含空白的非空 query 均拒绝，不得被当作无筛选请求。 */
    @Test
    void allEightEndpointsRejectAnyNonEmptyQueryBeforeForwarding() {
        REQUESTS.forEach((suffix, body) -> {
            for (String query : new String[]{"cityCode=110100", " "}) {
                Throwable failure = catchThrowable(() -> mvc.perform(post("/open-api/movie/v1/" + suffix)
                        .with(request -> { request.setQueryString(query); return request; })
                        .contentType(MediaType.APPLICATION_JSON).content(body)));
                assertThat(failure).as(suffix).hasRootCauseInstanceOf(com.aifuli.framework.common.exception.ServiceException.class);
                assertThat(((com.aifuli.framework.common.exception.ServiceException) rootCause(failure)).getCode())
                        .isEqualTo(400);
            }
        });
        verifyNoInteractions(forwarding);
    }

    /** 取实际根因以验证业务拒绝码，避免把 JSON 绑定失败误当鉴权通过。 */
    private static Throwable rootCause(Throwable failure) {
        while (failure.getCause() != null) { failure = failure.getCause(); }
        return failure;
    }
}
