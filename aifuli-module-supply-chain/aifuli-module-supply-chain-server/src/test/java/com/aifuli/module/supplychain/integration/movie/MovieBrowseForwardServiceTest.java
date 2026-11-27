package com.aifuli.module.supplychain.integration.movie;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.module.movie.api.MovieBrowseApi;
import com.aifuli.module.movie.api.dto.MovieBrowseDTO.EmptyRequest;
import com.aifuli.module.supplychain.infrastructure.security.ProjectCallContextAccessor.ProjectContext;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** 真实转发服务验证独立令牌、封闭失败与因果保留；设计见 2026-11-06 电影查询设计 §5。 */
class MovieBrowseForwardServiceTest {

    /** 内部令牌仅作为显式 RPC 首参，外部凭据不属于转发接口。 */
    private static final String TOKEN = "internal-movie-token-32-characters-minimum";
    private final MovieBrowseApi api = mock(MovieBrowseApi.class);
    private final ProjectContext context = new ProjectContext(1L);
    private final EmptyRequest request = new EmptyRequest();
    private final MovieBrowseForwardService service = new MovieBrowseForwardService(api, TOKEN);


    /** 配置缺失/长度越界在外呼前失败关闭，禁止静默返回空结果。 */
    @Test
    void rejectsInvalidTokenBeforeRpc() {
        for (String token : java.util.Arrays.asList(null, "", " ".repeat(32), "x".repeat(31), "x".repeat(513))) {
            assertThatThrownBy(() -> new MovieBrowseForwardService(api, token).cities(context, request))
                    .isInstanceOf(ServiceException.class).hasFieldOrPropertyWithValue("code", 502);
        }
        verifyNoInteractions(api);
    }

    /** 两个有效令牌边界都允许发送，由电影接收端做独立匹配。 */
    @Test
    void acceptsBothTokenLengthBoundaries() {
        for (String token : List.of("x".repeat(32), "x".repeat(512))) {
            when(api.cities(token, request)).thenReturn(CommonResult.success(List.of()));
            assertThat(new MovieBrowseForwardService(api, token).cities(context, request)).isEmpty();
            verify(api).cities(token, request);
        }
    }

    /** 远端参数/不存在错误保持业务语义，但远端自由文本不得穿透外部。 */
    @Test
    void preservesSafeBusinessCodesWithoutEchoingRemoteMessage() {
        for (int code : new int[]{400, 404, 502}) {
            when(api.cities(TOKEN, request)).thenReturn(CommonResult.error(code, "secret-token-and-internal-account"));
            assertThatThrownBy(() -> service.cities(context, request))
                    .isInstanceOf(ServiceException.class).hasFieldOrPropertyWithValue("code", code)
                    .hasMessageNotContaining("secret-token-and-internal-account")
                    .hasCauseInstanceOf(ServiceException.class);
        }
    }

    /** 网络/解码故障不变成空成功，安全异常保留原始因果。 */
    @Test
    void wrapsTransportFailureWithoutLosingCauseOrLeakingMessage() {
        RuntimeException transport = new IllegalStateException("sensitive-remote-body");
        when(api.cities(TOKEN, request)).thenThrow(transport);
        assertThatThrownBy(() -> service.cities(context, request))
                .isInstanceOf(ServiceException.class).hasFieldOrPropertyWithValue("code", 500)
                .hasMessageNotContaining("sensitive-remote-body").hasCause(transport);
    }

    /** 空信封或空成功数据也是上游故障，不能伪造空目录。 */
    @Test
    void rejectsMissingEnvelopeAndMissingSuccessfulData() {
        when(api.cities(TOKEN, request)).thenReturn(null);
        assertThatThrownBy(() -> service.cities(context, request))
                .isInstanceOf(ServiceException.class).hasFieldOrPropertyWithValue("code", 500);
        when(api.cities(TOKEN, request)).thenReturn(CommonResult.success(null));
        assertThatThrownBy(() -> service.cities(context, request))
                .isInstanceOf(ServiceException.class).hasFieldOrPropertyWithValue("code", 500);
    }
}
