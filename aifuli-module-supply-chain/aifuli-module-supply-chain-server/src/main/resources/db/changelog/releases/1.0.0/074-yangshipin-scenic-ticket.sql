-- 央视频景区票务目录、逐票交易和可恢复外部操作。
-- 设计见 docs/superpowers/specs/2026-11-25-yangshipin-scenic-ticket-detailed-design.md#2-目录按场次票档落库按授权项目读取
-- 本变更集只前向新增表及生成列，不放宽 CARD 数量约束，也不改变旧场景永久键。

CREATE TABLE sc_scenic_site (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '景区内部主键',
    scenic_code VARCHAR(64) NOT NULL COMMENT '景区稳定编码，对应央视频project_id',
    name VARCHAR(256) NOT NULL COMMENT '景区名称',
    image VARCHAR(1024) NOT NULL COMMENT '景区主图地址',
    city_id VARCHAR(64) NOT NULL COMMENT '城市编码',
    city_name VARCHAR(128) NOT NULL COMMENT '城市名称',
    city_address VARCHAR(512) NOT NULL COMMENT '景区地址',
    project_desc TEXT NOT NULL COMMENT '景区介绍',
    ticket_notice JSON NOT NULL COMMENT '购票须知数组',
    price_min VARCHAR(64) NOT NULL COMMENT '最低展示价格文案，不参与交易计价',
    price_info VARCHAR(512) NOT NULL COMMENT '价格说明文案，不参与交易计价',
    start_time DATETIME(3) NOT NULL COMMENT '销售开始时间，Asia/Shanghai',
    end_time DATETIME(3) NOT NULL COMMENT '销售结束时间，Asia/Shanghai',
    status SMALLINT NOT NULL COMMENT '目录状态：10已发布，20已停用',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间，Asia/Shanghai',
    updated_at DATETIME(3) NOT NULL COMMENT '更新时间，Asia/Shanghai',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sc_scenic_site_code (scenic_code),
    CONSTRAINT ck_sc_scenic_site_status CHECK (status IN (10, 20)),
    CONSTRAINT ck_sc_scenic_site_window CHECK (start_time < end_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='央视频景区目录';

CREATE TABLE sc_scenic_product (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '景区门票内部主键',
    site_id BIGINT NOT NULL COMMENT '景区内部主键，逻辑引用sc_scenic_site.id',
    repertoire_code VARCHAR(64) NOT NULL COMMENT '门票稳定编码，对应央视频repertoire_id',
    platform_spu_id BIGINT NOT NULL COMMENT '平台SPU内部主键，逻辑引用sc_platform_spu.id',
    name VARCHAR(256) NOT NULL COMMENT '门票名称',
    image VARCHAR(1024) NOT NULL COMMENT '门票主图地址',
    repertoire_desc TEXT NOT NULL COMMENT '门票介绍',
    repertoire_notice TEXT NOT NULL COMMENT '门票使用须知',
    use_mode INT NOT NULL COMMENT '使用方式：0期票，1日历票',
    ticket_mode INT NOT NULL COMMENT '票种：1电子票，2身份证票，3纸质票',
    start_time DATETIME(3) NOT NULL COMMENT '可售开始时间，Asia/Shanghai',
    end_time DATETIME(3) NOT NULL COMMENT '可售结束时间，Asia/Shanghai',
    status SMALLINT NOT NULL COMMENT '目录状态：10已发布，20已停用',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间，Asia/Shanghai',
    updated_at DATETIME(3) NOT NULL COMMENT '更新时间，Asia/Shanghai',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sc_scenic_product_code (site_id, repertoire_code),
    KEY idx_sc_scenic_product_spu (platform_spu_id),
    CONSTRAINT ck_sc_scenic_product_status CHECK (status IN (10, 20)),
    CONSTRAINT ck_sc_scenic_product_use_mode CHECK (use_mode IN (0, 1)),
    CONSTRAINT ck_sc_scenic_product_ticket_mode CHECK (ticket_mode IN (1, 2, 3)),
    CONSTRAINT ck_sc_scenic_product_window CHECK (start_time < end_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='景区门票与稳定SPU身份';

CREATE TABLE sc_scenic_session_price (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '场次票档内部主键',
    product_id BIGINT NOT NULL COMMENT '景区门票内部主键，逻辑引用sc_scenic_product.id',
    session_code VARCHAR(64) NOT NULL COMMENT '日期场次稳定编码，对应央视频session_id',
    price_code VARCHAR(64) NOT NULL COMMENT '票档稳定编码，对应央视频price_id',
    platform_sku_id BIGINT NOT NULL COMMENT '平台SKU内部主键，逻辑引用sc_platform_sku.id',
    business_date DATE NOT NULL COMMENT '业务日期',
    session_name VARCHAR(256) NOT NULL COMMENT '场次名称',
    drama_remark VARCHAR(1024) NOT NULL COMMENT '场次备注',
    start_time DATETIME(3) NOT NULL COMMENT '场次开始时间，Asia/Shanghai',
    end_time DATETIME(3) NOT NULL COMMENT '场次结束时间，Asia/Shanghai',
    price_name VARCHAR(256) NOT NULL COMMENT '票档名称',
    unit_price_cents BIGINT NOT NULL COMMENT '当前有效票档单价，单位分',
    total INT NOT NULL COMMENT '票档总票数，不表示实时剩余库存',
    status SMALLINT NOT NULL COMMENT '目录状态：10已发布，20已停用',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间，Asia/Shanghai',
    updated_at DATETIME(3) NOT NULL COMMENT '更新时间，Asia/Shanghai',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sc_scenic_session_price_code (product_id, session_code, price_code),
    KEY idx_sc_scenic_session_price_sku (platform_sku_id, status),
    KEY idx_sc_scenic_session_price_date (product_id, business_date, start_time),
    CONSTRAINT ck_sc_scenic_session_price_status CHECK (status IN (10, 20)),
    CONSTRAINT ck_sc_scenic_session_price_amount CHECK (unit_price_cents >= 0 AND total >= 0),
    CONSTRAINT ck_sc_scenic_session_price_window CHECK (start_time < end_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='景区最小可售场次票档';

CREATE TABLE sc_scenic_order (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '景区订单详情内部主键',
    order_id BIGINT NOT NULL COMMENT '供应链总订单主键，逻辑引用sc_supply_chain_order.id',
    scenic_code VARCHAR(64) NOT NULL COMMENT '锁票时景区编码快照',
    repertoire_code VARCHAR(64) NOT NULL COMMENT '锁票时门票编码快照',
    session_code VARCHAR(64) NOT NULL COMMENT '锁票时场次编码快照',
    price_code VARCHAR(64) NOT NULL COMMENT '锁票时票档编码快照',
    platform_spu_id BIGINT NOT NULL COMMENT '锁票时平台SPU内部主键快照',
    platform_sku_id BIGINT NOT NULL COMMENT '锁票时平台SKU内部主键快照',
    ticket_mode INT NOT NULL COMMENT '锁票时票种快照：1电子票，2身份证票，3纸质票',
    unit_price_cents BIGINT NOT NULL COMMENT '锁票时票档单价快照，单位分',
    total_amount_cents BIGINT NOT NULL COMMENT '锁票时游客票款快照，单位分',
    quantity INT NOT NULL COMMENT '锁票张数',
    request_fingerprint BINARY(32) NOT NULL COMMENT '景区锁票带密钥请求摘要',
    status SMALLINT NOT NULL COMMENT '场景状态：0锁票中，10已锁票，20释放中，30出票中，40已出票，50已取消，60失败，90人工处理',
    supplier_lock_reference VARCHAR(256) NULL COMMENT '供应商确认的原始锁定凭据',
    lock_expires_at DATETIME(3) NULL COMMENT '供应商权威锁票到期时间，Asia/Shanghai',
    paid_notified_at DATETIME(3) NULL COMMENT '首次收到支付成功通知时间，Asia/Shanghai',
    late_paid_notified_at DATETIME(3) NULL COMMENT '已取消后收到迟到支付通知时间，Asia/Shanghai',
    electronic_code_ciphertext LONGBLOB NULL COMMENT '订单级取票码信封密文',
    electronic_code_key_version VARCHAR(64) NULL COMMENT '订单级取票码加密密钥版本',
    failure_reason_code VARCHAR(64) NULL COMMENT '明确拒绝、结果未知或人工处置原因码',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '场景状态乐观锁版本号',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间，Asia/Shanghai',
    updated_at DATETIME(3) NOT NULL COMMENT '更新时间，Asia/Shanghai',
    completed_at DATETIME(3) NULL COMMENT '进入业务终态时间，Asia/Shanghai',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sc_scenic_order_order (order_id),
    KEY idx_sc_scenic_order_status (status, updated_at),
    CONSTRAINT ck_sc_scenic_order_status CHECK (status IN (0, 10, 20, 30, 40, 50, 60, 90)),
    CONSTRAINT ck_sc_scenic_order_ticket_mode CHECK (ticket_mode IN (1, 2, 3)),
    CONSTRAINT ck_sc_scenic_order_amount CHECK (unit_price_cents >= 0 AND total_amount_cents = unit_price_cents * quantity AND quantity > 0),
    CONSTRAINT ck_sc_scenic_order_issued_code CHECK (status <> 40 OR (electronic_code_ciphertext IS NOT NULL AND electronic_code_key_version IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='景区票务一对一订单详情';

CREATE TABLE sc_scenic_ticket (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '景区逐票内部主键',
    order_id BIGINT NOT NULL COMMENT '供应链总订单主键，逻辑引用sc_supply_chain_order.id',
    scenic_order_id BIGINT NOT NULL COMMENT '景区订单详情内部主键，逻辑引用sc_scenic_order.id',
    ticket_mode INT NOT NULL COMMENT '锁票时票种快照：1电子票，2身份证票，3纸质票',
    ticket_seq INT NOT NULL COMMENT '订单内逐票序号，从1开始，与锁票游客输入顺序一致',
    visitor_ciphertext LONGBLOB NOT NULL COMMENT '本张票游客实名资料信封密文',
    visitor_key_version VARCHAR(64) NOT NULL COMMENT '游客实名资料加密密钥版本',
    supplier_ticket_id VARCHAR(256) NULL COMMENT '供应商出票后稳定逐票ID',
    code_image_ciphertext LONGBLOB NULL COMMENT '逐票二维码内容或受控引用信封密文',
    code_image_key_version VARCHAR(64) NULL COMMENT '逐票二维码加密密钥版本',
    status SMALLINT NOT NULL COMMENT '逐票状态：0待出票，10未使用，20已核销，30已退票',
    observed_at DATETIME(3) NULL COMMENT '最近权威使用事实时间，Asia/Shanghai',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '逐票乐观锁版本号',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间，Asia/Shanghai',
    updated_at DATETIME(3) NOT NULL COMMENT '更新时间，Asia/Shanghai',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sc_scenic_ticket_sequence (order_id, ticket_seq),
    UNIQUE KEY uk_sc_scenic_ticket_supplier_id (scenic_order_id, supplier_ticket_id),
    KEY idx_sc_scenic_ticket_order (scenic_order_id, ticket_seq),
    CONSTRAINT ck_sc_scenic_ticket_sequence CHECK (ticket_seq > 0),
    CONSTRAINT ck_sc_scenic_ticket_status CHECK (status IN (0, 10, 20, 30)),
    CONSTRAINT ck_sc_scenic_ticket_issued_fields CHECK (status = 0 OR (supplier_ticket_id IS NOT NULL AND (ticket_mode <> 1 OR (code_image_ciphertext IS NOT NULL AND code_image_key_version IS NOT NULL))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='景区逐张实名及出票票券';

CREATE TABLE sc_scenic_operation (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '景区外部操作内部主键',
    order_id BIGINT NOT NULL COMMENT '供应链总订单主键，逻辑引用sc_supply_chain_order.id',
    scenic_order_id BIGINT NOT NULL COMMENT '景区订单详情内部主键，逻辑引用sc_scenic_order.id',
    action VARCHAR(16) NOT NULL COMMENT '业务动作：LOCK锁票，RELEASE释放，ISSUE出票',
    request_no VARCHAR(32) NOT NULL COMMENT '该业务动作永久稳定请求号，恢复不换号',
    external_reference VARCHAR(256) NULL COMMENT '上游返回的关联号',
    status SMALLINT NOT NULL COMMENT '操作状态：0待执行，10执行中，20结果未知，30成功，40明确失败，90人工处理',
    attempt_count INT NOT NULL DEFAULT 0 COMMENT '实际发起调用次数',
    rejection_code VARCHAR(64) NULL COMMENT '供应商或中台明确拒绝原因码',
    unknown_reason_code VARCHAR(64) NULL COMMENT '结果未知原因码，不记录敏感报文',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '操作乐观锁版本号',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间，Asia/Shanghai',
    updated_at DATETIME(3) NOT NULL COMMENT '更新时间，Asia/Shanghai',
    completed_at DATETIME(3) NULL COMMENT '进入终态时间，Asia/Shanghai',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sc_scenic_operation_action (order_id, action),
    UNIQUE KEY uk_sc_scenic_operation_request (request_no),
    KEY idx_sc_scenic_operation_recovery (status, updated_at),
    CONSTRAINT ck_sc_scenic_operation_action CHECK (action IN ('LOCK', 'RELEASE', 'ISSUE')),
    CONSTRAINT ck_sc_scenic_operation_status CHECK (status IN (0, 10, 20, 30, 40, 90)),
    CONSTRAINT ck_sc_scenic_operation_attempt CHECK (attempt_count >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='景区锁票释放出票可恢复操作';

ALTER TABLE sc_supply_chain_order DROP KEY uk_sc_order_legacy_key;
ALTER TABLE sc_supply_chain_order
    ADD COLUMN scenic_project_key VARCHAR(160) GENERATED ALWAYS AS (
        CASE WHEN order_type = 'SCENIC_TICKET' AND project_id IS NOT NULL THEN CONCAT(project_id, ':', buyer_order_no) END
    ) STORED COMMENT '景区订单永久项目键=项目:央视频订单号；其余订单为空',
    DROP KEY uk_sc_order_project_key,
    MODIFY COLUMN standard_project_key VARCHAR(160) GENERATED ALWAYS AS (
        CASE WHEN order_type = 'CARD' AND project_id IS NOT NULL THEN CONCAT(project_id, ':', buyer_order_no) END
    ) STORED COMMENT '项目CARD订单永久项目键=项目:采购商订单号；其余订单为空',
    MODIFY COLUMN legacy_buyer_key VARCHAR(160) GENERATED ALWAYS AS (
        CASE WHEN order_type IN ('CARD', 'SCENIC_TICKET') AND project_id IS NOT NULL THEN NULL ELSE CONCAT(buyer_id, ':', buyer_order_no) END
    ) STORED COMMENT '历史共享订单保留键=采购商:采购商订单号；项目CARD及景区订单为空',
    ADD UNIQUE KEY uk_sc_order_scenic_project_key (scenic_project_key),
    ADD UNIQUE KEY uk_sc_order_legacy_key (legacy_buyer_key),
    ADD UNIQUE KEY uk_sc_order_project_key (standard_project_key),
    DROP CHECK ck_sc_order_type,
    DROP CHECK ck_sc_order_card_fields,
    MODIFY COLUMN order_type VARCHAR(16) NOT NULL COMMENT '订单类型：CARD标准商品履约，O2O渠道场景，INSTORE到店购，SCENIC_TICKET景区票务',
    MODIFY COLUMN detail_type VARCHAR(32) NOT NULL COMMENT '场景详情类型：FULFILLMENT、O2O_CHANNEL、INSTORE_CHANNEL或SCENIC_TICKET',
    ADD CONSTRAINT ck_sc_order_type CHECK (order_type IN ('CARD', 'O2O', 'INSTORE', 'SCENIC_TICKET')),
    ADD CONSTRAINT ck_sc_order_card_fields CHECK (
        (order_type = 'CARD' AND buyer_order_no IS NOT NULL AND acceptance_receipt_id IS NOT NULL AND platform_sku_id IS NOT NULL AND quantity = 1)
        OR (order_type = 'O2O' AND buyer_order_no IS NULL AND acceptance_receipt_id IS NULL)
        OR (order_type = 'INSTORE' AND buyer_order_no IS NOT NULL AND acceptance_receipt_id IS NULL AND platform_sku_id IS NULL AND sku_code_snapshot IS NULL AND sku_name_snapshot IS NULL AND quantity IS NULL AND buyer_settlement_amount > 0 AND display_supplier_id IS NOT NULL)
        OR (order_type = 'SCENIC_TICKET' AND buyer_order_no IS NOT NULL AND project_id IS NOT NULL AND acceptance_receipt_id IS NULL AND platform_sku_id IS NOT NULL AND buyer_user_id IS NULL AND quantity > 0 AND sales_unit_price_cents >= 0 AND product_subtotal_cents = sales_unit_price_cents * quantity AND user_payable_amount_cents = product_subtotal_cents)
    );

ALTER TABLE sc_sensitive_access_audit
    DROP CHECK ck_sc_sensitive_access_resource,
    ADD CONSTRAINT ck_sc_sensitive_access_resource CHECK (resource_type IN ('FULFILLMENT_REQUEST', 'FULFILLMENT_ASSET', 'SCENIC_ORDER', 'SCENIC_TICKET'));

-- 仅扩展能力元数据，不自动为项目开通景区交易；正式启用仍需Q6/Q9认证与环境确认。
ALTER TABLE sc_project_capability
    DROP CHECK ck_sc_project_capability_code,
    MODIFY COLUMN capability_code VARCHAR(32) NOT NULL COMMENT '项目能力：STANDARD_PRODUCT标准品、O2O到家、INSTORE到店购、MOVIE电影浏览、SCENIC_TICKET景区票务',
    ADD CONSTRAINT ck_sc_project_capability_code CHECK (capability_code IN ('STANDARD_PRODUCT', 'O2O', 'INSTORE', 'MOVIE', 'SCENIC_TICKET'));
ALTER TABLE sc_project_capability_audit
    DROP CHECK ck_sc_project_capability_audit_code,
    MODIFY COLUMN capability_code VARCHAR(32) NOT NULL COMMENT '项目能力：STANDARD_PRODUCT标准品、O2O到家、INSTORE到店购、MOVIE电影浏览、SCENIC_TICKET景区票务',
    ADD CONSTRAINT ck_sc_project_capability_audit_code CHECK (capability_code IN ('STANDARD_PRODUCT', 'O2O', 'INSTORE', 'MOVIE', 'SCENIC_TICKET'));
