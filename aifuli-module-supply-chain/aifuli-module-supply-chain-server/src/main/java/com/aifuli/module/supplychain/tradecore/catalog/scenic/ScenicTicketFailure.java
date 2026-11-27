package com.aifuli.module.supplychain.tradecore.catalog.scenic;

/** 景区内部失败分类，由央视频协议边界统一转换。 */
public enum ScenicTicketFailure {
    INVALID_ARGUMENT,
    INACCESSIBLE,
    INVENTORY_INSUFFICIENT,
    STATE_CONFLICT,
    IDEMPOTENCY_CONFLICT,
    RESULT_UNKNOWN,
    ISSUE_REJECTED,
    SUPPLIER_NOT_CONFIGURED
}
