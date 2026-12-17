package com.aifuli.module.supplychain.tradecore.supply.dal.dataobject;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@TableName("sc_supplier_offer")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SupplierOfferDO {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String offerNo;
    private String offerCode;
    private Long supplierId;
    private Long platformSkuId;
    /** 供应商外部商品编码，选合作商品时录入 */
    private String externalSkuCode;
    private Long supplyScopeId;
    private String priceMode;
    private Long draftUnitPrice;
    /** 合作改用固定价时必须清空历史折扣，不让 MyBatis 忽略 null。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer discountBp;
    private String offerSupplyMode;
    private Long draftMaxQuantity;
    private Long draftMinQuantity;
    /** 稳定性评分，人工录入，0-100，默认80 */
    private Integer stabilityScore;
    /** 时效性评分，人工录入，0-100，默认80 */
    private Integer timelinessScore;
    private Long currentVersionId;
    /** 当前商业条款修订号；NULL表示历史版本语义，首次商业保存为1，此后递增。 */
    private Long commercialRevision;
    private Short status;
    @Version
    private Long version;
    private Long createdBy;
    private LocalDateTime createdAt;
    private Long updatedBy;
    private LocalDateTime updatedAt;
}
