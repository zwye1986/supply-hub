# pro106 R4-B：逐服务替换、受控恢复与剩余验收审批单

**最新实际结果（2026-11-12 +08）：用户已批准§28，五后端已部署并保持healthy，正式入口为`https://supplychain.qihaofu.cn`。** pro140同域前端包及指定Nginx已切换，私网网关、五项HTTPS JSON/trace、浏览器实际同域请求及五项增量审计关联通过，详见§29。未重导、未重放022、未业务登录或交易、未提交推送；完整集中日志、旧可写层来源等遗留继续后置。下列§27及更早“停止/另审”是历史窗口结果，不代表当前状态或重新执行许可。

**当前结果：§24-B已批准按§26执行，在B7的system created可写层门禁停止，未完成B，详见§27。** B1全体只读预检、目标五hash、system实际JAR及前后DB通过；B7报`created可写层有未核实数据`，未重试、未进入B8或C。失败只读诊断确认五原完整ID/合同/生命周期不变、应用未运行、端口注册0；具体被拒绝diff路径未捕获，不能认定原因或放宽门禁。无启停、五GET、重导/重放022或开放入口；C恢复仍另审。

**最新执行结果：§16-C2/§22已批准并执行，在system创建后的config-hash门禁暂停，生产恢复未完成，详见§23。** 本窗口已完成全体预检、只读DB、备份及正式Compose切换、system删除/创建各一次；应用启动/停止及五GET均0。2026-11-12 00:13:52 +08只读复核system为新created且从未启动，其余四原容器exited，端口/注册0、restart=no；旧五条审计完整25列不变。已只读复现Compose2.26.1直接config --hash未展开env_file，与create口径不同；完整解析模型计算与实际标签一致。冻结执行器不临场修改，不自动续执行或回退，后续修正与恢复另审。

**§22准备阶段历史：** C2独立执行器29组离线测试曾通过，含113条编排路径和52条底层变更失败/未知结果路径；本地真实env解析模型只有四image变化。该离线验证未覆盖目标Compose2.26.1的hash/env_file实际差异，不作为本次生产恢复通过证据。

**最新结果：§16-C1已批准并完成，四个审计修复镜像已分发、导入并核验，gateway复用；生产恢复未执行，C2仍须另审，详见§21。** 2026-11-11 22:48:05 +08结束只读复核：五实际应用仍§15原ID/exited、端口注册0、restart=no；正式Compose/env/Nacos、Redis及共享ELK核对项未变。前后数据库只读门禁通过，旧五条审计完整25列不变。本轮没有替换/启动应用、生产JRE探针或五GET，不重导、不重放022、不修补审计、不开入口、不提交推送。

**上一阶段本地结果：§16-B四个受影响镜像及JAR构建冻结、gateway复用原镜像，详见§19。** B阶段100项定向Java测试、四候选合计44个审计探针场景及四次无网JRE检查通过；当时未连接生产、未运行应用主入口、未分发/提交/推送。§16-A实际结果见§17；不能将本地探针或C1目标文件核验当作生产审计已修复。

**上次恢复窗口结果：§14.4已执行，于五GET之后的审计结果码门禁暂停，五新应用已逆序停回，恢复未完成。** 2026-11-11 21:00:45 +08只读复核五新exited、端口/注册0、restart=no、完整合同与配置/Redis未变。本轮整体预检、8次启动/3次计划关闭、SC两次70秒及GET前只读DB通过；五GET各一次、响应全部符合预期，但四条拒绝响应code=401的访问审计落为result_code=0，冻结after-get失败。五条审计原样保留；未继续真实prod日志验收、未重试或修补，未重导/重放022/开放入口。停后其它数据/92历史独立只读核验通过，冻结类离线复现确认安全拒绝结果未传给审计，详见§15。本窗口已结束，修复及后续生产恢复另审。

**上一窗口结果：§13.4已获批准并执行，于member删除前的可写层门禁暂停，已逆序停回infra/system；恢复仍未完成。** 2026-11-11 20:23:55 +08结束核验为两新三旧、五应用停止、五端口/注册0、restart=no。hash口径修正通过；system一次启动及只读DB通过，infra正式两次启动/一次关闭通过，member/SC/gateway未删除、未创建、未启动，五GET未发。只读复现证明docker diff完整条目相同但输出顺序变化，临时执行器整段比较误报，责任在本次执行器。详见§14；该窗口已结束，不自动续跑。§1—§13为历史，§14.4已另获批准。

**§12历史结果：已获批准并执行，但于infra创建门禁暂停，已按失败分支停回；当时生产恢复未完成。** 2026-11-11 20:01:07 +08结束复核为两新三旧、五应用均停止、端口/注册0、restart=no，Redis及正式Compose/env/Nacos未变。system正式两次启动/一次关闭及两次只读DB通过；infra旧容器归档删除、新容器仅create一次未启动。已只读证明临时执行器误把未解析环境的config hash与create标签比较，非实际运行参数漂移；没有自动重试。详见§13，当时后续§13.4待单独批准，现已执行并暂停，见§14；已完成动作不重跑。

**上一阶段状态：2026-11-11 19:29 +08，用户单独批准的§10诊断已完成且system已停回。实际监听为`[::ffff:172.19.64.106]:60081`，内核地址及socket inode/Java进程交叉确认其IPv4映射等于批准地址，原字符串门禁在正确监听上误报已复现。仅新增一次system启动，10.48秒停回，Nacos成功关闭、无原空指针；前后只读DB均通过。其余四服务未操作、五GET未发送，五端口/注册0、restart=no，未重导或重放022。生产恢复仍未完成，剩余R4-B须另批；详见§11，不重复执行§10。**

R4-A汇总`.amp/in/pro106-r4a/result.json` SHA-256=`4efc57f2b47e76f9afceb2c2ece46cc1fd0580fad720e307f2a4ef8a1db05120`；五包/目标Image ID/原始Config/层/最终JAR/UID及JRE均已验。§1—§8保留审批时原稿及门禁定义，勾选状态不作为实际进度；当前以§21为最新执行记录，§15保留上次恢复暂停事实，§9/§11/§13/§14保留更早暂停/诊断历史，不能重跑已完成的备份、Compose切换或五旧容器删除create。

**目标：** 用R3-B冻结且已在R4-A目标导入核验通过的五个新镜像恢复后端，验证Nacos关闭修复、再次启动幂等及剩余五GET/审计/真实日志；不开放业务入口。

**架构：** 保持现有Nacos/RDS/Redis/ELK及生产五配置不变，只更新五个镜像引用、逐服务替换应用容器并串行启停。应用可执行既有迁移检查与维护生命周期，但不得出现新迁移或非批准业务数据。

**技术栈：** pro106 Docker24/Compose2.26.1、Nacos Client3.1.0/Server2.4.3、MySQL8.0.36、Redis7.4.10、现有日志及只读核验器。

**冻结输入：** [R4-A §2](2026-11-11-pro106-r4a-artifact-readiness.md#2-冻结输入与目标对象)五个config/Image ID和tar SHA、R3-B manifest/候选Compose、原生产Compose、现有runner及五GET文件；不得用tag/本机manifest ID/target新包替换。生产恢复不复用旧X4初始化授权。

## 1. 请求授权的具体变更及风险

| 对象 | 允许动作 |
| --- | --- |
| pro106新证据目录 | `/data/supplyhub-prod/apps/r4b-20261111/`0700；保存旧Compose、五旧容器配置的受限快照、旧docker logs及新过程证据，文件0600。凭据仅内部比较，不进入报告 |
| `/data/supplyhub-prod/apps/compose.yaml` | 原文备份并核SHA后，替换为R3-B候选正文，最终SHA必须afda8177873d5c2194bf5ddead6d986202028bb5e010734d8ab0302901976aa8；只改五个image，文件0600/原属主，不改env或其它合同 |
| 五旧应用容器 | 每个在确认已停止且旧ID匹配后，先归档其logs/配置，再按捕获的完整ID执行一次`docker rm`；**这是本单明确申请的旧容器删除许可**，不带`-v`或`-f`，不删除挂载、数据、镜像/旧tar。不得仅重命名旧容器，旧Compose labels仍会影响服务发现与create |
| 五新应用容器 | 项目`supplyhub-prod-apps`，service=gateway/system/infra/member/supply-chain，名称仍`supplyhub-prod-<service>`；逐项create/核验/start，各自安排一次stop→start受控验证，成功后保持运行、restart=no |
| 失败止损 | 仅stop本轮已启动新应用，顺序gateway→supply-chain→member→infra→system（只包含实际已启动者），每个停止宽限45秒；不停止Redis或共享服务，不自动启动旧3.0.3镜像 |
| 数据/日志副作用 | 明确接受§4维护生命周期、既有迁移检查的锁获取释放、日志/审计写入，以及冻结五GET；不允许导入SQL、新迁移、交易/资金/发号、登录token或OSS对象操作 |

原容器删除后其未另存的可写层和docker日志不能靠恢复Compose找回，因此必须先归档并验证已有业务数据均在批准挂载/数据库内；如出现未纳入合同的volume/重要可写层数据先停。原镜像/归档保留仅用于取证，**不是授权失败后运行已知关闭缺陷的旧版本**。不承诺已提交DDL/DML可整体回滚。

## 2. B0：写前复核与分阶段状态管理

- [ ] 确认R4-A `result.json`实际全通过及其SHA、R4-B新批准与执行窗口；R4-A未执行/失败不得进入本单。写前重核主机/data UUID、五旧容器ID/状态、无应用端口/注册、Redis身份/状态、Docker版本，以及五目标config Id可引用；与A3末次证据相等。
- [ ] 重新核对五Nacos正文、五env内部值/权限、旧Compose SHA与R4-A末次证据一致；没有授权“顺便更新配置”。若别人已恢复服务或修改对象，停止核查，不覆盖。
- [ ] 运行本机现有`runner.py restart --approved`只读核验，要求189表/92历史/checksum/锁、批准数据及CLOSED不变。不得运行`t0/t1/t2/t3/t4`或初始化SQL、06/OSS INSERT，不上传SQL重新导入。
- [ ] 创建本单受限证据目录，完整备份旧Compose并验证原SHA，保存五旧容器inspect快照（仅受限留存）及docker logs、挂载/用户/命令/退出状态；报告仅保留不含密钥的摘要，不记录密钥hash。旧容器中的正式env不得复制进镜像或公开产物。
- [ ] 候选Compose先在**现有apps目录**内暂存并以现有相对env路径运行`docker compose -p supplyhub-prod-apps -f <该暂存文件> config --quiet`，内部比较只有五个image变化；不要在packages目录直接解析相对env。通过后在apps目录原子替换正式compose.yaml、保持0600及原属主，再核最终SHA；不运行`up/down/restart`总命令。

冻结运行合同如下，容器create后必须核实际配置，不把Compose文本正确当作实际容器正确：

| 服务 | 用户/工作目录 | 监听 | Xms/Xmx | 内存上限/Redis |
| --- | --- | --- | --- | --- |
| system | root，/aifuli-module-system-server | 172.19.64.106:60081 | 1g/1g | 2g，DB7 |
| infra | root，/aifuli-module-infra-server | 172.19.64.106:60082 | 768m/768m | 2g，DB15 |
| member | root，/aifuli-module-member-server | 172.19.64.106:60087 | 512m/512m | 1536m，DB15 |
| supply-chain | 10001:10001，/app | 172.19.64.106:58190 | 6g/6g | 10g，DB8 |
| gateway | root，/aifuli-gateway | 127.0.0.1:60080 | 512m/512m | 1536m，无RDS/Redis凭据 |

共同：host网络、init=true、pull_policy=never、restart=no、45秒停止宽限、no-new-privileges、json-file10m×3；仅原两处logs/runtime挂载；user.home=各自runtime、上海时区/UTF-8、prod。四基础保留cacert入口并由Compose command `exec java`，SC保留原exec入口。健康检查探实际绑定地址，30秒间隔/3秒超时/90秒启动宽限/3次失败，只代表监听，不代表业务就绪。

## 3. B1—B5：逐服务替换、启动及一次受控关闭/再启

顺序固定为**system→infra→member→supply-chain→gateway**。先用system关闭验证尽早确认原故障不再出现，再继续其它服务；gateway最后，避免未就绪链路产生额外HTTP。每项完成所有门禁再进入下一服务，不并行替换/重启迁移服务。

### 3.1 每个服务的替换与create

- [ ] 重新确认对应旧容器仍为A0记录的停止对象且已备份，无新增挂载/重要可写层；记录完整旧ID，精确删除后只create同一服务：

```bash
docker rm "${OLD_CONTAINER_ID}"
docker compose -p supplyhub-prod-apps -f /data/supplyhub-prod/apps/compose.yaml \
  create --no-build --pull never --no-recreate "${SERVICE}"
```

`OLD_CONTAINER_ID`来自刚核对的目标旧容器，`SERVICE`只限五服务白名单，不可为空。不加`--no-deps`（目标Compose2.26.1历史已证不支持此create参数），不使用`--force-recreate/up/down`或自动创建依赖。

- [ ] 新容器必须created且未启动，Image等于R4-A目标config ID；内部逐值比较实际Env与冻结值，核对用户/入口/工作目录/命令、资源、安全项、挂载、健康检查、restart=no和stop timeout。记录新旧ID映射；任何不符停止，不改配置修凑。

### 3.2 每个服务第一次启动及通过门禁

```bash
docker compose -p supplyhub-prod-apps -f /data/supplyhub-prod/apps/compose.yaml start "${SERVICE}"
```

- [ ] 记录本次UTC起止、容器StartedAt及日志游标，最长180秒检查启动。180秒为受控执行等待预算，不代表应用SLA；超时停止，不自动延长或循环start。
- [ ] 核实际profile=prod及配置装载、Nacos namespace=`aifuli-supplyhub-prod`/group=`prod`；四业务各1个172.19.64.106指定端口实例，gateway不注册且仅loopback。必须交叉Nacos正文SHA、启动层和实际装载证据；Started/optional import/端口/健康单一信号不足。
- [ ] system新版本第一次启动预期Run0/Previously19；SC新版本第一次启动预期Run0/Previously73，**不是首次初始化**。每次两者启动完成后，用只读`restart`核验总92历史/checksum和数据不变；出现Run>0、checksum/HALT/锁未释放即停，不MARK_RAN/解锁/clearCheckSums或重放022。
- [ ] 每次SC启动后观察至少70秒，覆盖30秒频控补偿多个周期，结合日志/线程/数据库核实§4；不调用业务接口造数据。其它服务检查本次运行窗口新异常、连接和自然prod日志，不能用历史停止日志误判此次失败，也不忽略本次新失败。

### 3.3 每服务一次计划内关闭与再次启动

```bash
docker compose -p supplyhub-prod-apps -f /data/supplyhub-prod/apps/compose.yaml stop -t 45 "${SERVICE}"
```

- [ ] 每个新服务安排**恰好一次计划内stop→start**，共五次（gateway虽不注册仍核配置客户端关闭）。关闭后最长90秒以只读查询观察对应注册实例归零、对应端口消失、容器已停止且无OOM/SIGKILL；90秒是注销观察预算，不改变45秒进程停止宽限，不手动删实例。
- [ ] 只审该新容器本次stop时间窗口：不得出现`NotifyCenter.INSTANCE/sharePublisher`空指针、NacosGracefulShutdownDelegate失败/关闭资源异常、超时被强杀。`De-registration finished`或退出143不能单独算优雅关闭通过；第三方正常中断提示按实际因果分类留证，不抑制日志或把任何WARN直接判成失败/成功。
- [ ] 关闭通过才执行同一服务单独`start`一次，再跑§3.2全部门禁。system两次均Run0/Previously19、SC两次均Run0/Previously73、完整92条历史/checksum及业务数据不变；每次SC再观察70秒。这是计划内复验，不授权失败后的自动重试。
- [ ] 每个服务再次启动通过后保持运行，再进入下一服务；五服务都通过才进入HTTP验收。失败则不继续计划重启，直接按§7止损。

## 4. 明确接受与禁止的数据副作用

| 生命周期/动作 | 本单允许范围与预期 |
| --- | --- |
| Liquibase | 执行既有校验/获取释放锁并读取19+73历史；Run0、MD5SUM不变。不得新增DDL/DML迁移或修改历史 |
| SC HMAC nonce清理 | HMAC保持开，现有过期清理可能发DELETE；受控空业务基线预期无nonce行可删，不注入签名请求造nonce |
| 频控30秒补偿 | 既有线程仍可扫描，到期记录可触发queue/告警/Timer写入；本轮要求基线无待修行，预期零新增。若出现待修或写入先停，不以CLOSED误称线程被关闭 |
| 两项启动回填 | Timer旧账本、业务编号根scope按既有实现运行；已初始化基线应幂等，3个SPU/BYR/CAT_NODE根scope保持、不新增业务编号预留或变更权威业务状态 |
| 日志/Redis | 允许自然启动/关闭、连接/配置缓存及既有日志写入；Redis DB7/15/15/8不变，不要求key数量绝对不变，不写额外探针、不FLUSH/DEL清理 |
| 五GET | 仅§5冻结请求各一次，允许对应访问日志和5条infra审计；不登录、不生成token、不造业务订单/交易 |

Timer/Outbox/catalog sweep/XXL、OpenAPI及外部供应商接入保持原批准关闭状态，mock/demo关闭，频控保持CLOSED。保留现有启动Bean约束，不擅自替换Wx/JustAuth配置或第三方密钥。启动并非只读；如果要求绝对零后台写操作，本单不适用，须先另审代码/制品变更。

## 5. B6：五次非登录GET、审计与数据核验

先核冻结`acceptance-requests.json` SHA（R4-A §2）；在五服务最终运行、GET前只读`restart`通过后，仅经pro106 `http://127.0.0.1:60080`依次发送下表，每种一次、不重试、不跟随重定向。每次连接超时5秒/总超时15秒为验收执行预算，不是业务SLA；网络超时存在处理结果未知，先停核对审计，不重发。

| 顺序 | GET路径 | Header | 必须核对的业务JSON |
| --- | --- | --- | --- |
| 1 | `/admin-api/system/tenant/get-id-by-name?name=%E7%88%B1%E7%A6%8F%E5%88%A9%E5%B9%B3%E5%8F%B0` | 不带Authorization或Cookie | code=0，data=1 |
| 2 | `/admin-api/system/user/page?pageNo=1&pageSize=1` | tenant-id:1，无Authorization/Cookie | code=401 |
| 3 | `/admin-api/infra/config/page?pageNo=1&pageSize=1` | tenant-id:1，无Authorization/Cookie | code=401 |
| 4 | `/admin-api/member/user/page?pageNo=1&pageSize=1` | tenant-id:1，无Authorization/Cookie | code=401 |
| 5 | `/admin-api/supply-chain/projects?pageNo=1&pageSize=1` | tenant-id:1，无Authorization/Cookie | code=401 |

HTTP状态、原始响应、业务code分别记录；HTTP200不是业务成功，HTTP401本身也不能代替业务JSON。404/503、HTML、空正文或其它code均不通过。只支持无登录路由/拒绝契约，不宣称认证权限RPC或会员业务正常。

- [ ] 允许最长120秒只读等待异步审计持久化，每5秒核对一次，不重复HTTP。完成后执行本机：

```bash
python3 .amp/in/pro106-x46/db/runner.py after-get --approved
```

核验器显式只读/rollback，要求infra_api_access_log恰好5条：system租户0、system用户401、infra配置401、member用户401、SC项目401，应用/路径/方法/结果组合各1；其它身份/结构/92历史/checksum/OSS/sc数据不变。若某次失败或只执行部分GET，不将after-get失败当作删审计理由；保留实际部分结果，用只读诊断区分后另审续执行。

## 6. B7：真实prod日志与最终运行验收

- [ ] 读取五新容器本次窗口本地文件及docker日志，按现有日志规范分类运行/关闭异常；不得混入旧容器累积日志作通过证据，也不以ERROR计数充当业务失败率。
- [ ] 只读查询pro143既有ES，按实际mapping匹配`app_name`、`env=prod`、本次时间窗口及与本地一致的自然启动/请求消息，五应用均至少有可对应的真实事件进入`app-logs-prod-<app_name>-*`。不得以X5合成样本代替，也不额外发样本。使用UTC事件日期考虑跨日，不假设新目标字段instanceId/logType均已实现。
- [ ] 对同批可对应事件检查旧`app-logs-<app_name>-*`没有重复/错分流；只读核对既有test前缀及共享管道/模板未变，不承诺自然test流量持续、权限隔离或日志零丢失。集中日志最长120秒查询预算，逾期未达标停止验收，不修改pipeline/开全局报文或关闭ELK掩盖。
- [ ] 最终核对五新config ID、运行/健康、四业务prod注册各1、gateway不注册/loopback、restart=no；Redis身份/启动时间/restartCount及其它共享服务未变；Nacos正文/正式env未变，生产Compose只换五镜像。
- [ ] 再执行一次只读`after-get`，归档五GET响应/5审计、19+73零迁移/历史、SC两次70秒观察、五次关闭窗口与实例/端口证据、真实prod日志对应关系。证据本机`.amp/in/pro106-r4b/`，受限0600，不把原始日志/凭据上传artifact；文档只发布无秘密摘要。

## 7. 故障止损、保留与结束状态

任何配置/制品/数据漂移、启动超时、新迁移/锁异常、Nacos关闭故障、业务/队列/nonce等异常增长、GET/审计不符或日志错分流，停止后续动作。只按§1逆序停止本轮已启动新应用，保持restart=no；取证后只读确认端口/注册消失和数据库实际状态。GET前失败用`restart`核验，五GET全部完成后用`after-get`，部分GET则保留实际数量并单独只读诊断，不修改核验器或数据伪造通过。

不使用总up/down、不停止Redis/共享Nacos/ELK、不kill -9/强制删容器，不自动重试或延长窗口；如stop超时，记录实际强杀/残留并暂停，不能再称优雅关闭通过。不自动覆盖Nacos/env、恢复旧应用运行、重新导入或执行SQL修补；保留新旧包/镜像、已提交数据/92历史、日志与诊断。候选Compose即使已落盘也只是文件状态，不代表五服务都替换成功，必须报告逐服务实际状态。

成功结束：五个新后端保持运行、restart=no，仅完成无入口后端恢复与本单验收；不开放前端/Nginx/公网业务入口，不启READY/交易/XXL。失败结束：停止本轮已启动应用并保留数据，不擅自恢复旧3.0.3。两种结果均须更新文档并明确未验收项，提交/推送仍不在授权内。

## 8. 本次拟请求批准与排除范围

**拟审批措辞：** “R4-A实际通过后，批准R4-B当前窗口：备份并替换五镜像引用，归档后删除五个停止的旧应用容器，逐服务create/start及各一次stop/start，执行既有维护生命周期、冻结五GET/审计和真实日志验收；失败只停止本轮应用，不重导数据、不重放022。”

当前只是整理，**不要求现在预先批准R4-B**。建议先批准R4-A，取得目标兼容性/现状证据后再审批本单；若A结果或执行窗口变化，B写前仍须重核，不能自动续跑。

继续排除：登录/刷新/退出token、管理员密码/密钥变更、真实权限/会员成功RPC、WS消息、OSS对象读写、业务发号/订单/资金/供应商外呼、READY放行、自动恢复策略、前端/Nginx/DNS/证书、云安全组/备份快照/生产DDL修补、共享服务升级重启、Git提交推送。用户已豁免的云侧恢复/网络证据不重新索取；保留不承诺灾难恢复和网络隔离的限制。

## 9. R4-B实际执行与门禁暂停（2026-11-11 19:16 +08）

用户明确批准：“批准R4-B，按审批单执行受控恢复与验收，不重导数据、不重放022”。本轮按失败止损分支结束，**不是五后端恢复成功**。

### 9.1 已完成动作及创建阶段诊断

1. B0只读核对主机/data UUID/boot、Docker24.0.9/Compose2.26.1、旧容器完整身份/停止状态、无端口/注册、Redis、五镜像、五env和Nacos正文均通过；既有`runner.py restart --approved`通过。
2. 创建受限备份目录`/data/supplyhub-prod/apps/r4b-20261111/`，保存原Compose、五旧容器完整inspect/docker日志及可写层检查结果。仅有原两处bind和已核空的临时目录，无未归档重要可写层数据。备份不覆盖。
3. 在apps目录解析候选Compose，通过结构化比较确认只改五个image后原子切换。正式Compose SHA为`afda8177873d5c2194bf5ddead6d986202028bb5e010734d8ab0302901976aa8`；备份原SHA为`ca99b443159acbdfd4da29238a4eb1b8f56280f4d1372a2bf2efb300652a3390`。这不代表五容器都已替换。
4. 仅删除已备份的旧system `0fdaf9f7401842e8698561412bff694c2e24314a63eaa55b8364e5a5f66af7b9`，create一次新system `19a54fe1d70bd01b5cf1d5a1118ada41c63cd2ab59fb2fa02f5fe58edf11b620`，引用冻结Image ID `sha256:1c4f6c0535247c743af504287b41469bc7502bd06dfb3a2fe585cf46a6c96e93`。
5. 创建门禁初次暂停于完整Config列表顺序比较；只读证实Env全量键值相同且无重复键，只有排列顺序不同。旧HostConfig的OomKillDisable=null与新false均为默认不禁用OOM killer；原/候选Compose均未设置此项、内存均2GiB，Docker默认语义见[官方资源约束说明](https://docs.docker.com/engine/containers/resource_constraints/)。另一次门禁暂停于Mounts数组顺序：连续12次只读inspect已实际复现同一容器两bind数组重排，所有挂载字段按唯一Destination比较完全相同。执行器据此按键值集合/目标路径比较全字段，仅归一上述已核默认表示，不跳过任何实际配置值；镜像、env、Compose、Nacos未调整。保留诊断，未重复rm/create，已有created容器完整复核通过后才首次启动。

### 9.2 首次启动失败门禁与止损

- system于19:14:35 +08首次启动；prod profile、准确DataID装载/监听、Started、Docker健康探针退出0和Nacos单实例的IP/端口/healthy/enabled检查均达到执行器前置条件。
- 19:15:05 +08在`startup_runtime_checks`阶段触发`listener binding mismatch`，尚未进入该启动的正常完成后DB步骤或计划stop/start。执行器只把`ss -H -lnt`返回的地址字符串与`172.19.64.106:60081`做精确比较，**失败时未保存原始ss行/解析地址**，这属于本轮取证缺口。
- 因原进程已停止，当前只读资料不足以确认当时实际绑定错误，亦不足以确认仅为IPv4-mapped IPv6/括号等显示差异；地址格式问题只是假设，不将其当作已证实根因，不放宽为通配监听、不改配置重试。
- 按§7仅停止本轮已启动的新system，未启动旧镜像或其它服务。system于19:15:17 +08退出143、OOM=false，端口/注册归零，restart=no。正常关闭日志在19:15:06记录`De-registration finished`，19:15:16记录`Nacos client graceful shutdown has been executed successfully`及Tomcat graceful shutdown；本次关闭窗口无ERROR、NullPointerException、sharePublisher或NotifyCenter.INSTANCE。不能仅因INFO日志的logger包含`NacosGracefulShutdownDelegate`类名就判定关闭失败；应区分成功消息与异常。**此为单次止损关闭证据，不替代五服务计划内关闭/再次启动验收。**
- 已从启动日志复核system迁移`Run: 0 / Previously run: 19`、启动ERROR行0；未出现新迁移。19:16:31 +08停后既有只读`restart`核验退出0：189表/130个sc表/314个datetime(3)、19+73=92历史/checksum/锁及批准身份/字典/OSS/sc基线、CLOSED均通过，审计仍空。没有修改核验器或数据迎合预期。

### 9.3 当前实际容器与未完成范围

| 服务 | 当前对象 | 本轮启动 | 结束状态 |
| --- | --- | --- | --- |
| system | 新容器19a54fe1d70b，新冻结镜像 | 一次；已止损停止 | exited，143，无OOM |
| infra | 原容器e8bab1aaddb5，原镜像 | 未启动/未替换 | exited |
| member | 原容器d2c9ea8ee0fe，原镜像 | 未启动/未替换 | exited |
| supply-chain | 原容器c8d533ba10ff，原镜像 | 未启动/未替换 | exited |
| gateway | 原容器ccb8876a4e3d，原镜像 | 仍从未启动/未替换 | created |

五应用均restart=no、五端口无监听、五服务注册为0；Redis完整ID/启动时间/restartCount复核未变且运行，五env及Nacos正文未变。本轮未操作共享ELK/Nacos服务。正式Compose已指向五新镜像，**容器实际处于一新四旧的停止状态**，不能直接运行总up或据文件状态宣称恢复完成。

尚未完成：system正常启动门禁与再次启动、其余四服务替换及启停、SC两次70秒观察、五GET/5审计、五应用自然prod日志和最终运行验收。五GET一次都未发送，不删审计或重导/重放022。未开放前端/Nginx/DNS/READY/交易/外呼，未提交推送。

受限证据：本机`.amp/in/pro106-r4b/`及远端上述目录。关键文件包括`b0-read.json`、`b0-prepare.json`、创建诊断与`system-verify-created.json`、`system-start1.json`、`safestop.json`、`paused-final-state.json`、`paused-final-db.json`、关闭日志分类记录；完整旧inspect/日志仅受限留存，不上传公开产物。一次性执行器清理前记录SHA，原包/镜像/运行数据/备份均保留。

19:21 +08结束复核再次确认五应用完整ID/状态/启动停止时间未变、端口/注册0、Redis未变、正式配置及全部受限备份保留，既有只读`restart`核验再次退出0。汇总`result.json`状态为`R4_B_PAUSED_LISTENER_GATE`，SHA-256=`d167a482a2faacf880e6e5aebe9ebcb04f9b0e1e6a29946e3d4b42ee2124750c`；一次性执行器hash见`temporary-executor-sha256.json`。配置检查与文档`git diff --check`通过，不代表恢复门禁通过；本轮没有重跑本地全量业务测试。

## 10. 单次system诊断启动批准范围（已批准并完成，不重跑）

用户已明确批准“批准§10，仅system单次诊断启动并停回，不继续其它服务或五GET”。下列为获批范围；实际执行结果见§11，窗口已结束，不授权再次执行或续跑剩余恢复：

- 复核上述暂停状态、冻结镜像/Compose/env/Nacos和只读数据库；修正本地诊断执行器先留证再判定，不修改生产应用/配置。
- 仅允许现有新system容器**一次start**，不rm/create、不替换其它四服务。最长180秒内先保存原始`ss -H -lnt`、按端口定向的IPv4/IPv6监听、容器PID/启动时间、健康及注册证据，再判断绑定。只有实际证明等价的IPv4/IPv4-mapped IPv6才可归一；通配/其它地址不通过。
- 无论诊断结果是否正常，均只stop此次system，45秒宽限，核端口/注册归零及关闭日志，再运行既有只读`restart`核验；不自动第二次start，不进入其余服务、GET或正式验收。出现异常按既有止损，不改配置/制品/数据修凑。
- 诊断后提交实际监听及执行器修正结论，再申请剩余R4-B续执行。现有生产写入/启动授权不自动延伸为失败后的重试授权；仍不重导数据、不重放022、不改共享服务、不提交推送。

**原申请措辞（已获上述批准）：** “批准§10，仅现有新system一次诊断启动并停回，保存原始监听证据及只读数据库核验，不继续其余服务或五GET。”

## 11. §10单次诊断实际结果（2026-11-11 19:29 +08，完成并停回）

### 11.1 执行范围与前置核验

本轮严格只对现有新system `19a54fe1d70bd01b5cf1d5a1118ada41c63cd2ab59fb2fa02f5fe58edf11b620`执行**一次start和一次stop**，没有rm/create、换镜像、修改生产配置或启动其它服务。主机/data UUID/boot、Docker/Compose、五容器ID/暂停状态/全部Config与HostConfig有效字段、两处bind、五env/Nacos正文、Redis身份/启动时间/restartCount及system镜像/rootfs均复核通过；启动前既有只读`restart`数据库门禁通过。

前置比较首次暂停于system创建快照的OomKillDisable=false而当前exited为null；只读全字段差异证明仅此项变化，其它服务无差异。按§9已确认的默认语义归一该字段后通过，其它字段仍完整比较，不修改容器或期望合同。该暂停发生在start前，未消耗获批单次启动；原始暂停与诊断另存。

### 11.2 原始监听、内核与进程证据

system于19:28:24.583 +08启动，19:28:55.607 +08完成prod、指定DataID装载/监听、Started、Docker healthy和Nacos指定IP/端口单实例检查。启动过程中每约2秒先保存原始socket证据，再判定，不依赖失败后补取。

| 证据 | 实测值与结论 |
| --- | --- |
| `ss -H -lnt`原地址 | `[::ffff:172.19.64.106]:60081` |
| 定向`ss -H -lntp` | 同一地址，`java,pid=328346,fd=147` |
| IPv4/IPv6分开查询 | IPv4无该socket；IPv6显示相同映射地址、inode2863674、v6only:0，不是`[::]`或`0.0.0.0`通配监听 |
| `/proc/net/tcp6` | local=`0000000000000000FFFF00006A4013AC:EAB1`，state=0A/LISTEN，inode2863674；独立解码为`::ffff:172.19.64.106`、端口60081 |
| 容器进程/socket归属 | init PID328333，Java子进程PID328346；该Java进程FD实际持有同一socket inode2863674，排除其它进程碰巧监听 |
| 原门禁复现 | 对捕获地址与`172.19.64.106:60081`作原字面列表比较仍返回false；按IPv4-mapped IPv6语义及内核归属核对返回true |

**结论：已复现“实际绑定正确，但原执行器按字符串字面比较误报”的原因，不是应用监听到其它地址。** 不改`server.address`、JVM IPv4选项、端口或镜像来迎合显示格式。19:15首次窗口的原始ss行仍无法追回，本轮是同一冻结镜像/配置/容器的受控复现，不伪称补齐了历史原始输出。

离线用真实捕获值复验比较方式，并覆盖8个区分性输入：接受正确IPv4和正确映射地址；拒绝`[::]`、`0.0.0.0`、其它IPv4映射、错误端口、loopback及其它IPv6，全部符合预期。后续执行器应先保存原始证据，再规范解析地址/端口，仅接受批准的精确地址或其确切IPv4映射，并与实际容器进程归属交叉核验；不能简单删除监听断言或接受任意含有目标IP的字符串。本轮仅验证该判定方式，尚未交付可直接续跑的恢复执行器。

### 11.3 停回、数据及剩余边界

- 19:28:55.672 +08发起仅system停止，命令退出0，耗时10.482秒；19:29:06.104 +08停止完成，退出143、OOM=false。关闭窗口Nacos成功注销及`Nacos client graceful shutdown has been executed successfully`均存在，ERROR0，NullPointerException/sharePublisher/NotifyCenter.INSTANCE等失败标记均无。
- 本次system日志`Run: 0 / Previously run: 19`。19:29:31 +08停后既有只读`restart`核验退出0：189表/130个sc表/314个datetime(3)、完整92历史/checksum/锁、批准身份/字典/OSS/sc基线与CLOSED均保持，访问审计仍空。未修改核验器、数据库数据或迁移历史。
- 启动WARN13行已分类：9条Spring BeanPostProcessorChecker提示Bean未被全部后处理器处理；4行Logback `<if condition>`弃用提示及文档链接，未发现本轮启动ERROR。保留原日志、不抑制、不在本次顺带修改框架或日志配置；这些提示不代表真实权限/RPC等未执行业务已通过。
- 停后五端口无监听、五服务注册0；system仍同一新容器exited，infra/member/SC仍原容器exited、gateway原created从未启动，全部restart=no；其它四应用及Redis的完整ID/Image/State/RestartCount与启动前相同，五env/Nacos及正式Compose未变。
- 五GET一次都未发送；没有恢复其它四服务、发送合成日志、改共享服务、开放前端/Nginx/DNS/READY/交易/外呼、重导/重放022或提交推送。本次只完成诊断，不将其重标为五服务计划启停或完整生产恢复通过；剩余R4-B仍须另批。

本机证据`.amp/in/pro106-r4b-s10/`，远端仍在原受限目录，新增`s10-*`：单次启动防重标记、16份socket时序快照、独立启动/停止日志及诊断结果均保留0600。`diagnostic-result.json`保存本次实际结果，`final-state-and-sockets.json`保存全量socket快照/远端证据SHA与最终生命周期；前后DB结果、8输入离线验证及WARN分类单列。汇总`result.json`状态`S10_DIAGNOSIS_PASS_STOPPED`，SHA-256=`3e09d8d46efb8affc4491b6cb51869ca58e96a8c0c7866bf649ff519682107a9`；一次性执行器留SHA后清理，原§9证据及所有包/镜像/数据/备份保留。

## 12. 剩余R4-B续执行审批单（待批、未执行）

> 本标题及以下状态保留审批准备时原稿；随后用户已批准并执行，当前实际结果以§13为准，不再将本节“待批/未执行”当作现状或再次启动许可。

### 12.1 审批目标与已完成边界

本单只申请从§11结束状态续做剩余恢复和验收，**不是重新执行R4-A、B0或§10**。原R4-B在失败止损后结束，§10只批准诊断并停回；两次授权均不作为本次启动许可。批准后按本节增量范围与§2—§7未变门禁执行；本节对起点、计数及比较方式的说明优先于历史“全部旧容器”描述。

| 已完成，禁止重复 | 本次仍待批准的动作 |
| --- | --- |
| R3-B五镜像构建冻结、R4-A分发/load/无网JRE探针 | 只读核已导入目标Image ID及冻结证据，不重新构建、导入或运行JRE探针 |
| 五旧容器/日志及旧Compose已归档，正式Compose已切换五镜像 | 核备份及当前Compose SHA；不覆盖原证据、不再次替换Compose |
| 旧system已删除，冻结新system已create | 复用同一新system，不再rm/create；申请本窗口start→门禁→计划stop→start→全部门禁 |
| §10一次诊断启动并停回，监听误判原因已验证 | 不重做诊断；恢复执行器先做离线区分性验证，再按修正后的有效语义比较 |
| 其它四旧容器仍保留、五GET未发 | 逐个核对归档后删除四旧容器，各create一次、两次start及中间一次计划stop；最后冻结五GET各一次与审计/日志验收 |

**启停计数显式申请：** 成功路径五服务各两次start、一次计划stop，共10次start、5次计划stop；system此前的止损关闭和§10诊断关闭仅为历史证据，不自动折抵本窗口正式启停验收。失败则停止后续计划，额外只允许§12.7的止损stop，不允许失败后的再次start。成功后五个新应用保持运行、restart=no；不开放业务入口。

### 12.2 执行前只读复核与固定对象

以下为**2026-11-11 19:34:27 +08的历史结束基线**，不是本次实时巡检结果。审批后、任何生产写动作之前，复核主机/data UUID/boot、Docker/Compose、五容器完整身份/生命周期、端口/注册0、restart=no、Redis身份及生命周期、五env/Nacos正文和正式Compose；任何漂移均先停，不覆盖他人变更。

| 服务 | 必须匹配的完整容器ID | 历史状态 / 本次容器动作 |
| --- | --- | --- |
| system | `19a54fe1d70bd01b5cf1d5a1118ada41c63cd2ab59fb2fa02f5fe58edf11b620` | 新exited；仅复用启停 |
| infra | `e8bab1aaddb59bb00776695c15369bc1af276db5fe4d17c5721852903abafc4b` | 旧exited；归档复核后精确rm/create一次 |
| member | `d2c9ea8ee0fe967b828d5f908a6bc5d56158d27d39eb677c8597cc5405ba16f3` | 旧exited；归档复核后精确rm/create一次 |
| supply-chain | `c8d533ba10ff0cff634a2ca7643e8c334284ee3d0a50a556874f29f93a2c4b5b` | 旧exited；归档复核后精确rm/create一次 |
| gateway | `ccb8876a4e3df385bc5e4629c48ca2597d5a2d814baceff77f53648ffc958370` | 旧created、未启动；归档复核后精确rm/create一次 |

system历史StartedAt=`2026-11-11T11:28:24.58348433Z`、FinishedAt=`2026-11-11T11:29:06.104809426Z`；不得沿用§9首次暂停时间比较。Redis完整ID=`a932127e7db784277840f42cd289cef13515643dec30210280106d41c9bfb113`，历史StartedAt=`2026-11-10T01:14:24.836741404Z`、restartCount=0，运行且不在操作白名单内。其它完整State/Config与§11受限结束快照比对，不公开Env/凭据。

| 冻结输入 | 本地基准SHA-256 |
| --- | --- |
| `.amp/in/pro106-r3b/manifest.json`，五目标Image ID仍按R4-A§2 | `70308f13b5b0610e7e06a9851696bee0f6b3c4a7d341f95164599dfa38229ccc` |
| 正式Compose / R3-B候选正文 | `afda8177873d5c2194bf5ddead6d986202028bb5e010734d8ab0302901976aa8` |
| 原Compose备份，只核验、不恢复覆盖 | `ca99b443159acbdfd4da29238a4eb1b8f56280f4d1372a2bf2efb300652a3390` |
| `.amp/in/pro106-x46/db/runner.py` | `409954f7e1453b1fb9483c5b3807503d751f86da232483e88146b5faab06f5e4` |
| `.amp/in/pro106-x46/release/acceptance-requests.json` | `675fec77459e843d7665d24a40802fddaf68d3bf72a0ac22445bd1d6a614de38` |
| `.amp/in/pro106-r4b-s10/result.json` | `3e09d8d46efb8affc4491b6cb51869ca58e96a8c0c7866bf649ff519682107a9` |

写前运行冻结核验器的`restart --approved`只读阶段，要求189表/130个sc表/314个datetime(3)、19+73=92历史及checksum/锁、批准身份/字典/OSS/sc数据与CLOSED均通过，访问审计仍空。仅授权`restart`和完成五GET后的`after-get`只读阶段，**不授权该脚本其它阶段或修改其断言**。

证据继续保留原`/data/supplyhub-prod/apps/r4b-20261111/`，本窗口只创建独立`continuation-<实际UTC窗口标识>/`子目录；本机对应`.amp/in/pro106-r4b-continuation/`下独立窗口子目录。目录0700、文件0600，不覆盖旧备份/§9/§10证据；先核四旧归档完整且可写层无未纳入合同的重要数据，再按完整旧ID删除。漂移或归档缺失先停，不以另起全流程掩盖。

### 12.3 执行器前置验证：修正表示误判，不放宽合同

获批后先在本机整理并检查一次性续执行器，离线通过后才连接生产执行；本次审批准备不创建或运行生产执行器。要求使用§11真实原始样本，保留验证报告及执行器SHA，阶段失败不得自动回到start或重新create。

- 监听：先落盘原始`ss`/定向IPv4与IPv6输出，再解析精确地址和端口；仅接受§2批准IPv4或其确切IPv4-mapped IPv6等价表示。回归至少覆盖§11八个区分性输入，补核gateway批准的`127.0.0.1:60080`与通配/他IP/错端口拒绝；不得子串匹配或取消断言。现场必须与容器当次init/Java PID及socket归属交叉，不能复用诊断时PID/inode。
- Env：完整键值且无重复键后，允许列表顺序差异；Mounts：按唯一Destination匹配后比较全部字段，允许列表重排，不能仅比较路径数量。
- OomKillDisable：只对已证实的created=false/exited=null默认“不禁用OOM killer”语义归一；其余HostConfig/Config字段不忽略。不得用表示差异理由接受镜像、资源、挂载、命令或安全项漂移。
- 关闭日志：正常INFO中的`NacosGracefulShutdownDelegate`类名不是失败；按本次窗口实际异常、因果和关闭结果判定，不能因类名出现误报，也不能只看成功句或退出143而忽略失败。

### 12.4 串行恢复与运行参数

严格按**system→infra→member→supply-chain→gateway**，每服务完成两次启动及中间正式关闭的全部门禁后再下一服务。system复核后直接单服务start；其余四服务到各自步骤时先核精确旧ID/归档、无新增数据，再一次`docker rm`（不带force/-v），按§3.1原命令单服务`create --no-build --pull never --no-recreate`，核新容器实际Image/完整运行合同。不得重建system，不加目标Compose不支持的create `--no-deps`，不运行总up/down/restart、不自动创建依赖。

| 服务 | 固定绑定 | Xms=Xmx / 容器内存上限 | 用户 / Redis |
| --- | --- | --- | --- |
| system | 172.19.64.106:60081 | 1g / 2g | root / DB7 |
| infra | 172.19.64.106:60082 | 768m / 2g | root / DB15 |
| member | 172.19.64.106:60087 | 512m / 1536m | root / DB15 |
| supply-chain | 172.19.64.106:58190 | 6g / 10g | 10001:10001 / DB8 |
| gateway | 127.0.0.1:60080 | 512m / 1536m | root / 无RDS/Redis凭据 |

基础镜像、JRE、最终JAR均沿用R3-B/R4-A冻结制品，不升级或更换。§2全部运行合同不变：host网络、init、prod、restart=no、45秒停止宽限、no-new-privileges、json-file10m×3、仅原logs/runtime两bind、原入口/命令/工作目录/user.home/健康检查及环境值。

每次启动预算180秒，验证prod、准确DataID实际装载、Started、healthy、监听/进程归属及四业务指定IP/端口单实例注册；gateway不注册且仅loopback，任何单一信号不能代替组合门禁。每次system要求Run0/Previously19，SC要求Run0/Previously73，并分别运行既有只读`restart`完整核验；每次SC启动后另满足至少70秒维护生命周期观察，频控保持CLOSED不代表后台线程停用，副作用严格按§4。

每服务第一次启动通过后，单服务`stop -t 45`，检查无OOM/137/超时强杀/原Nacos关闭异常，最长90秒只读确认端口及注册归零；关闭通过再单服务start一次并重走全部启动门禁。所有观察按当次UTC窗口/StartedAt分段，不把历史异常或成功日志混入新窗口。预算不自动延长。

### 12.5 五GET、审计与真实prod日志

五服务最终运行且GET前只读`restart`通过后，按§5冻结文件依次发**恰好五次GET**，每项一次、无重试/重定向/Authorization/Cookie：租户名查询要求JSON code=0/data=1，其余system用户、infra配置、member用户、SC项目要求JSON code=401及原tenant-id=1。保留原请求/HTTP状态/业务JSON/UTC时间，404/503、HTML或空响应不能算通过；连接5秒/总15秒预算不变。

允许对应访问日志及5条infra审计，最多120秒只读等待异步持久化，不重发GET。五次完整后用冻结`after-get --approved`核恰好5条应用/路径/方法/结果组合及其它数据/历史不变。部分执行或超时结果未知则立即停止剩余GET，保留实际审计，按§12.7处理；不删审计、不改核验器凑满5条。

按§6只读查询五应用本窗口自然启动/请求事件进入既有prod索引，并与本地日志对应；同事件不得重复进入旧/test前缀，核共享管道/模板未变。最多120秒，不发合成样本、不改pipeline、不将此前诊断日志当作五应用本窗口验收。最后再次`after-get`及五新Image ID/健康/绑定/注册/restart=no、Redis生命周期、Nacos/env/Compose核验，给出逐服务和逐门禁实际结果。

### 12.6 明确接受的写入与排除项

仅允许：本窗口受限证据、四个停止旧容器精确删除与四新create、五新应用上述启停，以及§4既有维护生命周期、Liquibase已有校验/锁获取释放、日志/缓存和五GET对应审计。正常路径零新迁移、完整92历史/checksum不变、批准业务基线不变。启动不是纯只读操作，不能承诺后台零写线程或整个生产可原子回滚。

继续禁止：重导数据、重放022、SQL/迁移历史/checksum/锁修补，变更制品/Nacos/env/正式Compose/共享Redis/Nacos/ELK，强删/删volume、旧3.0.3回退运行、自动重试；登录/token/密钥操作、真实业务/RPC成功流、订单/资金/发号/供应商外呼、OSS对象、READY/XXL/交易放行，前端/Nginx/DNS/公网入口/云配置、提交推送。§8其它排除项继续有效，不重新索取已豁免云侧恢复/网络证据。

### 12.7 失败止损、结束状态与批准措辞

任何漂移、超时、启动/关闭/迁移/数据/GET/审计/日志门禁失败，即停止后续动作；仅逆序stop**本窗口实际启动过的新应用**，每个45秒，观察注销/端口消失，不碰仍未替换的旧应用或Redis/共享服务。不自动重启/恢复旧镜像、删新容器或回写Compose，不kill -9；若stop超时/残留，记录并报告，不称停止成功。

GET前失败用既有只读`restart`核验；五GET完整后用`after-get`；部分GET或结果未知只做实际数量/组合的只读诊断，保留已发生数据，不运行“必须5条”检查后删改数据。最终记录停止结果、未执行项及所有证据，后续补测/再启动另审。

成功结束五个新后端保持运行、restart=no，报告正式五次关闭/十次启动、零新迁移、两次SC观察、五GET/5审计及五应用真实prod日志通过；仅为无入口后端恢复验收，不宣称生产业务全面上线或自动重启/灾难恢复能力已验收。失败结束按实况报告已停止/残留、保留全部数据和新旧制品；不得将部分完成包装为恢复成功。

**可直接审批的措辞：** “批准R4-B§12续执行：复用现有新system，按单替换其余四旧容器；五服务串行各两次启动及一次正式stop/start验收，执行冻结五GET/审计和真实prod日志验收；失败只停止本窗口已启动新应用，不重导数据、不重放022，不开放业务入口。”

**本次材料交付状态：待审批、未执行。** 仅本地文档与冻结证据一致性检查；未SSH/查询生产DB、Nacos或ELK，未启动/停止任何服务，未创建或运行生产执行器，未发送GET、提交或推送。

## 13. §12实际执行、infra创建门禁暂停与停回（2026-11-11）

用户明确批准“R4-B§12按审批单续执行，不重导数据、不重放022、不开放业务入口”。本窗口`continuation-20261111T115301Z`已按失败分支结束，**不是五后端恢复成功，也不允许据原批准自动再启动**。

### 13.1 已完成动作与正式system验收

- 本机重核R3-B manifest/候选Compose、冻结runner/五GET及§10结果SHA，无漂移。判定器用11份真实内核监听样本及14个地址/端口输入通过，包含gateway loopback与通配/他IP/错端口反例；Env重排/重复键、挂载重排/实际字段漂移、OOM默认表示/真实变化、正常关闭类名/实际异常正反例均通过。
- 生产写前复核完整主机/boot/data UUID、Docker24.0.9/Compose2.26.1、一新四旧停止状态、完整Config/HostConfig/挂载、已归档旧证据、五目标Image ID、五env/Nacos正文、正式Compose及Redis生命周期通过。准备阶段两次既有只读`restart`均通过；新建独立受限证据子目录，不覆盖原备份，不重复导入、Compose切换或system删除/create。

| system正式步骤（+08） | 实际结果 |
| --- | --- |
| 第一次start，19:53:53.668 | 19:54:24全部启动组合门禁通过，含精确监听/容器进程归属、prod/指定DataID实际装载、healthy和单实例注册；Run0/Previously19，随后只读DB通过 |
| 一次计划stop，19:54:48左右至19:54:59.206 | 耗时10.482秒，退出143、无OOM，Nacos成功关闭/注销，端口及注册归零；本次关闭日志ERROR0 |
| 第二次start，19:55:00.649 | 19:55:31组合门禁通过，Run0/Previously19，随后只读DB通过；同一新容器，没有rm/create |
| 下游失败后的止损stop，19:56:19左右至19:56:30.107 | 耗时10.494秒，退出143、无OOM，Nacos成功关闭/注销，端口及注册归零；不是另一次计划验收，也没有后续start |

两次正式启动日志各WARN13行、ERROR0，保留原始日志；计划/止损关闭日志均WARN0/ERROR0，无原Nacos空指针。本窗口system已满足正式两次启动/一次计划关闭及迁移幂等门禁；不宣称其它服务或五GET已通过。

### 13.2 infra暂停原因：临时执行器取错hash口径

system通过后，旧infra按精确ID、归档及可写层复核，再保存本窗口旧inspect/日志/diff；**只删除一次旧infra，并create一次冻结新infra**。19:56:18.696 +08在启动前完整Config比较断言失败，未向infra发start。member/SC/gateway均未进入替换或启动步骤。

只读全字段诊断确认：在已批准的镜像引用/Compose镜像标签变化之外，唯一不匹配路径为`Config.Labels.com.docker.compose.config-hash`；其它Config全部字段（含Env）、HostConfig及Mounts按既定有效语义完全一致，实际hostname仍为host网络下的`newProd202611`。

| 区分性证据 | 实测与结论 |
| --- | --- |
| 执行器直接取原文件`compose config --hash infra` | `c8c38fc24c36ca0df0259a9f131fef4afa4d84bde0d5f29ce5201922d468ac8f`，与create标签不同 |
| 新infra实际create标签 | `183a0b0e80b3b6274981769b0ce5c4022d839c2d5487ee5ea9b2433cfc367274` |
| 同一正式Compose先只读解析为内存JSON模型，再经stdin运行`config --hash infra` | 完整64位结果精确等于实际create标签；没有写Compose/env或改容器 |
| 只在内存模型把TZ改为Etc/UTC的反例 | 结果不等于实际标签，证明这种校验没有把真实环境变化一律当作通过；未落盘/应用该模型 |
| Compose2.26.1源代码 | `cmd/compose/config.go`的`runHash`显式使用`WithoutEnvironmentResolution`；`pkg/compose/create.go`的`prepareLabels`对create阶段ServiceConfig调用ServiceHash。两阶段输入口径不同，不能默认直接hash相等 |

对应源码：[config.go/runHash](https://github.com/docker/compose/blob/v2.26.1/cmd/compose/config.go)、[create.go/prepareLabels](https://github.com/docker/compose/blob/v2.26.1/pkg/compose/create.go)、[hash.go/ServiceHash](https://github.com/docker/compose/blob/v2.26.1/pkg/compose/hash.go)。

**已验证原因是本次临时执行器比较了不同阶段的hash，不是infra应用配置漂移。** 后续应从同一已解析模型计算期望hash，并仍完整比较其它Config/HostConfig/挂载，不忽略该标签、删除断言或修改生产参数修凑。本窗口只做只读复现和反例验证，没有修改生产运行对象或重开恢复；不把诊断通过变成续执行授权。

### 13.3 停回、最终实况与证据

- infra创建门禁失败后，只stop本窗口运行过的system；19:56:30.107 +08完成。其余服务未发stop/start，未删除或重建新infra。停后与结束前既有只读`restart`均通过：189表/130个sc表/314个datetime(3)、92历史/checksum/锁、批准身份/字典/OSS/sc数据及CLOSED不变，访问审计仍空。
- **20:01:07 +08最后全量只读结束核验：** system新exited，infra新created未启动，member/SC仍旧exited，gateway旧created未启动；五端口/注册0、应用restart=no。member/SC/gateway及Redis完整身份/生命周期与写前相等；五env/Nacos/正式Compose保持原冻结值。后续20:02:37只读hash反例诊断未改变该状态，不将结束时刻当作未来实时巡检结果。

| 对象 | 最终完整ID / 状态 |
| --- | --- |
| system | `19a54fe1d70bd01b5cf1d5a1118ada41c63cd2ab59fb2fa02f5fe58edf11b620`，新exited，最后StartedAt=`2026-11-11T11:55:00.64905016Z`、FinishedAt=`2026-11-11T11:56:30.107954485Z` |
| infra | `81fe08d03d56b3f4cc2eb7922a5082671e5f8d7b558d34f6daaa6d23410829e5`，新created，StartedAt/FinishedAt均为零值 |
| member / SC / gateway | 仍§12.2三个旧完整ID及原生命周期，未替换/未启动 |
| Redis | 仍§12.2完整ID/StartedAt/restartCount=0且运行，未操作 |

五GET全部未发送，SC两次启动/70秒观察、infra/member/SC/gateway正式启停、五GET/5审计及五应用自然prod日志完整验收均未执行。不重导数据、不重放022、不修补SQL/checksum、不开放入口；没有变更共享服务、正式配置、制品或提交推送。

本机受限证据`.amp/in/pro106-r4b-continuation/continuation-20261111T115301Z/`；远端同名子目录位于原`r4b-20261111/`下，目录0700/文件0600。84份远端证据已只读归档到本机`remote-evidence.tar`，逐文件SHA全部匹配；完整inspect/日志/解析模型不上传公开产物。`result.json`状态`R4B_S12_PAUSED_INFRA_CREATE_HASH_VERIFIER_STOPPED`，SHA-256=`469fafe1e1e37314bf471e6d93e896fcafa22e506a0931bb448c4b7d18b9982d`。一次性执行器保留SHA后清理，数据、新旧镜像/包及所有原备份保留。没有重跑全量业务测试，离线检查/实际运行/只读诊断分别记载。

### 13.4 后续最小续执行范围（已批准并执行，暂停结果见§14）

用户已明确批准：“批准§13.4，修正校验后按单续执行，不重导数据、不重放022、不开放业务入口”。本次仅按以下增量范围执行，失败后仍须结束窗口，不自动重试；实际结果另节记录。

上一窗口已按失败分支结束。本次在重新只读复核§13.3停止基线后，修正本机临时hash期望计算并先验证真实正例/环境变化反例；**复用现有新system和新infra，不再次rm/create，也不重做已通过的system正式启停验收**。system仅一次start并重走全部启动/只读DB门禁；infra复核实际完整合同及正确hash后两次start、中间一次正式stop；随后member→SC→gateway三旧容器各归档核验后精确rm/create一次，再各两次start及中间一次正式stop。成功路径新增9次start、4次计划stop。

其余§12门禁及排除项不变：每服务完整通过才下一项、SC每启Run0/Previously73及至少70秒观察/只读DB，五服务最终就绪后冻结五GET各一次/5审计与真实prod日志、180/45/90/120秒预算，成功保持运行restart=no，失败只逆序stop本窗口已启动新应用且不自动重试，不重导数据、不重放022、不开放入口、不提交推送。写前对象或输入漂移则停，不沿用旧容器生命周期作当前基准。

**拟审批措辞：** “批准§13.4，修正本地hash校验后从两新三旧继续，复用system/infra，不重复已通过的system正式启停验收；其余按单完成受控恢复及验收，不重导数据、不重放022、不开放业务入口。”

## 14. §13.4实际执行、member删除前门禁暂停与停回（2026-11-11）

用户明确批准：“批准§13.4，修正校验后按单续执行，不重导数据、不重放022、不开放业务入口”。执行窗口`s134-20261111T121915Z`已按失败分支结束，以下不是恢复成功，也不允许依本次批准自动再次启动。

### 14.1 写前核验与已完成验收

- 本地冻结manifest/runner/五GET/上轮结果SHA核验通过；真实22条监听记录及16个地址/端口边界、完整合同漂移反例、正常关闭/失败日志、上轮hash误报复现均通过。修正为已解析Compose模型计算hash后，现场system/infra完整Config/HostConfig/Mounts正例通过；五服务分别把TZ改为Etc/UTC的仅内存反例均被拒绝，不写入或应用模型。
- 20:18:19 +08写前只读核主机/boot/data UUID、Docker24.0.9/Compose2.26.1、完整停止生命周期、端口/注册0、五镜像config Id及RootFS、五env/Nacos正文、正式Compose/旧备份及上轮84份远端证据SHA，均无漂移。20:19:17准备阶段再次核验后只新增本窗口受限证据目录，复用system/infra，不重建容器或重新分发镜像。
- 写前冻结`restart --approved`只读数据库核验退出0；pro143 Logstash实际运行hash及文件SHA均`72f0d144da5bb7e806acb0b52efe10c64ea61aa8be65c65e9dd5e6479b45a05f`，ES9201、Logstash9600及既有共享容器就绪；只读留模板/ILM/mapping，不改配置，不发日志样本。

| 本窗口步骤（+08） | 实测结果 |
| --- | --- |
| system一次恢复启动 | 20:19:18.963启动，20:19:49.978组合门禁通过；精确绑定/容器Java进程归属、prod/指定DataID实际装载监听、Started/healthy及指定IP/端口单实例注册通过；Run0/Previously19，随后冻结只读DB通过；没有重做正式stop/start验收 |
| infra正式第一次启动 | 20:20:23.654启动，20:20:54.618组合门禁通过；复用已有新infra，不rm/create |
| infra一次计划关闭 | 20:21:06.105完成，10.479秒，退出143、无OOM，Nacos成功关闭/注销、端口及注册归零，关闭WARN0/ERROR0 |
| infra正式第二次启动 | 20:21:07.593启动，20:21:38.576组合门禁通过；同一新容器 |
| member替换前门禁 | 20:21:53.992因docker diff字面比较不相等暂停；在保存create-attempt及docker rm之前触发，旧member未删除、未create、未启动；SC/gateway未进入操作 |
| 失败止损infra | 20:22:05.487停止完成，10.480秒，退出143、无OOM，关闭/注销成功、端口/注册归零，WARN0/ERROR0 |
| 失败止损system | 20:22:16.099停止完成，10.485秒，退出143、无OOM，关闭/注销成功、端口/注册归零，WARN0/ERROR0 |

本轮实际只有3次start、1次计划stop及2次止损stop；没有执行拟定成功路径剩余6次start及3次计划stop。system启动WARN13/ERROR0，infra两次各WARN11/ERROR0，原始日志保留，不将计数替代完整业务验收。累计正式system两次启动/一次关闭已在§13通过，infra两次启动/一次关闭本轮通过，后续不得重复这两项正式验收。

### 14.2 已复现原因：docker diff输出重排被字面比较误报

本轮执行器在删除member前使用`diff.strip() == archived_diff.strip()`比较完整输出。只读诊断在**同一停止容器、同一生命周期**连续两次调用`docker diff`，其中一次先列`/data`分支，另一次先列`/tmp`及`/usr`分支；两次输出字面不同，但全部操作码和完整路径条目完全相同，且与旧归档一致。没有新增/删除/改变任何条目。

随后只读逐个复核仍未操作的member/SC/gateway，完整条目分别15/16/6条，按完整行排序后与各自归档精确相等，三个容器生命周期仍与写前相同。现有证据证明比较失败来自输出重排，而非新增或变化条目；docker diff本身不提供文件内容逐字节一致性证明。**本次暂停由我编写的临时执行器对无序输出作整段比较造成**，并未证明生产应用故障；失败门禁仍按批准分支终结，不以诊断通过自动续跑。

后续比较应保留原始输出，并按“操作码+完整路径”的完整条目排序比较，保留重复次数，不只比较数量、路径集合或忽略操作码。已使用本轮真实输入完成离线区分性验证：原字面比较错误拒绝真实重排；排序后接受三份真实等价输出；每份分别新增路径、删除条目、改变操作码、增加重复条目的反例全部拒绝。本轮没有修正后重新执行生产替换或再次启动。

为避免再次边执行边发现表示误报，后续必须把三个旧容器的可写层原始输出/语义比较、全量合同、归档完整性及正确hash纳入**任何start之前的全体只读预检**，并整体复核执行器中的比较断言与各阶段证据命名；不能只修此行后直接启动。

### 14.3 最终停止状态、数据与证据

20:22:40及20:23:55 +08只读结束核验确认五应用均停止、五端口/注册0、restart=no；member/SC/gateway完整ID/Image/生命周期与写前相同。system/infra完整ID不变，最后生命周期如下，**下一窗口必须使用本节新基线，不能复用§13的历史StartedAt**：

| 服务 | 完整ID / 最新状态 |
| --- | --- |
| system | `19a54fe1d70bd01b5cf1d5a1118ada41c63cd2ab59fb2fa02f5fe58edf11b620`，新exited；StartedAt=`2026-11-11T12:19:18.963533488Z`，FinishedAt=`2026-11-11T12:22:16.099575096Z` |
| infra | `81fe08d03d56b3f4cc2eb7922a5082671e5f8d7b558d34f6daaa6d23410829e5`，新exited；StartedAt=`2026-11-11T12:21:07.593254974Z`，FinishedAt=`2026-11-11T12:22:05.487841618Z` |
| member / SC / gateway | 仍§12.2原完整ID和生命周期，member/SC为exited，gateway为created；未替换/未启动 |
| Redis | 仍§12.2完整ID/StartedAt/restartCount=0，运行未操作 |

本轮写前、system启动后、止损后及结束前共4次冻结`restart`只读数据库核验均退出0，覆盖189表/130个sc表/314个datetime(3)、19+73=92历史/checksum/锁、批准身份/字典/OSS/sc基线及CLOSED，访问审计仍空。五env/Nacos正文及正式Compose保持冻结值。共享ELK三个容器的ID/Image/启动时间/restartCount未变，运行pipeline/模板/ILM与写前一致；没有做五应用自然prod日志完整验收。

未执行：member/SC/gateway替换及正式启停、SC两次70秒观察、冻结五GET/5审计、五应用真实prod日志及最终运行验收。五GET全部未发，没有重导、重放022、SQL/checksum修补、共享服务变更、入口/READY开放、真实交易/外呼或Git提交推送。

证据位于本机`.amp/in/pro106-r4b-s134/`与远端`/data/supplyhub-prod/apps/r4b-20261111/s134-20261111T121915Z/`，目录0700/文件0600；124份远端证据已归档为本机`remote-evidence.tar`并逐文件SHA全部匹配，tar SHA-256=`6151bea26b43520074c048f7cc947e5b1e486e6d2504782a3bfd1baadd4e1e17`。原始inspect/日志及配置只受限留存，不上传公开产物；一次性执行器保留执行前/实际执行SHA后清理，新旧镜像/包、数据及全部历史证据不删。汇总result.json状态为`R4B_S134_PAUSED_MEMBER_DIFF_ORDER_STOPPED`。没有重跑全量业务测试，不把本地比较器验证、实际起停、只读诊断混称完整验收通过。

### 14.4 后续最小续执行范围（已批准并执行，暂停结果见§15）

用户已明确批准：“批准§14.4，先整体复核及全体只读预检，再按单续执行，不重导、不重放022、不开放入口”。以下为本窗口批准范围，实际结果另节记录；此前暂停窗口不重跑。

上一窗口已结束。本节批准范围：先整体审查临时执行器，按§14.2修正完整diff条目比较，用真实正例及新增/删除/操作码/重复反例验证；在任何start前对三旧可写层及五实际合同/hash/冻结输入、归档、停止基线/数据库/共享日志平台全部只读预检通过。任一实际漂移先停，不能修改生产配置或核验器迎合通过。

复用现有新system/infra，**各仅一次start并完成全部启动门禁，不重复两者已通过的正式关闭/再次启动验收**；system仍Run0/Previously19且只读DB通过。随后member→SC→gateway各归档复核、精确删除原旧ID并create一次，各两次start及中间一次正式stop。成功路径新增8次start、3次计划stop；失败只逆序stop本窗口实际启动的新应用，不自动重试。其余§12门禁/冻结五GET各一次/5审计/真实prod日志/SC每次70秒及只读DB/预算和排除项保持不变，成功保持运行restart=no；不重导数据、不重放022、不开放业务入口、不提交推送。

**拟审批措辞：** “批准§14.4，先完成执行器整体复核及全体只读预检；复用system/infra各单次恢复，不重复已通过的正式启停验收，按单完成剩余恢复与验收，不重导数据、不重放022、不开放业务入口。”

## 15. §14.4实际执行、审计结果码门禁暂停与停回（2026-11-11）

执行窗口`s144-20261111T124550Z`已按失败分支结束，**不是恢复成功，不允许依本次批准再次启动、重发GET或修改审计断言**。

### 15.1 整体复核与全体只读预检

用户已批准§14.4。任何应用启动前完成执行器整体复核及离线区分性验证，报告保存在本机受限目录`.amp/in/pro106-r4b-s144/offline-validation.json`：三旧真实diff/重排及新增、删除、操作码、重复次数反例；完整Config/HostConfig/Mounts及表示差异；五服务精确/IPv4映射监听10正20反例；正常关闭与真实失败；ELK模板重排、真实漂移及自然事件错分流/重复；完整成功编排8start/3计划stop/3create/5GET与五阶段失败止损、部分GET不重发。以上为离线验证，不冒充现场验收。

20:44:35 +08全体只读预检通过：主机/boot/data UUID、Docker/Compose、两新三旧完整停止生命周期、五端口/注册0、五实际完整合同及已解析hash/环境变化反例、五镜像Id/RootFS、三旧完整diff15/16/6条、归档及上轮124份远端证据SHA、正式Compose/env/Nacos正文均匹配。冻结`restart`只读数据库核验退出0；pro143共享容器生命周期、运行pipeline/模板/ILM策略与上轮结束证据一致。预检没有启动应用、删除容器、发送五GET或修改配置/数据。

### 15.2 实际恢复及正式启停验收

20:45:52 +08再次预检通过后建立独立受限证据子目录。system/infra复用已有新容器；member→SC→gateway各先保存旧inspect/docker日志/完整diff，按核准旧完整ID各rm一次、单服务create一次，并核完整实际合同。未再次导入镜像、切换Compose或重建system/infra。

| 服务 | 本轮启动（+08，StartedAt） | 本轮计划关闭 / 结果 |
| --- | --- | --- |
| system | 20:45:54.131；20:46:25组合门禁通过，Run0/Previously19及冻结restart只读DB通过 | 不重复§13已通过的正式关闭/再启 |
| infra | 20:46:59.709；20:47:30组合门禁通过 | 不重复§14已通过的正式关闭/再启 |
| member | 20:47:43.437、20:48:27.314，两次组合门禁通过 | 20:48:25.961停止完成，10.476秒、退出143、无OOM，Nacos关闭/注销成功，端口注册归零 |
| supply-chain | 20:49:08.734、20:51:28.595；每次Run0/Previously73、70.000秒观察及冻结restart只读DB通过，分别141/135条线程记录留证 | 20:51:26.988停止完成，10.484秒、退出143、无OOM，Nacos关闭/注销成功，端口注册归零 |
| gateway | 20:53:42.272、20:54:28.043；20:54:58第二次组合门禁通过，始终仅loopback监听、无注册 | 20:54:26.769停止完成，12.453秒、退出143、无OOM，Nacos配置客户端关闭成功，端口注册归零 |

本轮共8次start、3次计划stop、3次旧容器删除/create；未重做system/infra正式启停。跨§13/§14/本轮，五服务均已完成各自正式两次启动/一次计划关闭验收。每次启动均核prod、指定DataID实际装载/监听、Started/healthy、精确地址/端口及容器Java进程socket归属、四业务唯一healthy/enabled注册；gateway注册为0。两次SC观察中的频控CLOSED及其它既有维护副作用由日志/线程/数据库联合核验，不能解释为全部后台线程停用。

### 15.3 五GET响应通过，但审计结果码不符

五服务就绪后冻结restart只读DB再次退出0，GET前运行核验通过且五自然启动事件已对应docker/本地文件（这不等于ES送达验收）。20:55:44—20:55:48 +08仅经pro106 loopback按冻结顺序各发一次GET，无登录、重试或重定向。

| 请求 | HTTP / 响应JSON | 审计实际result_code | 冻结要求 |
| --- | --- | --- | --- |
| system租户名查询 | 200 / code=0、data=1 | 0 | 0，符合 |
| system用户分页 | 200 / code=401 | 0 | 401，不符 |
| infra配置分页 | 200 / code=401 | 0 | 401，不符 |
| member用户分页 | 200 / code=401 | 0 | 401，不符 |
| SC项目查询 | 200 / code=401 | 0 | 401，不符 |

异步审计已持久化恰好5条，应用/路径/GET各一次匹配，但四条业务拒绝被记为成功码0。冻结`after-get --approved`在此断言退出1，按单立即止损；没有继续执行真实prod日志/最终运行验收，没有删除、更新审计或重发HTTP。止损后的同一冻结after-get再次退出1，明确保留失败，不把它说成数据库全量检查通过。

**停后独立只读诊断，不替代失败门禁：** READ ONLY事务/rollback重核189表集合、130个sc表/314个datetime(3)、92历史checksum/锁、供应链数据及CLOSED、其它56张基础表数据和全部基础DDL、OSS主配置均通过；审计单独保存实际5行，不伪造其期望值、不修改冻结runner或断言。本轮写前、system后、SC两启后及GET前共5次冻结restart通过；GET后的两次after-get均因上述审计失败。

### 15.4 冻结类离线复现与后续边界

核对四业务冻结候选JAR SHA与R3-B manifest一致，再提取真实类用javap核查：四服务的AuthenticationEntryPointImpl、ApiAccessLogFilter、GlobalResponseBodyHandler、ServletUtils类字节各自相同。未登录安全处理器直接`ServletUtils.writeJSON(CommonResult.error(UNAUTHORIZED))`，未设置供访问审计读取的CommonResult请求属性；该过滤器在请求无CommonResult且异常已被安全层处理时默认SUCCESS=0。MVC的GlobalResponseBodyHandler才会设置该请求属性，直接安全响应不经过它。

本机JDK21调用冻结类、模拟Servlet且stub审计出口，无网络/数据库，区分性复现如下：

| 离线案例 | HTTP / body code / audit code | 说明 |
| --- | --- | --- |
| 真实AuthenticationEntryPoint拒绝链 | 200 / 401 / 0，请求结果属性缺失 | 与生产四项不一致完全相符 |
| 仅显式设置MVC结果属性的对照 | 200 / 401 / 401，请求属性存在 | 保持同一响应，审计可读取正确拒绝结果 |
| 正常成功对照 | 200 / 0 / 0，请求属性存在 | 区分正常成功与缺失结果导致的默认成功 |

这是实际审计结果传递缺口，不是docker diff/hash表示误报。首次离线探针因默认JDK17无法读取Java21类而编译失败；改用已安装JDK21后3案例全部按预期复现，初次失败日志保留。不改生产代码/制品或审计合同、不重跑全量业务测试。

建议下一步先单独审批本地审计修复/定向验证，明确安全拒绝结果与访问审计的共享契约，再另审受影响制品重新构建冻结、分发及生产续恢复。已有五条审计必须保留；后续核验须单独规定新窗口增量及现存基线，不能照搬“审计空/总共五条”或未经授权重发五GET。当前没有实施这些后续工作，不开放入口。

### 15.5 失败止损、最终状态与受限证据

20:55:57左右开始逆序stop本窗口五个新应用，gateway→SC→member→infra→system分别20:56:09.499/20:56:20.122/20:56:30.722/20:56:41.331/20:56:51.940 +08退出。耗时分别12.478/10.494/10.478/10.484/10.486秒，全部退出143、无OOM，Nacos成功关闭，四业务注销、端口及全部注册归零，无原NotifyCenter/sharePublisher空指针。只有5次额外止损stop，之后没有start。

| 服务 | 最终完整新容器ID | 最后StartedAt（UTC） | 最后FinishedAt（UTC） |
| --- | --- | --- | --- |
| system | `19a54fe1d70bd01b5cf1d5a1118ada41c63cd2ab59fb2fa02f5fe58edf11b620` | 2026-11-11T12:45:54.131931912Z | 2026-11-11T12:56:51.94027062Z |
| infra | `81fe08d03d56b3f4cc2eb7922a5082671e5f8d7b558d34f6daaa6d23410829e5` | 2026-11-11T12:46:59.709760893Z | 2026-11-11T12:56:41.331231715Z |
| member | `2ed1562a7c805ddabca5f7d7a18a5e65ab53cd90b9b4d9ed56251d5d9744eef1` | 2026-11-11T12:48:27.314986847Z | 2026-11-11T12:56:30.722760851Z |
| supply-chain | `f4cf135d0cbe02a75e598cbc914066574806efcd6d7df8998ce947228d4148f9` | 2026-11-11T12:51:28.595472552Z | 2026-11-11T12:56:20.122041898Z |
| gateway | `30c206c90a23be314de69920991c6fd2c75d759602b336fce2e6afac21d696b1` | 2026-11-11T12:54:28.043284824Z | 2026-11-11T12:56:09.499028739Z |

20:56:58及21:00:45 +08只读复核为五新exited、restart=no/restartCount=0，五端口/注册0，完整Config/HostConfig/Mounts与创建合同相等。Redis完整身份/生命周期及五env/Nacos/正式Compose冻结值不变；20:57:22 +08共享ELK生命周期、运行pipeline/模板/ILM策略与写前相等。五应用最后一次启动至停回日志ERROR均0；WARN为system13、infra11、member12、SC142、gateway4，来自已有Bean后处理提示、Mapper/元数据、Feign及Logback弃用提示，原文保留，不等同业务全部正常或完整日志验收通过。

受限证据`.amp/in/pro106-r4b-s144/`与远端`/data/supplyhub-prod/apps/r4b-20261111/s144-20261111T124550Z/`。383份远端文件归档逐份SHA全部一致、权限核验通过，tar SHA-256=`f536669f5f327801fb51d3cd3b3a3d2e9e799aebf6673fb03e02348cfc6e55f7`；汇总result.json状态`R4B_S144_PAUSED_AUDIT_RESULT_CODE_STOPPED`，SHA-256=`9883d0707f8fa247a3e534961b6091d68a4a5e976976e6bf866a975d00793b41`。执行器/诊断探针留SHA后清理；原始inspect/日志/配置仅受限留存，不公开，数据/新旧镜像包及全部历史证据保留。

**未完成：** 5审计业务结果码合同、五应用真实prod索引送达/无旧test错分流及最终运行验收；生产仍停止。没有重导、重放022、SQL/checksum/审计修补、共享服务变更、真实业务/外呼、入口/READY开放或Git提交推送。本次授权已按失败分支结束，后续修复、制品变更、补测及再次恢复均须另审。

## 16. 审计修复与补验审批单（A/B已批准完成，C另审）

### 16.1 目标、事实与审批拆分

**目标：** 安全层拒绝响应的业务结果准确进入现有访问审计；保留五条历史失败证据，以新窗口增量补验剩余门禁，最后仍不开放业务入口。

已证实的401根因及冻结类复现见§15.3—§15.4。本次只读源码复核补充确认：认证入口还有`PLATFORM_SSO_EXPIRED`（40101）分支，权限拒绝处理器直接写403；两者同样未设置CommonResult请求属性。40101/403尚未在生产执行或复现，属于同一结果写出责任点的本地回归范围，不能宣称它们已现场失败。`infra_api_access_log.result_code`是现有CommonResult业务码，不是HTTP状态，也不改全系统日志规范的ACCESS outcome口径。

| 审批项 | 批准后允许的动作 | 不包含的动作 / 交付停止点 |
| --- | --- | --- |
| **16-A：本地修复与离线补验准备（本次建议审批）** | 先补设计，再修安全处理器、扩展定向回归；新建独立只读增量核验器并离线验证 | 不连接生产、不启动应用主入口、不构建生产JAR/镜像、不分发、不改生产Compose、不发GET；输出代码差异、测试证据及下一阶段具体输入后停止 |
| **16-B：受影响制品重新构建与冻结（另审）** | 在A通过并提交具体来源/配方后，单独批准本地打包、镜像构建、冻结 | 不自动分发/替换生产；完成后提交真实JAR/Image ID/tar SHA及差异清单 |
| **16-C：分发、受控恢复与生产增量补验（另审）** | 在B交付真实身份后，另交具体容器/Compose变更及次数审批单 | 本节仅定义验收合同，不构成可执行生产变更授权；不开放入口 |

批准A不批准B或C，批准B不批准C。C须写明新旧完整身份、归档删除/create/start/stop次数与止损对象，不能以“按§16执行”绕过制品和生产的二次审批。本文不授予Git提交、推送、发布或共享测试库写入许可。

### 16.2 16-A修复边界与文件归属

先在`docs/superpowers/specs/2026-10-04-logging-standardization-spec.md`补充现有Servlet安全拒绝与访问审计结果契约及适用边界，再改实现；不借本次重写日志体系或宣称八进程已接入。步骤及证据同步维护`docs/集成测试.md`§8.12和本审批单后续实际结果节。

| 文件 / 对象 | 拟变更 | 明确保持不变 |
| --- | --- | --- |
| `aifuli-framework/aifuli-spring-boot-starter-security/src/main/java/com/aifuli/framework/security/core/handler/AuthenticationEntryPointImpl.java` | 先按原优先级选定实际返回的CommonResult，调用已有`WebFrameworkUtils.setCommonResult(request, result)`，再写出同一结果；覆盖普通401与原40101分支 | 原安全判断、错误码/消息/响应结构、HTTP状态及认证上下文不变，不新增通用响应包装层 |
| 同目录`AccessDeniedHandlerImpl.java` | 将实际403结果放入同一请求属性后写出同一结果，闭合同一安全拒绝职责 | 不放宽权限、不改日志级别/堆栈策略、不顺手治理已有日志 |
| `aifuli-framework/aifuli-spring-boot-starter-web/.../ApiAccessLogFilter.java`、`GlobalResponseBodyHandler.java`、`WebFrameworkUtils.java` | 阅读和回归，不计划修改 | 不把“无属性”一律认作401，不解析响应正文补救，不改成功/异常默认逻辑，不重复写审计 |
| `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/infrastructure/security/SupplierCredentialLoggingTest.java` | 优先在现有访问审计公开接口测试中扩展安全拒绝用例，使用真实处理器与过滤器、模拟Servlet和审计出口 | 不启动完整服务，不依赖生产凭据，不检查私有helper或调用顺序；不引入新测试依赖 |
| 新受限工作目录中的独立只读增量核验器 | 复用冻结非审计校验，显式接收已冻结旧审计基线及新窗口期望，提供离线入口 | 原`.amp/in/pro106-x46/db/runner.py`、历史基准/五GET及所有旧结果保持只读，不覆盖旧失败结论 |

共享Servlet安全starter也可能被本仓其它进程引用：A阶段须盘点实际依赖和调用路径，只做直接受影响的编译/契约核验，不启动八进程。WebFlux gateway不是这两个Servlet处理器的修复点；是否需要重打包由B的依赖/制品差异决定，不默认重建五镜像，也不部署电影、淘宝闪购或聚合容器。

### 16.3 16-A本地验证顺序与放行标准

- [ ] 记录当前dirty工作区、冻结JAR及历史证据SHA；先检查适用指导和现有测试/架构约束，保留其它人修改。只使用本机JDK21，不安装/升级JDK或业务依赖。
- [ ] 先写可观察结果回归并在未修实现上运行：普通未登录401必须出现“响应401但审计0”的失败，证明测试能区分本次修复；本地再覆盖403及40101原语义，不借生产请求获得证据。
- [ ] 按16.2最小修复，再运行同一组测试，至少满足下表；保留修前失败、修后成功的命令/退出码/报告。
- [ ] 按现有Maven reactor和profile执行受影响编译、共享安全/访问审计定向回归，以及供应链适用安全/隐私、HTTP契约及`SupplyChainModuleArchitectureTest`；不运行全量业务测试。不跳过适用失败门禁，不修改CI门槛。若新增集成验证确需数据库，只可使用本地隔离库并明确范围，不触碰共享库。
- [ ] 完成16.4核验器离线正反例及执行器成功/失败分支模拟，核对其无写SQL入口；用本地样本验证，不建立生产SSH/数据库连接。
- [ ] 输出修改清单、设计链接、准确测试选择/命令/报告、依赖影响矩阵、未验证项和候选构建范围；更新文档后停止，等待B审批。不将“本地回归通过”表述为生产已修复。

| 本地案例 | 必须观察到的结果 |
| --- | --- |
| 普通未认证请求 | 保持原HTTP200、JSON code401及原消息；审计业务码401且消息与响应一致，恰好一条 |
| 40101认证错误 | 保持原40101及原消息，不退化成通用401；审计同码同消息，恰好一条 |
| 403权限拒绝 | 保持原HTTP200及JSON code403；审计403且消息一致，恰好一条 |
| MVC成功 / MVC业务拒绝 | 原成功0与非零业务码各自准确，不被安全处理器修复覆盖 |
| 未处理异常 | 原错误审计/异常传播语义保持，不伪装为401或成功 |
| 已有凭据/敏感业务保护 | 现有响应正文、请求参数及异常保护回归通过，不因增加请求属性泄漏被禁止内容 |

测试从公开过滤链/响应和审计DTO断言实际code/msg、数量，不只检查请求属性存在。修复若需要改变上表之外的接口、依赖或敏感策略，先停止补充审批，不扩大实现。

### 16.4 新只读核验器：旧五条不动，新窗口严格增量

原冻结`restart`仍要求审计为空，`after-get`仍要求全表恰好五条且四条401；在当前五条真实审计存在后，二者都不能直接当作新窗口通用门禁。保留它们原文/SHA和历史失败报告；不通过删除旧行、改结果码或修改原基准使其变绿。

新核验器是审计基线演进，不是放宽结果：

1. **旧基线：** A阶段以§15受限实际五行已保存的9列（id、application_name、request_url、request_method、result_code、result_msg、trace_id、begin_time、end_time）及来源SHA冻结离线输入，不只保存数量或最大ID。现有诊断不是全列快照，不能声称已有所有列的历史证据。C另批后、任何启动前，先只读确认这9列逐值相等且全表恰好五行，再保存其余列组成完整行基线并冻结；其余列只能证明自该新快照起不变，不能倒推§15时点。读取时绑定参数，不在发现漂移时自动重新采样接受。无批准GET前必须始终只有这五条。
2. **非审计：** 每一阶段都完整运行189表、130个sc表、314 datetime(3)、92迁移历史/checksum/锁、全部其它基础表/DDL、OSS及CLOSED校验，沿用已有合法归一化规则。不因旧runner在审计处早退而漏掉后续检查；不得只验证新五行。
3. **新窗口：** 生产另批后才建立窗口。五GET路径/参数/头/顺序及响应期望仍用冻结文件，每项最多一次，无登录、重定向或自动重试；新审计期望为租户查询0，其余四项401。查询路径与审计存储路径的query差异沿用原合同。
4. **增量闭合：** 校验旧五行始终逐列相等，新旧主键不重合，全表除旧行外恰好新增五行；用应用/路径/GET/业务码的带次数计数逐项匹配，并记录请求时段和traceId作关联证据，不能仅按时间过滤后忽略窗口外新增行。预期最终总数10；四条历史错误码0仍原样存在，不要求历史全表都变正确。
5. **异步等待：** 只允许在120秒总预算内重复只读查询，不允许重发GET。部分执行失败时保存实际已发请求/未知结果及所有实际新增审计，停止后续请求；不能强求补齐五条或将已发请求重新执行。新窗口重试另审。
6. **只读边界：** 数据库连接使用READ ONLY事务、结束rollback；复用只读查询函数，不暴露`t0`—`t4`/初始化或写入入口。受限原始行不公开，报告只给安全摘要及一致性结果。

离线样本必须接受“旧五行含四个0保持 + 新五行0/401/401/401/401”，拒绝旧行缺失/被改、重复或多余行、错误应用/路径/方法、任一新401写0、少行、额外窗口外行和非审计漂移；分别覆盖GET前零增量、部分GET失败及超时。保留旧核验器对现存五行的失败事实，新报告不得覆盖它。

### 16.5 16-B及16-C另审时必须具备的输入与合同

**B本地制品审批前：** A必须完成；明确受影响服务和源码快照/差异，排除无关dirty变更混入。重建时继续固定Nacos Client3.1.0及已审定运行层，不升级OS/JRE/其它依赖，不带入生产env；逐项比较顶层资源、本仓嵌套JAR、第三方依赖及全部迁移资源。差异超出审计修复及必要打包元数据则停止说明。方案A继续复用R3-B已核准的原应用基础镜像身份，不随意叠加漂移版本；记录最终运行文件、UID/GID、JRE和linux/amd64身份。不覆盖R3-A1/R3-B历史JAR、镜像、manifest或tar。

**C生产审批前：** B产出真实JAR SHA/Image ID/RootFS/tar SHA、候选Compose及唯一定向image差异后，补齐明确分发路径/磁盘预算、导入核验、旧容器完整ID与新对象的删除/create次数、归档保留及回退限制。对象基线用§15.5五新停止容器，不再沿用“两新三旧”。本次没有新制品身份，因此C尚不具备执行条件。

C未来拟采用的最小验收合同（仍待另批）：

- 任何启动之前，整体审查执行器与比较逻辑并完成全部对象/完整Config-HostConfig-Mounts/解析hash、镜像层、正式env/Nacos/Compose、数据库旧五行基线和共享ELK只读预检；漂移即停，不覆盖他人对象。语义比较保留完整字段/操作码/路径/重复次数，IPv4映射只作等价地址处理。
- 顺序system→infra→member→SC→gateway；未变制品复用容器、变更制品按具体审批替换。已通过的历史正式启停不一律重做；新制品须明确一次计划关闭/再启及Nacos关闭回归次数，未变gateway仅恢复一次。准确次数在B确定受影响集合后写入C，不在本单提前授权。
- 保持§2运行参数/地址/用户/内存/挂载、restart=no、Nacos3.1.0和所有业务开关；system每启Run0/Previously19，SC每启Run0/Previously73及至少70秒观察/只读DB，完成实际配置装载、精确监听/归属、healthy及注册组合门禁才继续。
- 采用16.4新核验器分阶段检查；五GET获批后各一次。审计通过后，用本窗口实际自然启动事件核验docker/本地文件/真实`app-logs-prod-<app>-*`送达，每服务一条唯一对应事件、无旧/test错分流，不发合成日志。保留180秒启动、45秒关闭、90秒注销及120秒异步审计/日志预算。
- 全部通过才保持五服务运行且restart=no，仍不开放入口/READY；任一失败或结果未知立即停后续步骤，仅逆序stop本窗口实际启动的应用并重核数据/配置/端口/注册，保留实际审计，不自动回退运行旧缺陷镜像、不重试启动/HTTP。不修改Redis、RDS结构、Nacos、共享ELK或其它共享服务。

不重导数据、不重放022、不改迁移SQL/checksum、不修补历史审计、不登录、不真实交易/资金/发号/外呼、不操作OSS对象、不接入前端/Nginx/电影/淘宝闪购/XXL-Job。批准本地修复不代表上述生产副作用获批。

### 16.6 本次建议批准措辞及停止点

> 批准§16-A，仅执行本地审计修复、定向回归及新只读增量核验器的离线验证；保留历史五条审计和全部冻结证据，不连接或操作生产，不启动应用主入口，不构建生产JAR/镜像，不分发，不发五GET，不提交推送。完成后提交结果及§16-B具体构建冻结审批单，生产恢复另审。

**原审批稿状态：当时待批、未执行。** 此后用户明确批准§16-A，仅本地修复与离线验证，制品及生产恢复另审；A实际结果见§17，B具体审批单见§18。§15失败事实与历史证据保持不变。

## 17. §16-A本地修复与离线验证实际结果（2026-11-11）

### 17.1 执行范围与最小实现

用户批准：“批准§16-A，仅本地修复与离线验证，制品及生产恢复另审”。本轮在当前dev工作区保留所有既有修改，先保存工作区差异/输入SHA，再先补日志规范§3.1.1，后扩展现有`SupplierCredentialLoggingTest`，实测修前失败后才改两个安全处理器。

`AuthenticationEntryPointImpl`按既有优先级选择40101或通用401，`AccessDeniedHandlerImpl`选择原403；二者均先通过现有WebFrameworkUtils保存实际CommonResult，再写出同一结果。未更改访问审计过滤器、MVC处理器、HTTP状态/JSON/消息、权限判定、认证属性或日志策略，未增加包装层、依赖或配置。现有敏感路径仍不保存被禁止的参数/响应正文。

| 最终受影响源文件 | SHA-256 |
| --- | --- |
| security/core/handler/AuthenticationEntryPointImpl.java | `f18892caa1beb9921ba9fa6d167e2253ee86fc0ab4ebd2e4239f32af94b43005` |
| security/core/handler/AccessDeniedHandlerImpl.java | `aa7543652a33ede5307e7a3519d97a4e31226aa0f39db58911d3a3a93af23fdc` |

上表路径均相对`aifuli-framework/aifuli-spring-boot-starter-security/src/main/java/com/aifuli/framework/`。最终diff已自查，实际只修改上述两份生产Java及一份测试；设计/审批/联调文档另计，不混入运行制品。

### 17.2 修前、修后及定向回归证据

JDK21，Maven离线模式；只运行`test`、`compile`、`test-compile`及选定Failsafe目标，没有执行`package/install/deploy`、Docker或服务主入口。日志中的既有异常保护测试会有预期ERROR/WARN输出，测试报告的失败/错误/跳过数另行核实，不能按日志级别认定测试失败或生产正常。

| 验证 | 实际结果 |
| --- | --- |
| 修前SupplierCredentialLoggingTest | 22项，4失败/0错误/0跳过；普通401、40101、其它认证上下文回退401、403均在审计断言得到0，其余18项通过；响应码/消息已通过，确认为缺口而非测试编译失败 |
| 最小修复后同一测试 | 22项全部通过；四种安全情形各覆盖普通及敏感路径，审计code/msg及恰好一次写入正确，HTTP200/原响应语义保持 |
| 最终共享Web异常保护回归 | GlobalExceptionHandlerStandardOrderTest 11项通过 |
| 最终供应链隐私/模块边界 | HuashengCallbackPrivacyTest 3项、SupplyChainModuleArchitectureTest 31项通过 |
| 最终供应链安全审计回归 | SupplierCredentialLoggingTest 22项通过，包含MVC成功/422拒绝和未处理500异常传播对照 |
| 最终权限HTTP契约 | SupplyChainAdminMethodSecurityContractTest 33项通过，真实Method Security + MockMvc，无外部HTTP或数据库 |
| 最终受影响消费者编译 | system、infra、member、SC、聚合服务、淘宝闪购渠道及所需依赖compile通过，没有打包或启动 |

最终五个测试类去重共**100项Java测试，失败/错误/跳过均0**。命令形态及最终完整日志如下（均从仓库根执行，JAVA_HOME及PATH指向本机已安装JDK21）：

```bash
mvn -o -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am test \
  -Dtest=SupplierCredentialLoggingTest,HuashengCallbackPrivacyTest,SupplyChainModuleArchitectureTest,GlobalExceptionHandlerStandardOrderTest \
  -Dsurefire.failIfNoSpecifiedTests=false
mvn -o -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
  -Psupply-chain-integration test-compile failsafe:integration-test failsafe:verify \
  -Dit.test=SupplyChainAdminMethodSecurityContractTest -Dfailsafe.failIfNoSpecifiedTests=false
```

以上“未指定测试不报错”仅允许上游无同名测试模块进入reactor，不跳过所选测试；实际XML逐项确认100项均运行。最终命令/退出码/对应XML保存在`.amp/in/pro106-r4b-s16a/`的`final-targeted.*`、`final-contract.*`、`final-consumer-compile.*`及`final-TEST-*.xml`；红绿证据为`red.*`、`red-report.xml`和`green.*`、`green-report.xml`。未运行全量业务测试或真实MySQL/Liquibase集成测试；本次没有SQL/Mapper/事务/迁移变更，不能以本地快照验证冒称实际数据库已通过。

### 17.3 新只读增量核验器及验证边界

核验器交付`.amp/in/pro106-r4b-s16a/audit_gate.py`，SHA-256=`18747eb3346073e79fee2dc8a54632f2b2831b82cfc81cdf4e2000325ca9a042`。其CLI只接受本地JSON快照；无SSH、建连、HTTP、启动或写SQL入口。为保持历史runner不变且不带入其初始化写入口，只从已核SHA的原文件编译九个只读函数，原run/execute_file/初始化函数均不编译；表选集与参照清单/各参照SHA冻结。

- `audit_check`验证旧五行九列及主键、基线列集合一致和保存字段不变；从完整全表行中扣除旧主键后，以带次数的应用/路径/GET/业务码计数严格核验已尝试请求前缀，不只比较数量或时间窗口。
- 未来C的`check_connection`由另批执行器传入DictCursor、非自动提交、会话时区+08的连接；必须提供C写前新采集的完整行基线，数据库返回列不能超出基线而被忽略。函数在READ ONLY事务内执行全部非审计及审计检查，成功/失败均rollback，不自行建连。新采集前先以历史九列验证，不能声称历史已完整采样。
- `wait_check`仅轮询只读数据；错码/多行/旧行变化立即失败，只有缺行可等待，恰好120秒允许完整结果通过，超过120秒即使数据最终齐全也不能报成功。不得把它当作GET重试机制。实际查询的超时/连接预算须由C执行器再限定，函数不会强行中断底层阻塞查询。
- 保留`test_audit_gate.py`作为该操作工具的离线回归，不是临时执行器。8组测试包含真实历史九列 + 合成新五行正例/顺序与日期表示差异、旧行变更/丢失、错误身份/码/重复/额外行、部分GET、完整基线缺列/不一致列、等待成功/错码立即失败/120与121秒边界。
- 另以完整189表冻结参照构造内存Cursor替身，运行真实非审计核验函数；超过400条实际生成查询仅SELECT/SHOW CREATE/START TRANSACTION READ ONLY，成功与基础数据/DDL/迁移checksum/SC漂移反例均正确，均有rollback。没有连接实际MySQL，不能证明方言/权限/真实数据无漂移。

最终Python **8组全通过**，在禁止socket connect的环境再次运行，无网络尝试；本地CLI的旧五行/sent0与旧五行+合成新五行/sent5均退出0，明确输出LOCAL_SNAPSHOT_ONLY。初版缺列/缺旧行以KeyError终止但诊断不明确，改为入口明确断言；首次完整样本误将t3的19条历史覆盖t4的92条而失败，修正样本仅替换基础表。后续边界测试实际发现并修复工具的“查询晚于120秒返回齐全仍成功”和“基线某行漏列可漏查”问题，红色及最终日志全部保留，未掩盖测试失败。

没有生成C生产动作编排器；它仍须在另批前整体复核/离线模拟，不复用本轮本地通过为生产放行证据。原runner、历史五GET和所有旧结果/JAR/镜像均未变。

### 17.4 依赖影响、源输入冻结与交付状态

| 对象 | 实际证据 / 本次决定 |
| --- | --- |
| system/infra/member/SC | POM依赖及四冻结JAR内均含共享安全starter，B需重建四制品 |
| gateway | POM路径和冻结JAR均不含该starter，继续复用R3-B冻结镜像，不重建 |
| aifuli-server | 聚合依赖system/infra，存在影响，编译通过；不打包/部署聚合容器 |
| 淘宝闪购渠道 | 经mybatis传递依赖安全starter，不能只看直接POM判定无影响；编译通过，本次不打包/部署 |
| movie | 本次POM依赖图不含共享安全starter，使用自有Spring Security，不作为本次修复制品 |

R3-A1来源归档4045项逐文件SHA核验通过。与该来源清单相比，当前仅两个安全生产类及上述一份测试不同，无缺失文件、无新增生产路径；其余既有dirty修改已属于原冻结来源，未擅自撤回或加入新来源。原源归档SHA=`5610c9336cd8e6fc1e2f65d0d97423d6c3079d263c5567e4316437956772739f`，原来源清单SHA=`e0bab998d25bc2a9f048b2cba58ee70df8909e2eb35c886f5b39fa28104b10c0`。

本地`source-overlay/`保存这三份最终源文件；`source-overlay.json` SHA=`082b3d923f9fe217f71a46a0fdf5e37199f56df4b0589dea110e2936413fe992`；合成4045项`build-source-manifest.json` SHA=`9c89b4ec929df48eb8500e2321eaf8b2d1691e187f055cfa5abd28b161e88339`。这是源输入冻结，不是生产JAR/镜像构建；B须使用它重建隔离源码树，不从易变化的当前target取包。

本轮汇总`.amp/in/pro106-r4b-s16a/result.json`状态`S16A_LOCAL_FIX_VALIDATED_PRODUCTION_NOT_CONTACTED`，SHA=`a8543c1c83e1529738bbafba0b1f865eb747a844d1d5402f61f63ef09630c724`。目录0700/文件0600，受限快照、XML和代码差异不公开上传。只读核验器及其回归/源overlay属于后续审批输入而保留，不是待清理的临时启动脚本。

**A交付完成，停止于本地验证。** 本轮无生产SSH/DB/HTTP，无应用main，无package/install/deploy、Docker构建/运行/分发，无SQL/022/审计修补、入口开放或Git提交推送。最近生产事实仍§15五新停回；本轮没有重新巡检，不宣称生产已修复。制品冻结及生产补验分别另审。

## 18. §16-B四个受影响镜像本地构建与冻结审批单（已批准完成，实际结果见§19）

以下保留获批时的原核对清单与批准措辞，不以未勾选状态表示尚未执行；本地各项实际完成及证据范围见§19。C分发/恢复未因此获批。

### 18.1 请求范围与固定输入

仅申请在本机独立目录`.amp/in/pro106-r4b-s16b/`构建system、infra、member、supply-chain四个候选JAR和linux/amd64镜像，导出离线tar及清单。gateway直接复用R3-B镜像`sha256:37beacbfd4dbfe557003163af70fd86fba475a71767539c0ab3d962cc52e4a89`。不构建八服务、不更新Nacos/其它依赖/基础OS或JRE。

源输入固定为§17.4原归档 + 已冻结三文件overlay及合成清单；安全两个类SHA见§17.1，测试不进入运行JAR。R3-B manifest SHA仍为`70308f13b5b0610e7e06a9851696bee0f6b3c4a7d341f95164599dfa38229ccc`，原四基础归档/tar SHA及完整层合同沿用R3-B§2.1；以下是原完整应用镜像config身份，不是registry manifest digest。

| 服务 | 继续复用的原基础Image ID（sha256前缀） | 新最终JAR路径 / UID:GID / JRE |
| --- | --- | --- |
| system | `a3163d94146b5d318b30710c0ffc63035e6e8a34825a702038ec401a9c89e704` | `/aifuli-module-system-server/app.jar`，0:0，21.0.12+8 |
| infra | `463cb39dda93c11e45fa527b4347afef755aef26fcaf5f6524235b2bfbdba816` | `/aifuli-module-infra-server/app.jar`，0:0，21.0.12+8 |
| member | `9463e48301016b3b9720c780c4e96cb381b308b335758df5075406a59a00dafc` | `/aifuli-module-member-server/app.jar`，0:0，21.0.12+8 |
| supply-chain | `6c3fd6d1f5c64d2842fd8edde3faff7c037e0424141a00901979607cc8fbe8bb` | `/app/app.jar`，10001:10001，21.0.13+9 |

文件0644，入口/工作目录/原配置和层全部继承，只新增覆盖app.jar层；原下层旧JAR仍存在，不宣称清除了旧层风险。四新候选只能在获批后产生，不提前编造新SHA/Image ID。

### 18.2 获批后的具体步骤及停止门禁

- [ ] 先核§17全部输入SHA/源码清单、四原基础tar/config/层、gateway复用身份及本机desktop-linux上下文；原标签存在只能接受同内容，不覆盖他人标签。预留至少15GiB本机及Docker可用空间，不足停，不prune或删旧包。目录0700、文件0600，构建上下文app.jar按0644。
- [ ] 将原4045项归档安全提取到新`source/`，仅覆盖冻结三文件，逐文件核合成清单，无额外源文件/生产env/密钥，不使用当前target。Maven仅在该隔离树执行，JAVA_HOME/JDK21与A一致、离线模式；无其它系统配置变化。
- [ ] 先复跑A选定定向测试，再只对四服务及所需依赖进行本地package：`mvn -o -pl aifuli-module-system/aifuli-module-system-server,aifuli-module-infra/aifuli-module-infra-server,aifuli-module-member/aifuli-module-member-server,aifuli-module-supply-chain/aifuli-module-supply-chain-server -am package -DskipTests`。此skipTests仅避免已通过的定向测试在打包阶段重复/误跑全量，不代替本步骤前的测试；不更改POM/CI门禁，不执行install/deploy。依赖不齐先停，不在线升级/换依赖凑包。
- [ ] 按解包内容比较候选与R3-A1四JAR：业务顶层classes/资源、全部迁移及第三方依赖字节必须相等；仅共享安全嵌套JAR中的两个处理器class允许行为差异，打包时间/ZIP容器差异单独解释，不一概放行其它class/资源。重新核五个Nacos组件均3.1.0；若其它嵌套JAR发生非容器字节差异先停。用候选实际安全类再次执行本地模拟Servlet/审计定向探针，不运行应用main。
- [ ] 复用R3-B方案A：每服务context仅Dockerfile/app.jar，FROM本机精确基础身份别名；system/infra/member使用`COPY app.jar ./app.jar`，SC使用数值`COPY --chown=10001:10001 app.jar /app/app.jar`。仅在desktop-linux构建，`build --platform linux/amd64 --pull=false --network=none --no-cache`；新别名为`supplyhub-s16b-base/<service>:20261111`，新候选tag为`aifuli/<service>-server:pro106-audit-s16b-20261111`，其中SC使用`supply-chain`。不使用/覆盖R3-B候选tag，不推仓库。
- [ ] 对四候选各运行一次仅`java -version`的本地容器：`--rm --network none --read-only --cap-drop ALL --security-opt no-new-privileges:true --memory 256m --pids-limit 64 --entrypoint /opt/java/openjdk/bin/java <精确本机ID> -version`；允许的仅为JRE检查，不允许运行JAR、应用main或绑定端口。任一失败停，不自行更换基础。
- [ ] 导出四tar至新目录；按原R3-B方法重读归档manifest/config/RootFS/各层及最终文件，区分本机Image ID、归档config SHA和registry manifest身份，不把tag当内容证明。核最终JAR字节/路径/UID/模式及继承的Config/层/平台，保留四新tar SHA/大小/JAR SHA和构建日志。
- [ ] 新生成候选Compose，仅四个image替换为归档确认的完整新Image ID，gateway继续上述冻结ID；与现正式冻结Compose作完整语义比较，只允许四image变化，解析hash需真实环境模型但不得将env打入候选或镜像。未接触生产；只读本机既有受限env内部比较，不复制进公开产物。
- [ ] 提交四候选 + gateway复用组成的五服务manifest、原/新身份与内容差异、测试证据、运行合同与核验脚本SHA；文档更新后停止，另交§16-C具体分发/恢复审批。全部旧包/候选/失败证据保留，不清理他人或历史数据。

§2已冻结的用户、Xms/Xmx、内存、监听、host网络、挂载、restart=no、45秒停止宽限、prod/Nacos/Redis/日志合同全部不变；本地JRE检查不使用生产运行参数或凭据。本审批不授权修改Compose/env/Nacos/RDS/Redis/ELK等生产对象。

### 18.3 明确排除及建议批准措辞

不分发、不上传/导入pro106、不连接生产、不删除/替换/启动任何生产容器、不发五GET、不改SQL/checksum或历史审计、不重导/重放022、不开放入口、不提交推送。允许的本地新目录、编译/打包、四镜像构建/导出及仅java-version临时容器，不扩展为运行应用或外呼授权。

> 批准§16-B，按§18执行四个受影响服务的本地构建与冻结，gateway复用原冻结镜像；不分发、不连接或恢复生产、不发五GET、不提交推送，完成后提交§16-C审批单，生产恢复仍另批。

## 19. §16-B本地构建与冻结实际结果（2026-11-11，完成）

### 19.1 授权、来源和构建

用户批准：“批准§16-B，按§18执行本地构建与冻结，gateway复用；不分发、不连接生产，恢复仍另审”。本轮采用executing-plans流程，在`.amp/in/pro106-r4b-s16b/source/`隔离提取原归档，只覆盖A冻结的两个处理器及一份测试；4045项逐SHA核验通过。没有切换当前dev分支、取用当前target或修改业务源码、依赖、CI及其它人的dirty变更。

主机写前可用123,693,277,184字节（约115.2GiB）；Docker保持desktop-linux，system df及稀疏VM盘容量/实际分配量留证。后者不是VM文件系统df，不冒称测得VM精确可用量。本轮未prune、删除旧包或改变Docker存储/builder。四原基础归档/config/36层解压SHA，以及gateway原候选tar身份核验通过；本机原基础别名再save核对config原字节、全部层内容相同，才绑定新的s16b别名。沿用R3-B§7的config与本机manifest/index双身份，不把表示差异当内容变更。

结束时另只读解析Docker.raw的MBR/ext4 superblock，记录持久化文件系统元数据中的free_blocks×block_size为445,254,017,024字节，大于15GiB；证据`docker-filesystem-space-end.json`。没有写raw盘或运行额外容器，该采样不是实时VM df或构建前文件系统读数，不倒写为写前证据。

| 阶段 | 实际结果 |
| --- | --- |
| 隔离源码定向验证 | 先运行§17.2两条定向命令，Java五类去重100项，失败/错误/跳过均0；保留五份XML |
| 四服务打包 | 再运行§18.2原package命令，离线成功；打包时skipTests仅避免重复/扩大测试，不能代替前序100项；无install/deploy |
| 新旧JAR内容 | 顶层业务classes/资源、迁移、第三方依赖字节全部相同；仅security嵌套JAR内两个批准处理器class不同。system/infra/member/SC另有15/13/14/12份本仓嵌套JAR容器字节变化，但逐个内部条目名及内容相同；非安全JAR有效内容没有变化。五个nacos-*运行依赖仍恰好3.1.0 |
| 候选实际类探针 | 分别从四个候选JAR提取实际依赖，确认安全处理器、ApiAccessLogFilter、WebFrameworkUtils实际加载位置均为对应候选；调用既有回归方法，每服务4种拒绝×2路径 + MVC0/422 + 未处理500，共11场景，四服务合计44场景通过。模拟Servlet及审计出口，网络connect/listen保护开启，无Spring Boot main |
| 镜像构建 | 四次串行build均成功，linux/amd64、pull=false、network=none、no-cache；context仅两行FROM/COPY及app.jar。使用§18原基础，不叠加R3-B候选层；新tag为aifuli/<service>-server:pro106-audit-s16b-20261111 |
| 内容冻结 | 四tar的manifest/index/config及全部描述符SHA/大小、层解压diff_id通过；完整Config与原基础相同，原9层保留且只增加一层目标JAR及必要目录。最终JAR SHA/路径/UID:GID/0644均相符；不依赖tag或宿主cp归属作证明 |
| 本地运行范围 | 仅四次覆盖entrypoint的java -version容器，network=none、read-only、cap-drop ALL、no-new-privileges、256m/64pids、pull=never，全部退出0并自动删除。system/infra/member实测21.0.12+8，SC21.0.13+9；arm64主机仿真amd64的提示保留，不代表业务性能/启动已验收 |
| 候选Compose | 字节差异只有四个image；以既有本地formal-env解析完整模型后亦只有四image，gateway不变。环境值及command按X6既定Compose展示层$$还原规则与§15历史实际容器逐值相同；不输出环境值或复制env入镜像/产物 |

### 19.2 实际制品身份

以下Image ID均为**config字节SHA，即目标Docker24应核验的身份**；本机Docker29的manifest/index引用另存manifest，不是已推送registry地址。四新tar位于`.amp/in/pro106-r4b-s16b/images/`。

| 服务 | 新config/Image ID（sha256后缀） | tar字节数 | tar SHA-256 |
| --- | --- | ---: | --- |
| system | `f8e46028706e6458320df33a931ffbc7fb658a24ac4200d12e9f193f3054db43` | 677992960 | `4c7fd185791f15edcfe485c90bd5f2f0fa14dab9f734078eececa4caa8cb3346` |
| infra | `bb1f31657cc81eac22dd65223225187418969d2f0f76c0f55843a101bea26093` | 658049024 | `d9ab6563155d95e8363dd6d384c002488a149df3416903a9bd48796d57af4e6c` |
| member | `1a2b4f9f3370457928dcf589d94e9f5b5f8f68751da01c0346f5356d876167ed` | 615730176 | `ab54adb0fde705647ba335f27a7cc4a1e4d06e423e4a05548cff43724acbc05f` |
| supply-chain | `e29ae0d3070bce4dd6dd68408bf623130308a605fdeb7be514ecff9210ca68e9` | 614286848 | `3b7811f8b64df57eece698d3538e50b38b73768840e9e3d2d15bc7378eb812ee` |

| 服务 | 新JAR字节数 | 新JAR SHA-256 | 最终路径 / UID:GID |
| --- | ---: | --- | --- |
| system | 183256673 | `5ad7ed00176654529e00f00b146270d1fbe7dae99fb407b8790e5aa05a0b3b72` | `/aifuli-module-system-server/app.jar` / 0:0 |
| infra | 173097038 | `6b6db0bcf42de8205a5cd65341b131501064507fcd3f0f5fe0470d4815159407` | `/aifuli-module-infra-server/app.jar` / 0:0 |
| member | 149321278 | `f87d3cf7b1552bd2a1c338b0591397631ec37604ac8d031ec77e7adaacad1cc8` | `/aifuli-module-member-server/app.jar` / 0:0 |
| supply-chain | 156650072 | `93e366133b7b5259f09f9e3be906c9aff8be3bc4f696d95abe432e91653e10c0` | `/app/app.jar` / 10001:10001 |

四新tar共**2,566,059,008字节，约2.39GiB**。gateway不重建、不重跑本轮JRE容器，复用R3-B config ID `sha256:37beacbfd4dbfe557003163af70fd86fba475a71767539c0ab3d962cc52e4a89`，其原tar `cfc5e0f1b5af986af545047e027319089a3590b4dc04418d29db44bdd0b69b97`及JAR `ccf01479f7a650e0f595644af37a9491b6b7ac8dd15de1b5f40b10f563c7c21d`末次只读复核相同。

### 19.3 清单、失败证据、清理及边界

| 冻结文件 | SHA-256 |
| --- | --- |
| 本轮manifest.json | `b907b93b7d57cc1a0865549f603219963945b2a703f6b324d4fbf1d138b0c3be` |
| 本轮compose.candidate.yaml | `5d902204e696a9d046786b1fd0d98b7c45c33b42614c0ad298dfb59508d8fe4f` |
| 本轮result.json | `049b7adb22ec0c9ebe33b95697c4a1806d921892832af331176907eac4717e25` |
| A只读增量核验器audit_gate.py（未改） | `18747eb3346073e79fee2dc8a54632f2b2831b82cfc81cdf4e2000325ca9a042` |

结果状态`S16B_LOCAL_FOUR_IMAGES_FROZEN_GATEWAY_REUSED_PRODUCTION_NOT_CONTACTED`。SHA256SUMS覆盖四tar/manifest/候选Compose/result；inputs、source-verified、jar-comparison、candidate-audit-probes、images-verified、compose-verification、五XML及Maven/Docker命令日志保留。目录0700/文件0600，不上传完整日志、Env/配置或原始审计。

保留初次系统Python3.9缺file_digest的预检失败记录，改用本机既有Python3.12后通过，不安装依赖。Compose核验初次选错release/env模板，继而又把展示JSON的$$当实际值而失败；只读比对定位后改用既有formal-env及X6已批准序列化还原规则，全部五服务真实环境模型通过。没有改env/候选字节来凑通过，两次失败日志保留，不记录凭据或其hash。

临时隔离源码树/target、候选探针解包目录、构建context、本机基础诊断save及七份一次性执行器/探针已清理并留SHA/清理清单；正式四JAR/四tar、配方/新本机镜像、所有旧包和A交付核验工具保留。本机既有六个容器完整ID/State前后相同，没有操作他人容器。后续重现构建使用原源归档+overlay+合成清单，不依赖已删除临时target。

**B本地范围完成，未分发、未连接生产。** 没有应用main、生产SSH/DB/HTTP、SQL/审计修补、迁移/022、入口/READY、共享服务变更、Git提交或推送。没有真实MySQL集成、全量业务测试或前端联调；新tar的目标Docker24导入兼容性、最终文件及生产审计补验均未执行，不以本机内容验证代替。方案A下层仍保留旧JAR的已知代价不变。

## 20. §16-C分发准备与生产恢复审批单（C1已批准完成，C2另审）

### 20.1 审批边界与固定对象

为遵守“恢复仍另审”，将C明确拆为**C1仅分发/导入/只读准备**与**C2应用替换/恢复/新五GET**。批准C1不批准C2。本节整理时C2只有恢复条件稿；现C1已完成，C2独立执行器整体离线验证与冻结已补齐，最终待批执行单见§22。不得把本节条件稿或C1检查通过自动升级为启动许可。

全部历史生产基线仍取§15.5及其受限原始快照，不代表本轮实时巡检。五服务应均exited、restart=no、端口/注册0；Redis、五env/Nacos/正式Compose与共享ELK保持原合同。C1获批后先重新只读确认，任何不符先停，不覆盖他人对象。

| 服务 | §15.5历史完整容器ID（C2才允许处置） | 历史Image ID（sha256后缀） | C2目标 |
| --- | --- | --- | --- |
| system | `19a54fe1d70bd01b5cf1d5a1118ada41c63cd2ab59fb2fa02f5fe58edf11b620` | `1c4f6c0535247c743af504287b41469bc7502bd06dfb3a2fe585cf46a6c96e93` | 替换为§19.2 system完整身份 |
| infra | `81fe08d03d56b3f4cc2eb7922a5082671e5f8d7b558d34f6daaa6d23410829e5` | `ba0c51410ea23f768399a9edc693b88485aa1007003cca897a4cbb28696a8a65` | 替换为§19.2 infra完整身份 |
| member | `2ed1562a7c805ddabca5f7d7a18a5e65ab53cd90b9b4d9ed56251d5d9744eef1` | `54ef82d7f44cc26f7cfc97c671e74e6360101ce21b0b273198c105cfe19540e1` | 替换为§19.2 member完整身份 |
| supply-chain | `f4cf135d0cbe02a75e598cbc914066574806efcd6d7df8998ce947228d4148f9` | `cdac03f9adf3256d72acdfc9f2c95d452a6dc654ce1fb9fe37f38ee94ae6bc64` | 替换为§19.2 SC完整身份 |
| gateway | `30c206c90a23be314de69920991c6fd2c75d759602b336fce2e6afac21d696b1` | `37beacbfd4dbfe557003163af70fd86fba475a71767539c0ab3d962cc52e4a89` | 身份与容器复用，不删除/create |

冻结输入为§19两表及清单SHA；原正式Compose SHA `afda8177873d5c2194bf5ddead6d986202028bb5e010734d8ab0302901976aa8`，新候选SHA `5d902204e696a9d046786b1fd0d98b7c45c33b42614c0ad298dfb59508d8fe4f`。五env只与既有formal-env内部逐值核对，不重新填充/发布；DataID与原源正文核对。原runner及92历史、原请求清单和所有旧失败报告保留原SHA，不调用旧restart/after-get后修改断言接受五条历史审计。

### 20.2 C1：仅分发、目标导入与只读准备（已批准完成，实际结果见§21）

- [x] **本地执行器先检。** 核§19全部SHA，检查分发/导入脚本仅含本节动作、没有start/up/应用主入口/初始化SQL；命令、允许对象与失败退出先整体复核，留脚本SHA。新建本机`.amp/in/pro106-r4b-s16c1/`独立证据目录，0700/0600；本地检查未通过不连生产。
- [x] **全部对象写前只读预检。** pro106主机/boot/data UUID、Docker24/Compose版本、上表五容器完整ID/State/Config/HostConfig/Mounts/生命周期、端口/注册0及restart=no，Redis完整身份/生命周期、正式Compose、五env/Nacos，均与§15受限基线对应；只读检查pro143共享ELK生命周期及既有运行pipeline/模板/ILM，无合成日志或重启。配置/挂载/env保持完整比较，只允许既有明确表示归一规则，不用忽略字段掩盖漂移。
- [x] **旧五条与非审计基线。** 经现有受限只读连接方式，在READ ONLY事务中完整运行A新核验器的非审计189表/130sc/314 datetime(3)/92历史checksum及锁/基础数据DDL/OSS/CLOSED检查，不能调用带初始化入口的runner。审计全表必须恰好旧五条，先按历史九列/主键逐值核对，再在同一只读快照补采完整行并冻结；其余列只证明从新采样起不变。成功/失败均rollback，不写审计或接受漂移后重采；保存C2输入完整基线SHA但不公开行值。
- [x] **独占目录及预算。** 在pro106仅独占创建`/data/supplyhub-prod/packages/s16b-audit-20261111/`及其images子目录（0700），原路径已存在则先核查，不覆盖；远端/data与Docker存储可用均至少15GiB，不足停，不prune、不删历史。远端证据放该新包目录的`evidence/`，不写现有apps/env、logs/runtime或正式Compose。
- [x] **固定文件分发。** 仅上传本轮四个`images/<service>.tar`、`manifest.json`、`compose.candidate.yaml`、`result.json`、`SHA256SUMS`，均0600；逐SHA/大小核对§19清单。gateway不重传，核现有R4-A包及目标原config/JAR身份。其余源码、env、密钥、迁移SQL、历史审计和A原始快照不上传到包目录。
- [x] **逐个导入。** 导入前读取归档RepoTags，存在标签只接受同内容，不覆盖不同内容；system→infra→member→SC各load一次，核Docker24实际完整config ID恰为§19.2，不用本机manifest/index ID代替。只读save/inspect复核完整Config、RootFS原前缀+一JAR层、linux/amd64、用户/入口/路径；OCI/压缩/attestation不兼容或任一字段不符即停，不改归档格式重试凑通过。
- [x] **目标最终JAR。** 每新镜像仅create一个独占命名`supplyhub-s16c1-verify-<service>-<UTC窗口>`检查容器，network=none、无生产env/挂载/端口、从不start；docker cp最终JAR并核§19.2 SHA/大小/五个nacos3.1.0，归属/模式由导出层与目标元数据对应确认，不以宿主cp归属代替。4create/4rm上限，仅删除本轮成功创建且保持未启动的检查对象，不操作五应用；读取文件不授权运行JAR或java-version。
- [x] **结束门禁与停止点。** 重核五实际应用仍原ID/exited、端口注册0、restart=no，Redis/共享ELK/正式Compose/env/Nacos未变；同一完整旧五行+全部非审计只读门禁通过。保留所有旧包/新镜像/新包及失败证据，归档权限和SHA核对后报告，不删除导入镜像。无论成功失败均不自动进入C2；没有应用stop/start、正式Compose替换或新五GET。

C1最多四次镜像load、四个**非应用、从不start**的检查容器create/rm及新包文件写入；数据库始终只读。无法导入或核验不符时停止余下load/检查，保留实际已完成对象；不得把C1失败扩展为恢复旧应用、修改生产配置或共享服务。

建议批准措辞：

> 批准§16-C1，按§20.2仅执行分发、四镜像导入、未启动检查容器及全部只读准备；gateway复用。不得替换/启动五应用、修改正式Compose/env/Nacos、发送五GET或开放入口；不重导数据、不重放022、不修补审计、不提交推送。完成后提交C2执行器离线复核及最终恢复审批单，生产恢复仍单独审批。

### 20.3 C2：四应用替换、受控恢复与增量验收（原条件合同，最终待批单见§22）

**本节原停止点：** 当时C2生产动作编排器尚未生成/离线模拟/冻结SHA。现C1实际结果见§21，执行器本地准备与冻结结果见§22；C2仍须另批，不能凭本节或C1授权启动。下列对象/次数/验收合同不变，避免重复申请已完成历史启停或改变范围；以下未勾选项中的生产动作均未执行。

| 服务顺序 | 原容器删除 / 单服务create | 本窗口启动 | 本窗口计划关闭 | 失败时额外stop上限 |
| --- | ---: | ---: | ---: | ---: |
| system | 各1 | 2 | 1 | 1 |
| infra | 各1 | 2 | 1 | 1 |
| member | 各1 | 2 | 1 | 1 |
| supply-chain | 各1 | 2 | 1 | 1 |
| gateway | 0 / 0，复用§20.1原容器 | 1 | 0，不重复历史关闭 | 1 |
| 合计 | 4删除 / 4create | 9 | 4 | 最多5，仅实际已启动且仍运行者 |

失败不是许可重试：每动作前记录attempt/完整对象ID，结果未知先查实际状态，不再发同一create/start/GET；停止后续动作，只逆序停止本窗口实际启动且仍运行的应用。四新容器的ID由C2现场create后记录，不提前编造。不得`up/down/restart`全栈、强制rm运行容器、kill -9、回退运行旧缺陷版本或自动改restart。

- [ ] **执行器整体离线门禁先补齐。** 以§11/§13/§14/§15原始样本及A回归覆盖映射监听/他IP/通配地址/错端口、完整Env重复键/列表重排、Mounts全字段/唯一目标、OomKillDisable既定默认语义、docker diff全条目含操作码及重复次数、真实env解析config hash与无env错误口径、Nacos关闭INFO类名不误报、所有未知结果/失败逆序stop分支。覆盖旧五行+新请求前缀0—5的增量、错码/旧行变化立即失败和120秒边界；验证没有SQL初始化、自动HTTP或启动重试。留完整报告、命令允许清单和执行器SHA，后另审。
- [ ] **全体写前复核。** 重做C1全体只读预检，连同C1完整旧五行基线和实际四新Image ID/目标文件验证；不得只核第一个服务。五env/Nacos/共享ELK不变；正式Compose仍旧SHA。新候选仅四image变化，按现有apps目录及真实env解析，`config --quiet`和完整模型对比后留目标解析hash，不用本机hash或无env模型比较create标签。
- [ ] **正式Compose与替换。** C2另批后才在`/data/supplyhub-prod/apps/r4b-s16c2-<UTC窗口>/`备份旧Compose/五原容器inspect/docker日志/完整可写层diff，归档逐SHA确认；任何未纳入挂载的重要可写层数据先停。原子替换正式Compose为§19候选（0600/原属主），env不动。逐服务按上表完整原ID只rm一次、仅单服务`create --no-build --pull never --no-recreate <service>`一次；无depends_on，不使用不支持的--no-deps。create后核完整实际Config/HostConfig/Mounts及解析hash，只允许新image/本次生成身份的必要差异。gateway不删不create、不重复运行其历史关闭验收。
- [ ] **四新制品逐个两启一次关闭。** 每个新服务第一次start最多180秒，prod/DataID实际装载/监听、Started/healthy、指定IPv4或确切mapped等价地址及Java PID/socket归属、四业务唯一healthy/enabled注册组合通过后，按45秒stop/90秒注销预算验证一次受控关闭；Nacos关闭无原异常、无OOM及端口/注册0，再第二次start并同样核验。system每启Run0/Previously19；SC每启Run0/Previously73、独立至少70秒观察、线程/后台事实与CLOSED核对；各阶段均查全非审计+旧五行、增量0，不偷跑GET。完成四新服务后仅start复用gateway一次，确认loopback60080、无注册/无RDS及Redis凭据、配置客户端正常，不重做四旧制品历史启停来充数。
- [ ] **接受的既有维护写入。** 仅延续§4既有启动/关闭生命周期、Liquibase已有历史检查及锁获取释放（Run必须0）、已批准nonce清理/频控CLOSED维护与回填等副作用，以及日志/新审计写入；不等于所有后台线程关闭或数据库完全无写。没有手工SQL/新迁移/交易/资金/发号/真实外呼许可；如出现合同外数据或队列异常增长立即止损，不能以维护为由放行。
- [ ] **五GET及严格增量。** 全体启动门禁和GET前完整只读检查通过后，经pro106 loopback60080按冻结请求文件SHA `675fec77459e843d7665d24a40802fddaf68d3bf72a0ac22445bd1d6a614de38`顺序各一次：租户名查询0/data1、system用户页401、infra配置页401、member用户页401、SC项目401；原query/tenant-id头不变，无登录/重试/重定向。记录每项实际尝试、响应及关联traceId；逐项前缀严格核验，全体成功须旧五行全列不变+新五行0/401/401/401/401，最终总10。只允许120秒内异步只读等待，不重发请求；部分失败/未知即停，保存实际新增行，不补齐五条或修补四条历史0。
- [ ] **真实prod日志与最终验收。** 审计通过后才按§6查询每应用本窗口自然启动事件，在docker/本地文件/真实`app-logs-prod-<app_name>-*`一一对应且无旧/test错分流，按UTC日期考虑跨日；120秒预算，无合成日志/共享pipeline修改。最终五目标配置/进程/healthy/精确监听/注册/restart=no、Redis及共享ELK/正式env/Nacos/Compose和完整只读数据库+10审计同时通过才保留五应用运行。成功仍不开业务入口/READY；失败仅逆序停本窗口应用并重核实际数据/配置/端口注册，保留所有新旧证据，不自动回退或扩大窗口。

§20最初整理时未执行C1/C2远端动作；随后用户仅批准C1，实际结果见§21，C2仍未批准、未执行。不重导数据、不重放022、不改checksum/迁移SQL/历史审计、不开放业务入口，不操作前端/Nginx/电影/淘宝闪购/XXL-Job或云侧配置。既有云侧证据豁免不重复索取，也不冒称灾备/隔离已验证。

## 21. §16-C1分发、导入与只读准备实际结果（2026-11-11，完成）

用户批准：“批准§16-C1，按§20.2执行分发导入与只读准备，不启动应用、不发五GET，恢复仍另审”。本次已在C1停止点结束，**不是生产恢复或真实审计修复验收完成**。

### 21.1 本地整体检查及写前只读预检

- 新建本机受限目录`.amp/in/pro106-r4b-s16c1/`，目录0700、文件0600。八固定输入SHA/大小、五formal-env读取合同、A核验器SHA通过；四归档均只有一个镜像、RepoTags为空，不覆盖目标标签。
- 执行器整体复核后离线通过：五个实际完整容器Config/HostConfig/Mounts/State正例及重排、45个身份/环境重复键与值/内存/restart/挂载/额外字段漂移反例；ELK运行pipeline、模板重排与漂移反例；同一编排15个成功/各阶段失败场景，验证预检前不分发、八次传输、四次串行导入、失败立即停止且无自动重试。另用隔离合成归档验证root/10001的save/层/JAR元数据及只create/cp/rm路径，不冒充实际目标导入。
- 执行前冻结`control.py` SHA=`dc2882e1b52cdac5dfe62074b821e4ef5c81a8ec76ddc7cdf7789b94d61c4ace`，`remote.py` SHA=`df7915e81a7b3bb522538d51892cfda40bb037d612953c2255693551dd97a6e4`；实际执行未改两文件。远端代码经SSH内存执行，不上传执行器、源码、env、密钥、SQL或审计原行到包目录。
- 22:42:21 +08主机/boot/data UUID、Docker24.0.9/Compose2.26.1及data-root核对通过；五应用完整ID/State/Config/HostConfig/Mounts/生命周期仍§15停止基线，端口及注册0、restart=no。正式Compose SHA仍`afda8177873d5c2194bf5ddead6d986202028bb5e010734d8ab0302901976aa8`，五env/Nacos、Redis身份及生命周期、共享ELK生命周期/运行pipeline/模板/ILM策略核验通过。
- 本机既有PyMySQL经SSH隧道，使用A核验器AST提取的只读函数；READ ONLY事务完整核验189表/130sc/314 datetime(3)/92历史checksum和锁、基础DDL/数据/OSS/CLOSED。未调用旧runner的CLI、restart/after-get或初始化入口。审计全表恰好旧五条，先按历史九列和主键核对，再同一只读事务补采完整25列，finally rollback。
- 完整旧行基线`audit-full-baseline.json` SHA=`58f56c53ad8efe8b6f50002f4bd5d829dfbcd73793f9916c02005178ed358f6f`，仅本机受限保存。额外16列仅证明本次首次采样至后验不变，不伪称§15已记录全列，也不接受漂移后重采。

### 21.2 固定分发、四次导入及从不启动的检查

写前`/data`及Docker存储各可用151,438,393,344字节，大于15GiB预算；独占新建`/data/supplyhub-prod/packages/s16b-audit-20261111/`及images/evidence子目录0700。只分发四tar与manifest/候选Compose/B结果/SHA256SUMS共八文件，0600，前后逐SHA/大小均匹配§19。候选Compose只存包目录，未覆盖正式文件。gateway原R4-A包SHA/大小、原容器Image及最终JAR只读核验通过，未重传/导入/create或启动。

| 顺序 | 实际导入config/Image ID（sha256后缀，与§19.2完整一致） | 目标检查结果 |
| --- | --- | --- |
| system | `f8e46028706e6458320df33a931ffbc7fb658a24ac4200d12e9f193f3054db43` | load一次，Config/RootFS/linux-amd64/JAR通过，root:root/0644 |
| infra | `bb1f31657cc81eac22dd65223225187418969d2f0f76c0f55843a101bea26093` | load一次，Config/RootFS/linux-amd64/JAR通过，root:root/0644 |
| member | `1a2b4f9f3370457928dcf589d94e9f5b5f8f68751da01c0346f5356d876167ed` | load一次，Config/RootFS/linux-amd64/JAR通过，root:root/0644 |
| supply-chain | `e29ae0d3070bce4dd6dd68408bf623130308a605fdeb7be514ecff9210ca68e9` | load一次，Config/RootFS/linux-amd64/JAR通过，10001:10001/0644 |

每次load后均只读save/inspect，以目标save原始config字节SHA核身份、完整Config、RootFS每层diff_id及最终JAR层元数据；不以Docker24 inspect补出的空默认字段或本机manifest/index ID代替原始合同，不改归档重试。四个最终JAR SHA/大小精确等于§19.2，每个恰好五个Nacos3.1.0组件。

检查容器名为`supplyhub-s16c1-verify-<service>-20261111T144718Z`，每镜像一个，network=none、无生产env/挂载/端口，入口覆盖为不可执行的检查标识；仅create、inspect、cp、inspect、rm，从未start、run、exec或java-version。四完整检查ID依次为`e9133cbe64cfb29dd6d93ef753cf1da466dc2d928c16b4133e57bf353b3ead63`、`50d01ea39d3396905d528085e8322884a7e2a4bd34c8d7eb202afe3003995f84`、`50749d5c26fea9ac608ff5e09dcd36a4bb9986c1e7b5b4a5e4f8663dcd581cc3`、`5b93ddbab496daa4598873791eacbc8cece063947008a4951b5c71eb5d49f610`；均核created/StartedAt零值且保持未启动后删除。实际4load/4create/4rm，无重试。

### 21.3 结束门禁、证据与下一停止边界

22:48:05 +08结束快照及22:48:39 +08汇总完成：

- 五实际应用仍§20.1完整原ID，全部exited，最后StartedAt/FinishedAt精确等于§15.5；完整Config/HostConfig/Mounts相等、可写层完整diff条目/操作码/重复次数与本轮写前相同；端口注册0、restart=no，没有替换、启动或停止五应用。
- Redis身份/配置/生命周期、正式Compose/env/Nacos保持不变；共享ELK三容器生命周期、运行pipeline hash/ephemeral_id/reload事实、模板与ILM策略仍与§15及本轮写前相等。正常动态pipeline计数、ILM使用索引列表、运行Redis健康检查记录不冒充配置漂移，也不声称这些动态值完全不变。
- 后验再次READ ONLY/rollback运行全部非审计门禁并核旧五条完整25列不变、新增0。没有发送五GET或其它业务请求，没有数据库数据写入、重导、重放022或审计修补。
- 最后`/data`和Docker存储可用均145,512,132,608字节，仍大于15GiB。所有新旧包、镜像和历史证据保留；新目录下28份输入及目标证据逐SHA/权限核验。目标save原件留在evidence中，摘要JSON与其SHA清单归档至本机`remote-evidence.tar`，归档SHA=`81131a100619e6e1ccb3236f36e92b514eb9509ce59ddf8d6eb48e8bcb11227a`，不重复归档数GiB镜像内容。原始配置/行值不公开。
- 本机`result.json`状态`C1_PASS_C2_NOT_AUTHORIZED`，SHA=`13ed301011e8343cf9e54f66c8e94a72ca290fcdc7a3cebaf1afbae2c08d55e1`。一次性执行器保留冻结及实际SHA后清理，A只读工具和全部既有证据保留。不提交推送，不修改他人dirty代码。

**C1结束时的剩余工作：** 当时C2仍是§20.3条件稿，须补独立执行器整体复核、真实样本正反例/失败分支离线模拟、命令清单与SHA；现本地准备见§22，仍须另批。四新镜像可在目标引用不等于新应用已生效；旧五条历史0不修补，新五GET及严格增量0/401/401/401/401、真实prod日志送达和最终运行验收仍未执行。没有五应用start/stop、正式Compose切换、业务入口/READY、前端/Nginx/共享服务变更许可；C1通过不会自动进入C2。

## 22. §16-C2最终恢复审批单（已批准执行，暂停结果见§23）

用户本次仅要求“整理C2最终审批单，补齐执行器离线验证，先不执行生产恢复”。本节准备期间不SSH、不连接生产DB/Nacos/ELK、不分发或触发任何应用/HTTP动作；§21只作为历史冻结基线，不冒充本轮实时检查。

### 22.1 执行器设计与本地验证边界

沿用§20.3动作合同，在本机受限目录`.amp/in/pro106-r4b-s16c2/`保留待审批执行器：纯判定及顺序编排`gate.py`、远端明确动作处理`remote.py`、本机受限连接及只读数据库边界`live.py`，另附`test_offline.py`、`test_actions.py`、`check_local_compose.py`、`freeze_local.py`及冻结清单。默认入口仅查本地SHA，不建连；实际生产参数须未来明确批准后才能调用。测试开启connect/connect_ex/bind/DNS及Popen禁止保护，必要I/O均由受限本地文件/内存替身承接；另单独调用本地Compose CLI解析时固定不存在的Docker socket，不访问daemon、不运行容器。执行器作为审批交付物保留，不在审批前删除后重新生成另一版本。

本地先用现有受限真实样本验证完整Env/Config/HostConfig/Mounts/diff、已解析hash、精确监听及Java进程socket归属、Nacos正常关闭与真实失败、旧五条完整25列及新增前缀0—5和120秒边界；再通过内存动作替身驱动同一编排的成功、各阶段失败和未知结果分支。远端传输与真实MySQL行为本轮均不执行，离线通过不承诺生产实时状态或运行结果。

### 22.2 不变的目标范围

- 仅替换system/infra/member/SC四个§20.1停止容器，目标为§19.2且已通过C1的四个config ID；gateway原ID/Image复用。四镜像不重建、不重传、不重load，不再运行生产JRE探针。
- 先整体写前只读预检，再独占备份并核SHA、切换正式Compose；四服务串行各rm/create一次、start两次及中间stop一次，gateway只start一次。成功合计4rm/4create/9start/4计划stop/5GET，失败最多5次额外stop，只针对本窗口实际尝试启动后经只读确认仍运行的应用。未知结果先检查实际状态，不重复create/start/GET。
- 不改变运行参数/凭据/数据/共享服务；预算仍180秒启动、45秒停止宽限、90秒注销、每次SC独立70秒观察、审计与日志各120秒。每阶段数据库使用A核验器及C1完整旧五行基线，只读并finally rollback，不调用旧runner的CLI或初始化入口。
- 五GET只在全体门禁通过后依冻结顺序各一次，旧五行不动，新五行业务码须0/401/401/401/401，总10；任何失败停止后续动作，保留实际部分数据，不重导、不重放022、不修补审计、不开放入口/READY、不提交推送。

### 22.3 固定运行合同与基础镜像

镜像继续使用§18/§19已批准的完整应用基础，不拉新基础、不构建或导入任何镜像；四新config/Image ID、JAR路径/SHA/UID和归档仍严格引用§19.2，gateway复用§20.1完整原ID及原镜像。每个目标在C1已通过Docker24原始Config/RootFS/最终JAR层及UID0644验证，C2写前重核本地C1证明、目标原始Config字节SHA和全部配置、RootFS身份；四个新应用create后再核最终JAR文件SHA/大小/五个Nacos3.1.0。原Config从实际Docker24 save流读取，不拿inspect补出的默认字段或本机manifest/index替代。

| 顺序 | 用户 / JRE（沿用已冻结基础） | 容器内存 / JVM堆 | 精确监听 | 本窗口动作 |
| --- | --- | --- | --- | --- |
| system | root / Temurin21.0.12+8 | 2GiB / Xms=Xmx1g | 172.19.64.106:60081 | 原停止ID rm1/create1/start2/计划stop1 |
| infra | root / Temurin21.0.12+8 | 2GiB / Xms=Xmx768m | 172.19.64.106:60082 | rm1/create1/start2/计划stop1 |
| member | root / Temurin21.0.12+8 | 1.5GiB / Xms=Xmx512m | 172.19.64.106:60087 | rm1/create1/start2/计划stop1 |
| supply-chain | 10001:10001 / Temurin21.0.13+9 | 10GiB / Xms=Xmx6g | 172.19.64.106:58190 | rm1/create1/start2/计划stop1；每启70秒观察 |
| gateway | root / Temurin21.0.12+8 | 1.5GiB / Xms=Xmx512m | 127.0.0.1:60080 | 保留原ID，只start1，不删/create/计划stop |

全部linux/amd64、host网络、init=true、restart=no、stop_grace_period45秒、no-new-privileges、原json-file轮转及原healthcheck/command/WorkingDir/User/日志和runtime挂载完整保留；环境必须等于C1受限完整Config，五formal-env和DataID不改。gateway不得带RDS/Redis凭据且不得注册；四业务只接受指定IP/端口唯一healthy/enabled实例。表中预算不是容量/压测承诺，C2也不再跑生产JRE探针。

### 22.4 获批后的阶段顺序、允许命令及停止点

下表是**未来获批后**的命令/动作允许清单，不是本轮实机记录。远端代码只经SSH内存运行，不安装工具、不上传env/密钥/源码/SQL。命令参数由冻结执行器和完整实际ID产生；`<service>`只能为上表对象，`<old-id>`严格取C1基线，`<new-id>`必须来自本窗口实际create记录，不用名称代替已知ID执行start/stop/rm。

| 阶段 | 允许的具体动作 | 前置门禁和上限 |
| --- | --- | --- |
| 0 本地核SHA | `/usr/bin/python3 .amp/in/pro106-r4b-s16c2/live.py`；核freeze/SHA256SUMS、B和C1输入及A工具 | 默认完全本地；不传生产参数不建连。任何SHA漂移停，不能在生产窗口临时改脚本接受漂移 |
| 1 全体写前只读 | SSH pro106经pro143；hostname/findmnt、Docker version/info/inspect/image inspect/image save流/diff/ps/logs/top、ss及/proc只读，五真实env/正式Compose/远端manifest与候选SHA；Nacos既有认证会话、GET五正文和实例；pro143共享ELK三容器inspect及既有只读HTTP查询 | 主机/boot/data UUID、Docker24.0.9/Compose2.26.1、data-root、五原ID/exited完整合同/生命周期/端口注册0、Redis和ELK/正式配置与C1相等；/data和Docker存储各≥15GiB。五目标全体通过，不只查第一个 |
| 2 DB写前 | 经pro106 SSH loopback转发，以既有usersc/既有RDS库运行A工具的只读函数；每次READ ONLY并finally rollback | 189表/130sc/314 datetime(3)/92历史checksum锁、基础DDL/数据/OSS/CLOSED；旧五行完整25列不变、新增0。不调用旧runner的任何CLI或初始化SQL |
| 3 备份与正式Compose切换 | 独占创建`apps/r4b-s16c2-<UTC>/`0700，备份原Compose/五inspect/docker日志/diff，tar逐成员核SHA；真实apps/env路径解析候选，`docker compose -p supplyhub-prod-apps -f <candidate> --project-directory /data/supplyhub-prod/apps config --quiet/--format json`，完整模型只四image变化后0600原属主原子换正式Compose | 备份完成并核SHA后才允许删除。C1已知目录/docker-init/Tomcat临时work以外的重要未挂载可写数据先停，不丢弃。随后从正式文件及真实env运行`config --hash '*'`取得目标2.26.1 hash；禁止用本机/无env模型hash比较create标签 |
| 4 四服务逐一替换 | `docker rm <old-id>`；`docker compose -p supplyhub-prod-apps -f /data/supplyhub-prod/apps/compose.yaml create --no-build --pull never --no-recreate <service>`；inspect及`docker cp <new-id>:<jar-path> <窗口>/...`只读核最终文件 | 各rm/create仅1，完整Config/HostConfig/Mounts/目标hash通过且保持created才准start；不使用不支持的--no-deps，不拉取/构建镜像 |
| 5 四服务逐一启停 | `docker start <new-id>`、`docker stop --time 45 <new-id>`，第二次`docker start <new-id>`；每启动180秒，计划关闭后注销90秒 | 按system→infra→member→SC串行，两启一次关闭；当前StartedAt窗口核prod/DataID装载及监听、Started/healthy、Java PID/socket inode/精确IP端口和注册。system每启Run0/Previously19；SC每启Run0/Previously73并独立≥70秒日志/线程观察及DB。每阶段全DB+旧五行+新增0 |
| 6 gateway及GET前 | 原gateway完整ID仅`docker start`一次，五服务全体运行门禁和完整DB复核 | gateway仅loopback60080、无注册/无DB Redis凭据；不重做它的历史关闭。此阶段前禁发五GET |
| 7 五GET | 按冻结请求SHA及原顺序，经pro106 `curl --request GET --connect-timeout 5 --max-time 15`访问loopback60080，保留原query/tenant-id头 | 各一次，无登录/重试/重定向。尝试前持久化attempt，响应HTTP200且业务码0/data1、401、401、401、401，响应trace-id单值。逐项只读前缀核验，120秒只等异步落库，不重发 |
| 8 真实日志和结束 | 五自然Started事件在当前docker窗口与本地文件对应，再经pro143只读ES搜索实际`app-logs-*`，相同app_name/message/启动时间范围；检查pipeline/模板/ILM未改；最终全体运行配置/监听注册/DB及10审计 | prod目标索引必须收到，每个对应事件不得有旧/test索引副本；总等待120秒，不合成日志、不改pipeline。受限归档逐SHA并回传，不将大JAR重复放进摘要tar。成功保持五应用运行/restart=no，但入口/READY仍关闭 |
| 失败止损 | 只读查实际完整ID/状态，再按gateway→SC→member→infra→system逆序`docker stop --time 45 <本窗口已尝试启动且仍运行id>`，每服务最多1额外stop；全体实际状态/端口注册和DB诊断 | 不重复create/start/GET，不继续后续阶段，不启动旧缺陷镜像回退。SSH/动作回执未知不等于未生效；不能查明则不盲发变更，保留错误并报告未证实的实际停止状态，不能宣称全停/通过 |

运行参数检查不是放宽：Env完整键值无重复、允许列表重排；Mounts完整字段按唯一Destination比较；仅OomKillDisable既定null/false默认语义归一；diff按完整操作码+路径+重复次数比较。映射IPv6只接受等价指定IPv4，拒通配/他IP/错端口并查容器Java归属。普通INFO中类名含NacosGracefulShutdownDelegate不是故障，原NotifyCenter.INSTANCE/sharePublisher空指针及本窗口真实ERROR仍失败。上述规则与§13/§14已核实修正一致。

### 22.5 实际离线验证、问题修正及未验证项

**本轮实际运行：** `/usr/bin/python3`分别执行`test_offline.py`、`test_actions.py`和未修改的A `test_audit_gate.py`，18/3/8组通过，合计29组，失败/错误0。日志分别为`contract-final.log`、`actions-final.log`、`audit-final.log`。测试内存数据、临时env副本/合成JAR及动作状态均只在本地受限临时目录，测试后自动删除；真实C1审计/旧归档不改。

| 验证层次 | 实际覆盖 | 明确不代表 |
| --- | --- | --- |
| 纯门禁与历史样本 | 五服务真实mapped socket/Java PID/inode、他IP/通配/错端口/错误owner；五容器完整配置、Env重排/重复/缺键、Mounts逐字段/重复目标、Oom默认语义、diff重排/丢失/重复/改操作码；当前窗口Nacos配置装载/监听、正常关闭类名及真实故障；目标解析hash与无env错误口径；原始save Config哈希读取 | 不代表本轮已经实测新的生产进程或目标运行时 |
| 编排层 | 同一`gate.run`完整56个阶段，成功1条及每阶段失败/结果已生效但回执未知各1条，共113条路径；校验停止后不再replace/start/GET，只有实际running对象按范围逆序stop | 不把抽象动作替身当底层命令已验证 |
| 实际适配动作 | 同一Live.call/Remote方法、真实文件备份及tar核SHA/原子替换路径、原请求/候选模型及C1身份、合成JAR、真实日志/socket样本、A审计判定，OS/SSH/DB/Nacos/proc/ELK边界替身；完整成功及26个底层变更动作前失败/生效后未知各一次，52条失败路径；另核rm后对象缺失诊断及真实日志错分流立即终止 | 合成JAR及模拟Compose输出不能替代B/C1真实制品和Docker24运行验收；SSH本身不在离线端到端范围 |
| 审计/事务/时间边界 | C1完整旧五行25列×请求前缀0—5，每列变更拒绝；错码/额外行/旧行丢失立即失败；A非审计400余只读SQL模拟及rollback；真实DB适配入口以模拟连接验证成功/失败均rollback并保留实际审计；审计恰好120秒/超120秒、启动恰好180秒/超180秒，无HTTP或启动重试 | 不代表本轮连接了真实MySQL或写入了新五审计 |
| 本地真实Compose CLI | `check_local_compose.py`用真实formal-env解析旧/候选，完整模型只四image变化、值依X6既定$$表示还原与C1相同；缺真实env时拒绝；固定不存在的Docker socket、没有daemon/容器动作 | 本机Compose5.7.0不是目标2.26.1，不复用本机hash，不宣称已在目标完成解析 |

保留红灯/修正证据：早期模块未实现报错、stderr日志失败未被读入、共享模板仅输出列表重排被误报、Docker纳秒时间戳在Python3.9解析失败、rm后对象不存在导致诊断提前终止、DB拒绝时实际审计未先保存、归档未回传。均在本机复现后修执行器并重跑通过，未修改生产配置/原始证据或A核验器；未用删断言、跳过检查或接受错码凑绿。

**本轮完全未做：** SSH/生产DB/Nacos/ELK访问、制品分发/导入、应用main/start/stop/create/rm、正式Compose切换、五GET、生产JRE探针、SQL/历史审计修补、重导/重放022、入口/READY、前端/Nginx/XXL/共享服务/云侧变更、Git提交推送、全量业务单测或前端联调。仅补本地执行器与审批文档，不重新申请或重跑C1动作。生产最近事实仍§21历史结束快照，不能称“当前五应用已实时复核”。

### 22.6 冻结执行器、证据与复跑入口

目录`.amp/in/pro106-r4b-s16c2/`0700，文件0600，已在仓库本地exclude中；不上传原始Env、审计行或受限日志到共享artifact。`SHA256SUMS`覆盖7个脚本、本轮结果/本地Compose结果/最终验证日志及freeze；`freeze.json`另固定C1 post-host/post-elk、§15原始样本及B/C1/A/原五GET输入SHA。工具默认只核本地冻结输入，无自动连接；脚本保留待后续批准，不像C1的一次性脚本清理后另造新版本。

| 文件 | SHA-256 |
| --- | --- |
| gate.py | `6f5a425d24f012f11da9731da54c7c9e98df856490f0a75d134fac8fcc31bc71` |
| remote.py | `12a9161b3cc79f549389671e3b76605cf37bac7f2b24127b3cec8a6b1543803a` |
| live.py | `ab082110d8655c2564fb9d243dfea7813049704d1e75b955343e7a5a66cbc319` |
| test_offline.py | `81f3374f8b9431b0b8140d42c11805fd7a24f24a3dfa4e8f1f4a581675aa426b` |
| test_actions.py | `1b1bbb8895439d408eb284c32b9c129455fa5a2e3ba6ee9e1e7f6cf7eb14b041` |
| freeze.json | `b67877bda67d87ebcb70fafa9281e0240aac81c61c88b28d9dd51cb123e2b7f7` |
| result.json | `a7c47517889d1fbdcb746a1fe9626cfee50ba1cc2861910370b4c33d2ff0286e` |

本机复跑只使用：`/usr/bin/python3 .amp/in/pro106-r4b-s16c2/test_offline.py`、`test_actions.py`及A原`test_audit_gate.py`；不带生产执行参数。`freeze_local.py`为首次冻结程序，已独占生成清单，不反复覆盖以伪造原证据。默认`live.py`离线检查本轮结束前再次通过后才交付，真实生产入口必须未来由操作者确认用户明确批准及本节SHA，填新的UTC独占窗口，再显式指定`--execute-approved-window <UTC> --approval USER_APPROVED_SECTION_22`；这些参数本身不构成用户授权。本轮未运行带该参数的入口。

### 22.7 风险接受、成功/失败终点与建议批准措辞

- **不是绝对只读恢复。** 承接§4/§20.3已有Liquibase历史校验/锁获取释放、nonce清理、频控CLOSED维护/回填、应用日志及新五GET访问审计等既有副作用。允许既有生命周期不等于授权新迁移或任意后台业务；Timer/Outbox/catalog sweep/XXL/OpenAPI/外呼原关闭边界不变。出现业务/队列/nonce等合同外增长、新迁移、锁异常、错码或漂移立即止损。
- **备份不是原子回滚。** 原容器删除后无法恢复其进程身份，新增日志/部分审计不删除。失败可能停在部分替换/部分GET状态，正式Compose可能已换候选；不自动切回或运行旧缺陷镜像。保留所有新旧镜像、包、历史数据与失败证据；下一恢复窗口另审。
- **成功终点：** 四新实际容器+原gateway保持运行/restart=no；完整合同/健康/精确监听/注册、正式配置/Redis/共享ELK、92历史及全部非审计门禁通过；旧五条全列不变、新五条0/401/401/401/401、共10且响应trace关联；自然事件docker/本地/prod ES对应。仍不开放业务入口或宣布READY。
- **失败终点：** 停止后续动作，仅在能只读确认实际状态时，逆序停本窗口实际尝试启动且仍running者，最多5额外stop；保留已生效数据与证据，记录任何未能确认的状态，不能声称通过、全停或自动续执行。没有重试GET、重导/重放022、修补历史审计/checksum、启动旧镜像或改变共享服务许可。

建议批准措辞（本轮仅提交，尚未获批）：

> 批准§16-C2，按§22及冻结执行器执行全体只读预检、备份与四服务替换、四新两启一次关闭、gateway原容器仅启动一次、冻结五GET各一次及严格审计/真实prod日志验收；正常上限4rm/4create/9start/4计划stop/5GET。失败按单只逆序停本窗口已尝试启动且确认仍运行的应用，不自动重试或回退；保留全部历史和部分结果。不重建/重传/重load制品，不重导数据、不重放022、不修补审计或checksum，不开放业务入口/READY，不改env/Nacos/共享服务/前端/Nginx，不提交推送。若冻结输入或现场前置门禁不符，停止并另报。

## 23. §16-C2实际执行、system创建hash门禁暂停（2026-11-12 +08）

### 23.1 授权、实际动作和停止点

用户明确批准“§16-C2，按§22及冻结执行器执行；不重导、不重放022、不开放入口，失败按单止损”。本机默认入口核输入通过后，仅执行一次冻结live入口，UTC独占窗口`20261111T160815Z`，进程最终退出1，结果`C2_FAILED_NO_RETRY`，sent=0、cleanup_errors为空。不以本轮授权修改冻结脚本后重跑。

- 全体写前核验通过：pro106身份/boot/data UUID、Docker24.0.9/Compose2.26.1、存储与空间、五原容器完整合同/exited/端口注册0、五目标原始Config及RootFS、远端候选/manifest、正式env/Nacos、Redis和共享ELK均通过冻结门禁。
- 写前只读DB通过：全部非审计门禁及C1旧五行完整25列不变、新增0，READ ONLY/finally rollback。
- 远端独占目录`/data/supplyhub-prod/apps/r4b-s16c2-20261111T160815Z/`已创建；原正式Compose、五inspect/diff/docker日志备份、逐文件SHA和backup.tar逐成员校验通过。真实env解析新旧完整模型只四image变化；正式Compose已原子换入候选，SHA=`5d902204e696a9d046786b1fd0d98b7c45c33b42614c0ad298dfb59508d8fe4f`，没有自动回退。
- system旧容器rm一次、新容器create一次，2026-11-12 00:09:07 +08记录create尝试；实际新ID先保存，再在created_contract失败：`容器合同漂移：Config`，具体差异为预期config-hash与create实际标签不符。最终JAR的create后cp/SHA/依赖核验尚未执行，不能记为本轮已通过。
- 未进入start阶段，attempted为空；状态检查五项均未运行，因此不发额外stop。执行器停止其它替换/启动/GET，完成失败DB诊断及全体实际状态/Nacos/监听/共享ELK只读诊断。实际总计1rm/1create/0start/0stop/0GET，不重试。

### 23.2 已只读复现的原因与离线验证缺口

本地以回传的实际created快照对比C1旧配置，只允许四新镜像和相关标签变化：Env全部键值相等，Config除config-hash以外完全相等，HostConfig/Mounts/Path/Args/Name/Platform/Driver/RestartCount相等。不是已证实的运行参数漂移；本轮没有启动进程。

| 同一目标Compose2.26.1只读操作 | system结果 |
| --- | --- |
| 真实正式文件及env路径直接`config --hash system` | `0183aabcea8fbb7f1c2d0bd756fcf3bedacc00f3f2f45a33d77f52a710d6706f` |
| 实际created的config-hash标签 | `5176d6c73b46629933f6e673a8052bdea564b57633010140e3fbc41e43415346` |
| 同一正式文件先`config --format json`，其完整解析输出经内存stdin交同版本`config --hash system` | `5176d6c73b46629933f6e673a8052bdea564b57633010140e3fbc41e43415346`，与实际一致；解析模型无env_file |
| 只读stdin覆盖pull_policy=never再直接算hash | 仍为`0183…706f`，排除该单一假设，不作为修正方案 |

上游固定版本源码`docker/compose v2.26.1 cmd/compose/config.go`的runHash显式使用`cli.WithoutEnvironmentResolution`，因此在正式路径执行也不会像create展开env_file；ServiceHash在`pkg/compose/hash.go`忽略PullPolicy。之前§13修正了缺少真实env路径的问题，但§22执行器仍错误地认为真实路径的直接config --hash可与create比较。目标只读复现已验证此原因；责任在执行器，不能归为应用缺陷，也不能用忽略标签放行。

此前29组离线测试和模拟路径通过是事实，但适配替身让config hash与create标签共用预期值，没有覆盖Compose2.26.1的实际env_file解析差异；本机5.7.0模型检查亦不能替代目标版本。冻结脚本和原日志保持不变，尚未实现或验证修正；后续应先以本窗口真实快照建立会失败的回归及目标版本无启动hash验证，再重冻并另审剩余恢复。不能复用本次窗口或重跑已完成删除/创建。

### 23.3 失败后终态、证据与未完成边界

失败DB诊断再次通过全部非审计门禁，旧五行25列不变、总5、新增0，READ ONLY/rollback。2026-11-12 00:13:52 +08最终只读复核：

| 服务 | 完整实际ID | 最终状态 |
| --- | --- | --- |
| system | `7634f98917ee61b43b76f243b85ecd3da0f70f2e48384d440f799ab685dab11c` | 新created，StartedAt=`0001-01-01T00:00:00Z`，从未启动 |
| infra | `81fe08d03d56b3f4cc2eb7922a5082671e5f8d7b558d34f6daaa6d23410829e5` | C1原ID/exited，完整合同及diff/生命周期不变 |
| member | `2ed1562a7c805ddabca5f7d7a18a5e65ab53cd90b9b4d9ed56251d5d9744eef1` | C1原ID/exited，同上 |
| supply-chain | `f4cf135d0cbe02a75e598cbc914066574806efcd6d7df8998ce947228d4148f9` | C1原ID/exited，同上 |
| gateway | `30c206c90a23be314de69920991c6fd2c75d759602b336fce2e6afac21d696b1` | 原ID/exited，同上 |

五项均restart=no、对应端口无监听、Nacos实例0；正式Compose保持候选、0600，五env SHA/0600和五DataID正文与C1一致；Redis完整合同及生命周期、共享ELK身份/生命周期/pipeline hash/模板/ILM核对通过。没有应用启动日志或新增prod日志验收，不冒称C2恢复成功。

本机受限证据`.amp/in/pro106-r4b-s16c2/execution-20261111T160815Z/`，保留原始动作尝试、响应/错误、DB实际审计、失败全体诊断及后续只读复现。远端窗口文件仅只读流式归档回传，未执行冻结archive成功动作；本地校验原backup.tar SHA及逐成员SHA均通过，不复制镜像或大JAR、不公开配置/审计值。

| 证据 | SHA-256 |
| --- | --- |
| 本窗口result.json | `9c9011a1f305cc6bba882350acc6ecc970eb5a0dede4d776cffb3bbfedacb1cb` |
| failure-remote-evidence.tar | `3df91b047c96a6c798a8c21787107681c09d6e9c329156111afec35fe6903d25` |
| readonly-final-host.json | `bdf7fd3dacdc1704da5ca6d37eafdadbe9da032526f46bc18c757b63cc23ea15` |
| readonly-resolved-model-hash.json | `48a99052290e8834b227ab34623f27be332c63910ac7ad7e1644b91d44133c59` |

本窗口结束；不修改冻结输入/执行器以接受漂移，不自动重试或回退。未重建/重传/重load、未启动生产JRE探针、未重导/重放022、未修改数据库或修补审计/checksum、未开放入口/READY、未改env/Nacos/共享服务/前端/Nginx、未提交推送。剩余system创建后JAR验收、其它三服务替换、四服务启停/gateway启动、原五GET及新增审计/自然prod日志/最终运行均未完成，另审。

## 24. hash修正、补验及最小续执行审批单（A已批准完成见§25，B/C仍另审）

### 24.1 目的、事实基线与授权拆分

本轮用户要求“整理hash修正与补验审批单，明确最小续执行范围，先不执行”。因此仅读取本机代码、旧快照及SHA、维护文档；没有修改或运行修正执行器，没有SSH/生产DB/Nacos/ELK、容器或五GET动作。下面均为获批后的方案，不把计划写成已验证结果。

**目标：** 修正目标Compose2.26.1的hash环境解析口径，补齐真实回归及部分完成状态的编排验证，再从§23的部分完成状态继续，不重做system删除/创建或正式Compose切换。

| 审批段 | 允许范围 | 必须结束的边界 |
| --- | --- | --- |
| §24-A 本地修正、离线补验与重冻 | 在新受限目录修正hash获取和固定断点续执行编排，使用本机已保存真实证据做红绿回归及失败/未知结果注入；冻结新脚本、输入、命令清单及日志 | 不连接生产，不分发/导入，不创建或启动真实应用；交付A实际结果与新SHA后停，不自动进入B |
| §24-B 生产只读补验及准备 | 单独批准后，使用A冻结版本做全体只读预检、目标2.26.1真实hash计算、system已创建容器的合同/JAR只读核验及DB/审计复核；仅允许证据落盘/回传 | 不修改正式Compose/env/Nacos，不rm/create/start/stop应用，不发五GET；完成B实际结果后停，提交C最终审批单 |
| §24-C 最小续恢复及验收 | 仅在A/B通过、新输入/执行器SHA及实际对象齐备后另批；复用现有system、gateway及正式Compose，只替换infra/member/SC；其余恢复/验收保持§22合同 | 当前只是条件范围，不是已冻结可执行单。不能凭A或B授权启动应用，也不能把本次整理或旧§22批准当作C许可 |

最近生产事实仅为§23的2026-11-12 00:13:52 +08历史快照，本轮未实时复核：system为`7634f98917ee61b43b76f243b85ecd3da0f70f2e48384d440f799ab685dab11c`/created/从未启动；其余四完整ID见§23.3，仍原exited；候选Compose已经生效，SHA=`5d902204e696a9d046786b1fd0d98b7c45c33b42614c0ad298dfb59508d8fe4f`；五端口/注册0、restart=no；旧五条审计完整25列不变。后续任一现场事实不符须停报，不能重取快照后悄悄接受漂移。

### 24.2 A：本地修正的文件边界和算法合同

**文件归属：** 获批后才创建`.amp/in/pro106-r4b-s24/`（0700，文件0600），以§22冻结gate/remote/live及测试为来源，仅修改hash获取、固定断点和对应测试/冻结元数据，不做通用断点框架或可任意跳步骤的CLI。旧`.amp/in/pro106-r4b-s16c2/`脚本、freeze/SHA256SUMS、原日志和execution证据全部保留、不覆盖；A审计工具、业务源码、镜像/JAR/manifest/候选及真实env均不改。文档继续维护本文件和`docs/集成测试.md`，不提交推送。

**hash算法的唯一修正：**

1. 同一目标版本、项目名`supplyhub-prod-apps`、项目目录`/data/supplyhub-prod/apps`及正式Compose，执行`config --format json`，检查完整模型/五服务集合及固定候选身份。
2. 将该命令的**原始输出字节**通过内存stdin交给相同版本、同项目/项目目录的`-f - config --hash '*'`；不得继续用带env_file的原文件直接算hash，也不得使用本机5.7.0或实际容器标签充当期望值。
3. 完整模型应已展开env_file；保留Compose输出的既定`$$`表示，不能先手动替换美元符再交CLI、不能二次展开环境。原始输出中的秘密仅在受限内存/证据中流转，不回写正式文件、不打印到报告。
4. 严格检查五服务hash集合、每项64位十六进制及无重复/缺项；新system期望hash须由模型独立计算，再与其实际标签相等。其余三服务的**新目标hash**用于未来新create门禁，不能提前拿它们与尚未替换的旧容器标签比较；gateway仍按原完整合同核验，不改标签。
5. 容器门禁仍比较完整Env/Config/HostConfig/Mounts及标签等原合同，只允许已批准的镜像和相应image/hash标签变化。不删除hash检查、不将任何hash都算可接受、不增加失败后换口径继续跑的兜底。

**固定续执行编排修正：** 不再调用原`prepare`重写Compose，也不对system调用原`replace`。采用固定system已created、其余三待替换的唯一起点；system身份显式固定为§23.3完整ID，原gateway身份固定不变。新窗口仅独占备份当前候选Compose及五容器实际状态/日志/diff，核归档及预期模型，不写回正式Compose。复用system仍须与C1旧合同+B新镜像+独立目标hash比较，不能只把失败后的实际快照作为自证正确的新期望。新窗口已有system身份记录仅用于定位，不能生成或复制旧rm/create/start/GET尝试授权；所有真正的新变更依旧attempt先落盘、未知结果不重试。

### 24.3 A：必须补齐的红绿回归及冻结放行条件

以下检查均须获批后执行；本轮没有执行或声称通过。旧29组结果只作历史，A须对修改后的新版本重新跑适用原用例及以下增量，不预先承诺用例数或路径数。

| 检查 | 必须能区分的错误实现/预期结果 |
| --- | --- |
| 本次真实hash红灯 | 使用§23实际created快照、原解析模型及只读hash响应，保留直接文件hash=`0183…706f`、完整解析hash=`5176…5346`和实际标签三个独立输入。旧路径应复现合同失败；修正后应选择完整解析路径并通过同一真实合同，不能把标签抄给期望值 |
| 两段解析的传输和美元符 | 实际I/O适配层检查第二段stdin就是第一段原始字节，第一段使用固定正式文件/项目目录、第二段`-f -`；用含字面美元符、既定占位表达式和非对称值的本地样本验证不手动替换/重复展开。禁止socket/DNS/外部进程的离线测试继续生效；如另用本机Compose，仅固定不存在的socket做配置解析，结果不得冒充2.26.1 |
| 拒绝漂移而非放宽 | 改错实际标签、模型env/镜像/挂载/命令/项目目录，缺env_file解析、缺服务/hash重复/非法格式、失败/截断命令输出均拒绝；拒绝后不得start或回退到旧hash。样本期待值来自已保存目标响应，不从被测函数派生 |
| 部分完成起点 | 用真实system created及其它四原快照驱动完整成功；system rm/create为0、正式Compose换入为0，仅infra/member/SC各rm/create一次；system两启一次关闭，gateway原ID一次启动。错误system ID、已启动、退出而非created、未知同名容器、正式文件回退/漂移均前置拒绝，不自动修状态 |
| 未完成system JAR门禁 | 同一最终JAR的SHA/大小/依赖及既定属主权限错一项即停，不能以C1镜像证明跳过实际容器补验。离线合成JAR只验证适配逻辑，不能代替B阶段真实容器文件 |
| 逐阶段及底层失败/未知结果 | 对新编排每阶段和所有实际变更各注入生效前失败、生效后回执未知；停后不得replace/start/GET或重发，不能停未在本窗口尝试启动的对象，最多5额外stop且按逆序。失败DB仍保存实际审计并rollback，缺容器也完成可完成的全体诊断 |
| 原门禁不退化 | 原精确socket/Java归属、完整配置/diff、真实错误与正常关闭类名、启动180秒/审计120秒边界、旧五行25列/新请求前缀0—5、trace关联、真实日志错索引、受限归档核SHA及回传继续覆盖；A审计原工具8组保持不改并复跑 |

A通过后保留每次红灯及修正后完整日志；核新目录权限、默认入口无生产参数时只查本地SHA/不建连，旧冻结文件和失败证据SHA仍一致。新freeze/SHA256SUMS须覆盖新脚本、测试、结果、原输入、§23归档/最终快照/hash复现及命令清单；报告真实用例/路径数和未验项。**新版本尚未生成，没有可提前填写的新SHA；A结果必须补齐实际SHA后，才能提交B。** 本轮审批的是A工作范围，不是尚不存在的代码制品。

### 24.4 B：另批后的目标只读补验

B批准前先提交A实际结果和冻结SHA。B使用独立UTC证据窗口，仅允许既有SSH经pro143/pro106、既有Nacos认证会话及只读API、经pro106的既有RDS只读事务和既有ELK只读查询；不安装工具、不分发/导入镜像，不执行应用入口/exec/java或业务请求。可创建0700证据目录、写0600快照/只读cp取得的JAR及归档回传；“只读”指不改变应用/业务/正式配置，证据文件落盘例外须计入记录。

- [ ] 重新整体复核§23全部五对象/主机boot、Docker24.0.9/Compose2.26.1、data-root/空间≥15GiB、固定候选Compose/五env/Nacos、Redis/共享ELK、B/C1镜像内容及历史备份SHA。system必须原新ID/created/StartedAt零值、无运行；其它四须C1原ID/exited且完整合同/生命周期/diff相同；全部端口/注册0、restart=no。记录system实际created可写层，按既有无重要未挂载数据边界核验，不能盲以运行过的旧system diff替代其基线。
- [ ] 运行修正后的实际两段hash流程，记录五个目标hash及来源模型SHA；system与实际标签比对，完整合同独立核验，不能只验证system一项就声称全体新hash可用。其余三旧容器仍对C1旧合同核验，gateway原合同不改。
- [ ] 补system尚未做的最终JAR只读取证（`docker cp <固定实际ID>:<§19.2 JAR路径>`到受限证据，不启动/exec），核SHA/大小/既定属主和0644、五个Nacos3.1.0依赖与B清单相同。需要的属主/模式从cp流tar元数据读取，不以宿主落盘所有者替代容器内属性。
- [ ] DB以A原核验器READ ONLY/finally rollback验证189表/130sc/314 datetime(3)/92历史checksum锁、基础DDL/数据/OSS/CLOSED，旧五条完整25列不变、总5/新增0；不运行旧初始化CLI、不修改审计/checksum。
- [ ] 全部只读动作后再次确认五应用未运行/端口注册0及正式配置/共享服务无变；冻结B实际快照、system JAR/hash证明、结果和SHA并交付。只有当所有项通过，才整理C最终执行器SHA、实际对象和命令允许清单；**B完成后仍不启动应用。** 任一失败保存原始证据并停止，不更新基线接受漂移。

### 24.5 C：条件性的最小续执行范围（另批，不可现在执行）

继承§22.3完整基础镜像/JRE、UID、内存/JVM、网络/监听、挂载/日志/安全/重启策略、正式env/Nacos及所有运行/DB/审计/真实日志合同，不新增配置或缩减门禁。A/B通过后仍须C独立授权，且在任何变更前重复全体现场只读预检和DB门禁，不能拿B较早快照代替窗口前检查。

| 顺序/对象 | 本窗口允许动作 | 明确不重做 |
| --- | --- | --- |
| 0 全体复核与新窗口备份 | 独占新UTC目录；保存当前候选Compose、五实际inspect/diff/docker日志及system已通过补验的证明，归档逐SHA；由目标两段解析计算并保存hash，预检/DB全过后才准start/rm | 不复用旧窗口/旧attempt，不改写或再次切换正式Compose，不重传/load镜像 |
| 1 已created的system | 用§23.3完整ID复核独立合同/最终JAR证明与实际文件；start1→全门禁/DB→stop1/注销→DB→start2/全门禁/DB | 不rm、不create，不启动已删除的旧ID，也不把新created当exited容器重建 |
| 2 infra | 仅原完整ID rm1/create1；核新ID/目标hash/完整合同/JAR后start2、两启之间计划stop1，每阶段原门禁/DB | 不涉及system或其它同名未知容器；不跳过创建后核验 |
| 3 member | 与infra相同，仅其固定原对象rm1/create1/start2/计划stop1，各阶段门禁/DB | 不以早前历史启停代替本轮新镜像验收 |
| 4 supply-chain | 固定原对象rm1/create1/start2/计划stop1；每启独立≥70秒日志/线程观察及DB | 不省略两次观察，不开放Timer/Outbox/catalog sweep/XXL等原关闭边界 |
| 5 原gateway | 原完整ID仅start1，全体运行/监听注册/配置和完整DB复核 | 不rm/create、不做计划关闭，不加DB/Redis凭据或Nacos注册 |
| 6 原五GET及结束 | 全体门禁通过后冻结五GET各一次、逐项异步审计前缀核验；自然Started事件docker/本地/prod ES严格对应、无旧/test副本；最终全门禁与归档核SHA回传 | 不重放旧窗口五GET，不登录/重试/重定向、不合成日志，不修补旧五条 |

**正常预算：3rm/3create/9start/4计划stop/5GET；失败最多5额外stop。** system本窗口仍需两启一次关闭，因为§23从未启动它；gateway只启一次。启动180秒、停止宽限45秒、注销90秒、每SC70秒、审计与日志各120秒不变。原五条25列保持、新五条码0/401/401/401/401、合计10且响应trace关联，不能把历史四条错误审计改掉凑通过。

**止损与终点：** 任一门禁或动作结果未知立即停后续；先查完整ID/实际状态，仅逆序停止本窗口已尝试启动且确认仍运行者，每对象最多一次额外stop。未能查明实际状态不盲发变更，不重试create/start/GET、不自动切Compose或启动旧缺陷镜像回退，保留部分审计/日志/替换状态。成功保持四新实际应用+原gateway运行/restart=no，但业务入口/READY仍关闭；失败及任何新漂移均另报另审。既有Liquibase锁/维护/访问审计副作用仅沿用§22.7，不扩展为新迁移/任意后台业务许可。

### 24.6 已冻结证据、禁止事项与建议批准措辞

复用§22.6、§23.3及原B/C1/A/五GET全部固定输入，A须验证而非改写它们。本轮本机重核以下SHA一致：旧freeze=`b67877bda67d87ebcb70fafa9281e0240aac81c61c88b28d9dd51cb123e2b7f7`；失败归档=`3df91b047c96a6c798a8c21787107681c09d6e9c329156111afec35fe6903d25`；最终主机快照=`bdf7fd3dacdc1704da5ca6d37eafdadbe9da032526f46bc18c757b63cc23ea15`；目标解析hash复现=`48a99052290e8834b227ab34623f27be332c63910ac7ad7e1644b91d44133c59`。这些只是旧证据身份，不是新代码已验或现场当前仍一致的证明。

全阶段禁止重导、重放022、修补审计/checksum、新迁移、重建/重传/重load制品、改正式env/Nacos/共享服务/前端/Nginx、开放入口/READY、提交推送。B不得容器变更，C不得重复system rm/create或Compose切换；所有批准仅覆盖明确阶段，不能自动连续运行A→B→C。原始Env、配置、审计行和受限日志不上传共享artifact。

**建议下一步仅批准A：**

> 批准§24-A，仅按单在新受限目录完成本地hash修正、固定断点续执行编排、真实快照红绿回归与失败分支离线补验并重冻；保留旧冻结脚本及全部证据，不连接生产、不分发、不启动应用。提交实际结果和新SHA后停止，§24-B只读补验及§24-C恢复均另审。

B的后续批准应明确“按A实际冻结SHA执行§24-B，仅目标只读补验及证据准备，不rm/create/start/stop、不发五GET”；C须在A/B结果齐备后提交新的最终审批单，不能现在填写未知新SHA或直接复用旧§22执行入口。**本轮仅提交此审批单，未执行A/B/C任何一段。**

## 25. §24-A本地修正、离线补验与重冻实际结果（2026-11-12 +08）

### 25.1 授权与本地修正边界

按用户“批准§24-A，仅本地修正、离线补验与重冻，不连接生产；B和C仍另审”执行。新受限目录为`.amp/in/pro106-r4b-s24/`，目录0700、文件0600；旧C2冻结脚本、失败归档及现场快照不覆盖，原B/C1/A/五GET固定输入全部核SHA。没有修改业务源码或重建镜像，没有SSH、生产DB/Nacos/ELK访问、分发/load、应用启停、五GET、重导、重放022、审计/checksum修补、入口/READY或提交推送。

- hash算法：固定项目及正式项目目录解析完整JSON，先严格对比冻结模型、五服务及env_file已展开，再将原始UTF-8输出字节经内存stdin交相同CLI计算五hash；不替换美元符、不抄实际标签作期望，不放宽完整合同。集合缺项、重复及非64位小写hex均拒绝。
- 固定断点：独立核验§23唯一created且从未启动的system完整ID、C1旧合同、B镜像及新hash；复用system与原gateway，仅允许替换infra/member/supply-chain。正式Compose已是候选，后续只核验/备份，不重复切换，不重复system rm/create。
- JAR门禁：以容器cp tar流验证原uid/gid/mode、大小、SHA及Nacos依赖，不把宿主复制文件属主当作容器属主。错误即在启动前停止。
- 新`live.py`默认仅本地SHA核验；所有生产执行参数（包括旧§22参数）均拒绝。保留适配类供离线验证及后续审阅，不等于开放B/C入口。B须另批受限只读调用，C最终入口及其新SHA仍待审。

### 25.2 红绿回归、失败分支与验证限制

| 验证 | 实际结果及边界 |
| --- | --- |
| 旧算法真实快照红灯 | 未改旧gate配合已保存created合同及原直接hash，复现`容器合同漂移：Config`；保留`real-hash-red.log`，不是重新连接生产 |
| 冻结后测试复跑 | 合同18组、实际适配替身5组、hash/断点6组、原审计8组，共37组通过；网络/DNS/bind/外部进程受限，实际边界使用本地替身 |
| 编排失败与未知结果 | 56阶段、1条成功及各阶段前失败/生效后未知，共113路径；24底层变更的两类故障共48失败路径，不重试、不自动回退 |
| 非对称门禁 | 错误ID、started/status/env/hash/Compose拒绝且0变更；system JAR属主/权限/大小/SHA/依赖错误即停；错日志索引终止；rm后对象缺失仍诊断剩余服务；DB rollback及审计门禁保留 |
| 断点动作范围 | 正常仅3rm/3create/9start/4计划stop/5GET，失败最多5额外stop；替身验证system/gateway ID及Compose SHA不变，仅三原ID被删除；本轮真实动作均0 |
| 本机真实Compose | 5.7.0，固定不存在daemon socket及空DOCKER_CONTEXT，仅version/config；完整模型仅四image变化、Env相等、缺env拒绝，JSON及字面美元符往返不变；临时配置自动清理 |
| 目标版本限制 | 本机不是目标Compose2.26.1；本轮没有目标机五hash及实际system JAR补验，不把本机通过当作目标运行或生产恢复通过 |

旧29组模拟共享hash/create期望的缺口已由真实保存快照及不同口径回归覆盖；保留初始红灯、迭代失败及最终绿灯日志，不覆盖旧失败证据。冻结后`SHA256SUMS`全部通过、默认本地入口及旧freeze全部成员SHA通过，未残留本轮临时env/JAR或新目录`__pycache__`。

### 25.3 冻结身份、交付状态与下一停止点

冻结结果时间为`2026-11-11T16:45:32.635463+00:00`，状态`S24_A_PASS_B_C_NOT_AUTHORIZED`。本地独占生成，冻结后未改写执行器或冻结日志：

| 文件 | SHA-256 |
| --- | --- |
| `freeze.json` | `45e2ab359c199618ba29babcda92cefcace3d19425217d251d448a2ac36199c0` |
| `result.json` | `31063fae5f5d4d32ac50c89254e1dd7cdfb28670be3d7cdfc44853e07d02d4b6` |
| `gate.py` | `7c3b440933610be3d082f33c5647f14ee161a7a1591ebc002447b73276482713` |
| `remote.py` | `654bbc7cdc37bb7d364656d1c1376b2b77a98c1478e5f6606f7fcc2da49b3447` |
| `live.py` | `bc49d2fde463f71641cc881da9d61bc6a65f5ce9dde5e5e373b6946185ba4f76` |

冻结清单覆盖8个脚本、命令边界、红绿/迭代日志、本机Compose结果、结果清单及固定旧输入。原始配置、审计行及受限日志不上传共享artifact。当前交付为本地文件与文档，未提交推送、未分发；生产当前状态本轮未重新核验，最近实测仍以§23为准。

**在此停止。** 下一步先整理§24-B最终只读审批单及受限只读入口审阅，固定上述A身份和只读调用范围；获批后才可执行目标五hash、system实际JAR及全体只读门禁，结束仍不启动应用。C须待B通过、最终入口及新SHA齐备后另审，不自动承接、不重跑旧§22。

## 26. §24-B最终只读补验审批单（已批准执行，B7停止结果见§27）

### 26.1 本次请求及不可跨越的停止点

按用户“整理§24-B最终只读补验审批单，先不执行”编制。本轮只读本机冻结脚本/历史证据及维护文档，重核A冻结SHA及全部清单成员一致；没有SSH、生产DB/Nacos/ELK、容器或业务请求。§25的37组测试是上一轮离线结果，本轮未重新运行或增报测试。最近实机事实仍为§23的历史快照，不代表现场现在未变。

**请求批准的完整范围：** 仅通过既有pro143→pro106通道，以A冻结只读核验方法执行目标Compose2.26.1五hash计算、system实际created容器合同/JAR补验、全体主机/五应用/镜像/配置/共享服务及DB/审计只读预检；在受限新证据窗口保存与回传证明，结束再确认未运行后停止。无论通过或失败，均不得接着执行C。本单只批准固定只读方法序列，不批准新增通用CLI或修改A冻结代码。

### 26.2 固定代码、输入及目标身份

代码目录`.amp/in/pro106-r4b-s24/`；A清单与结果分别为：

| 冻结对象 | SHA-256 |
| --- | --- |
| `freeze.json` | `45e2ab359c199618ba29babcda92cefcace3d19425217d251d448a2ac36199c0` |
| `result.json` | `31063fae5f5d4d32ac50c89254e1dd7cdfb28670be3d7cdfc44853e07d02d4b6` |
| `gate.py` | `7c3b440933610be3d082f33c5647f14ee161a7a1591ebc002447b73276482713` |
| `remote.py` | `654bbc7cdc37bb7d364656d1c1376b2b77a98c1478e5f6606f7fcc2da49b3447` |
| `live.py` | `bc49d2fde463f71641cc881da9d61bc6a65f5ce9dde5e5e373b6946185ba4f76` |

同时核A `SHA256SUMS`所有成员、`freeze.json`的全部固定输入及补充基线，并用`live.local_check()`核旧C2 freeze全部成员；不得只检查本表三个脚本而漏查模型、审计工具或历史证据。原B manifest、候选Compose、C1证明、旧五审计基线及§23失败归档/最终快照/hash复现等SHA沿用§24.6和A固定输入；不重采基线覆盖旧证据。plan仍由冻结`Live.__init__`从这些输入构造：C1旧合同、B manifest、§23 system-created及candidate-model、C1 tar内JAR元数据，禁止现场以实际值反写期望。

目标固定为pro106，Docker24.0.9、Compose2.26.1、项目`supplyhub-prod-apps`、目录`/data/supplyhub-prod/apps`、正式文件`compose.yaml`。主机名、boot_id、/data UUID、Docker data-root按C1冻结身份核；/data及data-root可用空间均≥15GiB。正式Compose SHA=`5d902204e696a9d046786b1fd0d98b7c45c33b42614c0ad298dfb59508d8fe4f`，权限0600；五env SHA/0600及五Nacos DataID正文保持C1。

| 服务 | 唯一完整容器ID（不得改用同名新对象） | 必须满足的状态 |
| --- | --- | --- |
| system | `7634f98917ee61b43b76f243b85ecd3da0f70f2e48384d440f799ab685dab11c` | created、Running=false、StartedAt零值、RestartCount=0；与§23快照及独立C1旧合同+B新镜像+目标解析hash均相符 |
| infra | `81fe08d03d56b3f4cc2eb7922a5082671e5f8d7b558d34f6daaa6d23410829e5` | C1原对象exited，完整合同/生命周期/diff不变 |
| member | `2ed1562a7c805ddabca5f7d7a18a5e65ab53cd90b9b4d9ed56251d5d9744eef1` | 同上 |
| supply-chain | `f4cf135d0cbe02a75e598cbc914066574806efcd6d7df8998ce947228d4148f9` | 同上 |
| gateway | `30c206c90a23be314de69920991c6fd2c75d759602b336fce2e6afac21d696b1` | 原对象exited，完整合同/生命周期/diff不变 |

五项restart=no、端口60081/60082/60087/58190/60080无监听、Nacos实例0（gateway仍不注册）。system created可写层仅接受A已核的`/usr`、`/usr/sbin`、`/usr/sbin/docker-init`范围，同时记录实际操作码/路径，不能用旧运行system的diff充当其基线。其余四项按原diff多重集合核验，不放宽为任意Tomcat文件。运行参数及镜像身份继续以§22.3、§19.2及冻结完整Config/HostConfig/Mounts为准，本次不修改基础镜像、JRE或任何运行参数。

### 26.3 只读入口审阅及获批后的固定顺序

**没有B命令行开关。** A `live.py`无参数仍只检查本地输入，不会执行本单；禁止给旧§22入口加参数、调用`gate.run`或把全恢复编排当作B执行器。B使用下列已冻结类方法的固定受限调用；`Live.ssh`只作为这些调用的内存传输，远端不安装脚本，记录实际发送源码SHA和参数对象身份。不得用其执行任意诊断脚本。若需要更改函数逻辑、添加自动执行入口或出现本表外调用，先停止，另行本地验证/冻结并补审，不能临场扩权。

| 顺序 | 唯一允许的方法/证据操作 | 通过条件与记录 |
| --- | --- | --- |
| B0 本地核输入 | 核本节SHA、A完整清单及`live.local_check()`；创建`Live(window)`，仅构造冻结plan与独占本机窗口，不调用恢复编排 | 新UTC格式`YYYYMMDDTHHMMSSZ`，本机`pro106-r4b-s24/execution-<window>/`0700，文件0600；已有窗口即停，不覆盖 |
| B1 全体只读预检 | `Live.call('preflight')`，内含pro143共享ELK snapshot及pro106 `Remote.preflight()`；SSH仅既有BatchMode/ConnectTimeout10配置 | 全部主机、文件、Nacos、Redis、目标五镜像原Config/RootFS/linux-amd64、五固定容器合同/状态/diff、端口注册门禁通过，保存实际输出；system独立合同通过；镜像仅inspect/save流，不load/run |
| B2 前置DB | `Live.call('db', sent=0, wait=False, diagnostic=False)` | 仅既有RDS隧道及A只读核验器，READ ONLY/finally rollback；189表/130sc/314 datetime(3)/92历史checksum及锁、基础DDL/数据/OSS/CLOSED全过，旧五行完整25列不变、总5/新增0 |
| B3 证据目录 | 仅在pro106独占创建`/data/supplyhub-prod/apps/r4b-s24-<window>/`0700，记录本次为B只读窗口及plan/源码SHA；允许`Remote.save/dump`及归档落盘 | 仅此目录可写，umask077、普通文件0600；不得调用`Remote.prepare()`，不得写正式Compose/env、旧窗口或created身份基线；目录已有即停 |
| B4 五hash证明 | 直接调用冻结`Remote.resolved_hashes()`并将返回五项及模型SHA以`Remote.save`存入B窗口；另以只读inspect记录system实际标签 | 采用§26.4唯一两段命令；冻结完整模型一致，五项唯一合法，system标签与独立期望一致；其余三尚旧，不能拿新hash拒绝其旧标签或改标签 |
| B5 system JAR补验 | `Live.call('resume-system')`，只执行冻结`Remote.resume_system()`的inspect/hash/合同核验、证明落盘及`verify_jar` | 不启动应用；只读cp流核实际system JAR，记录完整ID、tar元数据、大小/SHA/依赖及证明；`system-created.json`是本窗口副本，不替换§23基线、不产生rm/create/start许可 |
| B6 后置DB | 再执行与B2相同的只读调用，sent固定0 | 同一旧五行25列及全体非审计门禁仍通过；不能以allow_pending/diagnostic模式把失败算通过 |
| B7 结束全体复核 | 再执行与B1相同的preflight，并显式读五容器名→完整ID映射；记录五hash/正式文件SHA与B4相同、共享服务无生命周期/配置变化 | 五应用仍未运行、端口注册0、restart=no；system仍原created且StartedAt零值，其余四仍原exited。不调用面向运行态的`final`或`all-ready` |
| B8 冻结及回传 | `Live.call('archive')`仅使用冻结证据归档方法；新本地B result及freeze/SHA清单独占写入，核归档SHA、逐成员SHA及system JAR证明 | 原方法不把大JAR打入tar，仅其SHA/元数据证明回传；远端受限JAR保留，本地归档不公开。报告每门禁实际值/结果、前后对比、未验项后停止 |

上述固定方法外，仅允许以下定值证据胶合操作：B1及B7以`docker ps -a --no-trunc --filter name=^/supplyhub-prod-<service>$ --format '{{.ID}}'`分别核五个允许服务名→唯一完整ID；B1只读校验旧窗口`/data/supplyhub-prod/apps/r4b-s16c2-20261111T160815Z/backup.tar` SHA=`049bab4c97b121663b1102450052ad4750b6779441c63b9a3ef795b0807b34c5`及16个成员与冻结`archive-verified.json`相符，禁止解包覆盖旧目录；B3仅独占mkdir及dump证据；B4/B7仅上述两段hash方法、inspect、SHA及save。通过同一`Live.ssh`内存传输调用，不改变冻结方法，不开放操作参数选择器。胶合源码及源码SHA在首次建连前本地记录、人工逐项对照本表；发现额外调用立即停止，不为方便调用prepare。所有源码、参数和实际返回值留受限证据。

Nacos允许使用既有凭据按冻结方法向`/auth/login`建立认证会话，再只读`/cs/configs`、`/ns/instance/list`；这是平台认证，不是业务登录/五GET，不发布配置或注册实例。RDS只允许既有隧道、会话时区及READ ONLY事务中的冻结查询和rollback；隧道就绪探测不访问应用端口。ELK仅查询既有身份/生命周期、pipeline hash、模板及ILM以与冻结基线比较，不写模板、索引、日志或合成Started事件。动态统计只按既有归一化比较，不能扩展忽略范围。SSH/认证/查询可能产生平台自身访问日志，不承诺物理零写；许可的主动落盘仅本节受限证据。

### 26.4 hash与system JAR的精确验收口径

hash第一段固定`docker compose -p supplyhub-prod-apps --project-directory /data/supplyhub-prod/apps -f /data/supplyhub-prod/apps/compose.yaml config --format json`；第二段固定`docker compose -p supplyhub-prod-apps --project-directory /data/supplyhub-prod/apps -f - config --hash '*'`，stdin为第一段原始UTF-8字节。原始JSON可含秘密，只在受限内存/证据中处理，报告仅模型SHA及五hash，不输出Env。完整模型必须等于冻结`candidate-model.json`并无env_file；服务集合唯一且恰为五项，hash为64位小写hex。不得直接对含env_file原文件算hash、手动替换$$、使用本机5.7.0、抄容器标签或失败后换口径继续。

模型SHA明确为完整JSON对象按`json.dumps(model, sort_keys=True, separators=(',', ':'), ensure_ascii=False).encode('utf-8')`的SHA-256，用于前后语义身份核对；不是原始stdout字节SHA，不把JSON排版差异当漂移。第二段stdin依然必须是第一段原始字节，不得改用这个规范化表示。冻结方法已严格比较对象相等后，才能以同口径冻结模型SHA记录来源；禁止仅核SHA不核完整对象。

历史system独立解析hash为`5176d6c73b46629933f6e673a8052bdea564b57633010140e3fbc41e43415346`，仅作历史交叉核对，不替代本窗口实际计算；其余四目标hash本轮不提前填通过值。保留目标实际Compose版本、两段命令来源/返回码、模型SHA、五hash及system标签对应关系，保证可追溯。

system只允许`docker cp 7634f98917ee61b43b76f243b85ecd3da0f70f2e48384d440f799ab685dab11c:/aifuli-module-system-server/app.jar -`流读取证，禁止向容器cp、exec或java探针。tar必须恰一普通文件：UID:GID=0:0、mode=0644、大小183256673字节、SHA=`5ad7ed00176654529e00f00b146270d1fbe7dae99fb407b8790e5aa05a0b3b72`；Nacos五依赖与B manifest完整列表一致且版本3.1.0。原始属主权限必须取tar元数据，不能用宿主stat替代；镜像ID须为`sha256:f8e46028706e6458320df33a931ffbc7fb658a24ac4200d12e9f193f3054db43`。不以C1镜像证明跳过本次实际容器文件。

### 26.5 失败处理、证据与审批措辞

任一输入/对象/合同/版本/hash/JAR/数据库/共享服务门禁失败、输出截断、超时或回执未知，立即终止后续阶段，**不重试、不修正现场、不重采基线接受漂移**。仅保留已获得证据，并在连接可用且不扩大范围时用只读inspect/端口/注册及冻结`failure-final`完成可完成的诊断；不能查清的项记未知，不冒称全体通过。回执未知先本地核已有文件和attempt，不重复创建目录/cp/归档。DB始终rollback并关闭隧道；若发现应用意外运行，报告原完整ID/状态并停止，B不授权stop或任何回退。

成功结果应包括B窗口/时间、A身份、全部固定输入核验、两次全体预检/两次DB、五hash及模型SHA、system完整合同/JAR证明、配置/共享服务前后不变、归档成员及SHA、应用变更/业务请求均0。新B result与freeze由实际执行产生，本轮不编造文件或未知SHA；目录、日志与旧证据保留，不删除远端非临时资料。受限原始配置、审计行、JAR及日志不上传共享artifact，只分享脱敏结论、身份和SHA。成功仅表示B只读补验通过，不表示恢复、五GET、新审计或自然prod日志已验收。

**全程禁止：** rm/create/start/stop/restart/update/rename/exec/run/up/down、prepare/replace/observe/get/all-ready/final/log-events及完整`gate.run`；不构建/分发/load/pull镜像，不重新切换Compose，不改env/Nacos/Redis/ELK/前端/Nginx，不重导、不重放022、不运行初始化/迁移CLI、不修补审计/checksum，不业务登录、不五GET、不开放入口/READY、不提交推送。证据archive/save不构成应用写授权。C及任何异常修复均须另审。

建议批准措辞：

> 批准§24-B，按§26固定A冻结SHA、只读方法序列及证据范围执行目标五hash、system实际JAR和全体只读补验；不修改冻结代码、不启停应用、不发五GET、不重导、不重放022、不开放入口，失败按单停止。交付B实际结果后停，§24-C恢复仍另审。

**本轮仅整理本单，B未执行；生产恢复未获本单授权。**

## 27. §24-B实际只读补验及B7可写层门禁停止（2026-11-12 +08）

### 27.1 授权、窗口及实际执行顺序

按用户“批准§24-B，按§26执行只读补验，不启停、不五GET，C恢复仍另审”执行。A freeze及全部成员/固定输入、旧C2成员、C1补充基线均在建连前核SHA通过，A冻结脚本未改；四段固定证据胶合源码已本地记录并审阅，仅包含§26允许的身份/旧备份读取、独占证据目录、hash/inspect/save，不含恢复入口或参数选择器。没有创建新的通用CLI，没有调用`gate.run`/prepare或应用变更方法。

独占UTC窗口`20261111T171609Z`。本地证据`.amp/in/pro106-r4b-s24/execution-20261111T171609Z/`；pro106证据`/data/supplyhub-prod/apps/r4b-s24-20261111T171609Z/`；目录0700、普通文件0600。结果时间`2026-11-11T17:18:33.510646+00:00`（2026-11-12 01:18:33 +08）。

| 阶段 | 实际结果 |
| --- | --- |
| B0 | A完整冻结输入及旧证据通过；构造既定plan并创建独占本地窗口，无生产访问 |
| B1 | pro143 ELK及pro106全体只读预检通过：主机/版本、配置/Nacos、Redis、五目标镜像原Config/RootFS及五固定容器合同/生命周期/diff、端口注册通过；五名称→完整ID通过。system此时`docker diff=[]`。旧backup.tar SHA及16成员通过 |
| B2 | 第一次DB READ ONLY/rollback通过，旧五条完整25列不变、总5/新增0及全体非审计门禁通过 |
| B3 | 仅创建本次远端受限证据目录及窗口身份文件；未写正式Compose/env或旧窗口 |
| B4 | 目标Compose2.26.1两段解析的完整模型及五hash通过，system实际标签/完整合同相符，候选Compose SHA不变 |
| B5 | 冻结`resume-system`成功返回：实际system独立合同及`verify_jar`全断言通过，未启动应用；在远端保存system-created及JAR证明 |
| B6 | 第二次DB READ ONLY/rollback通过，结果及实际旧五行25列与B2/冻结基线一致 |
| B7 | ELK结束核验通过，但pro106 `Remote.preflight`在system diff允许范围断言失败；未返回本阶段全体结果，后续身份/hash胶合未执行 |
| 失败诊断 | 仅调用一次冻结`failure-final`，保存五容器inspect/端口/注册及ELK只读结果；成功后不再连接生产 |
| B8及C | 均未执行；没有成功归档回传或生产恢复，不能将部分通过记为B成功 |

### 27.2 已通过的目标hash及system JAR

| 服务 | B4目标实际解析hash |
| --- | --- |
| system | `5176d6c73b46629933f6e673a8052bdea564b57633010140e3fbc41e43415346` |
| infra | `d4ff4263c3d05dfdf30020dff14a7ca1a7369e152982a448d2b064bb323987f5` |
| member | `78b1f26c6bcc7e0f7896ab3897368eb6336168c6066ec83e327ab5be54b9a261` |
| supply-chain | `f155622e730035bc508bd92ad1b41c691faf9ed38251091d8fd65fd334992967` |
| gateway | `52c58de872857f81289e3aff762d833d07f9c5143652329fda3fa52191f25803` |

完整模型按§26.4口径语义SHA=`5e0311ca10ac4ed44d54ecfed78546bcb41e2eb297b93ea19ad0b69899adcd94`；正式Compose SHA=`5d902204e696a9d046786b1fd0d98b7c45c33b42614c0ad298dfb59508d8fe4f`。实际system标签等于独立解析hash，不再出现§23旧直接hash口径误报。三尚旧服务仍按C1旧合同核验，未拿新目标hash要求改旧标签。本组仅是B4实际值，B7没有完成结束hash复核。

B5对固定system `7634f98917ee61b43b76f243b85ecd3da0f70f2e48384d440f799ab685dab11c`的实际cp tar流核验通过：`/aifuli-module-system-server/app.jar`、0:0/0644、183256673字节、SHA=`5ad7ed00176654529e00f00b146270d1fbe7dae99fb407b8790e5aa05a0b3b72`、完整五项Nacos3.1.0依赖与B清单相符。此结论来自未改冻结方法全部断言及SSH成功返回；该方法只返回inspect，原始`system-jar-verified.json`与JAR留远端窗口，因B8未执行尚未回传，不伪造本地原始JAR证明文件或归档SHA。

### 27.3 停止原因、可确认终态及证据缺口

本地错误为冻结`Live.ssh`非零退出断言，已保存远端stderr确认具体失败点：`Remote.preflight`的system diff检查（`remote.py:251`），`AssertionError: created可写层有未核实数据`。这不是hash/JAR/数据库失败，也不是SSH超时或未知回执；不得把外层“失败/结果未知”的统一文案当作根因。

**已验证：** B1 system diff为空；B7 diff已不满足A原允许范围，因此严格门禁按单停止。**尚未验证：** 原方法断言前未保存B7 diff具体操作码/路径，`failure-final`也不采diff，故当前回传证据不足以确定变化路径及来源。B5 cp在两次检查之间发生，但时序不能证明cp是原因；不能据此新增白名单、删目录、接受新基线或声称生产全体无变化。当前只读许可窗口已结束，本轮不额外连接生产补采、不修执行器。

失败诊断的五个完整ID仍为§26.2固定对象；已在本地用冻结`same_container`逐项比较B1与失败诊断，完整Config/HostConfig/Mounts及生命周期均相等。system仍created、Running=false、StartedAt零值、RestartCount=0；infra/member/supply-chain/gateway仍原exited；五项restart=no、端口监听0、Nacos实例0。此结论不包含未采到的失败后diff。两次DB实际5×25数据均与冻结旧基线逐值相同；ELK前、结束及失败诊断的身份/生命周期/pipeline/模板/ILM按原规则一致。B7在system处提前退出，不能声称结束全体文件/Nacos/Redis/镜像门禁全部完成。

没有应用rm/create/start/stop或其它变更命令，没有五GET、业务登录、生产JRE探针、重建/分发/load/pull、重导/重放022、迁移/审计/checksum修补、正式配置改写或开放入口/READY，未提交推送。主动落盘仅批准的本地/远端证据；不把“未发应用变更命令”夸大为容器可写层没有任何变化。

### 27.4 本地部分证据冻结及后续停止边界

本地保存67个原始/结果/分析文件（不含freeze及SHA清单自身），全部0600、目录0700；本地完整清单校验通过，A冻结与输入再次核SHA通过。没有执行B8的远端归档，也没有为凑“完成”重跑或放宽门禁。

| 本地证据 | SHA-256 |
| --- | --- |
| `result.json`（`B_FAILED_NO_RETRY_C_NOT_AUTHORIZED`） | `d867cf8894f64f15fdb2583d723b5945ece3e6db769989c1b933c4de52545a35` |
| `assessment.json`（本地对比与缺口说明） | `75324a1ea517b3cd11ed61394f6f6e4836b6d68fc09227bd355648c05e05d243` |
| 本窗口`freeze.json`（不是A freeze） | `53aa61aebd6e74d0fe3d95f1a9e12952087fba9abac09933ac940bd62440e771` |

在此停止；B未整体通过，不能提交C为可执行恢复单。下一步建议先整理“system可写层只读诊断及最小补验审批单”，明确仅补具体diff及来源证据、保留现状、不再cp/启停/修现场的范围，获批后才补采；若需修正取证/门禁，仍先本地回归及新冻结再审，不能直接将未知路径加白。原始Env、审计行及受限日志不上传共享artifact。

## 28. 优先完成五服务部署与前后端贯通：现场核对及最小联动设计（已批准执行，实际结果见§29）

用户最新指示将遗留问题后置，优先完成后端五服务部署和前后端贯通，并明确生产前端位于pro140 `/home/supplyhub`，Nginx配置为`/usr/local/nginx/conf/vhost/supplyhub.conf`。本节记录新目标，优先于继续整理system可写层诊断审批的旧建议；不把未通过B7改记通过，不删除原始失败证据。

### 28.1 本轮实际只读发现

2026-11-12约01:26—01:28 +08读取pro140、pro106及本地实际前端仓库`/Users/mac/codespace/supplychainhubweb`：

| 对象 | 已核事实及影响 |
| --- | --- |
| pro140站点 | 私网IP为172.19.64.45；目标配置的80/443 `server_name`均为`supplychain.qihaofu.cn`，静态root为`/home/supplyhub`；该域名DNS为47.116.31.140，HTTPS首页返回200，与该目录文件大小156217相同 |
| 现有API反代 | 声明的upstream名为`middlegroutest.qihaofu.cn`、地址127.0.0.1:58080，但各API/WS location却`proxy_pass http://supplychain.qihaofu.cn`；没有指向pro106网关。域名解析指回pro140公网，不能作为目标生产后端地址 |
| 实际前端包 | 首页引用`/assets/index-BsbpsRtO.js`；实际axios包`assets/axios-GiVDA5Uy.js`将base_url编译为`https://supplyhub.qihaofu.cn/admin-api`；上传及WS相关资产也含该主机名。不能只看本地.env判断线上值 |
| 错域名的现状 | `supplyhub.qihaofu.cn` DNS为101.37.43.63，HTTPS静态首页200但大小151511、Server nginx/1.13.7、最后修改2026-10-27，与pro140目标站点不同；未向其发送业务API。不得擅自修改该域名DNS或另一站点来接本次生产 |
| 本地前端配置 | axios基址由`VITE_BASE_URL + VITE_API_URL`构成，API前缀为`/admin-api`；本地`.env.prod`默认域名仍为aifuli.qihaofu.cn，不等于线上包已正确。仓库存在其它未提交业务修改，不覆盖、不擅自将其一并发布 |
| pro106五服务 | system仍§27同ID/created，另外四同ID/exited；五业务端口无监听。gateway实际容器`SPRING_APPLICATION_JSON`明确`server.address=127.0.0.1`、60080，属于先前无入口部署设计；pro140不能直连这个loopback |
| Nginx既有检查 | `/usr/local/nginx/sbin/nginx -t`通过，但已有其它虚拟主机`qihaofu.cn`重复告警；本次不顺手修无关站点。读取证书时目标OpenSSL不支持`-ext`，证书有效期/SAN该命令未验，不记通过；两个站点curl默认TLS校验的首页请求成功 |

本轮未写pro140配置、未reload、未改DNS/Nacos/env/容器或前端制品；只读原始记录在本地受限`.amp/in/pro140-connect-20261111/`，不公开配置之外的敏感材料。

### 28.2 推荐的最小贯通方案及需明确改变的边界

推荐以现有生产站点`https://supplychain.qihaofu.cn`为唯一入口：浏览器同域`/admin-api`及既有infra WS→pro140 Nginx→pro106私网gateway `172.19.64.106:60080`→四业务服务。API前缀保持，不通过Nginx直连四业务绕过gateway；不复用测试upstream、不改另一套`supplyhub.qihaofu.cn`域名。替代方案是在pro106另加入口代理转发loopback，但会多一个部署组件，不作为首选。

- 后端：复用既有冻结四新镜像和gateway，不重建镜像、不重导数据、不重放022；复用现有system、仅替换剩余三个旧服务，然后按system→infra→member→supply-chain→gateway启动并核就绪。遗留可写层/审计/日志验收问题如用户接受后置须原样登记，不能伪称通过；数据库身份/迁移范围、镜像、权限与生产配置等实际启动约束不因赶进度跳过。
- 网关：要采用跨机私网反代，须将既有明确loopback监听设计改为`172.19.64.106:60080`，核对并同步拥有最终值的正式env/Nacos配置及容器，不改为0.0.0.0；随后从pro140验证私网可达。若现有云/宿主访问规则阻断，仅报告，不擅自扩大公网或防火墙范围。
- Nginx：只改用户指定站点文件，upstream明确指向私网gateway；保持Host、真实IP、X-Forwarded-Proto、请求路径/查询参数/认证/租户头，兼容精确`/infra/ws`与子路径的Upgrade。未部署的app/open/callback及运维文档入口不新增放开。保留SPA、TLS和静态资源，配置先备份、核原文件SHA、`nginx -t`通过后graceful reload，不重启共享Nginx、不改其它站点。
- 前端：生产包必须请求同域`/admin-api`，仅改Nginx不能纠正浏览器发往另一域名的绝对URL。推荐从明确的已提交源码版本、使用既有构建变量`VITE_BASE_URL='https://supplychain.qihaofu.cn'`产出同域API包，上传/WS同口径；保留完整origin以兼容现有通过替换http生成ws的构建代码，不直接替换压缩JS字符串、不携带本地其它未提交业务改动。若生产源码版本无法确认，先报告制品身份缺口，不把不明源码当已部署版本。
- 验证：先五服务各自健康/生产注册，再从pro140到私网gateway，再以正式域名检查首页/静态资源与管理API落点；使用只读/无凭证接口确认返回后端JSON、trace及预期拒绝，不以HTTP200的SPA页面当成功。不代用户业务登录、不造订单或其它业务数据；浏览器确认实际请求同域且没有发往旧域名，最终记录可用范围与遗留项。

**必须先确认的新设计边界：** 是否采用`supplychain.qihaofu.cn`为正式入口，并允许将gateway从loopback改为上述私网监听、完成五服务启动及同域前端制品部署，再修改/重载指定Nginx。该联动改变了既有无入口/停止态设计，不能仅凭“改Nginx”静默完成或以绕过gateway替代。确认前只做本节只读调查，不调用旧C执行入口或放宽旧冻结门禁；确认后按新目标执行，不再要求先完成全部后置诊断。

### 28.3 已批准的联动执行步骤（2026-11-12 +08）

用户已确认“按§28联动执行，正式入口使用supplychain.qihaofu.cn，遗留问题后置，不重导、不重放022”。本轮直接执行，不再等待旧C审批；旧验收失败保留，不篡改旧冻结脚本/清单。

1. 本地核既有冻结镜像/候选/DB输入，远端保存五inspect、diff、正式Compose/env、gateway Nacos原正文；基本数据库身份/现有迁移只读核验。只将已明确接受的可写层及旧审计/集中日志验收遗留后置，不运行初始化或迁移命令。
2. system复用现有created，infra/member/supply-chain各替换为现有已导入目标镜像；按完整配置/hash核验。gateway镜像复用，但为私网监听修改正式配置、重新创建其停止容器；五者均只启动一次，不做旧计划的两启一停验收。
3. gateway正式env及Nacos `server.address`改为172.19.64.106；healthcheck同口径改探私网地址，保持其它路由/权限/资源/生产参数。完整解析模型仅允许以上指定差异。按system→infra→member→SC→gateway启动，检查Started、实际监听/注册和容器健康，SC检查既有后台关闭约束；真实启动失败暂停对应后续，不以HTTP200空页面替代就绪。
4. 前端使用明确已提交版本`181e55145f2ef948ab57b792a41c7de3f4e6596e`的干净快照构建，不包含用户未提交路由业务改动。构建变量只将API主机改为正式域名，核axios/上传/WS及产物身份。该源码身份作为本次新发布来源记录，不宣称与旧线上包源码相同。
5. pro140先备份站点目录及指定配置；Nginx仅指定站点改私网upstream/API/WS，关闭旧文档代理和未部署app入口，不动其它vhost/TLS。新静态文件先上传资产、最后切index，保留旧hash资产供已有会话；nginx -t后平滑reload，失败不重启共享进程。
6. 分层核五运行对象、pro140→gateway私网、正式HTTPS首页/静态与只读API/认证拒绝/WS落点。浏览器查看请求确实到正式同域，记录后端响应trace；不业务登录、不造订单。维护本文件与docs/集成测试.md实际结果、遗留项和备份/产物SHA，不提交推送。

## 29. §28联动实际执行：五服务部署及正式前后端贯通（2026-11-12 +08）

用户明确批准“按§28联动执行，正式入口使用supplychain.qihaofu.cn，遗留问题后置，不重导、不重放022”。本轮采用独立§28证据窗口，不调用旧C编排、不覆盖旧冻结文件或失败证据；原无入口、gateway loopback及失败后停回合同已由本轮明确授权的联动目标取代。实际成功终态是五服务运行、正式管理端入口接通，不代表全部历史验收项补齐。

### 29.1 后端及配置实际结果

启动前核本地冻结输入、生产主机/boot/data UUID、Docker24.0.9/Compose2.26.1、五容器完整合同/停止状态、五目标镜像原始Config/RootFS、正式配置/Nacos、Redis及无端口/注册通过；保存实际diff但不把旧system diff门禁改记通过。五inspect/diff/docker日志、Compose、五env及gateway Nacos正文已备份归档并逐成员SHA验证。启动前与五服务启动后、开放入口前两次READ ONLY/rollback核验均通过，审计总数仍为旧5条。

| 服务 | 当前完整容器ID | 本轮启动时间（+08） | 实际结果 |
| --- | --- | --- | --- |
| system | `7634f98917ee61b43b76f243b85ecd3da0f70f2e48384d440f799ab685dab11c` | 01:48:36 | 复用原created，单次start，healthy；Run0/Previously19 |
| infra | `362d96ce5fc62a8ede4fada52eefefb752c4f7a9c4f51d64742b5f8d77c6f55c` | 01:49:08 | 旧停止容器rm/create各一次，单次start，healthy |
| member | `31c8eb0cd1c5cfe7a8535533a9ee50e564ed000ea46c226cf1f09b5da3081a45` | 01:49:39 | 旧停止容器rm/create各一次，单次start，healthy |
| supply-chain | `d517e9bd74420319f2ee797a164028a2b68adf649d47342462aa45001c88116b` | 01:50:11 | 旧停止容器rm/create各一次，单次start，healthy；Run0/Previously73；后台扫描关闭标志存在 |
| gateway | `cdcf39053c2c25a72e5ae9edccb04c87f6121905ec7d76295f16cf1abe673cfa` | 01:50:43 | 原镜像复用，为私网Env/healthcheck重新create停止容器，单次start，healthy |

镜像仍为§19已冻结的四修复镜像和原gateway；本轮未build/load/pull后端镜像。实际prod profile、准确DataID装载、Started、Docker健康、私网精确监听及容器Java进程socket归属均核验。四业务在生产namespace/group各1个healthy/enabled指定IP/端口实例；gateway不注册。资源/JVM/UID/挂载/命令保持原合同，全部restart=no、RestartCount=0，没有安排两启一停或再次启动。Redis身份、StartedAt/Pid/运行状态及重启次数不变。

gateway正式env和Nacos仅将`server.address`由127.0.0.1改172.19.64.106，端口60080不变；Compose healthcheck同改私网地址。完整解析模型比对仅以上差异，四业务hash不变；新gateway hash=`06663b3b158dfa3a428f3d88bea88f090b100e7a383b7ca45354081fd44d12b3`，正式Compose SHA=`6f381cc4fb1d04da2d54eaf1d810ebd70b8249c454a6b66681d8dffd82961c24`。最终五实际hash/模型/运行配置及Nacos再次核对通过，未改成通配监听或扩大防火墙。

### 29.2 前端与Nginx实际发布

- 从前端仓库指定已提交版本`181e55145f2ef948ab57b792a41c7de3f4e6596e`的git archive干净快照构建，复用现有node_modules，锁文件SHA一致；没有携带或改写工作区业务变更。环境变量`VITE_BASE_URL=https://supplychain.qihaofu.cn`，原`/admin-api`前缀不变，上传/WS保持同origin口径。源码版本是本次新发布来源，不宣称与旧线上包源码相同。
- 实际命令为`node --max_old_space_size=8192 ./node_modules/vite/bin/vite.js build --mode prod`，Vite8.1.4构建成功，8877模块/2461文件。pnpm11包装命令曾试图自动安装依赖并因无TTY退出，未成功安装或改锁文件，随后直接执行package脚本内同一命令；构建保留NODE_ENV/Sass/既有CSS弃用警告，不称零警告或全量类型/单测通过。
- pro140站点与指定配置均先备份；新2461文件逐SHA核验，资产先部署，保留旧hash资源，最后原子切换index。实际首页主chunk为`assets/index-DzJL8dTd.js`，axios为`assets/axios-DljhL_dQ.js`，全新JS扫描无旧`supplyhub.qihaofu.cn` origin。
- 只改`/usr/local/nginx/conf/vhost/supplyhub.conf`：私网upstream为172.19.64.106:60080，API保留原路径、Host/转发头；精确`/infra/ws`与子路径均支持Upgrade；app/open/callback及旧文档代理返回404。保留80跳HTTPS、原TLS证书、SPA和静态资源规则，index增加no-cache。`nginx -t`通过后仅一次平滑reload，未重启共享Nginx；其它配置文件逐SHA不变。既有其它站点重复server_name告警仍保留。
- 证书用目标支持的`openssl x509 -noout -dates -text`补核：有效期2026-07-13至2027-01-27 23:59:59 UTC，SAN含`*.qihaofu.cn`和`qihaofu.cn`。正式HTTPS curl均使用默认TLS校验，未使用`-k`。

前端干净发布tar SHA=`63ccc94cdafa669b1474c7e2603387a084c3396dd2e51630a681f1e473975c44`；index SHA=`250aa73fbe236c8629aedb4fdfe2b872a52308c595ff4626baf52d51748b1c56`；新Nginx SHA=`6e3c4e912b3327d8098bb7170aa93800bed68ec96919414dca96583abb58b65f`。pro140完整旧站点备份`/home/supplyhub-s28-20261111T175000Z/site-before.tar` SHA=`b27f97a389d8db64d9517c040efb7a43731ab260d2946cbed6545a39e9796a97`，同目录`supplyhub.conf.before`保留。后端备份位于`/data/supplyhub-prod/apps/s28-20261111T175000Z/backup.tar`，SHA=`f5d355c5e383399fd5bc75cc089ffa5d2ab9be2e9583b7594b36158b8884e8d9`。

### 29.3 分层贯通及数据库实际验证

1. pro140到私网gateway TCP成功，直接GET租户名查询HTTP200/JSON code0/data1；不是以静态SPA响应代替后端。
2. 正式域名HTTPS执行五请求各一次：租户查询0/data1、system用户/infra配置/member用户/供应链项目均业务码401；HTTP均200、JSON、单值trace-id。首页/主JS/axios经正式HTTPS下载SHA与制品一致。
3. 浏览器实际访问`https://supplychain.qihaofu.cn/login`，标题“供应链中台 - 登录”，登录表单完整，控制台error0；自动租户请求实际同域HTTP200/code0/data=null，无旧origin资源。按接口实现，data=null表示未返回可用域名租户（可能未匹配或已停用），不表示API不通；现有登录表单仍按租户名查询，本轮不写租户表。未提交登录或生成token。截图仅在浏览器显示层清空预填字段以免暴露，未改线上代码。
4. `/doc.html`、`/v3/api-docs`、app/open/callback测试路径均404；无token的精确`/infra/ws`及`/infra/ws/`握手均收到101及后端trace，证明Upgrade链路到达，不证明身份校验、消息订阅或业务WS成功。精确WS的curl等待连接结束超时，已核101原始头，不能把等待超时称为握手失败；没有发送业务帧。
5. 2026-11-12 01:59:42 +08结束READ ONLY/rollback：完整非审计门禁通过，189表/130sc表/314个datetime(3)、19+73=92历史/checksum/锁及原批准身份/字典/OSS/sc数据保持；旧五条25列逐值不变。此时访问审计13条＝旧5＋私网租户1＋HTTPS五项5＋首次浏览器租户2。按五响应的实际trace逐条独立关联，均各1条，result_code恰为0/401/401/401/401；历史错误五行没有修补。随后重新打开登录页会自然再产生租户请求，不将13宣称永久总数，不再套旧“恰好新增5条总数”的封闭窗口门禁。

### 29.4 中途暂停、未验收项及交付边界

本轮没有应用启动失败或重试，五服务各start一次。执行工具中途暂停均保留原始stderr和现场结果后，仅续尚未执行步骤：Nacos一次publish返回true但立即GET未满足新正文相等断言，独立GET确认最终正文正确后不重发publish；Compose中JSON文本序列化表示不同，逐字段JSON语义/完整模型核对通过而非忽略环境；member新HostConfig.Mounts列表仅顺序差，按唯一Target排序比较全部字段通过、不重复rm/create。前端首tar混入macOS AppleDouble元数据，被清单挡在暂存区，重新以COPYFILE_DISABLE打包并逐文件校验；pro140 ASCII默认编码导致候选临时配置写入失败，正式配置未切，显式UTF-8后只续配置/reload/index。没有以失败为由重导或修生产数据。

最终后端运行复核五healthy/私网绑定/注册/hash通过；本次采集日志各ERROR0、启动失败标记0，既有Logback警告保留，但这不是完整集中日志验收。pro140最终全2461文件SHA、指定配置SHA、其它配置未变及`nginx -t`再次通过。证据受限保存在本机`.amp/in/pro106-frontlink-20261111/`、pro106上述目录及pro140上述备份目录；公开文档不含Env/凭据或原始审计行。

仍后置：§27旧system可写层来源、完整五应用自然prod集中日志与历史验收闭环；本轮未重新做启停/70秒专门观察。业务登录、成功权限/RPC/上传/WS消息、真实订单资金及供应商外呼未验收，READY/XXL/交易开关未调整。restart=no保持，尚不具备本轮验证过的故障/主机重启自动恢复保证。无DNS/其它站点/云配置/共享服务变更，无重导、022重放、SQL修补、Git提交推送。当前完成的是实际生产部署和未登录管理端链路，不是全量业务上线验收。
