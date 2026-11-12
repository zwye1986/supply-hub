package com.aifuli.module.movie.api;

import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.framework.common.pojo.PageResult;
import com.aifuli.module.movie.api.dto.MovieBrowseDTO.*;
import com.aifuli.module.movie.enums.RpcConstants;
import feign.Logger;
import feign.codec.ErrorDecoder;
import jakarta.validation.Valid;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.List;

/**
 * 电影 ToC 八项只读查询的内部 RPC 契约。
 * 设计：docs/superpowers/specs/2026-11-06-movie-toc-query-design.md §2、§5。
 */
@FeignClient(name = RpcConstants.NAME, contextId = "movieBrowse", primary = false,
        configuration = MovieBrowseApi.PrivateClientConfiguration.class)
public interface MovieBrowseApi {

    /** 内部查询前缀，每个方法独立声明精确路径，不设置类级 RequestMapping。 */
    String PREFIX = RpcConstants.PREFIX + "/browse";
    /** 浏览查询独立服务令牌请求头。 */
    String TOKEN_HEADER = "X-Movie-Browse-Token";

    /** 启用城市列表，热门优先并按首字母和城市编码稳定排序。 */
    @PostMapping(value = PREFIX + "/cities/list", consumes = MediaType.APPLICATION_JSON_VALUE)
    CommonResult<List<CityView>> cities(@RequestHeader(TOKEN_HEADER) String token,
                                       @Valid @RequestBody EmptyRequest request);

    /** 指定启用城市中当前有在售排期的热映影片。 */
    @PostMapping(value = PREFIX + "/films/hot", consumes = MediaType.APPLICATION_JSON_VALUE)
    CommonResult<PageResult<FilmView>> hotFilms(@RequestHeader(TOKEN_HEADER) String token,
                                               @Valid @RequestBody FilmListRequest request);

    /** 指定启用城市下的待映主数据，不要求已有排期。 */
    @PostMapping(value = PREFIX + "/films/soon", consumes = MediaType.APPLICATION_JSON_VALUE)
    CommonResult<PageResult<FilmView>> soonFilms(@RequestHeader(TOKEN_HEADER) String token,
                                                @Valid @RequestBody FilmListRequest request);

    /** 上架影片详情。 */
    @PostMapping(value = PREFIX + "/films/detail", consumes = MediaType.APPLICATION_JSON_VALUE)
    CommonResult<FilmView> filmDetail(@RequestHeader(TOKEN_HEADER) String token,
                                      @Valid @RequestBody FilmDetailRequest request);

    /** 城市营业影院分页，可按影片及其放映日期筛选。 */
    @PostMapping(value = PREFIX + "/cinemas/list", consumes = MediaType.APPLICATION_JSON_VALUE)
    CommonResult<PageResult<CinemaView>> cinemas(@RequestHeader(TOKEN_HEADER) String token,
                                                @Valid @RequestBody CinemaListRequest request);

    /** 营业影院详情，所属城市须启用。 */
    @PostMapping(value = PREFIX + "/cinemas/detail", consumes = MediaType.APPLICATION_JSON_VALUE)
    CommonResult<CinemaView> cinemaDetail(@RequestHeader(TOKEN_HEADER) String token,
                                          @Valid @RequestBody CinemaDetailRequest request);

    /** 单影院指定日期的在售逻辑场次。 */
    @PostMapping(value = PREFIX + "/cinemas/schedules", consumes = MediaType.APPLICATION_JSON_VALUE)
    CommonResult<PageResult<ScheduleView>> cinemaSchedules(@RequestHeader(TOKEN_HEADER) String token,
                                                          @Valid @RequestBody CinemaScheduleRequest request);

    /** 指定城市、影片与日期的在售逻辑场次。 */
    @PostMapping(value = PREFIX + "/films/shows", consumes = MediaType.APPLICATION_JSON_VALUE)
    CommonResult<PageResult<ScheduleView>> filmShows(@RequestHeader(TOKEN_HEADER) String token,
                                                    @Valid @RequestBody FilmShowRequest request);

    /** 沿用专属电影 RPC 的日志保护，只装配到该 Feign 客户端子容器。 */
    class PrivateClientConfiguration {
        /** 禁止 FULL 日志输出独立服务令牌与响应报文。 */
        @Bean
        public Logger movieBrowsePrivateLogger() {
            return new Logger() {
                @Override
                protected void log(String configKey, String format, Object... args) {
                    // 浏览 RPC 不将线协议参数交给其它日志器，避免令牌外泄。
                }
            };
        }

        /** HTTP 失败只保留状态码，避免异常链携带下游内部报文。 */
        @Bean
        public ErrorDecoder movieBrowseErrorDecoder() {
            return (methodKey, response) -> new IllegalStateException(
                    "电影查询RPC返回HTTP " + response.status());
        }
    }
}
