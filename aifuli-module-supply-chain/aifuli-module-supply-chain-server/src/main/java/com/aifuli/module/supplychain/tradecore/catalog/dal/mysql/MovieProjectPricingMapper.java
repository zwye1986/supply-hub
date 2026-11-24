package com.aifuli.module.supplychain.tradecore.catalog.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MovieProjectPricingDO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * 项目电影商品基础公式身份持久化映射。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#22-五表完整-ddl。
 */
@Mapper
public interface MovieProjectPricingMapper extends BaseMapperX<MovieProjectPricingDO> {

    /** 按项目商品 listingId 查询唯一基础公式身份。 */
    default MovieProjectPricingDO selectByListingId(Long listingId) {
        return selectOne(MovieProjectPricingDO::getListingId, listingId);
    }

    /** 按项目商品 listingId 加行锁查询基础公式身份（遵守 Project -> Listing -> MovieProjectPricing 锁序）。 */
    default MovieProjectPricingDO selectByListingIdForUpdate(Long listingId) {
        return selectOneForUpdate(MovieProjectPricingDO::getListingId, listingId);
    }

    /** 批量按 listingId 查询项目电影商品基础公式身份，供列表投影复用。 */
    default List<MovieProjectPricingDO> selectListByListingIds(Collection<Long> listingIds) {
        if (listingIds == null || listingIds.isEmpty()) {
            return Collections.emptyList();
        }
        return selectList(new LambdaQueryWrapper<MovieProjectPricingDO>()
                .in(MovieProjectPricingDO::getListingId, listingIds)
                .orderByAsc(MovieProjectPricingDO::getId));
    }

    /** 按项目与平台 SKU 查询关联基础公式身份列表（命中非唯一索引 idx_sc_movie_project_pricing_project_sku）。 */
    default List<MovieProjectPricingDO> selectListByProjectIdAndPlatformSkuId(Long projectId, Long platformSkuId) {
        return selectList(new LambdaQueryWrapper<MovieProjectPricingDO>()
                .eq(MovieProjectPricingDO::getProjectId, projectId)
                .eq(MovieProjectPricingDO::getPlatformSkuId, platformSkuId)
                .orderByAsc(MovieProjectPricingDO::getId));
    }
}
