# BC-01：真实分销定价驱动自动目录发布实施计划

> **For agentic workers:** 使用 `executing-plans` 在当前会话按业务检查点执行，不委派代理。步骤用复选框跟踪；不自动暂存、提交、推送、部署或访问真实业务库／供应商。

**Goal:** 页面真实选品／定价后自动生成有真实价格来源及供给资格的 AUTO 商业目录，管理端可查看发布结果和重新评估。

**Architecture:** 真实定价／状态事务记录封闭 BCS 刷新意图，实际最外层事务最后一次 flush；真实目录 Handler 在源栅栏、Inbox 和目录写入的同一事务内完成。独立新只读供给视图保留原路由排序，读侧期限防陈旧，前端仅显示真实结果。

**Tech Stack:** Java21、Spring6.2、MyBatis Plus／XML、Liquibase、JUnit5／AssertJ／Mockito、Testcontainers MySQL8.4、Maven Surefire／Failsafe；Vue3／TypeScript、Node test、pnpm。

---

## 1. 确认范围与执行状态

规格：`docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md`。用户已明确「开始实施」，2026-10-09 在当前会话启动执行；不委派、不自动提交，不扩大为真实联调／部署授权。Task 0 已建立当前字节基线和仓外副本；Task 1生产者门禁已验证，Task 2已验证路由异常边界及reader负向／引用／配置／冻结身份／最小有效期子步，当前正向reader可给出本地资格结果。AUTO生命周期／商业发布及Task 3–6尚未完成，具体验证回执见 §11.6；Task 2整体不勾选。不以计划中的代码片段或历史 NF-02 结果声称通过。新连接清理证明／deadlock 自动重跑／预算包装／全量广播／Timer 巡检／HTTP 首冻与最终准入／华昇生产注册及资产资金均不实施。

本计划中的 Java 片段是具体接口／断言／关键实现约束；生产代码按这些约束和已有 Mapper／事务工具补入实际类，不建立测试专用生产旁路。行为 RED 必须运行修正前真实字节；新类初次编译不存在不是行为 RED，先建立最小失败关闭骨架再运行行为断言。不适用 RED 的新增保护用例直接标 GREEN，不伪造。

路径简写：

- `S` = `aifuli-module-supply-chain/aifuli-module-supply-chain-server`。
- `J` = `S/src/main/java/com/aifuli/module/supplychain`。
- `T` = `S/src/test/java/com/aifuli/module/supplychain`。
- `F` = `/Users/mac/codespace/supplychainhubweb`，实际前端另一个 Git 仓库。

下面 `J/...`、`T/...`、`F/...` 均按该定义展开为唯一文件路径，不适用 NF-02 的三文件白名单。不能自动把相邻文件纳入；新增路径先记录具体必要性和增量。

## 2. 文件职责清单

**有限可靠消费／生产入口：**

- 新增 `J/infrastructure/outbox/CatalogRefreshMessage.java`：封闭载荷、sourceType／cause、聚合信封匹配和规范业务投影；无 catalog DAL 依赖。
- 修改 `J/infrastructure/outbox/OutboxEventRepository.java`：仅已注册 BCS 组合接私有可信底座，按真实协议比较；旧 LEGACY 保留。
- 修改 `J/infrastructure/ledger/LocalLedgerIntentCollector.java`：本片 BCS 槽及条件收尾；原守卫／排序保留。
- 新增 `J/infrastructure/outbox/TransactionalOutboxDispatchHandler.java`、`J/infrastructure/outbox/TransactionalOutboxDeliveryService.java`、`J/infrastructure/outbox/TransactionalOutboxExecutor.java`：分别是模式契约、无事务编排和真实写事务。
- 修改 `J/infrastructure/outbox/OutboxDeliveryEngine.java`：新增 LOCAL 模式分派；旧 NF-02 行为保留。
- 修改 `J/infrastructure/inbox/InboxService.java`、`J/infrastructure/inbox/InboxEventMapper.java`；新增 `S/src/main/resources/mapper/infrastructure/InboxEventMapper.xml`：真实 version／摘要／状态与 MySQL 排他建槽。先核实际 namespace／XML 加载路径，不新增注解 SQL。

**真实目录业务：**

- 新增 `J/tradecore/catalog/application/BuyerSelectionCatalogRefreshRequestService.java`：只记录当前事务请求、不锁已有 LST。
- 新增 `J/tradecore/catalog/application/BuyerSelectionCatalogLifecycle.java`：LST 锁内核价、发布与投影／游标，MANDATORY 加入消费事务，不另提交。
- 新增 `J/tradecore/catalog/application/BuyerSelectionCatalogRefreshDispatchHandler.java`：真实注册 target，载荷验证后委派生命周期，不自行完成源。
- 新增 `J/tradecore/catalog/application/BuyerAcceptanceCatalogManagementService.java`、`J/tradecore/catalog/application/BuyerAcceptanceCatalogManagementWorker.java`：归属校验、同事务身份＋请求和整项竞争协议，不改变原 ensureIdentity 内部契约。
- 新增 `J/tradecore/catalog/application/BuyerCatalogPublicationProperties.java`：正数系统操作人和30秒最大评估间隔配置，不填默认用户。
- 新增 `J/routing/application/CurrentSupplyEligibilityReader.java`、`J/routing/application/SupplyQualificationUnavailableException.java`：新只读视图、封闭业务缺条件与技术损坏区分。
- 修改 `J/routing/application/SupplierRoutingApplicationService.java`：只对缺有效配置增加明确业务异常，不改排序／UNKNOWN eligible 或旧正常快照。
- 修改 `J/tradecore/catalog/dal/mysql/BuyerListingVersionMapper.java`：按真实来源／摘要查询既有商业版本。

**生产者最外层收尾：**

- 修改 `J/tradecore/catalog/pricing/GenericBatchPricingService.java`。
- 修改 `J/tradecore/catalog/application/BuyerProductSelectionBatchTransactionalWorker.java`、`J/tradecore/catalog/application/BuyerProductCommandService.java`、`J/tradecore/catalog/application/ProductCatalogCommandService.java`。
- 修改 `J/tradecore/supply/application/SupplierOfferPublicationService.java`、`J/tradecore/supply/application/SupplierCooperativeProductService.java`、`J/tradecore/supply/application/SupplierProfileCommandService.java`。

只在规格 §3.3 列明的实际方法末尾接条件收尾，不新增全部供应事件体系、不在循环中 flush。

**管理端／读模型／前端：**

- 修改 `J/interfaceapi/admin/BuyerAdminController.java`、`J/tradecore/catalog/application/BuyerProductQueryService.java`。
- 修改 `J/tradecore/catalog/application/BuyerCatalogQueryService.java`、`J/tradecore/catalog/readmodel/BuyerCatalogReadRow.java`、`J/tradecore/catalog/dal/read/BuyerCatalogReadMapper.java`；新增 `S/src/main/resources/mapper/catalog/BuyerCatalogReadMapper.xml`：旧复杂读 SQL 等价迁移后只对 AUTO 增期限／来源过滤。
- 修改 `F/src/api/supplier/distribution/types.ts`、`F/src/api/supplier/distribution/index.ts`、`F/src/views/supplier/distribution/distributor/detail/ProductList.vue`。
- 新增 `F/src/views/supplier/distribution/distributor/detail/utils/catalog.ts`、`F/tests/buyer-catalog.test.mjs`：可测试的真实状态／请求结果提示逻辑。

不改已有 migration／DataSource／manager／安全／RPC 注册／前端 mock 全局开关。原 MANUAL publisher 不接新 AUTO 生命周期，人工 AUTO 恢复仍失败关闭。

## 3. Task 0：固定基线、独占证据和验证命令

**Files:** 仓外证据，不改业务代码。

- [x] 记录后端／前端 HEAD、工作区／暂存区、所有受保护文件 SHA256。NF-02 三文件使用当前字节而不是 HEAD；保留原研究目录。
- [x] 独占创建仓外证据根；实际使用 `bc-01-20261009`，保留首次不完整根，不覆盖。
- [x] 用 git archive HEAD 建后端副本，叠加全部已批准当前候选与 NF-02 三文件；不复制 `.git`、target、未知未跟踪文件。前端单独只复制已跟踪源码与候选，使用已有依赖缓存，不复制含真实凭据的本地 env。执行工具 workdir 指向副本。
- [x] 环境检查 JDK21、Maven、Docker、Node、pnpm；失败记环境阻断，不算行为 RED。所有命令保存原退出码、独占轮次日志和 XML，报表按 class/method 去重。

命令从后端隔离根执行，JAVA_HOME 为 `/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home`：

```sh
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Dtest=CatalogRefreshMessageTest -Dsurefire.failIfNoSpecifiedTests=false test
```

单方法 RED／GREEN 把 `-Dtest` 换成下文真实类名 `#方法名`。新集成测试用下面命令，不能被 Surefire 的 IntegrationTest excludes 静默跳过：

```sh
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Psupply-chain-integration -Dit.test=BuyerAutomaticCatalogPublicationIntegrationTest -Dfailsafe.failIfNoSpecifiedTests=false verify
```

上游依赖模块不运行无关测试；定向 `-Dtest` 无匹配可跳过，但供应链最终门禁不能跳过。离线依赖缺失记录后再决定联网取构建依赖，不改 POM 假通过。

## 4. Task 1：以真实目录载荷接生产请求，并证明价格整批原子性

**Files:** CatalogRefreshMessage／Repository／collector、request service、规格 §3.3 的生产者；测试新增 `T/infrastructure/outbox/CatalogRefreshMessageTest.java`、`T/tradecore/catalog/BuyerCatalogRefreshProducerIntegrationTest.java`，修改 `T/tradecore/catalog/pricing/GenericBatchPricingServiceTest.java`。

- [x] 先冻结载荷数据结构；集中 constants／enum，不把 target、eventType 或状态散落字面量。

```java
public record CatalogRefreshMessage(String buyerProductCode, SourceType sourceType,
        String sourceIdentity, long sourceVersion, Cause cause, Long operatorId) {
    public enum SourceType { BUYER_PRICING, BUYER_PRODUCT, REFRESH_REQUEST }
    public enum Cause { PRICING_CHANGED, SELECTION_CHANGED, MANAGEMENT_RECALCULATE }
    public static final String TARGET = "buyer-selection-catalog-refresh";
    public static final String EVENT_TYPE = "BUYER_SELECTION_CATALOG_REFRESH_REQUESTED";
    public static final String PROTOCOL = "BCS_JSON_V1";
}
```

- [x] 在解析器行为单测写未知字段、重复字段、字符串数字、null、版本负数、source/cause/聚合信封矛盾、超过预算断言；最小失败关闭骨架应在合法组合断言 RED，坏载荷零 DAL 拒绝。对象字段换序比较应相同；operator/source/version/编码不同应冲突。

```java
@Test
void legalPricingMessageHasStableProjectionAndRejectsUnknownField() {
    String json = "{\"buyerProductCode\":\"BPD_TEST\",\"sourceType\":\"BUYER_PRICING\","
            + "\"sourceIdentity\":\"12\",\"sourceVersion\":2,\"cause\":\"PRICING_CHANGED\",\"operatorId\":1}";
    assertThat(CatalogRefreshMessage.parse(json).buyerProductCode()).isEqualTo("BPD_TEST");
    assertThatThrownBy(() -> CatalogRefreshMessage.parse(json.replace("\"operatorId\":1", "\"operatorId\":1,\"price\":100")))
            .isInstanceOf(IllegalArgumentException.class);
}
```

`parse(String)` 是本任务新增静态严格解析入口；与真实 Repository／consumer 共用，不单测另一 parser。

- [x] 通过真实管理 Controller／服务建立 READY 分销价格，断言同事务提交的 BCS 源与账本；原未接线实现应 RED 在“没有真实请求”，不是价格 fixture 失败。复用 `BuyerAcceptanceCatalogBridgeIntegrationTest` 和 `ProductCenterTestConfiguration` 的真实建档／价格入口，不 INSERT 商业目录／AVAILABLE。
- [x] 接 `publishBuyer` 的只记录意图及 worker 的 BPD 状态意图；Repository 只开放注册组合，collector flush 用现有数据库排序和可信底座。新增“已注册真实组合可执行”的正例，既有 LEGACY／未注册 BCS 零 DAL 失败负例继续成立，不删除或放宽它们。
- [x] 最外层方法末尾使用下述条件协议：方法内真实 TransactionAspectSupport status 是 new transaction 且当前 holder/Scope 匹配时才 flush；join 方法返回不 flush。collector 新方法 `flushIfPresentAtTransactionEnd()` 无上下文无操作，有上下文 COLLECTING 才执行，已 FLUSHED 不再调用第二次；不能因此放行追加意图或后写。

```java
if (TransactionAspectSupport.currentTransactionStatus().isNewTransaction()) {
    ledgerIntentCollector.flushIfPresentAtTransactionEnd();
}
```

- [x] GREEN 与真实代理测试：选品初始化＋行内改价两版请求读当前；两行批次后半失败全部价格／身份／源／账本回滚；平台批量重建含全部项目写后才 flush；上游同步依赖监听 join 不提前 flush；createDrafts 自调用不重复 flush；未知外层漏收尾被提交守卫拒绝。
- [x] 回归 `LocalLedgerIntentFlushIntegrationTest`、`LocalLedgerIntentCollationOrderingIntegrationTest`、`LocalLedgerIntentPostFlushGuardIntegrationTest`、`TrustedOutboxAppendCoreIntegrationTest`、`LedgerComparisonEntryContractTest`、相关两类架构；flush 后写／锁读仍真实拒绝，legacy duplicate 底座不重复锁源。记录检查点，不提交。

Task 1生产者门禁已验证，依据§11.2第31／32轮及仓外`task1-gate.json`；只完成真实请求与提交原子性，不表示目录已商业发布。

## 5. Task 2：真实供给读取与商业发布规则

**Files:** reader／typed exception／routing application、lifecycle／properties／version mapper；新增 `T/routing/application/CurrentSupplyEligibilityReaderTest.java`、`T/tradecore/catalog/BuyerAutomaticCatalogPublicationIntegrationTest.java`。

- [x] Task 2首个有界子步先将零有效策略／版本／匹配规则／AUTO＋ALL候选封闭为业务缺条件；新增`T/routing/application/SupplyQualificationUnavailableTest.java`调用真实route（仅Mapper受控mock）断言类型／原因并保留重复配置与损坏引用技术失败。不改domain排序、不改旧HTTP映射。完成RED→GREEN后仍不能勾选reader／AUTO发布；该子步只是避免后续reader用泛catch掩盖损坏。
- [x] 同一子步补真实Spring路由事务代理：使用DataSourceTransactionManager和受控JDBC连接，外层只读评估捕获业务缺条件后须commit不rollback；捕获技术重复配置仍UnexpectedRollback及真实rollback。先RED后仅对封闭typed异常声明noRollbackFor，不豁免父类／collector守卫，后续reader真实MySQL新视图验证另行实施。

上述两个子步依据§11.3第44轮完整回执及`routing-boundary-gate.json`勾选，状态`BC01_TASK2_ROUTING_BOUNDARY_SUBSTEP_VERIFIED`；Task 2整体仍未完成。

- [ ] 新增 reader 真实代理方法 `evaluate(Long buyerId, Long platformSkuId)`，返回不可变 `Evaluation`：availability、reasonCode、basisDigest、basisJson、evaluatedAt、validUntil，候选依据只含真实来源引用；不对外暴露 DAL。内部逐真实项目 route，不能从 candidate 池自选。
  - [x] 负向准入／新只读视图子步：真实主体、当前价格归属、ACTIVE项目和typed路由缺条件；正向供货校验未完成时显式失败关闭，不据此勾选全reader。见设计§5.1与本计划§11.4第53轮完整回执。
  - [x] 正向引用完整性子步：按设计§5.2补当前报价池／版本／连接器／库存归属和重复有效供给守卫，保留原route排序与失败关闭TODO；第54／56／57轮有效行为RED，第58轮完整回归与保护核验通过，见本任务检查点。仅修改reader及现有两类reader测试，不提前实施AUTO生命周期。
  - [x] 配置／能力与metadata／supports子步：按设计§5.3先核严格JSON、封闭画像及能力行完整性，再核真实代码Schema／主能力及查询回调能力、只调用supports；reader和现有两类测试显式增加依赖。第59轮9项有效断言RED，第63轮最终回归及保护核验通过，见§11.5。未核冻结凭据／最小期限前，完整供给继续TODO，负向未就绪不冒称AVAILABLE；不改生产适配器注册。
   - [x] 冻结凭据／执行身份子步：按设计§5.4增加三个凭据Mapper显式普通读，严格冻结项身份结构与归属、停用未就绪、合法漂移STALE；复用Offer身份diff。第64轮8项有效行为RED，第65轮定向GREEN；在该步结束时仍保留正向TODO，随后由最小边界子步移除。原两类测试及第72轮真实MySQL／保护门禁依据见§11.6；单槽无冻结版本列，不宣称检测单槽密钥版本漂移。
   - [x] 最小有效期／正向reader收口：按设计§5.5增加策略及版本Mapper显式普通读，保留原首选与事实原因／项目汇总，收敛未来策略／报价边界、自然日和30秒；第66轮8项有效行为RED后移除TODO，不接AUTO生命周期。第72轮完整回归与受测字节／保护核验通过，过程偏差及GREEN-only场景见§11.6；全reader接入生命周期的父项与Task 2整体仍不勾选。
- [ ] 单测／集成先写 DRAFT 没真实版本、真实 READY＋CONFIRMED 应生成来源版本的断言；原目录未实现发布应行为 RED。供给 fixture 在 src/test 显式注册受控 metadata／supports，并经真实发布服务配置 connector／offer／routing，不能只 stub reader 返回 AVAILABLE。

```java
// 使用当前锁已核实的 AUTO 行和真实 BuyerSkuPricingVersionDO，不接受外部价格。
BuyerListingVersionDO snapshot = BuyerListingVersionDO.builder()
        .listingId(listing.getId()).versionNo(nextVersionNo)
        .sourceBuyerPricingVersionId(source.getId()).commercialSnapshotDigest(digest)
        .buyerSettlementUnitPrice(source.getDistributionPriceCents()).currency(source.getCurrency())
        .displayName(sku.getSkuName()).minQuantity(1L).maxQuantity(1L)
        .validFrom(frozenValidFrom).validTo(null).publishedBy(operatorId)
        .publishedAt(now).createdAt(now).build();
```

- [ ] 实现 `BuyerSelectionCatalogLifecycle.refresh(String buyerProductCode, Long operatorId)`，MANDATORY；在进入领域锁链前只普通读不可变身份定位 LST ID，再按 LST→BPD→pricing→availability 当前锁顺序核归属，不把该普通读当当前供给视图。不得先锁 BPD 再锁已有 LST。新 reader 为只读 REQUIRES_NEW，真实快照／来源一致后再发布；版本／指针／投影／游标 CAS 任一零行抛异常，整事务回滚。
- [ ] 增加缺价／非 READY／损坏来源、无策略、无 offer、停用 supplier、current connector 不匹配、缺 capability／metadata／executor、身份／冻结执行配置 STALE 的断言；技术损坏抛异常，不错误标 UNPRICED。缺正数系统操作人配置时阻止需系统身份的发布。
- [ ] 验原排序：首选 OPTIONAL UNKNOWN 即 UNKNOWN；较低 CONFIRMED 不抢选；REQUIRED 缺事实 UNKNOWN 不发版；默认 FIXED 不造实时事实；一个项目 CONFIRMED 不能表示另一个 UNKNOWN 项目可下单。
- [ ] 同来源／内容重复评估不发版／游标；新来源才发版；迟到价格事件使用当前来源；SUSPENDED 不恢复／不发新版，RETIRED 终态，MANUAL 价格／生命周期／共享投影逐字不变。
- [ ] 自动生命周期仅写本地真实变更游标，不调用原 MANUAL publish，不发新的 fanout 事件。DRAFT NULL 投影变化不制造旧增量接口无法表示的 item。
- [ ] 真实 MySQL 测试新 reader 不加入外层旧 RR、没有 FOR UPDATE／等待外层未提交 BPD；供给先停用再建立新视图必须拒绝。回归真实 routing 测试，原正常路由排序不改。记录检查点，不提交。

## 6. Task 3：把真实发布、Inbox 和源事件放进一个事务

**Files:** 事务型 mode／delivery／executor、Inbox／Mapper XML、引擎和真实 Handler；新增 `T/infrastructure/outbox/BuyerCatalogTransactionalDeliveryIntegrationTest.java`、`T/infrastructure/inbox/InboxServiceTest.java`；修改 NF-02 `T/infrastructure/outbox/OutboxDeliveryEngineTest.java`。

- [ ] 标记接口定义新受控方法 `handle(OutboxEventDO persistentSource)`；旧 `dispatch` 默认抛 UnsupportedOperationException。源 DO 只从 executor 持锁数据库读取交给 handle，不采信外部 claim 作为持久真相。

```java
public interface TransactionalOutboxDispatchHandler extends OutboxDispatchHandler {
    void handle(OutboxEventDO persistentSource);
    @Override
    default void dispatch(OutboxEventDO event) {
        throw new UnsupportedOperationException("事务型目录Handler必须经源栅栏执行");
    }
}
```

- [ ] 写引擎定向 RED：旧引擎对新 mode 会裸 dispatch／安排续租／独立 publish；GREEN 时 markDelivering true 后只委派真实 delivery，不走旧 handler catch/fail。旧 LOCAL／未知 target／stop 登记／publish 不确定等 NF-02 用例保持。
- [ ] delivery 入口 NEVER，executor 独立 bean REQUIRED，核正确供应链资源／Scope／非只读／非 rollbackOnly。引擎不加外围事务，不替换 manager／holder。
- [ ] 真实 executor 用当前源 status/owner/token/version/lease，严格验证 envelope／Schema，再 Inbox；业务成功后 Inbox CAS→源 CAS，零行则抛回滚。提交前守卫用保存的合法期限和新库时钟，源已 PUBLISHED 清租约时不能错误重读空 lease 判断失格。
- [ ] Inbox XML 用 `INSERT ... ON DUPLICATE KEY UPDATE id=id` 排他建槽后当前锁读，避免捕获任意 DuplicateKeyException 后继续猜状态。新 MANDATORY 入口返回真实 version；旧 tryStart 也校验 digest／MANUAL，不改历史 byte[] 摘要。
- [ ] 分阶段故障：商业版本写后、Inbox 成功后、源完成后、beforeCommit、commit 前异常／commit 已实际成功后响应丢失。每次从新事务查商业版本/current/投影/游标、Inbox、源最终事实，全有或全无；所有新分支异常零自动 fail。
- [ ] 两实例同事件／异事件同 LST、源锁内 claimBatch SKIP LOCKED、入口失格／业务后期限过期、跨上下文重启和到期重新领取验证。坏载荷／MANUAL Inbox 不伪成功；预算耗尽可真实死信。旧 byte[] digest 冲突包括 SUCCESS 必须 RED→GREEN。
- [ ] 显式断言自动消费不生成子事件／Timer／fanout，collector flush 后守卫零豁免；真实生产注册器唯一 target，无测试反射调用 trusted core。记录检查点，不提交。

## 7. Task 4：真实管理重新评估与防陈旧读模型

**Files:** management service／worker、BuyerAdminController／BuyerProductQueryService、read model／XML；新增 `T/interfaceapi/admin/BuyerAutomaticCatalogRestContractTest.java`；修改 `T/tradecore/catalog/application/BuyerCatalogQueryServiceTest.java`，扩 Task2 真实 MySQL测试。

- [ ] 契约 RED：真实 `POST /buyers/{buyerCode}/products/{buyerProductCode}/acceptance-catalog/recalculate` 尚不存在，权限方法／响应字段缺失；区分 404 行为与启动配置失败。配置 MockMvc 与真实安全门禁，不以 new Controller 代替授权验证。
- [ ] 新管理编排 NEVER→worker REQUIRED，在 worker 中当前锁 BPD 校验路径 buyer、普通读已有目录 ownership，MANUAL／RETIRED 直接闭合；缺身份调用原 writer 后同事务记录新请求，再一次 flush，返回真实 requestNo。身份冲突穿出真实回滚→原 probe→最多三次整项尝试，不能复用已回滚编号。
- [ ] 列表字段使用实际持久化 state／source，无商业 current 合法空；availableStatus 不能直接取过期投影。DTO 注释沿用 060 COMMENT，nextEvaluateAt 注释明确不是 Timer 调度。
- [ ] 读模型原复杂注解迁 XML，先跑原查询保护 GREEN，再写 expired AUTO／source mismatch 在 availableOnly 中被过滤的行为 RED→GREEN；count 与 page 一致，manual 原语义不变。一次请求使用同库时钟参数，避免 count/page 使用两个不同时点。
- [ ] 验跨 buyer、无权限、伪 price/availability body、DRAFT NULL、MANUAL skip、RETIRED terminal、请求已受理但未发布、重复重算不重发商业版本、修复后新请求恢复；增量游标只在实际商业／安全变化时推进。
- [ ] 跑 `SupplyChainModuleArchitectureTest`、`OutboxAppendIsolationArchitectureTest`、`LocalLedgerIntentCollectorArchitectureTest`；不修改边界规则来掩盖 DAL／跨库依赖。记录检查点，不提交。

## 8. Task 5：页面显示实际发布结果，不把受理提示当发布成功

**Files:** F 的五条候选及新增 Node test。

- [ ] 先在 `F/tests/buyer-catalog.test.mjs` 写可运行的状态提示断言，最小 helper 缺实现应行为 RED，不新增 Vitest／通用 UI 测试框架。

```javascript
import assert from 'node:assert/strict'
import test from 'node:test'
import { catalogActionMessage } from '../src/views/supplier/distribution/distributor/detail/utils/catalog.ts'

test('requested refresh is never labelled published', () => {
  assert.equal(catalogActionMessage('REQUESTED'), '重新评估请求已受理，请刷新查看结果')
  assert.equal(catalogActionMessage('SKIPPED_MANUAL'), '手工目录仍按原方式管理')
  assert.equal(catalogActionMessage('TERMINAL'), '目录已退役，不能恢复')
})
```

- [ ] 按实际测试 Node 版本直接加载 TypeScript helper；helper 三分支对应上述确定文字，未知 code 抛异常，不默认发布成功。
- [ ] API types 加只读字段和重算封闭响应；真实 API 无 mock 分支、无 price/availability body：

```typescript
recalculateAcceptanceCatalog: async (buyerCode: string, buyerProductCode: string) =>
  request.post<CatalogRecalculateResponse>({
    url: `/supply-chain/buyers/${buyerCode}/products/${buyerProductCode}/acceptance-catalog/recalculate`
  })
```

`CatalogRecalculateResponse` 在 `types.ts` 定义 status 为 REQUESTED／SKIPPED_MANUAL／TERMINAL，requestNo 可空及真实列表目录状态字段；不伪造返回形态。

- [ ] ProductList 增目录状态／原因和“重新评估”按钮，沿现有更新权限表达式；请求期间禁该行重复点击，异常交已有统一提示，finally 释放 loading。响应后重新拉真实列表；手动刷新可看消费完成，不新增全局轮询／默认恢复按钮。
- [ ] GREEN，前端独占副本工作目录执行：

```sh
node --test tests/buyer-catalog.test.mjs
pnpm ts:check
pnpm exec prettier --check src/api/supplier/distribution/types.ts src/api/supplier/distribution/index.ts src/views/supplier/distribution/distributor/detail/ProductList.vue src/views/supplier/distribution/distributor/detail/utils/catalog.ts
pnpm exec eslint src/api/supplier/distribution/types.ts src/api/supplier/distribution/index.ts src/views/supplier/distribution/distributor/detail/ProductList.vue src/views/supplier/distribution/distributor/detail/utils/catalog.ts
```

已有全仓类型错误单列原基线对照，不为补绿改无关页面。Node helper 测试不冒称实际浏览器联调已通过。记录检查点，不提交。

## 9. Task 6：业务路径终验、回归与回执

**Files:** 上述测试、本文／规格／`docs/集成测试.md` §7.91。

- [ ] 本地隔离配置：真实管理建商品、供给、买家、项目／路由 → 选品／定价 → 真实引擎模式消费 → 列表／目录增量可读；价格与商业来源逐字段核对。HUA_SHENG 缺生产注册是明确负例，测试支持的受控 adapter 只证明共用发布链，不称华昇首单。
- [ ] 先供给后价格可自动发布；先价格后供给必须重新评估的边界按页面验收；供给到期页面 UNKNOWN，不称已自动补偿。失败、未知、人工暂停／退役、不接管 MANUAL 均验证。
- [ ] 在独占副本跑供应链 API 与 server 全部普通测试及架构：

```sh
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am test
```

先仅在仓外副本对非供应链各 POM 增加局部插件跳过配置。供应链 API 原 Surefire 全测（包括其 ContractTest）与 server 原默认 excludes 保持，不用全局 skipTests，不改工作区 POM：

```python
from pathlib import Path
import xml.etree.ElementTree as ET

ns = 'http://maven.apache.org/POM/4.0.0'
ET.register_namespace('', ns)
q = lambda name: f'{{{ns}}}{name}'
def child(parent, name):
    found = parent.find(q(name))
    return found if found is not None else ET.SubElement(parent, q(name))

for path in Path('.').rglob('pom.xml'):
    if path == Path('pom.xml') or 'aifuli-module-supply-chain' in path.parts:
        continue
    tree = ET.parse(path)
    plugins = child(child(tree.getroot(), 'build'), 'plugins')
    for artifact, setting in [('maven-surefire-plugin', 'skipTests'),
                              ('maven-failsafe-plugin', 'skipITs')]:
        plugin = next((p for p in plugins.findall(q('plugin'))
                       if p.findtext(q('artifactId')) == artifact), None)
        if plugin is None:
            plugin = ET.SubElement(plugins, q('plugin'))
            child(plugin, 'groupId').text = 'org.apache.maven.plugins'
            child(plugin, 'artifactId').text = artifact
        child(child(plugin, 'configuration'), setting).text = 'true'
    tree.write(path, encoding='utf-8', xml_declaration=True)
```

上述脚本只在无 `.git` 的隔离构建副本执行并归档其文件清单；不得在当前工作区执行。实际日志须核其它模块无测试执行、供应链 API／server XML 存在且非零；副本配置是测试隔离工具，不纳入交付源码。

- [ ] 全部契约与指定真实集成用以下独占命令；将每次 XML 按运行轮次归档，确认 ArchitectureTest 实际执行：

```sh
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Psupply-chain-integration -Dit.test='*ContractTest,BuyerCatalogRefreshProducerIntegrationTest,BuyerAutomaticCatalogPublicationIntegrationTest,BuyerCatalogTransactionalDeliveryIntegrationTest,BuyerAcceptanceCatalogBridgeIntegrationTest,BuyerAdminIntegrationTest,StandardProjectHttpClosureIntegrationTest,TimerOutboxInboxIntegrationTest,TrustedOutboxAppendCoreIntegrationTest,OutboxAppendIsolationIntegrationTest,LocalLedgerIntentFlushIntegrationTest,LocalLedgerIntentCollationOrderingIntegrationTest,LocalLedgerIntentPostFlushGuardIntegrationTest,AppendScheduleIdentityLedgerIntegrationTest,IdentityLedgerLockPrimitiveIntegrationTest' -Dfailsafe.failIfNoSpecifiedTests=false verify
```

- [ ] 自查规格覆盖、所有权／金额／锁序、入口日志脱敏、故障不吞、未知不 fail、前端真实请求，列未验证边界；不称独立双审。
- [ ] 核候选最终 SHA256、工作区范围、保护路径／HEAD／index 不变；若发现 baseline 问题如实记录，不复用历史 passed。
- [ ] §7.91 回执写精确命令、退出码、XML suite/test/failure/error/skip、RED 原因、最终源码哈希及受控 fixture 限制。只在真实通过后勾选本文任务；整体 B0／HTTP 首单／华昇交付／生产就绪仍不得声称完成。

## Task 2 历史检查点：reader正向引用完整性子步（已验证）

用户「根据规划继续推进」后从`6266dd9`恢复BC-01，不扩大真实联调／提交授权。设计§5.2先记录有界引用链核验；仅生产reader及现有两类reader测试变化。真实route保持原排序／eligible，reader补普通读校验当前报价／版本归属、连接器及当前指针归属、库存来源归属、已发布商业结构与重复有效供货。尚未核配置JSON、metadata、supports、凭据冻结身份或最小正向期限，完整供给仍显式失败关闭；不返回AVAILABLE、不接AUTO生命周期。

第54轮`54-task2-reader-supply-integrity-red`：25项／13 failures／0 errors，均实际进入reader正向TODO。其中无current版本那项mock违背真实Mapper的isNotNull条件及合法身份供货价形态，剔除其目标RED资格；其余12项引用／商业结构断言为有效RED。核既有`2026-09-22-effective-supply-price-identity-fallback-design.md`后先修正文档，再将无current场景改为真实Mapper排除的合法未配置负例，不改生产身份供货价语义。第55轮`55-task2-reader-supply-integrity-green`：新reader25＋原typed16＋模块架构28，共69项全0。

第56轮`56-task2-reader-current-connector-red`：28项／2 failures／0 errors，新增非空current连接器版本缺行／异归属断言取得RED；因Surefire失败未执行Failsafe，不据此声称真实MySQL覆盖。第57轮`57-task2-reader-current-connector-mysql-red`以原typed16项作为Surefire选择器，实际执行reader4项MySQL；合计20项／1 failure／0 errors，唯一失败为真实连接器current悬空被route过滤后进入TODO，目标RED成立。随后只补current指针存在性／归属守卫；正常换版与到期仍非技术损坏。真实集成使用既有真实商品／供货发布fixture，SQL只注入悬空逻辑引用并finally恢复，不SQL补商业价／目录／AVAILABLE，不调用供应商。

第58轮`58-task2-reader-supply-integrity-checkpoint`完整exit0：API Surefire11 suites／168项、server Surefire204 suites／1931项、Failsafe9 suites／115项，共224 suites／2214项，failures／errors／skipped全0。reader28项普通＋4项真实MySQL、原typed16项及原routing／生产者／collector／比较契约111项实际执行；6类架构62项通过。命令与53轮一致，仅轮次改为58，完整command.json／maven.log／XML归档于原独占证据根；300秒runner、非阻塞文件锁及Ryuk不变。

`verify-reader-supply-integrity.py 58-task2-reader-supply-integrity-checkpoint`exit0，归档`reader-supply-reference-gate.json`，状态`BC01_TASK2_READER_SUPPLY_REFERENCE_SUBSTEP_VERIFIED`；源码manifest SHA256 `2e2076b4fd8399f725fa4f1f612cdf7f0144513ec071ac6dcb21dfd9bdc8e5f5`。当前server main/test与受测字节完全一致，无新增未受测路径／其它模块本轮XML；与53轮相比仅reader及两类reader测试变化。新工具显式接受`a623989→ef97a1d→6266dd9`三笔已授权提交，保留原baseline和53轮证据；NF-02三文件／research两文件、前端2897文件及两仓index保持，HEAD仍6266dd9，diff-check通过。只勾选引用完整性子步，不勾选全reader／Task 2／BC-01整体；无后台运行待收，本轮不提交／推送／部署，人工闭环NOT_RUN。

## 10. 计划自查与交接

规格 §1／§7 对应 Task6；§3 对应 Task1；§4 对应 Task3；§5 对应 Task2；§6 对应 Task4／5。未知载荷仍拒绝、生产最外层 flush 与消费不 flush 的职责分开，没有 flush 后豁免；本片不依赖连接清理观测为自动 fail 放行。已有 060／061 字段复用，所有未交付部署／供应商／订单边界保持。

初稿仅完成文档和源码静态核对；用户随后已给出「开始实施」指示。当前使用 executing-plans 依次推进，具体回执见 §11；不用再次选择代理模式，不请求已搁置 NF-03 §6.1 确认。

### 历史检查点更新：配置／能力与metadata／supports（2026-10-09）

用户指定沿「配置与能力核验 → metadata／执行器supports → 冻结凭据身份 → 最小有效期边界」推进，本轮从授权提交`2587996`交付前两项子步。设计§5.3先写，生产变化仅`CurrentSupplyEligibilityReader`，测试变化仅原两类reader测试。未知metadata／缺执行器返回UNKNOWN、缺SKU主能力或查询／回调能力返回UNAVAILABLE；配置JSON／画像／能力行损坏抛技术错误。各项目保持真实route首选，不自行重选／提高eligible；完整供给仍TODO，下一步冻结凭据及执行身份／STALE，再收敛最小边界。Task 2全reader、AUTO生命周期及后续任务不勾选。

### 11.5 reader配置／能力与代码注册子步回执

- 第59轮`59-task2-reader-config-registration-red`：exit1，41项／9 failures／4 errors／0 skipped。9个真实断言为缺配置／画像／能力行守卫及supports原异常传播的有效RED；4个负向结果用例在原正向TODO抛异常，记录为未实现，不将它们冒称断言RED。后补MySQL及4项保护场景直接GREEN，不追认逐项RED。
- 第60轮定向reader41＋typed16＋模块架构28，共85项全0、exit0；第61轮同85项＋reader6项真实MySQL，共91项全0、exit0。真实MySQL使用已有真实商品／供货发布入口，仅SQL注入合法JSON中的未知Schema字段并finally恢复；supports挡板仅src/test，execute必抛，零供应商调用，readOnly无锁断言通过。
- 第62轮完整回归exit0：API168／server1948普通＋9类Failsafe117，共224 suites／2233项全0。随后整理reader两处注释，不能将62轮当最终字节证据；第63轮`63-task2-reader-config-registration-final`重新跑同完整命令，exit0，224 suites／2233项，failures／errors／skipped全0。reader45项普通＋6项MySQL、typed16、6类架构62项实际执行；原生产者／collector／可信追加／比较契约保持。
- 精确命令：`python3 '/private/var/folders/wj/93_mbx6x3ng3l7y3ldyhs6b80000gn/T/opencode/bc-01-20261009/run-tests.py' 63-task2-reader-config-registration-final -Psupply-chain-integration -Dsurefire.failIfNoSpecifiedTests=false '-Dit.test=CurrentSupplyEligibilityReaderIntegrationTest,SupplierRoutingApplicationServiceIntegrationTest,BuyerCatalogRefreshProducerIntegrationTest,BuyerAcceptanceCatalogBridgeIntegrationTest,LocalLedgerIntentFlushIntegrationTest,LocalLedgerIntentCollationOrderingIntegrationTest,LocalLedgerIntentPostFlushGuardIntegrationTest,TrustedOutboxAppendCoreIntegrationTest,LedgerComparisonEntryContractTest' -Dfailsafe.failIfNoSpecifiedTests=false verify`。非阻塞独占锁、JDK21／离线Maven、300秒runner及Ryuk不变。
- `verify-reader-config-registration.py 63-task2-reader-config-registration-final`exit0，归档`reader-config-registration-gate.json`；状态`BC01_TASK2_READER_CONFIG_REGISTRATION_SUBSTEP_VERIFIED`，manifest SHA256 `34ec3c3edfb9a8f702aed54d123abf3acca907c6fddc0f4ec9df1a8bc12884be`。当前server受测字节完全一致，仅三条已列源码与58轮不同，无新增未受测源码或其它模块本轮XML。显式接受`a623989→ef97a1d→6266dd9→2587996`授权链，原baseline不覆盖；NF-02三文件／research两文件、前端2897文件及两仓index字节保持，HEAD仍2587996，diff-check通过。
- 本会话自查，不称独立双审。未委派／暂存／提交／推送／部署，不访问真实库／供应商，无后台运行待收。冻结凭据身份、最小有效期、完整正向reader及AUTO发布仍未完成，人工页面闭环NOT_RUN。

### 11.6 当前检查点：冻结凭据／执行身份STALE与最小有效期（已验证）

用户指定继续「冻结凭据身份／执行身份STALE → 最小有效期边界」，本轮从授权提交`b0bcca4`恢复，不重复前序交付。先补设计§5.4／§5.5与Task 2两个子步，再补原两类reader测试并修改reader；生产源码仅`CurrentSupplyEligibilityReader`。新增三个凭据及两个策略Mapper显式普通读，不改DDL、生产适配器注册、路由排序、事务manager／安全／RPC或前端。

- **业务结果：** 集快照严格比较`itemId/itemKey/providerType/activeSecretVersion`，结构／引用损坏抛技术异常，停用为`CREDENTIAL_NOT_READY`、合法漂移为`CREDENTIAL_IDENTITY_STALE`；Offer四字段diff复用原`computeFulfillmentStatus`，漂移为`EXECUTION_IDENTITY_STALE`。保留真实route首选，OPTIONAL UNKNOWN或STALE不重选低优先级供应商；按AVAILABLE＞UNKNOWN＞UNAVAILABLE汇总并保留各项目原因，不短路技术损坏。正向TODO已移除，符合本地全部守卫的CONFIRMED首选可返回AVAILABLE，不代表AUTO商业发布已接通。
- **期限与依据：** `validUntil`取库时钟＋30秒、ACTIVE策略所有发布版本及候选报价未来生效／失效点、下一自然日零点的最小值；等于now的失效不生成零／负期限。全项目与未获选候选共同收敛，连接器`validationExpiresAt`不当运行时期限。basis保留真实policy/version/rule、候选供货／连接器／库存引用及原淘汰原因，不含配置／凭据快照／provider引用／地址／商户号。无远程事实采集或秘密解析，不制造事实期限。
- **RED与夹具偏差：** 第64轮`64-task2-reader-identity-red`exit1，53项／8 failures／0 errors，8项身份守卫有效行为RED；第65轮97项全0。第66轮`66-task2-reader-boundary-red`exit1，60项／11 failures／0 errors，其中8项正向资格／期限行为RED有效，另3项非法`ALL/ALL/SPECIFIED/SPECIFIED`路由范围夹具失败剔除，不计目标RED。第67轮104项／3 failures仍为该夹具错误；按原路由只支持四维全指定修正测试，不改生产路由，第68轮112项全0，第69轮121项全0。后补MySQL／保护场景直接GREEN，不追认逐项RED。
- **真实凭据集补强：** 第70轮122项／2 failures／3 errors来自测试缺`CredentialSetResolver`及新增供货后旧`LIMIT 1`定位不稳定，均非业务RED。仅测试显式导入真实ENV集resolver并固定primary fixture ID，第71轮122项全0。集模式经真实凭据写入→连接器validate/publish→Offer上架建立冻结快照，仅src/test注册`BC01_READER_SET`并复用QNM Schema／能力；预校验解析隔离ENV材料不等于reader读取秘密，reader只supports、零execute，不注册HUA_SHENG、不通信供应商。SQL仅隔离故障／期限注入并finally恢复，不补商业目录／价格／AVAILABLE。
- **最终第72轮：** `72-task2-reader-identity-boundary-checkpoint`exit0；API Surefire11 suites／168项，server Surefire204 suites／1970项，Failsafe9 suites／122项，共224 suites／2260项，failures／errors／skipped全0。reader67项普通＋11项真实MySQL、原typed16项、原routing／生产者／collector／可信追加／比较契约111项以及6类架构62项实际执行。完整命令如下，独占锁、JDK21／离线Maven、300秒runner、Ryuk及非供应链局部跳过保持：

```sh
python3 '/private/var/folders/wj/93_mbx6x3ng3l7y3ldyhs6b80000gn/T/opencode/bc-01-20261009/run-tests.py' 72-task2-reader-identity-boundary-checkpoint -Psupply-chain-integration -Dsurefire.failIfNoSpecifiedTests=false '-Dit.test=CurrentSupplyEligibilityReaderIntegrationTest,SupplierRoutingApplicationServiceIntegrationTest,BuyerCatalogRefreshProducerIntegrationTest,BuyerAcceptanceCatalogBridgeIntegrationTest,LocalLedgerIntentFlushIntegrationTest,LocalLedgerIntentCollationOrderingIntegrationTest,LocalLedgerIntentPostFlushGuardIntegrationTest,TrustedOutboxAppendCoreIntegrationTest,LedgerComparisonEntryContractTest' -Dfailsafe.failIfNoSpecifiedTests=false verify
```

- **最终保护核验：** `verify-reader-identity-boundary.py 72-task2-reader-identity-boundary-checkpoint`exit0，归档`reader-identity-boundary-gate.json`，状态`BC01_TASK2_READER_IDENTITY_BOUNDARY_VERIFIED`；manifest SHA256 `19ff66fb7e840d7b622fa2b47eae1b6348fec00e6522e00c4989bf5e1c5ac3ad`。当前server main/test与受测字节完全一致，无新增未受测路径，相比63轮仅reader及原两测试变化；其它模块无本轮XML。显式核授权链`a623989→ef97a1d→6266dd9→2587996→b0bcca4`且不覆盖原baseline；NF-02三文件／research两文件、前端2897文件及两仓index保持，HEAD仍`b0bcca4`，diff-check通过。
- **自查与留后：** 仓外`task2-reader-identity-boundary-self-check.md`是实施者自查，不称独立双审。单槽只持久化槽引用，无冻结密钥版本，不加DDL或宣称单槽轮换可检测；远程事实采集／期限未实现。仅勾选这两个reader子步，AUTO生命周期、事务型目录消费者、管理／读侧／前端闭环及Task 2整体仍未完成。下一业务检查点是用真实READY来源与真实供给fixture验证AUTO生命周期发布／幂等／暂停退役规则，不提前接消费者或真实联调。人工页面闭环NOT_RUN；未委派／自动暂存／提交／推送／部署，未访问真实业务库或供应商，无后台验证待收。

## 11. 执行回执（2026-10-09，持续更新）

- 当前已在 linked worktree `pi/worktree-740035`，不另建 worktree。
- 首次 `bc-01-20261008` 副本创建因系统 Python 的 tarfile 不支持 `filter` 参数失败，未执行测试／修改生产代码；保留该不完整根，不覆盖。改用经过路径／链接检查的 git archive 解包，在独占 `bc-01-20261009` 根创建完整副本。
- 新证据根：`/private/var/folders/wj/93_mbx6x3ng3l7y3ldyhs6b80000gn/T/opencode/bc-01-20261009`。`00-baseline.json` 记录后端4151、前端2897条现有文件哈希、HEAD、index和状态；包含NF-02与原研究文件。33个非供应链POM仅在副本设置测试跳过。
- JDK21、Maven、Docker、Node26、pnpm可用；Maven默认JDK17，所有后端验证明确设置JAVA_HOME为JDK21。
- `01-baseline-tests`：计划全普通测试命令，退出码0；212 suites、2022项，失败／错误／跳过均0，原XML已归档；这是修正前普通基线，不沿用NF-02历史计数，也不是本片最终门禁。

### 11.1 Task 1增量路径与测试装配

为验证既有管理入口，生产依赖新增后必须同步显式测试装配，不使用可选注入／生产空操作fallback。增量路径及必要性（先记录，后编辑）：

- `T/tradecore/buyer/BuyerAcceptanceCatalogBridgeIntegrationTest.java`：在原真实Controller fixture上补首次选品／行内定价／单独改价请求与真实整批回滚断言；原A期“零刷新事件”断言改为“真实请求但商业目录仍未发布”，不删MANUAL与身份保护断言。
- `T/testsupport/ProductCenterTestConfiguration.java`：显式导入新request service及真实collector、timer、repository，为现有多个管理真实入口fixture补必需基础设施；仅测试装配，不改生产组件扫描。
- `T/tradecore/buyer/BuyerAdminIntegrationTest.java`：提供既有同包fixture的建档方法供新BC-01场景复用（如必要），不放宽业务断言。
- `T/tradecore/catalog/application/BuyerProductCommandServiceTest.java`、`T/tradecore/catalog/application/ProjectListingCommandServiceTest.java`、`T/tradecore/catalog/application/BuyerProductSelectionRetryTest.java`：只同步真实constructor新增必需request service的mock参数，不新增生产无事务旁路；GenericBatchPricingServiceTest同理。
- 上述真实Controller测试与Task1新增生产通道集成测试分开报告；人工消息来源证明只算协议，不冒称真实定价来源已接通。
- Task 1结束前补运行共享商品中心装配的旧真实集成：商品／主数据／批量状态、选品与项目、供货／连接器／路由。仅修复确证的测试显式依赖装配，不改旧业务断言。隔离runner自第29轮归档所有供应链模块本次XML（含API），不能把仅归档server误报为API零执行；此前轮次计数仍只依据当次实际归档server XML。
- `T/tradecore/catalog/application/ProductCatalogCommandServiceTest.java`、`ProductBatchStatusTest.java`、`T/tradecore/supply/application/SupplierCooperativeProductServiceTest.java`、`SupplierOfferPublicationListOnShelfTest.java`：仅同步新增必需收尾依赖的constructor装配；供应商真实代理场景复用桥接fixture显式导入真实供货服务，不使用生产可选注入。
- `T/tradecore/buyer/BuyerAcceptanceCatalogBridgeIntegrationTest.java` 的发布收尾场景显式导入已有QNM metadata／真实连接器配置与本地校验服务；使用隔离凭据引用，不实例化HTTP通信。仅证明 `publish/listOnShelf` 的真实事务边界与新分销版本来源，不替代HUA_SHENG首单，不宣称真实供应商交付。
- `T/tradecore/supply/SupplierAdminProfileIntegrationTest.java`：第29轮确证旧显式fixture未提供ObjectMapper，新collector→timer必需依赖导致启动失败；仅在该fixture增加同其它fixture一致的真实ObjectMapper Bean，不加生产optional／fallback，不改业务断言。

已取得载荷33项GREEN；合法解析单方法RED为1 failure/0 error。真实repository入口RED与collector入口RED各1 failure/0 error，分别停在生产失败关闭与未注册BCS协议。第10轮普通定向54项全0，新增MySQL6项中1失败；第11／12轮已确定负例SQL把1.0写入JSON后读回INTEGER 1，未实际保存非整数token。正在修正隔离fixture以先核JSON_TYPE再断言严格拒绝，不放宽解析器。启动超时与诊断脚本错误单列环境／工具记录，不计行为RED。

### 11.2 真实生产者增量回执

- 第13轮 `13-production-channel-corrected`：退出码0，54项普通、6项MySQL全0；先写不同浮点值再1.0并核DOUBLE负例，解析契约未放宽。
- 第14轮真实选品1项断言失败／0 errors，第15轮单独改价及移除2项断言失败／0 errors；均为真实请求缺失，33项载荷保护通过。
- 第16轮条件收尾1项断言失败／0 errors；第17轮 `17-real-producers-green`：退出码0，70项普通／11项MySQL全0。接共同publishBuyer来源、选品创建复活／移除意图及实际owner条件flush；真实两行后半SQL失败保护通过。
- 第18轮测试SaveSpuCommand constructor编译失败，不算RED；第19轮平台保存成功、主数据外层未flush被beforeCommit拒绝：1 assertion failure／0 error；修正只在createProduct/updateProduct末尾收尾。
- 第20轮86项普通通过、主数据场景GREEN，供货createDrafts漏flush为1 error，未算行为RED；第21轮缺嵌套record类型限定编译失败；第22轮createPublished为1 assertion failure，另5项建档公司＋信用码冲突为fixture错误，不算5项RED。按action唯一公司名修正fixture，不改生产唯一性；第23轮PricingStatus嵌套类型缺import编译失败，不算RED。第24轮`24-supply-owners-red`退出码1，真实供货最外层8个代理场景均取得遗漏收尾的行为RED：8 failures／0 errors；载荷33项普通全0。

Task 1仍进行中，未完成平台全部项目后写、供货发布、collector全回归和最终保护核验；Task 2–6尚未实施。当前ordinary和MySQL结果各按单轮报告，不累加成去重总数。全部运行命令见各轮command.json，原XML／maven.log／source-hashes.json同步保存。

第25轮局部回归退出码1：全部普通测试通过，39项MySQL中2项供货发布末端READY断言失败、0 errors。源/账本与单次flush断言已经通过；兼容createSku fixture只设置faceValue、marketPrice按生产默认0，供货6000分下利润为负，MARGIN_HIDDEN是正确生产结果。READY／项目后写fixture须先经真实updateProduct保存正数市场价，不能把faceValue当marketPrice，也不改利润隐藏规则／SQL补价。平台两SKU各两项目的新增后写断言尚未进入第25轮，待第26轮运行。

第26轮缺L3AdjustMode真实包import，编译失败、无XML，不算行为RED。第27轮补正确import重跑全普通＋两类生产者／原collector／账本／契约门禁，结果待收。补充Standalone同步监听测试仍复用桥接fixture：initializePlatformDefaults使用独立SPU及兼容SKU真实未定价状态，initializeBuyerProduct/recalculatePlatformSku调用真实代理，断言每入口仅一次分组及真实新来源；新增保护直接GREEN，不冒称这些新增方法已经逐项RED。

第27轮：1887项server普通全0；107项Failsafe中1 assertion failure／0 errors，失败为原TrustedOutboxAppendCoreIntegrationTest保存OTHER协议的诊断从「载荷协议或内容冲突」漂移到「不支持协议」。生产者32＋7项及原collector全部通过，包含两SKU×两项目后写与供货READY真实来源。保留旧测试不改，生产完整性诊断兼容旧标识并附未知协议。第28轮验证该兼容修正与新增独立监听保护，不预报结果。

第28轮`28-task1-regression-green`退出码0：server Surefire 202 suites／1887项，Failsafe 7 suites／110项，全0。35项真实桥接包含供货8入口、两SKU×两项目后写、第二账本槽故障整批回滚和未知大事务守卫；生产通道7项及原collector／可信追加／比较契约通过。28＋6＋7项架构实际执行。归档source-hashes.json与当前server main/test逐项一致。该轮未归档API报告，不据此报API计数；第29轮补旧装配回归并归档API实际XML。第二槽故障进一步要求本批新增BOUND及源行数分别比事务前增加1，排除仅因历史BOUND存在而通过，新增保护待下一轮验证。

第29轮`29-task1-legacy-fixtures`退出码1：API Surefire 11 suites／168项与server Surefire 202 suites／1887项全0；旧共享装配Failsafe 10 suites／14项，0 failures／1 error，唯一错误为SupplierAdminProfileIntegrationTest未提供ObjectMapper、未进入业务断言。另9类旧流程通过。命令中的GenericBatchPricingIntegrationTest在仓库不存在，未执行，不列作覆盖；第30轮去掉该误写选择器，重新验证旧fixture以及第28轮7类门禁和强化第二槽断言。

第30轮`30-task1-combined-gate`被runner 300秒截止终止，退出码124，不能记整轮GREEN或行为RED。API168／server1887项普通及已完成14 suites／95项集成全0；缺collation／post-flush／trusted三个套件完整回执。180秒线程快照处于SupplierAdminProfile fixture的Mapper类扫描，截断前仍在后续Liquibase022初始化；证据不足以归因为业务死锁或证明初始化超时根因。保留300秒上限、不改测试断言，串行分成第31轮旧10类装配与第32轮7类生产者／collector／契约门禁，归档各自源码哈希与XML，不混称单轮完整结果。

第31轮`31-task1-legacy-green`退出码0：API Surefire11 suites／168项，server Surefire202 suites／1887项，旧装配Failsafe10 suites／14项，全0。ObjectMapper显式装配修正通过。`checkpoint-verification.json`确认受测源码与当前server main/test一致、无新增未受测源码、其它模块无本轮XML、6类架构共62项实际执行；后端HEAD/index、NF-02三文件、原2个research文件与前端2897文件字节／HEAD/index未变，无缺失。保护脚本首次误将git默认C风格转义的中文路径判为missing，所有文件实际存在；改工具为`git ls-files -z`后检查通过，不改业务／baseline。

第32轮`32-task1-producer-gate`退出码0：API11 suites／168项、server202 suites／1887项普通及7 suites／110项Failsafe全0。35项真实桥接（包括强化第二槽回滚）、7项真实生产通道、31项flush、13项collation、10项post-flush、6项trusted、8项比较契约实际执行，缺失三类门禁已补齐。`verify-checkpoint.py`退出码0并归档本轮保护核验；`verify-task1.py`退出码0，确认31／32源码manifest完全一致（SHA256 `02721ffbf5af085ebf5e1414e9de4644c59813dff6c554f07fcc440f0d0d83e7`）、17个指定套件恰好各执行一次，共124项集成全0；去重普通＋指定集成共2179项／230 suites。状态`BC01_TASK1_PRODUCER_GATE_VERIFIED`，只勾选Task 1，不勾选reader／AUTO发布／消费／前端或人工首单。本会话自查，不追认独立双审，不提交／推送。

### 11.3 Task 2路由业务缺条件／技术损坏子步

新增typed exception最小定义与真实route断言先行，不把编译缺类当行为RED。第33轮12项均失败，但都停在fixture未提供ACTIVE SKU，不能算目标行为RED；补正确SKU。第34轮6 failures／0 errors，其中SPECIFIED场景使用非法范围组合，仍不算该项RED；改为已支持的四维SPECIFIED并提供真实主体／scope引用后，第35轮12项／5 failures／0 errors：零有效策略、零有效版本、未命中启用规则、AUTO＋ALL空offer池、异策略版本引用均达到目标断言，另7项原技术失败保护通过。

据此只改路由缺条件类型／原因及版本归属守卫，正常匹配与排序不改，旧HTTP异常父类及catch保持。第36轮定向4 suites／57项全0（新12、匹配7、内核10、模块架构28），退出码0。自查发现AUTO＋ALL缺supplierId会被静默跳过成空池、规则版本归属尚未守卫；先完善§5并补两项测试。第37轮14项／2 failures／0 errors取得这两个损坏引用行为RED，再补守卫。第38轮全普通＋真实routing与Task 1生产者门禁回归运行中；后续枚举／import／中文注释整理还须最终源码验证，不凭第36轮称完成Task 2。

第38轮已退出0：222 suites／2180项，全0（API168、server1901、指定8 suites／111项集成），但运行后有注释／import整理，不能当最终字节门禁。第39轮尝试最终验证时命令多写不存在的`BuyerCatalogRefreshProducerIntegrationIntegrationTest`，不计它为覆盖；第39后台尚未结束即误启动第40轮，二者共享隔离backend，违反独占要求，保留原日志并标记`OVERLAPPED_RUN_NOT_ACCEPTED`，不得作最终门禁。40轮虽16项／1 failure／0 errors，指出typed业务异常标记共享事务rollback-only，但因重叠不作为有效RED，待39结束后独占重跑确认再改事务注解。没有委派、没有工作区构建、没有改生产配置豁免。

39轮已结束，虽退出0，报告夹入40轮失败XML（汇总2182项／1 failure），明确说明只看退出码不足且重叠报告不可采信。仓外runner新增文件锁，在复制源码前非阻塞取得，锁被占用即拒绝；受控锁探针证明拒绝时未创建轮次／未复制源码／未启动Maven，工具不写入仓库生产代码。41轮独占`41-task2-route-transaction-exclusive-red`退出1：16项／1 failure／0 errors，唯一失败为`caughtBusinessAbsenceDoesNotPoisonReaderTransaction`发现rollback-only；技术错误真实rollback保护通过。按§5只为该typed异常增加noRollbackFor，42轮全普通＋8类原门禁待收。41→42 server源码manifest只有SupplierRoutingApplicationService变化，不用重叠40轮作RED。

42轮退出1：API168／server1903普通全0（含新16项），比较契约8项通过；7个MySQL套件均在Testcontainers启动失败，`Could not connect to Ryuk at localhost:64044`，未进入业务断言，不算业务RED或整轮GREEN。日志确认Ryuk0.12.0启动后写socket Broken pipe；事后该容器已不存在，根因未证明，不关闭Ryuk／削弱清理机制。43轮保持相同源码重试，但前台shell360秒超时中断runner，未留下exit-code／完整archive；状态`HARNESS_TIMEOUT_INCOMPLETE`，保留`INCOMPLETE.json`与159个部分XML。日志mysql启动墙钟12分钟、诊断JVM elapsed约53秒，快照main处于Liquibase本机反向DNS调用，无法据此认定业务锁或环境根因。仅向本轮已核实的自有Maven进程组发送SIGTERM，残留自有测试JVM随后退出；不动其它进程／容器。44轮将同命令以后台独占执行，300秒runner上限及断言不变。

44轮`44-task2-routing-boundary-checkpoint`完整退出0：API Surefire11 suites／168项、server Surefire203 suites／1903项、Failsafe8 suites／111项，合计222 suites／2182项，failures／errors／skipped全0。新增路由／真实Spring事务16项、原routing真实MySQL1项及Task 1七类110项门禁均实际执行；6类架构62项全0。`verify-checkpoint.py`和`verify-routing-boundary.py`均退出0，受测main/test哈希与当前一致、无新增未受测路径、其它模块无本轮XML；NF-02三文件／原research2文件／前端2897文件及两仓HEAD/index保持，diff-check无输出。42／43／44源码manifest一致，SHA256 `e8e06310d02aab96e125d23cc76051fb9bfb7ce6e0aeec151d72b99a531bcf64`；41独占事务RED→44仅SupplierRoutingApplicationService变化，两个事务测试GREEN。状态`BC01_TASK2_ROUTING_BOUNDARY_SUBSTEP_VERIFIED`，只勾选路由异常／事务子步；保留39／40重叠、42环境error与43不完整历史，不将重跑成功解释为已证明环境根因。自查归档仓外`task2-routing-self-check.md`，不是独立双审。下一步仍为真实reader／AUTO生命周期；原子消费、管理读侧／前端及人工首单未实施，不提交／推送／部署。

### 11.4 Task 2 reader负向准入／真实新视图子步（已验证）

用户明确提交并选择先NF-02后BC-01，已产生中文本地提交`a623989`／`ef97a1d`，未推送；之后用户「继续推进」恢复BC-01实施，不授权后续自动提交。原`00-baseline.json`保留不覆盖；后续保护核验须显式接受这两个授权提交导致的backend HEAD变化，同时保持NF-02三文件、research、前端与index字节不变，不把授权提交误报成实现污染。

设计§5.1先记录有界子步，不扩大为正向发布完成。第45轮负向单测10项／10 failures／0 errors，反射仅用于类尚不存在时产生明确断言，不把编译缺类算RED；第46轮实现主体／价格归属／项目与真实route缺条件后，新10项＋原路由边界16项共26项全0，退出0。reader未接消费者／生命周期；真实路由返回快照时仍显式TODO失败关闭，不虚构UNKNOWN或AVAILABLE。

真实事务断言先行，此时生产reader尚无事务注解。第47轮测试误用不存在的BuyerStatus.INACTIVE，编译失败0用例，不算RED；改用真实SUSPENDED。第48轮10单测通过，3集成failures全在fixture的READY前置（DEPENDENCY_MISSING），尚未进入事务目标；市场价虽经真实updateProduct保存，真实READY仍依赖有效供货价，不改计算器或SQL补价。随后fixture经真实供货／连接器校验发布／上架入口建立本地供货；全程不调用供应商。第49轮10单测通过、集成2 failures／1 error，Liquibase预置路由走到未完成正向校验，不能当纯事务RED。第50轮启动前置失败：只改active_flag=0违反`ck_sc_routing_policy_active`，0 failures／1 error，不能放宽DDL；改复用既有`RoutingPolicyPresetFixture.deactivatePresetPolicy`（status=20、active_flag=NULL）。第51轮完整退出1：10单测＋3集成共13项，2 failures／0 errors；新视图场景预期BUYER_NOT_ACTIVE实际NO_ACTIVE_POLICY，独立调用场景实际无活动只读事务，两项目标RED成立；BPD外层未提交锁不阻塞普通读已通过。随后仅补reader REQUIRES_NEW/readOnly/REPEATABLE_READ事务注解；第52轮后台独占验证新10／原typed16／模块架构28及3项MySQL，待完整回执，未据此勾选完成。

第52轮完整exit0，4 suites／57项，全0：新reader10、原typed16、模块架构28、真实MySQL3。GREEN后将测试的缺类阶段反射改为静态类型直接调用，断言不变；53轮后台独占执行全API/server普通测试和原8类门禁＋新reader3项MySQL，最终字节门禁待收。仓外新增`verify-reader-checkpoint.py`保留原baseline并校验授权提交链、保护字节及指定suite确实执行；本会话自查记录`task2-reader-negative-self-check.md`。尚未获得53完整回执，不勾选子步或Task 2整体。

第53轮`53-task2-reader-negative-checkpoint`完整exit0：API Surefire11 suites／168项、server Surefire204 suites／1913项、Failsafe9 suites／114项，共224 suites／2195项，failures／errors／skipped全0。新reader10项、原typed16项、新reader真实MySQL3项和原8类111项集成／契约均实际执行；6类架构62项全0。仓外`verify-reader-checkpoint.py`exit0，归档`reader-negative-gate.json`，状态`BC01_TASK2_READER_NEGATIVE_SUBSTEP_VERIFIED`；受测main/test与当前完全一致、无新增未受测源码、其它模块无本轮XML，源码manifest SHA256 `41a2a26b32568c96fc3fbb4f36d3a988311af3f8ae399fc4c02629f34e61b52f`。核验显式接受用户授权的两笔提交链，backend HEAD仍`ef97a1d`、两仓index未变；NF-02三文件与research两文件字节、前端2897文件／HEAD保持，diff-check全0。51→53唯一生产源码变化为reader事务注解，测试仅去反射静态契约整理；真实MySQL证明新RR能读取独立已提交停用、无锁读不等待外层BPD行锁、typed缺条件新只读事务正常结束。只勾选负向／事务子步，不勾选reader整体或Task 2；正向完整性／supports／冻结身份／期限边界、AUTO生命周期、消费与页面仍未完成。后续未自动提交／推送／部署，未访问真实业务库或调用供应商；自查不是独立双审。
