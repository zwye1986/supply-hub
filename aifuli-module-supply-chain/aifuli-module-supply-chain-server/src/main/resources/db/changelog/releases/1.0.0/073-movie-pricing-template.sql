-- 电影定价模板、版本及区域规则，设计见 docs/superpowers/specs/2026-11-10-movie-pricing-template-design.md#72-三表字段与唯一性。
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
    schema_version INT NOT NULL COMMENT '定价配置结构版本号',
    published_by BIGINT NULL COMMENT '发布人用户ID，草稿为空',
    published_at DATETIME(3) NULL COMMENT '发布时间，Asia/Shanghai，草稿为空',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间，Asia/Shanghai',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sc_movie_pricing_version_no (template_id, version_no),
    CONSTRAINT ck_sc_movie_pricing_version_status CHECK ((status = 'DRAFT' AND published_by IS NULL AND published_at IS NULL) OR (status = 'PUBLISHED' AND published_by IS NOT NULL AND published_at IS NOT NULL)),
    CONSTRAINT ck_sc_movie_pricing_version_numbers CHECK (version_no >= 1 AND schema_version >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='电影定价模板版本';

CREATE TABLE sc_movie_pricing_rule (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '电影定价规则主键',
    template_version_id BIGINT NOT NULL COMMENT '模板版本主键，逻辑引用sc_movie_pricing_template_version.id',
    region_type VARCHAR(16) NOT NULL COMMENT '区域类型：NATIONAL全国，CITY城市',
    city_code VARCHAR(64) NULL COMMENT '城市编码，全国规则为空',
    region_key VARCHAR(64) GENERATED ALWAYS AS (COALESCE(city_code, '')) STORED COMMENT '区域唯一键，全国为空字符串，城市为编码',
    pricing_config_json JSON NOT NULL COMMENT '完整五组定价配置JSON',
    created_at DATETIME(3) NOT NULL COMMENT '创建时间，Asia/Shanghai',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sc_movie_pricing_rule_region (template_version_id, region_key),
    CONSTRAINT ck_sc_movie_pricing_rule_region CHECK ((region_type = 'NATIONAL' AND city_code IS NULL) OR (region_type = 'CITY' AND city_code IS NOT NULL AND city_code <> ''))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='电影定价区域规则';
