package com.aifuli.module.supplychain.border.scenicticket.domain;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 单票使用事实；协议码是字符串，不与订单整数状态混用。 */
@Getter
@RequiredArgsConstructor
public enum ScenicTicketStatus {
    PENDING((short) 0, null),
    UNUSED((short) 10, "1"),
    REDEEMED((short) 20, "2"),
    REFUNDED((short) 30, "3");

    private final short code;
    private final String protocolCode;

    public String protocolCode() {
        return protocolCode;
    }

    public static ScenicTicketStatus fromCode(short code) {
        for (ScenicTicketStatus status : values()) {
            if (status.code == code) return status;
        }
        throw new IllegalArgumentException("未知景区票券状态: " + code);
    }
}
