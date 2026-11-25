package com.aifuli.module.supplychain.tradecore.catalog.scenic;

/** 不向调用方泄露内部数据归属或供应商详情的业务异常。 */
public class ScenicTicketException extends RuntimeException {
    private final ScenicTicketFailure reason;

    public ScenicTicketException(ScenicTicketFailure reason, String message) {
        super(message);
        this.reason = reason;
    }

    public ScenicTicketException(ScenicTicketFailure reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public ScenicTicketFailure reason() {
        return reason;
    }
}
