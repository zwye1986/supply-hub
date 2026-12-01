-- 采购项目类型按保存顺序维护，历史类型通过独立变更集原样回填。
-- 设计见 docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md §7.1.1。
CREATE TABLE sc_buyer_project_type (
    project_id BIGINT NOT NULL COMMENT '采购项目内部主键，逻辑引用sc_buyer_project.id',
    project_type VARCHAR(32) NOT NULL COMMENT '项目类型编码',
    `position` INT UNSIGNED NOT NULL COMMENT '项目类型保存顺序，从0开始',
    PRIMARY KEY (project_id, project_type),
    KEY idx_sc_buyer_project_type_filter (project_type, project_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='采购项目类型关联';
