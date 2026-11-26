-- SKU 范围与版本权重；不修改已执行的044，不重算已发布配置摘要。
-- 设计见 docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#3-数据模型与增量迁移。
ALTER TABLE sc_std_routing_rule
    ADD COLUMN product_mode VARCHAR(16) NOT NULL DEFAULT 'ALL'
        COMMENT '适用平台SKU范围：ALL全部（含后续新增），SPECIFIED指定',
    ADD CONSTRAINT ck_sc_std_rule_product_mode CHECK (product_mode IN ('ALL', 'SPECIFIED'));

ALTER TABLE sc_std_routing_rule_scope
    DROP CHECK ck_sc_std_rule_scope_kind,
    MODIFY COLUMN scope_kind VARCHAR(16) NOT NULL
        COMMENT '范围维度：DISTRIBUTOR分销商，PROJECT项目，PRODUCT_TYPE商品类型，PLATFORM_SKU平台SKU',
    MODIFY COLUMN scope_code VARCHAR(64) NOT NULL
        COMMENT '范围编码：buyer_code/project_code/type_code/sku_code，按scope_kind解释',
    ADD CONSTRAINT ck_sc_std_rule_scope_kind
        CHECK (scope_kind IN ('DISTRIBUTOR', 'PROJECT', 'PRODUCT_TYPE', 'PLATFORM_SKU'));

ALTER TABLE sc_supplier_routing_policy_version
    ADD COLUMN stability_weight SMALLINT NULL
        COMMENT '本版本综合排序稳定性评分权重%，历史未冻结为空',
    ADD COLUMN price_weight SMALLINT NULL
        COMMENT '本版本综合排序价格权重%，历史未冻结为空',
    ADD COLUMN timeliness_weight SMALLINT NULL
        COMMENT '本版本综合排序时效评分权重%，历史未冻结为空',
    ADD CONSTRAINT ck_sc_routing_version_weights CHECK (
        (stability_weight IS NULL AND price_weight IS NULL AND timeliness_weight IS NULL)
        OR (stability_weight IS NOT NULL AND price_weight IS NOT NULL AND timeliness_weight IS NOT NULL
            AND stability_weight BETWEEN 0 AND 100
            AND price_weight BETWEEN 0 AND 100
            AND timeliness_weight BETWEEN 0 AND 100
            AND stability_weight + price_weight + timeliness_weight = 100)
    );

-- 仅补全可证明未被修改的044初始化事实。聚合派生表固定单版本/单规则，
-- 不用当前策略值推测任意历史版本；其余存量保持NULL，等待受控完整后继发布。
UPDATE sc_supplier_routing_policy_version v
JOIN sc_supplier_routing_policy p ON p.id = v.policy_id
JOIN (SELECT policy_id FROM sc_supplier_routing_policy_version GROUP BY policy_id HAVING COUNT(*) = 1) only_version
    ON only_version.policy_id = p.id
JOIN (SELECT policy_version_id FROM sc_std_routing_rule GROUP BY policy_version_id HAVING COUNT(*) = 1) only_rule
    ON only_rule.policy_version_id = v.id
JOIN sc_std_routing_rule r ON r.policy_version_id = v.id
SET v.stability_weight = 40, v.price_weight = 30, v.timeliness_weight = 30
WHERE p.policy_code = 'STANDARD_PRODUCT_PRIMARY'
  AND p.policy_name = '标准商品供给路由' AND p.routing_type = 'STANDARD_PRODUCT'
  AND p.status = 10 AND p.active_flag = 1 AND p.version = 0
  AND p.stability_weight = 40 AND p.price_weight = 30 AND p.timeliness_weight = 30
  AND v.version_no = 1 AND v.version_name = '全局默认规则预置'
  AND v.publish_reason = '系统预置全局默认规则'
  AND v.config_digest = UNHEX(REPEAT('0', 64))
  AND v.status = 10 AND v.published_by = 1 AND v.published_at IS NOT NULL
  AND v.valid_to IS NULL AND v.version = 0
  AND v.stability_weight IS NULL AND v.price_weight IS NULL AND v.timeliness_weight IS NULL
  AND r.rule_code = 'GLOBAL_DEFAULT' AND r.rule_name = '全局默认规则'
  AND r.route_mode = 'AUTO' AND r.primary_supplier_id IS NULL
  AND r.distributor_mode = 'ALL' AND r.project_mode = 'ALL'
  AND r.product_type_mode = 'ALL' AND r.supplier_mode = 'ALL' AND r.product_mode = 'ALL'
  AND r.max_supply_price_cents IS NULL
  AND r.strategy_priority_1 = 'STABLE' AND r.strategy_priority_2 = 'PRICE'
  AND r.strategy_priority_3 = 'COMPOSITE'
  AND r.rule_priority = 9999 AND r.status = 10 AND r.protected_rule = 1 AND r.version = 0
  AND NOT EXISTS (SELECT 1 FROM sc_std_routing_rule_scope s WHERE s.rule_id = r.id)
  AND NOT EXISTS (SELECT 1 FROM sc_std_routing_candidate c WHERE c.rule_id = r.id);
