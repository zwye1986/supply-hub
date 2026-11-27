package com.aifuli.module.supplychain.border.scenicticket.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.border.scenicticket.dal.dataobject.ScenicOrderDO;
import com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOrderStatus;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDateTime;

@Mapper
public interface ScenicOrderMapper extends BaseMapperX<ScenicOrderDO> {
    default ScenicOrderDO selectByOrderId(long orderId) {
        return selectOne(ScenicOrderDO::getOrderId, orderId);
    }

    default int transition(long id, ScenicOrderStatus expected, ScenicOrderStatus next,
                           LocalDateTime paidNotifiedAt, String failureReason, LocalDateTime now) {
        return update(null, new LambdaUpdateWrapper<ScenicOrderDO>()
                .set(ScenicOrderDO::getStatus, next.getCode())
                .set(paidNotifiedAt != null, ScenicOrderDO::getPaidNotifiedAt, paidNotifiedAt)
                .set(ScenicOrderDO::getFailureReasonCode, failureReason)
                .set(ScenicOrderDO::getUpdatedAt, now)
                .setSql("version = version + 1")
                .eq(ScenicOrderDO::getId, id).eq(ScenicOrderDO::getStatus, expected.getCode()));
    }
}
