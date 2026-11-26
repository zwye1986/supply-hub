package com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 项目电影商品基础公式不可变版本。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#22-五表完整-ddl。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("sc_movie_project_pricing_version")
public class MovieProjectPricingVersionDO {

    /** 项目电影商品基础公式版本主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 基础定价身份主键，逻辑引用sc_movie_project_pricing.id */
    private Long projectPricingId;

    /** 公式版本号，从1递增 */
    private Integer versionNo;

    /** 基础公式配置结构版本号，当前固定为1 */
    private Integer schemaVersion;

    /** 完整五组基础定价配置JSON（含分销公式、销售公式、服务费、利润隐藏与税务快照） */
    private String pricingConfigJson;

    /** 发布人用户ID */
    private Long publishedBy;

    /** 发布时间，Asia/Shanghai */
    private LocalDateTime publishedAt;

    /** 创建时间，Asia/Shanghai */
    private LocalDateTime createdAt;
}
