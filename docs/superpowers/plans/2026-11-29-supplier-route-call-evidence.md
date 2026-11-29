# 供应商路由外呼原文审计实施计划

> **For agentic workers:** Use `subagent-driven-development` for independent adapters or `executing-plans` for sequential execution. Checkboxes track implementation.

**目标**：每次实际供应商履约外呼可按路由尝试追溯，授权后可查看原始业务载荷。

**架构**：在实际传输边界采集，在短独立事务中保存审计元数据和加密载荷。供应链与电影各自拥有存储及查询，管理端按需读取原文。

**技术栈**：JDK 21、Spring Boot、MyBatis Plus、Liquibase、MySQL、Testcontainers、Vue 3。依据[详细设计](../specs/2026-11-29-supplier-route-call-evidence-design.md)。

### 路径与验证命令

以下 `SC` 表示 `aifuli-module-supply-chain/aifuli-module-supply-chain-server`，`SCJ` 表示其 `src/main/java/com/aifuli/module/supplychain`，`SCT` 表示其 `src/test/java/com/aifuli/module/supplychain`。`MV` 表示 `aifuli-module-movie-server`，`MVJ` 表示其 `src/main/java/com/aifuli/module/movie`。前端根目录为 `/Users/mac/codespace/supplychainhubweb`。标为新增的名称属于本计划。

从后端根目录执行，按任务填入表中测试类名，单元测试与集成测试分别选取。开始前记录两仓基线。每项先写能区分旧行为的验收断言并运行，再实现并用同一命令复跑。已有非本次构建失败须记录，检查测试报告确认指定类实际运行。

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export PATH="$JAVA_HOME/bin:$PATH"
SC=aifuli-module-supply-chain/aifuli-module-supply-chain-server
sc_unit() { mvn -pl "$SC" -am test -Dtest="$1" -Dsurefire.failIfNoSpecifiedTests=false; }
sc_it() { mvn -pl "$SC" -am verify -Psupply-chain-integration -Dit.test="$1" -Dfailsafe.failIfNoSpecifiedTests=false; }
```

### T1 公共采集契约和存储

- [ ] 在 `SCT/border/fulfillment/application/SupplierCallEvidenceIntegrationTest.java` 新增真实 MySQL 用例。测试提交后才出站、前置写入失败零外呼、后置写入失败不重购、相同调用终态重放不增行、异租户或请求响应密文互换解密失败。注入故障时查权威订单状态及远端调用计数。运行 `sc_it SupplierCallEvidenceIntegrationTest`。
- [ ] 在 `SC/src/main/resources/db/changelog/db.changelog-master.yaml` 注册新变更集，按现有 release 序列新增 `supplier-call-evidence.sql`。增加调用元数据与 `sc_supplier_call_payload`，通过 `callId` 关联，按所属订单、尝试和调用顺序建查询索引，载荷方向唯一。保留 `FulfillmentCallLogDO.java` 的历史摘要语义，核对 `SupplierOrderLifecycle.java` 中的关联点。升级验证使用已有摘要数据的基线库。
- [ ] 新增 `SCJ/border/fulfillment/domain/SupplierCallEvidencePort.java` 与调用上下文类型，在 `SCJ/border/fulfillment/application/` 实现准备、完成和传输失败的落库编排，在该边界下新增 Mapper/DO。准备和完成各用短独立事务。加密绑定 `callId`、授权域和方向，保存字节长度、字符集、密钥版本及载荷可用状态。上下文显式传递，只为实际调用分配新 `callId`。预写失败禁止发送，终态写入失败沿用原业务结果与恢复语义。超限只记录不可用状态，载荷过期按批清理，保留调用元数据。
- [ ] 复跑 `sc_it SupplierCallEvidenceIntegrationTest`，确认迁移、故障注入、重启及密文校验通过。运行 `sc_unit SupplyChainModuleArchitectureTest`，确认 DAL 和事务边界符合现有约束。

### T2–T5 标准履约适配器

各任务依赖 T1，可分开实现。`CompositeOperationExecutor.java` 只在现有 ticket 缺少归属时补传上下文。传输收到的响应字节先交审计，再交现有解析，保持响应流只读取一次。协议鉴权交换不装配业务采集上下文。传输重试必须能逐次记账，验收时以测试服务实际收到的请求数核对审计数。

| 任务 | 改动文件（相对 `SCJ`） | 验证步骤 |
| --- | --- | --- |
| T2 华晟 | `border/fulfillment/application/huashengflow/HuashengOperationExecutor.java`、`supplieradapter/huasheng/http/HuashengHttpExecutor.java` | 扩展 `HuashengHttpContractTest`、`HuashengOperationExecutorContractTest`，捕获下单、取卡、确认、查单的真实载荷，对照调用顺序与 BOrder；Token 路径应为零条审计。运行 `sc_unit HuashengHttpContractTest,HuashengOperationExecutorContractTest,HuashengHttpBoundaryArchitectureTest` 和 `sc_it HuashengRecoveryIntegrationTest,HuashengRestartIntegrationTest`。 |
| T3 卡管 | `supplieradapter/cardshop/CardshopOperationExecutor.java`、`supplieradapter/cardshop/CardshopHttpClient.java` | 扩展 `CardshopHttpClientTest`，先制造创建超时，再查询返回券，断言创建与查单身份不同、BOrder 相同、原券链接一致、远端仅收到一次创建。运行 `sc_unit CardshopHttpClientTest`。在 T10 复测 Case 查询与 stock 出库。 |
| T4 奇那梦（本阶段暂缓） | `supplieradapter/qnm/QnmSupplierAdapter.java`、`supplieradapter/qnm/QnmHttpExecutor.java` | 后续扩展 `QnmSupplierAdapterTest`，用含中文、空格、`+` 的表单断言保存的字节与服务端一致，并验证业务拒绝、HTTP 错误与回调归属。 |
| T5 仁跃 | `supplieradapter/renyue/RenyueSupplierAdapter.java`，沿用 `supplieradapter/singlestep/SingleStepHttpCallFactory.java` 创建请求 | 扩展 `RenyueSingleStepIntegrationTest`，断言首次提交的请求与响应独立持久化，实际启用的查询另建调用，异步回调不覆盖提交响应。运行 `sc_it RenyueSingleStepIntegrationTest`。 |

### T6–T7 其他供应链履约入口

**本阶段暂缓**。大润发到店购、盒马 O2O 和景区票务的条目留作后续计划。

- [ ] **T6 到店购与 O2O**。从 `SCJ/application/facade/InstoreChannelCommandFacade.java`、`O2OChannelCommandFacade.java` 及 `SCJ/border/instore/application/InstoreChannelLifecycle.java`、`SCJ/border/o2o/application/O2OChannelLifecycle.java` 跟进实际调用。使用相应操作号关联；只有确认存在供应商外呼才在其实际客户端接入 T1。扩展 `InstoreChannelCommandFacadeTest`、`O2OOrderCreationCoordinatorTest`，覆盖本地/采购商支付和通知控制组零供应商记录。`sc_unit InstoreChannelCommandFacadeTest,O2OOrderCreationCoordinatorTest` 与 `sc_it InstoreRefundFlowIntegrationTest`。实际存在供应商客户端时补同一次试单的逐调用核对。
- [ ] **T7 景区票务**。`SCJ/application/facade/YangshipinScenicTicketFacade.java` 与 `SCJ/supplieradapter/scenic/ScenicTicketSupplier.java` 是关联入口。锁票、释放、出票、查单仅在真实实现及能力启用时采集；接口或 fixture 不生成生产审计。扩展 `ScenicTicketFlowIntegrationTest`，验证缺配置未出站以及真实实现启用时的操作归属与报文来源。运行 `sc_it ScenicTicketFlowIntegrationTest`。实际客户端不存在的能力在验收结果中标为未启用。

### T8 中台查询与管理端

- [ ] 修改 `SCJ/border/order/application/OrderViewQueryService.java`、`SCJ/interfaceapi/admin/OrderViewController.java`。`route-record` 批量加载调用元数据并保留旧字段；按设计增加 `calls/{callId}/payload`，先校验订单可见性、调用归属和独立权限，再解密。成功访问审计提交后才返回，设置 `no-store` 并关闭响应体日志。新增权限种子使用现有 `script/deploy` 管理端菜单部署机制。使用 `OrderViewQueryServiceTest` 和新增 `SCT/interfaceapi/admin/OrderRoutePayloadContractTest.java` 验证排序、旧数据、空体、未响应、过期、跨订单及跨租户拒绝。运行 `sc_unit OrderViewQueryServiceTest,OrderRoutePayloadContractTest,SupplyChainModuleArchitectureTest`。
- [ ] 修改前端 `src/api/order/index.ts` 和 `src/views/supplier/order/components/RouteRecordDialog.vue`。渲染每步的调用清单，点击后才查原文并以纯文本显示，切单清除旧响应。用 fixture 验证多次调用、无权限、原文过期、迟到请求与旧接口，实机浏览器核对渲染；运行 `pnpm build:test` 并与现有类型检查基线对比。

### T9 独立电影服务

**本阶段暂缓**。电影相关条目留作后续计划。

- [ ] 在 `MVJ/integration/supplier/MovieSupplierHttpClient.java` 及 `jc/JcMovieSupplyClient.java`、`jy/JyMovieSupplyClient.java`、`lx/LxMovieSupplyClient.java` 对实际履约调用接入独立采集。用同包的 `MovieSupplyClient.java` 对照能力与调用方，记录真实具备的出票、查单、取消或退款动作。迁移注册到 `sql/mysql/movie/movie-db.changelog-master.yaml`，按 T1 语义实现电影库本地存储和授权查询。跨进程展示走显式授权接口。
- [ ] 新增 `MV/src/test/java/com/aifuli/module/movie/integration/supplier/MovieRouteCallEvidenceTest.java`，使用本地 HTTP 服务验证 JC、JY、LX 的请求字节、响应、失败及订单隔离。运行 `mvn -pl aifuli-module-movie-server -am test -Dtest=MovieRouteCallEvidenceTest -Dsurefire.failIfNoSpecifiedTests=false`。电影独立验收后才将该路径标记已接入。

### T10 联调与交付

- [ ] 在 `docs/集成测试.md` 写入环境、夹具、改造前后对照、请求计数、权限和实际用例结论。用不同供应商复现失败换渠、超时后原单查询、终态写入故障、历史仅摘要。以调用次数、启用能力、订单终态、扣退款和资产结果交叉核对。每条路径分别标注「已验证」「未启用」或「尚未验证」。留存期限与预算按详细设计在启用前确认。
- [ ] 运行供应链常规门禁和集成门禁 `mvn -pl "$SC" -am verify`、`mvn -pl "$SC" -am verify -Psupply-chain-integration`，检查各自测试报告并复核前端专项结果。共享环境的迁移、开单与部署按已有授权流程执行。
