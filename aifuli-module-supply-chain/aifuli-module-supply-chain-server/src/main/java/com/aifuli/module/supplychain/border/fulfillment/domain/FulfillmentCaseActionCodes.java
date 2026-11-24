package com.aifuli.module.supplychain.border.fulfillment.domain;

/**
 * 履约异常 Case 受控命令与执行状态的持久协议码，与命令表 CHECK 及管理端响应一致。
 * 不复用订单／供应商成功状态：命令 SUCCEEDED 仅表示核实或处置执行完成，不代表履约成功。
 * 设计：docs/superpowers/specs/2026-10-13-huasheng-error-classification-and-failure-closure-design.md#7-持久化与协议兼容。
 */
public final class FulfillmentCaseActionCodes {
    public static final String VERIFY_ORIGIN = "VERIFY_ORIGIN";
    public static final String CONFIRM_FAILURE = "CONFIRM_FAILURE";
    /** 可信原单查询完成交付后解决Case，不是客户端直接改成功的命令。 */
    public static final String CONFIRM_SUCCESS = "CONFIRM_SUCCESS";
    /** 受控原单取卡；设计：docs/superpowers/specs/2026-10-29-huasheng-manual-order-resolution-design.md#141-两步命令与资格。 */
    public static final String RETRY_TAKE = "RETRY_TAKE";
    public static final String RECEIVED = "RECEIVED";
    public static final String STARTED = "STARTED";
    public static final String SUCCEEDED = "SUCCEEDED";
    public static final String FAILED = "FAILED";
    public static final String UNKNOWN = "UNKNOWN";

    private FulfillmentCaseActionCodes() {
    }
}
