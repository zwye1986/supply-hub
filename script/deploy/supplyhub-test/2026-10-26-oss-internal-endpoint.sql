-- 仅在infra所属数据库执行；先发布原生OSS客户端，再切换此配置。
-- 设计：docs/superpowers/specs/2026-10-26-aliyun-oss-native-upload-design.md#4-测试环境切换与回退
-- 优先通过管理端文件配置update接口执行相同变更，可立即清缓存。
-- 使用SQL时：执行前安全备份36号完整配置（含凭证，不得进入Git/日志），确认内网PUT可达；
-- 执行后affected_rows必须为1，随后重启infra使缓存及客户端生效。
-- 不输出完整config，不改变存储类型、配置ID、AK/SK、bucket或公网domain。
START TRANSACTION;
UPDATE infra_file_config
SET config = JSON_SET(config,
        '$.endpoint', 'oss-cn-shanghai-internal.aliyuncs.com',
        '$.region', 'cn-shanghai')
WHERE id = 36 AND deleted = 0 AND master = 1 AND storage = 20
  AND JSON_UNQUOTE(JSON_EXTRACT(config, '$.bucket')) = 'aifuli-mall-test'
  AND JSON_UNQUOTE(JSON_EXTRACT(config, '$.domain')) = 'https://aifuli-mall-test.oss-cn-shanghai.aliyuncs.com'
  AND JSON_UNQUOTE(JSON_EXTRACT(config, '$.endpoint')) = 'oss-cn-shanghai.aliyuncs.com'
  AND (JSON_EXTRACT(config, '$.region') IS NULL OR JSON_TYPE(JSON_EXTRACT(config, '$.region')) = 'NULL');
SELECT ROW_COUNT() AS affected_rows_must_be_1;
COMMIT;
