package com.aifuli.module.supplychain.infrastructure.identity;

/**
 * 事务外预分配的不可变订单身份；总单与商户单为24位ASCII数字，尝试号为BO前缀加独立数字主体。
 * 仅创建总单时其余两号为空；标准履约三个数字主体不得相同。
 * 设计见 {@code docs/superpowers/specs/2026-11-13-order-number-prefix-design.md#2-标准履约三号批次}。
 */
public record PreparedOrderNumbers(String orderNo, String billno, String bOrderNo) {
  public PreparedOrderNumbers {
    validate(orderNo);
    if (billno != null) {
      validate(billno);
      if (orderNo.equals(billno)) throw new IllegalArgumentException("订单号与商户单号必须不同");
    }
    if ((billno == null) != (bOrderNo == null))
      throw new IllegalArgumentException("标准履约须同时预分配商户单号与尝试号");
    if (bOrderNo != null) {
      if (!bOrderNo.startsWith(BusinessNoPrefixes.BO))
        throw new IllegalArgumentException("供应商尝试号须使用BO前缀");
      String body = bOrderNo.substring(BusinessNoPrefixes.BO.length());
      validate(body);
      if (body.equals(orderNo) || body.equals(billno))
        throw new IllegalArgumentException("供应商尝试号须独立分配数字主体");
    }
  }

  private static void validate(String value) {
    if (value == null || !value.matches("[0-9]{24}"))
      throw new IllegalArgumentException("预分配编号必须为24位ASCII数字");
  }
}
