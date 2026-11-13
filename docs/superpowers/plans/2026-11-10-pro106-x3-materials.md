# pro106 X3正式材料与迁移包上机执行单

> 最新状态：用户对本单回复“批准”，X3已于2026-11-10 10:03—10:07（+08:00）按executing-plans执行并校验通过。仅生成指定材料、建立恢复副本并传9文件，结果见§6；X4—X8未获本次授权、未执行。下文申请范围作为批准边界保留。

**目标：** 在pro106生成正式密钥并建立本机受限恢复副本，将已冻结的迁移包白名单传入独立受限目录，供后续另批的初始化使用。

**架构：** 复用X2已有目录及Redis认证；新增材料与原Redis文件分开管理，不覆盖、不轮换。只上机保存，不执行SQL、不发布Nacos、不启动应用。

**技术栈：** SSH、Python3 secrets/Base64、SHA-256、现有迁移SQL；后续数据库执行仍采用参数绑定。

## 1. 申请范围与明确排除

申请用户批准：在批准后的当前维护窗口，按第3节顺序执行A—E。生产操作仅包括新建指定目录/文件和受限传输；RDS只读复核，不写入。

| 对象 | 本项申请动作 |
| --- | --- |
| pro106 `/data/supplyhub-prod/secrets/x3/` | 新建root:root/0700目录；独占创建下述5个密钥文件和1个版本文件，全部0600 |
| 本机 `.amp/in/pro106-x3/secrets/` | 新建0700目录，保存上述6文件的0600恢复副本；由用户保管，不上传artifact、不进Git |
| pro106 `/data/supplyhub-prod/packages/migration-20261109/` | 新建root:root/0700目录，仅接收第2节9个批准文件，全部0600，并逐文件核验SHA |
| 本机 `.amp/in/pro106-x3/` | 受限保存文件白名单、校验及执行结果；普通报告仅记录数量、状态和迁移SQL哈希，不记录密钥值或其哈希 |

**不包括：** 执行01—06、修改RDS对象、导入OSS配置或访问bucket、发布Nacos、导出/传输五应用镜像、启动应用、修改Redis或其密码、开频控READY/后台任务、修改ELK、域名/Nginx/前端。遇失败不自动删除生产材料或重新生成。

### 1.1 正式材料契约

| 文件名 | 生成要求 | 后续消费契约（X6另审） |
| --- | --- | --- |
| `oauth-default-secret` | 独立随机32字节，编码为64字符十六进制字符串 | X4由Python数据库驱动绑定05的唯一`%s`，不做字符串替换、不生成带密钥SQL |
| `project-auth-master-key` | 独立随机32字节，标准Base64 | `aifuli.supply-chain.auth.master-key`；Nacos草稿显式引用`${SUPPLYHUB_AUTH_MASTER_KEY}`，值来自受限进程环境 |
| `envelope-key-base64` | 独立随机32字节，标准Base64 | `aifuli.supply-chain.security.envelope-key-base64`显式引用`${SUPPLYHUB_ENVELOPE_KEY_BASE64}` |
| `fingerprint-key-base64` | 独立随机32字节，标准Base64 | `aifuli.supply-chain.security.fingerprint-key-base64`显式引用`${SUPPLYHUB_FINGERPRINT_KEY_BASE64}` |
| `recharge-frequency-identity-key` | 独立随机32字节，标准Base64 | 必须是进程环境变量`AIFULI_SUPPLY_CHAIN_RECHARGE_FREQUENCY_IDENTITY_KEY`；配置引用保持`env:AIFULI_SUPPLY_CHAIN_RECHARGE_FREQUENCY_IDENTITY_KEY`，不能用普通Nacos值替代System.getenv |
| `envelope-key-version` | 非密钥文本`prod-v1`，与本批envelope对应 | `aifuli.supply-chain.security.key-version`，X6显式配置；本项不发布 |

上述环境名是本执行单拟定的**显式占位符契约**，不依赖含连字符属性的环境变量自动绑定。X3只存单值文件，不创建应用env文件；X6再审批实际注入方式及最终解析值核验。四个供应链密钥相互独立，OAuth也不与其共用随机原文。

**其他密钥边界：** Redis使用X2已有材料，不读取到报告、不生成第二份认证。system现有API加密和MyBatis encryptor配置不是本批新密钥；本轮不更改其值或开关。API过滤器还会响应加密请求头，不能凭system控制器未使用注解就断言客户端不依赖；相关配置及客户端兼容性由X6审阅，未审完不首启。不新增Jasypt材料，不借准备材料批准外部能力。

## 2. 冻结迁移包：仅9文件

源目录为本机`.amp/in/pro106-migration/`。保留2026-11-09 15:06:44的获批快照，不重新提取全库、不扩大选集。迁移数据含原admin BCrypt等，受限保存；不输出行内容。

| 文件 | SHA-256 |
| --- | --- |
| `01-base-schema.sql` | `99ada998b69d0647c06048534974edcadb3d324f29ae3941a816da6679f50f41` |
| `02-identity.sql` | `7475046734ca2be0ce67b9a51c6ced918c3a2e29df961651226b01f5625a130b` |
| `03-menus.sql` | `4b8f94c17c756e0db24a306541ada98b39223f678f051524ed3e482e7e3f7da1` |
| `04-dictionaries.sql` | `fdb39ea24fd1cbb5d50c1932ca8daab979ce37a3976beae62e562f524544aee3` |
| `05-default-client.sql` | `a0f19095f78a729a65f3a0e7baebafced21b21177c114baf1740c92e845c4f2f` |
| `06-post-system-dictionary-state.sql` | `38485cd0bf6af503ecf6362ae6fd8706a111bc6b0795662de9b6ade4c58a436a` |
| `checks.sql` | `b6de23463b9938232335f76bd5865654771a906cdf693d1587ca6c42bea5a687` |
| `manifest.md` | `708d1a810bc58d3b7790a20d9f0a28474139f4f705bd6a665c4ca17f42328b53` |
| `expected.md` | `847b917c0be511fc65f85b98596e8639209eb71b440fc794b8df65a4b7016fb1` |

**禁止整目录递归上传。** 原始快照、选集JSON、日志、OSS配置、演练配置和其他用户记录均不在这9文件内。OSS仍仅本机原受限文件保存，另审X4参数化落库。

`manifest.md`保留原演练上下文及本地system JAR哈希，不改写为已获生产批准；生产system运行JAR哈希应取X1报告，不能混用。该清单不包含Liquibase历史表数据。

`checks.sql`只有8条局部身份/字典/客户端查询；`expected.md`是简短预期，不是完整生产校验器。两者均不得独立作为放行依据。完整逐字段、结构、changeset集合校验与逐步失败停止执行器属于X4执行单，另审后才运行；X3不声称“包可无人值守投产”。

## 3. 批准后执行顺序与检查点

### A. 执行前只读复核

- [x] 确认用户明确批准本单X3及当前执行窗口，记录起止时间。X2的批准不替代X3批准。
- [x] 本机先检查`git check-ignore .amp/in/pro106-migration/manifest.md`命中；核对源目录0700/9文件0600、文件为常规文件且非符号链接、全部SHA与第2节逐项一致。
- [x] `ssh -o BatchMode=yes pro106`只读复核hostname=`newProd202611`、私网172.19.64.106、`/data` UUID=`697dbe40-4e81-42ab-9451-8cf73eb4f476`、现有secrets/packages均root/0700，Redis保持原唯一容器。不打印现有秘密内容。
- [x] 经pro106 SSH隧道使用既有凭证，按获准VPC非TLS只读连接指定RDS；显式只读事务核对MySQL8.0.36、当前库`supply-chain-prod`，统计表/视图、例程、事件及触发器均0后rollback。不用旧X1的零对象快照代替本次检查。
- [x] 核对本机X3路径及两个pro106新目录尚不存在。任何已存在路径、非空目标库或身份/挂载/包漂移均停止，不覆盖、不自动修复。

### B. 新建独立目录并生成材料

- [x] pro106仅新建`/data/supplyhub-prod/secrets/x3/`及`/data/supplyhub-prod/packages/migration-20261109/`，root:root/0700；本机仅新建`.amp/in/pro106-x3/`及其secrets子目录0700。不使用递归chmod/chown影响既有目录。
- [x] 通过SSH标准输入在pro106运行以下Python正文。脚本仅在本项批准后执行，不将输出重定向到公开日志，不启用shell xtrace。每个文件独占创建；任一步失败即停止，保留部分材料并报告，不重跑生成段。

```python
import base64
import os
import secrets
from pathlib import Path

os.umask(0o077)
root = Path('/data/supplyhub-prod/secrets/x3')
names = (
    'oauth-default-secret', 'project-auth-master-key',
    'envelope-key-base64', 'fingerprint-key-base64',
    'recharge-frequency-identity-key', 'envelope-key-version',
)
assert root.is_dir() and not root.is_symlink()
assert root.stat().st_uid == 0 and root.stat().st_mode & 0o777 == 0o700
assert not any(root.iterdir())
raw = [secrets.token_bytes(32) for _ in range(5)]
assert len(set(raw)) == 5
values = [raw[0].hex()] + [base64.b64encode(v).decode('ascii') for v in raw[1:]]
values.append('prod-v1')
for name, value in zip(names, values):
    fd = os.open(root / name, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, 'w', encoding='ascii') as out:
        out.write(value + '\n')
        out.flush()
        os.fsync(out.fileno())
assert {p.name for p in root.iterdir()} == set(names)
for name, value in zip(names, values):
    p = root / name
    assert p.is_file() and not p.is_symlink()
    assert p.stat().st_uid == 0 and p.stat().st_mode & 0o777 == 0o600
    assert p.read_text(encoding='ascii') == value + '\n'
assert len(bytes.fromhex(values[0])) == 32
assert all(len(base64.b64decode(v, validate=True)) == 32 for v in values[1:5])
print('PASS: 5 independent secrets and 1 version file; no values emitted')
```

### C. 建立本机恢复副本

- [x] 仅下载B的6个明确文件到本机新secrets目录，文件0600；不下载整个远端secrets目录，不重复复制Redis材料。
- [x] 在受限Python进程内逐文件比较远端原文与本机副本，仅输出相等/不等判定，不输出值或哈希；再验证5份密钥长度、Base64/hex格式、独立性及版本值，远端/本机权限符合要求。
- 停止规则：任一副本不一致停止后续传包，不覆盖远端重新生成。报告对应文件名及状态，由用户决定处置；本次未触发，恢复副本仍由用户保管。

### D. 迁移包上机并核验

- [x] 仅按第2节9文件名单逐个传到指定空目录；以umask077/新建方式落盘，不上传原目录或通配符匹配额外文件。每条传输单独检查退出码，失败即停。
- [x] 远端逐项核对文件名集合恰好9项、常规文件/非符号链接、root:root/0600、每项SHA与第2节一致。本机再次核对源SHA，确保传输期间未变化。
- [x] 只读解析05，确认仍是参数模板且只有一个`%s`；不调用数据库execute、不把新secret内嵌到文件或命令行。所有SQL此时均保持未执行。

### E. 无副作用收尾

- [x] 再次只读确认RDS对象数仍0并rollback；确认Redis容器身份/启动时间/重启次数未变，五应用未创建/启动，未发布Nacos/ELK。
- [x] 报告6份材料/副本校验及9文件包校验结果、审批/执行时间、失败和未执行项；仅普通证据进入本文、主审批单、`docs/集成测试.md`和artifact，原始受限文件不上传。
- [x] 完成本项后停在X4/X6详细审批前；不得接着建表、导入、启动或发布配置。

## 4. 失败、恢复与后续执行边界

目标已有数据或同名材料时，生成新密钥可能与既有密文不匹配，因此停止并单独确认，不把新文件当轮换操作。传输中断时先核对远端实际存在文件/哈希，不能盲目覆盖或删除重来。不得清空目标库、删除已有材料、修改历史changeset或重置Redis。

本项没有数据库写入，不能称已建立RDS恢复点；用户已豁免云侧恢复与网络证据，不再索取，也不承诺已证明恢复能力。若需删除本项正式材料或恢复副本，另获用户批准；不自动清理。

后续X4需展示分步DDL/DML执行器及完整断言，顺序为01—05→system19条→暂停system→06→供应链73条；05使用`cursor.execute(sql, (secret,))`，不直接mysql重定向。X6需先审配置/制品离线分发及串行首启，X4/X6共同获批后才能写库首启。OSS落库另审参数化行，X5共享ELK另审，不随本单执行。

## 5. 审批前准备记录（2026-11-10，当时未执行X3）

本地只读复核9文件SHA、0700/0600权限及05参数模板；读取供应链源码配置契约，并在SHA与X1候选一致的本地供应链JAR中核对配置字段常量。未运行应用或数据库迁移；这不是最终配置注入或生产联合验收。

审批前仅新增/更新普通执行文档，当时未生成上述5个正式密钥、创建pro106 X3目录或传包，未写RDS、发布Nacos/ELK或启动应用。此为历史准备状态，实际执行以§6及第3节已核对项目为准。文档未提交、未推送。

## 6. X3实际执行结果（2026-11-10，PASS）

**授权与窗口：** 用户在本单范围展示后回复“批准”；只授权X3。10:03:11开始pro106前置检查，10:03:53完成RDS只读前检；10:04:43—10:04:44生成一次正式材料；10:05:30完成恢复副本校验；逐文件上传并复核后于10:07:46完成最终RDS/材料/主机检查。以上均为+08:00。

| 验收项 | 实际结果 |
| --- | --- |
| 前置与目标 | hostname、root身份、私网IP及/data UUID与批准值一致；两个远端X3路径及本机X3路径在操作前均不存在；9源文件哈希/权限一致 |
| 正式材料 | pro106受限x3目录实际生成OAuth新secret、4个独立供应链密钥及prod-v1版本文件；5份原始随机材料均32字节且互异，hex/Base64及换行格式通过；仅生成一次，无覆盖或轮换 |
| 恢复副本 | 本机secrets恰好6文件；独立重新读取远端后逐文件与本机比较完全相等，最终复核再确认相等；本机目录0700/文件0600、属当前用户；远端root:root/0700及0600 |
| 迁移包 | 9个文件逐个独占创建，无整目录上传；最终文件名集合精确一致，每项SHA等于§2冻结值；源文件复核仍未变；远端root:root/目录0700/文件0600 |
| 05边界 | 远端05仍仅1个%s参数；未内嵌新密钥、未执行SQL；局部checks.sql也未执行 |
| RDS | 前后均经pro106以VPC非TLS、MySQL8.0.36、+08:00、只读事务核验；目标supply-chain-prod的表/视图、例程、事件、触发器四类计数全0，均rollback |
| 主机与容器 | 宿主boot ID未变；唯一容器仍为原Redis，ID/启动时间/重启次数均不变，重启次数0；五应用容器不存在；未改Redis配置或认证 |

**执行与留存方式：** 生成阶段使用第3节Python正文，经SSH标准输入运行；传输逐文件校验源哈希、通过SSH标准输入送入远端Python，O_EXCL/0600写入并fsync后复核，检查每次退出码。恢复副本在受限Python内存中比较，不将材料回显到对话、命令参数或日志。不保存临时执行脚本，仅保存批准材料和受限证据；本轮无失败或重试。

**证据：** 本机`.amp/in/pro106-x3/`目录0700；`generation.log`、`backup-verification.json`、`package-transfer.log`、`final-verification.json`均0600，仅记录无密钥的状态、迁移文件哈希、时间及边界。秘密原文只在pro106批准目录和本机secrets恢复副本中保留，不上传artifact，不记录秘密哈希。

**停止位置与限制：** X3完成后已停止。X4—X8未获本次授权、未执行；未写RDS或导入OSS、未访问bucket、未发布Nacos/ELK、未创建/启动应用或修改域名/Nginx/前端。未进行应用配置注入、Liquibase、真实登录或功能验收，不以本次材料校验声称五后端已经部署。后续先整理X4/X6精确执行单供审批；本轮不运行应用构建/测试，不提交、推送文档。
