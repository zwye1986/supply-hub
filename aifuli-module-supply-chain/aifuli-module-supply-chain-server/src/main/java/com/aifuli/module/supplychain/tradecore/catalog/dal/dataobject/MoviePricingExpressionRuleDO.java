package com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 电影定价表达式规则。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#22-五表完整-ddl。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("sc_movie_pricing_expression_rule")
public class MoviePricingExpressionRuleDO {

    /** 电影定价表达式规则主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 模板版本主键，逻辑引用sc_movie_pricing_template_version.id */
    private Long templateVersionId;

    /** 规则业务编码，模板版本内唯一 */
    private String ruleCode;

    /** 规则展示名称 */
    private String ruleName;

    /** 规则匹配优先级，正整数，数值越小越先匹配，模板版本内唯一 */
    private Integer priority;

    /** 规则录入方式：PRESET预设参数表单，EXPRESSION手写表达式 */
    private String ruleMode;

    /** 预设规则编码，PRESET模式必填，EXPRESSION模式为空 */
    private String presetCode;

    /** 预设规则定义版本号，PRESET模式必填且大于等于1，EXPRESSION模式为空 */
    private Integer presetVersion;

    /** 预设参数快照JSON，PRESET模式必填，EXPRESSION模式为空 */
    private String paramsJson;

    /** QLExpress条件表达式，返回Boolean，仅允许场次与订单级白名单变量 */
    private String conditionExpression;

    /** QLExpress单票分销价表达式，返回数值，单位人民币元 */
    private String distributionPriceExpression;

    /** QLExpress单票销售价表达式，返回数值，单位人民币元 */
    private String salesPriceExpression;

    /** 规则附属配置JSON，包含结构版本、服务费、利润隐藏阈值与税务快照 */
    private String ancillaryConfigJson;

    /** 创建时间，Asia/Shanghai */
    private LocalDateTime createdAt;
}
