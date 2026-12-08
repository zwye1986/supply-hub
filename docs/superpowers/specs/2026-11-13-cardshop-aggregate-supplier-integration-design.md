# 卡管聚合供应商接入详细设计

供应链中台将卡管视为一个普通远程供应商；中台在卡管开立普通机构账户，充值后按机构授权商品价格扣款。中台选择供应商，卡管选择内部履约渠道，卡管的 stock 库存继续由卡管持有和出库。

**状态：卡管独立worktree已完成T0～T6，中台独立worktree已完成T7协议适配；两边仍默认关闭，未启用真实新单。** 卡管684项定向回归和JDK8打包通过；中台JDK21 reactor verify通过494项单元/架构与38项隔离集成/契约，共532项零失败、错误和跳过。T7包括冻结材料、封闭元数据、单次HTTP、共享Token及完整订单事实解析；T8～T11资产落库往返、持久查询、采购商预占释放和双服务联调尚未完成，不宣称全仓测试或真实联调通过。退款到账指原卡管机构余额和全额退款流水同事务提交。全部变更仍为本地未提交，未推送、部署、充值或写入共享环境。

实施任务见 [卡管聚合供应商接入实施计划](../plans/2026-11-13-cardshop-aggregate-supplier-integration.md)。

编写日期：2026-11-13。源码核查基线：供应链 `c71098689227ad5fea3adde8a9fa6b976db63ef9`，卡管 `fe760697a4661539be34f00de086450e4714c7ce`。结论来自本地代码和设计文档，未访问真实机构、库存、余额或渠道。

## 1. 接入的是卡管机构商品，不是中台自建卡池

### 1.1 已确认的业务边界

| 项目 | 约定 |
| --- | --- |
| 中台供应商身份 | 卡管系统；中台不为卡管内部每个渠道再建供应商 |
| 卡管购买方身份 | 中台专属的普通机构账户，沿用机构授权、余额、充值及交易流水 |
| 商品开放 | 卡管向该机构授权父商品及其可履约子商品；允许 stock 和其他渠道 |
| 中台路由 | 按中台商品、供给和路由规则选择卡管或其他中台供应商 |
| 卡管路由 | 卡管自行选择已授权、符合商品交付契约的内部渠道，承担其结果收敛责任 |
| 交易价格 | 中台按卡管机构授权价采购，不按卡管内部实际渠道成本结算 |
| 库存和卡密 | 卡管拥有原始库存；中台只接收本次订单已经交付的资产 |
| 系统边界 | 各自独立数据库和事务，仅通过机构 HTTP API 交互，不跨库查表 |

用户提出的“新建中台专用父产品”可以采用，但**不是接入前提，也不应只建一个父产品混装不同面额和权益**。一个外部商品应对应一种明确的权益、面额、有效期规则和交付形态。

### 1.2 首期建议范围

- 普通预付机构、人民币、单单一张；沿用中台当前单张受理限制。
- 人工维护卡管商品与中台 SKU/供给映射，人工发布供应价。商品只读接口辅助核对，不自动同步和发布供给。
- 支持卡号卡密、纯券码、券链接三种标准资产；只开放完成字段和有效期认证的商品。不丢弃额外核销必需字段来凑成标准资产。
- 订单异步受理、主动查单；首期不做回调、批量、自动充值、库存同步、成功订单退款、卡券回库。
- stock 先验证，其他卡管渠道逐个验证后开放。此上线顺序不改变“卡管可以多渠道履约”的最终边界。
- 不扩展中台普通卡券的自动换供应商能力。卡管失败后按中台现有流程处理，不承诺自动再下另一家。

### 1.3 方案比较

| 方案 | 优点 | 主要限制 | 结论 |
| --- | --- | --- | --- |
| 直接接旧 `/cardapi` 下单、查单 | 接口改动少 | 无预期价格契约；旧失败码不保证永久停发；旧创建的资金、订单、派发不原子 | 不作为正式交易方案 |
| 在卡管新增窄版本接口，复用机构账务及渠道实现 | 保留用户确认的业务模式，明确价格、幂等和终态；不影响旧接口协议 | 需补卡管订单边界和中台查单恢复 | **推荐** |
| 中台同步卡池或直接接各个卡管渠道 | 中台直接控制库存/路由 | 重复建设库存、资金和渠道接入；所有权、回库和对账复杂 | 本次不采用 |

## 2. 现有代码能复用，但不能把协议适配当成完整接入

下表路径相对各自仓库。后文卡管 Java 根目录简称 `C = cardShop-admin/src/main/java/com/ruoyi/web/mc/`；供应链 Java 根目录简称 `S = aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/`。

| 已核实事实 | 源码位置 | 对设计的影响 |
| --- | --- | --- |
| `/cardapi` 卡券下单、查单进入 V2 实现；`/v1/cardapi` 是不同的 SM3/SM4 协议 | `C/api/TKOrderApiV2.java`、`C/api/TradeOrderApiV3.java` | 不能混用两种签名和请求结构；新接口明确版本 |
| V2 按启用的机构授权子商品计算最高授权价，并优先尝试 stock | `C/service/impl/McOrderV2ServiceImpl.java#placeAnOrderCore`；`mapper.system/McDepartProductMapper.xml#listByProductId` | 机构价不是最终渠道成本；目录、下单必须共用同一价格口径 |
| 旧目录按父商品聚合，过滤和分组口径不完全等同下单候选 | `mapper.system/McDepartProductMapper.xml#queryDepartProduct_Dto` | 新目录不直接复用旧聚合 SQL 输出可售结论 |
| stock 预减可用库存发生在建单前；Redis 外单锁不是永久唯一身份；MQ失败可能仍返回受理 | `C/service/impl/McOrderV2ServiceImpl.java#createCardOrder`、`#placeAnOrderCore` | 新创建不能简单包一层旧方法，需要短事务与可恢复派发 |
| 旧扣款不检查余额更新影响行数，流水异常处理不能保证扣款和流水共同提交 | 同文件 `#deductionMoney` | 新订单必须使用可靠的机构扣款事务，不能直接调用该方法 |
| 旧查单以机构+外单挑选记录，部分状态统一返回511，查询路径可能触发重试 | 同文件 `#getCardCore`；`OutOrderQueryHelper.pickBestOrder` | 511不是“零交付且永久关闭”的证据；新查单只读、绑定唯一订单 |
| stock 取卡、删库存、写出库和订单成功未形成完整事务边界 | `C/api/service/impl/StockCardSupplierTradeServiceImpl.java#createOrder` | stock 也需进入原子出库边界，不能因本地库存就免验 |
| 已有退款存在带锁及流水检查的事务实现 | `C/miniso/bridge/MinisoLegacyOrderTransactions.java#refundFailedOrder` | 不能说所有旧退款都无幂等；仍需新增订单归属和最终停发门禁 |
| 已有受管履约纳管及初选约束包含 QNM，不能直接视为全渠道卡券引擎 | `C/fulfillment/FulfillmentCoordinator.java`、`FulfillmentCandidateSelector.java` | 不借本次接入扩写全系统履约引擎；新协议订单单独收口 |
| 中台供给发布目前仅接受远程按需模式，首次标准卡券受理限制一张 | `S/tradecore/supply/application/SupplierOfferPublicationService.java`；`S/border/fulfillment/application/FulfillmentAcceptanceLifecycle.java` | 使用 `REMOTE_ON_DEMAND`，不扩 `LOCAL_ASSET_POOL` |
| Ticket 集模式材料固定为 appSecret/privateKey，尚无卡管AES材料和预期价格参数 | `S/border/fulfillment/domain/OperationTicket.java`；`FulfillmentOperationTicketFactory.java` | 必须显式补材料和冻结金额，不能把AES密钥塞进privateKey |
| 普通执行器跳过 EXECUTING/RESULT_UNKNOWN；现有完整恢复主要服务于频控/华昇 | `FulfillmentOperationExecuteHandler.java`、`FulfillmentTimerTaskTypes.java` | 新增卡管持久查单接线，不能只注册 QUERY_ORDER 能力 |
| 普通 REJECTED 会结束当前请求并释放采购商预占 | `SupplierOrderLifecycle.java#handleRejected` | 只有满足本文关闭条件的卡管结果才能映射 REJECTED |
| protectedPayload 当前按华昇格式处理，普通资产会trim字符串 | `SupplierOrderLifecycle.java#persistAssets`；`OperationAssetFact.java`；`ProjectStandardAssetPayloadDecoder.java` | 卡管资产不能伪装成华昇，也不能无说明改变券码原值 |

## 3. 商品身份与价格必须先固定

### 3.1 商品映射

| 中台字段/实体 | 卡管对应 | 约束 |
| --- | --- | --- |
| Supplier | 卡管 | 一个供应商身份，机构账户放在连接器配置 |
| Connector merchantAccount | 机构 appId | orgCode由卡管鉴权解析，不接受客户端指定任意机构 |
| SupplierOffer externalSkuCode | 卡管对机构开放的父商品编号 | 不填内部子商品编号或渠道代码 |
| OfferVersion供应价 | 卡管当前机构授权单价 | 人工核对并发布新版本；不覆盖已冻结订单 |
| 中台SKU履约类型 | 卡管开放商品的资产契约 | 权益、面额、有效期及必需凭证一致，不能仅比较名称 |

**默认复用真实父商品和专属机构授权。** 如需要中台独立名称、规则或生命周期，可以新建专用父商品，但其子商品关系必须被卡管正常管理接口、授权查询和下单查询共同支持。不能只改 `mc_depart_product.parent_id`，却保留与商品主数据冲突的归属；不能通过复制库存制造新的可售数量。共享子商品的别名机制不是本期交付内容。

### 3.2 价格口径

为保持普通机构语义，首期沿用候选中的**最高机构授权单价**，不是最便宜渠道价。候选须属于该机构和父商品、授权及商品启用、为卡券且交付契约已认证；价格不随临时库存变化。未认证渠道不进入新协议候选集合。

目录和下单使用同一个候选/价格查询，校验通过后冻结候选身份、授权价格及交付契约；卡管内部换渠道不再次向机构扣款，也不改变对中台的销售价。履约时仍须检查候选是否已被停用，不能因冻结授权而绕过后续撤权。

金额统一为 CNY 整数分；协议使用十进制字符串，Java使用long精确运算，不使用浮点数。示例：单价 `"9800"`、数量1、总价 `"9800"` 表示98元，不代表实际商品售价。

**独立结算（2026-12-07 确认）：** 中台按自己的冻结采购商金额预占、实扣或释放；中台冻结供应报价保留为报价快照，不覆盖卡管实际成本。卡管按受理时冻结的有效授权价扣款，失败按原实扣额退款。卡管价格高于或低于中台冻结供应报价均不阻断受理或履约；仍按卡管实际价格校验授权、价格下限、额度和余额。

`expected_unit_price_fen` 和 `expected_total_price_fen` 原样保留在 V1 请求、签名、持久快照及幂等指纹中，仅作为中台参考，不与卡管本次成交价比较。历史 `PRICE_CHANGED` 拒绝仍按原单返回，不重开；同一外单号不得改写原请求参数。卡管成功事实的有效单价、总价与实扣金额必须一致。中台 B 单同时保留原冻结报价及已核实的卡管实际成本，`MATCHED` 表示卡管实扣账证已核实，不表示与中台旧报价相等。已支付快照不得改变实扣额或支付流水；仅当原单永久停发、零交付且按实际扣款全额到账时才释放采购商预占。

卡管同一机构外单的重复请求先匹配已保存的业务指纹，再读取原结果；不得因为当前价格或授权发生变化而重新拒绝已受理订单。

## 4. 卡管新增三个版本化业务接口

协议DTO和解析器已在T1实现，T3已完成下列业务HTTP接线与原子受理；T5成功资产查询及T6原机构退款查询已实现。新单仍默认关闭，完成卡管隔离验证不等于完成中台接线、双服务联调或真实灰度授权。

### 4.1 接口清单

| 接口 | 方式 | 用途 | 实施处理 |
| --- | --- | --- | --- |
| `/cardapi/auth/getToken` | POST | 普通机构认证 | 复用；补必要的凭据日志保护和明确过期信息 |
| `/cardapi/auth/getBalance` | POST | 人工核对机构可用余额 | 复用原协议；非下单前置条件，不据缓存余额替代扣款检查 |
| `/cardapi/supply/v1/product/list` | POST | 本机构开放商品、单价和交付契约 | 新增，分页只读，无内部渠道和精确聚合库存承诺 |
| `/cardapi/supply/v1/order/create` | POST | 永久幂等创建并受理 | 单张，卡管按机构授权价独立结算 |
| `/cardapi/supply/v1/order/query` | POST | 唯一订单的履约、交付及资金事实 | 新增，只读；不触发下单、重试或退款 |

不新增退款或成功卡回库API。卡管对其已确认最终失败的订单内部退回机构余额，中台通过query读取结果。旧创建/查询协议保持不变；新协议订单禁止被旧写入口当作普通旧单再次执行。

### 4.2 鉴权、请求签名与响应封装

1. HTTPS必需；使用 `Authorization: Bearer <token>`，经 `ApiBaseController`/`TokenUtils`验证，机构身份来自服务端。受理时重读机构启用状态及授权，不把缓存中的余额、价格当真值。
2. 新协议沿用普通机构现有AES签名算法：`AESUtils.Encrypt(TreeMap, aesKey)`，UTF-8、AES/ECB/PKCS5Padding、Base64。签名Map包含本接口全部下列业务字段及 `aesKey`，不含 `sign`；字符串与整数的表示必须按协议一致。该算法只用于与卡管现有协议兼容，不宣称为新密码标准。
3. 通用签名字段为 `protocol_version="1"`、`operation`、`timestamp`、`nonce_str`。operation分别为 `PRODUCT_LIST`、`ORDER_CREATE`、`ORDER_QUERY`，防止同一签名跨接口使用；timestamp为Unix秒整数字符串，允许偏差300秒，定义为模块常量。nonce_str为32位小写十六进制字符串；商品、外单编号限定ASCII字母/数字/下划线/横线，拒绝签名分隔符歧义。
4. 创建签名额外包含：`out_order_sn`、`product_id`、`quantity`、`currency`、`expected_unit_price_fen`、`expected_total_price_fen`。查询额外包含 `out_order_sn`；商品列表额外包含 `page_no`、`page_size`。数量及分页为整数，其余上述业务标量为字符串。未知请求字段直接拒绝，不允许未签名字段影响行为。
5. **新入口始终比较完整期望签名，不受旧全局“跳过验签”开关影响，也不调用仅验证可解密非空的工具分支。** 同一外单重试可使用新timestamp/nonce，但不得改变业务指纹；nonce不是业务幂等键。
6. 业务响应沿用AjaxResult外壳：`code=200`表示协议处理成功，`msg`为安全摘要，`data`为使用 `AESUtils.Encrypt2` 加密后的业务JSON字符串。订单接口解密后为 `{protocol_version, out_order_sn, result_code, order}`：result_code为OK时order为第4.4节快照；NOT_FOUND或IDEMPOTENCY_CONFLICT时order为null，均不构成失败终态。商品接口解密后为第4.3节分页对象。身份无效、格式/签名错误、系统错误分别使用401、400、500且data为空；客户端还须处理框架实际返回的非2xx和旧501，不依赖HTTP成功认定业务成功。只有解密、绑定和字段验证通过的order才能推进订单。响应真实性依赖HTTPS，不能把AES解密成功当作权威订单证据。
7. 沿用 `trace-id` 做跨系统关联，不作为授权或幂等凭证。全链路不记录token、appSecret、AES密钥、签名或明文卡密；新路径和复用token路径须从现有全参数日志中做明确排除/脱敏。

卡管同appId只有一个当前token，多节点频繁登录会互相使token失效。中台复用现有Redis维护按卡管环境+appId共享的token缓存，刷新使用单一刷新资格；TTL不超过JWT到期和卡管缓存到期的较短值。token接口新增兼容字段 `expires_in_seconds` 返回这个有效上限；认证失败可以刷新token，但已可能发送的创建请求转查原单，不自动重发创建。

#### T1实施补充：字段表示与解析边界

- 新协议父商品编号最长32字符，取现有授权和订单 `parent_id` 的列宽；外单号最长64字符，低于旧订单255字符列宽，并足以承载中台冻结billno。两者仅允许ASCII字母、数字、下划线、横线。机构编号由鉴权提供，不由请求传入，不改变旧机构编号语义。
- 金额和timestamp为规范十进制字符串：`0`或非零数字开头，不接受正负号、前导零、小数、指数、空白；数值不超过Java long最大值。协议层允许零金额表示，实际可售价格与价格下限继续由受理层校验；数量固定JSON整数1，分页为JSON整数且page_no在1至Integer.MAX_VALUE、page_size在1至100。不把字符串数量或1.0转换成整数后接受。
- timestamp以服务端接收时刻校验，±300秒边界包含在内；时间戳溢出或超出窗口拒绝。nonce固定32位小写十六进制。机构AES材料须为16字节ASCII，兼容现有AES128封装；sign最长4096字符，完整签名比较不经过旧验签开关。
- 新入口在原始JSON边界拒绝重复字段、尾随第二个JSON值、非对象、未知字段和类型强转；校验通过后向内部传递独立DTO，不在内部再次解析原始请求。格式/验签异常只给安全原因，不把请求正文、签名或密钥拼入异常文本。
- 固定结果样例的字段与第4.4节一致，金额与版本为字符串，订单与资金状态为封闭枚举。样例中的`expected_outcome`仅为测试预期，不属于线上响应；它不能替代中台T7/T9的实际事实校验。

### 4.3 商品列表

请求：通用字段、`page_no`（从1起）、`page_size`（1至100）、sign。按对外父商品编号确定性排序，返回 `page_no`、`page_size`、`total`、`items`。配置变化期间分页不是快照，卡管实际扣款以受理时的有效授权价为准。

#### T3实施补充：认证配置和受理边界

- 复用父、子商品既有`mc_product.config_json`的`supply_coupon_v1`对象，要求`certified=true`、`delivery_schema_version="1"`、`asset_type`为三种协议枚举之一、非空`validity_rule`以及布尔`validity_unknown_allowed`；认证对象仅允许这五个字段，拒绝重复字段、尾随JSON及类型强转。父子认证对象必须一致，且资产类型与旧`coupon_type`对应。配置缺失或不合法不进入可售集合，不自动认证历史商品或写入种子数据。有效期规则由商品运营认证，不能从库存数量猜测；实际单卡字段与有效期仍在T4出库前检查。
- 首期认证实现仅允许stock，父子均为启用卡券、无需充值账号、非转账，父子权益/面额/交付形态相同；授权启用且未到`end_time`，价格为正且不低于该候选基础售价。候选按机构排序降序、授权主键升序确定顺序，不按库存排除；目录与受理使用同一查询和认证方法，按父编号分页且不返回候选和内部价格。
- 普通预付机构状态、appId/机构绑定及AES材料在主库读取；受理事务再次锁同一账户复核身份，不支持授信机构透过新入口免扣余额。目录和查询不依赖新单开关；`card.supply-coupon-v1.create-enabled`默认false，关闭时仅新身份受理返回503，不覆盖已存在订单事实。T4～T6未通过前不得启用共享环境新单。
- 日限额保持既有“公有限额优先、达到额度即拒绝”的规则，重复同类配置按主键选取；金额使用long/BigDecimal，不复用吞异常及int求和的旧方法。统计本机构本父商品当天旧已支付/成功单，并计入新协议尚在交付或待退款的已扣款金额；退款到账后不继续占额度。机构账户锁串行化本入口同机构新单，旧入口本身的并发额度问题不在本次扩改。新增安全拒绝码`QUOTA_EXCEEDED`。
- 身份占位、业务拒绝或owner主单、条件扣款、CARD_PAY流水和DISPATCH一起提交；支付流水记录实际前后余额。owner先保存非旧派发待处理状态`NEW`，由新协议root任务持有执行权，不发旧订单MQ；T5持久扫描负责恢复，无MQ投递也不丢受理事实。T6仍须完成全部旧写入口归属保护，不能把该初始状态当作完整隔离。

items必需字段：`product_id`、`product_name`、`currency`、`unit_price_fen`、`asset_type`、`delivery_schema_version`、`validity_rule`。仅列该机构已启用、契约认证完整的可下单商品；空结果正常，不泄露其他机构授权和卡管内部采购价。

不返回累加后的“实时可用总库存”：stock库存和外部渠道库存的时效与口径不同，汇总无法保证可交付。页面可列“按需采购”，实际库存不足通过订单结果表达。

### 4.4 创建与查询共用订单快照

| 字段 | 语义 |
| --- | --- |
| `protocol_version` | 固定 `"1"` |
| `out_order_sn` | 中台冻结的卡管外单号，来源为该BOrder的billno，不使用采购商可能重复的订单号 |
| `order_sn` | 卡管聚合订单唯一编号；即使最终拒绝也能稳定查询 |
| `product_id` / `quantity` / `currency` | 与首次请求完全一致，首期quantity=1 |
| `unit_price_fen` / `total_price_fen` | 卡管冻结成交价；未扣款拒绝的订单为null，不能伪装已成交 |
| `state` | `REJECTED`、`ACCEPTED`、`PROCESSING`、`SUCCEEDED`、`FAILED_FINAL`、`MANUAL` |
| `delivery_closed` | 是否已永久禁止任何进一步交付；REJECTED/FAILED_FINAL必须true |
| `delivered_quantity` | 已确认交付数；成功必须为1，拒绝/最终失败必须为0 |
| `charge_state` | `NOT_CHARGED`、`CHARGED`、`REFUND_PENDING`、`REFUNDED`、`RECONCILE_REQUIRED` |
| `charged_amount_fen` / `refunded_amount_fen` | 已入账的累计扣款/退款；不是计划金额 |
| `payment_record_id` / `refund_record_id` | 机构流水凭证；未发生对应事实时为null |
| `error_code` | 稳定业务原因，例如 INSUFFICIENT_BALANCE、NO_ELIGIBLE_PRODUCT；PRICE_CHANGED 仅保留历史结果 |
| `version` / `updated_at` | 聚合状态版本及带时区时间；版本从0开始单调递增，0是已提交首次受理快照而非缺失 |
| `assets` | 成功时完整的一张资产，其他状态为空；字段见第8章 |

创建首次成功返回ACCEPTED，不把“已扣款”“已投递MQ”说成履约成功。同外单、同指纹返回该订单**当前**快照，不新增mc_order、扣款或出库；同外单不同指纹返回 `IDEMPOTENCY_CONFLICT`，其含义是请求冲突，不是旧订单失败。

查询只接受本机构 `out_order_sn`，在主库从永久身份定位唯一聚合订单，不使用 `pickBestOrder`。不存在返回查询结果 `NOT_FOUND`，不能据此推断从未收单：中台超时后可能与卡管提交并发。重复查询不改变状态，也不重发卡密采购。

### 4.5 中台结果映射

| 卡管可信事实 | 中台OperationOutcome | 后续 |
| --- | --- | --- |
| ACCEPTED / PROCESSING | ACCEPTED | 保留同BOrder，持久查单 |
| SUCCEEDED，1张完整可解码资产，订单身份/币种正确、卡管成交价与实扣匹配，CHARGED | SUCCEEDED | 原子入资产、记录卡管实际供应成本，按采购商原预占结算并推进订单 |
| REJECTED，delivery_closed=true，交付0，NOT_CHARGED且扣退款均0 | REJECTED | 结束本次请求并释放中台预占 |
| FAILED_FINAL，delivery_closed=true，交付0，REFUNDED且全额退回已扣款 | REJECTED | 结束本次请求并释放中台预占 |
| FAILED_FINAL但仍REFUND_PENDING | RESULT_UNKNOWN | 协议事实保留“交付已关闭、退款待完成”，继续查资金，不重新下单 |
| FAILED_FINAL，delivery_closed=true，交付0，RECONCILE_REQUIRED且退款0/无退款流水 | MANUAL_REQUIRED | 账证冲突未退款：保存完整协议事实并持续可见（supplierChargeState=RECONCILE_REQUIRED），保留预占，开Case人工对账，不伪造退款凭证 |
| NOT_FOUND、网络超时、5xx、响应损坏/解密失败 | RESULT_UNKNOWN | 查同一外单；不换号、不创建新单 |
| MANUAL、卡管自身账证不符、资产残缺、状态互相矛盾、IDEMPOTENCY_CONFLICT | MANUAL_REQUIRED | 保存观察、阻止新增交付，进入原单核实；中台与卡管价差本身不转人工 |
| 认证/验签错误、旧511/512等无新协议事实的返回 | 不作为REJECTED | 确定未发出创建时可停止待运维；已有发送可能时查原单/人工核实 |

人工核实收到与请求外单绑定、协议版本正确且 `order=null` 的 `NOT_FOUND` 时，动作历史通过 `externalSupplierStatus` 保留该观察，动作仍为 `UNKNOWN`。通信未知不设置该观察，两个场景均保留预占并允许再次核实。

**已确认的资金关闭规则：最终失败且卡管已全额退款到账后，中台才自动释放采购商预占。** “到账”指原扣款已退回中台在卡管的同一机构余额，并有已提交的退款流水，不是提现至银行，也不是退款任务已受理。中台以绑定原单的可信查询事实验证全额退回，不能仅凭机构总余额变化认定退款；REFUND_PENDING继续查询，超时转人工仍保留预占。未扣款的REJECTED按上表直接释放，不等待不存在的退款。

## 5. 卡管必须有持久的唯一身份和履约关闭边界

### 5.1 最小持久模型

复用 `mc_ext_depart`、`mc_depart_product`、`mc_order`、`mc_depart_record`、库存/出库记录及渠道调用流水。新增以下两张**新协议专用**表，不借用transfer/充值表，不给全量旧订单强行加唯一索引。

| 新表（拟议） | 主要字段和约束 | 原因 |
| --- | --- | --- |
| `mc_supply_order` | id、org_code、out_order_sn、order_sn、request_digest、product_id、quantity、currency、冻结价格/候选契约、state、delivery_closed、charge_state、扣退款金额和流水ID、owner_order_id、active_attempt_no、next_action、next_execute_at、lease_until、execution_generation、version、创建/更新时间；唯一(org_code,out_order_sn)、唯一order_sn | 外单永久身份、资金结果、最终停发事实、任务恢复位置放在同一归属下 |
| `mc_supply_order_attempt` | id、supply_order_id、attempt_no、子商品/渠道快照、channel_request_no、supplier_flow_id、send_state、result_state、external_order_no、安全结果摘要、创建/更新时间；唯一(supply_order_id,attempt_no)、唯一渠道请求身份 | 卡管内部换渠必须知道每次是否可能已发送、是否已经确认失败，旧流水的字符串status不够表达这些约束 |

编号字段采用大小写敏感的唯一性语义，并与API允许的长度一致；不依赖数据库默认不区分大小写排序规则。正文敏感资产不进入request_digest、任务payload或普通日志，原始卡密由卡管既有订单/出库记录按机构归属读取。现有stock代码把卡密JSON写入mc_order.data，不能据此宣称卡管已实现存储加密；本次不迁移全量卡密存储，也不增加无必要的明文副本。

request_digest对业务字段的规范化JSON做SHA-256：机构身份、协议版本、父商品、数量、币种、预期单价和总价；不包括timestamp、nonce、traceId。永久身份不能跟Redis锁或业务订单归档一起删除，保留期内归档也须保留去重键。

任务状态直接属于聚合订单，不额外引入一套通用工作流服务。next_action限定为DISPATCH、QUERY、REFUND、NONE，定时恢复按next_execute_at/id确定性扫描；MQ只作唤醒信号，不作唯一事实来源。租约/代次防止重复消费及工作线程超时后旧结果越权写入；不能用租约过期证明外部未收单。

#### T2实施补充：字段和迁移边界

- 永久身份采用机构号`varchar(255) utf8mb3_bin`、外单号`varchar(64) ascii_bin`、聚合单号`varchar(64) ascii_bin`；协议不允许外单号尾空格，大小写不同的外单为不同身份。父商品32位、子商品255位、渠道25位，机构流水ID与旧表一致为int、供应商流水ID为bigint。`owner_order_id`保留旧主单255位及原排序规则，并单独唯一，避免同一旧主单归属多个聚合。
- root保存预期单价/总价、可空成交单价/总价（均bigint整数分）、冻结候选契约longtext（只含商品和路由材料，不含卡密和密钥），以及协议状态、数量、资金凭证、错误码。金额非负、数量为1、币种为CNY；交付数量只能0或1。请求摘要为64位ASCII SHA-256，不复制原始请求。
- attempt保存子商品和渠道快照、稳定渠道请求号及实际供应商流水关联；发送状态限定PREPARED、MAY_HAVE_SENT、TERMINAL，结果限定UNKNOWN、SUCCEEDED、FAILED_ZERO_DELIVERY。只有最后一种结果可作为换渠证据，租约过期不能把MAY_HAVE_SENT重置成PREPARED。安全摘要不含卡密、请求正文或凭据。
- 两表不加跨旧业务表的物理外键；应用事务维护归属。root唯一键覆盖机构外单、聚合单号、旧主单、非空支付/退款流水；attempt唯一键覆盖root+序号、渠道+请求号、非空供应商流水。任务索引按动作、到期时间、id支持确定性扫描。
- 两表分别独立changeSet，不回填或修改旧表，不写机构/商品/余额。第二表迁移失败时保留第一表已完成记录，排除故障后继续；未知同名表直接HALT，不用MARK_RAN或IF NOT EXISTS。部署回退只关闭入口，不删除永久身份/资金事实。
- 本地迁移测试复用现有`transfer/legacy-schema.sql`元数据fixture（包含本任务涉及的真实旧列），不再复制同一份旧结构。fixture在创建随机私有schema前核对Docker容器ID、线程/用途标签、loopback端口及数据库server_uuid；不加载应用或Nacos配置。T2先交付迁移检查点，再实现事务存储，不把仅建表称作受理可用。
- 存储层使用专用Mapper XML及既有主库路由注解，事务模板基于应用已有事务管理器，采用REQUIRES_NEW、READ_COMMITTED、5秒短事务；不引入另一套跨库事务管理器。执行资格用数据库NOW(3)比较到期和租约，不依赖工作节点时钟。并发身份冲突必须退出失败事务后再读原单，非机构外单唯一键冲突保持数据库异常。
- T2的进度发布只处理交付进度及下一任务，不接受调用者伪造扣退款金额或流水；资金事实分别由T3扣款和T6退款事务写入。最终失败须锁定全部attempt，排除MAY_HAVE_SENT且UNKNOWN及已成功的尝试；成功须匹配当前已成功attempt。关闭交付不可恢复，过期资格只在root的`last_observation_code`记录固定安全观察码，不把旧代次结果记到当前新attempt上。最终失败的CHARGED转REFUND_PENDING并原子保留REFUND；退款到账判据和实际余额增加仍由T6验证，T2不宣称退款能力已完成。
- `FAILED_FINAL`发布要求已创建attempt全部为TERMINAL/FAILED_ZERO_DELIVERY；只有PREPARED或attempt缺失不证明候选耗尽。T5负责在同一资格下记录“确定未发送且不再发送”的终结事实及候选耗尽结论，再请求关闭。T2不会根据空列表自动判失败。

### 5.2 受理短事务

1. 在入口完成鉴权、请求格式及完整验签；查永久身份。同指纹返回现有快照，不经过扣款/预减库存。
2. 新请求进入卡管主库事务：确定唯一机构外单身份，读取有效授权候选和机构账户，校验卡管授权价下限、数量、既有额度规则和可售契约。并发创建由唯一键裁决，冲突事务回滚后读取原记录。
3. 业务拒绝写永久REJECTED快照，交付关闭且零扣款；未知数据库故障不伪造成业务拒绝。
4. 通过后创建稳定的mc_order归属，执行带余额条件的原子扣款并检查影响行数为1，写机构支付流水；记录冻结价、候选快照、ACCEPTED及DISPATCH任务。上述任何一步失败均回滚，不允许账减了但订单/流水未写。
5. 提交后返回受理并唤醒派发；进程在提交后、MQ前退出时由持久扫描恢复。事务内不调用渠道HTTP、不等待MQ结果。

保留机构已有的额度、授权和价格下限约束；不能因为新增入口而绕过。旧 `deductionMoney` 和建单前stock预减分支不进入该路径。

### 5.3 卡管自己换渠，但必须先确认上一渠道无交付

- 为每次内部候选记录稳定attempt和渠道请求号，实际发送前持久标记“可能已发送”。网络超时、未知结果或崩溃后只能按该渠道能力查原单，不得直接换下一渠道。
- 只有上一attempt被渠道契约确认零交付、无继续交付可能，才能选择下一已冻结且仍获授权的候选。明确未发送也可选下一候选；发送标记前后必须由同一认领资格控制。
- 已交付成功则聚合成功；所有可用候选确定失败才关闭交付并启动退款。未知不能算候选耗尽；没有可靠查询/失败语义的渠道不能自动换渠，留MANUAL。
- 内部换渠不创建新的机构采购身份，不向中台暴露渠道，也不再次扣机构余额。若底层渠道实现依赖不同mc_order记录，可内部关联到同一root，支付流水仍只属于root的owner_order_id。
- 不把当前QNM受管履约整体改成通用卡券引擎。复用现有渠道调用实现前逐个证明它不会独立扣款、退款、自动补发；无法分离副作用的实现必须在其所属模块收口，否则不开放该渠道。

**T5接线约束：** `SupplyCouponOrderRecoveryService`统一扫描及单单唤醒，沿用数据库版本/租约认领；恢复事务先按owner→root→attempt锁序取得资格，再创建稳定attempt及渠道请求号，发送前将PREPARED持久化为MAY_HAVE_SENT并把下一动作设为QUERY。崩溃后看到MAY_HAVE_SENT只允许查询同一attempt，不能重发或换候选。渠道调用不在数据库事务内，过期代次的结果不得改写当前attempt/root。明确零交付才记录TERMINAL/FAILED_ZERO_DELIVERY并推进下一冻结候选；候选耗尽置FAILED_FINAL/REFUND_PENDING且保留REFUND，T6之前不执行退款。

生产只注册stock本地消费；独立的`SupplyCouponChannel`契约供已认证渠道实现确定零交付、处理中、未知及完整成功资产，测试使用独立挡板覆盖超时后查成功和查确定失败，不据此开放真实外部渠道。stock查询恢复可重新进入本地原子消费，因为事务内存在的成功事实只回原卡，未提交/回滚的事务不会形成外部未知交付。发送前重新校验冻结授权及商品仍有效；已发送未知不因撤权停止查原单。处理中按持久时间再次查询，无法判定的结果转MANUAL而非伪造失败。

任务类沿用现有XXL-Job方式提供专用handler，扫描DISPATCH/QUERY，不新增共享环境任务配置、不执行REFUND。HTTP创建重放与只读查询只投影原单状态和已持久成功资产，不驱动worker；业务新单开关继续默认关闭。

**T5已验证边界：** handler为`supplyCouponOrderRecovery`，每种动作每轮最多100条，执行租约60秒，处理中或暂时调用故障15秒后查原attempt。26项隔离MySQL用例覆盖重复唤醒、发送标记提交后崩溃、查询后换候选、旧代次结果拒绝和成功发布故障回滚；Spring最小上下文实际注入stock渠道、执行数据源切面及主库事务。未启动真实MQ/XXL调度、完整业务应用或外部渠道，单单唤醒验证不等同已接入MQ。渠道资产不完整/库存编码不可信转MANUAL且保留扣款；成功查询读取失败不改终态、不退款或重领。

### 5.4 stock 原子出库

新增协议的stock执行在真实主库短事务内完成：锁定本次聚合/attempt资格、按商品和可用状态选一张未过期卡、删除/标记在库、插入唯一出库事实、扣减相应总库存/可用库存、记录订单和attempt成功。任何影响行数异常或出库失败整笔回滚，不能捕获后返回普通失败而留下已出库卡。

不再沿用受理前预减enable_quantity再在履约时补扣的两段逻辑。存量订单仍走原有语义，新入口必须显式分支，避免修新路径时改变旧订单计数。选卡按有效期及唯一ID确定性排序；不能解析有效期或交付字段的库存不得先出库再靠中台兜底。

**共享stock库存还须验证新旧入口并发。** 仅给新入口加事务不能保证旧入口在删除失败后不会写出库记录。共享同一批卡的旧消费路径也须使用同一“成功占有卡后才允许写出库”的原子消费边界，保留其已预减可用库存的计数口径；这是本次共享库存接入的必要整改，不是重做全部V5功能。无法完成该兼容验证前，不开放新旧入口共售同一库存；不能靠复制卡券来隔离。

本地出库提交后响应丢失，按订单绑定的原出库记录返回同一张卡，不重新取卡。退款不导致已交付卡重回库存。

**T4实施边界：** `StockCouponIssueTransactions`承载订单型共享消费，旧供应商入口及`McOrderServiceImpl.ownCartOrder`均委托它；`McOrderV2ServiceImpl`的有效调用已走旧供应商入口，其未被调用的同名私有方法不扩改。先锁`mc_order`，新协议再锁root和attempt、核实有效generation与冻结候选；旧入口拒绝新协议owner。已成功订单只返回原数据，不再次消费。旧供应商入口默认沿用“订单商品等于本次子商品即已预减”的存量约定，但V5实际没有预减，必须在`SupplierTradeRequest`显式传入未预减；旧直接取卡调用仅同一原商品视为已预减，换商品须扣目标可用数；新协议始终未预减。任何占卡、出库、计数、订单、attempt或root写入异常均抛出，使短事务完整回滚，事务外旧接口可以转换为原失败响应。

选卡使用数据库时间过滤过期及尚未生效卡，按有效期（未知最后）、ID排序并锁行。旧单保留未知有效期卡兼容；新协议只有冻结契约明确允许未知有效期才接收NULL结束时间，资产类型及必需字段须满足冻结契约。出库保留原库存编码，不能在本轮擅自改变旧响应卡密编码；T5按既有存储解密约定接入完整协议资产查询。名创发放记录属于同一出库事务，不再吞失败。

管理端导出和旧批采分别在下述独立出库事务及批采事务中先条件删除所锁库存并逐项检查行数，再写出库；扣减失败抛出并回滚。批采锁原订单、完整已出库批次幂等返回，仅选择上架状态，去掉`noRollbackFor=Exception`及删除失败后的错误补偿。银行主兑换及补发会竞争上架状态1，领取须在短事务内锁定银行订单、锁卡、条件更新1→2及写入订单明细，不改变既有银行计数口径；银行后续状态2同步出库不加入普通销售选卡路径。库存表测试夹具根据实体及Mapper字段建立最小兼容结构，未获得生产DDL核验前不宣称已验证生产表全部索引和约束。

**导出外发边界：** 管理端原`export`在事务内发邮件/短信，邮件成功而后续短信失败会回滚库存，使已外发卡重新可售。因此其“占卡、出库、扣数”改由共享事务组件独立提交，文件生成及邮件/短信在提交后执行；外发失败保留已提交的导出批次，不自动回库，也不自动重试领取。此轮不增加邮件重试调度。订单型事务使用REQUIRED参与旧MQ既有事务，避免REQUIRES_NEW等待调用者持有的订单锁；没有外层事务时建立READ_COMMITTED短事务。

**V5成功事实边界：** 共享出库事务已经提交订单成功，V5调用方只同步内存结果，不再重复写成功主单；响应解析等后置故障不得覆盖已提交的SUCCESS。外层异常写失败状态时，使用数据库条件排除SUCCESS，而不是仅凭内存状态判断。此轮不重做V5准入扣款与流水事务。

### 5.5 最终失败和退款是两个事实

`FAILED_FINAL`要求交付数量为0、所有已发送attempt已确定无交付、关闭标记已提交，且后续MQ、重试、补发、人工操作都不能继续交付。关闭与可发送资格竞争同一持久归属；已经处于发送未知的attempt不能被“人工失败”越过。

关闭后以原始支付流水金额退回同一机构，在一个事务中完成机构加余额、退款流水及REFUNDED事实。退款失败保持REFUND_PENDING或RECONCILE_REQUIRED，持续可见，不伪造退款凭证；重复执行锁定同一root且只产生一次全额退回。

**T6实现约束：** 退款与交付沿用owner→root→attempt锁序，再锁原机构账目和支付/退款流水；仅当前REFUND代次可以执行。逐项核对冻结候选已耗尽且所有attempt均TERMINAL/FAILED_ZERO_DELIVERY、交付0且永久关闭、唯一原CARD_PAY的ID/机构/金额及余额差与root冻结金额一致。退款不依赖当前商品价、授权、token或机构启用状态；按原支付机构锁定唯一账户，机构号匹配多账户或账证缺失/冲突均进入RECONCILE_REQUIRED，不猜测账户或补造退款。一次事务提交原机构加余额、唯一CARD_REFUND、owner退款投影和root的全额/流水ID/REFUNDED/NONE；数据库故障整笔回滚，原REFUND任务保留并在租约后恢复。查询REFUNDED还须核验原支付与退款证据，金额不足或凭证缺失返回系统错误，不把错误投影当到账依据。成功订单、未知attempt和未关闭订单不进入退款。

旧入口同时使用永久root绑定及owner协议标记识别新单，不信调用方状态快照或请求的data_status。旧MQ在幂等表/PROCESSING标记之前ACK并停止，不在旧事务持锁时转调新worker；旧重试、补发、回库、管理修改/删除和退款直接拒绝或跳过。最终旧资金事务在已锁主单的同一连接复核归属，不能仅依赖外层筛选。该隔离不取消新协议原有DISPATCH/QUERY/REFUND任务，扫描是恢复事实来源；不新增MQ依赖。

**T6代码接线：** `SupplyCouponOrderTransactions.refund`执行到账事务，`verifyRefund`校验公开退款事实，`SupplyCouponOrderRecoveryService`及既有专用handler扫描REFUND。旧入口由主库`owns`强制接线识别归属；`McOrderServiceImpl`、`McOrderV2ServiceImpl`及客户补发服务在写入前拦截，覆盖管理修改/删除、退款/扣款、作废/回库、查单写回、回调和存疑扫描。`OrderMessageConsumer`两监听器及实际处理入口均停止旧处理；`MinisoLegacyOrderTransactions`和`StockCouponIssueTransactions.issueLegacy`在最终主单事务内再次检查。`McOrderController`和`AdminUnificationTask`已有委托链使用上述门禁，不重复增加控制器或定时任务包装。新依赖不可为空，缺表不得兼容放行；发布时必须先完成增量表迁移。

**T6验证边界（2026-11-14）：** 隔离MySQL验证39700→50000仅一次、改价/撤权/机构停用不改变原额退款、当前余额另有变动时仍增加10300，以及余额/流水/owner/root任一步故障整体回滚和租约恢复。公开签名加密查询区分待退/到账，缺凭证或10299分拒绝输出REFUNDED且只读。root-only/marker-only/both归属、伪造管理DTO、实际旧MQ/退款/补发/回库/回调及最终stock事务门禁均有回归；正常旧单控制仍可退款和走旧MQ。累计684项定向回归和JDK8打包通过，详见`docs/集成测试.md`的T6记录。未运行需另一固定实例的`ManagedSettlementIT`及外部准备schema的`MinisoBridgeMysqlContractTest`；未启动完整应用、真实MQ/XXL/Redis或双服务，不把测试替身当作真实渠道验收。

需接入旧入口的归属门禁：`McOrderServiceImpl`中的失败处理、重试、卡券派发、退款、回库和补发，`McOrderCustomerReissueServiceImpl`以及相关MQ/定时任务。命中新协议订单则交由其唯一协调入口或明确拒绝；不能“先执行旧逻辑、事后同步新表”。已有 `MinisoLegacyOrderTransactions`的资金事务可以提取复用其可靠原语，但不能仅凭旧mc_order FAILED状态授权新订单退款。

成功后出现退款/失败，或关闭后出现成功证据，视为冲突事件：停止新交付，记录人工核对事项，不自动回库、重复退款或覆盖成功资产。

## 6. 中台需要适配器，也需要持久查单接线

### 6.1 元数据和冻结执行参数

新增适配器类型拟为 `CARDSHOP_ORDER_V1`。使用已有Supplier、Connector、版本发布、凭据集和SupplierOffer，不新建供应商管理体系。

合作报价保存的供货上限保留在 `sc_supplier_offer.draft_max_quantity`。卡管执行快照的 `sc_supplier_offer_version.max_quantity` 表示单次履约上限，固定为 1。自动物化、技术发布和当前版本资格校验共用这一映射，最低起购量仍须兼容单张履约。其他适配器继续使用现有数量映射。存量未物化报价可在部署后通过既有物化恢复入口生成执行快照，保留商业修订和原供货上限。

| 配置项 | 首期值/约束 |
| --- | --- |
| 供给模式 | REMOTE_ON_DEMAND |
| 能力 | ISSUE_ASSET、QUERY_ORDER；不声明CALLBACK、QUERY_INVENTORY或REFUND |
| 完成方式 | QUERY |
| 未知结果策略 | QUERY_ORDER，不重放create |
| 创建幂等画像 | DEDUP_ONLY；即使卡管重复请求可返回快照，中台首期仍不启用自动重放 |
| 数量/退款画像 | SINGLE、FORBIDDEN（指成功资产退款API；不禁止卡管失败订单退机构余额） |
| 非秘密配置 | baseUrl、merchantAccount=appId、超时配置、协议版本 |
| 凭据集 | appSecret、aesKey；按已发布连接器版本冻结凭据项身份/版本 |

`OperationTicket`新增明确的卡管材料 `CardshopCredentialMaterial(appSecret, aesKey)`和冻结预期金额字段；不要修改原华昇CredentialMaterial的语义，不把AES放privateKey，不将秘密塞extraParameters。新字段必须保持内部不可序列化及脱敏toString。

TicketFactory必须把冻结connector/offer身份和credential item身份传到底层解析器；`FrozenCredentialSetResolver`按冻结provider/版本取密钥，不能查询当前最新item替代。预期总价来自BOrder已冻结的expectedSupplierSettlementAmount，数量来自同BOrder，单价须能精确还原且与冻结Offer一致；不执行时读取当前新供给价。

卡管商品编码（externalSkuCode/协议product_id）的字符集与长度契约由`CardshopOrderV1Metadata.EXTERNAL_SKU_CODE_PATTERN`（`[A-Za-z0-9_-]{1,32}`）单点定义：执行票据装配与供给发布共用同一常量。手工发布和自动物化在同一写入边界拒绝不符合该契约的编码，不允许带`.`等执行侧必然拒绝的编码进入供给版本，避免订单命中后在领取和恢复任务登记之前首次执行失败。

卡管既有凭据轮换会使旧材料失效，首期采取“停止新单、排空在途、轮换并发布新连接器、再开单”。如果要求带未完成订单轮换，必须另行实现服务端多版本验签与相应标识，不能靠中台静默换用新密钥完成旧单。

**T7实施边界：** 中台使用独立worktree `feature/cardshop-order-v1`。连接器与供给私有配置均为空V1对象，协议版本固定1；代码内解析订单快照，不开放数据库可配置的状态/错误资金映射。通过默认关闭的`aifuli.supply-chain.cardshop-fulfillment.enabled`显式装配元数据、HTTP、共享token和执行器，注册表及复合执行器复用已有列表注入，不新增分派层。Ticket在调用前核对BOrder、Offer与连接器的冻结版本、单张数量、CNY及预期成交金额；从冻结凭据项解析appSecret/aesKey并清理临时数组，不走当前凭据集解析入口。

HTTP严格单次请求、禁止自动重试及重定向，沿用出站URL策略；认证失败仅条件失效本次token，后续请求才刷新，不能重放本次create。共享token缓存和锁以规范化baseUrl及appId为身份，TTL扣除认证耗时并不超过服务端上限，不增加本地fallback。协议层完整核对身份、金额、状态组合及单张资产字段，响应损坏/解密失败保留未知；资产残缺及确定矛盾进入人工。成功资产仅作为受保护内部事实输出，T8完成卡管专用载荷入库/标准解码前不具备生产交付资格；T9接上持久查询及资金释放前仍禁止启用真实新单。

**T7验证结果（2026-11-15）：** `CardshopFulfillmentConfiguration`默认不装配任何卡管组件；已有Registry/Composite及冻结凭据解析器直接复用。MockWebServer实测创建/查询路径、AES签名与响应、401及发送后超时不重放；隔离Redis实测双节点只认证一次、旧token条件失效、TTL耗尽/永久TTL拒绝及环境隔离。三种资产原值及未知有效期仅形成内部事实，未落生产资产表。532项定向回归与JDK21打包通过，完整命令和限制见`docs/集成测试.md` T7记录。

#### 6.1.1 卡管指定 HTTPS 端点内网接入

中台到卡管的公网入口可能不可达，但经内网可到达同一域名的 TLS 入口。不改全局 DNS、不在连接器草稿或凭据中传递内网地址，也不扩展共用 `SupplierEndpointPolicy` 的私网权限。

- 运维通过 `aifuli.supply-chain.cardshop-fulfillment.private-endpoint`（单个 HTTPS 域名及可选端口，默认 443，无业务路径）和 `aifuli.supply-chain.cardshop-fulfillment.private-ip`（单个 RFC 1918 IPv4 字面地址）配置唯一映射。默认均未配置，继续走原安全 DNS。仅在卡管组件装配时读取；只填一项、有路径或非 HTTPS、使用 IP 作为域名、目标不是 RFC 1918，或域名未通过原出站白名单时，拒绝启动，不忽略错误、不自动回退。修改需重启对应中台实例。
- 请求仍先校验 `baseUrl` 与拼接后的 URL；仅卡管 `CardshopHttpClient` 对最终请求的 HTTPS 域名和有效端口均精确匹配时，将拨号地址替换为唯一配置值。不匹配（含子域或其他端口）继续走原 DNS 并拒绝私网、回环、链路本地等原有禁止结果。匹配后连接或握手失败不回退系统 DNS。连接器基址、Host、TLS SNI、默认信任链及服务端主机名校验不变，共享 Token 身份也不变。
- 保留禁用代理、重定向、自动重试及单次 POST；不新增适配器/API、日志字段或凭据流转。其他供应商、华昇取 Token 和入站策略均不变。此次只做本地交付与验证，不改生产配置、不启用供给；实际出口与 A41 鉴权按 T12 分别验收。

### 6.2 原单查询和崩溃恢复

在现有PersistentTimer上新增 `CARDSHOP_ORDER_RECOVER`任务类型及卡管专用handler/service，不复用华昇专用任务或假设通用EXECUTE会恢复。

1. 卡管操作领取时，在同一供应链事务中将操作标为EXECUTING并确保恢复任务已持久化，然后才允许发create。这样“领取后、尚未发请求就崩溃”也会被查原单而不是无期限挂起。
2. 首次ACCEPTED、RESULT_UNKNOWN，以及没有终态的恢复过程均保留下一次查询任务；任务引用原operation/BOrder/billno/connectorVersion/offerVersion，不产生新业务订单或改外单号。
3. 建议首次5秒查询，此后15秒、30秒、60秒封顶；自动活跃查询30分钟后进入人工核实并限频告警。这些是待压测的初始运维值，不代表任何供应商承诺的完成时限；超时不等于失败。
4. QUERY_ORDER以原履约身份调用适配器；查询结果回写原履约operation的事实，不能把“查单操作成功”当成“原订单成功”。状态更新和下一任务一起提交；服务重启可恢复到唯一下一步。
5. 租约/执行代次与版本CAS防止旧工作线程覆盖新结果。查询可重复，创建不得因任务重投重复发送；NOT_FOUND到时间上限仍进入人工，不根据次数自动重下。
6. 对MANUAL增加卡管专用的“核实原单”能力，仅发query；可信完整成功或失败/退款事实允许通过受控入口恢复原单，不复用仅支持华昇的CaseVerify执行器，不开放直接改成功/失败按钮。
7. 同一order_sn只接受不低于已保存version的快照；同版本不同内容进入冲突核实，迟到旧版本不覆盖新状态。订单已终结的重复结果只去重；相反终态形成冲突Case而不反向扣款。停用新供给、连接器下线入口或停止新单，不停止在途查询与资金核对。
8. 在途恢复与人工核实按原冻结connectorVersionId解析**只读快照**（`PublishedConnectorConfigurationResolver.resolveFrozenSnapshot`）：接受PUBLISHED与RETIRED版本，退役置90的状态/错误映射不再作为完整性门禁；凭据绑定、schema与身份校验不放宽。首次FULFILL仍走仅接受PUBLISHED的`resolve`，退役连接器不得接收新单。恢复/核实若改用仅PUBLISHED入口，会在查单外呼前抛错并经Timer默认重试死信，30分钟截止转人工判定永远无法执行，预占无法收敛——禁止该实现。

首期MANUAL不释放预占、不换供应商、不补发；原单核实后按第4.5节处理。若当前Case能力不能表达上述动作，新增卡管专用动作和后端契约，不能借“通用人工处理”绕过。

### 6.3 管理端沿用Case接口，按适配器分派核实

沿用 `GET /supply-chain/fulfillment-cases/{caseNo}`、`POST /{caseNo}/verify`及`GET /{caseNo}/actions/{actionNo}`，不新增第二套异常单页面。verify请求保留actionNo、expectedCaseVersion、expectedGeneration、reason，操作人取登录态；幂等动作受理后由卡管专用任务只执行一次query。

详情/动作结果新增可选 `supplierOrderState`、`supplierChargeState`、`chargedAmountFen`、`refundedAmountFen`、`supplierObservedVersion`、`supplierObservedAt`及`canVerifyOriginalOrder`，金额和版本使用字符串避免前端精度丢失，不返回卡密。卡管结果满足可信终态时由后台事务恢复原单；其 `confirm-failure`、`retry-take`及重新履约动作在服务端明确不允许，不能只隐藏按钮。华昇仍沿用现有动作和权限。

**T10受控执行细化：** 受理沿用动作表的指纹、真实actor、Case版本、原operation代次及唯一活动意图；卡管专用Timer在聚合锁后重新检查这些条件，并将查询已开始标记、递增代次、租约及到期收尾任务一起提交。只构造原冻结身份的QUERY_ORDER，事务外最多调用一次；STARTED重投不再外呼，租约到期动作成为UNKNOWN、旧代次失效，允许运营用新actionNo重新核实。MANUAL只通过该授权路径领取，不开放自动恢复领取MANUAL。结果复用T9快照顺序、身份、完整资产、支付退款流水及金额判据；可信成功/失败同事务更新原单资金并解决Case，待退款/未知仍保持MANUAL和原预占，不恢复自动购买或换供，不创建自动查询链。迟到结果不能取得本次或未来动作资格。

执行和收尾任务分别使用`start:<actionNo>`、`finalize:<actionNo>`，避免合法动作编号与阶段后缀碰撞。领取前冻结材料装配或事务失败时，必须在原领取事务回滚后另开短事务，锁定仍为RECEIVED且未开始查询的动作，终结为UNKNOWN并释放活动意图；异常仍交给Timer记录，不将失败伪装成功。该路径不改变MANUAL、预占或发起外呼，新命令可在材料恢复后重新核实。

核实任务受理时冻结已有`originTraceId`，无来源编号才使用当前`traceId`；后台每次执行生成新的`traceId`和独立`executionId`，仅将冻结来源放入`originTraceId`，收尾沿用最初来源。执行结束或异常均恢复调用者MDC，不把请求编号当作后台执行编号。

详情读取当前已认证加密checkpoint内的资金观察，动作查询读取该动作独立加密的安全观察快照，不能把后一次核实冒充前次结果。两者补充可选字符串 `supplierPaymentRecordId`、`refundRecordId`，展示原扣款/退款凭证；已释放状态仍以既有fundDisposition的权威预留摘要为准。未观察到金额/版本时返回null，不以零填充未知。卡管动作证据使用独立schema=101和绑定actionNo、caseNo、operationNo、generation的AAD，正文只含安全状态、金额、凭证、观察时间，不包含卡密或URL。

Operation已有 `executionGeneration`、`executionLeaseUntil`、`recoveryCount`、`recoveryDeadlineAt`、`businessSendPossibleAt`及加密checkpoint字段，卡管复用这些字段，不新增中台恢复状态表。卡管冻结金额、结果版本和资金观察保存为有schema的卡管checkpoint/安全协议事实；现有字段的华昇判据不能自动成为卡管判据。

**T9持久实现约束：** 卡管checkpoint使用独立版本标识101（内部schema为1），避免已有华昇schema=1的专用入口判别误认。AAD绑定原operation、BOrder、billno、步骤、连接器/供给版本及配置摘要；密文内冻结商品、数量、币种、供应价与连接器凭据身份。领取和结果应用沿既有Request→Order→BOrder→Operation聚合锁序，generation及租约校验在锁后进行。每次领取先在同事务写入该代次的租约恢复任务，结果非终态则另写结果恢复任务；二者可重复触发查询但不能触发第二次create。持久键包含代次和触发阶段，旧任务可安全退出。租约须覆盖连接/读取超时并留30秒余量，最少60秒；自动恢复截止仍为首次领取后30分钟。

结果版本及订单级资金观察保存在加密checkpoint，完整快照（包括资产正文）用独立用途HMAC保存摘要，不把资产明文放进普通观察。旧版本/失格代次只记录安全调用观察；同版本不同完整内容或相反终态产生唯一活动Case，不覆盖已交付资产或反向资金。通用transition入口拒绝卡管checkpoint/事实，只有卡管受控入口可复用既有资产、状态及FundReservationService收敛。MANUAL保留活动尝试与预占，不填写业务完成时间；本轮不增加T10人工动作接口。

恢复Handler沿用现有Timer处理器的ObjectProvider延迟解析服务，避免Timer→注册表→Handler→恢复服务→Timer构造循环；不能启用全局循环依赖绕过。已观察到扣款后，后续较新快照必须保持原支付流水及扣款金额，不能用另一支付流水或退回NOT_CHARGED释放预占；冲突保留原资金事实并转人工。

## 7. 两套资金各自记账，不把充值重复算成采购

| 事件 | 卡管机构账 | 中台账务 |
| --- | --- | --- |
| 中台给卡管充值 | 普通机构充值入余额 | 对外预付款，由既有财务流程记账；不生成虚拟采购商充值 |
| 中台受理采购商订单 | 尚未发生卡管扣款 | 依现有流程预占采购商资金 |
| 卡管创建受理 | 按冻结机构价扣一次款，记支付流水 | 保留预占；保存供应商应结算金额及外单身份 |
| 成功交付 | 保留扣款 | 以校验后的reportedSettlementAmount推进现有结算和资产交付 |
| 卡管最终失败 | 关闭交付后退回机构余额，保存退款流水 | 按已确认规则，退款到账事实完整后才自动失败并释放预占 |
| 成功后的售后 | 首期不提供成功退款/回库 | 人工处置，不假装调用了卡管退款API |

每日按“机构+out_order_sn+order_sn+支付/退款流水ID”核对，核对金额用订单级实付减实退，不用渠道采购价。机构余额还受充值及其他人工调整影响，不能仅用中台成功单金额推算余额。

异常至少区分：卡管已扣中台未知、卡管已成功中台资产未落库、交付已关闭退款未到账、金额不符、重复或相反终态。首期利用订单查询和卡管既有流水导出人工核对；自动日对账/自动充值不在本期范围。

## 8. 卡密须完整落库，并能从中台标准接口取回

每张资产固定 `sequence_no=1`，必需 `asset_id`、`asset_type`、`delivery_schema_version`；asset_id最长128字符，允许ASCII字母、数字、下划线、横线及冒号，兼容stock稳定的`ownerOrderId:1`身份，不沿用请求商品/外单号的字符白名单。凭证字段采用 `card_code/card_secret`、`voucher_code`、`voucher_url`三类之一。有效期使用带偏移的ISO-8601时间；不能确定时必须显式unknown并提供原规则，不猜测到期日。若商品承诺必须有明确到期时间，unknown不能通过认证。

**T5卡管资产编码：** 库存`coupon_code`原样存储，`coupon_key`存在AES-GCM与无标记历史明文混存，不能用Base64外观猜测来源。新协议stock在出库前严格解密双字段卡密，失败则回滚并转人工核实，不沿用旧接口“解密失败返回原串”；不修改旧接口或批量迁移库存。纯券码/URL按原值返回，不trim或访问链接。新协议owner的`mc_order.data`使用显式`supply_coupon_v1_assets`封装保存冻结资产（卡密仍使用既有AES-GCM加密），库存/出库表仍保留原编码。成功查询按root绑定owner及成功attempt冻结契约读取该封装，稳定asset_id不随查询变化；日期由库存Date转带偏移ISO-8601，不解析无时区旧JSON日期或猜测当前时间。读取解密/完整性失败返回系统错误且不修改终态、不取新卡、不退款；生产DDL、JDBC/数据库时区仍须后续实机验收。

| 类型 | 完整性要求 |
| --- | --- |
| CARD_CODE_SECRET | 根据商品契约提供卡号和/或卡密；不得把缺卡密的双字段商品当作成功 |
| VOUCHER_CODE | 完整券码；不通过字段有值就假定无需额外核销凭证 |
| VOUCHER_URL | 完整 HTTP(S) 链接，scheme 不区分大小写；带签名参数的 URL 原样保存和交付，不主动访问链接 |

新增卡管封闭payload schema及codec。适配器严格解析后交给领域资产持久化入口执行既有信封加密、指纹和AAD绑定；禁止适配器访问资产DAL。新增明确的payload类型判别，不再把所有protectedPayload都送进 `persistHuashengAsset`；历史华昇分支行为保持不变。

**T8持久契约：** 使用`cardshopPayloadVersion=1`与`cardshopAsset`完整封装，任一标记出现即严格解码，不降级为历史载荷。三类资产字段互斥；当前双字段卡密契约同时要求卡号和卡密，额外口令等未认证字段拒绝。原值、空格、换行和签名URL不修改。已知有效期保留原ISO偏移，并转换为数据库统一时区的`DATETIME(3)`；超过毫秒精度拒绝而非截断（卡管库存Date来源仅毫秒），过期资产不作为完整成功结算。显式未知有效期保留原规则，标准DTO输出`validUntil=null`、`validTimeState=VALUE`与原始`validTimeRaw`，不新增臆造的到期日。

持久AAD沿用`BOrderId|sequenceNo|assetType`；独立卡管指纹内容绑定供应商、类型与完整凭证，不以资产ID/有效期变化绕过凭证去重。同一顺序号的重放须连同身份、元数据、指纹与完整规范载荷一致，不覆盖原密文；跨单同凭证由既有唯一键拒绝。加密、HMAC和旧密文比较的临时字节缓冲均finally清零。标准查询复用既有采购商/项目归属和审计边界；完整业务链路由卡管claim/apply、真实结算和公开授权查询共同验证。

`ProjectStandardAssetPayloadDecoder`按该判别解码卡管载荷，投影到既有RPC/HTTP资产字段。原值不trim、不把验证码和URL口令塞入备注；首期商品认证应排除标准契约无法完整表达的必需凭证组合。若要支持这些组合，须同时扩展资产DTO、授权查询、管理端/采购端展示和审计，再开放商品，不能只改适配器。

### 管理详情与批量导出读取 V1

中台平台订单详情在既有解密和审计边界内识别卡管封装并复用 `CardshopAssetCodec`。封装或行元数据不符按载荷损坏审计，不降级为旧字段；华昇与历史平铺资产的映射保持不变。管理端继续使用数据库有效期列展示日期，供应商订单视图不增加明文资产。

卡管批量导出按已授权机构与成功订单筛选，V1 订单按 `data_status` 读取原主单的版本化快照。导出沿用现有列：双字段资产映射到卡号、卡密；券码和链接放在卡号列；有明确日期时输出北京时间，未知有效期留空。V1 解码失败终止导出，不回退到旧解析或输出密文；旧单仍按历史数组处理。两侧均无需补发、回填资产或修改订单状态。

收到成功但资产残缺时保持人工核实，不重新创建。证据及待核实资产只能进入既有受保护存储，禁止把明文放rawObservation或通用protocolFact；重复成功不得生成第二张资产或再次结算。

## 9. 卡管代码修改清单

新文件名为建议实现落点，实施时可按已有相邻代码合并，不要求机械地为每个动作建类。

| 路径/位置 | 修改内容 | 优先级 |
| --- | --- | --- |
| 新 `C/api/SupplyCouponApiV1.java`及请求/响应DTO | 三个新业务接口；继承普通机构鉴权；完整签名、闭合字段、只读查询、统一加密响应 | P0 |
| 新 `C/service/impl/SupplyCouponOrderService.java` | 新协议受理、唯一身份、价格快照；短事务调用边界，与HTTP/渠道外呼分离 | P0 |
| 新 `C/service/impl/SupplyCouponOrderTransactions.java` | 机构扣款、流水、稳定owner订单和任务原子提交；最终关闭、退款及状态CAS | P0 |
| 新 `C/service/impl/SupplyCouponOrderRecoveryService.java` | 持久任务扫描、认领、内部渠道尝试与原单查询；MQ只是唤醒 | P0 |
| 新 `C/service/impl/SupplyCouponChannel.java`、`SupplyCouponAssets.java`、`C/task/SupplyCouponOrderTask.java` | 已认证渠道窄边界、单张资产完整性和安全存储编码、专用XXL恢复handler；当前仅stock注册 | P0 |
| 新 `C/domain/`、`C/mapper/`对应两个聚合表及映射 | 唯一身份、attempt事实、租约和代次；复杂锁查询使用XML，参数绑定 | P0 |
| `mapper.system/McDepartProductMapper.xml`及`C/mapper/McDepartProductMapper.java` | 新协议候选和目录查询统一口径、确定排序、机构隔离、最高授权价 | P0 |
| `C/api/service/impl/StockCardSupplierTradeServiceImpl.java`及共享库存消费Mapper/Service | 原子消费与出库；新旧入口共用卡占有约束，按各自是否已预减保持库存计数；重复返回原卡 | P0 |
| `C/service/impl/McOrderServiceImpl.java` | 在handleOrderFail、retryOrder、deliverOrderCouponRecharge、singleRefundMethod、orderRefund、orderReturnStock、reissueOrder及实际调用链接入新归属门禁 | P0 |
| `C/service/impl/McOrderCustomerReissueServiceImpl.java`、`C/controller/McOrderController.java` | 新协议订单禁止绕过关闭边界一键补发、手改失败后重发 | P0 |
| `C/miniso/bridge/MinisoLegacyOrderTransactions.java`及实际退款入口 | 保留既有事务语义；新订单不得按旧状态独立退款或重复退款 | P0 |
| `C/api/queue/consumer/OrderMessageConsumer.java`、`C/task/AdminUnificationTask.java`及调用的订单服务 | 在旧处理标记/退款前识别新订单归属；新worker校验owner、attempt和可发送资格，重复消息不重复采购 | P0 |
| `C/api/TKOrderApiV2.java`、`C/api/utils/TokenUtils.java`、`C/api/aspect/LogApiAspect.java` | token有效上限字段；复用认证路径及新路径禁止凭据/卡密全文日志，不扩大全局豁免 | P0 |
| `cardShop-admin/src/main/resources/db/changelog/`及master | 两张增量表/约束，初始不开单、不种机构和凭据、不改库存 | P0 |
| 各新增开放渠道的SupplierTradeService实现 | 渠道原单查询、确定失败、字段转换认证；无法证明安全则暂不授权给新协议 | 按渠道 |

卡管服务端新增接口属于现有进程，不新建服务。Spring事务必须通过真实代理进入；渠道网络调用不得包含在数据库事务内。当前`fulfillment/*`、`transfer/*`、V5 stock下单不是可直接套用的新入口，保留它们原有归属。

## 10. 中台及管理前端代码修改清单

| 路径/位置 | 修改内容 | 优先级 |
| --- | --- | --- |
| 新 `S/supplieradapter/cardshop/` | CardshopOperationExecutor、协议客户端、签名/结果解析、共享token获取；仅create/query，不直连卡管表 | P0 |
| 新 `S/supplieradapter/metadata/CardshopOrderV1Metadata.java`及资源schema | 声明准确能力、连接器/凭据约束和结果映射；禁止发布不支持的画像 | P0 |
| `S/supplieradapter/metadata/AdapterMetadataRegistry.java`、`S/supplieradapter/CompositeOperationExecutor.java` | 注册元数据和执行器，保持其他适配器分派不变 | P0 |
| `S/border/fulfillment/domain/OperationTicket.java` | 明确卡管凭据材料、冻结预期金额；保留现有构造/调用兼容 | P0 |
| `S/border/fulfillment/application/FulfillmentOperationTicketFactory.java`、`S/infrastructure/security/FrozenCredentialSetResolver.java` | 卡管材料解析及冻结身份贯通，旧单查单不读取当前新凭据/新供给价 | P0 |
| `S/border/fulfillment/domain/FulfillmentTimerTaskTypes.java`，新卡管恢复handler/service | 持久查单、崩溃恢复、超时转人工、查询原身份，避免普通执行器直接跳过 | P0 |
| `S/border/fulfillment/application/SupplierOrderLifecycle.java`及卡管受控事务入口 | 领取与恢复任务原子化、可信结果推进、退款待完成不释放、MANUAL原单核实、终态冲突去重 | P0 |
| `S/border/fulfillment/domain/OperationAssetFact.java`、资产持久化和`ProjectStandardAssetPayloadDecoder.java` | 卡管封闭载荷判别、保留原值、标准字段投影；不伪造华昇类型 | P0 |
| `S/interfaceapi/admin/FulfillmentCaseAdminController.java`、`S/border/fulfillment/application/FulfillmentCaseAdminService.java`及其View/Command | 沿用verify接口并分派卡管专用worker，补第6.3节状态；禁止卡管执行华昇确认失败/取卡动作 | P0 |
| `S/infrastructure/security/AdapterTypeAllowList.java`对应部署配置 | 发布前显式启用CARDSHOP_ORDER_V1；设计阶段不修改运行配置 | 上线步骤 |
| `S/border/fulfillment/dal/dataobject/FulfillmentOperationDO.java`现有字段及其Mapper | 复用租约、代次、恢复截止、发送标记和checkpoint；当前设计不新增中台业务表 | P0 |
| 前端`src/views/supplier/config/components/ConnectorFormDialog.vue` | 当前已由元数据动态渲染凭据；验证appSecret/aesKey和画像，不预设必须新增页面 | 验证优先 |
| 前端`src/views/supplier/manage/detail/ProductList.vue` | 复用externalSkuCode、供应价与发布流程；验证卡管父商品映射 | 验证优先 |
| 前端`src/api/order/failure-closure.ts`及现有`FailureClosurePanel.vue` | 接第6.3节DTO，显示“履约状态/机构扣退款状态/最后核实时间”，只提供原单核实；不得把未知显示为可重新下单 | P0 |

前端仓库为 `/Users/mac/codespace/supplychainhubweb`。本次观察到该仓已有人工失败关闭相关在途修改；实施时需与其实际落地契约合并，不覆盖现有 `failure-closure` 修改，不预设其已提供卡管可信核实能力。

**无需修改的公共边界：** 采购商正常下单接口、商品SKU身份、中台路由引擎、卡管普通机构充值方式、库存所有权。确需新增的管理端映射必须带 `@PreAuthorize`；供应链Facade不依赖DAL、border不访问账户DAL，资金变更继续调用既有账户应用服务。

## 11. 迁移、开通与停用

1. 按已确认接口与资金关闭规则完成实施；按实际商品核对面额、有效期和完整交付字段，选择首批stock商品。
2. 卡管新增Liquibase增量变更，使用可销毁MySQL验证空库和已有库升级；新表不回填旧单、不改旧订单状态。中台复用现有Operation/Case存储，本设计不要求新增业务表；实施若发现必须增加字段，先补设计再编写兼容迁移。实际DDL长度、类型、索引和注释依据现有表及目标数据库版本落实，不由本文臆造生产SQL。
3. 部署代码但保持新开单关闭，验证新旧接口和后台入口隔离。共享数据库迁移、部署和开关变更均需单独授权。
4. 经授权在卡管创建专属普通机构、配置正常权限/凭据、人工充值、授权首批商品；不复用其他机构身份。新协议开关只控制新建单，查单和恢复独立可用。
5. 在中台创建卡管供应商、连接器版本和凭据集，映射externalSkuCode、发布供应价及路由。验证目录价、冻结价、卡管实扣金额一致。
6. 隔离测试通过后，经授权进行小额真实订单，核对一张卡、一次扣款、失败一次退款、标准资产查询。其他内部渠道逐个认证后加入授权集合。
7. 回退时先停止新受理，保留在途worker、查单、退款和幂等身份；不能回滚掉新表或换回旧create处理新协议单。待所有在途及人工单完成后才能停止对应服务能力。

## 12. 必须验证的场景

以下均为待实现后的验收要求，本次没有执行，不能作为已通过证据。联调入口记录在 `docs/集成测试.md` 的“卡管聚合供应商接入”条目。

| 类别 | 区分正确和错误实现的场景 | 必须观察的结果 |
| --- | --- | --- |
| 机构/认证 | A机构查B机构外单、停用机构持旧token、修改已签金额、开旧跳过验签开关 | 无越权、无新扣款；新协议仍完整验签 |
| 商品/价格 | 两候选授权价98/103元但stock只有98元候选有库存；库存和排序变化；授权/价格变化 | 目录/下单均按103元口径；不按实际便宜渠道价扣款；重复旧单仍保持原成交价 |
| 金额边界 | 恰好足额、少1分、并发两笔合计超过余额；价格乘法溢出 | 不透支、无浮点误差；拒绝订单无扣款和库存变化 |
| 幂等 | 同机构同外单并发20次；改商品/金额重复；Redis锁丢失；归档后重复 | 只有一个身份、一次扣款/出库；冲突不覆盖原单 |
| 受理事务 | 扣余额后流水插入失败；订单写入失败；提交后MQ失败/进程退出 | 前两者整体回滚，后一种从持久任务恢复，不丢单 |
| stock事务 | 新旧接口两个机构抢最后1张；旧入口删除失败；取卡后写出库失败；已过期卡；成功响应丢失 | 至多一张交付，失败整体回滚，不售过期卡，预减口径不重扣，重查返回原卡 |
| 内部换渠 | 上游超时后晚成功；明确失败后换stock；重复MQ；旧线程迟到 | 未知不换渠，确定失败才换；一份机构扣款、一张资产 |
| 最终关闭 | FAILED_FINAL后旧retry/补发/回库入口、在途MQ继续执行 | 所有写入口受归属门禁约束，不产生第二次交付 |
| 退款 | 退款前故障、加余额后流水失败、重复退款任务、支付证据不符 | 不虚报REFUNDED；余额/流水同事务，只退一次，不退错误机构 |
| 中台恢复 | create实际成功但超时；领取后未发送崩溃；查到NOT_FOUND；重启/多节点查询 | 同billno查原单；不重发、不改价、不自动换供应商 |
| 中台资金 | 履约失败但退款待完成；全额退款；金额不符；重复成功 | 待退款不自动释放；完整失败只释放一次；金额不符人工；成功只确认一次 |
| 资产 | 卡密前后空白、带签名URL、缺必需密码、含额外核销凭证、未知有效期、重复资产 | 原值往返一致；不完整不误交付；资产及日志不泄密 |
| 凭据 | 两实例刷新token、冻结版本与当前版本不同、未完成单遇轮换 | 不刷新互踢；旧单不静默换新材料；按排空轮换策略执行 |
| 管理端 | 无权限核实、跨采购商订单、MANUAL点击核实、停新单后查询 | 权限/归属生效；只query原单；在途恢复继续 |
| 兼容 | 旧/cardapi、SM协议、V5、华昇/频控、旧stock预减、既有退款 | 原有行为不被新协议分支改写；不跨库、不破架构边界 |

供应链执行适用 `*Test`、`*ContractTest`、`SupplyChainModuleArchitectureTest`、真实MySQL/Liquibase/事务 `*IntegrationTest`（profile `supply-chain-integration`）；不是只跑编译。卡管使用其自身测试设施验证事务、stock及旧入口隔离，不能把供应链“跳过其他模块单测”误解为不测另一个仓库的修改。前端有展示变化时须运行实际页面并检查截图，交互须验证DOM/权限与真实API契约。

外呼/日志验证遵循供应链日志规范：request+单一终止事件、callId/attempt/elapsedMs、响应不等于业务成功、后台新traceId与originTraceId，秘密和卡密不落日志；不将测试挡板结果称真实供应商联调通过。

## 13. 实施顺序与尚未验证的条件

| 切片 | 交付边界 | 放行条件 |
| --- | --- | --- |
| A：卡管机构订单边界 | 新接口、唯一身份、价格校验、原子扣款/退款、stock、旧入口隔离 | 卡管真实MySQL事务/崩溃测试通过；尚不开放中台真实新单 |
| B：中台接入闭环 | 元数据、凭据、适配器、持久查单、资产、人工核实 | 合同测试和隔离双服务闭环通过，仍不碰真实机构资金 |
| C：真实stock灰度 | 授权机构、商品、充值及中台路由配置 | 操作单独授权；真实账、卡、状态核对通过 |
| D：其他卡管渠道 | 每渠道语义及完整资产认证 | 可确定失败/原单查询；未知不换渠；不能以stock通过代替 |

当前不能从源码确认：真实stock机构及商品ID、实际授权价格和余额、存量卡有效期/字段质量、目标MySQL版本和运行配置、所有内部渠道的确定失败承诺。最早在切片A的隔离数据认证、切片C的授权只读核对中确认；不在本文填写猜测的生产值。

仓库中已有的人工失败/重新履约设计和前端在途变更独立保留。本文不将未提交方案当成已实现能力；实施前须重新读取双方代码和工作区状态，再据最终接口细化任务清单。

### 参考设计与源码入口

- 供应链：`docs/superpowers/specs/2026-08-07-supply-chain-phase1-detailed-design.md`（履约、资金、适配器和测试门禁）。
- 供应链：`docs/superpowers/specs/2026-10-03-supplier-offer-publication-admin-design.md`（供给发布和能力画像）。
- 供应链：`docs/superpowers/specs/2026-10-02-project-standard-query-asset-design.md`（标准资产查询）。
- 供应链：`docs/superpowers/specs/2026-10-09-huasheng-type201-production-closure-design.md`（现有专用冻结/恢复边界，不能照搬协议）。
- 供应链：`docs/superpowers/specs/2026-10-04-logging-standardization-spec.md`（日志与链路关联）。
- 卡管：`cardShop-admin/src/main/resources/db/changelog/db.changelog-master.xml`、`20261030-transfer-v1.xml`及`20261102-recharge-pricing.xml`（已有增量迁移和独立资金归属模式，仅作实现参考）。
- 卡管：`C/transfer/TransferOrderTransactions.java`、`C/miniso/bridge/MinisoLegacyOrderTransactions.java`（已有主库事务和流水校验；不借用它们的业务身份表）。
