# R3-04 安全诊断候选独立预审回执与父核记录

日期：2026-10-08。独立审查会话：`ses_ee5b072e4ffeO9ZvUF40En6LoR`。

## 1. 结论与证据口径

独立审查返回 **passed=false**；V01–V20 汇总为 **4 pass／5 fail／11 unknown**，全部 `runtime=NOT_RUN`。pass 仅接受对应静态要求或范围，不表示实现／运行通过。整体状态 `DESIGN_PRE_REVIEW_FAILED_IMPLEMENTATION_BLOCKED`；不编码、不运行门禁、不维护／部署，不放行 R3-05+、整体 B0、B1 或华昇生产启用。

本文保存回执的判定、阻断与后续边界，不冒充逐行重跑审查或原34条矩阵。完整独立回复保留于上述审查会话。当前迁移旧实现差距不是本轮新增回归。

## 2. 冻结输入与父核

审查者与父会话均核得相同 HEAD：`103db7f7c9eb1d3643a1a6b977e050264b3eee2e`。父在采纳反馈前再次核对下列 SHA-256，均与独立审查输入一致：

- 候选 `docs/superpowers/specs/2026-10-08-r3-04-safe-connection-diagnostics-design.md`：`603005a5ca3acded005e29f3dfd010a202d7e7114e65ce20053d8b5ea6766ec9`。
- 主设计 `docs/superpowers/specs/2026-10-05-catalog-reliable-consumption-prerequisite-design.md`：`b39c8e11d60f17f3d6e746aa53dde5dce24f228f3e3fa3d3883899683faf5a67`。
- 计划 `docs/superpowers/plans/2026-10-05-b0-slice3-reopened-repair.md`：`ca3ff621e02d31210eb6b48807fc78f25434d59bed02cf112706d1539930ae92`。

这些是首轮受审输入哈希，不覆盖加入回执后的修订字节；修订未再次送审，不得沿用此哈希宣称新版本通过。

父只读源码jar独立确认了以下核心反证（未运行 Maven／Java／DB／故障实验）：

- Druid1.2.28 `DruidDataSource.java:2574–2579`：`CreateConnectionTask.run` 只调用 `runInternal`；相关日志实际在后者内。
- Logback-core1.5.32 `AppenderBase.java:61–93`：未启动／filter拒绝可以直接返回，append异常被内部捕获并转Status；外部logger无异常返回不是可见性确认。
- 同版本 `OnPrintStreamStatusListenerBase.java:51–63`：Status呈现走PrintStream，不受普通TurboFilter事件路径控制。
- Spring-context6.2.18 `AbstractApplicationContext.java:634–647`：refresh WARN把异常拼进字符串，没有日志throwable参数，不能仅遍历日志throwable查R3标记。
- Boot3.5.14 `SpringApplication.java:819–858`：关闭失败可再日志；reporter失败会继续默认原异常报告。
- Druid1.2.28 `DruidDataSource.java:1040–1048,2126–2130`：wrapped URL初始化和pool close WARN含清单外原文／异常路径。

父未逐项重做审查者全部源路径验证，不把静态反证升级为实际生产泄漏实测；实际backend、reset可达性、appender链继续unknown。潜在用户工作 `docs/research/` 不改。

## 3. V01–V20 回执索引

每项 `runtime=NOT_RUN`；完整理由和源路径见独立审查会话。

- V01 pass：授权、独立进程边界及13增量路径准确。
- V02 unknown：实际制品backend、已有静态logger与类加载选择未证。
- V03 unknown：最早安装、listener精确顺序及维护／早期失败旁路未冻结。
- V04 fail：任务分支冻结run错误，应为runInternal。
- V05 unknown：并发reset／重载闭包未证，onReset重装不能排除空窗。
- V06 unknown：首位、重复／停止filter、多context及动态修改准入未冻结。
- V07 unknown：命中事件DENY机制有源码依据，实际所有呈现出口未证。
- V08 unknown：跨池范围准确，栈识别失效／仿造事件与误拦未证。
- V09 unknown：内部因果、循环图及秘密金丝雀尚未验证。
- V10 fail：摘要出口缺少可见性／故障观测协议，fallback限频未冻结。
- V11 unknown：真实子进程／loopback／CLI退出门禁未运行。
- V12 unknown：关闭／池线程／日志context生命周期未闭合。
- V13 fail：初始化、框架字符串日志、Servlet及cleanup原文闭包未覆盖。
- V14 pass：候选明确保护A39、DDL、池、其它模块与前端范围。
- V15 unknown：维护精确注册、Binder输入和异常标记／关闭协议未完整冻结。
- V16 fail：三层启动支持图与精确检查算法未冻结。
- V17 fail：四遍读取／回填精确SQL仍未进入仓内受审快照。
- V18 pass：接受正常启动只读、单事务原子维护与源保护等冻结要求，不是实现通过。
- V19 unknown：指定章节已读，失联原34条矩阵未复核。
- V20 pass：未来TDD／门禁／双审／父验收与后片禁令未放宽。

## 4. 七项阻断与处置边界

### BLK-01 调用方法冻结错误（新缺陷）

任务分支的最近Druid方法是 `CreateConnectionTask.runInternal`，不能跳过后再匹配run。父已在候选更正该方法并展开L05精确文本；这是文档纠错，不新增调用点。V04仍保留首轮fail，修订未复审／运行。

### BLK-02 backend与reset生命周期（既有未闭合）

须冻结制品provider／静态logger类加载、入口安装状态机、首位及支持边界。只补证据／设计可继续；禁止热重载、改Nacos／监控、依赖或部署必须另获精确裁决。不能用reset listener／轮询／事后停机证明零泄漏。

### BLK-03 首次失败归属与框架再日志（既有B03的具体新反证）

须提出refresh字符串事件可信归属、Liquibase／clock／factory早期失败标记、Servlet／reporter失败的完整方案。仅核验服务内标记不足。新增未标记初始化失败或框架调用点呈现范围须先确认，不能从用户接受Druid同调用点跨池影响推定框架范围也获准。

### BLK-04 安全摘要出口（新缺口）

logger返回不能证明摘要可见。须区分原事件拒绝、摘要成功、摘要失败，冻结Appender／async／Status绕路、限频fallback与重入封闭。已列sink／guard内部可设计修订；新增Appender／Status资源或共享日志／制品配置另确认，不全logger静默。

### BLK-05 清单外初始化／cleanup日志（既有闭包的新证据）

wrapped URL、Druid close WARN、Spring destruction与Boot close failure需证明不可达或提出精确增量。新增调用点／配置限制先裁决，不扩大到全部Druid WARN/ERROR。

### BLK-06 B01/B02精确装配与支持图（既有未冻结）

需完整注册／Binder／依赖边／别名与动态替换拒绝算法，证明Liquibase→数据屏障→factory→ledger→C→所有业务入口次序，保留原dependsOn。现候选范围内文档定型不需扩授权；保护路径若要改先报最小diff。

### BLK-07 B04精确SQL与矩阵（既有未取得）

应取得原件或明确重建受审快照；四遍keyset、有限JOIN／投影、B collation筛选、INSERT及NULL／孤儿／游标协议不能以摘要代替。失联原34条矩阵不得声称复核；替换正式矩阵须父确认，运维静止／排尽／同制品交接继续单独待决。

## 5. 后续门禁

目前只更正文档内确定性错误、记录回执，不创建生产／测试资源、不扩大框架或cleanup拦截、不运行测试、不重派预审。下一候选先明确BLK-02/03/04/05的精确影响及可行路线，再补B01/B02/B04，范围改变先确认。首轮failed不能因单处纠错变成passed；即使后续设计获审，最终书面设计、编码／测试范围仍需用户批准。
