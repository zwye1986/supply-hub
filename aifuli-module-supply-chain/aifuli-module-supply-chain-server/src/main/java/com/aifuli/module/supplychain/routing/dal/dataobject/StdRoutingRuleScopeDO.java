package com.aifuli.module.supplychain.routing.dal.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 路由规则范围明细：分销商、项目、商品类型及平台SKU的指定范围编码。
 *
 * <p>供应商不落本表（AUTO+SPECIFIED 的候选供应商落在候选表并保序）。
 * 设计见 {@code docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#3-数据模型与增量迁移}。</p>
 */
@TableName("sc_std_routing_rule_scope")
@Data
@Builder
public class StdRoutingRuleScopeDO {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long ruleId;
    /** 范围维度：DISTRIBUTOR分销商，PROJECT项目，PRODUCT_TYPE商品类型，PLATFORM_SKU平台SKU。 */
    private String scopeKind;
    /** 范围编码：buyer_code/project_code/type_code/sku_code，按scope_kind解释。 */
    private String scopeCode;
    private LocalDateTime createdAt;
}
