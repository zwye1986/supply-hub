# 电影定价模板与实时公式开发任务清单

> **2026-11-27 阶段二对齐状态**：阶段一设计已确认并提交（commit `c4ac2a2f`）。阶段二已完成 `T02`（`073` DDL 与 `MoviePricingExpressionRuleDO` 切换 `VISUAL/EXPRESSION`）与 `T03`（18 项宽因子 10 键元数据、独立金额/评分校验与 `VISUAL` 确定性编译器）对齐并全部通过自动化门禁（Surefire 160/160 + 独立空 MySQL 8.0.46 库 12/12 + 3/3），详见[阶段二验收记录](../../集成测试.md#movie-pricing-stage2-t02-t03-verify)。`T04` 已完成动态金额计算与[定向验收](../../集成测试.md#movie-pricing-t04-verify)。`T05` 的本地事务发布与并发防覆盖已通过后端定向复验。`T06` 已通过真实 MySQL 定向自动化验收（集成 6/6、错误码 116/116、架构门禁 34/34）。`T07`–`T13` 与 `H01` 按排期推进。11 月 24 日的勾选与测试数据属于原验收基线。 [T05 复验记录](../../集成测试.md#movie-pricing-t05-transaction-verify) [T06 验收记录](../../集成测试.md#movie-pricing-t06-verify)
>
> **本期交付目标**：分两块独立验收——① **管理端**：运营可以给项目的电影快票、慢票单独配基础公式和可选的差异化规则模板，还能在线试算并看清价格是怎么算出来的；② **消费端**：本期场次列表仅用影乐星（LX）快票事实展示项目起价，慢票无真实可售价。选座复算和下单存快照单列为 `H01`，交给交易侧独立排期。
>
> **勾选规则**：所有 `- [ ]` 表示待办；只有**代码/文档交付完成且验收通过**才能勾选，并把自动化测试、实机联调和前端联调结果分开记到 [集成测试.md](../../集成测试.md) 的“电影可选模板与 QLExpress 方案验收”章节。

**参考文档**：
- 业务方案：[电影定价规则表达式实现.md](../../business/电影定价规则表达式实现.md)（完整业务规则、算价样例与底层结构说明）
- 早期参考：[2026-11-10-movie-pricing-template-design.md](../specs/2026-11-10-movie-pricing-template-design.md)（早期模板身份与基础边界说明）
- 电影订单设计：[2026-09-17-movie-order-storage-design.md](../specs/2026-09-17-movie-order-storage-design.md)（交易侧接入下单快照的字段依据）
- 详细设计：[2026-11-17-movie-optional-pricing-qlexpress-design.md](../specs/2026-11-17-movie-optional-pricing-qlexpress-design.md)（已于 2026-11-24 按 `T01` 补齐定稿，涵盖五表结构 DDL、三域内核、两级白名单、三套接口契约、样例 A/B 完整 JSON 及待清理遗留代码清单）。

---

## 一、方案背景与核心规则

### 1.1 改造前 vs 当前目标方案

| 对比项 | 改造前 | 当前目标方案 |
| --- | --- | --- |
| **选品与基础定价** | 选电影商品前必须先建好采购商全国模板；改基础价会自动生成模板 | 允许没有模板直接选品；项目下每个电影商品（快票、慢票分开）各自维护一套**基础公式**（市场价 × 系数 ± 固定金额） |
| **差异化规则** | 只支持“全国 + 城市”固定结构，做不了按影院、影片、购票张数设不同折扣 | 模板改成**可选配置**；支持按优先级排多条 **QLExpress 规则**（运营可以从因子目录组合条件，也可以直接写表达式） |
| **场次列表价格** | 场次列表只显示供应商最低原价，还没套项目定价规则 | 先给场次定出唯一规则，再按各可售价格区分别算单价和利润，取最低的可售项目单价展示，且不向外部暴露成本和规则 |
| **后续场景扩展** | 定价逻辑和电影强绑定 | 规则计算引擎与动态场景纯金额计算器均独立收口于 `tradecore.catalog.pricing.rule`（给后续点餐留扩展口，不含景区门票），**严禁修改标准定价 `GenericPricingCalculator` 及卡券标品流程**，**数据库表本期只按电影需要来建** |

### 1.2 已确认的核心业务口径

以下 4 条关键业务口径已全部拍板，不再存在阻塞开发的待定项：

1. **一个排期 / 场次只允许命中唯一 1 条规则（不做价格区间门槛）**：
   - 条件表达式（`conditionExpression`）**只允许使用场次/订单级变量**（详细设计 §3.3 的 16 项 CONDITION_AND_PRICE），**禁止使用 `marketPrice` 和 `supplyPrice`**（保存和发布时由校验器直接拦截）。
   - `marketPrice` 和 `supplyPrice` 只在价格计算表达式（分销价 / 销售价）里使用。这样天然保证同一场次、同一笔订单绝不会命中两条规则。
2. **跨价格区买票按整单总张数算，统一套用 1 条规则**：
   - 允许一笔订单跨价格区选座（例如 0 区 2 张 + 1 区 1 张），购票张数 `quantity` 传整单总张数 `3`，整单统一命中唯一 1 条规则（如“满 3 张优惠”）。
   - 各区分别代入各自的市场价/成本套用这同一条规则算单票价、校验利润、乘各自张数后汇总出整单小计，整单只用这唯一 1 条规则的服务费算一次、税务快照也唯一，不存在跨区服务费/税务冲突。
3. **LX 场次价与分区价映射口径**：
   - LX 座位图（`getPlanSeat`）只有 `area`（分区 ID），没有单座价格；价格在排期接口（`getPlanList` / `getPlanInfo`）里。
   - 有 `schedule_area` 分区数组时，按 `seat.area` 匹配对应分区的 `original_price`（市场价）和含税 `price`（供应成本）；`schedule_area` 为空时，用场次顶层的 `original_price` 和 `price`。
   - 如果 `schedule_area` 非空却找不到某座位的 `area`，直接按数据异常 / 不可售处理（不猜价防卖亏）。本期价格事实只接受 LX 快票，同一 LX 候选的市场价和成本成对取用；JC、JY 不参与本期出价。慢票可配置和模拟试算，真实列表为 `UNAVAILABLE` 且项目起价为空。
4. **开发期直接采用当前唯一版本**：
   - 系统尚在开发阶段，直接以最新五表结构与表达式方案作为当前唯一版本，不需要写历史规则迁移脚本、不做存量金额对账与回退演练；旧 `/national` 接口和选品隐式发模板逻辑在实施中直接删除或替换。

### 1.3 取价优先级与系统约定

- **3 层取价顺序（详见业务方案 §2.2、§4.2）**：
  1. 先找**项目自己的已发布模板**（只存了草稿不算生效）；
  2. 没有，再找**采购商同 SPU 的已发布模板**；
  3. 还是没有模板，或者选中的模板里所有规则都没命中（包括发布了一个空规则集），就走这个商品的**项目基础公式**。
  > **两条底线**：① 选中了项目模板但规则全没命中时，**直接走项目基础公式，绝不再回头找采购商模板**；② 命中某条规则后，整条使用它配置的“分销价、销售价、服务费、利润隐藏、税务”这 5 项内容，绝不跨规则拼字段。

- **输入隔离与计算明细分级（详见业务方案 §9.1）**：
  - **三层数据边界**：原始请求 `request`（项目身份、定位入参等）绝不传给表达式；经过校验的业务数据放入只读 `input`，只有 `input` 能进表达式求值；算完由 Java 封装 `output`，拆成**价格结果**（`PricingArtifact`）和**计算过程明细**（`PricingExplanation`），表达式不能改动结果。
  - **明细输出分三档（`ExplainMode`）**：`NONE`（场次列表高频批算用，不记录过程以省内存和耗时）、`SUMMARY`（选座下单用，只保留成交级摘要）、`TRACE`（管理端 `/preview` 试算用，完整列出实际入参、每条规则为何命中或跳过、利润判断依据）。

- **标准定价 / 卡券零侵入红线**：
  - QLExpress 规则计算引擎（`T03`）与动态场景纯金额计算器（`T04`）均独立收口于 `tradecore.catalog.pricing.rule`，**严禁修改标准定价 `GenericPricingCalculator.java` 及卡券/标品定价、报价代码**（由 `SupplyChainModuleArchitectureTest` 的 `pricingRuleKernelIsPure` 与 `standardPricingDoesNotDependOnRuleKernel` 双向门禁强制守护）。
  - `T08` 触及全品类选品入口时，仅允许改动既有的电影隔离分支（`isMovieSku`）与电影专属可选字段 `movieBasePricing`，严禁修改卡券/标品分支的选品、定价与锁序逻辑。

- **关键名词说明**：
  - **`listing`**：项目选中的一条具体电影商品记录。同一个项目里，快票和慢票各对应一条独立的 `listing`，各自配基础公式，互不干扰。
  - **两种正常兜底原因**：最终走项目基础公式时，根本没有生效模板记为 `NO_EFFECTIVE_TEMPLATE`；选到了模板但规则都没命中记为 `NO_RULE_MATCH`。
  - **`standardSalePriceYuan`**：现有场次接口里供应商最低原价（`netPrice`），保留原含义不改；消费端改读新增的“项目销售起价”字段。

---

## 二、阶段目标与任务排期

### 2.1 交付节点

| 节点 | 包含任务 | 达成标准 |
| --- | --- | --- |
| **节点 1：管理端可配可试算** | `T01`–`T08`、`T10` | 不配采购商模板也能选品并设基础公式；管理端能发布表达式规则并试算，清清楚楚看到每个价格是怎么算出来的。 |
| **节点 2：场次列表展示真实项目价** | 在节点 1 基础上完成 `T09`、`T11` | 同一份真实场次数据，在后台试算和线上场次列表算出的价格完全一致；公开接口不泄露成本、规则和计算过程。 |
| **节点 3：前端适配与全链路验收** | `T12`、`T13` | 管理端和消费端页面切到新接口、清理掉旧 `/national` 接口，供应链全套自动化门禁与分页压测通过并留证。 |
| **交易侧接入（独立排期）** | `H01` | 选座（含跨区）实时重算，下单前再次验座验价并保存成交快照，后续改价不影响已下单订单。 |

### 2.2 任务总览表

| 编号 | 任务名称 | 负责方 | 前置任务 | 所属节点 | 这一步要交付什么 |
| --- | --- | --- | --- | --- | --- |
| **T01** | 补齐详细设计并拍板接口与字段 | 架构 / 设计 | 无 | 节点 1 | 定稿详细设计文档、表/字段约定、3 套接口样例及待删旧入口清单 |
| **T02** | 更新电影定价五表结构与数据层 | 供应链后端 | `T01` | 节点 1 | 原地更新 `073` 为最新五表并补齐表达式规则与项目基础公式 DO/Mapper |
| **T03** | 实现多场景通用的表达式计算内核 | 供应链后端 | `T01` | 节点 1 | 封装 `QLExpress 4` 纯计算引擎、条件/价格两级变量白名单与多场景扩展口 |
| **T04** | 实现动态场景独立金额计算与利润隐藏判断 | 供应链后端 | `T01` | 节点 1 | 在 `tradecore.catalog.pricing.rule` 新增动态场景独立纯金额计算器，收口单票舍入、单区/跨区小计、整单一次服务费与逐区利润隐藏（零修改 `GenericPricingCalculator`） |
| **T05** | 实现模板草稿、发布与版本查询 | 供应链后端 | `T02`–`T04` | 节点 1 | 支持 VISUAL 和 EXPRESSION的草稿/发布、防并发覆盖和版本还原 |
| **T06** | 实现项目商品基础公式管理 | 供应链后端 | `T02`、`T04` | 节点 1 | 按快/慢票 `listing` 独立保存、版本化和查询项目基础公式 |
| **T07** | 实现唯一的电影定价决策入口 | 供应链后端 | `T03`–`T06` | 节点 1 | 收口“选模板 → 场次级唯一规则匹配 → 逐区算价与汇总”的唯一入口 |
| **T08** | 解除选品对采购商模板的强制依赖 | 供应链后端 | `T06`、`T07` | 节点 1 | 支持无模板选品、选品时同步填基础公式，直接删掉隐式发全国模板逻辑 |
| **T09** | 电影服务提供各分区的真实市场价与成本 | 电影服务后端 | `T01` | 节点 2 | 内部 RPC 按当前页批量返回同一供应商的各区（或顶层）市场价与成本 |
| **T10** | 接通管理端配置与试算接口 | 供应链后端 | `T05`–`T07` | 节点 1 | 提供模板管理、基础公式读写及带完整过程说明的 `/preview`，直接删旧 `/national` |
| **T11** | 场次列表接入真实项目起价 | 供应链后端 | `T07`–`T09` | 节点 2 | 排期和场次接口补传服务 SKU，先定唯一规则再逐区算价取最低可售起价 |
| **T12** | 管理端页面与消费端调用改造 | 前端 / 消费方 | 接口约定 `T01`；联调 `T08/T10/T11` | 节点 3 | 改前端仓 `supplychainhubweb` 和消费端入口，去掉旧 `/national` 调用 |
| **T13** | 全链路验收、自动化门禁与性能测试 | 研发 / 测试 | `T08`、`T10`–`T12` | 节点 3 | 跑通标准样例、供应链全套自动化门禁及多区批算压测，写入集成测试文档 |
| **H01** | 选座复算与下单价格快照接入 | 电影交易工程 | `T07`、`T09` | 交易接入 | 对接 `SUMMARY` 摘要模式，支持跨区选座重算、下单前验价并落库快照 |

### 2.3 任务依赖与并行关系

> **后续整体项目的并行节奏（不作为本次开工授权）**：`T01` 把字段和接口样例定死后，**`T02`（建表）、`T03`（规则引擎）、`T04`（算金额）、`T09`（电影供给）、`T12`（前端页面）** 可以同时开工；管理端试算（`T10`）不用等真实电影供给（`T09`）。

```mermaid
flowchart LR
    T01["T01 设计与接口定稿"] --> T02["T02 建表与数据层"]
    T01 --> T03["T03 表达式计算内核"]
    T01 --> T04["T04 金额与利润计算"]
    T01 --> T09["T09 电影分区价格事实"]
    T01 -.按接口样例先行.-> T12["T12 前端与消费端改造"]

    T02 & T03 & T04 --> T05["T05 模板草稿与发布"]
    T02 & T04 --> T06["T06 项目基础公式"]
    T03 & T04 & T05 & T06 --> T07["T07 统一定价入口"]
    T06 & T07 --> T08["T08 解除选品模板限制"]
    T05 & T06 & T07 --> T10["T10 管理端配置与试算"]
    T07 & T08 & T09 --> T11["T11 场次列表项目起价"]

    T08 & T10 & T11 --> T12
    T12 --> T13["T13 全链路验收与压测"]

    T07 & T09 -.独立交接.-> H01["H01 选座复算与下单快照"]
```

---

## 三、详细任务清单

### 阶段一：设计定稿、建表与纯计算引擎

**2026-11-26 复验通过。** 直接市场价的参数校验、项目基础公式版本往返及多账号制式空值的规则语义已完成复验，319 项定向测试通过。[阶段一复验记录](../../集成测试.md#movie-pricing-stage1-final-verify)

#### T01：补齐详细设计，定死各端接口与字段 `[架构 / 设计]` `前置：无` `节点 1`

- **目标**：动代码前先把“表怎么建、字段叫什么、接口传什么返什么、哪些旧代码直接删掉”全部拍板写进设计文档，防止各方各写各的。
- **涉及范围**：详细设计 [2026-11-17-movie-optional-pricing-qlexpress-design.md](../specs/2026-11-17-movie-optional-pricing-qlexpress-design.md)（已基于 [2026-11-10-movie-pricing-template-design.md](../specs/2026-11-10-movie-pricing-template-design.md) 与 [电影定价规则表达式实现.md](../../business/电影定价规则表达式实现.md) 新建定稿）。
- **具体工作**：
  - [x] **补全设计文档**：把业务方案 §9.1 的三层数据隔离、结果与计算过程分离（`ExplainMode`）、多场景扩展口，以及 §1.2 已确认的 4 条核心口径写入详细设计。
  - [x] **复核新版 T01**：确认 §2、§3、§7、§8 的 18 项目录（含四个编码因子的 `REMOTE_SELECT + lookupType`）、16/2 作用域、VISUAL/EXPRESSION 写入互斥、空值语义与样例 A/B，以及多账号场次归并。采购商独立试算及执行错误沿用 §4、§6。
  - [x] **给出 3 套请求/返回 JSON 样例**：分别覆盖①管理端配置与 `/preview` 试算、②电影服务内部价格 RPC、③公开场次列表接口。 因子目录与可提交草稿见 §7.1、§8.1，交易摘要的项目与场次定位见 §8.2 B-3。
  - [x] **列出待清理旧代码清单**：清点需要直接删除或替换的旧 `/national` 接口、选品隐式发模板代码及旧区域规则逻辑。
- **怎么算完成**：
  - 用 §四“样例 A（北京快票）”和“样例 B（双分区与跨区 3 张）”串通**配置、试算、列表、下单摘要** JSON 样例，能清晰区分分销单价、销售单票起价、整单服务费和销售侧合计。

**2026-11-24 文档复验通过。** 五个阻塞项（采购商独立试算、LX 快票供给范围、交易摘要定位、混合选品锁序、执行失败响应）及三项字段问题（预设表单、PRESET 版本约束、税务标签）已逐项核对。样例 A/B 金额已复算。T02–T13、H01 的运行验收仍按各自节点执行。[八项复验记录](../../集成测试.md#movie-pricing-t01-review)

---

#### T02：更新电影定价五表结构与数据层 `[供应链后端]` `前置：T01 表结构定义` `节点 1`

本轮复跑 MoviePricingLiquibaseTest、MoviePricingSchemaIntegrationTest；11 月 24 日的通过记录不覆盖新列。T03 同批复跑 PricingRuleEngineTest、MoviePricingRuleEngineConfigurationTest、SupplyChainModuleArchitectureTest。适用真实 MySQL profile 为 supply-chain-integration；结果分别记录于 docs/集成测试.md。

- **目标**：在供应链独立库原地更新 `073-movie-pricing-template.sql` 为最新五张电影定价表，并补齐表达式规则与项目基础公式的 DO/Mapper。
- **涉及范围**：供应链库迁移 [073-movie-pricing-template.sql](../../../aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/resources/db/changelog/releases/1.0.0/073-movie-pricing-template.sql)、对应 DO 与 Mapper；详见详细设计 §2 与业务方案 §7.1。
- **具体工作**：
  - [x] **直接更新 `073-movie-pricing-template.sql` 为最新五表**：保留 `sc_movie_pricing_template`（模板主体）和 `sc_movie_pricing_template_version`（模板版本，`schema_version=1`），移除旧区域表 `sc_movie_pricing_rule`，不再另建增量补丁。
  - [x] **修订表达式规则表与 MoviePricingExpressionRuleDO**：原地更新 073，仅在 VISUAL 存 visual_schema_version=1 及对象 visual_config_json，EXPRESSION 两列均为 SQL NULL。清除旧三列，DDL COMMENT 与 DO 中文注释逐字一致。保留三式、版本级唯一索引及完整附属配置。
  - [x] **建表并实现项目基础公式主表与版本表数据层**：新增 `sc_movie_project_pricing`（按 `listing` 唯一关联、记录当前生效公式版本和乐观锁）和 `sc_movie_project_pricing_version`（存版本号、完整 `PricingConfig` 和发布人/时间）及对应 DO/Mapper。
  - [x] **守住建表与数据层规范**：不建物理外键，DO 字段注释和 DDL `COMMENT` 含义一致，Mapper 继承 `BaseMapperX` 并使用 Lambda 写法；物理表本期只建电影专用表；旧 `MoviePricingRuleDO`/`MoviePricingRuleMapper` 标 `@Deprecated(forRemoval = true)` 暂留以维持 `MoviePricingService` 编译，待 `T05` 物理删除。
- **怎么算完成**：
  - 新建隔离 MySQL 库应用 073，验证两种合法模式、未知/混合模式、空/错误版本、JSON null/数组的 CHECK、Mapper 无损回读，以及既有唯一索引、行锁与乐观锁。
  - 跑通 `MoviePricingLiquibaseTest`、`MoviePricingSchemaIntegrationTest` 与 `SupplyChainLiquibaseIntegrationTest`，核对完字段注释、归属关系和金额单位。

**2026-11-24 T02 验收通过。** `MoviePricingLiquibaseTest`（5/5）、`MoviePricingAmountBoundaryTest`（7/7）、`SupplyChainModuleArchitectureTest`（32/32）与真实 MySQL 8.0.46 集成测试 `MoviePricingSchemaIntegrationTest`（12/12）、`SupplyChainLiquibaseIntegrationTest`（3/3）全部通过，失败/错误/跳过均为 0。[T02 验收记录](../../集成测试.md#movie-pricing-t02-verify)

**2026-11-25 阶段二 T02 对齐验收通过。** 已原地更新 `073`（`rule_mode` `utf8mb4_0900_as_cs`、`visual_schema_version`、`visual_config_json`、`JSON_TYPE = 'OBJECT'` `CHECK`，移除旧三列）与 `MoviePricingExpressionRuleDO`；`MoviePricingLiquibaseTest`（5/5）与独立空 MySQL 8.0.46 库 `MoviePricingSchemaIntegrationTest`（12/12）、`SupplyChainLiquibaseIntegrationTest`（3/3）全部通过，0 失败/错误/跳过。[阶段二验收记录](../../集成测试.md#movie-pricing-stage2-t02-t03-verify)

---

#### T03：实现多场景通用的表达式计算内核 `[供应链后端]` `前置：T01 执行规格` `节点 1`

- [x] **评分事实门禁修订（T03 内核部分已完成；装载器归一化仍归 T09/T10/T11）**：完整宽因子落地，T03 Schema 对 `filmScore` 事实仅接受 `null` 或合法正 `DECIMAL(3,1)`，条件阈值保留字面量；覆盖非正值拒绝/未知、正值精度、低分条件与 `NE/NOT_IN` 的空值保护。事实归一化仍由 `T09`/`T10`/`T11` 的装载器完成。设计见 §3.3 评分事实语义。

- [x] **文本包含匹配增量（2026-11-25 已完成）**：完成三个 String 因子、containsText、字段/关键词 AST 门禁、PricingTextOperator 叶子编译、原型运算符与真实 QLExpress 测试。四个供应链测试类 141/141 通过，详见 [包含匹配验收](../../集成测试.md#movie-pricing-text-contains-verify)。其余宽因子与完整 VISUAL 编译按下条执行。

- [x] **本轮 T03 修订（2026-11-25 阶段二已完成）**：`PricingVariableSpec` / `PricingSceneSchema` / `MoviePricingSceneSchema` 提供 18 项元数据（含封闭控件 `TEXT/NUMBER/SELECT/REMOTE_SELECT` 与互斥 `lookupType`：`CITY/CINEMA/FILM/MOVIE_SKU`）、Boolean、可空强类型标量、金额与评分分开校验；纯域 `PricingVisualRule`/`PricingVisualRuleCompiler` 编译两层 AND/OR、受限多选与两个价格公式，经现有 QLExpress 4.1.4 AST 与预编译，并递增 `PricingRuleEngine.ENGINE_POLICY_VERSION = 3`。边界测试覆盖控件与查找类型互斥约束、空值 NE/NOT_IN、50/51 项、转义、类型、实际长度/深度、字符串保真、确定性、成本依赖及纯域隔离。

**2026-11-25 阶段二 T03 对齐验收通过。** `PricingRuleEngineTest`（81/81）、`PricingTextConditionTest`（39/39）、`MoviePricingRuleEngineConfigurationTest`（1/1）、`SupplyChainModuleArchitectureTest`（34/34）全部通过，0 失败/错误/跳过。[阶段二验收记录](../../集成测试.md#movie-pricing-stage2-t02-t03-verify)

- **目标**：写一个不依赖 Spring 和数据库的纯计算模块，用 `QLExpress 4` 安全、快速地跑定价规则；本期给电影用，同时预留好扩展口，以后点餐直接复用。
- **涉及范围**：新增纯领域包 `tradecore.catalog.pricing.rule`、架构测试 `SupplyChainModuleArchitectureTest`；详见业务方案 §9.1–§9.4。
- **具体工作**：
  - [x] **搭建三层数据结构与多场景扩展口**：定义 `PricingRequest`、`PricingFactInput`、`PricingOutput`（拆开价格结果 `PricingArtifact` 与计算过程 `PricingExplanation`、`ExplainMode`）；定义场景枚举 `PricingScene`（预留 `MOVIE / DINING`）、分两级声明的 `PricingSceneSchema`（**条件可用变量** vs **价格公式可用变量**）和 `FactLoader` 接口。
  - [x] **封装安全的 QLExpress 4 执行器**：锁定使用 `com.alibaba:qlexpress4:4.1.4`，开启十进制高精度 `precise(true)` 和默认隔离模式；仅开放对应位置白名单变量、基本算术/比较/布尔/括号/三元运算，以及自研纯函数 `containsText(source, keyword)`（限制三个原串因子与静态关键词）及 `divideMoney(left, right)`（固定 12 位小数、`HALF_UP`、除数不能为 0；禁用普通 `/`）。
  - [x] **做实语法校验和运行保护**：在解析树层面校验语法、变量位置白名单（**强制拦住在 `conditionExpression` 里写 `marketPrice` 或 `supplyPrice`**）及禁用写法（不能只靠正则过滤）；把单表达式长度（4096）、嵌套深度（32 层）、单版本规则数（100 条）、单表达式超时预算（20ms）做成可配置上限。
  - [x] **实现场次级首条命中与多分区复用求值**：按 `priority` 从小到大只用条件白名单变量匹配，遇到第一个 `true` 即锁定本场次/本单的**唯一 1 条规则**，再把这条规则的两条单价表达式依次代入每个价格区求原始单价（选模板归 `T07`，舍入归 `T04`）；本轮电影常量在保存时编入三式，运行时不另传参数；事实与输出均不可改写。
  - [x] **控制编译缓存与过程开销**：按“模板版本 + 引擎策略版本”建有上限的缓存，淘汰时释放旧 Runner；草稿试算单独跑，不塞进公共缓存；`ExplainMode.NONE` 时不创建任何规则跳过记录对象。
  - [x] **加上架构守护测试**：在 `SupplyChainModuleArchitectureTest` 里限制 `tradecore.catalog.pricing.rule` 不能引入 Spring、MyBatis、DAL 或任何 RPC 依赖。
- **怎么算完成**：
  - 规则安全：条件没返回布尔直接报错；条件里写 `marketPrice` 或 `supplyPrice` 在校验期直接拒绝；未知变量、跨场景变量、赋值、循环、反射、调方法、普通 `/` 全部拦掉。
  - 异常与并发：超时、除零、结果类型不对都明确报错（绝不转成 `false` 当未命中）；验证不同规则的字面量与可空上下文互不串、多线程并发不串数据、缓存有上限、`NONE` 模式无额外轨迹分配。

**2026-11-24 T03 内核验收通过。** 规则引擎 56 项、配置装配 1 项、供应链架构 34 项全部通过，合计 91/91，跳过 0 项。样例 B 两个分区分别得到分销／销售原始单价 53／57 元、70／75 元。[T03 验收记录](../../集成测试.md#movie-pricing-t03-verify)

**2026-11-24 非阻塞意见补正。** 统一公共上下文的空规则参数处理、补齐外部分区事实校验，并支持加减号前单变量分组内部换行；新增对应回归用例。三元表达式意见经锁定版本解析器核实不成立，保留既有深度保护。以上 91/91 是补正前的验收记录；本轮未运行构建或重新编译测试，补正后的自动化门禁为 **NOT_RUN**，详见同一验收记录。

---

#### T04：实现动态场景独立金额计算与利润隐藏判断 `[供应链后端]` `前置：T01 金额计算口径` `节点 1`

- **目标**：把动态场景（电影及后续点餐）的单票舍入、单区/跨区小计汇总、整单一次服务费、逐区利润隐藏和税务快照收口到独立的纯计算工具里，保证模板算价与基础公式算价口径一致，不出 1 分钱偏差，且**零侵入、零修改标准定价 `GenericPricingCalculator.java`**。
- **涉及范围**：在纯领域包 `tradecore.catalog.pricing.rule` 新增独立动态金额计算器（`DynamicPricingAmountCalculator` 及包内独立配置/结果值对象）与对应单测；**严禁修改 `GenericPricingCalculator.java`**；详见详细设计 §1.3、§5.1–§5.3 及业务方案 §5.1–§5.3。
- **具体工作**：
  - [x] **兼容两种单价来源**：既能接 `T03` 算出的模板原始单价，也能用 Java 直接算基础公式（`市场价 × 系数 ± 固定金额`，支持显式“直接按市场价卖” `DIRECT_MARKET_PRICE`）；百分比（如 `95`）和小数系数（`0.95`）只换算一次，不重复除 100。
  - [x] **固定单区与跨区金额计算顺序**：每个分区的原始单票价**先判负（小于 0 直接拒）** → 按 `HALF_UP` 四舍五入到分 → 乘该区购票张数；各区小计相加得到整单分销小计与整单销售小计（防乘/加溢出）；整单服务费拿整单销售小计跑**一次**唯一规则的 `ServiceFeeRule` 并舍入到分 → 销售侧合计 = 整单销售小计 + 整单服务费。
  - [x] **固定逐区利润隐藏与税务规则**：每个涉及的分区各自按 `(分销单价 - 供应成本) / 供应成本` 计算利润率，和分销/销售两个非空隐藏阈值里较大的那个做**精确未舍入比较**（展示用利润率不反推隐藏状态，服务费和税务不参与利润判断），任一选中分区不达标或成本缺失即不可售；税务信息直接用唯一规则发布时保存的快照，算价时不重查字典。
  - [x] **守住标准定价零侵入与纯域隔离边界**：新增计算器与值对象全部落在 `tradecore.catalog.pricing.rule` 内，不依赖、不修改 `GenericPricingCalculator.java`（继续由 `SupplyChainModuleArchitectureTest` 的 `pricingRuleKernelIsPure` 与 `standardPricingDoesNotDependOnRuleKernel` 双向门禁守护）。
- **怎么算完成**：
  - 关键边界数字完全吻合：`10.005 元 × 3 张 = 30.03 元`；`-0.001 元` 在四舍五入前直接报错拒绝（绝不能舍成 `0` 放行）；成本为空或 `0` 返回“依赖缺失”；合法算出的 `0 元` 仍要走依赖和利润检查；跨区 2+1 张（样例 B）算出整单服务费 `1.89`、销售侧合计 `190.89 元`。
  - 覆盖利润率刚好等于阈值、隐藏服务费文案但仍要收服务费、分单位溢出；跑通 `DynamicPricingAmountCalculatorTest`、`MoviePricingAmountBoundaryTest` 与 `SupplyChainModuleArchitectureTest`，并确认 `GenericPricingCalculator.java` 零改动。

**2026-11-25 T04 验收通过。** 动态金额单测 14/14、电影金额边界 8/8、供应链架构门禁 34/34 通过。跨区 2+1 张由真实 T03 规则求值，T04 汇总得到 17600 分分销小计、18900 分销售小计、189 分服务费及 19089 分销售侧合计。[T04 验收记录](../../集成测试.md#movie-pricing-t04-verify)

同日评审修复了直接传入的非法供应成本和必需参数缺失的错误分类。修复前 Surefire 报告共 182/182 通过，修复后使用 JUnit Platform 按相同的七个测试类复跑，188/188 通过。

---

### 阶段二：配置写入、选品解耦与统一定价入口

#### T05：实现模板草稿、发布与版本查询 `[供应链后端]` `前置：T02、T03、T04` `节点 1`

**2026-11-26 自动化验收通过。** 两种录入模式共用版本校验，模板可按归属读取当前发布版、草稿和历史发布版。旧区域表对应的管理端入口和选品隐式写入已退役。新版多区试算由 T10 接入。定向单测与架构门禁 181/181、真实 MySQL 集成与 HTTP 契约 15/15 通过；验收用例、执行状态与遗留发现见 [T05 联调与验收记录](../../集成测试.md#movie-pricing-t05-verify)。

**2026-11-27 验收问题复验通过。** 模板详情、列表和版本查询支持读取下架选品与停用归属的配置档案。项目商品分页可显示停用项目或采购商的模板摘要。规则编译和税率查询在取锁前完成，写入日志在提交后记录，T04 的具体校验原因可从 HTTP 响应读取。本机独立 MySQL 8.0.46 复验的定向 Surefire 202 项、Failsafe 59 项均通过。[复验证据](../../集成测试.md#movie-pricing-t05-verify)

**2026-11-27 遗留门禁复验通过。** 路由商品查询权限契约已补齐，`1050001201` 文案与设计一致，真实 MySQL 用例验证陈旧保存保留草稿和当前发布版本。[补充复验记录](../../集成测试.md#movie-pricing-t05-followup-verify)

**2026-11-27 首次独立验收暂未通过。** 当时 200 项定向用例通过。追加验证复现项目选品下架后仍能完成并发发布、访问日志包含草稿规则正文、超长模板名称掩盖陈旧版本冲突三项问题。[复现步骤与预期](../../集成测试.md#movie-pricing-t05-independent-acceptance)

**2026-11-27 修复后定向复验通过。** MySQL 集成测试 13/13、管理端 HTTP 契约测试 9/9 通过，供应链与网关的访问日志回归通过。 [复验记录](../../集成测试.md#movie-pricing-t05-transaction-verify)

- **目标**：让运营可以在后台独立配置采购商或项目的电影可选模板（编辑可视化条件组或手写表达式），草稿不影响线上价格，发布带版本号校验防止多人互盖。
- **涉及范围**：[MoviePricingService.java](../../../aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/tradecore/catalog/movie/MoviePricingService.java)、电影场景适配代码（`tradecore.catalog.movie`）；详见业务方案 §2.1–§2.3、§6。
- **具体工作**：
  - [x] **复用 T03 因子目录和确定性编译器**：VISUAL 原稿和三式同事务写入，发布时重新编译并校验；手写模式只收三式。拒绝脚本覆盖、错型、未知字段或无效版本，历史版本按原稿回显。
  - [x] **统一保存与发布校验**：VISUAL 和 EXPRESSION 都走 `T03` 校验；保存草稿和正式发布都检查条件、分销价、销售价、服务费、利润隐藏、税务（附属配置使用 `T04` 的动态场景纯金额校验组件，固化启用字典当时的税率编码及标签，回显至发布、试算及成交摘要，不再依赖标准定价 `GenericPricingCalculator`）以及同版本内规则编码和优先级唯一。
  - [x] **本地事务发布与并发防覆盖**：在供应链本地事务 `supplyChainTransactionManager` 内校验归属和 `expectedVersion`，生成不可变的新版本并切换生效指针；去掉旧版“必须先有采购商模板 / 必须配全国规则”的硬限制。
  - [x] **提供按归属读版本接口**：支持按模板归属读当前生效版本或指定草稿（项目模板和采购商模板之间怎么选，归 `T07` 管）。
- **怎么算完成**：
  - 项目没有采购商模板也能直接新建并发布专属模板；同一城市可以配多条不同优先级的规则（如不同张数、指定影院/影片）；全国 `true` 规则不是必填项，配了必须放最后；允许发布空规则集。
  - 保存草稿不改变线上生效价。陈旧的 `expectedVersion` 保存返回 `1050001201`，保留最新草稿和当前发布版本。两人同时发布只有一个成功，另一个提示刷新重试。以前发布过的旧版本脚本和参数可以完整还原查看。

---

#### T06：实现项目商品基础公式管理 `[供应链后端]` `前置：T02、T04` `节点 1`

**2026-11-27 后端独立验收通过。** 快慢票按 listing 建档、不可变版本追加与生效指针切换已在真实 MySQL 8.0.46 独占空库通过 **6/6** 集成用例；共享夹具三个使用方复跑 **13/13 + 9/9 + 3/3**；定向单测与架构门禁（版本错误文案 116/116、架构 34/34、金额 32/32、规则引擎 67/67+15/15、文本条件 39/39、Liquibase 4/4、金额边界 3/3、引擎装配 1/1）全部通过，失败、错误、跳过均为 0。全量单测 2954 项仅 `RoutingPolicyPublicationSuccessorTest` 因本机无 Docker 报错，与本任务无关。实机联调随 `T10`、前端联调随 `T12`。 [T06 验收记录](../../集成测试.md#movie-pricing-t06-verify)

- **目标**：让项目下的每一条电影商品（快票、慢票分开）都能独立维护和升级自己的实时基础公式，改基础公式不影响电影模板，也不碰普通标品的字段。
- **涉及范围**：`tradecore.catalog.movie` 下的基础公式服务；详见业务方案 §2.1、§3.1、§7.1–§7.2。
- **具体工作**：
  - [x] **按 `listing` 读写基础公式**：接收项目、商品 `listing`、分销/销售两套市场价公式（或显式 `DIRECT_MARKET_PRICE`）、服务费、利润隐藏、税务和 `expectedVersion`。
  - [x] **校验并生成新版本**：在供应链本地事务里校验项目归属、`listing` 有效性和配置完整性（使用 `T04` 动态场景纯金额校验与配置模型，不修改或依赖标准定价 `GenericPricingCalculator` 计算逻辑），保存后生成新的不可变公式版本并切换当前指针。
  - [x] **开放查询给下游复用**：向 `T07`（算价）、`T08`（项目商品列表）、`T10`（管理接口）提供当前公式和版本号；还没配置时明确返回“未配置”，绝不用 0 元或默认折扣兜底。
- **怎么算完成**：
  - 同一个项目的快票和慢票能各自配不同的基础公式；传错项目、传失效 `listing` 或版本号过期都会被拒绝。
  - 改完基础公式后，电影模板的版本指针原封不动；不往商品表回写静态场次价格，也不混用标品的价格版本字段 `sc_project_listing.current_version_id`。

---

#### T07：实现唯一的电影定价决策入口 `[供应链后端]` `前置：T03–T06` `节点 1`

- **目标**：把“查商品 → 选模板 → 场次级唯一匹配 → 逐区套公式算金额与汇总”收口成一个唯一入口；后台试算（`T10`）、线上场次列表（`T11`）和以后下单（`H01`）全调它，保证到处算出来是一个价。
- **涉及范围**：`tradecore.catalog.movie` 统一定价服务；详见业务方案 §2.2、§4.2、§6。
- **具体工作**：
  - [ ] **校验作用域与商品**：项目按可信身份解析有效 listing；采购商独立试算按 `buyerId + platformSpuId + platformSkuCode` 校验有效分销商品，无需项目或 listing。
  - [ ] **选定唯一模板版本**：项目正式取价按“项目已发布模板 → 否则采购商同 SPU 已发布模板”选一次（草稿不算）；整个算价过程固定用这份已发布只读版本，中途有人发新版也不会串版本。 采购商独立试算只解析本采购商同 SPU 模板，显式指定草稿时校验版本归属。
  - [ ] **串联唯一规则匹配与逐区求值**：
    - 选到了模板 → 调 `T03` 用场次/订单级条件按优先级匹配出**唯一 1 条规则**，将它的 5 项配置套用到本次所有价格区；如果全没命中（包括空模板）→ 项目作用域直接走 `T06` 项目基础公式（兜底原因记 `NO_RULE_MATCH`），**绝不再退回去找采购商模板**。 BUYER 独立试算返回未定价并保留所选版本。
    - 没选到模板 → 项目使用 `T06` 基础公式；采购商独立试算以 `code=0` 返回 `UNPRICED / NONE`。两者原因均为 `NO_EFFECTIVE_TEMPLATE`。
    - 遇到版本指向异常、归属不符或表达式执行出错 → **直接明确报错**，绝不当作未命中偷偷走基础公式。
  - [ ] **完成金额汇总与结果封装**：调 `T04` 算出各区单价、利润隐藏状态及整单汇总金额，写入结果 `PricingArtifact`（带来源 `PROJECT_TEMPLATE / BUYER_TEMPLATE / PROJECT_FORMULA`、选中的模板版本，以及真正用到基础公式时的公式版本），再按 `ExplainMode` 决定是否附上过程明细。
  - [ ] **提供只读来源查询**：给商品列表（`T08`）和管理端状态页（`T10`）复用，保证页面看到的“当前生效来源”和实际算价一致。
- **怎么算完成**：
  - 测全 5 种情况：项目只有草稿（仍用采购商模板） / 项目发了空模板（走项目公式） / 项目模板没命中但采购商模板能命中（仍走项目公式） / 没配基础公式但模板命中（正常出价） / 模板和基础公式都没配（明确返回不可用）。
  - 测通跨区下单（0 区 2 张 + 1 区 1 张 = 3 张）按总张数唯一命中 1 条规则、整单只算一次服务费；验证异常报错不兜底、并发发布不串版本。

---

#### T08：解除选品对采购商模板的强制依赖 `[供应链后端]` `前置：T06、T07` `节点 1`

- **目标**：去掉老系统“没建采购商全国模板就不让选电影商品”的卡点，允许先选品后配价或选品时顺手填基础公式，直接删除“选品时偷偷自动发全国模板”的旧代码。
- **涉及范围**：[BuyerProductSelectionBatchTransactionalWorker.java](../../../aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/tradecore/catalog/application/BuyerProductSelectionBatchTransactionalWorker.java)、[ProjectListingCommandService.java](../../../aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/tradecore/catalog/application/ProjectListingCommandService.java)、[ProjectListingQueryService.java](../../../aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/tradecore/catalog/application/ProjectListingQueryService.java)；详见业务方案 §2.2、§8。
- **具体工作**：
  - [ ] **放开电影选品准入（严守标品零侵入）**：仅修改既有电影 `isMovieSku` 隔离分支及电影专属可选字段 `movieBasePricing`，严禁修改卡券/标品分支的选品、定价与锁序逻辑；采购商选品和项目选电影商品时，不再强制检查是否已有采购商全国模板。
  - [ ] **支持选品时可选填基础公式**：项目选电影品可以只建 `listing`，也可以一起传完整的 `movieBasePricing`，在同一个事务里调 `T06` 存好基础公式。
  - [ ] **直接删掉隐式发模板逻辑**：采购商选品和项目选品均删除行内改价隐式发布全国模板的代码（以后只有 `T05` 能发布模板）。
  - [ ] **补全项目商品列表状态**：列表里清晰展示每个电影商品是“未配基础公式”、“无生效模板”还是“当前生效的真实来源”。
- **怎么算完成**：
  - 真实 MySQL 集成测试跑通：无模板选品、重复选品防重、选品附带基础公式报错时整批一起回滚、普通标品和电影商品混在同一批提交。
  - 含电影的项目批次先锁采购商，再锁项目并重读归属与分销商品状态，随后才拿整批标品 SKU 根锁、listing 锁及可选基础公式锁。归属变化时整批回滚。

---

### 阶段三：真实供给接入、管理端接口与前端改造

#### T09：电影服务提供各分区的真实市场价与成本 `[电影服务后端]` `前置：T01 内部 RPC 约定` `节点 2`

- [ ] **统一评分投影**：批量主数据装配器将原 score 为 null 或 <=0 的情况映射为 filmScore=null，两个内部 RPC 同口径返回。覆盖默认 0.0、显式 0、负数、缺字段及合法正评分，JSON 不省略未知键。

- [ ] 在电影进程复用一套场次装配器，两条内部 RPC 同层透传 11 个可空宽事实。按页批量补齐城市/影院/影片，核对 LX 多账号、候选冲突、午夜与周末、缺关联与数据错误；供给价格保持候选/分区内同源。同场多 LX 账号分别返回“国语2D”和“国语3D”时，两条 RPC 均返回 `versionType=null`。按详细设计 §7.2 共用场景分别验证 VISUAL 单条件未命中和手写表达式各自的求值结果，供 `T09`/`T11`/`H01` 复用。

- **目标**：让电影服务通过内部 RPC，把当前页每个场次下各价格区（或无分区场次顶层）的真实市场价和供应成本批量传给供应链服务，确保市场价和成本来自同一个供应商。
- **涉及范围**：[MovieBrowseDTO.java](../../../aifuli-module-movie-api/src/main/java/com/aifuli/module/movie/api/dto/MovieBrowseDTO.java)、[SupplierMovieData.java](../../../aifuli-module-movie-server/src/main/java/com/aifuli/module/movie/integration/supplier/SupplierMovieData.java)、[LxMovieSupplyClient.java](../../../aifuli-module-movie-server/src/main/java/com/aifuli/module/movie/integration/supplier/lx/LxMovieSupplyClient.java)；详见业务方案 §4.1。
- **具体工作**：
  - [ ] **落实 LX 分区与顶层价取值规则**：有 `schedule_area` 时提取每个分区的 `area`、`original_price`（市场价）与含税 `price`（供应成本）；`schedule_area` 为空时取场次顶层 `original_price`（`netPrice`）与含税 `price`（`minSettlementPrice`）；选座查价若 `schedule_area` 非空却找不到指定 `area`，明确返回数据异常 / 不可售。
  - [ ] **定义内部价格数据 DTO 与批量 RPC**：在 `aifuli-module-movie-api` 新建专供内部算价的 DTO（包含城市/影院/影片标准编码、供应商/场次/分区标识、同供应商的市场价和成本），与公开浏览 DTO 隔离；供应链通过显式注册的 Feign 调用，两服务不跨库查表。
  - [ ] **按页返回 LX 快票分区**：两个内部价格 RPC 均接收供应链构造的 `ticketType="FAST"`，电影服务在当前有效供给中限定 `channel=lx`，按账号、版本、排期返回同源分区对，排除 JC、JY。
- **怎么算完成**：
  - 用真实 LX 报文验证有分区、无分区、指定座位 `area` 缺失、同场多 LX 候选（含 `versionType` 为“国语2D”与“国语3D”时两 RPC 同置 `versionType=null`）和混有更低 JC/JY 价格。只有有效且同源的 LX 快票分区可参与项目出价。
  - 原来公开查询按最低 `netPrice` 算出的 `standardSalePriceYuan` 含义保持不变（项目规则算价和项目起价由 `T11` 调 `T07` 产出）。

---

#### T10：接通管理端配置与试算接口 `[供应链后端]` `前置：T05–T07` `节点 1`

- [ ] **模拟评分与真实口径一致**：MoviePreviewFactLoader 严格解码评分，将非正值归一为 null，TRACE 回显归一化事实；以 filmScore LT 7.0 验证 null/0/0.0/-1 不命中、6.9 命中、7.0/8.5 不命中。

- [ ] 实现 GET /factors（10 键全量返回，含四个编码因子的 `control=REMOTE_SELECT` 与 `lookupType=CITY/CINEMA/FILM/MOVIE_SKU`）与互斥草稿请求/完整规则回显；为 `MOVIE_SKU` 提供受 `MOVIE_PRICING_QUERY_EXPRESSION` 保护、仅返回电影 SKU `skuCode/skuName` 的 `GET /supply-chain/movie/pricing/lookups/movie-skus`，为 `CITY/CINEMA/FILM` 提供带 `@PreAuthorize` 的管理端只读搜索选单（经显式电影 RPC）；模拟宽事实归一化、上海星期与周末一致性、整单张数推导和 TRACE 均按 §7.1，显式草稿试算不污染已发布版本。

- **目标**：把模板管理、项目基础公式和后台试算接口开放给管理端前端，直接删除旧版 `/national` 写接口，运营配完规则马上就能在线试算看过程。
- **涉及范围**：[MoviePricingAdminController.java](../../../aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/interfaceapi/admin/MoviePricingAdminController.java)、[MoviePricingModels.java](../../../aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/tradecore/catalog/movie/MoviePricingModels.java)、新增 `MoviePreviewFactLoader`；详见业务方案 §2.3、§8。
- **具体工作**：
  - [ ] **升级模板接口并直接删除旧 `/national` 接口**：沿用 `/supply-chain/movie/pricing` 前缀，升级模板列表、详情、草稿保存、发布接口以支持条件树原稿、手写及固化表达式；补上按项目与 SPU 查生效模板状态的接口；开发阶段直接删除旧 `/national` 写入口。
  - [ ] **新增项目基础公式接口**：新增 `GET/PUT /supply-chain/movie/pricing/projects/{projectCode}/products/{listingCode}/pricing`，按项目和 `listing` 读写基础公式。
  - [ ] **升级 `/preview` 试算接口**：通过 `MoviePreviewFactLoader` 校验运营填的模拟数据（支持单区及跨区多座位模拟）后调 `T07`（使用 `ExplainMode.TRACE`），返回最终来源、版本号、每条规则的跳过/命中过程、实际参数、原始单价、金额明细和逐区利润判断原因。
  - [ ] **补全权限控制**：所有新增和改动接口都配上对应的 `@PreAuthorize` 权限注解。
- **怎么算完成**：
  - 采购商无项目时按本采购商有效分销商品试算。无生效模板返回 `NO_EFFECTIVE_TEMPLATE / BUYER_NO_EFFECTIVE_TEMPLATE`；有模板但未命中返回 `NO_RULE_MATCH / BUYER_TEMPLATE_NO_RULE_MATCH`。两者均为 `code=0`、`UNPRICED / NONE`。
  - 拿草稿试算绝不影响正式生效版本；跑通 `MoviePricingAdminContractTest`，核对元/分单位转换、权限拦截、并发冲突和试算返回字段。 对照 `GET /factors` 因子元数据构造 A-2 草稿；运行时除零须返回 `code=1050001196, data=null`。

---

#### T11：场次列表接入真实项目起价 `[供应链后端]` `前置：T07–T09` `节点 2`

- [ ] **冻结前复检评分**：MovieRealFactLoader 复用评分归一化契约，兼容旧 RPC 传来的非正数，按场次冻结 null 或合法正评分再匹配规则。

- [ ] 同一 showGroupId 共享一次场次事实与唯一条件命中，列表 quantity=1，各候选逐区使用其各自价格；对外仍只回既有公开投影和项目起价。

- **目标**：让消费端查影院排期和影片场次列表时，能看到按该项目真实规则算出来的“最低可售项目单价”，并且严防成本、规则和计算过程泄露到外部接口。
- **涉及范围**：[MovieBrowseForwardService.java](../../../aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/integration/movie/MovieBrowseForwardService.java)、公开场次接口、新增 `MovieRealFactLoader`；详见业务方案 §4.2–§4.3。
- **具体工作**：
  - [ ] **两个公开入口补传服务 SKU**：影院排期和影片场次入口都要接收 `platformSkuCode`，结合项目身份校验出唯一有效的快票或慢票商品。 供应链按可信 SKU 的 SPU 与配置的 LX 快票 SPU 匹配，只有快票进入价格事实查询；慢票保留分页记录，项目起价为空。
  - [ ] **分页批量算价取最低可售起价**：只算当前页场次，以 `quantity=1` 批量调 `T09` 拿到有效 LX 快票供给各分区的价格事实，复用本次选好的模板/基础公式快照，经 `MovieRealFactLoader` 调 `T07`（使用 `ExplainMode.NONE`）——每个场次先定出唯一规则，再逐区算单票价与利润隐藏，取**所有可售分区里的最低项目销售单价**作为场次起价。
  - [ ] **返回脱敏展示字段**：新增明确的项目起价和定价状态字段；原有的 `standardSalePriceYuan` 保持原义不变；只把结果里允许外部展示的字段返回给前端。
- **怎么算完成**：
  - 跑通 §四“样例 B（列表起价）”：0 区可售算出 59.00 元、1 区可售算出 78.00 元，列表显示 **59.00 元起**；当 0 区利润不足触发隐藏时，自动改显示可售的 1 区 **78.00 元起**；全部分区都不可售时返回约定状态。
  - 同一组真实场次数据下，列表算出的单票价和 `T10` 后台试算一模一样；外部请求里就算私自传了价格参数也完全不起作用。
  - 跑通 `ProjectMovieBrowseHttpContractTest`，覆盖两个入口、快慢票隔离，并断言响应里绝不出现供应成本、规则表达式、利润率和计算过程明细。

---

#### T12：管理端页面与消费端调用改造 `[前端 / 消费方]` `前置：接口约定 T01；联调 T08/T10/T11` `节点 3`

- [ ] 由因子目录渲染条件组、类型化运算符及多选、独立分销/销售公式；依据 `control=REMOTE_SELECT` 与 `lookupType`（`CITY/CINEMA/FILM/MOVIE_SKU`）挂载对应远程搜索选择器（支持单选与 `IN/NOT_IN` 多选，选中后仅提交标准编码，不在前端按字段名硬编码分支）。支持实时预览、快捷填充、末位兜底、手写模式、宽字段试算和草稿/历史完整回显；本轮 HTML 仅作交互参照。

- **目标**：把管理端后台页面和真实消费端调用方一步到位切到新接口，删掉旧 `/national` 和行内写模板调用，让运营走顺整套选品、配价、试算流程。
- **涉及范围**：管理端前端实际仓库 `/Users/mac/codespace/supplychainhubweb`（旧路径已停用；写本清单时当前环境未能直接核查该目录，开工前先在该仓核对实际路由、组件和请求封装）。
- **具体工作**：
  - [ ] **改采购商选品页**：去掉“必须先建电影模板”的拦截提示，删掉行内定价偷偷发模板的调用。
  - [ ] **改项目商品页**：把“编辑基础公式”和“查看/进入可选模板”清晰分开，展示未配置、无生效模板或实际生效来源。
  - [ ] **改电影定价模板页**：支持按优先级排多条规则、两层 AND/OR 条件组与两项单票公式和直接写表达式（提示条件不支持价格区间）、保存草稿与发布，并在试算区展示每条规则的命中/跳过解释，删掉旧 `/national` 页面入口。
  - [ ] **改真实场次消费端**：清点所有查排期/场次列表的消费端，补传 `platformSkuCode`，改用新增的项目起价和定价状态展示。
- **怎么算完成**：
  - 联调环境完整走通：**无模板选品 → 填基础公式 → 发布例外规则 → 在线试算看解释 → 场次列表看项目起价**。
  - 确认全仓库前端代码里不再残留旧 `/national` 和电影行内写模板调用。

---

### 阶段四：全链路验收、自动化门禁与性能测试

#### T13：全链路验收、自动化门禁与性能测试 `[研发 / 测试]` `前置：T08、T10–T12` `节点 3`

- **目标**：把核心业务场景、供应链 4 类自动化测试和真实分页压测全部跑绿留证，确认功能准、性能稳、无泄密，即可直接交付上线（开发阶段直接交付当前唯一版本，不做历史存量迁移与回退演练）。
- **涉及范围**：[集成测试.md](../../集成测试.md) 及供应链模块测试套件；详见业务方案 §9.3、§10。
- **具体工作**：
  - [ ] **跑通核心业务情景**：用 §四“样例 A（北京快票 151.50 → 157.56 元）”和“样例 B（列表起价 59.00 元 & 跨区 3 张 190.89 元）”端到端验证，同时覆盖并发发布冲突、算价过程版本隔离、条件禁止价格变量校验、公开字段脱敏、浏览与试算不写成交记录。
  - [ ] **跑齐供应链四类自动化门禁**：依次跑通纯逻辑单测 `*Test`、真实 MySQL/Liquibase/事务集成测试 `*IntegrationTest`（Maven profile `supply-chain-integration`，含 `MoviePricingServiceIntegrationTest`、`MoviePricingSchemaIntegrationTest`）、接口契约测试 `*ContractTest`（含 `MoviePricingAdminContractTest`、`ProjectMovieBrowseHttpContractTest`）和架构测试 `SupplyChainModuleArchitectureTest`（含 `pricingRuleKernelIsPure` 与 `standardPricingDoesNotDependOnRuleKernel` 双向隔离门禁）。
  - [ ] **实测性能与内存开销**：测出冷解析、预热后单条执行、多规则匹配及当前页多区批算的 P95/P99 耗时和内存，对比 `ExplainMode.NONE` 和 `TRACE` 的差异（只认实测数据，不抄官方宣传指标）。
  - [ ] **沉淀联调验收记录**：在 [集成测试.md](../../集成测试.md) 分开记录配置检查、自动化测试结果、实机供给联调和前端联调结果。
- **怎么算完成**：
  - 供应链四类自动化门禁全部通过，无跳过；分页算价耗时和内存符合预期；集成测试文档留证齐全；编译、构建和环境部署按当次明确授权推进。

---

### 阶段五：下游交易侧接入（独立排期）

#### H01：选座复算与下单价格快照接入 `[电影交易工程]` `前置：T07、T09` `交易接入`

- **目标**：让选座和下单流程接入这套定价引擎，支持跨价格区选座按整单总张数实时重算，下单前再核对一次价格并把成交依据存死在订单里，以后运营改价绝不影响已成交订单。
- **涉及范围**：电影交易与订单工程，落库字段对齐 [2026-09-17-movie-order-storage-design.md](../specs/2026-09-17-movie-order-storage-design.md)；详见业务方案 §4.3、§6、§7.2。
- **具体工作**：
  - [ ] **定价侧交付接入文档与样例**：给交易工程提供 `ExplainMode.SUMMARY` 模式输出和完整样例，包含真实服务 SPU/SKU、项目、场次与各选中分区明细、整单总张数、市场价/成本基数、唯一命中的定价来源/版本号/规则编码、各区分销/销售单价、整单小计、唯一整单服务费、可售状态和税务快照。 `artifact.orderContext` 必填 `projectId / showGroupId / showTime`；以报价时的鉴权身份及精确核价 RPC 校对后随单冻结。
  - [ ] **对齐订单落库字段**：按电影订单存储设计逐项对应报价和订单快照字段，不另建一套独立报价账本。
  - [ ] **交易侧接入跨区复算与防静默变价**：选座后（含跨价格区）按整单总张数和各座位的真实分区重新算价；建单前再次验座验价，发现金额和用户确认的不一致时提示重新确认，绝不静默按新价下单。
- **怎么算完成**：
  - 换座位区、跨区混选或改张数时，按整单总张数统一命中唯一 1 条规则并实时重算（参考 §四“样例 B”）；变价时能正常拦住并提示用户重新确认。
  - 已受理订单完整保留当时的价格与规则快照；之后改模板、取消订单、出票失败或退款都按原订单快照处理，绝不用最新模板重算（锁座、出票、退款执行和供应商路由归交易侧任务负责）。

---

## 四、标准验收样例

前后端、测试和业务对账时，统一直接用下面这两组数字核对：

### 样例 A：北京快票调张数门槛（对应业务方案 §2.3、§5.2）

- **配置前提**：项目选了快票，基础公式为分销 `市场价 × 0.92 + 1`、销售 `市场价 × 0.95 + 2`；项目专属模板有一条 `BJ_MULTI_TICKET`（`priority=10`，条件 `(cityCode == "110100" && quantity >= 2)`（v2 的门槛为 3），分销 `市场价 × 0.85 + 2`、销售 `市场价 × 0.90 + 3`）；附属配置统一为服务费 1%、分销利润隐藏阈值 0%、不含税 `NON_TAXABLE`。
- **场次数据**：北京（`110100`）、同价格区市场价 **80.00 元**、供应成本 **60.00 元**、买 **2 张票**（假设其他规则都不命中）。

| 操作阶段 | 最终命中来源 | 分销单价 | 销售单价 | 销售小计（2张） | 整单服务费（1%） | 销售侧合计 |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 1. 门槛 **满 2 张** 已发布 | `PROJECT_TEMPLATE / BJ_MULTI_TICKET` | 70.00 | 75.00 | 150.00 | 1.50 | **151.50 元** |
| 2. 门槛改 **满 3 张** 只存草稿 | 仍走旧版本 `BJ_MULTI_TICKET` | 70.00 | 75.00 | 150.00 | 1.50 | **151.50 元**（草稿不生效） |
| 3. 门槛 **满 3 张** 正式发布 | `PROJECT_FORMULA / NO_RULE_MATCH` | 74.60 | 78.00 | 156.00 | 1.56 | **157.56 元**（保留所选模板版本 + 项目公式版本） |

### 样例 B：双分区列表起价 & 跨价格区买 3 张下单（对应业务方案 §4.2）

- **配置前提**：沿用样例 A 的基础公式与规则 `BJ_MULTI_TICKET`（已发布为 **满 3 张** 生效），某北京非合作影院场次有两个价格区：
  - **0 区（普通座）**：市场价 **60.00 元**、供应成本 **45.00 元**；
  - **1 区（VIP 座）**：市场价 **80.00 元**、供应成本 **60.00 元**。
- **场景 1（场次列表展示，`quantity = 1`）**：
  - 未满 3 张，整场统一走**项目基础公式**：0 区销售单价 **59.00 元**（分销 56.20 > 45.00，可售），1 区销售单价 **78.00 元**（分销 74.60 > 60.00，可售）。
  - 列表展示最低可售起价：**59.00 元起**（若 0 区因利润不足触发隐藏，则列表自动取可售的 1 区 **78.00 元起**）。
- **场景 2（跨价格区下单：0 区 2 张 + 1 区 1 张，整单 `quantity = 3`）**：
  - 按整单总张数 `3` 统一命中**唯一规则 `BJ_MULTI_TICKET`**：
    - 0 区（2 张）：分销单价 53.00（小计 106.00）、销售单价 57.00（小计 114.00）；
    - 1 区（1 张）：分销单价 70.00（小计 70.00）、销售单价 75.00（小计 75.00）；
  - 整单汇总：分销小计 **176.00 元**、销售小计 **189.00 元**、按该唯一规则算一次整单服务费（1%）**1.89 元** → 销售侧合计 **190.89 元**。
