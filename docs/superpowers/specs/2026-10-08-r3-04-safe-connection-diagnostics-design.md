# R3-04 指定建连调用点安全诊断候选设计

> **后续范围收敛（2026-10-08）：** 用户确认新项目、无旧Timer存量，并要求转回新项目业务闭环。本专项为 `DEFERRED_NOT_APPROVED`，不继续扩展／复审／实施；首轮passed=false仍有效，不改为通过。新方向见 `2026-10-08-greenfield-business-closure-design.md`。原文与回执保留历史；取消专项不等于第三方日志风险已解决或获生产部署许可。

日期：2026-10-08。源码基线：`103db7f7c9eb1d3643a1a6b977e050264b3eee2e`。

> **最新独立预审：passed=false**（`ses_ee5b072e4ffeO9ZvUF40En6LoR`），4 pass／5 fail／11 unknown，运行全部NOT_RUN。当前 `DESIGN_PRE_REVIEW_FAILED_IMPLEMENTATION_BLOCKED`。回执与父核见 `docs/superpowers/plans/2026-10-08-r3-04-diagnostics-pre-review-result.md`。下文方法表已按父核纠正run→runInternal并展开L05模板，未重新预审，不能据此消除首轮failed；其它阻断继续保留。

## 1. 授权、状态与非目标

用户同意「按第一条修订候选设计并送独立预审，接受指定调用点可能影响供应链进程内其它池及非 R3 调用的日志呈现，但暂不授权编码」。本轮可以读取源码、修订文档、委托独立只读设计预审；没有生产／测试实现、资源创建、Maven／MySQL／故障实验、提交／推送、真实维护、部署或供应商调用授权。

送审时为 `DESIGN_PENDING_INDEPENDENT_PRE_REVIEW_IMPLEMENTATION_BLOCKED`，独立回执后为 `DESIGN_PRE_REVIEW_FAILED_IMPLEMENTATION_BLOCKED`。用户批准的是范围选择，不是安全实现证明或整体 R3-04 获批。主设计 §8.2.3 原暂停为历史；§8.2.4 为第一次只读讨论重开；本候选是其后的第二次明确授权增量。

作用域仅独立供应链进程的指定 Druid 调用点。其它七个独立进程不改；不宣称本池／本次 R3 隔离，不更换 Druid，不设置 `druid.logType`，不新增连接池、不改池参数、不改共享日志 XML、不替换 System.out／System.err、不修改 Druid 私有字段。不覆盖所有 Druid／驱动／中间件日志，也不能靠这次范围裁决免除可达的其它泄漏路径。

用户未提交的 `docs/research/` 中 HikariCP 评估保留原样，不是本候选迁移路线。当前前端目录为 `/Users/mac/codespace/supplychainhubweb`，本片不涉及前端改动。

## 2. 静态依据与方案选择

本轮只读仓库 POM、本地固定版本源码及源码哈希；没有执行 effective-pom、dependency:tree 或应用。`aifuli-dependencies/pom.xml` 导入 Boot 3.5.14 BOM，本机该 BOM 管理 Logback 1.5.32、SLF4J 2.0.17。根 POM 的 Boot 插件属性不等于有效运行依赖。后续必须核最终制品和依赖闭包，不能由 Maven 缓存推定生产 backend。

三个方案已向用户说明：指定调用点安全呈现、将异步日志风险分离另治、保持原约束仅研究。用户选择第一条；后两条不作为豁免或备用自动切换路线。

候选机制为 Logback 的公开 `TurboFilter` 在原事件创建前拒绝危险事件，再由独立安全摘要出口呈现。不是 Appender 末端正则脱敏，也不是 Throwable.toString／printStackTrace 覆写；原 ThrowableProxy 的 cause、suppressed 和 nextException 均可能含敏感内容。仅同步 ThreadLocal 不覆盖 Druid 后台线程。

固定源码事实：

- Druid `SLF4JImpl.error(String, Throwable)` 通过 `LocationAwareLogger.log` 传递完整消息和 throwable。`LogFactory` 支持其它 backend，运行期 `selectJavaLogging`／`selectLog4JLogging` 可影响后来创建的 logger；不能仅看一次 `getLog` 就证明所有已有静态 logger 使用同 backend。
- Logback `Logger.filterAndLog_0_Or3Plus` 先询问 TurboFilter，再创建 LoggingEvent 并调用 appenders。因此 DENY 有机会在原消息／throwable 被各 Appender 编码前生效。
- `TurboFilterList` 遇到首个 ACCEPT／DENY 即返回。安全 filter 必须在首位，不能尾部追加后声称覆盖先前 ACCEPT。
- `LoggerContext.reset` 清除 filters 后才调用 reset listeners；Boot `LogbackLoggingSystem.stopAndReset` 会 stop→reset。reset listener 或稍后重装不能证明并发 Druid 线程在空窗没有泄漏。

## 3. 精确调用点清单与匹配边界

下列为 Druid 1.2.28 `DruidDataSource.java` 固定源码中的候选必要调用点。行号只用于审查定位；实现匹配不能仅依赖源码行号、线程名称、池名称、MDC 或任意字符串 contains。

1. L01：341–342、359–360，`fill init connection error`，配置更新／填充连接 SQLException。
2. L02：790–791，`init datasource error, url: `，初始化物理连接 SQLException，直接拼接 URL。
3. L03：839–848，`{dataSource-<数字>} init error`，init 外层 SQLException／RuntimeException／Error。
4. L04：2649–2650、2794–2796，`create connection SQLException, url: `，两个后台建连分支。
5. L05：2681–2705、2821–2826，后台建连固定文本 `create connection RuntimeException`、`create connection Error`；任务分支另有 `create connection unexpected error.`。按完整文本匹配，不用异常类别contains替代。
6. L06：2617–2618，后台 `create connection OutOfMemoryError, out memory. `。极端内存不足不能承诺安全出口永不失败，必须独立负例和如实说明。
7. L07：2782–2783，`create connection thread interrupted, url: `。
8. L08：3841–3842，`fill connection error, url: `，显式补连接失败。
9. L09：2507，`create connection holder error`，物理连接已创建但 holder 失败。

调用方法冻结（首轮预审后纠错，未复审）：L01=`DruidDataSource.configFromPropertiesAfterInit`；L02/L03=`DruidDataSource.init`；L04/L05=`DruidDataSource$CreateConnectionTask.runInternal` 或 `DruidDataSource$CreateConnectionThread.run`；L06=`DruidDataSource$CreateConnectionTask.runInternal`；L07=`DruidDataSource$CreateConnectionThread.run`；L08=`DruidDataSource.fill`；L09=`DruidDataSource.put`。任务分支run仅调用runInternal，不得跳过最近runInternal再匹配run。同名方法重载由调用点模板区分；固定源码中的重复 SQLException 分支均属于 L04，不承诺运行摘要区分池或具体源行。

拟匹配同时要求：精确 logger `com.alibaba.druid.pool.DruidDataSource`、ERROR、上述固定模板／前缀和当前调用栈最近的 Druid 固定源码方法／嵌套类方法；读取当前栈，不读取 throwable 的 stackTrace 作归属证据。前缀比较不截取／存储 URL；固定模板严格相等，init 外层仅允许十进制数字ID及固定后缀。不能仅依赖源码行号、线程名或任意 contains。堆栈核对不得序列化 throwable 或调用其 toString；不把原消息／URL作新的聚合键或诊断字段。当前栈不可用／版本改变／方法表匹配失败时不能声称覆盖；如何在不全logger拦截的边界内处理这种不确定性仍需预审裁决。

同名 logger 的业务仿造事件、同类非清单事件、其它类 logger 默认 NEUTRAL，保留原呈现。候选不自动扩至 `DruidAbstractDataSource`、`JdbcUtils`、连接回收／discard 或所有 Druid ERROR。若最早 init、异常清理或框架再日志实际走这些其它可达分支，预审必须列独立阻断；新增调用点需要精确范围增量，不允许以“完整安全”之名全 logger 静默。

这份清单是待审候选，不是对所有 R3 可达日志的穷尽证明；后续真实失败调用链门禁必需补齐证据。

## 4. 最早安装、backend 与生命周期

正常独立进程拟在 `SupplyChainServerApplication` 中显式创建 SpringApplication 并注册专用安全启动 listener，不依赖业务 Bean／Mapper。listener 处理 EnvironmentPrepared（Boot 日志初始化之后、context refresh 之前）和 Prepared；在任何数据源初始化、Liquibase 借连接之前完成 backend／filter 链核对。它只用于该显式主类，不在 spring.factories 中全局注册 listener，避免被其它进程复用模块 jar 时改变日志。

维护命令不走正常组件扫描，须在创建原数据源 factory／properties 或 GenericApplicationContext refresh 前显式安装同一防护。日志防护不能增加 DS、改变 B01 的关闭所有权、开启正常配置解析或维护 HTTP／Feign。成功或失败关闭时，原 Druid 及其后台线程尚未停止前不得卸载 filter；未证明全部使用该调用点的同进程池已终止时，保持到进程退出，不以单池 close 当其它池日志已静止。

准入要求：有效 Druid=1.2.28、SLF4J backend、同一 Logback LoggerContext、filter 为首位且无重复／停止实例、无未审先行创建池、无 backend 动态切换。先检测到不支持时，记录固定安全原因并在任何连接前终止，不尝试修正 backend 或降级为原始异常打印。`LogFactory.getLog` 的返回类型只证明代表性新 logger；已有静态 logger 的选择及类加载顺序必须由制品与启动路径审查／未来隔离子进程证据补足，不能应用层反射私有 LOG。

**明确未闭合的 reset 边界：** 初次 Boot 日志配置完成且尚无池线程时可以安装；运行期／维护期 reset、外部日志重载、更换 LoggerContext 或修改 filter 顺序可能绕过防护。现在没有公开 API 原子保证已证方案。不能通过 onReset 重装、定时检测、发现后停机倒推“泄漏前已阻断”。本候选不擅自关闭 Nacos／监控的日志功能，不把禁止热重载当已有授权。独立预审必须核实际配置链和可达 reset；存在可达并发 reset 且没有已证封闭机制时判 failed／unknown，停止实施，另报精确方案与影响。

这不是全 JVM 零日志承诺：Boot logging 初始化前的第三方提前建池、共享 JVM／内嵌多上下文、运行制品 backend 不受控均不在已证范围内；若实际启动链属于这些情形，则不能将其排除后冒称供应链生产安全门禁通过。

## 5. 安全摘要、因果与故障处理

命中调用点先归类为有限枚举（L01–L09），输出固定中文说明、数值事件计数、耗时／采样周期等自有技术字段。不输出原 URL、用户名、密码、SQL、payload、nonce、原异常类名／消息／堆栈、原 SQLState 或任意 throwable 方法返回文本。不直接遍历 nextException／suppressed 作日志。默认不调用第三方可覆写 getter 提取字段，避免恶意 Throwable 在投影时抛错或泄漏。

原异常不改 cause／suppressed／nextException、不删除或替换 Druid 自己保存的连接失败对象；R3 同步业务包装保留 cause。异步 filter 不新增持久化原异常／全局原异常队列，不以“内部保留”承诺无限保留日志对象；保留的是原业务异常图及池自己的错误状态，不是日志原文另存。

危险原事件返回 DENY；随后输出安全摘要，不把原 throwable 或 format 传给安全 logger。出口独立 logger、无危险参数、有限重入保护，重入也不得放回原事件。每类首次摘要即时输出，之后按30分钟固定窗口聚合计数（有限9类，不以任意 SQLState 作键）；进程关闭时仅输出自有计数。安全出口失败时尝试固定无参 stderr 摘要并计数，绝不放行原日志。不可保证 OOM／stderr 失效时仍有可见输出，必须标诊断失败，不以空 catch／仅 DENY 当成功安全呈现。拟实现如需逃逸未经封闭的异常或可递归失控，应预审失败。

R3 同步框架失败另沿主设计 §8.2.2 B03：内部安全标记＋框架 refresh 原事件拦截＋优先 Boot ExceptionReporter＋维护 CLI 显式非零退出。只支持能验证完整 cause 图的 R3 标记，不全局屏蔽所有 Spring 失败；标记查找必须防循环／限资源，无法确认不能默默通过。标记创建须位于底层 SQL／编码异常进入框架日志前，非R3建连失败若绕出标记导致框架再次打印原 cause，属于单独阻断。完整 factory、Liquibase 和失败 cleanup 的再日志闭包尚未证；候选不因此宣称 B03 已解决。

## 6. 拟议文件范围（不是编辑许可）

**首轮预审补充阻断：** 普通安全logger调用正常返回不保证摘要可见；Appender可内部捕获失败／异步丢弃并经Status直出。须先冻结摘要成功／失败可观测协议及限频fallback，不能仅用sink外层catch判断。refresh WARN会把异常拼接为字符串且无throwable；Liquibase／clock早期失败及Servlet／cleanup再日志不会自然获得核验服务标记。Boot reporter抛错会继续默认原异常报告。Druid wrapped URL初始化及close WARN也不在L01–L09；不能自动扩大拦截。以上均保留阻断，详见回执BLK-03/04/05；本节后的原范围不是这些新机制的实现许可。

原主设计 §8.2.1 的20路径继续是待批准候选。本片拟新增／调整下列相对 server 模块路径，必须预审通过且取得实施授权才可触碰：

- 已有 `src/main/java/com/aifuli/module/supplychain/SupplyChainServerApplication.java`：仅显式正常进程安装入口，仍为原20路径之一。
- 拟新增 `src/main/java/com/aifuli/module/supplychain/infrastructure/timer/TimerLegacyMaintenanceApplication.java`：维护安装入口，仍为原20路径之一。
- 拟新增 `src/main/java/com/aifuli/module/supplychain/infrastructure/diagnostics/IdentityLedgerDiagnosticGuard.java`：安装、准入及生命周期所有权。
- 拟新增同目录 `IdentityLedgerLoggingBootstrapListener.java`、`DruidConnectionDiagnosticTurboFilter.java`、`IdentityLedgerSafeDiagnosticSink.java`、`IdentityLedgerBootExceptionReporter.java`、`IdentityLedgerDiagnosticException.java`。
- 拟新增 `src/test/java/com/aifuli/module/supplychain/infrastructure/diagnostics/IdentityLedgerDiagnosticGuardTest.java`、`DruidConnectionDiagnosticTurboFilterTest.java`、`IdentityLedgerSafeDiagnosticSinkTest.java`、`IdentityLedgerBootFailureContractTest.java`、`IdentityLedgerDiagnosticLifecycleIntegrationTest.java`。
- 拟新增 `src/test/java/com/aifuli/module/supplychain/architecture/IdentityLedgerDiagnosticScopeArchitectureTest.java`。
- 已获单项路径许可但尚未创建的 `src/main/resources/META-INF/spring.factories`：只注册 R3 专属 SpringBootExceptionReporter；不注册全局 listener、不改其它进程资源。reporter 在非供应链正常主类／非 R3 标记时不介入。

本片增量为原20路径外13路径（6生产Java、6测试Java、1资源），合计候选33路径；这是待审白名单而不是立即实施清单。原 DataSource 方法体、BudgetRoutingDataSource、预算及编码器、直充补偿业务类、商业写点、A39 两文件和所有 Liquibase 历史／当前 changelog 零修改。没有 POM 或部署脚本增量授权；若确需直接 Logback 依赖或 backend 配置，则另报精确范围，不能修改全仓 BOM 补绿。

## 7. 预审与未来验证索引

以下均 `NOT_RUN`，本轮不写实现／测试。独立预审逐项给出 pass／fail／unknown，设计可行性和实际运行事实分开：

1. V01：授权、独立进程边界、文件范围准确；非目标保留；Hikari 评估不纳入。
2. V02：有效运行依赖／backend 与类加载选择可证，不能拿缓存版本或代表性 logger 冒充制品事实。
3. V03：真实主入口中首次 init／Liquibase 前安装；Prepared、早期失败和维护 CLI 无旁路。
4. V04：全部 L01–L09 的精确模板、方法和嵌套类匹配表冻结；两个 SQLException 分支分别核。
5. V05：初次配置重置、运行期 reset／重载／filter 首位变更／LoggerContext 替换，区分未建池正例与建池后并发反例；仅 onReset 重装必须被负控制推翻。
6. V06：前置 ACCEPT／重复安装／停止 filter／多个上下文／其它 backend／动态选择负例；不支持时连接调用数零。
7. V07：原事件不进入 console、file、async、监听器／监控采集等实际 Appender；原 stderr 无泄漏；安全摘要可见而不是全静默。
8. V08：同进程第二池及非R3调用在清单内同样安全呈现；其它进程、同logger非清单、其它Druid类和仿造业务事件不受影响。
9. V09：URL、JSON、SQL、密码、nonce、cause／suppressed／nextException／循环异常图的合成本地秘密金丝雀检查；原异常对象身份、cause 图与失败状态仍在。
10. V10：调用点输出洪峰聚合、防重入、自有安全字段、投影／sink／stderr失败；日志失败不可放回原危险事件。
11. V11：真实独立子进程及本机 loopback 的初始化失败、后台创建失败／补连接、维护失败、框架再日志和非零退出；mock日志事件不代替真实 Druid 失败。
12. V12：关闭／失败清理在所有池静止前持续防护；线程残留、shutdown重置、池close异常单独证据，不能计数代替线程停止。
13. V13：所有 R3 可达建连、清理、Liquibase／factory／refresh／Boot/CLI 再日志闭包；发现清单外原文输出必须列阻断，不偷偷扩拦截。
14. V14：A39、changelog、池参数／wrapper资源键、其它模块及前端零增量。
15. V15：B01 窄维护装配／原factory／Binder／关闭所有权与本片入口无冲突；不造维护许可证明集群静止。
16. V16：B02 元数据→只读数据屏障→实际实例准入顺序，双引擎／补偿／业务写入／Servlet入口闭包，无循环／可选fallback。
17. V17：B04四遍有界投影、nullable／版本／协议／逐字身份／双方六预算和源字段保护；精确 SQL 尚须完整进入候选，不把失联仓外报告当已复核输入。
18. V18：回填最外层单事务、后页失败全回滚、正常启动只读和所有旧状态；运维静止／排尽／同制品交接仍待单独确认。
19. V19：完整主设计 §7.2／§7.2.1／§8／§9 与计划 F02 逐项核；本索引不冒充旧34条矩阵原件或全B0验收。
20. V20：后续 RED→GREEN、真实profile／API／Architecture、独立规格与质量审查、父验收；设计通过不放行 R3-05+／B1／华昇生产。

## 8. 停止条件和后续动作

任何 V02–V06／V13 的设计 unknown 或 failed 都不放行编码；运行期 reset 闭包、底层异常首次标记与框架再日志尚不完整时必须明确阻断。预审不能只审“用户已接受跨池影响”，也不能仅审日志而略过主设计已有 B01/B02/B04 失败。

只读预审可提出最小文档修订；若修订需要增加调用点、禁止热重载、改依赖／部署配置或改变既有不变量，先列精确差异并向用户确认。即使预审 passed，也仍须用户批准最终书面设计及编码／测试范围，才进入实施计划和 TDD。真实维护证据交接、运行制品限制与部署另授权。

## 9. 本轮静态证据哈希

以下为本机源码jar的 SHA-256，不是实际运行制品或受测产物哈希：

- `com/alibaba/druid/1.2.28/druid-1.2.28-sources.jar`：`42ba7b7fc7e1913fbcac5dcea5a94093765e251b135630b06c7d9a606ad514da`。
- `ch/qos/logback/logback-classic/1.5.32/logback-classic-1.5.32-sources.jar`：`be553204e18ce1f628c535bb063a1e611182854d15154382b00afd4968ce591f`。
- `org/springframework/boot/spring-boot/3.5.14/spring-boot-3.5.14-sources.jar`：`9d4adfb489dd34f750e9ca2b87c209df6c39b90e0bc308c4efab20bfa33a6260`。

没有新测试数量或运行通过结论；旧实验／验收只按主设计各自时间与有限范围保留。
