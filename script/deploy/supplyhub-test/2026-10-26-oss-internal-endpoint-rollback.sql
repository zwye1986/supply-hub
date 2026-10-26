-- 仅回退本次36号测试配置；先执行本脚本并重启infra，再考虑回退旧制品。
-- 设计：docs/superpowers/specs/2026-10-26-aliyun-oss-native-upload-design.md#4-测试环境切换与回退
-- 执行前核对备份，affected_rows必须为1；不输出完整config/凭证。
START TRANSACTION;
UPDATE infra_file_config
SET config = JSON_SET(config,
        '$.endpoint', 'oss-cn-shanghai.aliyuncs.com',
        '$.region', CAST('null' AS JSON))
WHERE id = 36 AND deleted = 0 AND master = 1 AND storage = 20
  AND JSON_UNQUOTE(JSON_EXTRACT(config, '$.bucket')) = 'aifuli-mall-test'
  AND JSON_UNQUOTE(JSON_EXTRACT(config, '$.domain')) = 'https://aifuli-mall-test.oss-cn-shanghai.aliyuncs.com'
  AND JSON_UNQUOTE(JSON_EXTRACT(config, '$.endpoint')) = 'oss-cn-shanghai-internal.aliyuncs.com'
  AND JSON_UNQUOTE(JSON_EXTRACT(config, '$.region')) = 'cn-shanghai';
SELECT ROW_COUNT() AS affected_rows_must_be_1;
COMMIT;
