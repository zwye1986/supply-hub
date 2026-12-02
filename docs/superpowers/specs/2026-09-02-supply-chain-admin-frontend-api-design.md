# 供应链管理端 REST（对齐前端页面）详细设计

> 2026-10-11 当前规则修订：合作商品新增默认 SUSPENDED；PATCH PUBLISHED 统一进入履约校验与版本发布，PATCH SUSPENDED 下架。本文 a7、§5.5 及历史测试中的新增即 PUBLISHED 规则已被取代。 以[《供应商合作商品独立上下架与有效供货价》](./2026-10-11-supplier-offer-lifecycle-design.md)为准。本次尚未部署。

## 1. 文档定位

本文根据 `supplychainhubweb` 已落地的供应链中台页面（`src/views/supplier`、`src/api/supplier`）定义管理端 REST，供前端关掉 mock 后对接。

2026-11-10 电影快票、慢票的商品身份、模板归属、继承和编辑范围以[《电影快慢票 SPU 与分销商、项目定价模板设计》](./2026-11-10-movie-pricing-template-design.md)为准，目标规则补充于 §2.1。下段“三块前端范围、加价模板不在本文”及 a1 保留的是原接口任务范围；不再据此排除电影三处入口共享模板。本文已有 REST、DTO、L2/L3 与标准商品通用定价仍是原模型的契约或历史记录，新增电影模板接口与物理合同尚未实现。

前端范围仅三块：**供应商、分销商、项目**（含供货配置、合作商品、分销商品、项目商品、分销层级）。新增供应商供货配置、新增分销商的品类/类型/分类下拉改为 system 数据字典，不再用分类树。加价模板不在本文。`supplychainhubweb` 已有订单/售后/路由规则页面与 mock（`src/views/supplier/order`、`src/api/order`、`src/api/routing`），关掉 mock 后的平台订单只读、路由记录、供应商订单、路由规则 GET 投影分别见 `docs/superpowers/specs/2026-09-12-supply-chain-order-admin-readonly-design.md`、`docs/superpowers/specs/2026-09-21-order-routing-records-admin-design.md`、`docs/superpowers/specs/2026-09-21-supplier-order-admin-readonly-design.md` 与 `docs/superpowers/specs/2026-09-21-routing-rule-admin-readonly-design.md`；路由规则页保存（补丁发布）见 `docs/superpowers/specs/2026-09-21-routing-rule-admin-write-design.md`。金额仍按 a2 用分，不按 mock 的元适配。平台列表不得用 `source=SUPPLIER` 冒充供应商订单聚合。路由规则页不得把 mock 的综合权重、项目/商品类型四级当成已生效配置；可写请求必须带 SKU、履约类型与有序候选。

与 `docs/superpowers/specs/2026-08-28-supply-chain-prd-alignment-design.md` 冲突时：

| 主题 | 以谁为准 |
| --- | --- |
| 供应商 / 分销商 / 项目的管理端 REST 路径、字段、枚举、状态机 | **本文** |
| 供应商 / 分销商开票查询与保存 | `docs/superpowers/specs/2026-09-07-供应链管理端开票信息设计.md` |
| 表单字典、供货/分销商品类编码、SPU 三码命中 | `docs/superpowers/specs/2026-09-07-供应链管理端表单字典与标品标签设计.md` |
| 金额口径、身份用 code、不按树拆账、标准商品历史 L1/L2/L3 | 08-28 与 `CONTEXT.md`；标准商品历史 `FOLLOW_TEMPLATE` 语义及场景范围以 `docs/superpowers/specs/2026-09-12-supply-chain-prd-scope-alignment-design.md` 为准（否定本文 a5「L2 默认来自加价模板」）。电影模板及配套定价按该文 §4.3 纳入一期，目标归属与编辑边界以 2026-11-10 电影新基线及本文 §2.1 为准，不套用标准商品结算链 |
| BuyerOrder / 资金预留 / 幂等 / 项目 appId | 既有内核，本文不改 |

代码、表名、日志继续使用 `Buyer` / `BuyerProject`。管理端中文文案用「分销商」「项目」。

词汇见仓库根目录 `CONTEXT.md`（分销商组织树、L2 手工覆盖、项目已结束）。

## 2. 已确认决策

| 编号 | 决策 |
| --- | --- |
| a1 | 本轮覆盖前端已有三块，不顺带定义加价/订单/售后/路由页面。 |
| a2 | 领域内核不动：金额 CNY 分、路径身份用业务 code。开票见 `docs/superpowers/specs/2026-09-07-供应链管理端开票信息设计.md`。前端关 mock 后改 URL/字段对齐后端（由前端仓库完成，见 a13）。 |
| a3 | 扩展现有 `/admin-api/supply-chain/{resource}`，不新建 `/scm` 适配层，不废弃已落地的 `/suppliers`。 |
| a4 | 分销商组织树真实落库（一级/二级/三级、上级、下级）。树不参与拆账；只有项目所属 Buyer 与中台一本账结算。组织等级 ≠ 结算价 L1/L2/L3。 |
| a5 | 原标准商品历史 L2 无手工覆盖时继承 L1（`FOLLOW_TEMPLATE` 只清覆盖，**此标准商品模型无运行时模板层**，021 历史预留表停用，见 09-12 s4；不限制 §2.1 电影模板运行时继承）。分销商品新增/改价可按 SKU 覆盖，覆盖后该 SKU 的 L2 以手填为准。页面文案「按分销价=销售建议价」对接为 `EQUAL_L1`（粘性覆盖，值=当前 L1 **B 端结算分**，不是 C 端 `marketPrice`）；「自定义」对接 `CUSTOM`。未传 `l2AdjustMode` 时后端仍默认 `FOLLOW_TEMPLATE`。 |
| a6 | 供货模式扩展为 5 种；发货时效 / 结算方式 / 对接方式可落库。可售品类 / 商品类型 / 商品分类为三级独立封闭枚举（system 字典），不是类目树 id；SPU 打同一套三码并按三码整体命中供货配置。清单与命中规则见 `docs/superpowers/specs/2026-09-07-供应链管理端表单字典与标品标签设计.md`。 |
| a7 | 合作商品新增即 `PUBLISHED`（上架）。下架=`SUSPENDED`，移除=`RETIRED`。 |
| a8 | 项目「已结束」=`CLOSED`，可恢复为进行中或已暂停。`ARCHIVED` 仍不可逆，本批页面不暴露。 |
| a9 | 项目启动后不可改关联分销商。结算方允许选择与关联分销商不同的已启用分销商，不校验组织范围；项目启动后不可修改。「平台结算」拒绝。详见 `2026-10-14-project-settlement-buyer-design.md`。 |
| a10 | 项目新增 SKU 必须已是该分销商的分销商品（已有 `BuyerProduct`），禁止顺带创建。 |
| a11 | 不提供物理删除供应商/分销商/项目。开票为独立子资源，见 a15。 |
| a12 | 管理端对外契约用 REST：路径是名词资源，动作用 HTTP 方法。禁止 yudao 式 `/create` `/update` `/get` `/page` 以及新的动词路径（`/status` `/retire` `/batch`）。 |
| a13 | 2026-09-04 最新确认：本任务只交付后端菜单能力和接口 RBAC，不修改 `supplychainhubweb` 或其它前端工程。移除 `remaining.ts` 静态路由、消费 `system_menu` 动态菜单、接入按钮权限及业务 REST 由独立前端任务/团队完成；禁止为迁就现有 `/scm/**` 请求再做适配层。 |
| a14 | 运营后台功能权限见 `docs/superpowers/specs/2026-09-03-supply-chain-admin-rbac-design.md`。三块页面按资源拆 `query/create/update/delete/update-status`；`supply-chain:admin` 仍为超集及未拆接口兜底。本文字段与路径不变。 |
| a15 | 供应商/分销商开票：`GET/PUT …/{code}/invoice`；无行则档案预填且不落库；保存不回写档案；开票表明文（含开户账号）。契约见 `docs/superpowers/specs/2026-09-07-供应链管理端开票信息设计.md`。 |
| a16 | 供应商/分销商管理端列表与详情在通过对应 `query` 权限后，手机号、法人手机号、开户账号、证件 fileKey 等档案字段按原值回显；响应字段使用 `legalPersonMobile`、`bankAccount` 等业务名，不再使用 `*Masked`。库内既有信封加密不变，入口/异常/第三方调用日志仍须脱敏且禁止打印完整响应对象。 |
| a17 | 供应商供货配置的 `minQuantity`（允许最低起订量）为预留字段：继续接收、存储和回显，只做非空及正整数校验，不参与供货范围命中、商品筛选、供货上限校验、合作商品默认值或下单校验。合作商品自己的 `minQuantity` 仍为有效字段，未填写时固定取 1，不继承供货配置预留值。 |

### 2.1 电影模板的目标规则与接口边界（2026-11-10）

本节同步[电影新基线 §2～§6](./2026-11-10-movie-pricing-template-design.md#2-商品身份与目录边界)，尚不定义已落地的新增 REST 路径、DTO、数据库列或权限标识。电影快票和慢票分别是独立 SPU，各自拥有真实服务 SKU；规格可同名“在线选座（实时）”，但 SKU 不能共用，`sku_code` 保持非空、唯一。分销商、项目的电影目录记录关联各自真实 SKU，不用空 SKU 身份接入。电影场景快慢 Tab 分别定位两个 SPU，不能仅按名称、供应商编码或历史类型字面量判断归属。

| 入口 | 模板归属与操作边界 |
| --- | --- |
| 分销商详情 → 电影配置/对应分销商品 | 维护当前“分销商 + SPU”模板的全国规则，影响仍继承它的项目；取消“适用全部分销商”。城市配置跳转电影场景。 |
| 项目详情 → 电影配置/对应项目商品 | 无专属价时专属模板引用为空，运行时解析所属分销商同 SPU 模板，页面分别显示专属绑定和实际生效来源，不回写分销商模板引用。首次专属改价创建并绑定“分销商 + 项目 + SPU”模板，后续只修改该项目模板全国规则，不改写分销商模板。 |
| 电影场景 → 快票/慢票 → 定价模板 | 汇总相应 SPU 的分销商模板和项目专属模板，提供全国/城市完整模板管理、归属和影响范围；与前两处共用同一模板及版本，跳转不另建副本。 |

全国快捷编辑仅更新允许字段并保留城市例外，城市命中优先于全国且不叠加全国加价；后端校验分销商、项目、SPU、模板归属和权限。项目专属模板不能跨项目、跨分销商绑定，快慢模板彼此独立。分销商模板发布新版本影响继承项目的新报价，已冻结有效报价及在途订单仍用原快照。

上述电影规则不使用 §6.3、§7.2 的标准 SKU 五组定价或旧 L2/L3 作为另一份公式，也不复用旧 PATCH 改价入参表达全国规则。目录展示金额和资料库存不代表场次成交价、座位库存或可按 0 元成交；服务 SKU 存在不等于 CARD 下单，仍须动态验座、短时有效报价、锁座和出票。既有 `projectPricingConfig`、`priceSource`、`projectPriceCovered` 及计数响应不能被宣称已经支持电影专属模板；新增投影和合同待工程设计。专属模板的城市复制/继承、删除或取消专属价、金额基数等仍按新基线 §7 待明确。

## 3. 总体契约

### 3.1 路径与鉴权

网关前缀 ` /admin-api`。Controller `@RequestMapping`：

| 资源 | 映射 |
| --- | --- |
| 供应商 | `/supply-chain/suppliers`（已有，前向扩展） |
| 分销商 | `/supply-chain/buyers`（新建） |
| 项目 | `/supply-chain/projects`（新建） |
| 类目树 | `/supply-chain/categories`（新建查询） |
| 标品 SKU | `/supply-chain/products/skus`（新建查询） |

鉴权见 `docs/superpowers/specs/2026-09-03-supply-chain-admin-rbac-design.md`：三块资源用 `supply-chain:{supplier|buyer|project}:{action}`，`supply-chain:admin` 为超集；未拆接口仍只认 `admin`。供应商/分销商档案的手机号、法人手机号、开户账号、证件 fileKey 等字段在通过对应 `query` 权限后按原值回显，以满足编辑表单回填；日志仍须脱敏，禁止记录完整请求/响应对象。查询接口不得在请求线程调用供应商 Adapter。

路径主键用业务 code：`{supplierCode}` / `{buyerCode}` / `{projectCode}`。响应同时带内部 `id`（Long PK），便于前端表格 row-key，**命令仍以 code 为准**。

`/admin-api` 由 Web starter 按 Controller 包名动态添加，并非写在各 Controller 的
`@RequestMapping` 中。供应链管理端位于 `**.interfaceapi.admin.**`，因此
`supply-chain-server` 必须显式配置 `aifuli.web.admin-api.controller` 为该包模式；裸路径
`/supply-chain/**` 不作为对外兼容入口。网关基础配置必须同时注册
`Path=/admin-api/supply-chain/**` → `grayLb://supply-chain-server`，并把该服务的
`/admin-api/supply-chain/v3/api-docs` 加入 Swagger 聚合。若环境 Nacos 覆盖完整路由列表，发布时须同步
同一条路由并以环境实请求复验，不能只以仓库基础配置通过代替。

### 3.1.1 REST 约定

| HTTP | 含义 |
| --- | --- |
| `GET` 集合 | 列表/筛选/分页。查询参数表达过滤与 `view=simple` 等投影，**不用** `/page`、`/simple-list`、`/get` |
| `GET` 成员 | 详情。身份在路径上，**不用** `?id=` |
| `POST` 集合 | 新建。批量新建把数组放在 body（`items`），**不用** `/create`、`/batch` |
| `PUT` 成员 | 整资源替换（档案、供货配置全量） |
| `PATCH` 成员 | 部分更新，含状态、改价 |
| `PATCH` 集合 | 批量部分更新（批量暂停/恢复） |
| `DELETE` 子资源 | **逻辑移除**（Offer/分销商品/项目目录项退役），不是物理删库、不是删供应商/分销商/项目主体 |

禁止出现在新路径中的片段：`create`、`update`、`delete`、`get`、`page`、`list`、`simple-list`、`code-list`、`parent-options`、`update-status`、`status/batch`、`retire`、`batch`、`batch-draft`、`price`。

已落地的 `PUT /supply-chain/suppliers/{supplierCode}/status`、`PUT /supply-chain/suppliers/status/batch`、`POST .../offers/batch-draft` **只作兼容别名**，新页面与新测试只打 REST；不要再扩这类动词路径。

### 3.2 金额、时间、分页

- 所有金额字段后缀 `Cents`，单位 CNY 分。前端展示「元」时自行 `/100`。
- 时间 ISO-8601 UTC。列表「日期」筛选项可收 `yyyy-MM-dd'T'HH:mm:ss` 区间；供应商列表的 `updatedFrom/updatedTo` 特按 §5.1 使用 Asia/Shanghai 本地时间，不附加时区、不转换为 UTC，本次不调整其它接口的时间契约。
- 列表默认 `pageNo=1`、`pageSize=20`。供应商/分销商按 `updatedAt` 倒序；合作商品、分销商品和项目商品按平台 SPU 编码、SKU 编码升序（§5.5、§6.3、§7.2）。平台商品聚合列表按 SPU 编码升序分页、SKU 编码升序展示，详见商品中心设计 §4.1.9。
- 响应包在既有 `CommonResult`；分页为 `PageResult{ list, total }`。

### 3.3 枚举 JSON

禁止数字魔法值出现在 REST 入出参。状态与模式一律英文常量（见第 4 章）。前端现有 `1/2/3` 与 `dropshipping` 等小写码由前端映射，后端不兼容两套。

### 3.4 文件

证件/执照/资质只收基础设施文件模块的 `fileKey`（或 key 数组），不在供应链模块做 multipart。通过对应资源 `query` 权限后，GET 按保存原值返回 `fileKey`，供编辑页回填；前端上传组件出 URL 的转换在前端完成。fileKey 仍禁止写入日志或第三方调用报文。

### 3.5 开票与删除

供应商/分销商开票为独立子资源，契约见
`docs/superpowers/specs/2026-09-07-供应链管理端开票信息设计.md`。

- `GET/PUT /supply-chain/suppliers/{supplierCode}/invoice`
- `GET/PUT /supply-chain/buyers/{buyerCode}/invoice`

无开票行时 GET 用档案预填且不落库；PUT 不回写档案。详情接口不含开票块。禁止 `/invoice/get`、`/invoice/save`。

`DELETE /suppliers/{code}`、`DELETE /buyers/{code}`、`DELETE /projects/{code}` 不提供。档案用状态机；合作/分销/项目商品用移除（退役/下架目录项）。

### 3.6 OpenAPI（Swagger）

本批所有管理端 HTTP 接口必须带 springdoc OpenAPI 3 注解，风格对齐已有 `SupplierAdminController` / `BuyerAccountAdminController`，进入同一套管理端 Swagger（`/admin-api` 文档），不另开 `/scm` 文档。

| 位置 | 要求 |
| --- | --- |
| 类 | `@Tag(name = "管理后台 - 供应链…")` |
| 方法 | `@Operation(summary, description)`：summary 是中文能力名；description 写 REST 语义、身份用 code、金额 CNY 分、以及关键不变量 |
| 查询参数 / 路径参数 | `@Parameter` 或 `@Schema`，说明筛选/投影（如 `view=simple`） |
| 请求/响应 VO 与 record 字段 | `@Schema(description = "…")`，**与对应 DDL COMMENT 语义一致** |
| 枚举字段 | 写明允许的英文常量（如 `ACTIVE` / `SUSPENDED` / `BLACKLIST`） |
| 金额字段 | 写明单位为 CNY 分 |
| 兼容别名方法 | `@Operation` 标明「兼容别名，新页面不要调用」 |

`*ContractTest` 须断言管理端 Controller 类有 `@Tag`、每个对外映射方法有 `@Operation`。供应商/分销商必须映射 `GET/PUT …/invoice`；类目/标品/项目路径不得出现 `invoice`。禁止 `/invoice/get`、`/invoice/save`。

测试环境用 `AIFULI_SUPPLY_CHAIN_OPENAPI_ENABLED=true` 打开文档（默认 false）。打开后中台 `/v3/api-docs/**`、`/swagger-ui/**` 免登录。公网 Knife4j 入口是 `https://aifuli-test.qihaofu.cn/doc.html`，Nginx 必须把 `/doc.html`、`/webjars/`、`/v3/api-docs` 反代到网关 `58080`，否则该路径会落到管理端 SPA 显示 404。页面左上角选 `supply-chain-server`。`/admin-api/supply-chain/**` 业务接口仍需管理端登录。生产保持关闭。

## 4. 共享枚举与类目

### 4.1 供货模式 `SupplyMode`

扩展现有二者，Liquibase 追加 CHECK（禁止改已发布 changeset）：

| 常量 | 前端文案 | 原前端 mock 码 |
| --- | --- | --- |
| `API_DIRECT` | API直发 | `api` |
| `DROP_SHIP` | 一件代发 | `dropshipping` |
| `BATCH` | 批量发货 | `batch` |
| `PICKUP` | 门店自提 | `pickup` |
| `H5` | H5直发 | `h5` |

供货配置一行可多选（`supplyModes: string[]`）。唯一键是 `(supplierId, sellableCategory, productType, productClassification)` 三码，不得靠模式拆成两行。实现：范围主表去掉单值 `supply_mode`，子表 `sc_supplier_supply_scope_mode`。Offer 上仍是单值 `offerSupplyMode`（该 SKU 选定的一种）。三码枚举与命中见字典专文。

管理端供货模式下拉后续统一读取 system 数据字典 `supply_chain_supply_mode`；本次只配置字典，不修改前端工程。字典数据仍只负责标签、排序与展示颜色，提交值必须是上表五个枚举名；供应链后端继续用 `SupplyMode` 做封闭校验，不在请求线程远程调用 system 服务。

前端详情里曾经出现的「现货/代发/预售」数字枚举废弃，不入库。

### 4.2 其它封闭枚举

**供应商合作状态**（已有）：`ACTIVE` 正常、`SUSPENDED` 暂停供货、`BLACKLIST` 黑名单、`ARCHIVED` 归档（页面不提供）。迁移规则保持现实现。

**分销商合作状态**：`BuyerStatus` 增加 `BLACKLIST=30`。页面：`ACTIVE` 正常、`SUSPENDED` 暂停分销、`BLACKLIST` 黑名单。`ARCHIVED` 不暴露。黑名单可逆到正常或暂停；归档不可逆。黑名单与暂停的 Buyer 不得作为新项目的可采购主体（已有项目在途单可收敛）。

**项目状态** `BuyerProjectStatus`：

| 常量 | 库值 | 页面 |
| --- | --- | --- |
| `DRAFT` | 0 | 筹备中 |
| `ACTIVE` | 10 | 进行中 |
| `SUSPENDED` | 20 | 已暂停 |
| `CLOSED` | 30 | 已结束（可恢复） |
| `ARCHIVED` | 90 | 归档，页面不暴露 |

迁移：`DRAFT → ACTIVE|ARCHIVED`；`ACTIVE → SUSPENDED|CLOSED`；`SUSPENDED → ACTIVE|CLOSED|ARCHIVED`；`CLOSED → ACTIVE|SUSPENDED`。`CLOSED` 拒绝新受理；在途单可收敛。

**配送区域**：`NATIONWIDE` / `DESIGNATED`。

**发货时效** `shippingSlaCode`：`SAME_DAY` / `NEXT_DAY` / `HOURS_48` / `HOURS_72` / `CUSTOM`（`CUSTOM` 时 `shippingSlaCustom` 必填）。可空。

**结算方式** `settlementMethod`：`DAILY` / `WEEKLY` / `MONTHLY` / `QUARTERLY` / `PREPAID`。可空。

**对接方式** `integrationModes`：`API` / `H5` / `MANUAL`，多选数组。可空。

**供应价模式** `priceMode`：`FIXED` / `REALTIME` / `DISCOUNT`。管理端「新增供应商品」批量配置与合作商品行下拉统一读取 system 数据字典 `supply_chain_offer_price_mode`；本次只配置字典，不修改前端工程。字典只负责标签、排序与展示颜色，提交值必须是下表三个枚举名；供应链后端继续用 `OfferPriceMode` 做封闭校验，不在请求线程远程调用 system 服务。

| 字典值 | 页面文案 | 说明 |
| --- | --- | --- |
| `FIXED` | 固定值 | 直接填入固定供应价 |
| `REALTIME` | 实时更新 | 按供应商 API 实时返回价格（点餐/电影票） |
| `DISCOUNT` | 按供货折扣 | 按销售建议价 × 折扣率计算供应价 |

**合作商品状态**：`PUBLISHED` 上架、`SUSPENDED` 下架、`RETIRED` 已移除（列表不返回）。新增默认 `PUBLISHED`。管理端编辑已上架单价/模式只更新身份列，不写 OfferVersion（避免伪造缺连接器的版本）；商品列表与通用定价按身份列回退读取，见 `docs/superpowers/specs/2026-09-22-effective-supply-price-identity-fallback-design.md`。带连接器的可路由发布仍走既有 `SupplierOfferPublicationService`，那条链路改价必须发新 OfferVersion。

**分销等级** `distributionLevel`：`1` / `2` / `3`（仅组织深度，不是结算价层级）。

**合作模式** `cooperationModes`：`DIRECT` / `AGENT` / `CHANNEL`。

**分销商类型** `distributorType`：`ENTERPRISE` / `PERSONAL` / `PLATFORM`。

**供货择优倾向** `supplyPreference`：`STABLE` / `PRICE` / `COMPREHENSIVE`。只存档案，**不改变**路由引擎。本期标准商品路由保持既有静态优先级与原因码 `SELECTED_BY_STABLE_PRIORITY`，不启用 `PRICE_ASC` 或综合排序；见 09-12 范围对齐 s12。

**项目类型** `projectType` 以 PRD 8.3.1 为准，管理端可选值如下，只存档案：

| 字典值 | 页面文案 |
| --- | --- |
| `HOLIDAY_BENEFIT` | 节日福利 |
| `POINTS_REDEMPTION` | 积分兑换 |
| `EMPLOYEE_BENEFIT` | 员工福利 |
| `CUSTOMER_REWARD` | 客户回馈 |
| `FLEXIBLE_BENEFIT` | 弹性福利 |
| `OTHER` | 其他 |

历史值 `WELFARE` / `BENEFIT` / `CAMPAIGN` / `SUBSIDY` / `GROUP` 仅用于兼容迁移前数据，不进入管理端字典，不作为新增或编辑页面的可选项；数据库 CHECK 在兼容窗口内同时接受新旧值，避免已有记录阻塞发布，后续数据清洗须另立有明确业务映射的迁移任务。

#### 4.2.1 项目列表数据字典

项目管理列表查询栏的“项目类型”“项目状态”统一读取 system 数据字典，不在页面维护私有筛选常量：

| 查询字段 | 字典类型 | 字典值（标签） | 约束 |
| --- | --- | --- | --- |
| 项目类型 | `supply_chain_project_type` | `HOLIDAY_BENEFIT`（节日福利）、`POINTS_REDEMPTION`（积分兑换）、`EMPLOYEE_BENEFIT`（员工福利）、`CUSTOMER_REWARD`（客户回馈）、`FLEXIBLE_BENEFIT`（弹性福利）、`OTHER`（其他） | 多选；提交为 `projectType[]` |
| 项目状态 | `supply_chain_project_status` | `DRAFT`（筹备中）、`ACTIVE`（进行中）、`CLOSED`（已结束） | 多选；提交为 `status[]` |

`SUSPENDED`（已暂停）和 `ARCHIVED`（归档）仍是后端生命周期状态，但 PRD 8.3.1 未将其列为查询栏选项，因此不进入本字典。字典管理员可以调整标签、排序和展示颜色，但不得新增或修改键值；供应链后端继续以 `ProjectType` / `BuyerProjectStatus` 做封闭校验，请求线程不远程调用 system 服务。

**结算方** `settlementPartyType`：只接受 `DISTRIBUTOR`。`PLATFORM` → `PROJECT_PLATFORM_SETTLEMENT_NOT_ENABLED`。

**L2 调价方式** `l2AdjustMode`：`FOLLOW_TEMPLATE`（清除手工覆盖，结算价回退 L1；标准商品历史枚举，不关联电影场景模板）、`EQUAL_L1`（分销价=L1 平台默认定价）、`CUSTOM`（L1×percent/100 + amountCents）。现有页面「按分销价=销售建议价」对接 `EQUAL_L1`，见 a5。

**标准商品历史 L3 调价方式** `l3AdjustMode`：`FOLLOW_L2`（不写 L3）、`EQUAL_L1`、`CUSTOM`。现有页面「按项目价=销售建议价」对接 `EQUAL_L1`（同样是 L1 结算分，不是 C 端销售价）；不用于电影项目模板的绑定或全国规则编辑。

**抬头类型** `titleType`（仅开票子资源）：`ENTERPRISE` / `PERSONAL`。详见开票设计。

非法常量 → `ENUM_NOT_OPEN`（替换原「非空即拒」的时效/结算/对接语义；未知值仍拒绝）。
`ClosedEnums` 抛出该码时，HTTP `msg` 必须带上枚举类型、实际提交值与允许值列表，例如
「未知枚举值：SellableCategory 不支持 FOO，允许值：EQUITY、PHYSICAL、MOVIE、JD、DINING、TAKEOUT、SUPERMARKET、HEMA、RTMART、LIFE」。
错误码目录短文案仍为「未知枚举值」，不得只把短文案返回给调用方。
SPU / 供货范围写入的 `productClassification` 不走 `ClosedEnums`：类目树 `category_code` 按 d34 落库，未知码为 `CATEGORY_NOT_FOUND`。

### 4.3 类目树与表单字典

`GET /supply-chain/categories`（树形集合，子节点嵌在 `children`；不要 `/tree`）仍返回已启用类目树，供主数据维护。

新增供应商供货配置、新增分销商、合作商品加购筛选**不读**该接口做祖先链校验。可售品类 / 商品类型选项来自 system 字典。
`productClassification` 写入允许字典枚举名或类目 `categoryCode`（见商品中心 d34）；命中仍按字符串全等。
不校验祖先链，不把 `equity` 等 mock 小写码或类目内部 id 当契约。详见
`docs/superpowers/specs/2026-09-07-供应链管理端表单字典与标品标签设计.md`。

`CATEGORY_CHAIN_INVALID` 仅保留给类目树主数据自身的父子关系；供货配置与分销商档案不再抛该码。

### 4.4 标品 SKU 分页

`GET /supply-chain/products/skus`

查询：`keyword`、`sellableCategory`、`productType`、`productClassification`、`pageNo`、`pageSize`。

`keyword` 为包含匹配，同时命中 SKU 名称、SKU 编码、SPU 名称、SPU 编码。新增分销商品弹窗的「名称/编号」搜索走该参数；省略或空白不筛选。

附加过滤：

- `supplierCode`：只返回 SPU 三码命中该供应商供货配置、且尚无未退役 Offer 的 SKU。
- `buyerCode`：只返回该分销商**尚未**关联的平台 SKU（新增分销商品）。不按分销商档案上的可售品类或商品类型再收窄；类型 Tab 由调用方传 `productType`。
- `projectCode`：只返回该项目所属分销商**已有** `BuyerProduct`、且项目目录尚未未退役关联的 SKU（新增项目商品）。缺少 `BuyerProduct` 的标品不得出现。

金额与展示字段：`suggestPriceCents`（L1 结算口径）、`marketPriceCents`（兼容既有 JSON 字段名；C 端建议价，实际取 `sc_platform_sku.suggested_sale_price`，若无则空）、`supplyPriceCents`（当前最低有效供货价，口径与通用定价最低供货价相同：供应商启用、Offer 已发布；当前版本有效则用版本单价，否则回退身份列，多条取最低；没有有效报价则为空，0 是有效价格，见 `docs/superpowers/specs/2026-09-22-effective-supply-price-identity-fallback-design.md`）、`categoryName`（SPU 主类目名称，归档或缺失则为空）。`categoryName` 只用于弹窗「分类」列展示，不参与筛选，不按类目祖先链过滤。`marketPriceCents` 不得取履约面值 `face_value` 或市场划线价 `market_price`；销售价来源以 09-12 范围对齐 §5 为准。点餐/电影 L1 可为 0。

上段“点餐/电影 L1 可为 0”仅保留旧字段显示事实，不是电影目标成交价或定价基数；电影两个真实服务 SPU/SKU 按 §2.1 关联目录，具体场次和座位动态报价，不能由该字段、资料金额或标准商品默认定价判断电影可成交。

商品管理聚合列表及新增分销商品选品只返回至少关联一个正常（`ACTIVE`）供应商未退役 Offer 的 SKU；暂停、黑名单、归档供应商及其独占商品不进入结果。新增供应商品选品 `excludeAddedSupplierOffers=true` 是例外，允许尚无任何供应商的 SKU 进入，以保留首个供应商关联闭环。所有场景的供应商展示与最低有效供货价均忽略非正常供应商。

## 5. 供应商

在现有 `SupplierAdminController` 上扩展筛选与字段，不改资源名。

### 5.1 列表 `GET /supply-chain/suppliers`

筛选：`supplierName`、`supplierCode`、`sellableCategories`（多，枚举名）、`supplyModes`（多）、`status`（多，枚举名）、`updatedFrom`、`updatedTo`、`pageNo`、`pageSize`。

2026-10-23 禅道 #166 修订（本轮仅后端，前端由前端工程师独立对接）：

- 普通分页列表的 `supplierName`、`supplierCode` 均为包含式 `LIKE` 匹配；编号片段 `008` 能命中 `SPL_008`，不局限前缀或完整编号。只变更列表筛选，不修改详情、编辑、状态变更等按永久业务编码精确定位的规则。筛选在数据库分页前完成，`total` 统计同一筛选结果，归档供应商始终排除。
- 三个多选参数固定为 `sellableCategories`、`supplyModes`、`status`，值为英文枚举名，省略/空集合表示不限制该项。推荐重复键传输（OpenAPI `style=form, explode=true`），例如 `status=ACTIVE&status=SUSPENDED`；不要传 `status[0]`、`supplyModes[0]` 或旧字段 `categoryL1Ids`，后端不增加这些错误键的兼容。前端可在此接口局部使用 `qs.stringify(params, { arrayFormat: 'repeat', skipNulls: true })`，无需改全局 Axios 配置。
- 同一多选项内为 OR，不同筛选项为 AND；品类和模式同时指定时必须命中同一条供货配置，不改变现有供货范围查询语义。`status` 为 `ACTIVE/SUSPENDED/BLACKLIST`，模式为 `API_DIRECT/DROP_SHIP/BATCH/PICKUP/H5`；品类使用 `supply_chain_sellable_category` 字典英文值。
- `updatedFrom/updatedTo` 按用户追加要求保留前端当前的 `yyyy-MM-dd HH:mm:ss` 格式，例如 `2026-10-20 00:00:00`；同时兼容既有 ISO `T` 格式 `2026-10-20T00:00:00`。仅在这两个请求参数上使用 ISO 绑定加空格格式 fallback，不修改全局转换器或其它接口。二者分别表示 Asia/Shanghai 本地修改时间下界/上界，均包含端点、可单独省略；不附加时区或做八小时时区偏移。前端保持 `value-format="YYYY-MM-DD HH:mm:ss"` 不变，URL 中空格正常编码为 `%20` 或 `+`。无效日期/不支持的格式仍按既有参数错误处理，本次不新增区间先后校验。
- 日期参数在 OpenAPI 声明为字符串并分别列出两种格式及空格格式示例，不再标为仅适用于 RFC3339 的 `date-time`，避免生成客户端拒绝页面现有格式。
- Swagger 的方法说明和参数说明须包含上述匹配方式、正确参数名、多选编码、枚举来源及日期示例；列表响应结构、RBAC、事务、日志及 DDL 不变。

供前端对接的请求示例（经网关，管理端登录态及 `supply-chain:supplier:query` 或 `supply-chain:admin` 权限沿用现有配置）：

```http
GET /admin-api/supply-chain/suppliers?pageNo=1&pageSize=20&supplierCode=008&sellableCategories=PHYSICAL&sellableCategories=JD&supplyModes=API_DIRECT&status=ACTIVE&status=SUSPENDED&updatedFrom=2026-10-20%2000:00:00&updatedTo=2026-10-20%2023:59:59
```

名称下拉：同一集合加 `view=simple`，只返回状态为 `ACTIVE`（正常）的 `{ supplierCode, supplierName }[]`（可不分页），名称仍模糊、编号仍精确，忽略品类/模式/状态/时间/分页筛选。暂停、黑名单、归档供应商不得作为商品列表筛选项。

本次测试门禁：先用真实 MySQL 回归证明旧实现无法按编号片段命中，再检查包含匹配、状态/时间组合、归档排除与跨页 `total`；HTTP 契约检查重复键多选、空格/ISO 两种日期实际绑定与无效日期拒绝，生成的 `/v3/api-docs` 检查数组 `style/explode`、编号语义与日期示例。前端文件不改动，后端通过不代表现有页面错误参数已修复；联调证据与待办记录在 `docs/集成测试.md`。

列表行：`id`、`supplierCode`、`supplierName`、`status`、聚合自供货配置的 `sellableCategories[]` / `productTypes[]` / `productClassifications[]` / `supplyModes[]`（均为枚举名）、`skuCount`（未退役 Offer 数）、`onboardedAt`、`updatedAt`、主联系人 `contactName`/`contactMobile`（原值回显）。

行操作对应：详情、编辑、暂停、恢复、移入/移出黑名单。批量暂停/恢复：`PATCH /supply-chain/suppliers` body `{ supplierCodes, status }`，`status` 仅 `SUSPENDED` 或 `ACTIVE`。

### 5.2 详情 / 新增 / 编辑

- `GET /supply-chain/suppliers/{supplierCode}`
- `POST /supply-chain/suppliers`
- `PUT /supply-chain/suppliers/{supplierCode}`

字段对齐前端表单，JSON 用后端名：

| 前端 mock | 后端 |
| --- | --- |
| `name` | `supplierName` |
| `code` | `supplierCode`（创建忽略，系统生成 `SPL_` 前缀，保持现实现） |
| `contacts[].name/mobile/email` | 同左，至少一行非空（姓名+手机号） |
| `deliveryAreaType` | `deliveryRegionType` |
| `deliveryAreaId` | `deliveryRegionAdcodes[]`（6 位 adcode；`DESIGNATED` 至少 1 个）；详情另回 `deliveryRegions[{adcode,name}]`，将编码与行政区划名称配对 |
| `shippingTimeliness` | `shippingSlaCode` |
| `shippingTimelinessCustom` | `shippingSlaCustom` |
| `supportAfterSale` | `aftersalesSupported` |
| `settlementType` | `settlementMethod` |
| `settlementCycle` | `settlementCycleDays` |
| `integrationMethods` | `integrationModes[]` |
| `accessDate` | `onboardedAt` |
| `cooperationRemark` | `cooperationNote`（≤200） |
| `companyName` | `legalEntityName` |
| `socialCreditCode` | `creditCode`（与公司名联合唯一） |
| `businessLicenseUrls` | `licenseFileKeys[]`（最多 5） |
| `legalIdUrls` | `idFrontFileKey` + `idBackFileKey` |
| `otherCertUrls` | `qualificationFileKeys[]`（最多 5） |
| `accountBalance` | `openingBalanceCents`，**仅创建可写**（含 0）；编辑再带 → `SUPPLIER_OPENING_ALREADY_DONE`。GET 回只读 `accountBalanceCents`，兼容保留同值的 `settlementBalanceCents` |

详情响应还包含只读聚合字段：`spuCount` 为该供应商未退役 Offer 关联的平台 SPU 去重数，对应详情页“合作商品数（SPU）”；`scopeCount` 为供货配置行数；`primaryContactName` / `primaryContactMobile` 为主联系人；`accountBalanceCents` 为供应商当前账本余额，单位为 CNY 分，历史字段 `settlementBalanceCents` 返回相同值；`deliveryRegions` 将每个 `deliveryRegionAdcodes` 元素映射为 `{adcode,name}`，未知编码保留 `adcode` 且 `name` 为空。供应商列表的 `skuCount` 仍表示未退役合作商品 SKU 数，两种口径不得混用。

`GET /supply-chain/suppliers/{supplierCode}` 的 `SupplierDetail` 及其联系人、供货配置子项必须为每个对外 JSON 属性提供中文 OpenAPI `description`；枚举写明允许值，金额写明单位，`spuCount` 明确上述 SPU 去重统计口径，避免 Swagger/Knife4j 只显示字段名而无法判断业务语义。

#### 5.2.1 新增供应商数据字典

“新增供应商”表单的封闭选项统一由 system 服务的数据字典提供，不再把选项值视为前端私有常量。本任务只交付字典类型、字典数据及后端契约；前端读取字典、替换静态常量和完成类型转换由独立前端任务实施。

| 表单字段 | 字典类型 | 字典值（标签） | 控件与转换约束 |
| --- | --- | --- | --- |
| 配送区域 | `supply_chain_delivery_region_type` | `NATIONWIDE`（全国）、`DESIGNATED`（指定区域） | 单选；指定区域后的省市区 adcode 仍来自地区树接口，不进入字典 |
| 发货时效 | `supply_chain_shipping_sla_code` | `SAME_DAY`（当日发）、`NEXT_DAY`（次日发）、`HOURS_48`（48小时发）、`HOURS_72`（72小时发）、`CUSTOM`（自定义） | 单选；选择 `CUSTOM` 时继续填写 `shippingSlaCustom` |
| 是否支持售后 | `supply_chain_aftersales_supported` | `true`（是）、`false`（否） | 单选；system 字典值均为字符串，提交前必须显式转换为 Boolean |
| 结算方式 | `supply_chain_settlement_method` | `DAILY`（日结）、`WEEKLY`（周结）、`MONTHLY`（月结）、`QUARTERLY`（季结）、`PREPAID`（预付） | 单选 |
| 对接方式 | `supply_chain_integration_mode` | `API`（API直连）、`H5`（H5直连）、`MANUAL`（人工对接） | 多选，提交为 `integrationModes[]` |
| 合作状态 | `supply_chain_supplier_status` | `ACTIVE`（正常）、`SUSPENDED`（暂停供货）、`BLACKLIST`（黑名单） | 单选；`ARCHIVED` 是归档态，不允许在新增页面选择 |

字典值以本节和后端封闭枚举为准，前端现有 `nationwide`、`specified`、`same_day`、`48h` 以及状态 `1/2/3` 仅是历史 mock 值，不得写入 system 字典。字典管理员可以调整标签、排序和展示颜色，但不得新增或修改键值；否则选项虽可能被 `/system/dict-data/simple-list` 返回，供应链接口仍会按封闭枚举拒绝。

分销商表单、供货配置三级编码与 SPU 标签见
`docs/superpowers/specs/2026-09-07-供应链管理端表单字典与标品标签设计.md`（system 变更集 `002-admin-form-dictionaries`，不回改本节 `001-supplier-form-dictionaries`）。

字典迁移由 system 服务自己的 Liquibase 管理：主清单为 `aifuli-module-system/aifuli-module-system-server/src/main/resources/db/changelog/db.changelog-master.yaml`，变更集 SQL 为 `releases/1.0.0/001-supplier-form-dictionaries.sql`。system-server 引入 Liquibase 后，以主数据源执行该变更集并写入 `DATABASECHANGELOG`；不再通过 `script/deploy` 下的环境专用 SQL 作为正式迁移入口。SQL 自身仍按 `type` 和 `dict_type + value` 幂等，兼容上线前已经人工配置过这些字典的环境，并且只更新上述六类及其已知键值。数据字典由 Yudao system 服务全局管理，不按租户复制。

`capabilityTags`（生产型等）前端有、PRD 未进供货内核：本期不落库，忽略入参。

### 5.3 状态

`PATCH /supply-chain/suppliers/{supplierCode}` body `{ "status": "SUSPENDED" }`（或 `ACTIVE` / `BLACKLIST`）。二次确认由前端做，后端幂等条件更新。不要 `PUT .../status`。

### 5.4 供货配置

- `GET /supply-chain/suppliers/{supplierCode}/supply-scopes`
- `PUT /supply-chain/suppliers/{supplierCode}/supply-scopes` 全量替换

行：`id`、`sellableCategory`、`productType`、`productClassification`、`categoryId`、`supplyModes[]`、`maxQuantity`、`minQuantity`。已有行编辑须透传查询返回的 `id`，新行可省略；后端校验行身份属于当前供应商且请求内不重复，带 `id` 重建保留原主键。旧客户端无 `id` 仅兼容完整三元组不变的旧行；无法识别编辑来源时拒绝保存，返回 `SUPPLIER_SCOPE_CONFLICT`。三码与模式、数量缺一拦截；`maxQuantity`、`minQuantity` 分别只校验正整数，不建立大小关系。`minQuantity` 是允许最低起订量预留字段，仅存储、回显，不参与当前业务判断。

已有行被删除，或商品类型、商品分类任一编码与保存前不同，保存前由前端二次确认，后端将原配置对应的全部未退役 Offer 置为 `RETIRED`，从当前合作商品列表和计数排除；即使新分类或其它配置仍覆盖商品，也不保留或转移原关联。之后重新添加相同配置或切回原配置均不会自动恢复，需重新选品；历史报价、履约版本与订单冻结数据保留。退役、配置替换与同步定价重算在同一供应链事务中完成，失败全部回滚。仅可售品类、供货模式、数量改变，或同一次编辑中切换后未保存又切回原类型与分类，不触发退役；删除未保存新行也不触发。本次不自动清理此前删除重加的存量关系。原关联判定、悬空引用兼容及并发规则以[供货配置类型或分类变更移除合作商品](2026-10-20-supply-scope-change-retirement-design.md)为准，替代原“改配置不改已发布 Offer”的约定。供货范围命中以[供应商供货范围按类型与分类匹配设计](2026-10-20-supplier-supply-scope-matching-design.md)为准。

`categoryId` 是查询接口的回显增强字段（2026-09-21 新增，只读）：`productClassification` 为未归档类目编码（`sc_product_category.category_code`）时回填其内部主键，供前端类目树级联组件回显；为封闭枚举名（`ELECTRONICS`/`VIRTUAL_CARD`/`MOVIE_TICKET`）、类目编码已删除或类目已归档时为 `null`（归档即视为不可回显，前端兜底展示编码原样）。批量解析一次查库，不引入 N+1。`PUT` 保存接口不接收该字段，写入口径仍按 `productClassification` 编码提交。

### 5.5 合作商品

**统一目录排序（2026-11-04）**：GET 列表在数据库分页前按 `spu.spu_code ASC, sku.sku_code ASC, offer.id ASC` 排序，替代历史 `createdAt DESC`。通过 `sc_supplier_offer → sc_platform_sku → sc_platform_spu` 的 LEFT JOIN 获取排序键，仍只返回原供应商未退役 Offer；缺失 SKU/SPU 的历史关联不因排序丢失，空排序键遵循 MySQL ASC 的 NULL 在前规则，同键以 Offer 主键兜底。不新增主数据状态过滤，不改变供货配置筛选、响应字段、价格、评分和计数；筛选后的候选 SKU 集合在分页前参与 SQL。普通分页及 `pageSize=-1` 共用一份过滤与排序 SQL。仍按 Offer/SKU 行分页，同一 SPU 允许跨页；前端不重排，不改为 SPU 分组分页。编码采用数据库现有字符串比较规则，不解析数字，不保证新增合作商品在第一页。与商品中心设计 §4.1.9 及分销商品 §6.3 的目录顺序一致。

- `GET /supply-chain/suppliers/{supplierCode}/offers` 分页，筛选 `sellableCategory`/`productType`/`productClassification`
- `POST /supply-chain/suppliers/{supplierCode}/offers` body `{ items: [...] }` 批量新增，默认 `PUBLISHED`。未退役的同一 SKU 再提交仍拒绝，不改成更新。新增供应商品选品走 `GET /supply-chain/products/management-page`，并传 `excludeAddedSupplierOffers=true` 与 `supplierCode` 排除未退役供应商品；省略该开关时 `supplierCode` 仍表示只看该供应商已供商品。已退役 SKU 会再次出现。不按供货配置三码收窄，也不改变 `buyerCode` 排除未移除分销商品。`supplierCode` 空白返回 `SUPPLIER_CODE_REQUIRED`，供应商不存在返回 `SUPPLIER_NOT_FOUND`。
- `PUT /supply-chain/suppliers/{supplierCode}/offers/{offerNo}` 编辑（上架中改价只更新身份列，不写 OfferVersion；列表与定价按身份列回退）
- `PUT /supply-chain/suppliers/{supplierCode}/fulfillment-scores` 人工录入稳定性/时效评分（可按 SKU 子集）
- `PATCH /supply-chain/suppliers/{supplierCode}/offers/{offerNo}` `{ "status": "PUBLISHED"|"SUSPENDED" }` 上架/下架
- `DELETE /supply-chain/suppliers/{supplierCode}/offers/{offerNo}` 逻辑移除（`RETIRED`，列表不再返回）

行字段：平台 SPU/SKU 编码与名称、SPU 三码（`sellableCategory`/`productType`/`productClassification`）、`suggestPriceCents`（旧 L1 B 端结算价兼容）、`suggestedSalePriceCents`（SKU 销售建议价，取 `sc_platform_sku.suggested_sale_price`，0 为有效展示值）、`priceMode`（字典 `supply_chain_offer_price_mode`）、`unitPriceCents`、`discountBp`（10000=100%）、`offerSupplyMode`、`maxQuantity`、`minQuantity`、`status`。`FIXED` 单价>0；`DISCOUNT` 折扣 ∈[1,10000] 且建议价>0；`REALTIME` 禁止填固定价。必须按三码整体唯一命中一条供货配置。

2026-10-13 合作商品列表标识展示：前端 `src/views/supplier/manage/detail/ProductList.vue` 的“商品名称”列分两行展示 `platformSpuName` 与平台 SPU 编码 `platformSpuCode`；“SKU规格”列分两行展示 `platformSkuName` 与平台 SKU 编码 `platformSkuCode`，移除独立“SKU编号”列。名称在上，编码以小号灰色文本在下，编码允许换行，各字段缺失或空串独立显示 `-`。直接使用现有 OfferListItem 返回字段，不拼装编码、不增加查询、不改变行粒度、筛选分页、价格、评分、上下架及其它操作；新增选品与改价对话框不在本次范围。

2026-10-11 合作商品销售建议价修复：改价回填与 DISCOUNT 条款试算使用 `suggestedSalePriceCents`；新增选品读取 SKU `suggestedSalePrice`，不以市场价或旧 L1 代填。DISCOUNT 创建/改价校验使用服务端读取的 SKU 销售建议价，请求 `suggestedPriceCents` 仅保留兼容、不作为权威基数。供应价列表示当前商业条款，区别于履约版本冻结价。详见 `docs/superpowers/specs/2026-10-11-supplier-offer-sale-price-alignment-design.md`。

SKU 未填供货上限时继承供货配置 `maxQuantity`；未填最低起购量时固定取 1。供货配置 `minQuantity` 是预留字段，不得被合作商品继承。

履约能力评分挂点、批量评分与商品列表弹窗契约见 `docs/superpowers/specs/2026-09-21-offer-fulfillment-score-design.md`。`PUT /supply-chain/suppliers/{supplierCode}/fulfillment-scores` 可只改稳定性或时效性一列，省略的列保持原值；新建合作商品默认 80；改价 `PUT .../offers/{offerNo}` 不碰评分。

#### 合作商品列表市场价（禅道 245）

`GET /admin-api/supply-chain/suppliers/{supplierCode}/offers` 的 `data.list[]` 新增可空整数 `marketPriceCents`（市场划线价/吊牌价，单位为分）。直接读取分页已加载的平台 SKU 的 `sc_platform_sku.market_price`，不额外查库；SKU 缺失时值为空，0 分是有效市场价。保留 `suggestedSalePriceCents`（当前有效销售建议价）和 `suggestPriceCents`（旧 L1 结算价）的响应语义，不改写入及折扣计算规则。

前端配套指引（本次只交付后端）：在 `src/api/supplier/manage/types.ts` 的 `OfferListItem` 声明 `marketPriceCents?: number | null`；在 `src/views/supplier/manage/detail/ProductList.vue` 将列表的「销售建议价（元）」列替换为「市场价（元）」，单元格使用 `formatCentsYuan(row.marketPriceCents)`。0 显示 `0.00`，字段为空或旧后端未返回时显示 `-`，不回退到其它价格。不要修改供应价折扣试算、改价弹窗回填、请求参数或新增选品。

### 5.6 开票信息

`GET/PUT /supply-chain/suppliers/{supplierCode}/invoice`。字段、预填、校验与分销商相同，见
`docs/superpowers/specs/2026-09-07-供应链管理端开票信息设计.md`。

## 6. 分销商（Buyer）

新建 `BuyerAdminController`，映射 `/supply-chain/buyers`。不访问 Adapter，不改 `appId` 语义。

### 6.1 组织树

表 `sc_buyer` 增加 `parent_buyer_id`（可空）、`distribution_level`（1–3）。

规则：

1. 一级：无上级，`level=1`。
2. 二级：上级必须是一级。
3. 三级：上级必须是二级。禁止四级。
4. 禁止指向自己或子孙（环）。
5. 入参 `distributionLevel` 与上级深度必须一致，否则 `BUYER_PARENT_INVALID`。
6. 已有下级时禁止把等级改得与子节点冲突（例如一级改二级却仍挂着二级子节点）。
7. GET 下级返回当前分销商的全部后代节点，包括直属下级和孙级；组织树最多三级，因此最多向下查询两层。接口返回扁平列表，不在响应中嵌套子节点，层级关系以 `distributionLevel` 表达，层级页只读。
8. 下级列表排除 `ARCHIVED` 分销商，按 `createdAt DESC, id DESC` 全局稳定排序。查询后代时仍须沿全部结构节点向下遍历，避免归档的中间节点导致其未归档后代不可见。
9. 历史兼容：下级查询读取到当前分销商 `distributionLevel` 为空时按一级处理，仍最多向下查询两层。该兼容只用于读取历史数据，不放宽数据库 `NOT NULL`、`1–3` 检查约束和新增/编辑校验。

结算：不按树拆账、不继承上级账户。原标准商品 L2 按**该 Buyer 自己**的 SKU 覆盖或 L1 解析，不自动继承上级 L2；电影按 §2.1 解析该分销商同 SPU 模板，不按分销商组织树向上查找模板。

### 6.2 列表与档案

`GET /supply-chain/buyers` 筛选：`buyerName`、`buyerCode`、`distributionLevels`、`cooperationModes`、`sellableCategories`、`status`、`updatedFrom`/`updatedTo`。名称筛选是包含匹配。

默认分页（不带 `view`）按组织树返回。根列表只放一级分销商；一级的 `children` 是它的二级分销商，二级的 `children` 是它的三级分销商，三级的 `children` 为空数组。列表行不返回 `parentBuyerCode`。`pageNo`、`pageSize`、`total` 只统计一级；二级和三级挂在对应一级下面，不占分页名额。同一层按 `updatedAt DESC, id DESC` 排序。`distributionLevel` 为空的历史数据按一级参与筛选和挂接。

筛选决定命中节点，不把树拍扁后再过滤：

1. 命中节点必须同时满足全部筛选条件。`cooperationModes`、`sellableCategories` 各自内部是「命中任一」，两个条件同时出现时取交集。
2. 命中一级时，带上该一级下全部能挂接的二级和三级。
3. 命中二级或三级时，带回其一级祖先。祖先本身可以不满足筛选条件。`children` 只保留通往命中节点的分支，命中节点的全部可挂接下级仍保留；不在这条分支上的同级不返回。
4. 无法沿未归档的「一级 → 二级 → 三级」挂接的节点从列表丢掉。上级已归档、上级不存在、等级和上级深度不一致，都算挂不回。三级不能直接挂到一级下面。
5. `GET /buyers/{buyerCode}/children` 仍是扁平后代列表，口径见 6.1，不随这次列表嵌套改变。

投影（同一集合，不用独立路径）：

- `view=simple`：名称/编号下拉 `{ buyerCode, buyerName }`
- `view=parent-options`：`excludeBuyerCode`、`forLevel`，供「上级分销商」下拉，返回 `{ buyerCode, buyerName, distributionLevel }`。`distributionLevel` 为候选上级自身的组织等级（数值），直接读取 `sc_buyer.distribution_level`；`forLevel=2` 返回一级候选（值为1），`forLevel=3` 返回二级候选（值为2），不是当前表单的目标等级。继续排除归档、自身与子孙，保留原排序及非法等级校验，不改变 `view=simple` 投影。（2026-11-05，Bug 173）

`GET /supply-chain/buyers/{buyerCode}`、`POST /supply-chain/buyers`、`PUT /supply-chain/buyers/{buyerCode}` 档案字段对齐前端分销商表单：名称、联系人、分销品类/类型（`sellableCategories[]` / `productTypes[]` 枚举名，不是类目 id）、合作模式、类型、择优倾向、结算方式/周期、对接方式、合作开始日、说明、公司/信用代码/法人/地址/银行/证件、余额 `openingBalanceCents`（创建为期初；编辑为目标总余额，允许 0，省略或 null 不动账）。详情中的 `legalPersonMobile`、`bankAccount`、`contacts[].mobile`、`primaryContactMobile` 及证件 fileKey 均按原值回显，不提供 `legalPersonMobileMasked` / `bankAccountMasked` 字段。字典见专文 §3。

详情身份证图片回显补齐（2026-10-27，仅后端）：

- `BuyerDetail` 显式返回 `idFrontFileKey`（法人身份证正面fileKey）、`idBackFileKey`（法人身份证反面fileKey），均为可空字符串，不转换为临时 URL。
- 分别从 `sc_buyer.id_front_cipher`、`id_back_cipher` 解密，使用 `document_key_version` 和保存时的 AAD `buyer:{buyerId}:idFront` / `buyer:{buyerId}:idBack`，不得误用银行密钥版本或交换正反面。
- 未保存的一面返回 `null`；沿用现有解密方法的空密文、空版本处理及解密失败传播规则，不新增异常吞掉或敏感日志。查询权限与库内加密不变。
- 不新增 DDL，不修改保存链路、前端或其它接口。自动化覆盖双面、仅正面、仅反面、均未保存、银行与证件版本不同，以及详情 HTTP JSON 和 Swagger 字符串字段。

详情响应增加只读数量字段（2026-10-23，用户确认仅统计当前分销商）：

- `projectCount`：当前分销商未归档关联项目数，按 `sc_buyer_project.buyer_id` 归属统计，排除 `ARCHIVED`，包含草稿、启用、暂停和已结束项目；不按独立结算方统计，不包含下级分销商项目。
- `skuCount`：当前分销商有效分销商品 SKU 数，统计 `sc_buyer_product.buyer_id` 属于当前分销商且状态为有效（`ACTIVE`）的关联记录，已移除记录不计入；不额外按平台 SKU 发布/供给状态筛选，不统计项目商品，也不包含下级分销商商品。
- 两个字段均为非空 `int64`，无关联时返回 `0`；仅为响应字段，不参与创建或更新。详情分别使用 MyBatis Plus Lambda 条件执行一次数据库 `COUNT`，不读取全部关联记录、不遍历组织树。2026-11-05 调整后，列表与详情的项目数均只统计当前分销商，列表 SKU 数仍按可见子树汇总。
- Swagger / Knife4j 的详情响应 schema 必须展开 `BuyerDetail.projectCount` / `skuCount`，标记只读并说明当前分销商范围、状态排除规则及无记录返回 `0`；详情操作说明同步注明仅 SKU 数与列表子树汇总不同。本次只修改后端与接口文档，不修改前端，不新增 DDL。
- 自动化门禁覆盖详情空关联、项目归档排除、商品移除排除、上下级及其它分销商隔离、关联方与结算方区分，以及 JSON 字段与生成 OpenAPI 类型/只读说明；真实数据库场景使用独占 MySQL、完整 Liquibase 和 Mapper，人工验收维护 `docs/集成测试.md`。

详情上级名称与时间展示（2026-10-25，禅道 169）：

- `GET /supply-chain/buyers/{buyerCode}` 新增只读 `parentBuyerName`，表示直属上级的采购商标准名称。复用已有 `parent_buyer_id → sc_buyer.id` 查询同时读取名称和编码，不新增查询、不遍历祖先；三级必须返回直属二级名称，不能返回一级名称。无上级或上级记录不存在时名称为 `null`，原 `parentBuyerCode` 的返回与编辑提交语义不变。名称不加入创建/编辑请求，不新增 DDL。
- 前端仓库 `/Users/mac/codespace/supplychainhubweb` 的分销商详情顶部摘要与基础信息都展示 `parentBuyerName`，为空显示 `-`，不得用编码冒充名称；不另发下拉或上级详情请求。
- `cooperationStartedAt` 保留现有毫秒时间戳响应、历史空值回落创建时间的规则和表单日期字符串提交契约，不改全局 Jackson 或日期工具。前端详情两处统一使用现有 `formatNullableDate` 显示 `YYYY-MM-DD HH:mm:ss`，兼容数值时间戳、数字字符串、日期字符串，空值或无效值显示 `-`。沿用现有工具的浏览器本地时区口径，联调在 Asia/Shanghai 验证，不能再手动加八小时；不将本次修复扩大为全站跨时区改造。前端详情响应类型同步允许 `number | string | null`。
- 门禁覆盖直属上级名称/编码、无上级和缺失上级、真实 MySQL/Liquibase/Mapper 的组织树读取、HTTP JSON 与 OpenAPI 只读字段，以及前端两处名称/时间一致、空值与切换后无旧数据残留；实际浏览器渲染和发布后联调分别记录，不以组件测试代替实机验收。

详情响应中的 `productTypes[]` 为对象数组，字段固定为 `{ id, name }`：按已保存的 `scope_kind=PRODUCT_TYPE` 范围编码关联 `sc_product_type.type_code`，`id` 取商品类型业务编码，`name` 取商品类型名称，不暴露商品类型表内部自增主键。创建/编辑请求的 `productTypes[]` 仍提交商品类型业务编码；列表响应继续返回编码数组，避免改变列表筛选与既有投影契约。

分页列表行除基础档案字段外，还返回以下只读字段。项目数只统计本节点；SKU 数和集合按**本次响应里可见的子树**汇总，不把被筛选掉的同级算进去：

- `children`：直属下级。一级装二级，二级装三级，三级为空数组；
- `productTypes[]`：本节点与可见下级的并集，来源仍是 `sc_buyer_category_scope` 中 `scope_kind=PRODUCT_TYPE` 的商品类型编码。`sellableCategories[]` 同样取并集，并且只读取 `scope_kind=SELLABLE`。两类范围互相独立，禁止相互推导。并集保留本节点原有顺序，再按子节点顺序追加未见过的值；
- `cooperationModes[]`：本节点与可见下级的合作模式并集，顺序规则与品类相同；
- `projectCount`（2026-11-05 用户确认修订）：只统计当前分销商直接关联的未归档项目，按 `sc_buyer_project.buyer_id` 归属，不累加任何层级 `children` 的项目，也不按独立结算方归属。排除 `ARCHIVED`，无关联返回 `0`；各级独立统计，不随下级分支筛选变化。继续按当前页可见节点批量读取，不增加逐行查询。回归覆盖本级无项目但下级有项目、三级与兄弟项目隔离、命中下级分支筛选，以及 SKU 汇总不变；
- `skuCount`：本节点有效分销商品数，加上 `children` 已汇总的商品数。已移除分销商品不计入；
- `cooperationTime`：列表展示用合作时间，与详情 `cooperationStartedAt` 取同一回显口径，来源是 `sc_buyer.cooperation_started_at`。管理端日期选择器空值常以 Unix 0 提交。`null`、Unix 0、年份 `<=1970` 视为未填：创建回落当前业务时间（Asia/Shanghai），更新忽略该字段以免用空值覆盖已有合作开始时间；列表与详情读取历史脏值时回落到 `created_at`。已填写且年份晚于 1970 的值原样回传。名称、状态、等级、联系人和更新时间不参与汇总，仍是该节点自己的值。

列表先一次读出未归档分销商，在内存中筛选、挂接和分页；合作模式、可售品类、商品类型按这批分销商各查一次。项目数、SKU 数和主联系人只按当前页可见节点批量读取，禁止为每行追加查询。详情的 `sellableCategories[]` / `productTypes[]` 只返回已经保存的独立范围行，不按组织树汇总；历史记录缺少 `SELLABLE` 行时返回空数组，由前端按新字段重新保存或由有明确业务映射的数据修复任务补齐，后端不得根据商品类型猜测分销品类。

由于同一集合接口还兼容 `view=simple` 与 `view=parent-options` 投影，Java 运行时返回类型允许保持 `CommonResult<?>`；但 OpenAPI 的默认 `200` 响应必须显式声明为 `CommonResult<PageResult<BuyerListItem>>` 对应的具体文档模型，不能退化为 `CommonResultObject`。Swagger / Knife4j 的默认分页响应必须能展开 `BuyerListItem`，并展示上述全部列表字段。

期初写入既有采购商唯一账本，禁止写入供应商结算账户。管理端创建不要求前端传 evidence 文件；服务端使用受控 `entry_key=ADMIN_OPENING:{buyerId}:CNY`（或等价不可伪造键）走一次性开户。分销商 PUT 编辑复用 `openingBalanceCents` 设置目标总余额，差额非零时同事务追加 `ADJUSTMENT` 流水；同值不动账，冻结金额保持不变。仅改后端的详细规则见[分销商账户余额编辑详细设计](./2026-10-23-buyer-admin-balance-adjustment-design.md)，后续版本必须解决的旧页面覆盖问题见 §6.2.1。供应商编辑余额限制不变。

`PATCH /supply-chain/buyers/{buyerCode}` `{ "status": "SUSPENDED"|"ACTIVE"|"BLACKLIST" }`。批量：`PATCH /supply-chain/buyers` `{ buyerCodes, status }`（暂停/恢复）。

OpenAPI 请求模型必须保持资源语义唯一：分销商批量状态请求模型命名为
`BuyerBatchStatusReqVO`，供应商批量状态请求模型命名为 `SupplierBatchStatusReqVO`，禁止使用会在
Springdoc `components.schemas` 中冲突的通用简单类名。生成契约必须分别展示 `buyerCodes` 与
`supplierCodes`，不得让两个接口引用同一请求 schema。

`GET /supply-chain/buyers/{buyerCode}/children`：全部下级列表（只读子资源），返回直属下级和孙级，不包含当前分销商。响应行为与字段约定如下：

- 返回扁平列表，按分销商 `createdAt DESC, id DESC` 全局稳定排序，不按父节点分组；
- 排除状态为 `ARCHIVED` 的下级，但查询后代时不因归档的中间节点中断遍历；
- 每行返回 `buyerCode`、`buyerName`、`distributionLevel`、`cooperationModes[]`、`projectCount`、`status`、`createdAt`；
- `projectCount` 只统计该分销商未归档项目，`ARCHIVED` 项目不计入；
- 合作模式和项目数必须针对本次结果集批量读取，禁止逐行 N+1 查询；
- 组织树最多三级：一级分销商最多执行直属二级、直属三级两次后代查询，二级分销商最多执行一次直属三级查询，三级分销商直接返回空列表。

`sc_buyer` 应建立以 `parent_buyer_id` 为前导列并覆盖创建时间稳定排序的索引，支撑逐层后代查询。

`GET /supply-chain/projects?buyerCode=`：该分销商的项目（不要再单独做 `GET /buyers/{code}/projects`，避免两套列表）。

编号：创建时系统生成 `buyerCode`（保持现有生成规则；若无管理端生成则新增 `BYR_` 前缀，与供应商 `SPL_` 并列）。前端 mock 的 `18-001` 格式不作为后端格式。

### 6.2.1 余额编辑方案的已知缺陷与后续迭代

**记录日期：2026-10-23；跟踪编号：`BUYER-BALANCE-STALE-001`；状态：已知限制，本次暂缓，后续版本必须解决。** 跟踪入口见[项目待办列表](../../待办列表.md#后续版本必须解决分销商余额编辑的旧页面覆盖问题)。

**适用范围与实现状态：** 用户确认余额输入表示“调整后的账户总余额”，本次仅修改后端，保持前端请求格式不变：创建时 `openingBalanceCents` 为期初余额，编辑时为目标总余额；后端对实际差额追加 `ADJUSTMENT` 流水，账户、流水与档案同事务提交，冻结金额不变。用户明确暂不处理旧页面覆盖问题，但要求记录并在后续版本解决。原后端拒绝编辑请求携带余额字段；本次实现按[分销商账户余额编辑详细设计](./2026-10-23-buyer-admin-balance-adjustment-design.md)调整，实施、自动化和部署状态分别以实际记录为准，不表示已部署。

**触发场景：** 当前前端编辑页加载账户余额后，保存档案时总会提交 `openingBalanceCents`，请求不包含余额是否被主动修改的标识或账户版本。例如页面加载余额为 100 元，期间订单扣款 10 元，数据库余额变为 90 元；用户只修改联系人后保存，页面仍提交 100 元。放开编辑余额后，后端将按目标余额追加 +10 元调账流水，使总余额回到 100 元。订单扣款流水仍在，但其对总余额的影响被本次非主动调账抵消。期间发生退款、另一管理员调账，或请求已提交后响应丢失再重试，也可能产生同类覆盖。

**影响与本次边界：** 后端无法仅凭目标余额区分主动调账与旧值回传。账户行锁、服务端更新时的版本 CAS 和完整流水只能保证单次写入一致，不能证明客户端基于最新账户状态操作；同值跳过也无法消除上述风险。本次按用户确认暂不增加前端修改意图、客户端账户版本或稳定操作编号协议，不得因此宣称已解决旧页面覆盖或跨交易重试幂等。

**TODO（后续版本必须完成）：** 按[项目待办列表 `BUYER-BALANCE-STALE-001`](../../待办列表.md#后续版本必须解决分销商余额编辑的旧页面覆盖问题)联动当前前端仓库 `/Users/mac/codespace/supplychainhubweb`，先修订接口契约，再实现以下能力：

1. 前端仅在用户主动修改余额时提交资金字段；普通档案保存不触发余额设置。
2. 详情返回与余额一致的账户版本，余额修改请求携带预期版本；后端锁定账户后校验版本，冲突时整体回滚并要求刷新、重新确认，禁止自动用旧目标余额重试。
3. 同一次主动调整携带稳定操作编号；后端先识别已提交操作并回放结果，再判断新操作的版本。同编号同参数不重复动账，同编号不同参数冲突。操作编号不能在每次网络重试时重新生成。

**关闭缺陷的验收要求（尚未执行）：** 覆盖“加载 100 元 → 并发扣款至 90 元 → 只改联系人保存”后余额仍为 90 元且无调账流水；主动调账与订单扣款、冻结、退款或另一管理员调账竞争时，旧版本请求明确冲突且档案、余额、流水均无部分提交；主动调整在提交成功、响应丢失、随后又发生交易后按原操作编号重试，不再次设置余额或追加流水。需完成前端交互、HTTP 契约及真实 MySQL 并发/事务测试，并将联调步骤和实际结果写入 `docs/集成测试.md`；完成这些证据后才可关闭待办。

### 6.3 分销商品

本节原模型为 `BuyerProduct` + 该标准 SKU 的 L2，后续通用定价按 §6.3.1。电影分销商品同样关联真实服务 SKU，但其全国改价和模板归属按 §2.1；下列标准商品 `pricing`、L2 与金额投影不构成电影模板合同，电影供给/目录接线仍待实现。

**禅道 188 排序修正（2026-11-04）**：本节 GET 分销商品接口统一在数据库分页前按平台 `spu_code ASC, sku_code ASC, product.id ASC` 排序，替代历史 `updatedAt DESC` 约定；普通列表、商品类型筛选、名称/分类筛选和项目选品共用该顺序，更新时间不再影响位置。复用已有 BuyerProductMapper XML 多表查询，不在当前页内存排序；普通无筛选查询用 LEFT JOIN 保留历史缺失平台主数据的有效关联，存在筛选条件时按原关联字段求交集。不新增主数据状态过滤，不改变金额、项目排除、SKU 行粒度、total 或 pageSize=-1 语义。同一 SPU 的 SKU 全局连续，但仍可能按 SKU 页大小跨页，不改为按 SPU 分页；前端继续合并当前页相邻相同 SPU，无需修改。

分销商详情中已关联「分销商品」列表的「全部商品」Tab 省略 `productType`，展示当前分销商全部未移除的关联记录。档案 `productTypes[]` 只提供具体类型 Tab，选择具体 Tab 时传该类型编码；切换 Tab 重置到第一页。档案未配置、已收窄或商品真实类型已停用，都不得使已有有效关联记录从「全部商品」中消失。该规则与列表 `skuCount` 的本级有效关联统计一致；列表仍按可见子树汇总数量，详情仍只查当前分销商。本次修正仅针对分销商已关联商品列表，不变更新增选品、项目商品页面、后端筛选契约或类型停用规则，不迁移档案和商品数据。

- `GET /supply-chain/buyers/{buyerCode}/products` 分页。可选查询参数 `productType`（动态商品类型编码，可多选）。兼容单个值；重复键 `productType=A&productType=B` 或逗号拼接 `productType=A,B` 均表示命中任一类型。省略、空白或拆分后无有效编码时不筛选；传入后只返回该分销商未移除、且关联平台 SPU 的 `productType` 落在入参集合内的分销商品。无命中返回空页。筛选后仍按 SPU 编码、SKU 编码升序，分页默认仍为 `pageNo=1`、`pageSize=20`。命中字段取列表行同源的平台 SPU，而不是供货配置。
- 项目新增商品弹窗调用同一分页接口时传可选 `projectCode`。后端先校验项目存在且归属路径中的 `buyerCode`；项目不存在或不属于该分销商均返回 `PROJECT_NOT_FOUND`。只排除**该项目** `sc_project_listing.status=AVAILABLE` 所引用的 `buyer_product_id`，不排除同一分销商其它项目的商品；已移除 listing 对应商品重新可选。排除条件与 `productType` 一起在数据库分页前生效，`total` 为过滤后数量。省略或空白 `projectCode` 保持原有分销商品列表语义及响应字段，不从请求来源或会话推断项目。项目商品详情列表仍走项目商品接口。
- 同一分页接口为项目新增商品弹窗增加可选 `keyword`（页面「商品 名称/编号」）和 `categoryCode`（页面「商品分类」）。`keyword` 去首尾空格后，对当前平台 SPU 的 `spu_name`、`spu_code` 及 SKU 的 `sku_name`、`sku_code` 做大小写不敏感的字面子串匹配，任一字段命中即可；空白不筛选，`%`、`_` 等输入按普通字符处理。`categoryCode` 是 `sc_product_category.category_code`；由 catalog 应用层的 `ProductCategoryCoverageService` 解析该类目及全部下级类目的 ID，分销商品查询不直接访问类目 Mapper，只匹配 `sc_platform_spu.primary_category_id` 落在此集合的商品。未知类目返回空页，不把类目编码当 `product_classification` 比较。两项条件与 `productType`、项目已加入商品排除条件取交集，均在数据库分页与计数前生效；`total` 为最终命中数量，排序统一为 SPU 编码、SKU 编码升序。无新增条件的旧请求除排序外与金额响应保持原义。前端搜索、重置及分页直接传 `keyword`/`categoryCode`，停止对当前页做本地筛选。
- `POST /supply-chain/buyers/{buyerCode}/products` body `{ items: [...] }` 从标品关联；已存在则 `BUYER_PRODUCT_DUPLICATE`。新增分销商品弹窗的选品列表走 `GET /supply-chain/products/management-page`，并传入 `buyerCode` 排除未移除商品；「全部商品」由调用方把该分销商档案中的商品类型编码放进 `productType`。每行可带可选 `pricing`，字段与 `PUT /buyers/{buyerCode}/products/pricing` 的覆盖组相同。`pricing` 省略时只关联并按商品默认定价初始化；传入时在同一事务内保存分销商通用定价。任一条缺少平台默认定价时整单回滚，返回 `PLATFORM_DEFAULT_PRICING_MISSING`。销售价与服务费仍可标记继承。
- `PATCH /supply-chain/buyers/{buyerCode}/products/{buyerProductCode}` 改价（写/清 L2 覆盖，body 含 `l2AdjustMode` 等）
- `DELETE /supply-chain/buyers/{buyerCode}/products/{buyerProductCode}` 逻辑移除（不再出现在列表；已发布项目目录不回放删除，新项目不得再选）

列表列：SPU/SKU、SPU 三码、`marketPriceCents`（平台 SKU 市场划线价/吊牌价）、`suggestedSalePriceCents`（平台 SKU 销售建议价，取 `sc_platform_sku.suggested_sale_price`，0 为有效值）、`suggestPriceCents`（历史 L1 兼容字段，仍只取旧 L1）、`platformBasePriceCents`（项目旧调价模式的 B 端平台基价）、`pricingRule`、`taxIncluded`、`taxRateCode`、`taxRateDisplay`、`distPriceCents`、`projectPriceCents`、`finalPriceCents`、`priceSource`、`projectPriceCovered`。`platformBasePriceCents` 在当前分销商通用定价版本存在时取该版本引用的平台默认定价版本 `distribution_price_cents`，不得与另一个平台版本混读；没有通用版本的历史行取旧 L1。自通用定价启用后，`distPriceCents`、`pricingRule` 及 `finalPriceCents` 的分销商层输入优先取分销商 SKU 当前通用定价版本；仅当前通用版本缺失的历史行回退旧 L1/L2 链。通用版本存在但分销价或平台版本引用缺失时，列表当前分销价留空，无 L3 覆盖时最终价也留空，不回退旧价；旧 `suggestPriceCents` 仍可独立回显历史 L1。`pricingRule` 对通用定价展示“继承商品默认 / 等于市场价 / 自定义公式”，旧链仍兼容“继承L1 / 等于L1 / 自定义公式”。项目覆盖与最终价的详细优先级、税务快照及历史回退规则见 `docs/superpowers/specs/2026-09-15-generic-batch-pricing-design.md#6-管理端接口`。列表不计算、不返回不含税分销价或税额字段。

分销商已关联商品列表与改价弹窗的当前规则说明，自 2026-10-24 起优先按当前版本原始 `buyerPricingConfig.distributionRule` 展示完整公式；继承时只显示「继承商品默认」，无完整覆盖规则时回退 `pricingRule`，不根据金额倒推。类型/分类中的分类编码通过已有字典或分类管理树映射为名称，未知编码保留，名称查询失败不清空商品列表。具体格式、继承与历史兼容边界见 `docs/superpowers/specs/2026-10-24-distributor-product-display-design.md`。

项目新增商品弹窗的“销售建议价”列展示 `suggestedSalePriceCents`；调价公式与“等于 L1”的 B 端基数展示 `platformBasePriceCents`，文案标为“平台默认分销价”，不得将 C 端销售建议价或市场价代入结算公式。旧 `suggestPriceCents` JSON 字段保留原义，避免存量调用方静默改价。

`displayThresholdPercent` 可存（利润空间低于该百分比时 C 端隐藏的配置），**本轮不实现 C 端隐藏消费**，只落库。新增时省略则落空；改价时省略则不改该列。传入时必须是 0～100 的整数，否则 `L2_OVERRIDE_INVALID`。

前端未传 `l2AdjustMode` 时默认 `FOLLOW_TEMPLATE`。页面默认选项「按分销价=销售建议价」必须显式传 `EQUAL_L1`，覆盖值取当前 `suggestPriceCents`（L1），禁止用 `marketPriceCents`。

#### 6.3.1 当前通用定价编辑快照（2026-10-14 修复）

分销商品列表追加 `currentPricingVersionId`、`pricingStatus`、`buyerPricingConfig`，从当前分销通用
定价版本读取原始五组继承/覆盖配置，用于编辑无损往返。`pricingStatus` 取同次读取的定价身份状态，
不把旧版本 READY 当成身份 RECALCULATING 时的当前状态。配置形状与项目原始配置相同，包含五组
`xxxInherited` 和对应规则；隐藏组分别返回原始 `distributionThresholdPercent`、
`salesThresholdPercent`，不是有效最大阈值。`sourceBuyerPricingVersionId` 仍表示目录快照来源。
旧 `displayThresholdPercent` 保持整数兼容语义，不用于新弹窗回填。

无当前指针明确返回 null 版本、UNPRICED、null 配置；存在版本但原始 JSON 空白/无效、配置缺损或
版本归属不匹配时读取失败，不伪装全继承。前端对旧服务字段缺失和读取失败阻止保存；确认 UNPRICED
时显式展示初始化继承流程。编辑按结构回填公式，保留未展示的销售价/服务费和销售区隐藏阈值；
分销价、隐藏组与税务提供显式继承开关，不把空输入当成继承。税务覆盖不含税时仍提交 NON_TAXABLE。
保存仍走 `PUT /buyers/{buyerCode}/products/pricing`，完整五组提交并沿用已提交/目录刷新结果契约。
该修复不改变共享新增选品表单的创建语义，无 DDL/旧列双写/历史迁移。
详见 `docs/superpowers/specs/2026-09-15-generic-batch-pricing-design.md#63-分销商品原始配置回显与无损编辑2026-10-14-修复`。

### 6.4 开票信息

`GET/PUT /supply-chain/buyers/{buyerCode}/invoice`。见
`docs/superpowers/specs/2026-09-07-供应链管理端开票信息设计.md`。

## 7. 项目

新建 `ProjectAdminController`，映射 `/supply-chain/projects`。内部聚合仍是 `BuyerProject`。

### 7.1 档案

#### 7.1.1 项目类型多选（禅道 #247）

新增 `/supply-chain/v2/projects`，提供 POST、PUT `/{projectCode}`、GET `/{projectCode}` 和普通分页 GET。复用原项目权限、业务校验、创建编码和事务，返回包装与旧版一致。旧版这四项档案能力标记为弃用，原路径的 `view=simple`、状态操作和商品管理继续使用。

| 场景 | 项目类型契约 |
| --- | --- |
| 新版写入 | `projectType` 为字符串数组，拒绝显式 `null`、非数组、非字符串元素、空白、未知值及重复值。新增省略或传 `[]` 表示无类型。更新省略表示保留，`[]` 表示清空，非空数组按提交顺序替换。新增仅接受当前六个选项，更新允许保留或移除本项目已有的历史类型。 |
| 新版读取 | 详情和分页返回按保存顺序排列的 `projectType` 数组，无类型返回 `[]`。分页 `projectType[]` 命中任意类型即返回，每个项目只计一次。 |
| 旧版读取 | 继续返回字符串，取数组首项作为代表值，无类型沿用原空值表现。旧版分页按代表值筛选。 |
| 旧版写入 | 新增和单类型编辑保留字符串契约，编辑省略或传 `null` 保留类型。多类型项目编辑时省略、传 `null` 或原样传回代表值均保留完整集合，传入不同值则拒绝整笔更新并提示使用新版。 |

新增 `sc_buyer_project_type`，以 `(project_id, project_type)` 为主键，`position` 记录顺序，`(project_type, project_id)` 支持筛选。项目 ID 为逻辑关联。保留原 `sc_buyer_project.project_type` 及其 CHECK 作为代表值列。Liquibase 将每个非空单值原样回填为首项，原空值不写入关联表。项目更新复用档案行锁，在同一事务更新类型集合和代表值。新版分页用 `EXISTS` 过滤并批量读取当页类型。

发布时暂停档案写入，回填后核对非空旧值逐项目等于首项，替换所有旧实例后恢复。首次写入多类型前可保留新表回退应用。若回退期间允许旧二进制写入，重新上线前暂停写入并以旧列重新同步关联表，已执行的回填变更集不会自动再跑。已有多类型时优先下线新版入口并保留兼容后端，必须回退旧二进制时暂停档案写入，防止两处数据分叉。参见 `docs/集成测试.md` 的项目类型多选章节。

#### 7.1.2 既有档案能力

结算方身份、启动后不可变性、历史回填与资金链路以 [项目独立结算方设计](./2026-10-14-project-settlement-buyer-design.md) 为准；列表/详情返回 `settlementBuyerCode` 和 `settlementBuyerName`。

`GET /supply-chain/projects` 筛选：`projectName`、`projectCode`、`status[]`、`buyerCode`、`projectType[]`、`periodFrom`/`periodTo`。

`GET /supply-chain/projects?view=simple`：名称/编号下拉，支持 `projectName`/`projectCode`/`buyerCode` 过滤（buyerCode 口径与分页一致：trim 精确解析，不存在返回 `BUYER_PROFILE_NOT_FOUND`），忽略其余筛选与分页。（2026-11-17，simple 视图 buyerCode 不生效修复）

原标准商品模型的普通分页列表每行返回只读 `skuCount` 和 `projectPriceSkuCount`，与项目详情采用同一统计口径：只统计该项目 `status=AVAILABLE` 的项目商品；当前通用定价版本显式覆盖分销价才计为专属价，当前继承盖过旧 L3，仅无通用当前版本时兼容旧冻结 L3，同一 SKU 只计一次（取价规则见 §7.2）。列表仅对本页项目批量读取商品、定价身份及当前版本，不逐卡调用详情，也不把缺失字段显示成真实的零。电影服务 SKU 的统计接线及专属模板投影尚待工程合同，不以本条覆盖标记推断其绑定状态。

`GET /supply-chain/projects/{projectCode}`、`POST /supply-chain/projects`、`PUT /supply-chain/projects/{projectCode}`：`projectName`、`buyerCode`、`projectType`、`startDate`、`endDate`、`settlementPartyType`（仅 `DISTRIBUTOR`）、`settlementBuyerCode`（独立结算方；创建省略默认关联方、更新省略保持原值）、`description`（≤500）。创建允许 `DRAFT` 或 `ACTIVE`（`POST` body 可带 `status`）；整档更新 body 可选带 `status`，未传时保持原状态，传入时按第 4.2 节状态机执行迁移，目标状态与当前状态相同时按幂等保存处理。`skuCount`、`projectPriceSkuCount` 只读统计。

`catalogMode` 默认 `MANAGED`，本批页面不展示。`appId`/`appKey` 本批不返回（避免密钥进入管理端列表）。

归属：项目创建后 `buyerCode` 永久不可变，`DRAFT` 也不得改归属；任何状态下显式提交不同分销商均返回 `PROJECT_BUYER_IMMUTABLE`。原草稿态可改归属的例外由[2026-09-27 业务编码规范化设计 §4](./2026-09-27-supply-chain-business-code-design.md#4-归属与不可变性)覆盖。

`PATCH /supply-chain/projects/{projectCode}` `{ "status": "ACTIVE"|"SUSPENDED"|"CLOSED" }` 按第 4.2 节迁移，作为状态操作的兼容入口；`PUT` 传入 `status` 时执行相同状态机校验。页面按钮：启动、暂停、恢复、结束。

### 7.2 项目商品

本节原模型为 `ProjectListing` + 标准商品 L3 覆盖或通用定价。以下 `pricing` 初始化、五组继承、L3 改价、专属价判断和列表金额投影仅用于该标准商品模型。电影项目关联真实服务 SKU；无专属价时专属模板空绑定并运行时继承同 SPU 分销商模板，首次专属改价创建并绑定自己的模板，目标规则见 §2.1，不能按本节“省略 pricing 初始化五组”替代。

- `GET /supply-chain/projects/{projectCode}` 详情增加关联分销商档案配置的 `productTypes[]`（`{id,name}`），名称与分销商详情同源；由项目查询权限返回，避免项目页面额外依赖分销商查询权限。项目详情「分销商品」展示「全部商品」及这些商品类型 Tab。「全部商品」传全部非空类型编码，档案未配置类型时省略筛选参数。切换 Tab 时重置到第一页，说明区、商品列表及新增按钮仍在原位置；本次不改新增商品弹窗。
- 项目商品分页新增可选 `productType`（动态类型编码，单值、重复键或逗号拼接均可，命中任一类型）；省略、空白或拆分后无有效编码时不筛选。服务端先限定当前项目未移除 listing，再沿 `buyer_product_id → platform_sku_id → platform_spu.product_type` 在数据库分页前筛选，`total` 与分页均按筛选后的集合计算；沿用 `pageSize=-1` 不分页时返回全部命中行及其真实 `total`。类型来自平台 SPU，不使用分销商档案类型替代商品真实类型；无命中返回空页。不传类型时筛选、分页和原有金额字段口径保持不变。
- 项目详情分销商品统一目录排序（2026-11-05）：普通查询、类型筛选及全量查询均在数据库分页前按 `spu.spu_code ASC, sku.sku_code ASC, listing.id ASC` 排序，不按更新时间、内部 SPU/SKU 主键或 listing 编码排序，也不在当前页内重排。继续按 listing/SKU 行分页，同一 SPU 可以跨页；前端沿接口顺序合并本页相邻 SPU，无需修改。普通查询用 LEFT JOIN 保留缺少分销商品、SKU 或 SPU 主数据的历史 listing，空编码遵循 MySQL ASC 的 NULL 在前规则，再以 listing 主键稳定排序；传类型时仍仅返回命中类型的行。关联不新增分销商品或平台商品状态过滤，不改变项目归属、移除过滤、总数、金额、继承和冻结快照；不新增字段、索引或数据库迁移。
- 项目新增商品待选分页使用 `GET /supply-chain/buyers/{buyerCode}/products?projectCode={projectCode}`；由服务端按项目排除已加入商品并保持当前分销价等列表字段，不在前端用当前页项目商品过滤。
- `POST /supply-chain/projects/{projectCode}/products` body `{ items: [...] }`：SKU 必须已是所属 Buyer 的未移除分销商品，否则 `PROJECT_SKU_NOT_IN_BUYER_CATALOG`。默认 `l3AdjustMode=FOLLOW_L2`（不写 L3）。批量配置可同时带 L3。
- 每个 `items[]` 可选带 `pricing`，字段沿用新增分销商品的五组继承/覆盖请求，含 `distributionHideThresholdPercent` 与税务字段；省略时初始化全继承项目通用定价，传入时在新增 listing 的同一供应链事务内保存项目通用定价，任一行定价失败整批回滚。`pricing.distributionInherited=false` 且规则完整时，当前项目通用定价版本的 `distribution_price_cents` 是该 SKU 的项目专属价。旧 `l3AdjustMode` 与行内通用定价不得在同一行同时使用，避免两套 L3 来源冲突。
- 2026-10-23 用户确认的恢复边界：上述省略 `pricing` 的全继承规则包含已移除商品的重新添加，分销价、销售价、服务费、利润隐藏、税务五组全部恢复继承，旧项目规则不再生效；listing、身份与历史版本保留。仍有效的商品重复添加不清除既有覆盖；重新添加显式传入 `pricing` 时以本次配置为准。重置与整批保存同事务，不修改历史订单或自动修复现有有效商品；事务与级联顺序见 `2026-09-15-generic-batch-pricing-design.md` §5.2。
- `PATCH /supply-chain/projects/{projectCode}/products/{listingCode}` 改价（写/清 L3，发新 `ProjectListingVersion`）
- `DELETE /supply-chain/projects/{projectCode}/products/{listingCode}` 逻辑移除（目录项不再可采购；历史订单仍读冻结版本）

新增即对项目可采购（等价上架）。项目商品行沿 `listing.buyer_product_id → sc_buyer_product.platform_sku_id → sc_platform_sku.spu_id → sc_platform_spu` 增补 `spuCode`、`spuName`、`productType`、`productTypeName`、`productClassification`、`categoryName`、`marketPriceCents`：SPU 编码、名称、类型编码、供货命中分类码取当前 SPU 主数据；类型名称取 `sc_product_type.type_name`；分类显示名称取 SPU 主类目 `sc_product_category.category_name`；市场价取当前 SKU 的 `market_price`（市场划线价/吊牌价，CNY 分），不得由 `suggested_sale_price`、旧 L1 或 B 端分销价推算。关联主数据缺失时对应展示字段返回空值，0 分市场价是有效值；类型名称或类目名称缺失时保留编码供页面兜底显示。只增加列表展示字段，不改价格计算和冻结版本。列表原有金额：`suggestPriceCents`（历史 L1 兼容）、`suggestedSalePriceCents`（C 端 SKU 建议价）、`platformBasePriceCents`（B 端项目调价基数）、`distPriceCents`（当前有效分销价）、`projectPriceCents`、`finalPriceCents`、`priceSource`、`projectPriceCovered`。保留 `l3AdjustMode=EQUAL_L1` 请求枚举，但页面文案改为“等于平台默认分销价”；`CUSTOM` 以同一 B 端基数计算。

项目商品列表取价（2026-11-05 修订）：当前通用定价版本明确覆盖分销价（`distributionInherited=false`）时，`projectPriceCents` 与 `finalPriceCents` 取该版本的 `distribution_price_cents`，`priceSource=L3`、`projectPriceCovered=true`；若计算结果因依赖缺失为空，金额保持空值，不回退旧冻结价。已有当前通用版本且分销价继承时，忽略旧冻结 L3 标记；没有当前通用版本的历史行才兼容旧 L3 专属价。除此之外，无专属价的 `finalPriceCents=distPriceCents`，来源层级取当前上级分销价来源，`projectPriceCents=null`。零价有效、缺价保持空值，不以旧冻结金额兜底。`projectPriceSkuCount` 与列表采用同一覆盖判断，每个 listing 只计一次。只改变管理端只读投影，不重算、不写入价格版本；下单首冻、永久报价、历史订单和资金逻辑不变。

定价来源名称（2026-10-16 增补，2026-11-05 对齐当前配置优先级）：`GET /supply-chain/projects/{projectCode}/products` 每行追加只读字符串 `priceSourceName`，供项目详情「分销商品」列表展示。沿用本节 `projectPriceCovered` 的判断：当前通用分销价显式覆盖，或无当前通用版本且历史冻结版本为 L3 时，返回当前项目的 `projectName`；否则返回项目关联分销商（`sc_buyer_project.buyer_id → sc_buyer.id`）的 `buyerName`，与其组织等级无关。只覆盖销售价、服务费、利润隐藏或税务不构成项目专属分销价；金额相同、为 0 或暂时为空均不改变来源主体判断。项目名称或关联分销商主数据缺失时该字段为空，不用编号、上级名称或“平台默认定价”猜测补齐。关联分销商在非空分页内至多读取一次，空页不读取。`priceSource` 与当前展示价格同源，分页、过滤、选品约束及不可售判定不变，不触发重算、写入或外部调用。OpenAPI 字段说明、响应示例与运行时 JSON 同步对齐。

项目详情「分销商品」前端配套（2026-10-18 确认）：在商品列表增加「定价来源」列，直接显示该行 `priceSourceName`；为空时显示 `-`。该字段是来源主体名称，不是 `priceSource` 的 L1/L2/L3 层级码。前端不根据金额、项目覆盖标记或组织树重新判定来源；用户确认“对应层级分销商”即该项目关联的分销商。新增列不改变筛选、分页、价格或保存操作。

项目专属规则空态（2026-11-05 修订，替代禅道 179 默认文案方案）：`pricingRule` 保留只读可空字段以兼容接口，但返回 `null`，不再返回“分销价=建议销售价”。前端仅在 `projectPriceCovered=true` 且当前配置 `distributionInherited=false` 时展示该项目的 `distributionRule`；无专属价显示原空态 `-`，即使继承组保留了非空规则也不得展示。仅配置税务等其它分组不构成分销价覆盖。不向原始配置填充默认规则，历史无通用配置行不猜测公式。运行时 JSON、OpenAPI 字段说明和响应示例同步对齐。

项目商品分页行追加 `projectPricingConfig`：返回该 listing 的 `sc_project_sku_pricing.current_version_id` 所指向版本的 `override_json`，映射为与 `ProjectOverrides` 同字段、同值的强类型响应对象。对象保留分销价、销售价、服务费、利润隐藏、税务五组各自的 `*Inherited` 开关和覆盖规则；税务返回服务端归一化并保存后的元数据。已有综合定价版本且全部继承时返回五组 `*Inherited=true` 的对象；没有当前综合定价版本的历史行返回 `null`，不得以旧 `ProjectListingVersion` 猜测通用规则。只读取当前指针，不按最大版本号选取，也不以 `effective_config_json` 中的继承结果冒充项目覆盖配置；当前指针悬空、版本不属于该定价身份或 JSON 损坏时应报错，不静默降级。先限定项目并分页 listing，再批量读取本页定价身份与当前版本，避免逐行增加查询。原始覆盖配置不随展示转换；金额按本节当前价格投影规则返回，持久化冻结记录及订单快照不变；读取不触发重算、版本发布或外部字典调用。

该 GET 的 OpenAPI/Swagger 响应须提供具体的 `code`、`msg`、`data.total`、`data.list[]` 模型，列表每个字段均有业务说明；`projectPricingConfig` 的实际 Java 响应字段直接使用带注解的强类型模型，不依赖 `@Schema(implementation=...)` 将领域记录伪装为另一种类型。Swagger 必须展开五组继承标记、覆盖规则以及公式、服务费、利润隐藏和税务的子字段，说明 `true` 继承直接上游、`false` 使用该组覆盖。继承组的规则通常为 `null`，但分销价、销售价、服务费和利润隐藏组若提交时同时带有规则，保存记录可能保留该规则；响应须原样回显，而价格计算会忽略该组规则。税务组经请求归一化后，继承时元数据为 `null`。公式说明 `(基数 × percentage / 100) operator operand`、基数和运算符枚举、加减的元与乘除系数单位；服务费说明以商品小计为基数；利润隐藏说明百分数与阈值范围；税务说明是否含税、字典编码与保存时解析的名称。文档专用外层响应模型只描述现有 JSON 契约，不改变接口签名或保存逻辑；契约测试校验实际字段类型、生成的 schema 与序列化 JSON 一致，避免 Knife4j 将泛型分页响应或嵌套配置展示为无具体字段的对象。

`200` 响应须提供可直接查看的完整 JSON 示例，包含响应包装、分页、列表行所有字段和五个非空规则对象的全部子字段；继承形态通过五组字段说明和联调场景解释。示例中的金额单位为分，公式运算值单位遵循各规则说明；旧冻结价字段与新项目综合定价覆盖配置应明确区分。测试环境 Knife4j 4.5.0 对 OpenAPI `content.examples` 中已解析为 JSON 对象的 `value` 不渲染“响应示例”，故该接口将完整示例放在响应 `schema.example`，不用多个 `content.examples`；对象引用字段不标注会生成 `type: null` 的 `nullable=true`，避免 Knife4j 将 `projectPricingConfig` 及规则对象显示成 `null` 类型。以上仅修正文档生成，运行时配置为 `null` 的 JSON 语义不变。契约测试解析示例 JSON，对照实际响应模型的序列化字段集合逐层校验，并断言引用字段不会生成 `type: null`，防止示例遗漏字段或再次空白。

新增、改单条 L3 与旧批量 L3 试算/发布共用价格来源：存在分销商 SKU 当前通用定价版本时，`FOLLOW_L2` 冻结其 `distribution_price_cents`，按该版本的分销价继承标记保留 L1/L2 来源；`EQUAL_L1`/`CUSTOM` 的基数取该分销商版本引用的平台默认定价版本 `distribution_price_cents`。通用版本存在但所需金额为空或被引用的平台版本缺失时失败关闭，不回退旧价；只有分销商通用版本缺失的历史行才沿用旧 L1/L2。项目商品列表的当前分销价使用同一来源，已发布的项目冻结版本与历史订单不得回写。

改 L3 或改分销商 L2 覆盖**不回放**已发布版本；当前指针切换在同一本地事务完成。在途单继续用冻结快照。

## 8. 定价解析（本批管理端）

原标准商品历史 L1/L2/L3 管理端的有效 B 端结算单价如下；标准商品现行通用定价另见 09-15 设计，电影模板按 §2.1，不进入以下解析链：

```text
若项目 listing 存在 L3 覆盖 → L3
否则若该 BuyerProduct 存在手工 L2 覆盖 → 覆盖 L2
否则 L1
均无 L1 → 标准商品不可发布 / 受理失败 PLATFORM_SETTLEMENT_PRICE_MISSING
```

上述原标准商品模型无加价模板，「模板 L2」一层不存在。`FOLLOW_TEMPLATE` 清除手工覆盖后下一跳即 L1。该历史枚举不代表电影项目空模板绑定；电影未绑定专属模板时运行时继承同 SPU 分销商模板。

`EQUAL_L1`：覆盖值 = 当前 L1 **B 端结算分**，不是 C 端 `marketPrice`。`CUSTOM`：`round(L1结算分 * percent / 100) + amountCents`，结果必须 >0。percent 为整数百分比，100 表示等于 L1。折扣基点 `discountBp` 仅用于供应商 Offer 的 `DISCOUNT` 模式（10000=100%），不要与这里的 percent 混用。

O2O / INSTORE 仍 `buyerSettlementAmount = channelPayAmount`，不读三级价。

## 9. 错误码（增量）

沿用 08-28 第 11 章。新增：

| 码 | 含义 |
| --- | --- |
| `ENUM_NOT_OPEN` | 未知枚举值（替代「时效非空即拒」）。目录短文案不变；运行时 `msg` 须包含枚举类型、提交值与允许值 |
| `CATEGORY_CHAIN_INVALID` | 仅类目树主数据父子不合法；供货配置与分销商档案不用此码 |
| `BUYER_PARENT_INVALID` | 上级/等级不合法或成环 |
| `BUYER_PRODUCT_DUPLICATE` | 分销商品 SKU 已存在 |
| `L2_OVERRIDE_INVALID` | L2 覆盖公式或金额不合法 |
| `L3_OVERRIDE_INVALID` | L3 覆盖不合法 |
| `PROJECT_BUYER_IMMUTABLE` | 非草稿项目不可改分销商 |
| `PROJECT_PLATFORM_SETTLEMENT_NOT_ENABLED` | 平台结算未开放 |
| `PROJECT_STATUS_INVALID` | 非法项目状态迁移 |
| `PROJECT_SKU_NOT_IN_BUYER_CATALOG` | 项目 SKU 不是该分销商的分销商品 |
| `SUPPLY_SCOPE_MODE_INVALID` | 供货配置模式集合为空或含未知值 |
| `BUYER_OPENING_ALREADY_DONE` | 历史错误码保留；分销商 PUT 已按 2026-10-23 设计允许编辑余额，不再抛此错误 |
| `BUYER_CREDIT_CODE_DUPLICATE` | 公司名称+统一社会信用代码联合重复 |
| `INVOICE_FIELD_INVALID` | 开票信息字段不完整或与抬头类型冲突 |
| `SUPPLIER_CODE_REQUIRED` | 排除已添加供应商品时必须指定供应商（`excludeAddedSupplierOffers=true` 但 `supplierCode` 空白） |

原 `SUPPLIER_ENUM_NOT_OPEN` 收敛为 `ENUM_NOT_OPEN` 的别名或停止新抛，实现时只保留一个码。

## 10. 测试门禁

`*Test`：

- `BuyerStatus` 含黑名单可逆；`BuyerProjectStatus` 含 `CLOSED` 可恢复、不能从草稿直接结束。
- 组织树：一级无上级、二/三级上级校验、成环拒绝。
- 原标准商品历史 L3 > 手工 L2 > L1；`FOLLOW_TEMPLATE` 清除手工覆盖后回到 L1（此模型无模板层，不排除电影模板）。
- 供货模式 5 值 + 一行多模式；三码元组仍唯一。
- 金额分；开票 `GET` 无行预填不落库；`PUT` 企业/个人校验；保存不回写档案。

`*IntegrationTest`：

- 供应商创建期初、编辑再带余额被拒。
- 供货配置类型或分类变更保存时，原配置对应的全部未退役 Offer 置为 `RETIRED`，改回不恢复；即使新分类或其它配置仍覆盖也移除，重新选品产生新 Offer。原样保存及仅模式、数量、可售品类变化不误退役；配置或定价失败整笔回滚，保留历史履约版本与订单冻结数据。
- 合作商品 `POST .../offers` 后状态为 `PUBLISHED`。
- 分销商品改价写 L2 覆盖；项目 listing 冻结后改 L2 不影响在途单。
- 项目 batch SKU 无 BuyerProduct 时失败。
- Liquibase 追加 5 模式 CHECK。
- 开票 `023` 建表；无行 GET 不 insert；PUT 后改档案仍返回开票行且不回写档案；开户账号明文落库。

`*ContractTest`：管理端 JSON 字段名与枚举名；供应商/分销商映射 `GET/PUT …/invoice`；类目/标品/项目路径无 `invoice`；Controller `@Tag` / 方法 `@Operation` 齐全（见 §3.6）。

配置契约还须断言 `application.yaml` 的管理端包模式能匹配 `interfaceapi.admin`，避免 Controller 因包名
偏离框架默认 `**.controller.admin.**` 而丢失 `/admin-api` 前缀；网关配置评审须同时检查供应链业务路由
与 Swagger 聚合路由。

`*ArchitectureTest`：Admin Controller 不访问供应商 Adapter；原接口任务不得新增 `tradecore.pricing` 的历史门禁不作为电影新模型的模块设计结论；O2O / INSTORE 应用服务不得依赖 `SupplierRoutingEngine` 选供。电影工程边界按新基线补充，完整范围见 09-12 范围对齐 §12。

## 11. 前端对齐清单

独立前端任务/团队按以下契约完成权限菜单接入；本后端任务不修改或构建前端工程。逐步说明、按钮对照表、联调账号与验收清单见
`docs/superpowers/specs/2026-09-06-supplychainhubweb-dynamic-menu-handoff-design.md`。

1. 删除 `remaining.ts` 中供应商、分销商、项目的无条件静态路由；登录后请求 `system-server` 权限信息并动态注册获准页面。后端兼容接收但忽略 `applicationCode`，前端不得依赖该参数过滤菜单。
2. 页面按钮接入 `v-hasPermi` 或等价指令，允许集合同时包含 `supply-chain:admin` 与对应细权限；刷新、直接粘贴 URL 均不得恢复未授权路由。
3. 保持当前业务 mock 开关，不把“菜单动态化”与“REST 数据联调”捆成一次不可回滚发布。菜单模型、站点隔离与联调门禁见 `docs/superpowers/specs/2026-09-03-supply-chain-admin-rbac-design.md`。

关闭 `USE_SUPPLIER_MOCK` / `USE_DISTRIBUTOR_MOCK` 时再完成以下业务接口对齐；后端不提供 `/scm` 兼容：

1. URL 从 `/scm/supplier/page|get|create` 改为 REST：`GET/POST /supply-chain/suppliers`、`GET/PUT/PATCH /supply-chain/suppliers/{supplierCode}`，分销商/项目同理。
2. 身份从数字 `id` 改为 code（可用响应里的 `id` 仅作 row-key）。
3. 金额从元改为分，或在 API 层换算。
4. 状态从 `1/2/3` 改为枚举名；状态变更用 `PATCH`，不要 `/update-status`。
5. 品类/类型/分类从 mock 小写码改为 system 字典枚举名（`sellableCategory` 等）；不要拉 `GET /supply-chain/categories` 填供货配置或新增分销商。见字典专文 §8。
6. 供货模式从 `dropshipping` 改为 `DROP_SHIP` 等；发货时效/结算/对接小写码改为第 4.2 节常量。
7. 开票页签对接 `GET/PUT …/{code}/invoice`（`titleType` 英文枚举，用 `persisted` 区分预填）；去掉删除供应商/分销商/项目主体（子资源 `DELETE` 只用于移除商品）。不要提交 `settlementPartyType=PLATFORM`。
8. 项目加购 SKU 的标品弹窗改为只列出该分销商已有分销商品（带 `projectCode` 调 `GET /products/skus`）。
9. 「按分销价=销售建议价」→ `l2AdjustMode=EQUAL_L1`；「按项目价=销售建议价」→ `l3AdjustMode=EQUAL_L1`；基数是 L1 结算分。
10. 指定配送区域：把地区选择结果转成 6 位 `adcode` 数组，不要把系统地区内部 id 直接当行政区划码，除非二者已是同一 6 位码。
11. 证件上传：把基础设施文件模块的 `fileKey` 传给供应链，不要把可访问 URL 当 fileKey。

测试环境 REST 已验收，见 `docs/集成测试.md` 第 7.7 / 7.8 节。

## 12. 相对 08-28 / 现实现的变更摘要

- 管理端对外契约改为 REST（名词资源 + HTTP 方法）。已有 `PUT .../status` 等仅作兼容别名。
- 供货模式 2→5，配置行支持多模式。
- 发货时效/结算/对接从「非空即拒」改为封闭枚举可存。
- `BuyerStatus.BLACKLIST`；`BuyerProjectStatus.CLOSED`。
- Buyer 组织树（parent + level）。
- L2 允许 SKU 手工覆盖。
- 合作商品新增默认上架。
- 管理端 REST 以本文字段名为准；供应商已有接口做兼容扩展（新增查询参数与字段），不改已有成功用例的必填语义。
- a15：供应商/分销商开票独立子资源，见 `docs/superpowers/specs/2026-09-07-供应链管理端开票信息设计.md`。
- a6 修订：供货/分销商品类改为字典三码，SPU 打标签后按三码命中，见 `docs/superpowers/specs/2026-09-07-供应链管理端表单字典与标品标签设计.md`。

## 13. 模块边界

| 模块 | 职责 |
| --- | --- |
| `tradecore.supply` | 供应商档案、5 模式、供货配置子表、Offer 上架默认、开票 |
| `tradecore.buyer` | 分销商档案、组织树、黑名单、联系人/证件扩展、开票 |
| `tradecore.catalog` | BuyerProduct、L2 覆盖版本、ProjectListing、L3 |
| `tradecore.account` | 分销商期初仍走采购商唯一账本；供应商期初仍走供应商结算账户 |
| `interfaceapi.admin` | 本文 REST；不编排供应商调用 |
| `routing` | 不读取 `supplyPreference=COMPREHENSIVE` |

Liquibase 只追加新 changeset；开票为 `023-admin-invoice`；表单字典与三码为 `024-admin-form-dictionary-codes`（system 侧 `002-admin-form-dictionaries`）；供货模式字典由 system 侧 `003-supply-mode-dictionary` 追加。禁止回改已执行变更集。
