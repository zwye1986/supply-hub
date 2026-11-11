-- 071：华昇人工原单取卡命令前向扩展；旧066不改，旧行发送事实保持NULL。
-- 设计：docs/superpowers/specs/2026-10-29-huasheng-manual-order-resolution-design.md#143-前向迁移审计及验收
ALTER TABLE sc_fulfillment_case_action
    DROP CHECK ck_sc_case_action_type,
    DROP CHECK ck_sc_case_action_verify_ref,
    ADD COLUMN request_reason VARCHAR(512) NULL COMMENT '运营提交命令的处理原因原文，旧命令未留存时为NULL' AFTER actor_id,
    ADD COLUMN take_started_flag TINYINT NULL COMMENT '取卡已开始标记：1已认领原单取卡；Timer重投不得再次外呼，旧行NULL' AFTER query_started_flag,
    MODIFY COLUMN command_type VARCHAR(32) NOT NULL COMMENT '命令类型：VERIFY_ORIGIN核实原单，CONFIRM_FAILURE确认失败关单，RETRY_TAKE原单取卡',
    MODIFY COLUMN verify_action_no VARCHAR(32) NULL COMMENT '失败确认或原单取卡引用的核实命令编号，仅CONFIRM_FAILURE与RETRY_TAKE使用',
    MODIFY COLUMN evidence_schema_version INT NULL COMMENT '受保护命令结果证据的显式schema版本',
    MODIFY COLUMN evidence_key_version VARCHAR(64) NULL COMMENT '受保护命令结果证据的密钥版本',
    MODIFY COLUMN evidence_ciphertext LONGBLOB NULL COMMENT '受保护命令结果证据密文，按命令类型区分AAD并绑定actionNo、caseNo、operationNo、连接器与供给版本、generation',
    MODIFY COLUMN fresh_until DATETIME(3) NULL COMMENT '核实结果可用于失败确认或原单取卡的截止时间，Asia/Shanghai',
    MODIFY COLUMN lease_until DATETIME(3) NULL COMMENT '命令执行租约截止时间；到期无完整结果则终结为UNKNOWN，Asia/Shanghai',
    MODIFY COLUMN created_at DATETIME(3) NOT NULL COMMENT '命令受理时间，Asia/Shanghai',
    MODIFY COLUMN updated_at DATETIME(3) NOT NULL COMMENT '命令最后更新时间，Asia/Shanghai',
    ADD CONSTRAINT ck_sc_case_action_type CHECK (command_type IN ('VERIFY_ORIGIN', 'CONFIRM_FAILURE', 'RETRY_TAKE')),
    ADD CONSTRAINT ck_sc_case_action_verify_ref CHECK (
        (command_type = 'VERIFY_ORIGIN' AND verify_action_no IS NULL)
        OR (command_type IN ('CONFIRM_FAILURE', 'RETRY_TAKE') AND verify_action_no IS NOT NULL
            AND verify_action_no <> '' AND verify_action_no <> action_no)),
    ADD CONSTRAINT ck_sc_case_action_take_marker CHECK (
        (take_started_flag IS NULL OR take_started_flag IN (0, 1))
        AND (command_type = 'RETRY_TAKE' OR take_started_flag IS NULL)
        AND (command_type <> 'RETRY_TAKE' OR query_started_flag IS NULL)),
    ADD KEY idx_sc_case_action_take_budget (b_order_id, command_type, take_started_flag, created_at);
