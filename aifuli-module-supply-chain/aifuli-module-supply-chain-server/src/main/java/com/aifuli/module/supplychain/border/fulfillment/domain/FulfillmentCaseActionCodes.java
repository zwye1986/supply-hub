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
    /** 线下确认原尝试失败，不依赖在线核实命令；新人工语义见2026-11-13设计 §4。 */
    public static final String OFFLINE_CONFIRM_FAILURE = "OFFLINE_CONFIRM_FAILURE";
    /** 原供应商、原业务参数，以新供应商单号重新采购；见2026-11-13设计 §5.1。 */
    public static final String REFULFILL_SAME_SUPPLIER = "REFULFILL_SAME_SUPPLIER";
    /** 按当前路由及原冻结结算价，以新供应商单号重新采购；见2026-11-13设计 §5.2。 */
    public static final String REFULFILL_REROUTE = "REFULFILL_REROUTE";
    public static final String RESOLUTION_SOURCE_OFFLINE = "OFFLINE";
    public static final int RESOLUTION_SNAPSHOT_SCHEMA_VERSION = 1;
    public static final String MANUAL_CONFIRMED_FAILURE = "MANUAL_CONFIRMED_FAILURE";
    public static final String LOCAL_DELIVERY_CONFLICT = "LOCAL_DELIVERY_CONFLICT";
    public static final String RESERVATION_CONFLICT = "RESERVATION_CONFLICT";
    public static final String HISTORICAL_ATTEMPT_READ_ONLY = "HISTORICAL_ATTEMPT_READ_ONLY";
    public static final String CURRENT_ORDER_NOT_MANUAL = "CURRENT_ORDER_NOT_MANUAL";
    public static final String UNSUPPORTED_MANUAL_RESOLUTION = "UNSUPPORTED_MANUAL_RESOLUTION";
    public static final String RECEIVED = "RECEIVED";
    public static final String STARTED = "STARTED";
    public static final String SUCCEEDED = "SUCCEEDED";
    public static final String FAILED = "FAILED";
    public static final String UNKNOWN = "UNKNOWN";

    private FulfillmentCaseActionCodes() {
    }
}
