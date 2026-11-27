# 人工失败与重新履约实施计划

> 执行者：按 `executing-plans` 技能逐项执行并更新复选框。需要独立并行任务时使用 `subagent-driven-development`；不要将有事务依赖的任务交给多个写入者。任务1—7已实现，前端已按用户授权恢复并复验，前后端实现均已中文提交并推送。2026-11-14补齐剩余组合测试，73项单测／架构及106项集成／契约通过；本轮测试与文档尚未提交、推送。任务8完整门禁仍有已核实存量失败，真实联调、部署与订单操作未执行。以下复选框只在相应证据完成后勾选，未勾选不等于尚无代码；最终状态以§11证据矩阵为准。后端本地分支`manual-opt-1113`。权限部署、应用部署及真实订单操作须另获相应授权。

**Goal:** 在现有订单详情支持线下确认失败、原供应商原业务参数重新采购、按当前路由重新采购；两种采购均创建新供应商单号，并保留完整人工审计。

**Architecture:** 保留平台订单、FulfillmentRequest、原冻结报价和资金预留，以新增 BOrder／Operation 表达新采购尝试。人工命令、状态变更、资金结果、审计和派发准备在供应链本地事务收敛，外呼在提交后执行；旧尝试只能保存自身事实，不得改变新尝试的共享请求、交付和资金。

**Tech Stack:** Java 21、Spring Boot 3.5.9、MyBatis Plus、MySQL 8.4／Liquibase、JUnit 5／Testcontainers；Vue 3、TypeScript、Element Plus、Vite、Node test runner。

---

## 1. 已确定的范围和交付边界

业务依据：[详细设计](../specs/2026-11-13-manual-failure-and-refulfillment-design.md)。用户已确认“使用新供应商单号”，无需再次确认。

| 动作 | 原尝试 | 平台单／Request | 原预留 | 供应商外呼 |
| --- | --- | --- | --- | --- |
| 人工确认失败 | 人工终结，保留供应商观察 | 失败 | 释放剩余冻结 | 不发生 |
| 原供应商重新履约 | 人工终结，创建同供应商新尝试 | 人工转处理中 | 保持完整冻结 | 提交后以新单号从PLACE开始 |
| 按路由重新履约 | 人工终结，创建本次选中供应商新尝试 | 人工转处理中 | 保持完整冻结 | 提交后以新单号正常履约 |

- 当前范围为标准 CARD、quantity=1 人工异常单，首先覆盖现有华昇流程。不扩展电影、点餐、到店购及直充频控恢复，不把 CARD 人工命令开放给这些流程。
- 不要求在线verify、四次7014、退款证据、人工次数预算、等待期、附件或二人审批。旧证据式confirm-failure及自动失败判定不变。
- 不恢复已失败／取消／成功的平台终态；重新履约须在人工态直接发起，不先释放再重新冻结。不覆盖本地已交付资产或已扣款事实，不自动退款。
- 已有供应商SUCCESS／isTake=Y不单独阻止线下结论。原始供应商事实不改，BOrder人工结束使用`MANUAL_CONFIRMED_FAILURE`，页面区分人工结论与供应商状态。
- 本计划不直接修改最初提到的两笔真实订单。是否仍适用须在上线后只读检查当前状态，不能按旧线程快照直接执行。

## 2. 代码归属和依赖顺序

以下路径别名仅用于缩短本文，均为明确目录，不是拟新增模块：

```text
SERVER = aifuli-module-supply-chain/aifuli-module-supply-chain-server
JAVA   = SERVER/src/main/java/com/aifuli/module/supplychain
TEST   = SERVER/src/test/java/com/aifuli/module/supplychain
DB     = SERVER/src/main/resources/db/changelog/releases/1.0.0
WEB    = /Users/mac/codespace/supplychainhubweb
```

| 任务 | 文件归属 | 依赖 |
| --- | --- | --- |
| 1 设计基线、前向schema | DB、case action DO／codes、旧设计 | 无 |
| 2 旧尝试隔离 | HuashengFulfillmentLifecycle、SupplierOrderLifecycle、执行器／Timer现有入口 | 1 |
| 3 人工失败、幂等与审计 | FulfillmentCaseAdminService、SupplierOrderLifecycle、action Mapper | 1、2 |
| 4 新尝试准备及固定供应商模式 | FulfillmentAcceptanceLifecycle、新建FulfillmentRefulfillmentLifecycle | 1、2、3 |
| 5 路由及配额 | RoutingInput、CurrentSupplyEligibilityReader、SupplierRoutingApplicationService、Order Mapper XML | 4 |
| 6 HTTP、查询、权限 | FulfillmentCaseAdminController、SupplyChainAdminPermissions、OrderFailureViewQuery | 3、4、5 |
| 7 前端 | WEB的API、FailureClosurePanel、平台／供应商详情、既有测试夹具 | 6 |
| 8 综合验收与发布准备 | 既有集成／契约／架构测试、docs/集成测试.md、部署SQL | 1—7 |

任务4新文件负责“保留预留、结束旧尝试、建立并切换新尝试”的事务生命周期，不承接首次受理、HTTP权限或供应商协议。共享的尝试／checkpoint构造从首次受理所属代码复用，不能调用完整受理流程，也不新建通用工作流框架。任务4与5构成完整重新履约能力，配额闭环前不得开放任务6的写接口；不是分两次上线。

## 3. 任务1：先固定设计与前向迁移

**文件：**
- 修改：`docs/superpowers/specs/2026-10-29-huasheng-manual-order-resolution-design.md`，增加本次人工语义优先说明，不抹掉旧原单取卡约束。
- 修改：`docs/superpowers/specs/2026-09-24-standard-order-routing-execution-design.md`每日配额章节，明确尝试日口径。
- 新增 `DB/074-manual-failure-and-refulfillment.sql` 并登记在 `DB/db.changelog-1.0.0.yaml`。合并时保留原 changeSet 身份和 SQL，与独立的 `074-yangshipin-scenic-ticket` 共存。合并后的迁移计数以 `docs/集成测试.md` 的合并复验记录为准。
- 修改：`JAVA/border/fulfillment/dal/dataobject/FulfillmentCaseActionDO.java`、`JAVA/border/fulfillment/domain/FulfillmentCaseActionCodes.java`。
- 测试：`TEST/infrastructure/FulfillmentCaseSchemaIntegrationTest.java`。

- [x] 先补升级测试：从073以前已存在的action数据迁移后，旧VERIFY／CONFIRM_FAILURE／RETRY_TAKE仍合法；新三类命令不需要verify引用。先运行确认旧schema拒绝新命令。
- [x] 扩展command_type CHECK，保留旧类型，增加`OFFLINE_CONFIRM_FAILURE`、`REFULFILL_SAME_SUPPLIER`、`REFULFILL_REROUTE`；最长类型仍在VARCHAR(32)内。
- [x] verify引用只对旧CONFIRM_FAILURE／RETRY_TAKE必需；新命令verify_action_no、query_started_flag、take_started_flag均为空。不删除旧类型的marker与active_intent约束。
- [x] 在原action表追加下列可空字段，旧行保持NULL，不生成假线下结论；DO／DTO注释与DDL COMMENT使用相同含义。

| 字段 | 拟定类型 | 语义 |
| --- | --- | --- |
| target_b_order_id | BIGINT | 本次重新采购创建的目标尝试主键；人工失败为空 |
| target_operation_no | VARCHAR(32) | 目标履约操作号；人工失败为空 |
| target_routing_round_id | BIGINT | 重路由产生的轮次主键；固定供应商为空 |
| resolution_source | VARCHAR(16) | 新命令为OFFLINE；旧命令不回填 |
| resolution_snapshot_schema_version | INT | 本地处置快照schema版本，首版为1 |
| resolution_snapshot_json | JSON | 脱敏的身份、前后状态及资金快照 |
| completed_at | DATETIME(3) | 人工命令本地完成时间，Asia/Shanghai |

快照首版契约：`sourceBOrderId`、`targetBOrderId`、`sourceOperationNo`、`targetOperationNo`、`before`／`after`（平台、Request、尝试、操作状态）、`reservationNo`、`reservedCents`／`committedCents`／`releasedCents`前后值、`parameterDigest`、`failureReasonCode`。只写实际存在的字段；无目标不伪造ID。金额用整数分，不含手机号原文、卡密、token、完整checkpoint。

verify引用条件的SQL核心为：

```sql
CHECK (
  (command_type IN ('VERIFY_ORIGIN', 'OFFLINE_CONFIRM_FAILURE',
                   'REFULFILL_SAME_SUPPLIER', 'REFULFILL_REROUTE')
   AND verify_action_no IS NULL)
  OR
  (command_type IN ('CONFIRM_FAILURE', 'RETRY_TAKE')
   AND verify_action_no IS NOT NULL AND verify_action_no <> ''
   AND verify_action_no <> action_no)
)
```

- [x] 按现有字段格式扩展BOrder终结原因COMMENT，说明允许人工处置原因，不再误称一定是供应商返回；无需新增供应商状态枚举。
- [x] 跑升级／空库／重复Liquibase验证。保持066、071原文件不变，不因新迁移直接降低旧测试断言。

**任务1执行证据（2026-11-13）：**旧schema新增命令插入因`ck_sc_case_action_type`失败（RED）；074后历史升级、空库、重复启动及旧约束全部通过。定向`verify`通过32项架构测试、53项集成／契约测试，包含`FulfillmentCaseSchemaIntegrationTest`、`SupplyChainLiquibaseIntegrationTest`、`FulfillmentCaseIntegrationTest`、`FulfillmentCaseAdminContractTest`。总库测试原计数停在071，按072/073/074实际DDL同步为76个changeset、133张表、320个DATETIME列，仍使用精确相等断言，并新增七个审计列存在性检查。供应链全单测另遇既有API错误码重试映射缺失（1050001187），未修改映射或跳过该测试；详细结果见`docs/集成测试.md`本功能记录。本任务仅交付持久化协议，不提供新人工命令入口。

另按本计划准备本地上游产物后，独立运行server默认完整单测，2682项通过（0失败／错误／跳过）；上游产物准备时跳过测试不计通过，API的既有失败仍保留。

## 4. 任务2：先隔离旧执行，再开放任何切换

**文件：**`JAVA/border/fulfillment/application/huashengflow/HuashengFulfillmentLifecycle.java`、`HuashengOperationExecutor.java`、`HuashengExecuteTimerHandler.java`、`HuashengRecoveryTimerHandler.java`、`JAVA/border/fulfillment/application/SupplierOrderLifecycle.java`；沿调用检查同目录其余watchdog及Case finalize handler，只修改会推进共享聚合的入口。

**测试：**`TEST/border/fulfillment/application/huashengflow/HuashengRecoveryIntegrationTest.java`、同目录`FulfillmentCaseIntegrationTest.java`。

- [x] 先构造同一Request两次尝试的回归：旧尝试已人工终结，新尝试活动；将旧PLACE成功、旧TAKE资产、旧失败回调、旧Timer分别送入真实应用入口。旧代码若能改变共享状态或资金，测试应失败。
- [x] 在已有聚合锁内，以Request.activeBOrderId、BOrder活动标记和Operation执行代次共同判定结果是否仍有共享聚合写入资格。代次正确但BOrder已换掉也必须隔离，不能只比较generation。
- [x] 资格不再成立时，保留合法Inbox、调用结果、原始观察；迟到成功／资产按原尝试的终态矛盾流程留证据／Case，不调用共享成功、失败、扣款、释放、资产交付。不能在结果证据保存之前直接return丢事实。
- [x] 已发出的外呼无法靠generation撤销：结果仍须回原尝试留证。人工命令不得声称取消了供应商已经收到的请求。
- [x] 验证先后两个方向：旧成功先提交导致本地已交付时人工命令拒绝；人工切换先提交时旧成功只留原尝试证据。用数据库屏障控制交错，不用sleep碰运气。
- [x] 保留旧Case历史及新冲突Case，但旧Case的任何命令不能作用到新BOrder；新尝试转人工时建立自己的Case。最终76项Case集成包含新尝试可信失败／再次人工回归，全部通过。

## 5. 任务3：实现独立人工失败及持久审计

**文件：**`JAVA/border/fulfillment/application/FulfillmentCaseAdminService.java`、`SupplierOrderLifecycle.java`、`JAVA/border/fulfillment/dal/mysql/FulfillmentCaseActionMapper.java`；资金仅经`JAVA/tradecore/account/application/FundReservationService.java`公开应用接口，若缺锁定只读快照则在其所属模块补方法，不在border访问账户DAL。

**测试：**`TEST/border/fulfillment/application/huashengflow/FulfillmentCaseIntegrationTest.java`及现有资金集成测试。

- [x] 写回归：无verify、PLACE网络未知或7014、历史SUCCESS但未本地交付的人工单，线下确认失败后平台／Request失败，剩余20.02元预留只释放一次，原供应商观察完全保留。运行确认新命令尚不存在／原限制使场景失败。
- [x] 加`manualFailure`命令，统一使用以下边界契约；内部actorId来自controller登录态，不从JSON读取。

```java
// 拟新增命令；放在现有CaseAdminService命令定义区域。
public record ManualFailureCommand(String caseNo, String actionNo,
        Long expectedCaseVersion, Long expectedGeneration,
        String reason, Long actorId) {}
```

- [x] 幂等指纹包含caseNo、命令类型、mode（如有）、原因、预期版本／代次及真实actor。相同actionNo同指纹先返回历史结果，即使Case已结案；同号异指纹拒绝，不重新执行。禁止只在“当前仍人工”校验后查幂等。
- [x] 沿现有锁序：如存在频控关联先QUEUE／ENTRY，再Request→Order→按ID排序的BOrder→Operation，再Case／action，资金锁最后。CARD不新增频控队列；不得先锁Case再反向拿聚合锁。锁内复核当前人工、源身份、版本、实际资产与资金状态。
- [x] 在SupplierOrderLifecycle新增显式人工终结入口，不给自动closeHuashengTrustedFailure传“跳过检查”布尔开关。只结束未完成Operation并递增其generation；已完成操作和原始证据不改写。原BOrder人工终结并失活，清活动请求引用，更新平台／Request失败、completedAt、detailVersion及状态流水。
- [x] 同事务经releaseByReference释放剩余冻结，完成Case与action快照。不能凭预计金额伪造释放结果。审计或账本写失败全部回滚。
- [x] 已扣款／可交付资产冲突、旧版本、旧Case属于拒绝，不调用供应商。业务拒绝若发生在命令已合法受理之后，记录FAILED action且原单保持原状；非法身份／参数无需创建业务action。存储故障必须抛出并回滚，不用FAILED成功响应掩盖故障。
- [x] 读取全系统日志规范后，提交成功才打BUSINESS完成日志；日志关联actionNo、caseNo、orderNo、源尝试、真实actor、traceId和实际资金变化。真实事务验证事务内／回滚无完成日志、提交后一次；日志不替代事务审计或ELK顶层结构化验收。
- [x] 跑原旧证据式confirm-failure测试，证明其历史供应商成功、证据过期、缺verify等限制仍存在；单独验证新人工入口不继承这些限制。

## 6. 任务4：固定供应商、新身份、完整新履约

**文件：**新增`JAVA/border/fulfillment/application/FulfillmentRefulfillmentLifecycle.java`；修改`FulfillmentCaseAdminService.java`、`FulfillmentAcceptanceLifecycle.java`、`JAVA/border/fulfillment/dal/mysql/FulfillmentRequestMapper.java`，复用现有BOrder／Operation／Outbox Mapper与checkpoint加密代码。

**测试：**`TEST/border/fulfillment/application/huashengflow/FulfillmentCaseIntegrationTest.java`、`TEST/border/fulfillment/FulfillmentAcceptanceIntegrationTest.java`。

- [x] 补齐首次受理行为控制：共享构造改造前后，首次仍attemptNo=1、首次路由轮次=1、一次freeze／一次业务派发Outbox、原AAD可解密。2026-11-14事后回补同一控制断言对照，不声称这些新断言在抽取前已存在。

2026-11-14补验证据：先运行既有受理4项作为基线，再将同一华昇首次受理控制方法（26条断言调用）用于改造前提交`beed0558`和当前实现，两者均通过；旧版对照的2693个生产源码／资源文件与该提交逐一匹配。跨入口配额使用昨天的人工源尝试、今天日配额1，覆盖SAME_SUPPLIER／REROUTE及双方先获SKU锁四种组合，以MySQL实际锁等待证明并发，四项均通过；失败方无新增尝试／冻结／派发，原命令重放不新增。隔离副本故意漏计重采尝试后，其中两项以“预期拒绝、实际受理”失败，证明能检出超配额。全部使用隔离容器，无真实供应商或共享数据库操作；原始日志和复现命令见`docs/集成测试.md`本功能补验记录。

- [x] 将createBOrder／persistRouting中写死的序号变为明确入参。attemptNo按聚合下所有历史尝试最大值+1；路由轮次仅在真实重路由时递增，不能把attemptNo当roundSequence。
- [x] 原供应商模式读取旧BOrder冻结身份与原始PLACE业务参数，仅替换outOrderSn。新billno／BOrderNo／OperationNo使用现有编号生成器；新AAD绑定新身份，重新加密；旧orderSn、观察、pending资产、查询计数、恢复deadline均不复制，新尝试初始化正常预算。
- [x] 禁止通过CurrentSupplyEligibilityReader重新解析固定供应商的商品／供给版本，也不调用route。认证材料按原连接器身份正常刷新。原参数无法解密、旧版本不可执行则明确失败，保持人工单和原预留，不替换为当前配置。
- [x] 实现新生命周期的单事务切换，顺序固定为下列事务算法；代码实现使用现有枚举、Builder与Mapper，不将本算法视为已存在方法。

```text
获取SKU锁 → 聚合锁 → Case/action → 最后获取账户预留锁
命中actionNo重放则返回原结果；否则确认源仍是当前人工尝试
校验原预留完整且属于原settlementBuyerId；检查无本地可交付／已交付资产
准备固定供应商业务参数，校验其当日配额（仅排除源BOrder）
新建全部新身份；原BOrder失活，旧未完成Operation失效
插入新BOrder、Operation、加密checkpoint；条件切换Request活动引用与aggregateVersion
平台置处理中、清旧completedAt、更新展示供应商／detailVersion及状态流水
创建对应执行器的Outbox／Timer与preparation watchdog
结旧Case，写action目标引用／前后快照并完成；提交
提交后由既有派发链执行，不在该事务调用供应商
```

- [x] 新增专用人工切换的Mapper条件更新，要求原activeBOrderId及aggregateVersion匹配；不把首次activateBOrder的PENDING条件改成通配。以旧activeFlag先清、新行后插避免唯一活动尝试冲突，失败整笔回滚。
- [x] 不调用freeze、release、完整受理服务、报价消费或限购消费。锁定快照用于核验和审计，不为检查再冻结。新尝试最后成功仍只commit原requestNo一次。
- [x] 验证实际新外呼：真实Ticket／执行器到mock通信边界捕获新PLACE，商品1而非当前9999、600秒、原回调与手机号语义、新billno；同供不调用当前资格／路由。新响应仅关联新BOrder。这里验证模拟请求，不是已请求真实供应商。
- [x] 注入checkpoint／Outbox／审计落库失败，确认没有半切换、没有孤立活动尝试、没有额外冻结和外呼。网络未知重放同actionNo不能再建新尝试。

## 7. 任务5：当前规则重路由及尝试日配额

**文件：**`JAVA/routing/domain/RoutingInput.java`、`JAVA/routing/application/SupplierRoutingApplicationService.java`、`JAVA/tradecore/catalog/application/CurrentSupplyEligibilityReader.java`、`JAVA/border/order/dal/mysql/SupplyChainOrderMapper.java`、`SERVER/src/main/resources/mapper/fulfillment/SupplyChainOrderMapper.xml`、任务4生命周期及路由持久化代码。

**测试：**`TEST/routing/application/SupplierRoutingApplicationServiceIntegrationTest.java`及任务4业务集成；首次受理配额用例继续运行。

- [x] 先写临界测试：甲日配额1，源人工尝试已占1，同供重新采购应允许；乙已被其他订单占满则重路由不得选择乙。昨天平台单今天创建新尝试，今天配额必须占1；成功且active的尝试只计1。
- [x] 将日配额统计改为sc_b_order采购尝试created_at的[startInclusive,endExclusive)，关联唯一Request／Order取得SKU和数量；统计活动或成功尝试，一个OR谓词计一次，失败／取消旧尝试不计，成功后退款仍计。保留原orderType范围，不能影响客户限购的sumEffectivePurchaseQuantity。
- [x] SQL通过绑定参数传入supplierId、SKU、时间、状态及可空excludedBOrderId；排除对象只能由锁内当前源BOrder产生，不允许HTTP传入任意排除ID。只排除源尝试，绝不能排除整个平台订单／整个供应商。用真实MySQL EXPLAIN和代表数据判断是否需在同一前向迁移加索引，不凭感觉建索引。
- [x] RoutingInput末尾新增`Long excludedBOrderId`，保留现有7／8／9参兼容构造并默认NULL。普通目录、首次受理不传排除；人工重路由传源ID。CurrentSupplyEligibilityReader.readProject重建RoutingInput时必须透传该字段，连同原冻结distributionUnitPriceCents保留。routing.domain只新增纯数据，不引入DAL或Spring。
- [x] SupplierRoutingApplicationService的配额判断使用该排除参数；在该应用服务增加指定供应商配额只读入口，由其他Bean经REQUIRES_NEW代理建立新RR视图，复用同一配额计数逻辑。固定供应商模式在持有SKU锁后调用该入口，传入原supplierId、SKU、quantity、源BOrderId，时间取库时钟，不执行route或加载当前商品参数；不能在已经建立旧RR视图的外层事务普通读配额。
- [x] 保持SKU锁覆盖配额检查、旧尝试结束及新尝试插入。readProject是独立REQUIRES_NEW只读RR视图，应在持有SKU锁后、尚未修改旧尝试时读取；它看不到外层未提交变更，必须靠excludedBOrderId排除源，不能假设先清activeFlag就能生效。只读子事务不得取得外层持有的锁。
- [x] 按原buyer／project／SKU／quantity／履约目标、数据库当前时间和**原冻结分销结算价**构造输入，沿用当前资格和规则。允许再次选择原供应商；不自动遍历候选重试。不用最新项目涨价扩大旧单成本预算。
- [x] 选中后新路由轮次在聚合锁内max+1，保存真实规则版本、全部候选／淘汰原因、选中版本与新BOrder关联。Outbox按所选适配器既有能力生成；不把华昇checkpoint复制给其他协议。
- [x] 无候选为已受理动作的稳定失败结果：action=FAILED、记录原因及候选结论，原Case仍开放，状态／活动引用／预留不变，不抛异常导致已写审计无声回滚。数据库／加密故障仍异常回滚；不得将故障伪装成无候选。
- [x] 价格测试用旧结算2002分、最新项目价2500分、候选采购2200分，必须按旧价拒绝；另用1900分候选证明能选中，原预留仍为2002分，原失败命令重放保持失败。并发“新受理＋重履约”在quota边界只允许合法数量提交，覆盖两种重采模式及双方先获锁。隔离副本故意不传冻结价后，价格用例以“预期FAILED、实际SUCCEEDED”失败。

## 8. 任务6：接口、独立鉴权及完整历史

**文件：**`JAVA/interfaceapi/admin/FulfillmentCaseAdminController.java`、`SupplyChainAdminPermissions.java`、`JAVA/border/fulfillment/application/FulfillmentCaseAdminService.java`、`JAVA/border/order/application/OrderFailureViewQuery.java`、`OrderAdminQueryService.java`、`SupplierOrderAdminQueryService.java`。

**测试：**`TEST/interfaceapi/admin/FulfillmentCaseAdminContractTest.java`、`TEST/border/order/application/OrderAdminQueryServiceTest.java`、`SupplierOrderAdminQueryServiceTest.java`。

- [x] 补契约红灯：无verify的新请求合法；新三个权限互不授权，MEMBER即使有同名权限也拒绝；actor使用服务端ADMIN，响应no-store。
- [x] 新增接口，路径相对于`/supply-chain/fulfillment-cases`；模式为枚举，拒绝未知字符串。

| HTTP | 请求／响应 |
| --- | --- |
| POST `/{caseNo}/manual-failure` | actionNo、expectedCaseVersion、expectedGeneration、reason；返回CaseActionView |
| POST `/{caseNo}/refulfill` | 上述字段＋mode（SAME_SUPPLIER／REROUTE）；返回CaseActionView |
| GET `/{caseNo}/actions` | pageNo、pageSize，复用项目分页契约；返回历史action |

三类写命令reason使用@NotBlank、@Size(max=512)，actionNo使用@NotBlank、@Size(max=32)，版本／代次@NotNull，沿用现有编号与非负版本约定。请求不得接受金额、supplierId、operatorId、excludedBOrderId、checkpoint或外部状态覆盖。

- [x] 新权限：`supply-chain:fulfillment-case:manual-failure`、`supply-chain:fulfillment-case:refulfill-same-supplier`、`supply-chain:fulfillment-case:refulfill-reroute`。mode对应权限在服务调用前判定，所有HTTP映射仍有@PreAuthorize；不能拥有任一权限就允许两种模式，按mode一次鉴权实现等价约束。
- [x] 扩展CaseDetailView：canManualFail／canRefulfillSameSupplier／canRefulfillReroute及各自稳定不可执行原因、当前实际预留摘要；不把最近verify作为新按钮资格。源BOrder=SUCCEEDED但平台仍人工且无交付应可展示入口；历史非活动BOrder详情只显示审计，不授权操作当前新单。新尝试链接由action目标返回。
- [x] CaseActionView返回源／目标尝试和操作号、目标路由轮次、完成时间、处置快照及稳定失败原因。action=SUCCEEDED解释为本地命令完成／新尝试已提交，不是供应商采购成功。
- [x] actions按created_at DESC、id DESC分页，查询权限沿用case query；不得只保留latestAction。平台详情刷新必须取当前activeBOrder，而不是任意最后一条历史记录。

## 9. 任务7：现有前端页面增加三项明确操作

**仓库：**`/Users/mac/codespace/supplychainhubweb`。实施前记录其已有用户／其他Agent改动，不改动无关路由文件。

**文件：**
- `WEB/src/api/order/failure-closure.ts`
- `WEB/src/views/supplier/order/components/FailureClosurePanel.vue`
- `WEB/src/views/supplier/order/platform/detail/index.vue`
- `WEB/src/views/supplier/order/supplier/detail/index.vue`
- `WEB/tests/fixtures/failure-closure.html`、`failure-closure.ts`、`failure-closure-api.ts`；复用现有相关测试文件，必要时新增`WEB/tests/failure-closure.test.mjs`测试真实SFC，不只测字符串。

- [x] 先扩真实组件测试：没有verify也显示人工失败；三项权限分别控制；理由空白禁止提交；供应商SUCCESS但平台人工仍可处理；保留旧原单核实／证据式确认失败。实际前端没有独立原单取卡按钮，本轮未新增，后端旧取卡接口保留。
- [x] 增加两个写API与历史分页类型。一次提交生成一个actionNo；超时未知不换号、不自动重下单，先查同action并允许同号重放。明确FAILED／UNKNOWN／SUCCEEDED显示，不能把网络错误当业务未发生。
- [x] 三按钮使用独立文案和强确认：失败展示释放原冻结；同供应商展示原商品／版本、数量和“使用新供应商单号，继续占用原冻结资金”；重路由展示“按当前规则，可能仍选原供应商”。不要求先核实，不添加等待期／次数限制。
- [x] 操作成功通知父订单刷新；显示目标供应商ID、新尝试链接和新单号。无候选显示服务端原因并保留人工态及资金。动作历史区分“人工结论”“供应商观察”“本地资金结果”。离线导航已验证，真实登录双抽屉导航仍NOT_RUN。
- [x] 保留切单代次隔离：请求A未返回就切到订单B，A结果不得写入B；同屏提交中禁重复点击，但服务端幂等仍为最终保障。
- [x] 用既有fixture渲染并检查默认人工、历史供应商成功但缺本地资产、确认失败、同供应商确认、重路由无候选、新尝试已提交、历史只读与无写权限；截图逐张检查，覆盖390px窄屏关键状态。
- [x] 恢复stash后重跑Node测试、类型检查、构建：89项测试及构建通过；54项既有类型错误的位置及错误码与HEAD基线一致，未放宽检查。交付包含已检查的状态截图。

## 10. 任务8：综合门禁、审计验证与上线准备

**文件：**`docs/集成测试.md`；新增`script/deploy/aifuli-test/sql/system-supply-chain-manual-resolution-permissions.sql`，沿现有system菜单权限SQL写幂等部署脚本，不在供应链Liquibase写system表。生产环境适用脚本按既有部署流程审阅，不自行执行。

- [x] docs/集成测试.md新增本功能节，列前置状态、权限、脱敏fixture、步骤、状态／资金／审计断言。实施结果未跑时标NOT_RUN，不把本轮计划编写当联调通过。
- [x] 持久审计失败、资金失败、Outbox失败各验证原子回滚；同actionNo重放、多actionNo争用、失败与重履约竞争只允许一个本地结论。真实MySQL验证唯一活动尝试约束，不用mock证明并发安全。
- [x] 新尝试正常成功只扣原预留一次；可信失败正常释放；再次人工拥有新Case与新预算。旧资产证据始终不可交付，不增加买方可见卡数量。
- [ ] 日志按规范验证提交后完成事件及trace关联；事务回滚不出现业务完成，后台traceId／executionId与originTraceId关联。检验实际JSON字段，不把message内key=value等同顶层字段。
- [ ] 执行以下门禁，保留红灯与最终结果；profile在本地隔离Testcontainers MySQL 8.4运行，不连接正式库，不执行会DROP共享库的根scripts-gate-integration.sh（其旧目录也已失效）。

后端工作目录为`/Users/mac/codespace/supply-hub-manual-opt-1113`。先定义本shell会话变量，再执行；执行前确认其余模块测试排除方式，不用全局skipTests跳过供应链测试。

```bash
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
SERVER=aifuli-module-supply-chain/aifuli-module-supply-chain-server

# 定向单测／架构：Expected BUILD SUCCESS，指定测试实际执行且无失败。
mvn -pl "$SERVER" -am \
  -Dtest=SupplierOrderLifecycleTest,OrderAdminQueryServiceTest,SupplierOrderAdminQueryServiceTest,SupplyChainModuleArchitectureTest \
  -Dsurefire.failIfNoSpecifiedTests=false test

# 定向真实数据库与契约：Expected BUILD SUCCESS，failsafe报告内指定类实际运行。
mvn -pl "$SERVER" -am -Psupply-chain-integration \
  -Dtest=SupplyChainModuleArchitectureTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=FulfillmentCaseIntegrationTest,FulfillmentCaseSchemaIntegrationTest,FulfillmentCaseAdminContractTest,HuashengRecoveryIntegrationTest,FulfillmentAcceptanceIntegrationTest,SupplierRoutingApplicationServiceIntegrationTest,FundReservationIntegrationTest \
  -Dfailsafe.failIfNoSpecifiedTests=false verify
```

再编译上游、仅在供应链API与server执行完整默认单测与完整profile，避免运行同父模块下独立渠道及其它模块的单测：

```bash
# 这一步只准备上游产物，不是测试通过证据。
mvn -pl "$SERVER" -am -Dmaven.test.skip=true install
# 工作目录仍为后端根，-f和-pl明确边界；Expected供应链API／server单测全绿。
mvn -f aifuli-module-supply-chain/pom.xml \
  -pl aifuli-module-supply-chain-api,aifuli-module-supply-chain-server test
# Expected供应链完整单测、架构、ContractTest、IntegrationTest全绿。
mvn -f aifuli-module-supply-chain/pom.xml \
  -pl aifuli-module-supply-chain-api,aifuli-module-supply-chain-server \
  -Psupply-chain-integration verify
```

前端工作目录为`/Users/mac/codespace/supplychainhubweb`：

```bash
node --test tests/*.test.mjs
pnpm ts:check
pnpm build:local
```

- [x] 运行`git diff --check`，核对实际diff范围、旧066／071未被修改；前端经用户授权使用stash apply恢复并保留备份。提交／推送按用户后续明确授权执行，不包含部署。
- [ ] 本地通过后先交付迁移、权限SQL、后端／前端版本及回退说明供发布审批；迁移先于新后端，权限准备完再开放前端操作。真实订单操作与部署各自需授权。
- [ ] 回退不能只降旧后端：新command_type和新增多次尝试可能不被旧程序识别。出现问题先停止新人工写入口和新增派发，保留新数据与审计，在新版本隔离规则下收敛在途订单；不删新尝试、不回滚已发生的外部采购，不强制改平台状态。

## 11. 验收矩阵与当前状态

| 业务承诺 | 验证证据 | 当前状态 |
| --- | --- | --- |
| 人工失败不要求在线证明，仍保留原始事实 | 新人工接口集成＋旧接口负向控制 | 通过；完成日志提交／回滚回归通过 |
| 同供原参数、新单号、不调用路由 | checkpoint及Ticket非对称参数测试；真实执行器到mock通信边界 | 通过；实际模拟PLACE捕获通过，无真实网络 |
| 按当前规则重选、原冻结价不变 | 两候选价差／规则切换及路由持久化；2002／2500／2200与1900分真实组合及负向变异 | 定向通过；错误放宽预算被新测试检出 |
| 新旧尝试状态、资金、资产隔离 | 迟到结果／回调／Timer及双向并发屏障 | 阶段性通过；新尝试再次人工／可信失败回归已通过 |
| 幂等、审计、冻结／扣款／释放原子 | 重放、竞争、故障注入和账本断言 | 阶段性通过；新成功仅扣原预留一次 |
| 配额同供／换供／跨天／并发正确 | 真实MySQL边界、EXPLAIN及首次受理回归；跨入口四种锁竞争及漏计重采负向变异 | 定向通过；代表数据不能保证生产历史规模性能 |
| 三权限独立、历史完整、切单安全 | HTTP鉴权、真实SFC与浏览器代表状态 | 后端契约通过；前端已恢复，89项测试及离线浏览器验证通过，真实HTTP联调NOT_RUN |
| 迁移兼容、架构不越界 | 升级／空库Liquibase及ArchitectureTest | 阶段性32架构＋151集成／契约通过；最终43单测／架构＋99集成／契约通过，含六类迁移修正 |

后端当前已完成任务1—6实现，前轮完整server默认2684项单测通过；首轮1317项集成／契约有7失败，其中6项全链迁移精确计数已修正并在43项单测／架构＋99项集成／契约中通过。其余1项电影能力测试异常子类不符已在未修改HEAD副本复现；API另有既有1050001187缺重试映射失败，均未顺手修改或削弱门禁，不宣称完整供应链全绿。2026-11-14新增首次受理前后对照、跨入口四种配额竞争和冻结价组合，共6项；本轮最终定向verify为73项单测／架构＋106项集成／契约，全部0失败／错误／跳过。预算放宽与配额漏计两种隔离负向变异均被测试检出，不与历次重叠测试累计计数。本轮未重新运行完整供应链门禁。最新原始结果及发布／回退要求见`docs/集成测试.md`本功能节。

前端2026-11-13 18:01:11的reset同秒存在完整stash，不能认定改动丢失或确定执行者。用户授权后已恢复全部11个文件并保留stash备份；冻结引用、结算金额与目标供应商展示均在恢复内容中。恢复后89项Node测试及构建通过，类型检查54项既有错误仍未解决；Chrome离线验证及截图检查完成，无页面异常或外部请求。原始日志见前端`.amp/in/artifacts/manual-restored-{node,types,build,browser}.log`。前后端实现已按用户授权提交并推送，本轮组合测试及文档补充尚未提交、推送；本轮无前端修改。真实联调、日志实机与完整门禁仍未验收，不能宣称全计划完成；未修改真实订单或执行部署。
