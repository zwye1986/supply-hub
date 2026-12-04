-- 仅扩展商户额度的平台范围，不改动存量配置，不播种默认额度。
-- 设计：docs/superpowers/specs/2026-12-01-hn-csw-direct-recharge-design.md#2-独立商户连接器和原单
ALTER TABLE sc_supplier_merchant_quota
    DROP CHECK ck_sc_merchant_quota_platform,
    ADD CONSTRAINT ck_sc_merchant_quota_platform
        CHECK (platform_code IN ('RENYUE','QNM','SZ_CARD','HN_CSW'));
