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
 * 电影定价模板身份。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#22-五表完整-ddl。
 */
@Data @Builder @NoArgsConstructor @AllArgsConstructor
@TableName("sc_movie_pricing_template")
public class MoviePricingTemplateDO {
    /** 电影定价模板主键 */
    @TableId(type = IdType.AUTO) private Long id;
    /** 模板业务编码 */
    private String templateCode;
    /** 模板名称 */
    private String templateName;
    /** 作用域：BUYER采购商，PROJECT项目 */
    private String scopeType;
    /** 采购商主键，逻辑引用采购商 */
    private Long buyerId;
    /** 项目主键，采购商模板为空 */
    private Long projectId;
    /** 平台SPU主键，逻辑引用sc_platform_spu.id */
    private Long platformSpuId;
    /** 当前已发布版本主键，空表示尚未发布 */
    private Long currentVersionId;
    /** 乐观锁版本号 */
    @Version private Long version;
    /** 创建时间，Asia/Shanghai */
    private LocalDateTime createdAt;
    /** 最后修改时间，Asia/Shanghai */
    private LocalDateTime updatedAt;
    /** 创建人用户ID */
    private Long createdBy;
    /** 最后修改人用户ID */
    private Long updatedBy;
}
