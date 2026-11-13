package com.aifuli.module.supplychain.tradecore.catalog.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MoviePricingTemplateVersionDO;
import org.apache.ibatis.annotations.Mapper;

/** 电影定价模板版本持久化映射。设计见电影定价模板设计 §7。 */
@Mapper
public interface MoviePricingTemplateVersionMapper extends BaseMapperX<MoviePricingTemplateVersionDO> {
}
