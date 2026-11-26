package com.aifuli.module.supplychain.tradecore.catalog.scenic;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 景区目录；字段与 sc_scenic_site DDL 注释一致。 */
@TableName("sc_scenic_site")
@Data
public class ScenicSiteDO {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String scenicCode;
    private String name;
    private String image;
    private String cityId;
    private String cityName;
    private String cityAddress;
    private String projectDesc;
    private String ticketNotice;
    private String priceMin;
    private String priceInfo;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private Short status;
    private Long version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
