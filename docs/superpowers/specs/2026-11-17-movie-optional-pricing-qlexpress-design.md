# 电影可选定价模板、项目实时公式与 QLExpress 重构设计

> **日期**：2026-11-17（2026-11-24 按 `T01` 补齐定稿，同步 2026-11-23 已拍板口径；2026-11-24 边界修订：确立「标准定价/卡券零侵入」红线；2026-11-26 范围修订：移除景区门票扩展规划，内核仅面向电影及后续点餐）
> **2026-11-25 阶段二对齐已落地（`T02` / `T03`）**：阶段一设计已确认并提交（commit `c4ac2a2f`）；阶段二已按本文口径完成 `073` DDL、`MoviePricingExpressionRuleDO`、`PricingVariableSpec` 18 项宽因子元数据、`PricingVisualRule`/`PricingVisualRuleCompiler` 与 `PricingRuleEngine` v3 对齐及自动化验证（Surefire 160/160 + 独立空 MySQL 8.0.46 库 12/12 + 3/3 全部通过，见 [阶段二验收记录](../../集成测试.md#movie-pricing-stage2-t02-t03-verify)）。`T04`–`T13`、`H01`、事实 RPC、管理端接口及前端页面继续按各自任务排期推进。
> **此前记录**：2026-11-24 完成 T01 文档复验，5 个阻塞问题与 3 处字段、样例问题均已修正；同日收口 `T04` 为 `tradecore.catalog.pricing.rule` 独立动态金额计算器，严禁修改 `GenericPricingCalculator.java`，并新增双向 ArchUnit 门禁。[八项复验记录](../../集成测试.md#movie-pricing-t01-review)列有静态结果与后续运行验证；文本包含增量见 [包含匹配验收](../../集成测试.md#movie-pricing-text-contains-verify)。
> **关联文档**：
> - 业务实现方案：[电影定价规则表达式实现.md](../../business/电影定价规则表达式实现.md)
> - 重构任务清单：[2026-11-23-movie-pricing-template-refactor.md](../plans/2026-11-23-movie-pricing-template-refactor.md)
> - 早期参考：[2026-11-10-movie-pricing-template-design.md](./2026-11-10-movie-pricing-template-design.md)（其中强制上级模板、全国规则必填、行内改价隐式发模板已被本文取代）
> - 电影只读查询：[2026-11-06-movie-toc-query-design.md](./2026-11-06-movie-toc-query-design.md)
> - 通用批量定价：[2026-09-15-generic-batch-pricing-design.md](./2026-09-15-generic-batch-pricing-design.md)
> - 电影订单设计：[2026-09-17-movie-order-storage-design.md](./2026-09-17-movie-order-storage-design.md)
> - 联调验收文档：[集成测试.md](../../集成测试.md)（“电影可选模板与 QLExpress 重构方案验收”章节）

---

## 1. 设计目标、已拍板核心口径与架构边界

### 1.1 核心定位与能力边界

电影快票与电影慢票继续作为两个独立平台服务 SPU（`sc_platform_spu.product_type = 'MOVIE'`）及其各自独立真实 SKU 存在，动态场次与物理座位不物化为静态 SKU，也不走 CARD 标品定价/报价链。电影定价采用“**项目商品独立基础公式 + 可选多优先级 QLExpress 规则模板 + 实时分区算价**”模型：

| 维度 | 当前设计定位 |
| --- | --- |
| 选品准入 | **无模板即可选品**；不依赖采购商上级模板，不存在行内改价隐式发模板；项目按快/慢票 `listing` 独立维护实时基础公式 |
| 规则形态 | 模板为可选能力；支持按 `priority` 排序的多条 `QLExpress 4` 规则（`VISUAL` 可视化条件组 + `EXPRESSION` 手写表达式），允许空规则集、全国 `true` 规则非必填 |
| 场次起价 | 保留 `standardSalePriceYuan` 原义，补传 `platformSkuCode` 并实时按唯一规则逐区算价与利润隐藏，输出脱敏项目最低可售单票起价 `projectSalePriceYuan` |
| 内核复用 | 规则计算内核与动态场景金额计算器均收口于 `tradecore.catalog.pricing.rule` 纯域，预留点餐（`DINING`）扩展口（不含景区门票）；**严禁修改标准定价 `GenericPricingCalculator` 及卡券标品主流程**；物理表本期只建电影专用表 |

### 1.2 四条已拍板核心业务口径

以下 4 条口径已由业务与架构确认，全部任务（`T02`–`T13`、`H01`）严格遵照执行：

1. **单个排期 / 场次及单笔订单只允许命中唯一 1 条规则（不做价格区间门槛）**：
   - `conditionExpression` **仅允许使用 §3.3 注册的 16 个场次/订单级因子**，**严禁出现 `marketPrice` 和 `supplyPrice`**（保存草稿与发布时由 AST 校验器直接拒绝）。
   - `marketPrice` 和 `supplyPrice` 仅允许在 `distributionPriceExpression` 和 `salesPriceExpression` 中使用。
   - 同一场次（浏览）或同一笔订单（含跨价格区选座）绝不会出现 A 区命中规则 1、B 区命中规则 2 的分裂定价。
2. **跨价格区购票按整单总张数统一命中唯一 1 条规则**：
   - 允许同一笔订单跨价格区选座（如 0 区普通座 2 张 + 1 区 VIP 座 1 张），`quantity` 传整单总张数 `3`，整单按 `quantity = 3` 统一匹配出唯一 1 条规则（或统一走项目基础公式）。
   - 各价格区分别代入各自的 `(marketPrice, supplyPrice)` 套用这同一条规则计算单票分销价、单票销售价并逐区校验利润隐藏；各区单价先 `HALF_UP` 舍入到分再乘该区张数，求和得到整单分销小计与销售小计；整单服务费对整单销售小计按该唯一规则只算一次，税务快照唯一。
3. **LX 场次价与分区价映射口径**：
   - LX 座位图（`/openapi/getPlanSeat`）只有座位 `area`（分区 ID），无单座价格；真实市场价与供应成本来自排期接口（`/openapi/getPlanList` / `getPlanInfo`）同步到电影 MongoDB `cinema_schedule` 的快照。
   - 有 `schedule_area`（落 Mongo `areas` 数组）时，按 `seat.area == area` 匹配对应分区的 `original_price`（市场价）和含税 `price`（供应成本）；`schedule_area` 为空时，取场次顶层 `netPrice`（原 `original_price`）和含税 `minSettlementPrice`（原 `price`），分区标识规范化为 `"DEFAULT"`。
   - 当 `schedule_area` 非空但选座指定的 `area` 在其中找不到时，明确按数据异常 / 不可售（`SCHEDULE_AREA_NOT_FOUND`）处理，**绝不回退场次顶层价猜价**。
   - 本期真实价格事实仅取影乐星（LX）快票。管理端继续按快、慢票各自的商品选品、配置和模拟试算；慢票暂无真实可售供给。JC、JY 即使在售也不参与本期项目起价和选座验价。LX 多账号时每个候选独立配对市场价与成本。
4. **开发期直接落地当前唯一模型**：
   - 系统尚在开发阶段，直接以五表结构、可选表达式模板与项目基础公式作为唯一现行实现，不编写历史规则迁移脚本、不做双跑兼容；开发期遗留的 `PUT .../national` 接口、选品隐式发模板逻辑与旧区域规则读写在任务实施中直接删除或替换。

### 1.3 进程边界、模块边界与 ArchUnit 约束

- **双进程隔离**：`aifuli-module-supply-chain-server` 独立维护商品目录、项目基础公式、电影模板与规则计算；`aifuli-module-movie-server` 独立维护城市/影院/影片/排期与供应商原始价格事实。两进程严禁跨库访问，仅通过 `aifuli-module-movie-api` 的显式注册 Feign 通信（供应链 `RpcConfiguration` 显式注册 `MovieBrowseApi` 与新增的 `MoviePricingFactApi`）。
- **标准定价零侵入与双向纯域隔离**：
  - 规则内核包 `com.aifuli.module.supplychain.tradecore.catalog.pricing.rule` 同时承载 `T03` QLExpress 规则执行器与 `T04` 动态场景纯金额后处理器（`DynamicPricingAmountCalculator` 及包内独立值对象），受 `SupplyChainModuleArchitectureTest.pricingRuleKernelIsPure` 约束，仅允许依赖 `java.lang..`、`java.math..`、`java.util..`、`com.alibaba.qlexpress4..` 与自身包（天然禁止反向依赖标准定价 `GenericPricingCalculator`、`org.springframework..`、`org.apache.ibatis..`、`com.baomidou..`、`..dal..`、`..integration..`、`..interfaceapi..`、`com.aifuli.module.movie..`、`feign..`、`jakarta.servlet..`）。
  - 新增门禁 `SupplyChainModuleArchitectureTest.standardPricingDoesNotDependOnRuleKernel`：标准定价包 `..tradecore.catalog.pricing`（卡券/标品，不含 `pricing.rule` 子包）严禁依赖 `..tradecore.catalog.pricing.rule..` 或 `com.alibaba.qlexpress4..`。
  - **零侵入红线**：本次重构**严禁修改 `GenericPricingCalculator.java`、`GenericBatchPricingService.java`、`StandardPricingQuoteService.java`** 等标准定价代码；`T08` 触及全品类选品入口时仅允许调整既有的电影隔离分支（`isMovieSku`），严禁修改卡券/标品选品、定价与锁序逻辑。
- **管理端权限门禁**：`MoviePricingAdminController` 及所有管理端 HTTP 映射保持方法级 `@PreAuthorize`，继续复用已有功能权限 `supply-chain:movie-pricing:query` 与 `supply-chain:movie-pricing:update`（对应 `SupplyChainAdminPermissions.MOVIE_PRICING_QUERY_EXPRESSION` / `MOVIE_PRICING_UPDATE_EXPRESSION`），不新增表级数据权限，不跨库写 `system_*`。

---

## 2. 持久化数据模型（`073-movie-pricing-template.sql`）

所有表位于供应链独立数据源 `supplyChainDataSource`，统一使用 `sc_*` 前缀、逻辑引用无物理外键、`DATETIME(3)` 存储 `Asia/Shanghai` 时间、业务编码列使用 `COLLATE utf8mb4_bin`。开发期直接将 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/resources/db/changelog/releases/1.0.0/073-movie-pricing-template.sql` 维护为最新五张电影定价表，并在 `db.changelog-1.0.0.yaml` 中保留 `id: 073-movie-pricing-template` 登记（不另建补丁迁移文件）。

### 2.1 五表职责概览

| 表名 | 职责与核心约束 |
| --- | --- |
| `sc_movie_pricing_template` | 模板身份（`template_code` 前缀 `MPT_`）、`scope_type`（`BUYER`/`PROJECT`）、`buyer_id`、`project_id`、生成列 `owner_id`、`platform_spu_id`、`current_version_id`、乐观锁 `version`。唯一键 `uk_sc_movie_pricing_template_scope(scope_type, owner_id, platform_spu_id)`。 |
| `sc_movie_pricing_template_version` | 模板不可变版本（`version_no`、`status`=`DRAFT`/`PUBLISHED`、`published_by`、`published_at`）。**`schema_version` 固定写入 `1`**；应用层拒绝读取 `schema_version != 1` 的损坏记录（抛出 `MOVIE_PRICING_VERSION_INVALID`）。 |
| `sc_movie_pricing_expression_rule` | 模板版本内的表达式规则列表（`rule_code`、`priority`、`rule_mode`=`VISUAL`/`EXPRESSION`、可视化结构版本及配置 JSON、条件/分销/销售三条表达式及附属配置 JSON）。同版本内 `rule_code` 与 `priority` 分别唯一。 |
| `sc_movie_project_pricing` | 项目电影商品基础公式身份，按 `listing_id` 唯一绑定（快慢票 `listing` 各自独立），记录 `current_version_id` 与乐观锁 `version`。 |
| `sc_movie_project_pricing_version` | 项目电影商品基础公式不可变版本，按 `project_pricing_id + version_no` 唯一，保存完整五组基础定价配置 `pricing_config_json`（`schema_version = 1`）。 |

### 2.2 五表完整 DDL

```sql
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
    rule_mode VARCHAR(16) COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '规则录入方式：VISUAL可视化条件组，EXPRESSION手写表达式',
    visual_schema_version INT NULL COMMENT '可视化配置结构版本号，VISUAL模式为1，EXPRESSION模式为空',
    visual_config_json JSON NULL COMMENT '可视化条件组与两项单票公式配置JSON，VISUAL模式为对象，EXPRESSION模式为空',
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
        (rule_mode = 'VISUAL' AND visual_schema_version IS NOT NULL AND visual_schema_version = 1
         AND visual_config_json IS NOT NULL AND JSON_TYPE(visual_config_json) = 'OBJECT')
        OR (rule_mode = 'EXPRESSION' AND visual_schema_version IS NULL AND visual_config_json IS NULL)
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
```

### 2.3 JSON 列协议与持久化边界

1. **`ancillary_config_json`（固定结构版本 `ancillarySchemaVersion = 1`）**：
   ```json
   {
     "ancillarySchemaVersion": 1,
     "serviceFeeRule": {"percentage": 1, "operator": "ADD", "operand": 0, "hideCopy": true, "copy": null},
     "hideRule": {"distributionThresholdPercent": 0, "salesThresholdPercent": null},
     "taxMetadata": {"taxIncluded": false, "taxRateCode": "NON_TAXABLE", "taxRateLabel": "不征税"}
   }
   ```
   - 序列化/反序列化使用严格独立 `ObjectMapper`（禁用未知字段、禁止重复键、禁止枚举数字与标量隐式强转；反序列化树比对必须启用 `DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS`）。
2. **`visual_config_json`** 与 `visual_schema_version` 成对存储。v1 根对象字段、互斥模式与编译规则见 §3.4。DDL 拒绝 SQL NULL 组合错误、JSON null、数组及非 v1；应用负责树结构、类型、精度、无损数值上界和预算。原始配置和三式同属一个版本，开发期原地修订 073。已执行旧 073 的库不会因文件修改而自动新增字段；T02 用独立空库从头执行 Liquibase 复验，旧版通过记录不能作为新结构证据。

3. **`pricing_config_json`（`sc_movie_project_pricing_version`，`schema_version = 1`）**：保存完整五组动态基础定价配置 JSON（字段结构与 §8 管理端 JSON 契约同构，由 `tradecore.catalog.pricing.rule` 动态定价组件独立校验与求值，不修改 `GenericPricingCalculator`）。电影基础公式约束：`distributionRule` 与 `salesRule` 仅允许 `mode = DIRECT_MARKET_PRICE` 或 `mode = CUSTOM` 且 `base = MARKET_PRICE`（禁止 `SUGGESTED_SALE_PRICE` 与 `SUPPLY_PRICE`，成本加价规则统一通过模板表达）。
   - **MySQL `JSON` 数值无损持久化边界**：MySQL 8 解析 JSON 文本中的非整数十进制数值时使用 IEEE 754 `double`（`Json_double`）存储，超过 `double` 约 15 位有效数字精度上限的值（如 `140737488355328.01`）会在落库时发生舍入漂移。因此所有写入 `visual_config_json`、`ancillary_config_json`、`pricing_config_json` 的十进制配置项均须在纯域与应用层施加显式无损上界（详见 §3.4、§5.1），确保有效数字远低于 `double` 15 位无损往返上限；集成测试须启用 `USE_BIG_DECIMAL_FOR_FLOATS` 并断言读回反序列化重编所得三式与落库三式逐字一致。
4. **严格不污染标品表**：基础公式不写入 `sc_project_listing.current_version_id`、`sc_project_listing_version`、`sc_project_sku_pricing`，也不落盘任何场次计算结果或临时报价。
5. **多场景持久化策略**：代码内核通用化、物理表本期仅建电影专用表，不为尚未定版的点餐强行合表。

---

## 3. 规则引擎三域内核、两级白名单与 QLExpress 4 执行规格

### 3.1 `request / input / output` 三域上下文与多场景扩展点

公共规则计算内核位于 `com.aifuli.module.supplychain.tradecore.catalog.pricing.rule`，同时承接 `T03` QLExpress 规则求值与 `T04` Java 统一动态金额后处理（`DynamicPricingAmountCalculator` 及独立值对象），整体不依赖 `GenericPricingCalculator`、Spring、MyBatis、DAL 或 RPC，服务单一规则用途 `PRICING`：

```mermaid
flowchart LR
    REQ["1. request 域<br/>PricingRequest（绝不进QL）"] --> LOADER["场景 FactLoader<br/>真实查询 / 试算校验"]
    SCHEMA["PricingSceneSchema<br/>代码注册两级白名单"] -.校验.-> LOADER
    SCHEMA -.AST白名单.-> ENGINE["QLExpress 4 纯执行器<br/>只读取 input 标量"]
    LOADER --> INPUT["2. input 域<br/>PricingFactInput（只读冻结）"]
    INPUT --> ENGINE
    ENGINE --> CALC["Java 统一金额后处理<br/>舍入 / 跨区汇总 / 服务费 / 利润隐藏 / 税务"]
    CALC --> OUTPUT["3. output 域<br/>PricingArtifact + 按需 PricingExplanation"]
```

核心接口与多场景扩展契约：

| 抽象类型 | 职责与核心字段 |
| --- | --- |
| `PricingScene` | 封闭枚举：`MOVIE`（本期落地）、`DINING`（预留点餐） |
| `PricingExecutionMode` | `LIVE_BROWSE`（线上高频列表）、`LIVE_ORDER`（选座复算/下单验价）、`ADMIN_PREVIEW`（管理端试算） |
| `ExplainMode` | `NONE` / `SUMMARY` / `TRACE`（详见 §3.2） |
| `PricingVariableScope` | `CONDITION_AND_PRICE`（条件与价格均可使用）、`PRICE_ONLY`（仅价格表达式可使用，条件表达式严禁引用） |
| `PricingVariableSpec` | 编码、中文名、精确类型、作用域、可空性、单位、数值范围与精度、可用运算符、控件类型（`control`）、远程查找类型（`lookupType`）及枚举字典，详见 §3.3、§7.1 |
| `PricingSceneSchema` | 按 `PricingScene` 代码级静态注册的不可变变量白名单，提供 `conditionVariableNames()`、`priceVariableNames()`、`validateConditionFacts(Map)`、`validatePriceFacts(Map)` |
| `FactLoader<P>` | 场景事实装载接口：`PricingFactInput loadAndValidate(PricingRequest<P> request, PricingSceneSchema schema)`；电影场景提供 `MovieRealFactLoader`（仅接收服务端权威 RPC 事实）与 `MoviePreviewFactLoader`（校验管理端模拟输入并完成分→元一次转换） |
| `PricingRequest<P>` | `request` 域：`scene`、`executionMode`、`explainMode`、`TrustedSubjectContext`（`buyerId / projectId / listingId / listingCode / platformSpuId / platformSkuCode`，其中项目与 listing 字段仅在项目作用域必填）、可选 `overrideTemplateVersionId`（仅 `ADMIN_PREVIEW` 允许非空）、场景定位或模拟载荷 `payload`；**严禁传入 QLExpress** |
| `PricingFactInput` | `input` 域：只读 `scene`、`conditionFacts`（仅 `CONDITION_AND_PRICE` 标量）、不可变 `zones`（每区 `area`、`seatCount`、`marketPrice`、`supplyPrice` 及不进表达式的内部供给标识 `offerKey`）；提供 `conditionContextWithRuleParams(ruleParams)` 与 `priceContextWithRuleParams(zone, ruleParams)`，严禁 `ruleParams` 覆盖任何事实键 |
| `PricingOutput` | `output` 域：由 Java 独占构造，拆分为 `PricingArtifact artifact` 与 `@Nullable PricingExplanation explanation`，表达式无法访问或修改 |

电影规则仅使用固化字面量。已有纯域参数 API 保持可调用，电影写入与装载均使用空参数 Map；禁止任何外部参数注入。对外部构造的分区仍按场景复检金额与可空性，再投影价格上下文。

### 3.2 产物与分级解释分离（`ExplainMode`）

| `ExplainMode` | 适用入口 | `PricingArtifact`（交易与展示产物） | `PricingExplanation`（诊断过程明细） |
| --- | --- | --- | --- |
| `NONE` | 线上场次列表批算（`T11`） | 产出各区单价、可售状态、最低可售起价、来源与版本引用（公开接口再做脱敏投影） | **恒为 `null`**；执行循环内**严禁分配** `RuleTraceEntry` 或 `inputSnapshot` 对象 |
| `SUMMARY` | 选座复算与下单前验价（`H01`） | 完整成交级产物（可信项目与场次 `orderContext`、服务 SPU/SKU、各区单价与小计、整单小计、唯一整单服务费、销售侧合计、可售状态、来源/版本/命中规则、税务与服务费快照） | 仅保留成交级摘要（`inputSnapshot`、实际生效规则/公式摘要、不展开未命中跳过列表） |
| `TRACE` | 管理端试算 `/preview`（`T10`） | 完整产物 + 内部细分状态（含 `MARGIN_HIDDEN` / `DEPENDENCY_MISSING` / `UNPRICED` 与细分原因） | 完整输出：`inputSnapshot`、模板选择轨迹 `templateSelection`、按 `priority` 逐条 `ruleTraces`（`MATCHED / SKIPPED` 及固化条件文本）、各区 `zoneCalculations`（原始未舍入元值、公式来源与精确利润率判断依据）、`fallbackDetail` |

### 3.3 电影宽因子目录（`MoviePricingSceneSchema`）

目录由供应链代码静态注册，一份元数据同时用于输入校验、AST 位置白名单、可视化编译与管理端目录。18 项中，16 项适用于条件和价格，2 项仅适用于价格。新增组合无需发版，新增事实来源须按双进程契约发版。目录不接收表名、列名、SQL、函数名或客户端自定义因子。

| 因子与中文名 | 内核类型 | 输入 | 作用域 | 实际存储、转换与取值 |
| --- | --- | --- | --- | --- |
| `platformSkuCode` 电影服务 SKU 编码 | String | 必填 | CONDITION_AND_PRICE | 已鉴权的快/慢票 SKU，项目取 listing，采购商独立试算先校验归属。 |
| `quantity` 整单总张数 | Long | 必填 | CONDITION_AND_PRICE | 列表固定 1；订单/试算由各区 seatCount 求和，正整数。 |
| `marketPrice` 市场价 | BigDecimal | 必填 | PRICE_ONLY | 同一 LX 候选同一区的市场价，非负，最多两位小数。 |
| `supplyPrice` 含税供应成本 | BigDecimal | 可空 | PRICE_ONLY | 同源分区含税成本，非负，最多两位小数；零和未知的依赖处理见 §5。 |
| `cityCode` 城市编码 | String | 必填 | CONDITION_AND_PRICE | Mongo cityCode（String），来自 movie_city.city_code。 |
| `cinemaCode` 影院编码 | String | 必填 | CONDITION_AND_PRICE | Mongo cinemaCode（String），来自 movie_cinema.cinema_code。 |
| `filmCode` 影片编码 | String | 必填 | CONDITION_AND_PRICE | Mongo filmCode（String），来自 movie_film.film_code。 |
| `cityIsHot` 热门城市 | Boolean | 可空 | CONDITION_AND_PRICE | movie_city.is_hot，TINYINT(1) 可空、默认 0；MovieCityDO.isHot 为 Integer，按 0/1 映射。 |
| `regionName` 影院行政区 | String | 可空 | CONDITION_AND_PRICE | movie_cinema.region_name，VARCHAR(64) 可空；MovieCinemaDO.regionName 为 String。 |
| `filmType` 影片类型 | String | 可空 | CONDITION_AND_PRICE | movie_film.film_type，VARCHAR(64) 可空；MovieFilmDO.filmType 为 String，保留多标签原串，支持精确与受控包含匹配。 |
| `isPresell` 影片预售 | Boolean | 可空 | CONDITION_AND_PRICE | movie_film.is_presell，TINYINT(1) 可空、默认 0；MovieFilmDO.isPresell 为 Integer，按 0/1 映射。 |
| `filmScore` 影片评分 | BigDecimal | 可空 | CONDITION_AND_PRICE | movie_film.score，DECIMAL(3,1) 可空、默认 0.0；MovieFilmDO.score 为 BigDecimal，定价事实中 null 或非正值统一为未知，仅透传精度合法的正评分，详见下方评分事实语义。 |
| `filmDuration` 影片时长 | Long | 可空 | CONDITION_AND_PRICE | movie_film.duration，INT 可空；MovieFilmDO.duration 为 Integer，非空精确扩宽到 Long。 |
| `versionType` 放映制式 | String | 可空 | CONDITION_AND_PRICE | LX show_version_type 由 LxMovieSupplyClient 读取并落 Mongo versionType，排期语言制式原串（如“国语2D”），允许缺失，不拆成 IMAX/2D 标签。 |
| `hallName` 影厅名称 | String | 可空 | CONDITION_AND_PRICE | Mongo hallName，写入端要求归一后非空，存的是原始 String；跨候选不一致或旧事实缺失可为空。 |
| `dayOfWeek` 放映星期 | Long | 可空 | CONDITION_AND_PRICE | Mongo showDate 存上海本地 ISO 日期字符串；LocalDate.getDayOfWeek().getValue() 扩宽为 Long（周一 1…周日 7）。 |
| `isWeekend` 周末场 | Boolean | 可空 | CONDITION_AND_PRICE | 由同一 dayOfWeek 派生，6、7 为 true，1…5 为 false，日期未知为 null。 |
| `showHour` 开场小时 | Long | 可空 | CONDITION_AND_PRICE | Mongo showTime 存 BSON Date（Java Date / Instant）；转 Asia/Shanghai 后取 0…23 并扩宽为 Long。 |

**事实装载。** 上表 MySQL 类型见 `sql/mysql/movie/releases/1.0.0/{001-movie-city,003-movie-film,005-movie-cinema}.sql` 及同名 DO。Mongo 写入以 `MovieScheduleConverter.create` 为准，`CinemaScheduleDocument` 只定义集合与键版本。六个主数据扩展字段未复制到排期文档，由电影服务按当前页去重编码分三次批量查询，精确核价沿用同一装配器。可选关联缺行/SQL NULL/空白文本映射为 null；数据库查询失败须传播，不能当作字段缺失。标志仅接受 0/1，其他非空值是数据错误。日期按上海自然日，周末不含调休或法定节假日逻辑；有效新排期写入时一定有开场时刻及上海日期。目录对模拟或旧的缺失衍生信息允许 null；值存在但类型、日期格式错误或 showDate 与 showTime 的上海日期冲突时，按损坏事实拒绝。

<a id="movie-pricing-score-facts"></a>

**评分事实语义（2026-11-25 修订）。** `movie_film.score` 为可空 DECIMAL(3,1)，DDL 默认 0.0；`MovieFilmDO.score` 为 BigDecimal。JC/JY 的 score 与 LX 的 grade 经 `SupplierJson.decimal` 解析，缺字段、空串或 JSON null 为 null，显式零与负数保留。现有 `MovieMasterDataService.syncFilm` 直接赋值，未将非正评分转换为未知；插入若省略该列会使用库表默认值。此处依据源码与 DDL，不据此推断线上数据比例。

定价域采纳以下统一投影契约。电影端两个内部价格事实 RPC 的主数据装配器，将原评分为 null 或 `signum() <= 0` 的情况输出为 `filmScore = null`；正评分校验 DECIMAL(3,1) 精度后原值透传。供应链 `MovieRealFactLoader` 在冻结前再次归一化，以覆盖旧版 RPC；`MoviePreviewFactLoader` 对模拟评分使用同一规则。顺序为严格解码 BigDecimal → 非正值归为未知 → 校验正值精度，错型或非数值报输入错误，不按未知处理、不舍入或截断。完整 T03 Schema 校验冻结后的评分为 null 或合法正值。影片是否预售独立取值，预售影片的有效正评分按同一规则保留。

本约定仅转换定价事实投影，主数据的原始评分与 DDL 保留原义；规则比较阈值也保持字面量，如常量 0 不转为 null。TRACE / SUMMARY 的 inputSnapshot 记录归一化后的值。可视化低分条件 `filmScore LT 7.0` 编译为 `(filmScore != null && filmScore < 7)`，原值 null、0、0.0、负数均不命中，6.9 命中，7.0 与 8.5 不命中；NE、NOT_IN 同样遵守未知不命中。手写条件按 §3.4 显式判空。

**类型边界。** 输入装载器将可选字段的缺省补为显式 null，冻结后的上下文含全部已注册键（使用允许 null 的不可变快照）。必填缺失、未知键、错型拒绝；编码保留前导零，字符串不隐式转数字，Boolean 不接收 0/1 或字符串。Long 检查整数、范围与字段的上下界；普通小数与金额分别按因子规格精确解码，评分按 DECIMAL(3,1)，金额非负且可精确到分，不能把评分当人民币或作分元转换。合法事实缺失只使相应的可视化原子条件为假。价格依赖与执行错误见 §3.5、§6.1。

<a id="movie-pricing-factor-lookup"></a>

**管理端控件与远程查找语义（方案 A，2026-11-25 修订）。** `PricingVariableSpec` 在纯域静态注册每个因子的前端控件 `control`（封闭枚举：`TEXT`、`NUMBER`、`SELECT`、`REMOTE_SELECT`）与远程查找类型 `lookupType`（封闭枚举：`CITY`、`CINEMA`、`FILM`、`MOVIE_SKU`，供后续点餐扩展）。强约束：当且仅当 `control == REMOTE_SELECT` 时 `lookupType` 非空且 `enumValues` 为空；非 `REMOTE_SELECT` 时 `lookupType` 恒为 `null`；`PRICE_ONLY` 因子仅允许 `NUMBER` 且 `lookupType = null`。电影场景中 4 个标准编码因子（`platformSkuCode -> MOVIE_SKU`、`cityCode -> CITY`、`cinemaCode -> CINEMA`、`filmCode -> FILM`）声明为 `REMOTE_SELECT`，其余 14 个因子 `lookupType = null`。无论单选或多选，规则写入与求值契约仍只接收标准业务编码字符串，不触发规则引擎层的远程查库。

### 3.4 可视化条件组与手写表达式

**写入协议 v1。** `VISUAL` 传 `visualSchemaVersion: 1` 与 `visualConfig` 对象；三条表达式必须省略或为 null。`EXPRESSION` 传三条非空字符串，两个可视化字段省略或为 null。拒绝混传、旧模式、未知字段、重复键、空串条件值、枚举数字和隐式类型转换。版本详情对 VISUAL 同时返回结构化原稿与固化三式，回显保留组、条件及选项顺序。快捷填充仅在界面生成普通配置，后端按同一协议处理。

| visualConfig 字段 | v1 约束 |
| --- | --- |
| conditionMode / groupJoin / groups | CONDITIONS 需要 1…8 组，groupJoin 为 AND 或 OR；ALWAYS_TRUE 只允许 groupJoin=AND、groups=[]，编译为常量 true。 |
| groups[].join / conditions | 每组 join 为 AND 或 OR，含 1…8 个条件，叶子只含 field、op、value。仅支持组间和组内两层，拒绝空组、任意脚本或递归子组。 |
| field / op / value | 只能选择 CONDITION_AND_PRICE。String 支持 EQ、NE、IN、NOT_IN，其中 filmType、versionType、hallName 另支持 CONTAINS、NOT_CONTAINS；Boolean 支持 EQ、NE；Long 与 BigDecimal 另支持 GT、GE、LT、LE 及前述四种等值/多选运算。标量须与目录类型一致；IN/NOT_IN 为 1…50 项同型非空 JSON 数组，拒绝重复项（数值按数值相等），其余 op 只取一个非 null 标量。 |
| distributionFormula / salesFormula | 两项分别必填。直接市场价严格为 `{"mode":"DIRECT_MARKET_PRICE"}`；自定义为 `{"mode":"FORMULA","base":"MARKET_PRICE","factor":0.85,"operator":"ADD","operand":2}`。base 为 MARKET_PRICE 或 SUPPLY_PRICE，factor 为正十进制系数（范围 `(0, 1_000_000]`，最多 4 位小数），operator 为 ADD 或 SUBTRACT，operand 为非负元金额（范围 `[0, 1_000_000_000]`，最多 2 位小数），确保在 MySQL `JSON` `double` 下无损往返。禁止无关字段。项目基础公式沿用 §2.3 的百分数协议。 |

**确定性编译（T03 纯域）。** DTO 在边界以严格 JSON 解析成有类型的值对象，纯域不依赖 Jackson、Spring、MyBatis 或电影进程。按以下顺序生成文本，保存草稿与发布时分别从同一份原稿重新编译并走 §3.5 的 AST 校验与预编译；发布固化当次校验的三式与配置在同一事务。运行时只从版本读三式，表达式中所有配置值均已成为字面量，线上不重编条件树，不绑定表单参数。TRACE 中的 ruleMode 和结构版本由编排层按命中记录关联回显，执行器不据此分支。

1. 字段、运算符、基价均从目录/封闭映射取值。String 使用双引号字面量，反斜线及双引号逐字符转义，拒绝控制字符及不成对代理项；沿用 T03 禁用字符串插值。Boolean 输出 true/false，Long 输出十进制整数，小数先检查数值上界，再按 `precision` 与 `scale` 估算纯十进制展开后的字符数——若仅数值自身或已累计表达长度超出单表达式字符预算（默认 4096）则在调用 `BigDecimal.toPlainString()` 前直接返回 `INVALID_RULE`（禁止先展开超大指数十进制数再检查长度造成大内存分配），通过后再用去无意义尾零后 `toPlainString()` 输出（零为 0）。所有运算符两侧各一个空格。
2. EQ/NE/GT/GE/LT/LE 分别成为 ==、!=、>、>=、<、<=。IN 展开同字段相等判定的 OR，NOT_IN 展开不等判定的 AND。**所有可空叶子，包括 NE、NOT_IN，统一包一层非空保护**，如 `(filmScore != null && filmScore >= 8.5)`。短路后原子为 false，其他分支仍按组逻辑匹配。仅 VISUAL 自动加保护；手写规则如需同一语义应显式写保护，运行错误不得按未命中兜底。
3. 多选、组内和组间均保持输入顺序构造平衡二叉组合：单项直接输出；多项取前 floor(n/2) 项及余项分别递归生成，组合为 `(左 && 右)` 或 `(左 || 右)`。IN/NOT_IN 展开不依赖额外函数。编译器对输出逐式检查实际配置的字符预算，再以 T03 的词法及 AST 实测深度为准（默认 4096 字符、32 层）。50 是选项上限，整棵树超预算则拒绝该规则并提示缩减；不截断、不拆成多条有不同优先级的规则。
4. 直接市场价输出 `marketPrice`；FORMULA 按基价、系数、符号、金额固定输出如 `supplyPrice * 1 - 2`，保留乘一、加零等结构，使两个公式独立提取成本依赖。手写走相同的变量位置、QLExpress 4.1.4 AST、预编译与运行预算，不接收额外变量。

#### 3) 模板版本级规则校验

- `rules` 允许为空列表 `[]`（表示空规则集，发布后全部未命中、直接走项目基础公式）。
- `ruleCode` 匹配 `^[A-Z0-9][A-Z0-9_-]{0,63}$`，版本内唯一；`priority` 为正整数 `>= 1`，版本内唯一。
- 若存在常量 `true` 兜底规则（手写 `true` 或 VISUAL 的 `ALWAYS_TRUE`）：至多允许 1 条，且其 `priority` 必须**严格大于**同版本所有其他规则（必须位于最后一条），防止后续规则不可达。
- 每条规则必须附带完整且通过校验的 `serviceFeeRule`、`hideRule`、`taxMetadata`（保存和发布均校验动态税率字典并固化 `taxRateLabel`）。写请求可省略 `taxRateLabel` 或传 `null`；保存与发布由服务端按启用字典取得标签，持久化 JSON、发布响应和成交快照均回显该版本的标签。本文示例字典中 `NON_TAXABLE` 对应“不征税”。

<a id="movie-pricing-text-contains"></a>

#### 3.4.1 文本包含匹配（2026-11-25 本轮执行范围）

- `filmType / versionType / hallName` 额外开放 `CONTAINS / NOT_CONTAINS`。目录沿用 TEXT 单行关键词控件，操作数为一个非空白 String；其他字段维持各自运算符集合。影片类型按原多标签拼接串查找，制式与厅名按原串查找。
- 受控纯函数 `containsText(source, keyword)` 使用 `String.contains`，按原文、区分大小写进行连续子串匹配，保留空格与标点；无正则、无分词、无 I/O 或共享可变状态。存在调用和字符串查找成本，执行仍计入原单表达式预算。
- 可视化叶子固定编译为 `(filmType != null && containsText(filmType, "科幻"))`，不包含固定为 `(hallName != null && !containsText(hallName, "IMAX"))`。关键词使用 §3.4 既有字面量转义。两者在 source 为 null 时均为 false；组合后的组逻辑与跨区唯一命中照旧。
- 手写函数限两个实参，第一个须为上述三个已注册因子的裸标识符，第二个须为非空白字符串字面量；禁止编码、数量、价格、cfg 参数、拼接或三元表达式作为 source，禁止动态关键词、null/数值/布尔关键词及未知函数。两个价格表达式中的函数调用也遵守同一限制。AST 先验证所有实参结构，再预编译；非法调用返回 INVALID_RULE。函数本身对 null source 返回 false，对非法类型和空白关键词作防御性拒绝。手写 `!containsText` 的否定遵循 QL 布尔语义，需要“未知不命中”时须显式判空。
- 本轮先落地 T03 的三个可空 String 因子、函数、`PricingTextOperator` 叶子编译入口及 Schema 元数据开关，与离线原型同步；其余宽因子、完整 VISUAL 条件树服务及 T02 新列继续按原任务推进。旧调用省略新增可空字段时，在 `PricingFactInput` 冻结前补 null；未知字段和原必填字段继续严格校验，保留旧输入调用的行为。
- 原型联调示例使用 `{"field":"versionType","op":"CONTAINS","value":"IMAX"}` 匹配“英语IMAX 3D”，以及 `{"field":"filmType","op":"CONTAINS","value":"科幻"}` 匹配“科幻/动作/剧情”。关键词“.*”按普通文本处理。字段范围、否定 null 语义、转义、草稿与发布编译、同一规则跨区复用须由真实 QLExpress 自动化门禁覆盖。

### 3.5 `QLExpress 4.1.4` 沙箱、AST 静态校验、纯函数与缓存

- **锁定依赖**：仅在 `aifuli-module-supply-chain-server/pom.xml` 引入 `com.alibaba:qlexpress4:4.1.4`。
- **执行器配置**：启用高精度十进制模式 `precise(true)`、默认隔离安全策略（禁止任何反射、类加载、外部方法调用），单表达式协作超时默认 `20ms`。
- **基于解析树（AST）的静态校验**（保存草稿与发布均强制执行，绝不依赖正则黑名单）：
  - **允许节点**：布尔/整数/小数/字符串/`null` 字面量；合法标识符（严格校验位置白名单：`conditionExpression` 仅允许 `CONDITION_AND_PRICE`，价格表达式允许 `CONDITION_AND_PRICE` + `PRICE_ONLY`）；算术运算符 `+`、`-`、`*`、一元 `-`（**禁用普通 `/`、禁用 `%`、`++`、`--`、位运算、赋值 `=`/`+=` 等**）；比较 `==`、`!=`、`>`、`>=`、`<`、`<=`；逻辑 `&&`、`||`、`!`；括号分组；三元表达式 `a ? b : c`；受控函数调用 `divideMoney(left, right)` 与 `containsText(source, keyword)`（参数限制见 §3.4.1）。
  - **明确拒绝节点**：多语句/分号/语句块、变量声明、赋值、`if/for/while/switch/try/throw/return`、`import`、`new`、数组/Map/List 字面量、Lambda、属性字段访问（`a.b`）、对象方法调用（`a.m()`）、下标访问（`a[i]`）、任何非 `divideMoney` / `containsText` 函数调用、在 `conditionExpression` 中出现 `marketPrice` 或 `supplyPrice`。
  - **静态依赖提取**：解析阶段同步记录 `distributionPriceExpression` / `salesPriceExpression` 是否静态引用了 `supplyPrice`（`usesSupplyPrice` 标记），用于运行期对缺失成本安全短路为 `DEPENDENCY_MISSING`。
- **受控纯函数 `divideMoney(left, right)`**：
  - 仅接受两个数值参数（转为 `BigDecimal`），固定 `left.divide(right, 12, RoundingMode.HALF_UP)`。
  - `left == null` 或 `right == null` 或 `right.signum() == 0` 明确抛出受控执行异常（除零/空值绝不吞掉或返回 0）。
- **可配置上限默认值**（前缀 `supply-chain.movie.pricing.*`）：
  - `expression-timeout-ms`：`20`（单表达式协作超时毫秒）
  - `max-expression-length`：`4096`（单表达式最大字符数）
  - `max-ast-depth`：`32`（表达式最大语法树嵌套深度）
  - `max-rules-per-version`：`100`（单模板版本最大规则条数）
  - `compiled-cache-max-size`：`512`（已发布模板编译缓存最大版本数）
- **缓存与并发安全**：
  - 按 `(templateVersionId, enginePolicyVersion)` 建有界缓存（LRU/Caffeine），仅缓存不可变已发布版本的预编译与排序规则集；淘汰时释放关联 Runner；**绝不缓存价格结果或可售结论**。
  - 草稿试算（`DRAFT`）使用短生命周期隔离实例执行，绝不写入共享缓存。
  - 每次求值构造独立只读上下文 Map，严禁多线程共享可变上下文。

#### T03 执行与交接

供应链配置层从 `supply-chain.movie.pricing` 绑定上述五项限制，并为电影 Schema 创建一个引擎。场景注册与策略版本由代码持有；T03 扩展变量/编译策略时递增 enginePolicyVersion，已发布版本按新键重建编译缓存。草稿校验和试算调用 `compileDraft`，生效版本装载调用 `compilePublished`；两者共用同一校验和预编译路径。已发布版本淘汰时移除缓存对 Runner 的引用，在途调用继续使用自己持有的不可变快照。

编译先以同版本词法器检查解析前的长度、递归嵌套和语句分隔，再对 QLExpress 的单表达式解析树逐节点校验位置、运算、函数及实际语义深度。数值字面量使用十进制整数字面量或定点小数，字符串仅作字面量。两条单价表达式各自记录成本依赖。执行使用协作超时，并在返回前核对单调时钟耗时，覆盖短表达式的最后一段指令。

4.1.4 会将加减号前括起的单一标识符解释为 Java 强制转换，也可能将可用二进制精确表示的小数字面量编译为 `Double`，导致相邻高精度数在比较时被合并。编译器按词法位置消除已声明变量的分组歧义，分组仍计入深度。匹配单变量分组时忽略括号内部的 `NEWLINE` token；移除该组括号时，将组内换行一并替换为等宽空格，避免原本位于括号内的换行变成语句分隔符；组外换行、字符串和未授权标识符保持原样。对会触发浮点提升的常量，使用等值的整数或“整数 × 十进制位值”指令编译。轨迹保留运营原文，字符串内容不参与变换。

锁定版本的三元真分支仅接受基础表达式，嵌套三元须显式加括号；假分支允许无括号右结合链。`true ? false ? 1 : 2 : true ? 3 : 4` 在原生解析阶段即非法，不能作为深度 2 的合法边界；合法写法 `true ? (false ? 1 : 2) : true ? 3 : 4` 按“外层三元 + 分组 + 内层三元”计为深度 3。解析前递归保护与解析后的实际 AST 深度检查均保留，不能在每个冒号处简单递减深度，否则会削弱右结合链的解析保护。

内核产物包含命中规则编码、分区定位和两项未舍入元值。未命中时返回空分区结果，由 T07 决定兜底。某条单价公式静态依赖成本且该区成本为空或零时，仅该公式的原始单价为空。T04/T07 基于这些结果补齐最终交易金额、状态与版本来源。输入或规则无效与求值失败分开抛出，由电影入口按 §4.2、§6.1 转换业务错误码。

---

## 4. 选品解耦、并发事务锁序与唯一决策入口

### 4.1 3 层取价优先级与两条底线

唯一电影定价决策入口 `MoviePricingDecisionService` 统一承接管理端试算（`T10`）、场次列表（`T11`）和交易选座下单（`H01`）：

1. **按作用域校验归属与服务商品身份**：
   - `PROJECT`（含公开列表与下单）：按可信项目定位 `AVAILABLE` 的 listing，核验其所属采购商、有效分销商品（`ACTIVE`）、电影 SPU 和真实 SKU；请求携带的项目、SPU、SKU 必须与归属一致。
   - `BUYER` 仅用于管理端单独试算：校验操作者对采购商的访问权限、`buyerId` 下有效分销商品以及 `platformSkuCode` 所属的 `MOVIE` SPU 与 `platformSpuId` 一致。`projectId`、`listingCode` 均为空，此路径只读取该采购商同 SPU 的模板。未选该商品返回 `MOVIE_PRICING_PRODUCT_NOT_SELECTED`，归属不符返回 `MOVIE_PRICING_SCOPE_INVALID`。
2. **固定一次选模板快照**：
   - `PROJECT` 优先查项目同 SPU 专属模板（`scope = PROJECT`）的 `current_version_id`（仅草稿不算生效；若 `current_version_id != null` 但指向损坏/非 `PUBLISHED`/非 `schema_version=1`/归属不符，**直接抛 `MOVIE_PRICING_VERSION_INVALID` 终止，绝不伪装无模板**）；
   - 项目无已发布专属模板时，查所属采购商同 SPU 模板（`scope = BUYER`）的 `current_version_id`（同样严格校验版本完整性）。
   - `BUYER` 只解析本采购商模板。管理端显式传 `templateVersionId` 时，先校验模板归属和版本结构，再以指定草稿或已发布版本试算；仅有草稿且未指定版本时按无生效模板处理。项目显式试算同样校验对应作用域、商品与版本归属，显式指定无效版本返回版本或归属错误。
3. **场次/订单级唯一规则匹配与兜底**：
   - **选到模板**：按 `priority` 升序用 `conditionFacts`（16 个场次/订单因子） 逐条求值：
     - 首个返回 `Boolean.TRUE` 即锁定本场次/本单的**唯一 1 条规则**，整条采用其 5 组配置（分销表达式、销售表达式、服务费、利润隐藏、税务），绝不跨规则拼字段；
     - 全部正常返回 `Boolean.FALSE`（含空规则集）：
       - `PROJECT` 作用域：直接进入项目商品基础公式，记录 `fallbackReason = NO_RULE_MATCH`、保留 `selectedTemplate*` 引用，**绝不回头尝试采购商模板**；
       - `BUYER` 作用域单模板试算（无具体项目）：不兜底基础公式，固定返回 `pricingSource = NONE`、`fallbackReason = NO_RULE_MATCH`、`pricingStatus = UNPRICED`、`unavailableReason = BUYER_TEMPLATE_NO_RULE_MATCH`；
     - 条件或价格表达式执行失败即终止本次场次计算；各入口的传输结果见 §6.1。
   - **未指定版本且没有生效模板**：`PROJECT` 进入本项目商品基础公式，记录 `fallbackReason = NO_EFFECTIVE_TEMPLATE`。`BUYER` 正常返回 `code=0`，`pricingSource=NONE`、`pricingStatus=UNPRICED`、`fallbackReason=NO_EFFECTIVE_TEMPLATE`、`unavailableReason=BUYER_NO_EFFECTIVE_TEMPLATE`。两种 BUYER 未定价结果均无项目公式、命中规则和成交金额；无模板时所有 `selectedTemplate*` 为空，有模板但未命中时保留所选模板及版本。
4. **项目基础公式校验**：走基础公式时读取该 `listing` 对应的 `sc_movie_project_pricing.current_version_id`；未配置基础公式时返回 `pricingStatus = UNPRICED`、`unavailableReason = PROJECT_BASE_FORMULA_MISSING`（绝不用 0 元或默认折扣兜底）；若版本指针损坏则直接抛 `MOVIE_PRICING_VERSION_INVALID`。
5. **逐区求值与金额汇总**：将锁定的唯一规则（或基础公式）分别代入本次所有价格区的 `(marketPrice, supplyPrice)`，经 §5 金额计算器完成舍入、利润隐藏、汇总与脱敏/解释装配。单次计算全程复用同一不可变模板版本与基础公式版本快照，并发发布不串版本。

### 4.2 核心封闭枚举与错误码目录

#### 1) 领域与接口枚举

| 枚举名 | 封闭值 | 语义 |
| --- | --- | --- |
| `Scope` | `BUYER`, `PROJECT` | 模板作用域 |
| `VersionStatus` | `DRAFT`, `PUBLISHED` | 模板版本状态 |
| `RuleMode` | `VISUAL`, `EXPRESSION` | 表达式规则录入模式 |
| `PricingSource` | `PROJECT_TEMPLATE`, `BUYER_TEMPLATE`, `PROJECT_FORMULA`, `NONE` | 最终实际生效的定价来源 |
| `FallbackReason` | `NO_EFFECTIVE_TEMPLATE`, `NO_RULE_MATCH` | 项目使用基础公式或采购商独立试算未定价的原因（命中模板规则时为 `null`） |
| `MoviePricingStatus` | `READY`, `MARGIN_HIDDEN`, `DEPENDENCY_MISSING`, `UNPRICED` | 求值得到业务结果时的状态。执行失败走 §6.1 的入口错误契约。 |
| `PublicMoviePricingStatus` | `READY`, `UNAVAILABLE` | 对外公开接口脱敏定价状态（用于 `/open-api/movie/v1/*` 场次列表） |
| `MoviePricingUnavailableReason` | `EFFECTIVE_SUPPLY_PRICE_MISSING`, `EFFECTIVE_SUPPLY_PRICE_ZERO`, `SCHEDULE_AREA_NOT_FOUND`, `DISTRIBUTION_MARGIN_BELOW_THRESHOLD`, `PROJECT_BASE_FORMULA_MISSING`, `BUYER_NO_EFFECTIVE_TEMPLATE`, `BUYER_TEMPLATE_NO_RULE_MATCH`, `NO_SALEABLE_ZONE` | 内部不可售/未定价细分原因（绝不暴露到公开场次列表） |
| `ExplainMode` | `NONE`, `SUMMARY`, `TRACE` | 计算过程解释级别 |

#### 2) 供应链业务错误码（`SupplyChainErrorCodeConstants`）

> **重号清理与新号段决策（2026-11-25 拍板走方案 A）**：旧版 `1_050_001_182`～`1_050_001_186` 与项目结算方不可变（`182`）、供应商外部 SKU 冲突（`183`）、分类禁用/祖先不可用（`184`/`185`）及商品类型禁用（`186`）存在历史重号（参见 `docs/集成测试.md` §T10/T11 后续修复记录）。趁当前电影新版处于开发期且尚无外部硬编码，保留商品中心/项目管理原有的 `182`～`186` 零改动，将冲突的 4 个电影定价错误码重编号至连续未占用号段 `1_050_001_199`～`1_050_001_202`，并在 `RETRY_DIRECTIVES` 中全部显式登记为 `RetryDirective.DO_NOT_RETRY`；已废弃的 `MOVIE_PRICING_PARENT_REQUIRED`（`1_050_001_183`）不再分配新码，待 `T08` 物理删除该常量（严禁删去 `RETRY_DIRECTIVES` 中归属 `SUPPLIER_OFFER_EXTERNAL_SKU_CONFLICT` 的 `1_050_001_183` 条目）。

| 常量名 | 错误码 | 处置 | 语义与文案 |
| --- | --- | --- | --- |
| `MOVIE_PRICING_TEMPLATE_NOT_FOUND` | `1_050_001_199` | **重编号**（原 `182` 重号） | 电影定价模板不存在 |
| `MOVIE_PRICING_PARENT_REQUIRED` | `1_050_001_183` | **废弃删除** | 采购商强制前置已取消，不再使用（`T08` 删除常量，保留 `183` 供外部 SKU 冲突使用） |
| `MOVIE_PRICING_SCOPE_INVALID` | `1_050_001_200` | **重编号**（原 `184` 重号） | 电影定价模板归属或服务商品不匹配 |
| `MOVIE_PRICING_VERSION_CONFLICT` | `1_050_001_201` | **重编号**（原 `185` 重号） | 电影定价模板或基础公式已变化，请刷新后重试 |
| `MOVIE_PRICING_RULE_INVALID` | `1_050_001_202` | **重编号**（原 `186` 重号） | 电影定价规则不合法：`{}`（语法错误、条件写价格变量、未知变量、可视化条件或公式非法、优先级/编码重复、`true` 非末位、税率非法等） |
| `MOVIE_PRICING_USE_TEMPLATE` | `1_050_001_187` | 沿用（更新文案） | 电影商品请使用电影基础公式或电影定价模板，不支持标准商品定价或L2/L3调价 |
| `MOVIE_PRICING_VERSION_INVALID` | `1_050_001_188` | 沿用 | 电影模板或基础公式版本缺失、未发布、结构版本不兼容或内容损坏 |
| `MOVIE_PRICING_PRODUCT_NOT_SELECTED` | `1_050_001_189` | 沿用 | 采购商或项目尚未开通该电影服务商品 |
| `MOVIE_PRICING_TYPE_CHANGE_BLOCKED` | `1_050_001_190` | 沿用 | 商品已有供给或选品引用，不能在电影与非电影类型之间切换 |
| `MOVIE_PRICING_BASE_FORMULA_NOT_FOUND` | `1_050_001_195` | **新增** | 项目电影商品尚未配置基础公式 |
| `MOVIE_PRICING_EXECUTION_FAILED` | `1_050_001_196` | **新增** | 电影定价规则执行失败：`{}`（条件非布尔、返回类型非法、舍入前负值、除零、金额溢出、超时） |
| `MOVIE_PRICING_UNAVAILABLE` | `1_050_001_197` | **新增** | 电影商品当前定价不可用：`{}`（用于强要求可售的下单验价边界） |
| `MOVIE_PRICING_AREA_NOT_FOUND` | `1_050_001_198` | **新增** | 所选座位价格区在排期分区中不存在 |

上述重编号及新增错误码（`1_050_001_195`～`1_050_001_202`）全部在 `RETRY_DIRECTIVES` 中显式登记为 `RetryDirective.DO_NOT_RETRY`，由 `SupplyChainErrorMappingTest` 校验全目录整数码唯一性与独立重试策略契约。

### 4.3 选品解耦与同事务基础公式写入

- **采购商选品（`POST /supply-chain/buyers/{buyerCode}/products`）**：
  - 电影 SKU 允许直接关联 `BuyerProductDO`（不建标品 `BuyerSkuPricingDO` 和自动受理目录，不检查或隐式发布任何电影模板）。
  - 若请求中对电影行提交了旧 `pricing`（通用五组定价）或非 `FOLLOW_TEMPLATE` 的 `l2AdjustMode`，明确抛出 `MOVIE_PRICING_USE_TEMPLATE` 整批拒绝，防止前端旧入口静默丢弃配置。
- **项目选品（`POST /supply-chain/projects/{projectCode}/products`）**：
  - 取消 `requireBuyerTemplate` 强校验；校验采购商归属及 `BuyerProductDO` 为 `ACTIVE` 后直接新建或复活 `ProjectListingDO`（仍不写入 `sc_project_listing.current_version_id`）。
  - `ProjectProductItemReqVO` 新增可选字段 `movieBasePricing`（完整五组 `PricingConfig`）：省略时只完成选品；传入时在同一本地事务内调用 `MovieProjectBasePricingService` 落库基础公式（任一校验失败整批回滚）。
  - 若请求中对电影行提交了旧标品 `pricing` 或非 `FOLLOW_L2` 的 `l3AdjustMode`，抛出 `MOVIE_PRICING_USE_TEMPLATE`；若对非电影标品行提交 `movieBasePricing`，抛出 `MOVIE_PRICING_SCOPE_INVALID`。
- **分销/项目商品列表回显**：
  - `BuyerProductQueryService`：`moviePricing` 改为返回可选的采购商模板摘要（未发布模板时 `effectiveTemplate = null`，正常返回不报错）。
  - `ProjectListingQueryService`：`moviePricing` 改为返回 `ProjectListingMoviePricingView`（明确列出 `baseFormulaConfigured`、`baseFormulaVersionNo`、`baseFormulaConfig`、`effectiveTemplateSource`、`projectTemplate`、`effectiveTemplate`，无模板无基础公式时均正常展示）。
- **标准商品零侵入边界**：采购商/项目选品入口（`T08`）仅调整已有电影 `isMovieSku` 隔离分支及电影专属可选字段 `movieBasePricing`，严禁修改卡券/标品选品、定价与并发锁序逻辑。

### 4.4 本地事务与并发防死锁锁序规范

全部写入在 `supplyChainTransactionManager` + `Isolation.READ_COMMITTED` 本地事务内提交：

| 写入口 | 严格加锁顺序 | 并发与防死锁不变量 |
| --- | --- | --- |
| 模板草稿/发布（`T05`） | `Buyer` → 项目作用域的 `Project` → 按 SKU 主键升序逐候选验证（项目先锁有效 `ProjectListing`，再锁 `BuyerProduct`）→ `Template` | 表达式编译和税率查询在取锁前完成。项目行锁与项目停用、项目选品下架共用；选品状态取当前读，与现有下单准入的清单、分销商品锁序一致。写事务持有准入锁直至提交，发布按模板主键当前读复核身份与乐观锁。 |
| 项目基础公式独立写入（`T06`） | `Project 行锁` → `ProjectListing 行锁` → `MovieProjectPricing 行锁` | 与标品路径同向，**绝不申请 Buyer 锁或 Template 锁**；校验 `expectedVersion` 防并发覆盖 |
| 采购商混合选品（标品 + 电影） | `Buyer 行锁` →（仅非电影 SKU）`PlatformSkuPricing 根锁` | 保持原标品锁序，电影行不触碰 `PlatformSkuPricing` 锁与模板写操作 |
| 项目选品批次含电影（可混标品、可带 `movieBasePricing`） | `Buyer 行锁` → `Project 行锁` → 整批标品 `PlatformSkuPricing` 根锁 → `Listing 行锁` → 有基础公式时 `MovieProjectPricing 行锁` | 锁前只读项目以定位采购商；先锁采购商，再锁项目并重读所属采购商，复核分销商品仍有效、归属与 SKU 匹配后写入。归属已变或失效即整批回滚。移除模板存在性检查，保留采购商行锁；纯标品批次继续沿用原项目选品锁序。 |

#### T05 模板版本生命周期

- 首次保存要求 `expectedVersion` 和 `draftVersionId` 为空。已有模板的每次草稿保存及发布均须匹配身份行的 `version`，成功后递增。省略 `draftVersionId` 时按模板内最大版本号加一新建草稿；指定时全量替换同模板草稿规则，保留草稿版本号。项目与采购商的模板分别按作用域及电影 SPU 建立，项目可直接配置专属模板。
- 保存以请求为输入，发布以预读草稿为输入。校验完整版本条数、AST、唯一性、末位兜底和附属配置，并取启用字典的税率标签。发布从草稿原稿重新编译 VISUAL 三式，EXPRESSION 保留录入文本。写入取得采购商锁后校验活跃归属与有效选品；发布再按模板主键当前读复核 `expectedVersion`。草稿的每次写入都推进模板身份版本，并发修改或发布使预读结果失效并返回版本冲突。原草稿 ID、固化规则、状态、审计和指针在同一事务提交。
- 模板列表、详情、显式版本和按归属读取校验采购商、项目及电影 SPU 的存在与归属。项目或采购商停用、选品移除后仍可查询配置档案。显式版本 ID 必须属于该模板；省略时读取该作用域的当前发布指针。独立读取在同一个一致性读事务内取得版本和规则。项目商品分页回显已存的发布模板摘要，未发布时摘要为空。可出价资格由各自的实时定价入口判断。
- 草稿名称和规则的准备校验共享错误优先级。归属、选品、草稿状态和乐观锁确认后，才向调用方返回准备阶段的业务错误。名称超过 255 个 Unicode 码点且版本过期时返回 `1050001201`，版本匹配时返回 `1050001202`。附属字段的 T04 领域校验错误保留具体中文原因。未知字段和标量类型错误使用固定提示。
- 若下架先提交，写入口在取得项目锁后重新检查全部同 SPU 候选，最后一个有效选品已移除时返回 `1050001189`。若模板写入先取得准入锁，下架等待写入提交。档案查询和生效摘要沿用普通读。
- 编排层在实际事务提交后发出 `[saveDraft]`、`[publishByCode]` 业务日志，记录模板编码、版本 ID、版本号、规则数、操作人、状态及耗时。业务字段沿用现有日志消息协议，规则正文只进入配置存储及相应授权查询。参见[全系统日志规范 §3.2](2026-10-04-logging-standardization-spec.md#32-业务事件business)。
- 管理端 `/supply-chain/movie/pricing/templates` 根及其子路径的请求或响应可携带完整规则。Servlet 访问审计、非生产请求日志和网关共用路径段匹配，省略请求参数与请求、响应正文，保留操作、结果码和链路关联。系统异常审计仅记录异常类型及调用位置。支持管理端前缀和 Servlet 部署上下文，保留已有 HTTP 业务码及校验原因。

#### T06 项目基础公式版本生命周期

- `MovieProjectBasePricingService` 使用项目编码和 `listingCode` 保存及查询，内部调用方也可按项目与 listing 主键查询。服务校验项目和采购商启用、listing 归属及 `AVAILABLE` 状态、所属分销商品 `ACTIVE` 状态，并沿 SKU 校验电影 SPU。归属错配或非电影商品返回 `MOVIE_PRICING_SCOPE_INVALID`，未选品或已移除返回 `MOVIE_PRICING_PRODUCT_NOT_SELECTED`。
- 独立保存加入供应链 `READ_COMMITTED` 事务，在取得项目、listing、公式身份行锁前校验五组动态配置并读取启用税率字典的标签。锁内校验准入与 `expectedVersion`，存在身份时必须精确匹配其 `version`，首次建档时为 `null`。分销商品与平台主数据用普通读校验。任一校验失败均不写入版本。
- 保存是一次发布。首次创建以 listing 唯一绑定的公式身份，按该身份下的最大版本号追加不可变版本，从 1 开始编号。版本配置和发布审计写入后，通过乐观锁递增身份 `version` 并切换 `current_version_id`，在同一个事务提交。仅在提交后记录发布日志，使用项目、listing、版本及操作人定位变更。
- 查询返回 listing、SKU、SPU 和当前版本快照，沿用样例 A-1 的字段。无身份或无生效指针时 `configured=false`，配置、当前版本及发布信息为空。已有身份的乐观锁版本仍可用于保存。非空指针必须属于该身份，结构版本、五组配置和税务发布快照完整，损坏时报 `MOVIE_PRICING_VERSION_INVALID`。读取使用版本中的税率标签。
- T06 提供应用服务供后续取价、选品和管理端复用。管理端 HTTP 映射和权限由 T10 接入，选品事务调用由 T08 接入。

---

## 5. 金额计算、整单服务费、逐区利润隐藏与列表起价口径

### 5.1 单票来源与舍入前负值拦截

1. **两种单票原始值来源（均产出 `BigDecimal` 人民币元）**：
   - **模板规则来源**：`QLExpress 4`（`precise(true)`）分别执行 `distributionPriceExpression` 和 `salesPriceExpression`，仅接受数值结果转为 `BigDecimal`（拒绝字符串/布尔/`null`/`NaN`/`Infinity`）。
   - **项目基础公式来源**：Java 按动态五组配置 `DynamicPricingConfig`（JSON 字段结构与 §8 管理端契约同构）的 `distributionRule` / `salesRule` 实时计算：
     - `DIRECT_MARKET_PRICE`：直接返回 `marketPrice`（元）。分销、销售基础公式的 `base`、`percentage`、`operator`、`operand` 均须省略或为 `null`。构造 `DynamicFormulaRule` 时，只要有一项非空（含数值零）即返回 `INVALID_RULE`，在配置进入版本 JSON 前拒绝无效原稿。
     - `CUSTOM`（`base = MARKET_PRICE`）：`baseYuan.multiply(percentage).divide(100)` 后按 `operator` 与 `operand` 运算（`DIVIDE` 固定 12 位小数 `HALF_UP`）。`percentage`（如 `95`）只除以一次 `100`，绝不重复换算。
     - 为保证落入 `ancillary_config_json` 与 `pricing_config_json` 的配置在 MySQL `JSON` 列 `double` 存储下无损往返，`DynamicPricingConfig.FixedOperator` 对参数施加对称无损上界：`percentage` ∈ `(0, 100_000_000]`（最多 2 位小数）、`ADD/SUBTRACT` 的 `operand` ∈ `[0, 1_000_000_000]`（最多 2 位小数）、`MULTIPLY/DIVIDE` 的 `operand` ∈ `[0, 1_000_000]`（除法时严格大于 `0`，最多 4 位小数）。
2. **动态场景独立纯金额计算器与舍入前负值强制拦截（不修改 `GenericPricingCalculator`）**：
   - 在纯领域包 `tradecore.catalog.pricing.rule` 新增独立纯金额计算器 `DynamicPricingAmountCalculator` 及包内独立不可变值对象（`DynamicFormulaRule`、`DynamicServiceFeeRule`、`DynamicHideRule`、`DynamicTaxMetadata`、`DynamicPricingConfig` 等，JSON 字段与 §8 管理端契约完全同构），供电影及后续点餐复用；**标准定价 `GenericPricingCalculator.java` 保持原封不动、一行不改**（卡券标品不受影响）；`T05`/`T10` 切换旧 `MoviePricingService` / `MoviePricingAdminController` 时，同步将电影侧算价与配置校验迁移至动态金额计算器。
   - **必须先检查原始元值 `rawYuan.signum() < 0`**，若严格小于 0（例如 `-0.001` 元）直接抛出非法金额异常（映射为 `MOVIE_PRICING_EXECUTION_FAILED`），**严禁先 `HALF_UP` 舍入成 `0` 分后放行**。
   - 非负原始元值按 `rawYuan.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact()` 转为精确 `long` 人民币分（防止超 `Long.MAX_VALUE` 静默溢出）。
   - 合法算出的 `0.00` 元（`0` 分）仍必须继续走供应成本依赖校验与利润隐藏判定。

### 5.2 单区与跨价格区整单计算顺序

**T04 纯域调用约定。** 模板直接传入 T03 的 `PricingArtifact.ZonePrice`，项目基础公式先将 `PricingFactInput.Zone` 求值为同一类型，两者共享分区计算和整单汇总入口。列表调用分区计算即可获得候选区可售状态和销售单价。整单入口仅接收本次实际选择的分区，完成全部分区诊断后再归集金额。分区结果保留供给定位、两项原始单价及各自可得的小计，供后续 T07 装配摘要或试算明细。配置错误和金额执行错误沿用纯域 `PricingRuleException` 的分类。

调用金额计算器时，分区、原始价格对象、分区集合、当前生效配置和利润规则都是必需参数。参数或集合元素为空时抛出带参数说明的 `EXECUTION_FAILED`。可空的供应成本和成本型公式原始单价按下述业务状态处理。

对本次请求的每个分区 `z ∈ zones`（`seatCount >= 1`）：
1. 基础公式与模板的单区、整单入口均校验 §3.3 的价格事实。`marketPrice` 必填、非负，去掉末尾零后最多两位小数；违反任一条件即抛出 `EXECUTION_FAILED`，即使同时缺成本也按市场价错误处理。负成本或去掉末尾零后超过两位小数的成本同样为 `EXECUTION_FAILED`。市场价合法且 `supplyPrice` 为 `null` 或数值为零时按依赖缺失处理：
   - 成本型公式在依赖缺失时短路本区单价为 `null`；市场价公式仍可算出单价供内部诊断，但该区状态必为 `DEPENDENCY_MISSING`（`EFFECTIVE_SUPPLY_PRICE_MISSING` 或 `EFFECTIVE_SUPPLY_PRICE_ZERO`）。
2. 单票先舍入到分：`distUnitCents = toCents(rawDistYuan)`、`salesUnitCents = toCents(rawSalesYuan)`（如 `10.005` 元 → `1001` 分，3 张 = `3003` 分即 `30.03` 元）。
3. 本区小计：`zoneDistSubtotalCents = Math.multiplyExact(distUnitCents, seatCount)`、`zoneSalesSubtotalCents = Math.multiplyExact(salesUnitCents, seatCount)`。
4. 逐区利润隐藏判定（见 §5.3）。

整单汇总（单区及跨区下单/试算）：
- 若任一分区 `zoneStatus == DEPENDENCY_MISSING`：整单 `pricingStatus = DEPENDENCY_MISSING`，`distributionSubtotalCents / salesSubtotalCents / serviceFeeCents / salesPayableCents` 全部为 `null`。
- 否则累加各区小计（每次使用 `Math.addExact`）：
  - `distributionSubtotalCents = Σ zoneDistSubtotalCents`
  - `salesSubtotalCents = Σ zoneSalesSubtotalCents`
- 整单服务费（**只计算一次**）：
  - 使用唯一生效配置（命中规则或基础公式）的 `ServiceFeeRule`，以 `salesSubtotalCents`（元值 `BigDecimal.valueOf(salesSubtotalCents, 2)`）为基数计算服务费，先判负（`< 0` 直接失败）再按 `HALF_UP` 舍入到分 → `serviceFeeCents`。
  - `hideCopy = true` 仅隐藏服务费文案，**不影响服务费金额计算与收取**。
- 销售侧合计：`salesPayableCents = Math.addExact(salesSubtotalCents, serviceFeeCents)`。
- 整单可售状态：所有分区均为 `READY` 时整单 `READY`；无 `DEPENDENCY_MISSING` 且任一分区为 `MARGIN_HIDDEN` 时整单 `MARGIN_HIDDEN`（不可售；管理端 `/preview` 保留金额便于运营核查，交易下单拒绝成单）。

### 5.3 逐区利润隐藏、税务快照与场次列表最低可售起价

- **逐区利润隐藏口径**：
  - 有效隐藏阈值 `effectiveThreshold = maxNonNull(hideRule.distributionThresholdPercent, hideRule.salesThresholdPercent)`（均为空则不做阈值拦截，但仍需供应成本 `> 0` 方为 `READY`）。
  - 精确未舍入比较：令 `profitTimes100 = (distUnitCents - supplyCents) * 100`；当 `effectiveThreshold != null` 且 `profitTimes100.compareTo(effectiveThreshold.multiply(supplyCents)) < 0` 时，判定 `MARGIN_HIDDEN`（`DISTRIBUTION_MARGIN_BELOW_THRESHOLD`）；**刚好等于阈值时放行（`READY`）**。
  - 展示利润率 `distributionMarginPercent = profitTimes100 / supplyCents`（`scale = 4, HALF_UP`）仅作展示快照，**严禁反推隐藏状态**。服务费与税务均不参与利润判定。
- **税务快照**：直接取唯一命中规则或项目基础公式发布时固化的 `TaxMetadata`，算价时不重查 system 字典；当前税务为展示属性，不扣减或叠加税额。
- **场次列表最低可售起价（`T11`）**：
  - 先按 §7.2 校验电影商品与本期真实供给范围。对快票当前页以 `quantity=1` 批取有效 LX 供给的全部分区，复用本次项目/SPU 冻结的模板与基础公式快照，以 `ExplainMode.NONE` 批算。
  - 每个逻辑场次先按场次级条件锁定唯一规则（或基础公式），再对每个供给的每个分区独立算单票分销价、销售价和利润状态；
  - 仅从 `zoneStatus == READY` 的分区中取 `min(salesUnitPriceCents)`，精确转为两位小数人民币元作为 `projectSalePriceYuan`（**单票起价，不含整单服务费**），`pricingStatus = READY`；
  - 若所有供给所有分区均不可售（例如低价区触发 `MARGIN_HIDDEN` 且无其他可售区，或全缺成本、或未配基础公式），`projectSalePriceYuan = null`，公开 `pricingStatus = UNAVAILABLE`。 有效慢票 listing 或仅有 JC/JY 排期的快票场次同样返回 `UNAVAILABLE`、`projectSalePriceYuan=null`；保留原分页记录、总数和原义的 `standardSalePriceYuan`。

---

## 6. 异常边界、脱敏策略与下游交易接入（`H01`）

### 6.1 异常分类与禁止静默兜底原则

| 情形 | 正确处理 | 严禁行为 |
| --- | --- | --- |
| 模板指针损坏、版本非 `PUBLISHED`、`schema_version != 1` 或归属不符 | 抛 `MOVIE_PRICING_VERSION_INVALID` / `MOVIE_PRICING_SCOPE_INVALID` | 伪装为无模板走基础公式 |
| 基础公式非空指针无法读取所属有效版本、结构版本不支持或配置损坏 | 抛 `MOVIE_PRICING_VERSION_INVALID` | 伪装为未配置 |
| 条件非布尔、价格非数值或 `< 0`、运行时除零、溢出或超时 | `/preview` 由现有业务异常处理器返回 HTTP 200、`CommonResult.code=1050001196`、`data=null`；`LIVE_ORDER` 抛 `MOVIE_PRICING_EXECUTION_FAILED`，终止验价；公开列表将受影响场次投影为 `UNAVAILABLE`、起价 `null`，继续处理其余场次 | 以成功响应携带失败产物、转用基础公式或继续匹配下一条规则 |
| `schedule_area` 非空但座位 `area` 不存在 | 返回 `DEPENDENCY_MISSING` / `SCHEDULE_AREA_NOT_FOUND`（下单边界抛 `MOVIE_PRICING_AREA_NOT_FOUND`） | 回退场次顶层价猜价 |
| 无模板且项目未配置基础公式 | 返回 `UNPRICED` / `PROJECT_BASE_FORMULA_MISSING`（列表投影为 `UNAVAILABLE`） | 返回 `0.00` 或隐含默认折扣 |
| 并发编辑/发布陈旧 `expectedVersion` | 抛 `MOVIE_PRICING_VERSION_CONFLICT` 全部回滚 | 覆盖已发布版本 |

表达式已通过保存校验，但真实输入令 `divideMoney(marketPrice, quantity - 1)` 在单张票时除零，管理端 `/preview` 返回以下业务错误。前端先读 `code`，仅在 `code=0` 时读取 `data.artifact`；缺成本、利润隐藏和采购商未定价分别通过成功响应中的业务状态表达。

```json
{"code":1050001196,"msg":"电影定价规则执行失败：除数为零","data":null}
```
### 6.2 公开接口脱敏投影规则

- **允许出现在 `/open-api/movie/v1/cinemas/schedules` 与 `/films/shows` 响应中的字段**：原有 `ScheduleView` 全部 14 个字段（含原义不变的 `standardSalePriceYuan`）+ `platformSkuCode` + `projectSalePriceYuan` + `pricingStatus`（仅 `READY` / `UNAVAILABLE`）。
- **严禁出现在公开响应中的字段**（由 `ProjectMovieBrowseHttpContractTest` 断言守护）：`supplyPrice*`、`distributionUnitPrice*`、`distributionSubtotal*`、`distributionMargin*`、`effectiveHideThreshold*`、`conditionExpression`、`distributionPriceExpression`、`salesPriceExpression`、`params`、`visualSchemaVersion`、`visualConfig`、`matchedRuleCode`、`templateCode`、`templateVersionId`、`baseFormulaVersionId`、`explanation`、`ruleTraces`、`unavailableReason`（内部细分码）、`channel`、`connectorAccountRef`、`configVersion`、`supplierShowId`。

### 6.3 `H01` 下单摘要（`ExplainMode.SUMMARY`）与电影订单表字段对齐

交易侧接入（`H01`）调用唯一决策入口 `MoviePricingDecisionService.evaluate(request)`（`executionMode = LIVE_ORDER`、`explainMode = SUMMARY`），使用服务端实时查询的座位分区价格事实。产出的 `PricingArtifact` 与 [2026-09-17-movie-order-storage-design.md](./2026-09-17-movie-order-storage-design.md) 落库字段对应如下（不另建独立报价账本）：

| `PricingArtifact` (`SUMMARY`) 字段 | 供应链订单侧承载（`sc_supply_chain_order` / `sc_movie_order_detail` / `sc_movie_quote_batch`） | 电影业务侧承载（`movie_order` / `movie_order_seat` / `movie_quote_batch`） |
| --- | --- | --- |
| `orderContext.projectId` / `orderContext.showGroupId` / `orderContext.showTime` | `sc_movie_order_detail.project_id` / `show_group_id` / `show_time`。在 `LIVE_ORDER + SUMMARY` 中三者必填，分别取可信项目身份和本次精确分区核价 RPC 确认的逻辑场次及开场时间；请求定位与 RPC 场次一致才可生成摘要 | 同一场次身份随报价/订单场次快照冻结；`showTime` 为 Asia/Shanghai 的 ISO 本地日期时间，示例见 §8.2 B-3 |
| `platformSpuId` / `platformSkuCode` / `listingCode` | `sc_movie_order_detail` 补齐电影服务商品引用快照（不占用总单 CARD 专属 SKU 列） | `movie_quote_batch.show_snapshot_json` 留存服务商品编码快照 |
| `pricingSource` / `fallbackReason` / `selectedTemplateCode` / `selectedTemplateVersionId` / `matchedRuleCode` / `projectBasePricingVersionId` | `sc_movie_order_detail.settlement_rule_ref`（稳定引用串，如 `PROJECT_TEMPLATE:MPT_xxx:v2:BJ_MULTI_TICKET` 或 `PROJECT_FORMULA:PLT_xxx:v1`）与 `settlement_rule_snapshot_json`（完整不可变版本与规则快照） | 仅留存必要的报价摘要与脱敏销售展示字段，不落采购成本与规则脚本 |
| `totalQuantity` | `sc_movie_order_detail.ticket_count` | `movie_order.ticket_count` |
| `distributionSubtotalCents` | `sc_supply_chain_order.buyer_settlement_amount`（采购商结算额，CNY 分，用于资金冻结与扣减） | `movie_order.buyer_settlement_amount_yuan`（受理后中台回传投影，CNY 元） |
| `salesSubtotalCents` / `serviceFeeCents` / `salesPayableCents` | `sc_movie_order_detail.settlement_rule_snapshot_json`（明细分列销售小计、整单服务费与销售侧合计，绝不将销售服务费自动并入采购结算额） | `movie_quote_batch` / `movie_order` 面向消费端的销售总额与费用展示快照（CNY 元） |
| `zones[]`（各区 `area / seatCount / marketPriceCents / supplyPriceCents / distributionUnitPriceCents / salesUnitPriceCents`） | `sc_movie_order_detail.settlement_rule_snapshot_json` 与 `sc_movie_quote_candidate.supplier_cost_amount_cent`（各区成本汇总） | `movie_order_seat.area_name` 及逐座 `standard_sale_amount_yuan`（按对应 `area` 真实单座市场价落库，不用总额均摊伪造） |
| `serviceFeeRuleSnapshot` / `taxMetadataSnapshot` | `sc_movie_order_detail.settlement_rule_snapshot_json` | 按展示需要保存脱敏服务费文案与税务标签 |

> **防静默变价不变量**：选座变更（换区、跨区混选、增减张数）必须重新以整单总张数调用 `LIVE_ORDER + SUMMARY` 算价；建单前再次验座验价，若与用户确认金额不一致必须返回价格变动并中止建单，由调用方重新确认。已受理订单永久冻结原快照，后续模板或基础公式变更绝不回写历史订单。

---

## 7. 三套核心接口详细契约

### 7.1 接口一：管理端配置、项目基础公式与 `/preview` 试算

统一前缀 `/supply-chain/movie/pricing`，全部返回 `CommonResult<T>`。金额在管理端 HTTP 边界沿用中台规范：价格单价/小计/费用字段为 `Long`（CNY 分，`*Cents`），公式内加减固定值为 `BigDecimal`（CNY 元），规则公式系数为小数系数（如 `0.85`），百分数字段（如 `percentage`、`*ThresholdPercent`）为百分数（如 `95`、`1`）；时间字段沿用供应链管理端全局 Jackson 配置输出毫秒时间戳（`Long`），与 `movie-api`/公开浏览 DTO 显式 ISO 字符串保持各自进程既有契约。

| 方法与路径 | 权限表达式 | 变更类型 | 说明 |
| --- | --- | --- | --- |
| `GET /factors` | `MOVIE_PRICING_QUERY_EXPRESSION` | **新增** | 返回电影场景的完整因子目录与各项编辑元数据 |
| `GET /lookups/movie-skus` | `MOVIE_PRICING_QUERY_EXPRESSION` | **新增** | 电影服务 SKU 只读搜索选单（固定 `productType=MOVIE`，仅返回启用 SKU/SPU 的 `skuCode` 与 `skuName`） |
| `GET /templates` | `MOVIE_PRICING_QUERY_EXPRESSION` | 调整 | 按 `buyerId`（必填）、`projectId`（可选）、`platformSpuId`（可选）查模板及表达式规则；取消项目必须有上级模板的前置 |
| `GET /templates/{templateCode}` | `MOVIE_PRICING_QUERY_EXPRESSION` | 调整 | 返回模板身份、`currentVersion`（可空）、`drafts` 与已发布版本索引 `publishedVersions` |
| `GET /templates/{templateCode}/versions/{versionId}` | `MOVIE_PRICING_QUERY_EXPRESSION` | **新增** | 完整还原指定历史已发布版本或草稿的表达式规则、可视化配置与附属配置 |
| `POST /templates/drafts` | `MOVIE_PRICING_UPDATE_EXPRESSION` | 调整 | 保存表达式规则草稿（`VISUAL` 或 `EXPRESSION`）；`rules` 允许空数组 `[]`；不再要求全国规则或采购商模板 |
| `POST /templates/{templateCode}/publish` | `MOVIE_PRICING_UPDATE_EXPRESSION` | 调整 | 按 `draftVersionId + expectedVersion` 校验并原子发布 `schema_version = 1` 不可变版本 |
| `GET /projects/{projectCode}/spus/{spuId}` | `MOVIE_PRICING_QUERY_EXPRESSION` | 调整 | 查询项目专属模板、采购商模板、实际生效模板来源及该 SPU 下各 `listing` 的基础公式状态；无模板时正常返回 `NONE` |
| `GET /projects/{projectCode}/products/{listingCode}/pricing` | `MOVIE_PRICING_QUERY_EXPRESSION` | **新增** | 查询该项目电影 `listing` 的当前基础公式与版本；未配置返回 `configured=false` |
| `PUT /projects/{projectCode}/products/{listingCode}/pricing` | `MOVIE_PRICING_UPDATE_EXPRESSION` | **新增** | 按 `expectedVersion` 保存/升级该项目电影 `listing` 的基础公式（仅写 `sc_movie_project_pricing*`，不碰模板） |
| `POST /preview` | `MOVIE_PRICING_QUERY_EXPRESSION` | 调整 | 多分区试算（`ExplainMode.TRACE`），校验模拟输入并转元进入三域引擎，成功返回 `artifact` + `explanation`，执行失败返回 §6.1 业务错误；不写库 |
| ~~`PUT /buyers/{buyerCode}/spus/{spuId}/national`~~ | — | **直接删除** | 旧全国快捷入口，已废止 |
| ~~`PUT /projects/{projectCode}/spus/{spuId}/national`~~ | — | **直接删除** | 旧全国快捷入口，已废止 |

**T05 接线范围。** 模板列表、详情、指定版本、草稿保存与发布接入新版规则。原区域表已移除，旧 `/national` 和旧单区 `/preview` 随模板服务切换下线，新 `/preview` 由 `T10` 接入。采购商及项目选品同步解除旧模板写入和采购商模板前置，电影行提交旧 `pricing` 仍按 §4.3 拒绝。项目选品携带基础公式、完整项目定价状态、因子目录及多区试算分别按后续任务接入。模板配置 JSON 由专用严格解码器读取，表达式和条件文本保持原值，管理端按文本显示。

**因子目录 `GET /factors`。** 无请求参数，返回 `CommonResult<List<FactorView>>`。完整返回 §3.3 的 18 项，按注册展示顺序；`code/name/type/scope/nullable/unit/operators/control/lookupType/enumValues` 全量返回（共 10 个固定键）。无单位为 `null`，非远程选择控件的 `lookupType` 为 `null`，无固定枚举为 `[]`。类型为 `STRING`、`LONG`、`DECIMAL`、`BOOLEAN`。控件类型封闭为四项：`TEXT`（单行文本）、`NUMBER`（按目录类型精确数值输入）、`SELECT`（静态闭合字典，使用有类型的 `value/label`）、`REMOTE_SELECT`（远程搜索/选择器，通过非空 `lookupType` 指示数据源类型，`enumValues` 恒为 `[]`）。电影场景下四个编码因子的映射固定为：`platformSkuCode` → `MOVIE_SKU`、`cityCode` → `CITY`、`cinemaCode` → `CINEMA`、`filmCode` → `FILM`；`IN / NOT_IN` 运算符下远程选择器支持多选并最终提交标准业务编码数组（1..50 项）。布尔及星期使用 `SELECT` 闭合字典；行政区、影片类型、制式与影厅名称保留 `TEXT` 原文输入；价格专用项的 `operators=[]`、`lookupType=null`，不能在条件选择器中出现。

**管理端远程查找数据源边界（T10 / T12 协同）。** `GET /factors` 仅返回静态控件语义与 `lookupType` 标识，不附带城市/影院/影片/SKU 全量数据。管理端前端按 `lookupType` 挂载搜索选择器：
- **`MOVIE_SKU` 选单契约（2026-11-25 修订）**：由于原有 `GET /supply-chain/products/skus` 受 `SupplyChainAdminPermissionService.canQueryPlatformSku` 约束（要求 `ADMIN` 或 `SUPPLIER_QUERY` / `BUYER_QUERY` / `PROJECT_QUERY` 之一，且响应包含全品类标品及 `supplyPriceCents`），仅有 `MOVIE_PRICING_QUERY` / `MOVIE_PRICING_UPDATE` 权限的电影定价运营账号无权访问。因此 `T10` 新增电影定价专属只读选单 `GET /supply-chain/movie/pricing/lookups/movie-skus`（`@PreAuthorize(MOVIE_PRICING_QUERY_EXPRESSION)`），接收可选分页/关键词参数 `keyword`（包含匹配电影 SKU/SPU 编码与名称）、`pageNo`（默认 `1`）、`pageSize`（默认 `20`，上限 `100`），后端固定按 `productType = "MOVIE"` 仅查询启用 SKU 与启用 SPU，返回 `CommonResult<PageResult<MovieSkuLookupItemView>>`（每项**仅含 `skuCode`、`skuName` 两个字段**，绝不返回非电影标品或供货价/成本）。
- **`CITY`、`CINEMA`、`FILM` 选单契约**：在 `T10` 管理端接口接线时由供应链经显式注册的电影只读 RPC（如既有 `MovieBrowseApi` 或电影侧补充的只读主数据查询 RPC）提供带 `@PreAuthorize(MOVIE_PRICING_QUERY_EXPRESSION)` 的管理端选单接口，严禁供应链跨库直查 `movie_*` 表，也不得让管理端前端直连 ToC 开放接口。下例节选五个不同作用域与控件类型的条目。

```json
{
  "code": 0,
  "msg": "",
  "data": [
    {
      "code": "cinemaCode",
      "name": "影院编码",
      "type": "STRING",
      "scope": "CONDITION_AND_PRICE",
      "nullable": false,
      "unit": "编码",
      "operators": [
        "EQ",
        "NE",
        "IN",
        "NOT_IN"
      ],
      "control": "REMOTE_SELECT",
      "lookupType": "CINEMA",
      "enumValues": []
    },
    {
      "code": "regionName",
      "name": "影院行政区",
      "type": "STRING",
      "scope": "CONDITION_AND_PRICE",
      "nullable": true,
      "unit": null,
      "operators": [
        "EQ",
        "NE",
        "IN",
        "NOT_IN"
      ],
      "control": "TEXT",
      "lookupType": null,
      "enumValues": []
    },
    {
      "code": "isWeekend",
      "name": "周末场",
      "type": "BOOLEAN",
      "scope": "CONDITION_AND_PRICE",
      "nullable": true,
      "unit": null,
      "operators": [
        "EQ",
        "NE"
      ],
      "control": "SELECT",
      "lookupType": null,
      "enumValues": [
        {
          "value": true,
          "label": "是"
        },
        {
          "value": false,
          "label": "否"
        }
      ]
    },
    {
      "code": "marketPrice",
      "name": "市场价",
      "type": "DECIMAL",
      "scope": "PRICE_ONLY",
      "nullable": false,
      "unit": "元",
      "operators": [],
      "control": "NUMBER",
      "lookupType": null,
      "enumValues": []
    },
    {
      "code": "filmType",
      "name": "影片类型",
      "type": "STRING",
      "scope": "CONDITION_AND_PRICE",
      "nullable": true,
      "unit": null,
      "operators": [
        "EQ",
        "NE",
        "IN",
        "NOT_IN",
        "CONTAINS",
        "NOT_CONTAINS"
      ],
      "control": "TEXT",
      "lookupType": null,
      "enumValues": []
    }
  ]
}
```

**草稿写入与回显。** `POST /templates/drafts` 请求含 scope、buyerId、projectId、platformSpuId、templateName、expectedVersion、draftVersionId、rules；新建时后两个版本引用可为 null，已有身份/草稿按 §4.4 比较版本。rules[] 的身份、优先级、五组完整配置按 §3.4 互斥写入。成功响应 `data={templateCode,version,draftVersion}`，version 用于下次乐观锁写入；draftVersion 含 id、versionNo、status、schemaVersion、rules。每条返回结构原稿、后端固化三式与附属配置。完整请求/响应见 A-2。发布从存储草稿重新校验，任何编译、预算或附属配置错误均不推进当前版本指针。

**`POST /preview` 请求体核心字段（`PreviewRequest`）**：
- `scope`（`BUYER` / `PROJECT`，必填）、`buyerId`（必填）、`projectId`（`PROJECT` 必填，`BUYER` 为 `null`）
- `listingCode`（`PROJECT` 必填，`BUYER` 为 `null`）、`platformSpuId`（`BUYER` 必填，`PROJECT` 可选且若传须匹配 `listing`）、`platformSkuCode`（`BUYER` 必填，`PROJECT` 可选且若传须匹配 `listing`）
- `templateVersionId`（可选；支持显式指定本作用域草稿或历史版本模拟，不影响线上生效版本）
- `cityCode`（必填）、`cinemaCode`（必填）、`filmCode`（必填）
- 模拟扩展因子按 §3.3 与三个编码同层提交，省略或显式 null 归一为未知，filmScore 为非正数时也归一为 null；禁止自报价格变量、quantity 或任意额外键。dayOfWeek 提供时服务端推导 isWeekend，显式传入两者必须一致，仅传非空 isWeekend 缺少 dayOfWeek 则拒绝。showHour 校验 0…23。TRACE 的 inputSnapshot 回显全部归一化标量、服务端总张数与分区元值；ruleTraces 回显固化条件及版本上下文。
- `zones`（必填 `1..20` 条）：每项含 `area`（必填，无分区传 `"DEFAULT"`）、`marketPriceCents`（必填 `>= 0`）、`supplyPriceCents`（可空 `>= 0`）、`seatCount`（必填 `>= 1`）；整单 `quantity` 由服务端按 `sum(seatCount)` 计算，禁止前端另传冲突的 `quantity`。

**采购商独立试算**。已选快票的采购商可在尚无项目时调用。下面同一请求分别覆盖无生效模板和已发布空模板；两种响应均有 `code=0`、`data.explanation.explainMode="TRACE"`。

```json
{"scope":"BUYER","buyerId":1001,"projectId":null,"listingCode":null,"platformSpuId":3001,"platformSkuCode":"SKU_MOVIE_FAST_01","templateVersionId":null,"cityCode":"110100","cinemaCode":"11010001","filmCode":"001100002026","zones":[{"area":"0","seatCount":1,"marketPriceCents":8000,"supplyPriceCents":6000}]}
```

| `data.artifact` 字段 | 从未发布或仅有草稿 | 已发布模板的规则均未命中（含空规则集） |
| --- | --- | --- |
| `pricingStatus / pricingSource` | `UNPRICED / NONE` | `UNPRICED / NONE` |
| `fallbackReason / unavailableReason` | `NO_EFFECTIVE_TEMPLATE / BUYER_NO_EFFECTIVE_TEMPLATE` | `NO_RULE_MATCH / BUYER_TEMPLATE_NO_RULE_MATCH` |
| `selectedTemplateCode / selectedTemplateVersionId` | 均为 `null` | 返回本次实际选择的编码与版本 ID |
| `matchedRuleCode / projectBasePricingVersionId / salesPayableCents` | 均为 `null` | 均为 `null` |

以下两份成功响应节选与上述表格对应，完整 TRACE 其余字段按 §3.2 返回。

```json
{"code":0,"msg":"","data":{"artifact":{"pricingStatus":"UNPRICED","pricingSource":"NONE","fallbackReason":"NO_EFFECTIVE_TEMPLATE","unavailableReason":"BUYER_NO_EFFECTIVE_TEMPLATE","selectedTemplateCode":null,"selectedTemplateVersionId":null,"matchedRuleCode":null,"projectBasePricingVersionId":null,"salesPayableCents":null},"explanation":{"explainMode":"TRACE"}}}
```

```json
{"code":0,"msg":"","data":{"artifact":{"pricingStatus":"UNPRICED","pricingSource":"NONE","fallbackReason":"NO_RULE_MATCH","unavailableReason":"BUYER_TEMPLATE_NO_RULE_MATCH","selectedTemplateCode":"MPT_BUYER_FAST_01","selectedTemplateVersionId":7101,"matchedRuleCode":null,"projectBasePricingVersionId":null,"salesPayableCents":null},"explanation":{"explainMode":"TRACE"}}}
```

### 7.2 接口二：电影服务内部价格事实 RPC（`MoviePricingFactApi`）

- **定义位置**：`aifuli-module-movie-api` 新增 `com.aifuli.module.movie.api.MoviePricingFactApi` 与 `com.aifuli.module.movie.api.dto.MoviePricingFactDTO`，与公开 `MovieBrowseDTO` 严格物理隔离。
- **Feign 注册**：`@FeignClient(name = RpcConstants.NAME, contextId = "moviePricingFact", primary = false, configuration = MoviePricingFactApi.PrivateClientConfiguration.class)`，在供应链 `RpcConfiguration` 显式加入 `@EnableFeignClients(clients = {..., MoviePricingFactApi.class})`。
- **鉴权与安全**：复用 `MovieBrowseRpcAccess`（请求头 `X-Movie-Browse-Token`，独立服务令牌 `movie.browse.rpc-token`，默认强制 HTTPS，拒绝任何 query string）；在 `MovieSecurityConfiguration` 中显式登记下列精确 POST 路径，绝不开放通配路径；日志器与错误解码器禁止输出令牌和内部报文。
- **金额与时间口径**：金额统一 `BigDecimal` 人民币元（保留两位小数），时间统一 `Asia/Shanghai` ISO 字符串（显式 JSR310 序列化器，沿用 `MovieBrowseDTO` 跨进程时间约定）。

| 方法与路径 | 请求 DTO | 响应 DTO | 业务语义 |
| --- | --- | --- | --- |
| `POST /rpc-api/movie/pricing-facts/schedules/batch` | `BatchSchedulePriceFactRequest`（`ticketType="FAST"` 必填，`showGroupIds` 为当前页 1..100 个非空且互异的逻辑场次 ID） | `CommonResult<BatchSchedulePriceFactResponse>` | 电影服务叠加 LX 渠道与现有在售过滤，只返回这些逻辑场次中有效 LX 账号的同源分区价格对；无符合条件的场次从 `schedules` 省略，全无时为 `[]`。 |
| `POST /rpc-api/movie/pricing-facts/schedule/zones` | `ScheduleZonePriceFactRequest`（`ticketType="FAST"`、`showGroupId`、`areas` 1..20 必填；H01 携带已选候选的 `channel / connectorAccountRef / configVersion / supplierShowId`） | `CommonResult<ScheduleZonePriceFactResponse>` | 精确验价限制在同一有效 LX 候选。候选已失效则 `offers=[]`，交易终止本次验价；有分区但缺指定 `area` 返回 `found=false`，无分区时使用该候选顶层价格。 |

**票种和价格事实的归属（2026-11-24 确认）**

- 供应链先用已鉴权的项目和 `platformSkuCode` 找到有效 listing，再沿 SKU 的 `spuId` 读取真实 `MOVIE` SPU。本期在供应链配置 `supply-chain.movie.pricing.lx-fast-spu-code`，值为运营目录中快票 SPU 的真实 `spuCode`；启用真实取价时须校验配置存在且能唯一解析到该电影 SPU。商品名称、SKU 编码格式和外部请求中的票种都不参与识别。配置异常走系统配置错误，不作正常无供给处理。
- 只有匹配该 SPU 才由供应链构造内部 `ticketType="FAST"`。已开通的慢票保留管理端配置及模拟试算能力；真实列表跳过价格事实 RPC，逐场返回 `UNAVAILABLE` 和空项目起价，真实选座/建单验价以 `MOVIE_PRICING_UNAVAILABLE` 终止。无效 SKU、项目未选品仍走 §4.1 归属校验错误。
- 电影端两个 RPC 均只接受 `FAST`，其他值或缺失按参数错误拒绝。在当前启用账号及配置版本的在售集合内再限定 Mongo `channel="lx"`；RPC 渠道枚举返回 `"LX"`。JC、JY 行不能补缺或参加比较。同一 LX 账号的不同排期及不同 LX 账号各自作为独立候选。批量结果按 `showGroupId` 回填当前页；`H01` 只使用与已选候选引用完全一致的响应。两个入口均不接受消费端自报的市场价或成本。

**场次级宽事实（两个 RPC 同构）。** 批量接口放在 `data.schedules[]`，精确核价放在 `data`，均在 offers 外与 cityCode、cinemaCode、filmCode、showTime 同层返回 §3.3 的 11 个扩展字段，未知显式为 null；评分原值为 null 或 <=0 时统一透传 filmScore=null。platformSkuCode 与 quantity 由供应链装载，价格只放在 offers[].zones[]；不允许单个候选或单区覆盖条件。两个入口复用电影端的批量主数据查找、上海时区派生与场次归并。同一次装载对每个 showGroupId 构造一次条件快照，交易可按新快照复算。

**同场多账号归并口径（2026-11-25 已确认）。** `MovieScheduleConverter.create` 的分组键由影院、影片、归一后的厅名、开场时刻构成，未含 `versionType`，原始厅名也可能不同。两条内部价格事实 RPC 统一以当前有效 LX 快票全体候选为范围，逐字段比较原串：`hallName` 或 `versionType` 缺失、空白或任一候选有分歧时，仅该字段置 `null`；全部一致时原样返回。精确核价（`POST /rpc-api/movie/pricing-facts/schedule/zones`）即使只返回所选候选的价格，也必须从同组全体有效 LX 快票得到完全相同的条件事实；必填编码相互冲突按损坏事实处理。

**共用验收场景（`T09` / `T11` / `H01`）**。同一逻辑场次的两个有效 LX 账号分别返回“国语2D”和“国语3D”时，批量场次列表与精确分区核价两条 RPC 都返回 `versionType = null`。用两端各自的事实分别试算同一条规则，结果须一致。单条件 VISUAL 规则 `versionType NE "IMAX"` 因可空保护未命中。手写规则按 §3.4 的表达式求值；同一事实下，`versionType == null` 和 `versionType != "IMAX"` 各自命中，`versionType != null && versionType != "IMAX"` 未命中。

**LX 渠道 Mongo `cinema_schedule` → 内部价格事实映射规则**

1. 读取文档 `areas` 字段（LX 对应 `schedule_area`）：
   - 非空数组：`hasAreas = true`，逐元素提取 `area`（原样字符串）、`marketPriceYuan = original_price`、`supplyPriceYuan = price`（含税结算成本，绝不取 `nax_price` / `nax_price_st`）；
   - 为空或 `null`：`hasAreas = false`，构造单元素 `zones = [{ area: "DEFAULT", marketPriceYuan: netPrice, supplyPriceYuan: minSettlementPrice }]`；
   - 同一个 `CinemaScheduleDocument` 只生成一个 `SupplierScheduleOfferFact`，天然保证 `marketPriceYuan` 与 `supplyPriceYuan` 来自同一供应商同一排期文档，绝不跨供应商混拼。

### 7.3 接口三：公开场次列表接口（`/open-api/movie/v1/*`）

继续沿用既有项目 HMAC 签名认证（`ProjectAuthOperations`、`CAPABILITY_MOVIE`、`ACTIVE_ONLY`、`ScopeType.NONE`、拒绝 query string），网关路由不变；仅升级以下两个场次列表入口（其余 6 个只读浏览入口不变）：

| 路径 & `operationCode` | 请求 DTO（`supply-chain-server`） | 响应 DTO（`supply-chain-server`） |
| --- | --- | --- |
| `POST /open-api/movie/v1/cinemas/schedules` (`MOVIE_CINEMA_SCHEDULE_LIST`) | `ProjectCinemaScheduleRequest`：在原 `CinemaScheduleRequest`（`cinemaCode`、`showDate`、`filmCode`、`pageNo`、`pageSize`）基础上**新增必填 `platformSkuCode`** | `CommonResult<PageResult<ProjectScheduleView>>` |
| `POST /open-api/movie/v1/films/shows` (`MOVIE_FILM_SHOW_LIST`) | `ProjectFilmShowRequest`：在原 `FilmShowRequest`（`cityCode`、`filmCode`、`showDate`、`cinemaCode`、`pageNo`、`pageSize`）基础上**新增必填 `platformSkuCode`** | `CommonResult<PageResult<ProjectScheduleView>>` |

**`ProjectScheduleView` 字段定义**：
- 完整保留 `MovieBrowseDTO.ScheduleView` 全部 14 个字段（`showGroupId`, `cityCode`, `cinemaCode`, `cinemaName`, `filmCode`, `filmName`, `posterUrl`, `hallName`, `versionType`, `showDate`, `showTime`, `closeTime`, `stopSellTime`, `standardSalePriceYuan`），`standardSalePriceYuan` 原义保持不变；
- 新增 3 个脱敏字段：
  - `platformSkuCode` (`String`)：本次查询对应的已校验电影快票/慢票服务 SKU 编码；
  - `projectSalePriceYuan` (`BigDecimal`, 两位小数, 可空)：当前项目该服务 SKU 在本场次所有可售供给与可售分区中的**最低项目单票销售价**（人民币元）；无任何可售分区时为 `null`；
  - `pricingStatus` (`String`)：`READY`（存在至少一个可售分区，`projectSalePriceYuan` 非空）或 `UNAVAILABLE`（全部不可售，`projectSalePriceYuan` 为 `null`）。
- 严格禁止反序列化外部传入的任意价格/成本字段覆盖服务端事实。

---

## 8. 端到端完整 JSON 样例（样例 A 与样例 B）

> 以下样例全部以任务清单 §四的标准业务数字演算并校验精确无误。样例编码均为演示值：采购商 `buyerId=1001`（`BYR_001`）、项目 `projectId=2001`（`PRJ_001`）、电影快票 SPU `platformSpuId=3001`、电影快票 SKU `platformSkuCode="SKU_MOVIE_FAST_01"`、项目商品 `listingCode="PLT_MOVIE_FAST_01"`、影院 `cinemaCode="11010001"`、影片 `filmCode="001100002026"`。

### 8.1 样例 A：北京快票（基础公式 → 满 2 张规则发布与试算 → 满 3 张草稿/发布后兜底试算）

#### A-1. 配置项目电影快票基础公式

请求：`PUT /supply-chain/movie/pricing/projects/PRJ_001/products/PLT_MOVIE_FAST_01/pricing`

```json
{
  "expectedVersion": null,
  "config": {
    "distributionRule": {
      "mode": "CUSTOM",
      "base": "MARKET_PRICE",
      "percentage": 92,
      "operator": "ADD",
      "operand": 1.00
    },
    "salesRule": {
      "mode": "CUSTOM",
      "base": "MARKET_PRICE",
      "percentage": 95,
      "operator": "ADD",
      "operand": 2.00
    },
    "serviceFeeRule": {
      "percentage": 1,
      "operator": "ADD",
      "operand": 0,
      "hideCopy": true,
      "copy": null
    },
    "hideRule": {
      "distributionThresholdPercent": 0,
      "salesThresholdPercent": null
    },
    "taxMetadata": {
      "taxIncluded": false,
      "taxRateCode": "NON_TAXABLE",
      "taxRateLabel": null
    }
  }
}
```

响应：`200 OK`

```json
{
  "code": 0,
  "msg": "",
  "data": {
    "listingCode": "PLT_MOVIE_FAST_01",
    "platformSpuId": 3001,
    "platformSkuCode": "SKU_MOVIE_FAST_01",
    "configured": true,
    "pricingId": 5001,
    "version": 1,
    "currentVersionId": 6001,
    "currentVersionNo": 1,
    "config": {
      "distributionRule": {
        "mode": "CUSTOM",
        "base": "MARKET_PRICE",
        "percentage": 92,
        "operator": "ADD",
        "operand": 1.00
      },
      "salesRule": {
        "mode": "CUSTOM",
        "base": "MARKET_PRICE",
        "percentage": 95,
        "operator": "ADD",
        "operand": 2.00
      },
      "serviceFeeRule": {
        "percentage": 1,
        "operator": "ADD",
        "operand": 0,
        "hideCopy": true,
        "copy": null
      },
      "hideRule": {
        "distributionThresholdPercent": 0,
        "salesThresholdPercent": null
      },
      "taxMetadata": {
        "taxIncluded": false,
        "taxRateCode": "NON_TAXABLE",
        "taxRateLabel": "不征税"
      }
    },
    "publishedBy": 9,
    "publishedAt": 1795400000000
  }
}
```

<a id="movie-pricing-example-a2"></a>

#### A-2. 保存并发布项目专属模板草稿（满 2 张 `BJ_MULTI_TICKET`）

请求：`POST /supply-chain/movie/pricing/templates/drafts`

```json
{
  "scope": "PROJECT",
  "buyerId": 1001,
  "projectId": 2001,
  "platformSpuId": 3001,
  "templateName": "华北福利项目快票专属模板",
  "expectedVersion": null,
  "draftVersionId": null,
  "rules": [
    {
      "ruleCode": "BJ_MULTI_TICKET",
      "ruleName": "北京满2张优惠",
      "priority": 10,
      "ruleMode": "VISUAL",
      "serviceFeeRule": {"percentage":1,"operator":"ADD","operand":0,"hideCopy":true,"copy":null},
      "hideRule": {"distributionThresholdPercent":0,"salesThresholdPercent":null},
      "taxMetadata": {"taxIncluded":false,"taxRateCode":"NON_TAXABLE","taxRateLabel":null},
      "visualSchemaVersion": 1,
      "visualConfig": {
        "conditionMode": "CONDITIONS",
        "groupJoin": "AND",
        "groups": [
          {
            "join": "AND",
            "conditions": [{"field":"cityCode","op":"EQ","value":"110100"},{"field":"quantity","op":"GE","value":2}]
          }
        ],
        "distributionFormula": {"mode":"FORMULA","base":"MARKET_PRICE","factor":0.85,"operator":"ADD","operand":2},
        "salesFormula": {"mode":"FORMULA","base":"MARKET_PRICE","factor":0.9,"operator":"ADD","operand":3}
      }
    }
  ]
}
```

保存成功响应（current_version_id 仍为空，下一次发布使用 version=1）：

```json
{
  "code": 0,
  "msg": "",
  "data": {
    "templateCode": "MPT_01JMOVIEFAST001",
    "version": 1,
    "draftVersion": {
      "id": 7001,
      "versionNo": 1,
      "status": "DRAFT",
      "schemaVersion": 1,
      "rules": [
        {
          "ruleCode": "BJ_MULTI_TICKET",
          "ruleName": "北京满2张优惠",
          "priority": 10,
          "ruleMode": "VISUAL",
          "serviceFeeRule": {"percentage":1,"operator":"ADD","operand":0,"hideCopy":true,"copy":null},
          "hideRule": {"distributionThresholdPercent":0,"salesThresholdPercent":null},
          "taxMetadata": {"taxIncluded":false,"taxRateCode":"NON_TAXABLE","taxRateLabel":"不征税"},
          "visualSchemaVersion": 1,
          "visualConfig": {
            "conditionMode": "CONDITIONS",
            "groupJoin": "AND",
            "groups": [
              {
                "join": "AND",
                "conditions": [{"field":"cityCode","op":"EQ","value":"110100"},{"field":"quantity","op":"GE","value":2}]
              }
            ],
            "distributionFormula": {"mode":"FORMULA","base":"MARKET_PRICE","factor":0.85,"operator":"ADD","operand":2},
            "salesFormula": {"mode":"FORMULA","base":"MARKET_PRICE","factor":0.9,"operator":"ADD","operand":3}
          },
          "conditionExpression": "(cityCode == \"110100\" && quantity >= 2)",
          "distributionPriceExpression": "marketPrice * 0.85 + 2",
          "salesPriceExpression": "marketPrice * 0.9 + 3"
        }
      ]
    }
  }
}
```

发布请求：`POST /supply-chain/movie/pricing/templates/MPT_01JMOVIEFAST001/publish`

```json
{
  "draftVersionId": 7001,
  "expectedVersion": 1
}
```

发布响应（核心片段，`template.version` 推进为 `2`，`currentVersion.versionNo = 1`，`schemaVersion = 1`）：

```json
{
  "code": 0,
  "msg": "",
  "data": {
    "template": {
      "id": 4001,
      "templateCode": "MPT_01JMOVIEFAST001",
      "templateName": "华北福利项目快票专属模板",
      "scope": "PROJECT",
      "buyerId": 1001,
      "projectId": 2001,
      "platformSpuId": 3001,
      "currentVersionId": 7001,
      "version": 2
    },
    "currentVersion": {
      "id": 7001,
      "templateId": 4001,
      "versionNo": 1,
      "status": "PUBLISHED",
      "schemaVersion": 1,
      "rules": [
        {
          "ruleCode": "BJ_MULTI_TICKET",
          "ruleName": "北京满2张优惠",
          "priority": 10,
          "ruleMode": "VISUAL",
          "serviceFeeRule": {"percentage":1,"operator":"ADD","operand":0,"hideCopy":true,"copy":null},
          "hideRule": {"distributionThresholdPercent":0,"salesThresholdPercent":null},
          "taxMetadata": {"taxIncluded":false,"taxRateCode":"NON_TAXABLE","taxRateLabel":"不征税"},
          "visualSchemaVersion": 1,
          "visualConfig": {
            "conditionMode": "CONDITIONS",
            "groupJoin": "AND",
            "groups": [
              {
                "join": "AND",
                "conditions": [{"field":"cityCode","op":"EQ","value":"110100"},{"field":"quantity","op":"GE","value":2}]
              }
            ],
            "distributionFormula": {"mode":"FORMULA","base":"MARKET_PRICE","factor":0.85,"operator":"ADD","operand":2},
            "salesFormula": {"mode":"FORMULA","base":"MARKET_PRICE","factor":0.9,"operator":"ADD","operand":3}
          },
          "conditionExpression": "(cityCode == \"110100\" && quantity >= 2)",
          "distributionPriceExpression": "marketPrice * 0.85 + 2",
          "salesPriceExpression": "marketPrice * 0.9 + 3"
        }
      ],
      "publishedBy": 9,
      "publishedAt": 1795400060000
    },
    "drafts": []
  }
}
```

#### A-3. 管理端试算 `/preview`（阶段 1：满 2 张已发布 → 命中 `BJ_MULTI_TICKET`，销售侧合计 `151.50` 元）

请求：`POST /supply-chain/movie/pricing/preview`

```json
{
  "scope": "PROJECT",
  "buyerId": 1001,
  "projectId": 2001,
  "listingCode": "PLT_MOVIE_FAST_01",
  "platformSpuId": 3001,
  "platformSkuCode": "SKU_MOVIE_FAST_01",
  "templateVersionId": null,
  "cityCode": "110100",
  "cinemaCode": "11010001",
  "filmCode": "001100002026",
  "zones": [{"area":"0","marketPriceCents":8000,"supplyPriceCents":6000,"seatCount":2}],
  "cityIsHot": true,
  "regionName": "朝阳区",
  "filmType": "剧情",
  "isPresell": false,
  "filmScore": 8.5,
  "filmDuration": 120,
  "versionType": "国语2D",
  "hallName": "3号厅",
  "dayOfWeek": 3,
  "isWeekend": false,
  "showHour": 19
}
```

响应：`200 OK`（`distributionUnitPriceCents=7000`（70.00元），`salesUnitPriceCents=7500`（75.00元），`salesSubtotalCents=15000`（150.00元），`serviceFeeCents=150`（1.50元），`salesPayableCents=15150`（151.50元））

```json
{
  "code": 0,
  "msg": "",
  "data": {
    "artifact": {
      "pricingStatus": "READY",
      "unavailableReason": null,
      "pricingSource": "PROJECT_TEMPLATE",
      "fallbackReason": null,
      "platformSpuId": 3001,
      "platformSkuCode": "SKU_MOVIE_FAST_01",
      "listingCode": "PLT_MOVIE_FAST_01",
      "selectedTemplateId": 4001,
      "selectedTemplateCode": "MPT_01JMOVIEFAST001",
      "selectedTemplateScope": "PROJECT",
      "selectedTemplateVersionId": 7001,
      "selectedTemplateVersionNo": 1,
      "matchedRuleCode": "BJ_MULTI_TICKET",
      "matchedRulePriority": 10,
      "projectBasePricingId": null,
      "projectBasePricingVersionId": null,
      "projectBasePricingVersionNo": null,
      "totalQuantity": 2,
      "zones": [
        {
          "area": "0",
          "seatCount": 2,
          "marketPriceCents": 8000,
          "supplyPriceCents": 6000,
          "distributionUnitPriceCents": 7000,
          "salesUnitPriceCents": 7500,
          "distributionSubtotalCents": 14000,
          "salesSubtotalCents": 15000,
          "distributionMarginPercent": 16.6667,
          "effectiveHideThresholdPercent": 0,
          "zoneStatus": "READY",
          "zoneUnavailableReason": null
        }
      ],
      "distributionSubtotalCents": 14000,
      "salesSubtotalCents": 15000,
      "serviceFeeCents": 150,
      "salesPayableCents": 15150,
      "serviceFeeRuleSnapshot": {"percentage":1,"operator":"ADD","operand":0,"hideCopy":true,"copy":null},
      "taxMetadataSnapshot": {"taxIncluded":false,"taxRateCode":"NON_TAXABLE","taxRateLabel":"不征税"}
    },
    "explanation": {
      "explainMode": "TRACE",
      "inputSnapshot": {
        "cityCode": "110100",
        "cinemaCode": "11010001",
        "filmCode": "001100002026",
        "platformSkuCode": "SKU_MOVIE_FAST_01",
        "quantity": 2,
        "zones": [{"area":"0","seatCount":2,"marketPriceYuan":80,"supplyPriceYuan":60}],
        "cityIsHot": true,
        "regionName": "朝阳区",
        "filmType": "剧情",
        "isPresell": false,
        "filmScore": 8.5,
        "filmDuration": 120,
        "versionType": "国语2D",
        "hallName": "3号厅",
        "dayOfWeek": 3,
        "isWeekend": false,
        "showHour": 19
      },
      "templateSelection": {
        "projectTemplateChecked": true,
        "projectTemplateStatus": "PUBLISHED",
        "buyerTemplateChecked": false,
        "buyerTemplateStatus": "SKIPPED",
        "selectedTemplateScope": "PROJECT",
        "selectedTemplateCode": "MPT_01JMOVIEFAST001",
        "selectedTemplateVersionId": 7001,
        "draftOverrideUsed": false
      },
      "ruleTraces": [
        {
          "ruleCode": "BJ_MULTI_TICKET",
          "ruleName": "北京满2张优惠",
          "priority": 10,
          "ruleMode": "VISUAL",
          "outcome": "MATCHED",
          "reason": "条件返回 true，锁定为本场次唯一规则",
          "visualSchemaVersion": 1,
          "conditionExpression": "(cityCode == \"110100\" && quantity >= 2)"
        }
      ],
      "zoneCalculations": [
        {
          "area": "0",
          "formulaSource": "TEMPLATE_RULE",
          "distributionFormula": "marketPrice * 0.85 + 2",
          "salesFormula": "marketPrice * 0.9 + 3",
          "rawDistributionPriceYuan": 70,
          "rawSalesPriceYuan": 75,
          "roundedDistributionPriceCents": 7000,
          "roundedSalesPriceCents": 7500,
          "marginDecision": "READY: (7000-6000)*100 >= 0*6000"
        }
      ],
      "fallbackDetail": null
    }
  }
}
```

#### A-4. 门槛改满 3 张正式发布后试算（阶段 3：未命中走项目基础公式，销售侧合计 `157.56` 元）

在 v1 基础上另存新草稿，提交至 `POST /templates/drafts`。

```json
{
  "scope": "PROJECT",
  "buyerId": 1001,
  "projectId": 2001,
  "platformSpuId": 3001,
  "templateName": "华北福利项目快票专属模板",
  "expectedVersion": 2,
  "draftVersionId": null,
  "rules": [
    {
      "ruleCode": "BJ_MULTI_TICKET",
      "ruleName": "北京满3张优惠",
      "priority": 10,
      "ruleMode": "VISUAL",
      "serviceFeeRule": {"percentage":1,"operator":"ADD","operand":0,"hideCopy":true,"copy":null},
      "hideRule": {"distributionThresholdPercent":0,"salesThresholdPercent":null},
      "taxMetadata": {"taxIncluded":false,"taxRateCode":"NON_TAXABLE","taxRateLabel":null},
      "visualSchemaVersion": 1,
      "visualConfig": {
        "conditionMode": "CONDITIONS",
        "groupJoin": "AND",
        "groups": [
          {
            "join": "AND",
            "conditions": [{"field":"cityCode","op":"EQ","value":"110100"},{"field":"quantity","op":"GE","value":3}]
          }
        ],
        "distributionFormula": {"mode":"FORMULA","base":"MARKET_PRICE","factor":0.85,"operator":"ADD","operand":2},
        "salesFormula": {"mode":"FORMULA","base":"MARKET_PRICE","factor":0.9,"operator":"ADD","operand":3}
      }
    }
  ]
}
```

服务端返回草稿 id=7002、模板乐观锁 version=3。显式模拟该草稿时，沿用 A-3 完整请求，仅将 templateVersionId 设为 7002；发布请求如下。

```json
{"draftVersionId":7002,"expectedVersion":3}
```

> 注：门槛改满 3 张仅保存草稿（`versionId=7002, DRAFT`）时，省略 `templateVersionId` 的正式试算与线上取价仍返回阶段 1 的 `151.50` 元（`selectedTemplateVersionId=7001`）。正式发布 `versionId=7002`（`versionNo=2`）后，以与 A-3 完全相同的请求试算，返回如下（保留 `selectedTemplateVersionId=7002` 与 `projectBasePricingVersionId=6001`，`matchedRuleCode=null`）：

```json
{
  "code": 0,
  "msg": "",
  "data": {
    "artifact": {
      "pricingStatus": "READY",
      "unavailableReason": null,
      "pricingSource": "PROJECT_FORMULA",
      "fallbackReason": "NO_RULE_MATCH",
      "platformSpuId": 3001,
      "platformSkuCode": "SKU_MOVIE_FAST_01",
      "listingCode": "PLT_MOVIE_FAST_01",
      "selectedTemplateId": 4001,
      "selectedTemplateCode": "MPT_01JMOVIEFAST001",
      "selectedTemplateScope": "PROJECT",
      "selectedTemplateVersionId": 7002,
      "selectedTemplateVersionNo": 2,
      "matchedRuleCode": null,
      "matchedRulePriority": null,
      "projectBasePricingId": 5001,
      "projectBasePricingVersionId": 6001,
      "projectBasePricingVersionNo": 1,
      "totalQuantity": 2,
      "zones": [
        {
          "area": "0",
          "seatCount": 2,
          "marketPriceCents": 8000,
          "supplyPriceCents": 6000,
          "distributionUnitPriceCents": 7460,
          "salesUnitPriceCents": 7800,
          "distributionSubtotalCents": 14920,
          "salesSubtotalCents": 15600,
          "distributionMarginPercent": 24.3333,
          "effectiveHideThresholdPercent": 0,
          "zoneStatus": "READY",
          "zoneUnavailableReason": null
        }
      ],
      "distributionSubtotalCents": 14920,
      "salesSubtotalCents": 15600,
      "serviceFeeCents": 156,
      "salesPayableCents": 15756,
      "serviceFeeRuleSnapshot": {"percentage":1,"operator":"ADD","operand":0,"hideCopy":true,"copy":null},
      "taxMetadataSnapshot": {"taxIncluded":false,"taxRateCode":"NON_TAXABLE","taxRateLabel":"不征税"}
    },
    "explanation": {
      "explainMode": "TRACE",
      "inputSnapshot": {
        "cityCode": "110100",
        "cinemaCode": "11010001",
        "filmCode": "001100002026",
        "platformSkuCode": "SKU_MOVIE_FAST_01",
        "quantity": 2,
        "zones": [{"area":"0","seatCount":2,"marketPriceYuan":80,"supplyPriceYuan":60}],
        "cityIsHot": true,
        "regionName": "朝阳区",
        "filmType": "剧情",
        "isPresell": false,
        "filmScore": 8.5,
        "filmDuration": 120,
        "versionType": "国语2D",
        "hallName": "3号厅",
        "dayOfWeek": 3,
        "isWeekend": false,
        "showHour": 19
      },
      "templateSelection": {
        "projectTemplateChecked": true,
        "projectTemplateStatus": "PUBLISHED",
        "buyerTemplateChecked": false,
        "buyerTemplateStatus": "SKIPPED",
        "selectedTemplateScope": "PROJECT",
        "selectedTemplateCode": "MPT_01JMOVIEFAST001",
        "selectedTemplateVersionId": 7002,
        "draftOverrideUsed": false
      },
      "ruleTraces": [
        {
          "ruleCode": "BJ_MULTI_TICKET",
          "ruleName": "北京满3张优惠",
          "priority": 10,
          "ruleMode": "VISUAL",
          "outcome": "SKIPPED",
          "reason": "条件返回 false（quantity=2 < 门槛 3）",
          "visualSchemaVersion": 1,
          "conditionExpression": "(cityCode == \"110100\" && quantity >= 3)"
        }
      ],
      "zoneCalculations": [
        {
          "area": "0",
          "formulaSource": "PROJECT_BASE_FORMULA",
          "distributionFormula": "MARKET_PRICE * 92% + 1.00",
          "salesFormula": "MARKET_PRICE * 95% + 2.00",
          "rawDistributionPriceYuan": 74.6,
          "rawSalesPriceYuan": 78,
          "roundedDistributionPriceCents": 7460,
          "roundedSalesPriceCents": 7800,
          "marginDecision": "READY: (7460-6000)*100 >= 0*6000"
        }
      ],
      "fallbackDetail": {
        "fallbackReason": "NO_RULE_MATCH",
        "baseFormulaVersionNo": 1,
        "note": "项目专属模板 v2 全部规则未命中，直接回落该项目 listing 基础公式 v1，不回退采购商模板"
      }
    }
  }
}
```

---

### 8.2 样例 B：双分区列表起价 & 跨价格区买 3 张下单

> 配置前提沿用样例 A（项目专属模板 `v2` 中 `BJ_MULTI_TICKET` 为**满 3 张**生效；项目基础公式为分销 `92% + 1.00`、销售 `95% + 2.00`）。北京非合作影院逻辑场次 `sg_bj_20261125_1930` 有两个价格区：0 区（普通座，市场价 `60.00` 元、含税成本 `45.00` 元）与 1 区（VIP 座，市场价 `80.00` 元、含税成本 `60.00` 元）。

#### B-1. 电影服务内部价格事实 RPC（`MoviePricingFactApi`）

**1) 场次列表批量拉取**：`POST /rpc-api/movie/pricing-facts/schedules/batch`（Header：`X-Movie-Browse-Token: <internal-token>`）

```json
{
  "ticketType": "FAST",
  "showGroupIds": [
    "sg_bj_20261125_1930"
  ]
}
```

响应：`200 OK`（同源成对返回 `LX` 供给的两个分区价格）

```json
{
  "code": 0,
  "msg": "",
  "data": {
    "snapshotTime": "2026-11-25T10:00:00",
    "schedules": [
      {
        "showGroupId": "sg_bj_20261125_1930",
        "cityCode": "110100",
        "cinemaCode": "11010001",
        "filmCode": "001100002026",
        "showTime": "2026-11-25T19:30:00",
        "offers": [
          {
            "channel": "LX",
            "connectorAccountRef": "ACC_LX_MAIN_01",
            "configVersion": "v3",
            "supplierShowId": "lx_show_998877",
            "hasAreas": true,
            "zones": [{"area":"0","marketPriceYuan":60,"supplyPriceYuan":45},{"area":"1","marketPriceYuan":80,"supplyPriceYuan":60}]
          }
        ],
        "cityIsHot": true,
        "regionName": "朝阳区",
        "filmType": "剧情",
        "isPresell": false,
        "filmScore": 8.5,
        "filmDuration": 120,
        "versionType": "国语2D",
        "hallName": "3号厅",
        "dayOfWeek": 3,
        "isWeekend": false,
        "showHour": 19
      }
    ]
  }
}
```

**2) 选座分区精确核价（`H01` 预留，含分区缺失拒绝回退语义）**：`POST /rpc-api/movie/pricing-facts/schedule/zones`

```json
{
  "ticketType": "FAST",
  "showGroupId": "sg_bj_20261125_1930",
  "channel": "LX",
  "configVersion": "v3",
  "connectorAccountRef": "ACC_LX_MAIN_01",
  "supplierShowId": "lx_show_998877",
  "areas": ["0", "1"]
}
```

响应：`200 OK`（若 `hasAreas=true` 且请求包含不存在的 `area` 如 `"9"`，对应项返回 `"found": false, "marketPriceYuan": null, "supplyPriceYuan": null`，供应链侧直接判 `SCHEDULE_AREA_NOT_FOUND` 不可售，绝不回退顶层价）

```json
{
  "code": 0,
  "msg": "",
  "data": {
    "snapshotTime": "2026-11-25T10:05:00",
    "showGroupId": "sg_bj_20261125_1930",
    "cityCode": "110100",
    "cinemaCode": "11010001",
    "filmCode": "001100002026",
    "showTime": "2026-11-25T19:30:00",
    "offers": [
      {
        "channel": "LX",
        "connectorAccountRef": "ACC_LX_MAIN_01",
        "configVersion": "v3",
        "supplierShowId": "lx_show_998877",
        "hasAreas": true,
        "zones": [
          {"area":"0","found":true,"marketPriceYuan":60,"supplyPriceYuan":45},
          {"area":"1","found":true,"marketPriceYuan":80,"supplyPriceYuan":60}
        ]
      }
    ],
    "cityIsHot": true,
    "regionName": "朝阳区",
    "filmType": "剧情",
    "isPresell": false,
    "filmScore": 8.5,
    "filmDuration": 120,
    "versionType": "国语2D",
    "hallName": "3号厅",
    "dayOfWeek": 3,
    "isWeekend": false,
    "showHour": 19
  }
}
```

#### B-2. 公开场次列表接口（场景 1：`quantity = 1` → 最低可售起价 `59.00` 元）

请求：`POST /open-api/movie/v1/cinemas/schedules`（带标准项目 HMAC 签名头，无 query string）

```json
{
  "platformSkuCode": "SKU_MOVIE_FAST_01",
  "cinemaCode": "11010001",
  "showDate": "2026-11-25",
  "filmCode": "001100002026",
  "pageNo": 1,
  "pageSize": 20
}
```

响应：`200 OK`（脱敏投影：保留 `standardSalePriceYuan=60.00`，新增 `platformSkuCode`、`projectSalePriceYuan=59.00`、`pricingStatus="READY"`；不含任何成本、规则、分销价、利润率或解释轨迹）

```json
{
  "code": 0,
  "msg": "",
  "data": {
    "total": 1,
    "list": [
      {
        "showGroupId": "sg_bj_20261125_1930",
        "cityCode": "110100",
        "cinemaCode": "11010001",
        "cinemaName": "北京示例影城",
        "filmCode": "001100002026",
        "filmName": "示例影片",
        "posterUrl": "https://cdn.example.com/poster.jpg",
        "hallName": "3号厅",
        "versionType": "国语2D",
        "showDate": "2026-11-25",
        "showTime": "2026-11-25T19:30:00",
        "closeTime": "2026-11-25T21:30:00",
        "stopSellTime": "2026-11-25T19:00:00",
        "standardSalePriceYuan": 60.00,
        "platformSkuCode": "SKU_MOVIE_FAST_01",
        "projectSalePriceYuan": 59.00,
        "pricingStatus": "READY"
      }
    ]
  }
}
```

> **利润隐藏降级语义**：若 0 区因供应成本偏高触发利润隐藏（`zoneStatus = MARGIN_HIDDEN`）而 1 区仍可售（`78.00` 元），上述响应中 `projectSalePriceYuan` 自动变为 `78.00`、`pricingStatus` 仍为 `"READY"`；若 0 区和 1 区全部不可售，则 `projectSalePriceYuan` 为 `null`、`pricingStatus` 为 `"UNAVAILABLE"`。

同一逻辑场次即使另有更低的 JC/JY 供给，也保留 LX 算出的 `59.00` 元起。用已开通的慢票 SKU 查本页时，`platformSkuCode` 回显该慢票 SKU，`standardSalePriceYuan` 仍为供应商浏览基准价，`projectSalePriceYuan=null`、`pricingStatus="UNAVAILABLE"`。复核双区列表与管理端单票试算时，各区分别以 `seatCount=1` 调 `/preview` 再比较可售单价；B-3 的多区请求用于整单张数试算。

同页慢票响应的单行字段节选（其余原 `ScheduleView` 字段同上）：

```json
{"showGroupId":"sg_bj_20261125_1930","platformSkuCode":"SKU_MOVIE_SLOW_01","standardSalePriceYuan":60.00,"projectSalePriceYuan":null,"pricingStatus":"UNAVAILABLE"}
```

#### B-3. 跨价格区买 3 张管理端试算 `/preview` 与下游交易 `H01` 下单摘要（`SUMMARY`）

管理端试算请求：`POST /supply-chain/movie/pricing/preview`（0 区 2 张 + 1 区 1 张，服务端汇总 `totalQuantity = 3`）

```json
{
  "scope": "PROJECT",
  "buyerId": 1001,
  "projectId": 2001,
  "listingCode": "PLT_MOVIE_FAST_01",
  "platformSpuId": 3001,
  "platformSkuCode": "SKU_MOVIE_FAST_01",
  "templateVersionId": null,
  "cityCode": "110100",
  "cinemaCode": "11010001",
  "filmCode": "001100002026",
  "zones": [
    {"area":"0","marketPriceCents":6000,"supplyPriceCents":4500,"seatCount":2},
    {"area":"1","marketPriceCents":8000,"supplyPriceCents":6000,"seatCount":1}
  ],
  "cityIsHot": true,
  "regionName": "朝阳区",
  "filmType": "剧情",
  "isPresell": false,
  "filmScore": 8.5,
  "filmDuration": 120,
  "versionType": "国语2D",
  "hallName": "3号厅",
  "dayOfWeek": 3,
  "isWeekend": false,
  "showHour": 19
}
```

管理端成功响应（TRACE，整单 3 张只匹配一次）：

```json
{
  "code": 0,
  "msg": "",
  "data": {
    "artifact": {
      "pricingStatus": "READY",
      "unavailableReason": null,
      "pricingSource": "PROJECT_TEMPLATE",
      "fallbackReason": null,
      "platformSpuId": 3001,
      "platformSkuCode": "SKU_MOVIE_FAST_01",
      "listingCode": "PLT_MOVIE_FAST_01",
      "selectedTemplateId": 4001,
      "selectedTemplateCode": "MPT_01JMOVIEFAST001",
      "selectedTemplateScope": "PROJECT",
      "selectedTemplateVersionId": 7002,
      "selectedTemplateVersionNo": 2,
      "matchedRuleCode": "BJ_MULTI_TICKET",
      "matchedRulePriority": 10,
      "projectBasePricingId": null,
      "projectBasePricingVersionId": null,
      "projectBasePricingVersionNo": null,
      "totalQuantity": 3,
      "zones": [
        {
          "area": "0",
          "seatCount": 2,
          "marketPriceCents": 6000,
          "supplyPriceCents": 4500,
          "distributionUnitPriceCents": 5300,
          "salesUnitPriceCents": 5700,
          "distributionSubtotalCents": 10600,
          "salesSubtotalCents": 11400,
          "distributionMarginPercent": 17.7778,
          "effectiveHideThresholdPercent": 0,
          "zoneStatus": "READY",
          "zoneUnavailableReason": null
        },
        {
          "area": "1",
          "seatCount": 1,
          "marketPriceCents": 8000,
          "supplyPriceCents": 6000,
          "distributionUnitPriceCents": 7000,
          "salesUnitPriceCents": 7500,
          "distributionSubtotalCents": 7000,
          "salesSubtotalCents": 7500,
          "distributionMarginPercent": 16.6667,
          "effectiveHideThresholdPercent": 0,
          "zoneStatus": "READY",
          "zoneUnavailableReason": null
        }
      ],
      "distributionSubtotalCents": 17600,
      "salesSubtotalCents": 18900,
      "serviceFeeCents": 189,
      "salesPayableCents": 19089,
      "serviceFeeRuleSnapshot": {"percentage":1,"operator":"ADD","operand":0,"hideCopy":true,"copy":null},
      "taxMetadataSnapshot": {"taxIncluded":false,"taxRateCode":"NON_TAXABLE","taxRateLabel":"不征税"}
    },
    "explanation": {
      "explainMode": "TRACE",
      "inputSnapshot": {
        "cityCode": "110100",
        "cinemaCode": "11010001",
        "filmCode": "001100002026",
        "platformSkuCode": "SKU_MOVIE_FAST_01",
        "quantity": 3,
        "zones": [
          {"area":"0","seatCount":2,"marketPriceYuan":60,"supplyPriceYuan":45},
          {"area":"1","seatCount":1,"marketPriceYuan":80,"supplyPriceYuan":60}
        ],
        "cityIsHot": true,
        "regionName": "朝阳区",
        "filmType": "剧情",
        "isPresell": false,
        "filmScore": 8.5,
        "filmDuration": 120,
        "versionType": "国语2D",
        "hallName": "3号厅",
        "dayOfWeek": 3,
        "isWeekend": false,
        "showHour": 19
      },
      "templateSelection": {
        "projectTemplateChecked": true,
        "projectTemplateStatus": "PUBLISHED",
        "buyerTemplateChecked": false,
        "buyerTemplateStatus": "SKIPPED",
        "selectedTemplateScope": "PROJECT",
        "selectedTemplateCode": "MPT_01JMOVIEFAST001",
        "selectedTemplateVersionId": 7002,
        "draftOverrideUsed": false
      },
      "ruleTraces": [
        {
          "ruleCode": "BJ_MULTI_TICKET",
          "ruleName": "北京满3张优惠",
          "priority": 10,
          "ruleMode": "VISUAL",
          "outcome": "MATCHED",
          "reason": "条件返回 true，锁定为本场次唯一规则",
          "visualSchemaVersion": 1,
          "conditionExpression": "(cityCode == \"110100\" && quantity >= 3)"
        }
      ],
      "zoneCalculations": [
        {
          "area": "0",
          "formulaSource": "TEMPLATE_RULE",
          "distributionFormula": "marketPrice * 0.85 + 2",
          "salesFormula": "marketPrice * 0.9 + 3",
          "rawDistributionPriceYuan": 53,
          "rawSalesPriceYuan": 57,
          "roundedDistributionPriceCents": 5300,
          "roundedSalesPriceCents": 5700,
          "marginDecision": "READY: (5300-4500)*100 >= 0*4500"
        },
        {
          "area": "1",
          "formulaSource": "TEMPLATE_RULE",
          "distributionFormula": "marketPrice * 0.85 + 2",
          "salesFormula": "marketPrice * 0.9 + 3",
          "rawDistributionPriceYuan": 70,
          "rawSalesPriceYuan": 75,
          "roundedDistributionPriceCents": 7000,
          "roundedSalesPriceCents": 7500,
          "marginDecision": "READY: (7000-6000)*100 >= 0*6000"
        }
      ],
      "fallbackDetail": null
    }
  }
}
```

下游交易 `H01` 的 `LIVE_ORDER + SUMMARY` 示例。`artifact.orderContext` 来自本次鉴权和 B-1 精确核价响应。管理端用上述模拟输入试算时金额、来源及版本相同，返回 `TRACE` 轨迹，省略仅供真实交易使用的 `orderContext`。

```json
{
  "artifact": {
    "orderContext": {"projectId":2001,"showGroupId":"sg_bj_20261125_1930","showTime":"2026-11-25T19:30:00"},
    "pricingStatus": "READY",
    "unavailableReason": null,
    "pricingSource": "PROJECT_TEMPLATE",
    "fallbackReason": null,
    "platformSpuId": 3001,
    "platformSkuCode": "SKU_MOVIE_FAST_01",
    "listingCode": "PLT_MOVIE_FAST_01",
    "selectedTemplateId": 4001,
    "selectedTemplateCode": "MPT_01JMOVIEFAST001",
    "selectedTemplateScope": "PROJECT",
    "selectedTemplateVersionId": 7002,
    "selectedTemplateVersionNo": 2,
    "matchedRuleCode": "BJ_MULTI_TICKET",
    "matchedRulePriority": 10,
    "projectBasePricingId": null,
    "projectBasePricingVersionId": null,
    "projectBasePricingVersionNo": null,
    "totalQuantity": 3,
    "zones": [
      {
        "area": "0",
        "seatCount": 2,
        "marketPriceCents": 6000,
        "supplyPriceCents": 4500,
        "distributionUnitPriceCents": 5300,
        "salesUnitPriceCents": 5700,
        "distributionSubtotalCents": 10600,
        "salesSubtotalCents": 11400,
        "distributionMarginPercent": 17.7778,
        "effectiveHideThresholdPercent": 0,
        "zoneStatus": "READY",
        "zoneUnavailableReason": null
      },
      {
        "area": "1",
        "seatCount": 1,
        "marketPriceCents": 8000,
        "supplyPriceCents": 6000,
        "distributionUnitPriceCents": 7000,
        "salesUnitPriceCents": 7500,
        "distributionSubtotalCents": 7000,
        "salesSubtotalCents": 7500,
        "distributionMarginPercent": 16.6667,
        "effectiveHideThresholdPercent": 0,
        "zoneStatus": "READY",
        "zoneUnavailableReason": null
      }
    ],
    "distributionSubtotalCents": 17600,
    "salesSubtotalCents": 18900,
    "serviceFeeCents": 189,
    "salesPayableCents": 19089,
    "serviceFeeRuleSnapshot": {"percentage":1,"operator":"ADD","operand":0,"hideCopy":true,"copy":null},
    "taxMetadataSnapshot": {"taxIncluded":false,"taxRateCode":"NON_TAXABLE","taxRateLabel":"不征税"}
  },
  "explanation": {
    "explainMode": "SUMMARY",
    "inputSnapshot": {
      "cityCode": "110100",
      "cinemaCode": "11010001",
      "filmCode": "001100002026",
      "platformSkuCode": "SKU_MOVIE_FAST_01",
      "quantity": 3,
      "zones": [
        {"area":"0","seatCount":2,"marketPriceYuan":60,"supplyPriceYuan":45},
        {"area":"1","seatCount":1,"marketPriceYuan":80,"supplyPriceYuan":60}
      ],
      "cityIsHot": true,
      "regionName": "朝阳区",
      "filmType": "剧情",
      "isPresell": false,
      "filmScore": 8.5,
      "filmDuration": 120,
      "versionType": "国语2D",
      "hallName": "3号厅",
      "dayOfWeek": 3,
      "isWeekend": false,
      "showHour": 19
    },
    "settlementRuleRef": "PROJECT_TEMPLATE:MPT_01JMOVIEFAST001:v2:BJ_MULTI_TICKET",
    "ruleTraces": null
  }
}
```

> **核对口径**：0 区单票分销 `53.00` / 销售 `57.00` × 2 = 分销 `106.00` / 销售 `114.00`；1 区单票分销 `70.00` / 销售 `75.00` × 1 = 分销 `70.00` / 销售 `75.00`；整单分销小计 `176.00` 元（`17600` 分，采购商资金结算额）、整单销售小计 `189.00` 元（`18900` 分）、按唯一规则算一次整单服务费 `1.89` 元（`189` 分）、销售侧合计 **`190.89` 元**（`19089` 分）。

---

#### B-4. 用未发布草稿试验制式与评分

在 v2 已发布、模板乐观锁 version=4 的前提下，新建草稿。编辑人员用第二组表达“制式入选或评分至少 8.5”，与第一组“北京且满 3 张”同时成立。完整保存请求如下。

```json
{
  "scope": "PROJECT",
  "buyerId": 1001,
  "projectId": 2001,
  "platformSpuId": 3001,
  "templateName": "华北福利项目快票专属模板",
  "expectedVersion": 4,
  "draftVersionId": null,
  "rules": [
    {
      "ruleCode": "BJ_MULTI_TICKET",
      "ruleName": "北京多票高分或指定制式",
      "priority": 10,
      "ruleMode": "VISUAL",
      "serviceFeeRule": {"percentage":1,"operator":"ADD","operand":0,"hideCopy":true,"copy":null},
      "hideRule": {"distributionThresholdPercent":0,"salesThresholdPercent":null},
      "taxMetadata": {"taxIncluded":false,"taxRateCode":"NON_TAXABLE","taxRateLabel":null},
      "visualSchemaVersion": 1,
      "visualConfig": {
        "conditionMode": "CONDITIONS",
        "groupJoin": "AND",
        "groups": [
          {
            "join": "AND",
            "conditions": [{"field":"cityCode","op":"EQ","value":"110100"},{"field":"quantity","op":"GE","value":3}]
          },
          {
            "join": "OR",
            "conditions": [{"field":"versionType","op":"IN","value":["国语2D","IMAX"]},{"field":"filmScore","op":"GE","value":8.5}]
          }
        ],
        "distributionFormula": {"mode":"FORMULA","base":"MARKET_PRICE","factor":0.85,"operator":"ADD","operand":2},
        "salesFormula": {"mode":"FORMULA","base":"MARKET_PRICE","factor":0.9,"operator":"ADD","operand":3}
      }
    }
  ]
}
```

假设保存返回 draftVersion.id=7003，编译条件为 `((cityCode == "110100" && quantity >= 3) && ((versionType != null && (versionType == "国语2D" || versionType == "IMAX")) || (filmScore != null && filmScore >= 8.5)))`。以下完整试算请求使用同一组双区价格，将未知制式显式设为 null，评分仍可独立使命中成立。

```json
{
  "scope": "PROJECT",
  "buyerId": 1001,
  "projectId": 2001,
  "listingCode": "PLT_MOVIE_FAST_01",
  "platformSpuId": 3001,
  "platformSkuCode": "SKU_MOVIE_FAST_01",
  "templateVersionId": 7003,
  "cityCode": "110100",
  "cinemaCode": "11010001",
  "filmCode": "001100002026",
  "zones": [
    {"area":"0","marketPriceCents":6000,"supplyPriceCents":4500,"seatCount":2},
    {"area":"1","marketPriceCents":8000,"supplyPriceCents":6000,"seatCount":1}
  ],
  "cityIsHot": true,
  "regionName": "朝阳区",
  "filmType": "剧情",
  "isPresell": false,
  "filmScore": 8.5,
  "filmDuration": 120,
  "versionType": null,
  "hallName": "3号厅",
  "dayOfWeek": 3,
  "isWeekend": false,
  "showHour": 19
}
```

草稿试算成功响应如下。

```json
{
  "code": 0,
  "msg": "",
  "data": {
    "artifact": {
      "pricingStatus": "READY",
      "unavailableReason": null,
      "pricingSource": "PROJECT_TEMPLATE",
      "fallbackReason": null,
      "platformSpuId": 3001,
      "platformSkuCode": "SKU_MOVIE_FAST_01",
      "listingCode": "PLT_MOVIE_FAST_01",
      "selectedTemplateId": 4001,
      "selectedTemplateCode": "MPT_01JMOVIEFAST001",
      "selectedTemplateScope": "PROJECT",
      "selectedTemplateVersionId": 7003,
      "selectedTemplateVersionNo": 3,
      "matchedRuleCode": "BJ_MULTI_TICKET",
      "matchedRulePriority": 10,
      "projectBasePricingId": null,
      "projectBasePricingVersionId": null,
      "projectBasePricingVersionNo": null,
      "totalQuantity": 3,
      "zones": [
        {
          "area": "0",
          "seatCount": 2,
          "marketPriceCents": 6000,
          "supplyPriceCents": 4500,
          "distributionUnitPriceCents": 5300,
          "salesUnitPriceCents": 5700,
          "distributionSubtotalCents": 10600,
          "salesSubtotalCents": 11400,
          "distributionMarginPercent": 17.7778,
          "effectiveHideThresholdPercent": 0,
          "zoneStatus": "READY",
          "zoneUnavailableReason": null
        },
        {
          "area": "1",
          "seatCount": 1,
          "marketPriceCents": 8000,
          "supplyPriceCents": 6000,
          "distributionUnitPriceCents": 7000,
          "salesUnitPriceCents": 7500,
          "distributionSubtotalCents": 7000,
          "salesSubtotalCents": 7500,
          "distributionMarginPercent": 16.6667,
          "effectiveHideThresholdPercent": 0,
          "zoneStatus": "READY",
          "zoneUnavailableReason": null
        }
      ],
      "distributionSubtotalCents": 17600,
      "salesSubtotalCents": 18900,
      "serviceFeeCents": 189,
      "salesPayableCents": 19089,
      "serviceFeeRuleSnapshot": {"percentage":1,"operator":"ADD","operand":0,"hideCopy":true,"copy":null},
      "taxMetadataSnapshot": {"taxIncluded":false,"taxRateCode":"NON_TAXABLE","taxRateLabel":"不征税"}
    },
    "explanation": {
      "explainMode": "TRACE",
      "inputSnapshot": {
        "cityCode": "110100",
        "cinemaCode": "11010001",
        "filmCode": "001100002026",
        "platformSkuCode": "SKU_MOVIE_FAST_01",
        "quantity": 3,
        "zones": [
          {"area":"0","seatCount":2,"marketPriceYuan":60,"supplyPriceYuan":45},
          {"area":"1","seatCount":1,"marketPriceYuan":80,"supplyPriceYuan":60}
        ],
        "cityIsHot": true,
        "regionName": "朝阳区",
        "filmType": "剧情",
        "isPresell": false,
        "filmScore": 8.5,
        "filmDuration": 120,
        "versionType": null,
        "hallName": "3号厅",
        "dayOfWeek": 3,
        "isWeekend": false,
        "showHour": 19
      },
      "templateSelection": {
        "projectTemplateChecked": true,
        "projectTemplateStatus": "DRAFT",
        "buyerTemplateChecked": false,
        "buyerTemplateStatus": "SKIPPED",
        "selectedTemplateScope": "PROJECT",
        "selectedTemplateCode": "MPT_01JMOVIEFAST001",
        "selectedTemplateVersionId": 7003,
        "draftOverrideUsed": true
      },
      "ruleTraces": [
        {
          "ruleCode": "BJ_MULTI_TICKET",
          "ruleName": "北京多票高分或指定制式",
          "priority": 10,
          "ruleMode": "VISUAL",
          "outcome": "MATCHED",
          "reason": "条件返回 true，锁定为本场次唯一规则",
          "visualSchemaVersion": 1,
          "conditionExpression": "((cityCode == \"110100\" && quantity >= 3) && ((versionType != null && (versionType == \"国语2D\" || versionType == \"IMAX\")) || (filmScore != null && filmScore >= 8.5)))"
        }
      ],
      "zoneCalculations": [
        {
          "area": "0",
          "formulaSource": "TEMPLATE_RULE",
          "distributionFormula": "marketPrice * 0.85 + 2",
          "salesFormula": "marketPrice * 0.9 + 3",
          "rawDistributionPriceYuan": 53,
          "rawSalesPriceYuan": 57,
          "roundedDistributionPriceCents": 5300,
          "roundedSalesPriceCents": 5700,
          "marginDecision": "READY: (5300-4500)*100 >= 0*4500"
        },
        {
          "area": "1",
          "formulaSource": "TEMPLATE_RULE",
          "distributionFormula": "marketPrice * 0.85 + 2",
          "salesFormula": "marketPrice * 0.9 + 3",
          "rawDistributionPriceYuan": 70,
          "rawSalesPriceYuan": 75,
          "roundedDistributionPriceCents": 7000,
          "roundedSalesPriceCents": 7500,
          "marginDecision": "READY: (7000-6000)*100 >= 0*6000"
        }
      ],
      "fallbackDetail": null
    }
  }
}
```

将 filmScore 也改为 null，该组返回 false，直接回项目基础公式。两区销售单价分别为 59 与 78 元，销售侧合计为 197.96 元。省略 templateVersionId 仍按线上 v2，不因草稿变化改变列表起价。

## 9. 待清理遗留代码清单

系统尚在开发阶段，以下旧入口、旧区域规则读写与旧约束在 `T02` / `T05` / `T08` / `T10` / `T12` 中直接删除或替换，不做双写与向后兼容：

### 9.1 直接删除的文件、接口与方法

| 所属文件 | 待删除项 | 对应清理任务 |
| --- | --- | --- |
| `interfaceapi/admin/MoviePricingAdminController.java` | `saveBuyerNational`（`PUT /buyers/{buyerCode}/spus/{spuId}/national`）、`saveProjectNational`（`PUT /projects/{projectCode}/spus/{spuId}/national`）、`NationalRequest`、旧区域版 `RuleRequest`、旧单区 `/preview` | `T05` 切换时删除，`T10` 接入新的多区试算 |
| `tradecore/catalog/movie/MoviePricingService.java` | `onBuyerProductSelected`、`onProjectProductSelected`、`requireBuyerTemplate`、`requireParent`、`publishNational`、`publishNationalLocked`、`publishBuyerNational`、`publishProjectNational`、首次项目草稿自动复制采购商城市逻辑、`national()`、旧区域规则读写 | `T05` / `T08` |
| `tradecore/catalog/movie/MoviePricingModels.java` | `RegionType`、`RegionRule`、`NationalCommand`、旧强绑定全国配置的 `ResolvedPricing` 与单区 `PreviewCommand/PreviewResult` | `T05` / `T10` |
| `tradecore/catalog/dal/dataobject/MoviePricingRuleDO.java` | 标废弃后整文件删除（旧区域规则已从 `073` 移除，因 `MoviePricingService` 在 `T05` 切换前仍依赖，先标 `@Deprecated(forRemoval = true)`） | `T02 标废弃 / T05 物理删除` |
| `tradecore/catalog/dal/mysql/MoviePricingRuleMapper.java` | 标废弃后整文件删除（旧区域规则已从 `073` 移除，因 `MoviePricingService` 在 `T05` 切换前仍依赖，先标 `@Deprecated(forRemoval = true)`） | `T02 标废弃 / T05 物理删除` |
| `error/SupplyChainErrorCodeConstants.java` | 删除不再触发的 `MOVIE_PRICING_PARENT_REQUIRED`（`1_050_001_183`）常量；**保留** `RETRY_DIRECTIVES` 中归属 `SUPPLIER_OFFER_EXTERNAL_SKU_CONFLICT` 的 `1_050_001_183` 条目 | `T08` |

### 9.2 需改造替换的供应链与电影后端代码

| 文件 | 改造要点 | 对应任务 |
| --- | --- | --- |
| `tradecore/catalog/pricing/rule/`（新增 `DynamicPricingAmountCalculator` 及配套纯值对象） | **零修改 `GenericPricingCalculator.java`**；在纯领域包独立实现两种单价来源、舍入前负值校验、单区/跨区汇总防溢出、整单一次服务费与逐区利润隐藏，供电影及后续点餐复用 | `T04` |
| `tradecore/catalog/application/BuyerProductSelectionBatchTransactionalWorker.java` | 仅调整既有电影 `isMovieSku` 隔离分支，严禁修改卡券/标品分支：删除 `moviePricingService.onBuyerProductSelected(...)`；电影行若传 `pricingOverrides` 直接拒绝 `MOVIE_PRICING_USE_TEMPLATE`，纯选品直接落 `BuyerProductDO` | `T08` |
| `tradecore/catalog/application/ProjectListingCommandService.java` | 仅调整既有电影 `isMovieSku` 隔离分支，严禁修改卡券/标品分支：删除 `requireBuyerTemplate` 强制循环与 `onProjectProductSelected`；`ListingLine` 新增可选 `movieBasePricing` 同事务落库基础公式；拒绝电影行传旧 `pricingOverrides` | `T08` |
| `interfaceapi/admin/BuyerAdminController.java`、`ProjectAdminController.java` | 清理旧注释中“选品生成采购商模板/复制上级模板”表述；`ProjectProductItemReqVO` 新增可选 `movieBasePricing` | `T08` / `T10` |
| `tradecore/catalog/application/BuyerProductQueryService.java`、`ProjectListingQueryService.java` | 仅调整既有电影 `isMovieSku` 隔离分支，严禁修改卡券/标品分支：升级 `moviePricing` 投影，无采购商模板和无基础公式时正常分页展示真实状态，不再抛出 `MOVIE_PRICING_PARENT_REQUIRED` | `T08` |
| `interfaceapi/open/movie/ProjectMovieBrowseController.java`、`integration/movie/MovieBrowseForwardService.java` | 两个排期/场次入口补必填 `platformSkuCode`，接 `MoviePricingFactApi` + `MoviePricingDecisionService`（`ExplainMode.NONE`），返回脱敏 `ProjectScheduleView` | `T11` |
| `framework/rpc/config/RpcConfiguration.java` | 显式注册 `MoviePricingFactApi.class` | `T09` / `T11` |
| `aifuli-module-movie-server`（`MovieSecurityConfiguration.java`、`MovieBrowseScheduleRepository.java` 等） | 登记 `/rpc-api/movie/pricing-facts/**` 精确 POST 路径，实现同源分区/顶层价格事实批量查询 | `T09` |

### 9.3 需同步升级的测试套件与前端/消费端清理项

- **供应链自动化测试（`T02`–`T13`）**：同步升级 `MoviePricingSchemaIntegrationTest`、`MoviePricingAmountBoundaryTest`、`MoviePricingServiceIntegrationTest`、`MoviePricingAdminContractTest`、`ProjectMovieBrowseHttpContractTest`、`SupplyChainModuleArchitectureTest` 以及受影响的 `ProjectAdminIntegrationTest` / `ProjectListing*Test` / `BuyerProduct*Test`；新增表达式引擎纯逻辑单测与多场景白名单测试。
- **管理端前端（`/Users/mac/codespace/supplychainhubweb`，`T12`）**：删除所有对旧 `/national` 接口的请求封装与弹窗入口；删除采购商/项目选品页“必须先建采购商模板”的拦截提示与行内隐式写模板参数；拆分项目基础公式表单与可选模板管理页（支持多规则优先级、可视化条件组与价格公式、手写表达式及 `/preview` 轨迹解释）。
- **消费端调用方（`T12`）**：排期/场次列表入参补传 `platformSkuCode`，展示层改读 `projectSalePriceYuan` 与 `pricingStatus`。

---

## 10. 自动化验证门禁与实施衔接

按仓内规范与任务清单 `T13` 要求，后续实现须通过供应链四类自动化门禁（仅跳过供应链以外模块单测）：
1. **`*Test`（纯逻辑单测）**：QLExpress 4 沙箱/AST 白名单/条件禁止价格变量/`divideMoney`/并发与缓存上限、`DynamicPricingAmountCalculatorTest`（验证动态场景独立金额计算器全边界，确保 `GenericPricingCalculator.java` 保持零修改）、`MoviePricingAmountBoundaryTest`（含 `10.005 × 3 = 30.03`、`-0.001` 舍入前拒、跨区 3 张 `190.89`、阈值边界与溢出）。
2. **`*IntegrationTest`（Maven profile `supply-chain-integration`）**：真实 MySQL 完整 Liquibase（含 `073` 五表）、`MoviePricingSchemaIntegrationTest`、`MoviePricingServiceIntegrationTest`（模板归属、并发发布与版本隔离）、`MovieProjectBasePricingIntegrationTest`（快慢票隔离、版本升级、准入与配置校验、并发冲突、原子回滚），随 T08 验证选品解耦与混合选品回滚。
3. **`*ContractTest`**：`MoviePricingAdminContractTest`（权限拦截、元/分转换、`/preview` `TRACE` 响应、旧 `/national` 已 404/移除）、`ProjectMovieBrowseHttpContractTest`（`platformSkuCode` 校验、脱敏断言零成本/零脚本泄露）。
4. **`SupplyChainModuleArchitectureTest`**：验证双向隔离门禁（`pricingRuleKernelIsPure`：规则内核与动态金额计算器无标准定价/Spring/MyBatis/DAL/RPC 依赖；`standardPricingDoesNotDependOnRuleKernel`：标准定价包无规则内核与 QLExpress 依赖）、管理端所有 HTTP 映射具备 `@PreAuthorize`、供应链不依赖 `movie-server` 实现包。
5. **性能与联调留证**：实测冷解析、热执行、多规则匹配及当前页多区批算 P95/P99 与内存（对比 `NONE` 与 `TRACE`），联调与验收结果按配置检查、自动化测试、实机供给、前端联调分开记入 `docs/集成测试.md`。
