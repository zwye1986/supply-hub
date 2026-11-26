-- 电影定价模板、表达式规则及项目商品实时基础公式，设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#22-五表完整-ddl。
-- 所有引用均为逻辑引用，不建立物理外键；时间使用 Asia/Shanghai。

CREATE TABLE sc_movie_pricing_template (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '电影定价模板主键',
    template_code VARCHAR(64) COLLATE utf8mb4_bin NOT NULL COMMENT '模板业务编码',
    template_name VARCHAR(255) NOT NULL COMMENT '模板名称',
    scope_type VARCHAR(16) NOT NULL COMMENT '作用域：BUYER采购商，PROJECT项目',
    buyer_id BIGINT NOT NULL COMMENT '采购商主键，逻辑引用采购商',
    project_id BIGINT NULL COMMENT '项目主键，采购商模板为空',
    owner_id BIGINT GENERATED ALWAYS AS (CASE WHEN scope_type = 'BUYER' THEN buyer_id ELSE project_id END) STORED COMMENT '作用域归属主键，采购商或项目主键',
    platform_spu_id BIGINT NOT NULL COMMENT '平台SPU主键，逻辑引用sc_platform_spu.id',
    current_version_id BIGINT NULL COMMENT '当前已发布版本主键，空表示尚未发布',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间，Asia/Shanghai',
    updated_at DATETIME(3) NOT NULL COMMENT '最后修改时间，Asia/Shanghai',
    created_by BIGINT NULL COMMENT '创建人用户ID',
    updated_by BIGINT NULL COMMENT '最后修改人用户ID',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sc_movie_pricing_template_code (template_code),
    UNIQUE KEY uk_sc_movie_pricing_template_scope (scope_type, owner_id, platform_spu_id),
    CONSTRAINT ck_sc_movie_pricing_template_scope CHECK ((scope_type = 'BUYER' AND project_id IS NULL) OR (scope_type = 'PROJECT' AND project_id IS NOT NULL)),
    CONSTRAINT ck_sc_movie_pricing_template_version CHECK (version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='电影定价模板身份';

CREATE TABLE sc_movie_pricing_template_version (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '电影定价模板版本主键',
    template_id BIGINT NOT NULL COMMENT '模板主键，逻辑引用sc_movie_pricing_template.id',
    version_no INT NOT NULL COMMENT '模板内版本号，从1递增',
    status VARCHAR(16) NOT NULL COMMENT '版本状态：DRAFT草稿，PUBLISHED已发布',
    schema_version INT NOT NULL COMMENT '定价配置结构版本号，当前固定为1',
    published_by BIGINT NULL COMMENT '发布人用户ID，草稿为空',
    published_at DATETIME(3) NULL COMMENT '发布时间，Asia/Shanghai，草稿为空',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间，Asia/Shanghai',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sc_movie_pricing_version_no (template_id, version_no),
    CONSTRAINT ck_sc_movie_pricing_version_status CHECK ((status = 'DRAFT' AND published_by IS NULL AND published_at IS NULL) OR (status = 'PUBLISHED' AND published_by IS NOT NULL AND published_at IS NOT NULL)),
    CONSTRAINT ck_sc_movie_pricing_version_numbers CHECK (version_no >= 1 AND schema_version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='电影定价模板版本';

CREATE TABLE sc_movie_pricing_expression_rule (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '电影定价表达式规则主键',
    template_version_id BIGINT NOT NULL COMMENT '模板版本主键，逻辑引用sc_movie_pricing_template_version.id',
    rule_code VARCHAR(64) COLLATE utf8mb4_bin NOT NULL COMMENT '规则业务编码，模板版本内唯一',
    rule_name VARCHAR(128) NOT NULL COMMENT '规则展示名称',
    priority INT NOT NULL COMMENT '规则匹配优先级，正整数，数值越小越先匹配，模板版本内唯一',
    rule_mode VARCHAR(16) NOT NULL COMMENT '规则录入方式：PRESET预设参数表单，EXPRESSION手写表达式',
    preset_code VARCHAR(64) COLLATE utf8mb4_bin NULL COMMENT '预设规则编码，PRESET模式必填，EXPRESSION模式为空',
    preset_version INT NULL COMMENT '预设规则定义版本号，PRESET模式必填且大于等于1，EXPRESSION模式为空',
    params_json JSON NULL COMMENT '预设参数快照JSON，PRESET模式必填，EXPRESSION模式为空',
    condition_expression TEXT NOT NULL COMMENT 'QLExpress条件表达式，返回Boolean，仅允许场次与订单级白名单变量',
    distribution_price_expression TEXT NOT NULL COMMENT 'QLExpress单票分销价表达式，返回数值，单位人民币元',
    sales_price_expression TEXT NOT NULL COMMENT 'QLExpress单票销售价表达式，返回数值，单位人民币元',
    ancillary_config_json JSON NOT NULL COMMENT '规则附属配置JSON，包含结构版本、服务费、利润隐藏阈值与税务快照',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间，Asia/Shanghai',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sc_movie_expr_rule_code (template_version_id, rule_code),
    UNIQUE KEY uk_sc_movie_expr_rule_priority (template_version_id, priority),
    CONSTRAINT ck_sc_movie_expr_rule_priority CHECK (priority >= 1),
    CONSTRAINT ck_sc_movie_expr_rule_mode CHECK (
        (rule_mode = 'PRESET' AND preset_code IS NOT NULL AND preset_code <> '' AND preset_version IS NOT NULL AND preset_version >= 1 AND params_json IS NOT NULL)
        OR (rule_mode = 'EXPRESSION' AND preset_code IS NULL AND preset_version IS NULL AND params_json IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='电影定价表达式规则';

CREATE TABLE sc_movie_project_pricing (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '项目电影商品基础定价主键',
    listing_id BIGINT NOT NULL COMMENT '项目商品主键，逻辑引用sc_project_listing.id，快慢票listing各自唯一',
    buyer_id BIGINT NOT NULL COMMENT '采购商主键，冗余归属校验，逻辑引用sc_buyer.id',
    project_id BIGINT NOT NULL COMMENT '采购项目主键，冗余归属校验，逻辑引用sc_buyer_project.id',
    platform_spu_id BIGINT NOT NULL COMMENT '平台电影SPU主键，逻辑引用sc_platform_spu.id',
    platform_sku_id BIGINT NOT NULL COMMENT '平台电影SKU主键，逻辑引用sc_platform_sku.id',
    current_version_id BIGINT NULL COMMENT '当前生效基础公式版本主键，逻辑引用sc_movie_project_pricing_version.id，空表示未配置',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间，Asia/Shanghai',
    updated_at DATETIME(3) NOT NULL COMMENT '最后修改时间，Asia/Shanghai',
    created_by BIGINT NULL COMMENT '创建人用户ID',
    updated_by BIGINT NULL COMMENT '最后修改人用户ID',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sc_movie_project_pricing_listing (listing_id),
    KEY idx_sc_movie_project_pricing_project_sku (project_id, platform_sku_id),
    CONSTRAINT ck_sc_movie_project_pricing_version CHECK (version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='项目电影商品基础公式身份';

CREATE TABLE sc_movie_project_pricing_version (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '项目电影商品基础公式版本主键',
    project_pricing_id BIGINT NOT NULL COMMENT '基础定价身份主键，逻辑引用sc_movie_project_pricing.id',
    version_no INT NOT NULL COMMENT '公式版本号，从1递增',
    schema_version INT NOT NULL COMMENT '基础公式配置结构版本号，当前固定为1',
    pricing_config_json JSON NOT NULL COMMENT '完整五组基础定价配置JSON（含分销公式、销售公式、服务费、利润隐藏与税务快照）',
    published_by BIGINT NOT NULL COMMENT '发布人用户ID',
    published_at DATETIME(3) NOT NULL COMMENT '发布时间，Asia/Shanghai',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间，Asia/Shanghai',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sc_movie_project_pricing_version_no (project_pricing_id, version_no),
    CONSTRAINT ck_sc_movie_project_pricing_version_numbers CHECK (version_no >= 1 AND schema_version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='项目电影商品基础公式不可变版本';
