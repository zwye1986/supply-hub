-- 电影浏览项目能力：只扩展元数据允许值，不自动授予已有项目。
-- 设计见 docs/superpowers/specs/2026-11-06-movie-toc-query-design.md §5.1。
ALTER TABLE sc_project_capability
    DROP CHECK ck_sc_project_capability_code,
    MODIFY COLUMN capability_code VARCHAR(32) NOT NULL COMMENT '项目能力：STANDARD_PRODUCT标准品、O2O到家、INSTORE到店购、MOVIE电影浏览',
    ADD CONSTRAINT ck_sc_project_capability_code CHECK (capability_code IN ('STANDARD_PRODUCT', 'O2O', 'INSTORE', 'MOVIE'));

ALTER TABLE sc_project_capability_audit
    DROP CHECK ck_sc_project_capability_audit_code,
    MODIFY COLUMN capability_code VARCHAR(32) NOT NULL COMMENT '项目能力：STANDARD_PRODUCT标准品、O2O到家、INSTORE到店购、MOVIE电影浏览',
    ADD CONSTRAINT ck_sc_project_capability_audit_code CHECK (capability_code IN ('STANDARD_PRODUCT', 'O2O', 'INSTORE', 'MOVIE'));
