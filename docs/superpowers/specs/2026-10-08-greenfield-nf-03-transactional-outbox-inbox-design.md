# 新项目 NF-03：LOCAL Outbox／Inbox 基础事务单元

日期：2026-10-08。代码核对 HEAD：`1e6b414ebdd1b1d1947f14bafa307f1dcb6b2039`；工作区包含已经有限验收但未提交的 NF-02 三文件。本规格基于其实际字节，不假称 HEAD 已含 NF-02。

**最新裁决：`NF03_INFRA_EXPANSION_DEFERRED_BUSINESS_FLOW_FIRST`（2026-10-08）。** 用户明确指出「我认为这属于过度设计了。当务之急是业务全流程跑通」。停止本片独立基础设施扩展，不继续holder替换、派生Scope、JDBC子对象包装或Druid全覆盖清理证明；这些未实施设计不再作为业务研发的一揽子前置。后续围绕真实目录发布、订单准入、华昇履约与资产／资金推进，所需事务能力直接服务具体业务切片，不先建设只有测试Handler的通用模块。业务原子性、同号幂等、资金不重扣及未知结果恢复仍须验证；连接清理风险保留事实，不改成已解决，不宣称整体B0或生产部署获准。替代业务方案尚需短设计与实际验收点，不把优先级调整当作全部代码、真实库／供应商或部署授权。下方原规格及§6.1保留为历史，不继续请求其确认。

**历史状态：`NF03_CLEANUP_DIRECTION_APPROVED_REVISED_SPEC_PENDING_REVIEW`。** 用户此前确认原详细规格，并同意仅限新执行器本次连接的细化方向；§6.1具体修订未确认、未实施、未运行测试。上述最新裁决优先，不按历史待确认项继续推进。

## 1. 目标与授权边界

证明有限本地 SQL 处理可以在一个真实供应链事务内完成：源 Outbox 栅栏、Inbox 去重、测试业务写入、Inbox 成功、源完成与提交前租约检查。该 Module 为后续真实目录消费者提供基础，不等于已实现目录消费。

用户已确认的约束：

- 旧 LOCAL Handler 保留 NF-02 的事务外兼容路径；新模式必须显式声明，不能 fallback。
- 新模式不创建周期续租；源锁持有到事务结束，过期必须回滚，持锁不是永久资格。
- 执行成功后，引擎不再独立 publish；明确回滚后且 claim 仍合法才可短事务 fail。
- 新 Inbox 加入执行器事务，保留旧 byte[] 摘要命名空间。
- 本片不包含子事件／Timer 追加，不绕过账本 flush 后写守卫。
- 仅注册测试 Handler，不注册生产目录占位 Handler、不启用生产者。

NF-02 状态为 `NF02_LIMITED_ACCEPTED_WITH_PROCESS_DEVIATION`。用户对该轮逐项 TDD 偏差的接受不延伸为本轮的普遍豁免。新片行为测试仍先 RED、最小修正再 GREEN；原来已成立的保护条件直接 GREEN 并如实记录。

## 2. 源码事实与设计选择

路径以下均相对 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/`。

- `main/java/com/aifuli/module/supplychain/infrastructure/outbox/OutboxDeliveryEngine.java`：当前所有 LOCAL Handler 均 dispatch 后另事务 publish；Handler catch 不适用于新模式的提交不确定异常。
- `infrastructure/outbox/OutboxDeliveryClaimService`：启动／完成／失败为真实短事务，先锁读再按当前 version、owner、token、状态及数据库时间 CAS。完成 Mapper 允许 CLAIMED／DELIVERING；新执行器必须额外要求 DELIVERING，不放宽旧 Mapper。
- `infrastructure/inbox/InboxService`：当前先 INSERT，冲突后锁读；没有摘要比较、实际版本返回或 RETRY→PROCESSING，MANUAL 也会返回可处理。
- `infrastructure/configuration/SupplyChainDataSourceConfiguration`：`supplyChainDataSource` 为 `BudgetRoutingDataSource` 包装 Druid；`supplyChainTransactionManager` 为 `SupplyChainTransactionObservationManager` 装饰真实 `JdbcTransactionManager`。不可当作另一个默认 manager 或 Hikari。
- `infrastructure/time/SupplyChainDatabaseClock`：经同数据源 JdbcTemplate 取 `CURRENT_TIMESTAMP(3)`，可参与当前事务；失败不回退 JVM 时间。
- `infrastructure/ledger/LedgerJsonEncoding`：已有有界基础 JSON 规范编码，不等于已有 BCS Schema／业务投影。
- `infrastructure/ledger/LocalLedgerIntentCollector`：生产 Outbox 槽仍零 DAL 失败关闭；flush 后 `LedgerPostFlushWriteGuardInterceptor` 拒绝全部 MyBatis 写及锁读，与后写 Inbox／源完成不能直接组合。
- 当前四个生产 Outbox Handler 不调用 InboxService；既有 Inbox 调用位于 `TimerOutboxInboxIntegrationTest`。没有真实目录事务型 Handler／生命周期。

**采用：独立代理写执行器＋事务外投递协调 Module。** 引擎只调用一个协调 Interface，锁、摘要、CAS、同步与异常判定集中在其 Implementation 内部；业务 Adapter 只负责封闭载荷校验和本地处理，不自行标源成功。

不采用：

1. 在引擎整个 deliver 上加事务：会把旧外呼纳入源锁长事务，也不能区分业务失败和提交不确定。
2. 仅为 Handler 加事务、其后照旧 publish：仍有业务提交／源完成双提交窗口，不满足目标。

## 3. 拟新增 Interface 与调用规则

以下是拟新增类型，不冒称已有 API；精确文件清单在书面规格确认后的实施计划冻结。

### 3.1 Handler 与不可变上下文

`TransactionalOutboxDispatchHandler` 扩展现有 `OutboxDispatchHandler`：

- 沿用 `targetName()`，增加 `consumerName()`：非空、128字符内，协议版本写入新命名空间；不从 payload 取消费者名。
- `prepare(immutableSource)`：检查 eventType、payloadVersion 和封闭 Schema，返回不可变的已校验载荷及规范化业务投影。无 SQL、无外呼、无领域效果；在源锁和身份核验之后、Inbox 之前执行，SUCCESS 去重也必须先校验。
- `handle(validatedMessage, OutboxDeliveryContext)`：同步完成有限本地写入；可委派加入当前供应链事务的应用 Module。禁止启动异步业务、外呼、写 REQUIRES_NEW、独立提交、子事件／Timer追加。
- 原 `dispatch(event)` 默认抛稳定协议异常，禁止绕过上下文运行。旧接口不要求所有旧 Handler 改造。

`OutboxDeliveryContext` 包含源内部 id、eventId、owner、fencingToken、attemptNo；只由引擎已取得的真实 claim 和 workerId 构造。上下文不接受 payload 中 token，也不把 claim.version 当持续有效版本。

已校验消息不暴露可修改的 DO／JsonNode 或 byte[] 别名；基础编码复用 `LedgerJsonEncoding.canonicalBytes`，摘要由基础设施对规范化投影计算完整 SHA-256，不让 Adapter 随意传入现成摘要绕过比较。

本片 src/test 采用独立 `NF03_TEST_JSON_V1` 命名空间和封闭技术载荷，例如仅允许非空 `businessKey`、精确整数 `amount`；不把测试载荷冒称生产 BCS 协议。未来 BCS consumer／Schema 必须另冻，当前 `appendLocalIdempotent` 的失败关闭不变。

### 3.2 投递协调与执行器

事务外协调入口拟为 `TransactionalOutboxDeliveryService.deliver(claim, workerId, handler)`，要求调用线程无活动事务；不能以 REQUIRES_NEW 悄悄挂起已有业务事务。它调用另一 Bean 的 `TransactionalOutboxExecutor.execute(...)` 真实代理。

执行器使用 `@Transactional(transactionManager="supplyChainTransactionManager", rollbackFor=Exception.class)`。从无事务的协调入口进入，必须是新的实际写事务。入口核活动同步、非只读、供应链 ConnectionHolder 与 manager 观测 Scope 归属，不因线程上存在任意事务就放行；错 manager、无代理、rollbackOnly 或归属不明在业务 SQL 前失败关闭。

执行器内部可包含小的租约守卫和本次完成回执，不对Handler暴露事务控制权。回执每次创建、线程／调用专属，不用静态共享结果或复用ThreadLocal；完成状态只由Spring `afterCompletion` 记录COMMITTED／ROLLED_BACK／UNKNOWN，初态UNKNOWN。§6.1修订建议另外记录本次JDBC操作阶段与清理证据，不得由连接方法返回值伪造Spring完成状态。

正常返回必须由协调层核对完成回执COMMITTED及本次清理证据，才报告 `COMMITTED` 或 `COMMITTED_DEDUPLICATED`；方法体返回不等于提交成功，线程解绑也不等于连接清理无异常。§6.1建议在无法证明清理正常时保守返回技术未确认结果，同时保留数据库已提交证据、不补fail或重投；此修订尚待确认。入口确认失格且无业务调用可返回 `LEASE_LOST`，源无完成动作。

## 4. 固定事务顺序与租约守卫

1. 以 id 当前锁读源 Outbox；不存在／非 DELIVERING／owner、token不匹配／租约为空或 `leaseUntil <= databaseNow` 均为失格，不开始 Inbox 或业务。
2. 核数据库源与 claim 的不可变信封、业务身份和内容一致：eventId、聚合四列、targetType/name、payloadVersion、payloadJson、attemptCount/maxAttempts及traceId/correlationId/causationId；payload 用持久化读取后的完整内容比较，不以可变状态、version、updatedAt 的变化误判。来源不是 LOCAL 或与所选 Handler 不匹配则完整性失败，不能转交别的 Handler。数据库源才是 handle 的载荷真相。
3. 保存锁后当前 version 和有效 leaseUntil；本片不延长租约。Handler prepare 校验与有界规范编码之后，取得 Inbox 当前行锁及真实 attempt。
4. PROCESS 调 handle；ALREADY_SUCCEEDED 跳过业务，仍需完成本次合法源；MANUAL_BLOCKED 抛封闭异常，不伪成功。
5. PROCESS 以真实 Inbox version、PROCESSING 前态执行 SUCCESS CAS，必须1行；已成功重复不二次更新 Inbox 时间/version。
6. 再取库时钟核仍有效，按当前源 version、owner、token及 DELIVERING 资格完成源 CAS，必须1行；保存完成后的预期 version。Mapper 的旧宽状态协议不作为新模式合法依据。
7. 注册的 `beforeCommit` 守卫使用同连接数据库时间，再核保存的有效期限，并核当前事务内源是本次预期 PUBLISHED、token／attempt／身份未变、租约已由本次清空；失格或异常抛出使整个单元回滚。校验必须实际发起当前读，不能命中MyBatis旧一级／二级缓存或把已清空leaseUntil当作失格，也不能只看内存布尔标志。具体专用查询在实施计划冻结，不通过改全局缓存配置扩大影响。
8. 真正提交之后才由协调层确认结果。所有路径同步释放本次回执／上下文；stop 不强制撤销已开始业务、不伪改源状态。

源锁覆盖第1步至事务结束，新领取者 SKIP LOCKED 不得接管锁内源；竞争同一源的另一执行者锁后再次核当前状态，终态不能再执行业务。新模式不创建 NF-02 周期登记或 future，既有心跳分支仅用于旧模式。

**时间保证的精确上限：** 守卫证明提交前最后一次数据库时间观测仍早于保存的租约期限；不保证网络发送、数据库物理 COMMIT 或其它同步回调结束的时刻仍未过期。没有原子数据库提交时间条件，不能宣称“物理提交瞬间绝不越期”。本片 Adapter 不注册守卫之后的新业务写／耗时同步；测试必须区分守卫超期回滚与 COMMIT 结果不确定。后续接入预算／超时只能缩小窗口，不能追认为远程恰一次。

## 5. Inbox 协议与旧入口兼容

### 5.1 新模式

新增事务型入口要求 MANDATORY 加入本次供应链写事务，并验证同 ConnectionHolder／观测归属。Inbox锁序只能在源之后、业务锁之前。

- 按 `(consumerName,eventId)` 参数化 XML 排他建槽：`INSERT ... ON DUPLICATE KEY UPDATE id=id`，不指定自增id；随后当前锁读真实行。原唯一键不变，不以 affectedRows 判首次。
- 新插入 PROCESSING/version0；重复分支不得修改摘要、状态、version或时间。不可捕获普通 INSERT 唯一冲突后在原事务升级共享锁。
- 所有状态先比较完整32字节摘要：不同即 `SystemIntegrityException`，SUCCESS也不能吞掉异载荷。
- 同摘要 SUCCESS 返回 ALREADY_SUCCEEDED；PROCESSING 返回 PROCESS；RETRY 以实际 version 执行30→10 CAS并返回递增后的真实version；MANUAL 返回 MANUAL_BLOCKED。未知状态是损坏，不当可重试业务。
- 不可变 attempt 返回 inboxId、version、封闭 decision；SUCCESS/失败转换都要求 PROCESSING和真实version，0行抛异常。失败回滚不另事务持久化 Inbox 成功或失败；原有 RETRY/MANUAL 数据只按当前协议裁决。

### 5.2 旧 byte[] 入口

保留 `tryStart(String,String,byte[],String)`、`succeed`、`fail` 调用形态及 `inboxId()`／`shouldProcess()` 访问方式，仍按原始byte[] SHA-256，null仍按旧空字节语义。旧consumerName不改、不复制SUCCESS、不重算摘要。

共享排他建槽、摘要核对和状态CAS算法；旧 attempt 增加实际 version／decision 可读能力，调用者不能继续在重试时传0。当前仓内调用只构造服务返回值、不直接new旧record，但该 Java record 的构造／反射形态不是承诺保留的外部二进制协议，实施计划须明确实际调整与所有调用者。

旧入口仍可独立短事务调用，不能据此宣称它与调用者业务同提交。旧 MANUAL 不再返回 shouldProcess=true，而抛稳定阻塞异常以免旧 boolean 调用者跳过后误称成功；旧 SUCCESS 返回false；PROCESS／合法RETRY返回true和实际版本。旧异载荷此前被吞掉、MANUAL此前被放行均是有意安全修正，要有定向RED及兼容回归，不用“保持兼容”掩盖行为变化。

MySQL唯一键采用现有 collation，不加Java小写／trim身份变换、不改DDL。补大小写／重音数据库等价键与三事务竞争测试；事件编号业务唯一性仍以原Outbox约束为准。

## 6. 异常阶段与失败转换

协调层依据本次完成回执与异常发生阶段，不能单凭异常类名猜SQL是否提交。

- **入口已失格**：无业务写／Inbox动作，返回LEASE_LOST；不fail。
- **业务、prepare、摘要／MANUAL、CAS或守卫异常，且明确ROLLED_BACK、无提交尝试、代理清理正常**：归类ROLLBACK_CONFIRMED；不在失败事务里执行fail。协调异常保留完整cause，Handler与失败转换的两个原因都可追溯。
- **事务获取失败、没有完成回执、rollback/cleanup异常、UNKNOWN、COMMITTED但随后抛异常，或进入物理提交后发生异常**：归类OUTCOME_UNKNOWN_OR_TECHNICAL；不补fail、不再次handle。即使收到ROLLED_BACK，物理提交尝试后的技术异常也不自动改归可退避，优先保守处理。
- 方法体返回但实际ROLLED_BACK（例如localRollbackOnly）不是成功：执行器返回前须检测本次及加入的事务rollbackOnly并抛封闭状态异常，取得ROLLED_BACK回执后才按明确回滚处理。若未取得这一明确阶段证据则保守归技术不确定，不fail，绝不记录PUBLISHED已确认。

为证明“无提交尝试”，不能假设 `beforeCommit` 执行过就代表已进入物理commit。明确回滚可退避限定为方法体抛异常或本次守卫抛异常后代理完成的回滚；正常方法体返回后的其它提交异常保持技术不确定。捕获中不得自行把回执设为ROLLED_BACK或伪造afterCompletion；采用具体阶段标记和回执联合判定。

引擎新模式分支必须位于旧 Handler catch之外，且不调用scheduleRenewal／独立publish。ROLLBACK_CONFIRMED才经既有 claimService.fail 代理重新当前读核资格，按源持久化attempt/maxAttempts与原退避算法安排RETRY／DEAD；不在NF-03增加同轮事务重跑。fail false为失格，fail异常为技术失败并保留原因，不循环fail。

稳定原因集中定义，不输出异常类名作持久业务错误码：Handler异常沿用 `OUTBOX_HANDLER_FAILED`；载荷／身份完整性使用 `OUTBOX_TRANSACTION_PROTOCOL_INVALID`；MANUAL使用 `OUTBOX_INBOX_MANUAL_BLOCKED`；CAS损坏使用 `OUTBOX_TRANSACTION_STATE_CONFLICT`；单独租约失格不写失败码。新增码均在64字符限制内。

日志在确认提交或fail代理true返回后才写结果；死信单次warn，重试debug，技术异常按固定类别限频。记录eventId/id/token/attempt、稳定原因及耗时，不输出targetName、payload、规范化投影、摘要原文或异常文本／ThrowableProxy；内存异常链不裁剪，因果保留与日志脱敏分开。

### 6.1 本次连接清理观测修订设计（方向已同意，具体设计待确认）

用户确认规格后，只读核对NF-02实际测试classpath和本机对应源码，发现本节要求尚不能仅靠现有回执实现。NF-02 `runs/19-final-surefire/aifuli-module-supply-chain-server-surefire-reports/TEST-com.aifuli.module.supplychain.infrastructure.outbox.OutboxDeliveryEngineTest.xml` 的 `java.class.path` 实际使用 `spring-jdbc`／`spring-tx` 6.2.18；不能仅据Spring Boot BOM的默认6.2.15猜运行版本。本轮没有重新执行测试。

核对源为 `~/.m2/repository/org/springframework/spring-{jdbc,tx}/6.2.18/` 下对应 `*-sources.jar`：

- `AbstractPlatformTransactionManager.processRollback/processCommit` 先触发afterCompletion，最后才调用cleanupAfterCompletion；完成回执在物理连接清理之前取得。
- `DataSourceTransactionManager.doCleanupAfterCompletion` 在解绑资源后重置连接；对setAutoCommit／重置异常捕获Throwable并debug记录，随后继续releaseConnection及holder.clear。
- `DataSourceUtils.releaseConnection` 对close中的SQLException／其它Throwable也捕获并debug记录，不保证异常穿出事务代理。
- 本仓 `SupplyChainTransactionObservationManager.commit/rollback` 透明委派及注销status，不观察被底层吞掉的重置／close异常；本轮不修改该manager。

因此 **ROLLED_BACK回执＋业务异常穿代理＋线程资源已解绑，不能证明物理连接清理正常**。以这些条件直接构造ROLLBACK_CONFIRMED会违反§6／§8.2(9)；同样不能把COMMITTED回执加解绑检查表述为全部连接清理无异常。不扫描debug日志当结果、不伪造回执，也不以故障测试专属标志补充生产不可见的判据。

用户随后对“仅限新执行器本次连接”的细化方向明确回复「同意」。这只批准设计细化，不是对以下具体安装方案、保证范围或编码的预先批准。

#### 6.1.1 源码依据与备选

Spring6.2.18的 `ConnectionHolder.setConnection` 是protected，不是public；`getConnectionHandle()`虽然public，但默认 `SimpleConnectionHandle` 内连接引用为final，holder还缓存currentConnection。不能以“反射改一个字段”或伪称公开setter实现保持holder身份的包装。

`JdbcTransactionObjectSupport.setConnectionHolder(ConnectionHolder)` 则为public；实际root transaction object继承该类。manager自身的 `newConnectionHolder`／`mustRestoreAutoCommit` 等标志在私有transaction object中，与父类holder引用分开。公开替换holder引用不改这些标志，源码上manager的commit／rollback／reset／release均经该引用取连接；仍须真实代理运行证明，当前只是静态可行性判断。

建议采用**全新事务入口的受控holder替换**，把所有机制放在新执行器内部的Module，例如包内 `OutboxTransactionConnectionObservation`，不增加全局BeanPostProcessor或AOP扫描。两个备选不采用：

- 保留holder身份并反射改ConnectionHandle／currentConnection：依赖Spring私有状态，无法保证清理及版本兼容。
- 全局替换DataSource／manager或加Druid Filter：影响旧Handler、预算与其它事务，超出本轮授权。若本次方案无法闭合，则停报，不自动切换此路线。

#### 6.1.2 安装前置条件与一次性替换

安装位置在真实事务代理已完成begin、执行器方法入口、源锁SQL和任何Inbox／业务SQL之前。协调入口仍要求无活动事务、无同步、无预绑定供应链资源；不得借此挂起、加入或复用外层事务。

一次性步骤：

1. 取得当前代理 `DefaultTransactionStatus`，核newTransaction、newSynchronization、无savepoint、未completed／rollbackOnly；其transaction object必须为 `JdbcTransactionObjectSupport`。同步集合只允许本次可信manager的入口Scope，不允许已有SqlSession／collector／任意业务同步。原holder需同线程绑定、同步、非rollbackOnly、isOpen=false，入口Scope必须只登记当前root status且owner为实际供应链manager。
2. 保存原holder、root object、入口Scope和manager身份；创建 `Connection` 观测包装，其delegate为原holder连接的**原对象**，不unwrap成物理连接、不另借连接。包装、回执与ownerThread本次独占。
3. 通过 `new ConnectionHolder(observedConnection, true)` 建新holder，复制synchronized标志与原绝对deadline（如存在，不重新起算），不复制未知引用计数或放宽rollbackOnly。使用 `JdbcTransactionObjectSupport.setConnectionHolder` 替换root引用，并在**同一个supplyChainDataSource资源键**上unbind原holder、bind新holder。三项引用的改变全部是同步Java操作，无SQL、无外部调用。
4. 现有manager入口Scope仍指向原holder，不能在替换后假称它匹配新holder。通过已有公开 `registerScope(owner,newHolder)` 注册本次匹配Scope，并在其已有公开status集合登记同一个root status；不修改旧Scope私有holder。这个派生Scope只能由已验证入口Scope导出，不能让无manager／错manager入口伪造归属。
5. 核root holder、线程绑定holder、派生Scope holder三者同一对象；所有同步均与本次owner归属一致，之后才进入业务。后续同manager的REQUIRED加入将由现有manager捕获新holder并复用派生Scope；root status在原Scope与派生Scope都仍可见，localRollbackOnly观测不能漏掉。原Scope保留到真实afterCompletion，状态清空及manager句柄注销仍由原逻辑完成。

若安装任一步异常，在没有业务SQL的前提下条件恢复原root holder及资源绑定；恢复只能操作仍属于本次的对象，不覆盖陌生资源。派生同步若已注册不能用clearSynchronization扫掉其它回调，标记本次安装失败并保留它的无业务回调到结束。安装／恢复任一不确定即技术未确认、零fail；原holder框架回滚与关闭仍由manager负责，不能finally另close制造双释放。若资源已变成陌生对象则停止本次业务并保留故障，禁止盲目“修好”线程。

**拒绝而不猜测：** 当前切片不设计预算接入；协调入口有 `BudgetContext.current()` 或实际delegate为 `BudgetConnectionWrapper` 时零业务失败关闭，不能包装后忽略它内部另有cleanupFailed标志。未来预算组合另设计，不改现有预算类。其它不能验证所有权或清理能力的连接形态也不得宣称CLEAN；故障测试包装必须包实际Druid连接并走同一生产判据，不能额外给生产不存在的通行证。

#### 6.1.3 观测内容、包装逃逸与异常保留

观测状态与Spring完成状态分开：记录install成功、BODY／BEFORE_COMMIT／FRAMEWORK_COMPLETION／CLEANUP阶段、commitAttempted／commitReturned、rollbackAttempted／rollbackReturned、afterCompletionSeen、resetFailure、closeAttempted／closeReturned及接口异常。标志在真正委派前或后分别设置，不能将 `beforeCommit` 标志直接当物理commit标志。本次同步的beforeCompletion只做无SQL、无外呼、不可抛业务异常的阶段切换，使manager随后可调用commit／rollback；afterCompletion再切换CLEANUP。beforeCompletion在提交前守卫失败后的回滚路径也会执行，不能把它当成功或commitAttempted证据。

该阶段判断并非对调用者身份的安全认证：它不能区分beforeCompletion之后其它回调直接拿连接调用commit和manager自身调用。因而本片仅接受可信、同步、有限SQL Handler；禁止Handler注册独立的beforeCompletion／afterCommit／afterCompletion业务或事务控制回调，返回前核同步集合仅包含本次已知基础设施同步，出现额外未知同步即整事务失败关闭。不得宣称包装能防住任意恶意插件／回调；若未来接入其它框架同步，需先评估并另设计白名单，不放宽入口原Scope要求。

- commit／无参数rollback在委派前记attempt，委派成功后记returned；捕获实际Throwable保留原对象，再按原接口传播。InvocationHandler须剥离InvocationTargetException保留实际cause，不用反射包装类型误分业务错误。业务阶段直接commit／rollback／close／abort／更改autoCommit拒绝并标完整性失败，不能让业务自行提交；按本片约束不增加保存点或独立事务能力。
- afterCompletion只保存Spring状态并切换清理阶段，绝不在该回调撤掉观测连接。随后框架的setAutoCommit、setTransactionIsolation、setReadOnly及close全部仍通过新holder的同一个包装；即使Spring catch后正常返回，本次reset／close错误也已经被回执捕获。close多次调用或未调用不能记VERIFIED；不在业务catch／协调finally补commit、rollback或第二次close。
- 以固定技术枚举分类记录首个原因及有限后续原因，保留原业务cause，清理错误作为cause／suppressed可追溯；观测记录不得反过来吞掉delegate异常。清理失败时即使Spring回执ROLLED_BACK仍零fail，即使COMMITTED也不报告整个调用清理成功。捕获异常只作观测，不自动恢复连接／调池discard／abortInternal。
- `unwrap(Connection.class)` 返回包装自身；对会暴露Druid／驱动／Budget原连接的unwrap拒绝，`isWrapperFor`必须一致，不实现可取裸delegate的ConnectionProxy接口。Statement／PreparedStatement／CallableStatement及DatabaseMetaData包装的getConnection返回观测连接，ResultSet.getStatement返回对应观测Statement；这些子包装的unwrap／isWrapperFor也仅允许自身支持的标准接口，不把裸子对象经vendor接口放出。metadata取得的ResultSet同样包装，原getStatement为null时保留null。这些包装不绕过池、不修改SQL或超时。Object方法采用安全固定toString和身份equals/hashCode，不输出JDBC URL／账号／delegate文本。禁止业务保存连接到其它线程或使用vendor raw连接。
- 所有本次操作必须在ownerThread；跨线程使用拒绝并保留完整性故障，不能把关闭责任转给后台线程。包内回执不给Handler修改；Handler仍只能经业务Interface运行有限本地SQL。

**保证范围：** 能捕获穿过观测包装的JDBC调用所抛Throwable，包括之后被Spring吞掉的reset／close异常；不能捕获delegate内部已吞掉、从未穿过包装的异常。不将“方法正常返回”泛化成池／驱动内部从未出错。连接创建／事务begin发生在安装之前，异常一律技术未确认、零fail，不冒称已观测它们的reset／release。

#### 6.1.4 框架释放后拆除与分类

不在handle finally或afterCompletion恢复原连接。必须让真实manager先用新holder完成commit／rollback、reset及release，再由协调入口在代理返回／抛出之后核：root status已completed、本次同步及供应链资源已解绑、真实afterCompletion已发生、close完成证据及无reset／close故障、原／派生Scope公开可见的completed与statuses清空。manager句柄注销仍依赖已读源码中commit／rollback的finally语义及现有manager门禁，不假称生产有读取私有handles的公开方法；不为新判据反射manager内部Map或新增共享manager入口。

此时不把原holder重新bind回线程，不保留第二个可用事务。仅对**已完成且仍指向本次新holder**的root object以公开setter清空holder引用，并reset本次旧／新holder的本地标志、释放协调层的连接／scope强引用；未completed或发现陌生归属时不强行清空，归技术故障而非正常拆除。移除本次引用不等于替代框架连接释放；不额外借连接验证close、不在已归还的物理连接上查询。

新holder自然只属于本次代理事务，同线程下一事务由未改动manager重新建立holder／Scope；新旧holder不共享后续状态。真实测试必须验证异常和正常路径均无遗留资源；无新ThreadLocal，无跨线程复用回执。

清理证据建议三态：`VERIFIED`／`FAILED`／`UNVERIFIABLE`，初态UNVERIFIABLE。VERIFIED要求实际清理链可观测且全部检查成立；FAILED包括任何已观测reset／close等错误；close正常返回但底层清理能力不足仍为UNVERIFIABLE。**只有VERIFIED可满足§6的“代理清理正常”；FAILED和UNVERIFIABLE一律不自动fail／重投。** 已提交证据与技术清理故障分别保留，不能把COMMITTED＋清理未知改写成数据库未提交。

#### 6.1.5 实际Druid盲区：不能伪称严格门禁已闭合

本次另核NF-02实际classpath中的Druid1.2.28及对应sources.jar：

- `DruidPooledConnection.close/recycle` 将连接交回池，返回正常并不等于物理连接被关闭。
- `DruidDataSource.recycle` 中holder.reset／池校验等可抛异常，但catch内部会discard、写error及增加recycleErrorCount，不必将原原因抛给外层；回收后外层包装可能只看到close正常返回。
- `DruidConnectionHolder.reset` 经内部物理conn修改设置，清理statementTrace时又经 `JdbcUtils.close`；这类更深层捕获也不必到达外层包装。连接事件listener不能因此保证捕获全部reset错误；close之前的connectionClosed通知也不是池回收成功回执。

因此受控holder替换可弥补**Spring层**盲区，但不能独自闭合“任何底层物理清理失败都禁止自动fail”的完整门禁。不能把closeReturned、Druid pooled.isClosed、曾捕获holder.isDiscard=false或共享池统计未变拼成严格证明；池归还后holder／物理连接还可能由另一线程重用，不能在外层继续操作或归因。共享recycleErrorCount／lastError也不是本次独占原因，不拿它们替代回执、不增加全局日志采集专项。

严格按前节分类，当前实际Druid路径在没有额外可信回收证据时仍UNVERIFIABLE：即便本次明确回滚、外层未观测异常，也不能安排自动fail。正常数据库提交仍可证明，但不能通过清理VERIFIED门禁报告整个投递调用成功。这会使原§8.2(1)/(2)的完整成功／回滚后RETRY验收暂不能成立，是**显式新增限制与技术阻断，待用户确认，不是静默降低原规格**。

不通过只在test故障DataSource留下“池内失败”flag解决生产不可见性，不注册生产目录Handler规避，也不以非Druid连接的成功测试替代本仓实际数据源。后续若要完成上述整体验收，仍需另给出本次池回收的可信观测方案；若必然要改共享池／manager，先重新取得范围授权。当前可确认本节修订作为Spring层观测设计，但完整实施计划仍不冻结，所有运行证据NOT_RUN。

#### 6.1.6 新增门禁（全部NOT_RUN）

1. 真实代理下公开holder替换成立，root／TSM／派生Scope同身份，MyBatis与JdbcTemplate用同一CONNECTION_ID；不增加连接、事务或全局Bean替换。保持root本地rollbackOnly及嵌套REQUIRED传播，原Scope／派生Scope不泄漏。
2. 安装前无源／Inbox／业务SQL（manager的begin已发生，不冒称整条路径零数据库操作），不接受外层事务／已打开SqlSession／collector／预算连接；各安装步骤故障恢复原归属、零业务／零fail、框架仅释放一次，不反射Spring私有栈。
3. 真实回滚后setAutoCommit或close抛SQLException／RuntimeException，Spring吞异常仍由生产观测层记录FAILED；核真实ROLLED_BACK、业务表全回滚且零fail。成功commit后同类清理故障保留COMMITTED证据但不报清理成功。
4. commit委派前故障和commit真正成功后抛异常，均commitAttempted=true、零补fail；rollback抛异常或正常返回但无afterCompletion／close证据均失败关闭。beforeCommit守卫异常不冒充commitAttempted。
5. Statement／metadata／unwrap等拿不到裸连接，跨线程／直接业务commit／close不绕过；秘密哨兵检查格式化、参数和ThrowableProxy，不用框架debug日志判结果。
6. 测试诱发真实Druid内部recycle吞异常，与生产观测仅见close返回的结果对照，仍必须UNVERIFIABLE、零fail；不能有测试专属生产通行证。正常Druid路径也不得无依据升VERIFIED。
7. 代理退出后无重新绑定原holder、无二次close、无ThreadLocal／Scope／manager句柄残留；同线程下一事务和旧LOCAL均保持原holder路径。当前语义不满足的原整体验收项如实阻断，不能改断言削掉VERIFIED检查取得GREEN。

## 7. 范围与独立进程影响

拟实施候选限于：Outbox引擎的新旧显式分派、事务型契约与context、事务外协调／真实代理执行器及其内部回执守卫与§6.1本次holder／连接观测，InboxService/Mapper/新增Inbox XML，必要稳定码与单测／集成／架构测试。§6.1为待确认候选，不是可立即实施的追加授权。可使用现有Mapper方法，不顺手重写claim服务或旧Handler。注册器继续唯一target规则；若需额外启动校验，仅针对新契约，不改变旧消费者业务。

本片不改：

- Timer引擎／Handler／writer／身份账本、迁移与历史类；无事务型Timer交付结论。
- LocalLedgerIntentCollector、写守卫、预算包装、事务管理器装饰器、Druid配置、POM／YAML或DDL；不打开BCS追加或生产collector Outbox通道。
- 四个旧Outbox Handler及外呼、资金／订单／路由／目录商业DAL、前端或其它独立进程。
- 真实目录刷新生命周期、供给快照、分页／叶子Schema、生产者清单、目录fanout、业务锁序后账本收尾协议。

影响限于独立SupplyChainServer中的Outbox显式模式和Inbox安全修正；其他7个进程不接入。旧Handler均经LOCAL旧模式，原至少一次和双提交窗口不变。供应链Module不得读写system/member等库，不新增Feign或其它远端依赖；infrastructure不反向依赖目录DAL。架构门禁复用 `SupplyChainModuleArchitectureTest`，新规则补事务型测试业务无生产注册／旧外呼不走源锁事务。

**限制不解除：** 当前无BudgetContext的Druid调用仍透明委派旧池；本片不自动set预算或宣称连接／锁／SQL等待有新硬上界。源锁短事务的测试证明不等于容量、背压、预算、完整事务重跑及可部署性通过。没有生产新Handler，因此这些剩余条件在真实目录启用前另片解决，不借本片启动空消费者规避。NF-01 M1池释放问题未修复，阻断真实验证时先报告，不暗改池。

## 8. 自动化门禁与证据

所有NF-03用例当前 `NOT_RUN`，没有新增通过数量。本片不新增HTTP/RPC公开接口，主要契约用`*Test`及真实代理`*IntegrationTest`证明；既有`*ContractTest`作为兼容门禁，不能用其总数替代新事务用例。

### 8.1 纯逻辑／模式契约

- 新旧分派：旧Handler的启动／续租／独立publish保持；新模式零scheduleRenewal、零外层publish，旧dispatch绕过抛异常；未知目标／缺Handler沿NF-02失败关闭。
- context不信任payload令牌；不可变消息无DO/数组/JsonNode别名；版本／eventType校验先于SUCCESS去重。
- 完成回执与阶段组合：COMMITTED+正常清理才成功；ROLLED_BACK+明确异常才退避；UNKNOWN、COMMITTED+异常、commit阶段异常及rollback/cleanup异常零fail。
- 新attempt真实version、状态决策及错误码；秘密哨兵检查formattedMessage、argumentArray和ThrowableProxy，限频类别及窗口独立。

### 8.2 真实MySQL／Liquibase／Spring代理

使用Testcontainers MySQL8.4、现有Liquibase、真实供应链manager/Mapper/claim/Inbox；测试仅关闭背景扫描并注册技术Handler。不得mock状态转换或用外部业务库。

1. 真实有效claim经引擎新分支，写入src/test专属临时技术表，外部新事务同时看见业务行、Inbox SUCCESS和源PUBLISHED；核同物理连接，无独立二次publish。
2. 在业务写后、Inbox成功后、源完成后分别抛异常，穿代理明确回滚；三者均无部分提交，合法claim之后才RETRY。业务表仅由测试fixture DDL建立，不写生产changelog、不借资金/商业表当夹具。
3. 库时钟租约超期：入口过期零Handler；Handler之后或beforeCommit库时钟超期使所有SQL回滚。时间推进可在测试替身中保留真实数据库查询再返回可控超期观测；不能把它称物理COMMIT越期实验。纯真实时钟用有界等待补一个超期回滚证据，等待失败只算夹具失败。
4. 源持锁时另worker真实claimBatch SKIP LOCKED不能接管；锁后竞争执行者读取终态不重做。旧token入口失格、新owner行不被旧者覆盖；无周期心跳等待自身源锁。
5. 同摘要SUCCESS跳过业务但完成合法源；SUCCESS异载荷／不支持Schema仍失败；PROCESSING恢复、RETRY非0version迁回并成功、MANUAL阻塞不完成源。
6. Inbox排他建槽同键三事务，分别创建者提交和回滚；等待者不改摘要／时间、不丢版本，源和Inbox锁序无倒置；补数据库等价大小写／重音键。
7. 旧byte[]入口首建／成功重复、异字节冲突、RETRY真实version及MANUAL行为修正；已有旧SUCCESS摘要原字节不变，不插入新协议同名副本冒充迁移。
8. Handler localRollbackOnly或嵌套REQUIRED失败不得被正常返回记成功；代理回滚证据与表状态一致。无事务／错manager／只读／同线程下一事务的资源归属与清理分别验证。
9. 物理commit失败／rollback失败／cleanup失败用故障代理DataSource包住测试真实连接，保留实际afterCompletion状态：所有不确定分支零fail／零重投。不得据断线XML称所有网络结果已可确定，也不得重用NF-02没有该模式的测试数量作证明。
10. 旧四Handler的模式兼容和NF-02引擎30项回归；没有生产目录target注册或生产者新增，BCS入口及collector Outbox失败关闭、flush后守卫仍成立。

每个新行为先取得定向修正前RED，编译、反射、Docker、断言助手或0执行报告不能记行为RED；GREEN使用同业务断言，签名调整保留前后源码。真实代理已有保护直接GREEN须明确，不为补绿扩大候选。

### 8.3 最终选集与范围核验

书面规格确认后在实施计划固定JDK21、仓外独占副本、必要依赖构建、API/server全部Surefire、全部server契约及NF-03相关真实MySQL选集，包含NF-02指定三类回归；新增测试名称先冻结，再列实际Maven命令。不以占位命令或未生成XML称已通过。

保留源码SHA256、受保护文件清单、Maven/runner退出码、原XML和唯一class+method集合；重复引擎单测不另累计。最终对照本规格逐项核证据，先规格后质量／安全自查；用户未授权独立代理，不能填写独立passed=true。未提交NF-02文件作为新片受保护起点，不恢复HEAD覆盖已验收工作。

联调文档见 `docs/集成测试.md` §7.90。仅有限验收不解除生产消费者启用和整个B0门禁。

## 9. 设计工作清单与下一步

**本节原清单现为历史：** 用户已要求业务全流程优先；下方两个未勾选项不再要求用户确认或作为业务推进条件。下一步回到真实价格／目录发布这个首个业务断点，按实际代码给出精简设计，必要事务／幂等与业务同片验证，不继续本片基础设施扩展。

- [x] 核当前源码、独立事务绑定、旧Handler／Inbox调用者和NF-02工作区基线。
- [x] 说明分片与合并两路线，用户选择基础能力路线。
- [x] 提交事务边界讨论，用户明确「认可」；无视觉布局问题，采用文字讨论。
- [x] 细化Interface、异常、兼容和测试门禁，并做本会话文档一致性自查。
- [x] 用户确认本书面详细规格（不仅是此前第一部分边界），明确回复「确认」。
- [x] 用户「同意」仅限新执行器本次连接的清理失败观测细化方向；完成Spring公开接口及Druid实际版本静态核对，不作运行可行性声明。
- [x] 写入§6.1受控holder替换、同连接／Scope、框架释放后拆除与三态清理证据的修订设计，标清Druid内部盲区及新增限制，完成本会话一致性自查。
- [ ] 用户确认§6.1具体修订（含池内清理不可证明时不自动fail、严格门禁仍阻断），不把方向批准当具体设计批准。
- [ ] 闭合实际Druid清理证据之后再冻结完整实施计划、文件／命令／检查点；如需扩改共享设施另先授权，执行方式与编码授权再确认。

没有实施、没有测试运行或独立审查结论。NF-03基础单元之后还需解决账本生产通道／flush收尾、预算及容量、Timer事务型路径与真实目录业务，按依赖分片，不在本规格下顺带交付。
