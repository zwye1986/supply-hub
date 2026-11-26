package com.aifuli.module.supplychain.tradecore.catalog.scenic;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 授权裁剪后的目录树；内部主键不进入央视频协议。 */
public record ScenicCatalog(List<Site> items) {
    public record Site(String scenicCode, String name, String image, String cityId, String cityName,
                       String cityAddress, String projectDesc, String ticketNotice, String priceMin,
                       String priceInfo, LocalDateTime startTime, LocalDateTime endTime,
                       List<Product> repertoire) { }
    public record Product(String repertoireCode, String name, String image, String repertoireDesc,
                          String repertoireNotice, int useMode, int ticketMode, LocalDateTime startTime,
                          LocalDateTime endTime, List<DateSessions> sessions) { }
    public record DateSessions(LocalDate date, List<Session> items) { }
    public record Session(String sessionCode, String name, String dramaRemark, LocalDateTime startTime,
                          LocalDateTime endTime, List<Price> prices) { }
    public record Price(String priceCode, String name, long price, int total) { }

    /** 首次锁票使用的同一可售来源与真实项目结算价。 */
    public record SaleablePrice(ScenicSiteDO site, ScenicProductDO product, ScenicSessionPriceDO price,
                                long settlementUnitPriceCents) { }
}
