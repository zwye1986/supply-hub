package com.aifuli.module.supplychain.tradecore.catalog.scenic;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 一个景区的一款门票，复用稳定平台SPU身份。 */
@TableName("sc_scenic_product")
@Data
public class ScenicProductDO {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long siteId;
    private String repertoireCode;
    private Long platformSpuId;
    private String name;
    private String image;
    private String repertoireDesc;
    private String repertoireNotice;
    private Integer useMode;
    private Integer ticketMode;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private Short status;
    private Long version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
