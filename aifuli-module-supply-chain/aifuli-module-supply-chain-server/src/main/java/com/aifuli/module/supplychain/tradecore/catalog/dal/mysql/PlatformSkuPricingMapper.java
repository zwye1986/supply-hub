package com.aifuli.module.supplychain.tradecore.catalog.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuPricingDO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface PlatformSkuPricingMapper extends BaseMapperX<PlatformSkuPricingDO> {
    default PlatformSkuPricingDO selectBySkuIdForUpdate(Long skuId) {
        return selectOneForUpdate(PlatformSkuPricingDO::getPlatformSkuId, skuId);
    }

    /** 根锁仅用DAL查询真实SKU所属SPU类型，缺失类型由调用者明确失败；见电影定价设计§7。 */
    String selectProductTypeBySkuId(@org.apache.ibatis.annotations.Param("skuId") Long skuId);
}
