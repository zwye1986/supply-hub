package com.aifuli.module.supplychain.interfaceapi.open.movie;

import com.aifuli.framework.common.exception.enums.GlobalErrorCodeConstants;
import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.framework.common.pojo.PageResult;
import com.aifuli.module.movie.api.dto.MovieBrowseDTO.*;
import com.aifuli.module.supplychain.infrastructure.security.ProjectCallContextAccessor;
import com.aifuli.module.supplychain.infrastructure.security.ProjectCallContextAccessor.ProjectContext;
import com.aifuli.module.supplychain.integration.movie.MovieBrowseForwardService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.aifuli.module.supplychain.api.auth.ProjectAuthOperations.*;

/**
 * 项目 HMAC 电影浏览入口；参数只来自已签名 JSON 正文，不接受 query string。
 * 每个操作读取精确可信上下文，认证关闭时也不会放行业务。
 * 设计见 docs/superpowers/specs/2026-11-06-movie-toc-query-design.md §2、§5。
 */
@RestController
@RequestMapping(value = MOVIE_PATH, consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
public class ProjectMovieBrowseController {

    /** 只读取验签链构造的项目身份，禁止从请求参数推断项目。 */
    private final ProjectCallContextAccessor contextAccessor;
    /** 查询只通过电影共享 RPC，禁止读取电影数据库或实现类。 */
    private final MovieBrowseForwardService forwardService;

    /** 启用城市列表。 */
    @PostMapping("/cities/list")
    public CommonResult<List<CityView>> cities(HttpServletRequest http, @Valid @RequestBody EmptyRequest request) {
        return CommonResult.success(forwardService.cities(context(http, MOVIE_CITY_LIST), request));
    }

    /** 城市热映影片分页。 */
    @PostMapping("/films/hot")
    public CommonResult<PageResult<FilmView>> hotFilms(HttpServletRequest http,
                                                      @Valid @RequestBody FilmListRequest request) {
        return CommonResult.success(forwardService.hotFilms(context(http, MOVIE_FILM_HOT_LIST), request));
    }

    /** 城市待映影片分页。 */
    @PostMapping("/films/soon")
    public CommonResult<PageResult<FilmView>> soonFilms(HttpServletRequest http,
                                                       @Valid @RequestBody FilmListRequest request) {
        return CommonResult.success(forwardService.soonFilms(context(http, MOVIE_FILM_SOON_LIST), request));
    }

    /** 影片详情。 */
    @PostMapping("/films/detail")
    public CommonResult<FilmView> filmDetail(HttpServletRequest http,
                                              @Valid @RequestBody FilmDetailRequest request) {
        return CommonResult.success(forwardService.filmDetail(context(http, MOVIE_FILM_DETAIL), request));
    }

    /** 营业影院分页。 */
    @PostMapping("/cinemas/list")
    public CommonResult<PageResult<CinemaView>> cinemas(HttpServletRequest http,
                                                         @Valid @RequestBody CinemaListRequest request) {
        return CommonResult.success(forwardService.cinemas(context(http, MOVIE_CINEMA_LIST), request));
    }

    /** 影院详情。 */
    @PostMapping("/cinemas/detail")
    public CommonResult<CinemaView> cinemaDetail(HttpServletRequest http,
                                                  @Valid @RequestBody CinemaDetailRequest request) {
        return CommonResult.success(forwardService.cinemaDetail(context(http, MOVIE_CINEMA_DETAIL), request));
    }

    /** 影院在售排期分页。 */
    @PostMapping("/cinemas/schedules")
    public CommonResult<PageResult<ScheduleView>> cinemaSchedules(HttpServletRequest http,
                                                                  @Valid @RequestBody CinemaScheduleRequest request) {
        return CommonResult.success(forwardService.cinemaSchedules(context(http, MOVIE_CINEMA_SCHEDULE_LIST), request));
    }

    /** 城市影片在售场次分页。 */
    @PostMapping("/films/shows")
    public CommonResult<PageResult<ScheduleView>> filmShows(HttpServletRequest http,
                                                            @Valid @RequestBody FilmShowRequest request) {
        return CommonResult.success(forwardService.filmShows(context(http, MOVIE_FILM_SHOW_LIST), request));
    }

    /** 即使关闭 Filter，也必须读取到精确电影操作认证快照；任意非空 query 均拒绝。 */
    private ProjectContext context(HttpServletRequest http, String operation) {
        if (http.getQueryString() != null && !http.getQueryString().isEmpty()) {
            throw exception(GlobalErrorCodeConstants.BAD_REQUEST);
        }
        return contextAccessor.requireMovieContext(operation);
    }
}
