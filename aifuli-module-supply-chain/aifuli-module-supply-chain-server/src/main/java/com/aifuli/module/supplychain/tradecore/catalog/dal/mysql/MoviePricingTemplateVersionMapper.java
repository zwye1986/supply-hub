package com.aifuli.module.supplychain.tradecore.catalog.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MoviePricingTemplateVersionDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 电影定价模板版本持久化映射。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#22-五表完整-ddl。
 */
@Mapper
public interface MoviePricingTemplateVersionMapper extends BaseMapperX<MoviePricingTemplateVersionDO> {
}
