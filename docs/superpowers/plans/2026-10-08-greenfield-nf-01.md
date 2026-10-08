# 新项目 NF-01 实施计划

> **For agentic workers:** 使用 subagent-driven-development；单一实施者，规格审查通过后再独立质量审查。不提交，不推送，不部署，不新建工作树。

**Goal:** 新项目默认启动不执行旧Timer迁移，验证新任务身份在正常上下文重启后保持不变。

**Architecture:** 仅去除旧Runner的组件／条件／排序注册；保留历史入口与迁移服务。复用真实MySQL与Liquibase fixture，关闭并重建上下文，不启动后台引擎。

**Tech Stack:** Java 21、Spring标准组件扫描、JUnit 5、Maven Surefire/Failsafe、Testcontainers MySQL 8.4。

设计：`docs/superpowers/specs/2026-10-08-greenfield-business-closure-design.md#4-首片-nf-01默认启动不执行旧迁移`。用户已回复「确认」。当前工作树分支 `pi/worktree-740035`，不切换或新建。

## 单一任务：移出默认装配与新任务回归

代码根路径：`aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/`。

- [x] 新增 `test/java/com/aifuli/module/supplychain/infrastructure/timer/TimerLegacyMigrationRegistrationTest.java`。用标准 `ClassPathScanningCandidateComponentProvider(true)` 与显式供应链enabled属性扫描timer包：断言真实默认组件 `DatabasePersistentTimer` 被扫描到（正对照），Runner未被扫描到；不加自定义排除过滤器。先在原Runner上运行，必须因Runner被发现而RED。
- [x] 修改 `main/java/com/aifuli/module/supplychain/infrastructure/timer/TimerLegacyMigrationRunner.java`，只去掉@Component、@ConditionalOnProperty、@Order及对应import。保留方法体与服务；中文注释链接上述设计，说明非默认入口、ApplicationRunner不构成引擎前置屏障、未来升级须另设计。
- [x] 扩展 `test/java/com/aifuli/module/supplychain/infrastructure/timer/DatabasePersistentTimerIntegrationTest.java`：抽出复用上下文创建方法，在每次上下文创建时断言真实ledger bean与事务代理存在；新增最后一个用例，创建新任务、关闭旧上下文、同库新建上下文、确认新timer实例、重复同键同载荷返回原ID/编号、任务及登记各一行并绑定原ID。保留原五用例。新增重启用例允许直接GREEN，明确为既有协议保护，不伪造RED。
- [x] JDK21隔离构建副本（不复制.git及target），跑定向RED/GREEN，然后供应链API/server全量Surefire（含架构），再server profile `supply-chain-integration` 下全部ContractTest与 `DatabasePersistentTimerIntegrationTest`。其它模块只构建依赖不运行单测。失败按编译、fixture、行为分别归因，不改保护范围补绿。
- [x] 源码grep确认无其它生产@Bean／@Import／直接调用接入Runner，受测三文件哈希与工作树一致。
- [x] 独立规格审查→独立质量审查；父核原XML、代码diff与范围。记录 `docs/集成测试.md`，同步主计划和设计状态；只关闭NF-01，不宣称整个B0或首单完成。

## 命令模板

以下在隔离副本执行，设 `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home`。

```sh
# RED/GREEN：其它模块无匹配测试，仅构建必要依赖；GREEN install为后续独立供应链运行提供同一源码制品。
mvn -o -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Dtest=TimerLegacyMigrationRegistrationTest -Dsurefire.failIfNoSpecifiedTests=false install
# API和server全部普通测试，保留POM既有Integration/Contract排除。
mvn -o -pl aifuli-module-supply-chain/aifuli-module-supply-chain-api,aifuli-module-supply-chain/aifuli-module-supply-chain-server test
# 定向真实MySQL与全部server契约，Surefire已独立全量运行。
mvn -o -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -Psupply-chain-integration -Dtest=TimerLegacyMigrationRegistrationTest '-Dit.test=DatabasePersistentTimerIntegrationTest,*ContractTest' verify
```

如离线依赖不可用，仅据实调整构建方式；不把依赖失败当RED，不运行真实服务或修改生产环境。

## 实测回执

三文件实施完成，注册测试RED为1项1失败（发现原Runner）、GREEN为1项通过；同库重启保护直接GREEN。API全量Surefire168项、server全量Surefire1824项（含架构）、全部server契约276项及真实MySQL Timer6项，共2274项，0失败／错误／跳过。命令及原XML回执见 `docs/集成测试.md` §7.88；没有离线依赖失败或范围外修复。

父已核三文件受测哈希一致、其余4003个非文档跟踪文件无漂移、HEAD与空暂存区不变。独立规格审查 `ses_ee57d2244ffesiLt37HB2KD0KM` passed=true；随后独立质量审查 `ses_ee579aa37ffeDwdqOMWMcg4QSS` passed=true，无Critical／Important阻断。父复核代码范围与受测字节不变，NF-01有限验收关闭；不代表完整进程启动、后台执行恢复、整体B0或首单验收。

非阻断M1：现有DataSource包装没有close方法，fixture关闭上下文时内部Druid池未随之释放，新重启用例暴露此既有生命周期问题。父核配置与包装源码确认，记录为测试资源清理后续项；不影响新Timer实例及两表身份断言。本轮不改生产池／包装，也不追加测试清理改动，以免扩大已受测三文件候选。修复应另列测试fixture小改并验证。未提交、推送或部署。
