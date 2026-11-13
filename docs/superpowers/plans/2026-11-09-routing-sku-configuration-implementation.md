# 路由规则 SKU 配置与发布一致性实现方案

> **For agentic workers:** 执行时使用 `executing-plans` 按任务推进；独立任务确需并行时再使用 `subagent-driven-development`。本文已评审通过，不构成业务代码、共享数据库写入、提交、推送或部署授权。

**评审记录：**2026-11-09，用户确认“评审通过”，随后确认“四项待决策采取你的建议方案”。方案整体及 §2 的 D1–D4 均已定案；原存量逐条SKU映射门槛已由2026-11-13用户确认在本次测试环境豁免（见T8），不表示已迁移。共享写入及发布授权仍单独取得。

**实施记录：**2026-11-09，用户后续明确指示依据详细设计进入代码实现；授权本地代码及隔离测试，不延伸至共享库写入、提交、推送或部署。首批落地T2数据库与DO基础，随后完成T3两个只读商品接口；2026-11-10完成T4 SKU保存、默认保护、完整复制及五维判重的本地验证。T5–T8尚未完成。

**Goal:** 在现有规则管理和后继版本发布体系上，实现 SKU 选品、指定商品优先命中、全局默认规则保护及共享权重发布一致性。

**Architecture:** 复用六个规则接口；新增两个只读商品接口，商品中心负责商品查询与价格投影，路由应用层负责规则关联和发布。范围、权重随版本冻结，运行时读取对应生效版本；不另建规则系统，不引入新的远程调用或进程。

**Tech Stack:** Java 21、Spring Boot、MyBatis Plus、MySQL 8.x/Liquibase、JUnit/ArchUnit/Testcontainers；独立前端仓库 Vue 3、TypeScript、Element Plus、Node test。

## 1. 输入、优先级和交付范围

### 1.1 基线

- 需求：[路由规则配置原型：后端接口需求分析](https://ampcode.com/artifacts/3c2631c7-7695-4e55-8d16-c669331792e4)，**revision 3，2026-11-09 更新**。
- 评估：`docs/superpowers/specs/2026-11-09-routing-consolidated-reassessment.md`；前次原报告及评审保留。
- 详细设计：[SKU配置、匹配与发布一致性详细设计](../specs/2026-11-09-routing-sku-configuration-detailed-design.md)，依据本方案细化，用户已指示进入实现；按其契约与门禁执行。
- 后端：`/Users/mac/codespace/supply-hub-dev-1106-routing-rules`，HEAD `d55c41e495d0ec327bac096ffbb963a05d238802`。
- 前端：`/Users/mac/codespace/supplychainhubweb`，HEAD `181e55145f2ef948ab57b792a41c7de3f4e6596e`；已有暂存 `tests/supply-config-retirement.test.mjs` 不属于本方案改动。
- 仍限虚拟卡券/直充的标准商品路由，不扩大电影、点餐、淘宝闪购、拆单或多数量履约。

### 1.2 已明确业务契约

| 项目 | 实施契约 |
| --- | --- |
| 商品粒度 | 保存平台 SKU 编码；选择同 SPU 的 SKU A 不自动包含 SKU B，也不自动包含未来新增 SKU |
| 运营规则 | 新增及后续编辑必须至少选择一个 SKU；移除最后一个不能变成 ALL |
| 默认规则 | 服务端识别 `GLOBAL_DEFAULT`，全维度 ALL、AUTO、ENABLED、受保护；覆盖全部及未来 SKU，只能改三个策略顺序和共享权重 |
| 选品查询 | 新增路由专用只读契约，接受分销商、项目、商品类型，不使用 management-page 的排除语义 |
| 命中顺序 | 先满足分销商/项目/类型等条件，再让指定 SKU 规则优先于通用规则；同组内保留七级与现有内部裁决 |
| 库存 | 平台 SKU 录入库存，不是候选供应商实时库存之和 |
| 权重初始化 | 新增读取 `GET /supply-chain/routing-rules/GLOBAL_DEFAULT`；不新增 current-settings；失败时不回退为 40/30/30 冒充当前值 |
| 初始化 | 保留已注册 044，新增增量迁移；不改已执行 SQL，不重复插入默认规则 |

本方案修订既有设计中“权重仅存策略身份行”“默认规则可停用”“仅按七级而不比较商品特异性”的部分；其它既有设计保持。2026-11-09已在 `2026-09-23-order-frontend-alignment-and-routing-prd-model-design.md` §5 和 `2026-09-24-standard-order-routing-execution-design.md` §2/§3 补充后继详细设计引用与修订摘要；新设计仍待评审，不表示代码已改变。

### 1.3 方案取舍

| 路径 | 取舍 |
| --- | --- |
| **推荐：扩展现有 scope 表与版本模型** | SKU 也是规则范围，复用范围读取/复制；新增权重版本列，统一草稿与运行事实。改动覆盖必要链路，不制造第二套发布系统 |
| 新建独立规则商品关联表 | SKU 若需逐关联属性或独立生命周期才有价值；当前只保存范围身份，增加 Mapper、复制和查询链路没有足够收益 |
| 重做规则/策略 API 与任意维度匹配引擎 | 会逆转既有七级与发布设计，超出本次确认内容，不采用 |

## 2. 已确认业务决策与迁移门槛

以下 D1–D4 **均已由用户确认采用推荐方案**，作为后续实现和验收契约，不再重复询问。D3 确认的是处理策略，具体存量规则的 SKU 映射仍须运营逐条核对；共享库写入及切换发布仍须取得对应授权。

| 决策编号 | 已确认方案 | 受影响任务 |
| --- | --- | --- |
| D1 选品集合 | 查“对象已配置目录”：同维多选并集，不同维交集；无条件维度不限制；分销商取有效 BuyerProduct，项目取可采购 ProjectListing；类型取 SPU.productType | T3 查询及 T4 范围校验 |
| D2 新增与历史商品状态 | 新增仅可选择当前上架 SKU；已有选中下架 SKU 保留并显示状态，规则可编辑，运行资格仍按商品中心判断；已归档/缺失编码保留占位，提交须显式移除或恢复，不能悄悄丢失 | T3/T4/T7 |
| D3 存量非默认通用规则 | 原方案为导出、运营映射及后继切换；2026-11-13用户确认本次测试环境只验收新配置，不执行存量映射或旧时刻兼容，不清库 | 本次T8豁免存量切换；共享环境另取授权 |
| D4 列表编辑元数据 | 更新人/时间表示稳定 ruleCode 的最后业务配置修改；版本发布时间保留在策略版本，不冒充每条规则修改。旧历史只能保留原有值，不反推真实编辑人；复制未改规则保留元数据，共享权重改变不重写全部规则编辑人 | T5 元数据部分 |

D1 的示例：分销商 A={SKU1,SKU2}、B={SKU2,SKU3}，项目 P={SKU2}，类型包含 SKU1/2/3；选择 A+B+P 时结果只有 SKU2。空结果必须保持空，不转查全库。项目同时指定分销商时仍按已有“项目必须属于至少一个所选分销商”校验，非法组合返回业务错误。

未确认任意范围组合，因此维持 `RoutingRuleScopeTier` 七种形状。FIXED 仍只能用于当前支持的四维全指定组合；UI 明确限制，不以“选了 SKU”作为放开组合的理由。若要支持类型固定/全局固定，另行修订模型，不夹带进本次。

## 3. 接口与前端契约

路径省略 `/admin-api`；沿用 `CommonResult`、现有权限表达式、错误码风格和整数分金额。所有新增 HTTP 映射必须显式 `@PreAuthorize`。

### 3.1 保留六接口

| 接口 | 修改 |
| --- | --- |
| `GET /routing-rules` | 新增可选 routeMode；商品摘要 productMode/productCount；不为每条列表记录展开全部商品详情 |
| `GET /routing-rules/{ruleCode}` | 返回 productMode、完整轻量 skuCodes、productCount；weights 读取同一生效版本；protectedRule 仅为可信响应 |
| `POST /routing-rules` | 新增 skuCodes 非空；productMode 由服务端设 SPECIFIED，不接收免选品身份 |
| `PUT /routing-rules/{ruleCode}` | 运营规则仍非空；默认规则允许空 skuCodes，只有策略顺序/权重可改，其余提交值必须与可信原配置相同 |
| `PUT /routing-rules/{ruleCode}/status` | 拒绝默认规则 DISABLED，重复 ENABLED 可按原幂等语义处理；其它规则启用重新校验完整组合 |
| `DELETE /routing-rules/{ruleCode}` | 保留拒绝删除默认规则；其它删除仍走后继发布 |

上述路径完整前缀均为 `/supply-chain`。集合参数继续重复键序列化。时间参数统一为无时区偏移 ISO 本地时间 `yyyy-MM-dd'T'HH:mm:ss`，后端可采用现有控制器已使用的 fallbackPatterns 兼容空格格式；查询区间继续包含起止点，不新增“整日”推断。

响应 `productMode` 只取 ALL/SPECIFIED。ALL 的 productCount 为 null，不用 0 表示全部；SPECIFIED 计去重 SKU 数。列表和详情均返回 policyVersionId，用于查看该次版本的商品集合。普通编辑页完整 skuCodes 用于整资源替换，分页商品接口仅加载展示行，不依赖加载过的页面重构全部集合。列表与详情用各自查询投影避免全列表携带大型 skuCodes。

写请求不新增 protectedRule/productMode 控制能力；不在普通保存 VO 中接受它们。底层管理员草稿 API 中也必须消除任意声明保护身份的能力，外部调用者不能自行创建 GLOBAL_DEFAULT 或提升普通规则身份。

### 3.2 新增 SKU 选品

`GET /supply-chain/routing-rules/product-options`

- 参数：distributorCodes、projectCodes、productTypeCodes、keyword、pageNo（默认1）、pageSize（默认20，沿用最大100）。
- 返回 `{list,total}`；total 计 distinct SKU，固定按 skuCode、内部 id 升序；过滤、去重、计数均在分页之前完成。
- 每行：skuCode/skuName、spuCode/spuName、coverUrl、商品类型/分类/品牌名称、marketPrice、suggestedSalePrice、建议价公式及可用状态/原因、totalInventory、fulfillmentType/展示名、SKU状态。
- 数据源归属 catalog。扩展 `ProductCatalogQueryService` 的 SKU 查询入口；复用 `SuggestedSalePriceResolver` 及现有字典、库存来源，不调用 SPU 分页后再拆分页，不复制价格公式。
- 按已确认 D1/D2，以 catalog/buyer 现有目录表表达过滤；优先 Lambda/EXISTS 能力，复杂多表才用参数绑定 XML。不要新增 Mapper 注解 SQL，也不要先读全库 SKU 到 Java 再分页。
- 新接口使用路由查询权限，限定本接口的商品只读投影；不移除其它商品端点权限、不跨库读 system/member；公共下拉仍保留各自已有权限。

新详情响应的增量字段示例（其余既有字段继续返回）：

```json
{
  "ruleCode": "RR20261109001",
  "policyVersionId": 123,
  "productMode": "SPECIFIED",
  "productCount": 2,
  "skuCodes": ["SKU_A", "SKU_B"],
  "weights": {"stability": 60, "price": 20, "timeliness": 20}
}
```

### 3.3 查看已配置商品

`GET /supply-chain/routing-rules/{ruleCode}/products`

返回 `{ruleCode,policyVersionId,productMode,total,list}`。SPECIFIED 按关联 SKU 分页、按 skuCode 稳定排序，携带与选品一致的商品投影；ALL 返回 total=null、list=[]。缺失商品保留 skuCode 与不可用状态占位，total 仍按配置集合计，不按可选商品计。

支持可选 policyVersionId：省略取当前生效版本，显式传值只允许查询该规则所属的已发布版本，不能拿该接口查看未发布草稿。前端“查看商品”传列表响应的 policyVersionId，避免点开时刚好切版显示另一集合；不增加逐行商品写接口。

规则端识别版本和关联；商品明细交给 catalog 批量投影。若新旧入口共用同一批量投影才提取方法，不增加透传 Facade/Adapter。不得每个 SKU 单独调用现有详情导致 N+1。

### 3.4 页面行为

- `RuleForm.vue` 新增 SKU 表格与选择弹窗：跨页选择以 skuCode 去重，取消弹窗只还原本地选择，取消整表单不请求写接口。
- 初次新增只读取 GLOBAL_DEFAULT 权重，不复制其 ALL/保护身份；读取失败保留明确失败状态，禁止带本地固定权重保存。
- 未选择提示：“无法保存路由规则：尚未选择适用商品。请点击『新增商品』至少选择一个 SKU；本次未选择商品不会被视为全部商品。”
- 移除全部提示：“无法保存路由规则：适用商品已全部移除，请重新添加至少一个 SKU。此次修改尚未保存，原配置保持不变。”前端可按本次操作区分文案，服务端统一 SKU 非空错误，不为两种提示新增持久化状态。
- 分销商/项目/类型变化后不自动清空既选 SKU；重新查询候选并展示不符合范围项，提交由服务端按已确认范围口径返回明细错误。
- 默认规则显示“全部 SKU（含后续新增）”，不展示选品按钮；除策略拖拽/权重外全部只读，删除与停用不可操作。直接请求仍由服务端拒绝，不能只依赖 UI。
- FIXED 隐藏不参与本条固定选路的策略/权重编辑区，保留服务端要求的原策略值和共享权重，不发明另一套固定策略；切换回 AUTO 时恢复本地配置。默认规则始终 AUTO。
- 列表增加 routeMode 筛选和“查看商品”，默认规则显示全部；既有分销商标签继续复用查询。项目详情路由标签作为 T7 一并补齐，不新增项目专属规则接口。

## 4. 数据模型、权重与元数据

### 4.1 最小数据库增量

在 `src/main/resources/db/changelog/releases/1.0.0/` 新增一个变更 SQL 并注册版本 changelog，编号以执行时当前最大编号后顺延，不能占用已被他人使用的编号。当前基线最大071。

| 表 | 变更与约束 |
| --- | --- |
| sc_std_routing_rule | product_mode VARCHAR(16)：ALL/SPECIFIED；历史行保持 ALL 语义，新普通规则必须 SPECIFIED |
| sc_std_routing_rule_scope | scope_kind CHECK 增加 PLATFORM_SKU；scope_code 存平台 skuCode，沿用(rule_id,kind,code)唯一键，无物理外键 |
| sc_supplier_routing_policy_version | 新增 stability_weight/price_weight/timeliness_weight 可空整型列；全空仅表示旧版本未冻结，非空必须三项0–100且和100；新草稿/新发布版本禁止空 |

不增加独立商品表、不增加独立全局权重 API、不复用供应商数量为集合身份。DTO中文注释与新增 DDL COMMENT 同义。

版本权重的 CHECK 必须显式区分“全空”与“全非空”，避免 MySQL 对 UNKNOWN 放行导致部分空值漏检；约束表达式为：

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

旧 rule 行的 product_mode=ALL 仅显式表达原有通用范围，不把它当成运营新建 ALL 权限。历史记录新增这一表述不重算历史 config_digest、不篡改范围集合；业务内容变更只在后继版本中进行。

### 4.2 SKU 与默认保护校验

- SaveSupport 只做请求结构、去空白/重复、枚举等校验；SKU 非空的豁免依赖可信规则身份，在 CommandService 加载当前规则后判断，不信任请求标记。
- 普通新增/编辑 productMode 一律 SPECIFIED；直接草稿、发布同样要求普通规则非空，不允许绕过管理端。
- 默认身份同时满足系统稳定编码、可信预置记录和规范形状；发现伪造保护普通规则、重复默认、缺默认或停用默认，拒绝发布并返回明确配置错误。普通请求不得借路径/请求字段创建预置规则。
- 每个新发布版本恰好包含一个合法 GLOBAL_DEFAULT；只可改策略排列/全局权重，名称、模式、范围、状态、保护身份、rulePriority、主供应商和阈值等全部保持可信原值。首次种子来自 Liquibase，不由普通 create 自动替代初始化。
- 编码存在/类型归属及 D1/D2 校验由拥有数据的应用层执行；不在纯 domain 中访问 Mapper。发布再次核实对象状态/引用是跨时间业务检查，不复制同一请求结构校验到每一层。

### 4.3 全量复制、判重和摘要

在 `MutableRuleState`、`NormalizedRulePatch`、`RuleDraft` 和 DO 投影中携带 productMode/skuCodes；所有复制路径包括新增、编辑、启停、删除都保留未改规则集合。

完整判重键由以下五个维度形成：分销商、项目、商品类型、商品范围、有效供应商范围。集合用于相等判重时去重并按稳定编码排序；AUTO指定取供应商集合，FIXED取主供应商单元素集合，ALL使用明确模式。供应商有序候选仍单独保序，用于执行顺序/同分裁决，不为判重而改变其顺序。两条不同SKU集合或不同供应商集合不能因大小相同被误拦；停用不参与判重，启用重新执行。

配置摘要新增 productMode/规范化 SKU 集合和版本权重。维度集合顺序不改变语义；策略顺序/候选优先级仍改变摘要。不把列表更新人显示逻辑或当前商品展示价当作匹配身份。

### 4.4 共享权重的唯一运行真相

推荐采用**同一生效策略版本的共享权重**，不是每条规则独立权重：

1. createDraft 只将权重冻结在新版本，不再更新活动策略身份行的权重；读取生效版本结果不变。
2. publish/后继发布在原事务和现有锁约束内完成版本状态、区间与 Outbox；运行和当前规则查询统一读对应版本权重。
3. 策略身份行的旧权重列保留为存量切换的只读来源，新代码停止将其作为当前值写入/读取。运行、管理端初始化和删除/启停继承都以生效版本为准，避免维护第二个可漂移的当前值；未来生效版本不能提前影响当前权重。
4. 新增从默认详情读取当前版本权重；删除/启停从当前版本继承。编辑提交的权重仍按现有“调整即全局共享”语义发布，页面必须明确提示影响全部规则。
5. 不新增锁或自动重试；沿用现有后继版本冲突处理。已有旧表单显式提交旧权重仍属于整资源写入语义，本次不未经确认增加乐观权重令牌。

迁移不可把“当前策略权重”冒充为所有旧版本的历史权重。旧版本权重未知保持空，历史回放显示未冻结；新运行版本必须由切换后继版本提供完整快照。切换前涉及旧 businessTime 的重新计算调用须专门核查，不能通过运行时无条件回退当前策略权重掩盖；见 T8 门禁。

### 4.5 更新人/时间（D4 已确认）

优先复用已有 rule 的 createdBy/createdAt/updatedBy/updatedAt，不再新增一套时间字段：复制未改规则时保留，新增写本次人/时间，实际修改的目标规则写本次人/时间；版本发布人/时间继续记录在 version。

可信元数据只从数据库旧规则及当前登录操作人产生，不接受客户端指定。直接草稿发布时与当前可信规则按业务内容比较后确定哪些规则改变，草稿创建时间不是所有规则的业务更新时间；全局权重改变属于策略变更，不强行修改每条规则编辑人。不能从旧克隆时间恢复真实历史，旧值原样保留并说明。

## 5. 运行匹配与历史解释

扩展 `SupplierRoutingApplicationService.matchRule/selectMatchedRule`：按本次 platformSkuId 解析稳定 skuCode，批量取得范围行，在候选规则满足其它适用条件后判断商品范围。

```text
跳过停用规则
→ 检查分销商、项目、类型命中
→ SPECIFIED 必须包含输入 SKU；ALL 为通用
→ 按 (商品特异性，七级 tier，rulePriority，ruleCode) 选规则
→ 按现有 AUTO/FIXED 解析候选并进行资格检查和排序
```

商品特异性顺序为 SPECIFIED 在 ALL 前。指定SKU但分销商/项目不命中的规则不能越权胜出；多个已命中SKU规则仍用原七级裁决，不重新按SKU数量打分，不新增“第八级”。同层现有冲突判定保留，不静默把真正冲突当成任意选择。

命中规则后若其候选全部不合格，保持现有拒绝语义，不再自动换到另一条规则试算；“规则回退”与“供应商失败降级”是不同机制，本次不新增这类回退。停用/范围不命中时才继续比较其它规则。

默认规则未来 SKU 自动覆盖，因为 ALL 不保存当前全库枚举。普通规则新增同 SPU SKU 不自动加入。

路由轮次继续引用 policyVersionId、matchedRuleId、configDigest；输入摘要与事实快照加入输入 SKU 编码、productMode 和实际使用权重，扩展 snapshotSchemaVersion；旧快照按原结构读，不回源当前规则补造历史事实。`FulfillmentAcceptanceLifecycle` 只通过 RoutingSnapshot 获得新增事实，不让纯 domain 依赖 Spring/MyBatis，不跨 border 的账户/账本边界。

## 6. 文件责任映射

后端相对 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/`；前端相对 `/Users/mac/codespace/supplychainhubweb/`。下列新增文件名是本方案定义，不表示现已存在。

| 文件 | 改动 |
| --- | --- |
| src/main/java/com/aifuli/module/supplychain/interfaceapi/admin/RoutingRuleAdminController.java | 两只读映射、routeMode、请求/响应投影、权限和时间绑定 |
| …/interfaceapi/admin/vo/RoutingRuleSaveReqVO.java | skuCodes；不接收免选品身份 |
| …/interfaceapi/admin/RoutingPolicyAdminController.java | 草稿 SKU 契约与服务端保护身份；不能通过原 protectedRule 输入绕过 |
| …/routing/application/RoutingRuleSaveSupport.java | SKU结构归一化，保留七级和策略/权重契约 |
| …/routing/application/RoutingRuleAdminCommandService.java | 可信豁免、复制SKU、默认禁停/改字段、统一判重、版本权重继承 |
| …/routing/application/RoutingRuleAdminQueryService.java | 摘要/详情/关联版本查询、routeMode、版本权重；列表不批量展开商品详情 |
| …/routing/application/RoutingPolicyPublicationService.java | SKU复制与摘要、全入口默认保护、完整判重、权重快照与元数据 |
| …/routing/application/SupplierRoutingApplicationService.java | SKU匹配及特异性排序、读取版本权重、RoutingSnapshot扩展 |
| …/routing/dal/dataobject/{StdRoutingRuleDO,SupplierRoutingPolicyVersionDO}.java | 新字段映射 |
| …/routing/dal/mysql/StdRoutingRuleScopeMapper.java | 复用范围批量读取，必要时按类型分页关联；不增加单SKU循环查询 |
| …/tradecore/catalog/application/ProductCatalogQueryService.java | SKU分页与已选编码批量投影，复用 SuggestedSalePriceResolver |
| …/tradecore/catalog/dal/mysql/PlatformSkuMapper.java及src/main/resources/mapper/catalog/PlatformSkuMapper.xml（按需新建） | 选品SKU分页入口；复杂多表才使用XML，不在Mapper写注解SQL |
| …/border/fulfillment/application/FulfillmentAcceptanceLifecycle.java | 冻结商品匹配事实与使用权重，版本化快照 |
| supply-chain-api模块的error/SupplyChainErrorCodeConstants.java | 新增商品必选/范围不符/默认配置异常等所需明确错误，不在server另建同名文件，不重新编号既有常量 |
| src/main/resources/db/changelog/releases/1.0.0/及版本yaml | 增量字段与CHECK、初始化衔接，不修改044 |
| 前端 src/api/routing/{index,types}.ts | 真实接口和类型、默认读取、分页商品查询、skuCodes保存 |
| 前端 src/views/supplier/routing/rule/{index,RuleForm}.vue | 模式查询、商品摘要/回显、默认只读、非空提示与权重初始化 |
| 前端 src/views/supplier/routing/rule/components/RuleProductPicker.vue（新） | SKU跨页勾选与弹窗本地暂存，不自行写规则 |
| 前端 src/views/supplier/distribution/project/detail/index.vue及路由标签组件（新） | 项目只读路由标签，复用 RoutingApi.getPage |

上表“…”统一代表 `src/main/java/com/aifuli/module/supplychain`，没有任何 system/member DAL 访问。已有大服务只在其拥有职责处扩展；不借本次批量重构目录或升级依赖。

## 7. 执行任务与验收

任务中的测试均先构造能区分新旧行为的输入、运行观察失败，再改实现并复跑。保存/发布对数据库约束的验证必须是真实 MySQL；不以 Mockito 调用次数代替可观察结果。

### T1：冻结设计与决策

- [x] D1–D4 已全部确认采用推荐方案并写入本文；默认保护、SKU非空等已确认事项不重复询问。
- [x] 编制后继详细设计并补既有两份设计的修订链接；用户后续已指示依据详细设计进入实现。
- [x] 2026-11-09重新读取前后端状态与适用规范，记录基点并保留已有暂存文件；实际编码前仍须刷新。原需求artifact复核为revision 3。
- [x] 将 T2–T8 的联调场景加入 `docs/集成测试.md`，标为计划（NOT_RUN）而不是已通过。

### T2：增量模型和新库初始化

- [x] 在现有 `RoutingRuleAdminIntegrationTest` 与 `RoutingRuleAdminWriteIntegrationTest` 增加 schema/保存读回用例：两个同 SPU SKU、运营SPECIFIED、默认ALL、两个新版本不同权重；旧结构应缺字段/无法保留SKU而失败。
- [x] 新增迁移并注册：product_mode、PLATFORM_SKU CHECK、版本权重列；同步 DO。验证建新库从主 changelog 全量迁移和从071升级两条路径，044仍只有一个默认。
- [x] 断言权重部分空、负数、和非100被约束拒绝，历史行不被无条件删改；普通ALL身份限制仍由T4服务端实现，不能以数据库约束替代。

2026-11-09首批验证：新增`RoutingSkuMigrationIntegrationTest`，旧结构先因缺版本权重列失败；072后17项迁移回归通过，覆盖全量新库、071升级与种子身份/配置/关联/多版本反例及重复启动。扩展`RoutingRuleAdminIntegrationTest`验证默认ALL、指定模式及40/30/30与60/25/15的Mapper读回；定向单元/架构78项、集成22项通过。第一项涉及的业务保存及同SPU双SKU全链路仍待T4，不将Mapper读回等同业务保存通过。详见`docs/集成测试.md`专项执行记录。

### T3：SKU选品与已选商品查询（依赖D1/D2）

- [x] 扩展 controller/Query 的公开契约测试；新增 `interfaceapi/admin/RoutingRuleProductsContractTest`，覆盖无权限、ALL默认、SKU总数、页边界；Query与真实MySQL验证非生效但指定已发布版本可查、草稿不可查。
- [x] 商品目录集合场景落在新增 `tradecore/catalog/application/RoutingProductOptionsIntegrationTest`，用真实MySQL而非Mapper桩验证D1非对称目录、重复关联去重、空结果、不同SPU、同SPU多SKU、keyword及稳定分页；扩展 `RoutingRuleAdminIntegrationTest` 验证固定版本关联分页。原 `ProductCatalogQueryServiceTest` 扩展建议价与占位投影回归。
- [x] 实现 ProductCatalogQueryService 的 SKU分页与批量投影，挂接两个只读接口；错误项目归属不能退回全量查询，选品不调用外部供应商、不触发价格重算写入。
- [x] 验证已选下架/归档/缺失商品不被候选过滤悄悄删除，金额/库存/建议价状态来自已有权威来源。

2026-11-09 T3本地验证：83项定向单元/架构、63项真实MySQL/HTTP/方法权限契约通过，Maven `verify`成功，失败/错误/跳过均0。执行了小样本EXPLAIN，存在临时表/排序及目录索引访问，不据此宣称生产规模性能达标，未新增索引。供应链全量单元/架构尝试中，API127项通过、server2510项中1项既有电影连接器测试报Lambda缓存缺失；在未修改HEAD副本单独运行该7项测试同样复现1项错误，未跳过或修改该测试。具体命令、证据和范围见 `docs/集成测试.md`。

### T4：保存、默认保护、复制、判重

- [x] 扩展 `RoutingRuleSaveSupportTest`、`RoutingRuleAdminCommandServiceTest` 和 `RoutingRuleAdminControllerTest`：普通空SKU拒绝、默认只改策略允许、改名/停用/改范围/客户端伪造保护拒绝；旧实现必须在相应用例失败。
- [x] 扩展 `RoutingRuleAdminWriteIntegrationTest`：保存A={SKU1}、B={SKU2}后只改A名称，读回B仍SKU2；删除/启停也不丢B范围。默认状态接口、整条编辑、独立草稿、直接发布均拒绝违规默认。
- [x] 增加 `[S1,S2]` 与 `[S3,S4]` 同数量不同集合、两条不同FIXED主供应商、集合换序、不同SKU集合、停用重复后启用冲突的发布回归，修复所有判重入口到相同五维语义。
- [x] 实现保存VO→归一化→MutableRuleState→RuleDraft→持久化→读取全链；保留后继发布事务，不原地UPDATE历史规则。错误时断言当前有效版本/范围未变化。

2026-11-10 T4本地联合 `verify`：117项定向单元/架构及真实发布测试、184项集成/契约测试通过，失败/错误/跳过均0；追加重新启用冲突场景后，Command全21项复跑通过。独立只读审阅未发现阻止T4交付的重要问题。权重冻结、不回写策略身份行、查询版本权重及schemaVersion2摘要防篡改为T4保存正确性所需前置；不等于T5运行选路权重切换和D4编辑元数据已完成。列表/详情当前复用一个record，通过列表省略skuCodes实现外部契约，独立响应类型拆分尚未落实。具体命令、红绿证据和全量既有失败见 `docs/集成测试.md`。

### T5：权重发布边界与元数据

- [x] 补缺权重、实际选路及元数据的失败复现；真实DB行为扩展 `RoutingRuleAdminWriteIntegrationTest` 和使用Testcontainers的 `RoutingPolicyPublicationSuccessorTest`，未把名称当作测试边界。
- [x] 已发布v1=60/20/20，创建草稿v2=40/30/30，断言读取v1与实际选路均不变；发布v2后才改变。未来生效版本按businessTime两侧验证，事务回滚不改变当前结果。
- [x] 改权重来源为版本、摘要包括快照；删/启停继承当前版本；新增初始化测试取60/20/20并保存同值，不能意外变40/30/30。
- [x] 按已确认D4，修改A内容读回B元数据不变；只改共享权重不伪造全部规则的编辑事实；直接草稿发布与普通页面保存使用一致语义。

2026-11-11 T5最终联合 `verify`：163项定向单元/架构及真实发布测试、184项集成/契约通过，失败/错误/跳过均0。运行权重按businessTime读取已发布版本，缺快照明确拒绝；发布时按真实前驱继承编辑元数据，发布人不冒充配置提交人。审阅发现的候选0/10复制重编号问题已先红后绿修复，未重排时保留priority，重排仍参与摘要和编辑判断；只读复核撤销阻断。全量单元检查仍有既有电影连接器Lambda缓存错误，具体证据和边界见 `docs/集成测试.md`。T6–T8未实施，未提交、推送或部署。

### T6：运行命中与冻结

- [x] 扩展 `SupplierRoutingRuleMatchingTest`：指定SKU的较低tier胜过ALL高tier；指定SKU但项目不符不能命中；同SKU多规则保留七级裁决；同SPU新SKU及停用指定规则回落默认，由真实运行集成补充验证。
- [x] 扩展 `SupplierRoutingApplicationServiceIntegrationTest`：真实发布后读取对应SKU规则和版本权重，无合格候选不回退规则；`FulfillmentAcceptanceIntegrationTest`验证下一次改规则不改变已落库旧轮次matchedRuleId/版本/摘要/快照，而非仅检查scope行。
- [x] 修改 selectMatchedRule输入、批量范围读取、商品特异性比较和RoutingSnapshot；扩展 FulfillmentAcceptanceLifecycle 快照结构，不更改资金、重试或供应商取卡行为。

2026-11-11 T6最终联合 `verify`：167项定向单元/架构及真实发布测试、187项集成/契约通过，失败/错误/跳过均0；包括真实受理新快照2、候选检查仍1、旧schema1重放及历史订单查询。独立只读审阅未发现实现阻断项，两项测试补强已落实并通过。全量单元检查API127项通过、server2550项仅有既有电影连接器Lambda缓存错误，未跳过或顺带修复；证据见 `docs/集成测试.md`。T7–T8未实施，未提交、推送或部署。

### T7：前端真实交互与外围展示

- [x] 在前端 `tests/` 增加 `routing-sku-configuration.test.mjs`，沿用仓库Node测试及真实API/SFC加载模式，先证明旧表单无法保留跨页SKU、默认可停用、新增不读权重，再实现。
- [x] 修改 types/API、列表/表单及 RuleProductPicker。精确断言保存body含完整SKU集合，取消不发写请求，未选择/移除全量不保存，读取权重失败不静默回退。
- [x] 加项目路由标签并检查分销商现有标签；不重复建设已有评分双入口或拖拽。
- [x] 跑定向测试、类型检查、lint和构建；实际渲染并操作普通新增跨页选品、空集合错误、默认只读、FIXED受限、下架回显五种状态，截图逐张检查并记录。

2026-11-11 本地执行：前端63项测试、生产构建通过；后端配套模式筛选与商品/权限契约正常verify共85项通过。五种状态已在真实Vue/Element Plus页面、隔离HTTP数据预览中操作并逐图检查。全仓类型检查仍有54项与实施前逐字一致的诊断；RoutingConfig的4项Stylelint属性排序错误已在HEAD复现，未修改无关CSS，不将执行检查表述为全部通过。真实后端联调、共享环境写入与T8存量切换未执行。详见 `docs/集成测试.md` 本专项T7记录。

### T8：新配置验收、门禁和文档（测试环境范围）

2026-11-13用户确认“按新配置验证即可，不用兼容旧数据和旧时间重新计算”。本次不执行原D3存量清单、逐条SKU映射、历史权重回填与旧草稿/旧时刻兼容；这些不再作为测试环境交付阻塞，不代表已迁移，也不删除既有兼容回归或放宽新配置约束。详细边界见详细设计§10.2。

- [x] 更新测试环境交付范围，明确不兼容旧数据/旧时刻重新计算，不以此授权清库、共享写入或部署。
- [x] 用可销毁新库验证迁移/默认初始化，新建规则完整SKU保存查询、默认保护、启停/删除后继及实际当前选路。
- [x] 验证新订单schema2冻结SKU、命中规则、策略及版本权重；不依赖历史订单重新计算或为旧数据回填。
- [x] 运行供应链适用单元/架构与真实MySQL/HTTP/权限契约、前端测试和实际浏览器联调，分别记录结果；全量检查有失败时如实保留，不绕过门禁。
- [x] 在 `docs/集成测试.md` 记录本次证据和限制，交付当前未部署状态。提交/推送/共享写入/发布仍须对应授权。

2026-11-13新配置验收完成：JDK21正常联合verify为171项定向+174项集成/契约通过，Server正常test全量2731项通过；前端74项及build:dev通过。实际规则页面/API连接本地真实Spring HTTP及可销毁MySQL，跨页选SKU_001_001/021保存、当前选路、签名新订单schema2冻结、权重60/25/15→15/70/15、编辑回显、状态和删除均通过；辅助字典/名称选项及身份/权限上游沿用隔离夹具，不宣称完整共享站点联调。首次联合的3项失败经测试依赖与073结构计数修正后全部重跑通过，未改生产逻辑或弱化断言。API173项仍有电影1050001187缺重试映射的既有1项失败，导致全reactor test未进入server；独立server执行前核对本机API class与当前编译输出逐字节一致。前端54项类型诊断与基线相同；不将本次T8完成表述为全仓门禁全绿或已部署。证据见 `docs/集成测试.md` 2026-11-13 T8记录。

## 8. 验证命令与范围

在后端根目录执行，使用JDK21。定向逻辑回归：

```bash
JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home \
PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH \
mvn -o -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
  -Dtest=RoutingRuleSaveSupportTest,RoutingRuleAdminCommandServiceTest,RoutingRuleAdminQueryServiceTest,RoutingRuleAdminControllerTest,SupplierRoutingRuleMatchingTest,SupplyChainModuleArchitectureTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

预期：新增行为测试在旧实现上失败、实现后全通过；不能通过删断言、改成私有方法调用断言或跳过供应链测试获得绿色。

真实MySQL/Liquibase/HTTP契约：

```bash
JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home \
PATH=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin:$PATH \
mvn -o -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
  -Psupply-chain-integration \
  -Dtest='com.aifuli.module.supplychain.*Test,com.aifuli.module.supplychain.**.*Test' \
  -Dsurefire.failIfNoSpecifiedTests=false verify
```

使用可销毁Testcontainers数据库；不能传入共享环境JDBC地址执行建库/写入。该profile包含IntegrationTest/ContractTest，普通Test中也有使用真实数据库的历史用例，执行前按实际依赖准备Docker。环境缺依赖时报告阻塞，不跳过门禁宣称通过。`-o`仅在依赖齐备时使用，缺依赖明确说明后再正常解析，不升级版本。

在独立前端仓库执行：

```bash
node --test tests/routing-sku-configuration.test.mjs
pnpm ts:check
pnpm exec eslint src/api/routing src/views/supplier/routing/rule src/views/supplier/distribution/project/detail
pnpm build:local
```

全量相关Node测试按实施时现有文件清单执行；类型/lint已有基线失败须与本次新增错误分开记录。浏览器使用项目现有预览工作流，DOM行为和渲染截图分别验证；后端SQL/事务不能用截图替代。

## 9. 迁移与回滚设计边界

1. 新库：原044完成预置，增量结构将默认范围表达为ALL；首次实际后继发布须带完整版本权重。增量迁移仅在该策略恰有一个版本、版本为044种子且仍只有规范默认规则、策略权重仍40/30/30时，为该种子补原始40/30/30快照；不得只凭version_no=1就更新。真实新库满足此条件；条件不满足视为存量，走后继发布，不猜历史权重。种子原始摘要不重算，此处为已知初始化事实的结构补全，不声称它满足新版本摘要契约。
2. 存量：只新增结构，不把所有旧策略权重回填为今天值；不重算旧摘要、不向历史已发布规则补选SKU。目标当前版本修复走后继发布；缺默认/停用默认的业务修复须先只读核对后另行授权。
3. 按已确认D3，存量非默认通用规则经运营逐条明确SKU集合后，一次完整发布，避免中间版本丢失其它规则；本次确认不代表具体映射已完成。现有未发布旧草稿不自动升级成有效新语义，发布时明确拒绝缺快照/缺SKU等问题后按新契约重建。
4. schema迁移可先兼容旧应用读，但不允许旧/新程序同时写新规则。切换须暂停相关写入/受理、处理在途和未来版本后演练，不暗示已经批准停机；具体窗口由发布审批确定。
5. 前端上线在后端和数据就绪之后。回滚前必须检查当前生效SKU规则，旧应用不懂PLATFORM_SKU，不能直接回滚二进制继续受理。优先回滚到理解新结构的修复版本；确需旧版，须有经批准的兼容后继规则与权重方案。保留新列/历史范围，不在线DROP数据制造“回滚”。

本方案不提供通用“自动修复存量”Job或启动自动写库，不把迁移设计本身当成共享环境写入授权。

## 10. 评估报告其它缺口的处置

| 评估事项 | 本轮处置 |
| --- | --- |
| 权重重置/草稿改生效配置、完整判重、默认保护 | 纳入T4/T5，属于配置发布正确性的必要部分 |
| 更新人/时间 | D4已确认，纳入T5，不自创历史事实 |
| 项目路由标签 | T7复用已有查询补齐；分销商已有标签不重建 |
| 自动跨供应商降级 | 独立履约专项；必须设计明确失败才换家、未知查原单、资金/日配额/报价/尝试原子推进。不放到SupplierRoutingEngine加循环，不用人工取卡替代 |
| 综合评分提前取整 | 独立小范围算法修订：推荐用BigInteger表达同批候选相同分母下的精确分子比较，最终展示才舍入，避免long乘法溢出。批准算法契约后用A101/51/50、B100/50/50、C1100/0/0及20/70/10回归，期望A>B>C；不改变N₁/N₂ |
| 路由记录处理中误计失败 | 独立记录投影修复：按实际B单状态区分进行中/成功/确定失败/取消，不以非成功一律失败；先明确取消的失败计数口径，再扩展OrderView与前端 |
| 日配额配置入口 | 独立供应商配置任务，复用daily-quotas；maxQuantity保持单笔语义，不改作自然日上限 |
| 报文回放、保留/归档 | 不由这次配置原型新增；记录需求待原表和存储/权限口径核实，不新增敏感信息记录授权 |
| 名称50、同分更新时间、N₁/N₂ | 仍待原表/业务与既有设计对齐；本轮不把名称128直接改50、不换tier、不猜更新时间实体 |

因此，本轮实现完成只可称“SKU配置、匹配及发布一致性完成”，不能称“PRD全部路由能力完成”。履约、算法、记录任务要独立评审并验证，不能借分期丢掉差距。

## 11. 日志、权限和交付要求

遵守 `docs/superpowers/specs/2026-10-04-logging-standardization-spec.md`：应用编排层记录配置版本/规则/商品数量和发布结果，日志成功须在事务提交确认后；参数化单行、稳定动作标签，不打印完整SKU大集合或请求报文替代摘要。业务异常由现有边界记录，不逐层重复堆栈，不新增敏感信息策略。

所有读写仅限供应链sc_*数据源和supplyChainTransactionManager；不新增system/member表访问，不增加Feign依赖，不调整其它独立进程。新增错误/模式常量在所属模块定义，不散落业务魔法字符串。

**本文交付状态：**已完成072迁移及DO基础、T3商品查询、T2业务保存读回和T4 SKU保存发布及隔离验证；T5–T8仍待完成，尚未改前端或切换运行时权重来源。T4定向联合117项单元/架构及发布测试、184项集成/契约通过，追加Command全21项通过；全量单元检查仍有已在未修改HEAD复现的电影连接器缓存错误，不能称全量门禁通过。具体存量SKU映射尚未完成；未连接共享库、未提交、未推送、未部署，存量切换门槛及对应授权要求继续保留。
