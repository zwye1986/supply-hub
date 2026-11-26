package com.aifuli.module.supplychain.border.scenicticket.domain;

import java.util.List;

/** 央视频订单使用状态投影；Q7 未确定的核销与退票混合状态失败关闭。 */
public final class ScenicOrderProtocolStatus {
    public static final int PAID_UNUSED = 3;
    public static final int REDEEMED = 5;
    public static final int REFUNDED = 6;
    public static final int PARTIALLY_REDEEMED = 7;
    public static final int PARTIALLY_REFUNDED = 8;

    private ScenicOrderProtocolStatus() { }

    public static int aggregate(List<ScenicTicketStatus> tickets) {
        if (tickets.isEmpty()) throw new IllegalArgumentException("已出票订单必须包含逐票状态");
        long unused = tickets.stream().filter(s -> s == ScenicTicketStatus.UNUSED).count();
        long redeemed = tickets.stream().filter(s -> s == ScenicTicketStatus.REDEEMED).count();
        long refunded = tickets.stream().filter(s -> s == ScenicTicketStatus.REFUNDED).count();
        if (unused + redeemed + refunded != tickets.size()) {
            throw new IllegalStateException("未出票票券不能生成已支付使用状态");
        }
        if (redeemed > 0 && refunded > 0) {
            throw new IllegalStateException("核销与退票混合的聚合口径待Q7确认");
        }
        if (redeemed == tickets.size()) return REDEEMED;
        if (refunded == tickets.size()) return REFUNDED;
        if (redeemed > 0) return PARTIALLY_REDEEMED;
        if (refunded > 0) return PARTIALLY_REFUNDED;
        return PAID_UNUSED;
    }
}
