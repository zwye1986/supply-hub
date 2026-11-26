package com.aifuli.module.supplychain.border.scenicticket.dal.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/** 逐票实名与交付事实；明文不会进入普通订单视图或日志。 */
@TableName("sc_scenic_ticket")
@Data
@Builder
public class ScenicTicketDO {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orderId;
    private Long scenicOrderId;
    private Integer ticketMode;
    private Integer ticketSeq;
    private byte[] visitorCiphertext;
    private String visitorKeyVersion;
    private String supplierTicketId;
    private byte[] codeImageCiphertext;
    private String codeImageKeyVersion;
    private Short status;
    private LocalDateTime observedAt;
    private Long version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
