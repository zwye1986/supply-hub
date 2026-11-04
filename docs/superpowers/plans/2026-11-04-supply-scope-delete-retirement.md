# 删除供货配置移除合作商品实施计划

> **For agentic workers:** 使用 executing-plans 按任务执行；前端独立任务与后端并行，不自动提交。

**Goal:** 删除已保存供货配置即退役原合作商品，重加配置不恢复旧关系。

**Architecture:** 在 SupplierSupplyScopeService.replaceAll 中将未保留旧 id 合并进 changedIds，复用已有旧快照归属、批量退役、SKU 协调与同步定价事务。不新增表或查询过滤层；前端复用保存确认。

**Tech Stack:** Java 21 / Spring / MyBatis Plus / Testcontainers MySQL 8.4；Vue / Element Plus。

## 任务

- [x] 在现有 SupplierOfferLifecycleIntegrationTest 添加删除→重加→重新选品的公开服务回归，验证状态、列表、历史版本、有效供货价；部分删除验证保留范围不受影响；同步定价失败验证删除事务回滚。先运行并确认旧实现失败。
- [x] 修改 SupplierSupplyScopeService，所有请求校验后、退役前执行：
  ```java
  existing.stream().map(SupplierSupplyScopeDO::getId)
          .filter(id -> !retainedIds.contains(id)).forEach(changedIds::add);
  ```
- [x] 前端 SupplyConfig.vue 将原持久行缺失也纳入保存确认，更新删除及重加不恢复文案，扩展实际 SFC 执行测试并渲染核验。
- [x] 运行供应链普通/架构测试及 SupplierOfferLifecycleIntegrationTest、SupplierSupplyScopeMatchingIntegrationTest、ProductCenterIntegrationTest、SupplierAdminRestContractTest；维护 docs/集成测试.md 的实际结果与发布后联调步骤。

后端命令：
```bash
JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -o -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Psupply-chain-integration '-Dtest=com.aifuli.module.supplychain.**.*Test,!**/*IntegrationTest,!**/*ContractTest' '-Dit.test=SupplierOfferLifecycleIntegrationTest,SupplierSupplyScopeMatchingIntegrationTest,ProductCenterIntegrationTest,SupplierAdminRestContractTest' -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false verify
```

不操作共享数据库、不迁移存量、不提交推送或部署。

执行结果：后端127项API单测、2489项server普通/架构、96项相关集成/契约通过；前端40项Node测试及目标lint通过，浏览器真实组件交互及截图检查通过。前端全仓类型检查54条错误、无目标文件诊断，不标为通过；详见 `docs/集成测试.md` 同日“删除供货配置移除原合作商品”章节。
