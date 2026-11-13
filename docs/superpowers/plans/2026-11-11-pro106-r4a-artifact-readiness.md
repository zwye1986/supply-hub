# pro106 R4-A：生产现状复核、五镜像分发与导入验证审批单

**状态：用户已批准R4-A，2026-11-11 18:54 +08结束门禁通过；五冻结镜像已在pro106完成分发/导入/内容及JRE核验，现有应用未替换或启动。R4-B仍未授权。**

§1—§7保留审批原稿及审批时基线，未勾选项不代表尚未执行；本轮实测以§8为准，不将历史“未分发/未巡检”当作最新状态。

**目标：** 验证R3-B五份冻结包可被pro106实际Docker24正确导入及引用，为独立审批的R4-B准备制品；不替换或启动现有应用容器。

**架构：** 保持五独立后端、原生产配置及基础设施不变。先只读复核，再逐包分发/导入，创建不启动的临时检查容器并执行覆盖入口的无网JRE探针。R4-A通过不自动授权R4-B。

**技术栈：** pro106 Docker24.0.9/Compose2.26.1（历史实测，执行时复核）、linux/amd64、Temurin21、SSH、冻结SHA清单及现有只读数据库核验器。

**关联：** [R3-B冻结结果](2026-11-11-pro106-r3b-image-freeze.md#8-r3-b实际执行与冻结结果2026-11-11本地完成)、[R4-B审批单](2026-11-11-pro106-r4b-controlled-restore.md)、X4§10及X6§18/§23。文内命令只描述获批后的操作，不是当前执行指令。原初始化审批不得复用。

## 1. 当前事实与本次授权边界

- 本地R3-B完成，五镜像只替换冻结JAR，实际Nacos五组件均3.1.0；原运行Config/基础层不变，五个无网JRE探针通过。未推仓库或分发。
- 最后生产快照为2026-11-11 09:42 +08：四业务应用exited、gateway created且从未启动、五应用restart=no、五端口/注册均无，Redis运行。生产已有189表、92条迁移及批准数据。**这是历史快照，本单编制没有重新确认实时状态。**
- 本机Docker29 containerd返回manifest/index身份，生产Docker24经典存储使用config/Image ID。R3-B同时冻结二者；**不能把本机CLI Id直接用于生产Compose，也不能假定含OCI/provenance的归档已在目标导入成功。**
- 本次申请允许的远端写入仅限新包目录、镜像存储和本单临时检查对象；数据库核验只读。不得覆盖现有apps/compose.yaml、五env、logs/runtime、Nacos或Redis。

## 2. 冻结输入与目标对象

本地目录`.amp/in/pro106-r3b/`；完整JAR路径、SHA/大小、运行字段及本机身份关系以冻结`manifest.json`为准。五包总计3,045,407,744字节。

| 服务 | 目标config/Image ID（加`sha256:`前缀） | 新tar SHA-256 |
| --- | --- | --- |
| gateway | 37beacbfd4dbfe557003163af70fd86fba475a71767539c0ab3d962cc52e4a89 | cfc5e0f1b5af986af545047e027319089a3590b4dc04418d29db44bdd0b69b97 |
| system | 1c4f6c0535247c743af504287b41469bc7502bd06dfb3a2fe585cf46a6c96e93 | 0b21f2cfbc266f658fe2894c630034d360559bde8f5ede7a7dcdd503a6da4cd2 |
| infra | ba0c51410ea23f768399a9edc693b88485aa1007003cca897a4cbb28696a8a65 | 408d2dccdaf86461dc5a8f7f548b8407c5f19cd4282129924942e615ba87f7be |
| member | 54ef82d7f44cc26f7cfc97c671e74e6360101ce21b0b273198c105cfe19540e1 | 1b6f2398b65aa6064a030a7d9c64cb025a51b8cd53836c5b26e371180a385931 |
| supply-chain | cdac03f9adf3256d72acdfc9f2c95d452a6dc654ce1fb9fe37f38ee94ae6bc64 | a44bf7a71e7701455bc64e6d8fe5dc7f0da32c731b0ed7d6a8a5df52e42c2738 |

| 其它输入 | SHA-256 |
| --- | --- |
| R3-B manifest.json | 70308f13b5b0610e7e06a9851696bee0f6b3c4a7d341f95164599dfa38229ccc |
| R3-B compose.candidate.yaml | afda8177873d5c2194bf5ddead6d986202028bb5e010734d8ab0302901976aa8 |
| 现有生产Compose基线 | ca99b443159acbdfd4da29238a4eb1b8f56280f4d1372a2bf2efb300652a3390 |
| 本地现有db/runner.py | 409954f7e1453b1fb9483c5b3807503d751f86da232483e88146b5faab06f5e4 |
| 冻结五GET请求文件 | 675fec77459e843d7665d24a40802fddaf68d3bf72a0ac22445bd1d6a614de38 |

获批后的对象白名单：

| 对象 | 允许动作/限制 |
| --- | --- |
| pro106，172.19.64.106 | SSH身份/主机核验；只读检查现有容器、端口、镜像、挂载、资源、文件/权限；不改主机配置或重启Docker |
| `/data/supplyhub-prod/packages/apps-r4-20261111/` | 新建0700目录及images子目录；仅接收五tar、manifest.json、SHA256SUMS、compose.candidate.yaml，文件0600；不上传源码/SQL/完整环境或密钥 |
| pro106镜像存储 | 仅五次冻结包docker load；归档未带RepoTags，不重打/覆盖旧标签，不拉取/推送仓库 |
| `pro106-r4a-check-<service>-20261111` | 每服务最多一个临时create检查容器，不start；最终JAR用docker cp复制至受限检查目录，核对后删除本轮检查容器/复制JAR |
| `pro106-r4a-jre-<service>-20261111` | 每服务最多一个无网、无挂载、覆盖入口的java -version探针，用后删除；**允许启动探针容器，但不允许运行app.jar或业务应用入口** |
| Nacos 172.19.64.100:8848 | 正常认证并只读GET指定prod空间/组五配置及实例；短期查询token只在内存，不发布或删除对象 |
| RDS既有supply-chain-prod | 经pro106既有SSH转发、本机现有PyMySQL，固定usersc执行只读核验并rollback；不传数据库程序到生产、不安装客户端 |
| 共享ELK pro143 | 只读检查X5已生效管道/监听和现有索引状态；不发样本、不重启或修配置 |
| 本地`.amp/in/pro106-r4a/` | 获批执行时新建0700证据目录，结果0600；原包及所有既有生产材料保留 |

## 3. A0：只读现状复核，未通过不得传包

- [ ] 核对本轮R4-A明确批准及执行窗口，SSH目标确为pro106；主机/data挂载UUID=`697dbe40-4e81-42ab-9451-8cf73eb4f476`、Docker data-root=`/data/supplyhub-prod/docker`，版本/架构符合历史。若版本变化，不直接套用旧合同。
- [ ] 记录boot ID、五应用容器实际ID/旧Image ID/状态/restart、端口和Redis容器ID/Image/启动时间/restartCount。与`execution/b-paused-final.json`及原冻结合同核对；五应用必须仍停止、gateway从未启动、restart=no，端口60080/60081/60082/60087/58190无监听，prod五服务注册实例0。漂移即停，不擅自停止他人恢复的应用或删除实例。
- [ ] 检查旧Compose仍为§2SHA、五env与已有受限冻结副本内部逐值相等、权限不变；核对五Nacos正文与原冻结DataID SHA一致。不得source env、打印完整Env/配置/密钥或记录凭据hash。缺配置不自动补发。
- [ ] 只读数据库核验前确认runner及reference-manifest.json所列参照文件无漂移、OAuth/OSS参照存在且与已批准材料内部相符。只允许如下阶段：

```bash
python3 .amp/in/pro106-x46/db/runner.py restart --approved
```

该命令由本机受限执行端注入既有隧道端口和凭据，命令参数不得带密码。`restart`仅是只读数据库核验阶段名，**不负责重启应用**；代码已核对使用`START TRANSACTION READ ONLY`，结束rollback。禁止`--local-validation`连接错误库；禁止`t0`空库检查以及`t1/t2/t3/t4`旧阶段，尤其不能重跑导入/06/OSS INSERT。`--approved`不能代替用户批准。

- [ ] 要求189表/130个sc表/314个datetime(3)、完整92条身份/EXECTYPE/MD5SUM及锁释放、批准身份/字典/OSS/根scope、频控CLOSED均与停机后参照相符，尚无五GET审计或业务数据。核对失败保留结果，不改checksum/锁或参照迎合。
- [ ] 只读核对X5现有Logstash运行管道与已冻结候选一致、日志目标可访问；不重新发送九样本。检查/data至少12GiB可用，作为约3GiB包+导入/核验临时空间及余量的执行预算，不是精确峰值保证；不足停止，不prune。新目录/临时名称若已存在，先查本轮来源，不覆盖不明对象。

## 4. A1：分发冻结包，先做gateway兼容性验证

- [ ] 本机重新读取五包/manifest/Compose SHA及大小，核对SHA256SUMS。先创建目标新目录，使用现有SSH传输逐文件写入`.part`，远端SHA/长度相等才改为正式文件名；不覆盖旧`apps-20261110`或同名已完成文件。
- [ ] 先只传gateway.tar及清单/候选Compose，核对下列命令形态（在pro106执行，均须在各自门禁通过后逐条运行）：

```bash
sha256sum /data/supplyhub-prod/packages/apps-r4-20261111/images/gateway.tar
docker load -i /data/supplyhub-prod/packages/apps-r4-20261111/images/gateway.tar
docker image inspect sha256:37beacbfd4dbfe557003163af70fd86fba475a71767539c0ab3d962cc52e4a89
```

- [ ] 必须记录load退出码及实际导入对象，按config ID核对linux/amd64、完整Config、10个rootfs diff_ids和最终JAR。不以Loaded文本或标签相同作为通过。若Docker24无法处理OCI/provenance/压缩层，或不能按config ID引用，**在此停止，不继续传其余四包**；不重打包、移除attestation、改镜像引用、升级Docker/切换存储或拉取基础。兼容转换须先提出精确方案另审。
- [ ] gateway通过A2后，再按system→infra→member→supply-chain逐包传输、验证、load与A2检查，不并发导入。每项失败停止后续服务，已导入镜像保留，不执行自动删镜像“回滚”。

## 5. A2：逐镜像内容核验与无网探针

`SERVICE`只允许gateway/system/infra/member/supply-chain，`NEW_IMAGE_ID`必须取§2对应完整config ID，`JAR_PATH`取R3-B冻结清单（gateway=/aifuli-gateway/app.jar；system/infra/member=/aifuli-module-对应服务-server/app.jar；SC=/app/app.jar），不得混用本机manifest/index Id。命令模板如下：

```bash
docker create --pull never --network none \
  --name "pro106-r4a-check-${SERVICE}-20261111" "${NEW_IMAGE_ID}"
docker cp "pro106-r4a-check-${SERVICE}-20261111:${JAR_PATH}" \
  "/data/supplyhub-prod/packages/apps-r4-20261111/${SERVICE}-check.jar"
docker rm "pro106-r4a-check-${SERVICE}-20261111"
docker run --name "pro106-r4a-jre-${SERVICE}-20261111" --rm --pull never \
  --network none --read-only --cap-drop ALL --security-opt no-new-privileges:true \
  --memory 256m --pids-limit 64 --entrypoint /opt/java/openjdk/bin/java \
  "${NEW_IMAGE_ID}" -version
```

- [ ] 检查create对象状态确为created且未启动，无宿主挂载、无端口发布、network=none；不传生产env。docker cp出的JAR SHA/大小必须等于冻结清单，依赖仅批准五个nacos-*组件3.1.0；文件UID/GID、权限从冻结层内容及目标文件元数据核对，不以docker cp宿主归属推定容器归属。
- [ ] Config含用户、工作目录、入口/Cmd、默认Env、健康检查和rootfs与冻结清单一致；JRE探针必须退出0，四基础Temurin21.0.12+8、SC21.0.13+9。失败不改权限、平台或内存碰运气，不启动业务应用作替代验证。
- [ ] 本轮临时复制JAR核验留hash后删除，临时容器只按精确名称/ID清理；失败时先取证，不用`rm -f`终止不明进程。原五应用、Redis、旧镜像及旧包完全保留。

## 6. A3：准备完成报告及冻结交接

- [ ] 五包到齐后，在目标包目录执行`sha256sum -c SHA256SUMS`，应为五tar、manifest、Compose共7项通过；验证目录0700/文件0600，记录实际ID、Config/层/JAR比较和五个JRE退出码。
- [ ] 只读重核五旧应用容器状态/ID/restart、无端口/注册，Redis身份/运行状态及生产Compose/env/Nacos SHA均未改变。A0数据库核验通过后没有启动应用，本项结束前再执行一次只读`restart`核验确认未产生业务/审计数据。
- [ ] 产出本机`.amp/in/pro106-r4a/result.json`及文件SHA清单，包含每包源/目标SHA/大小、目标config Id、目标Docker版本、最终JAR SHA、Config/层比较、探针退出码、前后现状摘要与遗留风险；不导出密钥、admin hash或OSS配置正文。同步文档后结束，**不得继续应用候选Compose或替换容器**。

## 7. 停止条件和审批措辞

现状漂移、数据库核验失败、文件/制品SHA不符、目标导入/引用不兼容、运行Config/文件归属变化、JRE失败或磁盘不足，均停止后续动作。保留已分发包、镜像和证据，不删旧数据、不自动重新初始化、不改全局Docker配置。连接中断先核对实际效果，不能盲目重传覆盖或重做load。

**本次拟请求批准：** “批准R4-A，仅生产只读复核、五冻结包分发/导入、临时内容核验及无网JRE探针；不替换或启动现有应用，R4-B仍另批。”

批准窗口默认为明确批准后的当前受控执行窗口；若跨会话/目标现状变化，写前重新只读核对，不默认为永久授权。R4-A不是零写入操作，会写生产磁盘/镜像存储并运行临时JRE，但不会运行五业务应用入口或执行数据库写入。

**排除：** 应用容器删除/替换/启动、正式Compose/env覆盖、Nacos发布、登录/业务GET、RDS写入、Redis探针写入或清理、共享服务重启、云侧变更、前端/入口、提交推送。既有云侧恢复/网络证据豁免保留，不重新作为阻塞条件，也不宣称已验证RPO/RTO或网络隔离。

## 8. R4-A实际执行与结束核验（2026-11-11，完成，应用未恢复）

用户明确批准“R4-A按审批单执行，R4-B仍单独审批”后，仅执行本单范围；18:43:15完成生产写前只读复核，18:45—18:53按gateway→system→infra→member→supply-chain串行完成制品检查，18:54:36 +08全部结束门禁通过。

### 8.1 前后现状及数据库

- 写前及结束均核对SSH主机newProd202611/x86_64、/data UUID、boot ID、Docker data-root/24.0.9、Compose2.26.1；磁盘满足12GiB预算，原六容器清单无变化。
- 五旧应用完整ID、Image ID、状态、StartedAt/FinishedAt和restart=no均与暂停基线相同：四业务exited，gateway created且从未启动；五端口/五服务注册实例均0，正式Compose SHA未变，五env文件/容器实际值内部比较相符、0600，五Nacos正文SHA一致。没有打印或归档凭据值/hash。
- Redis容器ID/Image/StartedAt/restartCount均未变且仍运行；ELK既有Logstash身份/启动时间/restartCount/文件与实际main pipeline hash前后一致，ES可查询、现有prod索引存在。仅TCP连接核对可达，未发合成样本、重启共享服务或修改管道。
- 前后各执行一次冻结`runner.py restart --approved`，均退出0，显式只读事务/rollback。189表/130个sc表/314个datetime(3)、19+73=92条迁移身份/EXECTYPE/MD5SUM、锁释放、批准身份/菜单/字典/OSS/根scope和CLOSED均通过；业务/访问审计基线保持空。没有执行初始化/SQL导入、迁移、GET或应用启动。

### 8.2 五镜像实际导入及内容结果

目标`/data/supplyhub-prod/packages/apps-r4-20261111/`及images目录0700，五tar、manifest.json、SHA256SUMS、候选Compose均0600。逐文件`.part`传输、核SHA/长度后改名；最后`sha256sum -c SHA256SUMS`7/7通过。五tar总3,045,407,744字节，SHA及完整目标config/Image ID均等于§2冻结值；候选Compose仅留在packages目录，**未覆盖正式apps/compose.yaml**。

| 服务 | Docker24导入/config ID | 完整原始Config/10层/最终JAR及五Nacos3.1.0组件 | 目标JAR UID:GID/权限 | 目标无网JRE探针 |
| --- | --- | --- | --- | --- |
| gateway | load退出0，§2身份相同 | 全部一致 | 0:0 / 0644 | Temurin21.0.12+8，退出0 |
| system | load退出0，§2身份相同 | 全部一致 | 0:0 / 0644 | Temurin21.0.12+8，退出0 |
| infra | load退出0，§2身份相同 | 全部一致 | 0:0 / 0644 | Temurin21.0.12+8，退出0 |
| member | load退出0，§2身份相同 | 全部一致 | 0:0 / 0644 | Temurin21.0.12+8，退出0 |
| supply-chain | load退出0，§2身份相同 | 全部一致 | 10001:10001 / 0644 | Temurin21.0.13+9，退出0 |

每个目标config ID可直接用于docker create/run，linux/amd64及rootfs diff_ids完全一致。仅本轮精确名称临时容器create后不启动，核其无挂载/无网络/无端口，docker cp最终JAR核SHA/大小/依赖；另从容器tar流读原UID/GID/权限，不用宿主复制归属替代。检查完删除临时容器/JAR。JRE探针覆盖入口且无网/只读/限资源，只运行java -version；五次均退出0并已删除，无临时对象残留。

### 8.3 两次诊断与合同不变的证据

1. 初次将长Python检查代码放入SSH命令参数，shell返回`/bin/bash: Operation not permitted`；只读短命令连接正常。改为SSH stdin传输同一检查及受限内存比较输入后通过，未向远端写检查脚本或改变检查范围，早期失败记录保留。
2. gateway load首次已退出0且目标ID相同，但直接比较Docker29与Docker24 inspect字典失败，立即暂停其余四包。只读诊断显示Docker24补出12个空/默认字段（如AttachStdin=false、User空串、Volumes=null），冻结原始配置未变化。通过目标`docker image save`的内存tar流读取原始Config，实际字节SHA严格等于冻结config/Image ID，完整Config及diff_ids完全相等；本地冻结blob也核对同SHA。随后五服务统一执行此完整原始字节检查，并逐项核inspect已有运行字段；没有删除不匹配业务字段、改镜像/包/期望值或放宽合同。gateway不重复load，仅继续未完成内容/探针检查；其它四包各load一次。

### 8.4 交付与保留风险

本机证据`.amp/in/pro106-r4a/`0700、结果0600，包含分发SHA/大小、五verified结果、前后主机/Nacos/ELK/只读DB摘要、诊断及证据SHA。汇总`result.json`状态`R4_A_PASS_R4_B_NOT_AUTHORIZED`，SHA-256=`4efc57f2b47e76f9afceb2c2ece46cc1fd0580fad720e307f2a4ef8a1db05120`。一次性执行器留hash后清理，保留证据及所有新旧镜像/包/原应用；未提交推送。

R4-A仅证明五冻结制品可在目标Docker24正确导入、引用及运行JRE，不证明业务启动、真实Nacos关闭、迁移再次启动幂等、五GET/5审计、prod真实应用日志或生产恢复已通过。原四业务仍停止、gateway从未启动，restart=no；没有替换容器/正式Compose、发布配置、RDS写入或执行R4-B。下一步须单独审批[R4-B](2026-11-11-pro106-r4b-controlled-restore.md)，写前重新只读核对。既有云侧证据豁免及OS/JRE未重新审计等边界保留。
