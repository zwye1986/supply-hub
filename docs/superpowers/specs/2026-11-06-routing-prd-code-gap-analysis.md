# 订单路由 PRD 与现有实现差距分析（虚拟卡券/直充范围）

- 日期：2026-11-06
- PRD 来源：《供应链中台管理系统一期产品需求文档（PRD）》 https://la68k5nwvi7.feishu.cn/docx/OFFvdEGvAoDFsNxWjHncqlusnHb
- 代码基点：`d55c41e4`（分支 `dev-1106-routing-rules`，与 `dev` 同基点）
- 性质：差距分析文档，作为后续详细设计修订与排期的输入；不含实现方案。

## 1. 范围与裁定

### 1.1 范围划定（用户 2026-11-06 确认）

本文讨论的订单路由**仅覆盖虚拟卡券/直充类商品履约场景**，即现有代码中 `RoutingType.STANDARD_PRODUCT` + `ORDER_TYPE_CARD`（数量恒为 1）的形态。

**明确排除**（不计入差距）：

- 点餐/大润发/淘宝闪购的下单前路由；
- 京东/唯品会/权益商品/电影的下单后路由；
- 「支付成功才触发路由」——虚拟卡券/直充走项目受理 + 冻结报价驱动，无终端用户支付环节；
- O2O/INSTORE 渠道订单（现有代码明确不走标准路由）；
- PRD 中单笔 ≤200ms、并发 ≥100 QPS、准确率 ≥99.5% 等性能指标（本期不作要求，仅参考）。

### 1.2 PRD 文档不一致处的用户裁定

| 争议点 | 裁定 |
| --- | --- |
| 优先级数量 | 以正文为准：**3 个**（稳定/价格/综合排序，拖拽排序） |
| 规则重复校验维度 | 以实际列举为准：**5 个**（分销商、项目、商品类型、商品、供应商） |

## 2. PRD 定稿要点（对照基准）

1. **规则配置**：四维（分销商+项目+商品类型+供应商）+ 适用商品；路由模式=自动路由/固定供应商（固定须唯一主供应商，不走规则）；指定供应商须 ≥2；3 个优先级；综合权重（稳定性/价格/时效，0-100）三项之和必须 =100%，全规则共享，改一处同步全部；规则名称唯一 ≤50 字符；系统预置全局默认规则不可删除仅可编辑；生效优先级：部分 > 全局；停用规则不参与路由、启用立即生效；重复校验：5 维组合与启用规则完全相同则拦截，停用规则允许重复。
2. **评分来源**：SKU×供应商维度的稳定性/时效性评分（0-100），供应商管理-合作商品-履约能力与商品管理-商品列表-履约能力两处读写、数据同步。
3. **执行引擎**：递进式匹配：四维组合 → 分销商+商品类型 → 项目+商品类型 → 商品类型 → 全局默认；供应商过滤：暂停合作、黑名单（均不参与路由且前端不可见）、供货上限跳过、可售商品类型匹配、配送区域覆盖；规则未启用 → 订单失败；排序：第 1 优先级取前 N₁ → 第 2 优先级取 N₂（<N₁）→ 第 3 优先级取第 1 名；三级后无可用供应商 → 订单失败；评分与供应价全一致时选更新时间最新的合作正常供应商。
4. **综合得分**：综合得分 = 稳定性评分×稳定性权重 + 价格得分×价格权重 + 时效评分×时效权重；价格得分 =（最高供应价−当前供应价）÷（最高−最低）×100，最低价 100、最高价 0，价格全同均按 100；官方算例 B 89 > A 75 > C 49。
5. **路由记录**：汇总（商品名称、路由状态、尝试次数如「3次（失败2次）」红标、最终供应商、供应商订单号、累计耗时精确 0.1s）+ 步骤详情（供应商、结果、时间戳、供应价、分配数量、失败原因、备注、请求/响应 JSON 折叠展开）+ 失败原因枚举（API 超时 >3s、价格高于路由阈值、库存不足、供应商拒单、接口返回异常）；保留 ≥6 个月，超期归档冷存储；处理中/成功/失败状态才展示入口。
6. **订单联动**：候选供应商按优先级依次尝试、自动降级，全部失败 → 订单失败；平台订单:供应商订单 = 1:N，三种订单编号建立映射；供应商订单状态实时同步平台订单；一键补发、退款、售后本期不做。
7. **外围**：分销商详情/项目详情有只读「路由配置」标签页回显命中的启用规则（多分销商规则只展示当前分销商）。

## 3. 现有实现代码地图

| 模块 | 关键位置 |
| --- | --- |
| 规则配置（管理端写） | `routing/application/RoutingRuleAdminCommandService.java`、`RoutingRuleSaveSupport.java`、`RoutingRuleAdminQueryService.java`、`RoutingPolicyPublicationService.java`（后继版本发布） |
| 范围层级/枚举 | `routing/application/RoutingRuleScopeTier.java`、`routing/domain/RoutingStrategy.java`、`RoutingRuleRouteMode.java`、`RoutingRuleStatus.java`、`RoutingDecisionStatus.java` |
| 执行引擎 | `routing/domain/SupplierRoutingEngine.java`（三级比较器链）、`routing/application/SupplierRoutingApplicationService.java`（候选过滤与逐层匹配） |
| 评分来源 | `tradecore/supply/dal/dataobject/SupplierOfferDO.java`（stabilityScore/timelinessScore 身份列）、`OfferFulfillmentScoreService`；`SupplierAdminController` 录入、`ProductAdminController` 履约能力弹窗读取 |
| 路由记录 | `border/fulfillment/dal/dataobject/SupplierRoutingRoundDO.java`、`SupplierRoutingRecordDO.java`；管理端查询 `border/order/application/OrderAdminQueryService.getRoutingRecords` |
| 触发点 | `border/fulfillment/application/FulfillmentAcceptanceLifecycle.java`（项目受理事务内同步路由，冻结报价驱动） |

分层约束由 `SupplyChainModuleArchitectureTest` 强制（routing.domain 不得依赖 Spring/MyBatis 等），任何补齐实现不得违反。

## 4. 逐项对比结论

### 4.1 一致项（无需改动）

| PRD 要求 | 实现情况 |
| --- | --- |
| 路由模式 自动/固定；固定须唯一主供应商 | AUTO/FIXED，FIXED 单主供应商不走策略 |
| 指定供应商 ≥2 | AUTO+SPECIFIED 强制 ≥2 且互异 |
| 3 个优先级（稳定/价格/综合，拖拽排序） | `priorities` 恰为 STABLE/PRICE/COMPOSITE 全出现、有序、互异 |
| 综合权重和=100%、全规则共享 | policy 级存储，和=100 校验，全局共享（缺省 40/30/30） |
| 规则名称唯一（启用集内）；停用允许重复 | 启用集内唯一校验，停用不参与唯一性 |
| 生效优先级 部分 > 全局 | 七级 tier 优先级排序，全局兜底 |
| 停用不参与路由、启用即生效 | 停用跳过；变更走后继版本发布，发布即生效（版本化实现，非原地 UPDATE） |
| 评分来源两处同步 | 评分挂 offer 身份列单数据源，供应商管理录入、商品管理弹窗读同一数据 |
| 过滤：暂停合作、黑名单（前端不可见） | `SupplierStatus != ACTIVE` 淘汰；商品列表筛选排除暂停/黑名单/归档供应商 |
| 过滤：供货上限跳过 | 自然日配额 `DAILY_QUOTA_EXCEEDED` |
| 过滤：配送区域覆盖 | `SupplierDeliveryRegionCoverage.covers` |
| 规则未启用 → 订单失败 | `NO_MATCHED_RULE` → 拒单 |
| 兜底：无可用供应商 → 订单失败 | `NO_ELIGIBLE_CANDIDATE` → 拒单 |
| 综合得分算法与价格得分归一化 | 与 PRD 公式逐项一致；价格全同记 100；官方算例 B89>A75>C49 可复算验证 |
| 平台订单:供应商订单 1:N、编号映射 | A 单→B 单（`attemptBOrderId`）映射 |
| 供应商订单状态实时同步平台订单 | `SupplierOrderLifecycle` + 回调体系 |
| 一键补发/退款/售后不做 | 未实现 |

### 4.2 差距项（本节为需排期/确认的全部缺口）

| 编号 | 差距 | 现状细节 | 性质 |
| --- | --- | --- | --- |
| G1 | 无「适用商品」维度 | 规则范围仅四维（分销商/项目/商品类型/供应商），无 SKU/商品级范围；导致 PRD 5 维重复校验在代码中只有 4 维；匹配层级亦无商品维度 | 功能缺失（保存校验、层级、DDL 全链） |
| G2 | N₁/N₂ 逐轮截断未实现 | 引擎为三级比较器链式全排序后取首个合格候选；`SupplierRoutingEngine` 留有 TODO，N₁/N₂ 语义（第1优先级取前 N₁ → 第2取 N₂ → 第3取第1名）未落地 | 功能缺失（引擎已留位） |
| G3 | 同分兜底未按「更新时间最新」 | tie-break 为 candidatePriority → supplierCode → offerId，非「评分与供应价全一致时选更新时间最新的合作正常供应商」 | 行为差异 |
| G4 | 规则名称长度 128 vs PRD 50 | `NAME_MAX_LENGTH=128` | 参数差异（单行修改 + 前端约束） |
| G5 | 路由记录四项缺口 | ① 无累计耗时字段（round 仅 `computedAt` 单时间戳）；② 无请求/响应 JSON 报文存储（华昇侧仅摘要：httpStatus/durationMs/字节数）；③ 失败原因未归一为 PRD 5 枚举（超时>3s/价格超阈值/库存不足/拒单/接口异常，现有 `REJECT_*` 与 B 单失败分类分散）；④ 无 ≥6 个月保留与归档冷存储机制 | 功能缺失（四项独立可拆） |
| G6 | 分销商/项目详情路由配置回显缺失 | 管理端无只读「路由配置」查询端点（BuyerAdminController 无 routing 相关接口） | 功能缺失（后端缺口，前端配套在 supplychainhubweb） |
| G7 | 匹配层级 7 级 vs PRD 5 级 | 代码七级 tier 中「分销商+项目+商品类型」「分销商+项目」为 PRD 未定义的两级 | 需产品确认去留 |
| G8 | 受保护默认规则编辑边界 | 代码 `protectedRule` 除不可删除外，范围与路由模式也锁定；PRD「仅可编辑」语义更宽 | 语义需确认（代码更严格） |

补充说明：代码存在 PRD 未定义的防亏损过滤（`NEGATIVE_MARGIN`、`DISTRIBUTION_PRICE_NOT_READY`），属比 PRD 严格的增强项，不在差距内，但设计文档修订时应补充说明。

### 4.3 语义缺口（PRD 未定义、代码已取默认值）

- 候选评分/价格缺失时按 0 计分并只对合格候选取极值（PRD 未定义 null 评分处理）；
- 路由状态枚举（PRD：处理中/成功/失败）与现有 `RoutingDecisionStatus`（SELECTED/NO_CANDIDATE/CONFLICT）口径不同，前端展示映射需在设计修订时定义；
- 「候选按优先级依次尝试、自动降级」在现有实现中偏向适配器层重试（`FulfillmentCaseRetakeExecutionService`），与 PRD「依次换候选下单」编排语义是否等价需确认。

## 5. 处置建议

1. **直接排期实现**：G1（适用商品维度，含 DDL/校验/层级）、G2（N₁/N₂ 截断）、G3（更新时间兜底）、G4（名称 50 字符）、G6（回显端点）。
2. **拆分排期**：G5 四项可独立实现，建议优先「失败原因归一 + 累计耗时」（管理端可见性收益最大），报文存储与归档冷存储另行评估存储成本。
3. **产品确认后定**：G7（层级去留）、G8（保护规则编辑边界）、§4.3 三个语义缺口。
4. **流程要求**：按开发规范「设计先行」，实现前先修订 `docs/superpowers/specs/2026-09-24-standard-order-routing-execution-design.md`（或新建专项设计文档）覆盖上述差距，DTO 注释与 DDL COMMENT 保持同语义。
