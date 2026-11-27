package com.aifuli.module.supplychain.border.scenicticket.domain;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 景区订单状态；存储值与 074 变更集 CHECK 一致，不复用 CARD 履约状态。 */
@Getter
@RequiredArgsConstructor
public enum ScenicOrderStatus {
    LOCKING((short) 0),
    LOCKED((short) 10),
    RELEASING((short) 20),
    ISSUING((short) 30),
    ISSUED((short) 40),
    CANCELLED((short) 50),
    FAILED((short) 60),
    MANUAL((short) 90);

    private final short code;

    public static ScenicOrderStatus fromCode(short code) {
        for (ScenicOrderStatus status : values()) {
            if (status.code == code) return status;
        }
        throw new IllegalArgumentException("未知景区订单状态: " + code);
    }
}
