-- 设计：docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md §7。
-- 仅追加字段和保守下沉旧父级阻断，不启用历史合作，不改写历史交易/执行快照。
ALTER TABLE sc_platform_sku
    ADD COLUMN unshelve_mode VARCHAR(32) NULL COMMENT '下架方式：MANUAL_UNSHELVE手动下架，SYSTEM_UNSHELVE系统下架',
    ADD COLUMN unshelve_reason VARCHAR(64) NULL COMMENT '下架原因：MANUAL人工下架，NO_NORMAL_SUPPLIER无正常合作供应商，LEGACY_PARENT_BLOCKED历史父级阻断';

ALTER TABLE sc_supplier_offer
    ADD COLUMN commercial_revision BIGINT NULL COMMENT '当前商业条款修订号；NULL表示历史版本语义，首次商业保存为1，此后递增',
    MODIFY COLUMN draft_unit_price BIGINT NULL COMMENT '当前商业供应价，CNY分；REALTIME为空',
    MODIFY COLUMN draft_max_quantity BIGINT NULL COMMENT '当前商业供货上限',
    MODIFY COLUMN draft_min_quantity BIGINT NULL COMMENT '当前商业最低起购量';
ALTER TABLE sc_supplier_offer_version
    ADD COLUMN commercial_revision BIGINT NULL COMMENT '冻结的商业条款修订号；NULL表示历史执行版本，不回填';

-- 既有SKU下架不恢复；旧表未记录SKU方式，存在明确父级人工意图时优先继承。
UPDATE sc_platform_sku sku
LEFT JOIN sc_platform_spu spu ON spu.id = sku.spu_id
SET sku.unshelve_mode = CASE WHEN spu.unshelve_mode = 'SYSTEM_UNSHELVE'
                            THEN 'SYSTEM_UNSHELVE' ELSE 'MANUAL_UNSHELVE' END,
    sku.unshelve_reason = CASE WHEN spu.unshelve_mode = 'SYSTEM_UNSHELVE'
                              THEN 'LEGACY_PARENT_BLOCKED' ELSE 'MANUAL' END
WHERE sku.status = 20;

-- 原父草稿/下架阻断的非归档规格保持不可售。父子均草稿保持草稿，父归档仍由父归档守卫阻断。
UPDATE sc_platform_sku sku
JOIN sc_platform_spu spu ON spu.id = sku.spu_id
SET sku.status = 20,
    sku.unshelve_mode = CASE WHEN spu.unshelve_mode = 'MANUAL_UNSHELVE'
                            THEN 'MANUAL_UNSHELVE' ELSE 'SYSTEM_UNSHELVE' END,
    sku.unshelve_reason = CASE WHEN spu.unshelve_mode = 'MANUAL_UNSHELVE'
                              THEN 'MANUAL' ELSE 'LEGACY_PARENT_BLOCKED' END,
    sku.version = sku.version + 1
WHERE (spu.status = 20 AND sku.status IN (0, 10))
   OR (spu.status = 0 AND sku.status = 10);
