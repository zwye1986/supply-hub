# pro106 X2 基础设施精确执行单

> **For agentic workers:** REQUIRED SUB-SKILL: Use executing-plans to implement this plan task-by-task. X2及用户另行批准的vm.overcommit_memory=1运行/持久化调整均已完成，见§5—§6。以下命令为执行记录，禁止从头重跑格式化/密钥生成。X3—X8不在本次授权内。

**Goal:** 仅准备pro106数据盘、Docker/Compose和一个本机Redis，不启动五个应用、不写RDS、不发布Nacos/ELK。

**Architecture:** ext4数据盘按UUID挂载/data；Docker状态与生产文件均置于/data/supplyhub-prod。单Redis采用host网络、进程仅绑定127.0.0.1，避免通过Docker端口映射暴露；DB7/15/8分配不变。Nacos、RDS、ELK和OSS沿用已批架构，但本阶段不修改。

**Tech Stack:** Alibaba Cloud Linux 4.0.6/x86_64；发行版Docker 24.0.9、Compose 2.26.1；pro143既有Redis 7.4.10/linux-amd64原镜像。

---

## 1. 本次申请批准的精确边界

| 动作 | 对象与限制 |
| --- | --- |
| 数据盘格式化 | 仅pro106 `/dev/nvme1n1`，160GiB、序列号 `uf6b8w8auud7c4l2xk88`；整盘ext4，不创建分区；**不可逆**，无签名不证明没有历史扇区。系统盘nvme0n1绝不操作 |
| 挂载与目录 | 新建/data，按实际UUID追加/etc/fstab；新建/data/supplyhub-prod下docker、compose、redis/data、secrets、packages、logs、backups目录 |
| 软件安装 | 仅从当前启用的阿里云发行版源获取元数据/安装包并安装下述固定版本及必需依赖；不新增软件源、不全系统升级、不关闭签名校验 |
| Docker配置 | 新建daemon.json，仅指定data-root；新增systemd数据盘依赖与挂载条件；启用并启动Docker及其必需containerd服务。允许Docker启动时创建默认bridge及其自身网络规则，不手工修改防火墙 |
| Redis镜像分发 | 从pro143现存指定Image ID读取导出流至本机受限目录，产生归档SHA-256，再传至pro106受限目录并导入、复核及添加本地专用tag；不访问镜像仓库、不重构建、不停止测试Redis |
| Redis认证材料 | **将原X3中的Redis认证单项提前到X2**，否则X2无法启动带新认证的Redis；只生成这一项并留本机受限恢复副本，其余OAuth/供应链正式密钥仍属X3，不在本次生成 |
| Redis启动与探针 | 只创建supplyhub-prod-redis；5GiB容器上限、3GiB maxmemory、noeviction、16DB、AOF everysec、关闭自动RDB；允许本单唯一探针键写入/TTL/精确删除，以及一次正常容器重启检验持久化 |
| 网络 | Redis使用host网络且bind=127.0.0.1，无ports发布、无公网/私网监听；本次不添加入站放行规则，不改SSH、云安全组、Nginx或其他进程 |
| 窗口与止损 | 如回复“批准执行本单”，窗口为收到批准后当前会话立即开始；分步执行、每步验收。失败停止后续，可停止本次新建Redis；不卸载软件、不删除卷/数据、不重新格式化，不自动回退数据库或其他服务 |

**明确排除：** 五应用镜像导出/导入/启动、迁移包上机、RDS DDL/DML、Nacos配置发布、共享Logstash修改/重启、OSS对象访问、真实登录、域名/证书/前端。用户已豁免云侧恢复与网络证据门槛，不再索取；恢复能力与云侧隔离仍未核验，不承诺RPO/RTO。

## 2. 编制时的只读证据与版本合同

2026-11-09补查，仅SSH读取、dnf缓存查询和现存容器元数据/版本读取；未安装、刷新软件源元数据、导出镜像或启动服务。

| 项目 | 当前证据 / 待执行合同 |
| --- | --- |
| pro106 | Alibaba Cloud Linux 4.0.6；x86_64；无docker命令、daemon.json或docker systemd drop-in；SELinux Disabled，不改变该现状 |
| 磁盘/端口 | 数据盘身份与X1一致，/data不存在；fstab只有系统盘/EFI；仅22监听。正式写盘前仍须复核 |
| Docker RPM | `docker-3:24.0.9-9.alnx4.x86_64`，alinux4-updates |
| Compose RPM | `docker-compose-plugin-2.26.1-1.alnx4.x86_64`，alinux4-updates；不是pro143现用2.27.1，不假定版本完全相同 |
| 依赖候选 | 缓存提供containerd 1.7.34-2.alnx4、runc 2:1.2.8-1.alnx4；最终依赖以安装前事务预览为准，不默认允许删除/升级已有包 |
| 软件源 | 当前AliYun.repo，启用os/updates/plus且gpgcheck=1；devel关闭。不以Docker上游版本号推断发行版补丁是否涵盖全部安全修复，本单未做CVE审计 |
| pro143 | Docker24.0.9/API1.43，Compose2.27.1；只作兼容性参考，不复制其二进制安装 |
| Redis原镜像 | `redis:7.4.10`，Image ID=`sha256:c0a0a2a0551f7339f9509d1f9d80296b5486e2d86d1265ae29bec790f1ab4701`，linux/amd64；现存运行进程返回Redis7.4.10，redis UID/GID均999 |
| Redis仓库摘要 | 原镜像现有RepoDigest=`redis@sha256:e9b2e45ecd47fbb69b877cf8d045d5cccaaaed52524b6e098b4abe8212994f73`；离线分发仍按Image ID+实际归档SHA复核，不把两个摘要混用 |

安装前若固定RPM不可用、签名不通过、依赖拟删除/替换现有包、版本/来源变化，**停止并列具体差异再审**，不自动改装docker-ce或curl安装脚本。

## 3. 执行任务与检查点

所有pro106写操作以root执行，逐段检查退出码；不将多个阶段拼成前序失败仍继续的命令串。以下步骤已在获批后执行，实测与异常记录见§5，不作为可重复运行的脚本。

### 任务1：复核目标后格式化、挂载

**Files:** `/etc/fstab`、新建`/data`；原fstab先保存为`/root/pro106-X2-fstab.before`（0600），不覆盖同名备份。

- [x] 复核身份、设备、签名、挂载及fstab；任一不符先停止，不做清盘/卸载：

```bash
hostname
id -u
lsblk -b -o NAME,SIZE,TYPE,FSTYPE,MOUNTPOINTS,SERIAL
wipefs -n /dev/nvme1n1
findmnt --real
cat /etc/fstab
test ! -e /data
test ! -e /root/pro106-X2-fstab.before
```

期望root、目标主机newProd202611/172.19.64.106，目标盘171798691840字节、指定序列号、无子分区/挂载/签名；fstab没有该盘或/data记录。`wipefs -n`有任何输出即停止。目标盘已有任何签名/分区不因“看起来不用”而清除。

- [x] 人工核对上述输出后，才执行一次以下写操作；不用`-F`、`wipefs -a`或强制覆盖：

```bash
set -euo pipefail
umask 077
cp -p /etc/fstab /root/pro106-X2-fstab.before
chmod 600 /root/pro106-X2-fstab.before
mkfs.ext4 -L supplyhub-prod /dev/nvme1n1
mkdir /data
disk_uuid=$(blkid -s UUID -o value /dev/nvme1n1)
test -n "$disk_uuid"
printf 'UUID=%s /data ext4 defaults 0 2\n' "$disk_uuid" >> /etc/fstab
findmnt --verify --verbose
systemctl daemon-reload
mount /data
findmnt -no SOURCE,FSTYPE,OPTIONS,UUID /data
df -h /data
```

验收实际UUID与blkid相同、ext4读写挂载、容量匹配；不加nofail隐去关键持久化盘挂载失败。只验证fstab语法和实际挂载，**不重启宿主机**，因此开机挂载未以真实重启实测。格式化成功而后续失败时保留新文件系统，诊断后另批继续，绝不再次执行mkfs。

### 任务2：目录和Docker/Compose

**Files:** `/etc/docker/daemon.json`、`/etc/systemd/system/docker.service.d/10-data-mount.conf`、生产目录；仅新建，不覆盖既有文件。

- [x] 确认/data确为已核数据盘后创建目录：

```bash
set -euo pipefail
mountpoint -q /data
install -d -m 700 /data/supplyhub-prod
install -d -m 700 /data/supplyhub-prod/{docker,compose,secrets,packages,logs,backups}
install -d -m 750 /data/supplyhub-prod/redis/data
```

- [x] 先执行安装事务预览，检查完整依赖表；预览的预期退出是assumeno取消，不算安装失败：

```bash
dnf --noplugins --assumeno install \
  docker-3:24.0.9-9.alnx4.x86_64 \
  docker-compose-plugin-2.26.1-1.alnx4.x86_64
```

只允许安装固定主包及发行版必需的新依赖；若出现升级/降级/删除/冲突或额外软件源，停止再审。预览允许获取官方源元数据；符合后执行下述安装命令，本次临时将metadata_expire设为-1，复用已审元数据、不改持久配置。若依赖事务与预览不同则停止再审。不运行dnf update/upgrade，不使用nogpgcheck。

```bash
dnf --noplugins --setopt=metadata_expire=-1 -y install \
  docker-3:24.0.9-9.alnx4.x86_64 \
  docker-compose-plugin-2.26.1-1.alnx4.x86_64
```

- [x] 安装可能触发服务启动：立即核对Docker状态；若已自启但无容器，停止Docker/docker.socket后配置。若出现非本次容器或已有Docker数据，停止，不迁移或接管。确认daemon.json/drop-in不存在后创建：

```json
{"data-root":"/data/supplyhub-prod/docker"}
```

```ini
[Unit]
RequiresMountsFor=/data/supplyhub-prod/docker
ConditionPathIsMountPoint=/data
```

文件分别root:root/0644；`/etc/docker`及drop-in目录0755。不追加registry mirror、代理、insecure registry、默认日志策略或iptables禁用项。

- [x] 验证并启动：

```bash
set -euo pipefail
dockerd --validate --config-file=/etc/docker/daemon.json
systemctl daemon-reload
systemctl enable --now docker
rpm -q docker docker-compose-plugin containerd runc
docker version
docker compose version
docker info --format '{{.DockerRootDir}} {{.Driver}}'
docker ps -a
ss -lnt
```

验收data-root精确匹配、版本匹配、Docker本地Unix socket可用且无远程2375/2376监听；此时容器应为空。保存RPM完整版本列表作为实测，不声称只有版本号即可证明运行安全。自动生成的Docker规则仅登记，不手工放行任何端口。

### 任务3：离线分发一个Redis原镜像

**Files:** 本机`.amp/in/pro106-x2/redis-7.4.10-amd64.tar`及SHA清单；pro106 `/data/supplyhub-prod/packages/`同名文件，目录0700/文件0600。仅本机包和恢复材料，不上传到artifact。

- [x] 复核pro143原镜像ID/架构仍匹配第2节合同；本机受限目录中新文件不得覆盖。按ID导出流至本机，SSH退出非零则归档不得使用：

```bash
umask 077
mkdir -m 700 .amp/in/pro106-x2
ssh -o BatchMode=yes pro143 \
  'docker save sha256:c0a0a2a0551f7339f9509d1f9d80296b5486e2d86d1265ae29bec790f1ab4701' \
  > .amp/in/pro106-x2/redis-7.4.10-amd64.tar
shasum -a 256 .amp/in/pro106-x2/redis-7.4.10-amd64.tar
```

每个命令独立检查；不在pro143写归档，不启动/停止测试容器。归档SHA只能实际成功导出后产生，报告记录实际值，不能预填RepoDigest或Image ID冒充。

- [x] 用SCP传到pro106 packages新文件；目标sha256sum与本机相等后才`docker load -i`。核对导入后的完整Image ID及linux/amd64，再添加**本地**标签`supplyhub-prod/redis:7.4.10-x2`，不push。若目标已有同名镜像/容器/Compose项目，停止并核对归属，不覆盖。

本机传输命令及pro106导入命令分别为：

```bash
scp .amp/in/pro106-x2/redis-7.4.10-amd64.tar \
  pro106:/data/supplyhub-prod/packages/redis-7.4.10-amd64.tar
```

```bash
chmod 600 /data/supplyhub-prod/packages/redis-7.4.10-amd64.tar
sha256sum /data/supplyhub-prod/packages/redis-7.4.10-amd64.tar
# 必须先与本机SHA独立核对一致，再执行下面的导入和标签命令。
docker load -i /data/supplyhub-prod/packages/redis-7.4.10-amd64.tar
docker image inspect sha256:c0a0a2a0551f7339f9509d1f9d80296b5486e2d86d1265ae29bec790f1ab4701 \
  --format '{{.Id}} {{.Os}}/{{.Architecture}}'
docker tag sha256:c0a0a2a0551f7339f9509d1f9d80296b5486e2d86d1265ae29bec790f1ab4701 \
  supplyhub-prod/redis:7.4.10-x2
```

### 任务4：只生成Redis正式认证，建立受限副本

**Files:** pro106 secrets下`redis-password`、`redis.conf`；本机`.amp/in/pro106-x2/secrets/`恢复副本，目录0700/文件0600。不生成其他正式密钥。

- [x] 在pro106以Python secrets生成32字节随机值（64个十六进制字符），通过独占创建写入`redis-password`；原文件存在即停止。使用以下无凭证模板生成redis.conf，在最后追加requirepass及该值，**不打印、不传命令参数、不打开shell xtrace**：

```text
bind 127.0.0.1
protected-mode yes
port 6379
daemonize no
logfile ""
databases 16
dir /data
maxmemory 3221225472
maxmemory-policy noeviction
appendonly yes
appendfsync everysec
save ""
```

实际安全生成命令（已在pro106执行一次，禁止覆盖或重新生成）：

```bash
python3 - <<'PY'
import os
import secrets
from pathlib import Path

os.umask(0o077)
directory = Path('/data/supplyhub-prod/secrets')
password_path = directory / 'redis-password'
config_path = directory / 'redis.conf'
assert not password_path.exists() and not config_path.exists(), '发现既有材料，停止'
password = secrets.token_hex(32)
config = '''bind 127.0.0.1
protected-mode yes
port 6379
daemonize no
logfile ""
databases 16
dir /data
maxmemory 3221225472
maxmemory-policy noeviction
appendonly yes
appendfsync everysec
save ""
'''
with password_path.open('x') as stream:
    stream.write(password + '\n')
with config_path.open('x') as stream:
    stream.write(config + 'requirepass ' + password + '\n')
os.chown(config_path, 999, 999)
print('Redis认证材料已生成，未显示内容')
PY
```

redis-password为root:root/0600；redis.conf为999:999/0600，以便指定UID的Redis进程读取；上层secrets仍root:root/0700。只挂载redis.conf单文件，不挂载整个secrets目录。AOF重写的内部RDB前导不等于开启定时RDB快照，本单不禁用Redis正常AOF重写机制。

- [x] 用SCP取上述两文件到本机受限恢复目录，目标chmod0600；用脚本内部逐字节核对，只输出相等/不等，不输出内容或认证串。保管责任为用户，不删除唯一副本，不经artifact传递。生成/复制失败不启动Redis，不自行生成第二套覆盖。

```bash
umask 077
mkdir -m 700 .amp/in/pro106-x2/secrets
scp pro106:/data/supplyhub-prod/secrets/redis-password .amp/in/pro106-x2/secrets/
scp pro106:/data/supplyhub-prod/secrets/redis.conf .amp/in/pro106-x2/secrets/
chmod 600 .amp/in/pro106-x2/secrets/redis-password .amp/in/pro106-x2/secrets/redis.conf
python3 - <<'PY'
import subprocess
from pathlib import Path

for name in ('redis-password', 'redis.conf'):
    local = Path('.amp/in/pro106-x2/secrets', name).read_bytes()
    remote = subprocess.check_output([
        'ssh', '-o', 'BatchMode=yes', 'pro106',
        'cat /data/supplyhub-prod/secrets/' + name,
    ])
    assert local == remote, '恢复副本不一致，停止'
print('两份恢复文件逐字节一致，未显示内容')
PY
```

这里cat输出仅由本机Python子进程捕获比较，不直接作为交互工具调用或写入报告。

### 任务5：启动Redis与最小网络边界

**Files:** `/data/supplyhub-prod/compose/redis.yaml`，root:root/0600；data目录999:999/0750。只改本次新建目录的所有权，不递归chown其他生产路径。

- [x] 创建以下完整Compose内容，先`docker compose ... config --quiet`验证；此文件不含密码：

```yaml
name: supplyhub-prod
services:
  redis:
    image: supplyhub-prod/redis:7.4.10-x2
    pull_policy: never
    container_name: supplyhub-prod-redis
    network_mode: host
    user: "999:999"
    command: ["redis-server", "/run/secrets/redis.conf"]
    restart: unless-stopped
    stop_grace_period: 30s
    mem_limit: 5g
    volumes:
      - /data/supplyhub-prod/redis/data:/data
      - /data/supplyhub-prod/secrets/redis.conf:/run/secrets/redis.conf:ro
    logging:
      driver: json-file
      options:
        max-size: "10m"
        max-file: "3"
```

- [x] 确认6379仍无监听、目标ID匹配后，仅将新建redis/data目录chown为999:999，再执行`docker compose -f /data/supplyhub-prod/compose/redis.yaml up -d --no-deps --pull never redis`。只创建一个Redis，不启动五应用。Redis host网络是本单明确提出的实现细节，C1“仅loopback访问”语义不变；不使用旧Docker版本的bridge端口发布来作为隔离依据。

- [x] `ss -lntp`仅见127.0.0.1:6379，无0.0.0.0/::/172.19.64.106:6379；Docker inspect核对host网络、Memory=5368709120、只读配置挂载、实际Image ID。loopback监听不等于云侧或未来五服务已隔离；本次不宣称这些未测试边界通过。

### 任务6：授权内的最小验收与正常重启

- [x] 未认证PING须返回NOAUTH；认证从redis-password经stdin注入容器内短生命周期redis-cli环境，不使用`-a`、密码命令参数或永久容器env。以下写法示例执行DB7认证PING，不把认证串输出到日志：

```bash
docker exec -i supplyhub-prod-redis sh -c \
  'IFS= read -r REDISCLI_AUTH; export REDISCLI_AUTH; exec redis-cli -h 127.0.0.1 -n 7 PING' \
  < /data/supplyhub-prod/secrets/redis-password
```

- [x] 同一安全注入方式分别在DB7/8/15验收PING；只查询CONFIG GET中的databases、maxmemory、maxmemory-policy、appendonly、appendfsync、save及INFO persistence，**不查询requirepass或输出完整配置**。预期16、3221225472、noeviction、yes、everysec和空save；TIME可返回服务器时间。

- [x] 本单仅允许探针键`__pro106_x2_probe__:redis:20261109`，值`x2-persistence-check`：先确认DB7/8/15均不存在；仅DB7执行`SET 键 值 NX EX 600`且必须返回OK。DB8/15检查同名键仍不存在；DB7执行只读Lua `return redis.call('GET', KEYS[1])`与TIME，核对值和时间。不得FLUSHDB/FLUSHALL、改业务键或重置任何编号。

- [x] 确认INFO persistence写入状态ok，留至少2秒持久化间隔后，只对本次容器执行一次`docker restart --time 30 supplyhub-prod-redis`。恢复后DB7值一致、DB8/15仍无该键，参数未漂移；仅DB7 DEL该唯一键，返回1，确认不存在。若先前失败或TTL已过，记录未通过，不伪造重启验证成功、不改过期时间重放探针；后续重新验收另记。

这是**正常重启**检验，不是掉电、kill -9或AOF损坏恢复证明；不声称everysec零丢失。全实例共享内存/故障/持久化，DB不是安全边界；无自动RDB和定期异机备份，受限密码副本也不是Redis数据备份。

## 4. 停止、止损和结果记录

- 盘身份/签名/挂载变化、同名资源出现、软件或镜像漂移、签名失败、配置读不到、Redis异常监听、AOF错误或验收失败：停止后续，保留诊断，报告实际完成位置。仅允许停止本次新建Redis容器止损；不删除数据、不自动修系统参数/权限/安全组，不强行继续。
- 格式化不可回退；Docker安装也不通过自动卸载“恢复”。fstab备份只支持审阅差异，发现挂载有问题不把恢复fstab当作恢复数据。发生半完成时列实际状态再确认修复动作，不从头重跑整单。
- 本阶段不改vm.overcommit_memory、THP、内核网络参数或宿主防火墙；如实记录Redis相关警告，若妨碍AOF/验收则停止并提出精确差异，不临时调参。
- 实测证据写入`docs/集成测试.md`：设备序列/UUID、RPM版本/事务、DockerRootDir、镜像ID/归档SHA、目录权限（无秘密）、容器限额/监听、认证结果、三个DB、正常重启和精确清理结果。未执行的项标NOT_RUN，不因PING成功就勾选全部G2。
- X2已实际执行，Redis正式材料及受限副本已生成；其余正式密钥未生成，X3—X8未执行。文档未提交、未推送。

## 5. X2实际执行结果（2026-11-09—10）

**授权：** 在执行单、不可逆格式化及Redis密码提前/探针/正常重启范围展示后，用户回复“请按顺序执行”。仅按X2解释，不扩展到X3—X8。磁盘和软件操作主机记录为11月9日21:06—21:09，镜像重新导出、导入和Redis验收记录为11月10日09:04—09:15（均+08:00）；不声称期间连续执行或已查明首次传输中断原因。

| 步骤 | 实测结果 |
| --- | --- |
| 1 数据盘 | PASS；序列号/171798691840字节及无签名前置复核后，仅格式化nvme1n1一次；ext4标签supplyhub-prod，UUID `697dbe40-4e81-42ab-9451-8cf73eb4f476`，/data读写挂载；fstab核验无错误/警告，原副本0600保留。系统盘未改，宿主未重启 |
| 2 Docker | PASS；5个新RPM，无升级/删除：docker及docker-client 24.0.9-9.alnx4、Compose2.26.1-1.alnx4、containerd1.7.34-2.alnx4、runc1.2.8-1.alnx4。data-root精确匹配，overlay2；Docker enabled/active，containerd active。安装后未自启，配置完成后才启动 |
| 3 原镜像分发 | PASS；成功归档116066304字节，SHA-256 `2c3755ea0d74e23bbbfde814db03c82db70144c008722435bf838c37fcfc00ea`，本机/目标相等，归档config哈希、目标Image ID及linux/amd64均匹配冻结值；本地专用tag建立，无仓库推送/拉取 |
| 4 Redis材料 | PASS；仅生成Redis认证，pro106和本机恢复文件逐字节一致；目录0700/文件0600，配置属999:999，其余属root；不含于Git/共享产物。其他OAuth/供应链正式密钥未生成 |
| 5 Redis部署 | PASS；唯一容器supplyhub-prod-redis，host网络、仅127.0.0.1:6379，5GiB硬上限、实际Image ID正确，数据卷在/data；配置只读挂载。除SSH外，containerd另有loopback监听127.0.0.1:32999，无Docker远程TCP监听；不把该运行时监听误算公网业务端口 |
| 6 探针及正常重启 | PASS；11月10日09:14:21—09:14:27，NOAUTH、DB7/8/15 PONG、参数全等、Lua/TIME、NX/TTL/DB隔离、正常重启后的同值与参数保持、精确DEL均通过。三个DB最终DBSIZE=0，AOF写入/最近重写状态ok、pending fsync=0；日志确认从AOF读回，非崩溃恢复验证 |

**失败与处置：**

1. 首次导出仅36765696字节，工具不再追踪且本机/源端无进程、无完成SHA；没有传入/导入该残包。未确认中断根因。保留大小/状态记录，采用同一原镜像、SSH压缩及保活重新导出成功；SCP也启用传输压缩，最终归档字节与哈希正常，不改变镜像内容。仅删除本次失败残包，成功包受限保留。
2. 首次验收脚本错误地将`redis-cli --json INFO persistence`的实际verbatim文本当JSON解析，09:13:09在写探针之前失败；只读复现确认输出以`# Persistence`开始且DB7为空。只修正验收脚本对INFO文本的解析，未改Redis配置/跳过断言；09:14:21完整重跑通过，探针只写一次、Redis只正常重启一次。

**首次部署时发现的告警与追加审批：** 当时宿主`vm.overcommit_memory=0`，Redis启动真实输出Memory overcommit警告。正常重启和AOF写入通过不证明后台fork/AOF重写在各种内存压力下可靠；首次执行依约未调参、未触发BGREWRITEAOF。只读检查未在/etc/sysctl.conf、/etc/sysctl.d/*.conf、/usr/lib/sysctl.d/*.conf检出显式赋值，拟用90-supplyhub-redis.conf不存在。因此单独申请仅新建该单参数文件并以sysctl -w调整运行值，不重启、不应用其他参数；该值影响宿主所有进程，不是Redis内存上限或零故障保证。用户随后批准，执行结果见§6，取代此前待审批状态。

**证据：** 本机`.amp/in/pro106-x2/`中disk-execution、packages-preview/install、docker-setup、redis-image-import、redis-start、redis-verification-initial/final、final-host-verification日志及归档SHA；正式材料只在该目录的secrets受限子目录和pro106指定目录。RDS、Nacos、ELK、OSS、五应用及前端均无本次变更；G2中超出X2的端到端网络/依赖验证不勾选为整体通过。

## 6. 内核参数补充调整（2026-11-10，PASS）

用户对“仅将vm.overcommit_memory设为1并持久化”的明确申请回复“批准”。09:35:54（+08:00）只读复核主机newProd202611/root、运行值0、专用文件不存在、常用配置路径无显式赋值；Redis运行中，记录容器身份、启动时间及重启次数。

09:36:35仅新建`/etc/sysctl.d/90-supplyhub-redis.conf`，内容一行`vm.overcommit_memory = 1`，root:root/0644；仅执行`sysctl -w vm.overcommit_memory=1`。运行值、持久文件逐字内容与权限断言全部通过；主机boot ID、Redis容器ID/启动时间/重启次数与调整前相等，Redis仍running。证据为本机受限目录`redis-overcommit-adjustment.log`。

没有执行sysctl --system、重启主机/Redis、BGREWRITEAOF、额外键写入或其他内核参数变更；X3—X8仍未执行。只证明批准参数已即时生效、持久化声明已写入；未通过宿主重启验证开机加载，也不宣称历史警告日志被清除或后台重写/内存压力验证已通过。
