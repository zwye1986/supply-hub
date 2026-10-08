# NF-02：Outbox 投递资格与结果真实性收口

日期：2026-10-08。源码核对基线：`1e6b414ebdd1b1d1947f14bafa307f1dcb6b2039`。

## 1. 授权与交付边界

用户先在 NF-02 小片建议后回复「同意」，随后对书面设计明确回复「确认」，并选择「1」在当前会话按检查点执行，之后要求「继续」。实施计划见 `../plans/2026-10-08-greenfield-nf-02.md`；三文件实现与隔离门禁已完成，有限结论及过程偏差见本文 §8 和 `../../集成测试.md` §7.89。未委派独立审查，不暂存、提交、推送、部署、访问真实业务库或调用真实供应商。

新项目无旧机制 Timer 存量的裁决继续有效，见 `2026-10-08-greenfield-business-closure-design.md#2-交付范围收敛`。不恢复旧迁移、维护屏障或 Druid 日志专项；历史失败证据不改通过。

NF-02 只修复现有 Outbox 引擎对启动／完成／失败／续租结果的使用及未实现投递的伪成功。**不交付源 Outbox、Inbox 与目录业务同事务提交**，不接目录生产者或商业消费者，不取消预算／完整事务重跑等未完成契约。通过后仍不能称整体 B0、目录发布、订单资金或华昇首单完成。

关联：

- 既有可靠消费契约：`2026-10-05-catalog-reliable-consumption-prerequisite-design.md` §2、§3.2、§4.4、§5。
- 商业主线：`2026-10-04-buyer-selection-acceptance-catalog-bridge-design.md` §6。
- 计划状态：`../plans/2026-10-07-business-closure-next-stage.md`。
- 联调与自动化实测回执：`../../集成测试.md` §7.89。

## 2. 已核源码事实与方案选择

以下路径均在 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/` 下：

1. `main/java/com/aifuli/module/supplychain/infrastructure/outbox/OutboxDeliveryClaimService.java` 的启动、发布、失败与续租方法已返回 boolean；真实事务当前锁读，核 owner/token、状态、未过期租约及当前 version。方法通过事务代理正常返回 true 才是该转换已提交的确认；抛异常不等于已确认失格。
2. `OutboxDeliveryEngine.java` 忽略上述结果，启动失格后仍 dispatch；HTTP 未实现分支打印日志后 publish；死信日志先于 fail，不能证明已死信。
3. 现有续租与业务共用 `ScheduledThreadPoolExecutor`，注册 Map 只按事件内部 ID；续租返回 false 被忽略，旧 finally 可删除新 token 的 future。调度异常可令周期任务无声终止。
4. `OutboxEventMapper.java` 已有状态常量；publish 仍允许 CLAIMED 或 DELIVERING。本片不改变其公开兼容语义，仅约束引擎必须先成功启动，避免修改已有服务与测试契约。
5. `TimerOutboxInboxIntegrationTest.java` 已装配真实引擎、真实供应链数据源、事务服务及 MySQL/Liquibase，但现有场景没有覆盖引擎失格／伪发布。`LifecycleFencingIntegrationTest.java` 是服务层资格回归，不可替代引擎行为验证。

**采用：只收口引擎门禁和本次续租登记。** 能独立消除具体错误，沿用真实 claim 服务及旧 Handler 接口。不采用跳过可靠性直接发布商业目录；不将线程／连接容量、完整预算、Inbox 和商业接线一次打包。后两者分别会绕过已有契约或扩大本片范围。

## 3. 引擎执行协议

### 3.1 启动与本次身份

- 执行身份固定为引擎收到的真实 claim 中 `id + fencingToken`，owner 使用本引擎 workerId；不从 payload 读取执行资格，不刷新成其他 owner 的 token。
- 引擎工作方法保持无外围业务事务，经独立 Spring claim 服务代理完成每次短事务；不能让 true 仅表示加入一个尚未提交的外层事务。
- 调用真实代理 `markDelivering(id, token, workerId)`。返回 false 立即结束：不找 Handler、不 dispatch、不 publish、不 fail，也不创建续租登记。
- 返回 true 后才登记本次续租并进入分派。续租登记／调度发生技术异常时，不进入 Handler，不据异常猜 RETRY／DEAD；清理本次登记，保留源行等待租约回收。
- Handler 前检查本次续租登记是否已确认失格或已因 stop 关闭；已失格／关闭直接退出。检查不是新的数据库授权，也不能消除检查与外呼之间的竞态。
- 同一 id/token 已有活动登记时，不覆盖旧实例、不启动第二次 Handler；本次重复执行直接退出且不得清理已有实例。新 token 可以拥有独立登记。

### 3.2 分派与未实现目标

- 仅 `LOCAL` 通过原 `OutboxDispatchHandlerRegistry.find(targetName)` 分派，保持现有四个旧 Handler 的调用方式，不把它们放进持源行锁的业务事务。
- LOCAL 无 Handler 使用集中稳定错误码 `OUTBOX_HANDLER_NOT_FOUND`。直接 HTTP、RPC 和其他非 LOCAL 目标一律使用 `OUTBOX_TARGET_NOT_SUPPORTED`；不新增传输客户端、Feign 或空成功 Handler。
- 两种准备失败均不调用业务 Handler／publish；仍合法时按 claim 中持久化 `attemptCount/maxAttempts` 调用既有 fail 安排 RETRY 或 DEAD。不在重启后改 Handler 声明来扩张旧预算。
- 错误码在引擎内集中定义；异常消息固定且不附 targetName、URL 或 payload。普通 Handler 异常统一使用 `OUTBOX_HANDLER_FAILED`，内部保留原始 cause，不把原异常文本或第三方类名作为持久业务错误码。

### 3.3 完成与失败结果

- Handler 正常返回且没有已确认失格，才调用 publish。true 仅确认源事件 PUBLISHED，不称外部通知或资产交付成功；false 是失格，结束且不补 fail、不追加成功意图。
- Handler／准备阶段抛异常且没有已确认失格，才调用 fail。先求得既有退避和持久化预算的死信意图；**fail true 返回后**才能记录 RETRY／DEAD 结果。fail false 仅记录失格，不能记录「已死信」或覆盖新 owner 的错误。
- Handler 返回／异常之前已经收到续租 false 时，本次不再调用 publish 或 fail。若 false 与状态方法并发发生，以服务层当前读和 CAS 为最终裁决，不因线程内标志宣称数据库结果。
- 启动、publish、fail 的 SQL／事务代理异常不是 boolean false。异常保留原因并穿出相应执行方法；publish 的提交结果可能不确定，**不得转而调用 fail 或在本次再次 dispatch**。fail 自身异常也不得再次 fail；若同时有原 Handler 异常，保留两个原因，不把前者覆盖掉。
- 异步任务边界显式处理上述技术失败：限频安全诊断、清理本次续租、保留持久源行等待扫描器当前读／租约回收，不伪造状态。内部异常不能被空 catch 或字符串转换吞掉；测试直接验证异常因果及该恢复处置。异步边界处置不等于向 HTTP 调用者返回失败，也不保证源状态仍未提交。

### 3.4 日志真实性与安全

- 高频入口用 debug，记录 eventId、内部 ID、token、attempt、目标类型等非敏感身份，不记录完整 targetName／凭据／payload。
- 技术失败／失格／续租异常按固定诊断类别限频，使用现有引擎内轻量限频方式，不改共享日志框架。可重试失败 debug；确认 DEAD 后 warn。异常分类可检查 cause／SQLState用于诊断，但不直接打印原报文、堆栈或外部响应。
- 分类和安全诊断不能丢失内部异常链；状态处置与日志呈现分开，不以日志成功代替 SQL 提交确认。

## 4. 续租登记与竞态封闭

### 4.1 登记对象

在引擎内部定义不可变 `LeaseKey(id, fencingToken)` 以及本次登记对象；对象持有 future、关闭／失格标志和本次必要诊断信息，不新增 Spring bean 或公共业务接口。Map 按 key 登记，删除采用 key 与实例双重匹配；执行 finally 只处理自己成功取得的实例。

登记先用 putIfAbsent 确定本次所有权，再提交周期任务并绑定 future。用该登记对象内同步／原子状态封闭「任务已经结束或关闭，future 尚未绑定」窗口：关闭后绑定的 future 立即 cancel，调度失败移除自己的实例。不得只把 `leases.remove(id)` 改成复合 key 却保留相同 key 的覆盖竞态。

### 4.2 返回值与异常

- renew true：仅确认本次续租成功，继续后续周期。
- renew false：标记本次已失格、移除本次实例并 cancel(false)；不再自动续租，不 dispatch 新业务或补成功／失败。
- renew 抛 SQL／连接等技术异常：不是失格，也不是续租成功。内部保留异常原因，限频安全诊断；若登记仍活动，则按原固定周期再次尝试，源状态／有效租约仍由数据库决定。异常不能逃出周期回调导致 future 自动终止、Map 却显示仍在续租，也不新增即时重试或无限紧循环。
- 任意 finally、续租 false 和 stop 的清理幂等；旧 token 清理不得取消新 token 的 future，相同 key 的旧实例不得删除其他实例。

### 4.3 生命周期有限改动

沿用现有业务／续租共用池、scanner、配置默认值与既有 shutdown 等待时间。stop 停止领取后，关闭并取消当前登记；延迟到 stop 之后的登记不得留下新的活动 future。关闭只取消调度，不改数据库状态；已领取未完成源行由既有租约回收。

**本片不拆心跳线程池、不增加有界业务队列、不做连接容量和硬超时治理。** 共用池饱和仍可能导致续租延迟；这些既有 B0 主设计 §5 未完成项保留。因此不宣称整个引擎生命周期、背压或宕机恢复已完整验收。

## 5. 兼容性与剩余风险

只影响独立 `SupplyChainServerApplication` 的 Outbox 引擎，不改其他独立进程／数据源／事务管理器。架构依赖方向仍为 infrastructure 经原 Handler 接口调用业务，不反向依赖目录、订单、账户或资金 DAL。

- 四个旧 LOCAL Handler 保持原至少一次语义；名称含 RPC 不等于真实已发送 RPC。
- Handler 开始后不强制中断线程／SDK。已确认失格可以停止续租和后续源状态写入，但不能撤回已发生外呼或旧 Handler 已提交业务。
- Handler 与 publish 之间仍有双提交窗口；Handler 返回之前／之后宕机可能重投。NF-02 不声称本地业务原子性或远程恰一次。
- Mapper/service 的 publish CLAIMED 兼容路径不在本片封闭；NF-02 只证明本引擎不绕过启动门禁。
- 前端无 REST／DTO／页面变化，不需要前端配套改动；沿用已核 `/Users/mac/codespace/supplychainhubweb`，不使用 mock 或 SQL 补商业目录。
- NF-01 M1 底层池测试资源清理问题仍未修复。本片不改生产池／包装；若影响本片隔离验证，先报告具体阻断，不暗中扩大 fixture 或生产配置改造范围。

## 6. 精确候选文件范围

代码候选仅三条，均位于上述 server `src/`：

1. 修改 `main/java/com/aifuli/module/supplychain/infrastructure/outbox/OutboxDeliveryEngine.java`：门禁、集中错误码、内部登记类型、结果分类及限频安全诊断；重要流程补中文注释，链接本文章节。
2. 新增 `test/java/com/aifuli/module/supplychain/infrastructure/outbox/OutboxDeliveryEngineTest.java`：Mockito／可控调度器、闩锁和日志捕获驱动真实引擎方法，不另造复制算法。必要内部方法保持包内可测，不新增管理 HTTP 或生产旁路。
3. 扩展 `test/java/com/aifuli/module/supplychain/infrastructure/TimerOutboxInboxIntegrationTest.java`：沿用真实 MySQL／Liquibase 和 claim 代理，加入引擎门禁验证。Timer／Inbox 原场景保留，不为补绿改旧协议。可增加 fixture 配置覆盖以停扫描、隔离 Outbox 控制入口；不得 mock 掉被验证的事务服务。

文档同步本文、新项目主设计、B0 主设计页首、业务推进计划与 `docs/集成测试.md` §7.89。**不改** claim 服务／Mapper／注册器／六旧 Handler、Timer、Inbox、身份账本、预算协调器、连接池／共享日志、POM、YAML、DDL／Liquibase、资金或前端。需要超出三条代码候选时先说明增量并确认，不按「为了编译」自行重构。

## 7. 自动化验证与有限验收

### 7.1 单测行为集

- 启动 false：Handler／publish／fail／续租均零调用；启动 SQL 异常同样不进入 Handler，因果保留。
- LOCAL 正常：启动在 Handler 之前，Handler 后 publish；publish true／false／异常分别分类，后两者不补 fail／成功日志。
- HTTP、RPC、未知目标：零 Handler／publish；合法 fail 写稳定未支持码。LOCAL 缺 Handler 写稳定缺处理器码。
- Handler 异常：fail true 后才有退避／死信结果；fail false 无假死信；fail 异常保留原 Handler 原因与状态异常，不循环调用 fail。
- renew true 继续，false 停本次登记且阻止已知失格后的状态动作；renew 技术异常保留因果并可在下一周期成功，不被当成 false。
- 使用闩锁／可控 future 确定性证明：旧 token finally 不清新 token、相同 key 不覆盖、不拥有登记者不清旧实例、关闭早于 future 绑定仍取消、stop 与延迟登记不留 future。
- 失格发生在 Handler 已开始之后：不强制中断、不改旧外呼协议，只限制续租和后续 publish／fail。
- 日志捕获核验结果先后；秘密哨兵置于 targetName、payload、异常文本，输出不得包含。限频不按每个 eventId 创建无界诊断 Map。

真实行为负例先在原实现运行 RED，再修改最小实现 GREEN，保留同一断言与原 XML。基线已满足的服务层回归记直接 GREEN，不伪造 RED；编译／Docker／fixture 故障不冒充行为 RED。

### 7.2 真实 MySQL 场景

1. 真实 LOCAL 正常领取并发布，状态与 publishedAt 已提交；保留现有 Timer／Inbox 回归。
2. 显式让旧 claim 失格，再驱动真实引擎执行：零 Handler 副作用，源行 owner/token/version/错误未被旧执行者修改。
3. Handler 阻塞期间由库时钟使租约过期并经真实 claim 服务产生新 token，再释放旧 Handler；旧执行者不得发布／失败覆盖新 claim。此例不称旧业务副作用已回滚。
4. 独占测试库内建立技术 Outbox HTTP／RPC 输入，以真实引擎消费，分别证明 RETRY 与最后预算 DEAD，publishedAt 为空、availableAt 非空、稳定错误码正确。技术测试夹具可写源输入，不补商业价、LST 或 AVAILABLE。
5. 真实代理 fail false／失格结果与单测的引擎分支相互印证；事务代理异常及日志先后主要由可控单测证明，不以人为缩短 sleep 制造偶然通过。

### 7.3 运行与证据要求

确认书面设计并生成实施计划后才运行。使用固定 HEAD 加精确增量的仓外独占构建副本，JDK21、Maven、Testcontainers MySQL8.4，不读写真实业务库。命令及隔离位置在实施计划冻结，不沿用 NF-01 固定旧 HEAD 的验收脚本。

- Surefire：新增引擎单测定向；供应链 API／server 全部纯测／契约／架构按实际插件归属执行，不能 `skipTests` 跳过整个供应链。
- Failsafe：`supply-chain-integration` profile 下指定本片 `TimerOutboxInboxIntegrationTest`、`LifecycleFencingIntegrationTest`、`ClaimRecoveryIntegrationTest`，以及 server 全部 `*ContractTest`。确认三类实际存在并真实执行，不以空选集通过。
- 其他模块单测按仓库规范跳过；依赖使用 `-am` 同源码构建。定向集成不称全量集成。
- 归档原 RED/GREEN 和最终 XML、命令、退出码、受测文件哈希，核实际类／方法及跳过／BeforeAll 阻断。失败按行为／环境／既有不相关问题分别记录，不修改保护文件补绿。
- 对照本文逐条核验，代码质量／架构／安全审查与测试结果分开记录；独立审查若需要代理，须另有用户或适用流程授权，本轮不自主派审。有限验收只关闭本文范围。

## 8. 当前状态与下一步

状态：`NF02_LIMITED_ACCEPTED_WITH_PROCESS_DEVIATION`。用户在获知逐项TDD过程偏差、本会话自查及无独立双审后明确回复「接受」，同意按本轮有限实现／验证结果进入下一片设计。NF-02有限验收关闭，原偏差事实保留，不追认为严格逐行为TDD或独立双审通过。证据见 `../../集成测试.md` §7.89：供应链 API 168＋server 1854＋指定 Failsafe 308，共 2330 个不重复用例，0 failure/error/skip；引擎30项及三类MySQL32项已分别包含，不另累计。不是全量集成、整体B0或生产启用结论。

过程如实记录：后加缺 Handler、失败结果先后、部分实例保护等用例是在对应修正之后直接 GREEN，未对每条单独取得修正前 RED；不追认逐项 TDD 或改写历史证据。09 轮编译故障及 11／12 轮日志检查器的 null 断言故障不是行为 RED。该过程偏差已由用户明确接受，仅适用于本轮，不自动豁免后续TDD门禁。NF-01 M1 未修复，本片未造成验证阻断；共用池、双提交窗口、旧 Handler 至少一次、预算及目录消费剩余边界保持 §5 原限制。

下一步是设计 Outbox＋Inbox＋目录业务同事务提交，另冻精确文件与门禁后实施；仍须保留必要预算／幂等／恢复要求及生产通道失败关闭边界。不能借 NF-02 通过直接启用商业链路。本次未提交／推送或部署，HEAD 保持 `1e6b414`。
