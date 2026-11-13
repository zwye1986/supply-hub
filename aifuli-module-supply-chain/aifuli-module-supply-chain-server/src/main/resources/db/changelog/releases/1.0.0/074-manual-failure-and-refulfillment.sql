-- 074：线下人工失败及新供应商单号重新采购的审计协议；旧命令与历史证据不回填。
-- 设计：docs/superpowers/specs/2026-11-13-manual-failure-and-refulfillment-design.md#7-审计复用现有表不依赖日志文件保留期
ALTER TABLE sc_fulfillment_case_action
    DROP CHECK ck_sc_case_action_type,
    DROP CHECK ck_sc_case_action_verify_ref,
    MODIFY COLUMN command_type VARCHAR(32) NOT NULL COMMENT '命令类型：VERIFY_ORIGIN核实原单，CONFIRM_FAILURE证据式失败关单，RETRY_TAKE原单取卡，OFFLINE_CONFIRM_FAILURE线下确认失败，REFULFILL_SAME_SUPPLIER原供应商重采，REFULFILL_REROUTE重路由采购',
    ADD COLUMN target_b_order_id BIGINT NULL COMMENT '本次重新采购创建的目标尝试主键；人工失败为空',
    ADD COLUMN target_operation_no VARCHAR(32) NULL COMMENT '目标履约操作号；人工失败为空',
    ADD COLUMN target_routing_round_id BIGINT NULL COMMENT '重路由产生的轮次主键；固定供应商为空',
    ADD COLUMN resolution_source VARCHAR(16) NULL COMMENT '处置结论来源：新人工命令为OFFLINE；旧命令不回填',
    ADD COLUMN resolution_snapshot_schema_version INT NULL COMMENT '本地处置快照schema版本，首版为1',
    ADD COLUMN resolution_snapshot_json JSON NULL COMMENT '脱敏的身份、前后状态及资金快照，金额为整数分',
    ADD COLUMN completed_at DATETIME(3) NULL COMMENT '人工命令本地完成时间，Asia/Shanghai',
    ADD CONSTRAINT ck_sc_case_action_type CHECK (command_type IN (
        'VERIFY_ORIGIN', 'CONFIRM_FAILURE', 'RETRY_TAKE',
        'OFFLINE_CONFIRM_FAILURE', 'REFULFILL_SAME_SUPPLIER', 'REFULFILL_REROUTE')),
    ADD CONSTRAINT ck_sc_case_action_verify_ref CHECK (
        (command_type IN ('VERIFY_ORIGIN', 'OFFLINE_CONFIRM_FAILURE', 'REFULFILL_SAME_SUPPLIER', 'REFULFILL_REROUTE')
            AND verify_action_no IS NULL)
        OR (command_type IN ('CONFIRM_FAILURE', 'RETRY_TAKE') AND verify_action_no IS NOT NULL
            AND verify_action_no <> '' AND verify_action_no <> action_no)),
    ADD CONSTRAINT ck_sc_case_action_offline_marker CHECK (
        command_type NOT IN ('OFFLINE_CONFIRM_FAILURE', 'REFULFILL_SAME_SUPPLIER', 'REFULFILL_REROUTE')
        OR (query_started_flag IS NULL AND take_started_flag IS NULL));

-- 人工终结是平台处置结论，不伪装供应商返回失败；供应商原始观察仍保存在原尝试。
ALTER TABLE sc_b_order
    MODIFY COLUMN terminal_reason_code VARCHAR(64) NULL COMMENT '订单终结的稳定原因码，供应商事实或MANUAL_CONFIRMED_FAILURE人工处置结论；未终结或历史单为NULL',
    MODIFY COLUMN terminal_reason_note VARCHAR(256) NULL COMMENT '订单终结的脱敏说明，不含凭据、私钥或原始报文';

-- 新结案动作独立于旧在线证据式确认；保留操作人、活动标记与结案时间的原约束。
ALTER TABLE sc_fulfillment_exception_case
    DROP CHECK ck_sc_fulfillment_exception_action,
    MODIFY COLUMN resolution_action VARCHAR(32) NULL COMMENT '处置动作：CONFIRM_SUCCESS确认成功，CONFIRM_FAILURE证据式确认失败，KEEP_PENDING保持待定，RECOVER_ASSET补录资产，OFFLINE_CONFIRM_FAILURE线下确认失败，REFULFILL_SAME_SUPPLIER原供应商重采，REFULFILL_REROUTE重路由采购',
    ADD CONSTRAINT ck_sc_fulfillment_exception_action CHECK (
        (resolution_action IS NULL AND status IN (0, 10))
        OR (resolution_action = 'KEEP_PENDING' AND status IN (0, 10) AND operator_id IS NOT NULL)
        OR (resolution_action IN ('CONFIRM_SUCCESS', 'CONFIRM_FAILURE', 'RECOVER_ASSET',
            'OFFLINE_CONFIRM_FAILURE', 'REFULFILL_SAME_SUPPLIER', 'REFULFILL_REROUTE') AND status IN (20, 30)));
