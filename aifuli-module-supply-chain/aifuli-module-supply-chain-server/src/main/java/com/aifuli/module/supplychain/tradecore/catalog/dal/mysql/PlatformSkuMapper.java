package com.aifuli.module.supplychain.tradecore.catalog.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import java.util.List;

@Mapper
public interface PlatformSkuMapper extends BaseMapperX<PlatformSkuDO> {
    /** 路由选品先按SKU过滤计数；目录EXISTS与分页共用XML条件。 */
    long countRoutingOptions(@Param("buyerIds") List<Long> buyerIds,
                             @Param("projectIds") List<Long> projectIds,
                             @Param("productTypes") List<String> productTypes,
                             @Param("keyword") String keyword);

    /** 仅取本页身份，再通过自动resultMap批量读取SKU（保留JSON类型处理器）。 */
    List<Long> selectRoutingOptionIds(@Param("buyerIds") List<Long> buyerIds,
                                     @Param("projectIds") List<Long> projectIds,
                                     @Param("productTypes") List<String> productTypes,
                                     @Param("keyword") String keyword,
                                     @Param("offset") long offset, @Param("pageSize") int pageSize);

    /**
     * 批量核对提交编码的当前目录/类型交集，不套SKU候选上架限制或分页。
     * 设计见 docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#51-sql-形状与数据所有权。
     */
    List<String> selectRoutingMatchingCodes(@Param("skuCodes") List<String> skuCodes,
                                            @Param("buyerIds") List<Long> buyerIds,
                                            @Param("projectIds") List<Long> projectIds,
                                            @Param("productTypes") List<String> productTypes);

    default PlatformSkuDO selectByCode(String code) {
        return selectOne(PlatformSkuDO::getSkuCode, code);
    }

    default PlatformSkuDO selectByCodeForUpdate(String code) {
        return selectOneForUpdate(PlatformSkuDO::getSkuCode, code);
    }

    /**
     * 悲观锁锁定平台 SKU，保障限购判断期间 SKU 状态与限额快照的一致性。
     *
     * <p>设计见 {@code docs/superpowers/specs/2026-09-11-supply-chain-product-center-design.md#35-sku-限购计算并发与释放规则}。</p>
     */
    default PlatformSkuDO selectByIdForUpdate(Long id) {
        return selectOneForUpdate(PlatformSkuDO::getId, id);
    }
}
