# 通用批量定价与项目报价详细设计

> 2026-11-17 电影定价重构方案：[可选模板、项目实时公式与 QLExpress](./2026-11-17-movie-optional-pricing-qlexpress-design.md)。用户确认电影无模板或所选模板未命中时采用项目商品公式。拟复用本文五组配置及金额口径，但只保存电影规则，不物化场次成交价，也不改变本文标品的静态版本及永久报价合同。当前仅方案，本文 §1.1 的电影强制模板边界属于旧实现说明。

> 2026-10-24 后续方案（业务原则已确认，书面技术方案待审阅、未实施）：[SKU 上下架、合作报价即时生效与范围利润控制设计](./2026-10-24-sku-shelf-and-commercial-offer-design.md) 拟拆开商业成本与履约资格，复用本文三层不可变定价及永久报价冻结。负利润／低于阈值提示后允许保存，利润隐藏只属于实际分销商／项目范围；候选逐个按本单冻结分销结算价排除亏损货源，不能以规则供货价上限替代。本修订不代表已修改计算器、路由或共享环境。

> 2026-10-11 当前规则修订：最低有效供货价只读当前可履约已上架 Offer 的有效发布版本，取消身份列回退。商品列表、价格筛选和通用定价统一校验连接器、库存、归属、平台可售与有效期；待发布编辑不改变有效旧版本成本。 以[《供应商合作商品独立上下架与有效供货价》](./2026-10-11-supplier-offer-lifecycle-design.md)为准。本次尚未部署。

本文为标准商品通用批量定价的现行依据，接续 `2026-09-12-supply-chain-prd-scope-alignment-design.md` 中的历史标准商品价格模型。本文的“模板”是一次性应用到当前所选 SKU 的通用规则，不是可命名、复用或自动套用未来 SKU 的模板资产。电影快票、慢票模板及配套定价已按[一期范围 §4.3](./2026-09-12-supply-chain-prd-scope-alignment-design.md#43-电影场景定价纳入一期2026-11-09)纳入一期，其独立 SPU/SKU、模板归属和空绑定继承以[《电影快慢票 SPU 与分销商、项目定价模板设计》](./2026-11-10-movie-pricing-template-design.md)为准；电影拥有真实目录服务 SKU，不直接复用本文 SKU 定价身份、五组配置、旧 L2/L3 或永久报价契约。

## 1. 范围与不变量

1. 本文全部公式、自动初始化、可售状态、版本级联、接口及报价门禁仅适用于原标准商品（卡券、直充等），不因电影服务存在真实 SKU 就套用于电影。淘宝闪购 O2O 与大润发 INSTORE 继续冻结渠道实付金额。
2. 单次操作只允许位于商品默认、一个分销商或一个项目作用域，最多 200 个 SKU；同一事务全部成功或全部回滚。
3. 三层解析顺序为“平台商品/SKU 默认定价 → 分销商 + SKU 继承/覆盖 → 项目 + SKU 继承/覆盖”。三层均按
   分销价、销售价、服务费、利润隐藏、税务五组配置；税务也纳入商品默认层。下游每组可整组继承或整组覆盖，
   税务覆盖时 `taxIncluded` 与 `taxRateCode` 必须同时显式传入；管理端接口对不完整税务组的降级兼容规则见 §4。
4. 新标准商品平台 SKU 创建时同步插入商品定价身份，并由 SPU+SKU 复合创建事务自动发布第一版系统默认定价；复合更新
   对新增 SKU 或仍无当前版本的 `UNPRICED` SKU 执行相同初始化，已有人工定价版本绝不覆盖。系统默认规则为：
   分销价与销售价均 `DIRECT_MARKET_PRICE`，服务费按 `商品小计×100%×0` 计算且隐藏自定义文案，分销区与销售区
   利润隐藏阈值均为 0，税务固定为 `taxIncluded=false + NON_TAXABLE`。无有效供货价时仍发布版本并进入
   `DEPENDENCY_MISSING`；市场价低于有效供货价时以 0 阈值进入 `MARGIN_HIDDEN`。创建分销商品时必须同步
   插入 `sc_buyer_sku_pricing` 身份行（`pricing_status=UNPRICED`，`current_version_id` 为空）；创建项目
   商品时同步插入 `sc_project_sku_pricing` 身份行。采购商目录 `availableOnly=true` 只返回分销商定价
   `READY` 的标准商品；全量目录对非 `READY` 身份标记为不可用。报价与标准履约只接受项目定价 `READY`。
   新建或复活下游商品时，若直接上游已有定价版本，则在同一事务立即按全继承配置生成下游版本；若上游尚未
   定价则保持 `UNPRICED`，待上游首次保存时由级联重算自动生成。
   项目商品移除后重新添加且省略行内 `pricing` 时，五组配置全部恢复继承，具体边界及事务顺序见 §5.2；
   不把仍有效的项目商品重复添加解释为清除配置，不改变分销商品自身的恢复语义。
5. 持久化公式和当时计算结果。依赖或上游有效配置变化时逐层创建新不可变版本，不修改历史版本；已签发报价及订单继续引用
   原版本。
6. 价格重算期间、依赖缺失、最低有效供货价为零、利润低于阈值时，仅受影响的商品、分销商及项目定价不可售，
   不修改平台 SPU/SKU 的上下架状态。条件恢复后自动恢复。
7. 平台 SKU 的 `suggested_sale_price_rule_json` 只负责生成商品主数据字段 `suggested_sale_price`；本文的
   `salesRule` 以该物化字段作为可选依赖并生成最终 `sales_price_cents`。两套规则不得共表、互相覆盖或在接口层
   复用同一业务名称。建议价物化结果变化后仍按本节同步事件机制逐层重算通用定价版本。

### 1.1 电影服务 SKU 与电影模板的独立边界（2026-11-10）

按[电影新基线 §2～§6](./2026-11-10-movie-pricing-template-design.md#2-商品身份与目录边界)，快票、慢票是两个独立 SPU，各自使用真实服务 SKU；规格均可名为“在线选座（实时）”，但不能共用 SKU，`sku_code` 保持非空、唯一。分销商和项目目录关联真实服务 SKU，场次、座位仍动态供给；目录资料价及库存不能作为电影成交价或座位库存，存在 SKU 不表示改走 CARD。

电影模板归属“分销商 + SPU”或“分销商 + 项目 + SPU”，取消适用全部分销商。项目没有专属价时专属模板引用为空，取价时解析所属分销商同 SPU 模板；首次专属改价创建并绑定项目模板，后续修改同一模板身份。该继承不生成本文三层 SKU 五组配置，也不受标准商品主体目录模板审批或旧 `FOLLOW_TEMPLATE`/L2/L3 语义约束。电影移除商品、取消专属价的处理尚未确认，不能套用 §5.2 的标准商品恢复规则。

分销商、项目快捷入口只编辑各自模板全国规则且保留城市例外，完整城市配置在电影场景完成；三处共用模板和不可变版本，不另存通用定价公式或叠加另一套服务费。电影在所选模板内按城市优先于全国规则动态报价，冻结真实 SPU/SKU、模板及版本、场次座位和独立金额语义，已冻结有效报价、在途订单保持原快照；报价仍走电影短时有效、验座、锁座与出票生命周期。

上述是待实现的已确认业务边界，不代表 §6 的 REST、现有定价表或 §7 的标准报价凭证已经支持电影。项目专属模板城市规则如何复制/继承、金额基数及计费舍入、删除/停用和物理合同按新基线 §7 待明确，不用本文标准商品默认值补齐。


## 2. 公式与精度

分销价、销售价统一使用：

`(价格基数 × 百分比) 运算符 固定值`

- 价格基数：`MARKET_PRICE`、`SUGGESTED_SALE_PRICE`、`SUPPLY_PRICE`。
- 百分比必须大于 0，最多 2 位小数，不设上限；大于 100 仅由前端提示亏损风险。
- 运算符：`ADD`、`SUBTRACT`、`MULTIPLY`、`DIVIDE`。
- `ADD/SUBTRACT` 的固定值是元，最多 2 位小数且不得为负；`MULTIPLY/DIVIDE` 的固定值是无量纲
  系数，最多 4 位小数且不得为负；`DIVIDE` 的固定值不得为 0。
- 使用 `BigDecimal` 从左到右计算，中间过程不按分舍入，最终统一 `HALF_UP` 到 CNY 分。
- 最终结果允许为 0；任一所选 SKU 结果小于 0，整批回滚。
- 直接模式 `DIRECT_MARKET_PRICE` 分别表示分销价或销售价直接等于市场价。

服务费公式为 `(商品小计 × 百分比) 运算符 固定值`，商品小计为 `销售价 × 数量`，其精度、运算符
和非负规则与价格公式一致。用户实付为 `商品小计 + 服务费`；服务费归平台。服务费文案显示开关只控制
自定义说明文案，结算页、支付页和订单详情必须始终展示服务费金额与用户实付总额。

## 3. 供货价与利润隐藏

最低供货价由 `EffectiveSupplyPrice` 解析，商品列表、标品 SKU 查询与本节依赖读取必须共用。对每条
已发布且供应商启用的 Offer：当前版本已到 `valid_from` 且未到 `valid_to` 时，读取
`sc_supplier_offer_version.supplier_settlement_unit_price`；否则回退合作商品身份列——`FIXED` 用
`draft_unit_price`，`DISCOUNT` 用 `suggested_sale_price × discount_bp / 10000`（中间不按分舍入，最终
`HALF_UP` 到 CNY 分），`REALTIME` 不是候选。多个有效报价取最低价。管理端合作商品不写报价版本，见
`docs/superpowers/specs/2026-09-22-effective-supply-price-identity-fallback-design.md`。
路由仍只使用带当前版本且连接器有效的报价。

市场价、销售建议价为 0 是合法价格。没有有效供应商品或最低供货价为 0 时仍可保存规则，但状态为
`DEPENDENCY_MISSING`，保留最后一次有效结果供管理端审计，用户端不可售；依赖恢复后发布新版本。
以 `SUPPLY_PRICE` 为基数的公式在供货价缺失或为 0 时不得先算出负数再整批失败，应直接进入
`DEPENDENCY_MISSING`。非供货价基数的负数结果仍整批回滚。

单品分销利润率为 `(分销价 - 最低供货价) / 最低供货价 × 100%`，服务费不参与。分销区阈值和销售区
阈值分别保存原值，均允许空或 0～100（最多 2 位小数）；实际阈值取非空值的最大值。隐藏判定必须使用
未舍入交叉相乘 `(分销价 - 供货价) × 100 < 阈值 × 供货价`，不得先把利润率四舍五入到 4 位再比较；
四位小数只作为持久化展示快照。利润率严格小于实际阈值时状态为 `MARGIN_HIDDEN`，等于阈值时保持可售；
依赖变化后自动重新判断并恢复。

## 4. 税务展示属性

税务信息只用于结算展示，不参与定价、利润、服务费或路由。平台商品/SKU 保存默认税务配置，分销商 + SKU 可整体继承或
整体覆盖，项目 + SKU 再可整体继承或整体覆盖。有效税务解析顺序为“项目覆盖 > 分销商覆盖 > 商品默认”。税率来自 system 字典 `supply_chain_tax_rate`，由 system 服务自身的 Liquibase 变更集 `releases/1.0.0/009-supply-chain-tax-rate-dictionary.sql`（主清单 `db.changelog-1.0.0.yaml`）在服务启动时自动向主数据源执行迁移与幂等初始化。供应链通过显式注册的
`DictDataCommonApi` 实时读取启用项校验，不跨库读取 `system_*`。RPC 不可用时保存失败并整批回滚；既有
价格读取和下单不依赖字典 RPC。

字典值采用稳定编码，字典标签用于展示；初始值为 `RATE_6`、`RATE_9`、`RATE_13`、`NON_TAXABLE`，
并在字典备注中保存可解析的十进制税率（如 `0.06`、`0.09`、`0.13`，`NON_TAXABLE` 为 `0`）。新增税率无需
发布供应链服务。`taxIncluded=false` 时税率编码必须为 `NON_TAXABLE`；`taxIncluded=true` 时必须选择一个
启用字典项，包括 `NON_TAXABLE`。领域 `TaxMetadata.taxIncluded` 为可空布尔，JSON 缺字段不得默认成不含税。

接口兼容规则（2026-09-22 修订）：下游两层（分销商、项目）的管理端接口对不完整税务组不再直接拒绝，统一在映射层
`GenericPricingRequestMapper.normalizeTaxGroup` 降级归一化——声明覆盖（`taxInherited=false`）但 `taxIncluded`
缺失或 `taxRateCode` 为空时，整体降级为继承并丢弃已携带的残缺字段；声明继承（`taxInherited=true`）时忽略任何
携带的税务字段。只有「覆盖且两字段完整」才保留覆盖并继续严格校验（`taxIncluded=false` 必须配 `NON_TAXABLE`，
`taxIncluded=true` 必须是启用字典项）。降级只发生在接口边界，领域已发布版本的税务快照保持完整；
商品默认层无继承概念，不适用该规则。

管理端商品默认定价的前端序列化规则（2026-10-11 修复）：`taxRateCode` 为必填字符串。
不含税时税率下拉可以禁用、表单中的选择值可以清空，但 `PricingForm.getValues` 必须输出
税率常量 `NON_TAXABLE`，`PriceDialog.submit` 必须无条件携带该编码；含税时输出所选启用字典值。
不把 UI 禁用状态解释为 HTTP 字段可省略。后端请求 DTO 对 `taxIncluded` 使用 `@NotNull`，
对编码使用 `@NotBlank`，映射器及领域继续校验完整组，不自动推断缺失的含税标志，不放松字典启用校验。
前后端字段注释、OpenAPI 必填声明及常量注释统一说明本节契约；这是结算展示元数据，不参与价格计算。

## 5. 版本、继承与可售状态

商品默认配置由 `sc_platform_sku_pricing` 指向不可变 `sc_platform_sku_pricing_version`；分销商配置由 `sc_buyer_sku_pricing`
指向不可变 `sc_buyer_sku_pricing_version`；项目配置由
`sc_project_sku_pricing` 指向不可变 `sc_project_sku_pricing_version`。分销商与项目版本都同时保存每组继承标记、
覆盖规则和解析后的完整有效快照，因此商品默认、分销商规则或基础价格变化时，会逐层为受影响对象生成新版本。

有效配置解析顺序：

- 分销价、销售价、服务费：项目覆盖 > 分销商覆盖 > 商品默认。
- 利润隐藏：项目覆盖 > 分销商覆盖 > 商品默认；组内仍取两个输入阈值的较高者。
- 税务：项目整体覆盖 > 分销商整体覆盖 > 商品默认。
- 商品默认尚未定价时，下游继承组无法解析，该 SKU 保持 `UNPRICED`；旧 `sc_platform_settlement_price` L1 仅保留兼容，不是新三层通用定价的上游。

可售状态取 `READY`、`UNPRICED`、`RECALCULATING`、`DEPENDENCY_MISSING`、`CALCULATION_FAILED`、
`MARGIN_HIDDEN`。管理端批量保存发现负数等确定性非法结果时整批失败；仅依赖缺失允许落规则并进入不可售。
商品基础价格、供应商报价价格/状态变化时，同一事务把受影响聚合标记为 `RECALCULATING` 并 `SELECT … FOR UPDATE`
定价身份，随后生成新版本。其它报价会话等待行锁，提交后直接看到新版本，而不是先读到已提交的中间
`RECALCULATING`。报价入口还会按当前时间检查报价有效期并惰性补偿重算，避免定时边界漏算。

商品与供应商应用服务通过 Spring 同步事件发布 `platformSkuId`，定价监听器在原事务内完成重算。这样既保持
主数据写入与新价格版本的事务一致性，也避免商品/供应商服务反向依赖完整定价编排服务；监听失败必须向上
传播并回滚上游主数据事务，不能捕获后改写为 `CALCULATION_FAILED` 再提交，也不能异步吞掉或延迟到事务
提交后才处理。计算器以状态码返回的 `DEPENDENCY_MISSING`、`MARGIN_HIDDEN` 是可提交的不可售结果，不属于
监听失败。

### 5.1 与整商品同步上架的多 SKU 锁顺序（2026-10-11 复审修正）

人工平台批量定价、系统默认定价初始化在进入原请求序列的校验/版本发布前，按平台 SKU 主键升序逐行 FOR UPDATE 预锁所有存在的请求规格。编码与主键的预解析不持子锁，锁定后重新加载真实行，再按原请求顺序保留已有错误、发布和继承语义；草稿自动初始化仍不沿用人工定价的两层 ACTIVE 准入。

复合编辑与同步上架先锁父商品、商品类型行，再按主键升序预锁已有规格，才执行原请求序列及同步初始化。该顺序与整商品同步上架、批量税务共用的不变量一致；人工定价仍只读取父商品，不额外引入父锁或改变可售判断。不能只在初始化监听器入口排序，因为复合编辑之前已经更新规格并持有子锁。实施和并发验证见 `docs/superpowers/specs/2026-10-11-platform-product-batch-shelf-sync-design.md#41-复审修正显式-null-与相交多-sku-批次锁顺序`。

### 5.2 项目商品移除后重新添加的五组继承恢复（2026-10-23）

用户确认：原项目商品为 `REMOVED`，重新通过 `POST /projects/{projectCode}/products` 添加且该行省略 `pricing` 时，分销价、销售价、服务费、利润隐藏、税务五组全部恢复继承直接上游分销商。新当前版本的五个 `*Inherited` 均为 `true`，对应规则/元数据均为 `null`，不保留原项目的价格公式、服务费、阈值或税务覆盖。上游合并结果仍按实际依赖计算，不强制标记 READY。

- 仅 `REMOVED → AVAILABLE` 且未传 `pricing` 的恢复触发重置；仍为 AVAILABLE 的重复添加保持原覆盖。显式传入 `pricing` 时，继续在同一事务保存本次五组配置，不以默认值覆盖请求。旧 L3 入参保持原语义，省略时仍为 FOLLOW_L2，不额外改变旧调价接口。
- 沿用原 listing、定价身份和全部不可变历史版本。移除本身仍只改变目录状态；重新添加发布新的当前版本，不更新/删除历史版本，不改历史报价或订单。其他项目和分销商配置不受影响，不对现有有效 listing 做启动补偿或数据迁移。
- 命令服务在改变 listing 状态前识别恢复条件，并通过现有同步初始化事件传递恢复意图；正常新增、有效重复添加及显式行内定价不请求重置。唯一键冲突复用 listing 的分支遵循同一条件。
- 初始化沿用平台根锁优先的锁序。在任何平台依赖重算及其下游级联之前，锁定该项目定价身份并校验非空旧指针的归属/完整性，再将当前指针显式置空、状态置为 UNPRICED、清除不可用原因并推进身份版本。必须使用可写 NULL 的 Lambda 更新，不能依赖忽略 NULL 的 `updateById`。随后按当前上游生成全继承新版本。这样依赖变化不会先按旧项目公式重算并阻断恢复；损坏指针仍应报错，不能借恢复掩盖。
- 清空指针、恢复目录、新版本发布及可选行内定价均在原供应链 READ_COMMITTED 批次事务内完成，失败整批回滚；其他会话不能观察到已提交的临时空指针。

实施与验证顺序：先扩展 `ProjectAdminIntegrationTest` 的真实 MySQL/Liquibase 场景，在五组均为非继承且与上游不同的前提下验证移除重加后的五组回显、有效金额、来源名称及历史版本不变，并先确认旧实现断言失败；再修改事件/命令/初始化源头。对照有效重复添加不清配置、显式新定价优先、批次后续行失败回滚、上游建议价变化导致旧项目公式变负时仍可恢复，以及其他项目隔离。最后运行供应链单元/架构及受影响集成/契约门禁，结果记录 `docs/集成测试.md`。不在 pro143 重放写请求或直接改价，发布与共享数据写入需后续明确授权。

## 6. 管理端接口

以下为原标准商品通用定价接口，不用于电影模板的全国/城市规则或绑定；电影新增接口与物理合同待工程设计。新增标准商品默认定价路径，并保留分销商/项目路径：

- `GET /supply-chain/products/skus/{skuCode}/pricing`
- `POST /supply-chain/products/skus/pricing/preview`
- `PUT /supply-chain/products/skus/pricing`
- `POST /supply-chain/buyers/{buyerCode}/products/pricing/preview`
- `PUT /supply-chain/buyers/{buyerCode}/products/pricing`
- `POST /supply-chain/projects/{projectCode}/products/pricing/preview`
- `PUT /supply-chain/projects/{projectCode}/products/pricing`

商品请求携带所选 `platformSkuCodes` 和五组完整默认配置；分销商请求携带 `buyerProductCodes`，项目请求携带 `listingCodes`，两个下游层每组都包含
`inherit=true` 或完整覆盖配置。预览不落库，逐 SKU 返回三个依赖价格、计算结果、利润率和预期可售状态。
保存由服务端重新计算，不能信任预览结果。标品尚未发布默认定价时，分销商或项目保存返回 `PLATFORM_DEFAULT_PRICING_MISSING` 并整批回滚，不落成半成品覆盖。`POST /supply-chain/buyers/{buyerCode}/products` 的行内 `pricing` 与上述保存使用同一覆盖对象，并与分销商品关联处在同一事务。
`POST /supply-chain/projects/{projectCode}/products` 的行内 `pricing` 同样使用项目五组覆盖语义；它在 listing 发布与全继承版本初始化后调用项目定价保存，同一事务内完成并在失败时整批回滚。列表和项目详情如何标记该覆盖见 `docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#72-项目商品`。

SPU+SKU 复合创建/更新不是把 Controller 通过 HTTP 回调自身，而是由商品应用服务在主数据写入后发布同步领域
事件，通用定价监听器复用与 `PUT /products/skus/pricing` 相同的校验、计算和不可变版本发布逻辑。初始化仅命中
当前版本为空的 SKU；已有版本继续由基础价格依赖变化事件按原配置重算。同一 SKU 在一次复合保存中只能走初始化
或依赖重算之一，禁止生成双版本。自动初始化会实时校验 `NON_TAXABLE` 字典项；RPC、计算或版本发布失败必须使
SPU、SKU 与定价整体回滚。

商品默认定价单条查询按平台 SKU 永久业务编码读取，不要求 SKU 当前为启用状态，便于停用商品审计和编辑回显。
响应返回当前版本主键与版本号、定价状态与不可售原因、分销价/销售价/服务费/利润隐藏/税务五组完整配置、
计算时三个依赖价格快照、分销价与销售价结果、利润率、实际隐藏阈值、币种和发布信息。尚未定价的 SKU
正常返回 `pricingStatus=UNPRICED`，当前版本、五组配置、计算快照与发布信息均为空；SKU 不存在时返回
`PLATFORM_SKU_NOT_FOUND`。查询只读取当前指针指向的不可变版本，不调用税率字典、不触发重算，也不生成报价凭证。

分销商品列表 `GET /supply-chain/buyers/{buyerCode}/products` 的 `distPriceCents` 必须优先读取
`sc_buyer_sku_pricing.current_version_id` 指向版本的 `distribution_price_cents`，`pricingRule` 必须按该版本
`override_json` 的分销价继承标记与规则展示，`finalPriceCents` 的分销商层输入也必须使用同一价格；不得继续仅从
历史 `sc_platform_settlement_price` / `sc_buyer_product_l2_override` 推导，否则行内 `pricing` 保存成功后列表会展示
空价或错误规则。只有尚未生成通用定价版本的历史分销商品才回退旧 L1/L2 链，避免存量数据在迁移完成前失去展示。

项目目录旧 L3 接口与管理端读模型复用这条优先级：当前分销商通用版本存在时，项目继承价取该版本分销价，平台调价基数取其 `platform_pricing_version_id` 指向的平台默认分销价；只有分销商通用版本缺失时回退历史 L1/L2。版本存在而金额或引用缺失时失败关闭，禁止读取旧价遮盖无效版本。项目新发布冻结当前金额，既有项目版本及订单快照不回写。SKU 的 `suggested_sale_price` 是 C 端销售建议价，只用于展示或通用定价规则依赖，不能替代 B 端平台调价基数。

### 6.1 项目批量定价请求契约约束（2026-09-24 增补）

历史问题：`POST/PUT /supply-chain/projects/{projectCode}/products/pricing[/preview]` 的请求体
`ProjectProductBatchPricingReqVO` 五个继承标记字段（`distributionInherited`、`salesInherited`、
`serviceFeeInherited`、`hideInherited`、`taxInherited`）原本使用基本类型 `boolean`，JSON 反序列化
缺省为 `false`。前端如仅声明覆盖三组（如分销价/隐藏阈值/税务）而未显式传 `salesInherited=true`、
`serviceFeeInherited=true`，会被默认 `false` 进入覆盖分支，但对应 `xxxRule` 又为 `null`，最终在
`ProjectPricingConfigMerger.require` 抛 `NullPointerException: downstream override config is required
when inherit=false`，被全局异常处理器包装为 HTTP 500。错误既无业务语义又掩盖了真正原因，且违反
"接口边界参数不合法应以 400 拒绝"的统一原则。

契约约束（仅项目层，分销商层与商品默认层契约不变，沿用 §6 原有规则）：

1. 五个继承标记字段改用 `Boolean` 包装类型，必须显式传 `true` 或 `false`，缺字段在参数绑定阶段
   以 `jakarta.validation.constraints.NotNull` 拒绝，HTTP 400 + 错误码
   `VALIDATION_ERROR`/`{field}不能为空`，不再默认成 `false`。
2. `xxxInherited=false` 时对应覆盖配置必须存在且完整：
   - `distributionInherited=false` → `distributionRule` 非空；
   - `salesInherited=false` → `salesRule` 非空；
   - `serviceFeeInherited=false` → `serviceFeeRule` 非空；
   - `hideInherited=false` → `hideRule` 非空；
   - `taxInherited=false` → `taxMetadata.taxIncluded` 与 `taxMetadata.taxRateCode` 同时存在
     （沿用 §4 税务组残缺自动降级为继承的兼容规则，不再单独拒绝）。
   违反任一组合约束时 `@AssertTrue` 在参数绑定阶段返回 HTTP 400 + message 形如
   `salesInherited=false 时必须提交 salesRule`，禁止进入业务层。
3. Swagger 注解 `@Schema(requiredMode = Schema.RequiredMode.REQUIRED)` 标注五个继承字段，
   `description` 显式说明覆盖/继承语义和组合约束，让前端按 OpenAPI 文档自查。
4. 边界归一化逻辑（`GenericPricingRequestMapper.normalizeTaxGroup`、
   `ProjectPricingConfigMerger`）保持不变；本次仅在 DTO 层加固，避免缺字段或组合不合法
   继续以 NPE/500 形式泄露。

### 6.2 商品默认人工定价准入与业务拒绝（2026-10-11 修复）

`POST /products/skus/pricing/preview` 与 `PUT /products/skus/pricing` 保持既有规则：每个 SKU
及所属 SPU 均须为 `CatalogEntityStatus.ACTIVE`（10）。草稿、停用、归档及状态未知均不得人工定价。
该限制不适用于只读审计查询，也不适用于复合创建/更新中的首版系统默认定价初始化；不改变交易可售资格。

找不到 SKU 返回已有 `PLATFORM_SKU_NOT_FOUND`，找不到所属 SPU 返回已有 `PLATFORM_SPU_NOT_FOUND`；
任一存在但未启用时返回 `PLATFORM_SKU_PRICING_NOT_ALLOWED`（`1_050_001_177`），文案携带 SKU
编码并提示先上架后定价。错误由 `ServiceException` 传播到现有 HTTP 终结边界，输出单行 WARN 和业务错误
响应，不在服务层额外打印堆栈，不将已知状态拒绝兜底成 `code=500`。共享 `GlobalExceptionHandler` 的普通
业务拒绝摘要原含换行和第一层调用位置，本轮按日志规范 §2.1/§2.3 收敛为单行参数化错误码与业务文案，不附异常
对象。该格式调整适用于复用此 Servlet 处理器的进程；错误码、响应、级别、忽略文案与敏感路径专用渲染均保持不变，
不修改网关日志、追踪、执行器或 ELK 配置，并验证共享处理器及供应链实际 HTTP 边界。该错误为 `DO_NOT_RETRY`，须用户
核对状态、按正式上架流程处理后主动重新操作；缺供货依赖仍允许保存规则并进入 `DEPENDENCY_MISSING`。

前端列表必须分别保留 SPU 状态与 SKU 状态，不能让 SKU 状态覆盖 SPU 状态后仅检查一层。
单条入口在两层启用时开放；批量入口要求整个所选范围都符合条件，混合批次整体禁用并提示，不静默过滤
未启用 SKU。打开弹窗的方法重复执行状态守卫，服务端始终作权威复核，覆盖页面读到启用后被并发停用的情况。
预览不写库，保存先检查并计算全批、再发布版本；准入失败时不生成任何新版本或下游继承版本。

回归覆盖真实前端表单→提交→HTTP 序列化、不含税切换、单个/批量请求、含税必选字典、两层状态和混合批次；
后端覆盖请求 Bean Validation、真实 HTTP 业务错误及真实 MySQL/Liquibase 下的批量失败零写入、有效保存和
下游继承。供应链普通、契约、集成与架构门禁按主设计第 17 章执行，联调证据维护 `docs/集成测试.md`。

### 6.3 分销商品原始配置回显与无损编辑（2026-10-14 修复）

分销商品改价保存到通用定价版本，编辑回显必须读取同一版本的原始覆盖配置。旧
`sc_buyer_product.display_threshold_percent` 为整数兼容列，不参与新规则计算，不作为新弹窗的输入来源。
本节为已批准修复设计；代码与门禁结果以 `docs/集成测试.md` 的实际记录为准。

1. `GET /supply-chain/buyers/{buyerCode}/products` 每行追加 `currentPricingVersionId`、`pricingStatus`、
   `buyerPricingConfig`。当前版本 ID 取 `sc_buyer_sku_pricing.current_version_id`，`pricingStatus` 取同次读取
   的身份表状态；旧版本 READY 与身份 RECALCULATING 可以并存，不能用版本快照状态冒充当前处理状态。
   版本主键沿用生产 Jackson 的 Long 契约：现有 NumberSerializer 判定范围内为数值，边界或超出时为十进制字符串；前端须接受
   这两种精确表示，不把大编号转成浮点数。不得使用目录快照来源
   `sourceBuyerPricingVersionId` 代替。配置由该指针所指版本的 `override_json` 投影，为五组继承标记和
   完整原始规则，结构与项目 `projectPricingConfig` 对齐；应用 DTO 不直接暴露 DAL 对象。
2. `buyerPricingConfig` 包含 `distributionInherited/distributionRule`、`salesInherited/salesRule`、
   `serviceFeeInherited/serviceFeeRule`、`hideInherited/hideRule`、`taxInherited/taxMetadata`。
   隐藏规则内原始字段为 `distributionThresholdPercent` 与 `salesThresholdPercent`，保留 null、0 和两位小数。
   当前生效最大阈值及合并后的有效配置不得代替原始规则。继承为 true 时已存规则可回显，但不参与计算。
3. 无身份或无当前指针时返回 `currentPricingVersionId=null`、`pricingStatus=UNPRICED`、
   `buyerPricingConfig=null`，前端明确进入“尚未定价、配置商品默认继承”的初始化流程；历史旧列不带入。
   当前版本存在但引用缺失、版本归属不匹配、原始 JSON 空白/无效或原始配置不完整时拒绝读取，
   不能降级成无版本或全继承。MARGIN_HIDDEN/DEPENDENCY_MISSING 等非 READY 版本仍可编辑其合法原始配置。
4. 改价弹窗保留原始五组配置，以结构字段回填公式，停止解析 `pricingRule` 展示文案。只编辑分销价、
   分销区隐藏阈值及税务；销售价、服务费和隐藏组销售区阈值保持原始配置，不固定改成继承或清空。
   分销价、隐藏组、税务显式提供“继承商品默认”开关；未切换继承方式时，空输入不能自动改成继承。
   隐藏组覆盖允许双 null，与 §3 一致；0 始终是明确覆盖。覆盖分销价与税务仍执行原有完整性校验。
5. 保存仍调用原 PUT，并提交五组完整配置：未编辑组从原始快照携带；仅用户编辑的组被替换。
   不含税覆盖必须携带 `taxIncluded=false + NON_TAXABLE`。继承组可省略规则，继承标记始终明确。
   UI/请求映射不把有效税务值冻结为新的覆盖，也不把有效最大阈值冒充原始分销区数值。
6. 新前端收到缺少新增字段的旧服务响应、缺损配置或列表查询失败时阻止保存并提示重新读取。
   确认读取的 UNPRICED 与服务字段缺失必须区分。保存提交与目录刷新继续按现有结构化结果分别展示，
   请求结果不确定不自动重复保存。共享新增选品表单沿用现有创建语义，不因编辑模式新增开关而改变。
7. 该修复不改变 PUT 的并发写入契约；当前版本 ID 用于解释快照来源，尚不具备陈旧编辑拒绝能力。
   无修改保存允许发布新版本，但五组业务配置须等价。无需 DDL 变更、旧列双写或历史版本迁移。
   疑似误覆盖历史数据先查证业务意图，再通过正式保存生成新版本。
8. 自动化包含结构化查询单测、真实 HTTP JSON/权限/归属契约、真实 MySQL/Liquibase/Mapper/事务往返，
   以及真实 Vue 组件/表单/API 的编辑回归。覆盖 2/0/2.25/100、双阈值、销售区单独覆盖、双 null、
   非零上游继承、未编辑销售价/服务费、全部公式运算与基数、不含税覆盖、缺损配置和只读无写入；
   执行供应链普通/架构门禁与适用 `supply-chain-integration`，真实用户端联调另留待发布验收记录。

## 7. 项目报价凭证与标准履约

新增项目级标准商品报价 RPC，输入绑定 `sourceSystem + externalTenantId + projectCode + platformSkuCode +
quantity + buyerUserId + buyerOrderNo`，输出分销结算单价、销售单价、商品小计、服务费、用户实付总额、税务
展示、服务费文案、综合价格版本及随机报价凭证。一期 `buyerUserId` 与标准履约目标使用同一套大陆手机号规范化。
报价成功即写入不可变凭证，有效期 15 分钟。结算页、支付页读取报价响应；订单详情读取订单上冻结的
`service_fee_cents` 与 `user_payable_amount_cents`。

重算或不可售期间不签发新凭证。已签发且未消费的凭证在有效期内可由绑定的同一订单幂等复用；不能换用户、
项目、SKU、数量或订单号复用。未消费且已过期的订单号允许按当前价格版本重新签发。已消费凭证无论是否过期，
都禁止为同一 `buyerOrderNo` 重新签发，避免拿到基于新价格版本的误导性凭证。标准履约受理新增必填报价凭证，
先锁定并校验凭证，再冻结综合价格版本和上述金额快照到订单；O2O/INSTORE 不读取该凭证。

电影服务目录即使关联真实 SKU，也不消费本节标准商品凭证；电影专属报价按 §1.1 和电影新基线冻结服务身份与模板版本，并使用动态场次、座位的短时有效报价。

本期不新增标准商品退款入口，但订单保存 `service_fee_cents` 与 `refundable_service_fee_cents`（单位 CNY 分），
后续标准售后首次进入退款时按“服务费全退且最多退一次”消费该快照。

## 8. 自动化测试与联调门禁

- `*Test` 覆盖四运算精度、除零、负结果、零价、利润阈值严格小于、继承合并和凭证绑定/过期。
- `*IntegrationTest` 覆盖 Liquibase、批量事务回滚、最低有效供货价、不可变版本切换和并发凭证消费。
- `*ContractTest` 覆盖管理端请求、动态税率 RPC 失败关闭、报价与履约契约。
- 人工联调步骤同步写入 `docs/集成测试.md`。
