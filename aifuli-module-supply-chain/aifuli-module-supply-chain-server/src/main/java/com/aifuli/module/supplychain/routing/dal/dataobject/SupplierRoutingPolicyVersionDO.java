package com.aifuli.module.supplychain.routing.dal.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 策略版本及其冻结权重；历史未冻结权重保留为空，不代表零权重。
 * 设计见 {@code docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#3-数据模型与增量迁移}。
 */
@TableName("sc_supplier_routing_policy_version")
@Data
@Builder
public class SupplierRoutingPolicyVersionDO {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long policyId;
    private Integer versionNo;
    private String versionName;
    private LocalDateTime validFrom;
    private LocalDateTime validTo;
    private byte[] configDigest;
    /** 本版本综合排序稳定性评分权重%，历史未冻结为空。 */
    private Integer stabilityWeight;
    /** 本版本综合排序价格权重%，历史未冻结为空。 */
    private Integer priceWeight;
    /** 本版本综合排序时效评分权重%，历史未冻结为空。 */
    private Integer timelinessWeight;
    private Short status;
    private String publishReason;
    private Long publishedBy;
    private LocalDateTime publishedAt;
    @Version
    private Long version;
    private Long createdBy;
    private LocalDateTime createdAt;
    private Long updatedBy;
    private LocalDateTime updatedAt;
}
