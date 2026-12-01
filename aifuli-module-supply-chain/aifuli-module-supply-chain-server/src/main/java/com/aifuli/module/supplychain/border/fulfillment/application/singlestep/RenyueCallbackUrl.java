package com.aifuli.module.supplychain.border.fulfillment.application.singlestep;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * 为新受理的单步骤直充生成实际版本回调地址，生成值随后进入原单加密检查点及摘要。
 * 不修复非法输入、不读取当前配置补偿旧单；版本路径只用于定位，不能替代回执认证。
 * 设计：docs/superpowers/specs/2026-10-23-renyue-independent-callback-routing-design.md#3-地址生成合同。
 */
public final class RenyueCallbackUrl {
    private static final String PATH_PREFIX = "/callbacks/suppliers/renyue/";
    private static final String SZ_CARD_PREFIX = "/callbacks/suppliers/sz-card/";

    private RenyueCallbackUrl() { }

    /** 校验受控 origin 和当前版本路径，在受理事务内拒绝错误配置，异常不回显输入。 */
    public static String generate(String base, String callbackPath, Long connectorVersionId) {
        return generate(base, callbackPath, connectorVersionId, PATH_PREFIX);
    }

    /** 以年年卡独立路径生成当前版本的回调地址，不接受其他供应商的路径。 */
    public static String generateSzCard(String base, String callbackPath, Long connectorVersionId) {
        return generate(base, callbackPath, connectorVersionId, SZ_CARD_PREFIX);
    }

    private static String generate(String base, String callbackPath, Long connectorVersionId, String prefix) {
        String path = resolvePath(callbackPath, connectorVersionId, prefix);
        if (base == null || base.isEmpty()) throw invalid(prefix);
        // URI本身允许部分非ASCII字符，必须先排除空白/控制/反斜线和非ASCII输入。
        if (base.chars().anyMatch(c -> c <= 32 || c >= 127 || c == '\\')) throw invalid(prefix);
        try {
            URI origin = new URI(base).parseServerAuthority();
            String rawPath = origin.getRawPath();
            String authority = origin.getRawAuthority();
            if (!"https".equalsIgnoreCase(origin.getScheme()) || origin.getHost() == null
                    || origin.getRawUserInfo() != null || origin.getRawQuery() != null || origin.getRawFragment() != null
                    || authority == null || authority.endsWith(":")
                    || origin.getPort() == 0 || origin.getPort() > 65535
                    || !(rawPath == null || rawPath.isEmpty() || "/".equals(rawPath))) throw invalid(prefix);
            return (base.endsWith("/") ? base.substring(0, base.length() - 1) : base) + path;
        } catch (URISyntaxException ignored) {
            // 不串接URI异常cause，避免上游日志通过其原始消息输出配置内容。
            throw invalid(prefix);
        }
    }

    /** 仁跃发布与受理共用版本绑定校验；返回当前版本实际接收回调的路径。 */
    public static String resolvePath(String callbackPath, Long connectorVersionId) {
        return resolvePath(callbackPath, connectorVersionId, PATH_PREFIX);
    }

    private static String resolvePath(String callbackPath, Long connectorVersionId, String prefix) {
        if (connectorVersionId == null || connectorVersionId <= 0) throw invalid(prefix);
        String path = prefix + connectorVersionId;
        if (!(prefix + "{connectorVersionId}").equals(callbackPath) && !path.equals(callbackPath)) throw invalid(prefix);
        return path;
    }

    private static IllegalStateException invalid(String prefix) {
        return new IllegalStateException(PATH_PREFIX.equals(prefix) ? "仁跃回调地址配置不符合契约" : "年年卡回调地址配置不符合契约");
    }
}
