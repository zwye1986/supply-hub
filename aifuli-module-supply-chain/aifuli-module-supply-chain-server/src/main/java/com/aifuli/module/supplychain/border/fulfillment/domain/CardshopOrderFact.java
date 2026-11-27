package com.aifuli.module.supplychain.border.fulfillment.domain;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;

/**
 * 卡管唯一原单的资金与停发观察，不含资产正文，不授予直接扣款/释放资格。
 * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#45-中台结果映射。
 */
@JsonSerialize(using = FulfillmentInternalOnlySerializer.class)
public record CardshopOrderFact(String orderSn, String outOrderSn, long version, String state,
        boolean deliveryClosed, int deliveredQuantity, String chargeState, long chargedAmountFen,
        long refundedAmountFen, String paymentRecordId, String refundRecordId) implements FulfillmentProtocolFact {
    public static final String RESULT_NOT_FOUND = "NOT_FOUND";
    public static final String STATE_REJECTED = "REJECTED";
    public static final String STATE_ACCEPTED = "ACCEPTED";
    public static final String STATE_PROCESSING = "PROCESSING";
    public static final String STATE_SUCCEEDED = "SUCCEEDED";
    public static final String STATE_FAILED_FINAL = "FAILED_FINAL";
    public static final String STATE_MANUAL = "MANUAL";
    public static final String CHARGE_NOT_CHARGED = "NOT_CHARGED";
    public static final String CHARGE_CHARGED = "CHARGED";
    public static final String CHARGE_REFUND_PENDING = "REFUND_PENDING";
    public static final String CHARGE_REFUNDED = "REFUNDED";
    public static final String CHARGE_RECONCILE_REQUIRED = "RECONCILE_REQUIRED";
    @Override public String toString() { return "CardshopOrderFact[version=" + version + ", state=" + state + "]"; }
}
