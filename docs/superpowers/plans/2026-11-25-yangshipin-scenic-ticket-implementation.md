# 央视频景区票务接入实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在现有 `supply-chain-server` 中完成央视频目录、锁票、释放、支付完成同步出票及本地查单闭环，真实供应商协议留待后续实现。

**Architecture:** `interfaceapi.open.yangshipin` 只负责外部协议；`application.facade` 编排事务外调用；`border.scenicticket` 拥有总单详情、逐票和操作状态；`tradecore.catalog` 拥有景区目录。MySQL 唯一键与条件更新裁决并发，网络调用不进入数据库事务。

**Tech Stack:** Java 21、Spring Boot、MyBatis Plus、Liquibase、MySQL 8.4、JUnit 5、Mockito、Testcontainers。

---

## 实施文件结构

- 新增 `074-yangshipin-scenic-ticket.sql`：三张目录表、三张交易表及总订单永久键/CHECK 前向扩展。
- 新增 `tradecore.catalog.scenic`：景区、门票、场次票档 DO、Mapper、目录模型、查询与发布服务。
- 新增 `border.scenicticket.domain`：场景状态、单票状态、操作结果、状态投影及供应商 SPI 类型。
- 新增 `border.scenicticket.dal`：订单、票券、操作 DO 与 Mapper。
- 新增 `border.scenicticket.application`：原子建单、动作认领、结果落库、敏感信息编解码、查单。
- 新增 `supplieradapter.scenic.ScenicTicketSupplier`：唯一强类型供应商边界；生产代码不注册模拟实现。
- 新增 `application.facade.YangshipinScenicTicketFacade`：同步锁票/释放/出票和恢复编排。
- 新增 `interfaceapi.open.yangshipin`：五入口、snake_case DTO、独立响应和异常边界。
- 修改总订单类型、安全/网关精确路由及集成测试文档；公开前缀、Q6/Q8 配置未定前默认不开放公网路由。

## Task 1：MySQL 数据契约

**Files:** `074-yangshipin-scenic-ticket.sql`、changelog、`ScenicTicketMigrationIntegrationTest`。

- [ ] 先写 MySQL 失败测试：新增六表、唯一 `(project_id, pay_order_no)`、同采购商跨项目同号不冲突、CARD/INSTORE/O2O 旧键保留。
- [ ] 验证景区单必须有项目、SKU、正数量、无 CARD 回执、无游客充当 `buyer_user_id`；金额全部 BIGINT 分。
- [ ] 验证 `sc_scenic_ticket(order_id,ticket_seq)`、`sc_scenic_operation(order_id,action)`、`request_no` 唯一。
- [ ] 在独立变更集重建生成列：CARD 保留 `standard_project_key`；SCENIC_TICKET 使用独立 `scenic_project_key`；两者均排除 `legacy_buyer_key`；不改已发布 SQL。
- [ ] 跑真实 MySQL 全量升级、二次升级、历史样本和重复键测试。

## Task 2：景区目录与订单状态纯逻辑

**Files:** 目录 DO/Mapper/服务、状态枚举、`ScenicOrderSummaryPolicy`、`ScenicOrderProtocolStatus`。

- [ ] 测试并实现对金额 `BigDecimal` 的精确整数分校验、`Math.multiplyExact` 总价和逐票实名数量校验。
- [ ] 测试并实现先以项目有效 PLT→BPD→平台 SKU 裁剪票档，再按稳定编码构建景区→门票→日期→场次→票档树；不按名称合并。
- [ ] 锁票只使用与目录相同的票档查询；空目录返回空集合，不从 `total` 推导真实库存。
- [ ] 实现公共状态投影：处理中→PROCESSING、已出票→SUCCEEDED、已取消→CANCELLED、明确失败→FAILED、待人工→MANUAL。
- [ ] 实现协议状态 3/5/6/7/8 聚合和单票字符串状态；核销与退票混合时按设计失败关闭，等待 Q7。

## Task 3：交易持久化与敏感信息

**Files:** 三张交易 DO/Mapper、`ScenicTicketLifecycle`、`ScenicTicketSensitiveCodec`。

- [ ] 测试并在 `supplyChainTransactionManager` 内原子插总单、景区详情、逐票和唯一锁票操作，再回填 `detail_id`。
- [ ] 使用 `OrderNoAllocationService.prepare(ORDER_ONLY)` 在业务事务外取号；锁票操作使用既有 `OP_` 发号器。
- [ ] 使用 `HmacFingerprintPort` 覆盖商品组合、数量、总额和按顺序游客资料；使用 `EnvelopeCryptoPort` 保存游客、订单码和二维码。
- [ ] 采购结算额只读取已发布项目 SKU 的真实 B 端结算单价并乘数量；缺失则拒单，不写游客票款或零占位，不执行资金动作。
- [ ] 同键同参重放不读取当前目录改判；异参/换游客冲突。唯一键竞争结束失败事务后读取获胜单。
- [ ] 使用条件更新实现 LOCKED→RELEASING 和 LOCKED→ISSUING；已出票、已取消回放不复活、不重发。

## Task 4：供应商 SPI 与同步编排

**Files:** `ScenicTicketSupplier`、`YangshipinScenicTicketFacade`、测试用可控适配器。

- [ ] 定义 lock/release/issue/query 强类型请求与成功、明确拒绝、未知结果，不接收央视频 DTO、Mapper 或签名密钥。
- [ ] 测试锁票只有权威成功才返回订单号；失败/未知保留原操作，恢复时按原请求号 query。
- [ ] 测试释放只有权威成功才取消；已支付或出票中冲突；迟到支付只保存事实并转受控处置。
- [ ] 测试支付通知同步等待 issue；校验原逐票关联、票 ID 唯一、数量完整、订单码及电子票二维码齐备。
- [ ] 在一个结果事务保存全部票券、订单码、操作成功及公共状态，然后才返回成功。
- [ ] 测试部分票券、异常、响应丢失和本地结果回滚不得成功；重入查原单并沿用原票 ID。
- [ ] 测试释放与支付竞争只有一方获胜；测试适配器仅位于 `src/test`。

## Task 5：HTTP 契约与独立认证边界

**Files:** 央视频 DTO/Controller/响应与异常映射、专用认证组件、Gateway/application YAML。

- [ ] 测试五个方法与路径、`status/message/data`、完整嵌套 snake_case、双订单号、逐张游客校验和 `amount` 数字精度。
- [ ] Controller 不访问 DAL；订单查询只读本地提交事实，完成项目和双号归属检查后才解密并审计。
- [ ] 业务错误统一转为央视频响应，不泄露框架 `code/msg/data`；Q8 未定的状态码集中到协议映射层。
- [ ] 独立实现候选 PDF 签名解析和测试向量，不复用或降级既有 HMAC；正式动作绑定、时间窗、轮换未确认前不启用生产入口。
- [ ] Gateway 仅配置可显式启用的精确路由，不重写原始 Query/Body；无匿名生产回退。

## Task 6：整体验证与交付

- [ ] 运行新增逻辑、HTTP ContractTest、MySQL 并发/迁移测试。
- [ ] 运行 `SupplyChainModuleArchitectureTest`、既有供应链逻辑测试及 `supply-chain-integration`。
- [ ] 在 `docs/集成测试.md` 登记自动化覆盖、测试目录/订单准备方式和真实供应商联调缺口。
- [ ] 检查差异无模拟供应商进入生产、无明文游客/票码日志、无无关重构；报告未执行的实机联调。
- [ ] 未经用户授权不提交或推送。
