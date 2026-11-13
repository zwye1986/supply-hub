package com.aifuli.module.movie.dal.mongo;

import com.aifuli.framework.common.pojo.PageResult;
import com.aifuli.module.movie.api.dto.MovieBrowseDTO.ScheduleView;
import com.aifuli.module.movie.dal.dataobject.mongo.CinemaScheduleDocument;
import com.aifuli.module.movie.dal.dataobject.mysql.MovieCinemaDO;
import com.aifuli.module.movie.dal.dataobject.mysql.MovieCinemaMappingDO;
import com.aifuli.module.movie.dal.dataobject.mysql.MovieCityDO;
import com.aifuli.module.movie.dal.dataobject.mysql.MovieFilmDO;
import com.aifuli.module.movie.dal.mysql.MovieCinemaMapper;
import com.aifuli.module.movie.dal.mysql.MovieCinemaMappingMapper;
import com.aifuli.module.movie.dal.mysql.MovieCityMapper;
import com.aifuli.module.movie.dal.mysql.MovieFilmMapper;
import com.aifuli.module.movie.framework.supply.MovieSalePolicy;
import com.aifuli.module.movie.framework.supply.MovieSupplyProperties.Account;
import com.aifuli.module.movie.service.sync.MovieSupplierAccountProvider;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.mongodb.ReadConcern;
import com.mongodb.ReadPreference;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.aifuli.module.movie.enums.MovieDataStatus.ENABLED;

/**
 * 面向浏览的跨账号在售读取：冻结停售策略和配置版本，返回最低标准基准价，不暴露成本或账号。
 * 设计：docs/superpowers/specs/2026-11-06-movie-toc-query-design.md#4-在售读取与逻辑场次聚合
 */
@Repository
public class MovieBrowseScheduleRepository {
    /** 主数据 IN 条件分片上限，避免城市供给扩大后单条 SQL 参数失控。 */
    private static final int QUERY_BATCH_SIZE = 500;
    /** 平台放映日期与对外时间均使用中国标准时区。 */
    private static final ZoneId SHOW_ZONE = ZoneId.of("Asia/Shanghai");
    /** 排期读取只连接电影独立库。 */
    private final MongoTemplate mongoTemplate;
    /** 当前中台已发布账号快照，不接受用户指定账号。 */
    private final MovieSupplierAccountProvider accountProvider;
    /** 每次查询冻结一次动态停售提前量。 */
    private final MovieSalePolicy salePolicy;
    /** 平台统一时钟。 */
    private final Clock clock;
    /** 城市启用状态的权威来源。 */
    private final MovieCityMapper cityMapper;
    /** 影院营业状态和城市归属的权威来源。 */
    private final MovieCinemaMapper cinemaMapper;
    /** 渠道影院可售状态和当前绑定的权威来源。 */
    private final MovieCinemaMappingMapper mappingMapper;
    /** 影片上架状态的权威来源。 */
    private final MovieFilmMapper filmMapper;

    /** 显式构造只读依赖，不引入缓存或跨库事务。 */
    public MovieBrowseScheduleRepository(MongoTemplate mongoTemplate, MovieSupplierAccountProvider accountProvider,
            MovieSalePolicy salePolicy, Clock movieSupplyClock, MovieCityMapper cityMapper,
            MovieCinemaMapper cinemaMapper, MovieCinemaMappingMapper mappingMapper, MovieFilmMapper filmMapper) {
        this.mongoTemplate = mongoTemplate;
        this.accountProvider = accountProvider;
        this.salePolicy = salePolicy;
        this.clock = movieSupplyClock;
        this.cityMapper = cityMapper;
        this.cinemaMapper = cinemaMapper;
        this.mappingMapper = mappingMapper;
        this.filmMapper = filmMapper;
    }

    /** 城市热映候选仅从当前在售且主数据有效的场次派生。 */
    public List<String> filmCodes(String cityCode) {
        Query query = query(cityCode, null, null, null);
        return query == null ? List.of() : collection().distinct("filmCode", query.filter(), String.class)
                .into(new ArrayList<>());
    }

    /** 影片找影院与影院排期使用同一在售定义；日期为空时覆盖全部未来在售日期。 */
    public List<String> cinemaCodes(String cityCode, String filmCode, LocalDate showDate) {
        Query query = query(cityCode, null, filmCode, showDate);
        return query == null ? List.of() : collection().distinct("cinemaCode", query.filter(), String.class)
                .into(new ArrayList<>());
    }

    /** MongoDB 内部完成去重、最低价、总数与分页，不加载整座城市场次后分页。 */
    public PageResult<ScheduleView> schedules(String cityCode, String cinemaCode, String filmCode,
            LocalDate showDate, int pageNo, int pageSize) {
        Query query = query(cityCode, cinemaCode, filmCode, showDate);
        if (query == null) {
            return PageResult.empty();
        }
        Document result = collection().aggregate(pipeline(query.filter(), pageNo, pageSize)).allowDiskUse(true).first();
        if (result == null) {
            return PageResult.empty();
        }
        List<Document> counts = result.getList("metadata", Document.class);
        long total = counts.isEmpty() ? 0 : ((Number) counts.getFirst().get("total")).longValue();
        List<ScheduleView> views = result.getList("rows", Document.class).stream()
                .map(row -> view(row, query.leadTime())).toList();
        return new PageResult<>(views, total);
    }

    /**
     * 先限定账号和日期，再只读校验该范围出现的主数据及渠道影院绑定。
     * 同步后的人工下架立即隐藏；不声称 MySQL 与 MongoDB 是同一跨库快照。
     */
    private Query query(String cityCode, String cinemaCode, String filmCode, LocalDate showDate) {
        List<Account> accounts = accountProvider.accounts();
        Duration leadTime = salePolicy.snapshot();
        if (accounts.isEmpty()) {
            return null;
        }
        List<Document> accountScopes = accounts.stream().filter(Account::isEnabled)
                .map(account -> new Document("channel", account.getChannel().code())
                        .append("connectorAccountRef", account.getAccountRef())
                        .append("configVersion", account.getConfigVersion())).toList();
        if (accountScopes.isEmpty()) {
            return null;
        }
        MovieCityDO city = cityMapper.selectOne(new LambdaQueryWrapper<MovieCityDO>()
                .eq(MovieCityDO::getCityCode, cityCode).eq(MovieCityDO::getStatus, ENABLED));
        if (city == null) {
            return null;
        }
        Document filter = new Document("$or", accountScopes)
                .append("schemaVersion", CinemaScheduleDocument.SCHEMA_VERSION)
                .append("cityCode", cityCode).append("supplyEnabled", new Document("$ne", false))
                .append("showTime", new Document("$gt", Date.from(clock.instant().plus(leadTime))))
                .append("netPrice", new Document("$type", "decimal").append("$gte", new Decimal128(BigDecimal.ZERO)));
        if (cinemaCode != null) {
            filter.append("cinemaCode", cinemaCode);
        }
        if (filmCode != null) {
            filter.append("filmCode", filmCode);
        }
        if (showDate != null) {
            filter.append("showDate", showDate.toString());
        }
        // 只取候选主键，避免为每个场次访问 MySQL，也不拉取成本、原始供应商报文。
        List<Long> candidateFilmIds = collection().distinct("standardFilmId", filter, Long.class).into(new ArrayList<>());
        List<Document> activeFilms = new ArrayList<>();
        for (int start = 0; start < candidateFilmIds.size(); start += QUERY_BATCH_SIZE) {
            for (MovieFilmDO film : filmMapper.selectList(new LambdaQueryWrapper<MovieFilmDO>()
                    .select(MovieFilmDO::getId, MovieFilmDO::getFilmCode)
                    .in(MovieFilmDO::getId, candidateFilmIds.subList(start, Math.min(start + QUERY_BATCH_SIZE, candidateFilmIds.size())))
                    .eq(MovieFilmDO::getStatus, ENABLED))) {
                activeFilms.add(new Document("standardFilmId", film.getId()).append("filmCode", film.getFilmCode()));
            }
        }
        if (activeFilms.isEmpty()) {
            return null;
        }
        List<MovieCinemaDO> cinemas = cinemaMapper.selectList(new LambdaQueryWrapper<MovieCinemaDO>()
                .select(MovieCinemaDO::getId, MovieCinemaDO::getCinemaCode)
                .eq(MovieCinemaDO::getStandardCityId, city.getId()).eq(MovieCinemaDO::getStatus, ENABLED)
                .eq(cinemaCode != null, MovieCinemaDO::getCinemaCode, cinemaCode));
        if (cinemas.isEmpty()) {
            return null;
        }
        Map<Long, String> cinemaCodes = new HashMap<>();
        cinemas.forEach(cinema -> cinemaCodes.put(cinema.getId(), cinema.getCinemaCode()));
        List<Long> cinemaIds = cinemas.stream().map(MovieCinemaDO::getId).toList();
        Map<String, List<Document>> mappings = new LinkedHashMap<>();
        List<String> channels = accounts.stream().filter(Account::isEnabled)
                .map(account -> account.getChannel().code()).distinct().toList();
        for (int start = 0; start < cinemaIds.size(); start += QUERY_BATCH_SIZE) {
            List<MovieCinemaMappingDO> batch = mappingMapper.selectList(new LambdaQueryWrapper<MovieCinemaMappingDO>()
                    .in(MovieCinemaMappingDO::getStandardCinemaId,
                            cinemaIds.subList(start, Math.min(start + QUERY_BATCH_SIZE, cinemaIds.size())))
                    .in(MovieCinemaMappingDO::getChannel, channels).eq(MovieCinemaMappingDO::getStatus, ENABLED));
            for (MovieCinemaMappingDO mapping : batch) {
                String currentCode = cinemaCodes.get(mapping.getStandardCinemaId());
                if (Objects.equals(currentCode, mapping.getCinemaCode())) {
                    mappings.computeIfAbsent(mapping.getChannel(), ignored -> new ArrayList<>())
                            .add(new Document("standardCinemaId", mapping.getStandardCinemaId())
                                    .append("cinemaCode", currentCode)
                                    .append("supplierCinemaId", mapping.getSupplierCinemaId()));
                }
            }
        }
        List<Document> validScopes = new ArrayList<>();
        for (Document account : accountScopes) {
            List<Document> allowed = mappings.get(account.getString("channel"));
            if (allowed != null && !allowed.isEmpty()) {
                validScopes.add(new Document(account).append("$or", allowed));
            }
        }
        if (validScopes.isEmpty()) {
            return null;
        }
        filter.put("$or", validScopes);
        filter.append("$and", List.of(new Document("$or", activeFilms)));
        return new Query(filter, leadTime);
    }

    /** 聚合按最低基准价选稳定元数据，展示字段白名单保证成本和账号不会进入响应。 */
    static List<Document> pipeline(Document filter, int pageNo, int pageSize) {
        Document projection = new Document("_id", 1);
        for (String field : List.of("showGroupId", "cityCode", "cinemaCode", "cinemaName", "filmCode", "filmName",
                "posterUrl", "hallName", "versionType", "showDate", "showTime", "closeTime", "netPrice")) {
            projection.append(field, 1);
        }
        return List.of(new Document("$match", filter), new Document("$project", projection),
                new Document("$sort", new Document("netPrice", 1).append("_id", 1)),
                new Document("$group", new Document("_id", "$showGroupId").append("show", new Document("$first", "$$ROOT"))),
                new Document("$replaceRoot", new Document("newRoot", "$show")),
                new Document("$sort", new Document("showTime", 1).append("cinemaCode", 1).append("showGroupId", 1)),
                new Document("$facet", new Document("metadata", List.of(new Document("$count", "total")))
                        .append("rows", List.of(new Document("$skip", (long) (pageNo - 1) * pageSize),
                                new Document("$limit", pageSize)))));
    }

    /** 显式输出标准展示信息，时间按 Asia/Shanghai 转换、金额保持两位精确小数。 */
    static ScheduleView view(Document row, Duration leadTime) {
        LocalDateTime showTime = localTime(row, "showTime");
        return new ScheduleView(row.getString("showGroupId"), row.getString("cityCode"), row.getString("cinemaCode"),
                row.getString("cinemaName"), row.getString("filmCode"), row.getString("filmName"), row.getString("posterUrl"),
                row.getString("hallName"), row.getString("versionType"), LocalDate.parse(row.getString("showDate")),
                showTime, localTime(row, "closeTime"), showTime.minus(leadTime),
                row.get("netPrice", Decimal128.class).bigDecimalValue().setScale(2, RoundingMode.UNNECESSARY));
    }

    /** BSON UTC 时间统一转换为平台放映时区，避免依赖部署主机时区。 */
    private static LocalDateTime localTime(Document row, String field) {
        return LocalDateTime.ofInstant(row.getDate(field).toInstant(), SHOW_ZONE);
    }

    /** 查询只读主节点已获多数派确认的快照，不修改原有事务写入仓库。 */
    private MongoCollection<Document> collection() {
        return mongoTemplate.getCollection(CinemaScheduleDocument.COLLECTION)
                .withReadPreference(ReadPreference.primary()).withReadConcern(ReadConcern.MAJORITY);
    }

    /** 过滤条件与返回停售时间共用同一策略快照。 */
    private record Query(Document filter, Duration leadTime) {
    }
}
