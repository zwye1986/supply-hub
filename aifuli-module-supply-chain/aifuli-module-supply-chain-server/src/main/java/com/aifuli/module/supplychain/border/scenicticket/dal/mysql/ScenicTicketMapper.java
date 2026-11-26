package com.aifuli.module.supplychain.border.scenicticket.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.border.scenicticket.dal.dataobject.ScenicTicketDO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface ScenicTicketMapper extends BaseMapperX<ScenicTicketDO> {
    default List<ScenicTicketDO> selectByOrderId(long orderId) {
        return selectList(new LambdaQueryWrapper<ScenicTicketDO>()
                .eq(ScenicTicketDO::getOrderId, orderId).orderByAsc(ScenicTicketDO::getTicketSeq));
    }
}
