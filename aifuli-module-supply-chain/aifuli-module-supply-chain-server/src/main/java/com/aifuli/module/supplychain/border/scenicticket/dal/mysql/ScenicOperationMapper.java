package com.aifuli.module.supplychain.border.scenicticket.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.border.scenicticket.dal.dataobject.ScenicOperationDO;
import com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ScenicOperationMapper extends BaseMapperX<ScenicOperationDO> {
    default ScenicOperationDO selectByOrderAndAction(long orderId, ScenicOperationAction action) {
        return selectOne(new LambdaQueryWrapper<ScenicOperationDO>()
                .eq(ScenicOperationDO::getOrderId, orderId).eq(ScenicOperationDO::getAction, action.name()));
    }
}
