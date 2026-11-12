# 生产供给物化恢复执行计划

依据：`docs/superpowers/specs/2026-11-12-supply-materialization-recovery-design.md`；用户已批准生产修复、后台操作人1、禁止真实订单重试。当前工作区含其他未提交改动，不提交/推送或覆盖它们。

- [x] 在 `SupplierOfferLifecycleIntegrationTest` 写恢复回归，先执行确认缺少恢复入口失败；在 `SupplierOfferPublicationService` 和 `SupplierConfigurationAdminController` 实现带版本及真实操作人审计的同步恢复。
- [x] 在 `BuyerSelectionCatalogRefreshIntegrationTest` 写真实事件消费回归，先确认目标未注册；实现 `SupplyCatalogRecalculationService` 两个目标、当前事实重算、有界目录扫描及MDC作用域。
- [x] 执行受影响单测、两组集成测试、供应商HTTP契约和 `SupplyChainModuleArchitectureTest`；复查diff，不增加无关改动。
- [x] 校验已部署源码冻结清单，白名单覆盖本次文件到独立构建目录；执行候选包回归和package，比较最终JAR的迁移和依赖集合，构建同运行层amd64镜像。
- [x] 生产只读复核并备份；精确发布两个配置键，分发校验候选镜像，仅替换供应链容器，核验健康和其余进程/迁移未变。
- [x] 正常管理会话逐条恢复18条现有报价，核验旧死信保留、新履约版本/定价/目录/Outbox收敛及恢复完成时交易零变化，更新集成测试记录和本计划。后续外部新单另行记录，不声称生产交易持续不变。

测试命令使用 JDK21：`JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Dtest=SupplierOfferPublicationListOnShelfTest,SupplyChainModuleArchitectureTest -Dsurefire.failIfNoSpecifiedTests=false test`。真实MySQL门禁使用 `-Psupply-chain-integration -Dit.test=SupplierOfferLifecycleIntegrationTest,BuyerSelectionCatalogRefreshIntegrationTest,SupplierConfigurationAdminRestContractTest -Dfailsafe.failIfNoSpecifiedTests=false verify`；其他模块遵守仓库测试范围，不跑无关单测。

## 执行结果（2026-11-12，Asia/Shanghai）

- RED：26项中4项按预期失败（恢复接口404、三个事件消费者缺失），0 error。最终工作区194项通过；生产冻结候选193项通过（候选保留原31项架构门禁，当前分支32项），均无失败、错误或跳过。覆盖恢复依赖缺失、真实死信、旧版本拒绝、真实HTTP操作人、商业/旧任务不变，以及三个事件聚合的重复/迟到、暂停/退役保护、异常传播与MDC恢复。候选另行package通过。
- 候选从生产冻结清单4050文件组合，仅4个已有Java文件和1个新Java文件变化；数据库资源完全相同，无072/073迁移，依赖集合和依赖内部运行内容不变（自有JAR只差构建元数据）。运行JAR SHA-256为`6aa5bce1dd216d90bf74bd0c4077675349d0e684d199eeaeb148268b4fd17252`。
- 生产Nacos CAS只加两项，全文SHA从`86cb0402a9d4fdc7bf6fcb12f438091a4fe2db75d77f7137719274095057d6f2`变为`725e7383bcd5c2a659f7b5df80d23c0959249369faa23021ac59a7d97a4b9d45`；启动JSON同步显式覆盖相同两项。21:41:27仅供应链新容器启动，healthy、RestartCount=0、非OOM，其他应用/Redis未变，92条Liquibase历史及校验和不变。
- 新容器`b62191b75f20ee00fb188d35fd788022b862de485dfc5c3002e0c80fa7bb5f84`，镜像`sha256:bef93afe0ee8ec6b99e48cf47b5c53c805304d2a831767a187a8d81ca3cbd492`。Docker创建后首次校验因HostConfig.Mounts数组顺序不同中止；核实只有顺序与OomKillDisable null/false表达差异后，从已创建容器续行启动，未重复部署或放宽运行合同。
- 先恢复Offer6，确认LST6 PUBLISHED/AVAILABLE，再恢复其余17条；18次HTTP200/业务码0，18条恢复审计均operatorId=1。21:45:14快照确认18个执行版本、18个库存来源、18个已发布可用目录，原36条物化死信及原订单回执不变，37条相关Outbox均status40且无last_error。18条买方价和10条项目价READY；平台8条既有MARGIN_HIDDEN保持，不为验收修改利润规则或商业价格。
- **交易边界：** 恢复完成快照与写前的回执、报价、订单、履约操作、供应商调用及账本指纹全部相同。21:47:23出现本线程未发送的外部新请求`MALL_CARD_5f8597052ad24149a1965244b7857b42`，21:48:40已有新订单1、报价1、履约操作1、调用2。原失败回执1仍version1/attempt1，不是原订单重试；不把外部新单当作本线程验收，也不据此宣称最终履约成功。
- 受限回退材料：pro106 `/data/supplyhub-prod/apps/supply-recovery-20261112/`；脱敏日志/快照/清单：本机`.amp/in/supply-recovery-20261112/`。本轮未提交或推送Git，未手工SQL写库，未发送真实订单或主动调用供应商Token入口。
