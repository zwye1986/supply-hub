package com.aifuli.module.supplychain.routing.application;

import java.util.Objects;

/**
 * 当前供给的封闭业务缺条件，不代表已发布配置损坏。
 *
 * <p>继承原异常父类保持受理方兼容；目录reader只允许捕获此类型。
 * 重复配置、异实体引用和损坏JSON不得包装进本异常。
 * 设计见 {@code docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#5-当前供给与真实自动发布}。</p>
 */
public final class SupplyQualificationUnavailableException extends IllegalStateException {

    public enum Reason {
        /** 尚无启用的标准商品路由策略。 */
        NO_ACTIVE_POLICY,
        /** 当前业务时刻没有已发布且有效的策略版本。 */
        NO_EFFECTIVE_POLICY_VERSION,
        /** 已发布规则存在，但当前主体未命中启用规则。 */
        NO_MATCHED_RULE,
        /** AUTO＋ALL按当前SKU读取的已发布offer池为空。 */
        NO_CANDIDATES
    }

    private final Reason reason;

    public SupplyQualificationUnavailableException(Reason reason, String message) {
        super(message);
        this.reason = Objects.requireNonNull(reason, "供给缺条件原因不能为空");
    }

    public Reason reason() {
        return reason;
    }
}
