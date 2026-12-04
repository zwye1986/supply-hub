-- 禅道 #241：NULL 开关表示存量规则待确认，与明确关闭区分。
ALTER TABLE sc_platform_spu
    ADD COLUMN order_limit_enabled TINYINT(1) NULL COMMENT 'SPU每单限购开关，NULL表示历史规则待确认',
    ADD COLUMN order_limit_quantity BIGINT NULL COMMENT 'SPU每单限购数量',
    ADD COLUMN user_limit_enabled TINYINT(1) NULL COMMENT 'SPU每人限购开关，NULL表示历史规则待确认',
    ADD COLUMN user_limit_period VARCHAR(16) NULL COMMENT 'SPU每人限购周期',
    ADD COLUMN user_limit_quantity BIGINT NULL COMMENT 'SPU每人每周期限购数量';
