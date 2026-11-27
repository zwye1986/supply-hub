package com.aifuli.module.supplychain.tradecore.catalog.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MoviePricingRuleDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 已废弃的电影定价区域规则持久化映射（旧表 {@code sc_movie_pricing_rule} 已从 073 移除，禁止读写）。
 * 当前仅因 {@code MoviePricingService} 尚未在 {@code T05} 切换而暂留以保证编译，详见
 * docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#91-直接删除的文件接口与方法。
 *
 * @deprecated TODO(docs/superpowers/plans/2026-11-23-movie-pricing-template-refactor.md T05,
 * docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#91-直接删除的文件接口与方法):
 * 待 T05 移除 MoviePricingService 中的旧区域规则读写后物理删除。
 */
@Deprecated(forRemoval = true)
@Mapper
public interface MoviePricingRuleMapper extends BaseMapperX<MoviePricingRuleDO> {
}
