package com.aifuli.module.supplychain.tradecore.catalog.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MovieProjectPricingVersionDO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * 项目电影商品基础公式不可变版本持久化映射。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#22-五表完整-ddl。
 */
@Mapper
public interface MovieProjectPricingVersionMapper extends BaseMapperX<MovieProjectPricingVersionDO> {

    /** 查询指定基础公式身份下版本号最大的一条不可变版本。 */
    default MovieProjectPricingVersionDO selectLatest(Long projectPricingId) {
        return selectOne(new LambdaQueryWrapper<MovieProjectPricingVersionDO>()
                .eq(MovieProjectPricingVersionDO::getProjectPricingId, projectPricingId)
                .orderByDesc(MovieProjectPricingVersionDO::getVersionNo)
                .last("LIMIT 1"));
    }

    /** 按基础公式身份与精确版本号查询不可变版本。 */
    default MovieProjectPricingVersionDO selectByProjectPricingIdAndVersionNo(Long projectPricingId, Integer versionNo) {
        return selectOne(MovieProjectPricingVersionDO::getProjectPricingId, projectPricingId,
                MovieProjectPricingVersionDO::getVersionNo, versionNo);
    }

    /** 批量按版本主键查询基础公式版本，供项目商品列表批查复用。 */
    default List<MovieProjectPricingVersionDO> selectListByIds(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Collections.emptyList();
        }
        return selectList(new LambdaQueryWrapper<MovieProjectPricingVersionDO>()
                .in(MovieProjectPricingVersionDO::getId, ids)
                .orderByAsc(MovieProjectPricingVersionDO::getId));
    }
}
