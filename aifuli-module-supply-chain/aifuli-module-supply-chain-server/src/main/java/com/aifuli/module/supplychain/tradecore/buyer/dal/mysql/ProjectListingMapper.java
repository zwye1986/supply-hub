package com.aifuli.module.supplychain.tradecore.buyer.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.ProjectListingDO;
import org.apache.ibatis.annotations.Mapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.aifuli.module.supplychain.tradecore.buyer.domain.ProjectListingStatus;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface ProjectListingMapper extends BaseMapperX<ProjectListingDO> {
    /** 按不可变主键当前读锁定准入记录；设计见 docs/superpowers/specs/2026-10-03-standard-project-direct-order-price-freeze-design.md#3-定价身份与当前准入。 */
    default ProjectListingDO selectByIdForUpdate(Long id) {
        return selectOneForUpdate(ProjectListingDO::getId, id);
    }

    /**
     * 按 SPU、SKU 业务编码及 listing 主键升序分页；类型非空时在分页前过滤，空集合不筛选。
     * 设计见 docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#72-项目商品。
     */
    IPage<ProjectListingDO> selectPageByProductTypes(IPage<ProjectListingDO> page,
                                                     @Param("projectId") Long projectId,
                                                     @Param("availableStatus") Short availableStatus,
                                                     @Param("productTypes") List<String> productTypes);

    /** 同一筛选与编码排序的不分页查询，兼容 pageSize=-1 的既有列表契约。 */
    List<ProjectListingDO> selectAllByProductTypes(@Param("projectId") Long projectId,
                                                   @Param("availableStatus") Short availableStatus,
                                                   @Param("productTypes") List<String> productTypes);

    default ProjectListingDO selectByCode(String listingCode) {
        return selectOne(ProjectListingDO::getListingCode, listingCode);
    }

    default ProjectListingDO selectByCodeForUpdate(String listingCode) {
        return selectOneForUpdate(ProjectListingDO::getListingCode, listingCode);
    }

    default ProjectListingDO selectByProjectAndBuyerProduct(Long projectId, Long buyerProductId) {
        return selectOne(ProjectListingDO::getProjectId, projectId,
                ProjectListingDO::getBuyerProductId, buyerProductId);
    }

    /**
     * 普通一致性读返回按项目／身份排序的有效 PLT，不加行锁；Reader 在同一独立新 RR 中核验归属与版本。
     * 见 docs/superpowers/specs/2026-10-09-saleable-catalog-order-acceptance-design.md#71-资格语义不变。
     */
    default List<ProjectListingDO> selectAvailableByBuyerProductId(Long buyerProductId) {
        return selectList(new LambdaQueryWrapper<ProjectListingDO>()
                .eq(ProjectListingDO::getBuyerProductId, buyerProductId)
                .eq(ProjectListingDO::getStatus, ProjectListingStatus.AVAILABLE.getCode())
                .orderByAsc(ProjectListingDO::getProjectId)
                .orderByAsc(ProjectListingDO::getId));
    }
}
