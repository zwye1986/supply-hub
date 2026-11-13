# 华昇统一授权生产升级执行单

**目标：** 让供应链中台生产 `SPL_001` 华昇通具备正式履约能力，同时保持旧卡管继续交易并唯一获取/刷新 Token。配置完整、连接器发布、必要消费者及回调可用才算配置目标完成；只写入来源枚举或继续关闭履约不算完成。

**依据：** `docs/superpowers/specs/2026-11-12-huasheng-single-token-authority-design.md`；用户已授权本轮中台生产 Nacos 配置、构建、镜像分发及升级。旧卡管代理/TLS 改造、生产数据库迁移、夹带其他未提交变更不在本轮既定步骤内，须明确确认。

**后续授权（2026-11-12 18:40 执行窗口）：** 用户明确“允许更新并重启 pro140，然后继续供应链中台升级”。先以现有正式 JAR 为基线，只替换已通过回归的 HTTP 兼容 Controller class，逐项核验其余 ZIP 内容完全相同；使用现有 startup.sh deploy 优雅停旧、保留旧包、启动验收。中台从隔离生产冻结源码组合九项华昇补丁及 HTTP 修订后重新测试、打包，保留 Nacos 3.1.0 及原迁移资源，仅构建升级供应链服务。正式连接器管理会话、目录操作人不伪造；真实订单不在验收范围。此授权不包含 Git 提交/推送。

## 1. 只读前检结果（2026-11-12）

- [x] pro140 当前 `cardShop-admin.jar` 包含 `HuashengTokenBrokerController`，PID 2550 启动于当日 17:23:17。旧卡管生产 Nacos 的 `supplier.huasheng.enabled=true`、`token-broker.enabled=true`、`allowed-remote-address=172.19.64.106`。
- [x] pro106 访问 `http://172.19.64.45:9191/internal/huasheng/token`，携带非法版本 Header 的无授权探针返回 **403、空正文、no-store**；该端口 TLS 握手为 `WRONG_VERSION_NUMBER`。只检验传输/拒绝边界，没有获取或刷新供应商 Token。
- [x] pro140 已检查的 Nginx 配置通过 HTTP 反代 9191，未找到保留真实 pro106 来源的专用私网 TLS 入口。现有公网 HTTPS 不能直接替代该前置，也不能将白名单放宽为 loopback/代理地址或关闭 TLS 校验。
- [x] 中台生产 Nacos `aifuli-supplyhub-prod` / `prod` / `supply-chain-server-prod.yaml` 的华昇履约目前只有 `enabled=false`；启动层 `SPRING_APPLICATION_JSON` 同样固定关闭。
- [x] 中台生产库 `DATABASECHANGELOG` 共 92 项，末项 `071-huasheng-case-retake`，锁为 0。最新 `origin/dev` 有未执行的 `072-project-movie-capability`、`073-movie-pricing-template`，分别修改两张能力表及新建三张电影定价表。不可借应用升级自动执行，也不可关闭 Liquibase、删迁移或标记已执行绕过。
- [x] 生产实际供应链 JAR 含五个 Nacos 3.1.0 组件；最新干净 `origin/dev` 尚无正式依赖固定，工作区存在其他工作留下的 BOM 修改。不能把干净 HEAD 直接构建当作生产等价，也不能夹带未提交修改；后续构建须明确保留已修复的 3.1.0，避免回退。

证据目录：`.amp/in/huasheng-upgrade-20261112/`；仅存脱敏配置摘要及只读迁移状态。原有未提交文件保持原样。

## 2. 完整目标配置，不发布不完整过渡配置

用户明确本轮目标是正常履约，不将“只增加三个字段并保持关闭”作为独立交付。完整配置归 `aifuli.supply-chain.huasheng-fulfillment`：

| 字段 | 完整目标 |
| --- | --- |
| enabled | true；必须同时消除启动层 false 覆盖 |
| token-source | CARDSHOP；不得回退 DIRECT |
| token-broker-url | 用户明确允许 HTTP，目标为 `http://172.19.64.45:9191/internal/huasheng/token`；两端支持 HTTP 的新包实际部署并验证前不启用 |
| token-broker-connect-timeout-ms | 10000 |
| token-broker-read-timeout-ms | 35000 |

- [ ] 统一授权入口落实后，写前重新核对正文及启动 env SHA，受限备份；发布完整配置并逐字节读回核验，不以 Nacos 保存成功代替运行装配生效。
- [ ] 正式供应商出站主机白名单、回调基础地址、Timer/Outbox 等履约前置沿原生产技术配置方案第9节完成；正式凭据/连接器须通过正常有权限的管理接口录入、校验、发布，不直接 SQL 伪造状态。
- [ ] 区分已发布配置、实际消费者收敛、接口可达与真实交易验收。无真实订单验证不能宣称已完成真实履约闭环；本轮不擅自下付费订单。

五项开关的源码核对以原执行单§9.5为准：Timer、Outbox、华昇装配目标 true，目录扫描建议 true 并配置有效系统操作人，`aifuli.supply-chain.openapi.enabled` **保持 false**，它只是接口文档开关而非业务入口。五项目前均被生产启动层固定为 false，Nacos 单独修改不足以生效。

当前仍保持原生产状态，无 Nacos/启动 env 写入。缺少正确入口时不能为了先开 true 而恢复中台自行授权。

## 3. 后续发布停止条件及续行合同

- [x] 按用户新指示取消两端强制 HTTPS：先更新设计，旧卡管现有 MVC 测试验证 HTTP/HTTPS 来源白名单及防伪造、中台现有 ContractTest 用公开生产构造实际请求本地 HTTP，并在装配测试验证 HTTP CARDSHOP 仍无直接授权管理器；先记录红灯再改两端最小实现，不新增协议开关。旧卡管48项、中台290项Test/架构及116项HTTP契约全部通过，两端 package 成功；命令和日志见集成测试文档最新章节。当前工作区打包只作编译验证，不将其当作已冻结的生产发布候选。
- [ ] 两端定向回归及 package 通过后，旧卡管须先部署允许 HTTP 的新包；再从 pro106 以非法版本 Header 验证私网 HTTP 返回 400、其他来源仍 403，不获取或刷新正式 Token。旧卡管新制品生产更新须单独明确窗口，不将中台升级授权扩展为旧卡管重启。
- [x] 用户已明确不考虑电影迁移：本轮采用已冻结生产源码基线（R3-A1 源码归档加生产 S16-A 安全补丁），仅叠加已推送的华昇统一授权提交中供应链模块九个源码/测试文件；不使用含电影迁移的最新全分支构建，不删迁移、不开关绕过 Liquibase。
- [ ] 核对上述源码归档和安全补丁哈希，保留生产 Nacos 3.1.0；核候选迁移资源与生产 JAR 完全一致，其他应用源码/第三方依赖无变化。不覆盖原工作区，不引入当前未冻结修改。
- [ ] 前置满足后补齐真实 `token-broker-url`；按既定启用授权同步 Nacos 和启动层配置，确保最终来源为 CARDSHOP，故障不回退 DIRECT。
- [ ] 只构建实际受影响服务；复用已核验生产运行层、仅替换 JAR，保持 linux/amd64、用户、入口、网络、挂载及资源合同。验证最终 JAR、配置/层继承关系及归档哈希后传 pro106；保留回退材料。
- [ ] 按用户既定授权重建受影响容器，核健康、Nacos 装载与注册、CARDSHOP 装配及其他服务未变，记录实际制品身份和未执行的业务验收；不通过真实订单或强制刷新来验证配置。

## 4. 本轮交付状态

2026-11-12 后续授权执行后，pro140 HTTP 兼容包更新及重启、pro106 生产 Nacos/启动 env 更新、供应链镜像构建分发及容器升级均已完成。原第1—3节保留前检/执行步骤的历史描述，实际结果以本节和集成测试文档最新章节为准；不再将“生产未更新”作为当前状态。

| 对象 | 已执行与核验 |
| --- | --- |
| pro140 | 旧 PID 2550 优雅退出；新 PID 21950，主页 HTTP 200。正式 JAR SHA-256 为 `6fbef85c48ef5d007ab6d037c0f5e444c98bd59e3f745370ff0b086185898451`；仅替换一个 Controller class，其他 ZIP 内容相同，旧包保留为 `.cardShop-admin.jar.20261112-184642.prev` |
| 来源校验 | pro106 经 HTTP 携非法版本返回 400、空正文、no-store；旧卡管 loopback 伪造来源头仍为 403。未获取/刷新正式 Token |
| Nacos | 保留现场已为 true 的四项开关，补齐 CARDSHOP、真实私网 HTTP 地址、10000/35000 毫秒超时、正式出站主机和回调基础地址；发布后独立读回逐字节一致，SHA-256 `86cb0402a9d4fdc7bf6fcb12f438091a4fe2db75d77f7137719274095057d6f2` |
| 启动层 | Timer、Outbox、目录扫描、华昇开关从 false 改为 true，与 Nacos 一致；OpenAPI 文档仍 false。仅这些四项 JSON 值变化 |
| pro106 | 新容器 `57deac97a869e07511b3f11dd72abd1e09898d5bbb77b20dc0657f539c3101e2`，19:03:35 启动并 healthy；Timer/Outbox/catalog 启动日志均存在，其他四应用及 Redis 身份/启动时间未变 |
| 镜像 | `aifuli/supply-chain-server:pro106-huasheng-20261112-http`；生产 Image ID `sha256:22fbb9a7daf47eb004d88d414f0089ec14d6a0b3104d9e60a4f8630595f74650`。保留原运行层，仅增加 JAR 层；运行 JAR SHA-256 `df97e4a67322ca6966b1f4a04358d82462e268f6408225e20590be35032b552e` |
| 迁移与测试 | 冻结候选 290 项 Test/架构、116 项契约及 package 通过；Nacos 3.1.0 保留，迁移资源与生产包一致，启动无新 changeset；库仍 92 项、末项 071、锁 0，未执行电影迁移 |

**19:15 阶段状态（后续发布结果见第5节）：** 当时生产凭据集、凭据项、连接器、连接器版本为 0；正常管理接口返回业务码 401，工具浏览器位于生产登录页。用户再次明确授权正式发布，仍须取得真实有权限登录会话，不能伪造 token、读取他人会话或以 SQL/进程注入绕过。目录扫描虽已启动，`catalog.system-operator-id` 仍未配置，不能宣称自动目录发布就绪。

**启用顺序副作用：** 本次在连接器尚未录入/发布前开启 Timer，18 条既有 `SUPPLIER_OFFER_MATERIALIZATION` 任务因连接器未就绪失败，最终每条尝试 5 次，累计 90 条执行记录，状态 60（死信）。订单、履约操作及供应商调用记录仍为 0。保留原死信和审计，不直接改表；后续正常发布连接器会以连接器发布修订为新幂等键登记新的物化任务，须核对新任务收敛，不能把旧死信改成成功。此顺序不作为后续发布范例，后续应先补齐/发布技术配置再启用消费者。

**剩余动作：** 正常登录后按既定方案录入三项正式材料、建草稿、初始化映射、校验并正式发布；以真实版本路径核实公网回调和项目下单路由，并补合法目录系统操作人，检查物化及本地事件收敛。当前公网项目下单仍被 Nginx 拒绝，华昇回调专用转发未新增，不得宣称生产交易就绪。没有真实 Token/订单验收，没有本轮 Git 提交或推送。生产受限回退材料位于 pro106 `/data/supplyhub-prod/apps/huasheng-20261112/`；脱敏现场证据保留于本机 `.amp/in/huasheng-upgrade-20261112/`。

## 5. 正式连接器已发布，履约验收未通过（2026-11-12 19:31 起）

用户完成生产管理端登录后，正常权限接口确认当前操作人 id=1、角色 super_admin。使用该真实会话依次调用建集、录入三项正式材料、建草稿、初始化映射、校验与发布；所有管理请求均 HTTP 200、业务码0，没有直接写生产数据库，没有伪造操作人。前一节的未登录／未发布待办已完成，不能继续当作当前状态。

| 已核验对象 | 结果 |
| --- | --- |
| 正式连接器 | `HUA_SHENG_PROD_V1`，编号 `CON_01M77RDTW8PSKY627S91HDH11N`，版本主键1／业务版本V1，当前已发布状态10、validationStatus=10、聚合版本1 |
| 正式材料 | 凭据集 id=1；appSecret、privateKey、callbackPublicKey 三项均 ENVELOPE 加密、可用状态10。在只读事务内以现有生产主密钥和身份AAD解密并与旧卡管当前正式配置逐项比较，三项及 merchantAccount 全部匹配；只保存布尔核对结果，不输出明文、密文或主密钥 |
| 能力和映射 | ISSUE_ASSET、QUERY_ORDER、RECEIVE_CALLBACK 全部启用；10条状态映射、0条错误映射；浏览器独立GET再次确认当前发布版本1 |
| 四项启动开关 | 19:34 再读 Nacos 与运行容器 SPRING_APPLICATION_JSON：timer.enabled、outbox.enabled、catalog.sweep-enabled、huasheng-fulfillment.enabled 全部 true；不再存在这四项 false 启动覆盖 |
| 文档开关及授权来源 | openapi.enabled 两处均 false，仅关闭Swagger分组；token-source仍 CARDSHOP，broker仍旧卡管私网HTTP地址，没有切回DIRECT |
| 运行身份 | 既有升级容器仍 healthy、身份和启动时间未变；本次连接器发布无额外重启或镜像替换，Nacos正文SHA仍为上一节记录 |

**发布后的实际失败，不能写作履约就绪：**

1. 正常发布生成18条新物化任务 id=19—36；19:34:05前每条尝试5次后进入死信 status=60、IllegalStateException。原id=1—18死信保留，累计36条死信、180条执行记录；18条Offer的当前履约版本仍空，不能声称发布后已收敛。
2. `aifuli.supply-chain.connector.allowed-adapter-types` 在生产Nacos、启动JSON、环境变量及冻结包默认配置均未配置。`AdapterTypeAllowList` 构造时读取、空值拒绝所有适配器；`prepareMaterialization` 遇拒绝返回null，外层抛出 `Offer execution connector is not ready`。需精确补 `HUA_SHENG_ORDER_V1`，并重建装配；单改配置不更新该final集合。任务审计仅存异常类，以上定位结合现场配置与已部署源码路径，不冒称取得完整异常堆栈。
3. 发布追加的Outbox事件 id=1，`SUPPLIER_CONFIG_PUBLISHED`／LOCAL／`supplier-config-cache-invalidation`，19:34快照 status=30、已尝试5次、IllegalStateException、published_at为空。已部署冻结JAR中该目标只出现在生产者，注册处理器无该目标；`OutboxDeliveryEngine` 对缺少处理器明确抛异常。后续Offer物化还会生产 `supply-availability-recalculation`，该目标同样没有消费者，不能仅补白名单后宣布完整成功。不得添加空消费者、直接标记发布或删除事件。
4. 真实版本回调路径 `/callbacks/suppliers/huasheng/1` 的公网GET返回HTML首页，缺鉴权材料的空JSON POST返回405 HTML；应用契约应为400纯文本拒绝，说明未到达应用。`/open-api/`仍404。只做无有效签名的拒绝探针，没有真实Token、真实下单或供应商回调业务写入。
5. `catalog.system-operator-id`仍未显式配置，包内缺省0；不能把当前管理员会话自动当作获指定的后台审计身份。

本次已完成正常正式发布与四项开关核对；正常履约目标仍被白名单、缺失本地事件消费者、公网业务路由和目录系统操作人阻断。修复消费者及设计受审计的物化任务恢复入口属于新增代码工作，不通过临时SQL或进程注入处理；现有管理API未发现物化Timer死信重放入口。原死信保留，不能再盲目重复发布同一版本或修改商业报价以触发任务。

脱敏证据：`.amp/in/huasheng-upgrade-20261112/connector-published.json`、`connector-post-publish-audit.json`、`business-published.json`。本轮未提交／推送Git，未改动无关业务或执行电影迁移。
