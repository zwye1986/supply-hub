-- 人工失败／重新采购的三个独立权限，仅在 system 数据源执行。
-- 前置：已执行 system-supply-chain-admin-menus.sql，订单管理页面存在。
-- 设计：docs/superpowers/specs/2026-11-13-manual-failure-and-refulfillment-design.md#8-前端仍在订单详情操作。
-- 仅注册权限，不自动给角色授权，不触碰供应链库或真实订单。

SET @manual_app = 'supply-chain-admin';
SET @manual_order_page = (
    SELECT MIN(id) FROM system_menu
    WHERE BINARY application_code = BINARY @manual_app
      AND permission = 'supply-chain:order:query' AND type = 2 AND deleted = b'0'
);

INSERT INTO system_menu
    (application_code, name, permission, type, sort, parent_id, path, icon, component, component_name,
     status, visible, keep_alive, always_show, creator, create_time, updater, update_time, deleted)
SELECT @manual_app, actions.name, actions.permission, 3, actions.sort, @manual_order_page,
       '', '', NULL, NULL, 0, b'0', b'0', b'0', 'system', NOW(), 'system', NOW(), b'0'
FROM (
    SELECT '人工确认失败' name, 'supply-chain:fulfillment-case:manual-failure' permission, 51 sort
    UNION ALL SELECT '原供应商重新采购', 'supply-chain:fulfillment-case:refulfill-same-supplier', 52
    UNION ALL SELECT '按当前路由重新采购', 'supply-chain:fulfillment-case:refulfill-reroute', 53
) actions
WHERE @manual_order_page IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM system_menu existing
    WHERE BINARY existing.application_code = BINARY @manual_app
      AND BINARY existing.permission = BINARY actions.permission AND existing.deleted = b'0'
);

-- 缺少父页面时返回空结果，应先部署前置菜单；本脚本不创建另一棵菜单树。
SELECT id, name, permission, parent_id
FROM system_menu
WHERE BINARY application_code = BINARY @manual_app
  AND permission IN ('supply-chain:fulfillment-case:manual-failure',
                     'supply-chain:fulfillment-case:refulfill-same-supplier',
                     'supply-chain:fulfillment-case:refulfill-reroute')
  AND deleted = b'0'
ORDER BY sort, id;
