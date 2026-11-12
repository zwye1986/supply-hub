package com.aifuli.module.movie.api;

import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.framework.common.pojo.PageResult;
import com.aifuli.module.movie.api.dto.MovieBrowseDTO.*;
import com.aifuli.module.movie.service.query.MovieCatalogQueryService;
import com.aifuli.module.movie.service.query.MovieScheduleQueryService;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 中台认证后的电影供给 RPC，只委派电影模块查询服务，不返回供应商私有数据。
 * 入站认证由 MovieSecurityConfiguration 的精确 POST 路径和专用令牌共同保护。
 * 设计：docs/superpowers/specs/2026-11-06-movie-toc-query-design.md#5-内部-rpc-与安全
 */
@RestController
@Validated
public class MovieBrowseApiImpl implements MovieBrowseApi {
    /** 城市、影片与影院主数据查询。 */
    private final MovieCatalogQueryService catalog;
    /** 共用在售过滤与最低展示价的场次查询。 */
    private final MovieScheduleQueryService schedules;

    /** 只装配电影本进程的只读服务。 */
    public MovieBrowseApiImpl(MovieCatalogQueryService catalog, MovieScheduleQueryService schedules) {
        this.catalog = catalog;
        this.schedules = schedules;
    }

    /** 已开通的标准城市。 */
    @Override
    public CommonResult<List<CityView>> cities(String token, EmptyRequest request) {
        return CommonResult.success(catalog.cities());
    }

    /** 城市中有在售场次的热映影片。 */
    @Override
    public CommonResult<PageResult<FilmView>> hotFilms(String token, FilmListRequest request) {
        return CommonResult.success(catalog.hotFilms(request));
    }

    /** 待映主数据不要求已经排片。 */
    @Override
    public CommonResult<PageResult<FilmView>> soonFilms(String token, FilmListRequest request) {
        return CommonResult.success(catalog.soonFilms(request));
    }

    /** 上架影片详情。 */
    @Override
    public CommonResult<FilmView> filmDetail(String token, FilmDetailRequest request) {
        return CommonResult.success(catalog.filmDetail(request));
    }

    /** 城市营业影院及可选影片/日期筛选。 */
    @Override
    public CommonResult<PageResult<CinemaView>> cinemas(String token, CinemaListRequest request) {
        return CommonResult.success(catalog.cinemas(request));
    }

    /** 城市启用且正常营业的影院详情。 */
    @Override
    public CommonResult<CinemaView> cinemaDetail(String token, CinemaDetailRequest request) {
        return CommonResult.success(catalog.cinemaDetail(request));
    }

    /** 按影院和放映日期分页查询逻辑场次。 */
    @Override
    public CommonResult<PageResult<ScheduleView>> cinemaSchedules(String token, CinemaScheduleRequest request) {
        return CommonResult.success(schedules.cinemaSchedules(request));
    }

    /** 按城市、影片和放映日期分页查询逻辑场次。 */
    @Override
    public CommonResult<PageResult<ScheduleView>> filmShows(String token, FilmShowRequest request) {
        return CommonResult.success(schedules.filmShows(request));
    }
}
