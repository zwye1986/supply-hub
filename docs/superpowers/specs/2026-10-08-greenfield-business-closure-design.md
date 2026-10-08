# 新项目业务闭环：范围收敛与首片设计

> **BC-01 已开始实施（2026-10-09）：** 用户确认“小范围可靠异步发布”后明确「开始实施」，已落 `docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md` 与对应实施计划。交付真实选品／分销价→AUTO 商业发布／当前供给检查→页面结果与主动重新评估；事务、Inbox 与生产追加只随该真实链路接通。不接全量广播、分页／巡检／Timer、订单准入或华昇生产履约，不恢复 NF-03 清理观测。当前 `BC01_IMPLEMENTATION_IN_PROGRESS`；Task 1真实生产请求与整批原子性门禁已在相同源码的31／32轮验证，Task 2只推进路由业务缺条件／技术损坏异常边界，reader／AUTO商业发布／原子消费／页面尚未完成，未整体验收／提交／部署，详情见计划§11。授权只限BC-01，不扩大到后续业务片。下方历史待确认记录不覆盖本范围。

> **最新业务优先裁决（2026-10-08）：** 用户明确指出清理观测扩展属于过度设计，要求当务之急跑通业务全流程。停止NF-03的holder／Scope替换、JDBC包装与Druid全覆盖证明，状态 `NF03_INFRA_EXPANSION_DEFERRED_BUSINESS_FLOW_FIRST`；不再把该未实施专项作为业务研发前置。回到真实价格与目录发布→项目订单准入／冻结回放→华昇履约→资产／资金及页面核对；必要事务和幂等直接随业务交付，不先建测试Handler通用模块。已知风险与历史失败不改通过，整体B0／部署未获豁免；具体替代业务方案先短设计，不自动编码、提交、部署或访问真实库／供应商。下方NF-03待确认记录为历史，不再请求确认。

> **NF-03清理观测方向已同意（2026-10-08）：** 用户确认原规格后，又「同意」仅限新执行器本次连接的设计细化方向。`2026-10-08-greenfield-nf-03-transactional-outbox-inbox-design.md` §6.1已补受控holder替换、同连接／Scope、框架释放后拆除及VERIFIED／FAILED／UNVERIFIABLE判据；状态 `NF03_CLEANUP_DIRECTION_APPROVED_REVISED_SPEC_PENDING_REVIEW`。Spring层静态可行性不等于运行证明，Druid1.2.28内部吞回收错误仍未闭合严格门禁，无法证明清理正常时建议不自动fail，具体修订待确认。未冻结完整计划、未编码／运行测试，不改共享manager／DataSource；子事件／Timer、flush收尾、BCS、预算容量和生产目录启用仍不交付，不提交／推送或部署。

日期：2026-10-08。代码核对基线 `103db7f7c9eb1d3643a1a6b977e050264b3eee2e`。

> **最新推进（2026-10-08）：** NF-01已提交 `1e6b414`、未推送。用户已明确接受NF-02逐项TDD过程偏差及仅本会话自查的边界，状态 `NF02_LIMITED_ACCEPTED_WITH_PROCESS_DEVIATION`：三文件、API168＋server1854＋指定Failsafe308，共2330个不重复用例全0，有限验收关闭；不追认完整TDD或独立双审，详见 `docs/集成测试.md` §7.89。仅交付引擎资格／结果真实性及续租清理，不是整体B0／首单。下一片先设计Outbox＋Inbox＋目录业务同事务提交，规格及实施仍单独确认；不暂存／提交／推送／部署或访问真实库／供应商。下方原验收时点记录保持历史。

## 1. 用户确认与适用环境

用户明确「实际环境没有这类存量，新开的项目」，并要求「按新的方向继续推进」。本阶段按新部署、无旧机制产生的 Timer 存量推进，不再把旧系统升级迁移当作首单必经前置。这是用户给定的环境事实，未查询真实业务数据库；不是声称永久空库，也不是保证上线后重启没有待执行任务。

本文优先于旧计划中“必须先完成旧Timer回填／维护切换／全日志专项，才能讨论新项目主链”的依赖安排。旧验收失效及诊断预审failed记录仍保留原结论，不改成passed、不删除证据。用户已在首片三文件方案后明确回复「确认」，授权NF-01实施及其隔离自动化测试；不授权其它片、真实业务库、供应商调用、部署或Git提交／推送。

## 2. 交付范围收敛

**移出本阶段：** 旧Timer数据回填、旧writer停写与排尽、升级维护命令、旧新制品交接，以及因该迁移新增的Druid／框架日志专项。R3-04旧迁移列为 `OUT_OF_SCOPE_FOR_GREENFIELD`；日志候选列为 `DEFERRED_NOT_APPROVED`，首轮failed不变。不新增候选33路径，不继续派发该专项研究或复审。

**仍在范围：** 新任务和身份登记同事务、重复调度不重复创建、失败整事务回滚、重启保留任务与幂等身份；后续消费者的租约失格防护、宕机回收、业务原子性、资金恰一次及未知结果恢复。取消旧迁移不意味着整个B0完成，也不自动解除当前未交付生产Outbox通道或预算／完整事务重跑约束。

**仍有安全要求：** 应用自身日志不输出凭据、完整目标或payload，不吞异常，不自动修改池／backend／共享日志。已知第三方日志风险如实保留，取消专项不等于安全门禁通过／生产部署批准。若真实新项目运行路径仍需要解决某项，单列具体缺口，不把旧33路径方案整体重新带回。

## 3. 实施前源码事实

以下路径相对 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/`：

- `main/java/com/aifuli/module/supplychain/infrastructure/timer/TimerLegacyMigrationRunner.java`：实施前@Component默认扫描注册，ApplicationRunner自动调用回填及全量核验；取消文档前置不能取消这个运行行为，NF-01去注册的结果见§6。
- `main/java/com/aifuli/module/supplychain/infrastructure/timer/DatabasePersistentTimer.java`：有ledger时已在同一供应链事务中保留身份、插入任务、绑定；缺ledger时仍有仅供狭窄fixture的旧writer兼容分支。前者已有真实MySQL测试源码，后者不能当生产允许回退承诺。
- `test/java/com/aifuli/module/supplychain/infrastructure/timer/DatabasePersistentTimerIntegrationTest.java`：实施前已有首次创建、重复调度、异载荷冲突、插入失败回滚和终态不重开五个用例；源码存在不等于当前GREEN，NF-01新增用例与实际运行见§6及测试回执。
- `main/java/com/aifuli/module/supplychain/infrastructure/outbox/OutboxDeliveryEngine.java`：当前仍dispatch后另事务publish；不能据新库前提宣称目录本地消费事务型路径已接通。
- 选品身份已交付，自动目录仍DRAFT／UNKNOWN；`BuyerListingPublicationService`旧publish仅MANUAL，AUTO外部价发布和人工恢复仍失败关闭。
- 前端采用用户更正路径 `/Users/mac/codespace/supplychainhubweb`。实际选品／分销定价／项目选品／项目定价分别走真实POST/PUT；本片不改前端，不用mock或SQL补目录冒充业务闭环。

## 4. 首片 NF-01：默认启动不执行旧迁移

### 4.1 最小行为

1. 将 `TimerLegacyMigrationRunner` 移出正常@Component扫描，移除其仅为自动启动服务的条件／排序注解与无用import。保留类和原服务，不新增“默认启用／可配置回填”开关、不新增维护CLI、不删除历史测试，也不建立新的启动屏障。
2. 中文注释明确：历史升级入口不在新项目默认装配，不能把ApplicationRunner排序描述成引擎前置屏障。没有新的生产调用者或手工暴露接口；未来若真的有升级需求，先另行设计，不仅重新加@Component。
3. 使用Spring标准组件候选扫描验证正常扫描不把旧Runner当组件；检查生产源码没有其它@Bean／@Import／直接调用重新接入它。该测试只证明默认装配边界，不冒称完整独立进程启动测试。
4. 扩展真实MySQL的 `DatabasePersistentTimerIntegrationTest`：新任务经真实代理创建→关闭fixture上下文→用同一数据库新建上下文→同键同载荷调度返回原taskId/taskNo，源及身份登记仍各一行。只验证正常重启身份保持，不冒称后台履约恢复／外呼恰一次已验证。另在fixture明确断言真实ledger服务存在，防止通过旧writer分支补绿。

### 4.2 备选与取舍

- **采用：移出默认组件，历史类暂留。** 不运行不适用迁移，改动小、历史测试不丢失，不把危险功能变成普通配置开关。
- **不采用：默认false迁移开关。** 新项目没有切换需求，增加配置和误启用路径没有收益；开关也不能修复原Runner晚于引擎的问题。
- **不采用：立即删除迁移类、服务与全部测试。** 不必要地丢失旧工作及证据，扩大本片范围。

### 4.3 文件范围和验收

首片拟改三条代码／测试路径：现有Runner、现有 `DatabasePersistentTimerIntegrationTest`、新增同timer测试包 `TimerLegacyMigrationRegistrationTest.java`。文档同步本文、原主设计／推进计划及 `docs/集成测试.md`。不改现有迁移服务、DatabasePersistentTimer、ledger、引擎、直充补偿、DataSource／池／预算、A39、Liquibase历史或前端。

先RED证明Runner仍被标准扫描纳入，后GREEN证明移出；重启身份用例按实际行为记录，基线若已通过则标新增保护GREEN，不伪造RED。运行供应链纯测／契约／架构及首片真实MySQL门禁，其它模块单测按仓库要求跳过；若编译／Docker／fixture失败如实记录，不冒称行为失败。已有不相关全量失败逐项归因，不为补绿修改保护文件或扩大首片。不得跳过供应链全部单测。

本片通过只能说默认启动移出了旧迁移、所测新任务身份协议成立，不能说整体B0、引擎宕机恢复、目录发布或华昇首单已完成。生产缺ledger回退的彻底封闭若确需改原类／相关fixture，另列新任务装配片，不暗塞本片。

## 5. 后续业务推进顺序

**最新执行原则：** 以用户“业务全流程跑通”为优先级，下面第2项仅保留实际业务需要的原子性／幂等／恢复工作，不要求先独立完成通用事务引擎或全部B0扩展。先补第3项真实商业发布的最小可验收业务切片，事务保障与之一起设计验证；分页fanout、预算重跑与底层清理专项不预先扩入。若发现直接导致业务错误／资金风险的具体阻断，列明影响并局部解决，不能以业务优先为由伪造可售状态或绕开资金不变量。

1. **NF-01**：移出不适用默认启动行为，验证新任务基础协议。
2. **新目录刷新所需可靠消费**：只沿实际目录生产者／消费者补必要事务、幂等、租约及恢复，复用已验收身份／收集器；生产Outbox通道仍失败关闭的问题必须明确解决。旧迁移退出不自动批准预算／重跑放宽，也不在本片启用它们。
3. **真实商业发布与可用性**：真实READY分销定价来源→AUTO商业版本；真实项目路由／供给资格与不可下单原因。自动发布不恢复人工SUSPENDED／RETIRED，MANUAL商业管理不接管，UNKNOWN不伪装AVAILABLE。
4. **订单准入与冻结回放**：新单以当前真实项目供给校验，成功同号回放不重报价／重路由／重扣款；跨项目隔离。
5. **华昇生产履约与从零验收**：HUA_SHENG固定价、quantity=1、type201，生产executor／资产交付／未知恢复／资金闭环。先本地协议挡板，真实供应商／部署另授权；通知与售后独立验收。

这些是先后目标，不是已写完的实施规格或本次全部编码授权。下一业务片复用已确认商业语义，在其实际代码核对后给出短设计与精确验收，避免一次扩展多套基础设施。

## 6. 本轮状态

NF-01已获用户明确确认，按三文件范围执行；实施计划见 `docs/superpowers/plans/2026-10-08-greenfield-nf-01.md`。验证状态以该计划及 `docs/集成测试.md` 后续实测回执为准，不以批准冒称通过；既有预算／RPC未决契约仍不改。

三文件实施与隔离自动化测试已完成：默认Runner去注册，扫描RED→GREEN，新增同库上下文重启身份保护通过。父核API168＋server1824＋指定Failsafe282项共2274项，0失败／错误／跳过，含架构门禁；非全量集成验证。独立规格与随后另一位质量审查均passed=true，无阻断；父终核受测字节和范围不变，NF-01有限验收关闭。质量M1测试底层池清理问题为非阻断后续项，已核实并记录，不改生产池／包装，不宣称已修复。不代表完整进程启动、后台恢复、整体B0或首单完成，未提交／部署。详见 `docs/集成测试.md` §7.88。
