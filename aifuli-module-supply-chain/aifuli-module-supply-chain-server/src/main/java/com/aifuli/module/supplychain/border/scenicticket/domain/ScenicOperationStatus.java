package com.aifuli.module.supplychain.border.scenicticket.domain;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum ScenicOperationStatus {
    PENDING((short) 0),
    EXECUTING((short) 10),
    UNKNOWN((short) 20),
    SUCCEEDED((short) 30),
    REJECTED((short) 40),
    MANUAL((short) 90);

    private final short code;

    public static ScenicOperationStatus fromCode(short code) {
        for (ScenicOperationStatus status : values()) if (status.code == code) return status;
        throw new IllegalArgumentException("未知景区操作状态: " + code);
    }
}
