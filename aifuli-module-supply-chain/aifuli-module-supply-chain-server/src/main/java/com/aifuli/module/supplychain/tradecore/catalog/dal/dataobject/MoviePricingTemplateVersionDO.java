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
 * 电影定价模板版本。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#22-五表完整-ddl。
 */
@Data @Builder @NoArgsConstructor @AllArgsConstructor
@TableName("sc_movie_pricing_template_version")
public class MoviePricingTemplateVersionDO {
    /** 电影定价模板版本主键 */
    @TableId(type = IdType.AUTO) private Long id;
    /** 模板主键，逻辑引用sc_movie_pricing_template.id */
    private Long templateId;
    /** 模板内版本号，从1递增 */
    private Integer versionNo;
    /** 版本状态：DRAFT草稿，PUBLISHED已发布 */
    private String status;
    /** 定价配置结构版本号，当前固定为1 */
    private Integer schemaVersion;
    /** 发布人用户ID，草稿为空 */
    private Long publishedBy;
    /** 发布时间，Asia/Shanghai，草稿为空 */
    private LocalDateTime publishedAt;
    /** 创建时间，Asia/Shanghai */
    private LocalDateTime createdAt;
}
