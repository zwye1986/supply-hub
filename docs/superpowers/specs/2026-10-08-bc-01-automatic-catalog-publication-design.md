# BC-01：真实分销定价驱动自动目录发布

日期：2026-10-08；2026-10-09开始执行。状态：`BC01_IMPLEMENTATION_IN_PROGRESS`。

用户已对“小范围可靠异步发布”方案回复「确认」，随后明确「开始实施」，只按本规格／计划执行；不是后续业务片、真实联调或部署授权。不委派代理，不暂存／提交／推送，不访问真实业务库或供应商。基线 HEAD 为 `1e6b414ebdd1b1d1947f14bafa307f1dcb6b2039`，NF-02 未提交成果按当前工作区字节保留；不覆盖原 `docs/research/`。

## 1. 可验收结果与范围

交付路径：真实页面选品／保存分销价格 → 原事务持久刷新请求 → 真实目录消费者检查当前价格和供给 → AUTO 商业发布／安全投影 → 分销商品页面显示结果与未就绪原因。

包含初始化、行内改价、平台定价重建形成的真实分销版本，以及分销商品移除和主动重新评估。商业版本来源必须为真实 READY 的 `BuyerSkuPricingVersion.distributionPriceCents`，不得回退 L1／L2 展示金额，不得使用项目价格替代买家级目录价。

本片不完成订单首冻前协调、最终 HTTP 当前资格、冻结回放补正、华昇 metadata／executor／资产／资金接线。供给读取器供下一片复用，但本片不改变 HTTP／RPC 受理契约。成功自动发布不等于当前 HTTP 已能完成首单。

暂不接全部供应商／连接器／路由／主数据广播，不做范围分页展开、周期巡检或每目录 Timer。先补供给再选品／保存价格可自动发布；后补供给可点击“重新评估”。原同步定价依赖事件若已经产生新分销版本，仍触发刷新，但不能据此宣称全部供给变化已覆盖。投影到期按读侧显示 UNKNOWN，不伪称自动恢复；没有 Timer 的 `nextEvaluateAt` 只表示必须重新评估的期限，不表示已调度任务。

## 2. 实际源码与选择

- 前端使用 `/Users/mac/codespace/supplychainhubweb`。`src/api/supplier/distribution/index.ts` 的选品 POST 和定价 PUT 均为真实接口；`ProductSelectDialog.vue`、`ProductList.vue` 是实际调用者。
- `BuyerProductSelectionBatchTransactionalWorker.executeBatch` 在一个事务内创建／复活 BPD、初始化并可覆盖价格、确保 DRAFT 身份；不得在定价锁链中同步调用 LST 发布。
- `GenericBatchPricingService.publishBuyer` 是所有新分销版本的共同写点；其后仍有项目重建及下一行锁，不是 flush 收尾。
- `OutboxEventRepository.appendLocalIdempotent`、collector 生产 Outbox 槽当前失败关闭。BC-01 必须以具体生产 Schema 接通，不借旧 `appendLocal` 或测试反射绕行。
- `LedgerPostFlushWriteGuardInterceptor` 当前禁止 flush 后 MyBatis 写入和锁读。保留该规则，不新增通用豁免。
- Liquibase 已有 060（AUTO 来源／摘要／投影期限）和 061（身份账本），本片不重复加列、不改旧迁移校验和。
- 原引擎在 Handler 后另事务 publish；新目录分支必须不同。原 Inbox 不返回真实 version，重复时也未校验摘要／MANUAL，需有限修正。

采用小范围可靠异步发布；不采用定价事务同步发布（锁序冲突），不采用只有下单前刷新（页面仍不闭环），不恢复原全量 B／NF-03 一揽子前置。

## 3. 生产请求与最外层事务收尾

### 3.1 封闭载荷和幂等身份

固定 LOCAL target 为 `buyer-selection-catalog-refresh`，事件类型为 `BUYER_SELECTION_CATALOG_REFRESH_REQUESTED`，payloadVersion=1，比较协议 `BCS_JSON_V1`。仅开放此封闭组合；其它未注册 BCS target／version／eventType 继续在 DAL 前失败关闭，LEGACY 技术 fixture 不因此成为生产通道。

载荷只含 `buyerProductCode`、`sourceType`、`sourceIdentity`、`sourceVersion`、`cause`、`operatorId`。字段全部显式出现；仅 `operatorId` 可为 null，其余禁止 null、未知字段、重复键、数字字符串及非整数版本。业务编码非空且不超过实际字段上限，sourceVersion 为非负整数，operatorId 非空时必须正数。sourceType／cause 用封闭枚举，组合核对如下：

- 新价格：sourceType=`BUYER_PRICING`，sourceIdentity 为真实分销定价版本主键的十进制文本，sourceVersion 为该版本号，cause=`PRICING_CHANGED`；聚合四列为 (`BUYER_PRICING_VERSION`, sourceIdentity, sourceVersion, 固定事件类型)。每个真实新版本记录一次，初始化与行内改价若产生两个版本允许两个请求；消费者统一读当前，不必新建“最后版本合并”框架。
- 创建／复活／移除：sourceType=`BUYER_PRODUCT`，sourceIdentity=BPD，sourceVersion 为真实写后 BPD version，cause=`SELECTION_CHANGED`；聚合类型 `BUYER_PRODUCT`。只有实际状态变化记录，不对查询或重复 ACTIVE 拒绝生成请求。
- 主动重新评估：sourceType=`REFRESH_REQUEST`，sourceIdentity 为服务器在该事务内生成的 REQ 编号，sourceVersion=0，cause=`MANAGEMENT_RECALCULATE`；聚合类型 `BUYER_CATALOG_REFRESH_REQUEST`。每次主动操作是新的唤醒，不重开旧 DEAD／SUCCESS 身份；不得用随机 eventId 冒充同一来源版本幂等。

规范业务投影是上述全部载荷字段，JSON 对象顺序不影响比较，字段不同即冲突。traceId、发生时间不放入业务投影，采用账本已有有界 JSON 编码；不另建 JSON 规范化引擎。注册校验必须在记录、真实追加和消费去重前一致执行。基础设施持有技术 Schema／规范投影，不依赖 catalog DAL。完整载荷与聚合身份对应关系均检查，不只比较摘要。

实现细化：buyerProductCode按DDL最多32码点、不得空白；sourceIdentity最多64码点。价格来源主键必须为正数Long的规范十进制文本，价格版本必须正数；BPD来源编码与buyerProductCode字节一致；REQ来源必须有`REQ_`前缀且后缀非空、版本固定0。数值字段只接受JSON整数token并校验Long范围，不允许2.0／2e0通过规范化变成整数。先复用LedgerJsonEncoding对原JSON预算／重复键／Unicode／语法预检，再用私有ObjectMapper读取原token类型，最后按同一六字段投影复用canonicalBytes；不修改共享ObjectMapper，不在日志输出载荷。预算错误保留原cause。

### 3.2 生产追加通道

复用现有私有 TrustedOutboxAppendCore：命令校验 → 数据库 collation 排序／等价合并 → 排他建槽／当前锁读 → 首次严格源 INSERT／读回 → 绑定 CAS／提交守卫；BOUND 重复只读账本，不重复锁旧源。比较器按账本实际 comparisonProtocol 分派：LEGACY 原行为保留，新 BCS 严格投影比较，不能以旧宽松比较器补绿。

保存协议未知时仍为完整性失败，保留既有「载荷协议或内容冲突」诊断标识并附协议名；旧载荷预算准入仍先于此判断。不改旧契约测试来接纳诊断漂移。

collector 只允许本片已注册的 BCS 生产槽；含未注册意图时在任何分组／账本／源 SQL 前拒绝整组。保留单次 flush、数据库排序、未 flush 拒绝提交与 flush 后写守卫。不自动 deadlock 重跑、不安装预算 DataSource、不放宽已搁置的容量或清理证明契约。

### 3.3 真实写入口收尾

`publishBuyer` 只记录价格刷新意图；worker 创建／复活和 `BuyerProductCommandService.retire` 记录 BPD 意图，不锁已有 LST。实际事务所有者在**所有领域写及同步监听器完成之后**执行一次 flush：

- `BuyerProductSelectionBatchTransactionalWorker.executeBatch`：整个批次／行内定价后。
- `BuyerProductCommandService.retire`：状态写后。
- `GenericBatchPricingService.saveBuyer/savePlatform/initializePlatformDefaults/recalculatePlatformSku/initializeBuyerProduct`：仅当该真实代理建立新事务时收尾；加入上游事务时只记录，不能提前 flush。
- `ProductCatalogCommandService.createProduct/updateProduct`：全部 SKU 写及全部同步初始化／依赖重算后。
- `SupplierOfferPublicationService.publish/listOnShelf`、`SupplierCooperativeProductService.createPublished/createDrafts/changeOfferStatus/updateCommercial/retire`、`SupplierProfileCommandService.changeStatus`：实际最外层事务全部写／同步重算后，已加入上游时不收尾。

收尾判定结合当前供应链 holder／Scope 与真实代理 `isNewTransaction`；join 方法不得把自己当最外层。同一类自调用兼容入口（如 createDrafts→createPublished）只在真实外层返回前收尾一次。条件无意图时不创建新的上下文、不无意义 flush。不存在收尾的未知更大事务由已有提交守卫拒绝，不能 afterCommit 补写，也不自动创建另一提交事务。逐项真实代理测试验证，不只 mock Java 调用顺序。

## 4. 目录消费原子性与恢复

### 4.1 窄事务型 LOCAL 分支

通过新的 `TransactionalOutboxDispatchHandler` 标记与真实目录 Handler 接入原注册器。旧四类 Handler 保留原事务外、续租、独立 publish；不把外部调用包进源锁事务。新标记 Handler 的旧裸 dispatch 必须拒绝。

新分支确认 markDelivering 成功后进入无活动事务编排，再调用独立 Spring bean 的 REQUIRED 写 executor；不安排周期续租，不在引擎另行 publish／fail。executor 锁源行并从数据库重建载荷；核 LOCAL／target、DELIVERING、owner、fencingToken、预算及有效租约，信封和 claim 的不可变身份／载荷一致。不能使用 claim 的过时 version 当当前 CAS version。

顺序：源当前锁 → 封闭载荷验证 → Inbox 当前锁／摘要 → 单 LST 生命周期 → Inbox SUCCESS CAS → 源 PUBLISHED CAS → beforeCommit 库时钟期限核验 → 真实提交。没有子刷新事件、续页或 Timer。本片自动发布只同事务写真实 `BuyerCatalogChange`，供原目录 RPC 拉取；**不新增缺消费者的 `buyer-catalog-change-fanout` 事件**。原 MANUAL publisher 的既有事件不在本片改写，亦不宣称外部收到通知。

目录消费者自身不使用 collector；因此不存在 flush 后补写 Inbox／源的豁免。生产者 flush 保持最后 SQL 写步骤。提交前源守卫只核已持源锁的租约，不新增锁链；前置检查和业务后／提交前超期一律回滚。该边界不能声称覆盖物理 COMMIT 网络阶段的精确截止。

### 4.2 Inbox 和不确定结果

新受控入口加入当前写事务，返回 inboxId、真实 version 和 `PROCESS/ALREADY_SUCCEEDED/MANUAL_BLOCKED`。数据库排他建槽后当前读；同 consumer/event 的摘要冲突包括 SUCCESS 也拒绝。PROCESSING 可在源栅栏持有下恢复；RETRY 经真实 CAS 转 PROCESSING，使用更新后的真实 version；MANUAL 不自动重试；未知状态为完整性错误。旧 byte[] 摘要命名空间不改写，旧入口同时封闭摘要冲突／MANUAL，返回形态兼容。

成功只在代理正常提交返回时报告已提交。任意新分支异常保留 cause，记录限频技术诊断，**不自动补 fail、不立即重执行业务**；源行由当前数据库状态和现有租约回收判定。回滚后留 DELIVERING，租约到期再领取；已提交但响应丢失则数据库 PUBLISHED，不再领取。提交／回滚 UNKNOWN 不凭异常类名猜结果。该保守策略避免依赖未交付 Druid 清理证明；不声称底层清理正常或已修复。永久坏配置耗尽现有 attempt 预算后死信，管理员修复后可发新的真实重算请求。MANUAL_BLOCKED 作为受控阻塞抛异常整事务退出，绝不误走“跳过业务后完成源”的成功分支。

## 5. 当前供给与真实自动发布

`CurrentSupplyEligibilityReader` 通过独立代理开启 REQUIRES_NEW、readOnly、REPEATABLE_READ，库时钟取当前新视图；仅本地读，不 FOR UPDATE、不调用供应商。买家／商品／SPU／品牌／类目／类型有效性、项目 AVAILABLE 选品、真实当前路由及候选引用均在新视图校验。

复用 `SupplierRoutingApplicationService.route` 的原排序；首选 eligible 且 CONFIRMED 才通过。OPTIONAL 首选 UNKNOWN 不跳到低优先级 CONFIRMED；REQUIRED 事实全部缺失／过期／UNKNOWN 为管理 UNKNOWN，保留具体原因，不提高 eligible。固定模式 UNSUPPORTED 表示策略未要求远程事实，不伪造余额或库存。当前没有库存采集器，禁止制造事实满足 REQUIRED。

在原路由结构检查之上，必须核当前 Offer 唯一性／版本归属、有效期／数量／CNY、当前连接器发布版本／能力、库存来源归属及 ACTIVE REMOTE_ON_DEMAND、adapter metadata 和已注册执行器 supports、冻结执行配置与身份一致性。使用 `OperationExecutorPort.supports` 仅检查注册，不 execute；凭据只查有效绑定／状态，不解密、不写日志。不新增 HUA_SHENG metadata／executor：缺注册时报告适配器／执行器未就绪。引用指向缺行、异实体、重复当前策略、损坏 JSON 是系统错误，不能泛 catch IllegalStateException／IllegalArgumentException 降 UNKNOWN。

路由业务缺条件使用 `SupplyQualificationUnavailableException`，仅封闭四种原因：`NO_ACTIVE_POLICY`、`NO_EFFECTIVE_POLICY_VERSION`、`NO_MATCHED_RULE`、`NO_CANDIDATES`。该异常继承原 `IllegalStateException` 以保持既有受理方错误映射；新reader只捕获此类型，不捕获其父类。零条有效配置与重复有效配置必须区分：重复策略／版本、有效版本引用异策略、规则引用异版本、已发布版本无规则、FIXED缺主供应商、SPECIFIED无发布候选继续技术失败；AUTO＋ALL确实没有已发布offer时才是`NO_CANDIDATES`，已发布offer缺供应商引用不得跳过后伪装空池。不改变正常候选排序、eligible和事实状态，也不在本片改旧HTTP受理的catch范围。

买家级汇总保持原桥接设计 §8.2：有真实 ACTIVE 项目的 AVAILABLE PLT 则按各项目真实首选结果聚合；任一 CONFIRMED 才 AVAILABLE。无可用项目选品才使用 projectId=null 的实际默认规则；不能冒用其它项目。nextBoundary 使用已引用生效／失效边界、事实到期、自然日配额边界和最大评估间隔（默认30秒）的最小值，仅持久 valid_until，不安排任务。

reader的新只读事务调用真实`route`代理，捕获封闭业务缺条件后必须可正常提交只读评估；因此`route`只对`SupplyQualificationUnavailableException`声明`noRollbackFor`，不对其父类或其它异常豁免。否则join代理抛出后会将reader事务标为rollback-only，即使reader捕获也在返回时抛`UnexpectedRollbackException`。重复配置／损坏引用等技术错误仍标回滚；旧HTTP受理转换后抛出的拒绝异常仍由其外层原规则处理。该变更影响独立供应链进程的路由事务，不改其它进程／数据源／collector提交守卫。

单 LST 写事务顺序保持 LST → BPD → BuyerPricing → availability；供给新读事务不取供给、SKU、PLT、project 行锁。MANUAL 全部跳过，RETIRED 终态；SUSPENDED 可更新安全投影但不恢复／新发商业版本，现有人工恢复仍失败关闭留给后续片。

DRAFT 仅在 BPD ACTIVE、价格 identity/version 同归属且 READY、金额非负 CNY、商品有效、真实汇总 CONFIRMED 时发布。PUBLISHED 条件失效保留历史 current／生命周期，投影 UNAVAILABLE／UNKNOWN。同来源同商业内容沿用当前有效期与摘要，不发版本／游标；不同来源或内容才发新版本。来源 ID、价格、币种、SKU 展示名、有效期、数量1构成有界规范摘要；时间取库时钟，重试时间／trace 不入摘要。评估须核新读视图的来源与当前锁定价格一致，发生并发改变时不能拼接不同时点“确认”；不确定则 DEFERRED，新的请求／重算再评估。

投影 CAS 更新真实 basis、原因、评估时间和 valid_until；重复同基础只更新评估期限，不刷游标。商业或安全投影变化追加真实目录变更游标；DRAFT 无商业版本时只供管理端显示，不写导致旧 RPC NULL 拆箱的目录变更。自动发布审计优先真实 trigger operator，空时使用配置的正数系统操作人 `aifuli.supply-chain.catalog.system-operator-id`；无配置在自动发布前稳定阻断，不填0或冒充用户。

### 5.1 reader 分步实现与失败关闭检查点

路由边界子步之后，先交付 reader 的独立新视图与负向准入子步：方法 `evaluate(buyerId, platformSkuId)` 用供应链事务管理器开启 `REQUIRES_NEW/readOnly/REPEATABLE_READ`，先取库时钟，再普通读取买家、SKU、SPU、品牌、主类目、类型、BPD 与当前真实价格身份／版本。不存在的入口买家／SKU 为技术参数错误；已存在实体的逻辑引用缺行、异归属价格版本为完整性失败，不能返回 UNPRICED。实体停用、缺 BPD、BPD 已移除、缺价或非 READY 为封闭未就绪原因；仅真实同归属 READY、非负 CNY 金额可继续进入路由。

新视图里的 AVAILABLE PLT 必须引用真实同买家项目，只有 ACTIVE 项目参与评估；无 ACTIVE 项目选品才评估 projectId=null 的真实默认路由。负向子步只捕获四种 typed 路由缺条件为 UNKNOWN，各项目依据分别保存 projectId／原因；不捕获父类或解析异常。依据仅包含实体主键／乐观版本、当前价格来源及原因，不含配置 JSON、凭据引用或秘密。`Evaluation` 是不可变值（摘要数组构造和取值均复制），evaluatedAt 来自数据库，validUntil 暂取已批准的最大 30 秒间隔；尚未读取供货／策略有效期的正向路径不得输出 AVAILABLE。

本检查点 reader 不接生命周期／消费者；遇到真实路由快照时显式抛未完成异常，TODO 链接本节及计划 Task 2，不能用假的 UNKNOWN 或 AVAILABLE 代替尚未完成的完整性／执行器检查。后续 RED→GREEN 补完正向供货核验及最小有效边界后再移除此失败关闭分支。真实 MySQL 验证必须证明：外层旧 RR 看不到独立提交的停用，而 reader 新视图能拒绝；外层未提交 BPD 行锁不会阻塞 reader 普通读；捕获 typed 无策略可正常提交新只读事务。该子步不勾选 reader 全量或 Task 2 完成。

### 5.2 正向供货引用完整性子步

负向子步提交`6266dd9`后继续正向核验，先区分路由中的业务淘汰和逻辑引用损坏。reader取得真实路由快照后，按原`orderedCandidates`逐供应商普通读取当前已发布且有当前版本的报价池；不重新排序、不自行选候选、不调整eligible，也不改变旧HTTP受理。池中报价必须属于当前供应商／SKU，非空当前版本引用必须存在且同归属；版本引用的连接器版本、连接器身份和库存来源必须存在且同归属。缺行或异归属是完整性失败，不能沿用route的null过滤结果将其伪装为无有效报价。当前版本为空的PUBLISHED合作商品是现有合法身份供货价形态（`2026-09-22-effective-supply-price-identity-fallback-design.md`），尚未配置履约，不视为损坏，也不据此提高供给资格。对本地当前有效条件与route一致的报价，超过一条为重复有效供给的技术失败。

报价未生效／已到期、数量1不适用、非CNY、连接器停用／不再是当前发布版本、库存停用等仍是业务不满足，不因补完整性检查改成技术损坏。金额负数、无效数量区间／步长和无效有效期结构则是已发布版本损坏。每条逻辑引用均先核完整性，不能因供应商停用或某个候选被淘汰而掩盖损坏。该子步只补引用链，不核配置JSON、能力、metadata、执行器与凭据冻结身份，不计算正向最小期限；完整供给仍保留§5.1显式未完成异常，不返回AVAILABLE。

连接器有非空current指针时还须核该版本存在且同连接器归属；真实换版与指向不存在／异连接器版本不能混淆。该普通读只核引用链，不改变旧单冻结版本回放契约。

验证先用真实reader＋真实route和受控Mapper取得行为RED，再以真实MySQL／真实发布入口fixture故障注入证明缺行不会降为UNKNOWN；注入只破坏隔离测试供货引用，不补价、不补目录、不中转为真实供应商调用。新增或变更测试装配须显式提供reader新增Mapper依赖。此子步不勾选全reader、AUTO发布或Task 2整体。

### 5.3 配置／能力及代码注册核验子步

从用户授权提交`2587996`继续，顺序保持「配置与能力核验 → metadata／执行器supports → 冻结凭据身份 → 最小有效期边界」。本次首先交付前两项有界子步，不接AUTO生命周期。reader新增显式依赖`SupplierConnectorCapabilityMapper`、`AdapterMetadataRegistry`、`ClosedJsonSchemaValidator`及`OperationExecutorPort`；现有两类reader测试同步显式装配，集成fixture只注册src/test受控supports挡板，execute必须拒绝调用。不修改生产metadata注册、执行器实现或共享配置。

每条已引用供货版本先核连接器／履约JSON语法（严格重复键、尾随内容拒绝；私有reader不得修改共享ObjectMapper）、非空外部SKU编码、五维封闭执行画像及REPLAY_SAME_KEY→REPLAYABLE_RESULT约束；能力行必须同连接器版本归属、代码为封闭Capability、enabled为0/1且不重复。损坏JSON、非法画像／能力行是技术错误，包括供应商停用或报价已淘汰时仍不得掩盖。只解析本地配置，不调用DNS／供应商，不解密凭据，basis不含配置JSON／地址／商户号／凭据引用。

metadata通过注册表的只读`all()`精确查找，不以捕获`require()`的IllegalArgumentException猜注册缺失；缺注册为UNKNOWN／`ADAPTER_METADATA_NOT_READY`。已注册时复用真实封闭Schema和metadata校验连接器／履约Schema版本与内容，再核启用能力覆盖SKU主能力及画像要求的QUERY_ORDER／RECEIVE_CALLBACK，且属于metadata声明集。主能力与SKU不匹配、缺已启用能力为UNAVAILABLE／`EXECUTION_CAPABILITY_NOT_READY`；合法能力在代码metadata中不可用同样不能准入。执行器只调用`supports(adapterType)`，false为UNKNOWN／`OPERATION_EXECUTOR_NOT_READY`，异常原样上抛，绝不execute或创建Ticket。

仍按原路由首选决策取该供应商的未就绪原因，不跳到低优先级候选；无真实首选、普通结构性淘汰、以及前两项全部满足的正向路径继续显式TODO失败关闭。各ACTIVE项目分别保存负向原因，全部已知负向才返回汇总：任一UNKNOWN则UNKNOWN，否则UNAVAILABLE；出现尚未完整核验的正向项目仍抛TODO，不用另一个项目的未就绪掩盖未实现分支。本子步负向结果仍取原最大30秒期限，不能输出AVAILABLE，也不勾选全reader／Task 2。冻结凭据身份／STALE及正向最小期限后续逐行为RED→GREEN，届时才移除TODO。先记录设计，再补真实reader＋route行为RED及真实MySQL配置损坏／supports零execute验证；人工联调仍NOT_RUN。

### 5.4 冻结凭据与执行身份子步

从`b0bcca4`继续已批准路径。生产改动仍限定reader，测试仍为原两类reader测试；增加三个凭据Mapper的显式只读依赖，不复用写侧validator的异常猜测／锁读，不改其创建、校验、发布契约。凭据引用恰一、正数身份、冻结JSON封闭结构和引用归属先核完整性；缺槽／缺集、异供应商集、项异集、重复键／项、非法状态／provider／版本、缺失或损坏冻结快照为技术失败，即使候选停用也不得掩盖。凭据停用／归档返回UNAVAILABLE／`CREDENTIAL_NOT_READY`。集快照仅接受`itemId/itemKey/providerType/activeSecretVersion`四字段的非秘密数组；重复JSON键、尾随内容、未知字段、非整数身份／版本拒绝，项次序不影响身份比较。当前完整项身份／provider／版本与冻结不同为UNAVAILABLE／`CREDENTIAL_IDENTITY_STALE`；不解密、不探测ENV/KMS是否能取到秘密，不将本地绑定检查冒称供应商认证成功。

metadata未知时仍核可确定的引用完整性，不能凭空推断模式或必需键。metadata已注册时模式必须一致；集冻结键恰好等于metadata声明键。当前项停用先归为凭据未就绪，当前有效键集合变化或完整身份版本漂移归为STALE。单槽沿既有契约只核槽引用、状态与非秘密身份字段；没有槽版本冻结列，不补DDL或伪造冻结版本，不宣称检测单槽密钥轮换。

执行身份STALE复用已批准的`SupplierCooperativeProductService.computeFulfillmentStatus`：比较Offer身份的externalSkuCode、draftUnitPrice、draftMinQuantity、draftMaxQuantity与当前版本冻结字段，不另改五维画像／Schema或重算冻结内容。合法身份修改但未重新上架返回UNAVAILABLE／`EXECUTION_IDENTITY_STALE`，不会绕到低优先级供应商；缺版本与异归属仍由前置完整性守卫抛出，不能降为NOT_CONFIGURED。此步仍保留正向TODO与30秒期限，不提前宣称最小边界或AVAILABLE通过。

验证先运行真实reader＋真实route行为RED，再只补上述守卫；真实MySQL经原发布fixture验证凭据停用、引用悬空、合作商品修改后STALE，故障注入finally恢复，零execute及无锁只读边界保持。

### 5.5 最小有效期与正向reader收口

身份子步通过后再移除正向TODO。每个真实项目独立保留原route首选和具体理由；首选eligible＋CONFIRMED且所有守卫通过才AVAILABLE，OPTIONAL首选UNKNOWN不跳低优先级。无首选时保存原候选淘汰原因；只有REQUIRED事实缺失／STALE／UNKNOWN造成的淘汰归管理UNKNOWN，其余已知淘汰UNAVAILABLE。汇总任一项目AVAILABLE则AVAILABLE，否则任一UNKNOWN则UNKNOWN，否则UNAVAILABLE；不短路其它项目的技术损坏。

validUntil从库时钟now＋30秒、所读ACTIVE策略所有发布版本未来生效／失效点、候选报价版本未来生效／失效点、自然日下一零点取最小值。未来边界必须严格晚于now；等于now的失效已由原route淘汰，不发布零／负期限。全项目（包括未获选候选）边界一并保守收敛，避免当前负向状态或候选排序在未来配置生效后被旧投影冒用。策略边界使用显式策略Mapper／版本Mapper普通读，不改RoutingSnapshot／旧HTTP。策略日期结构损坏为技术失败，不吞异常。自然日截断是保守期限，不保证并发配额不变；30秒也不替代后续最终受理新视图。

当前生产reader输入仍为空事实映射，没有采集器或已引用事实，不能制造事实期限；未来接入真实事实时必须额外收敛validUntil及maxAge边界，本轮不宣称该采集链已实现。连接器validationExpiresAt是发布校验报告期限，不是已发布版本的运行时失效，不混入执行有效期。依据补真实policy/version/rule、候选供货版本／连接器／库存主键及原资格原因，不含冻结凭据快照、provider引用、配置、地址或商户号。reader收口不等于Task 2生命周期／AUTO商业发布完成，不新增Timer、广播、RPC或前端改动。

## 6. 页面、管理接口和读侧防陈旧

新增 `POST /supply-chain/buyers/{buyerCode}/products/{buyerProductCode}/acceptance-catalog/recalculate`，无业务请求 body，方法级复用 BUYER_UPDATE 权限。服务端核路径买家／BPD 归属，必要身份修复与请求在同一 worker 事务；保留既有身份竞争的整项回滚／事务外 probe 协议。不允许先独立提交身份、再另一事务追加请求。MANUAL 返回 `SKIPPED_MANUAL`，RETIRED 返回 `TERMINAL`；AUTO 返回 `REQUESTED`、真实请求编号及当前状态，不保证已经发布。跨买家一律原资源不存在错误，无新身份／事件残留。

列表增加服务端只读字段：canonicalBuyerSkuCode、acceptanceListingNo、managementMode、publicationState、availabilityStatus、catalogRefreshReason、sourceBuyerPricingVersionId、lastEvaluatedAt、nextEvaluateAt。DRAFT current=NULL 合法，损坏 current 引用为技术错误。期限过期／当前价格与已评估来源不匹配显示 UNKNOWN／待重评估；SUSPENDED、RETIRED 不显示“可下单”。前端不接收可编辑价格／availability 到重算 API，不把“请求已受理”显示为“发布成功”。用户可手动刷新查看异步结果，不新建全局轮询框架。

原目录查询对 AUTO 加 valid_until／真实来源匹配门禁；availableOnly 的列表和 count 必须同过滤，到期不返回 AVAILABLE。MANUAL 原读侧语义不改变；不在读接口同步发布。复杂读模型变更采用 XML，原注解 SQL 不新增更复杂片段。

## 7. 验收与授权边界

实施计划：`docs/superpowers/plans/2026-10-08-bc-01-automatic-catalog-publication.md`；联调：`docs/集成测试.md` §7.91。下列全部待执行，不借 NF-02 历史数量记通过：

1. 真实选品／保存价格入口经真实消费者得到真实商业来源和目录可拉取游标；供给不满足时页面原因可读。
2. 初始化＋行内价格、平台／供应价依赖同步重建、整批后半失败：最后真实来源正确，失败价格／身份／请求全部回滚。
3. 重复、并发、迟到、服务上下文重启／租约回收：不重复商业版本、不回退来源、不复活暂停／退役，不改变 MANUAL。
4. 目录／Inbox／源各阶段故障和提交不确定：以真实 MySQL 新事务检查全提交或全回滚，未知不补 fail。
5. READY／缺价／无路由／OPTIONAL UNKNOWN／REQUIRED 缺事实／引用损坏／未注册 HUA_SHENG 执行器分别验证。
6. 权限、跨买家、伪字段、DRAFT NULL、过期 AUTO、source 不匹配、availableOnly count 和增量游标契约。
7. 供应链 API／server 普通测试、架构、全部契约及指定真实 MySQL 回归；前端 Node 行为测试、类型／定向格式检查。本地受控配置可用 src/test 注册与协议挡板，但不能把测试注册当生产 HUA_SHENG 就绪，也不以 QNM 回归替代华昇首单。

不改共享 DataSource／事务 manager／安全／RPC 注册／缓存，不安装 holder／JDBC 包装，不重开旧 Timer 回填。实现若确实需要超出下述计划路径或改变已确认领域语义，先报告具体业务影响，不自动扩片。书面方案只做本会话自查，不称独立双审。已启动Task 0／1的隔离编码与验证，当前证据见计划§11；尚无BC-01整体验收、真实联调或部署证据。
