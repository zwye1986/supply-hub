# 央视频景区票务接入详细设计

2026-11-25 · 本地实现稿。业务约定和带来源的待确认清单见[整体设计 §4–8](2026-11-25-yangshipin-scenic-ticket-design.md)。本文给出代码归属、物理数据模型和事务契约；生产供应商适配、正式认证配置和实机联调仍待接入。实现计划见[实施计划](../plans/2026-11-25-yangshipin-scenic-ticket-implementation.md)。

## 1. 五个入口共用一个项目身份

网关将一个 GET 和四个 POST 精确转发至 `supply-chain-server`。对外路径见下表；部署域名与公共前缀随 Q9 确认。`interfaceapi.open.yangshipin` 负责 snake_case DTO 和平台响应。认证入口解析项目、采购商和操作权限，业务层只接收已认证的内部项目 ID。锁票 `project_id` 是景区编码，不参与认证。现有 `ProjectAppCredentialService.authenticate` 要求 `keyVersion`，而已知 PDF 请求未携带该字段；凭证选择和轮换须随 Q6 确定，不能写死版本或直接套用 `ProjectAppAuthFilter`。

| 接口 | 输入、调用及完成条件 |
|---|---|
| [GET /project/list](https://docs.apipost.net/docs/detail/5d7c7b289852000?target_id=1ec1421a36a399) | 按已认证项目的已发布商品范围读取目录。先筛授权 SKU，再组装景区→门票→日期→场次→票档。目录和首次锁票使用相同可售范围及票档价格来源。空目录返回空集合。 |
| [POST /ticket/lock](https://docs.apipost.net/docs/detail/5d7c7b289852000?target_id=1eb913def6a05b) | 校验八项必填字段；`quantity` 为正整数，每张一份完整实名信息，`amount` 精确转换为整数分。先查永久键，首次锁票再验证组合归属、售卖状态及单价乘张数等于总额。锁定成功后返回稳定的 `data.order_no`。 |
| [POST /ticket/unlock](https://docs.apipost.net/docs/detail/5d7c7b289852000?target_id=1ebb77a336a0b5) | 输入 `pay_order_no`、`order_no`。在当前项目内按双号匹配订单，取得释放权后调用释放。已确认释放返回原成功结果。 |
| [POST /order/complete](https://docs.apipost.net/docs/detail/5d7c7b289852000?target_id=1ebbf474b6a10d) | 同样校验项目及双号。央视频通知已收款，在本次请求内完成全单出票与持久化，然后返回 `status/message`。 |
| [POST /order/info](https://docs.apipost.net/docs/detail/5d7c7b289852000?target_id=1ebec064b6a2bc) | 央视频只在收到支付通知成功响应后查单。按项目和双号读取一致的已提交订单、逐票快照，返回订单级取票码及逐票信息。查询不调用供应商。 |

内部拒绝原因至少区分参数错误、项目或订单不可访问、库存不足、订单状态冲突、结果待核实及明确出票失败。由协议入口按 Q8 映射为央视频响应。双号不匹配与跨项目访问使用同一不可访问语义。验签、原始报文、访问审计沿用整体设计 §6 的边界。

## 2. 目录按场次票档落库，按授权项目读取

建议 `tradecore.catalog` 管理三张扩展表，复用 `PlatformSpuDO`、`PlatformSkuDO` 对应的商品身份和现有项目上架关系。下列唯一范围同时用于目录分组和反向查找。场次票档是最小可售单元；平台 SKU 表示稳定票档，一张 SKU 可跨场次销售。

| 拟新增表 | 行粒度与唯一键 | 字段及对外映射 |
|---|---|---|
| `sc_scenic_site` | 一个景区；唯一 `scenic_code` | 对应 `project_id`，维护名称、图片、城市、地址、介绍、须知、销售起止和展示价格文案。`price_min`、`price_info` 按接口字符串输出。 |
| `sc_scenic_product` | 一个景区的一款门票；唯一 `(site_id, repertoire_code)` | 关联 `platform_spu_id`，维护门票名称、图片、说明、须知、起止时间、`use_mode`、`ticket_mode`。 |
| `sc_scenic_session_price` | 一款门票下一个场次的一档价格；唯一 `(product_id, session_code, price_code)` | 关联 `platform_sku_id`，存业务日期、场次名称及起止时间、场次备注、票档名称、`unit_price_cents`、`total` 和发布状态。同场次多票档发布时校验场次元数据一致。`total` 表示该档总票数。 |

读取时按外部标识分组，先以授权可售叶子裁剪整棵树，不按名称合并不同票档。按景区、门票、日期、场次开始时间及稳定编码排序。变价只影响新的锁票；已锁订单查单从订单快照取价。首次发布以可验证的电子票目录作为联调输入，供应商采集方式与无二维码票种在具体接入时设计。

## 3. 总单承担永久身份，场景保存三类交易事实

使用供应链独立 MySQL、Liquibase 与 `supplyChainTransactionManager`。沿用现有 BIGINT 内部主键、整数分和无物理外键约定。订单外部字符串按真实编码保存，不能转换为数值而丢失前导零。

| 存储 | 关键字段、约束及写入时机 |
|---|---|
| `sc_supply_chain_order`（已有） | `order_type`、`detail_type` 增加景区取值，`project_id`、`buyer_id` 来自认证，`buyer_order_no` 为 `pay_order_no`。写现有 `quantity`、`sales_unit_price_cents`、`product_subtotal_cents` 和 `user_payable_amount_cents`。沿用先插总单、同事务插详情并回填 `detail_id` 的约定。游客不充当 `buyer_user_id`。 |
| `sc_scenic_order` | 唯一 `order_id`；保存景区、门票、场次、票档的编码快照，业务状态、锁定凭据、锁期（有权威值才写）、支付通知时间、订单级取票码密文。景区请求指纹独立于 CARD 无用户指纹。以带密钥摘要覆盖商品组合、数量、总额和按票提交的实名信息；同外单换人视为异参。 |
| `sc_scenic_ticket` | 唯一 `(order_id, ticket_seq)`，首次锁票按输入顺序分配逐票序号；每行保存该张票所需的加密游客资料。出票结果按原逐票关联写稳定票 ID、二维码密文或受控引用、逐票状态。只对已出票行输出协议票 ID。回放沿用同一票 ID。 |
| `sc_scenic_operation` | 唯一 `(order_id, action)`、唯一 `request_no`。动作取锁定、释放、出票三类；记录处理状态、上游关联号、明确拒绝原因或结果未知原因。每个业务动作只有一个稳定请求号，恢复时按它核实。 |

**迁移要点。** 现有 `052-standard-order-project-key.sql` 将非 CARD 总单放入 `legacy_buyer_key`。新增变更集为 `SCENIC_TICKET` 单独生成项目加外单号唯一键，并将其排除在旧采购商保留键之外，保留 CARD 项目键及历史行的计算规则。同步扩展总单类型、详情类型的适用 CHECK。迁移前核对实际列长、排序规则与生成列索引；在带历史样本的真实 MySQL 上验证同项目重复、跨项目同号、跨场景同号及存量唯一性。已有 `buyer_settlement_amount` 为非空的采购结算金额。Q3 会影响正式总单写入，不能用游客票款或零占位。联调夹具须显式提供测试结算额。

## 4. 同步出票的事务和重放

`application.facade` 编排外呼，不访问 Mapper。`border.scenicticket` 的应用服务通过短事务认领动作和提交结果，公共订单状态交给景区 `OrderSummaryPolicy`。同步表示央视频请求等待最终结果；供应商网络调用在数据库事务之外执行。

| 动作 | 第一个本地事务 | 提交后外呼 | 结果事务及重放 |
|---|---|---|---|
| 锁票 | 新建总单、详情、逐票资料和唯一锁票动作。并发插入冲突后结束失败事务，再读取获胜记录比较指纹。 | 按稳定请求号锁定指定商品组合和数量。 | 确认锁定后置已锁票，保存上游锁定凭据，返回原总单号。重放时即使目录已改价也按原结果处理，已取消原单不能重新占票。 |
| 解锁 | 条件更新 `已锁票 → 释放中` 并登记释放动作。 | 以原锁定凭据释放。 | 确认释放后置已取消并更新总单；遇到已支付、正在出票或已出票时返回状态冲突。 |
| 支付通知 | 条件更新 `已锁票 → 出票中`，保存已支付事实并登记唯一出票动作；与解锁竞争同一行。 | 同步按原锁定凭据出票。 | 校验返回票与请求逐张对应、票 ID 无重复、张数齐全、取票码及该票种交付字段齐备。在一个事务写票码、所有票券、已出票状态、公共总单和操作成功，提交后应答。已出票重放成功，进行中不再发起第二次出票。 |

**结果不明时。** 若外呼超时、仅取得部分票券，或供应商成功后本地结果事务失败，保留原操作和已支付事实，不返回出票成功。重入通过出站查询取得同一外部订单的权威结果，仍无法核实则保留待处理状态。明确拒绝与结果未知分别记录；已确认支付的订单不得回退到可解锁状态。锁期和迟到支付处置待 Q4，接口失败码和平台重试节奏待 Q8。恢复使用已有任务设施，不为正常同步出票增设消息队列。

**公共状态与对外状态。** 锁票中、已锁票、释放中、出票中投影为公共 `PROCESSING`；全单出票成功为 `SUCCEEDED`，确认取消为 `CANCELLED`，明确终局失败为 `FAILED`，需要人工核实为 `MANUAL`。公共状态服务于履约；已出票后的使用情况由逐票事实生成央视频状态。全部未使用返回订单整数 `3`，全部已核销 `5`，全部已退款 `6`，未使用与已核销并存 `7`，未使用与已退票并存 `8`。同时有核销和退票时按 Q7 确认后实现。单票 `ticket_status` 用字符串 `"1"`、`"2"`、`"3"`，与订单状态类型分开。

## 5. 首期唯一的供应商扩展接口

建议定义一个景区票务出站接口，正常锁票、解锁、出票各调用一次。仅将供应商可确认的事实传回场景，不向其传递央视频 DTO、内部 Mapper 或项目密钥。

| 操作 | 必要输入 | 成功结果 |
|---|---|---|
| `lock` | 原订单标识、动作请求号、可售组合、数量、逐票关联及所需实名资料 | 全量锁定确认、外部订单或锁定凭据，可选权威到期时间 |
| `release` | 原锁定凭据、释放请求号 | 原锁定已释放 |
| `issue` | 原锁定凭据、出票请求号、逐票关联 | 订单取票码、逐张关联与稳定票 ID、票种要求的交付凭证 |
| `query` | 稳定动作请求号及已有外部关联号 | 原动作是否生效、已确认的锁定或逐票结果；无法判定时明确返回未知 |

首期只在测试环境实现可控制成功、拒绝、暂停和结果未知的适配器。选定供应商后，重点验证其能否按原请求查证，以及能否在央视频通知等待时限内完成整单出票。实际时限通过联调取得；超时不改变成功条件。

## 6. 实施与验收门禁

| 阶段 | 建议验证入口 | 可判定的结果 |
|---|---|---|
| 目录和协议 | HTTP ContractTest，含网关路由与央视频响应序列化 | 同名不同编码不合并；同项目可见 SKU 才出现在目录；五种方法、路径、嵌套字段与类型匹配 ApiPost。缺 `price_id` 或 `quantity` 被拒绝。 |
| 锁票与实名 | 服务 Test + MySQL IntegrationTest | 两张 6000 分票须两份游客资料、12000 分；少一人、半分或少一分均拒绝。同键同参并发只产生一套订单、一个锁票动作；换人重放冲突。 |
| 支付与释放 | 真实 MySQL 双连接、可阻塞测试适配器 | 释放与支付只有一方获执行权。两张仅出一张、出票超时、本地结果回滚均不得成功。上游已出票但响应丢失，查原单恢复后只交付原两张。 |
| 支付成功后查单 | 通过五接口正常入口联调 | 支付成功返回时新连接立即查得订单整数 `3`、取票码和两张状态字符串 `"1"` 的票；重放支付不改变票 ID；跨项目及混用双号不得读取。 |
| 架构与升级 | `SupplyChainModuleArchitectureTest`、`supply-chain-integration`、适用逻辑与契约测试 | Facade 不访问 DAL，场景不写账户表，升级后原 CARD、INSTORE、O2O 唯一约束与状态行为保留。 |

**评审边界。** Q1 决定期票和首期票种；Q3 决定真实采购结算额；Q4 决定锁期与迟到支付；Q6、Q8 决定公网认证和错误响应；Q7 决定核销、退款混合状态；Q9 决定实机环境。这些事项的接口字段与 PDF 出处统一维护在[整体设计 §8](2026-11-25-yangshipin-scenic-ticket-design.md#8-待确认事项清单)。本稿中的验收用例是实施要求，真实联调结果随后登记到[集成测试记录](../../集成测试.md)。

## 7. 本地实现补充（2026-11-25）

| 项目 | 已落地边界 |
| --- | --- |
| 数据 | 新增 `074-yangshipin-scenic-ticket`，三张目录表及 `sc_scenic_order`、`sc_scenic_ticket`、`sc_scenic_operation`；`scenic_project_key` 独立承担 `(project_id,pay_order_no)` 永久键，CARD 与其他场景保留原键。逐票保存 `ticket_mode` 快照，电子票二维码密文必填。 |
| 目录 | `tradecore.catalog.scenic` 从有效 PLT、BPD、启用 SKU 和已发布项目结算版本裁剪票档，再构建稳定编码树。锁票沿用同一 `ScenicCatalogService`；历史订单只读冻结快照。项目结算金额使用已发布 B 端结算单价，不执行资金扣减。 |
| 交易 | `ScenicTicketOrderCreationCoordinator` 事务外取号，`ScenicTicketLifecycle` 原子建单、CAS 竞争及提交结果；`YangshipinScenicTicketFacade` 在事务外调用 SPI。锁票/释放/出票异常和部分票券均为待核实，不换号重发；迟到支付显式提交人工处置后返回冲突。 |
| 协议 | `interfaceapi.open.yangshipin` 提供 `/open-api/yangshipin/v1` 下五个接口和 `status/message/data` 信封。央视频精确路由与既有路由统一维护在主配置唯一 `spring.cloud.gateway.server.webflux.routes` 列表，通过 `aifuli.gateway.yangshipin.routes.enabled` 控制，默认关闭；不得从导入文件再次声明同名数组，避免覆盖既有网关路由。Q8 未定的 HTTP/业务码集中由协议 Advice 映射。 |
| 认证 | `YangshipinAuthProperties.enabled` 默认 `false`，无匿名生产回退。`YangshipinCandidateSigner` 只实现候选 PDF 原文 MD5 规则，固定读取 CURRENT 密钥。**2026-11-27 鉴权决定后的配套改造尚未实施**：目标态为不校验 `signature`、`timestamp`，仅以 `app_id` 识别项目并校验 `SCENIC_TICKET` 能力；改造前代码仍按 MD5 验签，不带签名的请求返回 `401`。改造时须保留「未配置来源限制则入口保持关闭」，并同步调整 `YangshipinAuthFilter`、`YangshipinAuthConfigurationTest`、`YangshipinCandidateSignerTest` 与对外说明书。 |
| 供应商 | `ScenicTicketSupplier` 是 lock/release/issue/query 的唯一强类型 SPI，生产代码无模拟实现，未配置时明确拒绝交易。可控适配器只存在于 `src/test`。身份证票/纸质票无二维码时仍拒绝出票结果，不虚构 `code_image`。 |

实际测试见 `ScenicTicketFlowIntegrationTest`、`ScenicTicketMigrationIntegrationTest`、`YangshipinProtocolContractTest`、`YangshipinScenicRouteContractTest` 和 `YangshipinScenicTicketFacadeTest`。真实供应商、双方签名向量、公开环境、真实核销/退款和实机联调尚未执行。
