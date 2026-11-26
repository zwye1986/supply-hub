package com.aifuli.module.supplychain.tradecore.catalog.pricing.rule;

import java.util.Objects;

/**
 * 事实装载前的请求。可信身份与原始定位载荷只交给场景装载器，求值接口不接收此类型。
 * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md §3.1。
 */
public record PricingRequest<P>(PricingScene scene, PricingExecutionMode executionMode, ExplainMode explainMode,
                                TrustedSubjectContext subject, Long overrideTemplateVersionId, P payload) {
    /** 线上入口只能使用服务端选定的生效版本。 */
    public PricingRequest {
        Objects.requireNonNull(scene);
        Objects.requireNonNull(executionMode);
        Objects.requireNonNull(explainMode);
        Objects.requireNonNull(subject);
        if (overrideTemplateVersionId != null
                && (executionMode != PricingExecutionMode.ADMIN_PREVIEW || overrideTemplateVersionId <= 0)) {
            throw new IllegalArgumentException("仅管理端试算可指定有效版本编号");
        }
    }

    /** 鉴权、归属校验后的身份；采购商独立试算时三个项目商品字段同时为空。 */
    public record TrustedSubjectContext(long buyerId, Long projectId, Long listingId, String listingCode,
                                        long platformSpuId, String platformSkuCode) {
        /** 校验身份字段完整性，具体归属由装载方确认。 */
        public TrustedSubjectContext {
            if (buyerId <= 0 || platformSpuId <= 0 || platformSkuCode == null || platformSkuCode.isBlank()) {
                throw new IllegalArgumentException("采购商和服务商品身份缺失");
            }
            if (projectId == null ? listingId != null || listingCode != null
                    : projectId <= 0 || listingId == null || listingId <= 0 || listingCode == null || listingCode.isBlank()) {
                throw new IllegalArgumentException("项目商品身份不完整");
            }
        }
    }
}
