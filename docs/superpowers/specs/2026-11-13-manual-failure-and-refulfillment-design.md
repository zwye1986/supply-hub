# 人工失败与重新履约实现方案

> 日期：2026-11-13。状态：用户已确认新供应商单号方案；后端任务1—6已实现，最终定向43项单测／架构及99项集成／契约全部通过。完整server首轮2684项默认单测通过，1317项集成／契约中6项迁移旧计数失败已修正并定向复验，另1项电影能力存量失败在未修改HEAD复现；API另有既有映射失败，未宣称全量绿。前端曾完成实现和离线验证，但工作区18:01发生reset后已无本轮改动，恢复待用户确认；不能宣称当前前后端闭环完成。未提交、推送、部署或操作真实订单。
> 本次业务要求：人工处置以运营线下核实为依据，允许直接确认失败；同时支持同供应商原参数重新履约和按路由规则重新履约。
> 本方案确定的新人工操作语义取代旧人工处置设计中与上述业务要求冲突的限制；自动履约的在线证据判定规则不随之放宽。实施任务见 `docs/superpowers/plans/2026-11-13-manual-failure-and-refulfillment.md`。

## 1. 推荐同一平台订单新增供应商尝试

推荐在订单详情提供三个明确动作：**人工确认失败、原供应商重新履约、重新路由履约**。运营提交即声明已完成原尝试的线下核实，不要求系统先查供应商，不要求四次7014、退款状态证明或五分钟内的核实动作。

人工状态本身仍只是待处置状态，不自动判失败；授权运营提交命令才形成有责任人的人工结论。必须记录操作人、必填原因、操作前后状态和资金结果，不能只有应用日志。

本次按当前问题涉及的标准商品 CARD、quantity=1 设计，复用其 BOrder 和履约请求模型，不扩展电影、点餐、到店购等独立流程。重新履约指重新采购，不是已有供应商订单的 QUERY、CONFIRM 或 TAKE；现有原单取卡能力继续保留。

| 方案 | 取舍 |
| --- | --- |
| **推荐：平台订单／Request不变，新增BOrder和Operation** | 客户订单身份、报价、结算方和预留不变；每次采购身份和结果可独立追溯，适配已有attemptNo与activeBOrderId |
| 原地重置旧Operation／BOrder | 会混淆旧调用、恢复预算、外部单号和迟到回调，不采用 |
| 再走一次订单受理 | 会碰永久受理键、报价消费和资金幂等，或产生重复平台单；本需求不需要，不采用 |

### 1.1 已确认使用新供应商单号

**用户已确认：“使用新供应商单号”。“上次参数”指业务参数相同，供应商请求单号除外：新建BOrder、新billno/outOrderSn，从PLACE开始重新履约。** 商品、数量、履约目标、原供给版本和连接器版本沿用；认证token、签名、时间戳按协议重新生成。

复用原billno属于“恢复原供应商订单”，不是本次重新采购：供应商幂等可能返回原失败／成功单，现有`uk_sc_b_order_billno(supplier_id,billno)`也禁止两条BOrder复用该号。原单核实／取卡继续沿旧BOrder操作，不与新尝试混用。

以下设计与实施计划均使用已确认的新单号语义，不再重复征求这一业务选择。

## 2. 当前代码已有结构，但没有通用人工重新履约入口

以下后端路径相对`aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/`。

| 当前实现 | 已核实行为与改造意义 |
| --- | --- |
| `interfaceapi/admin/FulfillmentCaseAdminController.java` | 已有Case／action查询、verify、confirm-failure、retry-take；没有本次两种重新采购接口 |
| `border/fulfillment/application/FulfillmentCaseAdminService.java` | 现confirmFailure绑定verifyActionNo、最近核实及加密供应商证据；不适合仅删除前端按钮限制 |
| `border/fulfillment/application/SupplierOrderLifecycle.java` | closeHuashengTrustedFailure再次核验供应商历史证据，随后同事务更新Operation、BOrder、Request、平台单及释放资金；自动流程也调用它，不能全局删除其证据检查 |
| `border/fulfillment/application/FulfillmentAcceptanceLifecycle.java` | 首次受理负责路由、创建BOrder／Operation／华昇checkpoint、预留和Outbox；createBOrder、persistRouting等目前固定attemptNo／roundSequence=1 |
| `border/fulfillment/dal/dataobject/BOrderDO.java` | 已有attemptNo、供应商／Offer／连接器版本、billno、activeFlag；DDL已有请求内尝试序号和唯一活动尝试约束 |
| `border/fulfillment/dal/dataobject/FulfillmentRequestDO.java` | 已有activeBOrderId、aggregateVersion、冻结履约目标、settlementBuyerId，适合保持请求不变切换尝试 |
| `routing/application/SupplierRoutingApplicationService.java` | 使用当前已发布路由规则及候选，包含价格、供应商状态、动态供给与每日配额等筛选 |
| `tradecore/catalog/application/CurrentSupplyEligibilityReader.java` | 首次受理通过readProject获取当前资格及路由快照，经济资格使用订单冻结分销结算价 |
| `tradecore/account/application/FundReservationService.java` | 预留按CARD_ORDER＋requestNo定位；已释放预留不能直接commit，同引用freeze只做既有预留幂等，不会重新冻结 |
| `border/fulfillment/application/huashengflow/HuashengFulfillmentLifecycle.java` | 处理回调、人工态、终态矛盾；旧尝试与新尝试共用Request时须明确结果隔离 |

`SupplierOrderLifecycle.confirmTrustedRejectedAndContinue`已经存在保留预留、切换尝试的局部模式，但当前资格针对直充SEND／SEND_KM，且需要预先存在下一操作；不能直接用于华昇重新采购。

前端以实际仓库`/Users/mac/codespace/supplychainhubweb`为准：`FailureClosurePanel.vue`已有原因输入、核实和确认失败；`src/api/order/failure-closure.ts`没有本次重新履约API。平台和供应商详情均嵌入此面板。后端`OrderFailureViewQuery.read`还会过滤BOrder=SUCCEEDED，需避免平台仍人工但供应商记录成功时没有人工入口。

## 3. 三个动作共享人工结论，但资金结果不同

| 项目 | 人工确认失败 | 原供应商重新履约 | 重新路由履约 |
| --- | --- | --- | --- |
| 原尝试 | 以人工结论结束，失效旧执行资格 | 同左，保留全部原始供应商观察 | 同左，保留全部原始供应商观察 |
| 平台订单／Request | FAILED／CARD_FAILED | MANUAL → PROCESSING／FULFILLING | 同左 |
| 下一BOrder | 不创建 | 新增，attemptNo递增，同一供应商 | 新增，attemptNo递增，当前规则选中的供应商 |
| 供应商请求号 | 不变 | 新billno | 新billno |
| 路由 | 不执行 | 不执行，不隐式换供 | 新路由轮次，保存完整候选与选择依据 |
| 原资金预留 | 释放剩余冻结 | 保持冻结，不释放、不重新冻结 | 同左 |
| 旧Case | 本事务记人工结论并结案 | 新尝试建好后记重新履约并结案 | 路由成功且新尝试建好后才结案 |
| 后续采购执行 | 无 | 提交后通过现有Outbox／Timer执行完整流程 | 同左 |

**重新履约必须从人工态直接发起，不能先点击失败释放资金，再把订单改回处理中。** 本次不开放已失败、成功、取消平台单的终态复活；如果业务后续要求失败后重履约，需要另定重新冻结及对外终态变更契约。

### 3.1 取消在线证明，保留实际状态与资金一致性

保留权限、真实ADMIN身份、当前平台／Request仍为人工、当前尝试归属、版本／代次、命令幂等、事务和唯一活动尝试。这些处理实际存在的并发执行与重复提交，不再作为供应商失败事实的证明。

正常人工入口不回退已经本地交付的客户权益，不把已经扣款解释成仍冻结并释放。平台已成功、已有可交付／已交付资产或本地资金已提交的情况，不属于单纯人工失败释放，应返回明确资金／交付冲突；不自动退款、不删除卡资产、不伪造释放成功。

允许平台仍人工、尚无本地交付，但历史供应商观察为SUCCESS或isTake=Y的单由运营线下结论处理：不再因这些在线历史单独阻止操作；原观察、checkpoint、密文及调用记录完整保留。BOrder若被人工结束为FAILED，必须使用独立`MANUAL_CONFIRMED_FAILURE`原因标明“人工履约处置结论”，不能伪造供应商返回FAILED、退款成功或未建单证据。

隔离资产或pendingAssetPayload仍作为不可交付的原尝试证据保留，不自动转给新尝试；查询与资产交付入口不得因重新履约把旧证据重新交付。原BOrder／Operation的终结原因、页面供应商观察及人工结论分开展示。

这明确改变旧设计“历史供应商成功永远阻止人工失败”的策略：人工结论可以覆盖本地处置结果，但不能擦除供应商事实，也不等于供应商已退款或核账。

## 4. 人工失败在一个本地事务中完成

新增独立人工命令`OFFLINE_CONFIRM_FAILURE`，不将它伪装成自动可信失败。建议接口`POST /supply-chain/fulfillment-cases/{caseNo}/manual-failure`；旧证据式confirm-failure保留兼容，自动策略不变。

请求沿用actionNo、expectedCaseVersion、expectedGeneration、必填reason，不需要verifyActionNo。由按钮确认明确告知“本人已线下核实原尝试失败，确认终结订单并释放剩余冻结”。不要求上传附件、二人审批或强制在线查单。

事务顺序：

1. 先校验权限并命中actionNo幂等；同号同参数返回原结果，同号异参数拒绝。按既有聚合锁顺序取得Request、平台单、关联BOrder／Operation，再锁Case与action。
2. 复核仍为人工及操作的当前尝试，资金经`FundReservationService`取得锁定快照；不解密旧checkpoint作为人工失败前置证明。
3. 在同事务结束原尝试及未完成操作、推进旧executionGeneration，清理有效活动引用／标记，使旧Timer和permit不再能执行。保存原始结果，人工终结另有来源及原因，不生成假供应商调用记录。
4. Request和平台单失败；写订单状态流水，增加detailVersion；经`releaseByReference`释放本单剩余预留。
5. Case记真实operatorId、处理方式、原因、resolvedAt并结案；action写完成结果和前后快照。同事务任一步失败，订单、资金及持久审计均回滚。
6. 事务提交后输出业务完成日志；返回实际释放金额和最终状态。命令成功不代表外部供应商资金已核账。

不要给`closeHuashengTrustedFailure`增加一个默认可绕过所有验证的boolean开关。人工终结作为显式生命周期入口；与自动失败确有重复的状态写入／资金事务片段可以在同一所属类内复用，但保持两种结论来源清晰，不为单次透传建立新框架。

## 5. 两种重新履约仅在新尝试准备上分叉

建议一个接口`POST /supply-chain/fulfillment-cases/{caseNo}/refulfill`，mode限定`SAME_SUPPLIER`和`REROUTE`；请求同样带actionNo、版本、代次与必填reason。两模式分别鉴权，使用独立命令类型`REFULFILL_SAME_SUPPLIER`、`REFULFILL_REROUTE`。

### 5.1 同供应商沿用冻结业务参数

从原BOrder和原始PLACE checkpoint读取供应商、Offer版本、连接器版本、商品、数量、expireTime、outMobile、notifyUrl和原履约目标，不读取当前路由规则，也不通过当前商品配置悄然替换原业务参数。

新建BOrder、billno、Operation及绑定新身份的checkpoint；复制业务参数时仅替换outOrderSn，清空旧orderSn／供应商观察／pending资产／恢复进度／未建单候选。重新加密并计算新AAD、摘要及幂等键，不能直接复制旧checkpoint密文。

实际出站Ticket的商品、数量、expireTime、outMobile与notifyUrl均以已解密并验证绑定的checkpoint PLACE参数为准，不再从连接器extraParameters或供给商品覆盖这些业务值；凭据、地址及超时仍按冻结连接器版本解析。审计parameterDigest复用checkpoint规范化PLACE摘要，不以身份配置摘要冒充业务参数摘要。

新尝试拥有自己的正常自动履约预算；旧尝试的计数和记录不清零。供应商账号仍按原冻结连接器身份解析，认证刷新照常进行，不硬编码或复制失效token。原快照无法读取或能力不能执行时明确失败，旧单继续人工，不自动改用最新供给或别家供应商。

“不路由”表示不匹配规则、不排序、不选其他供应商；不取消协议、必需配置、资产去重及实际资金约束。不额外新增人工次数上限或核实等待期。当前路由规则的价格／候选限制不用于重新选择该模式；原购买流程已有价格处理继续沿用。

不伪造一个由当前规则选中的路由轮次；通过action的源／目标尝试关联与参数摘要记录固定供应商来源。

### 5.2 按当前路由规则重新选择

以原平台SKU、数量、项目、分销商、履约类型及数据库当前时间构造路由输入；使用**原订单冻结分销结算价**作为成本约束，不能用项目最新涨价给旧单扩大采购预算，也不重新报价或改客户应付金额。

沿用当前资格读取与路由应用服务，按当前发布规则、当前候选与供给事实选一次，允许规则再次选中原供应商；本次不额外增加排除上次供应商的策略。选中后冻结新Offer／连接器／库存来源及采购预期金额，履约目标仍为原目标。

新增SupplierRoutingRound，roundSequence在聚合锁下递增，主体仍为全局orderNo；保存本次规则版本、完整候选、排序／淘汰原因和选中记录，关联新BOrder。没有合格候选时，不结束原尝试、不结旧Case、不切平台状态、不释放资金，记录本次动作与失败原因。

本次动作只发起一个新尝试，不顺带实现“新供应商失败后自动遍历所有候选”；新尝试继续现有自动流程，之后再人工处置。

### 5.3 建立新尝试与切换活动引用原子提交

准备和落库在同一本地事务完成：保存人工命令，验证新参数／路由可用，再结束原尝试并清activeFlag，插入新BOrder和Operation，切换Request.activeBOrderId及aggregateVersion，推进平台PROCESSING并清除旧completedAt，更新展示供应商和状态流水，写Outbox／必要Timer，结旧Case。

重新履约**不调用freeze／release，不重新执行受理回执、限购消费、报价消费或客户支付**；必须仍持有归属原结算方的完整原预留。新成功流程继续按原requestNo扣款，失败按现有规则释放。

新Outbox、人工审计和切换事务一同提交；外呼在提交后进行，不在数据库事务内调用供应商。action完成表示“已创建并提交新的履约尝试”，最终订单结果通过平台单／新BOrder展示，不能把action=SUCCEEDED显示为采购成功。

构造复用边界：首次受理所属`FulfillmentAcceptanceLifecycle`中的BOrder、初始Operation/checkpoint、路由留证及准备watchdog构造改为同包复用，仅接受所需业务值，不要求伪造`PreparedAcceptance`；不调用受理回执、报价或资金流程。尝试序号、路由轮次使用独立入参，由各自持锁调用者决定。新billno由既有`OrderNoAllocationService`在实际事务外分配一个全局号码（单号用途`ORDER_ONLY`返回的`orderNo`值用于供应商请求号，不创建新的平台单）；命中action重放不分配新号。编号服务故障不降级ULID／BILL_，也不在持锁事务内取号。

## 6. 每日配额及旧回调是必要配套，不是额外审批

### 6.1 配额不能继续只依赖平台订单的创建日期

当前`SupplyChainOrderMapper.sumReservedSupplierSkuQuantity`和对应XML按平台订单的display_supplier_id、created_at及订单状态统计。重新履约会出现同供应商把本单算两次、换供归属不对，以及昨天订单今天重新采购漏算今天配额的问题。

建议将供应商日配额的权威计数调整为**供应商尝试事实**：关联Request的SKU，以BOrder.createdAt划分采购尝试的自然日，统计活动尝试或成功尝试，结束为失败／取消的旧尝试不再占用；同一尝试用一个谓词计一次，不能把active与success重复相加。保持原来成功后退款仍算用量的规则。

重新履约资格检查仅排除即将在同事务结束的源BOrder，随后插入新尝试；其他订单的占用不能被排除。配额检查、结束旧尝试、插入新尝试必须在同一SKU锁保护的事务内完成。SAME_SUPPLIER只校验该供应商配额，不调用路由选择；REROUTE按规则筛选候选。

复用首次受理的SKU锁序，并与现有聚合锁顺序对齐：需要SKU时必须先取得SKU锁，再取得聚合及资金锁，不在已持有聚合锁后反向获取SKU。结果回调仍保持现有不拿SKU锁的顺序。跨自然日以供应链数据库Asia/Shanghai时间计算；查询及索引应在真实MySQL用代表数据验证，不能只改displaySupplierId而宣称配额正确。

### 6.2 旧尝试绝不能更新共享Request和原预留

原供应商回调按supplierId＋connectorVersionId＋billno定位BOrder，新billno使旧单和新单身份分离。但它们共用Request，因此仅新增BOrder还不够。

在执行认领、异步结果应用、回调及资金成功／失败入口核对**当前有效BOrder身份及代次**。已被人工结束／替换的旧尝试不能推动Request／平台成功失败，不能释放新尝试仍在使用的原预留，也不能交付旧卡。

旧回调仍经验证、Inbox防重并留存观察；与人工结论矛盾的成功／资产走原尝试终态矛盾Case和隔离证据，不覆盖人工动作，不反转平台单，不自动扣款或释放。不能简单丢弃整个旧回调，也不能让旧Case触发的操作作用到当前新尝试。

迟到出站结果的调用证据绑定原permit的executionGeneration，不能记成切换后新代次。相同permit和端点的结果应用重放复用已保存事实，不把一次物理调用计成多次查询；回调和人工查询仍沿各自原有身份留证。旧尝试的未完成操作、Case、checkpoint只能按原尝试留证，不重新取得共享Request的处置资格。

## 7. 审计复用现有表，不依赖日志文件保留期

扩展`sc_fulfillment_case_action`，不新建通用审批或工作流系统：

- 已有actionNo／actorId／requestFingerprint／requestReason／版本代次继续使用。人工失败也必须持久化reason，不能只把原因拼到终结说明。
- 增加目标BOrder／Operation关联，原bOrderId／operationNo保留源身份。重路由记录目标轮次；同供应商记录冻结参数摘要，不保存明文卡密或认证材料。
- 使用有schema版本的处置快照记录原／新平台、Request、BOrder和Operation状态，预留编号及前后冻结／扣款／释放金额，结论来源OFFLINE、完成时间、结果或稳定失败原因。金额为分；操作人取登录态，不接受客户端operatorId。
- 持久审计与本地状态／资金变更同事务提交。查询接口补动作历史分页，按时间及唯一ID确定性排序，不能只返回latestAction覆盖历史处理记录。
- 业务日志记录actionNo、caseNo、orderNo、源／目标BOrder、mode、actorId、状态、资金影响和traceId；提交后记录成功。后台执行使用自己的traceId／executionId，以originTraceId及actionNo关联来源。

按全系统日志规范保留异常因果、单边界记录终结堆栈，沿用现有敏感信息保护，不输出完整履约目标、密钥、token或卡密。

新增前向Liquibase迁移，扩展命令类型CHECK、verifyActionNo引用条件和新审计字段，不能修改已执行的066／071脚本。旧数据不回填成已完成人工线下核实，旧action和加密证据继续可读。

Case的resolution_action同步允许三种新命令类型，继续要求已结案时具备真实operator_id、resolved_at及空活动标记；不能把线下确认伪装为旧证据式CONFIRM_FAILURE，也不能删除原结案约束。合并保留已推送的 `074-manual-failure-and-refulfillment` 的完整 ID、作者、changelog 路径和 SQL 内容。央视频 `074-yangshipin-scenic-ticket` 使用独立完整 ID，两者可共存。

首次受理沿用事务外三号批次。重新采购在事务外使用同一号池分配独立的 billno 和 `BO_` 尝试号，沿用原平台订单号；锁内计算递增的尝试序号。ActionNo 重放沿用已持久化的目标尝试。

## 8. 前端仍在订单详情操作

沿用平台订单／供应商订单详情，使用同一人工处置组件，不新增独立人工工作台。

- 人工确认失败：填原因、展示本次释放金额、一次强确认后提交；无需先核实。
- 原供应商重新履约：展示原供应商、原商品／版本、数量、新采购提示及“继续占用原冻结资金”，填原因后确认。
- 重新路由履约：明确“按当前规则选择，可能仍选原供应商”，展示原冻结结算金额；实际服务端结果返回选中供应商及新尝试编号，无候选时展示原因并保留人工态。
- 原单核实／原单取卡保持独立，不与重新采购合成“重试”按钮。
- 后端按平台人工和当前尝试提供canManualFail、canRefulfillSameSupplier、canRefulfillReroute及稳定不可执行原因；不再仅按BOrder=MANUAL或最近verify显示人工按钮。
- Case详情同时返回源尝试冻结引用`sourceSupplierId`、`sourceOfferId`、`sourceOfferVersionId`、`sourceConnectorVersionId`、`quantity`及平台单原冻结`buyerSettlementAmount`（分），供确认框核对，不解密展示履约目标。动作结果返回`targetSupplierId`，与目标尝试链接一起明确本次供应商；ID不可冒充名称。
- 处理历史同时显示线下人工结论、在线供应商观察、资金结果与新尝试链接；刷新／网络未知沿用原actionNo重放，切单保留现有页面代次隔离。

新增三项独立操作权限，查询权限复用。菜单／权限部署SQL只向system库通过既有部署流程写入，供应链进程不跨库查用户；controller每个HTTP映射保留PreAuthorize。

## 9. 实施顺序和验收

第1.1节语义已确认。实施前先同步旧详细设计冲突章节与`docs/集成测试.md`，依配套实施计划按以下顺序完成；此次“细化实施计划”不代表已授权执行真实订单、共享库写入或部署：

| 顺序 | 主要代码归属 | 验收重点 |
| --- | --- | --- |
| 1 | CaseAdminService、Controller、SupplierOrderLifecycle、action迁移 | 原PLACE网络失败／7014但无在线核实动作，可人工失败；审计和释放原子完成；自动失败判据不变 |
| 2 | 履约application内新增重新履约编排；复用AcceptanceLifecycle真正共享的尝试／checkpoint／派发准备逻辑 | SAME_SUPPLIER绝不调用路由；冻结参数保持，新交易号和新AAD；旧密文、预算和证据不修改 |
| 3 | 当前资格读取、路由轮次持久化、配额统计、Request切换 | 使用当前规则与原冻结价；无候选不动原单；换供／同供／跨天配额正确 |
| 4 | 华昇执行认领／结果／回调、共同资金生命周期 | 旧回调与Timer不能影响新尝试；旧成功资产保留但不交付、不动账 |
| 5 | 真实前端仓库的API、FailureClosurePanel、订单详情和历史列表 | 三操作权限／原因／强确认／异步状态／切单隔离及代表页面渲染检查 |

优先扩展`FulfillmentCaseIntegrationTest`、`FulfillmentCaseAdminContractTest`、`HuashengRecoveryIntegrationTest`、现有路由／资金集成测试及前端相关测试，不按内部方法机械拆测试。

必须覆盖能区分错误实现的情形：

1. 无初始明确拒绝、无verifyActionNo、历史供应商成功但本地未交付的人工单均能使用线下结论；人工失败不调用供应商，不伪造供应商证据。
2. 20.02元原冻结失败后只释放一次；已扣款／可交付资产不能伪装释放；审计失败或账本失败整笔回滚。
3. 相同actionNo重放不重复创建新尝试；两个不同actionNo并发处理同一原版本只能一个成功；失败与重新履约并发不能既释放又提交新采购。
4. 同供应商模式在当前路由已换供应商、商品最新参数已变化时仍沿原冻结业务参数，新billno不同；重路由模式应能选中当前另一供应商，但买方结算金额不变。
5. 重路由成本高于旧冻结分销结算价却低于最新涨价时仍按旧价拒绝；无候选、原参数无法解密、Outbox写入失败均保留原人工状态和预留。
6. 同供配额临界值不重复算源尝试；换供后归属正确；昨天平台订单今天重履约计入今天；并发新受理与人工重履约不越配额。
7. 旧PLACE／TAKE结果、旧成功／失败回调、旧Timer分别在切换前后到达，不改变新单状态或资金；旧资产证据可追溯。
8. 新尝试成功只扣原预留一次；新尝试失败按正常流程释放；再次进入人工时创建新尝试自己的Case，旧已结Case不能操作它。

运行供应链适用单测、契约、架构门禁及`supply-chain-integration`真实MySQL／Liquibase／事务测试，前端按其既有命令执行测试、类型检查和构建并检查渲染。重点遵守`SupplyChainModuleArchitectureTest`：资金只能经account应用服务，routing.domain不引入Spring／MyBatis，供应链不跨库。

实施进度与逐项证据见配套计划及`docs/集成测试.md`本功能节。后端已提供新人工失败、两种重新采购、历史查询和独立权限；前端已按用户授权恢复并复验，89项Node测试及构建通过，54项既有类型错误保留。前后端实现已提交并推送。2026-11-14补齐首次受理前后对照、冻结价与跨入口配额组合，本轮定向门禁73项单测／架构和106项集成／契约全部通过，不累计历次重叠测试数；本轮测试与文档尚未提交、推送。完整供应链门禁仍有已核实存量失败，真实登录／HTTP／供应商与日志实机联调未验收。未部署，也未修改两笔真实订单。
