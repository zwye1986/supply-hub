-- 合并独立分支时，旧068注释可能晚于dev的071执行；以dev人工原单取卡合同前向收敛。
-- 只改注释，不改变类型/可空性，不偏移存量时间，不重写历史changeSet或其校验和。
-- 设计：docs/superpowers/specs/2026-10-31-dev-merge-compatibility-design.md#3-迁移身份与前向对齐
ALTER TABLE sc_fulfillment_case_action
    MODIFY COLUMN fresh_until DATETIME(3) NULL COMMENT '核实结果可用于失败确认或原单取卡的截止时间，Asia/Shanghai';
