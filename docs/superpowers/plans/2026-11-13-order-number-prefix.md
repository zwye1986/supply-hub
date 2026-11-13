# PO / BO 订单编号实施计划

> 执行采用 executing-plans，在当前工作区完成。用户后续已授权中文提交并推送本次前后端改动，不包含部署或共享环境写入。已存在的其它任务改动保持原状。

**目标：** 管理端自动生成 PO 数字号，新标准履约生成独立 BO 数字号，历史身份不变。

**架构：** 在现有事务外 Redis/MySQL 号段发号服务扩展三号用途和专用单号 PO API，控制器沿用录入权限，前端异步取号且复用已有订单身份。

**技术栈：** Java21、Spring MVC、MyBatis、Redis Lua、Vue3、TypeScript。

## 1. 发号与受理

- [x] 在 `OrderNoAllocationServiceTest` 先增加/调整标准批次独立三号、段末剩1/2与 PO 单号共享流水的断言；运行 `mvn -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am test -Dtest=OrderNoAllocationServiceTest,OrderNoPropertiesTest -Dsurefire.failIfNoSpecifiedTests=false` 确认旧实现失败。
- [x] 修改 infrastructure/identity 下用途、预分配对象、分配服务、MySQL容量检查、Lua；标准批次返回 `new PreparedOrderNumbers(order, bill, BusinessNoPrefixes.BO + attempt)`，PO 专用方法返回 `BusinessNoPrefixes.PO + 单号消费结果`。
- [x] 修改 RechargeFrequencyAcceptanceCoordinator 与 FulfillmentAcceptanceLifecycle，消费预分配 BO 而非 ULID；更新测试夹具与断言，运行上述测试为绿。

## 2. 管理端 API 与前端

- [x] 在管理接口契约/HTTP测试覆盖 POST order-numbers 权限、27位字符串与重复取号不同，增加前端异步生成与原号保护测试并先验证失败。
- [x] OrderEntryAdminController 注入现有分配器，新增 `@PostMapping("/order-numbers")`、`@PreAuthorize(ORDER_CREATE_EXPRESSION)`，返回专用 PO 分配结果。
- [x] 修改 `src/api/order/entry.ts` 和 `OrderEntryDialog.vue`，通过 `request.post<string>` 获取号码；取号中禁止提交，关闭/编辑/新请求失效旧响应，不回退本地生成。
- [x] 执行 Node 前端行为测试、适用 lint、类型检查、构建及真实组件 DOM/渲染检查。类型检查未通过，见下方实际结果，勾选仅表示已执行。

## 3. 集成、兼容与记录

- [x] 在现有 OrderNoRedisIntegrationTest 覆盖三号原子性、多实例混合用途与三号段末容量；真实隔离 MySQL/Redis 执行 `-Psupply-chain-integration` 对应门禁。
- [x] 运行供应链单元、契约、架构与标准 HTTP 受理门禁；核对历史原号回放、DDL 不变、无其它业务编号变更。扩展门禁未全绿，见下方实际结果。
- [x] 按用户最新确认取消商城 MALL_CARD 源头改号及源码定位待办；新旧商城传入编号均保持原样，不在供应链入口换号。
- [x] 将命令与实际通过/失败/未执行结果追加 `docs/集成测试.md`，更新详细设计实施状态，交付当前未提交状态。

## 4. 实际结果与未完成边界

- Server 单元/架构2686项通过；前端74项通过，`pnpm build:test` 与定向ESLint/Prettier/Stylelint通过。实际SFC与Element Plus截图、DOM检查完成，一次性预览夹具已删除。
- API 单元173项中1项失败，报错为既有电影错误码1050001187缺重试映射；前端 `pnpm ts:check` 因本次未修改文件的类型错误失败。
- 扩展 `verify` 共507项契约/集成测试，505通过、2个error；`FulfillmentAcceptanceIntegrationTest` 的两个目录限额场景在启动附加电影定价装配时缺 `TaxRateDictionaryAdapter`，尚未执行到编号断言；对应测试及服务源码本次未修改，未绕过或修复该门禁。标准/限频受理、华昇历史ULID恢复、核心编号集成均通过。日志 `.amp/in/order-no-integration-final.log`。
- 核心门禁独立复跑成功：62项单元/架构及79项真实MySQL/Redis/HTTP集成全部通过，0失败/错误/跳过，`BUILD SUCCESS`。日志 `.amp/in/order-no-core-final.log`。命令如下；扩展门禁在同一命令的 `-Dit.test` 后追加 `FulfillmentAcceptanceIntegrationTest,ProjectStandardAcceptanceIntegrationTest,RechargeFrequencyAcceptanceIntegrationTest,HuashengRecoveryIntegrationTest,*ContractTest`。

```bash
mvn -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am verify \
  -Psupply-chain-integration \
  -Dtest=OrderNoAllocationServiceTest,OrderNoPropertiesTest,OrderNoFormatterTest,RechargeFrequencyAcceptanceCoordinatorTest,OrderNoArchitectureTest,SupplyChainModuleArchitectureTest \
  -Dit.test=OrderNoSegmentIntegrationTest,OrderNoRedisIntegrationTest,OrderNoFaultIntegrationTest,ChannelOrderNumberIntegrationTest,StandardProjectHttpClosureIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false
```

- 商城编号无需修改：用户明确 MALL_CARD 由商城传入，不属于本次改造范围；不再需要商城源码，原待办及阻塞取消。管理端自动生成PO、供应链新建BO的实现范围不变，无需追加代码变更。
- 用户已授权中文提交并推送，实际交付以Git记录为准；本线程未部署或改变生产编号生成，没有历史UPDATE、DDL或共享环境写入。运行环境为Homebrew Java26、项目release21，未作JDK21运行时/生产验收。
