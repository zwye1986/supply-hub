# 订单路由 PRD—代码差距分析报告评审意见

- 评审日期：2026-11-09。
- 评审对象：`docs/superpowers/specs/2026-11-06-routing-prd-code-gap-analysis.md`，保留原文件，不直接改写原结论。
- 最新 PRD：`/Users/mac/Downloads/供应链中台管理系统一期产品需求文档（PRD）-4/供应链中台管理系统一期产品需求文档（PRD）.md`，同时查看路由概览附件 `图片和附件/image.png`。
- 后端基线：`dev-1106-routing-rules`，HEAD `d55c41e495d0ec327bac096ffbb963a05d238802`；与原报告声明的代码基点一致。
- 前端基线：`/Users/mac/codespace/supplychainhubweb`，HEAD `181e55145f2ef948ab57b792a41c7de3f4e6596e`。前端已有暂存文件 `tests/supply-config-retirement.test.mjs`，本次未修改。
- 范围：沿用原报告的虚拟卡券/直充范围；不将本次评审扩大为全 PRD 验收，不重新裁定原报告记载的历史业务范围。

## 1. 评审结论

**原报告可作为问题清单初稿，但不能原样作为开发排期或“已符合 PRD”的验收依据。**主要问题不是代码基点过期，而是漏查真实前端调用链、把字段模型等同于业务闭环，以及未区分 PRD 正文、历史裁定和既有设计决策。

| 评审编号 | 优先级 | 原报告位置 | 应修订的结论 |
| --- | --- | --- | --- |
| R1 | 高 | §4.3、§5 | 自动跨供应商降级是明确未实现的功能，不只是适配器重试语义待确认 |
| R2 | 高 | §4.1 综合得分 | “与公式逐项一致”不成立：价格分先取整会改变综合排序，已运行现有内核复现 |
| R3 | 高 | G5、§4.3 状态 | 路由记录已有页面聚合接口，但处理中尝试被计为失败；耗时已有字段但口径、精度不符历史基准 |
| R4 | 中 | G6 | 分销商回显已接真实 API；项目标签缺失，不能因此认定必须新增后端端点 |
| R5 | 高 | §4.1 供货上限 | 日配额能力存在，但合作商品“供货上限”配置没有接通日配额，不能称端到端一致 |
| R6 | 中 | G1、重复校验现状 | 不只是少商品维度；发布校验把供应商集合简化为候选数量，会误拦不同供应商范围 |
| R7 | 中 | G2、G7、§5 | 截断、七级范围已有明确设计背景；应记录“PRD/设计差异与待决策”，不能直接排期替换 |
| R8 | 中 | G4、G8、来源及一致项 | 名称前端已限 50；默认规则编辑边界前后端错位；部分要求只能按历史基准暂存 |

“高/中”表示对本报告指导开发和验收的影响，不表示已对生产事故、发生概率或业务损失作出评级。

## 2. 需求证据与资料限制

最新 Markdown 导出存在明显缺失：§8.13.3.1 基础信息、§8.13.3.2 路由模式、§8.11.6 的汇总字段与失败原因枚举等只剩标题或引导语。附件路由概览图也没有补出这些表格。

因此需要区分：

1. **最新正文可核实**：3 个拖拽优先级、综合公式与权重共享、重复校验列举的 5 项、分销商/项目路由标签、首家失败后顺次降级等。
2. **历史对照基准，最新导出无法完整复核**：路由名称唯一及 ≤50 字、同分选更新时间最新、0.1 秒耗时、超时 >3 秒、≥6 个月与冷归档、默认规则编辑细则、入口状态细则等。不能认定这些要求已取消，也不能不标来源就称为“最新 PRD 定稿”。导出中的“模板名称 ≤50”位于定价模板章节，不能代替路由规则名称的证据。
3. **原报告记载的用户裁定**：虚拟卡券/直充范围及性能指标不纳入本期等，本次沿用，不声称本次重新获得确认。
4. **现有设计已明确的决策**：七级范围、停用后回退、N₁/N₂ 暂缓等，须与 PRD 差异一起记录。

最新 PRD §8.13.4.2 本身还有冲突：a–f 列出单独分销商、项目、供应商维度，紧接着的“递进式匹配”却是五级组合。原报告只采用后一句，未披露前后冲突。单凭最新导出不能裁定必须删掉七级中的两级。

## 3. 详细发现

### R1：把明确缺失的跨候选降级列为“待确认”，会遗漏核心履约排期

**原报告：**第 95 行把自动降级描述为偏向 `FulfillmentCaseRetakeExecutionService` 的适配器层重试，需确认是否等价。

**最新 PRD：**§8.11.1 明确要求第 1 名库存不足、拒单后降级第 2 名，全部候选失败才终结；§8.13.3.4 算例也明确 B → A → C。

**实际代码：**

- [FulfillmentAcceptanceLifecycle.java:459–533](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/border/fulfillment/application/FulfillmentAcceptanceLifecycle.java#L459-L533)只为选中候选创建 B 单及 Operation；第 761–777 行初次尝试号为 1。
- [SupplierOrderLifecycle.java:1185–1251](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/border/fulfillment/application/SupplierOrderLifecycle.java#L1185-L1251)的普通拒绝处理直接推进 Request、B 单、总单失败并释放资金，没有自动创建下一供应商尝试。
- [FulfillmentCaseRetakeExecutionService.java:38–41](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/border/fulfillment/application/FulfillmentCaseRetakeExecutionService.java#L38-L41)是**原单人工取卡**，不是自动重路由。
- `SupplierOrderLifecycle.confirmTrustedRejectedAndContinue` 有显式指定已存在下一 Operation 的受控续履约能力，但未发现生产调用方；它不自动发现候选、不创建新路由。不能反过来说代码完全没有任何续履约能力。

**建议改为明确差距：**标准受理尚未实现按候选顺序自动创建后续供应商尝试、候选耗尽后再失败的编排。供应商原单重试、查单和人工取卡不等于跨候选降级。结果未知或可能已有副作用时不得直接换家，此边界必须专项设计，同时处理报价冻结、资金、配额和尝试记录归属；不能简单给下单加循环。

### R2：综合公式“完全一致”的判断漏掉整数截断造成的排序差异

**原报告：**第 71 行认定算法与公式逐项一致，以官方 B89>A75>C49 算例作为依据。

[SupplierRoutingEngine.java:82–99](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/routing/domain/SupplierRoutingEngine.java#L82-L99)先用整数除法计算价格分，再乘权重，并非按完整归一化分数加权。整体得分放大 100 倍不影响排序，但**加权前丢失价格小数**会影响排序。

使用当前源码编译路由 domain 类并通过 JShell 调用 `SupplierRoutingEngine.decide`，配置 COMPOSITE → STABLE → PRICE，权重稳定/价格/时效为 20/70/10：

| 候选 | 供应价（分） | 稳定性 | 时效性 | PRD 公式不提前取整 | 现实现折算到百分制 |
| --- | ---: | ---: | ---: | ---: | ---: |
| A | 101 | 51 | 50 | 85.13 | 84.5 |
| B | 100 | 50 | 50 | 85.00 | 85.0 |
| C | 1100 | 0 | 0 | 0.00 | 0.0 |

**实际运行结果：**内核顺序 `[B, A, C]`；按 PRD 完整公式应为 `[A, B, C]`。这不是单纯展示精度问题。官方整数算例即使一致也不足以证明普遍等价；且最新导出缺少算例输入表，无法仅凭其结果独立复算全部输入。

**建议：**从“一致项”移出，新增“综合评分精度/舍入口径差异”。先明确计算与舍入契约，再修订设计及回归用例，不在本次评审中擅改算法。

### R3：G5 漏查页面聚合契约，且漏掉处理中误判失败

原报告只列 `OrderAdminQueryService.getRoutingRecords`。它是路由轮次与候选资格审计；前端实际使用的是 [order API:295–299](file:///Users/mac/codespace/supplychainhubweb/src/api/order/index.ts#L295-L299) 的 `/supply-chain/order-views/{orderNo}/route-record`，进入 `OrderViewQueryService.routeRecord`，按实际 B 单汇总。

| 原报告子项 | 修订后的事实 |
| --- | --- |
| 无累计耗时字段 | 已有 `durationSec` 与页面展示；后端取“首轮 computedAt → 总单 completedAt”并 `getSeconds()` 整秒截断，前端 `toFixed(1)` 不能恢复 0.1 秒精度。应对齐统计口径及精度，而非从零补字段 |
| 无请求/响应报文 | 页面已有默认折叠和 Tab 展示，但后端 `request/response` 固定为空；系统另有安全摘要及加密结果证据，不能说只有 HTTP 状态/耗时/字节数。完整可读报文回放未闭环 |
| 失败原因未归一 | `OrderViewMappings.routeFailReason` 已映射 SUPPLIER_REJECT/API_TIMEOUT/API_ERROR 三类；库存不足与超价在尝试级尚不完整，RESULT_UNKNOWN 映射也不等于已按 >3 秒判定 |
| 无保留/归档 | 仓库内未见路由审计专用保留与冷归档实现；没有归档不等于现存记录不足六个月，部署环境及外部任务未核实 |

关键证据：[OrderViewQueryService.java:219–261](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/border/order/application/OrderViewQueryService.java#L219-L261)、[步骤与报文字段:473–490](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/border/order/application/OrderViewQueryService.java#L473-L490)、[耗时:918–933](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/border/order/application/OrderViewQueryService.java#L918-L933)、[OrderViewMappings.java:114–127](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/border/order/domain/OrderViewMappings.java#L114-L127)。

**应新增的明确缺口：**`routeRecord` 把所有非 SUCCEEDED 尝试均计入失败，汇总及步骤只有 SUCCESS/FAILED。一个仍在处理的 B 单已经会显示 FAILED 并增加失败次数。原报告第 94 行比较内部 `RoutingDecisionStatus`，没有抓到实际页面契约的问题。

候选记录数也不能当作尝试次数：未选中的合格候选保留 `ELIGIBLE_NOT_SELECTED`，并不代表实际向其下过单。路由记录必须区分资格淘汰、选中决策、供应商实际尝试及履约结果。

前端入口还允许 CLOSED，见 [constants.ts:148–149](file:///Users/mac/codespace/supplychainhubweb/src/views/supplier/order/utils/constants.ts#L148-L149)，与原报告所列入口基准不同；最新导出对应表格缺失，应保留待核实标记。

### R4：G6 将已存在的分销商页面误判为后端缺口

- 分销商详情已挂载路由配置标签。[RoutingConfig.vue:85–100](file:///Users/mac/codespace/supplychainhubweb/src/views/supplier/distribution/distributor/detail/RoutingConfig.vue#L85-L100)通过真实 `RoutingApi.getPage` 传当前 `distributorCodes` 和 ENABLED 查询，不是 mock。
- [RoutingRuleAdminQueryService.java:319–336](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/routing/application/RoutingRuleAdminQueryService.java#L319-L336)已支持分销商/项目范围与 ALL 的匹配。没有 BuyerAdminController 专用接口，不代表能力缺失。
- [项目详情:43–135](file:///Users/mac/codespace/supplychainhubweb/src/views/supplier/distribution/project/detail/index.vue#L43-L135)确实缺少路由配置标签。
- 分销商页直接展示整条规则的分销商名称集合，没有裁剪为当前分销商；若沿用原报告的此项历史展示细则，这是需要补记的局部差距。

**建议：**G6 改为“项目详情标签未接入；分销商标签已有真实查询，存在展示细则差异”。优先评估复用现有分页接口，不预设必须新增查询端点。

### R5：“供货上限一致”忽略了页面配置与日配额的口径断链

最新 PRD §8.13.1 明确路由供货上限来源于“供应商管理—合作商品—供货上限”。后端确有自然日配额，但这不等于合作商品配置已生效为日累计上限：

- [合作商品页面:1143–1148](file:///Users/mac/codespace/supplychainhubweb/src/views/supplier/manage/detail/ProductList.vue#L1143-L1148)提交 `maxQuantity`，经 `SupplierApi.updateOffer` 保存。
- [SupplierCooperativeProductService.java:208–216](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/tradecore/supply/application/SupplierCooperativeProductService.java#L208-L216)写入 Offer `draftMaxQuantity`，属于单笔数量范围。
- [路由日配额检查:427–440](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/routing/application/SupplierRoutingApplicationService.java#L427-L440)读另一张 `sc_supplier_sku_daily_quota` 的 `dailyLimit`，无配置行直接不限制累计配额。
- 在前端 API 与供应商页面中未找到 `daily-quotas`、`dailyLimit` 或 `dailyQuota` 接入。已有设计 §4 也明确区分日配额和 Offer `max_quantity`。

**建议：**将原“一致项”改为“引擎具备独立日配额能力，但 PRD 指定的合作商品配置入口与累计配额未形成端到端闭环”。先明确“供货上限”的周期和配置归属，不应直接把单笔字段改作日累计字段。

### R6：重复校验不仅缺商品维度，现有供应商维度也有语义压缩

原报告 G1 认为当前仅是从 5 维退为 4 维，仍不足以描述现状。

[RoutingPolicyPublicationService.java:405–461](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/routing/application/RoutingPolicyPublicationService.java#L405-L461)发布校验的 `scopeKey` 对供应商部分只拼接 `candidates.size()`，不使用供应商 ID/编码集合，也不包含 FIXED 主供应商。

在同一合法的四维全指定形状下，两条规则分销商、项目、商品类型相同，但供应商分别为 `[S1,S2]` 和 `[S3,S4]`，候选数量均为 2。按 PRD 所列维度不算完全相同；当前发布键却相同，将被当作重叠启用规则拒绝。FIXED 规则候选列表为空时，两个不同主供应商也没有进入该发布键。管理端保存最终经过该发布路径，不能仅看 CommandService 的四维键得出一致结论。

**建议：**G1 之外补记“保存/草稿/发布的范围重复口径不一致，发布未按供应商身份判重”。此处为静态代码路径结论，本次未在真实数据库提交上述组合，不声称已经完成 HTTP/数据库复现。

### R7：G2/G7 处置建议没有尊重既有设计和 PRD 内部冲突

- 最新 PRD §8.13.4.2 对排序明确标注“参考，具体看技术设计”，并未给出 N₁/N₂ 的值、配置来源、候选不足时行为或截断后的降级候选范围。
- [现有设计 §2、§6](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/docs/superpowers/specs/2026-09-24-standard-order-routing-execution-design.md#L7-L15)明确暂缓截断，沿用三级字典序比较。因此“未实现截断”是事实，但不是可跳过决策、直接动工的明确缺陷。
- 同份设计 §2/§3 明确七级范围。Git 历史中 `0c18dd2e` 为“支持分销商与项目通用路由范围”，`c64e290c` 为“支持分销商+项目+商品类型细粒度路由范围”，不是偶然多写两个枚举。
- 当前停用规则会先跳过，再继续匹配其他启用规则和全局默认；并非“遇到停用规则就立即失败”。只有没有启用规则命中才 NO_MATCHED_RULE，见 `SupplierRoutingApplicationService.selectMatchedRule` 第 244–278 行。

**建议：**G2 改为“排序算法待决策/设计暂缓项”；G7 改为“PRD 自身层级不一致，现有七级有明确设计背景，需决定是否修订既有决策”。将“规则未启用 → 失败”的一致项写成精确的停用回退语义。未经确认，不删除已有层级、不擅选 N 值。

G1 的“适用商品”在重复校验正文中有明确列举，但 SKU/SPU 颗粒度、ALL/指定及其与匹配层级关系尚未明确。应把“商品范围缺失”与“必须新增商品匹配层级”分开；新增字段不必然意味着新增 tier。

### R8：名称、默认规则与若干“一致项”应修正证据边界

1. **G4：**[RuleForm.vue:10–17](file:///Users/mac/codespace/supplychainhubweb/src/views/supplier/routing/rule/RuleForm.vue#L10-L17)已限制名称 50 字，后端 `RoutingRuleSaveSupport.NAME_MAX_LENGTH` 和 `RoutingRuleSaveReqVO.@Size` 均为 128。应写“前后端长度约束不一致”，不是还需新增前端约束，更不是单行修改。路由名称的最新 PRD 表格及存量超长名称未核实。
2. **G8：**同一前端表单对 protectedRule 仅禁用名称，却允许操作范围/模式；[后端保护检查:449–459](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/routing/application/RoutingRuleAdminCommandService.java#L449-L459)反而禁止改范围与模式，不锁名称。这是已经存在的前后端边界错位，应与“产品最终允许编辑什么”分开记录。“仅可编辑”也不能直接推导为所有字段均可编辑。
3. **评分双入口：**商品侧不只是读取。[ProductAdminController.java:374–399](file:///Users/mac/codespace/supply-hub-dev-1106-routing-rules/aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/interfaceapi/admin/ProductAdminController.java#L374-L399)及前端 `FulfillmentScoreDialog.vue` 均有真实查询/保存，双方复用 Offer 评分单一数据源。应保留核心一致判断、修正代码地图，不能扩大为两张已打开页面自动实时刷新已验收。
4. **3 个优先级拖拽：**前端 `vuedraggable` 与真实保存序列化均已存在，可补充前端证据保留一致判断；静态存在不等于已做浏览器交互验收。
5. **1:N 与编号：**数据模型具备多 B 单及平台、分销商、供应商编号字段，但 `attemptBOrderId` 只是候选审计到内部 B 单的关联，不能单独证明三种业务编号映射和自动多次尝试均完成。当前数量恒为 1 的范围也不应扩张成必须补拆单。
6. **状态同步：**已有可信供应商事实驱动平台状态的生命周期联动，但不是状态原样镜像；如供应商成功但缺卡可进入人工处理，供应商取消可投影为平台失败。静态代码未验证“实时”时延 SLA，应限定表述。

## 4. 对原 G1—G8 的建议重分类

| 项目 | 建议结论 | 下一步 |
| --- | --- | --- |
| G1 适用商品 | 商品范围字段确实缺失；颗粒度、组合规则、匹配优先级待明确；另有 R6 判重问题 | 明确契约后设计，不预设一定增 tier |
| G2 逐轮截断 | 尚未实现，但属既有设计明确暂缓项，最新 PRD 允许参考技术设计 | 先决定是否替换字典序；明确 N 值和降级候选池 |
| G3 更新时间兜底 | 当前确非更新时间裁决，但最新导出无法复核该要求；“更新时间”具体实体也未明确 | 保留历史差异标记，确认供应商/Offer/评分哪个时间 |
| G4 名称 50 | 前端已 50、后端 128；不是前端整体缺失或单行修补 | 核验规则名称原表、DTO/服务及历史数据兼容性 |
| G5 路由记录 | 部分已实现，漏掉当前契约及处理中误判；耗时/报文/映射/归档分层描述 | 优先准确的状态、尝试计数与耗时口径；报文遵守既有信息保护规则 |
| G6 详情回显 | 分销商已接真实查询；项目缺标签；有局部展示差异 | 复用现有查询能力评估接入，不预设新增端点 |
| G7 匹配层级 | PRD 前后不一致；七级具有设计和提交历史依据 | 确认是否更改既有业务决策 |
| G8 默认规则 | 产品编辑契约待核验；前后端保护字段错位是明确事实 | 分开记录契约决策与前端对齐工作 |

原报告应新增或提升的明确差距：**自动跨候选降级、综合评分精度、路由记录处理中误判、日配额配置闭环、供应商范围判重语义**。删除“§4.2 为全部缺口”的绝对措辞；本次也不声称已经穷尽全 PRD 所有缺口。

## 5. 验证方式与交付状态

- 已阅读最新 PRD 正文和路由概览图片、报告全部内容、相关前后端实现、已有详细设计及关键提交历史。
- 已用 `javac` 编译现有纯 domain 源码，在 JShell 运行 R2 的非对称价格/评分样例，实际观察到选中 B 而非完整公式的 A；临时编译目录已删除。
- 自动降级、配置/查询契约、重复校验等结论来自静态调用链核查；阅读了相关已有测试，但**未运行 Maven、前端测试、浏览器或真实数据库联调**，不宣称这些测试通过或问题已在线复现。
- 未核查生产数据、外部归档任务、同步时延和存量超长名称。导出缺失表格对应需求仍需原表补证。
- 本次只新增此评审记录；未修改原分析报告、业务实现、测试、数据库或前端文件；未提交、未推送。
