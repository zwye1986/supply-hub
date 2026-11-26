package com.aifuli.module.supplychain.border.scenicticket.domain;

/** 一个外部业务动作；查询不是第五个业务动作，不写入该操作表。 */
public enum ScenicOperationAction {
    LOCK,
    RELEASE,
    ISSUE
}
