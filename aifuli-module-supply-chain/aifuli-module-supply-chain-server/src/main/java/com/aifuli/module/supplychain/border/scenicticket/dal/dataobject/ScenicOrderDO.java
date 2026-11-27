package com.aifuli.module.supplychain.border.scenicticket.dal.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/** 景区订单详情；游客不属于采购商C端用户，不写入总单buyer_user_id。 */
@TableName("sc_scenic_order")
@Data
@Builder
public class ScenicOrderDO {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orderId;
    private String scenicCode;
    private String repertoireCode;
    private String sessionCode;
    private String priceCode;
    private Long platformSpuId;
    private Long platformSkuId;
    private Integer ticketMode;
    private Long unitPriceCents;
    private Long totalAmountCents;
    private Integer quantity;
    private byte[] requestFingerprint;
    private Short status;
    private String supplierLockReference;
    private LocalDateTime lockExpiresAt;
    private LocalDateTime paidNotifiedAt;
    private LocalDateTime latePaidNotifiedAt;
    private byte[] electronicCodeCiphertext;
    private String electronicCodeKeyVersion;
    private String failureReasonCode;
    private Long version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime completedAt;
}
