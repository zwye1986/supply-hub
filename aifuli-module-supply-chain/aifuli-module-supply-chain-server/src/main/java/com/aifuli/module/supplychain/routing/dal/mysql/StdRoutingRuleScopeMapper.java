package com.aifuli.module.supplychain.routing.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.framework.common.pojo.PageParam;
import com.aifuli.framework.common.pojo.PageResult;
import com.aifuli.module.supplychain.routing.dal.dataobject.StdRoutingRuleScopeDO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.util.Collection;
import java.util.List;

@Mapper
public interface StdRoutingRuleScopeMapper extends BaseMapperX<StdRoutingRuleScopeDO> {

    String SCOPE_KIND_PLATFORM_SKU = "PLATFORM_SKU";

    /**
     * 按关联身份分页，不丢弃已下架、归档或缺失的商品。
     * 设计见 {@code docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#43-get-routing-rulesrulecodeproducts}。
     */
    default PageResult<StdRoutingRuleScopeDO> selectSkuPage(Long ruleId, PageParam page) {
        return selectPage(page, new LambdaQueryWrapper<StdRoutingRuleScopeDO>()
                .select(StdRoutingRuleScopeDO::getId, StdRoutingRuleScopeDO::getRuleId,
                        StdRoutingRuleScopeDO::getScopeKind, StdRoutingRuleScopeDO::getScopeCode,
                        StdRoutingRuleScopeDO::getCreatedAt)
                .eq(StdRoutingRuleScopeDO::getRuleId, ruleId)
                .eq(StdRoutingRuleScopeDO::getScopeKind, SCOPE_KIND_PLATFORM_SKU)
                .orderByAsc(StdRoutingRuleScopeDO::getScopeCode)
                .orderByAsc(StdRoutingRuleScopeDO::getId));
    }

    default List<StdRoutingRuleScopeDO> selectByRuleIds(Collection<Long> ruleIds) {
        if (ruleIds == null || ruleIds.isEmpty()) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapper<StdRoutingRuleScopeDO>()
                .in(StdRoutingRuleScopeDO::getRuleId, ruleIds)
                .orderByAsc(StdRoutingRuleScopeDO::getRuleId)
                .orderByAsc(StdRoutingRuleScopeDO::getScopeKind)
                .orderByAsc(StdRoutingRuleScopeDO::getScopeCode));
    }

    default int deleteByRuleId(Long ruleId) {
        return delete(new LambdaQueryWrapper<StdRoutingRuleScopeDO>()
                .eq(StdRoutingRuleScopeDO::getRuleId, ruleId));
    }
}
