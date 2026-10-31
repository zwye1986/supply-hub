# 仁跃直充正式元数据与发布约束准备设计

## 1. 状态与目标

**状态：用户已确认详细设计；2026-10-23本地准备实现及适用回归完成，未注册生产。** 用户已批准“只对接直充、先准备正式元数据和发布约束、暂不注册生产新路径”的切片边界及本稿；实施计划见`docs/superpowers/plans/2026-10-21-renyue-recharge-metadata-preparation-plan.md`。批准不等于供应商协议证据闭合，也不授权Git提交/推送、部署、共享数据库操作或远端测试。

基线HEAD为`b1648741`，工作树已有真实Timer双引擎验收测试/文档及官方文档审阅记录，全部保留，不重写、不混作本片新增实现。

目标：提供可独立验证、未来可显式装配的`RenyueRechargeV2Metadata`及封闭配置资源，用真实配置生命周期证明协议约束在验证、发布、运行时均生效；通过隔离容器测试证明生产默认没有该Metadata，故不能仅因代码存在开放仁跃供给。

权威上位设计：
- `docs/superpowers/specs/2026-10-15-renyue-qnm-szcard-detailed-design.md`§2.1、§2.2、§3.1、§5.1.3、§7.2。
- `docs/superpowers/specs/2026-10-21-renyue-official-document-audit.md`：用户指定最新官方文档核验及未解除的准入门禁。
- `docs/superpowers/specs/2026-08-07-supply-chain-phase1-detailed-design.md`§17：自动化门禁。

## 2. 方案选择及禁用边界

### 2.1 推荐：实现类不注册，隔离测试显式装配

沿用华昇Metadata类与配置装配分离的形式，但本片**不提供生产装配配置**。新增Metadata不加`@Component`、`@Configuration`或其它自动发现注解；不新增`@Bean`、自动配置导入、环境开关、配置种子或灰度白名单。

优点：直接复用现有Registry及配置校验钩子；证据未齐时不新增可误开的运行开关。限制：管理界面暂不显示仁跃类型，不能声称正式发布功能已交付；需要后续独立准入切片显式注册。

其它方案：
1. 增加默认false的条件装配：便于沙箱操作，但会引入新开关，并需证明所有发布/受理入口一致阻断。当前无必要，不采用。
2. 无条件注册，再依赖AdapterTypeAllowList阻断：现有白名单不是所有应用发布/解析入口的统一守卫，不能作为安全保证，不采用。

本片不实现跨供应商通用启动完整性检查，不改`CompositeOperationExecutor`选首个匹配项的旧行为。仁跃唯一执行器与回调消费链先以装配合同测试证明；未来注册时必须增加生产启动门禁，这是独立后续任务，不能由测试代替已上线校验。

### 2.2 生产禁用的实际含义

`RenyueSupplierAdapter`目前已有`@Component`，回调HTTP入口也已经存在；本片不声称将其关闭或删除。默认缺失Metadata使正常配置入口的`AdapterMetadataRegistry.require(RENYUE_RECHARGE_V2)`失败，技术目录无此类型；原单解析同样不能凭不存在的Metadata获得单步执行资格。

禁止把“默认未注册”解释为永远不可手工改库或任意注入Bean。隔离测试显式注册是测试行为，不提供生产启用参数，不写共享表。本片不增加新的回调解析器Registry；当前仁跃静态解析器与应用入口保持不变。

## 3. 元数据与配置合同

### 3.1 协议身份与能力

类位于`.../supplieradapter/metadata/RenyueRechargeV2Metadata.java`，实现现有`AdapterMetadata`，复用`RenyueSupplierAdapter.TYPE`，不复制字符串身份或新建供应商编码。

- 类型：`RENYUE_RECHARGE_V2`。
- 能力恰为`CREATE_RECHARGE / QUERY_ORDER / RECEIVE_CALLBACK`。
- 不声明`ISSUE_ASSET`、`QUERY_BALANCE`或重放能力。
- 默认画像：`QUERY_OR_CALLBACK / NONE / QUERY_ORDER / FORBIDDEN / SINGLE`，fulfillmentConfig为`{}`。
- `fulfillmentSteps()`为空，单步SEND由现有冻结合同显式选择，不以空步骤推断业务。
- `singleStepRecoveryContract()`返回现有`RecoveryContract.initial(600)`，其余HTTP/lease、180/600秒分支、三次NOT_FOUND风险策略、1000次预算、日历截止均复用已确认平台合同。它是可供未来装配的策略声明，不构成仁跃已许可全部恢复分支。
- 商户额度平台固定`MerchantQuotaPlatform.RENYUE`，与原值merchantAccount组成既有共享域；不增加默认额度。

首期受理仍仅`DIRECT_RECHARGE`、MOBILE、quantity=1，复用现有`createSingleStepOperation`约束。商品必须不依赖ExpandParams/短信/授权，商品白名单及正式Offer准入另验；Metadata能力不是白名单证明。本片不顺带改Offer发布服务或新增商品语义钩子。

### 3.2 凭据合同

`credentialBindingMode=CREDENTIAL_SET`，`credentialKeys`恰为`merchantKey/privateKey`。复用现有绑定守卫校验集归属、ACTIVE项完整集合、冻结身份与版本，拒绝单槽、缺项、重复/额外ACTIVE项及发布后身份漂移。

不在Metadata中解析密钥、不保存官方测试私钥；仅隔离协议测试使用合成材料。商户账号沿用公共校验和原值精确共享语义，不基于文档样例推断固定长度/纯数字格式，不trim/casefold或增加未经确认的格式规则。

### 3.3 三个封闭Schema

新增资源前缀`supply-chain/adapter-schemas/renyue-recharge-v2-`：
- `connector.schema.json`
- `offer.schema.json`
- `extra.schema.json`

版本为1，全部仅接受空JSON对象：`type=object / properties={} / additionalProperties=false`。不使用受限校验器不支持的`$ref`、`pattern`、`minimum`等关键字。`validateConnectorConfig`、`validateOfferConfig`既核版本也核空对象，`validateExtraConfig`核空对象；各入口不依赖单一层替其兜底。

公共baseUrl、merchantAccount、callbackPath、价格、SKU、超时和凭据引用仍由现有模型拥有；不在JSON重复身份或开放覆盖。拒绝ExpandParams、merchantKey、privateKey、SignSecret、TimeStamp、CallbackUrl、MobileNo及任意其它键，不允许字符串/数组/null冒充空对象。

本片不新增端点/路径发布钩子：生产地址白名单、精确回调路径与版本替换等未来装配验收仍需补齐，不能因空Schema通过就认为任意公共字段都符合仁跃正式准入。

## 4. 封闭状态与错误映射

### 4.1 七行模板

模板externalSubStatus全部为空字符串，阶段仍CREATE/QUERY/CALLBACK：

- CREATE `CodeRes=1000` → `ACCEPTED`，非终态。
- QUERY `RegState=01` → `ACCEPTED`，非终态。
- QUERY `RegState=02` → `SUCCEEDED`，终态。
- QUERY `RegState=03` → `RESULT_UNKNOWN`，非终态。
- QUERY `RegState=04` → `RESULT_UNKNOWN`，非终态。
- CALLBACK `RechargeStatus=2` → `SUCCEEDED`，终态。
- CALLBACK `RechargeStatus=3` → `RESULT_UNKNOWN`，非终态。

失败状态保留原协议观察FAILURE，但没有零交付依据，不声明REJECTED或允许释放；04保持人工核实语义。成功终态模板只是配置中可声明的协议事实，只有现有Adapter认证、原单绑定、证据及Lifecycle资格满足后才能提交原预留，不能凭一行映射动账。当前Runtime并非读取映射决定资金动作，本片不伪装成新规则引擎。

不把1018“查询单号有误”映射为可计数NOT_FOUND；不将1012重复号、鉴权错误、8017限流、8044/8049异常或自由文本映射为可信失败。CREATE短回执未认证CodeRes/外部单号的证据缺口仍保留，不因有1000模板扩张认证字段。

### 4.2 模板校验与生命周期

错误映射模板为空，错误表必须为空；`statusMappingAppendAllowed/errorMappingAppendAllowed`均false。中文`mappingDescription`明确“仅手机号单份直充、七行封闭模板、错误表为空、失败不等于可退款、不得配置补发/切供”。

`validateMappings(statuses, errors)`按七个协议元组精确匹配，拒绝缺失、多余、重复、null行/terminalFlag、错误phase/subStatus/factType/terminalFlag及非空错误表；不按输入顺序匹配。使用不变量常量/模板单一来源，不在不同调用点散落业务字面量。

模板钩子只负责协议内容，不擅自将id/priority/status/publishedAt作为协议元组。草稿/发布/退役生命周期继续由原配置服务及Resolver核对，防止把原单可读的RETIRED映射误拒绝。初始化顺序决定原有priority；配置摘要已有priority保护，本片不改优先级语义。

复用现有验证、发布、运行时调用钩子，不修改公共映射行为或华昇/QNM模板。测试必须覆盖验证后篡改不能发布、发布后篡改不能解析，拒绝时不留下新currentVersion/发布审计/Outbox。

## 5. 测试设计和实施范围

### 5.1 纯逻辑与装配合同

新增`RenyueRechargeV2MetadataTest`：
- 精确能力/画像/凭据键/恢复参数/额度平台。
- 三Schema真实加载，空对象V1接受，错版本/类型/null/额外键拒绝；额外参数通过Schema和显式方法均拒绝。
- 七行模板人工固定期望，不从被测mappingTemplates自动生成全部期望；所有tuple变异、重复/缺失/多余/空错误表及无追加能力。
- 把DAO审计字段改变但协议tuple不变作为可接受样例，证明未将协议校验与生命周期混淆。

新增`RenyueMetadataRegistrationContractTest`：
- 用真实包组件扫描的轻量Spring测试壳枚举`AdapterMetadata`定义，关闭无关外部基础设施，不触发MySQL/远端调用；默认RENYUE不存在，不仅检查有没有@Component。
- 测试配置显式提供一次Metadata后，现有Registry可查且目录只出现一次；同类型两份仍由现有Registry拒绝。
- 用现有Composite及真实仁跃Adapter证明该类型有且仅一个具体执行器；不将Composite本身算具体执行器，不测试其它适配器的唯一性合同。
- Registry包含该实例不代表开通生产；回调仍由现有应用入口/解析器，后续MySQL回归证明与该Metadata兼容。

### 5.2 真实MySQL配置生命周期

新增`RenyueMetadataIntegrationTest`，复用已有隔离库/配置服务夹具，测试专用@Configuration显式注入该Metadata；测试端点策略只允许loopback/虚拟域，不放松生产SSRF。通过公开配置应用入口创建/绑定/初始化/验证/发布，数据库读取只用于断言，篡改仅用于隔离故障注入。

覆盖：完整合法模板/凭据从草稿到发布和解析；禁止追加；验证前非法映射、验证后映射篡改拒发布且无发布副作用；发布后漂移拒解析；凭据缺项/额外项/身份版本漂移拒绝。以现有配置验证器实际返回合同为准，不把HTTP200当验证通过，也不绕过失败伪造VALIDATED状态。

复用仁跃既有19项HTTP/回调/Timer测试，新增至少一条隔离用真实Metadata替代TestMetadata的公开受理→真实loopback创建→form回调路径，核generation1、COMMIT1000恰一次、无RELEASE/补发。测试专用Registry仅该场景替换，不能因严格模板令旧夹具启动失败就全局关闭validateMappings或抹掉既有回归。

### 5.3 RED/GREEN与回归

先最小可编译接口壳再断言行为RED，编译/夹具失败单列；实现后同输入GREEN。对已有发布钩子的补充验收直接通过时记录为补验，不伪称新修复；必要反例仅在隔离测试进程取消目标校验，恢复后复验。

最终执行全部供应链单测/架构，以及新增元数据集成/装配合同、既有配置Schema/查询/管理契约、仁跃协议/HTTP/回调、共享额度/容量/原单恢复、华昇Metadata/配置直接相关回归。准确类名/命令在实施计划固定，逐类核XML及mtime、退出码，不累计历史报告；完整MySQL门禁未跑则明记未跑，两项到店创建/并发延期不变。

本片不新增日志、异常处理/线程池/追踪行为。新异常使用固定中文配置错误，不能附输入JSON、凭据或原始协议消息；若实施需要改日志/配置，先读日志规范并回到设计评审，不顺手调整共享进程配置。

## 6. 文件与前端影响

生产新增：一个无注册Metadata类、三个Schema资源。原则上不修改Registry、Composite、公共AdapterMetadata接口、数据库/历史changeSet、RPC/事务/缓存/安全配置或日志基础设施。

测试新增：元数据单测、注册合同、真实MySQL生命周期验收，按需要最小扩展既有仁跃集成夹具。重要类/方法中文注释链接本稿相应章节。

已只读核对实际前端`/Users/mac/codespace/supplychainhubweb`：适配器目录、凭据键候选、映射说明与追加能力均消费后端元数据。因本片不注册新类型，不改变HTTP DTO，不需新增前端页面或硬编码仁跃选项，不触碰前端无关修改。未来正式注册需独立验证凭据集表单和发布操作，不能据本片宣布前端正式接入完成。

文档：本稿、三家详细设计§2.1接续说明、实施计划、三家开发计划当前进度、`docs/集成测试.md`。仅本地修改，不自动Git提交。

## 7. 完成标准与后续门禁

本片完成须：无注册Metadata和资源通过单测；默认组件扫描无仁跃Metadata而显式隔离装配可用；真实生命周期证明封闭约束不被验证后/发布后漂移绕过；真实Metadata与原HTTP/回调资金路径兼容；适用回归、证据和文档对齐。

完成措辞仅为“仁跃直充元数据及发布约束本地准备完成”，**不能说仁跃正式准入闭环完成**。仍阻断：自洽CREATE/QUERY回执及比较规则、回调失败重投、异常补查/NOT_FOUND/可信零交付逐家合同、正式额度/SKU白名单、精确生产装配和启动检查、实机登录/网关/供应商沙箱及双OS进程/持续容量。

本地结果：新增无注册Metadata/三个Schema，4项纯合同先4失败/0错误后通过；7项真实MySQL配置生命周期、4项组件发现/注册合同及1项真实Metadata HTTP/回调兼容场景通过。最终2026-10-23 14:28 verify退出0、耗时26分59秒，253类2509项供应链单测/架构、14类189项集成/契约均无失败/错误/跳过；新XML逐类计数和mtime核验保全至`.amp/in/artifacts/renyue-metadata-reports/summary.json`。组件发现测试另以ArchUnit禁止其它生产类依赖该Metadata，防止@Bean/@Import绕过窄扫描测试壳；不声称完整生产容器已启动。实际命令和夹具排障见docs/集成测试.md末尾。

下一步：收齐供应商证据并另行设计生产装配/精确发布约束及启动完整性门禁；本片不自动开启。C-04第20～22及24保持PARTIAL，三家生产新路径继续关闭。
