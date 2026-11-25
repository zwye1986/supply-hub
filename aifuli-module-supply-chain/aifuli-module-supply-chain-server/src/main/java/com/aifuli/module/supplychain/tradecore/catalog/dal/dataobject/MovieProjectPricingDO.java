package com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 项目电影商品基础公式身份。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#22-五表完整-ddl。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("sc_movie_project_pricing")
public class MovieProjectPricingDO {

    /** 项目电影商品基础定价主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 项目商品主键，逻辑引用sc_project_listing.id，快慢票listing各自唯一 */
    private Long listingId;

    /** 采购商主键，冗余归属校验，逻辑引用sc_buyer.id */
    private Long buyerId;

    /** 采购项目主键，冗余归属校验，逻辑引用sc_buyer_project.id */
    private Long projectId;

    /** 平台电影SPU主键，逻辑引用sc_platform_spu.id */
    private Long platformSpuId;

    /** 平台电影SKU主键，逻辑引用sc_platform_sku.id */
    private Long platformSkuId;

    /** 当前生效基础公式版本主键，逻辑引用sc_movie_project_pricing_version.id，空表示未配置 */
    private Long currentVersionId;

    /** 乐观锁版本号 */
    @Version
    private Long version;

    /** 创建时间，Asia/Shanghai */
    private LocalDateTime createdAt;

    /** 最后修改时间，Asia/Shanghai */
    private LocalDateTime updatedAt;

    /** 创建人用户ID */
    private Long createdBy;

    /** 最后修改人用户ID */
    private Long updatedBy;
}
