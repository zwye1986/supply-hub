package com.aifuli.module.supplychain.border.scenicticket.dal.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/** 每个锁票/释放/出票动作只有一个稳定requestNo。 */
@TableName("sc_scenic_operation")
@Data
@Builder
public class ScenicOperationDO {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orderId;
    private Long scenicOrderId;
    private String action;
    private String requestNo;
    private String externalReference;
    private Short status;
    private Integer attemptCount;
    private String rejectionCode;
    private String unknownReasonCode;
    private Long version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime completedAt;
}
