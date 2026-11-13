-- 电影定价后台功能权限；仅在 system 数据源执行，不在供应链库执行。
-- 设计：docs/superpowers/specs/2026-11-10-movie-pricing-template-design.md#75-管理端-http-与试算。
-- 前置：已执行 system-supply-chain-admin-menus.sql，供应链根目录已存在。
-- 这里只注册后端功能权限，不创建尚未实现的前端页面，不自动为角色授权。

SET @movie_pricing_app = 'supply-chain-admin';
SET @movie_pricing_root = (
    SELECT MIN(id) FROM system_menu
    WHERE BINARY application_code = BINARY @movie_pricing_app
      AND permission = 'supply-chain:admin' AND parent_id = 0 AND deleted = b'0'
);

INSERT INTO system_menu
    (application_code, name, permission, type, sort, parent_id, path, icon, component, component_name,
     status, visible, keep_alive, always_show, creator, create_time, updater, update_time, deleted)
SELECT @movie_pricing_app, '电影定价查询与试算', 'supply-chain:movie-pricing:query', 3, 90,
       @movie_pricing_root, '', '', NULL, NULL,
       0, b'0', b'0', b'0', 'system', NOW(), 'system', NOW(), b'0'
WHERE @movie_pricing_root IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM system_menu
    WHERE BINARY application_code = BINARY @movie_pricing_app
      AND permission = 'supply-chain:movie-pricing:query' AND deleted = b'0'
);

INSERT INTO system_menu
    (application_code, name, permission, type, sort, parent_id, path, icon, component, component_name,
     status, visible, keep_alive, always_show, creator, create_time, updater, update_time, deleted)
SELECT @movie_pricing_app, '电影定价编辑与发布', 'supply-chain:movie-pricing:update', 3, 91,
       @movie_pricing_root, '', '', NULL, NULL,
       0, b'0', b'0', b'0', 'system', NOW(), 'system', NOW(), b'0'
WHERE @movie_pricing_root IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM system_menu
    WHERE BINARY application_code = BINARY @movie_pricing_app
      AND permission = 'supply-chain:movie-pricing:update' AND deleted = b'0'
);

-- 返回可核对结果；缺少根目录时应先完成前置菜单部署，不在此脚本创建另一套根目录。
SELECT id, name, permission, parent_id
FROM system_menu
WHERE BINARY application_code = BINARY @movie_pricing_app
  AND permission IN ('supply-chain:movie-pricing:query', 'supply-chain:movie-pricing:update')
  AND deleted = b'0';
