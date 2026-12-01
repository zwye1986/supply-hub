-- 仅修改表默认排序规则，既有授权域、调用编号等字符列仍按原规则比较。
ALTER TABLE sc_supplier_call_evidence
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci,
    MODIFY started_at DATETIME(3) NOT NULL COMMENT '调用准备时间，Asia/Shanghai',
    MODIFY finished_at DATETIME(3) NULL COMMENT '调用结束时间，Asia/Shanghai';

ALTER TABLE sc_supplier_call_payload
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci,
    MODIFY expires_at DATETIME(3) NULL COMMENT '载荷到期时间，Asia/Shanghai';
