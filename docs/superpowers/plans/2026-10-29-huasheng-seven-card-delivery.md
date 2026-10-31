# 华昇七种卡型交付 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** 按已确认设计补齐七型完整交付及加密卡型诊断，保持旧资产和资金语义。

**Architecture:** 扩展现有codec统一映射/校验，TAKE与CALLBACK共用；附加凭证由受保护supplierPayload导出，两个授权出口复用StoredCard投影。前端独立修改既有映射和详情组件，与后端按可选字段契约并行。

**Tech Stack:** Java21、Spring/MyBatis、JUnit5、Testcontainers MySQL8.4、Vue3、TypeScript、现有Node测试及浏览器预览。

## 任务1：七型资产映射与入口

- [x] 扩展HuashengType201AssetCodecTest：203独立三字段、301/302链接、303三凭证、304两凭证；运行旧实现确认新增型被拒绝。保留201/202非法字段、三态、指纹测试。
- [x] 修改HuashengType201AssetCodec.toFact/canonicalPayload/readStoredPayload/fingerprintInput：按设计七型switch，StoredCard增加supplierCardType/checkCode/urlPass，旧201/202字节及指纹不变。
- [x] 修改HuashengOperationExecutor与HuashengCallbackParser：七种已解析类型共用codec，仍限制单张及严格必需字段；更新已有契约/回调测试中旧白名单断言。

## 任务2：类型诊断与两个授权出口

- [x] 扩展HuashengStepFact不可变cardTypes，旧构造为空；TAKE及成功CALLBACK填数字列表，SupplierOrderLifecycle结果证据追加cardTypes。
- [x] ProjectStandardOrderAssetRespDTO和OrderViewQueryService.CardInfo追加三个可选字段，从已验证StoredCard投影；不暴露supplierPayload或日志凭证。
- [x] 在HuashengSettlementIntegrationTest等既有测试走真实执行器/生命周期/加密保存，再授权解码和管理详情；核对七型必需值及资金一次，回调/旧资产/查询恢复及诊断兼容。

## 任务3：前端完整展示（独立文件并行）

- [x] 修改前先扩展现有API映射和组件测试，确认附加值丢失的断言失败。
- [x] 扩展types.ts、asset-valid-time.ts和ExclusiveOrderInfo.vue，保留旧类型，按卡型准确标签和附加凭证，不自动打开链接或重复显示同一验证码。
- [x] 运行定向/全量Node测试、定向格式/静态检查、类型检查和test构建；用真实组件预览渲染代表七型及长链接，检查截图。

## 任务4：综合验证与记录

- [x] 定向红绿：保留原七型资产/parser/查询/诊断失败日志；续接时先确认91项中7个CALLBACK诊断失败，再修复并以`JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home mvn -o -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Dtest='HuashengType201AssetCodecTest,HuashengCallbackParserTest,HuashengAssetQueryContractTest,HuashengOperationExecutorContractTest,HuashengSettlementIntegrationTest#executorTakeWithoutPriceMergesTrustedCheckpointAndCommitsRealLedger' -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false test`验证91项全通过，见`.amp/in/seven-card-resumed-focused.log`。
- [x] 综合：相同命令将test替换为`com.aifuli.module.supplychain.**.*Test,!**/*IntegrationTest,!**/*ContractTest`，it.test覆盖`Huasheng*ContractTest,Huasheng*IntegrationTest,FulfillmentCaseIntegrationTest,OrderView*IntegrationTest,OrderView*ContractTest,ProjectStandard*IntegrationTest,ProjectStandard*ContractTest`，并检查实际执行数量。
- [x] 检查后端/前端最终diff，记录docs/集成测试.md红绿、门禁、渲染及边界；清理本次临时工具，不提交/推送/发布，不重试真实订单。

## 最终验收

续接Amp线程`T-01a1859f-753e-715c-b56f-81384a818cc5`后完成：后端127+2487+240=2854项全通过（`.amp/in/seven-card-resumed-verify.log`），前端31项、定向静态检查及构建通过；全仓类型检查54条既有诊断与基线一致，不能标为全绿。五张实际组件预览截图已复核。详细红绿、命令、限制及实机待验步骤见`docs/集成测试.md`“华昇七种卡型完整交付与卡型诊断”章节。未提交、推送、部署或恢复历史订单。
