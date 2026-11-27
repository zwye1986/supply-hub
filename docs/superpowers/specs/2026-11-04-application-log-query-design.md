# 供应链中台 ELK 应用日志查询详细设计

> 日期：2026-11-04。
>
> 状态：用户已同意原生页面 + infra 只读查询方向，并要求按独立评估修订设计；本文为修订评审稿，尚未实现、测试或部署，本轮不改代码。
>
> 目标前端：`/Users/mac/codespace/supplychainhubweb`。后端：本仓 `infra-server`；不在供应链领域内建设全平台日志服务。
>
> 依据：`2026-10-04-logging-standardization-spec.md` §4～§8、`2026-10-04-elk-logging-integration-design.md`、`2026-11-03-elk-test-runtime-enablement-design.md` §8、`2026-09-03-supply-chain-admin-rbac-design.md` §3、§8，以及用户提供的 Codex 会话。
>
> 本次修订依据：[ELK 中台日志查询方案独立评估](https://ampcode.com/artifacts/elk-2026-11-04-63d3f21c-50af-4e8c-a44a-747b33801d91)；处理决策见 §15，接口及边界以本文为准。

## 1. 目标、非目标与事实基线

### 1.1 目标

面向内部研发、运维和明确授权的平台管理人员，在供应链中台提供按时间、应用、级别、traceId 和消息关键词检索应用日志的页面，支持详情与同编号跨应用关联。

复用 Logback → Logstash → Elasticsearch 采集链路；前端走中台登录、网关和 infra 管理端接口，不直连 ES/Kibana。不复制日志到业务库，不改变业务事务、现有日志级别或专用报文采集范围。

### 1.2 非目标

- 不嵌入 Kibana、不建设 APM/Span 瀑布图；Kibana 保留独立运维用途。
- 不开放给供应商、分销商、项目客户或普通租户管理员；不以日志构建业务事实或审计替代品。
- 不做导出、自动轮询、仪表盘、告警和耗时/成功率统计。
- 不同步实施全系统 encoder/mapping、Agent 编号、Timer/Outbox 治理。
- 不增加订单号、来源编号等尚未统一编码字段的强类型筛选，不解析中文消息建立长期字段契约。
- 不修改共享 RBAC 的跨租户规则；本功能在自身入口额外收紧。

### 1.3 已知事实与验证边界

2026-11-03 会话末尾及运行配置设计 §8 记录：五服务启用采集，09:10 UTC 快照收到 653 条真实日志；限定真实 HTTP/Feign 样例在 ES 顶层 traceId 一致。Kibana API 和数据视图已核验，浏览器未验。

首期允许应用为 `gateway-server`、`system-server`、`infra-server`、`member-server`、`supply-chain-server`。movie 暂缓；aifuli 聚合与 taobao-flash 未运行不计实机完成；member WUSHENG 专用报文继续仅写本地。

当前 encoder 输出 `@timestamp`、`app_name`、`env`、`level`、`thread`、`logger`、`line`、`traceId`、`message`、`stack_trace`。模板仅含分片、副本、ILM，无显式 mapping。`env` 源于 active profiles，不能据此宣称安全环境隔离。

本次仅阅读代码与历史证据；未重新连接远端。历史计数和健康不是上线时持续采集保证。

## 2. 方案决策与模块边界

| 决策 | 约定与理由 |
| --- | --- |
| 原生 Vue 页面 | 复用 Vue 3、Element Plus、现有 Axios、动态菜单；不引入 Kibana 登录与嵌入耦合 |
| infra 承接查询 | 全平台诊断归基础设施，不增加 supply-chain-server 的 RPC、业务库或事务依赖 |
| 现有网关路由 | 使用 `/admin-api/infra/**`，不新增通配转发 ES 的路由 |
| 固定 ES REST 操作 | 使用已有 Spring Web/Jackson 能力，通过专用 Spring RestClient 执行受控 REST；不引入 Spring Data ES、仓储模型或新的通用查询平台 |
| Redis 受控查询会话 | infra 已依赖 Redis/Redisson；共享短期元数据，支持多实例、顺序翻页及 PIT ID 更新，不保存日志正文 |
| 向前加载 | 采用 PIT + search_after；首期仅“加载更多”，不实现任意跳页、反向分页及全量 count |
| 两层授权 | 受控内部身份 + 既有功能权限；禁止代访租户，防止 `@ss` 跨租户捷径放行 |
| 菜单独立 | 日志页不挂在 permission 为 `supply-chain:admin` 的供应链根目录下，避免现有子树超集展开赋予日志能力 |

数据路径：浏览器 → Gateway → infra Controller → 查询服务（授权、会话、限额）→ ES 客户端 → 许可字段响应。采集路径不变；Redis 仅存查询元数据，不是日志权威存储。

实现集中在 infra 的 `controller/admin/logger`、`service/logger` 和 `framework/logger`，沿用现有分层；ES 客户端负责协议/响应边界，查询服务负责业务契约与授权上下文。不得创建通用 DSL 转发接口。供应链不访问 infra/system/member 表，也不注册新 Feign。

## 3. 身份、权限与菜单

### 3.1 必须同时成立的授权条件

每个入口在访问 ES、Redis 会话前校验：

1. 现有 token 认证成功，`LoginUser.userType` 为已有 `ADMIN` 枚举。
2. `LoginUser.tenantId` 与 `LoginUser.id` 命中部署端配置的 `allowed-principals` 成对名单。默认空，空时拒绝全部访问；不按用户名、userId=1 或硬编码“平台租户=1”猜身份。名单是内部身份额外边界，不替代 RBAC。
3. `visitTenantId` 为空或等于登录租户；`SecurityFrameworkUtils.skipPermissionCheck()` 必须为 false；有效租户上下文与登录租户一致。收到原始代访头时也拒绝不相等值，不以客户端头构造名单身份。
4. `@ss.hasPermission(...)` 通过；detail 同时需要 query 和 detail。超管仍受第 1～3 项约束，不因通用超管放行获得全平台日志。

每个映射方法保留显式 `@PreAuthorize`，由 infra 专用授权 Bean 组合上述条件，不修改共享 SecurityFrameworkService。登录及租户上下文必须来自现有可信认证链；名单未配置、权限 RPC 异常、Redis 不可用均失败关闭。

普通权限结果仍受现有一分钟缓存影响，不能宣称角色撤权即时生效。名单/功能开关的配置更新在当前进程生效后立即阻止新请求；既有 PIT 最迟依 §6 过期。首期不另建身份中心或数据库授权表。

### 3.2 权限与菜单契约

| 对象 | 标识/取值 |
| --- | --- |
| 页面/检索权限 | `infra:application-log:query` |
| 完整详情权限 | `infra:application-log:detail`，与 query 同时满足 |
| options/search/close | query + 内部身份条件 |
| detail | query + detail + 内部身份条件 |
| 页面路由/组件名 | `/infra/application-log` / `InfraApplicationLog` |
| 前端组件 | `infra/applicationLog/index` |
| 菜单缓存 | `keep_alive=false`，离开销毁查询状态 |

部署 SQL 位于 `script/deploy`，仅对 system 数据源执行；按已有幂等模式登记独立“系统监控 → 应用日志”及详情按钮，父目录不携带 `supply-chain:admin`。目标环境若没有唯一监控目录，则创建专用独立目录，不靠 `MIN(id)` 静默消解重复目录。

`application_code` 仅沿用菜单兼容元数据，不能当作路由或 API 授权凭证。既有动态菜单已合并全部应用授权。SQL 不预授予普通角色、不更新既有角色整棵菜单；角色授权与内部名单由部署负责人逐人审阅。名单不包含秘密但不通过 options 暴露。

## 4. 前端交互与字段

### 4.1 首次查询与筛选

- 菜单点击后先取 options；无权限不发 search；功能关闭显示不可用。
- 默认最近 15 分钟、`supply-chain-server`、所有级别、倒序；默认应用不在授权集合时选第一个允许应用。允许显式选择全部授权应用。
- 时间展示固定 Asia/Shanghai，首次查询把相对时间冻结成绝对时间；请求使用带时区 ISO-8601，服务端转 Instant，范围为 `[from,to)`。
- 用户可筛选应用、级别、traceId、消息关键词。traceId 去首尾空白后精确匹配，不假定一定为 32 位 UUID，不生成或修正用户编号。
- 关键词对 message 使用 `match_phrase`，不解释 Lucene/KQL、不支持任意子串和通配；token 分析后零词项按无命中处理。订单号仅有文本定位可能性，不保证精确命中。
- 多应用内部 OR、多级别内部 OR，不同筛选项之间 AND。空 apps 表示全部允许应用；空 levels 表示不限级别；非法应用拒绝，不悄悄忽略。

### 4.2 列表、详情与关联

列表显示时间、应用、环境、级别、traceId、消息摘要、详情按钮。空 traceId 显示“无”，禁用关联操作；不虚构编号。列表不显示完整堆栈，不提供总条数和页码。

详情抽屉按需请求，显示许可字段；message 与 stack_trace 使用纯文本保留换行，禁止 `v-html`。允许复制实际 traceId/文本，不执行日志中的 HTML、链接或脚本。摘要和详情都明确标记截断；无 detail 权限只允许看摘要。

点击 traceId 创建新的关联查询：保留绝对时间范围，应用改为全部允许应用、清除关键词与级别、按时间正序。标题为“关联日志”，不承诺完整调用链、业务成功或因果排序；用户可显式扩大时间范围。首期不增加其它业务页入口；仅对应用日志请求显式启用 §4.4 的安全错误契约，不改变其它请求的默认 Axios 行为。

### 4.3 页面生命周期

仅向前加载更多；累计最多 1,000 条后提示缩小范围，不继续追加。手动刷新创建新快照，清空旧列表；更换条件先结束旧会话。页面离开/组件卸载尽力调用 close，异常断开靠 TTL 回收；不使用需附 token 的 URL beacon。

每个页面同时只允许一个 search/detail 请求，按钮加载中不可重复提交；使用请求序号丢弃旧响应，旧请求结果不得覆盖新条件。请求中断并不代表服务器已回滚查询，网络失败后不重试消费旧 cursor，提示刷新查询。

页面显示服务端返回的快照空闲到期时间与绝对截止时间；本地倒计时只用于提示，最终以服务端鉴权与过期判断为准。过期时保留已加载文本和筛选条件，清空失效引用、禁用加载更多及详情请求，并提示“快照已过期，重新查询以继续”。不为阅读续租，不增加心跳或自动刷新；用户阅读超过120秒后失去详情能力是明确的首期取舍。详情请求续期后的到期时间也须同步到页面，见 §5.1。

所有响应 `Cache-Control: no-store`；不将日志、cursor、查询关键词写入 URL、localStorage、tags-view 持久缓存。首期不提供分享链接，避免通过地址泄露诊断信息。

### 4.4 局部安全错误契约

现有 `src/config/axios/service.ts` 对普通非0/200业务码最终拒绝字符串 `error`；`postOriginal` 同样经过该拦截器，不能保留业务错误码。仅靠现有弹窗无法实现 §9 的不同状态转换。

在现有 Axios 请求配置中增加显式 `applicationLogSafeErrors` 选项，仅由应用日志 API 封装启用。响应拦截器在通用业务错误通知/字符串转换之前处理该选项，复用认证与正常刷新机制，不复制一套登录客户端；未选择该选项的接口、既有 `frequencySafeErrors` 均保持现状，不借用限频操作的错误语义。

| 字段 | 契约 |
| --- | --- |
| kind | `business`：可识别的业务/鉴权/参数拒绝；`uncertain`：网络、超时、取消、未知码或协议不完整，不能断言服务端是否推进会话 |
| code | 仅可信 CommonResult 中 §9 登记码及既有401/403/400；uncertain不透传未知业务码 |
| message | 前端按已知码映射的安全提示；uncertain使用固定提示，不直接展示网关HTML、ES正文或未知异常message |
| traceId | 可选，当前查询HTTP响应的追踪号；缺失不伪造，不使用待查traceId替代 |

只接受结构完整且显式 `code=0` 的成功结果；不能沿用通用分支对缺省code或200的兼容作为本接口成功依据。错误对象不保留原始 response、Axios config、request、body、cause或stack，由页面统一呈现，避免重复全局弹窗。HTTP非2xx仅在满足已知安全响应结构时归为business，否则为uncertain。

401只在认证拒绝且尚未进入会话操作的契约下复用一次正常刷新回放；回放仍保留该选项，再次401终止并按既有方式处理登录失效。不能将ES鉴权失败映射成登录401。刷新失败、网络中断、未知结果或业务超时不自动重发search/detail，也不自动消费旧cursor；页面保留已加载文本但清空引用，要求重新查询。BUSY仅允许表达尚未消费cursor的前置拒绝，因此可保留cursor供手动重试，见 §6.1、§9。

## 5. HTTP 与 DTO 契约

Controller 基路径 `/infra/application-log`；外部路径带已有 `/admin-api` 前缀。统一使用现有 `CommonResult`，成功 `code=0`，不以 HTTP200 判断业务成功；不套用需要 total 的 `PageResult`。

| HTTP/路径 | 请求 | data |
| --- | --- | --- |
| GET `/options` | 无查询参数 | enabled、environment、apps、levels、limits、coverageNote |
| POST `/search` 首次 | query 对象，cursor 缺省 | 搜索结果 |
| POST `/search` 续查 | 仅 cursor；query 必须缺省 | 搜索结果 |
| POST `/detail` | documentRef | 详情 |
| POST `/close` | sessionRef | closed=true；当前用户已关闭/过期也成功 |

### 5.1 请求与响应字段

query：`from`、`to`（必填）、`apps`、`levels`（可空）、`traceId`、`keyword`（可空）、`pageSize`（默认50）、`direction`（枚举 ASC/DESC，默认DESC）。客户端不能传 env/index/url/DSL/PIT/sort tuple。query 和 cursor 必须恰好提供一个，未知字段拒绝。

搜索结果：`items`、`hasMore`、`nextCursor`（无后续则 null）、`sessionRef`、`snapshotExpiresAt`、`sessionDeadlineAt`。不返回 total/索引名/PIT ID。

另返回 `resultLimitReached`：达到本会话1,000条上限时为true，此时 `hasMore=false`、`nextCursor=null`，页面提示“达到展示上限，请缩小范围”，不谎称ES没有更多数据。空结果没有活跃会话，sessionRef及两项过期时间为null。

item：`timestamp`、`appName`、`environment`、`level`、`traceId`、`logger`、`messagePreview`、`messageTruncated`、`documentRef`。列表ES响应仅选择所需基础字段，不返回stack_trace，详情才请求该字段；这不保证ES内部不加载/解析包含堆栈的完整_source。无 detail 权限则 documentRef=null。不向浏览器透传原始 `_source`。

详情：上述事件身份字段加 `thread`、`line`、`message`、`stackTrace`、`messageTruncated`、`stackTraceTruncated`，以及续期后的 `snapshotExpiresAt`、`sessionDeadlineAt`。line 按当前编码为字符串，缺失保持 null；不补造数字。字段名从 ES 映射到明确 DTO；不改变既有 encoder。

上限按 Unicode code point 截断：messagePreview 1,000、详情 message 16,000、stackTrace 64,000、其余展示字符串各 512；保留原有 traceId 长度支持至 256，超长编号不能通过摘要截断值发起错误关联。缺失字段不补 0 或字符串“null”。

DTO截断是展示约束，不是ES按字符读取的能力。当前没有独立存储的摘要字段，source filtering仍可能要求ES加载解析完整source；8 MiB限额约束客户端读取的解压后响应字节，不保证ES自身内存或磁盘开销。单条message或详情堆栈也可能使pageSize=1的响应超限，首期明确失败且不返回部分JSON，不悄悄跳过该事件、不用脚本截断规避限额，不承诺任意大日志可读；页面提示“减少条数可能有帮助，单条过大仍不可读取，请联系运维按既有权限排查”。摘要字段或采集端体积治理另行设计。

### 5.2 查询约束

| 条件 | 初始设计值 |
| --- | --- |
| 默认/最大 pageSize | 50 / 200 |
| 无 traceId 时间跨度 | 最大24小时 |
| 有精确 traceId 时间跨度 | 最大30天，不承诺实际留存30天 |
| traceId / keyword | 各最多256 code points；拒绝控制字符 |
| 请求体 | 最大16 KiB，包括畸形/未知字段请求；在全量缓存前执行，见§5.3 |
| ES 查询 timeout | 最多5秒，且不得超过整次请求剩余预算 |
| 连接/单次响应超时 | 最多2秒 / 8秒；均受§5.4剩余预算约束，不逐调用重置总预算 |
| ES 响应读取上限 | 单次8 MiB解压后字节，流式限读，超限终止，不仅在反序列化后截断 |
| 首次search / 续查与detail总预算 | 20秒 / 10秒，计时起点和阶段见§5.4 |
| options / close总预算 | 各5秒，close包括最多1秒的尽力清理 |
| 单次查询索引 / 主分片总数 | 各最多160，按选中应用的全部现存候选索引计算，超限不开PIT |
| 单用户进行中请求 | search/detail 合计最多2个 |
| 单进程进行中 ES 操作 | 最多8个；不排队，超限立即繁忙 |
| 同部署环境进行中 ES 操作 | 跨infra实例合计最多8个，Redis原子短租约；清理也计入，不因扩容放大 |
| 用户频率 | search/detail 合计固定窗口10秒最多20次 |
| 用户会话配额 | 最多2个，包括PIT未确认关闭的冷却占位 |
| 每部署环境会话总额 | 最多10个，包含冷却占位；由初稿100下调，按Redis租约原子计数 |

这些是首期保护值，不是现有性能实测结论；压测可调低，调高须记录证据和设计修订。160允许五个单主分片应用约一个月的日索引加少量边界余量，但不承诺ILM一定只留这些索引；实际超过就拒绝，不截取前160个。160主分片×10会话的1,600是保守的会话—分片组合预算，不是已测上下文数或安全容量证明；上线仍须验证文件句柄、磁盘、heap、打开上下文和查询延迟。

options/close 合计每用户每10秒最多40次，不占search/detail用户请求配额；close访问ES仍占ES操作配额，无法立即取得则仅失效引用并依§6.1回收。所有限制的key均绑定可信身份/部署环境，禁止由查询关键词创建无限永久桶。单用户并发、频率和环境ES并发通过Redis原子短租约跨实例限制，进程ES并发用本地信号量；正常结束释放，结果未知的资源保留保守租期，不把Redis失效或调用方取消当作ES已终止。ES操作租约不得早于单次完整调用的硬超时及清理余量到期，详情见§5.4；不能用8秒socket空闲超时冒充总调用上限。

### 5.3 请求体在全量缓存前限读

现有 `CacheRequestBodyFilter` 位于认证之前，构造 `CacheRequestBodyWrapper` 时已读取JSON正文；DTO长度校验、Controller鉴权及用户级限流都太晚，不能作为入口体积保护。

在infra注册仅匹配§8.1根路径及子路径的早期限读Filter，顺序在现有trace入口之后、`REQUEST_BODY_CACHE_FILTER`之前；聚合aifuli包含infra时同样有效。不得要求所有进程重写缓存。Filter最多读取16 KiB+1字节用于判定，超限立即返回固定安全的参数400结果、不继续消费剩余正文；合法正文用有界可重读请求交给既有链，之后的缓存最多再次复制16 KiB。

- 已知Content-Length超过限制可提前拒绝；其余请求仍按实际字节限读，不信任声明长度，覆盖无长度头和chunked。限制针对该路径所有方法及content type，不只处理可成功绑定的JSON。
- 本功能不接收压缩或API加密请求正文；发现非identity的Content-Encoding或现有API加密标记时在缓存/解密前安全拒绝，避免解压或解密后绕过大小边界。普通API不受此限制。
- Gateway日志保护分支保持原流透传；体积保护由infra早期入口兜底，经过Gateway和直连infra都必须验证。部署侧请求读取期限须与§5.4配合，不能把有界字节数当作慢速上传时间上限。
- 早期拒绝不经过Controller，须自行保持CommonResult安全错误、单值trace-id和no-store，不记录原始URL子路径、query/body或异常内容；鉴权失败、404/405同样遵循§8。不得为了诊断重新读取正文。

### 5.4 整次请求deadline与阶段预算

总预算从infra本功能早期Filter收到请求头时以单调时钟建立，覆盖限读、认证/权限、Redis/锁、索引解析、mapping/field_caps、开PIT、搜索、状态提交和DTO构造。限读及判定首次/续查的阶段最多3秒且受总预算限制，避免等正文到达后才发现续查10秒早已耗尽。`search`在解析前按首次查询20秒设上限；识别出cursor后将截止收紧为原起点后10秒，不能从解析完成时重新计时。options/close为5秒，detail为10秒。无状态早期拒绝也受此预算约束。

| 阶段 | 上限与处理 |
| --- | --- |
| 认证/权限、Redis、限读及所有前置步骤 | 共用整次deadline；每次阻塞IO必须可在剩余预算内终止，分布式锁不排队 |
| ES REST单次尝试 | 完整调用墙钟上限8秒（含连接、全部响应读取），连接最多2秒；再取整次剩余预算的较小值，search timeout最多5秒 |
| 状态提交与结果构造 | 预留至少1秒；不足以完成下一阶段时不再开PIT或搜索，禁止成功返回未提交会话的位置 |
| 故障清理 | search/detail失败后可另用最多1秒尽力关闭已知PIT；close的清理则包含在自身5秒内。不循环重试、不延长主流程或创建无界清理队列 |

所有出站步骤开始前和返回后复查剩余预算；不得只检查阶段起点、不得把socket读空闲超时当完整响应截止，也不得只超时Future而让底层IO无限运行。既有认证与权限RPC、请求读取、Redis客户端若无法在该路径落实剩余预算及取消/迟到结果隔离，必须先补对应受影响适配设计并通过验证，本功能保持关闭；不能只宣称“20秒deadline”就满足门禁，也不擅自调大共享RPC全局超时。

Redis状态提交或ES结果在截止后到达时不返回成功、不沿旧cursor继续；引用失效、已知PIT尽力关闭，未知结果进入§6.1的冷却占位。请求取消遵循同一规则。分布式锁/并发租约覆盖对应操作的硬截止及1秒清理余量，不能在仍可能写入会话状态时提前释放并接纳下一写者。

该路径目标预算为浏览器30秒 > Gateway整次转发25秒 > infra最长20秒＋最多1秒失败清理，余量留给网络与响应编码传输；这些是待验证配置要求，不声称当前Gateway已配置25秒。边缘代理、Gateway、Servlet读取限制和权限RPC须纳入实机验证；任何一层更短都须先调整本功能预算/配置并记录，不能用“网关大于8秒”替代整链路预算。客户端30秒不是日志查询成功SLA。

## 6. 查询会话、PIT 与详情

### 6.1 会话存储与生命周期

复用 infra 已有 Redis/Redisson。会话命名空间包含部署环境和本功能前缀，随机标识使用安全随机数至少128位；客户端仅持不透明引用。记录登录租户/userType/userId、规范化 query、配置版本、具体索引集合、字段映射、最新 PIT ID、下一位置 sort tuple、游标代次、截止时间及该会话已发放的受限文档引用。不得保存 token、日志正文或堆栈。

规范化query仍可能含关键词和待查traceId，不因称为“元数据”就视为公开信息；仅infra受限Redis连接可读写该命名空间，不通过管理接口列出内容，不进入日志/诊断转储，不建立长期查询历史。Redis既有AOF/RDB/备份可能保留TTL前的数据，TTL不等于物理擦除；启用前须由部署负责人确认现有存储权限与备份留存可接受，不擅自改变共享Redis持久化策略。

PIT keep_alive最多120秒，发送时取120秒与绝对截止剩余时间的较小值；会话空闲期限不超过该值，最长生命周期10分钟，最多加载1,000条。到期时间保守地从本次ES请求发出时计算，不能从响应到达时额外续120秒；成功search/detail保存最新PIT并返回更新后的两项到期时间。documentRef 与 sessionRef 同寿命，绑定原用户及原事件位置，不是可转交的 ES 读取凭证。

新建顺序：验证身份/参数/限额 → 原子保留会话名额 → 按§7.1固定全部候选索引、主分片数和映射并检查上限 → 开PIT → search → 保存最新PIT/结果位置 → 返回。每个ES操作另占环境与进程并发配额，全流程受§5.4约束。开PIT之前失败可立即释放会话名额；一旦请求发出，按下述确认/冷却规则释放，不能对结果未知的开PIT立即退还名额并反复重开。

续查对会话使用有界非阻塞分布式锁；同一会话并发操作返回繁忙。cursor 含受控代次，成功后旧代次失效；旧 cursor 重放返回过期，不重复执行。成功响应丢失时客户端重新查询，不实现结果正文缓存或透明重放。

详情、续查、close 均串行保护同一会话，接收 ES 返回的最新 PIT ID 后保存；Redis 更新失败不返回查询结果，尽力关 PIT。Redis 不可用不降级到无状态裸 PIT。多实例共用元数据，无需依赖粘性路由。

会话配置版本包含端点、环境、应用范围和认证配置的非秘密版本号；与当前配置不一致时拒绝续查及详情。close仍可使引用失效，但ES清理受§7.2端点生命周期限制。除在进入ES前已确定未消费cursor的BUSY拒绝外，ES超时、分片失败或状态提交不确定均使会话失效、尽力关闭PIT；ES已经执行后出现的资源/Redis故障返回TIMEOUT或UNAVAILABLE，不能伪装成可重试旧cursor的BUSY。状态提交须原子核对当前代次、失效标记、锁所有权及截止；过期持有者不能在close或新代次之后复活会话。

close 幂等，重新校验身份和会话归属，原子使引用失效，再尽力关闭PIT；只有引用失效已提交才返回closed=true，不能把Redis失败当作关闭成功。closed=true不承诺ES资源已立即释放。已经不存在的随机引用对当前用户返回closed=true，不泄露他人会话是否存在；仍存活但属于他人的引用返回403。不能关闭任意客户端PIT。

会话名额与引用可用性分开：PIT明确未创建、明确已不存在或关闭确认成功时释放名额；否则转为不可查询的冷却占位，保留至最后一次可能建立/续期的ES请求硬截止＋该次keep_alive＋2秒安全余量。发送开PIT或续期请求前先原子延长该占位，Redis写入失败就不发送，避免进程退出留下未计数PIT。冷却占位只留资源/归属/期限，不留query或文档引用；其存在也占用户2个、环境10个的配额，因此异常后立即刷新可能暂时繁忙，不保证瞬间重新查询。

用户可访问会话由Redis TTL失效，PIT由ES keep_alive兜底；冷却配额按其独立期限原子清除，不依赖Redis过期通知。客户端断连不证明ES立即停止，这些租期只是在所测服务端超时行为下的保守保护，不是集群资源硬隔离；必须用真实ES验证迟到结果及资源回收。若实际处理可越过此窗口、Redis配额状态丢失或无法确认回收，则暂停新查询并由部署负责人核对残留上下文后恢复，不能直接清空配额继续放量。停用功能后仍可由有权限的原用户失效旧引用，是否连接ES见§7.2。

### 6.2 排序与分页正确性

ES 使用 `track_total_hits=false`、`allow_partial_search_results=false`、sort `@timestamp + _shard_doc`，二者随 direction 同向。禁止依赖 `_id` 可排序假设。

每次 size=本批可返回条数+1；本批可返回条数取pageSize与会话剩余额度的较小值。只返回额度内事件，next search_after 使用**最后一条已返回事件**的完整 sort tuple，不使用多取的哨兵事件位置。同一毫秒跨分片事件不重不漏。初次为0条时关闭PIT并返回空结果；末页仍保留短期PIT供详情使用，但 nextCursor=null。无detail权限且不再翻页时可以立即结束会话，不创建无用途的详情资源。

收到 `timed_out=true`、分片失败或协议缺少必要 sort/PIT 信息时整次失败，不返回“部分成功”。刷新开启新PIT，新入库文档不混入旧快照。

### 6.3 详情不退回索引直读

只给已返回列表事件发放documentRef，服务端保存对应 `_index` 与 `_id`，不向浏览器暴露。详情在原PIT内追加原时间/环境/应用/筛选条件、`term _index` 和 `ids` 精确过滤，最多命中一条；跨索引同_id不会错读。命中0条返回“快照已失效或日志不可用”，不回退全索引 `_get`，也不允许浏览器提供index/id。

详情使用同一响应上限、超时和身份校验。`_shard_doc`仅用于排序游标，不当作可查询普通字段。实施时用真实ES8.17验证PIT内事件精确定位和最新PIT ID语义，不静默改成越过原快照的通用读取。

## 7. 索引、字段与 ES 客户端

### 7.1 固定索引和字段解析

端点固定服务端配置，不接收浏览器URL、索引前缀或认证参数；禁止重定向到其它主机。候选范围仅来自本次选中且允许的应用对应 `app-logs-<应用>-*`；空apps才表示全部允许应用。通过受限 `_resolve/index` 解析所有现存候选并固定具体索引名，再用受限settings读取 `index.number_of_shards` 检查§5.2上限；不得假设resolve响应含索引UUID，不得开放 `_cat/*` 通用代理。

首期只接受现有普通、开放、非隐藏日志索引；受限模式解析显式使用expand_wildcards=all以识别闭合/隐藏索引及alias/data stream，发现不受支持对象就明确失败，不静默忽略并声称完整。索引数超过160时不继续读取mapping，主分片合计超过160时不开PIT；返回§9范围过大，不能任选前160个。候选在后续元数据读取或开PIT时报告删除/不可用则整次失败；PIT创建关闭部分成功，核对分片结果，不重试扩大范围。元数据检查与开PIT不是原子操作，部署端不得在开放查询时原名重建索引或修改字段契约；此类维护先停查询，不宣称客户端检测了所有并发集群管理动作。

先读取受限模式的索引信息与 mapping/field_caps，核实 `@timestamp` 为 date；app_name/env/level/traceId 有可精确 term 查询的 keyword 字段；message 为可全文搜索的 text。优先已验证字段本体，否则使用已验证 `.keyword`，不默认假设子字段存在。校验 keyword.ignore_above 与用户输入长度；精确编号存在不可索引风险时明确报字段不支持，不降为模糊搜索。

仅当索引解析明确成功且没有任何匹配的候选时视为空；单个应用无索引不妨碍查询其它有索引应用，全部为空才返回空结果。权限错误、超时、集群不可达、开PIT阶段索引被删除不能伪装为空。某个候选索引必需字段缺失、冲突或映射不一致导致无法统一精确查询时整体拒绝该应用集合，提示“所选应用的历史日志字段不兼容，请减少应用或联系运维修复”；不返回内部索引名，不跳过冲突索引后声称结果完整。

本次明确选择“候选全检＋资源硬上限”，不引入日期名裁剪或 `index_filter` 作为正确性前提：现有 `%{+YYYY.MM.dd}` 的跨年formatter尚未实测，而8.17的 `index_filter` 仅能排除可重写为match_none的索引，不保证精确裁剪。对固定集合用 `@timestamp` range 过滤，避免午夜少查；代价是同一应用集合缩小时间不会减少候选数，也不会消除旧mapping冲突。错误提示与验收必须体现此取舍，不能继续建议靠缩时间修复mapping。未来若该限制频繁阻断使用，另行验证保守裁剪或字段迁移，不在本轮顺带改索引命名。

env 按服务端精确值过滤，不接受客户端切换；复合 profile 不当成 test。当前环境共享索引的过滤只是查询正确性约束，不能代替部署侧集群/索引凭据隔离。

### 7.2 客户端与配置

在 infra 本地建立专用 RestClient，复用 Spring Web/Jackson，不引入其它业务 server 或自动启动 ES Repository；显式超时、响应上限、连接资源关闭，无自动重试。ES response 错误体、查询字符串、认证信息不得附加到业务错误或普通日志。

属性前缀 `aifuli.logging.query`，与现有 `aifuli.logging.elk` 推送属性分离：

| 属性 | 契约 |
| --- | --- |
| enabled | 默认false；启动即关闭时不创建ES客户端连接/后台轮询；运行中关闭的清理规则见下文 |
| endpoint | 启用时必填，限http/https固定端点，不提供公网测试地址默认值 |
| environment | 启用时必填独立环境值，当前测试部署为test |
| allowed-apps | 启用时为§1.3五个应用的子集，禁止未知/不合法索引片段 |
| allowed-principals | 启用时显式配置可信tenantId/userId对，默认空且拒绝全部 |
| auth | 显式NONE或API_KEY模式，测试关闭安全时NONE，生产API_KEY且必须HTTPS；密钥部署秘密注入，不在toString/配置加载日志中输出 |
| limits | §5.2各项边界，必须正数且不超过评审上限，非法配置禁止启用本功能 |

test 端点由部署网络确认后提供；不能照抄采集端口50000，也不能默认桥接容器的127.0.0.1指向宿主机。生产必须启用获准TLS/最小索引读取及PIT权限、网络收口；仓库Compose关闭ES security不等于生产可照搬。

功能配置无效时只将查询功能置为不可用并给出安全配置诊断，不使infra其它功能停止启动；开关默认false时不得新增启动故障、ES探测或索引操作。无独立索引写入、mapping修改、ILM调整权限。

运行中停用须拒绝新search/detail，停止已停用版本结果的成功提交并关闭对应客户端；close只在Redis失效引用，保留冷却占位，ES依keep_alive回收，不为了停用后的清理重建连接。端点或认证配置变更同样使旧会话失效，不拿新端点/凭据关闭旧PIT，也不把旧凭据放入Redis。正常启用且配置版本相同的close才可以发ES清理；回退或密钥轮换不承诺立即释放旧集群资源。应用范围变化后若无法确认旧资源仍在当前授权范围，也只失效引用并等待TTL。

### 7.3 ES操作与最小权限

生产API Key的索引范围只允许部署批准的各应用日志模式；索引privileges为 `read` 与 `view_index_metadata`，cluster privileges为空，不授manage、write、create_index、delete_index或ILM管理。HTTP使用POST/DELETE不等于写日志：开/关PIT属于受限读取会话操作，不提供通用方法/路径代理。

| 服务端固定操作 | 用途 | 8.17权限与范围 |
| --- | --- | --- |
| GET `/_resolve/index/<允许模式>?expand_wildcards=all` | 解析候选及对象属性 | view_index_metadata；仅受控模式 |
| GET `/<固定索引>/_settings/index.number_of_shards` | 主分片预算 | view_index_metadata；仅候选集合 |
| GET `/<固定索引>/_mapping/field/<固定字段>`、POST `/<固定索引>/_field_caps` | 验证类型、精确字段及ignore_above | view_index_metadata覆盖两者；仅所需固定字段 |
| POST `/<固定索引>/_pit`、POST `/_search` | 建立快照、搜索与原PIT详情 | read；搜索只接受服务端持有的PIT与生成DSL |
| DELETE `/_pit` | 尽力关闭原会话 | 同一服务凭据管理其创建的PIT；真实最小权限测试验证，不授额外管理权限 |

索引解析、settings、mapping响应同样遵守8 MiB和deadline上限；不能为枚举扩展成全cluster读取。容量验收需要的nodes stats由部署负责人另用获准运维身份执行，不给应用查询Key增加cluster monitor。

实施前在安全开启的真实8.17实例分别验证上述正向调用，以及读取其它索引、写入、删除、模板/ILM修改均被拒绝；少view_index_metadata时必须显式失败，不能返回空列表或自动提升权限。测试环境NONE模式只能验证接口约束，不能作为生产最小权限通过证据。

## 8. 查询自身的日志与安全边界

### 8.1 防止日志正文再次入库

当前网关 `AccessLogFilter` 会读取普通JSON请求并记录响应，Servlet注解不能约束网关；`GlobalExceptionHandler` 非受保护路径也可能收集请求正文。因此只加 `@ApiAccessLog(requestEnable=false)` 不足。

在 common `ApiAccessLogPathUtils` 增加**日志查询根路径专用判定**，覆盖 `/infra/application-log`、`/admin-api/infra/application-log` 的精确根与其子路径，支持现有context path剥离；排除 `application-log-other` 等相似前缀。未知子路径同样保护，避免404/405/反序列化错误泄露查询输入。

增加同源安全URL归一化：只保留已登记的根、options/search/detail/close路径；未知子路径统一记为 `/infra/application-log/[protected]`，不输出原始路径段和query。Gateway保护分支、Servlet访问/异常存储及§5.3早期拒绝均使用同一规则；仅加入isProtectedBodyPath布尔判断不够，现有网关对其它保护路径仍可能保留rawPath。测试覆盖未知路径段、编码字符与context path，不让路径携带的哨兵经规范化前日志泄露。

- Gateway `AccessLogSanitizeUtils.isProtectedBodyPath` 委托该判定，复用不读取/装饰原请求响应流的保护分支，只记录方法、规范路径、状态、耗时与追踪号。
- Servlet 的敏感平台参数/安全异常路径判断纳入该判定，确保鉴权失败、绑定失败及未进入Controller时不记query/body/响应内容；沿用既有安全异常渲染，不输出ES错误体或引用令牌。
- Controller 每个方法 `@ApiAccessLog(requestEnable=false,responseEnable=false)`；成功访问可保留已有访问元数据，不再新增一套审计表或逐条查询内容日志。
- 现有请求缓存在§5.3有界入口之后继续承担MVC读取，不扩展成全仓缓存重构；日志分支不得为检索而再次消费正文。
- 所有查询响应包括失败设置no-store；错误只含稳定错误码、安全摘要及当前HTTP请求的trace-id。待查traceId与查询请求自身traceId语义分离。

这是实现本功能必要的精确路径接线，不扩成全局脱敏体系；原标准订单、凭据、回调、限频路径保持已有行为。

### 8.2 安全故障与设施摘要

正常日志查询不记录搜索关键词、待查traceId、documentRef/cursor/PIT、索引原文、结果message/stack或ES凭据。必要设施日志只含稳定动作、阶段、应用环境、耗时及安全错误分类；外呼仍按日志规范由实际边界负责request + 唯一终止摘要，限频状态有界，中间层不重复打堆栈。

ES/Redis协议异常先在适配边界分类为安全错误，诊断保留安全的异常类型与代码位置，不在异常message/cause中携带ES响应正文。不得为了保留堆栈而让下游响应内容进入共享错误日志。

## 9. 错误契约

沿用未登录401、无权限403和参数400等已有全局错误码，不改共享HTTP语义。以下新增错误登记在infra `ErrorCodeConstants`，预留经当前文件检索未使用的 `1_001_008_000` 段；实现前再校验无并行冲突。

| 标识/拟定业务码 | 安全摘要 | 前端处理 |
| --- | --- | --- |
| APPLICATION_LOG_DISABLED / 1001008000 | 应用日志查询未启用或配置不可用 | 停止查询，不自动重试 |
| APPLICATION_LOG_BUSY / 1001008001 | 查询繁忙，请稍后重试 | 仅前置未消费cursor的拒绝；保留条件和引用，可手动重试 |
| APPLICATION_LOG_SESSION_EXPIRED / 1001008002 | 查询快照已失效，请重新查询 | 清空引用，提示刷新 |
| APPLICATION_LOG_MAPPING_UNSUPPORTED / 1001008003 | 所选应用的历史日志字段不兼容，请减少应用或联系运维修复 | 保留条件，不展示部分结果；不建议靠缩时间修复mapping |
| APPLICATION_LOG_TIMEOUT / 1001008004 | 日志查询超时，请重新查询 | 清空引用、保留条件；缩时间可能改善搜索，但不能保证解决前置步骤超时 |
| APPLICATION_LOG_UNAVAILABLE / 1001008005 | 日志查询暂不可用 | 清空引用，不自动重试ES |
| APPLICATION_LOG_RESPONSE_TOO_LARGE / 1001008006 | 日志响应过大，减少条数可能有帮助，单条过大请联系运维 | 清空引用，不返回截断JSON/部分命中；不保证缩小pageSize可解决 |
| APPLICATION_LOG_DOCUMENT_UNAVAILABLE / 1001008007 | 快照中的日志详情不可用 | 关闭详情或刷新查询 |
| APPLICATION_LOG_RANGE_TOO_LARGE / 1001008008 | 所选应用的历史索引或分片超过查询上限，请减少应用或联系运维 | 不开PIT，不建议只缩时间；不同于临时并发繁忙 |

非法/超长输入使用400，包括§5.3在缓存前的拒绝；读取他人活跃引用使用403。close的幂等例外见§6.1。协议错误、ES凭据拒绝或Redis失败归不可用，不把空items当成功，不将ES401变成中台登录401。只有正常完整搜索无命中才返回成功空列表；错误在前端按§4.4完整传递，不通过字符串匹配控制会话。

## 10. 影响范围与实施单元

| 单元 | 预计文件位置与责任 |
| --- | --- |
| infra HTTP/VO | `controller/admin/logger/ApplicationLogController` 及 `vo/applicationlog`：契约、注解与许可字段 |
| infra 查询编排 | `service/logger`：授权组合、deadline、查询会话与冷却占位、错误；不加DAO业务表 |
| infra ES与配置 | `framework/logger`：属性、固定RestClient、受限元数据读取、完整调用截止与响应边界、跨实例配额；用已有Redis/Redisson，不新建基础设施 |
| infra 早期入口 | `framework/logger` 下专用Filter及注册：§5.3限读、§5.4预算起点、早期安全拒绝；在共享正文缓存前执行，不重构其他进程缓存 |
| infra错误码 | `aifuli-module-infra-api/.../ErrorCodeConstants`：§9错误登记 |
| 共享路径/安全日志 | common `ApiAccessLogPathUtils`、web现有访问/异常入口、gateway `AccessLogSanitizeUtils`/`AccessLogFilter` 的路径保护与安全URL接线 |
| 前端 | `src/api/infra/applicationLog/index.ts`、`src/views/infra/applicationLog/index.vue`，详情视图按实际体量拆分 |
| 前端请求适配 | `src/config/axios/service.ts` 的 `applicationLogSafeErrors` 选项、局部安全错误与有界401回放；其它请求默认行为不变 |
| 菜单 | `script/deploy` 下独立、可重复system库菜单SQL，配套人工授权步骤 |
| 联调 | `docs/集成测试.md`「2026-11-04 ELK应用日志查询修订设计验收计划」：本轮登记NOT_RUN，实施后补实际证据 |

不修改供应链事务/缓存/RPC配置。共享路径会影响Gateway及使用common/web的独立进程，必须以原有路径对照回归证明只扩大日志查询保护；aifuli聚合启动包含infra，须确认功能关闭时无新依赖连接或Bean冲突。movie不因此接入monitor。入口限读和安全拒绝不随查询开关关闭而撤销；关闭查询仍须保护该路径。§5.4若需要认证/RPC超时适配，先评估真实调用点与受影响进程、修订该配置设计，不在本功能中默改共享默认值。

## 11. 自动化、联调与门禁

### 11.1 自动化矩阵

| 场景 | 独立可观察断言 |
| --- | --- |
| 内部名单+普通权限组合 | 名单外超管、名单内无权限、普通租户、非ADMIN均403，不访问ES |
| 代访/头伪造 | 即使通用skipPermissionCheck为true仍拒绝，不能通过visit-tenant-id变成允许身份 |
| 身份/权限失效 | 已有cursor/detail重新鉴权；名单收紧、功能关闭不沿用旧查询放行 |
| 精确查询 | 不同app/env、相似traceId不能命中；空集合/AND/OR及match_phrase语义正确 |
| 时间边界 | from包含、to排除，上海午夜跨UTC索引与跨年日志均可查 |
| mapping | keyword本体/子字段可解析，冲突、缺失和ignore_above不静默降级 |
| 全索引取舍 | 范围外旧索引冲突仍拒绝；只缩时间仍拒绝；去掉冲突应用可恢复，不误报空结果 |
| 索引/分片边界 | 160与161索引、少量多主分片索引分别跨越上限；不静默截取索引、不在超限时开PIT |
| 对象与索引变化 | 闭合/隐藏索引、alias/data stream明确拒绝；候选删除导致失败而非成功空列表 |
| PIT分页 | 非对称多应用、多分片同毫秒超过一页；pageSize+1哨兵不漏行；并发写入不混入快照 |
| 会话并发/失败 | 重放旧cursor、两请求并发、ES成功Redis失败、网络结果未知、close多次均符合§6 |
| 会话配额 | 未开PIT可释放；未知结果/关闭失败保留冷却占位，连续失败重开不能逃过用户2/环境10；过期回收无永久key |
| 跨实例配额 | 至少两个infra实例共同验证环境ES并发8；第9个前置拒绝不消费cursor，close也不绕过ES并发限制 |
| 详情越权 | 他人documentRef、篡改ref、快照外事件不能读取；详情返回原PIT同一事件 |
| ES异常与体积 | timed_out、分片失败、解压后8MiB与8MiB+1、pageSize=1的超大单条均按契约；无部分成功和自动重试 |
| 缓存前限读 | 16KiB与16KiB+1，Content-Length/chunked/无长度、畸形JSON、未认证、未知子路径、压缩/加密拒绝；Gateway和直连infra均在全量缓存前生效 |
| 整次deadline | 多阶段各自低于8秒但总和超过20秒，续查超过10秒，慢速上传/慢响应持续发字节仍截止；迟到成功不复活会话 |
| 最小权限 | 安全开启的ES8.17以read+view_index_metadata完成固定API；缺元数据权限显式失败而非成功空结果，非日志索引/写入/删除/ILM操作拒绝 |
| 配置切换 | 启动关闭无ES连接；运行停用/端点及凭据切换后旧cursor失效，close不拿新端点或凭据清理旧PIT |
| 正文保护 | 成功、401/403、畸形JSON、未知子路径、405含唯一哨兵；网关/Servlet/错误日志均无哨兵、正文或引用 |
| 路径反例 | 相似前缀和其它现有接口保持原日志规则；context path剥离只处理完整前缀，未知路径段哨兵归一化后不入日志 |
| 前端错误契约 | BUSY保留cursor、SESSION_EXPIRED清引用、UNAVAILABLE与uncertain要求新查；未知码/缺code/200非成功，局部选项外行为不变 |
| 前端401回放 | 认证前401仅回放一次，回放仍有局部安全错误选项；再次401/刷新失败终止，网络未知与ES401不触发消费重试 |
| UI/内容与过期 | 文本HTML不执行、长堆栈不撑坏、旧请求不覆盖新结果、无detail权限不返回详情；120秒过期保留已读文本并禁用引用，无自动续租，详情续期同步到期时间 |

真实ES协议集成使用8.17测试实例，不以Mock证明PIT、field_caps和分片行为。永久回归围绕HTTP输出/权限/结果不重不漏；临时探针和响应体积实验验证后清理，不堆积私有方法调用测试。

infra新增接口、授权与ES协议须执行针对性验证；仓库跳过其它模块存量单测不构成本功能免测。共享common/web/gateway只运行直接受影响的路径及日志回归，不把本任务扩大为全仓无关测试治理。

本轮不改供应链代码，文档变更不需Maven。后续若实际改到供应链契约或入口，按该模块§17门禁运行适用Test/ContractTest/ArchitectureTest；只有涉及真实MySQL、Liquibase、事务/锁时才增加相应IntegrationTest，不制造不相干业务写入。

### 11.2 实机及浏览器验收

1. 经批准部署前只读核实：最新五应用事件、目标mapping、infra实际网络、原有角色/菜单、ES与Redis容量；不能以653条历史快照替代。
2. 后端默认关闭发布，确认infra与aifuli聚合在关闭时启动无新增ES连接；启用仅明确的测试部署，逐人配置名单与菜单授权。
3. Gateway先部署精确正文保护，再启用查询后端与前端入口。不得在旧网关仍记录查询响应的窗口开放查询。
4. 真实授权浏览器验证默认、关联、长堆栈、空结果、403、超时/过期；截图须不含凭据或实际敏感正文，并逐张查看。不用截图证明未执行的行为。
5. 使用既有合法只读试算触发真实HTTP/Feign，取得本次响应编号；由新页面检索并核对ES顶层字段与对应事件，不复制历史编号冒充新联调，不保存价格或调用供应商。
6. 用受控无敏感哨兵核实网关、infra本地日志、访问/异常日志存储及ES均未复制查询正文和日志结果；记录查询仍产生少量安全访问元数据的事实，不宣称“查询零日志”。
7. 在获准隔离测试环境验证缓存前限读、前端错误分支、多阶段deadline与最小权限，不对共享环境未经批准注入故障或写测试大日志。记录Gateway整次预算和认证/权限/Redis真实耗时，不以单次ES8秒推定整次请求通过。
8. 容量检查记录两个infra实例的合计并发、候选索引/主分片数、PIT打开上下文、文件句柄、heap/磁盘、正常与未知结果冷却回收。读nodes stats用独立运维权限；确认Redis元数据访问/备份留存和端点切换边界，不承诺日志无损或完整业务统计。

本轮已将前置条件、场景和记录要求登记到 `docs/集成测试.md`「2026-11-04 ELK应用日志查询修订设计验收计划」，均为NOT_RUN；正式实现后补命令、制品、配置和结果，与该文档§8.12交叉引用，不把本次文档检查记成运行PASS。

## 12. 发布、回退与完成定义

远端配置、菜单SQL、角色授权与部署均需单独批准，本次详细设计授权不包含执行这些操作。

推荐发布顺序：正文保护并回归 → 默认关闭的infra功能 → 测试配置/内部名单 → 前端与菜单授权 → 真实验收。生产另审网络、ES最小凭据和容量，不复用关闭安全的测试设置。

回退先关闭查询开关、撤销本次菜单授权/入口，再回退前后端实现；已停用版本不新建清理连接，原PIT按keep_alive过期、冷却名额按§6.1回收，Redis中的引用可幂等失效。正常启用且配置版本相同的主动close仍尽力关PIT。已合入的正文保护可保留，不因回退重新开启正文记录；不删除已有日志索引、不清理业务/审计数据、不回滚其它角色授权。

完成条件：可授权检索/详情/关联；分页与权限真实验证；查询内容不再次落入日志；默认关闭及资源回收通过；前端受影响状态已渲染检查；文档与实现同版本。代码合入、测试通过、测试环境部署及生产上线分别陈述，不相互替代。

## 13. 实施前核验门槛

以下不是待定业务语义，而是必须用目标环境证据满足的发布条件；未满足不放宽安全策略或假称完成：

- mapping/field_caps与keyword长度满足§7；不兼容时先修订字段迁移设计。
- ES8.17验证PIT精确事件定位、最新PIT更新、同毫秒分页；不通过先修订§6。
- 部署负责人提供实际允许身份对、ES网络端点、环境及§7.3最小权限凭据；不猜测管理员账号或平台租户编号，NONE模式不代替生产授权验证。
- 实测浏览器30秒、Gateway整次25秒与infra20/10秒预算关系，包含限读、认证/权限RPC、Redis及迟到结果处理；无法落实底层IO截止则不启用。
- 缓存前16KiB限制覆盖畸形/无长度/chunked及直连路径；未知子路径安全URL与早期no-store/trace-id同时通过。
- 两个infra实例验证环境ES并发8、会话10、候选160/主分片160边界及冷却回收；容量不足先下调，不将纸面上限当性能证据。
- 前端真实收到安全业务码，正确处理401一次回放、快照过期、BUSY和未知结果，不借用限频错误语义或重试未知cursor。
- Redis规范化query的访问权限、备份留存及配置变更清理边界获部署确认。
- 菜单父目录唯一且不受`supply-chain:admin`子树超集展开；权限应用标识不作为安全凭证。

## 14. 代码依据

- `aifuli-framework/aifuli-spring-boot-starter-monitor/src/main/resources/logback-elk-appender.xml`：当前固定输出字段。
- `script/deploy/elk/logstash/pipeline/logstash.conf`、`elasticsearch/ilm/app-logs-template.json`：索引与模板现状。
- `aifuli-module-infra/aifuli-module-infra-server/pom.xml`：现有Web/Redis/monitor依赖，无专用ES依赖。
- `aifuli-module-infra/.../controller/admin/logger/ApiAccessLogController.java`：现有CommonResult与权限约定。
- `aifuli-framework/.../security/core/service/SecurityFrameworkServiceImpl.java` 与 `SecurityFrameworkUtils.skipPermissionCheck()`：代访时通用功能权限捷径。
- `aifuli-framework/.../security/core/LoginUser.java`：tenantId、userType、visitTenantId身份信息。
- `aifuli-module-system/.../service/permission/PermissionServiceImpl.java`：严格菜单权限与超管放行。
- `aifuli-framework/aifuli-common/.../http/ApiAccessLogPathUtils.java`：共享精确保护路径入口。
- `aifuli-gateway/.../logging/AccessLogFilter.java`、`AccessLogSanitizeUtils.java`：正文收集与原流透传分支。
- `aifuli-framework/aifuli-spring-boot-starter-web/.../apilog/core/annotation/ApiAccessLog.java`、`ApiAccessLogFilter.java` 与 `GlobalExceptionHandler.java`：注解及异常日志边界。
- `aifuli-framework/aifuli-spring-boot-starter-web/src/main/java/com/aifuli/framework/web/core/filter/CacheRequestBodyFilter.java`、同目录 `CacheRequestBodyWrapper.java` 与 `aifuli-framework/aifuli-spring-boot-starter-web/src/main/java/com/aifuli/framework/web/config/AifuliWebAutoConfiguration.java`：正文提前缓存及Filter注册。
- `aifuli-framework/aifuli-common/src/main/java/com/aifuli/framework/common/enums/WebFilterOrderEnum.java`：正文缓存在Spring Security之前，新增限读必须更早。
- 前端 `src/config/axios/config.ts`、`service.ts`、`src/utils/routerHelper.ts`：30秒请求预算、普通业务错误丢码、限频局部选项及动态组件解析。
- Elasticsearch 8.17官方：[PIT](https://www.elastic.co/guide/en/elasticsearch/reference/8.17/point-in-time-api.html)、[source filtering](https://www.elastic.co/guide/en/elasticsearch/reference/8.17/search-fields.html)、[resolve index](https://www.elastic.co/guide/en/elasticsearch/reference/8.17/indices-resolve-index-api.html)、[get settings](https://www.elastic.co/guide/en/elasticsearch/reference/8.17/indices-get-settings.html)、[field mapping](https://www.elastic.co/guide/en/elasticsearch/reference/8.17/indices-get-field-mapping.html)、[field capabilities](https://www.elastic.co/guide/en/elasticsearch/reference/8.17/search-field-caps.html)。文档核对不代替真实版本协议测试。

## 15. 2026-11-04独立评估修订决策

本节记录本轮选择及代价，不将用户“按评估修订设计”扩大解释为每个数值已获实测批准；参数仍是待验的保守初值。

| 评估项 | 本轮选择与对应章节 |
| --- | --- |
| 前端错误码丢失 | §4.4局部选项保留安全业务码、一次认证回放；不全局改变错误语义，也不新建认证客户端 |
| 16KiB检查晚于正文缓存 | §5.3在infra缓存前限读；不重构全仓缓存，本路径不接收压缩/加密正文 |
| 缺端到端预算 | §5.4首次20秒、续查/详情10秒，30/25/20外层关系，底层IO及权限RPC纳入门禁 |
| 全历史索引与提示不符 | §7.1保留全候选严格校验，接受旧冲突阻断近期查询的代价；不把日期裁剪/index_filter仓促引入首期 |
| 资源保护不能跨实例 | §5.2新增环境ES并发8及候选/主分片各160；环境会话从100下调10，未知PIT计入冷却配额，不把容量假设当结论 |
| 最小权限未具体化 | §7.3指定受限日志索引read+view_index_metadata，运维观测不用应用Key扩权 |
| 大日志与两分钟过期 | §5.1明确摘要不减少source加载、单条也可能过大；§4.3保留已读文本但不后台续租，详情返回新过期时间 |
| 停用/换端点清理歧义 | §6.1、§7.2只在相同启用配置关闭PIT；停用或切换后只失效引用并等TTL，不保留旧凭据重连 |
| 保护路径仍可能输出rawPath | §8.1补安全URL归一化，覆盖未知子路径和早期拒绝 |
| 验收状态与原范围 | §11与集成测试文档登记新增NOT_RUN场景；仍不新增导出、轮询、APM或全系统字段治理 |

本轮交付仅为本设计及配套验收计划的Markdown修订，不包含Java/Vue实现、菜单SQL、部署配置、远端操作、提交或推送。
