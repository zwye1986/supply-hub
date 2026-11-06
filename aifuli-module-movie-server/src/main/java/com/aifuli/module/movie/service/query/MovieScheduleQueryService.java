package com.aifuli.module.movie.service.query;

import com.aifuli.framework.common.pojo.PageResult;
import com.aifuli.module.movie.api.dto.MovieBrowseDTO.CinemaDetailRequest;
import com.aifuli.module.movie.api.dto.MovieBrowseDTO.CinemaView;
import com.aifuli.module.movie.api.dto.MovieBrowseDTO.CinemaScheduleRequest;
import com.aifuli.module.movie.api.dto.MovieBrowseDTO.FilmShowRequest;
import com.aifuli.module.movie.api.dto.MovieBrowseDTO.ScheduleView;
import com.aifuli.module.movie.dal.dataobject.mysql.MovieCinemaDO;
import com.aifuli.module.movie.dal.dataobject.mysql.MovieCityDO;
import com.aifuli.module.movie.dal.mongo.MovieBrowseScheduleRepository;
import org.springframework.stereotype.Service;

import static com.aifuli.framework.common.exception.enums.GlobalErrorCodeConstants.BAD_REQUEST;
import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;

/**
 * 影院与影片两个浏览入口共享主数据可见性及逻辑场次聚合，禁止由用户指定供货账号。
 * 设计：docs/superpowers/specs/2026-11-06-movie-toc-query-design.md#4-在售读取与逻辑场次聚合
 */
@Service
public class MovieScheduleQueryService {
    /** 主数据详情校验复用同一套上架、营业、城市启用语义。 */
    private final MovieCatalogQueryService catalog;
    /** 唯一的在售场次与最低展示价读取入口。 */
    private final MovieBrowseScheduleRepository schedules;

    /** 注入电影模块内的只读查询服务，不访问其它进程的表。 */
    public MovieScheduleQueryService(MovieCatalogQueryService catalog, MovieBrowseScheduleRepository schedules) {
        this.catalog = catalog;
        this.schedules = schedules;
    }

    /** 按影院和日期查询，可进一步筛选影片；影院所属城市停用时不可见。 */
    public PageResult<ScheduleView> cinemaSchedules(CinemaScheduleRequest request) {
        CinemaView cinema = catalog.cinemaDetail(new CinemaDetailRequest(request.cinemaCode()));
        if (request.filmCode() != null) {
            catalog.requireFilm(request.filmCode());
        }
        return schedules.schedules(cinema.cityCode(), cinema.cinemaCode(), request.filmCode(), request.showDate(),
                request.pageNo(), request.pageSize());
    }

    /** 按城市、影片、日期找场次；限定影院必须属于所选城市，不能静默忽略矛盾条件。 */
    public PageResult<ScheduleView> filmShows(FilmShowRequest request) {
        MovieCityDO city = catalog.requireCity(request.cityCode());
        catalog.requireFilm(request.filmCode());
        if (request.cinemaCode() != null) {
            MovieCinemaDO cinema = catalog.requireCinema(request.cinemaCode());
            if (!city.getId().equals(cinema.getStandardCityId())) {
                throw exception(BAD_REQUEST);
            }
        }
        return schedules.schedules(request.cityCode(), request.cinemaCode(), request.filmCode(), request.showDate(),
                request.pageNo(), request.pageSize());
    }
}
