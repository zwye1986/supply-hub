package com.aifuli.module.supplychain.infrastructure.auth;

/** 仅在独立央视频验签完成后写入的调用上下文；普通请求头或DTO不能自行指定项目身份。 */
public final class YangshipinCallContextHolder {
    public record Context(long projectId, long buyerId, String appId, int keyVersion) { }
    private static final ThreadLocal<Context> CONTEXT = new ThreadLocal<>();

    private YangshipinCallContextHolder() { }
    static void set(Context context) { CONTEXT.set(context); }
    static void clear() { CONTEXT.remove(); }
    public static Context require() {
        Context context = CONTEXT.get();
        if (context == null) throw new SecurityException("央视频项目认证上下文缺失");
        return context;
    }
}
