# 华昇通 SPL_001 生产履约技术配置最小变更执行方案

> **2026-11-12最新状态：** 用户已明确要求“直接发布连接器，将保持关闭的开关都开启”。授权与原方案不同，最新范围、实际只读预检及阻断项见第9节。第1—8节保留为历史录入方案，其“不发布、不开放”的限制已被新指示替代，不再独立作为执行单。当前仍未写生产，不能把授权或预检当作执行成功。

**目标：** 为供应链中台生产已有供应商「华昇通」`SPL_001` 录入正式凭据、连接器及映射，通过正常管理接口完成本地校验，停在“已验证、未发布”，不开放交易或新启用后台业务处理。

**架构：** 复用现有制品、凭据服务与连接器草稿→校验流程，明确不调用发布接口。仅调整 pro106 供应链服务的必要配置并受控重建该容器；pro140 卡管生产与 pro143 中台测试只作为读取来源。全局回调基础地址及公网入口不属于此次录入、校验的必要前置，保持原状。

**技术栈：** 现有 Spring Boot / Nacos / Docker Compose / MySQL 8.0.36 / ENVELOPE AES-GCM / 供应商履约技术配置管理 API；不改代码、依赖或表结构。

## 1. 已核事实与尚未验证的内容

2026-11-12 13:09（Asia/Shanghai）的只读结果：

| 对象 | 已核事实 |
|---|---|
| 卡管生产 pro140 | `cardshop` 库中 `HUA_SHENG` 恰一条，id=49、名称「华昇卡券」、status=1；生产 Nacos `supplier.huasheng` 提供正式材料 |
| 正式材料 | baseUrl=`https://coupon-api.jshstkj.cn`；appId 为 16 UTF-8 字节；appSecret 长度符合 AES；签名私钥及回调公钥可解析为 RSA，签名私钥本地自签自验通过 |
| 中台测试 pro143 | `supply-chain-test`；`SPL_004`、id=310；连接器 `HUA_SHENG_2`、当前版本 id=4；绑定凭据集 id=3，三项 ENVELOPE 凭据完整；10 条状态映射、0 条错误映射、3 项能力 |
| 中台生产 pro106 | `supply-chain-prod`；`SPL_001`、id=1、名称「华昇通」、status=10；连接器、连接器版本、凭据集均为空 |
| 生产环境限制 | 华昇开关关闭、供应商出站白名单为空、回调基础地址为空；Timer / Outbox / catalog sweep / OpenAPI / XXL 关闭 |
| 生产入口 | pro140 `https://supplychain.qihaofu.cn` → pro106 私网网关；未配置华昇 `/callbacks/suppliers/huasheng/` 转发，不能把已有单数 `/callback/` 拒绝规则当作该路径规则 |

2026-11-12 本轮补核：pro106 `/data/supplyhub-prod/apps/env/supply-chain.env` 的 `SPRING_APPLICATION_JSON` 同样固定 `aifuli.supply-chain.huasheng-fulfillment.enabled=false`。只改 Nacos 会被此启动层覆盖。Compose 未内联该开关；环境变量变化需要重建容器，`docker restart` 不能更新原容器环境。

2026-11-12 13:42（Asia/Shanghai）补查：`SPL_001` 已有 **18 条已发布 Offer**（id、关联 SKU id 均为1—18，status=10），其 `current_version_id` 全为 NULL。全库已有18条 Timer task，Timer execution、Outbox event、订单、履约操作及履约调用记录均为0，频控 gate=CLOSED。任务类型、状态与关联对象仍需执行前逐项只读核实，不能把已有任务当成本次新增，也不能删除或消费它们。根据第2.3节副作用，本方案不再包含连接器发布。

脱敏证据：`.amp/in/huasheng-prod-readonly-20261112/sanitized-comparison.json`、`database-schema-and-identities.json`、`plan-preflight-readonly.json`。最后一份使用显式只读一致性事务，`snapshot.read_only=0` 是会话默认值，不是当前事务可写的证明，也不能用作“会话已强制只读”的证据。这些是历史快照，不能代替执行窗口的新核对。

尚未验证：供应商正式授权、出站 IP 白名单、库存、余额、真实下单、签名回调及正式限流额度。本次不调用供应商授权、查单或交易接口补证。测试账号、appSecret、回调公钥与正式材料不同；即使签名私钥相同，也统一取正式来源，不搬测试密文。

## 2. 变更白名单与保持不变的边界

### 2.1 本次拟申请的环境变更

| 位置 | 允许的精确差异 | 原因 |
|---|---|---|
| Nacos `aifuli-supplyhub-prod` / `prod` / `supply-chain-server-prod.yaml` | `aifuli.supply-chain.huasheng-fulfillment.enabled: false → true` | 当前代码把配置元数据、履约组件及处理器放在同一条件装配中；创建草稿及三项凭据的合法项键校验依赖元数据注册 |
| 同一 Data ID | 新增 `aifuli.supply-chain.connector.allowed-hosts: coupon-api.jshstkj.cn` | 本地 URL 校验需要正式接口主机白名单；不复用测试 `yunhuishou.vip` 或扩大为整个生产父域名 |
| pro106 `/data/supplyhub-prod/apps/env/supply-chain.env` | 仅 `SPRING_APPLICATION_JSON` 中华昇开关 `false → true` | 消除高优先级覆盖；其它环境变量及 JSON 字段逐值不变 |
| pro106 `supplyhub-prod-supply-chain` | 保持原镜像，正常 stop → rm → create → start 各一次 | 使启动层与启动期条件装配一致；只重建该服务，保留宿主日志与 runtime 挂载 |

`allowed-hosts` 的实现还允许指定主机的子域名，不等于网络层精确主机隔离；连接器 baseUrl 本身固定为上述正式 HTTPS origin。本方案不修改云安全组、DNS、代理、SSRF 实现或系统权限。

**华昇开关 true 不是“仅注册元数据”。** 它同时装配真实 HTTP 客户端、runner 与 Timer handler；这些对象的注册不等于开始执行。禁止通过伪造已发布 SQL 或另起共库应用绕过这一事实。若必须保持所有华昇执行组件都不注册，则当前配置方案不适用，需要另审代码拆分及新制品。

### 2.2 保持关闭或不修改

- Timer、Outbox、catalog sweep、OpenAPI、XXL 保持原有效值 false；`AIFULI_SUPPLY_CHAIN_OPENAPI_ENABLED=false` 保持；直充迁移 gate 保持 CLOSED。既有 mock、RTmart、其他渠道与文档开关不动。
- `aifuli.supply-chain.fulfillment.public-callback-base-url` 保持原值。本轮只保存连接器相对 callbackPath；后续如获准启用履约，才另行补正确的生产基础地址并开放、验证实际回调入口，不能复制卡管 notify-url。
- 不改 gateway Data ID、网关容器、pro140 Nginx、前端包、DNS、TLS、共享 Redis、ELK 或其他进程；不添加公网回调、open-api 或 app-api 路由。
- 不创建或修改商品、供给、库存来源、定价、选品、项目授权、路由、账户、资金预留、账本、订单、履约操作及资产；不调用订单受理、人工查单、补取卡等写接口。
- 不调用华昇任何接口，包括获取 token、余额查询、查询订单或下单；连接器 validate 是本地配置/凭据检查，不是供应商认证探针。
- 现有 nonce 清理、直充频控补偿及启动回填不在本次新增或关闭范围内。重建会再次运行既有启动生命周期，不能声称“绝对无后台线程或数据库副作用”。若用户要求连这些既有维护也全部停止，本方案不执行，另审代码与制品。

### 2.3 为什么本次只能止于校验、不发布

既有 `ConnectorPublicationService.publish` 除推进连接器当前版本、映射及发布记录外，还会追加一条 `SUPPLIER_CONFIG_PUBLISHED` / `LOCAL` / `supplier-config-cache-invalidation` Outbox 事件，遍历已发布 Offer 登记技术物化 Timer，并同步通知定价依赖变化。Timer/Outbox 开关关闭不阻止登记，同步定价处理也不能靠关闭消费者阻断。当前18条 Offer 即使没有履约版本，也仍在发布服务的处理集合内。

因此本次不调用 `/connectors/publish` 或退役接口，不修改 Offer 来规避这些副作用，不以 SQL 伪造已发布状态。凭据、草稿、映射初始化和校验按已审源码只写配置、能力、校验审计及编号，不走上述发布分支；执行前仍须核实运行制品合同。

**交付边界：** “正式材料已录入且本地校验通过”不等于“正式履约配置已生效”。连接器 `current_version_id` 保持 NULL，版本 status=VALIDATED(5)、validationStatus=10，映射保持草稿 status=0。发布和随之发生的供给/定价处理需要另一份明确批准，本单不得续做。

## 3. 供应商配置的固定内容

| 字段 | 本次值或来源 |
|---|---|
| supplierCode | `SPL_001`，始终绑定生产 id=1；不新建或改名供应商 |
| connectorCode / setCode | 供应商内新编号 `HUA_SHENG_PROD_V1`；写前查不存在，若出现同名对象先核查，不覆盖 |
| adapterType / protocolVersion | `HUA_SHENG_ORDER_V1` / `V1` |
| baseUrl | `https://coupon-api.jshstkj.cn` |
| merchantAccount | 在受限进程内从卡管生产 `supplier.huasheng.app-id` 映射，不写文档或日志 |
| credentialSetCode | `HUA_SHENG_PROD_V1`；`credentialSlotNo` 不传，服务端生成 `credential_set_id`，`credential_slot_id` 必须为 NULL |
| 三项凭据 | `appSecret` ← 正式 `app-secret`；`privateKey` ← 正式 `private-key`；`callbackPublicKey` ← 正式 `callback-public-key` |
| 凭据写入参数 | `providerType=ENVELOPE`、`activeSecretVersion=1`、`secretRef` 不传；`secretValue` 仅内存入参，maskedHint 使用不含原文片段的本地识别文案 |
| connectTimeoutMs / readTimeoutMs | `10000` / `20000`，与卡管生产及中台测试一致 |
| rateLimit / concurrencyLimit | 沿中台测试配置 `100` / `20`，仅为本地配置参考，不冒称已核供应商正式额度；本轮不产生流量 |
| adapterConfigJson / extraConfig | 字符串 `{}` / `{}`，Schema 版本由服务端选择，不另添 token、密钥或支付参数 |
| callbackPath | `/callbacks/suppliers/huasheng`；完整地址以后按真实生产版本 ID 拼接，禁止沿用测试 id=4 |
| 能力 | 精确声明 `ISSUE_ASSET`、`QUERY_ORDER`、`RECEIVE_CALLBACK` |
| 状态映射 | 用当前适配器模板一次初始化：CREATE 4 条、QUERY 4 条、CALLBACK 2 条；全部 `terminal_flag=0`；WAIT/SUCCESS→ACCEPTED，FAILED/CANCEL→RESULT_UNKNOWN；CALLBACK 仅 SUCCESS/FAILED |
| 错误映射 | 0 条，不补退款、切供或自动重试规则 |
| 校验有效期 | `validMinutes=30`，记录真实 validatedAt/validationExpiresAt；本次不发布，不为了等待发布反复刷新有效期 |

`RECEIVE_CALLBACK` 是连接器声明的能力，不表示本次已经开放或验证公网回调。最终交付应明确标记“正式材料已录入、曾通过本地校验、连接器未发布、交易及回调未开放”，并展示校验是否已过期。当前 validate 只接受 DRAFT，已验证版本不能直接再次 validate；后续发布前的新有效校验流程另行规划，不改 SQL 或跳过有效期检查。

## 4. 写前核对与备份（执行阶段第一检查点）

- [ ] 取得针对本文第 2、3、5、6 节的明确批准；确认仅供应链管理功能短暂不可用，正常 stop 预算 45 秒、启动就绪预算 180 秒，不自动循环重启。
- [ ] 通过正式系统取得有供应链配置权限的既有管理会话；使用正确租户身份。会话只在受限内存中使用，不复制测试 token、不创建账号或授权、不在对话粘贴密码和 token。
- [ ] 重新确认 pro106 主机、生产 namespace/group/Data ID、`supply-chain-prod` 实际数据源及 `SPL_001/id=1/华昇通/status=10`；三个配置查询 GET、数据库均保持来源与目标分离。
- [ ] 确认生产已有 `aifuli.supply-chain.security.key-version=prod-v1`，`envelope-key-base64`、`fingerprint-key-base64` 各可解析为32字节，并与原生产材料一致；保持既有注入渠道，不生成、轮换或复制测试主密钥。核实凭据接口现有日志保护不记录 `secretValue/secretRef`；不满足时停止另审，不能通过带秘密试请求来检查日志。
- [ ] 对比供应链实际镜像及运行 JAR，与本次候选流程所依据的源码/字节码：华昇条件装配、凭据项合法键、创建/校验无供应商外呼及供给事件、发布副作用一致。确认当前制品无待执行 Liquibase 变更；如有迁移，不以容器重建顺带执行。历史只读快照不能证明所有运行字节码行为；若不一致，修订执行单后再审批，不直接运行源码推断的流程。
- [ ] 在只读事务内核对目标供应商连接器及凭据集仍为 0；保存18条已发布 Offer 的字段快照及关联 SKU、定价、库存源基线，不改其状态或指针。出现关联变更、真实交易或别人新增配置时暂停，不覆盖。
- [ ] 核对生产无正在处理或等待处理的华昇履约/人工 Case 操作，逐项核实已有18条 Timer task 的任务类型、状态、关联对象与无消费事实，记录 Outbox、定价及其它业务数据基线。存在未解释的华昇存量待处理记录时暂停，不能仅凭开关为 false 认定无风险。
- [ ] 在本机 `.amp/in/` 新建本次受限窗口目录（0700，文件0600）；受限备份原 Nacos 正文、供应链 env、Compose、完整容器 inspect、镜像身份、挂载及日志/runtime 非挂载数据检查结果。记录真实 SHA，不将含秘密备份上传 artifact 或 Git。
- [ ] 候选 Nacos 多文档 YAML 语义只允许第 2.1 节两项差异；候选 env 完整变量及 JSON 语义只允许一个开关差异。比对其它四服务、Nginx 与所有保持关闭项均不变。写入前再次读原文防止并发覆盖。

已知只读 SQL 示例，执行时绑定从供应商查询获得的 id，不用拼接外部值：

```sql
SET SESSION TRANSACTION READ ONLY;
START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY;
SELECT id, supplier_code, supplier_name, status
FROM sc_supplier WHERE supplier_code = %s;
SELECT id, offer_no, platform_sku_id, current_version_id, status
FROM sc_supplier_offer WHERE supplier_id = %s AND status = %s ORDER BY id;
ROLLBACK;
```

第二条查询的 status 参数取 `OfferStatus.PUBLISHED=10`；不能额外加 `current_version_id IS NOT NULL`，因为真实发布服务也会处理无当前版本的已发布合作。其它核对 SQL 先读实库结构，再用已确认字段参数绑定查询；数据库只用于读取，不以 SQL 写配置。

## 5. 获批后的最小执行顺序

### 5.1 更新必要环境参数，仅重建供应链容器

- [ ] 通过 Nacos 正常鉴权发布唯一目标 Data ID 的候选正文并独立 GET 逐字读回。同步受限修改供应链 env 的唯一 JSON 开关，保留文件权限。写回结果未知时先读取状态，不重复发布。
- [ ] 用现有项目 `supplyhub-prod-apps`、`/data/supplyhub-prod/apps/compose.yaml` 解析完整模型。仅供应链服务的该环境值及派生 config-hash 可变化，其余四服务模型/镜像不变；Compose 文件本身不修改。不将展开后含秘密模型打印到终端。
- [ ] 正常停止 `supplyhub-prod-supply-chain`，确认退出、原注册消失、无原 Java 监听；发现强杀/OOM或关闭失败时暂停。保存现场后才移除这一停止的容器；不删除镜像、挂载目录或卷。
- [ ] 仅对 Compose 服务 `supply-chain` 执行 `create --no-build --pull never --no-recreate`，按受限备份比对新容器完整合同：原 Image ID、用户、入口、资源、网络、挂载、端口、Redis DB、restart=no 均不变，Env 仅上述一项变化；再 `start` 一次。不执行整栈 `down/up`。
- [ ] 核对 healthy、Started、实际监听 `172.19.64.106:58190`、生产注册唯一实例、实际加载的目标 Data ID；Liquibase 本次应无新业务迁移。有效华昇开关为 true，其余禁止开关仍为 false。失败不继续录入凭据。
- [ ] 在正式会话中 GET `/admin-api/supply-chain/supplier-config/adapter-types`，确认华昇类型、三项凭据键、三项能力及模板计数；不调用执行器或供应商 API 验证装配。

启动层环境变化使新容器 ID/PID/启动时间必然变化；这不是允许其它配置漂移。入口和其它四服务不重建、不重启。

### 5.2 通过管理 API 补齐配置

API 基址：`https://supplychain.qihaofu.cn/admin-api/supply-chain/supplier-config`。每步必须同时验证 HTTP 成功与 JSON `code=0`，保存脱敏返回身份；请求秘密不写文件、命令参数、日志或报告。正式材料只在读取/写入所需的受限进程内存中流转。

| 顺序 | 请求 | 参数及验收 |
|---|---|---|
| 1 | `POST /credential-sets` | `supplierCode=SPL_001`、`setCode=HUA_SHENG_PROD_V1`；记录服务端新 id |
| 2 | `POST /credential-items`，三项各一次 | 按第 3 节写 appSecret/privateKey/callbackPublicKey；三项完整后才创建草稿，因为凭据集被版本绑定后不能追加项 |
| 3 | `POST /connectors/drafts` | 按第 3 节非秘密字段及内存中的正式 merchantAccount 构造；记录真实 connectorNo、connectorVersionId；不预设自增主键 |
| 4 | `POST /connectors/mappings/initialize` | 使用真实 connectorVersionId；返回初始化数 10，GET 映射核对精确模板及错误映射为空 |
| 5 | `POST /connectors/validate` | 真实 connectorVersionId、精确三项 capabilities、validMinutes=30、中文 reason；读取凭据且本地校验，无供应商外呼 |
| 6 | GET 列表、版本、凭据集、映射并停止写入 | 当前版本指针仍为 NULL；版本 status=5、validationStatus=10、映射 status=0，三项能力已记录；无 PUBLISH 记录；GET 不得回显秘密 |

出现超时或回执丢失时，先 GET 或只读数据库核对对应对象及事务结果；已存在不再次创建，已验证不重复校验。如发现已发布，视为范围外状态并停止，不能把它当成本次成功。不能自动换一个编号重做，也不能清理半成品后重试。

读回接口分别为：`GET /SPL_001/connectors`、`GET /SPL_001/credential-sets`、`GET /connectors/{实际connectorNo}/versions/{实际versionId}`、`GET /connectors/versions/{实际versionId}/mappings`。花括号表示上一步返回值，执行时必须替换，不将测试身份作为默认值。

窗口内协调暂停人工对 `SPL_001` 的配置及供给写操作，以区分并发变化，不修改权限或业务状态实现暂停。发现并发修改时停止验收并只读查明，不回滚他人变更。整个顺序中不存在发布步骤。

## 6. 验收与失败处置

### 6.1 验收检查点

- [ ] **数据配置通过：** 生产 id=1 原供应商主体保持不变；新增1个凭据集、3个可用 ENVELOPE 项、1个连接器及首个版本、10条草稿非终态映射、3项声明能力、0条错误映射。版本 status=5、validationStatus=10，记录校验有效期；连接器本体即使 status=10，也必须以 current_version_id=NULL、无 PUBLISH 审计确认未发布。真实主键均记录。
- [ ] **材料对应通过：** 必要时只读取新目标密文，在受限内存中使用生产主密钥及新 `setId|itemKey` AAD 解密，与正式来源三项逐项比较；只输出相等布尔值。merchantAccount 与正式 appId 相等。不要以 GET 的 maskedHint 证明真实密钥相等。
- [ ] **无新业务执行：** 重建后至少观察70秒，覆盖既有30秒频控维护周期；结合有效开关、运行线程、日志与只读数据库，确认 Timer/Outbox/catalog 引擎未启动，无新的 Timer execution、订单、履约操作、资产或资金变化。三项能力启用仅为元数据声明，不以此宣称交易就绪。
- [ ] **固有辅助写入可解释：** 正常管理访问/审计、编号分配与 VALIDATE/PASSED 记录单独记账。无本次发布事件、物化任务登记或同步定价变更；18条 Offer、关联定价与已有18条 Timer task 按前后快照核对，任务不执行、不消费、不清理。既有维护产生的变化按基线解释，不能笼统宣称全部数据库零变化。
- [ ] **外围未变：** 其它四服务完整身份与启动时间不变；Nginx、gateway路由、前端、共享组件配置未变；公网回调仍未开放；OpenAPI/Timer/Outbox/catalog/XXL及CLOSED门禁保持。不得用有效签名回调、报价、下单或查单制造验收证据。
- [ ] 将执行时间、配置 SHA、真实身份、各项 PASS/FAIL/NOT_RUN、辅助写入与遗留写入 `docs/集成测试.md` 新章节；只追加本轮内容，保留其已有未提交修改。原始配置、会话及密钥不入该文档。

本次没有代码、前端、依赖或迁移变化，不重跑构建或全量测试来替代上述现场核验；无源码变更不新增回归测试。如果实际执行需要代码、表结构或镜像变化，先退出本单范围重新评估。

### 6.2 失败与回退边界

1. **环境更新前失败：** 不写生产，说明阻断项。
2. **Nacos/env 更新后、容器移除前失败：** 仅在确认当前正文仍是本次候选时恢复已备份的两个对象；不覆盖他人并发修改，不改其它 Data ID。
3. **容器重建/启动失败：** 暂停所有配置 API；保持交易及后台开关关闭。获本单回退批准时，恢复原 Nacos/env，以原镜像和原合同重建供应链容器一次并验证；需要更改其它字段、镜像、重做迁移或更多尝试时另报批。生产库不恢复旧快照、不清库。
4. **部分凭据或草稿已提交：** 保留未发布配置及审计，不删除/改 SQL 伪造回退。经只读核查后按真实断点提出续做；不能把多个独立 API 当成一个可全量回滚事务。
5. **校验结果未知或验收异常：** 先读回草稿/校验状态、审计与业务增量，停止后续调用。若发现意外发布或范围外执行，获本单止损批准时仅正常 stop 本次供应链容器，保留全部数据和证据，防止继续处理；连接器退役也会写事件并可能影响供给，不作为无需复核的自动回退。业务退役、数据删除或恢复另审。

成功后保留环境装配和已验证未发布配置，不为“恢复关闭”把华昇开关改回 false，否则类型目录和正常配置管理会再次失去华昇元数据。交易及后台开关仍按第2.2节关闭。若用户要求华昇装配开关本身也必须保持 false，应暂停本方案，另审元数据与执行组件解耦；不能宣称本方案满足该额外限制。

## 7. 本次申请与交付状态

**后续需单独批准的动作：** 第4节预检通过后，按第2.1节更新一个供应链 Data ID 的两个参数、修改供应链 env 的一个JSON字段、使用原镜像只重建供应链容器一次；通过第5.2节管理接口仅补齐 `SPL_001` 的正式凭据和连接器并完成本地校验，停在未发布；接受正常配置、校验审计及编号辅助写入；按第6.2节允许受限环境回退或必要止损。执行记录同步 `docs/集成测试.md`。本段描述未来可审批范围，不是用户已经批准。

**不在申请内：** 连接器发布/退役、开放交易、后台消费、供应商调用、全局回调基础地址及公网回调路由、商品/供给/定价/资金变更、代码/依赖/镜像/数据库结构变更、其它进程重启、Git提交或推送。

**当前交付状态：** 仅本地执行方案与只读核对，生产变更 NOT_RUN；本方案中的写前门禁、容器重建和管理API步骤均未执行。正式授权、IP白名单、交易和回调联调继续 NOT_RUN；即使未来按本单完成，也仅能交付“材料已录入且本地校验通过”，不能称作生产履约已启用或已验收。

## 8. 实现依据

- `docs/superpowers/specs/2026-10-02-huasheng-fulfillment-adapter-design.md` §7.2、§12.3：正式配置录入和显式凭据集。
- `docs/superpowers/specs/2026-10-09-huasheng-type201-production-closure-design.md` §3.1、§9：华昇装配及启用边界。
- `docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md` §5.2：连接器发布后物化及定价关联。
- `docs/superpowers/plans/2026-11-11-pro106-r4b-controlled-restore.md` §28—29：现行正式站点和五服务贯通结果；早期loopback网关监听描述不是当前目标。
- `docs/superpowers/plans/2026-11-10-pro106-x6-services.md` §2 B4：既有维护生命周期，关闭业务引擎不等于绝对零后台。
- Java 生产源码（均位于 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/`）：`infrastructure/configuration/HuashengFulfillmentConfiguration.java`、`infrastructure/security/SupplierEndpointPolicy.java`、`tradecore/supply/application/{SupplierCredentialCommandService,SupplierConfigurationCommandService,ConnectorValidationService,ConnectorPublicationService,SupplierOfferPublicationService}.java`、`tradecore/supply/dal/mysql/SupplierOfferMapper.java`、`infrastructure/outbox/OutboxEventRepository.java`、`interfaceapi/admin/SupplierConfigurationAdminController.java`。

## 9. 用户授权发布与开启业务开关后的预检（2026-11-12）

### 9.1 新授权及仍需遵守的前置

用户已授权发布 `SPL_001` 正式连接器，并将前述保持关闭的华昇装配、Timer、Outbox、catalog sweep、业务 OpenAPI、XXL及频控门禁开启。该授权替代“不发布、不启后台”的旧限制；不需要再次要求用户重复批准同一动作。发布会影响18条已有合作的物化任务及定价，开启消费者会处理已有任务，不能声称仅影响新建连接器。

授权不等于已有部署前置满足。mock、demo、鉴权绕过、RTmart、淘宝渠道等无关开关不在“前述保持关闭”集合内。不能据“全部开启”跳过频控完整核验、伪造系统操作人、复制测试调度中心/密钥、停止旧卡管或生成真实扣款订单。

### 9.2 本轮实际核对结果

| 检查项 | 已验证事实 | 结论 |
|---|---|---|
| pro106运行容器 | 五服务healthy；供应链仍用 `sha256:e29ae0d3070bce4dd6dd68408bf623130308a605fdeb7be514ecff9210ca68e9`，启动时间未变 | 未重建或重启 |
| 生产库14:24快照 | 显式会话只读且一致性只读事务；连接器/凭据集仍0，18条Offer已发布但当前版本为空；订单/履约操作/Timer execution/Outbox均0 | 本轮无配置或业务写入 |
| 已有18条Timer | 全部 `SUPPLIER_OFFER_MATERIALIZATION`、status=0、attempt_count=0 | 开启Timer后会消费，不是未知下单任务；不可清理或伪造完成 |
| 生产XXL | 目标Nacos和启动层为关闭；源码及当前运行包均无XXL业务任务或依赖，详见§9.4 | 不属于华昇启用前置；单改true不会开启现有后台任务 |
| catalog | 目标配置未设置 `system-operator-id`；源码缺省0时无有效后台操作人 | 需指定已有合法系统操作人，不能猜管理员id |
| 频控门禁 | CLOSED/version0，verified_at、verified_artifact、identity绑定为空 | 没有完成覆盖核验；普通配置true不能替代READY |
| 离线核验入口 | `RechargeFrequencyMigrationService`要求真实 `DeploymentQuiescenceEvidencePort`、不可变制品及全调用方停写/旧SEND退出/Timer停止证据；main源码无生产端口实现 | 不可直接UPDATE门禁或用默认通过Bean绕过；即使空库也要完整空候选核验 |
| 华昇账号并行使用 | 用户已确认旧卡管华昇通道继续使用；旧卡管与中台拟共用同一正式账号 | 现有设计§3.1要求单账号单授权进程，但供应商多端授权/刷新语义尚未确认；不得据此擅停旧卡管或断言供应商禁止并行 |
| 管理接口会话 | 当前可用浏览器只有about:blank，无正式登录会话 | 需有供应链配置权限的既有正式会话；不读取浏览器磁盘凭据、不伪造token、不猜密码 |

以上仅为SSH、Nacos GET及数据库只读核对。Nacos鉴权token只用于读取配置，不是供应链管理端操作会话；所有原始凭据均未输出或保存到本文。

### 9.3 恢复执行的顺序和停止条件

- [ ] 旧卡管华昇通道继续使用。核实同账号双系统授权及刷新是否互相失效，以供应商协议或明确答复为依据，不以请求生产token试探，不默认停旧切换。
- [ ] 取得正式配置管理会话，确定catalog的既有系统操作人。正式材料和会话走既有安全渠道，不在对话提交秘密；XXL无现有业务消费方，不作为本次前置，也不为此建设调度中心或新增依赖。
- [ ] 为READY接入现有受控离线核验流程，核实实际生产制品具备的入口及部署证据；若需要新增离线工具或制品，先补相应设计与验证，不在当前运行进程注入代码或直接改门禁表。普通卡券不依赖手机号门禁，用户可选择将此项后置，但不能声称已全部开启。
- [ ] 前置满足后更新精确配置差异和受限备份，按原镜像、目标Nacos及env控制启动期装配；先保持业务入口关闭完成正式材料录入及本地validate，再在有效期内通过publish发布。读取真实乐观锁version，不以SQL补指针。生产回调基础地址使用 `https://supplychain.qihaofu.cn`，版本路径来自本次真实版本id。
- [ ] 核实gateway及Nginx所需精确业务OpenAPI/华昇回调路由、HTTPS及认证透传；只开放所需接口，不随 `AIFULI_SUPPLY_CHAIN_OPENAPI_ENABLED` 同时放开Swagger/文档。该变量在当前基础配置中兼管文档，必须保留显式文档关闭覆盖。
- [ ] 按已核运行配置方式启用业务消费者，观察物化、定价与缓存失效事件实际收敛，再放行业务入口；READY须通过其离线核验前置，XXL不承担这些任务。最终逐项标记实际启用状态、失败/死信及未完成项，不用容器healthy代表业务就绪。
- [ ] 验收区分“配置发布”“后台任务收敛”“入口及认证”“真实履约”。本轮不生成真实付费订单验收，不凭授权成功或配置保存成功宣称供应商下单、回调和资金闭环通过。日志、审计与真实配置身份同步 `docs/集成测试.md`。

**当前停止点：** 生产写入前。新指示已授权，不再重复询问是否发布；仍需核实同账号双系统并行约束、正式管理会话及catalog操作人；如同时启用手机号直充门禁，还须解决READY离线核验入口。XXL不属于华昇接入前置。未知项不能用测试材料、猜测身份或直接SQL补齐。

### 9.4 XXL实际依赖复核及旧卡管继续使用（用户后续确认）

用户已明确旧卡管华昇通道继续使用，不将停用旧卡管作为默认切换方案。新旧中台使用同一正式账号的并行授权及刷新失效语义仍未得到供应商证据确认；现有单账号单授权进程约束来自本仓设计，不能表述为已证实供应商禁止多端。不得为验证并行性向生产账号获取或刷新token，避免干扰仍在用的旧系统。

**纠正第9.2—9.3节XXL阻断判断：** 当前供应链服务没有依赖XXL执行业务，不能因配置中有 `xxl.job.enabled=false` 就将正式调度中心部署当作华昇接入前置。源码全供应链范围未检出 `@XxlJob`、`IJobHandler`、`XxlJobHelper`或任务注册；server POM未直接引入job starter。对pro106当前镜像的 `/app/app.jar` 进行内存只读检查：1,687个应用class与13个自有依赖JAR中未找到XXL任务注解、IJobHandler或注册引用，`BOOT-INF/lib`不含xxl-job-core或job starter。共享框架存在XXL自动配置不等于本供应链制品包含或使用该配置。

| 供应链后台职责 | 实际执行机制 | 是否需要XXL |
|---|---|---|
| 华昇履约、查单恢复及watchdog | PersistentTimer任务与华昇专用Handler | 否 |
| 供给履约版本物化，包括已有18条任务 | `SupplierOfferMaterializationTimerHandler`，由 `TimerEngineLifecycle` 扫描执行 | 否 |
| 本地事件/配置缓存失效投递 | `OutboxDeliveryEngine` 独立扫描与工作池 | 否 |
| 自动目录刷新 | `BuyerSelectionCatalogSweepLifecycle` 自有固定延迟执行器 | 否 |
| 手机号直充频控补偿 | `RechargeFrequencyRecoveryConfiguration` 自有周期执行器 | 否 |
| HMAC nonce过期清理 | `NonceStore.@Scheduled`，认证配置自行 `@EnableScheduling` | 否 |

后续应从华昇必要前置中移除XXL部署；若坚持将该无消费方的配置项置true，也不能称作已接入调度器或开启了业务任务。不为本次华昇启用新增job依赖或建设调度平台。当前没有改变生产XXL值、消费者、入口或连接器。其余真实前置仍需按对应契约核实，READY也不属于普通卡券的必要门禁。

### 9.5 五项开关职责纠正及正式履约目标（2026-11-12）

用户已明确配置目标是华昇通正式履约，而非只补字段或继续停在关闭状态。本节纠正§9.1、§9.3中把 `aifuli.supply-chain.openapi.enabled` 当作业务入口开关的判断：该属性只被 `SupplyChainOpenApiConfiguration` / `SupplyChainOpenApiProperties` 使用，控制 springdoc 分组及路径展示；项目下单 Controller 不以此条件装配。生产源码冻结归档内该配置类与当前源码完全相同。保持 false 不会关闭下单业务，开启 true 也不会开放 Nginx/网关业务路由。

| 配置 | 正式履约目标 | 已核职责与前置 |
| --- | --- | --- |
| timer.enabled | true | 持久任务扫描，供给物化、华昇后续执行、查单恢复及 watchdog；会处理已有任务 |
| outbox.enabled | true | 事务后本地事件投递，包括配置缓存失效；不是仅登记事件的开关 |
| catalog.sweep-enabled | 建议 true | 自动可售目录周期刷新及重试，不是华昇出站调用硬门禁；自动发布需有效的 catalog.system-operator-id，不能猜身份 |
| openapi.enabled | false | 仅文档；不为履约开放 Swagger |
| huasheng-fulfillment.enabled | true | 装配华昇履约；共用正式账号须同时 CARDSHOP 及实际可用的私网 Token 入口，不回退 DIRECT；按用户后续指示允许 HTTP，须先部署两端兼容新包，保留真实 pro106 来源白名单 |

本轮重新只读读取确认：五项在生产 Nacos 及 `SPRING_APPLICATION_JSON` 中均为 false，`AIFULI_SUPPLY_CHAIN_OPENAPI_ENABLED=false`；Nacos 未配置 catalog.system-operator-id。只改 Nacos 不会覆盖这五个启动层固定值，运行前必须一致化并重建容器。当前尚无本轮生产配置写入、构建、分发或升级。

用户另明确不考虑电影迁移；本轮改为生产冻结源码基线仅叠加已推送华昇统一授权补丁，保留生产 Nacos 3.1.0，迁移资源保持生产版本，不删除最新分支迁移或关闭 Liquibase 绕过。续行执行单见 `2026-11-12-huasheng-production-upgrade.md`。
