-- 只提升全部未归档规格一致且合法的规则。两项独立判定，不覆盖或删除原 SKU 数据。
UPDATE sc_platform_spu AS p
LEFT JOIN (
    SELECT spu_id,
           COUNT(*) AS sku_count,
           SUM(order_limit_enabled = 0) AS order_disabled,
           SUM(order_limit_enabled = 1 AND max_quantity = 1) AS order_enabled,
           SUM(user_limit_enabled = 0) AS user_disabled,
           SUM(user_limit_enabled = 1 AND user_limit_quantity > 0
               AND user_limit_period IN ('LIFETIME', 'YEAR', 'MONTH', 'WEEK', 'DAY')) AS user_enabled,
           MIN(CASE WHEN user_limit_enabled = 1 THEN user_limit_period END) AS min_period,
           MAX(CASE WHEN user_limit_enabled = 1 THEN user_limit_period END) AS max_period,
           MIN(CASE WHEN user_limit_enabled = 1 THEN user_limit_quantity END) AS min_quantity,
           MAX(CASE WHEN user_limit_enabled = 1 THEN user_limit_quantity END) AS max_quantity
    FROM sc_platform_sku
    WHERE status != 90
    GROUP BY spu_id
) AS rules ON rules.spu_id = p.id
SET p.order_limit_enabled = CASE
        WHEN rules.sku_count IS NULL OR rules.order_disabled = rules.sku_count THEN 0
        WHEN rules.order_enabled = rules.sku_count THEN 1 END,
    p.order_limit_quantity = CASE WHEN rules.order_enabled = rules.sku_count THEN 1 END,
    p.user_limit_enabled = CASE
        WHEN rules.sku_count IS NULL OR rules.user_disabled = rules.sku_count THEN 0
        WHEN rules.user_enabled = rules.sku_count AND rules.min_period = rules.max_period
             AND rules.min_quantity = rules.max_quantity THEN 1 END,
    p.user_limit_period = CASE WHEN rules.user_enabled = rules.sku_count AND rules.min_period = rules.max_period
             AND rules.min_quantity = rules.max_quantity THEN rules.min_period END,
    p.user_limit_quantity = CASE WHEN rules.user_enabled = rules.sku_count AND rules.min_period = rules.max_period
             AND rules.min_quantity = rules.max_quantity THEN rules.min_quantity END
WHERE p.status != 90;
