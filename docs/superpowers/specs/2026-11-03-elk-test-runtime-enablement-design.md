# pro143 测试环境 ELK 运行配置启用与验收设计

> 日期：2026-11-03
>
> 状态：用户已批准并完成五服务配置启用、逐服务重启、真实HTTP/Feign与ES入库验收；Kibana服务及数据视图API核验通过，浏览器人工界面未验。
>
> 依据：[全系统日志规范](2026-10-04-logging-standardization-spec.md) §5、§6、§10；[ELK 集成设计](2026-10-04-elk-logging-integration-design.md)；`docs/集成测试.md` §8.12。

## 1. 目标与范围

这是“先验证运行状态，再补字段契约、统一编号及后台入口、完善容量告警”的第一步。目标是在当前已运行的五个独立服务中启用既有 Logback → Logstash → ES 采集能力，取得真实 HTTP 和现有 Feign 分支的关联证据。

只修改 pro143 的 `aifuli-supplyhub-test` 命名空间、`test` 分组中五份指定 Nacos 配置，不更换运行镜像、不修改业务表、不启动未运行进程。`movie-server` 仍按既有决定暂不接入；`aifuli-server`、`taobao-flash-channel` 未运行，不能计入实机验收。member 的 WUSHENG 两个专用报文 logger 继续只写本地文件。

## 2. 只读排查结果

本地代码基线为 `08cba148`。远端平台快照于 2026-11-02 10:36 UTC 取得；HTTP 验证于 2026-11-03 03:07 UTC 执行。

| 应用 / 容器 | 当前镜像标签 | profile | 运行 JAR 的共享 ELK 配置 | 对应 Nacos 配置 |
| --- | --- | --- | --- | --- |
| gateway-server / supplyhub-gateway | 4a9cb954-amd64 | test | 已具备，默认关闭 | gateway-server-test.yaml |
| system-server / supplyhub-system | 664a1e16-amd64 | test | 已具备，默认关闭 | system-server-test.yaml |
| infra-server / supplyhub-infra | 508c8fa2-amd64 | test | 已具备，默认关闭 | infra-server-test.yaml |
| member-server / supplyhub-member | 4a9cb954-amd64 | test | 已具备，默认关闭 | member-server-test.yaml |
| supply-chain-server / supply-chain-server-test | d00572e5-amd64 | test | 已具备，默认关闭 | supply-chain-server-test.yaml |

五个容器均为 host 网络。已核对运行 JAR 的根 Logback、monitor 内共享片段、打包 application 配置、容器指定日志环境变量/JVM 属性，以及实际 Nacos 配置：dev 明确启用，但 test 的配置来源均未提供 ELK 开关与端点。共享片段默认 `enabled=false`，因此当前 test 部署未启用采集。未通过 Actuator 读取到最终 Environment：相关路径返回业务 404/401，不能将其 HTTP 200 当作健康或配置读取成功。

平台侧证据：

- Kibana available；Logstash main 累计 in/out 均为 6，ES 输出 successes=6，队列为空。
- `app-logs-*` 仅两条 2026-10-04 样例，最新时间 `2026-10-04T04:41:01Z`，近 24 小时为 0 条。
- 两个样例索引均 green、ILM managed、hot/complete。整个 ES 集群 yellow，有一个未分配分片；未证明其属于应用日志索引，不在本变更中改其它索引副本。
- 两次并发匿名只读商品查询均被正常拒绝（HTTP200 / 业务401），响应各只有一个入站 trace-id。两个编号均出现在网关及供应链本地日志 MDC 位置，ES 按编号检索为 0。这里只证明真实鉴权拒绝路径，未触发 Feign，不当作成功业务或完整并发隔离验收。

证据仅保存选定日志属性、制品/配置 SHA-256、事件计数和编号；未输出凭据或原始业务报文。本地证据目录 `.amp/in/artifacts/elk-runtime-20261103/` 被 Git 忽略。

## 3. 方案选择与具体配置

比较两个可行方案：

1. **Nacos 配置补齐（采用）**：沿用每个服务已有的显式配置导入，保留现有容器定义；五个服务使用相同片段。需要修改五份配置并重启现有容器，以验证启动期 Logback 实际生效。
2. **容器环境变量**：同样能开启，但四服务 Compose 与供应链独立容器需要分别处理并重建容器，变更面更大，本轮不采用。

不将测试地址写入公共默认值，也不重新构建五个应用镜像。配置片段位于 `script/deploy/elk/test-runtime-enablement.yaml`，仅向上述五份测试配置的末尾追加一个 YAML 文档：

```yaml
---
aifuli:
  logging:
    elk:
      enabled: true
      host: 127.0.0.1
      port: 50000
```

`127.0.0.1` 仅适用于本次已确认的同机 host 网络容器，连接宿主机发布的 Logstash TCP 50000 端口。不能复制到 bridge 网络或其它宿主机。索引、encoder、业务日志和安全规则均沿用现状；不会因此获得尚未实现的目标结构化字段。

## 4. 发布前门禁与并发保护

远端变更前必须取得批准。执行时重新核验以下内容，不用本次历史快照代替发布前检查：

1. 固定目标为 pro143、命名空间 `aifuli-supplyhub-test`、分组 `test` 和上表五个 dataId；若地址、网络模式、profile 或镜像漂移，停止并重新核对。
2. 重新读取五份原始 Nacos 配置及 SHA-256；与本次证据不同即重新审阅差异。原文含凭据，备份仅留远端受限目录（目录0700、文件0600），不复制到仓库或输出。
3. 检查配置没有重复的启用片段或已存在的 ELK 配置；已存在则停止，禁止盲目追加覆盖。生成原文加片段后的内容，验证原始字节前缀不变、多文档 YAML 可解析、最终只有指定三个日志属性改变。
4. 先使用独立回环接收端验证既有根 Logback 配置；该结果不代替真实 Logstash/ES 验收。现有自动化覆盖七进程的 dev/local 四组合，test 的实际生效必须在本轮部署后另验。
5. 发布使用 Nacos MD5 CAS（若当前服务端支持）；若 CAS 不受支持则停止，不降级为无保护的覆盖写入。实际服务端为2.5.1，v1发布接口从HTTP Header `casMd5`读取比较值，不能放在表单中。该版本的CAS冲突返回HTTP500及`Cas publish fail, server md5 may have changed.`，不能把任意500当成CAS通过。先以原文和错误MD5验证该明确冲突语义且原文未变，再用原文MD5提交候选。每次写入前比较备份摘要，写入后重新 GET 核对内容及摘要。

Nacos发布后的读缓存可能短暂返回旧值。发布成功后最多轮询10秒等待候选全文可见，轮询期间仅允许原文或候选两种值；出现第三种内容即按并发修改停止。超时不视为通过，按服务端实际状态执行回退。恢复原文同样验证缓存收敛，不能以单次即时GET判定写入失败或回退成功。

## 5. 分批执行、验证和停止条件

每个服务单独执行“备份 → CAS 更新 → 重启原容器 → 验证”，顺序为 system、infra、member、supply-chain、gateway。不重启 ELK，不并发重启五个服务。单个服务失败时停止后续步骤，先回退该服务；此前成功服务的状态逐个记录，不宣称整体完成。

每个服务验证：

- 容器保持原镜像；实际进程启动完成，Docker 状态恢复，应用接口无新增启动故障。不能以 `/actuator/health` 的 HTTP200 业务404作为通过。
- 无共享片段解析错误、Appender 初始化失败或持续连接失败；ES 出现实际应用名的新事件，事件时间接近本次启动时间。启动事件可无 traceId。
- 未混入其它环境，member 专用报文路由保持原配置。观察日志增量与 ES 写入错误；本次不承诺高负载容量或零丢失。

五个服务基础入库通过后，再执行：

1. 两个不同编号的并发只读请求和一个不传编号的请求：响应单值编号、网关/服务本地 MDC、ES 顶层 traceId 一致，按编号分别检索。该样例只验证观测窗口，不代替全量并发压测。
2. 使用正常授权的管理身份调用 `/admin-api/supply-chain/products/skus/pricing/preview`，由真实 `previewPlatform` 调用已显式注册的 system 字典 Feign。请求只做试算，不保存价格、不创建订单、不调用供应商。执行前从当前接口读取合法请求与测试 SKU，核对部署制品契约及只读事务；登录令牌仅在受限进程内使用，完成后正常注销。未取得所需身份或前置数据时标记 NOT_RUN，不通过直接写 Redis、绕过权限或 JVM 注入伪造 HTTP/RPC 证据。
3. 分别核对网关、供应链、system 的本地日志及 ES 顶层 traceId。仅出现同名编号或直接发送 JSON 日志不能算真实 Feign 通过；须保存请求对应的业务动作和下游处理证据。若现有 INFO 日志不能证明某个边界，记录证据缺口，不全局开启 FULL 报文日志。
4. 记录 Kibana 数据视图可用及时间范围，按实际应用名检索。ES 检索通过不替代浏览器人工界面验收。

## 6. 回退

对本轮修改的每份配置，先核对当前内容摘要仍等于本轮发布后的摘要，使用 CAS 恢复对应的受限备份，再单独重启其原容器。若内容被他人修改，停止，不能覆盖并发变更。核对采集恢复原关闭状态、服务健康及原业务接口行为；不删除已有日志索引，不清理历史日志，不回滚业务数据。

## 7. 完成定义及下一步

只有五个服务真实入库、指定 HTTP/RPC 样例、单值编号和错误检查均取得证据，才标记本阶段完成。配置更新、容器重启、HTTP业务成功、ES检索、浏览器验收分别记录；未执行项保留 NOT_RUN。

阶段完成后再细化结构化字段编码与 mapping 迁移设计，不直接将现有动态 mapping 改成不兼容类型。平台编号协议及后台统一入口、访问取消结果、容量和告警分别按后续阶段推进。

## 8. 2026-11-03 已批准实施结果

用户明确同意本方案后执行。最终按system→infra→member→supply-chain→gateway于08:55～08:56 UTC依次完成启用和重启；五个服务均保持原镜像、恢复healthy，均取得本次启动产生的真实`env=test`事件。受限原文备份位于pro143的`/data/elk/change-backups/20261103-runtime-enablement`，目录0700、五个原配置文件0600；备份未复制至本地。

**实施中的修正与回退。** 首次辅助脚本将CAS值放入表单，原文重发被接受但内容未变，流程在发布候选前停止。核对Nacos 2.5.1源码后改用Header，并确认该版本以HTTP500和明确CAS冲突正文拒绝错误MD5。首次候选发布后即时GET尚未看到新内容，脚本按保守流程恢复system原配置并重启；随后新增最多10秒的原文/候选双值收敛校验，候选约0.5秒后可见，最终五服务发布均完成。没有跳过CAS或使用无保护覆盖继续发布。

**真实链路。** 两次并发匿名只读查询及一次无入站编号查询均返回预期业务401、单值响应编号，网关/供应链本地MDC及ES顶层编号一致。正常admin登录后，读取`SKU_016_001`现有默认定价，仅调用只读试算，返回业务0、1项结果；前后`currentVersionId/versionNo/publishedAt`一致。traceId=`253fc28a6a3344be9c741beff2106306`在ES命中9条，覆盖gateway、supply-chain、system及访问日志持久化调用涉及的infra；其中system字典RPC入口/完成2条、供应链税率字典成功1条，构成真实Feign处理证据。正常logout成功，无令牌文件、业务价格保存或供应商调用。

**平台收尾。** 09:10 UTC快照中新索引全部green且ILM managed/hot/complete：gateway77、system120、infra98、member86、supply-chain272条，共653条。Logstash累计输入/输出659、ES写入成功659、内存队列0；本次时间范围内未发现Logback/Logstash logger的ERROR事件。该错误计数仅代表设施日志查询范围，不替代故障压测或无损承诺。Kibana available，已有`app-logs-*`视图时间字段为`@timestamp`；未执行浏览器人工界面验收。

本轮只发布运行配置，未修改Java或共享encoder/mapping、未改业务库、未部署新镜像。前序28组根配置回归结果继续按其受测范围引用，本轮没有重跑供应链全量门禁。完整命令、状态转换、错误及回退过程、HTTP/ES摘要与散列清单保存于Git忽略的`.amp/in/artifacts/elk-runtime-20261103/`，联调记录见`docs/集成测试.md`的本次执行小节。
