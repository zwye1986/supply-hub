# SKU 上下架与合作报价即时生效实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 实现已确认的 SKU 单一销售状态、商业报价即时生效、范围利润提示与订单逐候选防亏损。

**Architecture:** 商品目录负责 SKU 状态；供给模块负责商业事实与完整执行快照；路由只接收可信结算金额。保留现有不可变定价、永久报价和订单冻结，通过追加迁移兼容旧记录，不批量启用旧合作。

**Tech Stack:** Java 21、Spring、MyBatis Plus、Liquibase、MySQL 8.4/Testcontainers、Vue 3/Element Plus、Node 测试。

---

设计权威：`docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md`。下文 Java 路径相对 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/`；测试在对应 `src/test/java/`。前端路径相对 `/Users/mac/codespace/supplychainhubweb`。仅修改本任务文件，保留其他任务未提交内容；不推送或操作共享库。

## 1. 基线和追加数据演进（主代理）

- [x] 运行既有商品、供给、定价、路由相关基线，记录原始失败；274 项中 1 项供应商选品集成失败，日志 `.amp/in/baseline-tests.log`。JDK 使用 `/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home`。
- [x] 以专用 `SkuShelfCommercialMigrationIntegrationTest` 验证真实旧模式升级：父 INACTIVE / 子 ACTIVE → 子 INACTIVE；原人工原因保留；父子 DRAFT → 子 DRAFT；历史报价与版本逐字段不变。旧可售谓词和过时迁移计数的失败记录保留，不把计数更新当作迁移行为证据。
- [x] 新增 `resources/db/changelog/releases/1.0.0/070-sku-shelf-commercial-offer.sql` 并在主 changelog 注册；SKU 增加 `unshelve_mode`、`unshelve_reason`，Offer 与 OfferVersion 增加可空 `commercial_revision BIGINT`。追加迁移，不改旧 SQL。
- [x] 更新 `PlatformSkuDO`。迁移只下沉原父级阻断，不上架任何历史 SKU，不回填商业修订号；独占 MySQL 的旧库升级及重启已验证，完整门禁另列历史066注释失败。

## 2. 商品状态与批量粒度（主代理）

**Files:** `tradecore/catalog/application/ProductCatalogCommandService.java`、`ProductSellabilityService.java`、`ProductCatalogQueryService.java`、`PlatformSkuQueryService.java`，及其中调用的真实 Mapper、管理端 DTO。

- [x] 在现有商品测试增加：新建传 ACTIVE 仍不能创建已上架 SKU；编辑不能切状态；父 INACTIVE / 子 ACTIVE 仍可售、父 ARCHIVED 不可售；只操作月卡不改变季卡；草稿不能人工上架；缺正常供给拒绝恢复。
- [x] 运行失败用例，确认不是测试数据或编译错误。
- [x] 新建统一 DRAFT；SPU 只保留存在/归档保护；资料编辑与状态操作分离；可售谓词统一为 `sku.status == ACTIVE && spu.status != ARCHIVED`（同时保留关联一致性检查）。履约结构变更改为检查全部 SKU 草稿与既有引用。
- [x] 手动上下架读写 SKU 的原因，使用供给统一解析器 `hasNormalSupply(skuId, at)`，不读取连接器。普通 SKU 批次保留部分失败回执，旧 SPU 请求解释为 SKU 分组命令；DRAFT 不得批量绕过。
- [x] 查询和 DTO 按 SKU 显示上下架方式/原因；移除所有直接父 ACTIVE 旁路。运行商品单测、真实 Mapper/事务集成及架构/权限契约。

## 3. 商业事实与供给退出联动（供给代理）

**Files:** `tradecore/supply/application/SupplierCooperativeProductService.java`、`SupplierProfileCommandService.java`、`SupplierOfferEligibilityService.java`、`SupplierOfferPublicationService.java`、供给 DO/Mapper、实际连接器/库存写入口、`SuggestedSalePriceResolver.java`、`SuggestedSalePriceCoordinator.java`；新增共享职责 `tradecore/catalog/application/ProductSupplyShelfService.java`。

- [x] 扩展现有供给测试：无连接器时首次商业保存成功并只上架 DRAFT；INACTIVE 不恢复；两家退出仅最后一家触发系统下架；范围退役同样联动；NULL 修订读取旧版本而非遗留草稿。
- [x] 先运行并看到上述用例在旧实现失败。
- [x] Offer / OfferVersion 增加 `Long commercialRevision`；商业保存递增，完整执行版本记录它；不更改旧版本行。`hasNormalSupply(Long skuId, LocalDateTime at)` 只判断正常商业供给，不要求 SKU 上架或技术配置。
- [x] `ProductSupplyShelfService` 提供 `lockSkus(Collection<Long>)` 和 `reconcileSkus(Collection<Long>, boolean allowDraftActivation, Long operatorId)`，统一升序锁定；退出在同一 SKU 锁后重读正常供给，保护手动原因。批量先锁全体 SKU，写完商业行后再升序重算。
- [x] 商业解析从身份即时事实读取新记录，NULL 记录从真实版本读取；保留价格模式、数量、币种、唯一外部编码校验。最低价/建议价不再要求执行技术就绪。
- [x] 写侧自动物化完整执行版本，技术缺失正常跳过、损坏引用明确失败；配置恢复入口同样触发；不回到只读路由写版本，不产生虚构 ID，不让技术发布改写商业状态。旧业务上下架接口明确拒绝并提示迁移。
- [x] 覆盖改价后新版本一致、历史订单/报价不变、技术恢复自动就绪及多供应商并发退出；补齐最后供给退出与人工上架两种先后顺序。供给目标单测89项、六类MySQL集成54项通过（生命周期46项），日志 `.amp/in/resume-supply-second.log`。

## 4. 可信冻结价与逐候选防亏损（路由代理）

**Files:** `routing/domain/RoutingInput.java`、`routing/application/SupplierRoutingApplicationService.java`、`tradecore/catalog/application/CurrentSupplyEligibilityReader.java`、`border/fulfillment/application/FulfillmentAcceptanceLifecycle.java`，以及它们的调用方/测试。不编辑供给代理拥有的资格服务。

- [x] 扩展现有路由测试，使用分销价 90、A 成本 80、B 成本 100；期望只有 A，指定 B 无路由；价格 100/成本 100 保留，缺价格不绕过。原实现先 FAIL。
- [x] `RoutingInput` 增加 `Long distributionUnitPriceCents`，在候选排序前严格按 `cost > settlement` 拒绝负利润，稳定原因码；不复用规则 `maxSupplyPriceCents`。
- [x] 实际受理传入 `FrozenQuote.distributionUnitPriceCents`；Reader 用数据库时钟重建时保留它。无冻结价的目录调用只读获取本项目当前版本，不调用发布/重算/签报价。
- [x] 买家聚合逐项目使用自身价格；验证冻结 90 / 当前 110 / 成本 100 不放行，反向不静默改价；执行快照必须与当前商业修订/字段一致。
- [x] 路由域不依赖 Spring/Mapper；运行路由、Reader、永久报价/订单冻结回归及架构测试。

## 5. 三层定价的真实保存结果（主代理）

**Files:** `tradecore/catalog/pricing/GenericBatchPricingService.java`，`interfaceapi/admin/PlatformSkuAdminController.java`、分销商及项目定价 Controller，现有 `GenericBatchPricingServiceTest`。

- [x] 用现有试算/保存接口添加契约测试：负利润或阈值以下均允许保存；保存返回实际锁后计算结果，形状为 `List<PricingPreview>`；参数/金额非法仍失败。
- [x] 保存复用现有计算与不可变发布，返回 `PricingPreview`，不能保存后另起视图重新试算冒充锁后结果。平台 Boolean 改为预览结构；分销/项目已经有 `BuyerSelectionCatalogSaveRespVO` 的提交/目录刷新回执，保留这个外层契约并追加 `pricingResults`，不能把已有回执误当 Boolean 而删除。
- [x] 去除父 SPU ACTIVE 的独立门槛，保留归档保护；项目覆盖价仍按自身合并结果判断。运行通用定价单测、继承与范围隔离回归。

## 6. 前端三态与风险确认（前端代理）

**Files:** `src/views/supplier/product/list/`、`src/views/supplier/manage/detail/`、对应 `src/api/product/`、`src/api/supplier/manage/`、分销商/项目定价组件和 API。现有其他任务的改动单独辨认并保留。

- [x] 扩展现有 Node/SFC 测试，先证明：草稿不可人工上架、批量提交 SKU、合作选品包含三态、合作页取 SKU 状态、没有发布按钮；低利润确认取消不写、继续会保存。
- [x] 商品新建草稿只读、编辑不传上架意图；按 SKU 提交状态/删除；显示 SKU 下架原因，去掉父 SPU 阻断提示。供应商选品去掉固定 `status:10`。
- [x] 合作页读取 `platformSkuStatus`，操作仅改价/移除，保存即时生效；历史未生效记录提示通过保存激活；技术诊断不阻塞商业保存。
- [x] 三层与关联行内定价使用真实 preview API，风险确认“返回修改／仍然保存”；平台保存响应接收 `PricingPreview[]`，分销/项目保留目录刷新回执并读取新增 `pricingResults`；显示实际结果，不编写前端权威利润公式。
- [x] 运行目标 Node/SFC、类型检查和构建，使用既有浏览器预览渲染默认列表、合作页、低利润确认及继续保存；截图放 `.amp/in/artifacts/` 并用 `view_media` 检查。551项前端测试与构建通过；类型检查55项历史诊断、无新增。1366/1920宽度各默认/中间/最右滚动位置的固定列可见性全部通过。真实前后端联调未执行。

## 7. 合并验证与交付（主代理）

- [x] 检查代理 diff 与接口形状，合并编译并运行完整供应链单测/架构测试，不跳过供应链测试。运行真实 MySQL/Liquibase、商品/生命周期/Reader/冻结报价适用集成和权限契约；扩大门禁及修复后复验已结束，历史066时区注释失败仍保留，完整发布门禁不视为通过。
- [x] 更新 `docs/集成测试.md`，分别记录自动化、渲染结果及真实环境未执行项；旧设计过渡声明与实现同步。检查 `git diff --check`。
- [x] 仅整理本任务变更，报告本地提交、未推送/未部署状态；本次接续没有请求新提交，不自动提交。未经额外授权不推送、部署或执行共享库迁移。所有未完成验收明确披露，不把静态或 mock 渲染称为真实联调。

通用单测命令（根据任务缩小 `-Dtest`，避免多个 Maven 同时写相同 target）：

```sh
JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -B -o -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am '-Dtest=com.aifuli.module.supplychain.**.*Test,!**/*IntegrationTest,!**/*ContractTest' -Dsurefire.failIfNoSpecifiedTests=false test
```

真实库/契约命令：增加 `-Psupply-chain-integration`、`'-Dit.test=ProductCenterIntegrationTest,SupplierOfferLifecycleIntegrationTest,CurrentSupplyEligibilityReaderIntegrationTest,ProductCenterContractTest,SupplyChainAdminPermissionContractTest,SupplyChainAdminMethodSecurityContractTest'`、`-Dfailsafe.failIfNoSpecifiedTests=false` 并执行 `verify`。预期全部适用用例通过；故障须区分环境、既有基线与本次回归，不能隐藏。

## 当前实施检查点

2026-10-25：已在原后端工作树 `auto-de-list-products` 与指定前端仓接续，不覆盖其它任务的前端改动。SKU 状态、商业即时生效、执行快照物化、冻结结算价过滤与定价保存回执均已实现；本地相关实现和受影响复验已结束，历史门禁与真实联调未完成，尚非可发布状态。

- 原线程最后未收取的 `.amp/in/batch-directory-integration.log` 已完成：147项集成/契约通过，包含受理4项，原缺少 `SuggestedSalePriceCoordinator` 的测试装配错误已消除。
- `.amp/in/resume-supply-second.log`：89项供给单测和54项MySQL集成通过。首轮1 failure/3 errors为旧分类缺类型、MySQL JSON空白规范化及预期拒绝后测试外层事务回滚处理；已修夹具与语义断言，未放宽生产约束。两家并发退出、退出与加入、退出与人工上架两种顺序均验证真实最终状态。
- 前端新增布局回归先18通过/1失败，最小修复为右侧连续固定SKU状态/原因/操作。全量551项与构建通过，55项历史类型诊断不变；真实SFC/Element Plus配模拟API的6个布局场景和商业交互通过，未做真实前后端联调。预览保留 `http://127.0.0.1:5224/`。
- `.amp/in/resume-final-gate.log` 完整结束为BUILD FAILURE：server单元/架构2471通过，36类集成/契约330项中4 failure/3 errors。首冻前缺价误拒绝已先修设计§6.5并用RED单测证明后修复；两个RPC夹具按RC首次签发、第二线程真实旧RR重放，另修新合作状态断言及桥接分类必填类型。历史066的4个时间列缺时区注释未改历史SQL、不放宽断言，作为单独门禁问题保留。
- `.amp/in/resume-closure-final.log` 最终BUILD SUCCESS：API单元127、server单元/架构2472、12类受影响集成/契约192，失败/错误/跳过均为0。完整HTTP46、桥接18及外部编码11等均复验通过；未重跑所有36类，不把重叠轮次直接相加，也不声称历史时区门禁或前端类型检查全绿。
- 本轮没有新增提交、推送或部署，未访问共享业务库；最终计数、命令和未验边界同步记录 `docs/集成测试.md`。

## 8. 连接器与商品上下架彻底解耦（用户追加确认）

以详细设计 §5.2、§8 的本次修订为准，替代上述同步自动物化步骤；不删除实际履约的连接器绑定与安全校验。

- [x] 先用损坏连接器引用的真实 MySQL 用例证明商业保存仍会被同步技术准备回滚。
- [x] 商业保存、供应商恢复、连接器发布、库存激活同事务登记 PersistentTimer 任务；提交后独立事务准备最新完整执行快照，保留重试／死信和 MDC 作用域。
- [x] 回收同供应商当前商业事实已释放的旧技术绑定，保留 NULL 历史权威与交易冻结。
- [x] 验证任务失败不回滚商品／价格、任务登记与商业事务原子、迟到／重复／引擎重建只准备最新事实、断连改价不使用旧成本，以及编码转移恢复。
- [x] 运行供应链单元／架构及受影响真实 MySQL 集成，更新 `docs/集成测试.md`，明确交付和未验边界。

追加验证结果：`.amp/in/connector-decoupling-final.log` 中 API单元127、server单元／架构2476通过，16类集成／契约179项中154通过、25个旧范围夹具错误，整轮仍为BUILD FAILURE。任务依赖已改为与服务其余必需依赖一致的构造注入，上一轮7个模拟Bean装配错误消除；供给生命周期54项、实际受理、路由、Reader、永久报价、技术发布及权限均通过。只修改范围测试的草稿建数、三态选品和商业立即生效预期，未放宽范围／归档／事务保护；`.amp/in/connector-decoupling-scope.log` 定向复验27项发布器单测及25项范围集成全部通过、BUILD SUCCESS。以上16类共179个唯一场景均有通过结果，但不是同一轮完整门禁成功；未重跑此前全部集成，历史066注释和真实环境验收仍未解决。本轮无提交、推送、部署或共享业务库写入。
