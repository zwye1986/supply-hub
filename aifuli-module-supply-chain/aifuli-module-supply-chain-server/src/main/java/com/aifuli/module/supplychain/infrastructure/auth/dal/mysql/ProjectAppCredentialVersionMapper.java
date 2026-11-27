package com.aifuli.module.supplychain.infrastructure.auth.dal.mysql;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.infrastructure.auth.dal.dataobject.ProjectAppCredentialVersionDO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/** 项目应用凭证版本认证只读 Mapper。 */
@Mapper
public interface ProjectAppCredentialVersionMapper extends BaseMapperX<ProjectAppCredentialVersionDO> {

    /** 按应用与密钥版本查询唯一凭证行。 */
    default ProjectAppCredentialVersionDO selectByApplicationIdAndKeyVersion(Long applicationId, int keyVersion) {
        return selectOne(new LambdaQueryWrapper<ProjectAppCredentialVersionDO>()
                .eq(ProjectAppCredentialVersionDO::getApplicationId, applicationId)
                .eq(ProjectAppCredentialVersionDO::getKeyVersion, keyVersion));
    }

    /** 无keyVersion协议固定读取CURRENT版本，不能尝试历史或GRACE密钥；应用标识使用参数绑定。 */
    Integer selectCurrentKeyVersion(@org.apache.ibatis.annotations.Param("appId") String appId);

    /** 查询应用所有历史凭证版本；调用方不得回传 secretRef。 */
    default List<ProjectAppCredentialVersionDO> selectByApplicationId(Long applicationId) {
        return selectList(new LambdaQueryWrapper<ProjectAppCredentialVersionDO>()
                .eq(ProjectAppCredentialVersionDO::getApplicationId, applicationId)
                .orderByDesc(ProjectAppCredentialVersionDO::getKeyVersion));
    }
}
