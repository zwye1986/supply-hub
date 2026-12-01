package com.aifuli.module.supplychain.tradecore.buyer.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProjectTypeDO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.util.Collection;
import java.util.List;

/** 按关联表读取项目档案类型，项目内按已保存顺序排列。 */
@Mapper
public interface BuyerProjectTypeMapper extends BaseMapperX<BuyerProjectTypeDO> {
    default List<BuyerProjectTypeDO> selectOrdered(Collection<Long> projectIds) {
        return selectList(new LambdaQueryWrapper<BuyerProjectTypeDO>()
                .in(BuyerProjectTypeDO::getProjectId, projectIds)
                .orderByAsc(BuyerProjectTypeDO::getPosition));
    }
}
