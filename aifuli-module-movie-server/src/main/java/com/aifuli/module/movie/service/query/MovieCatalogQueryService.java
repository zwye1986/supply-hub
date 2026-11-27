package com.aifuli.module.movie.service.query;

import com.aifuli.framework.common.pojo.PageResult;
import com.aifuli.module.movie.api.dto.MovieBrowseDTO.*;
import com.aifuli.module.movie.dal.dataobject.mysql.MovieCinemaDO;
import com.aifuli.module.movie.dal.dataobject.mysql.MovieCityDO;
import com.aifuli.module.movie.dal.dataobject.mysql.MovieFilmDO;
import com.aifuli.module.movie.dal.mongo.MovieBrowseScheduleRepository;
import com.aifuli.module.movie.dal.mysql.MovieCinemaMapper;
import com.aifuli.module.movie.dal.mysql.MovieCityMapper;
import com.aifuli.module.movie.dal.mysql.MovieFilmMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.aifuli.framework.common.exception.enums.GlobalErrorCodeConstants.NOT_FOUND;
import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.invalidParamException;
import static com.aifuli.module.movie.enums.MovieDataStatus.ENABLED;
import static com.aifuli.module.movie.enums.MovieDataStatus.NOW_SHOWING;
import static com.aifuli.module.movie.enums.MovieDataStatus.PRESELL;

/**
 * 城市、影片与影院的只读主数据查询及排期查询共用的可见性校验。
 * 设计：docs/superpowers/specs/2026-11-06-movie-toc-query-design.md §2、§3、§4。
 */
@Service
@Validated
@RequiredArgsConstructor
public class MovieCatalogQueryService {

    /** 每条 SQL 最多绑定500个在售业务编码，避免城市供给扩大后产生超大 IN。 */
    private static final int CODE_BATCH_SIZE = 500;

    /** 标准城市数据读取。 */
    private final MovieCityMapper cityMapper;
    /** 标准影片数据读取。 */
    private final MovieFilmMapper filmMapper;
    /** 标准影院数据读取。 */
    private final MovieCinemaMapper cinemaMapper;
    /** 当前有效在售编码来源，配置或存储故障直接向上抛出。 */
    private final MovieBrowseScheduleRepository scheduleRepository;

    /** 仅返回启用城市，按热门优先、首字母、城市编码稳定排序。 */
    public List<CityView> cities() {
        return cityMapper.selectList(Wrappers.<MovieCityDO>lambdaQuery()
                        .select(MovieCityDO::getCityCode, MovieCityDO::getCityName, MovieCityDO::getPinYin,
                                MovieCityDO::getFirstLetter, MovieCityDO::getIsHot)
                        .eq(MovieCityDO::getStatus, ENABLED)
                        .orderByDesc(MovieCityDO::getIsHot)
                        .orderByAsc(MovieCityDO::getFirstLetter, MovieCityDO::getCityCode))
                .stream().map(city -> new CityView(city.getCityCode(), city.getCityName(), city.getPinYin(),
                        city.getFirstLetter(), city.getIsHot())).toList();
    }

    /** 热映必须有当前有效在售排期，影片编码升序分页；设计见 §3。 */
    public PageResult<FilmView> hotFilms(@Valid FilmListRequest request) {
        requireCity(request.cityCode());
        return pageByCodes(filmMapper, scheduleRepository.filmCodes(request.cityCode()),
                codes -> filmQuery(request, NOW_SHOWING).in(MovieFilmDO::getFilmCode, codes),
                MovieFilmDO::getFilmCode, MovieCatalogQueryService::filmView,
                request.pageNo(), request.pageSize());
    }

    /** 待映仅读上架 PRESELL 主数据，保留尚未排片的影片；设计见 §3。 */
    public PageResult<FilmView> soonFilms(@Valid FilmListRequest request) {
        requireCity(request.cityCode());
        return page(filmMapper, () -> filmQuery(request, PRESELL), MovieFilmDO::getFilmCode,
                MovieCatalogQueryService::filmView, request.pageNo(), request.pageSize());
    }

    /** 下架或不存在的影片详情均返回 NOT_FOUND。 */
    public FilmView filmDetail(@Valid FilmDetailRequest request) {
        return filmView(requireFilm(request.filmCode()));
    }

    /** 影院按标准编码升序分页，指定影片时以当前在售排期限定范围。 */
    public PageResult<CinemaView> cinemas(@Valid CinemaListRequest request) {
        // 日期不能脱离影片单独使用，避免把调用方筛选条件静默忽略；设计见 §2。
        boolean hasFilm = request.filmCode() != null;
        if (request.showDate() != null && !hasFilm) {
            throw invalidParamException("指定放映日期时必须同时指定影片编码");
        }
        MovieCityDO city = requireCity(request.cityCode());
        if (hasFilm) {
            requireFilm(request.filmCode());
            return pageByCodes(cinemaMapper,
                    scheduleRepository.cinemaCodes(request.cityCode(), request.filmCode(), request.showDate()),
                    codes -> cinemaQuery(request, city).in(MovieCinemaDO::getCinemaCode, codes),
                    MovieCinemaDO::getCinemaCode, cinema -> cinemaView(cinema, city),
                    request.pageNo(), request.pageSize());
        }
        return page(cinemaMapper, () -> cinemaQuery(request, city), MovieCinemaDO::getCinemaCode,
                cinema -> cinemaView(cinema, city), request.pageNo(), request.pageSize());
    }

    /** 影院及其所属城市均须启用，响应城市名称取当前标准城市主数据。 */
    public CinemaView cinemaDetail(@Valid CinemaDetailRequest request) {
        MovieCinemaDO cinema = findCinema(request.cinemaCode());
        return cinemaView(cinema, requireEnabledCity(cinema.getStandardCityId()));
    }

    /** 按业务编码返回启用城市，供 RPC 与排期查询共用。 */
    public MovieCityDO requireCity(String cityCode) {
        requireCode(cityCode, "城市编码");
        MovieCityDO city = cityMapper.selectOne(Wrappers.<MovieCityDO>lambdaQuery()
                .eq(MovieCityDO::getCityCode, cityCode).eq(MovieCityDO::getStatus, ENABLED));
        if (city == null) {
            throw exception(NOT_FOUND);
        }
        return city;
    }

    /** 按业务编码返回上架影片，供 RPC 与排期查询共用。 */
    public MovieFilmDO requireFilm(String filmCode) {
        requireCode(filmCode, "影片编码");
        MovieFilmDO film = filmMapper.selectOne(Wrappers.<MovieFilmDO>lambdaQuery()
                .eq(MovieFilmDO::getFilmCode, filmCode).eq(MovieFilmDO::getStatus, ENABLED));
        if (film == null) {
            throw exception(NOT_FOUND);
        }
        return film;
    }

    /** 按业务编码返回营业影院，同时校验所属城市启用，供排期查询复用。 */
    public MovieCinemaDO requireCinema(String cinemaCode) {
        MovieCinemaDO cinema = findCinema(cinemaCode);
        requireEnabledCity(cinema.getStandardCityId());
        return cinema;
    }

    /** 先校验编码，再查询营业影院；详情与排期入口复用相同状态条件。 */
    private MovieCinemaDO findCinema(String cinemaCode) {
        requireCode(cinemaCode, "影院编码");
        MovieCinemaDO cinema = cinemaMapper.selectOne(Wrappers.<MovieCinemaDO>lambdaQuery()
                .eq(MovieCinemaDO::getCinemaCode, cinemaCode).eq(MovieCinemaDO::getStatus, ENABLED));
        if (cinema == null) {
            throw exception(NOT_FOUND);
        }
        return cinema;
    }

    /** 影院所属城市不存在或禁用时，同样按不可见资源返回 NOT_FOUND。 */
    private MovieCityDO requireEnabledCity(Long cityId) {
        if (cityId == null) {
            throw exception(NOT_FOUND);
        }
        MovieCityDO city = cityMapper.selectById(cityId);
        if (city == null || !Integer.valueOf(ENABLED).equals(city.getStatus())) {
            throw exception(NOT_FOUND);
        }
        return city;
    }

    /** 共用入口也约束标准编码长度，非法参数返回 BAD_REQUEST。 */
    private static void requireCode(String code, String name) {
        if (!StringUtils.hasText(code) || code.length() > 32) {
            throw invalidParamException("{}不能为空且最长32字符", name);
        }
    }

    /** 影片筛选只使用 Lambda 绑定标准字段，不拼接调用方输入。 */
    private static LambdaQueryWrapper<MovieFilmDO> filmQuery(FilmListRequest request, int presell) {
        return Wrappers.<MovieFilmDO>lambdaQuery()
                .eq(MovieFilmDO::getStatus, ENABLED)
                .eq(MovieFilmDO::getIsPresell, presell)
                .like(StringUtils.hasText(request.keyword()), MovieFilmDO::getFilmName, request.keyword());
    }

    /** 影院限定当前标准城市，名称模糊匹配、行政区精确匹配。 */
    private static LambdaQueryWrapper<MovieCinemaDO> cinemaQuery(CinemaListRequest request, MovieCityDO city) {
        return Wrappers.<MovieCinemaDO>lambdaQuery()
                .eq(MovieCinemaDO::getStandardCityId, city.getId())
                .eq(MovieCinemaDO::getStatus, ENABLED)
                .like(StringUtils.hasText(request.keyword()), MovieCinemaDO::getCinemaName, request.keyword())
                .eq(StringUtils.hasText(request.regionName()), MovieCinemaDO::getRegionName, request.regionName());
    }

    /** 普通主数据分页：数据库计数与技术 LIMIT，不依赖 MyBatis Plus 分页插件。 */
    private static <T, V> PageResult<V> page(BaseMapper<T> mapper,
                                           Supplier<LambdaQueryWrapper<T>> query,
                                           SFunction<T, ?> codeColumn, Function<T, V> projection,
                                           int pageNo, int pageSize) {
        long total = mapper.selectCount(query.get());
        long offset = (long) (pageNo - 1) * pageSize;
        if (offset >= total) {
            return PageResult.empty(total);
        }
        // LIMIT 仅拼接已通过 Bean Validation 的整数，用户文本仍全部参数绑定。
        List<V> list = mapper.selectList(query.get().orderByAsc(codeColumn)
                        .last("LIMIT " + offset + "," + pageSize))
                .stream().map(projection).toList();
        return new PageResult<>(list, total);
    }

    /**
     * 在售编码分片分页：标准数字业务编码先全局排序去重，连续分片保证数据库编码排序一致。
     * 每片只计数，跳过整片后仅读取当前页所需行，不加载全量影片或影院后分页；设计见 §2、§3。
     */
    private static <T, V> PageResult<V> pageByCodes(BaseMapper<T> mapper, List<String> codes,
                                                  Function<List<String>, LambdaQueryWrapper<T>> query,
                                                  SFunction<T, ?> codeColumn, Function<T, V> projection,
                                                  int pageNo, int pageSize) {
        if (codes.isEmpty()) {
            return PageResult.empty();
        }
        List<String> orderedCodes = new ArrayList<>(new TreeSet<>(codes));
        List<V> list = new ArrayList<>(pageSize);
        long offset = (long) (pageNo - 1) * pageSize;
        long total = 0;
        for (int start = 0; start < orderedCodes.size(); start += CODE_BATCH_SIZE) {
            List<String> batch = orderedCodes.subList(start, Math.min(start + CODE_BATCH_SIZE, orderedCodes.size()));
            long count = mapper.selectCount(query.apply(batch));
            total += count;
            if (offset >= count) {
                offset -= count;
                continue;
            }
            if (list.size() < pageSize) {
                int remaining = pageSize - list.size();
                list.addAll(mapper.selectList(query.apply(batch).orderByAsc(codeColumn)
                                .last("LIMIT " + offset + "," + remaining))
                        .stream().map(projection).toList());
                // 当前页跨分片时，后续片从首条开始读取；总数继续计入所有分片。
                offset = 0;
            }
        }
        return new PageResult<>(list, total);
    }

    /** 显式选择影片公开字段，避免 Bean 拷贝意外带出管理属性。 */
    private static FilmView filmView(MovieFilmDO film) {
        return new FilmView(film.getFilmCode(), film.getFilmName(), film.getPosterUrl(), film.getDuration(),
                film.getPublishDate(), film.getDirector(), film.getCastActors(), film.getIntro(),
                film.getFilmType(), film.getScore(), film.getIsPresell());
    }

    /** 显式选择影院公开字段，关联城市主键转换为标准城市业务编码。 */
    private static CinemaView cinemaView(MovieCinemaDO cinema, MovieCityDO city) {
        return new CinemaView(cinema.getCinemaCode(), cinema.getCinemaName(), city.getCityCode(),
                city.getCityName(), cinema.getRegionName(), cinema.getAddress(), cinema.getLongitude(),
                cinema.getLatitude(), cinema.getPhone());
    }
}
