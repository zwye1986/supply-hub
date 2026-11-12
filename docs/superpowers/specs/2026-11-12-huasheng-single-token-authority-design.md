# 华昇双系统共用账号的单一 Token 管理设计

日期：2026-11-12。用户已确认仅一个 AppId，独立授权会使另一端 Token 失效，旧卡管继续使用，并同意实施旧卡管统一管理 Token 的最小改造；随后明确要求服务间鉴权简化为仅允许pro106内网IP，不再使用专用服务密钥，并明确允许新接口通过 HTTP 调用。本设计覆盖原生产闭环设计§3.1的授权归属，不改变订单、资金、回调与单实例履约约束。实现和验证状态以`docs/集成测试.md`记录为准；不代表已部署。

## 1. 边界与所有权

旧卡管为该账号唯一授权方，复用`HuashengTokenManager`的进程锁及内存状态。中台业务继续直连华昇，仅 Token 获取与61恢复调用旧卡管。无需新进程、Redis共享、数据库迁移、XXL或订单转发；旧卡管须仍以单授权实例运行。

中台提取`HuashengTokenProvider`应用端口，已有直接授权管理器实现该端口以保留官方测试环境行为；生产显式配置`token-source=CARDSHOP`，显式装配旧卡管客户端，绝不根据故障回退DIRECT。默认DIRECT仅保留已有测试/隔离使用方式，不是本账号生产部署方案。通信门面通过端口获取与恢复Token，61最多重发一次的预算不变。

现有`HuashengProtocolArchitectureTest`禁止基础设施消费内部失败载体，不修改该门禁。端口`getToken`/`refreshAfterRejection`返回Token条目，失败统一转换为已有安全`HuashengProtocolException`；应用边界负责内部因果到安全诊断的投影，基础设施不接触`HuashengInternalAttempt`/`HuashengProtectedFailure`。DIRECT原管理器的内部attempt接口保留以兼容现有协议测试。

## 2. Token版本及条件刷新

版本标识定义为`SHA-256(accessToken UTF-8)`的小写64位hex，不含Token原文，不写普通日志；版本只表示相等性，不表示顺序。无需持久计数器或跨重启计数协调。客户端不把其当认证凭据。

旧卡管统一同步入口：普通读取命中有效状态即返回；携带拒绝版本时，仅当前版本等于拒绝版本才刷新。当前已变更且有效时返回新状态，迟到61不刷新新Token。真实过期/提前刷新窗口仍按现有配置执行；获取锁后重新取当前时间。旧卡管自身的61必须携带实际失败请求使用的Token，经同一条件入口恢复，不再无参强制刷新。

刷新失败时清除已知不可用状态并传播失败，不把旧Token重新报告为可用；所有后续获取仍由同一进程锁串行处理。保持供应商响应TTL真实语义，不以缺省7200秒把非法响应伪装成功。新状态有效截止时间从授权请求前开始计算，扣除网络耗时；提前量按TTL取不超过其十分之一且不超过原配置值，短TTL不得刚获取就再次刷新。

## 3. 内部HTTP契约与安全

固定`POST /internal/huasheng/token`，无请求正文。请求Header：`X-Huasheng-App-Id`和`X-Huasheng-Base-Url`为中台冻结目标；可选`X-Huasheng-Rejected-Version`为本次失败Token版本；`trace-id`继承中台调用编号。不新增服务密钥或签名。

成功HTTP200 JSON只含`accessToken`、`expiresAtEpochMs`（整数毫秒）、`version`。响应`Cache-Control: no-store`；版本必须与Token一致、有效截止时间必须在当前时刻之后。非200均为失败，不解析成业务成功。请求非法400、来源不允许403、未就绪/授权失败503；错误响应为空，不包含供应商报文或异常文本。HTTP 与 HTTPS 均接受，不再以 `request.isSecure()` 拒绝明文请求。

旧卡管配置前缀`supplier.huasheng.token-broker`：默认`enabled=false`，单一`allowed-remote-address`默认空。启用后未配置地址启动拒绝；正式值只能配置pro106的内网IP（现有部署记录为`172.19.64.106`，发布前再核对实际出站路由）。每次请求先验证实际对端`remoteAddr`与该单一地址精确相等，再读取目标字段并授权。目标AppId/baseUrl须与旧卡管当前配置一致，避免错误环境取用正式Token。不能信任任意调用者的X-Forwarded-For或X-Forwarded-Proto，不能以共用代理IP作为白名单；生产采用 pro106 直连 pro140 私网 HTTP 9191，不新增代理或 TLS 入口。

IP限制只识别主机，不区分pro106上的进程；用户选择以该主机为信任边界，pro106上其他能出站的进程同样具有调用能力，不声称具备独立服务身份认证。用户允许 HTTP 后，Token 会在内网链路明文传输，来源 IP 校验不提供加密或报文完整性保护；不得宣称与 TLS 等价。公网入口须额外拒绝该精确路径；容器/代理不得把用户可控转发头改写成可信remoteAddr。

该接口位于`com.ruoyi.web.controller.internal`，不进入会序列化响应的`LogApiAspect`包切点，也不标记`@Log`；`@ApiIgnore`不加入接口文档。保持其它路径与安全链不变；现有`/internal/**`免登录不代替本接口认证。只输出安全失败分类，不打印响应、Token、服务密钥、供应商异常原文。

中台客户端配置归`aifuli.supply-chain.huasheng-fulfillment`：`token-source`、`token-broker-url`、`token-broker-connect-timeout-ms`（默认10000）、`token-broker-read-timeout-ms`（默认35000，覆盖旧卡管10秒连接+20秒读取预算）。固定URL允许 HTTP/HTTPS，精确上述路径，无userinfo/query/fragment；生产目标为 `http://172.19.64.45:9191/internal/huasheng/token`。若使用 HTTPS，仍采用默认系统信任和主机名校验；不允许重定向或自动网络重试。响应读取上限16KiB，超限失败。此放宽仅针对内部 Token 接口，不改变供应商正式业务 HTTPS 地址及其校验。

CARDSHOP模式每次业务尝试前按需读取，无独立Token长期缓存和提前刷新线程；61时带失败Token版本再取一次。响应转现有`HuashengTokenEntry`，沿用有界61及业务已发送事实，不伪造华昇TOKEN端点证据。调用失败保留受保护因果，现有诊断边界只投影安全信息。按现有外呼规范记录请求/唯一终止摘要及elapsedMs，绝不打印头/正文/完整URL/异常原文。

## 4. 部署与停止条件

先在本地以假账号及本地HTTP(S)服务验证，再发布旧卡管新制品（需确认发布窗口）。生产直接使用既有私网 HTTP 9191 入口，pro106实际对端地址由部署核对；不新增 TLS、代理或放宽来源范围，禁止信任公网可伪造的转发头或放行共用代理地址。外部现有卡管入口显式拒绝该精确路径。无需新增服务密钥，正文日志保持关闭。旧卡管尚未部署此 HTTP 放宽版本时，中台不能先按新配置开启履约。

旧卡管接口及其条件刷新完成后，才将中台生产Token来源配置为CARDSHOP并发布新制品；供应商地址、正式三项凭据及回调仍来自正式配置。旧卡管旧版不能与新版重叠授权；中台不能在DIRECT模式启动该生产账号履约。故障时停中台履约或恢复其原关闭状态，不停旧通道，不临时改回DIRECT。

此轮只实现本地代码、定向构建与回归，不执行生产Token请求、真实订单、配置发布、重启、提交或推送。既有华昇正式发布启用授权保留，实际部署须在明确新制品、旧卡管窗口、私网来源/IP鉴权前置后续做，不能用此前“同镜像重建”的批准替代旧卡管新制品部署。

## 5. 验证

旧卡管真实管理器覆盖：并发首次获取只授权一次、同失败版本并发恢复只刷新一次、迟到旧版本不刷新、过期边界、短TTL、缺TTL失败、授权失败不返回旧值；原交易61仍最多重发一次。内部接口覆盖所配单一IP通过 HTTP/HTTPS 均可取用，其他 IP 在两种传输下即使伪造转发头仍拒绝；冻结账号/环境不符、非法版本、条件刷新和no-store；使用实际MVC及切点检查防止Token进入通用响应日志。

中台真实本地HTTP契约覆盖：目标Header、失败版本、状态/响应类型/版本/TTL校验、无重定向、超时/不可达不回退授权、双端共享Token后旧版本61收敛，门面仍只重发一次。测试网络仅loopback；增加通过公开生产构造实际发送 HTTP 的用例，保留 HTTPS URL 接受及错误路径、用户信息、query/fragment、非 HTTP 协议拒绝，不添加信任绕过开关。装配测试验证 HTTP 地址的 CARDSHOP 模式仍无直接授权管理器。

供应链运行华昇应用/协议/装配回归、适用HTTP ContractTest及模块ArchitectureTest；不改数据库行为，本轮不以无关MySQL迁移测试替代HTTP契约。其它模块单测按仓库规则不运行；旧卡管本次直接受影响Token/交易测试是本轮跨仓验证，不拓展至其全仓测试。记录未运行的生产TLS、真实供应商及生产并发验收。
