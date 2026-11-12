# pro106 X4数据库初始化及迁移执行审批单

> 执行人员：使用executing-plans逐步执行。**用户已批准X4/X6-B，2026-11-11执行至T5后因Nacos停机异常暂停，数据库初始化已落地。** 当前以§10为准；§1、§8、§9保留批准前准备和申请记录，不可再按空库重跑导入。恢复须另行确认，不自动首启或清库。

**目标：** 在现有RDS库`supply-chain-prod`内初始化57张基础表和批准数据，经system19条及供应链73条Liquibase迁移完成新库建设。

**架构：** 基础服务共享同一个库；供应链保留独立数据源、事务和sc表所有权。不另建库、账号、Nacos/XXL表，不导入源Liquibase执行历史。启动本身会执行DDL/DML，必须同时获X6串行首启许可。

**技术栈：** MySQL8.0.36、PyMySQL参数绑定、Liquibase、SSH/VPC非TLS、冻结五服务镜像。

## 1. 当前证据与审批边界

X3已完成，结果见`2026-11-10-pro106-x3-materials.md`§6。X6-A于2026-11-11完成，09:11:51（+08）最后一次只读事务核对目标四类对象均0并rollback；这不是未来执行时的空库证明，写前须重新检查。用户豁免云侧恢复与网络证据，不再索取，但MySQL DDL及自动迁移不能承诺整体事务回滚，也未建立云侧恢复点。

本单拟批准范围：冻结01—05导入、19/73条首启迁移、06的两个字典停用、新建唯一OSS主配置、两服务交替重启及数据库只读核验；首启仍运行的维护生命周期须另按X6 B4确认。不包括登录、修改admin密码、OSS对象上传、业务发号/订单/资金、主动触发业务后台任务、READY开门或外部供应商接入。

**执行前置最新状态：** B1—B4已确认，X5及X6-A已通过；五镜像完成分发及实际JAR/迁移依赖核验，正式env/Compose已落盘、五DataID已发布并读回相等，五容器实际Env等合同已核验，均created且从未启动、restart=no。详见X6§16。本次只整理§9的X4/X6-B联合审批，不重跑X6-A，不写生产、不启动应用；本单仍未获执行授权。

## 2. 输入和操作端

| 输入 | 精确位置/约束 |
| --- | --- |
| 冻结包 | pro106 `/data/supplyhub-prod/packages/migration-20261109/`恰好9文件，SHA清单见X3§2；源SQL不修改、不追加OSS行 |
| OAuth新secret | pro106 `/data/supplyhub-prod/secrets/x3/oauth-default-secret`，仅执行进程内存读取，不打印值/哈希 |
| 数据验证参照 | 本机`.amp/in/pro106-migration/source-snapshot.json`、`selection.json`、`expected-changesets.json`及演练证据；只在本机使用，不整包上传快照或额外用户数据 |
| OSS参照 | 本机`.amp/in/pro106-migration/x1-oss-master-config.json`，仅批准那一条主配置的字段；不迁infra_file/infra_file_content，不复制整个文件表 |
| 数据库 | 用户已指定RDS endpoint、usersc、现有`supply-chain-prod`，MySQL8.0.36、VPC非TLS，连接会话`+08:00`；不新建用户、不GRANT、不改全局参数 |
| 执行端 | 本机现有PyMySQL，经pro106 SSH转发连接RDS。正式执行程序通过受限内存读取需要的单值secret；凭据不在命令参数、报告、shell xtrace中出现，不在pro106临时安装数据库客户端/包 |

本机受限运行稿`.amp/in/pro106-x46/db/runner.py`已生成，默认offline不连接数据库；SHA及实际本地验证见§8。不将现有8条checks.sql当作完整执行器，不将本地验证替代生产空库、制品或配置门禁。

## 3. 串行步骤及停止点

### T0：写前只读复核

- [ ] 记录X4、X6明确批准的范围和当前窗口，确认X5已经按其独立批准完成；未通过不进入T1。
- [ ] 复核主机UUID、镜像Image ID/JAR哈希、X3包9文件名/哈希/权限以及正式材料与恢复副本相等，不覆盖既有文件。
- [ ] 只读事务核对目标库、MySQL版本、会话时区/非TLS和账号授权；表/视图、例程、事件、触发器全0，rollback。已有任意对象就停止，不当作本任务失败残留自动清库。
- [ ] 五应用均未启动、restart策略为`no`；迁移时只有明确启动的一项能够运行，不执行总的`compose up -d`。

### T1：创建57表及导入01—05

- [ ] 执行01，仅57个CREATE TABLE；每条返回均消费完、退出码正确才继续。DDL已提交不能靠异常rollback抹去，失败停止。
- [ ] 比较57表结构与冻结基线：列名/顺序/类型/可空/默认值、主键/索引/字符集/排序规则/表引擎/约束。只允许忽略AUTO_INCREMENT水位，以及已证明等价的menu.application_code显式/继承utf8mb4表达；不得用泛化字符串替换忽略其他差异。
- [ ] 依次执行02、03、04，每文件独立事务提交并立即读回比较；导入05用唯一参数绑定正式secret，禁止直接mysql重定向或字符串替换。每个文件失败立即停，不启动应用。
- [ ] 验证T1行数：租户1、admin1、super_admin1、user_role1、部门3、岗位1、user_post1、菜单138、role_menu6、字典44类154项、default1。其他基础业务表此时应空，不迁旧token/登录日志/文件/会员或测试数据。

### T2：仅首启system，运行19条

- [ ] 按X6单独启动system；不启动infra/member/gateway/sc。检查实际profile/namespace/group/数据源/Redis DB7，不能把Started或监听打开当作迁移通过。
- [ ] 只读核对DATABASECHANGELOG中完整19个`(ID,AUTHOR,FILENAME)`与冻结清单匹配，EXECTYPE=EXECUTED、MD5SUM非空，LOCKED=0；字典44类155项、菜单138、源授权6，不允许MARK_RAN、clearCheckSums或临时跳过HALT。
- [ ] 停止本次system容器，确认已停止；再进入T3，防止运行时缓存和06状态覆盖竞争。初启期间infra未启动，访问日志RPC可能尚不可用，不做管理验收或登录；保留实际异常，不关闭访问日志掩盖错误。

### T3：应用06，单独建立OSS主配置

- [ ] 在system停止后执行冻结06；受影响自然键只有`supply_chain_sellable_category`的RTMART/LIFE，最终status=1且未删除。06不追加到Liquibase历史，不因它“可重复”就自动重跑其他SQL。
- [ ] 独立事务确认`infra_file_config`全表0行后，按§5参数化INSERT创建一条主配置，读回内部比较后提交；不直接用源导出文件做SQL。对共用bucket、endpoint、domain、路径和开关不做替换。
- [ ] 验证目标`storage=20/master=1/deleted=0`、唯一有效主配置、config完整JSON字段与受限源相等；仅允许新ID/审计时间/执行人，不复制源id36的AUTO_INCREMENT水位。文件索引/内容表仍空，不调用OSS SDK探测或上传。

### T4：供应链首启及完整92条核对

- [ ] 按X6仅启动供应链，HMAC开、外部接入/Timer/Outbox/catalog sweep关，频控保持CLOSED；其自定义Liquibase固定运行，不能靠`spring.liquibase.enabled=false`阻止。
- [ ] 核对新增73条及总92条完整身份集合和校验状态，锁释放；130个sc表、314个datetime列且精度均3。总表189=57基础+130sc+2迁移历史表；额外表必须查明，不机械忽略。
- [ ] 非空sc表仅允许迁移默认及启动Runner：product_type5、routing_rule1、routing_policy1、routing_policy_version1、frequency_gate1、business_code_scope3；门禁CLOSED。其余sc表0，不为“验证发号”新增预留段或业务记录。
- [ ] 供应链Runner创建3个根scope是已知首启写入，不是迁入测试业务；逐行核对SPU/BYR/CAT_NODE根，不能仅表数量相等就放行。

### T5：完成其余服务、交替重启和交付

- [ ] 依X6启动system、infra、member；两套迁移服务交替受控重启，核对Run0/Previously19及Run0/Previously73，92条历史身份/MD5SUM保持、无重放/校验错误，D2两个值仍停用。
- [ ] gateway最后启动，仅做获批的后端非登录GET验收；这会产生访问日志，须在X6的明确范围内。新运行日志不误判成历史迁入，member/交易/旧token仍空。
- [ ] 输出分阶段差异及结果；任一结构/字段/关联/校验异常停在当前阶段。X4通过不等于真实登录、前端或交易可用，X8另批。

## 4. 导入执行器契约与连接约束

最终运行稿在本机受限进程内完成：沿用X3 SSH转发建立获批写连接；按9文件名单及哈希读取冻结包；从X3本机受限副本读取OAuth secret，X6-B写前须再次验证副本与pro106材料相等；执行T0断言后逐文件导入。凭据只在内存，不能用任意路径/输入替代。生产连接只从loopback隧道端口进入固定usersc/supply-chain-prod，默认不会建立连接；所有非离线阶段均须人工核对审批并显式传入--approved。

1. 依次处理`01-base-schema.sql`、`02-identity.sql`、`03-menus.sql`、`04-dictionaries.sql`、`05-default-client.sql`，每次只处理一文件。
2. 当前运行稿逐语句处理冻结SQL，无需开启`CLIENT.MULTI_STATEMENTS`；分句识别引号/注释，05必须恰好一个`%s`，通过驱动参数绑定OAuth secret，不作字符串替换。
3. 消费全部结果集后，在提交当前文件前执行对应结构/选集断言，提交后做阶段总核验；断言不通过不进入下一文件。DDL仍不受DML事务rollback保护。
4. 首个异常立即退出，不捕获异常继续、不用`--force`。事务DML失败rollback当前事务；已经提交的DDL/前序文件不删不重建。

## 5. OSS参数化行（独立于冻结包）

目标DDL已读：`infra_file_config`含name/storage/remark/master/config/creator/updater/deleted及自动ID/时间。拟申请以下唯一INSERT，参数在执行进程由受限源JSON读取，所有外部字段均绑定：

```sql
INSERT INTO infra_file_config
    (name, storage, remark, master, config, creator, updater, deleted)
VALUES (%s, %s, %s, %s, %s, %s, %s, %s);
```

参数顺序：源name、源storage=20、生产初始化说明、True、原config完整JSON、`system`、`system`、False。源config包含@class/bucket/domain/region/endpoint/accessKey/accessSecret/enablePublicAccess/enablePathStyleAccess，禁止在日志展示。不得把JSON中的域名改成新管理端域名；用户批准的是沿用测试OSS配置，不是迁移对象或改bucket规则。

## 6. 完整验证契约（不由checks.sql替代）

| 维度 | 必须比较的结果/来源 |
| --- | --- |
| 身份7表 | 与本机冻结快照全字段相等，bit类型按$hex→bytes、时间按MySQL精度归一；仅dept101/103.leader_user_id=NULL是批准差异。密码只内部相等、不显示；admin原密码不变 |
| 菜单及权限 | 精确138菜单ID及6源role_menu关系、父链无缺失；原始字段相同，仅6702/6703/6704/6705/6707的update_time允许system迁移更新，其他差异停止 |
| 字典 | 业务自然键(type/value)及label/sort/status/color等字段对照04的批准结果，ID重分配不按旧ID误判；首导44/154→system后44/155→06后RTMART/LIFE停用；不能用“总数相同”代替逐键比较 |
| default | 仅1条default、启用、7200/2592000秒、password/refresh_token授权、无演示回调/其他授权，secret内部等于新材料且非源/演练secret |
| 结构与Liquibase | 57基础结构完整；19/73按模块来源的完整身份多重集合核对，虽然FILENAME相同仍按ID/author/path分辨，不能简单按文件名分组；总92条及checksum/锁状态、130sc表/314 datetime、189总表 |
| 迁移新增数据 | sc六表的默认行、3根scope及CLOSED；不要求所有sc空。infra新OSS主配置及后续访问日志另核；其他历史/业务/会员/旧token表仍空 |

`expected-changesets.json`仍是原92条身份清单；本轮另用本机JAR中实际Liquibase/JDBC依赖和迁移资源在独立MySQL8.0.36生成完整checksum参照，运行稿同时比较身份/EXECTYPE/MD5SUM。生产镜像导入时必须核对其迁移资源及Liquibase版本与参照相同；首次目标checksum仍受限冻结，供二次启动前后比较，不因已有本地checksum就省略制品校验。

## 7. 停止及回退

包/制品/配置漂移、目标已有对象、行/关联不一致、HALT/校验错误、DDL部分完成或应用连接到旧环境时，停止后续步骤并按X6停止本次已启动容器；保留表、历史、日志与材料，不DROP/TRUNCATE/DELETE重做，不撤销迁移锁掩盖故障。恢复、重新初始化或删除新建数据另审，不把测试环境当生产流量回退。

## 8. 本轮状态

本轮仅本机准备，未连接生产、写RDS、发布Nacos或首启。已完成本地数据库运行稿与参考核验集，目录`.amp/in/pro106-x46/db/`0700、文件0600；含原admin hash的参照不进Git/artifact。

| 本地结果 | 证据/边界 |
| --- | --- |
| 运行稿 | runner.py SHA-256=`409954f7e1453b1fb9483c5b3807503d751f86da232483e88146b5faab06f5e4`；默认offline通过9文件hash/SQL允许集合/57基础结构/身份菜单全字段/原92迁移身份检查，不建连接；阶段分为t0/t1/t2/t3/t4/restart/after-get，绝不自动启动应用 |
| 真实MySQL验证 | 本机临时MySQL8.0.36、lower_case_table_names=1、READ-COMMITTED、+08:00及既有RDS SQL模式；独立建参照库及运行稿验证库，01—05、19迁移、06、合成OSS参数化INSERT、73迁移、完整189表/314时间列核对通过；真实RDS未运行 |
| 再次迁移 | system Run0/Previously19，SC Run0/Previously73；92项身份/checksum不变，字典RTMART/LIFE仍停用 |
| 反例 | 同数量错误菜单内容、默认版本提前4秒而非5秒、改checksum、访问结果404冒充401均被拒绝；本地未提交事务回滚后原数据再次通过 |
| 参照限定 | 3根scope在本机按实际Mapper SQL显式构造，不伪称执行过正式Runner；合成OSS和OAuth值不是正式材料。本轮不重新启动五Java应用，实际Bean/配置装载/维护线程仍待X6-B |
| 清理 | 仅清理本轮两次临时MySQL及匿名数据卷、未启动env探针及其匿名卷；生成器/临时测试/解包依赖/下载Compose已清理，保留运行稿、受限参照与验证日志 |

首次本地参照构建使用默认大小写/隔离级别，不能代表已核验RDS；已销毁该临时库，在正确参数的新容器中从零完整重跑通过。另发现动态valid_from/published_at不应按跨库绝对时刻比较：044明确同次NOW(3)且valid_from提前5秒，运行稿改核对其关系，其他字段仍逐项比较；PyMySQL默认协商TLS的行为也已在本地查明，运行稿按已审非TLS显式ssl_disabled=True且核对Ssl_cipher为空。这些均仅修改本地运行稿，不改冻结SQL/生产配置。

生产如出现任何参照/配置/依赖漂移仍停止，不追加豁免以迎合通过。X6-A通过后再审批X4/X6-B，前端/Nginx/登录及业务开通仍不在本项。文档未提交/推送。

## 9. X4/X6-B联合执行审批范围（2026-11-11，待批准）

本节为当前申请，取代历史尚未完成X6-A的前置描述，不构成执行记录。申请在用户明确批准后的本轮窗口按下表串行执行；如用户指定其它窗口，以指定窗口为准。每项核验通过才进入下一项，不自动重试失败步骤。

| 步骤 | 申请动作 | 通过条件及检查点 |
| --- | --- | --- |
| T0 | 只读复核目标RDS空库、主机/Redis、九文件包、冻结制品/配置/材料及五个既有created容器 | 四类数据库对象仍0；文件和实例身份无漂移；无五应用监听/注册。异常即停，不重做发布/create |
| T1 | 固定usersc/supply-chain-prod执行01—05：57表及批准选集，default绑定既有正式secret | 按§3逐文件核验提交，身份/138菜单/6授权/44类154项字典与快照一致；不复制旧令牌或源迁移历史 |
| T2 | 仅start既有system，19条迁移及配置/DB7核验后stop system并确认停止 | 19条EXECUTED/checksum与参照相等、锁释放；44类155项；此时不发业务HTTP、不启其它应用 |
| T3 | system停止期间执行06，再独立事务参数化插入唯一OSS主配置 | RTMART/LIFE停用、OSS完整字段内部相等；不调用OSS、不迁文件记录 |
| T4 | 仅start既有supply-chain，执行73条迁移与既有启动Runner | 总92条/189表/130sc表/314个datetime(3)，仅§3六类sc表允许非空、3根scope精确相等、频控CLOSED |
| T5 | 顺序start system、infra、member；对system和SC依次各做一次stop→start幂等核验；gateway最后start | 两迁移服务不同时重启，无新增迁移、checksum不变、两个字典值仍停用；四业务注册仅prod域，gateway不注册且仅loopback |
| T6（X6验收） | 每次SC启动后至少观察70秒；核对配置实际加载、连接/安全开关、维护数据及五应用prod真实日志；再执行冻结五次非登录GET及事后SQL核验 | Timer/Outbox/catalog/XXL关、HMAC开；nonce清理/30秒补偿及两回填按既有实现运行，交易/queue/Timer/nonce等业务表不增长；GET只各一次，无自动重试 |

五次GET精确契约：经pro106 `127.0.0.1:60080`，租户名查询`/admin-api/system/tenant/get-id-by-name?name=爱福利平台`预期code=0/data=1；`/admin-api/system/user/page`、`/admin-api/infra/config/page`、`/admin-api/member/user/page`、`/admin-api/supply-chain/projects`均带pageNo=1/pageSize=1、tenant-id=1且无Authorization，预期业务code=401，不接受404代替。冻结请求文件SHA-256为`675fec77459e843d7665d24a40802fddaf68d3bf72a0ac22445bd1d6a614de38`。允许这五次请求产生访问/集中日志和infra访问审计；若出现额外审计或不同结果，停止核查，不删除记录迎合断言。

本次2026-11-11重新执行默认offline检查通过，未建数据库连接；runner、release manifest、Compose哈希与§8/X6§10冻结值一致。该检查不等于生产启动成功，历史本地MySQL演练也不替代本次实际首启验收。

**共同批准的止损边界：** 出现配置装载不符、迁移/结构/数据/日志分流异常或服务启动失败，停止后续动作；仅停止本轮已经启动的五个应用容器，保留restart=no及数据库、历史、材料、配置和日志。不停止Redis/其它服务，不重建容器、改Nacos/密钥、清库、解锁、MARK_RAN或重放半完成DDL。当前DML事务可rollback，已提交DDL和前序事务不可整体回滚；恢复另审。成功后五后端保持运行、restart=no，自动恢复策略另批。

**继续排除：** 登录及token生成、admin密码变更、OSS对象操作、READY/交易/资金/供应商外呼、前端/Nginx/DNS/证书部署、XXL启用、共享ELK变更、云侧操作、提交/推送。本轮没有新增远端操作或活跃监控任务。请用户明确批准本节X4/X6-B及执行窗口后再实施。

## 10. 获批执行结果与T5暂停（2026-11-11，+08:00）

用户对完整联合审批回复“批准”，本轮按既定范围执行，没有扩大为登录、外呼、前端或配置修订许可。

| 检查点 | 实际结果 |
| --- | --- |
| T0，09:30:46 | PASS。五个原容器均created未启动，主机/Redis未变、无端口/注册；九文件、正式材料/env/Compose字节及权限、五归档/Image ID/实际JAR均与基线相等。Nacos五正文相等；RDS显式只读事务核对仍为空并rollback |
| T1，09:31:40 | PASS。01—05逐文件核验提交，57基础表及批准身份/组织/138菜单/6源授权/44类154项字典/default新secret逐字段通过；admin原密码保留，不输出值 |
| T2，09:32—09:33 | PASS（迁移/数据）。仅system首启，实际加载prod DataID、注册prod域；19条EXECUTED/完整checksum/锁/结构/菜单/字典44类155项通过，随后stop。该stop日志后续发现Nacos关闭异常，不能将本行理解为完整停机验收无异常 |
| T3，09:33:45 | PASS。06的RTMART/LIFE停用；唯一OSS主配置参数化插入并内部逐字段比较提交。未访问OSS对象 |
| T4，09:35:35 | PASS。SC首启执行73条；总92条/189表/130sc表/314个datetime(3)及六个允许非空sc表逐行通过，3根scope相等、频控CLOSED。观察90.3秒，补偿线程存在、关闭引擎线程未出现，业务表仍无新增 |
| T5，09:36—09:40 | 部分执行。system→infra→member串行启动，均健康且加载各自prod DataID；system另做一次stop/start并恢复健康。system三次启动迁移分别19/0/0，Previously分别0/19/19。复核累积日志识别停机异常，未继续SC重启、gateway首启或GET |
| 止损，09:41—09:42 | 依批准仅stop本轮已启动member/infra/SC/system；09:41:53数据库只读全量复核PASS。09:42:53最终四服务exited、gateway仍created且从未启动，五端口/五注册实例全0、配置SHA未变，Redis/主机不变；保留全部数据/配置/日志 |

**异常证据和发现顺序：** Nacos事件发布线程在stop时记录InterruptedException；NacosGracefulShutdownDelegate关闭路径访问`NotifyCenter.INSTANCE`时为null，抛NullPointerException（sharePublisher）。system于T2首次stop以及T5 stop都出现；本轮对T5累积日志进行异常分类后才识别，彼时system受控重启已完成，随后暂停并止损。后续四服务停止时均出现同一关闭栈。错误时间戳均落在对应stop窗口，未在已捕获的运行窗口发现ERROR，但这不等于已证明关闭过程完全正确或没有其它风险。未判断具体依赖兼容/关闭顺序的根因，未修改源码、依赖、配置或日志级别。

**最终数据库复核：** 只读`restart`阶段只是核验器名称，不负责重启Java。它在所有应用停止后核对57基础表/身份/菜单/字典/default/OSS、完整92条身份与checksum/锁、130sc结构和数据/314时间列均通过并rollback；SC自身第二次启动幂等仍NOT_RUN。四容器退出码143与本次SIGTERM stop对应，无OOMKilled；不能把退出码当作Nacos优雅关闭正确的证明。未DROP/TRUNCATE/DELETE清库、解锁、MARK_RAN、重放DDL、改密钥或覆盖Nacos。

受限证据为`.amp/in/pro106-x46/execution/b-t0.json`、`b-t1/t2/t3/t4.json`、`b-t4-observation.json`、`b-t5-*.json/log`、`b-safestop-*.json`、`b-restart.json`、`b-shutdown-diagnostic.json`、`b-paused-final.json`及四份`b-final-*.log`；原始日志只留本机受限目录，不上传artifact。无后台执行/监控恢复；临时操作端确认退出后清理，冻结runner/SQL/参照保持不变。

**剩余工作与授权边界：** 先只读排查实际冻结制品的Nacos关闭链路，形成原因/影响及恢复或修复建议；不得直接升级依赖、关闭注销或抑制日志。恢复应用、补SC幂等、gateway和五GET/审计/真实prod日志完整验收需提交精确续执行范围，由用户确认后实施；不重跑T1—T4、不把库重新置空。生产尚未上线，文档未提交/推送。
