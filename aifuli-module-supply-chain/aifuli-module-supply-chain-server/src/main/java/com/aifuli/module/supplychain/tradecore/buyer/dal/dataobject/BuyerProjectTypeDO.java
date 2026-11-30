package com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 项目类型关联，按项目内保存顺序回显。 */
@Data
@TableName("sc_buyer_project_type")
public class BuyerProjectTypeDO {
    private Long projectId;
    private String projectType;
    @TableField("`position`")
    private Integer position;
}
