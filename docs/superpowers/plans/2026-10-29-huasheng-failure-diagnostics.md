# 华昇取卡失败诊断贯穿留存实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 保留安全失败细因和逐次通信摘要，使取卡结果未知可追溯，不改变恢复/资金决策。

**Architecture:** 扩展现有HuashengStepFact的可选安全枚举，由执行器投影、SupplierOrderLifecycle统一落库。复用sc_fulfillment_call_log和V1加密结果证据，不扩展HTTP、DDL或checkpoint。

**Tech Stack:** Java 21、JUnit 5、Mockito、MyBatis Plus、Testcontainers MySQL 8.4、AES-GCM。

**设计依据:** `docs/superpowers/specs/2026-10-13-huasheng-error-classification-and-failure-closure-design.md` §11。用户已授权按该方案先设计再实现；在当前工作区执行，不提交、推送或部署。

## 1. 回归先行

- [x] 扩展`aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/border/fulfillment/application/huashengflow/HuashengOperationExecutorContractTest.java`：用真实安全projector构造ENVELOPE_INVALID/DATA_MISSING等不同诊断，经公开execute断言步骤事实保留独立原因。覆盖HTTP/Transport/LocalFailure、受控异常、意外异常及资产拒绝；日志/结果不含恶意message哨兵。
- [x] 扩展同目录`HuashengSettlementIntegrationTest.java`：真实执行器→生命周期→MySQL查询stable_error_reason/http_status，按HS_RESULT_V1及原身份AAD解密证据。TOKEN和业务尝试使用不同状态/耗时/字节数，核对数组顺序和原值；再QUERY原单并确认旧TAKE行不变、仍按原规则恢复。使用该类而非mock结果落库服务的RecoveryIntegrationTest，以验证真实持久化入口。
- [x] 在未改实现时运行定向Failsafe，新增10项诊断/摘要断言失败、无编译错误，记录`.amp/in/huasheng-diagnostics-red.log`。使用已有Outcome错误码及数据库字段断言，无需反射新getter；实现后补充事实字段断言。

```bash
JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home \
mvn -o -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
 -Psupply-chain-integration '-Dtest=HuashengFlowPolicyTest' \
 -Dit.test=HuashengOperationExecutorContractTest,HuashengSettlementIntegrationTest \
 -DskipTests=false -DskipITs=false -Dsurefire.failIfNoSpecifiedTests=false \
 -Dfailsafe.failIfNoSpecifiedTests=false verify
```

## 2. 最小实现

- [x] `.../border/fulfillment/application/huashengflow/HuashengStepFact.java`：增加§11.2封闭FailureReason及可选failureReason/causeKind，保留旧构造语义。
- [x] 同目录`HuashengOperationExecutor.java`：安全reasonCode按同名枚举投影；资产卡数/卡型/转换分别分类；catch仅保留固定安全说明，不输出原message，不改rawErrorCode或成功/失败资格。
- [x] `.../border/fulfillment/application/SupplierOrderLifecycle.java`：设置stableErrorReason及最后实际观察的httpStatus；V1证据追加failureReason/causeKind和逐项显式白名单attempts，AAD和旧字段保持不变。
- [x] 重跑上一命令，46项全部PASS；未知状态仍无供应商业务码，不生成资产、不释放资金、不重下PLACE。日志`.amp/in/huasheng-diagnostics-green.log`。
- [x] 首次综合门禁发现flow不得依赖内部HuashengProtectedFailure（2484项中1项架构失败），先更新设计§11.2，再从现有projector提取安全类型分类入口；保留原架构规则和负控制，不增豁免。

## 3. 综合验证与交付

- [x] 运行供应链全部纯测/架构：API127、server2484全部通过；扩展Failsafe到全部Huasheng契约/集成及FulfillmentCaseIntegrationTest，197项中196通过、1项上下文启动错误，整体verify仍失败。HuashengFrozenConfigurationIntegrationTest缺ProductSupplyShelfService Bean，隔离原始HEAD复现，不修改该无关基线问题；详见联调文档及`.amp/in/huasheng-diagnostics-final.log`、`huasheng-diagnostics-baseline.log`。
- [x] 审阅diff，确认无DDL/HTTP/前端/状态机/资金改动；检查恶意message、卡值哨兵不进入日志及证据。保留原架构门禁及隐私回归。
- [x] 更新`docs/集成测试.md`记录RED/GREEN、实际计数与未部署边界。保留已有用户改动，清理隔离HEAD副本；最终明确本地修复不等于原单恢复。

## 4. 追加授权：修复冻结配置测试装配

- [x] 先补充设计§11.5；对照既有ConnectorPublicationIntegrationTest，补齐真实商品中心、发布器、Timer与身份账本依赖，不改生产代码或原测试断言。
- [x] HuashengFrozenConfigurationIntegrationTest原4项场景全部通过；日志`.amp/in/huasheng-frozen-fixture-green.log`。
- [x] 完整重跑第3节原命令，不排除失败类：API127、server单元/架构2484、Failsafe200，共2811项全通过，失败/错误/跳过均0，BUILD SUCCESS。日志`.amp/in/huasheng-frozen-fixture-final.log`；联调文档追加最终结果，保留原基线失败历史。
