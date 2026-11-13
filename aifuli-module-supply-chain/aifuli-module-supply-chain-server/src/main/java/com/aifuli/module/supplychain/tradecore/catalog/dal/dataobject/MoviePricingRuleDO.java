package com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** 电影定价区域规则。设计见 docs/superpowers/specs/2026-11-10-movie-pricing-template-design.md §7。 */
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
