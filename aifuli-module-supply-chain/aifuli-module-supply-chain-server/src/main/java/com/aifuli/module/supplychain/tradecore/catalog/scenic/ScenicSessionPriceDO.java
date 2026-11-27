package com.aifuli.module.supplychain.tradecore.catalog.scenic;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 最小可售单元；平台SKU稳定复用，日期和场次不复制SKU。 */
@TableName("sc_scenic_session_price")
@Data
public class ScenicSessionPriceDO {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long productId;
    private String sessionCode;
    private String priceCode;
    private Long platformSkuId;
    private LocalDate businessDate;
    private String sessionName;
    private String dramaRemark;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private String priceName;
    private Long unitPriceCents;
    private Integer total;
    private Short status;
    private Long version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
