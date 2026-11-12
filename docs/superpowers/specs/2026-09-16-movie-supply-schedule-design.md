# 电影供给与排期底座详细设计

> **数据链路图解**：见 [全品类数据同步与采购商API拉取时序图](../../images/movie_data_sync_and_buyer_api_diagram.png)。

## 1. 范围与进程边界

本次补齐独立 `aifuli-module-movie-server` 的主数据持久化、JC/JY 只读供给接口、周期同步和 MongoDB 排期读写；不涉及锁座、出票、报价、商城接口或中台路由。继承 `docs/business/电影子系统与中台履约详细设计.md` 第 2、3.1、5.1 节。电影进程继续使用自己的 MySQL/MongoDB，不引入其它模块的表、Bean、多租户拦截或隐式 Feign 扫描。

六张平台表复用既有 `sql/mysql/movie/releases/1.0.0`，不修改已发布变更集。数据对象字段注释与原始 DDL 一致，主数据及 Mapping 在单个 MySQL 事务中幂等写入。禁用标准数据不会被同步自动启用，跨渠道更新不得覆盖已有映射关系。供应商缺项不构造虚假的标准编码。

## 2. 接入账号与协议

### test 环境 XXL-JOB 接入（2026-09-29）

测试调度任务配置补充：执行器 ID `22` 的中文名称由使用者改为“供应链电影子系统数据同步”，AppName 仍为 `movie-server`。在该执行器下为 `movieCitySyncJob`、`movieCinemaSyncJob`、`movieHotFilmSyncJob`、`movieSoonFilmSyncJob`、`movieScheduleSyncJob` 各创建一个 BEAN 任务，Cron 统一为 `0 0 3 * * ?`（调度中心时区每天 03:00，部署时应使用 Asia/Shanghai）。测试环境以手动触发为主，新建任务保持停止状态，保留每日计划供后续启用。任务参数留空、路由 FIRST、阻塞 DISCARD_LATER、过期 DO_NOTHING、失败重试 0、超时 0，不配置子任务。首次初始化仍按既有顺序执行；五任务同一 Cron 不保证执行先后，热映与待映共享 FILM 锁，手动执行需等上一任务完成。

电影测试环境在 Nacos `aifuli-supplyhub-test / test / movie-server-test.yaml` 显式启用 `xxl.job.enabled=true`，调度中心使用 `http://47.117.130.100:9090/xxl-job-admin`。执行器 AppName 为 `movie-server`，采用自动注册，监听端口为 `19191`；注册 IP 使用 Nacos 当前健康电影实例的内网地址 `172.19.64.105`，调度中心已有同网段执行器。实例迁移时须同步核对注册 IP 与调度中心到执行器的网络连通性。

通信令牌与该调度中心现有测试执行器保持一致，仅发布到目标 Nacos；后台管理员账号密码仅用于登录管理，不写入应用配置。仓库模板保留令牌环境变量占位符。执行器日志保存在 `${user.home}/logs/xxl-job/${spring.application.name}`，保留 30 天。

发布前备份远端原文，仅合并 XXL-JOB 节点，保留数据库、供应商及其他业务配置；发布后重新读取并核对。调度中心登记执行器不创建、启动或触发采集任务。电影执行器没有热重建机制，发布后须重启电影进程再验收自动注册和端口可达性。此次仅修改电影进程配置，不修改公共 starter、供应链启动、RPC、安全、事务或依赖边界，不触发供应链架构规则变更；验证记录见 `docs/集成测试.md#电影-test-环境-xxl-job-接入2026-09-29`。

### 数据库账号与渠道选择落地（2026-09-29）

供应链侧真实 MySQL 配置读取测试只装配独立数据源、凭证解析器和配置读取服务，显式关闭 Nacos Config、Discovery 及导入检查，防止测试因独立配置名未声明 `spring.config.import` 而在访问临时库前失败；运行态 Nacos 导入与鉴权保持既定配置。该隔离仅用于测试，不替代发布后的服务启动与 RPC 鉴权验收。

本节覆盖下方历史过渡方案。本次按已入库数据接入，不新增表或字段：`adapter_config_json` 的封闭字段为 `appId/channel/accountRef/minRequestIntervalMs`，JC 另含 `deliverMinutes`；明确将 appId 映射到 JC partnerCode、JY X-Ca-Key、LX app_id，merchant_account 保持原语义。适配类型为 MOVIE_JC_V1/MOVIE_JY_V1/MOVIE_LX_V1。

电影每轮从动态 Environment 读取逗号分隔的 `movie.supply.enabled-channels`（如 `JC,JY,LX`）；缺省或空串代表全部不采集，未知渠道/重复渠道报错。渠道在该轮固定，更新在下轮生效。旧 accounts 配置不再消费。

测试环境排障补充：`enabled-channels` 必须直接位于 `movie.supply` 下，不能放在历史 `movie.supply.sync` 节点内；后者不是当前渠道选择键，会使已部署新代码读到空渠道并记录 `accounts=0`。修正配置层级时保留使用者当前所选渠道（本次为 LX），不扩大采集范围。渠道生效后继续校验中台配置 RPC 的共享令牌、HTTPS 和账号发布前置条件，不能把空轮次成功等同于完成供给同步。

电影显式注册 MovieSupplierConfigApi，通过 GET `/rpc-api/supply-chain/movie-supplier-config/accounts?channels=JC,JY` 读取账号；中台只查本库供应商、连接器、当前版本和凭证槽，采用只读 REPEATABLE_READ 事务。必须满足主体启用、连接器启用、current_version_id归属正确且版本已发布、凭证槽启用；配置不完整或渠道无可用账号明确失败，不回退Nacos、不替换旧排期。非所选渠道不解析凭证。同一轮只读一次，固定 accountRef 和 `v{version_no}`，保持现有Mongo引用。

接口只面向电影服务，使用独立的共享令牌头 `X-Movie-Config-Token`，两端配置 `movie.supply.config-token`，至少32字符；默认空值拒绝调用，不复用供应商密钥。接口默认要求HTTPS（`movie.supply.config-require-https=true`）；仅受控本地联调可显式关闭，生产需端到端TLS或可信终止代理。关闭访问报文日志、Feign报文日志并返回no-store，DTO不生成包含密钥的toString。电影入站安全链不变，供应链仅精确放行该RPC的登录前置要求，方法鉴权仍必须通过。

测试环境共享令牌部署（2026-09-29）：按使用者要求，使用密码学安全随机源生成 32 字符令牌，将相同值显式发布到 Nacos `aifuli-supplyhub-test / test` 下的 `movie-server-test.yaml` 和 `supply-chain-server-test.yaml`，属性路径均为 `movie.supply.config-token`。真实令牌不写入仓库模板或文档；仅合并该属性，保留渠道选择、其他凭证和 HTTPS 策略。发布前备份，发布后确认两端值相等、长度为 32、其他配置未变。两端当前代码通过 Environment 读取令牌，配置刷新后的下一次调用使用新值；此项验证不替代部署版本、HTTPS 和供应商账号解析的完整联调。

凭证仍由现有ENV Provider在中台解析，返回应用标识与密钥给电影内存签名；不将秘密写入电影数据库、排期或Nacos账号列表。这不等于数据库已存密钥明文。当前仅供给采集支持每轮快照，不承诺ENV历史秘密恢复；后续订单版本冻结仍待总体设计实现。

本次不扩展管理端发布流程，已确认的初始化数据通过 `script/deploy/movie/activate-movie-suppliers.sql` 显式指向v1并设为已发布；不伪造validation_status=10或历史审计。读取时独立校验JSON类型、账号归属、超时、URL、协议参数与凭证。SQL仅准备不自动执行。运行态验证与测试边界维护在 `docs/集成测试.md`。

### 中台统一管理目标（2026-09-29，待实现）

供应商账号、应用 ID、密钥、接口地址、账号启停、超时、限流及配置版本统一由中台管理；电影服务通过受控内部接口获取指定账号及版本并继续执行协议签名和采集。具体配置表、应用 ID 字段缺口、接口安全、版本冻结及迁移顺序，以 [电影总体设计第 2.3 节](../../电影子系统与中台履约详细设计.md#23-供应商接入配置与现有-qihaofu-兼容边界) 为准。

中台复用 `sc_supplier_connector`、`sc_supplier_connector_version`、`sc_credential_slot`，电影库不另建账号凭证管理表，也不跨库读取中台表。当前中台凭证解析只支持 ENV；受控配置接口、电影消费逻辑及历史秘密版本解析尚待实现，不能把已有表等同于已完成电影接入。

目标态每轮同步从中台取得已启用、已发布且获授权的账号，固定 `connectorAccountRef/configVersion` 后执行；配置异常明确失败，不能回退 Nacos 或清空原排期。账号停用与历史操作授权由中台控制。XXL-JOB 启动注册全部 Handler 的规则保持不变，不增加同步总开关或分类开关。

迁移完成并通过验收后移除电影 Nacos `movie.supply.accounts` 及电影进程供应商凭证环境变量。Nacos 继续管理基础设施、服务发现、XXL-JOB 连接及停售策略。下节与第 8.1 节的 Nacos/环境变量方式仅描述当前过渡实现，本次文档修改不改变运行配置。

### MongoDB 默认库名与配置优先级（2026-11-05）

电影进程的 MongoDB 默认 URI 调整为 `${MOVIE_MONGODB_URI:mongodb://127.0.0.1:27017/supply-movie}`，独立数据库名统一为 `supply-movie`；同步对齐仓库 local Nacos 发布模板的 URI 库名，test 模板已使用该库名。仅修改电影配置及模板，不改变连接地址、认证参数、事务要求、集合结构或其它进程依赖，不触发供应链架构测试范围。现存数据库中的文档不会因默认值修改自动迁移，本次不发布远端 Nacos 或重启进程。

沿用当前 Spring Boot 3.5 Config Data 导入：成功加载的 `movie-server-${spring.profiles.active}.yaml` 中相同键 `spring.data.mongodb.uri` 覆盖本地 `application.yaml` 的值；命令行参数、JVM 系统属性、`SPRING_APPLICATION_JSON` 或 `SPRING_DATA_MONGODB_URI` 等更高优先级的同名属性仍可覆盖 Nacos。`MOVIE_MONGODB_URI` 仅在最终选中的 URI 值引用该占位符时参与解析，不能把它等同于 `SPRING_DATA_MONGODB_URI`，也不能声称它会覆盖 Nacos 中直接写定的 URI。Nacos 未加载或未提供该属性时，才使用本地占位符及其默认值。

配置验收以当前激活的 profile、namespace、group 与实际客户端目标库为准，不根据 Navicat 中已创建的集合/索引判断写入成功。Mongo 客户端按启动后重建连接验收，不承诺 Nacos 更新数据库连接后的热切换；验证步骤见 `docs/集成测试.md` 的“电影 MongoDB 默认库名对齐与配置来源验收（2026-11-05）”。配置优先级依据：[Spring Boot 3.5 外部化配置](https://docs.spring.io/spring-boot/3.5/reference/features/external-config.html)。

### 配置归属调整（2026-09-28）

> 当前代码的过渡部署方式；账号和凭证的目标归属以上述 2026-09-29 修订为准，代码迁移完成前仍需保留以下配置。

`application.yaml` 仅保留基础启动、安全、基础设施默认值及配置导入；`movie.supply` 和 `xxl.job` 统一放在当前环境的 Nacos 配置 `movie-server-${spring.profiles.active}.yaml`。本地 `local` 也启用 Nacos 配置与服务注册，命名空间为 `aifuli-supplyhub-local`、分组为 `DEFAULT_GROUP`；`test` 使用 `aifuli-supplyhub-test`、分组为 `test`；`dev` 沿用环境变量指定连接位置。

仓库中的发布模板为 `script/deploy/movie/movie-server-local.yaml` 和 `movie-server-test.yaml`，提供三渠道账号与 XXL-JOB 执行器配置；dev 可复用模板中的 `movie`、`xxl` 节点。三个账号默认关闭；发布模板时保留目标环境已有配置，禁止将示例开关覆盖到已启用账号。账号列表按整份替换，不跨配置源逐项合并；账号参数中的超时、JC 订单类型和空绑定列表复用 `MovieSupplyProperties` 默认值，不重复配置。

渠道账号的启停、版本、地址、限流与执行器连接参数由 Nacos 维护，密钥仍由进程环境变量读取，Nacos 只保存凭证环境变量名。保留已有模板的显式 `stop-sell-before-start=45m`；账号与执行器的 `MOVIE_*` 占位符随配置迁至 Nacos，需要直接在 Nacos 管理时可改为明确值。Nacos 导入维持 optional 语义：远端业务配置缺失时账号列表为空，执行器默认关闭，基础连接仍按本地默认值；不能将进程可启动误认为已完成同步配置。

五类任务没有业务总开关或分类开关，启停及执行时间全部由 XXL-JOB 调度中心管理。账号及执行器配置按发布后重启验收，不承诺热切换；只有 `stop-sell-before-start` 继续支持刷新后下次查询生效。此次仅调整电影进程配置归属与 local 接入方式，不改安全策略、事务、RPC 注册、数据库结构或供应链依赖，不触发供应链架构规则变更；静态检查之外的 Nacos 加载及调度验证见 `docs/集成测试.md` 的“电影配置迁移到 Nacos 验收（2026-09-28）”。

2026-09-28 新增影乐星 `LX/lx`，协议、全国影院采集与排期差异以第 8 节为准；前文 JC/JY 的 `success=true` 要求不适用于 LX。

账号按稳定 `accountRef` 标识，包含渠道 JC/JY/LX、配置版本、启停、URL、连接/读取超时和凭证版本。目标态从中台内部接口获取，当前过渡实现仍绑定 `movie.supply` 并通过环境变量读取凭证。账号可记录项目/采购商绑定引用；当前任务只采集供给，不执行账号路由。不同账号的排期独立保存；主数据 Mapping 使用供应商范围 ID，与既有六表契约保持一致。禁止复制参考仓库中的凭证或关闭 TLS 校验。

协议优先依据用户提供的佳意、今晨 API Markdown，旧 `qihaofu/qihaofuAdmin` SDK 用于补充线协议参考；冲突见第 7.5 节，未对生产供应商发起请求：

| 数据 | JC | JY |
| --- | --- | --- |
| 城市 | GET `/getAllCity?type=0`，`data[]` | POST `/api/city/list`，`data[]` |
| 热映/待映影片 | GET `/getMovies`、`/getFutureMovies`，`data[]` | POST `/api/film/hot/list`、`/api/film/soon/list`，`current` 分页，`data.records/total` |
| 城市影院 | GET `/getCinemas`，`cityId/page`，当前 `data.data[]`，兼容旧 `data[]`；固定每页1000 | POST `/api/cinema/batch/list`，`city_id`，`data[]` |
| 影院排期 | GET `/getShows`，`cinemaId/deliverMinutes`，影片→`dates[]`→`list[]` | POST `/api/show/batch/list`，`cinema_code`，`data[]` |

JC 签名：加入 partnerCode，参数键排序，值按参考实现 URL 编码（额外替换 `*`、`+`），拼接 `&key=密钥`，UTF-8 MD5 大写。JY：POST 表单，`Accept: application/json`、`Content-Type: application/x-www-form-urlencoded; charset=UTF-8`，签入 x-ca-key/nonce/timestamp，按参考 SDK 的规范串计算 HMAC-SHA256/Base64。签名头名称及 Content-Type 必须与参考源码复核一致。

HTTP 必须同时验证状态码、`success=true` 和数据结构；缺字段或失败不能解释为空列表。分页设置上限并检测重复页，失败中止当前账号的本阶段；仅成功完整响应允许撤销旧排期。请求日志只记录账号引用、渠道、接口、业务参数与耗时、错误码/数量摘要，不输出鉴权参数及完整报文，高频明细使用 debug，失败按每轮汇总。

## 3. 主数据映射

优先使用已建立的 Mapping；标准城市按行政区划码、影片和影院按专资编码建立唯一键。供应商原始 ID 与标准编码分别保存。编码变更与已有映射冲突必须报错，不能静默改绑。

以下规则按 API 文档及明确证据实现；历史假设必须单独标明：

- JC 城市以 `cityCode` 为渠道 ID、`adCode` 为行政区划码；先同步所有 JC 城市，再同步 JY。JY 使用 `JyCityRegionMapper.xml#updateinitData` 的同名匹配思路，但仅当城市名精确匹配唯一标准城市时建映射，不沿用 `MIN(city_code)` 任意选取。不做模糊匹配或删除“市”等后缀。
- JC API 明确热映/待映/排期的 `filmId` 是专资编码，旧 filmCode 已转用 filmId；同时保留原始 filmId。待映缺原始 ID 逐条报告未映射，不伪造 ID。JY 使用 `film_code`。不按影片名称合并。
- JC 影院标准编码只使用 `standardId`，缺失时只能复用明确 Mapping，不再按 cinemaId 位数猜码。请求 `/getShows` 仍使用渠道 cinemaId，与标准编码分离；JY 用 `cinema_code` 拉排期，保存原始 `cinema_id`。
- 无法唯一解析的记录跳过并汇总缺失类型和有限条原始 ID；可人工补齐既有 Mapping 后重跑。含未映射场次的影院快照不做删除，避免不完整转换被误判为供应商撤场。

## 4. 排期文档与一致性

集合保持 `cinema_schedule`；v2 主键为渠道、账号引用、原始影院与供应商 showId 的无歧义编码组合，保存 `connectorAccountRef/configVersion/supplierCinemaId/supplierFilmId/schemaVersion`。使用标准影院编码、影片编码、NFKC 后去标点空白的影厅名、保留小数的 Instant 计算 showGroupId 的 MD5，各分量独立编码。供应商时间按 Asia/Shanghai 解释后存 BSON Date，不依赖主机默认时区。

所有已知价格用 BigDecimal 验证非负并精确约束两位小数，明确写为 Decimal128；JY 成本取 settle_price，JC 基础成本取 minSettlementPrice，禁止用 minSalePrice 冒充采购成本。JC `disableFlag` 仅表示特惠购票不可用，原样保留标记；特惠不可用时基础成本置空，但保留快票选项与顶层快票价格，不据此误删整场供给。JY 分区价由适配器解析专有分隔格式；JC 按已知字段白名单转换，取消字段名包含 price/fee 等泛化推断。未知字符串/标识保留，不用于报价。原始引用不对 C 端暴露。

以账号+影院为完整快照刷新范围。外呼前取得刷新 revision，完整解析及映射后，将版本条件更新、批量 upsert、差集清理纳入单个 Mongo 事务。失败不会留下部分提交的场次；提交结果未知上抛后由新轮次重新拉取，不承诺 MySQL/MongoDB 分布式原子事务。真正成功的空响应会清除此账号该影院的排期。上游返回的有效排期均入库，停售及供给禁用只在对外查询过滤，具体见第 8.3 节。保留 createTime，刷新 updateTime；token 差集清理避免超大 `$nin` 参数。拓扑、失锁在途窗口及迁移要求见第 7.2 节。

当前规则见第 8.3 节：取消停售 TTL，上游有效排期不因停售或禁用而拒绝入库；在售查询使用 `showTime > now + 动态提前量` 和供给启用标记。部署脚本移除旧 TTL 并补充账号+showTime 索引，应用不自动修改数据库结构。

## 5. 同步调度与恢复

### XXL-JOB 迁移（2026-09-20）

五类 Job 改为 XXL-JOB BEAN Handler，复用 `aifuli-spring-boot-starter-job`，Handler 名依次为 `movieCitySyncJob`、`movieCinemaSyncJob`、`movieHotFilmSyncJob`、`movieSoonFilmSyncJob`、`movieScheduleSyncJob`。移除电影专属 Spring 调度器和 `@Scheduled`。2026-09-28 简化注册：五类 Job 和执行边界均为普通 Spring Bean，不设置任务注册条件；XXL-JOB 执行器启动时统一发现并注册全部 Handler。删除 `movie.supply.sync` 总开关、分类开关及对应环境变量，旧值不再影响注册；任务启停、执行时间和手工触发完全由调度中心管理。

只保留共享 starter 的执行器基础设施开关 `xxl.job.enabled`，模板使用 `${MOVIE_XXL_JOB_ENABLED:false}`，与任何业务开关无关。执行器默认 AppName 为 `movie-server`，地址、令牌、端口、注册 IP 与日志路径沿用原配置。开启执行器仅注册 Handler，不自动创建或启动调度中心任务；首次初始化完成前保持调度中心任务停止。目标态每轮使用中台提供的可用账号，当前过渡实现仍筛选 Nacos `movie.supply.accounts`；账号来源与启停均不参与 Handler 注册。

调度计划统一由 XXL-JOB 管理；五类任务的执行时间均由使用者在任务管理中自行配置，代码不预设周期；调度中心 JVM 使用 Asia/Shanghai。排期不再提供应用内 fixedDelay 语义。删除应用中的 cron、zone、delay、initial-delay 配置，不再由应用启动自动触发。每个 Handler 只配置一个任务，路由选 FIRST，阻塞策略选丢弃后续调度，失败重试次数为 0、超时为 0、过期策略不补偿；单轮串行外呼及既有类别锁不变。

新增电影任务执行边界，记录 Handler 与调度编号；失败仍累计 `movie.supply.sync.task.failures`，沿因果链保留有界异常类型、SQL 错误码和栈位置，使用 `XxlJobHelper.handleFail` 显式回传失败，不把携带第三方报文的原始异常交给 XXL-JOB 日志。Service 手工调用仍抛出原始异常。移除 Spring 调度器后此边界承接原来的失败监控与脱敏职责，不改变服务和持久化逻辑。

仅影响独立电影进程的任务执行及执行器监听端口，不修改共享 starter、供应链启动/RPC/事务/安全配置，不触发供应链模块架构规则变更。上线前停止旧 Spring 调度实例、完成初始化并验证执行器连通，再在调度中心启用任务。下文原 Spring 调度计划与线程池说明为迁移前记录，以本节及 README 中的 XXL-JOB 配置为准。

调度入口统一放在 `com.aifuli.module.movie.job` 包，拆为五个 Job，分别调用 `service.sync.MovieSupplySyncService` 的单一数据类别入口。原 `MovieSupplySyncJob` 删除。任务仅负责触发，协议、持久化与业务编排留在 service 层。供应商旧代码只用于协议与行为核对，不沿用其任务组织和实现缺陷。

| 独立任务 | Service 入口 | 配置子节点 | 初始默认计划 |
| --- | --- | --- | --- |
| MovieCitySyncJob | synchronizeCities | city | 每日 02:00 |
| MovieCinemaSyncJob | synchronizeCinemas | cinema | 每日 02:40 |
| MovieHotFilmSyncJob | synchronizeHotFilms | hot-film | 每两小时整点 |
| MovieSoonFilmSyncJob | synchronizeSoonFilms | soon-film | 每日 02:20 |
| MovieScheduleSyncJob | synchronizeSchedules | schedule | 每轮完成后等待 10 分钟，启动等待 1 分钟 |

以上时间是新系统可调整的初始值，不是旧系统线上频率的还原。配置根为 `movie.supply.sync`；总开关默认 false，每个任务有独立 enabled，前四项使用 cron 和统一的 `zone=Asia/Shanghai`，排期使用 fixedDelay 与 initialDelay，支持独立频率和停用。任务失败由下一次自身计划或手工重跑恢复，不隐式重跑所有主数据。删除 master-delay/master-initial-delay；原 `MOVIE_SCHEDULE_SYNC_DELAY` 环境变量保留为新 schedule.delay 的默认来源，旧平铺的 schedule-delay/schedule-initial-delay 配置路径移除。变更需同时停止旧版本调度实例，不混跑不同锁协议。

日常调度不承担首次初始化：`synchronizeMasterData()` 保留为内部手工初始化入口，按城市→待映→热映→影院顺序调用独立入口，失败或锁竞争时中断，避免假成功；执行成功后可手工调用 synchronizeSchedules。该入口不注册定时任务，不绕过锁。城市初始化先 JC 后 JY；独立影院任务依赖已有城市映射，不顺带拉城市。首次部署必须先完成初始化，不把 cron 的先后时间当作依赖完成保障。

由电影专属 `ThreadPoolTaskScheduler` 提供五个线程，保证长时间主数据任务不占住唯一调度线程；每轮内部账号/影院请求仍为串行，暂不引入全国影院并发外呼。锁按电影库+数据类别区分 CITY/CINEMA/FILM/SCHEDULE，热映和待映共用 FILM 锁防止标准影片并发更新，其余类别可同时执行。抢锁使用 GET_LOCK 零等待，忙时抛出明确失败留待下次计划，不占用连接等待整个轮次。专属连接持锁至结束并显式释放，守卫在写入前检查所有权。电影 MySQL 连接池建议至少 10 个连接，为四个锁持有连接、业务事务及竞争请求留容量。

拆分后的并发边界：城市任务只写城市/映射，影院任务只写影院/映射，两个影片任务共锁且只写影片/映射；排期解析影片只读，有 Mapping 时校验 Mapping，无 Mapping 时允许按已有标准专资编码解析，不在读路径新建 Mapping。标准记录也不存在时本影院失败并保留旧排期。现有“热映优先且不回退”的状态投影没有足够业务依据，保留为待确认问题，不擅自改成另一套来源优先级，详见审查记录。

每轮按 city/cinema/hot-film/soon-film/schedule 分别汇总成功、失败、未映射数量和有界示例，失败向调度器抛出并保留原因。没有城市或影院映射时影院/排期入口显式报告前置数据缺失，不把空遍历当作初始化完成。不向 HTTP 开放无鉴权触发端点。本轮不增加订单补偿、余额任务，也不新增指定城市/影院同步入口。

## 6. 发布与验证

显式执行既有 Liquibase 迁移和 mongosh 索引脚本，配置独立库及环境密钥引用，再启动调度。当前仅修改电影进程，不触发供应链模块的依赖方向或数据所有权变化。按照用户要求不运行构建，按照仓库约定跳过电影模块单测；通过静态结构检查、差异审查和 `docs/集成测试.md` 的真实联调清单交付，真实数据库与供应商验收另行执行，不将静态检查标记为联调通过。

## 7. 2026-09-17 审查修订（优先于前文冲突描述）

### 7.1 证据等级与待确认语义

新电影中台是迭代优化。旧系统调用成功只证明某次输入可用，不能证明完整接口契约。完整问题清单、原代码位置、触发条件及影响见 [审查记录](2026-09-17-movie-supply-review.md)。

- 可保留的线协议兼容：JC SDK 排序及 MD5（空格特殊编码仍有冲突）；JY SDK 的表单、签名头及 HMAC 规范串；JY 用 cinema_code 查排期；JC 嵌套影片/日期/场次；disableFlag 仅适用于特惠。
- 历史假设而非协议事实：JY 同名城市自动绑定、渠道内多账号共用 Mapping、标准影片永久热映优先。用户提供文档后已按第 7.5 节解决 JC filmId 专资语义、移除 cinemaId 缺码回退、明确影院页容量；仍存在文档示例形态/签名/停售字段冲突，未用新猜测填补。
- 不改变五类任务、独立进程/库、安全链、手工初始化与周期任务的边界。MasterDataService 仍是六表事务边界，不为类大小增加接口。排期领域转换移到 service.sync 的 MovieScheduleConverter；CinemaScheduleDocument 只声明持久化集合与键，不再依赖供应商、配置和 MySQL 数据对象。

### 7.2 锁、快照与并发边界

MySQL GET_LOCK 是会话锁，连接池 close 只是归还代理。取得结果未知、守卫失效或释放失败必须淘汰 Hikari 物理连接，保留原异常和清理异常；锁 SQL 设置超时；中断或失锁立即停止整轮，不能降级为某影院失败继续外呼。每批 Mongo 写、删除及提交前检查守卫。守卫检查不是跨库 fencing：检查后仍存在正在执行的 I/O，不能声称失锁瞬间撤销在途操作。

为消除旧任务在 Mongo 多批写入/删除中交错破坏另一轮，新增 `cinema_schedule_refresh` 技术集合，以渠道/账号/供应商影院构成无歧义键。**在外呼之前**原子增加 revision，并冻结为本次刷新凭据；所有场次 upsert、差集删除和 revision 条件更新放入同一 Mongo 事务。新 revision 会使旧事务发生条件不匹配或写冲突，旧任务不得用旧响应重新申请 revision。事务失败保持原快照；提交超时视为结果未知，上抛后由新一轮重新拉取，不清空旧数据。成功空响应在事务内清空指定范围。

该改动要求 MongoDB 副本集或支持事务的分片集群，使用 primary、snapshot 读关注及 majority 写关注；不支持事务时明确失败，禁止退回非原子写入。排期轮次在任何供应商外呼前检查拓扑和两个集合是否已存在，避免全国逐院重复失败及应用隐式建集合；在售读取固定 primary/majority。事务内不外呼供应商、不等待限流。技术集合必须由部署脚本预建；应用不执行 DDL。单影院事务范围限制全国批量事务开销。当前 MySQL 主数据仍每条独立事务；不承诺 MySQL/Mongo 跨库原子提交。主数据仅更新采集字段，禁止把读出的映射标准 ID、标准编码、人工状态等整对象回写。

排期 ID 改为版本化、分量 Base64URL 编码的渠道+账号+原始影院+showId 组合，避免假设 showId 在账号所有影院全局唯一；配置版本仍是快照属性和查询约束。旧键排期只在新格式查询中被忽略，下一次成功影院事务清理同范围旧键；不做不可逆全库清空。showGroupId 保留总体设计的影厅归一算法，但改用无歧义分量并保留时间小数，不因拼接分隔符或截秒额外碰撞；名称归一仍只是候选聚合，不能代替锁座前物理核验。

### 7.3 协议转换、请求容量与诊断

- 金额转换取消字段子串及纯数字键推断。仅转换渠道各自白名单金额（JC settlementPrice_8/15/30，JY price/settle_price 等）；其它数字保留精确数值，字符串、标识原样保留，不把未知项用于报价。JY 特殊字符串先由适配器按协议解析；JC 嵌套 JSON 仅解包顶层约定结构，非空普通字符串不能当空供给。
- JC 快票 settlementQuickPrice 等已知顶层价格单独保留，disableFlag 不删除全场；禁用特惠的无效基础成本不阻断快票采集。标准成本不取 minSalePrice。已知金额严格非负、两位精度；未知 JSON 浮点数用 Decimal128 保存精度但不强行宣称是人民币。
- JY total 必须整轮一致、记录数恰好达到 total；变动、超总数、重复页、提前空页皆失败。JC 按文档定长页推导短页结束，重复页与页数上限失败不能解释为空结果；末页样本仍待验收。
- 账号间、五类任务间共享进程内账号请求间隔；间隔可配且可中断，不自动重试未知结果。不因串行影院循环就宣称存在全局限流，跨进程总配额需部署侧限制。轮次日志记录耗时和汇总；调度边界累计 Micrometer `movie.supply.sync.task.failures`，保留后续计划用于重跑，只输出安全异常摘要。服务方法仍向手工调用方抛出原始因果链；供应商异常原因不直接进入普通调度日志，Jackson 禁止附带原始响应片段。
- 全国耗时模型为 `账号数 × 影院数 × (平均响应耗时 + 请求间隔 + 单影院数据库耗时)`（更精确取间隔与响应的重叠），固定延迟另加在轮次之后。以一账号一万影院、平均每院 0.3 秒计，单渠道串行仅 HTTP 已需约 50 分钟；两账号约 100 分钟。30 秒超时连续故障可达每账号 83 小时，须监控及中断，不能凭十分钟 delay 宣称十分钟全国刷新。先测吞吐、QPS 和连接池，再另行设计分片并发。

### 7.6 排期有界并发与分段耗时（2026-11-05）

本节取代第 5 节、第 7.3 节中排期逐影院串行的约束。用户已确认当前 LX 接口无第三方限流并授权优化；仅该账号的中台发布配置将 `minRequestIntervalMs` 调整为 `0`，其它账号继续遵守各自间隔，不在电影代码按渠道覆盖中台值。账号仍在轮次开始时读取并冻结，正在执行的轮次不切换账号或配置版本；账号发布须沿用中台合法流程，不直接改写已发布配置或伪造验证状态。若发布产生新 `configVersion`，查询按既有规则排除旧版本排期，须安排完整重采，不将性能调参解释为允许复用旧报价。

**执行模型。** 新增 `movie.supply.schedule-concurrency`（默认 8，范围 1..32）、`movie.supply.schedule-queue-capacity`（默认 16，范围 1..1024），在任务开始时校验并冻结。每轮在 SCHEDULE 类别锁内创建固定线程数的独立执行器和有界队列，按账号顺序、影院主键分页处理；分页内通过完成队列收割结果并补充任务，未完成任务最多为并发数加队列容量。队列短暂满载时可中断地等待容量，不能使用 commonPool、无界队列或 CallerRuns 增加隐式并发。每页收敛后再读取下一页，不将全国影院或响应全部保存在内存。主数据四类任务仍按现有方式执行，账号请求闸门继续由五类任务共享。

**锁与退出。** 整轮仍由单个 MySQL 会话持有命名锁；守卫和释放串行访问该连接，检查失败须对所有线程可见。工作线程检查自身中断、轮次取消及调度线程中断，不能只检查提交线程。失锁、中断或基础执行器故障立即终止派发、取消待执行任务并中断在途任务；普通影院失败返回独立结果，允许其它影院继续。任务作用域关闭必须等待全部工作线程真正退出，再归还控制权给锁作用域；不能把 Future 已取消等同任务已退出，也不能因有限等待超时就释放锁。等待期间保留并最终恢复调用线程中断标记。不承诺瞬间撤销已发出的 JDBC/HTTP/MongoDB I/O，驱动不响应中断时可能延长退出等待；等待超过 30 秒仅记录一次提示，不提前释放锁。

**快照和汇总。** 每个工作线程独立申请刷新 revision、拉取完整影院排期并持有自己的 MongoDB ClientSession，版本条件更新、批量 upsert 和差集删除继续整院同事务提交，维持失败保留旧快照和成功空响应撤场的语义。不跨线程共享会话，不降低 snapshot/majority，不扩大删除范围，也不改变每批 500 条。工作线程只返回影院结果，调度线程统一更新成功/失败/未映射计数及有界异常示例，避免共享非线程安全集合。

**诊断与上下文。** 每轮聚合刷新版本、主数据读取、供应商请求、排期转换、MongoDB 提交、锁守卫的累计 `*ElapsedMs` 和计数，输出一次单行参数化 INFO 汇总；逐影院细节保持 DEBUG，不输出账号对象、密钥、签名或报文，不逐层重复异常。供应商阶段包含既有账号闸门等待和响应解析，MongoDB 阶段包含事务重试与守卫，guard 指标与阶段指标存在嵌套，并发累计耗时也不能直接当作整轮墙钟耗时。日志仍为电影本地文本，不宣称新增 ES 顶层字段或完成 ELK 接入。任务入口建立独立 traceId/executionId 并 finally 恢复原 MDC；原生执行器采用与 `MdcTaskDecorator` 等价的捕获、安装、恢复逻辑，避免为透传新增 monitor starter 依赖。

**配置与容量。** 主配置和 local/test Nacos 模板补齐并发及队列初值；发布/修改后按重启电影客户端所属进程验收，不承诺线程池热变更。MySQL 与 MongoDB 复用现有连接池，先以 8 路验收再按连接等待、接口延迟、事务耗时调整，配置 16/32 并发前同步评估数据库池余量。本轮不引入跨影院主数据缓存或批量映射预载，避免性能改造扩大人工启停/映射变更的可见性语义；后续按分段数据单独评估。

**账号发布缺口。** 已核查现有中台管理接口：`POST /connectors/drafts` 仅创建新连接器和 v1，不支持为现有 `lx-default` 创建后续版本；现有 `activate-movie-suppliers.sql` 也仅适用旧 v1 初始化，不能用于已发布 v2。故本次电影并发代码和模板不等于已经把运行账号设为 0；在补齐原连接器后续草稿创建能力或评审受控版本迁移前，该运行配置保持原值。本轮不扩展供应链版本管理接口，也不直接改写已发布版本、复制连接器或伪造摘要/验证记录。发布新版本会按现有 configVersion 隔离暂时过滤尚未重采的旧排期，应安排重采窗口。用户本次选择只交付电影改造，随后询问直接数据库调参的值；运行读取支持 JSON 整数字段 `minRequestIntervalMs=0`，下一轮账号快照生效，但原地修改已发布版本会造成摘要及校验发布记录不一致，不能据此标记正常发布完成。本会话不修改该远端数据。

**影响与验证。** 代码仅修改独立电影进程，不调整供应链实现、共享框架、RPC 注册、数据源/事务管理器或安全配置，不触发供应链架构门禁变更范围。遵守用户要求不运行构建，按仓库规则跳过电影自动化单测；差异/静态检查与真实并发、失败、取消、MDC 恢复和事务回归分别记录在 `docs/集成测试.md`，未执行场景标记 NOT_RUN。中台账号发布和真实第三方并发验收的结果另行记录，不能以本地代码完成代替运行态提速验证。

### 7.7 排期同步减少往返与跨页连续派发（2026-11-05）

用户授权直接优化同步性能。本节在第 7.6 节基础上调整排期执行模型，优先减少数据库往返与页尾空闲；仅修改独立电影进程，默认并发 8、队列 16、账号请求间隔、MongoDB 每批 500 条和 snapshot/majority 保持原有配置。

**单影院批量影片解析。** 每家影院取得完整供应商响应后，先校验场次 ID 唯一，再按供应商影片 ID 收集本影院所需映射。映射和标准影片使用 MyBatis Plus Lambda 条件批量读取，技术分片上限 500，全部查询位于一次只读事务中。已有 Mapping 必须解析到对应标准影片，悬空映射不能回退；没有 Mapping 时仅按该供应商影片首次出现的排期所携带的专资编码解析已有标准影片，不创建 Mapping。最终逐场检查供应商非空专资编码与解析结果一致，缺失、冲突与重复映射仍使本影院失败并保留旧快照。通常不超过 500 部影片时，影片读取由约 2F 条 SELECT 合并为 2～3 条；空排期不查询影片表。结果仅供当前影院使用，不引入跨影院缓存或页级主数据预载；影院、城市仍在本影院执行时读取，避免扩大人工启停、映射修改的可见性窗口。

**跨页有界执行。** 完成队列与未收割 Future 集合在轮次执行器内复用，每个账号结束前显式等待全部结果。调度线程按主键游标懒加载下一页（200 家），当前页提交完毕即可继续读取下一页，并在窗口有空位时派发，不等待本页最后一家影院。未完成任务总数始终不超过并发数加队列容量，额外仅持有一页映射；不缓存全国影院或响应。分页查询、游标推进、结果接收和汇总均由调度线程执行；游标只表示本账号的扫描进度，不作为持久化成功检查点。遇到空页后收割全部结果，真实线程退出后才能结束整轮；账号切换前仍等待当前账号全部任务结束。下一页读取异常按整轮异常处理，关闭执行器取消在途任务并等待真实退出。

**精简守卫。** 本地取消检查与真实 JDBC 锁检查分别暴露：转换循环逐场检查共享终止原因、调度线程中断和当前线程中断；批量影片解析前后也检查本地取消。移除逐影片真实锁检查和 replace 调用前紧邻仓库事务守卫的重复检查；仍保留刷新版本申请前后、供应商外呼前、每次事务回调入口、每批 bulkWrite、差集删除和提交前的真实锁检查。事务重试也必须重新执行上述仓库边界守卫，不缓存工作线程的锁有效结果。普通成功路径真实检查由约 F+B+7 次减少为 B+6 次（F 为本影院不同影片数，B 为 upsert 批数），不含页查询和等待期间的检查。调度线程维持 200ms 结果轮询及本地取消检查，无结果时真实所有权探测最多每秒一次；该限频仅适用于调度等待探测，不影响工作线程的写入及外呼边界。仍承认检查后在途 I/O 的失锁窗口，Mongo revision 条件和整影院事务继续负责旧响应防覆盖；不以探测间隔宣称跨库 fencing。

**计时、发布及验证。** 保持现有单行轮次日志和 MDC 捕获/安装/finally 恢复，不新增逐影院 INFO 或重复异常日志。conversion 继续包含影片解析，但变为本影院批量查询；guardChecks 只统计实际 JDBC 守卫调用，不包含内存取消检查。无新配置、索引、集合或数据迁移，不修改启动、RPC 注册、数据源、事务管理器、供应链实现或共享框架；影片解析的只读事务由逐影片收敛为单影院批量读取，需要检查连接池占用及映射异常回归。按用户要求不运行构建，按仓库规则跳过电影模块自动化单测；静态差异检查与待执行的跨页背压、失锁取消、MDC、事务回滚、成功空响应和性能对照均记录到 `docs/集成测试.md`，未运行标记 NOT_RUN。发布后先确认 MongoDB 实际使用内网，再以相同影院范围和实际成功提交统计对比吞吐，不承诺未经实测的十分钟全国完成时间。

### 7.4 迁移与验证约束

停掉所有旧调度实例后部署新代码/索引；确认 Mongo 事务拓扑后先单影院离线联调，再扩大范围。副本集条件、快照提交未知、失锁在途窗口、历史业务假设均是未验收风险。保持现有暂存区原样，重构只写工作区，不提交、不推送、不重新暂存；不运行 Maven、编译或构建，不连接生产数据库和供应商。电影模块按仓库规范跳过自动化单测，本次不修改供应链代码，因此无供应链测试变更范围；静态解析只能报告语法解析结果。

### 7.5 用户提供 API 文档后的契约校正

依据 `C:/Users/23088/Desktop/markdown/佳意电影API接口文档.md` 与 `C:/Users/23088/Desktop/markdown/今晨娱先森电影API接口文档.md`，本节取代前文仅依据旧实现的对应描述，先更新设计再调整代码：

1. JC §3.1 的 adCode 为必填标准城市码，缺失失败，不走同名补码；§4.1/4.2/4.7 明确 filmId 是专资编码，filmCode 已转用 filmId；因此影片与排期以 filmId 为标准码，不能反向优先旧 filmCode。待映可能尚无 filmId：记录进入未映射失败汇总，不能以片名或旧 filmCode 伪造供应商 ID，其他有效记录仍可同步。JC §4.4/4.5 区分 cinemaId 和 standardId，删除“八位 cinemaId 当国标”回退；缺 standardId 时只允许已有明确 Mapping。
2. JC §4.4 的当前影院列表是 `data.data[]`，兼容旧 SDK 的 `data[]`，不接受其它泛化包装；嵌套 success 若存在必须明确成功。每页固定 1000，基于该定长约定推导短页结束，满页继续请求，重复/超过固定页容量或上限失败。该结束推导需要联调样本最终验收。
3. JC §1.4 要求 `Accept-Encoding: gzip`，客户端显式解压；影院 GET 带表单 Content-Type。默认请求间隔改为 1100ms，为每分钟 60 次的最低等级留余量；适用于两个账号示例的保守初值，不宣称 JY 也规定该 RPM。文档允许的 JC 档位仅 8/15/30，配置验证只接受这些不重复值。
4. JY §2.6 的 area_price 不是 JSON，而是 `area:1,price:55.00,settle_price:55.00;...`。由 JY 适配器按分号拆分区、逗号拆字段、首个冒号拆键值，检查必填/重复分区与字段，保留分区原始 ID，price/settle_price 精确转换人民币元，错误使影院快照失败。影厅 ID 读取 hallCode。JY §1.4 明确相对图片需补 CDN 与尺寸，采用文档示例 `_80x80.jpg`，已经绝对的 HTTP(S) 地址保持原值。
5. JC §4.7 快票白名单应包含 settlementPrice_8/15/30，分区内相同字段同样转换；8/15/30 是猫淘直连/快捷/优选订单类型，不再当作统一出票分钟 SLA。旧设计 settle_8 等不是供应商字段，不再以示例冒充协议。基础成本仍来自 minSettlementPrice；disableFlag 仅特惠语义保持。
6. 当前成功 code 分别 JC=1、JY=200，除了 success=true 还核对业务码，避免互相矛盾的 envelope 被接受。JY 按文档 current/total 分页，current 若返回须匹配请求。

尚存冲突：JC 城市/影片/排期示例为单对象、旧 SDK 为数组；签名空格描述为 %20、旧 Java SDK 为 %2B；排期文档未列 stopPurchase。暂保持现有数组与 Java SDK 兼容规则，缺停售字段仍失败，禁止从“临场35分钟”自行推断全部购票方式的停售时间。城市同名绑定、账号间主数据命名空间、影片状态冲突/回退仍没有正式规则，已再次提出问题。JY 明确快慢票账号/场次不能混用，排期的账号隔离是必要约束，但不能据此证明三类主数据 ID 也必然共享或必然不同。

## 8. LX 影乐星渠道接入

### 8.1 范围与协议

账号来源说明：下文环境变量配置为现有实现；目标态由中台统一提供应用 ID、密钥及配置版本，见第 2 节。账号来源调整不改变 LX 签名和接口协议。

依据 `docs/integration/影乐星开放平台接口文档.md` 第 1、3 章，在现有五类只读同步流程中增加 `MovieChannel.LX`，持久化编码为 `lx`。锁座、出票、查单、退款、回调尚无现有实现，本次不扩展交易契约。继续只在独立电影进程内访问电影库，不新增 RPC、事务管理器、安全入口或供应链依赖，不触发供应链架构测试变更范围。

复用 `movie.supply.accounts`，`app-key-env` 在 LX 表示 `app_id` 的环境变量名，示例使用 `MOVIE_LX_APP_ID`、`MOVIE_LX_APP_SECRET`；地址默认 `https://api.yinglexing.com`，账号默认关闭。POST UTF-8 表单包含 `app_id`、秒级 `time`；排除 `sign` 与 null 值，键名按 ASCII 升序，以未 URL 编码的 `key=value` 用 `&` 拼接，追加 `&app_secret=密钥`，取 UTF-8 MD5 大写；最终传输时才编码表单。所有请求带 `Accept-Encoding: gzip`，复用现有按响应头解压能力、账号限流、超时和脱敏汇总日志。

LX 只接受 HTTP 2xx、`code=200` 且 `data` 非 null 的响应，不要求不存在于文档的 `success` 字段；JC/JY 的成功判断和签名保持各自协议。业务失败、结构错误不得降级为空供给。

### 8.2 主数据与全国影院

- 城市：`/openapi/getCityList`，`city_id` 为渠道 ID，`region_code` 为标准码，`region_name/pin_yin` 为名称与首字母；无热门标记，保留空值。不按区县或城市名称猜标准编码。
- 影片：`/openapi/getFilmList`，`status_type=1/2` 分别用于热映/待映；`id` 与 `film_code` 分别落渠道 ID 与专资编码，缺专资编码沿用现有未映射报告与人工 Mapping 恢复；`name/pic/duration/publish_date/director/cast/intro/film_types/grade` 映射对应采集字段。
- 影院：`/openapi/getCinemaList` 是全国全量接口，没有城市过滤参数。供给端口增加全国影院能力，默认关闭以保持 JC/JY 按城市调用与隔离失败；LX 每账号每轮只请求全国列表一次，逐条复用 `syncCinema` 解析 LX 城市映射并写入主数据，缺映射仍逐条汇总失败。禁止在每个城市循环中重复拉全国列表。
- `cinema_id/standard_id/city_id` 分别为渠道影院 ID、专资编码、渠道城市 ID；`county` 为区县名称，`address/longitude/latitude` 原样采集，无联系电话则留空；`fast_cancel` 只是预估售后能力，本次不当作履约承诺或影院可售状态。
- 全国列表先验证结构与重复影院 ID，再允许写入。城市同步顺序为 JC、LX、JY，先采集提供标准码的渠道，最后复用 JY 唯一同名匹配。
- 现有 channel 列为 varchar，无渠道枚举约束，直接容纳 `lx`，不修改已发布 DDL；DO 注释仍与原 DDL 一致。

### 8.3 排期映射与统一动态停售规则

`/openapi/getPlanList` 按 `standard_id` 请求，校验响应 `standard_id` 和 `cinema_id` 均归属请求影院；`film_id/film_code/show_id/hall_name/show_version_type/show_time` 映射现有字段。影厅 ID 未提供，保留空值。`original_price` 为网售原价，落 `netPrice`；`price` 为含税结算成本，落 `minSettlementPrice`，不得用 `nax_price/nax_price_st` 替代。

`schedule_area` 支持数组以及文档类型声明的 JSON 数组字符串；空值/空串视为无分区，非空非法结构、重复或缺失 area、缺必要金额均失败。分区金额白名单为 `original_price/price/nax_price/nax_price_st`，保持原字段名并转换 Decimal128；区 ID 保留原始类型。沿用完整影院快照、失败保留旧快照及账号隔离；停售与历史 TTL 按本节新规则调整。

2026-09-28 用户纠正：上游返回的有效排期全部入库，停售只影响对外输出。本节取代前文入库过滤、落库停售阈值和停售 TTL 规则。JC、JY、LX 统一默认开场前 45 分钟停售，配置 `movie.supply.stop-sell-before-start`（Duration，默认 `45m`，启动初值可用 `MOVIE_STOP_SELL_BEFORE_START`）；每次在售查询从 Spring Environment 读取一次。Nacos 刷新后下一次查询立即使用新值，无需重新同步或修改存量文档。负值、空值和非法时长使查询明确失败，不能影响采集；`0m` 表示开场时停售。

渠道适配器不再读取 JC `stopPurchase` 和 JY `stop_sell_time`，只提供真实开场和散场时间。入库不读取停售配置，不根据当前时间、平台停售或主数据禁用而丢弃上游有效场次；禁用条件归并为 `supplyEnabled` 快照标记，查询过滤该标记，以保留既有禁用不可售语义。协议错误、重复 ID、金额错误、映射冲突仍失败保留旧快照，不将无效数据伪造为有效排期。JC/JY 保留各自散场字段；LX 使用正整数 `duration` 推算散场。

影院排期、同场次、城市在映影片三个查询统一使用 `showTime > now + 当前提前量`（严格大于，临界点停售），保留账号、配置版本、schemaVersion 隔离和 `supplyEnabled != false` 条件（兼容原版本无此字段的已入库可售数据）。返回排期时按同一次查询的提前量计算 `stopSellTime`，不信任旧文档中的停售值，不回写数据库。

停止按停售时间物理删除排期，不新增未经确认的历史保留期限。新增显式 Mongo 迁移 `002-query-time-sale-policy.js`：移除单字段 stopSellTime TTL，添加基于 showTime 的三类账号查询索引；旧普通索引保留以避免不必要变更。应用采集前只读检查旧 TTL 是否已移除，不执行 DDL。新建环境先执行 001 再执行 002，已有环境停止旧实例后执行 002；历史已被 TTL 删除的场次需首次重新拉取恢复，之后动态阈值变更无需重采。新写入不保存 stopSellTime，并在 upsert 中 unset 遗留字段；仍沿用完整供应商快照的撤场清理，不承诺永久历史归档。

### 8.4 LX 配置适配器与管理契约（2026-11-04）

`MOVIE_LX_V1` 在供应链进程注册独立的 `MovieLxV1Metadata`，类型编码复用 `MovieSupplierChannel.LX`，解决已存在连接器在类型目录、版本详情和映射查询中无法解析的问题。该适配器只管理现有电影采集账号；LX 签名、HTTP 调用和五类采集继续由独立电影进程执行，不把电影实现依赖引入供应链，也不宣称已支持锁座、出票、查单、退款或回调。

- 凭据模式固定 `CREDENTIAL_SET`，启用项恰为 `appSecret`，必须为 `ENVELOPE` 且秘密版本为正整数。复用现有供应商归属、启停和身份快照校验，在草稿绑定、验证及发布时检查该约束；不接受旧槽或 ENV 回退，不修改已有数据库绑定。
- 连接器 Schema 为 v1，封闭字段为 `channel/accountRef/appId/minRequestIntervalMs`；渠道只能为 `LX`，`appId` 为非空、无控制字符且最长 128 字符的字符串，`accountRef` 匹配 `[A-Za-z0-9_-]{1,64}`，间隔为 `0..60000` 的整数。草稿创建、校验及通用运行时解析还检查 `accountRef=connector_code`、协议版本为 `v1`，与 `MovieSupplierConfigService` 的读取契约保持一致。应用密钥不能进入连接器 JSON。`extra_config` 只允许空对象，账号参数仍保留在 `adapter_config_json`。
- 当前没有已实现的通用订单 Capability，故能力集合、状态映射和错误映射均为空。元数据显式声明不使用订单映射，并拒绝追加映射；空模板不显示可初始化状态，直接调用初始化也明确拒绝，避免无意义地推进草稿版本。说明文本告知管理端真实边界。`validateOfferConfig` 和 `defaultExecutionProfile` 明确拒绝通用商品履约，不能虚构充值或发码执行画像。
- 通用校验请求允许空能力集合，但仍要求与适配器声明严格相等。验证、发布与通用已发布配置解析通过元数据声明区分订单映射要求：默认继续要求订单状态映射，只读采集适配器必须保持两类映射为空。华昇的封闭映射校验仍在验证、发布及运行时重复执行。
- 这次补齐适配器及通用流程对其契约的支持，不新增连接器版本编辑接口，不将现有已发布版本改写为草稿，也不执行凭据迁移、数据库修复、Nacos 发布或供应商调用。当前 LX 旧版本若缺正确凭据项或快照，配置 RPC 仍应明确拒绝；完整的原连接器新版本切换属于后续版本管理流程，不能用重复连接器或直接改状态替代。

验证覆盖 Spring 元数据发现、真实查询服务的版本详情 HTTP 回归、封闭 Schema 正反例、凭据绑定限制及只读映射发布条件；同步维护 `docs/集成测试.md`。不涉及 DDL、RPC 注册、事务管理器或安全配置变更，保留八进程边界。按用户要求本轮不运行构建，自动化代码、静态检查与实机验收分别记录，未执行的门禁不得记为通过。

#### pro106 R2独立单测验证（2026-11-11已批准）

上述“不运行构建”保留为原轮历史约束；本轮用户另批仅测试修复与本地复验，范围见`docs/superpowers/plans/2026-11-10-pro106-x6-services.md`§21.4。MovieLxConnectorLifecycleTest使用纯Mockito Mapper，必须自行初始化发布路径所需StatusMappingDefinitionDO、SupplierErrorCodeMapDO及SupplierConnectorDO的真实MyBatis表元数据，不能依赖其它集成测试先初始化全局缓存。沿用现有SupplierPricingDependencyEventTest模式，不改变生产发布逻辑或任何发布/拒绝断言。

分别在原客户端3.0.3与候选3.1.0独立新JVM中运行全部七项，再执行正常供应链单测/契约/架构及集成门禁；不以同JVM预热后的通过替代独立验证。只修改该测试及必要文档，不改正式依赖、SQL/checksum或生产配置，不连接生产、发布镜像、恢复服务、提交或推送。结果与未执行项同步记录于`docs/集成测试.md`。

### 电影密钥读取局部调整（2026-10-08）

本次仅修改 MovieSupplierConfigService 的密钥读取：依据当前已发布版本的 credential_set_id 读取既有凭据集与项，校验供应商归属、启用状态、唯一 ENVELOPE appSecret 项及 credential_item_snapshot，再复用 CredentialSetResolver 解密；返回材料用毕擦除。电影不保留 ENV 分支，其余账号 JSON、渠道选择和 RPC 契约保持原样。

配置录入、校验、发布、公共元数据、公共解析器、数据库结构和部署 SQL 均不在此次修改范围。读取前提是数据库已有正确的加密凭据集及版本绑定；此代码不能将当前槽中的值自动转为可用凭据。当前开发库是否满足前提尚未重新验证，本次不改库或部署。
