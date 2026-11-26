package com.aifuli.module.supplychain.interfaceapi.open.yangshipin;

/** 五接口规范路径；Q9部署前缀未确认前仅保留此内部版本前缀，Gateway不默认公开。 */
public final class YangshipinApiPaths {
    public static final String PREFIX = "/open-api/yangshipin/v1";
    public static final String PROJECT_LIST = "/project/list";
    public static final String TICKET_LOCK = "/ticket/lock";
    public static final String TICKET_UNLOCK = "/ticket/unlock";
    public static final String ORDER_COMPLETE = "/order/complete";
    public static final String ORDER_INFO = "/order/info";

    private YangshipinApiPaths() { }
}
