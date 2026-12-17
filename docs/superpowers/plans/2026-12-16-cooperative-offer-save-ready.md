# 合作商品保存即就绪实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans (recommended) or superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**目标：** 新增合作商品和改价返回成功时，报价与可执行履约版本已经一起提交；条件不齐则拒绝该笔保存，首单无需等待后台生成版本。

**架构：** `SupplierCooperativeProductService` 编排原有 READ_COMMITTED 事务，`SupplierOfferPublicationService` 复用真实依赖校验和快照写入。技术变动的存量协调仍走现有 Timer；下单沿用 AUTO 目录首冻前刷新的行为。前端保留原入口和逐条改价回执。

**技术栈：** Java 21、Spring、MyBatis Plus、MySQL / Liquibase / Testcontainers、Vue 3 / Element Plus、Node / pnpm。

---

设计依据：[保存准入、历史冻结及事务约束](../specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#52-履约版本与历史冻结)。这是 12 月修订的增量实施计划；10 月计划和验收记录保留为历史，不重做 SKU、定价或路由架构。默认只在本地和独占测试库实施、验证。无新增 DDL、批量改价 API、恢复按钮、白名单配置或生产回补。确认设计不等于授权实现、提交、推送、部署或写共享库。

路径约定：后端仓 `/Users/mac/codespace/supply-hub`；下列 `main/`、`test/` 分别展开为 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/`、`aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/`。前端路径相对 `/Users/mac/codespace/supplychainhubweb`。开始实施前分别记录两仓 `git status --short`，保留他人未提交改动；尤其不要用旧版本覆盖正在修改的 Axios 文件或联调文档。若已有改动涉及同一行，先协调归属再改。

## 1. 后端一次提交报价与履约快照

**改动文件：** `main/tradecore/supply/application/SupplierCooperativeProductService.java`（新增、改单与定价编排）、`main/tradecore/supply/application/SupplierOfferPublicationService.java`（写侧就绪校验、锁和快照）、`aifuli-module-supply-chain/aifuli-module-supply-chain-api/src/main/java/com/aifuli/module/supplychain/error/SupplyChainErrorCodeConstants.java`（业务拒绝）。`main/interfaceapi/admin/SupplierAdminController.java` 仅核对新增、改单和 `batch-draft` 均使用同一保存契约，保留原权限、URL 和成功响应结构。

**回归文件：** `test/tradecore/supply/SupplierOfferLifecycleIntegrationTest.java`、`test/tradecore/supply/application/SupplierCooperativeProductServiceTest.java`、`test/tradecore/supply/OfferListOnShelfIntegrationTest.java`、`test/interfaceapi/admin/SupplierExternalSkuErrorContractTest.java`。用第 4 节的定向命令先跑 RED，再跑 GREEN。

- [ ] **新增 RED 用例。** 在生命周期测试的正常种子里，先按现有 `connector(1)` 发布有效连接器，再调用合作保存；专门的缺配置用例在发布前调用，或保留已生效报价后停用对应依赖。不能继续让所有 `@BeforeEach` 都靠无连接器创建。用 `line(8_100L)` 改动已保存的 `9_500L`，在未消费任务时验证当前快照金额是 `8_100L`、版本指针切换且旧行仍为 `9_500L`。分别验证无发布连接器、禁用适配器、缺能力、非 FIXED、坏引用：前四者有可操作业务错误，坏引用保持系统错误。查表或用真实 Mapper 对比报价、商业修订、快照、SKU 状态、库存来源、编码绑定、价格、Timer 及 Outbox；禁止靠清除记录掩盖部分写入。
- [ ] **验证中途失败确实回滚。** 批量新增用同供应商、两个 SKU：第一条有效，第二条命中库存／能力或绑定拒绝；另沿用生命周期测试的 `failScopePricing` 在快照及 SKU 联动之后注入故障，确保至少一例能抓到“先提交了版本、后定价失败”的错误实现。保留一次反序 SKU 批次、并发技术发布或退出的真实库验证；最终须得到一对一致的报价与执行版本，不能把死锁或部分成功当成通过。
- [ ] **先分清业务拒绝与系统异常。** 在错误常量中添加 `OFFER_SAVE_NOT_READY`（当前 `1_050_001_209` 空闲，实施时重查），沿用 `ServiceExceptionUtil` 的两个花括号占位符，参数依次为失败 SKU 和可操作原因。只在能明确识别的配置失败分支构造操作提示：供应商须启用、连接器未发布则去“履约技术配置”发布、白名单未启用则联系管理员、缺能力则启用匹配能力并重新发布、非固定价则改用固定价。继续用 `SUPPLIER_OFFER_EXTERNAL_SKU_CONFLICT` 表达合法占用；技术绑定归属损坏、版本指针悬空、乐观锁或数据库失败仍上抛，不用宽泛 `catch` 把它们变成业务拒绝。HTTP 契约对比 `code/msg/data` 和 `trace-id`，并按全系统日志规范保留现有业务拒绝的单条 WARN、无堆栈断言。
- [ ] **让快照发布器参与现有保存事务。** 在同包提供 `LockedConnector lockConnectorForCommercialSave(SupplierDO supplier, String skuCode)` 和 `void materializeCommercialSave(SupplierOfferDO offer, SupplierDO supplier, PlatformSkuDO sku, LockedConnector locked, Long operatorId)`。前者要求供应商 ACTIVE，沿用 `lockConnector` 的定位和锁后重读，区分未发布、未获准和引用损坏；后者复用 `materializePrepared` / `publishLocked` 的真实冻结、库存来源和外部编码绑定路径，不调用 `notifyPricing`。共享内部快照逻辑可以复用已验证的 `CommercialTerms`；新的保存调用遇到价格或依赖不足必须抛错，不能走技术协调的静默跳过分支。卡管等保留现有执行数量收窄及适配器约束，收窄后若没有合法数量则不保存；不复制只读 `checkPublishEligibility` 的 SKU 上架条件，不外呼供应商。
- [ ] **调整两处保存入口。** `createPublished` 锁供应商及全部目标 SKU 后，一次锁定该供应商的凭据集、连接器版本及能力，再写每条 Offer 和快照。`updateCommercial` 锁供应商和 SKU 后按同序锁技术配置，锁目标 Offer，检查旧指针及归属，再推进修订并写快照。报价编辑解析时拒绝非 FIXED，不进入旧折扣建议价推导；删除专为此次写入口折扣／实时价存在且已无调用的分支，保留历史读取及其他定价契约。最后统一 SKU 联动和定价重算，两处都移除 `requestOfferMaterialization`；确认无调用后只删除该商业任务登记方法，保留处理已登记任务的 handler 和技术触发。不得把独立 Timer 入口或 `CurrentSupplyEligibilityReader` 用于此写事务。

批量编排的关键替换，放在现有 `shelfService.lockSkus(skuIds)` 之后：

```java
var locked = publicationService.lockConnectorForCommercialSave(supplier, lines.getFirst().platformSkuCode());
for (DraftLine line : lines) {
    SupplierOfferDO offer = insertPublished(supplier, scopes, line, operatorId, now, coverage);
    publicationService.materializeCommercialSave(offer, supplier,
            skuMapper.selectById(offer.getPlatformSkuId()), locked, operatorId);
    offerNos.add(offer.getOfferNo());
}
shelfService.reconcileSkus(skuIds, true, operatorId);
notifyPricing(skuIds);
```

- [ ] **迁移过时测试意图并跑 GREEN。** 替换断言“缺技术仍保存”和“队列写入失败才回滚”的用例；技术 Timer 的重启、重试、死信、去重和迟到任务仍须通过真实连接器／库存／供应商变更或明确的旧记录夹具触发。断连改码用例改为先断言该次保存被拒绝，再单独覆盖合法旧绑定回收和 NULL 草稿不能释放。只测权限、评分、范围或编码的夹具补有效技术前置，不能绕过生产守卫。用 `rg -l 'createPublished\(|createDrafts\(|updateCommercial\('` 扫描已有供应链测试，逐一查剩余夹具；验证范围匹配、手动下架、供给退出及原定价回归，未改变的断言不要删除。

## 2. 管理端把拒绝原因留在当前操作里

**改动文件：** `src/views/supplier/manage/detail/ProductSelectDialog.vue`、`src/views/supplier/manage/detail/ProductList.vue`、`src/api/supplier/manage/index.ts`；只有需要保留批量行拒绝原因时在 `src/config/axios/service.ts` 加局部调用开关。新增 `tests/cooperative-offer-save.test.mjs`，沿用 `tests/project-list-pricing.test.mjs` 的 SFC/Node 驱动方式。

- [ ] **先测用户可见结果。** 用受控 API 数据验证新增失败时仍打开表单、保留报价、显示原因且不触发成功回调；单项改价同理。逐条改价用 A 成功、B 缺能力、C 白名单未启用的组合，断言已存 1 条、剩 2 条并分别显示原因，重试不再提交 A。再用系统异常响应确认界面沿用原追踪号提示，不把系统或网络故障当成已确定的业务拒绝。
- [ ] **更新当前两处弹窗和 API 注释。** 去掉“技术配置不阻止商业保存”及“默认 SUSPENDED、需正式发布”的过时说明，成功后无需额外操作，人工下架仍需手动上架。新增仅可选择本期可提交的固定价；编辑历史折扣／实时报价时仍显示现有模式和金额，不自动改成固定价或沿用旧数值，要求用户明确切换并填固定价。服务端仍是技术资格的唯一权威。
- [ ] **只为逐条改价保留业务拒绝信息。** 当前 Axios 会通知 `msg`，却把普通业务失败统一拒绝成字符串 `'error'`。仅由合作改价 API 为批量调用传递 `retainBusinessError`；在 Axios 普通业务拒绝分支沿用现有通知，再按此开关返回下列有类型的错误。`submitBatchPrice` 按 `row.offerNo` 保存 `kind === 'business'` 的 `message` 并在该行展示；无法确认的错误只提示“未确认保存结果，请核对后重试”，不自动重放。单项保存保留现有全局提示与追踪号，不修改登录、限频或其他 API 的拦截行为。

```typescript
if (config.retainBusinessError) {
  return Promise.reject({ kind: 'business' as const, code, message: msg })
}
return Promise.reject('error')
```

- [ ] **复跑前端验证并查看渲染。** 执行 `node --test tests/cooperative-offer-save.test.mjs`、`node --test tests/*.test.mjs`、`pnpm ts:check`、`pnpm build:dev`。本地渲染添加成功、缺配置的编辑表单、批量部分成功与已下架提示，查看截图并核对失败行可读、表单值保留、没有额外发布按钮。若类型检查存在基线故障，按当前分支已有未提交修改做对照，分别记录，不扩大修复范围。

## 3. 通过真实管理端入口证明首单不等待后台

**改动文件：** `test/interfaceapi/open/project/StandardProjectHttpClosureIntegrationTest.java`、`docs/集成测试.md` 的“合作商品保存即就绪”章节。复用该 HTTP 集成类的已关闭 Timer、Outbox 和目录扫表配置，以及已就绪项目和测试供应商。生产 `BuyerSelectionCatalogRequestCoordinator`、路由 Reader 和账号限频门禁默认不改。

- [ ] **同一真实栈验证修改前后。** 参照 `createBridgeDraft(false)` 的选品、定价和路由规则装配创建独立 AUTO 目录。该辅助方法当前直接造了 Offer/version，本场景不能用那部分种子：只准备真实技术配置与匹配供货范围，确认目录 DRAFT 且没有替代供给。用真实合作保存（管理端 HTTP，或测试上下文中的真实事务 Bean）提交报价。快照和版本指针必须在接单前已提交；随后通过 `adminHttp`、`ENTRY_PATH` 用新单号立即受理。不要调用 `materializeOffer`、项目目录手工刷新、Timer 消费或故障回补。检查 `receiptStatus == ACCEPTED`，按总单号联查 `sc_b_order`，目标 `offer_version_id`、`connector_version_id`、`inventory_source_id`、`supplier_settlement_unit_price` 必须与保存后的真实版本一致。
- [ ] **用同一夹具核对改价与门禁。** 第一单冻结 `9_000` 分后改价 `9_200` 分，项目分销结算价保持 `10_000` 分；第二个新单必须使用新版本和成本，第一单及永久报价不变。覆盖既有人工下架和项目独立拒绝；保留 `testDirectRechargeRejectedWhenMigrationGateNotReady`，以 `MOBILE` 请求核对限频门禁仍能拒绝。技术协调可另启真实任务验证，不能用它救活首单测试。
- [ ] **更新联调记录。** 把真实 MySQL 的 RED / GREEN、HTTP 响应与子单冻结值、前端检查、未执行项写入现有联调章节。分开列出受理成功和真实供应商执行：关闭后台消费时证明的是已成功建单，不能宣称供应商已充值或发货。

## 4. 运行门禁并确认发布边界

- [ ] **后端 RED / GREEN 定向验证。** 每次在后端仓用同一命令，RED 须出现业务断言差异而非装配或容器错误，GREEN 要求 `BUILD SUCCESS`、选择的用例真实执行。

```bash
mvn -B -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
  -Psupply-chain-integration \
  '-Dtest=SupplierCooperativeProductServiceTest,SupplierOfferPublicationListOnShelfTest,SupplyChainModuleArchitectureTest' \
  -Dsurefire.failIfNoSpecifiedTests=false \
  '-Dit.test=SupplierOfferLifecycleIntegrationTest,OfferListOnShelfIntegrationTest,SupplierExternalSkuErrorContractTest,StandardProjectHttpClosureIntegrationTest' verify
```

- [ ] **供应链交付验证。** 保留上述 `verify` 命令的模块和 profile，将 `-Dtest` 改为 `-Dtest=com.aifuli.module.supplychain.**.*Test,!**/*IntegrationTest,!**/*ContractTest`（整个参数加单引号）以运行供应链单元和架构门禁、跳过其他业务模块单测。保留已有 `-Dit.test` 列表并追加 `ConnectorPublicationIntegrationTest,SupplierAdminProfileIntegrationTest,SupplierExternalSkuConflictIntegrationTest,SupplierSupplyScopeMatchingIntegrationTest,SupplierOfferSalePriceIntegrationTest,OfferFulfillmentScoreIntegrationTest,BuyerSelectionCatalogRefreshIntegrationTest,ProjectStandardAcceptanceIntegrationTest,SkuShelfCommercialMigrationIntegrationTest,SupplyChainAdminMethodSecurityContractTest,SupplyChainAdminPermissionContractTest`。记录实际数量及失败，不将缺 Docker、历史故障或零用例误报为已通过。对两仓执行 `git diff --check`；核对无 DDL、生产配置或他人改动被纳入。
- [ ] **共享环境另行授权。** 本计划不执行上线。实施后建议先在授权的隔离环境联调，再申请协调发布前后端；旧后端在混跑时仍会接受未就绪报价，因此切换期间不要继续向旧写实例发送合作保存请求。回退不删新快照、不回写历史单，通过只读数据对照核验两版读取兼容；旧后端回退后将恢复异步保存语义，必须对运营明确说明。仁跃白名单、存量异常报价、生产手机号限频发布门禁，以及必要的新单验证单独审批，不借本变更调整。
