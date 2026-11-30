package com.aifuli.module.supplychain.border.fulfillment.application.singlestep;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * 仅为新受理仁跃单生成实际版本回调地址，生成值随后进入原单加密检查点及摘要。
 * 不修复非法输入、不读取当前配置补偿旧单；版本路径只用于定位，不能替代回执认证。
 * 设计：docs/superpowers/specs/2026-10-23-renyue-independent-callback-routing-design.md#3-地址生成合同。
 */
public final class RenyueCallbackUrl {
    private static final String PATH_PREFIX = "/callbacks/suppliers/renyue/";
    private static final String PATH_TEMPLATE = PATH_PREFIX + "{connectorVersionId}";
    private static final String CONFIGURATION_ERROR = "仁跃回调地址配置不符合契约";

    private RenyueCallbackUrl() { }

    /** 校验受控 origin 和当前版本路径，在受理事务内拒绝错误配置，异常不回显输入。 */
    public static String generate(String base, String callbackPath, Long connectorVersionId) {
        String path = resolvePath(callbackPath, connectorVersionId);
        if (base == null || base.isEmpty()) throw invalid();
        // URI本身允许部分非ASCII字符，必须先排除空白/控制/反斜线和非ASCII输入。
        if (base.chars().anyMatch(c -> c <= 32 || c >= 127 || c == '\\')) throw invalid();
        try {
            URI origin = new URI(base).parseServerAuthority();
            String rawPath = origin.getRawPath();
            String authority = origin.getRawAuthority();
            if (!"https".equalsIgnoreCase(origin.getScheme()) || origin.getHost() == null
                    || origin.getRawUserInfo() != null || origin.getRawQuery() != null || origin.getRawFragment() != null
                    || authority == null || authority.endsWith(":")
                    || origin.getPort() == 0 || origin.getPort() > 65535
                    || !(rawPath == null || rawPath.isEmpty() || "/".equals(rawPath))) throw invalid();
            return (base.endsWith("/") ? base.substring(0, base.length() - 1) : base) + path;
        } catch (URISyntaxException ignored) {
            // 不串接URI异常cause，避免上游日志通过其原始消息输出配置内容。
            throw invalid();
        }
    }

    /** 发布与受理共用版本绑定校验；返回当前版本实际接收回调的路径。 */
    public static String resolvePath(String callbackPath, Long connectorVersionId) {
        if (connectorVersionId == null || connectorVersionId <= 0) throw invalid();
        String path = PATH_PREFIX + connectorVersionId;
        if (!PATH_TEMPLATE.equals(callbackPath) && !path.equals(callbackPath)) throw invalid();
        return path;
    }

    private static IllegalStateException invalid() { return new IllegalStateException(CONFIGURATION_ERROR); }
}
