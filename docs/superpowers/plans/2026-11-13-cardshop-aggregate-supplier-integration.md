# 卡管聚合供应商接入实施计划

> **执行要求：** 获得开始实现的指示后，使用 `executing-plans` 逐项执行；若用户明确选择子代理协作，使用 `subagent-driven-development`。本计划不授权自动提交、推送、部署、充值或共享数据库写入。每项以独立检查点交付，不把“通过测试”当作已上线。

**目标：** 中台通过普通机构账户采购卡管商品；卡管内部独立路由，成功交付一张完整卡券，最终失败全额退回机构余额后中台释放采购商预占。

**架构：** 卡管新增窄版本API和两张订单归属/尝试表，复用机构账务、商品授权及现有渠道；中台新增适配器、冻结执行材料、持久查单和资产解码，复用现有订单、资金、Timer与Case。三个仓库通过HTTP契约集成，不共享数据库或Java DTO包。

**技术栈：** 卡管现有Spring/MyBatis-Plus/MySQL/Liquibase/MQ；中台Java 21、Spring、MyBatis-Plus、PersistentTimer、Redis、信封加密；管理端Vue 3/TypeScript/Element Plus。卡管POM源码目标为Java 8，不引入record、switch表达式等新语法，也不为本次升级依赖。

**状态（2026-11-15，17:14复验）：** T0～T11本地实现及隔离闭环完成，四个真实HTTP场景通过。经用户授权补齐API电影错误码1187～1190的重试映射后，JDK21完整供应链命名空间门禁为API131项、server单元/架构2788项及集成/契约362项，合计3281项零失败/错误/跳过，打包与verify为BUILD SUCCESS；证据及历史失败保留在`docs/集成测试.md`。整体门禁仍非全绿：前端类型检查54条诊断未处理；电影1182～1186另有既有编号碰撞，本次未调整公共编号。卡管新单、中台装配仍默认关闭，未开放运行环境allowlist。业务依据为 [已确认详细设计](../specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md)。退款到账指原卡管机构余额及退款流水一起提交，不是银行提现。三仓本地未提交，未推送或部署；T12/T13未授权、未执行，不宣称生产或全仓验收通过。

---

## 1. 按依赖推进，先跑通卡管，再接中台

| 任务 | 内容 | 依赖 | 完成检查点 |
| --- | --- | --- | --- |
| T0 | 基线、工作区和隔离测试准备 | 无 | 测试可重复，未触碰共享数据 |
| T1 | 双方协议及独立测试向量 | T0 | 接口和签名契约冻结，错误结果不能释放资金 |
| T2 | 卡管增量表、归属与恢复存储 | T1 | 永久身份和任务原子性真实MySQL验证 |
| T3 | 卡管商品开放与原子受理 | T2 | 一次建单、一次扣款、零MQ丢单 |
| T4 | stock新旧入口原子消费 | T2 | 同库存共售不重发、不重复扣库存 |
| T5 | 卡管派发、查询与内部路由 | T3、T4 | 只有确定失败可换渠，未知查原单 |
| T6 | 卡管退款与旧入口隔离 | T5 | 永久停发、退款一次到账，卡管里程碑A |
| T7 | 中台元数据、凭据和协议适配器 | T1 | 冻结价格/密钥不漂移，HTTP契约通过 |
| T8 | 中台卡管资产往返 | T7 | 卡密原值入库与标准接口取回一致 |
| T9 | 中台持久恢复和资金关闭 | T7、T8 | 退款待完成仍冻结，到账后释放一次 |
| T10 | Case原单核实及管理端展示 | T9 | 无人工绕过退款的关单动作 |
| T11 | 双服务集成与兼容回归 | T6、T10 | 隔离双服务闭环，里程碑B |
| T12 | stock真实灰度与回退演练 | T11，另需操作授权 | 真实账、卡、流水一致，里程碑C |
| T13 | 其他卡管渠道认证 | T11，逐渠道授权 | 不把stock通过泛化为所有渠道可用 |

T7可以在T1稳定后独立开发，但最终联调依赖T6；不同时修改同一仓库的共享生命周期或资产代码。一次交付一个任务的红/绿证据、实际文件和剩余限制。后续如获提交授权，优先按上表任务/里程碑形成中文语义提交，不把每次试错单独提交。

## 2. 路径与职责约定

以下前缀用于缩短长路径，拼接后为精确路径，不代表新模块或可自由选目录。

| 前缀 | 绝对路径 |
| --- | --- |
| C | `/Users/mac/codespace/cardshop/.worktrees/supply-coupon-v1/cardShop-admin/src/main/java/com/ruoyi/web/mc/` |
| CR | `/Users/mac/codespace/cardshop/.worktrees/supply-coupon-v1/cardShop-admin/src/main/resources/` |
| CT | `/Users/mac/codespace/cardshop/.worktrees/supply-coupon-v1/cardShop-admin/src/test/java/com/ruoyi/web/mc/` |
| CTR | `/Users/mac/codespace/cardshop/.worktrees/supply-coupon-v1/cardShop-admin/src/test/resources/` |
| S | `/Users/mac/codespace/supply-hub-cardshop-v1/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/` |
| SR | `/Users/mac/codespace/supply-hub-cardshop-v1/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/resources/` |
| ST | `/Users/mac/codespace/supply-hub-cardshop-v1/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/` |
| STR | `/Users/mac/codespace/supply-hub-cardshop-v1/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/resources/` |
| W | `/Users/mac/codespace/supplychainhubweb/` |

新增类只承担本次边界：`SupplyCouponOrderTransactions`负责数据库原子状态，`SupplyCouponOrderService`负责受理/查询编排，`SupplyCouponOrderRecoveryService`负责派发恢复；中台`CardshopOperationExecutor`负责协议事实，`CardshopFulfillmentLifecycle`负责领取/结果落库，`CardshopRecoveryService`负责执行下一次查询。不能为每个字段创建独立helper，也不复制华昇整套流程。

文中的代码块是关键算法、测试输入和预期断言，不是假称已经存在的可编译补丁。新增类、测试和fixture按任务明确创建，实施时通过真实公开入口编写JUnit/Node测试；不引入Cucumber或新测试框架。

## 3. 测试命令和记录方式

### 3.1 卡管单元及协议测试

在cardshop仓库运行；`fulfillment-it`同时提供Surefire 3.5.4，具体 `-Dtest` 限定当前任务，避免顺带运行未准备环境的旧IT。根POM及admin默认 `maven.test.skip=true`，命令必须显式覆盖为false，不能把零执行当通过。`failIfNoSpecifiedTests=false`仅用于reactor中不拥有指定测试的模块；必须在cardShop-admin报告确认选中用例数大于0。

本机 `/usr/libexec/java_home -v 1.8` 优先命中JavaAppletPlugin JRE，不能用于编译。T0已验证完整JDK8位于 `/Library/Java/JavaVirtualMachines/jdk-1.8.jdk/Contents/Home`；以下变量只为本机执行环境，不写入应用配置。换机器须先核对bin/javac及lib/tools.jar，不升级项目Java版本。

```bash
export CARDSHOP_JDK8_HOME=/Library/Java/JavaVirtualMachines/jdk-1.8.jdk/Contents/Home
JAVA_HOME="$CARDSHOP_JDK8_HOME" mvn -pl cardShop-admin -am -Pfulfillment-it \
  -Dmaven.test.skip=false \
  -Dtest=SupplyCouponProtocolTest,SupplyCouponOrderApiTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

卡管真实MySQL测试采用已有 `TransferOrderMysqlTest` 的“显式本机端口、每用例随机私有schema、不加载Nacos”方式；新fixture使用 `supply.coupon.mysql.port`，只接T0创建的可销毁实例。`SUPPLY_COUPON_TEST_PORT`由T0记录的本次容器端口导出，不能指向现有业务MySQL。

```bash
: "${SUPPLY_COUPON_TEST_PORT:?先完成T0隔离数据库准备}"
JAVA_HOME="${CARDSHOP_JDK8_HOME:?先核对完整JDK8}" mvn -pl cardShop-admin -am -Pfulfillment-it \
  -Dmaven.test.skip=false \
  -Dsupply.coupon.mysql.port="$SUPPLY_COUPON_TEST_PORT" \
  -Dsupply.coupon.mysql.container="${SUPPLY_COUPON_TEST_CONTAINER:?先核对本线程容器ID或名称}" \
  -Dsupply.coupon.mysql.thread="${SUPPLY_COUPON_TEST_THREAD:?先核对容器线程标签}" \
  -Dtest=SupplyCouponSchemaMysqlTest,SupplyCouponOrderMysqlTest,SupplyCouponStockMysqlTest,SupplyCouponRecoveryMysqlTest,SupplyCouponRefundMysqlTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

新增MysqlTest仅在显式端口提供时执行；该命令运行后**跳过数必须为0**。测试fixture与启动实例使用同一不可销毁业务库的保护校验：loopback地址、当前容器所有权标识、随机schema前缀，清理只删除本次创建的schema和容器，不照搬已有固定库的reset方法。

### 3.2 中台单元、契约和真实MySQL

在supply-hub运行。当前默认Maven使用Java 26，下面显式选择项目Java 21；没有JDK21应先解决环境，不把Java26结果称JDK21通过。

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 21) mvn \
  -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
  '-Dtest=Cardshop*Test,FulfillmentOperationTicketFactoryTest,ProjectStandardAssetPayloadDecoderTest,SupplyChainModuleArchitectureTest,!**/*IntegrationTest,!**/*ContractTest' \
  -Dsurefire.failIfNoSpecifiedTests=false test

JAVA_HOME=$(/usr/libexec/java_home -v 21) mvn \
  -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
  -Psupply-chain-integration \
  '-Dtest=Cardshop*Test,SupplyChainModuleArchitectureTest,!**/*IntegrationTest,!**/*ContractTest' \
  '-Dit.test=Cardshop*IntegrationTest,Cardshop*ContractTest,FulfillmentCaseAdminContractTest' \
  -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false verify
```

使用已有Testcontainers MySQL 8.4和Redis，不传共享 `supply-chain.test.jdbc-url`。测试名称均在后续任务定义；逐任务时将列表缩小到对应类，不用测试通配符掩盖“类尚未创建”。保存Surefire/Failsafe实际计数、退出码及运行JDK。

### 3.3 前端

在W运行：

```bash
node --test tests/failure-closure.test.mjs
node --test tests/*.test.mjs
pnpm ts:check
pnpm build:dev
pnpm exec eslint src/api/order/failure-closure.ts src/views/supplier/order/components/FailureClosurePanel.vue
pnpm exec prettier --check src/api/order/failure-closure.ts src/views/supplier/order/components/FailureClosurePanel.vue
pnpm exec stylelint src/views/supplier/order/components/FailureClosurePanel.vue
```

T10已创建 `tests/failure-closure.test.mjs`；复用 `tests/fixtures/failure-closure.ts`、`failure-closure-api.ts`、`failure-closure.html`进行真实SFC预览。页面必须连接隔离API/fixture，不使用.env指向的共享站点。记录待退款、已退款、未知、无权限四种渲染及操作结果。

## T0：固定基线和可销毁环境

**文件：** 只读三仓AGENTS.md、pom.xml/package.json；记录到 `docs/集成测试.md` 的卡管接入条目。临时日志置各仓 `.amp/in/`，写前确认仓库本地exclude包含 `/.amp/in/`，不覆盖其他规则。

- [x] 分别记录三仓当前分支、HEAD和工作区差异；保留卡管已有HuashengTokenBroker改动和中台人工失败方案。当前前端工作区干净，不能继续把先前观察到的修改当作本线程所有。
- [x] 确认卡管可用运行JDK及依赖可编译，中台使用JDK21，前端沿用锁文件；不升级依赖解决基线错误。
- [x] 为卡管创建独占、仅loopback暴露的可销毁MySQL，记录容器ID/标签/动态端口；本次端口59074，后续执行前重新核对容器身份并导出SUPPLY_COUPON_TEST_PORT。测试不用生产profile，不加载卡管Nacos配置，不读取前端共享站点凭据。
- [x] 跑既有受影响基线：卡管 `TokenUtilsTest,TransferOrderServiceTest,MinisoLegacyOrderTransactionsTest,FulfillmentStatePolicyTest`；中台 `FulfillmentOperationTicketFactoryTest,ProjectStandardAssetPayloadDecoderTest,SupplyChainModuleArchitectureTest`；前端现有 `node --test tests/*.test.mjs` 和 `pnpm ts:check`。命令沿第3章替换测试类列表。
- [x] 记录失败基线而不修改不相关代码。检查点为数据库所有权、JDK及测试实际执行可证明；前端类型错误不计为通过，卡管业务修改尚未开始。详见 `docs/集成测试.md` 本条的T0记录。

## T1：将协议变成双方独立验证的契约

**新增：** `C/api/domain/SupplyCouponV1Dto.java`（Java8嵌套DTO/枚举）、`C/api/utils/SupplyCouponV1Protocol.java`；`CT/supply/SupplyCouponProtocolTest.java`；`CTR/supply/coupon-v1-vectors.json`。

**新增中台测试资料：** `STR/cardshop/coupon-v1-vectors.json`，与卡管向量内容相同、各自独立校验；不引入跨仓编译依赖。业务controller在T3创建，HTTP响应测试随其完成。

- [x] 将设计§4签名字段、订单快照和商品字段写成封闭DTO，补齐字段长度与现有列核对；所有金额字符串、ASCII编号、operation、版本严格校验，未知、重复及尾随JSON拒绝。加密HTTP外壳沿用AjaxResult，接线测试仍在T3。
- [x] 先写签名测试：独立JCE生成固定合成密钥和明文期望，比较生产签名；改金额1分、operation、product_id、timestamp、加入未知字段均拒绝；新入口不读旧关闭验签开关。
- [x] 记录DTO/协议缺失时的编译红及fixture缺失时的测试红；实现完整字段排序/UTF-8/Base64和常量时间比较后复跑，协议19项通过。期望签名不调用生产签名函数生成。
- [x] 将以下结果向量写入两仓fixture，为T7/T9提供相同契约但不同层次断言：

```json
[
  {"state":"REJECTED","closed":true,"delivered":0,"charge":"NOT_CHARGED","paid":"0","returned":"0","expected":"REJECTED"},
  {"state":"FAILED_FINAL","closed":true,"delivered":0,"charge":"REFUND_PENDING","paid":"10300","returned":"0","expected":"RESULT_UNKNOWN"},
  {"state":"FAILED_FINAL","closed":true,"delivered":0,"charge":"REFUNDED","paid":"10300","returned":"10299","expected":"MANUAL_REQUIRED"},
  {"state":"FAILED_FINAL","closed":true,"delivered":0,"charge":"REFUNDED","paid":"10300","returned":"10300","expected":"REJECTED"},
  {"state":"FAILED_FINAL","closed":false,"delivered":0,"charge":"REFUNDED","paid":"10300","returned":"10300","expected":"MANUAL_REQUIRED"}
]
```

- [x] 8个完整样例含原单身份、金额、扣退款凭证、version，以及成功资产、NOT_FOUND、幂等冲突；独立设计预期保存在fixture，已用cmp确认两仓逐字一致。中台实际适配器/资金映射测试仍属T7/T9，未执行。

## T2：卡管永久身份和任务存储

**新增：** `CR/db/changelog/20261113-supply-coupon-v1.xml`、`20261113-mc-supply-order.sql`、`20261113-mc-supply-order-attempt.sql`；`C/domain/McSupplyOrder.java`、`McSupplyOrderAttempt.java`；`C/mapper/McSupplyOrderMapper.java`、`McSupplyOrderAttemptMapper.java`及CR/mapper.system同名XML；`C/service/impl/SupplyCouponOrderTransactions.java`。

**修改：** `CR/db/changelog/db.changelog-master.xml`。**测试新增：** `CT/supply/SupplyCouponSchemaMysqlTest.java`、`SupplyCouponDatabaseSupport.java`；复用已核对的`CTR/transfer/legacy-schema.sql`，不重复复制同一旧表结构。

- [x] 核对旧主单、机构余额、流水及库存实体/Mapper；设计§5.1先补字段/类型后写两张增量表，逐列COMMENT，不种业务数据、不改旧表唯一键。新旧共享库存原子性仍在T4验证。
- [x] 迁移/唯一身份测试覆盖同机构重复、跨机构同外单、大小写、二次Liquibase无变化、旧结构/数据不改写；加载生产增量changelog，不另造测试DDL。
- [x] fixture在任何DDL前核对容器用途/线程标签、loopback端口及server_uuid，只删除本次创建的随机schema；错误归属实测被拒绝。迁移和存储分别先红，再实现以下原语：

```text
claim identity(orgCode, outOrderSn, requestDigest):
    INSERT唯一身份；冲突时回滚该事务后读取已提交身份
    同指纹返回现有订单；不同指纹返回冲突，不覆盖旧指纹
claim due task(rootId, version, now):
    锁定root；校验next_execute_at与当前next_action
    更新lease_until、execution_generation和version；提交后返回资格
publish result(rootId, generation, observation):
    锁定root；过期资格只留安全观察，不授权新交付
    同事务保存业务状态和下一任务
    FAILED_FINAL且REFUND_PENDING仍保留REFUND，不能因交付关闭清掉退款任务
    成功、未扣款拒绝或全额退款完成后才按终态清为NONE
```

- [x] 专用XML锁查询/条件更新全部参数绑定，按next_execute_at/id排序，数据库时钟判断租约；真实并发认领只成功一次。过期代次只留root安全观察，不能改状态或复位发送事实。
- [x] 真实MySQL覆盖第二表冲突后继续迁移、并发身份、异参冲突、任务事务故障回滚、未知/未发送不算最终失败、退款任务保留和金额/凭证门禁；测试零跳过。实际扣款、出库、退款流水写入及完整应用启动在T3～T6，不能以T2投影测试替代。

**T2接线约束：** `claimIdentity`只保存快照，业务入口不调用；T3已通过独立`accept`短事务完成身份、owner主单、余额、支付流水及DISPATCH，未先单独提交身份再扣款。`publishProgress`不接收外部金额或流水，清除退款任务只接受已入账的完整投影；T6还须验证原账凭证并原子加余额。全部已冻结候选是否耗尽由T5协调层判断，T2锁定全部已创建attempt并拒绝未确定结果。

## T3：商品接口与一次性原子受理

**新增：** `C/api/SupplyCouponApiV1.java`、`C/service/impl/SupplyCouponOrderService.java`、`C/domain/McSupplyCouponCandidate.java`；`CT/supply/SupplyCouponOrderApiTest.java`、`SupplyCouponOrderMysqlTest.java`、`CT/api/aspect/SupplyCouponAuthenticationLogTest.java`。

**修改：** T1 DTO/协议、T2事务/Mapper；`C/mapper/McDepartProductMapper.java`、`CR/mapper.system/McDepartProductMapper.xml`；`C/api/TKOrderApiV2.java`、`C/api/utils/TokenUtils.java`、`C/api/aspect/LogApiAspect.java`；扩展 `CT/api/utils/TokenUtilsTest.java`。

- [x] 先编写真实Mapper价格和受理测试：一个父商品有9800/10300分两个已认证、启用的测试候选授权，stock低价候选有库存，高价候选临时无库存；列表和新单仍使用10300。高价候选使用另一stock测试子商品，不借未认证真实渠道凑价格。再测撤权、停用、非卡券及字段契约不符候选排除。
- [x] 在新协议候选查询中统一机构授权、商品状态、交付形态及稳定排序，列表不直接复用旧queryDepartProduct_Dto聚合。首期仅开放stock候选的商品契约认证，实际单卡字段转换及原子出库仍属T4，其他真实渠道认证前不进入新协议可售集合。
- [x] 以新controller创建和只读查询驱动下列事务测试，先红后实现；余额检查和扣款是同一次数据库条件更新：

```text
机构余额50000分，新单预期10300分：
    提交后余额39700分；root=1、owner订单=1、支付流水=1、DISPATCH任务=1
同外单重复20次：
    仍为39700分，订单编号相同，库存未提前减少
同外单改成10299分：
    IDEMPOTENCY_CONFLICT，不覆盖或退款原订单
新外单预期10299分 / 余额10299分：
    分别PRICE_CHANGED / INSUFFICIENT_BALANCE，零扣款
支付流水INSERT触发数据库故障：
    余额仍50000分；本次身份、订单、支付和任务全部回滚
提交后MQ不可用：
    受理事实及持久DISPATCH仍存在，T5能恢复
```

- [x] 新业务接口强制普通机构鉴权及签名；query按orgCode+out_order_sn读唯一root，不触发重试。未扣款业务拒绝持久化REJECTED并永久停发，数据库异常返回系统错误而不是失败证据。
- [x] token响应兼容追加expires_in_seconds，取JWT及Redis实际有效期较短值；仅对复用认证和新协议路径抑制敏感全文日志，保留安全摘要。MockMvc/日志捕获验证越权、修改签名、开旧跳过开关、秘密不入日志；执行SupplyCouponOrderApiTest、SupplyCouponOrderMysqlTest、TokenUtilsTest。

**T3检查点（2026-11-14）：** 158项定向回归通过、零失败/错误/跳过，JDK8 reactor `package`成功。真实MySQL受理9项、HTTP/真实切面4项、认证日志6项、Token9项、旧切面7项、协议19项、T2存储15项及原退款/转账/履约89项。测试后的独占MySQL仅剩四个系统库。红绿证据与完整命令见`docs/集成测试.md`的T3执行记录。新入口无需MQ即可持久化DISPATCH，但本轮未执行T5恢复worker；T4共享出库、T5派发和成功资产查询、T6退款及旧入口隔离仍未完成，不能开启真实交易。

## T4：stock共享库存先取得所有权，再写出库

**实际修改：** `C/api/service/impl/StockCardSupplierTradeServiceImpl.java`、`StockCardOrderServiceImpl.java`、`C/service/impl/McOrderServiceImpl.java`、`McVoucherListServiceImpl.java`、`McBulkPurchaseOrderServiceImpl.java`、`C/api/BankExchangeH5Api.java`、`C/api/model/request/SupplierTradeRequest.java`；`C/mapper/McVoucherListMapper.java`和XML、T2的`McSupplyOrderAttemptMapper`和XML。`McOrderV2ServiceImpl`有效调用已走共享适配器，其无调用者的旧私有出库方法不改；商品及出库Mapper复用既有方法，未新增无用接口。

**新增：** `C/service/impl/StockCouponIssueTransactions.java`、`BankStockClaimTransactions.java`；`CT/supply/SupplyCouponStockMysqlTest.java`、`BankStockClaimMysqlTest.java`及`CTR/supply/stock-schema.sql`、`bank-stock-schema.sql`。两个事务类分别直接承担销售出库和银行1→2领取，不加透传wrapper。

- [x] 读取全部共享库存消费者及其预减标记，记录新路径未预减、旧路径已预减的两类调用；复现旧出库INSERT故障丢卡及重放取新卡。V5实际未预减，显式传false；银行保留既有不改商品计数口径，不重复扣enable_quantity。
- [x] 写真实事务测试并在旧行为下观察失败：旧适配器出库INSERT故障、失效卡、同订单重查均红；实现后用latch同时启动真实新旧消费者竞争最后一张，以触发器验证多张第二张出库及计数、名创记录、root写失败均完整回滚。
- [x] 将共同的“卡占有+出库”责任置于主库TransactionTemplate事务边界，按下列顺序实现：

```text
锁原订单；新协议另校验root/attempt资格，旧单不要求存在新表归属
已出库则返回绑定的原卡
以有效期、唯一ID排序锁定可用卡
条件删除/标记占有必须影响1行
写唯一出库记录；扣总库存
仅未预减的调用扣可用库存；任何写入失败回滚
写成功订单；新协议同事务写attempt/root成功，旧单保持原成功状态口径；提交
```

- [x] 调整上述实际消费调用点复用占卡约束；V5成功后不重复写单，后置异常不得覆盖已提交成功。订单事务参与旧MQ事务，导出先独立提交后外发；批采及银行领取分别锁订单和库存、严格检查写入，不扩改V5准入账务及银行商品计数。
- [x] SupplyCouponStockMysqlTest 18项、BankStockClaimMysqlTest 9项通过；分别断言卡券、所属订单、计数、回放及回滚。实际V5公开方法首单/重放、批采Spring事务代理均覆盖；银行与stock竞争使用真实MySQL，其中stock挡板直接模拟同等锁/条件删除，不冒充完整银行HTTP验证。

**T4检查点（2026-11-14）：** 259项定向回归零失败/错误/跳过，JDK8 reactor `package`成功。另扩大运行`OrderMessageIntegrationTest`26项时11项报错，消费者第225行的`fulfillmentFacade`未注入；该测试及消费者与HEAD无差异，保留失败日志，不修改旧MQ测试或宣称全量通过。完整命令、红绿证据和验证限制见`docs/集成测试.md`的T4记录。测试夹具非生产DDL，未实发邮件/短信/银行请求，未启动业务应用或双服务。T5完整派发/成功资产查询与T6退款到账未完成，新单仍关闭。

## T5：卡管内部派发与确定失败后的换渠

**新增：** `C/service/impl/SupplyCouponOrderRecoveryService.java`、`SupplyCouponChannel.java`、`SupplyCouponAssets.java`、`C/task/SupplyCouponOrderTask.java`；`CT/supply/SupplyCouponRecoveryMysqlTest.java`。**修改：** T2事务/attempt存储、T3查询、T4stock入口与合法密文测试夹具。

- [x] 先写可控渠道挡板：明确拒绝、超时后成功、查询继续处理中、查询确定失败四种响应。挡板是测试实现，不据此注册任何真实渠道。
- [x] 测试ACCEPTED提交后重建worker、无MQ依赖的扫描、重复唤醒、发送标记提交后崩溃恢复及旧generation迟到；断言同一个root/attempt恢复，不重复机构扣款。未实启/故障注入真实MQ，不以重建worker冒充完整业务进程重启。
- [x] 实现扫描和逐候选执行，业务算法为：

```text
DISPATCH：取得root资格 → 生成attempt/稳定渠道请求号 → 提交可能发送标记 → 事务外调用
收到成功：验证完整资产 → 提交成功及原卡绑定
收到明确零交付失败：结束attempt → 还有候选则下一DISPATCH，否则关闭交付并置REFUND
发送超时/崩溃：下一动作QUERY同一attempt，禁止换候选
无法取得确定结论：MANUAL，保留已扣款，不假报FAILED_FINAL
```

- [x] 查询接口只投影持久事实；worker和HTTP查询不得互相隐式触发。原候选停用后不能再发送；已发送未知仍查询其原订单，不用撤权抹掉在途事实。
- [x] 跑SupplyCouponRecoveryMysqlTest，检查内部换渠顺序、原渠道请求号、一次扣款和至多一张资产；扫描同路径单单唤醒并发只有一个资格。真实MQ入口归属接线仍属T6，未在本轮宣称完成。
- [x] 三类资产的MockMvc实际controller签名/加密响应、已知/未知有效期、原值空白/换行/带签名URL、稳定asset_id、撤权/改价后冻结查询及关闭开关后的成功重放通过；不可解密卡密、残缺/多张资产转人工，成功后存储损坏不重领、不退款。

**T5检查点（2026-11-14）：** 新增26项隔离MySQL/HTTP/恢复用例通过；累计285项定向回归失败0、错误0、跳过0，JDK8 reactor `package`成功。Spring最小上下文实际注入stock渠道及专用task，CGLIB数据源切面在无效SLAVE上下文仍命中MASTER并完成真实事务。任务每种动作最多100条、租约60秒、处理中15秒后查询；仅注册stock，不开放真实外部渠道，不配置共享XXL任务。详见`docs/集成测试.md`的T5记录及`t5-final-package.log`。T6退款到账及旧写入口隔离仍未实现，不能启用真实新单。

## T6：卡管退款到账及所有旧写入口隔离

**实际修改：** T2事务/Mapper及T5恢复/查询；`C/service/impl/McOrderServiceImpl.java`、`McOrderV2ServiceImpl.java`、`McOrderCustomerReissueServiceImpl.java`、`StockCouponIssueTransactions.java`、`C/api/queue/consumer/OrderMessageConsumer.java`、`C/miniso/bridge/MinisoLegacyOrderTransactions.java`。`McOrderController`和`AdminUnificationTask`已有委托链受服务门禁覆盖，未增加重复包装。直接受影响旧测试补齐必需依赖及归属表夹具，不放宽生产门禁。

**新增测试：** `CT/supply/SupplyCouponRefundMysqlTest.java`、`SupplyCouponEntrypointsTest.java`。

- [x] 先写退款事务测试：FAILED_FINAL且交付0/关闭已提交才可退款；PROCESSING、未知attempt、已交付均不能退款。用实际账表检查，不把日志当到账凭证。
- [x] 实现退款短事务，按原支付流水而非当前商品价退回原机构：

```text
按owner→root→attempt锁序，再锁原机构账户及支付/退款证据
已REFUNDED：返回已有退款事实
未满足最终停发条件：拒绝，不动余额
机构余额加原支付额 + 插入退款流水 + root写REFUNDED/金额/流水ID：同事务提交
任一步故障：全部回滚，保留REFUND_PENDING，由原任务恢复
```

- [x] 在旧handleOrderFail、retryOrder、deliverOrderCouponRecharge、singleRefundMethod、orderRefund、orderReturnStock、reissueOrder及客户补发入口，**写旧标记之前**识别新root归属；新单明确拒绝或跳过，旧MQ在幂等/PROCESSING之前ACK，不转调worker。补齐V2、旧查单/回调/存疑扫描及最终资金/stock事务门禁，缺表或依赖缺失不放行。
- [x] 通过真实服务入口调用已关闭新单，再送旧MQ消息，断言无新增支付/退款/出库；覆盖root-only、marker-only及both、伪造DTO和旧快照；正常旧单控制仍可退款并走旧MQ。
- [x] 退款24项、旧入口隔离27项及既有MINISO83项通过；余额39700→50000仅一次，缺退款凭证或退10299分不能输出完整REFUNDED。数据库写故障四个阶段整笔回滚，租约到期后恢复。里程碑A仅代表卡管隔离实现完成。

**T6检查点（2026-11-14）：** JDK8 reactor `package`通过，扩大定向回归共684项，失败0、错误0、跳过0，包含T1～T5、T6及直接受影响旧订单、MQ、MINISO、捷融、价格和代付回归。旧MQ26项已补齐测试依赖后通过；未修改旧业务来掩盖夹具问题。证据、完整命令及限制见`docs/集成测试.md`的T6记录和卡管`.amp/in/cardshop-supply/t6-verified-package.log`。`ManagedSettlementIT`及`MinisoBridgeMysqlContractTest`未执行，完整业务进程/真实中间件/双服务及生产数据质量未验收。新单默认关闭，未提交、推送、部署或触碰共享数据；下一步T7。

## T7：中台连接器、冻结材料和协议适配器

**新增：** `S/supplieradapter/metadata/CardshopOrderV1Metadata.java`；`SR/supply-chain/adapter-schemas/cardshop-order-v1-connector.schema.json`、`cardshop-order-v1-offer.schema.json`；`S/supplieradapter/cardshop/CardshopOperationExecutor.java`、`CardshopProtocol.java`、`CardshopHttpClient.java`；`S/infrastructure/token/cardshop/CardshopTokenManager.java`；`S/infrastructure/configuration/CardshopFulfillmentConfiguration.java`；`S/border/fulfillment/domain/CardshopOrderFact.java`。

**实际修改：** `S/supplieradapter/metadata/AdapterMetadata.java`、`S/tradecore/supply/application/ConnectorValidationService.java`、`SupplierOfferPublicationService.java`、`S/border/fulfillment/domain/OperationTicket.java`、`S/border/fulfillment/application/FulfillmentOperationTicketFactory.java`。已有Registry、PublishedConnectorConfigurationResolver、CompositeOperationExecutor和FrozenCredentialSetResolver直接复用，无需复制实现或增加分派分支；扩展测试覆盖其卡管接线。

**测试：** 新增 `ST/supplieradapter/cardshop/CardshopOperationExecutorTest.java`、`CardshopHttpContractTest.java`、`ST/supplieradapter/metadata/CardshopOrderV1MetadataTest.java`、`ST/infrastructure/token/cardshop/CardshopTokenManagerIntegrationTest.java`；扩展已有TicketFactoryTest、CredentialSetResolverTest。

- [x] 先测发布拒绝错误能力/凭据：只允许ISSUE_ASSET+QUERY_ORDER、SINGLE、FORBIDDEN、QUERY_ORDER恢复；创建画像DEDUP_ONLY。配错AES或私钥占位不可发布，不开启运行环境allowlist。
- [x] 增加CardshopCredentialMaterial及冻结金额输入，验证Ticket使用BOrder固定billno/offerVersion/connectorVersion、expectedSupplierSettlementAmount及冻结credential item身份；拒绝新供给替换、价格不匹配和provider/item/version漂移，不静默解析最新密钥。
- [x] 用MockWebServer验证真实请求路径、签名字段、Authorization、trace-id及超时行为；执行T1独立向量，完整金额/身份/凭证不符转人工；HTTP200且state失败不直接视为退款成功。
- [x] 实现协议边界及token共享：刷新锁按环境+appId，缓存有效期取服务端上限并扣认证耗时，所有节点复用；认证错误仅条件失效旧token，不重放可能发送的create。禁止自动重试、重定向及私网DNS，沿用已有HTTP客户端约束。
- [x] 运行本任务单元、HTTP ContractTest和真实Redis token IntegrationTest，证明两节点刷新不互踢；字段缺失/未知状态不能落REJECTED，旧适配器执行器分派不变。

**T7检查点（2026-11-15）：** 中台独立worktree JDK21 reactor `verify`成功，494项单元/架构与38项隔离集成/契约全部通过（532项，无重复计数），涵盖卡管、既有元数据/发布/凭据/执行器、模块边界以及真实MySQL冻结凭据回归。卡管HTTP契约3项、真实Redis共享Token2项通过；三种资产保留原值，损坏封装/大整数伪200保留未知。证据见`docs/集成测试.md`的T7记录及中台`.amp/in/cardshop-t7/final-verify.log`。只完成协议事实，不代表资产已经入库或采购商资金可以释放；T8/T9及双服务完整应用联调未完成，默认关闭、未提交或部署。

## T8：卡管资产完整往返

**新增：** `S/border/fulfillment/application/cardshop/CardshopAssetCodec.java`；`ST/border/fulfillment/application/CardshopAssetIntegrationTest.java`、`ST/border/fulfillment/application/cardshop/CardshopAssetCodecTest.java`、`CardshopAuthorizedAssetIntegrationTest.java`。

**修改：** `S/border/fulfillment/domain/OperationAssetFact.java`、`S/border/fulfillment/application/SupplierOrderLifecycle.java`、`ProjectStandardAssetPayloadDecoder.java`；扩展 `ST/border/fulfillment/application/ProjectStandardAssetPayloadDecoderTest.java`。

- [x] 先写公开资产查询的往返测试，使用下面不对称合成内容区分“看起来有卡”和“字段完整”：

```json
[
  {"asset_type":"CARD_CODE_SECRET","card_code":"  SYNTHETIC-001 ","card_secret":" PASS-002  "},
  {"asset_type":"VOUCHER_CODE","voucher_code":"SYNTHETIC-003"},
  {"asset_type":"VOUCHER_URL","voucher_url":"https://example.invalid/redeem?a=1&sig=a%2Bb%3D"}
]
```

- [x] 测试双字段契约缺卡密、URL另需口令但标准契约未认证、数量不是1、成功无资产、过期/未知有效期规则；不能当作完整交付，不通过另一create补卡。
- [x] 增加卡管payload类型判别和schema，保持原值，沿现有AAD、KMS加密与指纹存储；明确分派卡管/华昇codec，历史华昇protectedPayload仍走原分支。
- [x] 由标准授权查询解密得到原始字段；跨采购商读取被拒绝，rawObservation/protocolFact/toString和日志无卡密，重复成功不生成第二张资产。
- [x] 运行CardshopAssetIntegrationTest与既有资产解码/华昇资产集成回归；断言原字节/标准DTO字段和有效期，不仅断言“资产记录存在”。

## T9：中台恢复任务和退款后释放资金

**新增：** `S/border/fulfillment/application/cardshop/CardshopFulfillmentLifecycle.java`、`CardshopRecoveryService.java`、`CardshopRecoveryTimerHandler.java`、`CardshopCheckpointCodec.java`；`ST/border/fulfillment/application/cardshop/CardshopRecoveryIntegrationTest.java`、`CardshopSettlementIntegrationTest.java`。

**修改：** `S/border/fulfillment/domain/FulfillmentTimerTaskTypes.java`、`S/border/fulfillment/application/FulfillmentOperationExecuteHandler.java`、`SupplierOrderLifecycle.java`。冻结Ticket复用T7入口，Mapper复用现有MP锁/CAS能力，无需新增SQL。

- [x] 先写领取提交后崩溃/丢响应回归：真实Timer和operation已落库，重启后查原billno；NOT_FOUND反复返回只转人工，不能改号、重create或释放资金。
- [x] 创建新CARDSHOP_ORDER_RECOVER任务，首次执行在同一事务中保存EXECUTING、冻结checkpoint和恢复任务，再事务外create。复用已有lease/generation/recoveryDeadlineAt/businessSendPossibleAt字段，不加恢复表。
- [x] 实现恢复结果与下一Timer原子落库；查询回写原履约operation，不生成“查询成功=业务成功”的独立终态。收到较旧版本只留观察，同版本冲突或相反终态开Case。
- [x] 在真实资金服务上验证以下行为，预占示例12000分与供应价10300分故意不同，防止错误按供应商金额释放采购商资金：

```text
采购商预占12000，卡管支付10300，FAILED_FINAL/REFUND_PENDING：剩余预占12000，已释放0
退款字段为REFUNDED但退10299、缺流水ID、错order_sn：剩余预占12000，人工核实
FAILED_FINAL/关闭/交付0/原支付10300/退款10300/合法凭证：剩余预占0，已释放12000
重复同一退款快照：累计仍只释放12000
未扣款REJECTED且有完整关闭证据：直接释放12000
成功完整资产、价格10300匹配：走原成功结算，不走退款释放路径
```

- [x] 让CardshopSettlementIntegrationTest先在“只要FAILED_FINAL就释放”的错误映射下失败，再实现精确到账判据；用既有FundReservationService处理本单剩余预占，不直写account DAL。运行两个新增集成测试和架构门禁，记录Timer重启/双节点实际结果。

**T8/T9检查点（2026-11-15）：** 本地实现及隔离自动化完成，证据见`docs/集成测试.md`的T8/T9记录。三型受控claim/apply→真实资金/加密资产→标准授权查询通过；真实MySQL持久任务可由新Timer节点领取，Spring上下文关闭重建后由真实恢复Handler只查询原身份，双线程独立事务仅一方取得同代次。恢复编排测试的TicketFactory/出站端口为替身，HTTP协议另由本机MockWebServer验证；不等同完整双服务Boot应用或真实渠道实机验收。T10管理端原单核实、T11双服务联调仍未完成，禁止启用真实新单；未提交、推送或部署。

## T10：原单核实与管理端待退款状态

**实际后端：** 复用 `S/interfaceapi/admin/FulfillmentCaseAdminController.java`，修改`S/border/fulfillment/application/FulfillmentCaseAdminService.java`，新增`application/cardshop/CardshopCaseService.java`及Timer Handler；以真实MySQL的`ST/border/fulfillment/application/cardshop/CardshopCaseIntegrationTest.java`覆盖业务，扩展既有`FulfillmentCaseAdminContractTest`覆盖权限和DTO契约，不重复新建同义契约测试。

**修改前端：** `W/src/api/order/failure-closure.ts`、`W/src/views/supplier/order/components/FailureClosurePanel.vue`；**新增测试：** `W/tests/failure-closure.test.mjs`；复用 `W/tests/fixtures/failure-closure.ts`、`failure-closure-api.ts`、`failure-closure.html`。

- [x] 后端先测GET详情、verify受理和action结果；actionNo重复不得重复提交查询，caseVersion/generation冲突拒绝，操作人只能来自登录态。卡管confirm-failure/retry-take即便绕过前端请求也拒绝。
- [x] 按设计§6.3给详情和动作增加可选资金/履约事实，保持旧华昇字段及行为。verify只查一次原单，可信终态由T9受控入口推进；核实HTTP成功仅表示命令受理。
- [x] 写Node行为测试：待退款显示“卡管履约已失败，退款未到账，采购商资金仍预占”；到账显示原单退款凭证和已释放状态；未知不显示“0元”；无权限不发verify。新增金额字符串按整数分精确格式化，不用Number处理超安全范围值。
- [x] 根据服务端资格渲染原单核实，卡管不显示可执行的“确认失败关单/重新购买”；旧华昇作为控制组保持现有按钮。请求失败和切换订单时保留组件已有epoch/读版本隔离，不覆盖后到的新订单。
- [x] 运行第3.3节检查；实际渲染待退款、到账、未知、无权限状态，截图并用view_media逐张检查。记录真实API权限/DOM断言，不能用截图代替行为证据；类型检查54条诊断未通过，不计为通过。

## T11：双服务闭环与完整兼容门禁

**新增：** `ST/interfaceapi/open/project/CardshopEndToEndIntegrationTest.java`；卡管 `CT/supply/SupplyCouponHttpTestServer.java`（仅测试进程启动器，不进入生产包）。复用 `ST/interfaceapi/open/project/StandardProjectHttpClosureIntegrationTest.java` 的中台真实HTTP/项目签名/采购商fixture；卡管启动器复用T0/T2隔离库和真实controller/service/Mapper，不加载Nacos。

**修改：** `docs/集成测试.md`卡管条目；卡管运维文档位于本次独立worktree `/Users/mac/codespace/cardshop/.worktrees/supply-coupon-v1/doc/供应链中台卡券接入.md`，内容只引用已冻结协议及实际启动/停止方法，不修改根cardshop工作区。

- [x] T3/T6已有单服务成功后，再启动上述两套测试进程：两套独立数据库，卡管stock使用合成卡，中台使用实际卡管适配器。启动器返回临时端口和停止句柄，由测试生命周期创建/回收，不能靠固定共享地址。
- [x] 从中台项目签名下单跑成功链路，核对采购商预占/结算、卡管机构扣款、一次出库、两边原单号及标准资产查询；不要直接调用内部adapter冒充端到端。
- [x] 跑确定失败退款闭环，并在退款提交前暂停卡管：中台仍冻结12000分；允许退款提交后查询，卡管余额回原值，中台释放12000分。再对同一结果重查、中台上下文重建并重复消息，账和卡都不增加。
- [x] 跑网络丢响应、未知、stock新旧共售和旧重试/补发入口隔离。双服务覆盖create响应丢失；持续未知由中台MySQL测试覆盖，新旧共售及旧入口隔离由卡管单服务MySQL/EntrypointsTest覆盖，不冒充双服务全部覆盖。第二候选也是真实stock，不表述为其他渠道认证。
- [x] 执行第3章定向门禁，并扩大供应链服务端单元/架构及直接受影响契约/集成回归、卡管直接受影响测试、前端全部Node/类型/构建。API映射失败经授权修复并复跑包含API的3281项通过；前端类型检查失败保持记录，不删除断言、不伪称整体全绿；实际结果和用例计数见联调记录。
- [x] 填写联调证据：三仓实际未提交状态、运行JDK、数据库实例所有权、HTTP交互、订单/支付/退款/资产脱敏断言、截图、未通过项。里程碑B只声明隔离闭环通过，真实生产渠道和库存仍未验收。

### T11 补充：取消跨系统价格限制（2026-12-07）

- [x] 按详细设计 §3.2 保持 V1 线协议及历史幂等不变。先让 `CardshopProtocolTest` 的涨跌价向量和卡管 `SupplyCouponOrderMysqlTest` 的独立扣款场景在旧实现分别失败。
- [x] `CardshopProtocol` 按卡管订单自身金额校验，`CardshopFulfillmentLifecycle` 按原实扣核对支付及退款；成功时向原 B 单写入已核实实扣额，不改采购商资金调用。卡管 `SupplyCouponOrderTransactions` 删除唯一跨系统价差分支，保留内部准入、支付和退款规则。
- [x] 用 `CardshopEndToEndIntegrationTest` 在不同冻结供应报价下验证正反价差的成功结算及待退到全退；保留丢响应、换库存候选和重放回归。运行卡管 JDK8 隔离 MySQL、中台 JDK21 单元/架构和卡管相关 Failsafe，结果记入 `docs/集成测试.md`。
- 本轮只做本地交付；若另行授权上线，顺序为中台读取兼容先行、卡管受理随后，生产全局新单开关不随代码发布开启。

## T12：获得授权后执行stock灰度

**文件：** 两仓部署配置和上述运维文档；实际环境值只用既有配置渠道，不写入源码或计划。该任务没有预先获得执行授权。

- [ ] 提交具体变更清单申请迁移/部署授权：卡管两张表、代码版本、新单开关默认关闭、中台适配器allowlist；分别说明目标环境和回退方法。先验证查单/恢复可用，再开新单。
- [ ] 经业务操作授权创建专属普通机构、充值、授权首批商品，配置中台Supplier/Connector/凭据集/Offer及路由；只读复核机构价、真实卡字段和有效期，不复用其他机构。
- [ ] 经下单授权做一笔最小真实stock订单，再验证可控失败退款，逐笔核对机构余额和支付/退款流水、中台采购商资金及完整卡；证据只留脱敏结果。
- [ ] 演练只停新受理，在途仍可查询/退款，旧凭据保持到在途排空；不回滚删除永久身份和资金表、不改回旧入口处理新单。
- [ ] 只有真实账卡核对通过才记录里程碑C。未获授权则明确“代码/隔离验证完成，真实灰度未执行”，不继续调用共享环境。

## T13：逐个开放其他卡管渠道

**文件：** 待开放渠道现有 `C/api/service/impl/` 实现及其既有测试文件；T5的候选认证注册和T1交付契约；卡管运维文档渠道认证记录。只有用户选定具体渠道后才定位和修改其实际文件，本计划不虚构未指定供应商的文件。

- [ ] 对每个具体渠道记录：实际下单/原单查询方法、稳定请求号、明确零交付失败依据、幂等保证、资产字段、有效期和禁用行为。无法证明的项标为未认证并保持不开放，不用猜测的失败码填表。
- [ ] 独立跑该渠道的成功、确定失败、超时晚成功、重复查询和资产完整性测试；复用T5/T9状态契约，不能仅测试可调用HTTP。
- [ ] 通过后经授权加入该机构的候选集合；相同父商品的最高授权价变化必须同步核对中台供给版本。已有订单保持原价和候选快照。
- [ ] 一次只开放已验收渠道；尚未指定的渠道不阻塞stock里程碑，也不作为已完成的泛化能力交付。

## 4. 完成条件与实施限制

- [x] T0～T11本地实现及隔离验证已完成，API映射修复后的3281项通过、历史失败及前端类型门禁未通过项写入 `docs/集成测试.md`；不是全部门禁全绿，不包含未执行的生产验收。
- [x] 已证明卡管待退款时采购商预占不释放；退款入账、原单/金额/凭证匹配后仅释放一次。
- [x] 已证明未知不重下、不换中台供应商；卡管内部只有确定无交付才换渠；共享stock不重复出卡。
- [x] 新旧接口、华昇、已有资金/资产/Case兼容回归通过；架构和直接受影响检查均有结果，范围及既有失败单列。
- [x] 真实灰度独立记录为T12，其他真实渠道独立记录为T13。当前均未授权、未执行；三仓本地未提交，不自动提交、推送或部署。

不包含库存同步、自动商品上架、自动充值、成功退款/回库、批量购卡、普通卡券自动跨供应商重试、全系统履约重写。实施发现设计外的业务变化时先更新设计并确认，不在本计划内静默扩大。
