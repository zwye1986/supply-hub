# 商城卡券新单 PO 实施计划

> 执行本计划时使用 `executing-plans` 或 `subagent-driven-development`。当前只交付计划，未授权实现、提交、推送、部署或共享环境写入。

**目标：** 启用后的商城卡券新单以供应链中台分配的 `PO_` 加 24 位数字作为分销商订单号，已创建的订单永久保留原号。

**架构：** 中台在 v2 增加独立签名取号操作，与管理端共用号池。商城写事务外领号，在原订单事务中写 `trade_card_purchase.buyer_order_no`；支付、采购、查询和取卡继续消费原快照。无 DDL、历史回填或前端改动。

**技术栈：** Java、Spring MVC / AOP / Gateway、Maven、MySQL、Redis、项目 HMAC v2。

## 1. 固定两仓基线与契约

- [ ] 中台在 `supply-hub` 实施；商城在内部 GitLab 的 `jierongjinfu/aifuli-mall-pro` 实施。商城已核对 `dev-1030` 的 `32f18202724e2013368ed81f5a076f3605b3934b` 与运行包关键方法行为，不能据此认定整个制品出自该提交。执行时先核对目标分支仍有相同入口；不可在 `novo-mall` 或中台仓补商城代码。
- [ ] 实现前更新中台 `docs/superpowers/specs/2026-11-13-order-number-prefix-design.md`、`docs/superpowers/specs/2026-10-12-platform-sku-order-contract-design.md`，以及商城 `docs/superpowers/specs/2026-10-27-card-fulfillment-integration.md`。保留旧设计的兼容原则：中台原样接受外部 `buyerOrderNo`；本次仅增加商城新单的发号来源。
- [ ] 固定契约：`POST /open-api/supply-chain/project/v2/orders/order-numbers`，`STANDARD_ORDER_NUMBER_ALLOCATE_V2`，版本 `2.0.0`，`ScopeType.NONE`，无查询参数，正文为严格空 JSON 对象 `{}`。现有原始字节签名和 nonce 规则照用；成功 `CommonResult<String>` 的 `data` 必须完整匹配 `PO_[0-9]{24}`，响应 `Cache-Control: no-store`。调用一次最多领一个号，无预留表，号码不回收，也不作为后续接单的授权凭证。

## 2. 中台先交付默认关闭的取号能力

API 模块路径：`aifuli-module-supply-chain/aifuli-module-supply-chain-api`。服务端模块路径：`aifuli-module-supply-chain/aifuli-module-supply-chain-server`。下列 Java 路径相对于对应模块的 `src/{main,test}/java/com/aifuli/module/supplychain/`。

- [ ] 在 API 的 `api/auth/ProjectAuthOperationsContractTest.java` 加入新操作唯一契约断言。服务端 `interfaceapi/open/project/ProjectStandardHttpRequestParserTest.java` 覆盖 `{}` 成功，空正文、数组、非空对象、尾随 JSON 拒绝。扩展网关 `aifuli-gateway/src/test/java/com/aifuli/gateway/route/StandardOrderRouteContractTest.java`，让真实配置只匹配新 v2 POST：GET、v1 同名路径、尾斜杠、额外子路径都不匹配。先验证这些用例能发现缺失的契约或路由。
- [ ] 修改 API `api/auth/ProjectAuthOperations.java`、服务端 `interfaceapi/open/project/ProjectPlatformSkuOrderController.java` 和 `ProjectStandardHttpRequestParser.java`。控制器调用 `requireNoQueryString` 和严格解析器，从 `ProjectCallContextAccessor` 读取当前操作的可信上下文。`aifuli-gateway/src/main/resources/application.yaml` 与服务端 `src/main/resources/application.yaml` 只新增上述精确路径；不扩大通配放行。继续由项目 HMAC 过滤器保护。
- [ ] 取号独立授权：项目和应用启用、`STANDARD_PRODUCT` 开通只是前置条件；再以已验签的 `projectId/appId` 匹配中台部署的显式授权名单，空名单拒绝全部。拒绝发生在调用分配器之前，不影响同应用的创建、查询和取卡。按获准应用实测峰值和共享号池容量确认限频预算；同一应用跨实例的配额不能按实例分别计算，也不挪用下单限购规则。
- [ ] 通过取号应用服务调用 `infrastructure/identity/OrderNoAllocationService.java` 的 `prepareBuyerOrderNo()`，不引入订单写事务、接单 Facade 或供应商调用。`OrderNoArchitectureTest` 禁止 `application.facade` 直接依赖该分配器，不在 `ProjectStandardOrderCommandFacade` 注入它。
- [ ] 扩展 `interfaceapi/open/project/StandardProjectHttpClosureIntegrationTest.java` 与既有号池集成测试。用同一应用对照“允许取号”与“只允许原接单”，再覆盖停用、错操作签名、改动正文字节、nonce 重放及超配额；比较请求前后发号成功记录和订单、资金记录。多实例并发混合管理端发号、商城发号和标准受理，验证编号互不冲突。仅匹配格式不算通过。

先跑定向门禁，再跑供应链适用全量门禁。集成测试只使用隔离 MySQL / Redis；Maven 定向命令中允许上游模块没有被选中的类，但须检查目标模块报告确实执行了指定用例。

```bash
mvn -pl aifuli-module-supply-chain/aifuli-module-supply-chain-api,aifuli-gateway -am test \
  -Dtest=ProjectAuthOperationsContractTest,StandardOrderRouteContractTest \
  -Dsurefire.failIfNoSpecifiedTests=false

mvn -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am verify \
  -Psupply-chain-integration \
  -Dtest=ProjectStandardHttpRequestParserTest,ProjectAppAuthFilterTest,OrderNoArchitectureTest,SupplyChainModuleArchitectureTest \
  -Dit.test=StandardProjectHttpClosureIntegrationTest,OrderNoRedisIntegrationTest,OrderNoFaultIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false
```

## 3. 商城只替换创建阶段的发号来源

下列商城 Java 路径相对于 `aifuli-module-mall/aifuli-module-trade-server/src/{main,test}/java/com/aifuli/module/trade/`。

- [ ] 增加 `service/fulfillment/card/CardPlatformOrderNumberContractTest.java`，用本地 HTTP stub 记录实际路径、请求次数和签名正文。断言成功值原样返回；HTTP 超时、业务拒绝、非字符串、Unicode 数字或附加字符全部失败；每次创建最多发一次取号请求。实现 `service/fulfillment/card/CardPlatformClient.java` 和 `CardProtocol.java` 的独立取号方法，使用现有签名与响应处理；给用户等待的创建链路单独量定超时，不照搬后台任务的等待预算。
- [ ] 增加 `service/order/CardOrderNumberCreationTest.java`，从 Spring 代理外调用实际创建入口，覆盖普通支付和平台积分两种身份。在取号调用边界断言没有活动的商城写事务；末段模拟写失败，在新事务读取不到商城订单及快照。用受控支付桩断言取号失败时没有发起支付单请求；不将此断言扩大为“商城数据库回滚能撤销外部支付副作用”。
- [ ] 修改 `service/order/TradeOrderUpdateServiceImpl.java`，保留现有两个 `createOrder` 入口。复用服务端的卡券品类、单件、SKU 来源及供应商配置校验，取号后以 `getSelf()` 进入公开写事务方法，保留一次 `@TradeOrderLog(MEMBER_CREATE)`。通过 `service/order/handler/CardOrderHandler.java` 和 `service/fulfillment/card/CardFulfillmentStore.java` 将号码及归属一同写快照；使用取号时的供应商、SKU 来源、`baseUrl/appId`，与写入时现有身份检查的结果不一致则在创建支付单前拒绝。不能用请求标记或线程变量传号，也不持久化取号凭证。支付激活、租约、定时器、查无后重发逻辑不改。
- [ ] 商城开关按部署实例和已解析的中台目标应用生效。每次创建在取号前确定一次模式：未灰度继续现行发号，启用后只发 `PO_`，暂停则拒绝新建。暂停不禁用项目凭证，也不影响旧单支付或履约。若两套商城复用同一中台应用，中台看到的是同一个验签身份，不能用中台授权名单代替商城侧开关。
- [ ] 增加 `service/fulfillment/card/CardOrderNumberRecoveryTest.java`：分别用上线前已落库的 `MALL_CARD_` 未支付单和上线后的 `PO_` 单，验证支付、首次提交、查询、取卡均读取各自原号。故障测试拆成两支：提交已受理但响应丢失时，按原号查到回执且不重发；确实未受理时，前两次查无不重发，第三次查无且满足既有条件才同参重发。核对支付通知和定时扫描并发时没有重复采购。结算、普通商品与灰度外项目均不发取号请求。

```bash
mvn -pl aifuli-module-mall/aifuli-module-trade-server -am test \
  -Dtest=CardPlatformOrderNumberContractTest,CardOrderNumberCreationTest,CardOrderNumberRecoveryTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

## 4. 验收和开关顺序

- [ ] 在隔离环境用实际商城、网关、中台和隔离的 MySQL / Redis 跑通；用受控供应商或支付桩做故障验证。验收证据串起商城订单 ID、保存的 `buyerOrderNo`、中台订单号和首次提交/查询的编号，不凭管理端展示判断成功。验证两种编号都能续跑，并记录实际结果到两仓 `docs/集成测试.md`。
- [ ] 中台所有实例和网关先兼容，商城所有处理新建的实例升级后，才按部署与项目开灰度；混部时不提前启用。先确认允许取号的目标，再暂停该范围的新建卡券单，等已经进入旧发号流程的请求结束后切到 PO 模式，避免切换完成后仍写入旧号。上线观察取号成功率和耗时、创建失败率，以及已落库号码与提交号码是否一致；首批发现身份漂移、重复采购或旧单改号就暂停新建范围，继续处理已落库订单。未经明确同意不退回旧格式为新单发号。
- [ ] 保留 pro143 测试商城到 pro106 生产中台的既有路由与应用配置。隔离验收不走这条链路；对 pro106 领号会消耗生产号位，付费提交可能产生真实采购。生产验证、灰度配置变更与部署分别取得相应授权，再按获准范围执行。
