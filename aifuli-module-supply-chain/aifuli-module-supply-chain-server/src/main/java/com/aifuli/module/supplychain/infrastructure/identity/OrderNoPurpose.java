package com.aifuli.module.supplychain.infrastructure.identity;

/**
 * 封闭的创建用途；标准履约一次预分配总单、商户单和独立尝试身份，批次数不得由外部请求决定。
 * 设计见 {@code docs/superpowers/specs/2026-11-13-order-number-prefix-design.md#2-标准履约三号批次}。
 */
public enum OrderNoPurpose {
  ORDER_ONLY(1),
  STANDARD_FULFILLMENT(3);
  private final int count;

  OrderNoPurpose(int count) {
    this.count = count;
  }

  public int count() {
    return count;
  }
}
