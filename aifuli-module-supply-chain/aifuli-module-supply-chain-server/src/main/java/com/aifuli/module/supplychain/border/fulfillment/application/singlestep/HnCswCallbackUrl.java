package com.aifuli.module.supplychain.border.fulfillment.application.singlestep;

import java.net.URI;
import java.net.URISyntaxException;

/** 湖南通知使用原单实际连接器版本的 HTTPS 地址；路径只作定位，认证仍取原单凭据。设计：docs/superpowers/specs/2026-12-01-hn-csw-direct-recharge-design.md#5-回调-ack采购资金和供应商成本分别判断。 */
public final class HnCswCallbackUrl {
    private static final String PREFIX = "/callbacks/suppliers/hn-csw/";
    private static final String TEMPLATE = PREFIX + "{connectorVersionId}";
    private static final String INVALID = "湖南回调地址配置不符合契约";

    private HnCswCallbackUrl() { }

    public static String generate(String base, String callbackPath, Long versionId) {
        validatePath(callbackPath, versionId);
        if (base == null) throw invalid();
        if (base.chars().anyMatch(c -> c <= 32 || c >= 127 || c == '\\')) throw invalid();
        try {
            URI origin = new URI(base).parseServerAuthority();
            if (!"https".equalsIgnoreCase(origin.getScheme()) || origin.getHost() == null
                    || origin.getRawUserInfo() != null || origin.getRawQuery() != null || origin.getRawFragment() != null
                    || origin.getRawAuthority().endsWith(":") || origin.getPort() == 0
                    || !(origin.getRawPath() == null || origin.getRawPath().isEmpty() || "/".equals(origin.getRawPath()))) throw invalid();
            return (base.endsWith("/") ? base.substring(0, base.length() - 1) : base) + PREFIX + versionId;
        } catch (URISyntaxException invalidInput) {
            throw invalid();
        }
    }

    /** 草稿及发布只允许固定模板或当前版本的精确地址。 */
    public static void validatePath(String callbackPath, Long versionId) {
        if (versionId == null || versionId <= 0 || !TEMPLATE.equals(callbackPath) && !(PREFIX + versionId).equals(callbackPath)) throw invalid();
    }

    private static IllegalStateException invalid() { return new IllegalStateException(INVALID); }
}
