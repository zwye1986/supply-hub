# 供应商回调归属查询实施计划

> **For agentic workers:** 本计划先验证只读归属；获准实现后，使用 `executing-plans` 或 `subagent-driven-development` 按任务执行。勾选仅表示对应范围已完成。

**2026-12-03 首期交付：** 卡管和中台只读接口、Python 诊断脚本已在本地实现并验证。未部署至 pro143 / test188，未启用共享环境诊断，未改原回调、未转发或切流。验收证据和执行方式见[集成测试记录](../../集成测试.md#年年卡仁跃回调归属诊断首期不转发)。

**目标：** 先证明年年卡、仁跃的回调可以按原单唯一找到卡管或中台，再决定是否需要 Proxy 转发。若供应商支持逐单投不同 URL，优先用 Nginx 路径分流，不建设共用固定入口。

**架构：** 两套应用各查自己的权威数据。只判归属阶段由隔离诊断工具调用两个只读接口，输出判定但不具备回调转发能力；第二阶段才考虑 Proxy。下单、现有回调、验签、查单和结算代码不动。

接口与 [供应商回调最小分流契约](https://ampcode.com/artifacts/41c4c750-3c32-4a5d-9cf0-f105cfa96d7a) 对齐。

| 范围 | 已确认技术栈 |
| --- | --- |
| 首期：卡管只读接口 | Java 8、Spring Boot 2.5.15、Spring MVC、现有 MyBatis / MyBatis Plus 和 MySQL，不升级 JDK 或依赖 |
| 首期：中台只读接口 | Java 21、Spring Boot 3.5、Spring MVC、现有 MyBatis Plus 和 MySQL，不新增路由表、Redis 或消息队列 |
| 首期：验证 | 两仓用 JUnit 5 / MockMvc 验证 HTTP 契约和鉴权；中台沿用 Testcontainers + MySQL 验证原单匹配与冻结版本；诊断脚本只用 Python 3 标准库，不启动常驻服务 |
| 后续：正式 Proxy（只有需要时） | 独立部署 Java 21 + Spring Boot 3.5 + OkHttp，复用只读接口，不直连业务库，不并入两套应用 |

## 0. 只读预验证（2026-12-03，已执行）

- [x] **pro143，13:48**：通过运行镜像 `e31c9be0-amd64` 的数据源连接 `supply-chain-test`，在只读事务按适配器统计连接器、关联 `sc_b_order` 和非当前版本原单。`SZ_CARD_EQUITY_V1`、`RENYUE_RECHARGE_V2` 均为 **0 / 0 / 0**。确认不能用现有真实中台订单验命中或旧版号。
- [x] **卡管 test188，13:49**：用 `cardshop-dev` 数据源快照连接 `cardshop_test_new`，按渠道只读聚合。年年卡 `mc_order` **7** 条，**7** 条有外部单号；仁跃 **15** 条，**12** 条有外部单号；`mc_fulfillment_attempt` 两渠道均无记录。主订单统计不等于确认每条都是可路由回调样本，样本还要按实际回调分支逐笔核对。
- [x] **卡管样本对照**：每家选一条带外部单号的主订单，在同一只读查询中核对原单号＋渠道＋外部单号，结果均为 **精确匹配 1、替换渠道 0、替换外部单号 0**。只输出命中数；这确认两条样本可按这些字段区分，不等于执行了回调处理链。
- [x] **本地合成核对**：用内存 SQLite 和纯判定脚本运行 13 个断言，覆盖原版 `12` 与当前版 `21`、`0007` 与 `7`、供应商作用域、未发送、外部号不符、唯一命中、双命中、双未命中、单侧超时和中台缺版本。结果通过，仅证明契约样例的期望值可区分，不证明 Spring、生产 SQL、鉴权或真单接口。没有调用供应商、调用回调入口、转发、写测试库或修改环境。

## 1. 实现两个只读查询端点，先在隔离环境验收

两个端点各自提供同一路径 `POST /internal/supplier-callback-routes/resolve`。POST 仅为避免单号出现在 URL。请求 `supplier`、`merchantOrderNo`，可带 `supplierOrderNo`；匹配结果只含 `decision`，中台命中时另带十进制字符串 `connectorVersionId`。没有业务写入、外呼或通用订单明细。

### 首期部署边界与配置

两侧分别以 `X-Supplier-Callback-Route-Token` 校验专用令牌，使用 `supplier-callback-route.sz-card.token` / `supplier-callback-route.renyue.token`，两个供应商及两套应用分别发放独立高熵令牌；默认无令牌即拒绝。必须从应用可信的内网 HTTPS 入口到达（应用请求必须被识别为安全传输，不能由客户端伪造转发头），不增加网关或公网入口。服务身份不使用供应商签名、用户登录令牌或共享的内部任务凭据。请求 JSON 单号必须为文本，商户单号最长 64 字符，外部单号最长 128 字符，保留原值，不做去零或忽略大小写。

发放令牌前，运维须确认从两边公网入口均无法将此精确路径交给应用，尤其是卡管公网默认转发规则；必要时经单独批准配置仅该诊断路径的公网拒绝，不动原回调路径或后端。诊断端点未启用之前不需要变更公网入口。归属不是回调可处理性的证明，不打开或重验供应商凭据，不解密冻结业务内容；原单缺少冻结检查点材料则不报中台命中。

中台按相同供应商配置前缀读取 `supplier-code` 和 `merchant-account`，对照原冻结版本所属供应商、适配器和冻结商户。无法确认范围返回 409。卡管按现有单渠道查原单，旧单没有可用于区分多个上游商户的统一历史身份字段；因此发放卡管端令牌的前置条件是已证明该渠道及可回调历史记录只覆盖一个获准商户。不能证明时保持未配置，不视为明确未命中。此边界仅用于诊断，不能作为转发授权。

- [x] **鉴权**：两边均要求应用识别的 HTTPS 和显式专用令牌。卡管已有 `/internal/**` 放行，新端点自行拒绝匿名；中台精确 POST 免除用户登录但不免除专用鉴权，已过真实 Spring Security 过滤链的 MockMvc 探针。实际内网部署和公网拒绝仍待验收。
- [x] **中台**：查询原 B 单、版本归属与原 `FULFILL/SEND`，核对发送标记、执行代次和冻结材料存在性。返回原 `connector_version_id`，不读当前版本、不排除终态原单；SQL 比较后以原字符复核，外部号冲突或材料缺失返回 `409`。
- [x] **卡管**：按仁跃渠道及原单／外部单号、年年卡旧单双号，以及受管年年卡的历史尝试核对。受管分支比对尝试的 `supplierId` 和 `credentialVersion` 与已配置标识，不读取密钥或重新验签。通用订单、重复候选及证据不足不会报命中；新端点不进入会生成流水号的通用 API 日志切面，也不影响原端点。
- [x] **本地门禁**：从中台仓根执行 `mvn -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Psupply-chain-integration -Dtest=SupplyChainModuleArchitectureTest -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=SupplierCallbackRouteContractTest,SupplierCallbackRouteIntegrationTest -Dfailsafe.failIfNoSpecifiedTests=false verify`；从卡管仓根用 Java 8 执行 `mvn -pl cardShop-admin -am -Pfulfillment-it -Dmaven.test.skip=false -Dtest=SupplierCallbackRouteContractTest,SupplierCallbackRouteQueryTest -Dsurefire.failIfNoSpecifiedTests=false test`。中台契约由 Failsafe 执行；卡管需显式开启测试，不能把零测试当通过。

## 2. 只判归属，不接供应商回调流量

- [x] 本地合成夹具覆盖卡管两家旧单、年年卡受管历史尝试、中台已发送原单和旧版本（`12`，现行 `21`）；未向供应商发单、不在共享库造单。
- [x] Python 3 脚本经本机 TLS 双端夹具验证；仅查两个 HTTPS `resolve` 接口，不配置回调目的地址或跟随重定向。只有「一侧 `MATCHED`、另一侧明确 `NOT_FOUND`」给归属候选；中台缺版本、HTTP 404、鉴权失败、超时、409、双命中和双未命中均为 `NO_ROUTE`。
- [ ] 真实内网双端及历史样本验收未执行。补齐公网拒绝与商户身份范围证明，另获共享环境部署、配置及测试样本使用授权后，才能运行真实双端归属诊断。举证前不能切换入口。

## 3. 只有前两阶段通过且另获批准，才做转发和切流

- [ ] 先确认供应商是否支持按单投不同 URL。若支持，使用 Nginx 按路径分流，取消正式 Proxy；确需共用固定入口，才建设独立的 Java 21 / Spring Boot 3.5 / OkHttp 服务。
- [ ] 先在隔离环境用假上游验证 Proxy 只转一次、保留原始正文与 `Content-Type`、原样透传 HTTP 状态和 ACK；查不到、冲突或超时不转给另一边。与供应商确认 Proxy 自身的失败响应及重投行为，默认不返回成功 ACK。
- [ ] 卡管现有公网 URL 和商户后台绑定不动。若固定入口必须把内部目标切换为 Proxy，须经卡管和中台分别批准，保留旧转发目标及回退方案；串投、卡管漏收或无法证明隔离，立即停止新单并核实在途原单。不把查单兜底当成切流验收。
