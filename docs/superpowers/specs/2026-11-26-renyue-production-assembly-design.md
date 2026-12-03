# 仁跃普通直充生产装配与准入设计

> 日期：2026-11-26；2026-11-30 用户授权按方案 A 实施本地生产装配。中台独立直连仁跃，卡管履约仅限 stock 商品。
> 目标范围：供应链独立进程 `SupplyChainServerApplication` 的仁跃生产装配、启动完整性、精确发布约束与新单／在途单分离。
> 授权边界：本稿仅设计和本地验证规划，不授权生产注册、部署、共享迁移、真实外呼、灰度交易或资金操作。当前生产新路径保持关闭。

## 1. 背景、目标和现状

仁跃普通直充已具备本地协议、原单冻结、创建／查询、form 回调、Inbox／订单／资金原子收敛、商户额度与独立回调地址的自动化基础；Metadata 及三个封闭 Schema 已实现但无自动注册。回执比较与失败 ACK 已按用户最新决定与 cardshop 对齐，资金规则不变。

本次只解决“具备生产能力的制品如何被安全装配，如何停止新单而保留在途恢复”，不把本地通过等同供应商准入或生产发布。

当前代码事实：

- `RenyueRechargeV2Metadata` 无组件注解；`RenyueSupplierAdapter` 已是 `@Component`。
- `AdapterMetadataRegistry` 只拒绝同类型重复 Metadata；`CompositeOperationExecutor` 仍选首个 `supports` 的具体执行器，无生产唯一性门禁。
- `AdapterTypeAllowList` 仅作用于部分 Offer 准入路径，不是连接器发布、受理、执行和回调的统一授权入口。
- `SupplierEndpointPolicy` 在草稿验证时核 `baseUrl`，生产实际出站前尚无统一的最终地址复核。
- 单步 Timer Handler 已存在，缺少处理器会沿既有持久化边界失败；尚无按仁跃装配聚合的完整启动检查。
- 首次新单依赖 Outbox 调度 `OPERATION_EXECUTE` 后由 Timer 消费；Timer／Outbox 引擎可独立关闭，仅 Bean 存在不能证明任务会推进。
- 独立回调 URL、精确 POST 权限、网关和 Nginx 模板已本地准备，远端部署／公网验证未执行。

## 2. 方案选择与边界

采用用户已确认的方案A：**默认关闭的显式装配 + 新单资格分离**。

不采用：

1. 无条件注册 Metadata 后再依赖现有白名单：混淆制品能力与业务准入，且白名单不是全链路守卫。
2. 仅用 Spring Profile 区分：环境身份与供应商准入混用，停止新单时容易误断在途恢复。
3. 新增动态执行路由或第二套协议注册表：破坏现有唯一分派和原单冻结合同。

本稿不含：

- 新增／修改 DDL、历史 changeSet、开发数据清理或生产种子。
- 默认生产商户、SKU、凭据、额度、地址、回调域名或供应商准入结论。
- 卡券、卡密、取券、核销、余额、ExpandParams、通知渠道或 QNM／SZ_CARD／华昇合同变更。
- 真实供应商、公网探针、部署、共享配置写入、Git 推送或灰度交易。

## 3. 装配合同

### 3.1 唯一启用入口

新增 `RenyueProductionConfiguration`，使用属性：

```text
aifuli.supply-chain.suppliers.renyue.assembly-enabled
```

- 属性必须为合法布尔值；缺省／`false` 不注册仁跃 Metadata，`true` 才显式提供 `RenyueRechargeV2Metadata`。
- 配置由部署环境提供，不在仓库 application 默认打开；不得以 `AdapterTypeAllowList` 的值隐式启用。
- 专用属性是制品装配选择，不是真实供给许可、业务开关或资金权限。
- 原单 Timer、回调 Controller、Runner 与资金服务继续常驻，不能随该开关删除；该开关只控制协议 Metadata 进入注册表。

### 3.2 失败关闭

新增 `RenyueProductionAssemblyCheck`，在 `SmartInitializingSingleton` 阶段检查，失败使上下文启动失败。固定安全错误信息只含装配原因，不含凭据、手机号、完整 URL、配置正文或异常原文。

| 装配属性 | 仁跃 Metadata | 结果 |
|---|---|---|
| 缺省／false | 无 | 允许启动，现有行为保持 |
| false | 有一个或多个 | 拒绝启动，存在绕过统一入口的装配 |
| true | 无 | 拒绝启动，不完整制品不可冒充可用 |
| true | 恰一个且其它检查通过 | 允许启动，仅代表装配完成 |

不引入“启动失败后自动退回旧协议／本地测试实现”的降级。若因为产品配置尚不允许启动，应关闭装配或修正制品，不能吞错。

### 3.3 类型、执行器和依赖完整性

启用时必须检查：

1. `AdapterMetadataRegistry.require(RENYUE_RECHARGE_V2)` 恰为 `RenyueRechargeV2Metadata`，身份、能力、凭据模式、两键集合、封闭映射与恢复画像符合现有代码合同。
2. 注入全部 `OperationExecutorPort`，排除 Composite 自身后，按 `supports(RENYUE_RECHARGE_V2)` 得到的具体执行器恰为一个且类型为 `RenyueSupplierAdapter`；缺／多／错类型均拒绝启动。
3. 不修改 `CompositeOperationExecutor` 的既有路由；装配门禁消除“选首个”歧义，不改变 QNM／华昇分派。
4. 所需 `SingleStepFulfillmentRunner`、Ticket 工厂／Codec、冻结凭据集解析器、目标认证服务、回调应用服务、商户额度服务及数据库时钟均可取得。
5. `PersistentTimer` 实际 Bean 可取得；`PersistentTimerHandlerRegistry.require` 可解析 `FULFILLMENT_OPERATION_EXECUTE`、`SINGLE_STEP_QUERY`、`SINGLE_STEP_WATCHDOG`、`SINGLE_STEP_PREPARATION_WATCHDOG`、`SINGLE_STEP_CAPACITY_WAKE`。
6. `OutboxDispatchHandlerRegistry.find("fulfillment-operation-worker")` 必须返回 `FulfillmentOperationDispatchHandler`，补齐首次执行事件→持久 Timer 的调度链。
7. `TimerEngineProperties.isEnabled()` 与 `OutboxDeliveryProperties.isEnabled()` 必须均为 true；这里核配置声明，不能因 SmartLifecycle 尚未启动就宣称实际扫描正常。

纯装配检查不查数据库、不发 HTTP、不创建 Timer／订单／预留、不修改状态；依赖存在不代表已有合法生产配置。数据库可用性、跨节点租约、实际扫描与在途任务积压仍由运行监控和独立环境验收负责，不写入启动探针。

共享 `aifuli.supply-chain.fulfillment.public-callback-base-url` 不做仁跃专属全局启动拒绝，避免启用仁跃改变其它单步协议。仅新仁跃单在受理事务中调用 `RenyueCallbackUrl.generate` 做 HTTPS origin／实际版本路径校验，缺地址或非法值使该次仁跃受理回滚；原单和其它协议继续按既有合同，不复制 URL 解析规则。

## 4. 发布与运行时约束

### 4.1 发布边界

沿用现有 `RenyueRechargeV2Metadata`：

- 能力恰为 CREATE_RECHARGE／QUERY_ORDER／RECEIVE_CALLBACK。
- 凭据集恰为 `merchantKey/privateKey`，拒绝单槽、缺项／额外 ACTIVE 项、身份或版本漂移。
- Connector／Offer／Extra 三个 Schema 均为 V1 空对象，禁止 ExpandParams 等扩展。
- 七行封闭状态映射、空错误表及不可追加保持不变。
- Offer 必须为 FIXED／CNY 整分供价、目标 MOBILE、单份；至少允许 quantity=1，不强求 min=max=step=1。
- 连接器 callbackPath 只接受精确模板 `/callbacks/suppliers/renyue/{connectorVersionId}` 或与实际版本 ID 一致的具体路径；其它路径在仁跃发布验证阶段拒绝。
- 新受理沿用 `RenyueCallbackUrl` 生成实际版本 HTTPS URL，并在检查点和摘要中冻结；旧单不重算。

发布／验证失败仍沿现有事务回滚，不保留半份配置、发布记录或 Outbox。合法草稿／退役历史版本不允许通过“当前白名单”重新发布。

### 4.2 最终出站地址复核

在 `RenyueSupplierAdapter` 实际构造并发送请求之前，对**原冻结 `ticket.baseUrl` 与最终请求 origin** 调用现有 `SupplierEndpointPolicy.validate`：

- 原 `baseUrl` 必须是 HTTPS origin（空路径或单个 `/`），最终请求必须与其 scheme／host／port 相同；两者分别核，禁止把含目录的旧 base 静默裁掉。
- 最终路径只能由本 Adapter 固定为 `/api/v2/getOrderRechargeInfo` 或 `/api/v2/getCardInquiryInfo`。
- 最终请求不得带 userinfo／query／fragment，不跟随重定向；凭据引用和最新配置不得替换原单地址。
- `SupplierEndpointPolicy` 的具体主机集合由部署环境通过既有 `aifuli.supply-chain.connector.allowed-hosts` 提供，本稿不填生产域名或默认值。
- 该策略只核语法、主机白名单与已知私网字面量，不声称覆盖 DNS 重绑定、所有非公网地址、TLS 证书或真实出口策略。

检查发生在已提交 marker／permit 之后，沿用未知事实与原单恢复；认证／地址策略失败不得新增 CREATE、切供或释放预留。

### 4.3 回调与 HTTP 合同

沿用既有精确路由和安全配置，不扩大 `/callbacks/**`：

```text
POST /callbacks/suppliers/renyue/{connectorVersionId}
```

- form 有界读取、严格 UTF-8、拒绝查询串参与认证；版本提示不是认证凭证。
- 回执按 cardshop 的 `equalsIgnoreCase` 规则比较，不 trim／Unicode 规范化；双号和目标仍精确校验。
- 成功事务提交后 HTTP200、text/plain、正文 `success`；处理失败 HTTP200、text/plain、正文 `fail`，不再返回错误 JSON。
- 内部错误码仅用于安全日志；响应和访问日志不得携带手机号、ReturnSign、私钥、原文或异常敏感消息。
- Nginx／网关原样转发正文和响应，不将静态站点或网关 200 当业务成功。远端可达和真实重投仍另行授权验证。

## 5. 新单资格与在途恢复

### 5.1 三层独立条件

| 层 | 证明内容 | 不能替代的条件 |
|---|---|---|
| 装配 | 制品含仁跃协议及完整运行依赖 | 不代表允许发布、下单或真实外呼 |
| 配置与商品准入 | 已发布 Connector／Offer、目标／数量／供价／回调／凭据、现有 Offer 白名单及已审核 SKU | 不代表已有供应商账号或正式额度 |
| 生产准入 | 独立供应商证据、商户／商品／额度／环境评审和授权 | 不由装配属性或测试通过自动取得 |

新受理还须满足原单路径的资格检查；缺商户共享额度配置时沿用现有失败关闭／Case，不以“暂时可用”伪造无限额。

### 5.2 停新单与在途单

- 停止新供给使用现有 **SKU 手动下架**（其影响覆盖关联 SPU／项目目录）或退役 Connector 阻断新路由；先核对影响范围与授权。Offer 退役属于合作移除，不作为可逆临时开关；需要仁跃专属可逆开关时另行设计权限、操作入口和回归。
- 正常停新单不得撤 Timer、回调、冻结凭据或改变原单资金规则。Metadata 与 Executor 保留，退役配置的新单资格与原单读取继续分离，既有订单可安全 QUERY／CALLBACK 收敛。
- 生产数据库中的已发布仁跃配置不能在装配关闭后继续正常新受理；历史单若因此失去 Metadata 解析能力，恢复会失败关闭并留证，不能靠删除原单或改新配置补救。
- 因安全原因必须立即切断出站时，独立停用环境出口／业务资格，并单独评估在途单风险；本稿不提供自动退款或重发动作。

### 5.3 回滚与版本兼容

- 新装配只向前启用，已产生的仁跃订单只能回退到仍包含仁跃 Metadata／恢复能力的制品，不能回退到无该能力版本。
- 协议、Schema、摘要或原单检查点变化必须另做版本设计；本稿不引入新迁移或兼容历史开发数据。
- 停新供给的回滚顺序：停止新单→等待／处理在途→核对账本和供应商事实→仍需要时才停用技术装配；不得直接删除注册或修改冻结内容。

## 6. 实施文件与测试设计

以下为评审后实现范围，不是本稿已交付：

生产：

- 新增 `RenyueProductionConfiguration`、`RenyueProductionAssemblyCheck`。
- `RenyueSupplierAdapter` 注入并复用 `SupplierEndpointPolicy`，更新唯一构造调用与测试夹具。
- 必要时在既有配置验证路径增加仁跃 callbackPath 精确校验，不修改公共接口或全局安全策略。

测试：

- 调整 `RenyueMetadataRegistrationContractTest` 的“默认无注册”历史合同为“默认装配关闭”，保留绕过注册和重复类型反例。
- 新增装配纯测试：属性缺省／false／true、缺失／重复／错类型 Metadata／Executor、缺 Timer／依赖／Outbox 调度 Handler 均失败，Timer／Outbox 任一 enabled=false 拒绝；启用且完整才通过。共享回调地址不参与其它单步的全局拒启，缺地址的新仁跃受理仍失败。
- 复用 `RenyueMetadataIntegrationTest` 验证真实 MySQL 发布／退役／漂移；保持生产默认路径关闭的隔离验证。
- 扩展 `RenyueSingleStepIntegrationTest` 与 `RenyueSupplierAdapterContractTest`，只以 loopback／合成凭据验证最终地址复核、精确 POST、回执大小写规则、`success`／`fail` 和原单资金幂等。
- 运行全部供应链单测／架构及所选真实 MySQL／契约、直接受影响网关／共享日志和本机 Nginx 合同；实际类名／命令／数量在实施计划固定，不累计历史报告。

测试不能替代：完整生产容器启动、正式商户／商品／额度登记、DNS／出口／TLS／公网回调、独立协议向量、失败重投、双 OS 进程／持续容量及小额灰度交易。

## 7. 完成判据与交付状态

本设计评审通过仅表示允许编写实施计划，不授权实现。后续本地实现完成必须满足：

1. 默认关闭且无绕过；启用装配的唯一性、完整性和安全错误分类可复现。
2. 新单／在途单分离，停新单不移除原单恢复能力。
3. 原冻结地址的出站复核、精确回调及资金规则均有测试证据。
4. 供应链与直接受影响共享组件的实际门禁全绿，文档如实记录未执行项。

“仁跃生产准入完成”仍须独立供应商合同证据、正式商户／SKU／额度、远端部署与公网回调、真实异常／重投及灰度回滚验收。本稿不关闭 C-02／C-03／C-04／C-06～C-08；当前 C-04 第20～22及24仍 PARTIAL，到店两项延期边界不变。
