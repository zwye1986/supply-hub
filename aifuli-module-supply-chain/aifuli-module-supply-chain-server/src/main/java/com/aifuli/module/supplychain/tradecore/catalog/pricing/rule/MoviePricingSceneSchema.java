package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVariableSpec.EnumOption;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingVariableSpec.ValueConstraint;

import java.util.List;

import static com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingConditionOperator.*;

/**
 * 电影场景完整 18 项宽因子目录（16 项条件+价格，2 项仅价格），严格按详细设计 §3.3 与 §7.1 顺序静态注册。
 * 一份元数据同时驱动输入校验、AST 白名单、可视化编译器与管理端 GET /factors 目录输出。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#33-电影宽因子目录moviepricingsceneschema。
 */
final class MoviePricingSceneSchema {
    static final String CITY_CODE = "cityCode";
    static final String CINEMA_CODE = "cinemaCode";
    static final String FILM_CODE = "filmCode";
    static final String CITY_IS_HOT = "cityIsHot";
    static final String REGION_NAME = "regionName";
    static final String FILM_TYPE = "filmType";
    static final String IS_PRESELL = "isPresell";
    static final String FILM_SCORE = "filmScore";
    static final String FILM_DURATION = "filmDuration";
    static final String VERSION_TYPE = "versionType";
    static final String HALL_NAME = "hallName";
    static final String DAY_OF_WEEK = "dayOfWeek";
    static final String IS_WEEKEND = "isWeekend";
    static final String SHOW_HOUR = "showHour";

    private static final List<PricingConditionOperator> CODE_OPS = List.of(EQ, NE, IN, NOT_IN);
    private static final List<PricingConditionOperator> TEXT_SEARCH_OPS = List.of(EQ, NE, IN, NOT_IN, CONTAINS, NOT_CONTAINS);
    private static final List<PricingConditionOperator> NUMERIC_OPS = List.of(EQ, NE, IN, NOT_IN, GT, GE, LT, LE);
    private static final List<PricingConditionOperator> BOOLEAN_OPS = List.of(EQ, NE);

    private static final List<EnumOption> BOOLEAN_OPTIONS = List.of(
            new EnumOption(Boolean.TRUE, "是"),
            new EnumOption(Boolean.FALSE, "否"));

    private static final List<EnumOption> WEEKDAY_OPTIONS = List.of(
            new EnumOption(1L, "周一"),
            new EnumOption(2L, "周二"),
            new EnumOption(3L, "周三"),
            new EnumOption(4L, "周四"),
            new EnumOption(5L, "周五"),
            new EnumOption(6L, "周六"),
            new EnumOption(7L, "周日"));

    /** 仅在场景注册表初始化时创建，按展示顺序固定注册 18 项电影因子。 */
    static PricingSceneSchema create() {
        return new PricingSceneSchema(List.of(
                remoteCode(PricingSceneSchema.PLATFORM_SKU_CODE, "电影服务 SKU 编码", PricingLookupType.MOVIE_SKU),
                new PricingVariableSpec(PricingSceneSchema.QUANTITY, "整单总张数", PricingVariableType.LONG,
                        PricingVariableScope.CONDITION_AND_PRICE, false, "张", NUMERIC_OPS,
                        PricingVariableControl.NUMBER, null, List.of(), ValueConstraint.longRange(1L, null)),
                new PricingVariableSpec(PricingSceneSchema.MARKET_PRICE, "市场价", PricingVariableType.DECIMAL,
                        PricingVariableScope.PRICE_ONLY, false, "元", List.of(),
                        PricingVariableControl.NUMBER, null, List.of(), ValueConstraint.nonNegativeMoney(2)),
                new PricingVariableSpec(PricingSceneSchema.SUPPLY_PRICE, "含税供应成本", PricingVariableType.DECIMAL,
                        PricingVariableScope.PRICE_ONLY, true, "元", List.of(),
                        PricingVariableControl.NUMBER, null, List.of(), ValueConstraint.nonNegativeMoney(2)),
                remoteCode(CITY_CODE, "城市编码", PricingLookupType.CITY),
                remoteCode(CINEMA_CODE, "影院编码", PricingLookupType.CINEMA),
                remoteCode(FILM_CODE, "影片编码", PricingLookupType.FILM),
                nullableBoolean(CITY_IS_HOT, "热门城市"),
                new PricingVariableSpec(REGION_NAME, "影院行政区", PricingVariableType.STRING,
                        PricingVariableScope.CONDITION_AND_PRICE, true, null, CODE_OPS,
                        PricingVariableControl.TEXT, null, List.of(), ValueConstraint.none()),
                searchableText(FILM_TYPE, "影片类型"),
                nullableBoolean(IS_PRESELL, "影片预售"),
                new PricingVariableSpec(FILM_SCORE, "影片评分", PricingVariableType.DECIMAL,
                        PricingVariableScope.CONDITION_AND_PRICE, true, "分值", NUMERIC_OPS,
                        PricingVariableControl.NUMBER, null, List.of(), ValueConstraint.positiveScoreDecimal31()),
                new PricingVariableSpec(FILM_DURATION, "影片时长", PricingVariableType.LONG,
                        PricingVariableScope.CONDITION_AND_PRICE, true, "分钟", NUMERIC_OPS,
                        PricingVariableControl.NUMBER, null, List.of(), ValueConstraint.longRange(0L, (long) Integer.MAX_VALUE)),
                searchableText(VERSION_TYPE, "放映制式"),
                searchableText(HALL_NAME, "影厅名称"),
                new PricingVariableSpec(DAY_OF_WEEK, "放映星期", PricingVariableType.LONG,
                        PricingVariableScope.CONDITION_AND_PRICE, true, "星期", NUMERIC_OPS,
                        PricingVariableControl.SELECT, null, WEEKDAY_OPTIONS, ValueConstraint.longRange(1L, 7L)),
                nullableBoolean(IS_WEEKEND, "周末场"),
                new PricingVariableSpec(SHOW_HOUR, "开场小时", PricingVariableType.LONG,
                        PricingVariableScope.CONDITION_AND_PRICE, true, "时", NUMERIC_OPS,
                        PricingVariableControl.NUMBER, null, List.of(), ValueConstraint.longRange(0L, 23L))
        ));
    }

    private static PricingVariableSpec remoteCode(String code, String name, PricingLookupType lookupType) {
        return new PricingVariableSpec(code, name, PricingVariableType.STRING,
                PricingVariableScope.CONDITION_AND_PRICE, false, "编码", CODE_OPS,
                PricingVariableControl.REMOTE_SELECT, lookupType, List.of(), ValueConstraint.none());
    }

    private static PricingVariableSpec nullableBoolean(String code, String name) {
        return new PricingVariableSpec(code, name, PricingVariableType.BOOLEAN,
                PricingVariableScope.CONDITION_AND_PRICE, true, null, BOOLEAN_OPS,
                PricingVariableControl.SELECT, null, BOOLEAN_OPTIONS, ValueConstraint.none());
    }

    /** 仅上述三个可空字段开放包含运算；真实来源由电影服务装配。 */
    private static PricingVariableSpec searchableText(String code, String name) {
        return new PricingVariableSpec(code, name, PricingVariableType.STRING,
                PricingVariableScope.CONDITION_AND_PRICE, true, null, TEXT_SEARCH_OPS,
                PricingVariableControl.TEXT, null, List.of(), ValueConstraint.none());
    }

    private MoviePricingSceneSchema() {
    }
}
