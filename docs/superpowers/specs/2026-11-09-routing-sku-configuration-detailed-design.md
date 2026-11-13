# 路由规则 SKU 配置、匹配与发布一致性详细设计

- 日期：2026-11-09；状态：用户已指示依据本设计进入实现；已落地首批数据库增量与DO映射，整体功能仍在实施中。
- 上位方案：[实现方案](../plans/2026-11-09-routing-sku-configuration-implementation.md)，整体及 D1–D4 已获用户确认，不重新打开业务决策。
- 需求：[配置原型接口需求分析](https://ampcode.com/artifacts/3c2631c7-7695-4e55-8d16-c669331792e4)，本次复核仍为 revision 3；[综合再评估](2026-11-09-routing-consolidated-reassessment.md)及此前评审意见作为代码差距来源。
- PRD：`/Users/mac/Downloads/供应链中台管理系统一期产品需求文档（PRD）-4/供应链中台管理系统一期产品需求文档（PRD）.md`。导出缺失表格的历史数字要求不在本设计中擅自定案。
- 代码基点：后端 `d55c41e495d0ec327bac096ffbb963a05d238802`；前端 `/Users/mac/codespace/supplychainhubweb`，`181e55145f2ef948ab57b792a41c7de3f4e6596e`。已有前端暂存文件 `tests/supply-config-retirement.test.mjs` 不属于本次工作。
- 取代关系：本文取代 2026-09-23 订单/路由模型设计 §5 中涉及权重落点、默认规则保护、商品范围、判重和编辑元数据的旧约定，以及 2026-09-24 路由执行设计 §2/§3 中仅按七级排序、默认可停用的旧约定；其余订单、资金、报价、动态资格与配额契约不变。

## 合并 dev 的兼容调整（2026-11-13）

- dev 已使用错误码 `1_050_001_187`～`1_050_001_190` 表示电影定价错误；路由 SKU 四项新增错误改用 `1_050_001_191`～`1_050_001_194`，保留各自业务语义及重试指令。
- 保留 dev 的 072 电影能力及 073 电影定价迁移，路由迁移沿用原有 `072-routing-sku-version-weights` 标识和文件名，追加在两项电影迁移之后，不改写已注册的迁移身份。完整清单共 76 项；071 升级回归继续从前 73 项开始。
- 目录刷新测试同时清理历史目录投影并恢复真实路由种子时间线，不删除受保护的默认路由身份。
- 新配置联合验收补齐合并后的测试依赖：履约选品并发夹具提供隔离税率字典（供新增电影定价服务构造，不请求system）；全量建库断言计入073的3张表、5个DATETIME(3)列，维持总量、时区、精度及注释断言，不更改生产DDL或受理逻辑。

## 1. 范围、决策与不变量

### 1.1 本轮交付边界

实现标准商品虚拟卡券/直充、数量为 1 场景的 SKU 选品、规则关联回显、指定商品优先、默认保护、版本权重和规则编辑事实。复用现有六个 CRUD/启停接口、不可变版本与后继发布机制；只新增两个只读商品接口。不另建商品关联表、权重 API、路由进程或远程依赖。

自动跨供应商降级、综合评分精度修订、路由记录状态/报文/归档、日配额页面、N₁/N₂ 仍按实现方案 §10 分项处理。本轮不补拆单、不将 SKU 数量当履约数量、不修改账户/账本，不以候选列表存在宣称自动降级已实现。

### 1.2 已确认决策的精确定义

| 决策 | 实现与验收契约 |
| --- | --- |
| D1 目录集合 | 分销商维度取有效 BuyerProduct 的 SKU 并集；项目维度取可采购 ProjectListing 对应有效 BuyerProduct 的 SKU 并集；类型维度取 SPU.productType 并集。非空维度之间求交；未选维度不加限制；空交集返回空。项目须属于至少一个选中分销商 |
| D2 状态 | 新增关联只接受当前上架 SKU；同一可信规则原已选择的下架 SKU 可保留。归档/缺失编码回显占位，保存前必须显式移除或在商品中心合法恢复；不自动删除关联，不将归档视作下架 |
| D3 存量 | 原方案为导出、运营SKU映射及完整后继切换；2026-11-13用户确认本次测试环境只按新配置验收，不兼容旧数据/旧时刻重新计算（见§10.2）。不表示已迁移或授权清库/共享写入 |
| D4 元数据 | updatedBy/updatedAt 表示稳定 ruleCode 的最后业务配置修改；复制未改规则保留。共享权重属于版本，不给所有规则重写编辑人；版本发布人与发布时间独立 |

核心不变量：

1. 每个新发布版本恰有一条合法、启用的系统 `GLOBAL_DEFAULT`，全维 ALL、AUTO；其 productMode=ALL 且没有 PLATFORM_SKU 明细。
2. 所有非默认新规则和后继版本中的非默认规则均为 SPECIFIED，SKU 集合非空，包括停用规则；不能以停用绕过配置完整性。
3. 普通规则显式选择 SKU A 不包含同 SPU 的 SKU B，也不自动包含以后新增 SKU。
4. SKU 条件与分销商/项目/类型条件同时命中后才参与排序；商品特异性先于原七级。
5. 新版本权重必须完整、三项均在 0–100、总和 100；草稿不影响当前运行，未来版本不提前生效。
6. 已发布规则、范围、候选和摘要不原地改写；后继发布仅按已有约定关闭旧版本区间。

## 2. 模块职责与调用链

后端下列路径相对 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/`。

| 归属 | 现有入口与改动责任 |
| --- | --- |
| interfaceapi/admin | RoutingRuleAdminController 接两只读映射、模式筛选和 SKU VO；RoutingPolicyAdminController 接直接草稿契约，不信任客户端保护字段 |
| routing/application | Query 解析可信规则/版本；Command 合并完整规则集；Publication 统一持久化、判重、保护与发布；SupplierRoutingApplicationService 匹配与冻结运行事实 |
| tradecore/catalog/application | ProductCatalogQueryService 新增路由选品分页、按编码批量商品投影和范围/状态校验，复用商品价格与字典来源 |
| catalog DAL | PlatformSkuMapper 及其 XML 承担 SKU 主体分页、EXISTS 目录条件；不将 SPU 分页拆成 SKU 页 |
| routing DAL | 规则 productMode、scope PLATFORM_SKU、version 权重；规则范围仍由 StdRoutingRuleScopeMapper 批量读取 |
| border/fulfillment | FulfillmentAcceptanceLifecycle 从 RoutingSnapshot 写新版本事实 JSON 和输入摘要；不回查商品、策略重建本轮事实 |
| 前端 | 真实 RoutingApi、RuleForm、规则列表及项目/分销商路由标签，所有编辑在最终确定时一次保存 |

```text
配置读取：Controller → RoutingRuleAdminQueryService → 已发布版本/规则范围
                                              → ProductCatalogQueryService → 商品投影
配置写入：Controller → SaveSupport → Command → Publication → 新版本/范围/权重/Outbox
直接草稿：RoutingPolicyAdminController ─────────→ Publication（相同完整性约束）
订单选路：CurrentSupplyEligibilityReader → SupplierRoutingApplicationService
         → 指定SKU/七级匹配 → 原候选资格与三策略 → RoutingSnapshot
         → FulfillmentAcceptanceLifecycle → 冻结轮次与候选事实
```

不新建透传 Facade/Adapter。catalog 拥有商品语义；配置查询只在本供应链 sc_* 库内关联 buyer 目录，不访问 system/member。domain 不访问 Mapper、Spring、MyBatis，不引入 Offer 评分服务依赖。错误常量实际位于 **supply-chain-api** 的 `error/SupplyChainErrorCodeConstants.java`，不是 server 下新建同名文件。

## 3. 数据模型与增量迁移

### 3.1 列、明细与约束

沿用 MySQL 8.x、Liquibase 版本 changelog；当前最大 SQL 为 071。实施时再确认空闲编号，新增一个增量 SQL 并注册，不修改已注册的 044。

| 对象 | 增量定义 | 中文注释语义 |
| --- | --- | --- |
| sc_std_routing_rule.product_mode | VARCHAR(16) NOT NULL DEFAULT 'ALL'；CHECK ALL/SPECIFIED | 适用平台SKU范围：ALL全部（含后续新增），SPECIFIED指定 |
| sc_std_routing_rule_scope.scope_kind | 保留 VARCHAR(16)，修改已有 CHECK 增加 PLATFORM_SKU | 范围维度：DISTRIBUTOR分销商，PROJECT项目，PRODUCT_TYPE商品类型，PLATFORM_SKU平台SKU |
| 同表 scope_code | 仍 VARCHAR(64)；沿用非空 CHECK | 范围编码：buyer_code/project_code/type_code/sku_code，按scope_kind解释 |
| sc_supplier_routing_policy_version.stability_weight | SMALLINT NULL，无业务默认值 | 本版本综合排序稳定性评分权重%，历史未冻结为空 |
| 同表 price_weight | SMALLINT NULL，无业务默认值 | 本版本综合排序价格权重%，历史未冻结为空 |
| 同表 timeliness_weight | SMALLINT NULL，无业务默认值 | 本版本综合排序时效评分权重%，历史未冻结为空 |

版本 CHECK 明确为以下两支，不能让 SQL NULL 的 UNKNOWN 漏过部分空值：

```sql
CHECK (
    (stability_weight IS NULL AND price_weight IS NULL AND timeliness_weight IS NULL)
    OR
    (stability_weight IS NOT NULL AND price_weight IS NOT NULL AND timeliness_weight IS NOT NULL
     AND stability_weight BETWEEN 0 AND 100
     AND price_weight BETWEEN 0 AND 100
     AND timeliness_weight BETWEEN 0 AND 100
     AND stability_weight + price_weight + timeliness_weight = 100)
)
```

“全空”仅兼容旧版本，不是新草稿合法输入。新普通规则总是显式写 SPECIFIED，不能依赖数据库 ALL 默认值；该默认仅表达历史行原通用语义。

范围唯一键仍为 `(rule_id, scope_kind, scope_code)`；不同版本 rule_id 不同。供应商仍不落 scope，AUTO 指定候选保存在候选表并保序，FIXED 用 primary_supplier_id。保留已有索引，不凭理论规模追加索引；SKU 选品 SQL 在集成库用代表性数据执行 EXPLAIN 后才决定是否需要额外索引。

### 3.2 Java 贯通点

| 类型/流程 | 必须携带的增量 |
| --- | --- |
| RoutingRuleSaveReqVO → SaveRequest → NormalizedRulePatch | skuCodes；请求不接受 productMode/protectedRule 决定权限 |
| MutableRuleState | productMode、完整 skuCodes；加载、更新、启停构造和删除后复制均保留 |
| RuleDraft / RuleReqVO | SKU 集合；内部 productMode/保护身份由可信上下文决定，直接草稿不能自授 ALL |
| StdRoutingRuleDO / StdRoutingRuleScopeDO | productMode / PLATFORM_SKU 明细读写，注释同步新DDL语义 |
| SupplierRoutingPolicyVersionDO | 三个 Integer 可空权重；不以 primitive 0 隐藏旧历史未知 |
| 列表/详情 | 同一 policyVersionId；列表只带商品摘要，详情带完整轻量 skuCodes |
| RoutingSnapshot / 轮次 JSON | 输入平台SKU编码、命中商品模式、实际排序配置与权重 |

业务模式复用已有 RoutingRuleScopeMode.ALL/SPECIFIED；范围 kind 增补所属 routing 模块常量，不散落字符串。不存在用一个 SKU 关联行代表 SPU 全量选择的特殊值。

## 4. HTTP 契约

### 4.1 通用约定与已有六接口

所有路径以 `/supply-chain` 为前缀，部署层 `/admin-api` 不计入业务路径。沿用 CommonResult，分页 `{list,total}`，pageNo 从 1 开始、默认 1；pageSize 默认 20、最大 100（已有规则列表默认不变）。集合重复键序列化；时间为 Asia/Shanghai 无偏移本地时间 ISO `yyyy-MM-dd'T'HH:mm:ss`，查询上下界均包含。可沿用既有 fallbackPatterns 兼容空格格式，但不推断整日结束。

| 方法与资源 | 契约增量 | 权限 |
| --- | --- | --- |
| GET /routing-rules | routeMode 可选 AUTO/FIXED；保留其它筛选；返回 policyVersionId/productMode/productCount，不展开skuCodes | ROUTING_RULE_QUERY_EXPRESSION |
| GET /routing-rules/{ruleCode} | 当前生效版本完整详情；新增 skuCodes，同版本 weights | 同上 |
| POST /routing-rules | skuCodes 必选；普通 create 不再引导缺默认的首版，不接受客户端创建系统身份 | ROUTING_RULE_CREATE_EXPRESSION |
| PUT /routing-rules/{ruleCode} | 完整替换；默认仅策略顺序/权重可变；普通仍非空 | ROUTING_RULE_UPDATE_EXPRESSION |
| PUT /routing-rules/{ruleCode}/status | 禁止默认 DISABLED；普通启用重新校验完整规则集 | ROUTING_RULE_UPDATE_STATUS_EXPRESSION |
| DELETE /routing-rules/{ruleCode} | 禁删默认；从后继版本移除普通规则，历史不删 | ROUTING_RULE_DELETE_EXPRESSION |

两个新增 GET 使用 ROUTING_RULE_QUERY_EXPRESSION，方法显式 @PreAuthorize；直接草稿/发布入口沿用 ADMIN_EXPRESSION，并显式标注方法权限以满足架构门禁。公共下拉权限不变，不为页面可用而移除权限；项目 simple 不因传 buyerCode 就具备联动能力，本轮不假装已有该能力。

列表范围筛选继续表示“适用对象”，指定条件也包含 ALL 规则，同维参数与配置集合求交；不是严格范围判等。FIXED 供应商筛选使用主供应商。列表不新增 SKU 搜索条件，避免与新增选品查询混淆。

ALL 的 productCount=null，skuCodes=[]；SPECIFIED 的 productCount 为去重编码数，详情完整返回 skuCodes。普通编辑提交完整集合，不能用已加载商品页重建集合。原 RoutingRuleView 拆分为列表摘要与详情投影，公共字段可用现有组合方式保留，不为节省字段机械新增继承层。

### 4.2 GET /routing-rules/product-options

| 参数 | 解释 |
| --- | --- |
| distributorCodes / projectCodes / productTypeCodes | 可选编码列表，trim/去重后按 D1 过滤；空列表不限制此维度 |
| keyword | 可选；SKU编码/名称、SPU编码/名称包含查询，条件内 OR、与目录条件 AND；trim后空表示不限 |
| pageNo / pageSize | 标准分页；超出末页返回 list=[]，total 仍为全集总数 |

服务端先批量解析对象，复用既有分销商/项目/类型有效性与归属校验。不存在对象/非法项目归属返回明确业务错误；合法对象目录为空返回 total=0，不得取消过滤再查全库。查询不需要活动路由版本即可使用目录，但写规则仍必须有合法系统默认。

新增投影 `RoutingProductView`（归属 catalog，路由接口复用）字段：

| 字段 | 类型与口径 |
| --- | --- |
| skuCode / skuName / spuCode / spuName | 平台身份与当前展示名，不接收前端名称作为保存事实 |
| coverUrl | 复用商品管理 SPU 封面口径 |
| productType / productTypeName | SPU.productType 及商品类型字典名 |
| primaryCategoryName / brandName | 复用 catalog 当前分类、品牌展示 |
| marketPrice / suggestedSalePrice | nullable Long，CNY 分；建议价当前不可用返回null，不以最近有效值替代 |
| suggestedSalePriceRule | 复用现有 SuggestedSalePriceRuleView，不返回另一种字符串公式 |
| suggestedSalePriceStatus / suggestedSalePriceUnavailableReason | 复用当前 SuggestedSalePriceResolver 状态与原因 |
| totalInventory | 平台 skuInventory；复用现有未录入按0展示口径，不是供应商实时库存 |
| fulfillmentType / fulfillmentTypeDisplay | 当前SKU履约类型与展示名 |
| status | SKU状态，沿用商品接口字符串形式0/10/20/90；缺失为null |
| unavailableReason | 仅用于已选明细的不可用占位；SKU_DRAFT/SKU_INACTIVE/SKU_ARCHIVED/SKU_MISSING/SPU_UNAVAILABLE；正常行null，不代替建议价原因 |

选品结果仅返回 SKU ACTIVE、父 SPU 未归档的商品；不额外要求父 SPU ACTIVE：现有 SKU 上下架为独立商业状态，不重新引入父级停用阻断。SKU 草稿、下架、归档不在新增候选中；候选查询不加库存大于0、实时资格或建议价READY条件，配置目录不等于此刻可履约。

### 4.3 GET /routing-rules/{ruleCode}/products

参数：pageNo/pageSize，可选 policyVersionId。省略版本取当前生效版本；显式版本必须是本供应链 STANDARD_PRODUCT 策略下含该 ruleCode 的已发布版本，可含历史或未来已发布版本，不可读草稿或其它类型版本。

响应 `{ruleCode,policyVersionId,productMode,total,list}`；ALL 为 total=null/list=[]，不展开全库。SPECIFIED 按所存 PLATFORM_SKU 编码分页，total 计完整配置集合，包括下架、归档及缺失编码；排序 scope_code、id 升序后批量查商品。缺失项保留 skuCode，无法确认字段为null，不用0/当前其它商品凑满一行。商品名称、库存、建议价是**当前投影**，不是该历史版本发布时商品快照；版本固定的是关联集合。

列表“查看商品”必须携带该行 policyVersionId；版本不含规则返回规则不存在，不自动切当前版本。新建页面的已选行直接来自选择器缓存，编辑页面从本接口加载明细；完整身份集合始终来自详情skuCodes。

### 4.4 保存字段、默认与错误

POST/PUT 增加 `skuCodes: string[]`，不提交商品展示字段，不新增逐行商品写API。默认规则 PUT 使用空 skuCodes，服务端保留 ALL；其它字段仍按完整资源提交，受保护字段必须等于可信旧值。FIXED 在普通管理请求中保持前端 `[primarySupplierCode]` 约定，SaveSupport 转为主供应商，内部 RuleDraft 的 supplierCodes/candidates 为空；判重时用主供应商单元素，不误认为空供应商。

| 错误常量 | 触发与处理 |
| --- | --- |
| 既有 NOT_FOUND / CODE_MISMATCH / SCOPE_UNSUPPORTED / PROJECT_BUYER_MISMATCH | 继续复用现有语义 |
| 既有 NAME_DUPLICATED / SCOPE_DUPLICATED / PROTECTED / WEIGHTS_INVALID / VERSION_CONFLICT | 同语义复用；默认改名/停用也归PROTECTED |
| 新增 ROUTING_RULE_PRODUCTS_REQUIRED | 普通规则SKU为空；前端按首次未选/移除全部显示方案指定的不同详细文案 |
| 新增 ROUTING_RULE_PRODUCT_INVALID | 编码不存在、归档、不符合目录/类型或非法新增下架项；message含可定位的编码及原因，表单保留 |
| 新增 ROUTING_RULE_DEFAULT_INVALID | 缺默认、重复、伪造保护身份或默认形状非法；提示先修配置，不自动初始化 |
| 新增 ROUTING_POLICY_WEIGHT_SNAPSHOT_MISSING | 新写入/运行选择的版本无完整权重快照；不回退40/30/30或当前策略权重 |

新增常量实施时在API模块现有空闲错误码段分配数值，不能修改已发布错误码编号；注册既有重试指令表为 DO_NOT_RETRY，不增加自动重试。运行时缺快照是配置错误，不伪装普通无供给；按现有异常终结边界记录并阻断受理，不新增“路由成功”默认分支。

## 5. SKU 查询与校验实现

### 5.1 SQL 形状与数据所有权

以 sc_platform_sku s JOIN sc_platform_spu p 为一行一SKU的主体；目录用 EXISTS，避免一SKU对应多个项目/分销商时重复计数。条件设计：

1. 分销商非空：EXISTS sc_buyer_product bp，bp.platform_sku_id=s.id、bp.buyer_id 在已解析ID集、bp.status=有效。
2. 项目非空：EXISTS sc_project_listing pl JOIN sc_buyer_product bp JOIN sc_buyer_project pr，pl.project_id在已解析ID集、pl.status=可采购、bp.id=pl.buyer_product_id、bp.status=有效、bp.platform_sku_id=s.id，bp.buyer_id=pr.buyer_id且pr.id=pl.project_id。
3. 类型非空：p.product_type IN已校验编码集。相同维度IN为并集，三个条件AND为交集。
4. 商品状态与keyword按§4.2，所有外部值使用MyBatis绑定；LIKE按项目既有包含匹配处理，不拼SQL。空集合不生成IN()，但已解析“对象存在且目录空”不得与未提供条件混淆。
5. count与list使用同一过滤片段，count计SKU行；先过滤再ORDER BY s.sku_code,s.id，再LIMIT/OFFSET。复杂EXISTS放PlatformSkuMapper.xml，不新增注解SQL。

一页SKU确定后，批量加载SPU、类型/分类/品牌，调用现有 resolveSuggestedPrices/SuggestedSalePriceResolver，同次读取共用数据库时刻。GET只读，不调用外部供应商、不写价格状态、不逐SKU取详情。不复用management-page的buyerCode排除条件，也不先加载全库SKU到Java交并分页。

配置SKU分页先从routing范围表取一页，再由catalog按这些编码投影；此路径不套用候选上架过滤。商品验证批量查提交编码，不借助候选第一页判断完整性。候选查询与保存验证共用目录条件语义；只有实际复用时抽取查询片段或方法，不新建通用查询框架。

### 5.2 请求和跨时间校验边界

SaveSupport 一次完成trim/去重/枚举、策略全排列及权重范围校验。Command在读可信规则后判定默认豁免和新增SKU差集；catalog核对编码、状态、目录与类型。Publication是独立草稿入口的信任边界，必须执行等价约束；普通Command委派时不重复相同请求解析。

| 提交SKU情况 | 处理 |
| --- | --- |
| 当前上架，目录/类型匹配 | 可新增或保留 |
| 当前下架，但在同一规则可信已发布集合中 | 可保留，不自动恢复上架；仍须符合当前提交范围 |
| 下架且不在该可信集合 | 拒绝新增；不能从另一规则复制获得保留资格 |
| 草稿状态、归档、已缺失或父SPU缺失/归档 | 拒绝保留并提示处理；查询仍回显占位 |
| 目录已移除或修改范围后不匹配 | 保留表单选择供人工处理，但保存拒绝，不静默清空 |

发布核对是跨时间检查：SKU/目录可能在草稿创建后改变。直接草稿和publish都以服务端已有发布事实识别保留项，不信任客户端“原已选”标记。后继发布用已锁定closeVersionId对应版本作为前驱；直接草稿以其validFrom之前最近的同策略已发布版本作为前驱（validFrom降序，唯一ID消除并列；同起点/重叠仍按既有区间规则拒绝）。缺前驱普通项无历史下架豁免。

不增加基线令牌、存量自动修复或新的锁。直接草稿全量覆盖语义不变；发布时重新从已发布前驱解析并验证，因此创建时能保留的下架项若已不再属于前驱，发布失败并要求按当前事实重建。

## 6. 默认保护、判重与摘要

### 6.1 默认可信身份

`GLOBAL_DEFAULT`编码不是任意客户端可领取的能力。系统身份来自同策略既有已发布的可信默认记录，初始由044种子建立；只在服务器复制时赋予protectedRule/productMode。普通create生成RR编码，不接受自定义系统编码；直接草稿中GLOBAL_DEFAULT必须能对应可信预置链，未初始化策略不能借草稿新建默认。

默认规范形状：编码GLOBAL_DEFAULT、保护=true、名称及rulePriority等受保护字段沿可信原值，AUTO、ENABLED、四维ALL、商品ALL、各范围明细空、主供应商空、最高供货价阈值保持原值（044为null）、无固定候选。三个策略必须互异且完整；允许重排与修改版本共享权重，不能改rulePriority冒充“调整优先级”。

管理编辑、状态接口、删除、直接草稿、后继发布和直接publish都遵守此边界；任何普通规则protected=true、假GLOBAL_DEFAULT、重复/缺失/停用默认均拒绝。不保留“无活动策略由普通create自动引导首版”的旧入口；缺默认是初始化或存量修复问题。

普通规则四个旧范围均ALL而SKU为SPECIFIED仍合法，属于七级形状的末级但**不是系统默认身份**。因此不能用 RoutingRuleScopeTier.GLOBAL_DEFAULT 的枚举名判断免选品。

### 6.2 同范围判重

启用集名称唯一保持现有trim后口径，不改变名称128校验或大小写政策。完整范围键为五元组：

```text
(分销商 mode+有序规范集合,
 项目 mode+有序规范集合,
 类型 mode+有序规范集合,
 商品 productMode+有序规范SKU集合,
 有效供应商 mode+有序规范供应商集合)
```

这里“有序规范集合”只用于相等比较，去重后按编码排序；ALL使用明确模式、不枚举当前全库。AUTO+SPECIFIED取候选供应商集合；FIXED取主供应商单元素并归SPECIFIED；AUTO+ALL取ALL。业务判重不拼接未经转义的逗号字符串，直接比较结构化列表；复用一个routing应用层判重表达，供Command及Publication草稿/数据库再验证三个入口使用，避免候选数量当集合身份。

候选执行顺序独立保留，调换候选顺序不改变判重范围但改变配置摘要。范围相交但集合不完全相等不是重复，不新增“所有相交规则禁止”的策略。启用前重查；停用不参与同范围/名称判重，但仍需商品与默认等结构完整。

### 6.3 配置摘要与D4内容比较

新摘要沿用SHA-256与稳定规则编码排序，增加明确新格式标识和productMode/规范SKU集合；三项权重直接来自版本。维度集合换序不改摘要，策略顺序、候选priority或动态检查参数改变则改摘要。采用固定字段顺序、无缩进的UTF-8 JSON，根字段依次为digestSchemaVersion（2）、policyCode、versionName、validFrom、validTo、weights、rules；规则字段按既有digest的业务字段顺序，在supplierCodes之后加入productMode、skuCodes，末尾加入candidates。范围集合按编码排序，候选按supplierCode排序但保留其priority及全部检查参数；null显式输出，摘要时间单独固定为 `yyyy-MM-dd'T'HH:mm:ss.SSS`。命令时间先按数据库 `DATETIME(3)` 截断至毫秒，再写库和计算摘要，避免同秒不同毫秒摘要碰撞及纳秒尾数导致重建漂移；HTTP展示时间仍沿§4.1，不改变旧已发布摘要。使用JSON标准字符串转义，不用含糊分隔字符串；不将商品当前名称/价格/库存、created/updated元数据加入匹配身份。

保留原摘要覆盖的版本名、有效区间等字段，避免借本次重定义其它契约；已发布旧摘要不重算。新草稿发布前使用库内规则/范围/候选/版本权重重建同格式内容核对摘要；不匹配拒绝，不悄悄重签。

D4比较只取规则业务字段，不取版本ID、行ID、权重、摘要、created/updated。包含名称、旧范围、SKU集合、模式、主供应商、候选顺序/检查参数、策略顺序、阈值、rulePriority、status、保护身份。

## 7. 草稿、后继发布与权重

### 7.1 单次管理写事务

沿用 supplyChainTransactionManager、现有锁和乐观冲突策略，不新增锁序列/重试：

1. 取得数据库now，定位当前活动策略及唯一生效版本；缺合法默认或缺已冻结权重时返回明确配置错误，不走普通bootstrap。
2. 批量读取完整规则、全部scope（包括SKU）、候选与可信元数据，应用一个业务补丁；其余规则不丢范围和检查策略。
3. 校验默认、SKU/引用、启用集名称与完整范围；选择本次显式提交权重，删除/启停则继承**当前生效版本**权重。
4. 调用原publishSuccessorStandardProductRules；核验closeVersion归属、状态、expectedVersion及区间；旧validTo关闭到effectiveAt，新validFrom=effectiveAt，区间为左闭右开。
5. 创建新草稿，写版本完整权重、全部规则/范围/候选与新摘要；重新核对可发布引用及保护约束，发布并追加原ROUTING_POLICY_PUBLISHED Outbox。
6. 任一步失败整笔事务回滚：不留关闭但无后继的区间、不改变当前权重/规则，不留下成功Outbox。响应成功指发布已完成；事务提交后才记录成功日志。

当前代码Command将Publication的IllegalStateException统一转版本冲突。新增商品/默认/快照校验必须抛明确ServiceException，不能被这一分支吞并成“请重试”；非业务系统异常保留因果，不为完成本次顺手重构无关异常体系。

### 7.2 独立草稿与未来版本

createDraft只写DRAFT与完整版本权重，删除现有更新policy三权重的逻辑；底层CreateDraftCommand和HTTP weights均要求显式完整权重，不允许“省略=40/30/30”。策略身份行旧权重列为兼容结构保留，新运行和当前查询不读、不回写；新策略首次身份记录若仍需满足旧非空列可写显式输入值，但不是运行真相，也不允许绕过默认初始化。

publish按原状态/expectedVersion/重叠/活动策略约束推进；新权重随validFrom生效，不按publishedAt生效。当前查询取数据库now对应版本，运行取RoutingInput.businessTime对应版本，均读同版本三权重。保留原nextFactBoundary时效计算和Outbox事件，不另建权重缓存；现有目录/资格Reader须以版本有效边界重新判断，不能缓存今天权重用于未来或旧时刻。

不增加表单权重并发令牌：按原完整资源写入语义，显式提交旧表单权重即重新发布所提交值。UI明示全局共享影响，但不偷偷把每条规则权重改成独立值。

### 7.3 规则编辑元数据

既有rule.createdBy/createdAt/updatedBy/updatedAt直接承载D4，不加第二套字段。Publication从可信已发布前驱与当前操作上下文推导，HTTP RuleReqVO/RuleDraft不允许客户端指定历史人/时间。

| 内容比较结果 | 创建元数据 | 更新元数据 |
| --- | --- | --- |
| 规则首次出现 | 本次配置操作人/数据库时刻 | 同左 |
| 同ruleCode业务内容完全不变 | 保留前驱created | 保留前驱updated，包括旧空值 |
| 同ruleCode业务内容变化 | 保留前驱created | 本次配置操作人/数据库时刻 |
| 仅版本共享权重变化 | 规则不变 | 规则不变 |

直接草稿创建先按前驱内容推导；publish跨时间再次比较发布时的前驱，更新尚未发布草稿的元数据后封存：不变项承接前驱；发生覆盖的变化项使用该草稿version.createdBy/createdAt表示配置提交事实。发布人/发布时间仍在version.publishedBy/publishedAt，不把“另一人发布草稿”当作规则编辑。元数据调整不改变配置摘要。

后继发布在关闭旧区间前保留可信前驱上下文供内部复制；直接publish从同策略已发布时间线选前驱，不相信请求历史元数据。旧克隆行原值不能还原真实编辑者，原样继承并在交付注明历史限制。

T5实现约束：库内批量读取规则时同时保留规则行与业务草稿表达，避免再次逐规则查询元数据。内容比较复用摘要中的单条规则规范字段映射（不含版本权重/时间/发布人），集合排序、候选按供应商编码排序但保留priority及检查参数，不能把列表顺序差异误认成编辑。管理端复制其它规则或编辑目标但候选顺序不变时，原样继承合法非连续priority（如0、10）；仅新增/增删/重排候选时按当前约定重编号，不能因复制而制造业务差异。草稿创建和发布封存共用同一继承逻辑；发布复核摘要成功后，只更新尚未发布规则的四个元数据字段，显式写入历史空用户值，不能因ORM忽略null而保留草稿创建人的伪编辑事实。不增加客户端元数据字段、数据库列或额外重试。

## 8. 运行匹配与冻结

### 8.1 匹配算法

SupplierRoutingApplicationService在应用层从input.platformSkuId取得可信skuCode及SPU.productType；不要求外部订单额外传SKU编码。规则和scope批量读取后交给无数据库裁决逻辑：

```text
选择businessTime对应唯一已发布版本，要求完整权重
→ 跳过DISABLED
→ 检查分销商、项目、类型编码命中
→ SPECIFIED：要求PLATFORM_SKU包含当前skuCode；ALL：通过
→ 按(商品特异性SPECIFIED先、七级tier、rulePriority升序、ruleCode字典序)取首条
→ 沿用AUTO/FIXED候选构造、Offer解析、资格检查、三策略比较
→ 返回选中事实及版本排序配置
```

七种旧形状与顺序保持RoutingRuleScopeTier现值；不加第八级，不允许仅因有SKU就开放新的FIXED形状。两个候选规则商品特异性不同，即使旧tier/priority更高也由SPECIFIED先；相同特异性时保持旧裁决。保留真实同键冲突拒绝，但冲突判断也包含商品特异性，不能把不同特异性误报同组。

匹配到指定规则却没有合格供应商时沿用现有拒绝，不自动尝试下一条通用规则；这是“规则回退”，与停用/范围不命中继续比较不同。下架商品保留规则不使其获得受理资格，商品中心/现有Reader继续按当前上下架、价格与供给判断。

T6实现约束：沿用现有应用层无数据库裁决方法，增加可信skuCode输入；入口已读取并校验的SKU向匹配层传递，不为取得编码再次查SKU。scope仍按版本规则ID集合批量读取，商品特异性同时进入排序和同键冲突判断。版本三权重与命中规则的三策略构造同一不可变RoutingSortConfig，选路和快照使用同一对象，不在履约层重查或重算。

### 8.2 快照版本2

RoutingSnapshot增加skuCode/productMode及实际RoutingSortConfig（或等价不可变字段），保留policyId/versionId/versionNo/configDigest/ruleId/ruleCode/decision/nextFactBoundary。不能在border回查当前版本权重，不能为此让domain访问catalog。

新轮次snapshotSchemaVersion=2，factSnapshotJson.schemaVersion=2，保留现有字段并增加：

```json
{
  "schemaVersion": 2,
  "skuCode": "SKU_A",
  "matchedRuleCode": "RR20261109001",
  "productMode": "SPECIFIED",
  "strategies": ["PRICE", "STABLE", "COMPOSITE"],
  "weights": {"stability": 60, "price": 20, "timeliness": 20},
  "distributionUnitPriceCents": 1000,
  "candidates": []
}
```

示例空candidates仅说明结构，真实写入仍保留原有全部候选资格事实；候选checkSnapshotSchemaVersion仍为1，因其检查JSON未变。routingInputDigest纳入skuCode/productMode/实际权重并带新格式标识，同时保留原输入与版本摘要，不改变履约请求幂等键、供应商原单身份或资金凭证。

T6摘要格式2按以下顺序以 `|` 分隔，UTF-8编码后SHA-256：`2|buyerCode|buyerSkuCode|quantity|policyVersionNo|configDigestHex|distributionUnitPriceCents|skuCode|productMode|stabilityWeight|priceWeight|timelinessWeight|first|second|third`。三策略按实际执行优先级排列；路由摘要格式与履约幂等指纹、候选检查JSON分别演进。历史格式1摘要及事实JSON保留原值，重放不迁移。

旧schemaVersion=1按旧结构读，缺SKU模式/权重显示未冻结，不回源新规则补造。历史配置商品页是当前主数据投影，不作为历史运行证据；运行证据以轮次冻结事实为准。

## 9. 前端状态与交互

前端仅修改独立仓库真实src/api/routing、src/views/supplier/routing/rule及分销/项目详情，不在本后端仓库aifuli-ui另做一份页面。

| 状态/动作 | 行为 |
| --- | --- |
| 新增打开 | 清空skuCodes，读取GLOBAL_DEFAULT详情中的当前权重；加载中禁保存，失败明确可重试，不初始化固定40/30/30冒充当前值 |
| 编辑打开 | 获取完整skuCodes与版本ID，按关联分页显示；只加载首屏不能覆盖完整集合；读取失败不允许以空集合继续保存 |
| 打开新增商品弹窗 | 复制表单完整选择到弹窗暂存Set，以skuCode作row-key；翻页仅更新本页勾选差分，不能清掉其它页 |
| 弹窗确定/取消 | 确定合并SKU身份与已加载行缓存；取消丢弃暂存，不发写请求；取消整表单同理 |
| 移除某SKU/全部 | 只改本地完整集合；为空阻止保存并使用已确认详细提示；不立即删除服务端关联 |
| 更改分销商/项目/类型 | 保留已选SKU，重查可选目录；已加载行可提示类型不符，未加载项不臆断为有效；最终由服务器完整验证并定位错误 |
| 默认规则 | 显示全部SKU（含后续新增）；无选品、删除、停用操作；名称/模式/范围/状态只读；只开放策略拖拽与共享权重 |
| FIXED | 只允许现四维全指定形状，隐藏自动策略/权重编辑区；提交保留读取/初始化的合法原值，切回AUTO恢复本地编辑值 |
| 保存失败 | 保留表单与所有SKU，状态开关失败恢复原状态；不能以HTTP响应到达当作成功 |

查询允许取消后重新打开或切换目录；表单详情、候选页与只读商品页仅接收当前一次查询的响应，迟到响应不得覆盖另一规则/版本或目录。商品明细加载失败只影响投影展示，完整身份集合仍由详情持有；详情/新增权重读取失败则禁止保存并提供显式重试。

RouteRule列表类型与详情类型区分，详情skuCodes必有、列表不假装携带；新增商品查询与已配置查询独立类型，不复用SPU分页结构。金额仅展示时分转元；建议价不可用显示原因，不在浏览器算新公式。查询更新时间统一ISO本地字符串。

列表增加routeMode筛选、商品摘要和“查看商品”，查看传列表policyVersionId。新增项目“路由配置”只读标签调用现有getPage(projectCodes=[当前项目],status=ENABLED)，不新增项目规则API；分销商现有标签继续getPage(distributorCodes=[当前分销商])，多分销商规则展示裁剪为当前分销商（ALL仍显示全部）。这些标签是适用配置列表，不冒充对某订单的唯一最终命中结果。查询故障显示失败/重试，不显示正常“无规则”空态。

## 10. 新库、存量切换与回滚

### 10.1 新库与种子兼容

044继续负责初始化，不重跑、不复制插入第二条默认。增量SQL先增加结构，旧规则productMode=ALL只补充原有范围表达，不重算历史摘要。

仅对可证明仍是原044种子的单版本策略补原始40/30/30版本快照：同时核对policyCode/routingType、只有一个版本、versionNo=1、原种子versionName/publishReason及零摘要、只有一条规范GLOBAL_DEFAULT、原策略权重仍40/30/30、无额外scope/候选。不是只按versionNo或policyCode回填；条件不符不猜权重，列入存量切换。该受限补全保留原种子摘要，不声称它满足新摘要格式；新应用只对这种已核实种子保留历史摘要，后续新草稿必须新格式。

MySQL DDL不是整份脚本可事务回滚的普通DML；迁移失败按Liquibase真实状态诊断，不能声称rollbackFor会撤销DDL。需验证全量建库和从071升级两条路径、约束名、注册顺序与重复执行行为。

### 10.2 存量发布门禁

**2026-11-13 本次测试环境范围调整（用户确认）：**只按新配置验收，不兼容旧数据和旧业务时间重新计算。下列存量规则导出、逐条SKU映射、历史权重回填、旧草稿重建及旧businessTime兼容不作为本次测试环境交付前置条件，也不新增相应兼容代码。保留本节作为未来需要承接存量时的参考，不宣称这些步骤已完成。新库迁移、唯一合法默认、新规则非空SKU、版本权重及发布事务约束保持；本地验收使用可销毁库和新建配置，不依赖旧规则。忽略存量不授权删除共享数据或原地修改已发布版本；提交、推送、共享写入和部署仍需对应授权。

本次验收路径：新库初始化 → 默认读取 → 新建/编辑选品保存与查询 → 当前版本实际选路 → 新订单schema2冻结；补充默认保护、空集合拒绝、状态及删除后继一致性。前端测试、真实MySQL/HTTP/权限契约与浏览器接真实本地后端的结果分别记录，不将隔离HTTP挡板等同于真实后端联调。

1. 只读导出活动策略、当前/未来已发布版本区间、默认完整性、非默认ALL、旧草稿、版本权重和旧businessTime调用路径；不在本轮连接共享库执行写入。
2. 运营逐条确认旧通用规则目标SKU集合；停用规则也须映射或由运营明确删除。不得自动展开全库、自动停用或直接修改旧行；无映射就阻塞切换，不阻塞纯设计工作。
3. 在隔离MySQL演练后继版本一次承载完整SKU集合、合法默认及明确当前共享权重；旧版本权重保持未知，不回填今天值。当前Command的“缺快照拒绝”不得成为迁移死结：受控切换通过Publication的显式完整规则/权重命令完成，不调用依赖旧快照继承的普通启停/删除。
4. 已发布未来版本不会自动获得新契约，必须在切换清单中逐一处理；不覆盖、删除未来已发布数据以绕过重叠。存在不兼容未来版本时，不放行新应用受理，另取具体修复方案与授权。
5. 未发布旧草稿缺SKU或版本权重直接拒绝发布，按新契约重建。旧businessTime如果命中空权重版本，新的route明确报配置错误；既有不可变报价/轮次重放不得重新路由。已核实CurrentSupplyEligibilityReader.readProject使用本次数据库时刻替换请求businessTime，readBuyer也取本次数据库时刻，因此这两个入口不会仅因携带旧请求时间选中旧版本。发布前继续核对其它直接route调用是否存在切换前时刻的重新计算需求；发现真实需求则先取得专项兼容方案，不能静默回退当前权重，也不将尚未核实的调用认定为生产故障。
6. 停写/受理、处理在途、发布后继、启新后端、前端上线与放量须在批准窗口执行；本文不是停机/发布授权。共享迁移、发布和验收写入分别授权。

### 10.3 回滚

新结构先兼容读不代表旧程序可安全写；禁止旧/新程序混写SKU规则。新规则生效后优先回滚到理解新结构的修复版本；旧二进制忽略SKU会扩大范围，不能直接回滚继续受理。确需旧版必须先有获批兼容后继规则和权重方案。保留新列/历史范围，不在线DROP或原地恢复历史摘要。

## 11. 权限、日志与故障责任

权限复用§4，不新增跨进程RPC或system_*表查询。更新人名称仍由前端已有system查询解析，停用/历史未知用户展示ID或未知，不拿当前登录人替代。

遵守2026-10-04日志规范：应用编排层记录规则编码、版本ID、SKU数量、发布结果和elapsedMs；沿用trace-id/traceId，参数化单行稳定动作标签。成功在事务提交确认后记录，ServiceException由既有HTTP边界单行WARN；中间层不重复堆栈。配置摘要和Outbox是事实关联，日志不是配置权威存储。不打印完整SKU大集合或敏感请求报文，不扩大本轮数据记录授权。

新增接口读库失败正常上抛，不捕获后返回空列表；价格依赖不可用使用Resolver明确状态，数据库故障不能伪装成“建议价未就绪”。本轮不改网关、线程池、ELK或其它七个独立进程配置。

## 12. 测试、联调与验收矩阵

本章为完整验收矩阵，不表示全部已通过。2026-11-11已完成T2模型、T3查询、T4保存发布、T5运行权重与元数据及T6运行匹配与冻结的本地验证，逐项结果和全量检查限制见§13及集成测试记录；前端及存量切换仍待实施。实现时先让新契约回归在旧代码失败，再实现；沿用实现方案T2–T8，无需为每个私有helper增加永久测试。

| 编号 | 区分正确/错误实现的输入与可观察预期 | 主要覆盖位置 |
| --- | --- | --- |
| Q1 | A目录={1,2}、B={2,3}、项目P={2}：A+B+P只返回2；合法空目录不退全库；非法归属报错 | RoutingProductOptionsIntegrationTest |
| Q2 | 一SKU关联两个项目，total=1；同SPU不同SKU独立分页；跨页无遗漏/重复；keyword命中SKU与SPU | RoutingProductOptionsIntegrationTest |
| Q3 | 候选排除下架/归档；已配置页保留下架/归档/缺失占位；末页、空页、ALL=null | 新RoutingRuleProductsContractTest及catalog回归 |
| W1 | 普通空SKU、假protected、假GLOBAL_DEFAULT、改默认名/模式/停用均拒绝；默认只改策略/权重成功 | SaveSupport、Command、Controller现有测试 |
| W2 | 下架SKU属于规则A可保留，复制到B不可新增；草稿后目录移除/归档，发布拒绝且当前版本不变 | WriteIntegrationTest及Publication回归 |
| W3 | 改A后B SKU不丢；删除/启停同样；两个同数量不同供应商集合不误报，集合换序为同范围 | Command/Publication及真实MySQL |
| P1 | v1=60/20/20，草稿v2=40/30/30：当前选路不变，发布后到validFrom才改变，边界两侧验证 | PublicationSuccessor与SupplierRoutingApplicationServiceIntegrationTest |
| P2 | 在关闭旧区间、新版本/范围写入、Outbox前后注入失败：旧区间/权重/规则/Outbox均无半完成 | 真实事务集成测试 |
| P3 | 部分空权重、负值、总和99被MySQL拒绝；旧全空可读历史但不运行/发布 | Liquibase真实MySQL |
| M1 | 只改A名称后B编辑人/时间不变；仅改共享权重全部规则不变；直接草稿由另一人发布不冒充编辑人 | Publication/Query公开结果 |
| R1 | SPECIFIED低tier胜ALL高tier；SKU命中但项目不符不胜出；同特异性保留七级裁决 | SupplierRoutingRuleMatchingTest |
| R2 | 同SPU新增SKU回落默认，停用指定规则回落；指定规则无合格候选拒绝，不试通用规则 | 匹配与真实运行集成 |
| R3 | 下一版变更不影响旧轮次；新JSON为2且权重真实，旧JSON不补造；候选检查JSON仍为1 | Acceptance与路由审计回归 |
| F1 | 跨页选择、取消、移除全部、改范围后错误、读取权重失败、默认只读、FIXED限制 | 前端真实API/SFC测试与浏览器 |
| C1 | 未授权GET拒绝；显式草稿版本不可查；历史商品集合固定、当前商品展示变化有说明 | HTTP契约与架构门禁 |
| D1 | 全量新库、071升级、种子条件逐项反例、映射未完成/未来版本未处理禁止切换 | 可销毁MySQL迁移演练 |

执行全供应链适用单元/架构、契约、真实MySQL集成及前端测试/类型/lint/构建；其它模块单测按仓库约定跳过。真实数据库使用supply-chain-integration profile与Testcontainers；禁止把共享JDBC传给自动建库测试。前端必须实测并截图检查新增跨页、空集合、默认、FIXED、下架回显状态，不只跑编译。新增端点通过SupplyChainModuleArchitectureTest，不弱化门禁。

Maven的Surefire单元选择与Failsafe集成选择分开：定向-it.test选择实际IntegrationTest/ContractTest，完整集成可不限定it.test；不要只设置-Dtest就声称它约束了Failsafe。部分旧名为*Test但使用Testcontainers，准备Docker并按实际依赖执行。联调前置与结果维护在[集成测试记录](../../集成测试.md)的本次专项条目中，NOT_RUN不转写PASS。

## 13. 交付状态

2026-11-09，用户在后续实现Thread明确指示“根据这个Thread任务中完成的详细设计开始进入代码实现”。首批实现为072增量迁移、productMode及版本三权重DO映射；未修改044及历史摘要。真实MySQL验证全量新库、071升级、重复启动、原种子识别反例、权重CHECK和Mapper读写；78项定向单元/架构回归及22项集成测试通过，详见[集成测试记录](../../集成测试.md)本专项条目。

2026-11-09继续完成T3：新增两个路由商品GET；catalog按SKU及目录EXISTS过滤后分页并批量投影，路由按固定已发布版本的PLATFORM_SKU关联分页。显式历史/未来已发布版本可查，草稿和其它routingType不可查；ALL不展开，失效/缺失商品保留。非对称目录、去重/分页/keyword放在新增 `RoutingProductOptionsIntegrationTest` 真实MySQL验证；固定版本集合/当前商品展示及ALL放在扩展的 `RoutingRuleAdminIntegrationTest`；新增 `RoutingRuleProductsContractTest` 验证HTTP绑定、ALL的null总数、页边界与拒绝权限。

T3最终定向验证83项单元/架构、63项集成/契约通过，Maven `verify`成功。另尝试供应链全量单元/架构：API127项通过，server2510项中电影连接器 `MovieLxConnectorLifecycleTest` 的1项报映射Lambda缓存缺失；未修改HEAD副本同样复现，未在T3修改或跳过，不宣称全量门禁通过。目录EXPLAIN仅为小样本执行计划，不等于生产性能验收。命令及证据见[集成测试记录](../../集成测试.md)。

2026-11-10完成T4：普通规则非空SKU保存、可信默认保护、后继完整复制、五维结构化集合判重及详情完整SKU回显。下架保留仅来自同策略同规则可信已发布前驱，仍复核目录/类型；归档、缺失或父SPU不可用拒绝。草稿与直接发布重查默认及商品事实，库内重建schemaVersion2摘要核对SKU、候选参数、区间毫秒与版本权重，不自动重签；错误回滚旧区间、后继版本、范围及Outbox。权重冻结和查询切换版本快照已做，运行来源和D4元数据仍属T5。

T4联合 `verify` 通过117项定向单元/架构及发布测试、184项集成/契约，失败/错误/跳过均0；追加重新启用冲突场景后Command全21项复跑通过。只读独立审阅未发现阻止T4交付的重要问题。全量单元尝试API127项通过，server2537项仍有1项既有电影连接器Lambda缓存错误；不声称全量门禁通过。日志、命令及前置条件见[集成测试记录](../../集成测试.md)。

2026-11-11完成T5：运行时读取businessTime对应已发布版本权重，任一缺失明确拒绝；草稿不影响当前选路，未来版本到validFrom才切换。创建/发布共用业务内容规范化与元数据继承，发布前重新核对真实前驱；不变规则继承四字段，变化保留created、updated取配置提交事实而非发布人，支持历史null用户。未重排的候选保留原priority，新增/重排才编号，priority仍纳入摘要及编辑判断。真实MySQL覆盖跨时间前驱、另一人发布、仅权重不改编辑事实及Outbox失败回滚。

T5最终联合 `verify` 通过163项定向单元/架构及真实发布测试、184项集成/契约，失败/错误/跳过均0；独立审阅发现的候选重编号问题已修复并复核撤销阻断。另执行全量单元检查仍有既有电影连接器Lambda缓存错误，不声称全量门禁通过；具体执行结果与红绿证据见[集成测试记录](../../集成测试.md)。

2026-11-11完成T6：可信SKU编码进入批量规则/范围匹配，SPECIFIED先于ALL，再沿用七级、优先级与编码裁决；同SPU新SKU不继承旧SKU规则，停用回默认，无合格候选不回退规则。选路实际使用的RoutingSortConfig随SKU/商品模式进入不可变RoutingSnapshot，履约新轮次及事实JSON为2，保留价格/候选并新增策略和权重，候选检查版本仍1，路由输入摘要独立升级格式2。旧轮次不随新配置改写，旧schema1及旧摘要重放不补造。

T6最终联合 `verify` 通过167项定向单元/架构及真实发布测试、187项真实MySQL/HTTP/权限/迁移/历史订单契约，失败/错误/跳过均0。独立只读审阅未发现实现阻断项，两项回归补强已落实并通过。全量单元检查API127项通过、server2550项仍有1项既有电影连接器Lambda缓存错误，不声称全量门禁通过，证据见[集成测试记录](../../集成测试.md)。

T2业务保存读回已贯通，T7–T8待完成。列表/详情当前复用同一record、列表省略skuCodes，尚未拆成独立响应类型；外部详情完整集合与列表不展开契约已有回归。前端尚未使用新接口。未连接共享库、未执行共享DDL或数据写入，未提交、推送或部署。旧空权重版本重新路由必须在T8切换前处理，不能用当前权重兜底；存量SKU映射、运行性能、切换窗口与真实端到端仍未验证。
