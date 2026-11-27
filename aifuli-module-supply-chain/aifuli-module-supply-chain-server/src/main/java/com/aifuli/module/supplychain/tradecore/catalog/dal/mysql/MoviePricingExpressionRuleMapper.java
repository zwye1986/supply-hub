package com.aifuli.module.supplychain.tradecore.catalog.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MoviePricingExpressionRuleDO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/**
 * 电影定价表达式规则持久化映射。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#22-五表完整-ddl。
 */
@Mapper
public interface MoviePricingExpressionRuleMapper extends BaseMapperX<MoviePricingExpressionRuleDO> {

    /** 按优先级升序读取指定模板版本下的全部表达式规则（同一场次首条命中即唯一规则）。 */
    default List<MoviePricingExpressionRuleDO> selectListByTemplateVersionIdOrderByPriorityAsc(Long templateVersionId) {
        return selectList(new LambdaQueryWrapper<MoviePricingExpressionRuleDO>()
                .eq(MoviePricingExpressionRuleDO::getTemplateVersionId, templateVersionId)
                .orderByAsc(MoviePricingExpressionRuleDO::getPriority)
                .orderByAsc(MoviePricingExpressionRuleDO::getId));
    }

    /** 清空指定模板版本下的全部表达式规则，供草稿覆盖保存时使用。 */
    default int deleteByTemplateVersionId(Long templateVersionId) {
        return delete(MoviePricingExpressionRuleDO::getTemplateVersionId, templateVersionId);
    }
}
