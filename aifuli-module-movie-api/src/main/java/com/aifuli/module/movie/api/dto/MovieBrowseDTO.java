package com.aifuli.module.movie.api.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateTimeDeserializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateTimeSerializer;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 电影 ToC 浏览的共享请求与展示投影，不暴露主键、供应商映射或成本。
 * 设计：docs/superpowers/specs/2026-11-06-movie-toc-query-design.md §2、§3。
 */
public final class MovieBrowseDTO {

    /** 共享契约容器，不允许实例化。 */
    private MovieBrowseDTO() {
    }

    /** 城市列表的空 JSON 请求。 */
    public record EmptyRequest() {
    }

    /** 热映或待映影片的城市筛选及分页请求。 */
    public record FilmListRequest(
            /** 标准城市业务编码。 */
            @NotBlank(message = "城市编码不能为空") @Size(max = 32, message = "城市编码最长32字符")
            String cityCode,
            /** 影片名称关键词，可选。 */
            @Size(max = 100, message = "关键词最长100字符") String keyword,
            /** 页码，默认1，最大100000。 */
            @Min(value = 1, message = "页码不能小于1") @Max(value = 100000, message = "页码不能大于100000")
            Integer pageNo,
            /** 每页数量，默认20，最大100。 */
            @Min(value = 1, message = "每页数量不能小于1") @Max(value = 100, message = "每页数量不能大于100")
            Integer pageSize) {
        /** 缺省分页参数保持所有接入入口一致；设计见 §2。 */
        public FilmListRequest {
            pageNo = pageNo == null ? 1 : pageNo;
            pageSize = pageSize == null ? 20 : pageSize;
        }
    }

    /** 按标准影片编码查询详情。 */
    public record FilmDetailRequest(
            /** 标准影片业务编码。 */
            @NotBlank(message = "影片编码不能为空") @Size(max = 32, message = "影片编码最长32字符")
            String filmCode) {
    }

    /** 城市影院筛选；日期筛选必须同时指定影片，设计见 §2。 */
    public record CinemaListRequest(
            /** 标准城市业务编码。 */
            @NotBlank(message = "城市编码不能为空") @Size(max = 32, message = "城市编码最长32字符")
            String cityCode,
            /** 影院名称关键词，可选。 */
            @Size(max = 100, message = "关键词最长100字符") String keyword,
            /** 行政区名称，按标准名称精确筛选。 */
            @Size(max = 64, message = "行政区名称最长64字符") String regionName,
            /** 标准影片编码，指定后仅返回有在售排期的影院。 */
            @Size(max = 32, message = "影片编码最长32字符") String filmCode,
            /** 放映日期，可选，使用 ISO yyyy-MM-dd。 */
            @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate showDate,
            /** 页码，默认1，最大100000。 */
            @Min(value = 1, message = "页码不能小于1") @Max(value = 100000, message = "页码不能大于100000")
            Integer pageNo,
            /** 每页数量，默认20，最大100。 */
            @Min(value = 1, message = "每页数量不能小于1") @Max(value = 100, message = "每页数量不能大于100")
            Integer pageSize) {
        /** 缺省分页参数保持所有接入入口一致；设计见 §2。 */
        public CinemaListRequest {
            pageNo = pageNo == null ? 1 : pageNo;
            pageSize = pageSize == null ? 20 : pageSize;
        }
    }

    /** 按标准影院编码查询详情。 */
    public record CinemaDetailRequest(
            /** 标准影院业务编码。 */
            @NotBlank(message = "影院编码不能为空") @Size(max = 32, message = "影院编码最长32字符")
            String cinemaCode) {
    }

    /** 单影院指定日期的逻辑场次分页请求。 */
    public record CinemaScheduleRequest(
            /** 标准影院业务编码。 */
            @NotBlank(message = "影院编码不能为空") @Size(max = 32, message = "影院编码最长32字符")
            String cinemaCode,
            /** 放映日期，使用 ISO yyyy-MM-dd。 */
            @NotNull(message = "放映日期不能为空")
            @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate showDate,
            /** 标准影片业务编码，可选。 */
            @Size(max = 32, message = "影片编码最长32字符") String filmCode,
            /** 页码，默认1，最大100000。 */
            @Min(value = 1, message = "页码不能小于1") @Max(value = 100000, message = "页码不能大于100000")
            Integer pageNo,
            /** 每页数量，默认20，最大100。 */
            @Min(value = 1, message = "每页数量不能小于1") @Max(value = 100, message = "每页数量不能大于100")
            Integer pageSize) {
        /** 缺省分页参数保持所有接入入口一致；设计见 §2。 */
        public CinemaScheduleRequest {
            pageNo = pageNo == null ? 1 : pageNo;
            pageSize = pageSize == null ? 20 : pageSize;
        }
    }

    /** 单影片在指定城市、日期的逻辑场次分页请求。 */
    public record FilmShowRequest(
            /** 标准城市业务编码。 */
            @NotBlank(message = "城市编码不能为空") @Size(max = 32, message = "城市编码最长32字符")
            String cityCode,
            /** 标准影片业务编码。 */
            @NotBlank(message = "影片编码不能为空") @Size(max = 32, message = "影片编码最长32字符")
            String filmCode,
            /** 放映日期，使用 ISO yyyy-MM-dd。 */
            @NotNull(message = "放映日期不能为空")
            @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate showDate,
            /** 标准影院业务编码，可选。 */
            @Size(max = 32, message = "影院编码最长32字符") String cinemaCode,
            /** 页码，默认1，最大100000。 */
            @Min(value = 1, message = "页码不能小于1") @Max(value = 100000, message = "页码不能大于100000")
            Integer pageNo,
            /** 每页数量，默认20，最大100。 */
            @Min(value = 1, message = "每页数量不能小于1") @Max(value = 100, message = "每页数量不能大于100")
            Integer pageSize) {
        /** 缺省分页参数保持所有接入入口一致；设计见 §2。 */
        public FilmShowRequest {
            pageNo = pageNo == null ? 1 : pageNo;
            pageSize = pageSize == null ? 20 : pageSize;
        }
    }

    /** 城市展示投影，仅包含业务编码及展示属性。 */
    public record CityView(
            /** 行政区划统一代码 (如 110100) */
            String cityCode,
            /** 城市标准名称 (如 北京市) */
            String cityName,
            /** 拼音全拼 (beijing) */
            String pinYin,
            /** 首字母索引 (B) */
            String firstLetter,
            /** 是否热门城市 0-否 1-是 */
            Integer isHot) {
    }

    /** 影片展示投影，不包含状态管理及供应商映射。 */
    public record FilmView(
            /** 国家专资影片编码 (12位唯一业务键) */
            String filmCode,
            /** 影片标准中文名 */
            String filmName,
            /** 海报封面图URL */
            String posterUrl,
            /** 影片时长 (分钟) */
            Integer duration,
            /** 公映日期 */
            @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate publishDate,
            /** 导演姓名 */
            String director,
            /** 主要演职员表 */
            String castActors,
            /** 影片剧情简介 */
            String intro,
            /** 类型标签 (科幻/动作/剧情) */
            String filmType,
            /** 大众评分 (如 9.3) */
            BigDecimal score,
            /** 是否预售 0-热映中 1-预售待映 */
            Integer isPresell) {
    }

    /** 影院展示投影，城市使用业务编码。 */
    public record CinemaView(
            /** 国家专资办影院编码 (8位唯一业务键) */
            String cinemaCode,
            /** 影院标准名称 */
            String cinemaName,
            /** 行政区划统一代码 (如 110100) */
            String cityCode,
            /** 城市标准名称 (如 北京市) */
            String cityName,
            /** 行政区名称 (如 朝阳区) */
            String regionName,
            /** 影院详细物理地址 */
            String address,
            /** 百度/高德经度 */
            BigDecimal longitude,
            /** 百度/高德纬度 */
            BigDecimal latitude,
            /** 影院联系电话 */
            String phone) {
    }

    /** 在售逻辑场次展示投影；时间均为 Asia/Shanghai，价格见设计 §4。 */
    public record ScheduleView(
            /** 平台逻辑场次标识。 */
            String showGroupId,
            /** 行政区划统一代码 (如 110100) */
            String cityCode,
            /** 国家专资办影院编码 (8位唯一业务键) */
            String cinemaCode,
            /** 影院标准名称 */
            String cinemaName,
            /** 国家专资影片编码 (12位唯一业务键) */
            String filmCode,
            /** 影片标准中文名 */
            String filmName,
            /** 海报封面图URL */
            String posterUrl,
            /** 影厅名称。 */
            String hallName,
            /** 放映制式。 */
            String versionType,
            /** 放映日期。 */
            @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate showDate,
            /** 开场时间。 */
            @JsonSerialize(using = LocalDateTimeSerializer.class)
            @JsonDeserialize(using = LocalDateTimeDeserializer.class)
            @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDateTime showTime,
            /** 散场时间。 */
            @JsonSerialize(using = LocalDateTimeSerializer.class)
            @JsonDeserialize(using = LocalDateTimeDeserializer.class)
            @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDateTime closeTime,
            /** 动态停售时间。 */
            @JsonSerialize(using = LocalDateTimeSerializer.class)
            @JsonDeserialize(using = LocalDateTimeDeserializer.class)
            @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDateTime stopSellTime,
            /** 当前有效供给最低 netPrice，人民币元，保留两位小数。 */
            BigDecimal standardSalePriceYuan) {
    }
}
