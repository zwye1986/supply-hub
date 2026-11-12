package com.aifuli.module.supplychain.border.fulfillment.application.huasheng;

/**
 * 履约使用的Token来源边界；直接授权与旧卡管共享模式遵守同一有界61恢复契约。
 * 设计：docs/superpowers/specs/2026-11-12-huasheng-single-token-authority-design.md#1-边界与所有权。
 */
public interface HuashengTokenProvider {
    /** 获取当前可用Token；失败抛安全HuashengProtocolException，不自动切换授权方。 */
    HuashengTokenEntry getToken(HuashengAuthorizedCallContext context);

    /** 根据实际被拒绝的条目恢复；迟到旧版本不得使已更新Token再次失效。 */
    HuashengTokenEntry refreshAfterRejection(
            HuashengAuthorizedCallContext context, HuashengTokenEntry rejectedEntry);
}
