CREATE TABLE sc_supplier_call_evidence (
    call_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '实际外呼唯一标识',
    authorization_scope VARCHAR(128) NOT NULL COMMENT '订单原文授权域',
    order_id BIGINT NOT NULL COMMENT '平台订单ID',
    attempt_ref VARCHAR(64) NOT NULL COMMENT '路由尝试归属',
    operation_ref VARCHAR(64) NOT NULL COMMENT '履约操作归属',
    supplier_id BIGINT NULL COMMENT '供应商ID',
    connector_version_id BIGINT NULL COMMENT '冻结连接器版本ID',
    action VARCHAR(64) NOT NULL COMMENT '实际调用动作',
    trace_id VARCHAR(128) NULL COMMENT '调用链编号',
    started_at DATETIME(3) NOT NULL COMMENT '调用准备时间（北京时间）',
    finished_at DATETIME(3) NULL COMMENT '调用结束时间（北京时间）',
    elapsed_ms BIGINT NULL COMMENT '实际调用耗时毫秒',
    http_status SMALLINT UNSIGNED NULL COMMENT '实际收到的HTTP状态码',
    result_code VARCHAR(64) NULL COMMENT '调用结果分类；空表示尚未记录终态',
    PRIMARY KEY (call_id),
    KEY idx_supplier_call_order (order_id, attempt_ref, started_at, call_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='逐次供应商履约外呼审计';

CREATE TABLE sc_supplier_call_payload (
    call_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '实际外呼唯一标识',
    direction VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '载荷方向',
    payload_status VARCHAR(32) NOT NULL COMMENT '载荷可用状态',
    media_type VARCHAR(128) NULL COMMENT '载荷媒体类型',
    charset_name VARCHAR(64) NULL COMMENT '载荷字符集',
    original_size_bytes BIGINT UNSIGNED NULL COMMENT '原始载荷字节数',
    key_version VARCHAR(64) NULL COMMENT '信封密钥版本',
    ciphertext LONGBLOB NULL COMMENT '认证加密后的载荷',
    expires_at DATETIME(3) NULL COMMENT '载荷到期时间（北京时间）',
    PRIMARY KEY (call_id, direction),
    KEY idx_supplier_call_payload_expiry (expires_at, call_id, direction)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin COMMENT='供应商外呼加密载荷';
