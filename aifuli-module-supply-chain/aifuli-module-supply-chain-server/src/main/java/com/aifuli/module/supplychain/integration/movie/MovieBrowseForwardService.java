package com.aifuli.module.supplychain.integration.movie;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.framework.common.exception.enums.GlobalErrorCodeConstants;
import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.framework.common.pojo.PageResult;
import com.aifuli.module.movie.api.MovieBrowseApi;
import com.aifuli.module.movie.api.dto.MovieBrowseDTO.*;
import com.aifuli.module.supplychain.infrastructure.security.ProjectCallContextAccessor.ProjectContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.function.Supplier;
import java.util.UUID;

import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.aifuli.module.supplychain.api.auth.ProjectAuthOperations.*;

/**
 * 电影只读 RPC 转发：只使用独立服务令牌，不接收或转发外部 HMAC 凭证。
 * 设计见 docs/superpowers/specs/2026-11-06-movie-toc-query-design.md §5。
 */
@Slf4j
@Service
public class MovieBrowseForwardService {

    /** 显式注册的共享浏览 API，不依赖电影实现或电影数据库。 */
    private final MovieBrowseApi api;
    /** 独立内部凭据，禁止写入日志、异常消息或业务响应。 */
    private final String rpcToken;

    /** 两进程注入同一独立令牌，HTTPS 在电影接收端强制执行。 */
    public MovieBrowseForwardService(MovieBrowseApi api, @Value("${movie.browse.rpc-token:}") String rpcToken) {
        this.api = api;
        this.rpcToken = rpcToken;
    }

    /** 查询启用城市。 */
    public List<CityView> cities(ProjectContext context, EmptyRequest request) {
        return call(context, MOVIE_CITY_LIST, () -> api.cities(rpcToken, request));
    }

    /** 查询城市热映影片。 */
    public PageResult<FilmView> hotFilms(ProjectContext context, FilmListRequest request) {
        return call(context, MOVIE_FILM_HOT_LIST, () -> api.hotFilms(rpcToken, request));
    }

    /** 查询城市待映影片。 */
    public PageResult<FilmView> soonFilms(ProjectContext context, FilmListRequest request) {
        return call(context, MOVIE_FILM_SOON_LIST, () -> api.soonFilms(rpcToken, request));
    }

    /** 查询影片详情。 */
    public FilmView filmDetail(ProjectContext context, FilmDetailRequest request) {
        return call(context, MOVIE_FILM_DETAIL, () -> api.filmDetail(rpcToken, request));
    }

    /** 查询营业影院。 */
    public PageResult<CinemaView> cinemas(ProjectContext context, CinemaListRequest request) {
        return call(context, MOVIE_CINEMA_LIST, () -> api.cinemas(rpcToken, request));
    }

    /** 查询影院详情。 */
    public CinemaView cinemaDetail(ProjectContext context, CinemaDetailRequest request) {
        return call(context, MOVIE_CINEMA_DETAIL, () -> api.cinemaDetail(rpcToken, request));
    }

    /** 查询影院在售排期。 */
    public PageResult<ScheduleView> cinemaSchedules(ProjectContext context, CinemaScheduleRequest request) {
        return call(context, MOVIE_CINEMA_SCHEDULE_LIST, () -> api.cinemaSchedules(rpcToken, request));
    }

    /** 查询影片在售场次。 */
    public PageResult<ScheduleView> filmShows(ProjectContext context, FilmShowRequest request) {
        return call(context, MOVIE_FILM_SHOW_LIST, () -> api.filmShows(rpcToken, request));
    }

    /**
     * 每次外呼记录请求与唯一终结摘要；不输出令牌、自由文本或异常正文。
     * 原始异常仅保留在因果链，外部只接收封闭错误消息，任何故障都不能转换为空成功。
     */
    private <T> T call(ProjectContext context, String operation, Supplier<CommonResult<T>> invocation) {
        long started = System.nanoTime();
        String callId = UUID.randomUUID().toString();
        log.info("[movieBrowseRpc][电影查询请求] remoteSystem=movie-server, remoteAction={}, callId={}, attempt=1, projectId={}",
                operation, callId, context.projectId());
        try {
            // 空配置允许中台其它功能启动；电影调用始终先失败关闭，且不产生出站请求。
            if (rpcToken == null || rpcToken.isBlank() || rpcToken.length() < 32 || rpcToken.length() > 512) {
                throw exception(GlobalErrorCodeConstants.ERROR_CONFIGURATION);
            }
            CommonResult<T> result = invocation.get();
            if (result == null) {
                throw exception(GlobalErrorCodeConstants.INTERNAL_SERVER_ERROR);
            }
            T data = result.getCheckedData();
            if (data == null) {
                throw exception(GlobalErrorCodeConstants.INTERNAL_SERVER_ERROR);
            }
            log.info("[movieBrowseRpc][电影查询响应] remoteSystem=movie-server, remoteAction={}, callId={}, attempt=1, projectId={}, remoteCode={}, outcome=SUCCESS, elapsedMs={}",
                    operation, callId, context.projectId(), result.getCode(), (System.nanoTime() - started) / 1_000_000);
            return data;
        } catch (RuntimeException failure) {
            log.warn("[movieBrowseRpc][电影查询失败] remoteSystem=movie-server, remoteAction={}, callId={}, attempt=1, projectId={}, errorType={}, elapsedMs={}",
                    operation, callId, context.projectId(), failure.getClass().getName(),
                    (System.nanoTime() - started) / 1_000_000);
            // 对外保留参数与不存在语义；其它下游错误统一封闭，避免回显内部配置或第三方正文。
            var error = GlobalErrorCodeConstants.INTERNAL_SERVER_ERROR;
            if (failure instanceof ServiceException serviceFailure) {
                if (GlobalErrorCodeConstants.BAD_REQUEST.getCode().equals(serviceFailure.getCode())) {
                    error = GlobalErrorCodeConstants.BAD_REQUEST;
                } else if (GlobalErrorCodeConstants.NOT_FOUND.getCode().equals(serviceFailure.getCode())) {
                    error = GlobalErrorCodeConstants.NOT_FOUND;
                } else if (GlobalErrorCodeConstants.ERROR_CONFIGURATION.getCode().equals(serviceFailure.getCode())) {
                    error = GlobalErrorCodeConstants.ERROR_CONFIGURATION;
                }
            }
            ServiceException safeFailure = exception(error);
            safeFailure.initCause(failure);
            throw safeFailure;
        }
    }
}
