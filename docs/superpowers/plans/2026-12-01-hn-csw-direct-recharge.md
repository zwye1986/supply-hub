# 湖南畅思维话费直充独立接入实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. 以下均为尚未执行的工作。

**Goal:** 中台以自己的商户身份完成单份手机号直充；一次创建，后续只核原单；每笔采购方预留最多结算一次。

**Architecture:** 湖南适配器拥有请求、签名、解析和协议事实；现有单步 Runner、Inbox、Case 与资金服务拥有恢复和终态。湖南查无策略和 JSON ACK 独立，不改变旧协议行为。

**Tech Stack:** Java 21、Spring Boot、Jackson、OkHttp、MyBatis Plus、Liquibase/MySQL、JUnit 5、MockWebServer、MockMvc；管理端现有 Vue 3/TypeScript 限额页面。

[详细设计](../specs/2026-12-01-hn-csw-direct-recharge-design.md)是实现合同，[联调清单](../../集成测试.md#湖南畅思维独立话费直充)是现场证据入口。执行时先写能区分错误实现的测试、看到预期失败，再实现并运行同一测试。不得因测试缺依赖而降低门禁。计划不授权代码提交、共享库/配置写入、部署或真实外呼。

---

## 文件与执行顺序

以下简写相对于仓库根：`S=aifuli-module-supply-chain/aifuli-module-supply-chain-server`，`J=S/src/main/java/com/aifuli/module/supplychain`，`T=S/src/test/java/com/aifuli/module/supplychain`，`R=S/src/main/resources`，`B=J/border/fulfillment`。未注明新增的类均为已有落点。前端 `WEB=/Users/mac/codespace/supplychainhubweb`，不在本仓创建同名页面。

T1 协议取证先行；离线实现不依赖真实商户。T2 原单恢复和 T3 额度不依赖彼此；T4 在二者之后接入业务执行，T5 接回调，T6 跑联合门禁。T7 是第 3 周的有条件现场验收，不是本地任务的自动续步。

### T1 · 固定协议向量与生产准入条件

- [ ] 业务/运营按设计 §1 核五款商品，逐行留中台 SKU、`agt_pdt_id`、项目、供价依据和可售范围；区分沙箱与正式商户，不能用 A36 或卡管样例填空。指定一款首验，其余列出待扩容原因。
- [ ] 对接人按设计 §3、§5 向湖南索取：24 位单号约束、下午时间戳及完整字段签名样例、前三个接口真实前缀、查询终态与发起原单的绑定证明、首次拒单/充值失败是否绝无交付、通知重投约定、金额单位/精度/扣费点、限频和测试号码授权。记录来源、版本和未决项，不在 Git 附真实密钥、签名、手机号。
- [ ] 新增 `J/supplieradapter/hncsw/HnCswProtocol.java` 及 `T/supplieradapter/hncsw/HnCswProtocolTest.java`。先引用卡管 `JieRongClientTest.signingFixture` 的合成输入与独立期望摘要；再测乱序、排除旧 sign/null/空串、保留空格/0/false、未编码的 `&/+`、带扩展字段通知篡改。将 PDF 码表逐项落实为 **CREATE、QUERY、CALLBACK 三组**断言，特别是 buy 的 1/2 不能触发成功/失败、query 的 0 不是成功、balance 的 0 是启用。
- [ ] 在协议类实现无 I/O 的构造与解析；价格/余额以十进制读字符串或数值，不经 double。解析 16 KiB 边界、重复键、尾随 JSON、缺码和未知码的反例；原始回包不进异常消息。离线向量通过只证明本地实现；未经湖南确认的终态保留观察，不产生零交付许可。

### T2 · 在旧单步策略旁增加湖南恢复策略

- [ ] 扩展 `T/border/fulfillment/SingleStepRecoveryIntegrationTest.java` 与 `T/border/fulfillment/application/singlestep/SingleStepCheckpointCodecTest.java`。同一未确认 CREATE 分别输入旧协议、湖南协议的三次 11；前者保留原有有条件关单，后者在 19:59 仍有预留、20:00/20:01 查回 11 才出现唯一人工 Case。另测 20:01 收到 3、已有外单号后收到 11、成功与第三次 11 竞争。
- [ ] 在 `B/domain/singlestep/SingleStepCheckpoint.java` 的 `RecoveryContract` 增加版本化策略码 `HN_CSW_LOOKUP_ONLY_V1`，沿用既有冻结结构和数据库时间，按协议与策略成对构造；`J/supplieradapter/metadata/PublishedConnectorConfigurationResolver.java` 原单解析不得从最新配置改算策略。若必须改变序列化结构，先在 `B/application/singlestep/SingleStepCheckpointCodec.java` 补显式版本读写，旧 V1 冻结、V2/V3 运行态密文与旧摘要向量仍须读回。
- [ ] 在 `B/application/singlestep/SingleStepFulfillmentLifecycle.java` 的当前代 QUERY 事实分支、`B/application/SupplierOrderLifecycle.java` 的资金资格判定落下同一冻结策略语义。执行次序：先保留已有成功保护和终态冲突判定；湖南 11 保留观察，未满 20 分钟 `defer`，到界 `manual`；旧策略才可按原阈值进入 `notFoundClosure`。绝不重置 `businessSendPossibleAt` 或创建新 CREATE。
- [ ] 跑 T2 回归；核对订单状态、Case、下一 Timer、预留剩余金额和 RELEASE 账本行，而非只断言返回枚举。篡改策略码/供给版本应拒绝原单执行；旧协议的合成冻结样本在新版本仍按旧规则推进。

### T3 · 打通真实商户限额的数据库、后端和页面

- [ ] 扩展 `T/border/fulfillment/MerchantQuotaIntegrationTest.java`：在旧结构建现有平台配置后升级，验证原记录/速率/并发不变；湖南商户现在可以配置，未识别的平台仍拒绝。相同 `agt_id` 的两个湖南连接器共享额度；不同平台同字符串不混桶；零配置不取得外呼资格。
- [ ] 在 `R/db/changelog/releases/1.0.0/` 新增 `078-hn-csw-merchant-quota.sql` 并在同目录 `db.changelog-1.0.0.yaml` **末尾**登记（若合入前编号已占则顺延）。扩展已有 CHECK，不修改历史 069，不插入商户或默认额度。目标变更：

  ```sql
  ALTER TABLE sc_supplier_merchant_quota
    DROP CHECK ck_sc_merchant_quota_platform,
    ADD CONSTRAINT ck_sc_merchant_quota_platform
      CHECK (platform_code IN ('RENYUE','QNM','SZ_CARD','HN_CSW'));
  ```

- [ ] 在 `J/tradecore/supply/domain/MerchantQuotaPlatform.java` 将新协议映射到 `HN_CSW`。在 `WEB/src/api/supplier/merchant-quota/index.ts` 扩展 `MERCHANT_QUOTA_PLATFORMS`；`WEB/src/views/supplier/merchant-quota/index.vue` 的筛选和新建共用此列表，不另写枚举。运行 `pnpm ts:check`、`pnpm build:local`，用渲染页面验证两处选择器；不要写共享库。升级验证包含重复启动不重跑迁移；已有湖南行时不能直接回退三值约束。

### T4 · 装配元数据、冻结版本并只发送一次

- [ ] 新增 `J/supplieradapter/metadata/HnCswRechargeV1Metadata.java`、`J/supplieradapter/hncsw/HnCswSupplierAdapter.java`、`R/supply-chain/adapter-schemas/hn-csw-recharge-v1-{connector,offer,extra}.schema.json`，测试 `T/supplieradapter/hncsw/HnCswSupplierAdapterContractTest.java`。按设计 §2 声明封闭映射、单槽、独立平台和湖南恢复策略；固定供价 CNY 整分，Offer 允许数量 1，实际受理限单份。草稿、发布和原单解析均不能追加“码→退款”的自由映射。
- [ ] 在 `B/application/FulfillmentAcceptanceLifecycle.java` 为湖南生成并验证实际版本的回调 URL；与 `J/tradecore/supply/application/ConnectorValidationService.java` 共用同一路径约束。受理事务内冻结、缺域名或版本不符回滚，不回落旧路径。新版本轮换需新槽，旧槽保留原状态和版本直到在途结束。复用 `B/application/FulfillmentOperationTicketFactory.java` 的 `createForSingleStep`，用已解析的 `secretKey`；不引入另一份全局配置。
- [ ] Adapter 只认湖南类型，基于 `OperationTicket` 构造 CREATE/QUERY，按冻结目标和基址发送。`SingleStepHttpCallFactory`、`SupplierEndpointPolicy` 分别负责一次性传输与最终地址复核。回环服务器检查 `/huafei/buy` 与 `/huafei/query/order`、中文/前导零产品号、丢回包及 3xx/503 后实际 buy 次数不超过一。余额只在授权诊断使用同一协议构造和解析；单测/回环验 `/huafei/query/balance`，不得由 Runner 逐单查询或注册业务下单入口。
- [ ] 接 `J/infrastructure/audit/SupplierCallEvidenceService.java` 现有调用凭据（调用 ID/归属，不是密钥）；出站前持久化调用身份，终态只记录安全元数据。业务 JSON 含签名的请求不采原文，以不可用原因区分未采与空正文；禁止把日志或摘要当作成功充值证据。审计终态回写失败不驱动再次购买。
- [ ] 新增 `J/infrastructure/configuration/HnCswFulfillmentConfiguration.java`，默认不注册湖南生产 Metadata；启用时验证唯一适配器、Timer、Outbox 调度、额度、回调处理链完整。按现有 Offer 准入白名单显式发布，不因 Bean 存在而开放流量；证明停新供给后原单仍能读取退役版本。不要将别的供应商设计稿中尚未落地的类当运行时依赖。

### T5 · 接收签名通知并返回正确 ACK

- [ ] 新增 `J/supplieradapter/hncsw/HnCswCallbackParser.java` 与 `J/interfaceapi/callback/HnCswCallbackController.java`；在 `B/application/singlestep/SingleStepCallbackApplicationService.java` 复用版本+原单号定位和冻结票据。限定 JSON POST，32 位小写签名按约定验完整字段；在聚合锁外解析，校验已知 `trade_sn`，绝不把 URL 上的版本 ID 当认证。参考 `T/border/fulfillment/SingleStepCallbackIntegrationTest.java` 搭 MockMvc 和隔离库。
- [ ] 调整 `B/application/singlestep/SingleStepFulfillmentLifecycle.java` 的 `applyCallback` 及 `SingleStepCallbackInbox.java` 调用点，使湖南入口得到可区分提交成功、同事实重复和拒绝的结果。对相反终态、人工或资金冲突持久化非成功判定，重复同包仍不回成功；不要在同一事务内抛错导致冲突记录回滚。既有仁跃 Controller 不改变返回码或纯文本协议。
- [ ] 只在提交完成或同终态已确认时回 `200 application/json {"code":0}`；超限/坏 JSON/验签失败/状态冲突/回写失败均不得回该正文。验证重复通知时间戳或签名更新仍归属同一业务事实；外单号冲突不覆盖原值。先收到回调、后收到 buy 受理不能降级终态。
- [ ] 配套 `J/infrastructure/security/SupplyChainSecurityConfiguration.java`、`aifuli-gateway/src/main/resources/application.yaml` 和 `script/deploy/supplyhub-test/nginx/supplyhubtest.qihaofu.cn.conf` 的精确路由；新增 `HnCswCallbackRouteContractTest` 和 `script/test/test_hn_csw_callback_nginx.py`。确认湖南 POST 原样转发，GET、多段路径和错误前缀不命中，仁跃 POST 不回归；不执行远端 reload。

### T6 · 第 2 周离线验收与回归

- [ ] 新增 `T/border/fulfillment/HnCswSingleStepIntegrationTest.java`，用已有 `SingleStepFrozenConfigurationIntegrationTest` 夹具、真实 MySQL、可控数据库时钟、回环 HTTP 跑公共受理/Runner/回调；不可用 mock 调用次数替代数据库状态。两种崩溃窗口都验证：marker 后网络前可为 **0** 次 buy，远端已收回包丢失为 **1** 次；重启/MQ 重送后均只查原 `billno`。
- [ ] 同一采购方预留 1000 分、冻结供价 884 分的独立预期：可信成功仅提交 1000 一次；合规实报 900 分为 MISMATCH，不改采购结算；无实报为 PENDING。已取得零交付条件的失败只释放 1000 一次，其余失败、11、未知不释放。用签名成功/失败并发、反向迟到、Inbox/资金/Outbox 回写故障验证稳定终态和重投 ACK。
- [ ] 先跑定向红/绿，再跑供应链门禁。以下从仓库根执行，JDK 21、可用 Docker/隔离 MySQL；对依赖外部 JDBC 参数的存量测试仅指向独占可丢弃库，不运行写死旧工作目录的全量脚本。括号里的测试名均是本计划实施后的类。

  ```bash
  S=aifuli-module-supply-chain/aifuli-module-supply-chain-server
  mvn -pl "$S" -am -Dtest=HnCswProtocolTest,SingleStepCheckpointCodecTest,SupplyChainModuleArchitectureTest -Dsurefire.failIfNoSpecifiedTests=false test
  mvn -pl "$S" -am -Psupply-chain-integration -Dit.test=HnCswSupplierAdapterContractTest,HnCswFrozenSupplyIntegrationTest,HnCswSingleStepIntegrationTest,HnCswCallbackIntegrationTest,SingleStepRecoveryIntegrationTest,SingleStepCallbackIntegrationTest,MerchantQuotaIntegrationTest,RenyueSingleStepIntegrationTest verify
  mvn -pl "$S" -am -Psupply-chain-integration verify
  mvn -pl aifuli-gateway -am -Dtest=HnCswCallbackRouteContractTest,RenyueCallbackRouteContractTest,SupplierCredentialAccessLogTest -Dsurefire.failIfNoSpecifiedTests=false test
  python3 -m unittest discover -s script/test -p 'test_*callback_nginx.py'
  ```

- [ ] 核对 Surefire/Failsafe 报告实际运行的类、失败与跳过数，分别记录供应链单测/架构、协议契约、真实库迁移/资金及直接受影响的网关/前端检查。单个 `BUILD SUCCESS` 或 Docker 不可用导致的跳过不算通过。按[一期门禁 §17](../specs/2026-08-07-supply-chain-phase1-detailed-design.md#17-测试与发版门禁)和[联调清单](../../集成测试.md#湖南畅思维独立话费直充)登记证据。

本地执行结果见[联调记录](../../集成测试.md#2026-12-01-本地验证记录)。JDK 21 已通过服务端 Surefire、湖南定向隔离 MySQL、网关及 Nginx 检查；未跑全部 Failsafe 组合，前端类型检查仍受基线诊断阻塞。本次不以离线结果替代 T7；供应商金额和可信零交付口径仍待确认，不开启相应资金自动化。

### T7 · 第 3 周按授权验一款，不批量启用

- [ ] 测试与运营核授权环境、实际前缀、独立商户与凭据版本、公网 POST、白名单、额度、商品供价、测试号码、扣费范围。先只读验签/余额；不满足 T1 终态证据门禁，不开放真实新单。
- [ ] 只对一个商户、一款已批准商品、单在途执行。核 `billno/agt_sn` 与已知 `trade_sn`、到账凭证、湖南交易明细、中台订单及采购预留账本；核回调丢失可查回、失败零交付、重复通知不二次动账。不以累计余额差或“网关 200”替代。
- [ ] 演练停新单后旧单可查可收回调；先核清在途及差异，再退役旧凭据和恢复组件。验收只登记实测商品；没有授权或证据不足则记录缺口及责任方，不把第 3 周目标标成上线结果。
