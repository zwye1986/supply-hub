# 供应链中台非 root 只读巡检清单

先查 **pro143 和 pro106** 的五个后端、Redis 和容器运行时，再查 **pro197、pro140、pro235** 与外部依赖。每个组件分开登记三项证据：`supplychain` 账号是否合规、最近一次发布及启停由谁在目标机执行、当前进程以谁的身份运行。**任意一项缺证都不能判整体通过。**

2026-12-10，巡检清单，未执行。主机、组件、端口和目录沿用[加固方案](https://ampcode.com/artifacts/root-0dfda70e-dd4c-4e70-9be0-6c4050391729)的历史线索；与现场不符时记录差异，不补配、不启停。按北京时间（`+08:00`）记证，使用经批准的非 root 堡垒机或受限采集通道。现有本地 SSH 别名曾解析为 root，不直接使用；读取受限时交由主机或平台责任方导出脱敏结果，不新增权限、不换 root 登录、不将巡检账号加入 `docker` 组。

## 每台主机查什么

| 优先级／主机 | 核对对象 | 必采证据（下节 A–E 为通用证据） |
| --- | --- | --- |
| P0 · **pro143**，测试后端、静态站；ELK 为测试／生产共享 | `supplyhub-gateway`、`supplyhub-system`、`supplyhub-infra`、`supplyhub-member`、`supply-chain-server-test`；本地 Redis、Nginx；`elk-elasticsearch`、`elk-logstash`、`elk-kibana` | 五服务逐一取 A–E，核对 `/data/aifuli-test/supplyhub` 与 `/data/aifuli-test/supply-chain` 两套发布路径，端口线索 `59080/59081/59082/59087/58190`。Redis 核 `6381` 的监听归属、数据／持久化配置及最近启停身份。Nginx 核 `middlegroutest.qihaofu.cn` 静态目录 `/data/supplyhub-test/dist` 的发布身份、master／worker 和续证／reload 身份。ELK 三组件分别取证，核数据卷、Logstash 队列及 `50000/5044/9600`、ES `9201/9301`、Kibana `5601` 的监听／访问边界；从现有元数据汇总确认测试／生产索引各有近期日志，不发样本。旧 systemd、电影、其他 Redis／ES 和交易 RabbitMQ 单列归属，不因同机就算成这五个服务的依赖。 |
| P0 · **pro106**，生产后端 | gateway、system、infra、member、supply-chain；`supplyhub-prod-redis`；项目使用的 Docker/Compose | 五服务逐一取 A–E，核 `/data/supplyhub-prod/apps`、各自镜像与发布审计是否对应当前实例，端口线索 `60080/60081/60082/60087/58190`。Redis 核过去配置的 `999:999` 是否仍生效、宿主 UID 映射、`127.0.0.1:6379`、挂载／AOF 状态与最近可恢复备份证据；不读取键和值。依据现有监控或发布记录核 Nacos 注册、Redis 依赖及 ELK 输出，不主动发业务请求。 |
| P1 · **pro197**，测试 API 入口 | `supplyhubtest.qihaofu.cn` Nginx vhost；XXL-Job 待核归属 | 核监听、master／worker UID、证书／站点配置／PID 目录元数据、最近一次 vhost 发布／reload／续证执行身份，以及 API 上游是否仍为 pro143 网关。现有模板默认用 root SSH，取近期执行审计确认实际使用者，不将模板当成现场证据。XXL-Job 如发现实际被中台依赖，再取注册／调用关系、服务和发布身份。 |
| P1 · **pro140**，生产入口及出站 | `supplychain.qihaofu.cn` Nginx vhost、管理端静态站，及供 pro106 使用的 Squid | 核 Nginx master／worker、Squid 主／子进程及各自发布／reload 身份；核 `/home/supplyhub`、中台 vhost、证书文件元数据，确认 HTTPS、API／WS、供应商回调的上游仍为 pro106 网关。Squid 核 `3128` 监听、现有 pro106 来源与许可范围摘要、配置发布记录；不发 CONNECT 或供应商请求。标记共享服务和其他站点边界，不抄录其配置。 |
| P1 · **pro235**，生产共享 Nacos | Nacos 原生 Java 进程、服务单元或实际自启入口 | 核 PID 与真实／有效 UID、挂载／目录属主、最近发布及启停身份，以及监听归属（历史线索 `8848/9848/9849/7848`）。平台提供 `aifuli-supplyhub-prod`／`prod` 的现有配置与注册摘要、消费方和账号口径；不导出配置正文或认证材料。 |
| P1 · **外部平台与待归属资产** | 测试外置 Redis／Nacos、测试／生产托管 RDS；HAProxy／负载均衡、RabbitMQ／RocketMQ／Kafka；电影、淘宝闪购等实际启用功能的新增依赖 | 从现行配置引用的非敏感摘要、服务目录、路由或现有连接监控核“环境 → 应用 → 实例 → 责任方”。确认在用的自建实例补 A–E，代理另核 master／worker，消息中间件核各节点与角色；托管服务收平台责任方及合规证明。只见同机进程或配置模板，标“待确认”；只有能说明配置、路由和实例没有中台引用，且责任方确认后，才标“不适用”。 |

## 每个实例的五类证据

下表适用于每台已确认在范围内的主机和组件，上表另列各自主机特有的证据。节点只接入不承载项目工作负载时，按共享／托管口径登记，不自行推定要创建项目账号。

| 编号 | 采集字段 | 方法与限制 |
| --- | --- | --- |
| A · 主机、账号与权限 | 主机名、时间、环境、`supplychain` 是否存在、非零 UID/GID、组、shell 是否为 `/sbin/nologin`、密码是否锁定、SSH 是否禁用；发布执行身份能否访问 root 等价通道 | `hostname`、`date -Iseconds`、`getent passwd supplychain`（只保留名称、UID/GID、shell）、`id supplychain`；锁定、SSH、sudoers 及 socket ACL 由运维提供规则判定，不看 shadow 散列、不尝试登录目标账号。rootful Docker 是否可达需查 ACL 和委派，不只看有没有 `docker` 组。 |
| B · 最近发布和启停 | 发布／启停流水号、时间、发起者、目标机实际执行用户及有效 UID、目标实例、命令类别、运行时端点、镜像 ID／制品摘要、结果；自启、reload、续证或回滚路径（适用时） | 对照已有 CI、堡垒机、目标机审计和获批工单，只导出必要字段。把发布记录和服务实例或当前制品绑定；CI 构建用户、文件属主、工单发起人均不能替代远端实际执行身份。没有历史记录，标缺证，不为了取证发版或重启。 |
| C · 实际进程与启用方式 | 容器 `Config.User` 与镜像默认用户、运行时模式、宿主 PID、主／子进程的真实／有效 UID 与 GID、UID 映射、启动时间；原生 unit 用户、cgroup、开机启用主体及 master／worker（适用时） | 先用授权只读导出定位进程，再查 `ps` 和 `/proc/<PID>/status`、`uid_map`、`gid_map`，结合 cgroup 对上实例，复核采集前后 PID／启动时间未变。区分宿主 UID、容器 UID 和 rootless 引擎所有者；可由运维通过 UID 映射还原，不必 `docker exec`。`Config.User` 为空只说明配置未指定用户，单凭该值不判当前进程 UID。已停服务标“无运行证据”。 |
| D · 权限与文件边界 | 制品、配置、数据、日志、临时、PID/socket 和证书私钥路径的属主、GID、模式、必要 ACL；容器挂载读写性与路径、特权模式、提权能力和运行时 socket | 对确认后的路径用 `stat`、`namei`，有 ACL 时由责任方输出所需字段。只读文件元数据，不读取 `.env`、证书私钥、认证文件或应用配置正文。共享目录只核中台相关路径。 |
| E · 监听、消费者与责任方 | 监听地址／端口、监听 PID、私网／公网边界、依赖去向与共享消费者、负责团队；涉及数据卷时记录最近一份恢复验证的编号与日期 | `ss -lntp` 或发布／平台已有监听摘要，辅以既有路由、监控、LB／安全组属性。`0.0.0.0` 只证明本机通配监听，不证明公网可达；权限挡住 PID 字段时不得标“未监听”。不扫描端口、不触发健康请求、不读业务日志原文。 |

以下命令仅作**已授权 Linux 节点上的人工核对示例**。按实际部署方式选用，先由责任方确认容器 `ctr`、镜像 ID `image`、服务 `unit`、进程 `pid` 或文件 `path`。Docker 两条仅供**已有授权**的运维人员定向导出，不为采集授予 Docker socket 访问。不整体执行此段，不把查询失败当账号缺失。

```sh
if entry=$(getent passwd supplychain); then
  printf '%s\n' "$entry" | awk -F: '{print $1, $3, $4, $7}'
else
  printf 'getent 未返回账号（退出码 %s）\n' "$?" >&2
fi
id supplychain
systemctl show "$unit" -p User -p Group -p MainPID -p ControlGroup -p UnitFileState -p ActiveState
docker inspect --type container --format '{{.Name}} {{.Config.User}} {{.State.Pid}} {{.State.StartedAt}} {{.Image}} {{.HostConfig.NetworkMode}} {{.HostConfig.Privileged}}' "$ctr"
docker image inspect --format '{{.Id}} {{.Config.User}}' "$image"
ps -p "$pid" -o pid=,ppid=,ruid=,euid=,rgid=,egid=,comm=
awk '/^(Uid|Gid|NSpid):/{print}' "/proc/$pid/status"
cat "/proc/$pid/uid_map" "/proc/$pid/gid_map"
stat -c '%n %u:%g %a' -- "$path"
```

## 台账逐项判定，缺证单独登记

每个实例填一行，多个进程另附脱敏的 UID 明细。若同一实例存在不同的发布和启停执行身份，分列或拆行；证据只留在受限位置，不回传环境变量、完整 `inspect`、进程完整命令行、配置正文、认证材料或业务数据。

| 环境／主机 | 组件／实例 | 北京时间／证据编号 | A：项目账号 | B：发布／启停：发起者 → 目标机执行 UID | C：运行：宿主／容器 UID、PID 和启动方式 | D／E：卷与监听／消费者 | 结论／缺项／责任方 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 待采 | 待采 | 待采 | 待采 | 待采 | 待采 | 待采 | 待采 |

- **符合：** 账号、发布／启停、实际进程三项均有匹配实例的证据；项目部署没有 root 或 root 等价通道，工作负载进程非 root；共享服务保留其他账号的，需有安全确认记录和平台证明。配置与实测矛盾时写明差异，不判通过。
- **不符合：** 实证项目发布／启停使用 root、项目发布能借 root 等价通道，或工作负载仍有 root 进程、应有的 `supplychain` 缺失／可登录／带特权。即使容器内业务 JVM 非 root，也不能冲销发布链路的不合规。
- **待核验／不适用：** 权限受限、实例停止、历史记录缺失、共享责任或依赖未确认，均记录缺项和补证人，不等于通过；只有依赖或职责事实已证实不适用时才记“不适用”，保留依据。

**本轮禁止：** 不建账号、不改权限与配置；不 install、load、pull、`compose up/down`、启停、reload、跑续证或自启演练；不写数据、不新发日志样本、不调用业务或供应商接口。巡检能证明的是现有证据和采集时身份，不能证明未来重启、回滚、恢复或切流已通过。
