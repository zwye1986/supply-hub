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
 * 已废弃的电影定价区域规则（旧表 {@code sc_movie_pricing_rule} 已从 073 移除，禁止读写）。
 * 当前仅因 {@code MoviePricingService} 尚未在 {@code T05} 切换而暂留以保证编译，详见
 * docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#91-直接删除的文件接口与方法。
 *
 * @deprecated TODO(docs/superpowers/plans/2026-11-23-movie-pricing-template-refactor.md T05,
 * docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#91-直接删除的文件接口与方法):
 * 待 T05 移除 MoviePricingService 中的旧区域规则读写后物理删除。
 */
@Deprecated(forRemoval = true)
@Data @Builder @NoArgsConstructor @AllArgsConstructor
@TableName("sc_movie_pricing_rule")
public class MoviePricingRuleDO {
    /** 电影定价规则主键 */
    @TableId(type = IdType.AUTO) private Long id;
    /** 模板版本主键，逻辑引用sc_movie_pricing_template_version.id */
    private Long templateVersionId;
    /** 区域类型：NATIONAL全国，CITY城市 */
    private String regionType;
    /** 城市编码，全国规则为空 */
    private String cityCode;
    /** 完整五组定价配置JSON */
    private String pricingConfigJson;
    /** 创建时间，Asia/Shanghai */
    private LocalDateTime createdAt;
}
