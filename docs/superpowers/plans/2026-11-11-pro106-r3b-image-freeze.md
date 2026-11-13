# pro106 R3-B：五个生产候选镜像构建与冻结审批方案

**状态：用户已批准方案A，R3-B本地构建与冻结已完成（2026-11-11）。** B0—B4执行结果见§8；下文原审批步骤保留为操作合同，执行期身份口径以§7为准。五候选未分发或部署、业务应用未运行，R4生产恢复仍未批准；未提交或推送。

**目标：** 将R3-A1已冻结的五个新JAR封装为可追溯的linux/amd64生产候选镜像，形成离线归档及核验清单；不分发、不恢复生产。

**依据：** `2026-11-10-pro106-x6-services.md` §23.8—23.10、`docs/deploy/pro106生产环境部署方案.md` §15及关联thread。用户要求“尽量不进行全量验证，只验证修改涉及的相关业务”继续有效。本单不授权提交或推送代码。

## 1. 原始目标及当前落点

原始目标是参照pro143，为全新pro106部署供应链生产环境。当前范围为gateway、system、infra、member、supply-chain五独立后端及已批准基础设施，不包含前端、Nginx入口、电影、淘宝闪购或XXL-Job。

生产数据库已经初始化并完成92条迁移，不是空库。最后生产核验快照是四业务应用停止、gateway仍created从未启动、Redis运行、五应用restart=no；本轮没有连接远端，不能将历史快照冒充实时巡检。

暂停原因是原Nacos Client 3.0.3关闭缺陷。R3-A1正式BOM固定3.1.0，八应用依赖及相关定向验证已完成，五JAR已冻结。此前全量任务被用户要求中断，不记作全量通过。本轮只准备R3-B；R4生产恢复仍单独审批。

## 2. 基础镜像选择与建议

| 路径 | 收益 | 成本/边界 | 建议 |
| --- | --- | --- | --- |
| A：复用各服务原镜像全部运行层，仅覆盖JAR | 保留实际OS/JRE、证书、UID、入口及既有配置；不依赖仓库、不拉浮动基础 | 新镜像下层仍含旧JAR，体积增加，离线扫描须区分下层与最终文件；不消除既有运行层风险 | **本轮推荐，须用户批准** |
| B：固定新的Temurin仓库manifest digest，重新制作五镜像 | 可统一基础、避免保留旧JAR层 | 同时改变OS/JRE/证书，需要补充基础选择及兼容验证；当前没有审定的真实digest | 本轮不执行；如选择此项，先另交具体digest与差异审批 |

本单选择A。不改仓库五份通用Dockerfile，不调用包含远端动作的旧发布脚本，不从浮动`eclipse-temurin:21-jre`构建。这里的“基础”是五个**完整原应用镜像**，不是宣称已找到当年独立Temurin仓库digest。原镜像Image ID是config内容哈希，不是registry manifest digest。

原归档配置确认四基础服务`JAVA_VERSION=jdk-21.0.12+8`，供应链`jdk-21.0.13+9`；这是镜像声明，实际`java -version`须获批后本地执行核实。此次不顺手统一JRE。复用不表示已完成漏洞审计，也不表示原运行层没有风险。

### 2.1 基础内容身份（2026-11-11本机只读重新核对）

归档均位于`.amp/in/pro106-x46/images/<service>.tar`。五个config字节SHA与下列完整Image ID相等，平台均linux/amd64。

| 服务 | 基础Image ID（均加`sha256:`前缀） | 原归档字节数 | 原归档SHA-256 |
| --- | --- | ---: | --- |
| gateway | eb7ba5ad4277d692a5e2257ad36f4d168d8d2c18310d1a962bf268f61134fe36 | 420261888 | 5ee621e8fdd4406a86f996c629d5a9dfea4c3744300e1aaaad09feb61c6fa2b0 |
| system | a3163d94146b5d318b30710c0ffc63035e6e8a34825a702038ec401a9c89e704 | 530019840 | d0b4f593fdad268dbb12ef909f47c56d0412d38376b29472e0738ac846731746 |
| infra | 463cb39dda93c11e45fa527b4347afef755aef26fcaf5f6524235b2bfbdba816 | 519860224 | 8add8495220951d90a9ddd3bb48fd3822bd5cb683465dcd76157a6a3d00c3831 |
| member | 9463e48301016b3b9720c780c4e96cb381b308b335758df5075406a59a00dafc | 496084480 | c21ed8909189e40da40e60c76b6a7e4afe095241967950d5dd028c050d26d854 |
| supply-chain | 6c3fd6d1f5c64d2842fd8edde3faff7c037e0424141a00901979607cc8fbe8bb | 489050112 | 472af04c741b1f7eacced6b85ee638d989b53acd83ac3e2b5e67af344c293f13 |

### 2.2 唯一允许替换的运行文件

输入固定为`.amp/in/pro106-r3a1/<service>-candidate.jar`，本轮已重新核对五份SHA及字节数。禁止重新打包Maven或使用可能被其它工作覆盖的target目录。

| 服务 | 新JAR字节数 | 新JAR SHA-256 | 最终绝对路径 | 文件UID:GID/权限 |
| --- | ---: | --- | --- | --- |
| gateway | 73498685 | ccf01479f7a650e0f595644af37a9491b6b7ac8dd15de1b5f40b10f563c7c21d | /aifuli-gateway/app.jar | 0:0 / 0644 |
| system | 183256581 | ccdb935cabd55f5c4109e974fc96d816aff63eef22a5aea3d060d60b2296540b | /aifuli-module-system-server/app.jar | 0:0 / 0644 |
| infra | 173096946 | dc26b2d7c83d4fd302b82b50d1342873af72d83b585a3806e68522d74e8d0a17 | /aifuli-module-infra-server/app.jar | 0:0 / 0644 |
| member | 149321186 | beaf073a0e69b9e591318936111ed31af75b279a9cdf9e40db0bbce6dcd6f5c7 | /aifuli-module-member-server/app.jar | 0:0 / 0644 |
| supply-chain | 156649980 | 8179e36df4630a3bc3c437bd414e7b42edd0eb7b472d8703fae8361633d2a519 | /app/app.jar | 10001:10001 / 0644 |

R3-A1已有内容对照：2820份顶层class/资源（含96份迁移）不变，嵌套本仓JAR内部内容不变，其它第三方字节不变；仅五个Nacos组件3.0.3→3.1.0及对应索引变化。源码来自已记录dirty快照，不冒称由干净HEAD单独构建。来源清单SHA `e0bab998d25bc2a9f048b2cba58ee70df8909e2eb35c886f5b39fa28104b10c0`，源码归档SHA `5610c9336cd8e6fc1e2f65d0d97423d6c3079d263c5567e4316437956772739f`。

## 3. 镜像与生产运行合同（本轮不应用到生产）

| 服务 | 镜像运行用户 | 工作目录 | 生产监听 | Xms / Xmx | 内存上限 |
| --- | --- | --- | --- | --- | --- |
| gateway | root（继承原空User） | /aifuli-gateway | 127.0.0.1:60080 | 512m / 512m | 1536m |
| system | root（继承原空User） | /aifuli-module-system-server | 172.19.64.106:60081 | 1g / 1g | 2g |
| infra | root（继承原空User） | /aifuli-module-infra-server | 172.19.64.106:60082 | 768m / 768m | 2g |
| member | root（继承原空User） | /aifuli-module-member-server | 172.19.64.106:60087 | 512m / 512m | 1536m |
| supply-chain | 10001:10001 | /app | 172.19.64.106:58190 | 6g / 6g | 10g |

- 四基础服务继承`["/__cacert_entrypoint.sh"]`和原Cmd；生产Compose继续覆盖command为`["sh","-c","exec java ${JAVA_OPTS} -Djava.security.egd=file:/dev/./urandom -jar app.jar"]`（Compose文件中用`$${JAVA_OPTS}`）。不以原shell Cmd无exec方式代替既定生产命令。
- 供应链继承`["sh","-c","exec java ${JAVA_OPTS} -jar /app/app.jar"]`，不覆盖command；复制文件用数值`--chown=10001:10001`，不改变User。
- 生产`JAVA_OPTS`按各服务堆配置，并含`-Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8 -Duser.home=/data/supplyhub-prod/runtime/<service>`；`TZ=Asia/Shanghai`、`SPRING_PROFILES_ACTIVE=prod`。不将生产env或密钥放入构建上下文、镜像层或标签。
- Nacos公共/Config/Discovery地址固定`172.19.64.100:8848`，Config/Discovery namespace=`aifuli-supplyhub-prod`、group=`prod`；四业务注册IP/端口与上表一致，gateway注册关闭。凭据沿用已批准受限env；不能靠DataID自举，也不能以Started代替配置读回/装载证据。
- 继续使用`.amp/in/pro106-x46/release/compose.yaml`作为合同参照，不覆盖该历史文件。生产候选Compose只在新目录生成，除五个image完整ID外须语义相同；本轮不生成或上传正式env、不应用Compose。
- host网络、`pull_policy: never`、`init: true`、`restart: 'no'`、停止宽限45秒、`no-new-privileges:true`、json-file 10m×3不变。不增加CPU限制或自动恢复策略。
- 仅挂载各自`/data/supplyhub-prod/logs/<service>`和`runtime/<service>`至相同容器路径，`create_host_path:false`；供应链目录10001:10001/0750，四基础服务保持原root合同。本轮不修改宿主生产目录。
- 四基础镜像原无HEALTHCHECK；供应链原镜像检查127.0.0.1:58190、start_period60秒，作为继承内容保留。生产Compose必须继续覆盖为实际绑定地址的bash `/dev/tcp`，interval30秒、timeout3秒、start_period90秒、retries3。它只证明端口监听，不是业务就绪；镜像EXPOSE旧端口不决定真实监听。
- Redis DB7/15/15/8、RDS现有库与迁移历史、日志目标和生产DataID不变；HMAC开启、mock/demo及已审定业务后台/外接开关保持关闭。仍存在nonce清理、频控补偿及启动回填，因此**本轮禁止运行任何五应用主入口**；即使不开外部入口，应用启动也不是只读。

## 4. 获批后执行步骤与具体命令合同

仅在当前本机`desktop-linux`执行。只读核验显示Docker29.7.2、docker驱动BuildKit v0.32.2支持amd64；无须使用报错的default builder或改Docker上下文。原五镜像尚未加载到本机Docker。不得把可用构建平台当作已验证的amd64执行能力。

### B0：输入和本机环境门禁

- [ ] 重新核对§2所有归档/JAR哈希、大小，镜像config SHA、OS/架构及原rootfs层身份；核对R3-A1清单和来源证据。发现输入漂移即停，不自动接受新输入。
- [ ] 检查`docker context show`、本机磁盘和Docker空间、已有标签及容器。预留至少15GiB可用空间作为本轮工作预算（不是精确峰值保证）；不足则停，不自动prune或删除他人镜像。
- [ ] 创建受限`.amp/in/pro106-r3b/`（0700，umask077），归档输入清单、版本及执行日志；原归档只读保留。

### B1：加载并固定五个本地基础

- [ ] 加载前读取归档manifest的RepoTags，确认load不会覆盖本机已有的不同内容标签；如有冲突则停，不先load再检查。逐层计算归档layer内容SHA并与config的rootfs diff_ids核对，保留结果。
- [ ] 每服务逐一执行下列命令形态，`SERVICE`限定本单五项，`BASE_ID`取§2完整`sha256:`身份；执行前确认目标别名不存在，若已存在只能接受身份完全相同者，不覆盖不同内容：

```bash
docker --context desktop-linux load -i ".amp/in/pro106-x46/images/${SERVICE}.tar"
docker --context desktop-linux image inspect "${BASE_ID}"
docker --context desktop-linux tag "${BASE_ID}" "supplyhub-r3b-base/${SERVICE}:20261111"
```

加载后须再次核对完整ID、架构、rootfs及运行配置；不得依赖load输出文字或tag证明内容正确。本地别名仅供构建器读取，不是远端仓库发布。

### B2：最小上下文、逐个构建

- [ ] 每服务上下文为`.amp/in/pro106-r3b/context/<service>/`，**只包含Dockerfile和app.jar**。从§2固定输入复制为app.jar，置0644，再核SHA。不带源码、env、测试配置或主机目录。
- [ ] 四基础服务分别使用如下两行配方；gateway示例中的基础名须分别替换为gateway、system、infra、member，不能让四服务都继承gateway（WORKDIR来自各自基础，不另设）：

```dockerfile
FROM supplyhub-r3b-base/gateway:20261111
COPY --chown=0:0 app.jar app.jar
```

- [ ] 供应链使用：

```dockerfile
FROM supplyhub-r3b-base/supply-chain:20261111
COPY --chown=10001:10001 app.jar /app/app.jar
```

- [ ] 不新增RUN、USER、ENV、ENTRYPOINT、CMD或HEALTHCHECK；保存每份配方及SHA。构建前立即复核基础别名解析完整ID，串行构建，不并发改别名。
- [ ] 输出标签固定为`aifuli/<service>-server:pro106-nacos310-r3a1-20261111`（supply-chain对应`aifuli/supply-chain-server`），全新标签不得覆盖不同内容。每服务执行：

```bash
docker --context desktop-linux build --platform linux/amd64 \
  --pull=false --network=none --no-cache --progress=plain \
  -t "aifuli/${SERVICE}-server:pro106-nacos310-r3a1-20261111" \
  ".amp/in/pro106-r3b/context/${SERVICE}"
```

`--network=none`约束构建步骤，不等于限制构建器元数据解析；本方案依赖docker驱动读取本地已核验基础且`--pull=false`，没有远端基础拉取授权。如出现基础不可用/需远端解析或拉取而无法本地完成，则停，不能改用浮动tag、切换builder或临时拉基础解决。

### B3：只验证镜像相关变化，不启动业务应用

- [ ] 比较五个新Image config，User、WorkingDir、Env、Entrypoint、Cmd、ExposedPorts、Healthcheck、StopSignal等运行字段与原镜像相同；新rootfs必须以原全部diff_ids为前缀，只增加覆盖JAR的层。归档检查新增层仅含目标JAR及必要父目录，文件归属/权限符合§2。
- [ ] 每个新完整Image ID只`docker create`一个无网络、无生产env/挂载的检查容器（不start），`docker cp`出最终绝对路径JAR，SHA/大小必须等于§2；核对最终JAR只有批准的五个Nacos3.1.0组件，不含原3.0.3运行依赖。检查完成只删除本轮检查容器。
- [ ] 逐个执行**覆盖entrypoint**的离线JRE探针，不运行app.jar：

```bash
docker --context desktop-linux run --rm --network none --read-only \
  --cap-drop ALL --security-opt no-new-privileges:true --memory 256m --pids-limit 64 \
  --entrypoint /opt/java/openjdk/bin/java "${NEW_IMAGE_ID}" -version
```

这只验证amd64 JVM可执行及实际JRE版本。保留stdout/stderr和退出码；任何执行器/平台问题先诊断，不以改架构或运行应用替代。Nacos专项关闭对照已在前阶段完成，此处不重复全量业务测试，不接真实Nacos/RDS/Redis，也不声称应用已启动验收。

### B4：离线冻结与交付

- [ ] 按完整新Image ID分别`docker save -o .amp/in/pro106-r3b/images/<service>.tar <NEW_IMAGE_ID>`。输出目录0700、文件0600；记录**实际**SHA-256和字节数，重新读manifest/config核对Image ID、平台及层身份。不能在执行前编造新Image ID、tar SHA或manifest digest。
- [ ] 生成`manifest.json`：每服务的原Image ID/归档SHA、新JAR SHA/大小、最终路径/归属、配方SHA、构建命令及工具版本、新标签/Image ID、完整rootfs、运行配置比较、探针退出码、最终JAR比较、新tar SHA/大小；另附R3-A1来源清单/归档hash及dirty快照说明。不复制密钥或完整生产env。
- [ ] 新候选Compose放于本轮目录，仅替换历史Compose的五个image为实际完整新ID，结构化比较其余字段无差异。不运行会加载真实env的config输出或任何up/start；R4批准后再校验目标Compose及env。
- [ ] 重新核对原五tar/JAR未覆盖，输出摘要和实际验证范围。临时上下文、检查JAR和本轮检查容器清理；保留输入证据、配方副本、构建日志、manifest和五份新tar。新tag/Image ID及原基础保留供审核，不自动prune。

## 5. 停止条件、未验证范围及R4边界

任一输入SHA、架构、文件归属、继承运行字段、最终JAR或层差异不符合即停止，不继续其它阶段、不自动调整合同。半成品单独标为不可分发；不删除/覆盖历史包和他人资源。若已有标签冲突、磁盘不足或本地构建不能完成，先报告证据与精确补充方案。

成功交付仅表示五个**本地生产候选镜像**完成内容冻结和无网JRE探针，不表示完整应用/迁移/生产运行通过。没有新的JRE/OS补丁审计或容量证明；下层旧JAR的保留及体积代价是选择A的已知代价。

R4必须另交审批：重新只读核验生产现状、五新tar分发/导入、逐服务替换、受控恢复、关闭验证及剩余SC二启/网关首启/五次GET/日志验收，明确启动维护任务的写库边界。不得重导数据、重放022、改checksum、MARK_RAN、强制解锁或自动回退启动旧3.0.3镜像。失败安全落点仍是停止本轮获准应用、保留数据和证据，不动Redis及共享基础设施。不重新索取用户已豁免的云侧恢复/网络证据；豁免不表示已验证灾难恢复能力。

## 6. 本次明确请求审批

请批准**方案A及R3-B本地范围**：加载五个既有离线原镜像、用上述冻结JAR仅覆盖目标文件、构建五个linux/amd64候选镜像、执行无网JRE探针与内容检查、离线导出并冻结清单。

**不包含：** 基础镜像外网拉取、推仓库、访问远端、传包、生产容器替换/启动/恢复、Nacos发布、数据库写入、共享基础设施变更、生产入口开放、Git提交或推送。批准本单不会自动进入R4。

## 7. 执行期本机镜像身份表示核实（2026-11-11）

用户已明确批准方案A、本地构建与冻结。B0五份原归档、config、全部45层解压SHA、五候选JAR及R3-A1来源hash通过；标签无冲突、主机可用空间约124GiB。本机Docker29使用containerd snapshotter，原五归档来自生产使用的Docker24经典存储，两者CLI的Id口径不同。

gateway首次load退出0，返回`sha256:27a5bc99dfbe2bfb12978937a1d9caa828bb078ba6cdc2d330372a7fab87739e`；按原config ID inspect失败，随即暂停后续加载与构建。只读inspect及本机诊断save核实：返回ID是实际manifest字节的SHA，manifest引用config SHA仍为`eb7ba5ad4277d692a5e2257ad36f4d168d8d2c18310d1a962bf268f61134fe36`，config与原归档逐字节相同；9层解压后diff_ids逐一相同。部分层存储为gzip，仅压缩表示不同，没有改变基础文件或运行配置。证据为`.amp/in/pro106-r3b/import-identity-diagnostic.json`及load/inspect日志。

这是本机工具身份表示差异，不是接受输入内容漂移或变更运行合同。执行材料据此作如下明确化，仍在已批准本地范围内：

- `base_config_sha256`固定为§2原Image ID；加载后按load实际返回的本地ID检查并以临时save核对config原字节及每层解压SHA，全部相同才建立本地基础别名。不更换归档，不拉取新基础。
- 本地操作使用`local_image_id`（由本机inspect/save核实的manifest或index引用）；归档记录实际manifest/index digest、mediaType及config SHA，不将其中任何一个冒充已发布registry地址。
- 新镜像的**生产Image ID**指config字节SHA，生产候选Compose仅使用该完整`sha256:`值；本机Id单独保存。R4须在目标Docker24导入后实际inspect及最终JAR核验，不能照抄本机manifest ID代替目标Image ID。
- 新层若以gzip保存，同时验证压缩blob digest与解压diff_id；全部基础diff_ids必须保留且只增加一层JAR。运行字段无漂移要求不变。
- 不改变builder、平台、基础内容、构建配方及构建命令；不通过修改Docker全局存储模式解决。保留本次初始失败记录，不覆盖成首次通过。

## 8. R3-B实际执行与冻结结果（2026-11-11，本地完成）

用户批准后，在原dev工作目录执行，未切换分支或更改任何业务源码/依赖/测试。构建使用R3-A1受限冻结副本，不使用target、不重跑Maven。五个新标签均为`aifuli/<service>-server:pro106-nacos310-r3a1-20261111`，只在本机存在，没有推仓库。

| 阶段 | 实际结果 |
| --- | --- |
| B0输入 | 五原tar SHA/大小、config字节SHA、45层解压SHA、五新JAR SHA/大小、受控来源清单/归档SHA全部相符；目标标签无冲突 |
| B1基础 | 五次load退出0；每次本机save后的config与原归档逐字节相同，所有基础diff_ids相同；本地manifest身份与原config身份分开记录 |
| B2构建 | 五次串行build全部退出0；linux/amd64、pull=false、network=none；只有两行FROM/COPY，无RUN、无生产env；各自原完整运行Config（含用户、入口、默认环境、健康检查和标签）保持相同 |
| B3内容与探针 | 每镜像原9层全部保留，仅增加1层JAR及必要父目录；五个未启动检查容器复制出的最终JAR SHA/大小完全相同，五个Nacos组件均3.1.0。JAR归属/0644符合合同。五次无网只读java -version均退出0，四基础实际Temurin21.0.12+8、SC21.0.13+9 |
| B4冻结 | 五tar导出后重新计算SHA/大小，逐一验证config、manifest/index描述符、全部解压层SHA及新增层内容；候选Compose结构化对比只有五个image引用变化；原五tar及新JAR输入末次SHA复核未变 |

探针在arm64本机仿真执行amd64 JVM，Docker输出平台不匹配提示，仍全部退出0；不代表生产性能或业务启动验收。BuildKit自动生成的provenance attestation随归档保留，其描述符hash也已核验；它不属于应用文件系统新层，不冒充源码干净构建证明。

### 8.1 五份新候选内容身份

下表是**config SHA-256，即目标Docker24应核验的Image ID后缀**，不是本机Docker29的manifest/index Id，更不是已推送的registry地址。

| 服务 | 目标config/Image ID（加`sha256:`） | 新tar字节数 | 新tar SHA-256 |
| --- | --- | ---: | --- |
| gateway | 37beacbfd4dbfe557003163af70fd86fba475a71767539c0ab3d962cc52e4a89 | 479353856 | cfc5e0f1b5af986af545047e027319089a3590b4dc04418d29db44bdd0b69b97 |
| system | 1c4f6c0535247c743af504287b41469bc7502bd06dfb3a2fe585cf46a6c96e93 | 677992960 | 0b21f2cfbc266f658fe2894c630034d360559bde8f5ede7a7dcdd503a6da4cd2 |
| infra | ba0c51410ea23f768399a9edc693b88485aa1007003cca897a4cbb28696a8a65 | 658048512 | 408d2dccdaf86461dc5a8f7f548b8407c5f19cd4282129924942e615ba87f7be |
| member | 54ef82d7f44cc26f7cfc97c671e74e6360101ce21b0b273198c105cfe19540e1 | 615729664 | 1b6f2398b65aa6064a030a7d9c64cb025a51b8cd53836c5b26e371180a385931 |
| supply-chain | cdac03f9adf3256d72acdfc9f2c95d452a6dc654ce1fb9fe37f38ee94ae6bc64 | 614282752 | a44bf7a71e7701455bc64e6d8fe5dc7f0da32c731b0ed7d6a8a5df52e42c2738 |

五包总计3,045,407,744字节（约2.84GiB），均在`.amp/in/pro106-r3b/images/`，文件0600、目录0700。本机完整manifest/index身份及每个运行manifest/config对应关系记录在`manifest.json`，候选Compose使用上表config ID。

### 8.2 证据、初始失败及清理

- 清单`.amp/in/pro106-r3b/manifest.json` SHA：`70308f13b5b0610e7e06a9851696bee0f6b3c4a7d341f95164599dfa38229ccc`。
- `compose.candidate.yaml` SHA：`afda8177873d5c2194bf5ddead6d986202028bb5e010734d8ab0302901976aa8`；仅结构化比较，不加载正式env或应用Compose。
- `SHA256SUMS`包含五tar、manifest及候选Compose；`inputs.json`、五份`*-base-confirmed.json`、`*-built.json`、`*-verified.json`、`recipes/`和`logs/`保留命令、配方hash及退出码。
- 保留gateway初始身份查询失败及§7诊断证据；另一次临时检查器误将三个Spring Alibaba starter计入五个Nacos组件，核对冻结JAR后将筛选改为准确的`BOOT-INF/lib/nacos-`前缀，仍要求恰好五个且全部3.1.0。只修临时检查器，不改JAR、不删版本断言，重跑内容检查通过；诊断见`validation-filter-diagnostic.json`，原检查日志单独保留。
- 只删除本轮未启动检查容器、临时构建上下文/复制JAR/诊断tar及临时执行器；执行器与清理对象SHA留证。五个基础别名、新候选镜像、正式新tar、配方和验证日志保留；未prune或修改既有六个他人容器。

### 8.3 未验收与下一审批边界

本轮未拉取新基础、推仓库、访问远端、分发、启动业务应用、写生产数据库或恢复生产，也未提交/推送。未重复全量业务门禁，不把JRE探针冒充应用就绪或Nacos关闭验收。

目标Docker24导入兼容性及实际Image ID/最终JAR核验尚未执行；本机归档含OCI索引/压缩层及provenance，应在R4分发导入阶段实测，失败即停，不能直接声称目标可用。生产SC二启、gateway首启、五GET、真实日志及受控关闭等仍留R4。R3-B本地范围已完成；生产恢复仍须另交具体执行审批，不重导数据、不重放022、不自动启用restart或旧3.0.3镜像回退。
