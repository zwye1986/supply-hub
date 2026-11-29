# ELK 应用日志查询实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: 执行时使用 `executing-plans`，按任务逐项验证；只有独立任务确需并行时使用 `subagent-driven-development`。本次用户仅授权拆分计划，不执行实现、安装依赖、菜单 SQL、远端配置、提交或推送。

**Goal:** 按修订设计，为内部授权人员提供原生应用日志检索、原快照详情和 traceId 关联，并证明权限、正文保护、分页正确性及资源回收成立。

**Architecture:** Vue 经既有 Gateway 调用 infra 只读接口，infra 以固定 REST 操作访问 ES 8.17，用已有 Redis 保存用户绑定的短期查询会话与资源占位。先验证硬 deadline、真实 PIT 协议和最小权限，再实现默认关闭的查询闭环；不改采集链路，不把日志服务放进供应链领域。

**Tech Stack:** Java 21、现有 Spring Web/RestClient、Jackson、Redis/Redisson、JUnit 5、Elasticsearch 8.17；Vue 3.5、Element Plus 2.13、Axios 1.16、Vite 8、现有 Node 原生测试工具。Spring Boot 实际依赖版本在 T0 用 effective POM 确认，不把根属性版本当作最终依赖版本；不新增依赖。

---

## 1. 执行边界与依赖

唯一需求依据：[修订详细设计](../specs/2026-11-04-application-log-query-design.md)。本计划只拆工作，不修改其参数或扩展范围。日志相关实现先读[全系统日志规范](../specs/2026-10-04-logging-standardization-spec.md)。

后端工作目录 `/Users/mac/codespace/supply-hub`，前端工作目录 `/Users/mac/codespace/supplychainhubweb`。下文后端路径相对后端根，前端路径相对前端根。文件表中的“新增”是未来实施目标，不表示文件已经存在。

| 阶段 | 任务与依赖 | 可观察交付与门禁 |
| --- | --- | --- |
| P0 先验验证 | T0 → T1 | 依赖/配置基线、真实 ES 协议与最小权限证据、底层 IO 截止方案；失败先修订设计 |
| P1 安全入口 | T2、T3 依赖 T0；T3 的截止实现依赖 T1 | Gateway/Servlet 不复制正文，缓存前限读，功能关闭仍保护路径 |
| P2 后端闭环 | T4 依赖 T2/T3；T5 依赖 T1/T4；T6 依赖 T5；T7 依赖 T6 | 默认关闭的 options → 首查 → 续查 → 详情 → close；真实多实例与故障门禁 |
| P3 前端 | T8 依赖 T4 契约固定；T9 依赖 T6/T8 | 局部安全错误、原生页面、快照生命周期和渲染验证 |
| P4 发布准备 | T10 依赖 T7/T9；T11 依赖 T10 且另获操作批准 | 幂等菜单脚本、回退步骤、测试部署证据；生产另审 |

T2 的共享路径保护可以在 T1 验证期间独立推进，但不得因此开放功能。T8 可在后端契约固定后与 T5～T7 并行；前端网络桩结果不能替代真实联调。T5 先贯通小数据的首查/关闭，再在 T6 扩展分页/详情，避免先造完所有内部类才验证 HTTP 链路。

**不可跨越的停止条件：** 底层 IO 不能按 deadline 结束、PIT 精确定位不成立、权限需扩成管理权限、响应正文保护未通过、Redis 计数状态丢失后无法核对残留资源，均停止启用。不得以增大全局超时、Future 超时但后台继续执行、放宽 mapping、清空配额或换成索引直读绕过。

**工作区注意：** 制定计划期间曾观察到 `docs/集成测试.md` 为 Git 未合并状态；交付前复查已无未合并项，ELK 的13项NOT_RUN仍在。本轮未处理合并或编辑该文件，不将其它任务的工作区变化算成本线程交付；实施前仍须重新检查状态，不得顺带提交其它任务改动。

## 2. 文件责任图与测试入口

为避免长路径遮蔽任务，下表定义唯一目录别名；任务内 `别名/文件` 均按此展开，不是待选目录。

| 别名 | 精确目录 |
| --- | --- |
| I | `aifuli-module-infra/aifuli-module-infra-server` |
| J | `aifuli-module-infra/aifuli-module-infra-server/src/main/java/com/aifuli/module/infra` |
| IT | `aifuli-module-infra/aifuli-module-infra-server/src/test/java/com/aifuli/module/infra` |
| F | `aifuli-module-infra/aifuli-module-infra-server/src/main/java/com/aifuli/module/infra/framework/logger` |
| C | `aifuli-framework/aifuli-common/src/main/java/com/aifuli/framework/common` |
| W | `aifuli-framework/aifuli-spring-boot-starter-web/src/main/java/com/aifuli/framework` |
| G | `aifuli-gateway/src/main/java/com/aifuli/gateway` |
| V | `/Users/mac/codespace/supplychainhubweb` |

| 单元 | 未来新增或修改位置 | 边界 |
| --- | --- | --- |
| 入口与配置 | 新增 `F/config/ApplicationLogProperties.java`、`F/config/ApplicationLogConfiguration.java`、`F/web/ApplicationLogRequestFilter.java`、`F/web/ApplicationLogBoundedRequest.java`、`F/core/ApplicationLogDeadline.java` | 默认关闭；功能路径在共享缓存前限读并建立截止；配置非法不拖垮 infra |
| 授权与 HTTP | 新增 `J/service/logger/ApplicationLogAuthorizationService.java`、`J/controller/admin/logger/ApplicationLogController.java`，VO 见 T4 | 可信身份组合、显式权限、无正文访问日志、严格接口契约 |
| 查询编排 | 新增 `J/service/logger/ApplicationLogService.java`、`J/service/logger/ApplicationLogServiceImpl.java` | 请求/会话状态转换，不访问业务表 |
| ES 协议 | 新增 `F/core/ApplicationLogEsClient.java`、`F/core/ApplicationLogIndexResolver.java` | 固定端点与操作、全候选检查、硬截止、响应限读、安全错误 |
| Redis 元数据 | 新增 `F/core/ApplicationLogSessionStore.java`、`F/core/ApplicationLogQuotaStore.java`、`F/core/ApplicationLogSession.java` | 查询引用与冷却占位分离、原子代次/锁校验、跨实例配额；不存日志正文 |
| 前端 API | 新增 `V/src/api/infra/applicationLog/index.ts`；修改现有 Axios 配置与请求封装 | 仅本接口显式启用局部错误契约 |
| 前端视图 | 新增 `V/src/views/infra/applicationLog/index.vue`、`V/src/views/infra/applicationLog/ApplicationLogDetail.vue` | 页面是状态所有者；详情组件只展示/复制许可文本，不私自并行请求 |
| 发布材料 | 新增 `script/deploy/aifuli-test/sql/system-application-log-menus.sql`；更新 `script/deploy/elk/README.md` | 仅生成幂等脚本与操作说明，执行及授权另批 |

复用 Controller 结构以 `J/controller/admin/logger/ApiAccessLogController.java` 为准；新 ES/Redis 测试不套用需要数据库的 `BaseDbUnitTest`。共享保护优先扩展已有测试，禁止复制一套全局异常或鉴权框架。内部类型按上述文件责任组织；若需新增共享 RPC/Servlet 适配或依赖，先完成 T1 的设计补充并取得所需批准，不在实现中悄悄扩展文件范围。

### 2.1 通用红绿与命令约定

每项实现按“行为用例 → 运行见红 → 最小实现 → 同用例见绿 → 直接受影响回归”推进。红灯必须来自预期行为不满足；类不存在/环境连接失败仅是脚手架进度，不算行为红灯。保留公共 HTTP、结果和权限的回归，临时体积/故障探针在记录证据后清理，不保留私有方法调用顺序断言。

以下均为**未来执行命令，本轮未运行**。在对应工作目录运行，使用 JDK 21。`-Dtest` 显式选择受影响测试；`failIfNoSpecifiedTests=false` 只允许 reactor 的依赖模块没有选中测试，必须再检查目标 Surefire XML 测试数大于零且未跳过，不能把空跑当 PASS。

```bash
# 后端根：新增 infra 非外部服务测试
mvn -pl aifuli-module-infra/aifuli-module-infra-server -am \
  '-Dtest=ApplicationLog*Test,!ApplicationLog*IntegrationTest' \
  -Dsurefire.failIfNoSpecifiedTests=false test

# 后端根：真实 ES/Redis 测试显式由 Surefire 运行，不假定 infra 存在 Failsafe profile
mvn -pl aifuli-module-infra/aifuli-module-infra-server -am \
  '-Dtest=ApplicationLog*IntegrationTest' \
  -Dsurefire.failIfNoSpecifiedTests=false test

# 前端根：执行真实模块/SFC的行为测试，不用源码正则替代交互
node --test tests/application-log-*.test.mjs
pnpm ts:check
pnpm build:test
```

真实服务测试由环境变量 `APPLICATION_LOG_TEST_ES_ENDPOINT`、`APPLICATION_LOG_TEST_REDIS_ADDRESS`、`APPLICATION_LOG_TEST_ENVIRONMENT` 指定**获准隔离**实例；安全开启的 ES 另从私密环境读取 `APPLICATION_LOG_TEST_ES_API_KEY`。只读应用 Key 与夹具维护身份分开，维护凭据不进入测试报告、命令参数或仓库。显式选择集成测试而缺少必要配置时应失败说明前置缺失，不静默跳过并报告成功。不把测试地址/Key写进业务默认配置。

## 3. P0：先证明协议与截止可实现

### T0：建立干净可追溯的实施基线

**依据：** 设计 §1、§10～§14。**文件：** 只读根/infra POM、现有启动与 RPC/安全配置、前端 manifest；后续证据写入 `docs/集成测试.md` 的 ELK 验收段，不创建第二份权威设计。

- [x] 记录前后端 HEAD、状态、适用 AGENTS 与已存在服务；确认集成测试文档冲突由所属任务解决，ELK 原有 13 项 NOT_RUN 记录未丢失。
- [x] 用 `mvn -pl aifuli-module-infra/aifuli-module-infra-server help:effective-pom` 和 `mvn -pl aifuli-module-infra/aifuli-module-infra-server dependency:tree` 确认最终 Spring/HTTP 客户端/Redis 与测试插件版本；核对 RestClient 底层 request factory，不能凭类名推定可取消能力。
- [x] 阅读 `aifuli-framework/aifuli-spring-boot-starter-security/src/main/java/com/aifuli/framework/security/core/filter/TokenAuthenticationFilter.java`、同模块 `core/service/SecurityFrameworkServiceImpl.java`、`aifuli-framework/aifuli-spring-boot-starter-rpc/src/main/java/com/aifuli/framework/rpc/config/AifuliRpcAutoConfiguration.java`，追到实际 OAuth2/权限 RPC 客户端和缓存调用，列出每个阻塞点。
- [ ] 核对 `W/web/config/AifuliWebAutoConfiguration.java`、`C/enums/WebFilterOrderEnum.java`、Gateway 转发配置与 Servlet connector，记录 trace、限读、缓存、解密、认证的实际顺序及外层整次超时。
- [ ] 向部署负责人收集已批准的隔离 ES8.17/Redis、内部身份对、网络端点、TLS/最小权限及容量观测身份；缺少资源时标记 BLOCKED，不连接未获准环境，不猜租户/用户编号。
- [x] 在不涉及秘密的基线记录中区分“本地依赖事实、历史五应用采集证据、尚未核实目标环境”；既有 653 条快照不得记成本次验收。

**出口：** 版本/调用链清单可重现，工作区无本任务需要编辑的冲突。若命令失败，记录实际原因，不升级依赖来取得绿灯。

### T1：ES/PIT、最小权限与底层 IO 截止可行性

**依据：** 设计 §5.3～§7.3、§13。**文件：** 临时探针放 `.amp/in/application-log/`，先确认 `/.amp/in/` 在本地 exclude；长期结论写 `docs/集成测试.md`。不先写生产客户端或提前决定新增共享适配。

- [ ] 在获准隔离 ES8.17准备两个应用、至少两个主分片、相同毫秒且跨索引同 `_id` 的非敏感夹具。用设计 §7.3 的固定操作验证 resolve、settings、mapping/field_caps、PIT、search_after、原 PIT 内 `_index + ids` 详情、最新 PIT 与 close；记录实际版本和响应字段，不保存原始 PIT/Key。
- [ ] 单独验证安全开启时 `read + view_index_metadata`、空 cluster 权限足够；删除元数据权限时显式失败，读取其它索引、写入/删除/模板/ILM修改都被拒绝。破坏性负例只针对专用可丢弃夹具，由测试维护者批准；若意外被允许立即停止并报告。
- [ ] 用当前 HTTP 客户端实际传输验证连接不建立、持续慢速分块响应、解压后超8MiB、取消、端点关闭；证明完整调用8秒硬截止不是 socket 空闲超时，取消后连接/读取任务可观测地结束。
- [ ] 对早期 Servlet 读取、认证 RPC、权限 RPC、Redis 分别注入受控延迟；证明从收到请求头开始计时、限读3秒、首次20秒/续查10秒等预算覆盖实际底层 IO，不仅让调用者提前返回。不得在共享环境注入故障。
- [ ] 组合三个各低于8秒但总和超过20秒的阶段，验证总截止；记录迟到结果、仍在途请求和 ES 上下文何时消失。若客户端取消不能保证服务端即时终止，按设计的冷却窗口实测回收；超窗口则停止新查询。
- [ ] 核对浏览器30秒、Gateway**整次转发**25秒、infra20秒加最多1秒清理；若既有配置无法仅对该路径实现，先在详细设计补充适配位置、影响进程、验证和回退，再继续 T3/T5，不擅改共享 RPC 默认值。

**出口：** 每项标 PASS/FAIL/BLOCKED 并有命令、版本和时间证据；NONE 模式不等于最小权限通过。前置失败可以继续独立的路径保护设计/测试，但不得交付“可启用后端”。

**2026-11-04 P0执行状态：未通过。** 用户另行授权仅执行P0，未授权实施T2及之后功能。实际在本仓既有worktree `/Users/mac/codespace/supply-hub-dev-1104-elk` 执行；完整命令、版本、耗时、阻塞点与证据见 [集成测试记录](../../集成测试.md#2026-11-04-p0-前置验证执行记录)。T0的Filter顺序与仓库配置已审阅，但目标connector及外层最终配置未核实，故该整项仍未勾选；批准的隔离资源与身份未提供，记BLOCKED。T1已完成本地HC5回环的慢分块、底层取消、gzip解压限读、共享剩余预算、TLS握手停滞及端点关闭探针；仅8秒readTimeout的对照运行10.338秒，不能满足整次截止。显式底层取消约8.007秒结束，但真实ES/PIT、最小权限、Servlet/RPC/Redis、连接黑洞及冷却回收未完成，T1各整项不勾选。不得以本地部分PASS替代启用门禁；继续T3/T5前仍需补足路径专用deadline适配设计与批准的隔离验证，不默改共享配置。

## 4. P1：先保护日志，再接查询

### T2：共享根路径保护与安全 URL 归一化

**修改：** `C/util/http/ApiAccessLogPathUtils.java`、`G/filter/logging/AccessLogSanitizeUtils.java`、`G/filter/logging/AccessLogFilter.java`、`W/apilog/core/filter/ApiAccessLogFilter.java`、`W/web/core/handler/GlobalExceptionHandler.java`。检查 `G/handler/GlobalExceptionHandler.java` 的前置失败日志；若会写本路径原始 URL，同步使用共同规则，不新增另一套路径识别。

**扩展测试：** `aifuli-framework/aifuli-common/src/test/java/com/aifuli/framework/common/util/http/ApiAccessLogPathUtilsTest.java`、`aifuli-gateway/src/test/java/com/aifuli/gateway/filter/logging/SupplierCredentialAccessLogTest.java`、`aifuli-framework/aifuli-spring-boot-starter-web/src/test/java/com/aifuli/framework/web/core/handler/GlobalExceptionHandlerStandardOrderTest.java`。

- [ ] 添加参数化红灯：两种根路径及已知/未知子路径、真实 context path、编码字符；`application-log-other` 和相似 context 前缀是负例。未知路径带唯一哨兵，期望只留下 `/infra/application-log/[protected]`。
- [ ] 经真实 Gateway Filter 传递请求/响应哨兵字节，验证原字节未被读取重组且日志无哨兵；补成功、401/403、400、404/405和异常路径。Servlet 同时断言访问/错误记录中的 URL、query、body、响应均不含哨兵，不只检查 console。
- [ ] 实现共同判定与 URL 归一化，再在现有保护分支接线；不得全局关闭日志来通过测试。
- [ ] 运行以下同一命令取得红绿证据，保留标准订单、凭据、回调和限频原用例作为反例回归。

```bash
mvn -pl aifuli-gateway,aifuli-framework/aifuli-spring-boot-starter-web -am \
  '-Dtest=ApiAccessLogPathUtilsTest,SupplierCredentialAccessLogTest,GlobalExceptionHandlerStandardOrderTest' \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

**出口：** 只扩大本根路径保护，不改变其它路径的正文规则；此变更可独立发布，且发布必须早于功能开放。

### T3：默认关闭配置、缓存前限读和 deadline 入口

**新增：** 文件图中的配置、Filter、有界请求和 deadline 文件；`IT/framework/logger/ApplicationLogRequestFilterTest.java`、`IT/framework/logger/ApplicationLogConfigurationTest.java`。必要时修改 `I/src/main/resources/application.yaml` 仅声明关闭默认值，不放真实端点/身份/秘密。

- [ ] 先建入口行为测试：16KiB通过，16KiB+1拒绝；长度声明不足、无长度、chunked、非JSON/畸形JSON、未认证和未知子路径；gzip及API加密标记在解密/缓存前拒绝。拒绝后不得继续消费剩余正文。
- [ ] 添加整条 Filter 注册顺序和真实 servlet 容器验证：trace之后、缓存之前；关闭功能时仍限读/保护；聚合 aifuli 包含 infra 时无双注册或 Bean 冲突。只用 Mock 请求无法证明网络慢上传截止。
- [ ] 测试默认false不连ES；非法启用配置只让功能不可用，不阻止其它infra功能启动；校验五应用子集、成对名单、显式NONE/API_KEY、生产HTTPS、正数且不超过设计上限，秘密不进toString或诊断。
- [ ] 在T1证明的机制上实现入口截止：search解析前20秒，识别cursor后收紧到原起点10秒，限读分类最多3秒；detail10秒、options/close5秒。剩余预算由同一单调时钟来源派生，不在各层重新开始。
- [ ] 所有早期拒绝返回安全CommonResult、单值trace-id及no-store；测试早期、认证失败、未知路径、方法不支持，不能只断言Controller成功分支。
- [ ] 运行 §2.1 infra 非外部测试及真实请求读取探针，记录原始流读取上限与实际耗时；T1若需新增适配，先完成设计修订的直接受影响回归。

**出口：** 请求全量缓存前受限、读取有时间边界；功能开关不撤销安全保护。此时没有对外可用search。

## 5. P2：默认关闭的后端查询闭环

### T4：HTTP DTO、授权组合及安全错误

**新增：** 文件图中的Controller/授权/Service接口；`J/controller/admin/logger/vo/applicationlog/` 下 `ApplicationLogQueryVO.java`、`ApplicationLogSearchReqVO.java`、`ApplicationLogDetailReqVO.java`、`ApplicationLogCloseReqVO.java`、`ApplicationLogOptionsRespVO.java`、`ApplicationLogItemRespVO.java`、`ApplicationLogSearchRespVO.java`、`ApplicationLogDetailRespVO.java`、`ApplicationLogCloseRespVO.java`。**修改：** `aifuli-module-infra/aifuli-module-infra-api/src/main/java/com/aifuli/module/infra/enums/ErrorCodeConstants.java`。**测试：** 新增 `IT/controller/admin/logger/ApplicationLogContractTest.java`。

- [ ] 按设计§5固定四个HTTP映射及所有字段，按§9登记错误码前重新检索 `1_001_008` 段是否被并行工作使用；有冲突先更新契约，不静默改前端码值。
- [ ] 通过真实Spring安全入口写红灯：名单外超管、名单内无query权限、非ADMIN、登录租户与有效租户不符、跨租户代访、伪造代访头、skipPermissionCheck为true全部拒绝；不访问ES/会话存储。允许用户detail同时需query/detail，close/options也重新鉴权。
- [ ] 增加请求契约：query/cursor恰好一个、续查不带query、未知字段拒绝、pageSize1/200合法而0/201非法、24小时/30天两侧边界、`from < to`、带时区时间、Unicode长度256/257、控制字符、非法应用。严格JSON字段处理只作用于本路径，不改全局ObjectMapper兼容规则。
- [ ] 实现专用授权Bean组合并保留每个映射显式 `@PreAuthorize`；每个方法禁用请求/响应正文访问日志。options只返回许可配置/覆盖说明，不泄露身份名单、ES地址、索引或Key。
- [ ] 对照测试错误响应和允许字段：只显式code=0为成功，无total/PIT/index原文；403不被转成空结果，认证前401与ES凭据失败语义不同；功能关闭仍可由有权原用户走受控close失效旧引用。
- [ ] 运行 `ApplicationLogContractTest`，此阶段用查询服务替身验证HTTP/授权；随后T5/T6将同一接口切到真实查询服务验证，不把替身成功当完整功能通过。

**出口：** 前后端可以依赖固定契约；没有新增业务表/Feign，不改共享超管或代访规则。

### T5：首查到关闭的端到端薄切片

**新增：** 文件图中ES客户端、索引解析器、查询编排实现、会话/配额存储和模型；`IT/service/logger/ApplicationLogQueryTest.java`、`IT/service/logger/ApplicationLogQueryIntegrationTest.java`。**依赖：** T1～T4通过。

- [ ] 先用公开HTTP接口建立一页夹具：两个应用、两个env、相似traceId、phrase与非phrase消息、from恰好命中/to恰好排除；期望结果由夹具ID清单独立计算。测试普通搜索→获得不透明引用→close→引用失效。
- [ ] 实现原子会话名额预留，解析**选中应用全部历史候选**；核对普通开放非隐藏索引、索引/主分片各160上限和必需字段。明确无匹配才空；错误不可当空，无日期裁剪/index_filter捷径。字段本体/keyword子字段与ignore_above验证不降级精确匹配。
- [ ] 实现固定REST客户端：无重定向、无自动重试，连接2秒/完整调用8秒/search5秒均取剩余预算较小值，预留1秒状态提交；元数据/搜索同样按解压后8MiB限读，协议异常先转安全错误，不带原响应cause/message进入日志。
- [ ] 在真实Redis里保存可信用户、部署配置版本、索引/映射、规范化query、最新PIT、代次/位置/截止；128位以上安全随机引用。不保存token/message/stack；会话TTL与冷却期限分离，Redis失败关闭。
- [ ] 开PIT前持久化可能占用期限，然后开PIT/search/提交状态/投影DTO；超时、分片失败、缺sort/PIT、状态未提交均不可返回成功。close先原子失效再尽力关PIT，关闭失败不假装资源已释放。
- [ ] 接通Controller→真实Service→真实ES/Redis；列表只请求许可基础字段，Unicode code point截断摘要1000及其它展示串512，traceId遵守256边界，不用截断后的编号关联；初查0条关闭PIT并返回空引用，非空末页留详情用途的短期快照。
- [ ] 对Service测试和 `ApplicationLogQueryIntegrationTest` 各取得红绿；确认HTTP输出、ES完整命中清单及close结果，而不只断言生成DSL字符串。有query但无detail权限用户的documentRef必须为空。

**出口：** 小数据真实查询/关闭可用，但仍默认关闭且不开放菜单；全部配额和失败路径要等T7才满足启用门禁。

### T6：向前分页、原 PIT 详情与完整生命周期

**修改：** T5文件；**扩展测试：** `ApplicationLogQueryTest`、`ApplicationLogQueryIntegrationTest`、`ApplicationLogContractTest`。

- [ ] 建立非对称多应用/多分片同毫秒夹具，pageSize=2且至少7条，逐页拼接后核对夹具预先确定的事件集合、每事件恰好一次及时间方向，正反向各跑；同毫秒组不假定按业务ID排序，PIT协议探针另用同一PIT的一次完整排序响应核对sort tuple顺序。查第一页后写入新文档，旧快照不能混入。`search_after`必须取最后已返回行而非多取的哨兵。
- [ ] 实现 `@timestamp + _shard_doc` 同向排序、size=剩余可返条数+1、结果累计1000；测试999/1000/1001条，达到上限时resultLimitReached=true且nextCursor=null，不把上限当全部无更多。
- [ ] 发放documentRef仅限已返回事件，详情在原PIT加原筛选、`_index + ids`；同_id跨索引、他人ref、篡改ref、未返回事件、0命中均不误读，不回退 `_get`，不按 `_shard_doc` 过滤。详情消息16000、堆栈64000 code points并给截断标志，line保持字符串/缺失null。
- [ ] 续查/detail/close共用非阻塞会话锁；状态提交原子验证锁所有权、代次、失效标志和截止，迟到写者不能复活。旧cursor重放不再执行ES；成功响应丢失不缓存正文透明重放。
- [ ] 搜索与详情接收最新PIT，过期从请求发出时保守计算：keep_alive最多120秒、总生命周期最多10分钟；详情返回新截止，末页仍可读详情，不为阅读续租；无detail权限且无下一页可结束无用会话。
- [ ] 测试配置版本变化、停用、权限/名单收紧：新请求拒绝、已停用版本不得成功提交；close只有失效提交后才closed=true，属于他人的活跃引用403，未知/已过期随机引用幂等成功。换端点/凭据不拿新连接清旧PIT，不把旧凭据存Redis。
- [ ] 运行 §2.1全部infra定向与真实集成测试；在真实8.17确认PIT定位，不用模拟客户端通过代替协议验证。

**出口：** 完整只读API生命周期成立；BUSY仅用于尚未消费cursor的前置拒绝。

### T7：跨实例限额、未知结果和故障回收门禁

**修改：** 配额/会话/客户端/编排；**新增测试：** `IT/service/logger/ApplicationLogResourceIntegrationTest.java`、`IT/framework/logger/ApplicationLogBoundaryTest.java`。复用T5夹具设施，不引入仅为测试的新运行时依赖。

- [ ] 在两个infra实例共享Redis的条件下，用户search/detail并发2、10秒20次；options/close合计10秒40次；单进程与环境ES并发各8。持住8个实际ES操作，第9个前置BUSY且cursor仍可用，close不能绕过ES配额。
- [ ] 跨实例竞争用户2/环境10个会话，验证原子边界；开PIT前失败立即释放，开PIT未知/搜索续期未知/close失败转冷却，连续失败重开不能突破名额。操作租约覆盖硬截止+1秒清理，冷却到最后可能请求硬截止+该次keep_alive+2秒。
- [ ] 注入ES成功后Redis提交失败、锁持有者过期、close竞态、取消/响应丢失与进程终止；验证无未计数PIT、无旧写者复活、无消费后BUSY。Redis配额丢失时停止新查询并要求核对残留，不能清空后继续放量。
- [ ] 覆盖160/161候选、少量索引合计161主分片、闭合/隐藏/alias/data stream、候选删除；时间范围外旧mapping冲突仍拒绝，缩时间不恢复，移除冲突应用可恢复。错误不能含内部索引名。
- [ ] 覆盖解压后8MiB/8MiB+1、pageSize=1超大单条、持续发送字节的慢响应、多阶段总超时、迟到成功和ES权限失败；无半段JSON/部分成功/自动重试。只在获准隔离环境制造数据和故障。
- [ ] 用独立运维身份观察PIT上下文、文件句柄、heap、磁盘、查询延迟和冷却后的恢复，记录并发/主分片/会话实际数。160×10仅是组合预算，不能直接写成安全容量证明。
- [ ] 运行全部infra新测试与T2共享回归，核对Surefire实际执行数量、失败/错误/跳过；未改供应链不强加MySQL/Liquibase测试，若实际改到其入口/契约则追加该模块规定门禁。

**出口：** 所有边界有真实故障证据，容量不足只能先下调并更新设计；尚未验证的条件明确阻断启用。

## 6. P3：前端局部适配与原生页面

### T8：安全错误契约与一次认证回放

**修改：** `V/src/config/axios/service.ts`（含现有AxiosRequestConfig类型扩展）。只读核对 `V/src/config/axios/index.ts` 的剩余配置透传；该封装已透传选项，不为本功能无故修改。**新增：** `V/src/api/infra/applicationLog/index.ts`、`V/tests/application-log-errors.test.mjs`。

- [ ] 按现有Node测试方式执行真实Axios拦截器/API模块，只隔离HTTP和认证依赖；添加矩阵：显式code=0、缺code、200、未知码、已知安全400/403、网关HTML、网络/超时/取消、ES拒绝。未启用局部选项的普通接口及frequencySafeErrors保持旧结果。
- [ ] 在本API显式传 `applicationLogSafeErrors`，成功DTO验证完整结构；错误仅返回kind、已知code、安全message、可选响应traceId，不保留原Axios对象、config、body、cause或stack，不重复全局弹窗。
- [ ] 测试认证前401刷新一次并保留局部选项；再次401/刷新失败终止。网络未知、业务TIMEOUT、ES凭据失败绝不重发search/detail；同时401请求的现有刷新队列不能丢选项或无限回放。
- [ ] 保留现有认证设施，把局部分支放在通用字符串error转换之前；不把frequencySafeErrors当日志错误替代，不全局改变code=200兼容行为。
- [ ] 运行 `node --test tests/application-log-errors.test.mjs`，取得真实模块行为红绿；再跑现有 `node --test tests/*.test.mjs`，记录非本任务失败，不删除测试或放宽类型以变绿。

**出口：** 前端可按稳定code分流，不靠message字符串猜测；T9能区别BUSY和结果未知。

### T9：页面状态、关联、详情与渲染验收

**新增：** 文件图中两个Vue文件、`V/tests/application-log-page.test.mjs`。**参考：** `V/src/views/infra/apiAccessLog/ApiAccessLogDetail.vue` 的现有组件结构，`V/scripts/recharge-frequency-intent-probe.cjs` 的真实SFC/Router行为探针；不复用其业务错误语义。

- [ ] 先写真实SFC交互用例：options未允许不search；默认近15分钟/供应链应用/倒序，缺该应用回退允许列表首项；相对时间冻结，Asia/Shanghai显示；筛选数组内部OR、不同维度AND由后端保证，前端不伪造筛选命中。
- [ ] 接通首查、加载更多、刷新、详情和close；页内search/detail串行，动作禁重复；请求序号隔离旧响应。改变条件/关联前结束旧会话，不把取消当服务端回滚；关联保留绝对时间、全部允许应用、清空关键词/级别、改正序。
- [ ] 覆盖BUSY保留引用手动重试；过期/TIMEOUT/UNAVAILABLE/uncertain保留已读文本但清引用，不能消费旧cursor；过期禁更多/详情且无心跳。详情续期更新页面截止，1000条显示上限而非“全部”。权限丢失立即禁止本地操作，服务端仍重新授权。
- [ ] 摘要/详情纯文本，长堆栈保留换行且可滚动，明确截断；空traceId禁关联、缺detail权限无入口。复制仅实际许可文本，不自动执行/打开日志中的链接。
- [ ] 验证离开真实路由销毁状态、best-effort close不带token URL beacon；不写查询词/日志/ref到URL、localStorage、tags-view持久缓存，不设keep-alive、不增加轮询/分享/导出。
- [ ] 运行 §2.1前端命令及现有测试；若ts:check/build失败，记录诊断和基线对照，不宣称全仓绿灯。新依赖需批准，优先使用现有Node/Vue测试能力。
- [ ] 用 `pnpm dev` 启动实际页面，以批准测试身份或明确标识的隔离API夹具检查：默认结果、空结果、无详情权限、关联、长堆栈、超时/过期、加载更多和窄窗口。使用现有浏览器工具捕获并逐张检查最终截图，核对无溢出、文本不执行；保存无敏感证据。模拟界面只记UI验证，真实前后端留T11。

**出口：** 行为测试+实际渲染均通过；交付默认/关联/详情/过期等最终截图，不用截图替代未执行的API验证。

## 7. P4：菜单、批准后联调与回退

### T10：幂等菜单脚本与默认关闭发布材料

**新增/修改：** 文件图中的菜单SQL、ELK README；冲突解除后维护 `docs/集成测试.md` 的原ELK验收段。仅生成文件，不执行共享数据库或角色授权。

- [ ] 参照 `script/deploy/aifuli-test/sql/system-supply-chain-admin-menus.sql` 的字段/幂等习惯，但不复制供应链根权限，也不以MIN(id)忽略监控父目录重复；发现重复明确中止，无唯一父目录才建立独立目录。
- [ ] 固定路由 `/infra/application-log`、组件 `infra/applicationLog/index`、名称 `InfraApplicationLog`、keep_alive=false，query/detail权限各自登记；application_code仅元数据。不自动授予普通角色或整棵菜单。
- [ ] 在获准可丢弃system测试库两次执行脚本，验证无重复、无既有角色权限变更、供应链admin子树不包含日志权限；未获得数据库测试授权则保留NOT_RUN，不把SQL阅读当执行通过。
- [ ] 文档写明名单为空默认拒绝、菜单授权与内部名单分别审批；Redis查询元数据的访问/AOF/RDB/备份留存须确认，TTL不代表物理擦除；生产使用HTTPS和受限Key，不照抄测试NONE。
- [ ] 发布顺序固定为已验证正文保护→默认关闭infra→批准测试配置/名单→前端与逐人菜单授权→真实验收；核对所有入口经过新Gateway，禁止旧网关记录查询响应期间开功能。
- [ ] 给出回退检查表：关闭查询并阻止在途成功提交→撤销本次授权/入口→需要时回退实现；保留正文保护，不删索引/业务数据，不清空配额，停用/换端点后不拿新凭据清旧PIT。

**出口：** 待审批部署材料齐全，NOT_RUN不自动改PASS；这一步不等于已经部署。

### T11：批准后的实机验收与分层交付

**前置：** 明确部署、菜单SQL/授权、配置和隔离故障注入的批准范围；T1/T7全部启用门禁通过。**更新：** `docs/集成测试.md` 原有13场景及日志规范§8.12记录；不另建平行验收台账。

- [ ] 重新只读核实五应用最新事件、mapping、infra网络、ES/Redis容量、目标角色菜单，不用历史快照替代；记录制品版本和实际环境。
- [ ] 验证infra独立及aifuli聚合在关闭配置下无新增ES连接/Bean冲突，再按T10顺序开放批准测试环境；不把movie或其它进程顺便接入采集。
- [ ] 经Gateway及直连infra复核限读、早期no-store/单trace-id、安全错误、身份越权和真实预算；安全哨兵检索网关/infra日志、访问与异常记录、ES，确认正文/引用不再次落库，仍允许安全访问元数据。
- [ ] 在真实浏览器完成默认/关联/详情/权限拒绝/过期流程，并用既有合法只读试算产生本次HTTP/Feign trace-id，由页面检索核对ES顶层编号；不保存价格、不调用供应商，不沿用历史编号充当本次联调。
- [ ] 按获准隔离条件完成多实例资源与故障验收；nodes stats使用独立运维权限。未授权场景保留NOT_RUN/BLOCKED，不能为了完成表格在共享环境制造大日志或中断服务。
- [ ] 记录停用/端点和凭据轮换后的引用失效、旧PIT自然回收、冷却占位释放；若资源回收不确定，暂停新查询并由负责人核对，不重开强行恢复。
- [ ] 逐项归档命令、预期/实际结果、日志/截图证据和限制，明确区分本地自动化、真实ES协议、隔离浏览器、测试环境联调、生产批准；未经新的用户指示不提交/推送。

**出口：** 测试环境验收达标才建议开放；生产仍需网络/凭据/容量审批，不能从测试NONE或纸面限制推断生产安全。

## 8. 设计覆盖与验收清单

| 设计章节/风险 | 实施任务 | 必须留下的证据 |
| --- | --- | --- |
| §1～§2 范围、模块边界 | T0、T4～T6 | 无供应链业务表/Feign、新采集链路或通用DSL代理 |
| §3 内部身份+RBAC、菜单隔离 | T4、T10、T11 | 名单外超管/代访拒绝、详情双权限、菜单不继承供应链admin |
| §4.1～§4.3 筛选/关联/UI生命周期 | T6、T9、T11 | 冻结时间、纯文本、引用过期、真实Router销毁和最终截图 |
| §4.4、§9 安全错误与401 | T4、T8、T9 | code=0严格成功、一次认证回放、BUSY与uncertain不同状态 |
| §5.1～§5.2 DTO/查询及体积边界 | T4～T7 | 边界两侧、Unicode、单条超大、无部分成功 |
| §5.3 缓存前限读 | T1、T3、T11 | Gateway/直连、chunked/慢上传、16KiB边界与顺序 |
| §5.4 整链路截止 | T0、T1、T3、T5、T7、T11 | 30/25/20预算、底层取消、多阶段总耗时、迟到隔离 |
| §6.1 会话、冷却与配置版本 | T5～T7、T9、T11 | 旧写者不复活、配额不逃逸、无新凭据清旧资源 |
| §6.2～§6.3 PIT排序/详情 | T1、T6 | 多分片同毫秒不漏重、快照不混新事件、跨索引同_id不误读 |
| §7.1 全候选/字段解析 | T1、T5、T7 | 160/161索引与分片、旧冲突拒绝、非法对象/删除不伪装空 |
| §7.2～§7.3 客户端配置/权限 | T1、T3、T5、T7、T10 | 默认关闭、受控REST/无重试、真实最小Key负例 |
| §8 正文与URL保护 | T2、T3、T4、T5、T11 | 全入口哨兵不入日志/访问异常记录/ES，原路径反例不变 |
| §10～§13 回归、实机、发布门槛 | T0～T11 | 命令与实际测试数、批准范围、回退演练、未完成项 |
| §14～§15 依据和修订决定 | T0及各任务 | 不改已定取舍；先验不成立先修设计而非默默换方案 |

### 执行结束前逐项核对

- [ ] 每项门禁有实际结果；不能用计划勾选、Mock、截图或编译代替其要求的真实测试。
- [ ] 只修改本任务文件，已有并行工作及文档冲突均未被覆盖；最终diff不含秘密、真实日志正文或未获准测试数据。
- [ ] 所有新增重要类/流程中文注释链接到详细设计章节；状态、错误码、方向等业务语义使用统一枚举/常量，不散落魔法值。
- [ ] 保留用户可观察行为回归；临时探针已清理，证据按仓库约定保存；新增依赖或共享适配已先获批准并更新设计。
- [ ] 文档、实际实现与验收版本一致；区分“本地完成、已提交、已推送、测试部署、生产上线”，仅报告实际发生的状态。

## 9. 计划制定时的交付状态

本轮仅新增本Markdown实施计划，所有实施步骤未执行，未修改Java/Vue、POM、SQL或运行配置，未新增依赖、执行测试/部署、提交或推送。设计原参数和验收NOT_RUN状态不变。优先启动P0：先验证底层IO截止与真实ES协议，再决定是否需要补充适配设计，避免后续实现建立在未证实的超时假设上。

上段保留计划制定时的历史范围；2026-11-04后续P0执行结果见T1后的执行状态及集成测试记录。本次仅更新这两份文档，P0尚未通过，没有业务实现、提交、推送或部署。
