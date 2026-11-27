# 商户容量等待真实Timer双引擎验收计划

> 执行：使用executing-plans在当前Dev-1031串行推进。基线b1648741，后端干净；实际前端有无关分销商品筛选未提交变更，保持不动。

**目标：** 补齐既有容量等待合同从真实扫描/抢占/工作池到仁跃HTTP和Timer审计的自动化证据。
**设计：** `docs/superpowers/specs/2026-10-18-single-step-merchant-quota-design.md`§8.2。不扩大为OS进程、持续容量、实机登录或供应商放行。
**技术：** JDK21、MySQL8.4/Testcontainers、两个Spring容器/连接池、生产TimerEngine/ClaimService、MockWebServer、Awaitility。

## 文件与执行步骤

唯一测试修改：`aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/border/fulfillment/RenyueSingleStepIntegrationTest.java`。不复制既有HTTP/配置/受理夹具，不改生产Timer类。

- [x] 扩展测试专用Timer配置：导入生产TimerEngineLifecycle/TimerClaimService，默认enabled=false并提供50ms扫描/批1/池4/15s租约5s续租参数。测试准备任务后显式启动，try/finally停引擎后才关容器/HTTP。
- [x] 新增速率等待测试：分阶段受理5个不同手机号原单，首单实际HTTP后额度饱和；引擎A自动完成首个等待，引擎B消费下一阶段任务取得执行审计；随后两引擎共同完成余下两单等待。断言workerId至少2、每任务成功审计、全部一次CREATE/无QUERY、预留保持、等待关闭、无死信/残留执行。
- [x] 新增重启迟到回调测试：QUERY等并发时持久任务，销毁重开等待方；可信原始回调一次结算后启动两引擎自动消费遗留容量任务，断言无新外呼/代次/扣款及真实审计。
- [x] 运行新增场景，夹具/编译错误单列修复；现有实现直接通过只记补充验收。隔离进程用显式禁用引擎参数形成反例，2项均Awaitility超时（XML计为Errors=2，不伪称Failures=2），任务仍未完成，不改生产实现制造RED。首轮属性绑定覆盖默认禁用、次轮提前受理单被真实频控唤醒正常消费均为夹具错误，已分别修正。正常定向31架构+2新增退出0。
- [x] 定向回归新增+既有仁跃17项、TimerOutboxInboxIntegrationTest、DatabasePersistentTimerIntegrationTest、主架构/额度策略及完整供应链单测/架构。22:45最终verify退出0、13分40秒：252类2505项单测/架构、6类55项集成/契约（仁跃19/额度11/容量15/管理4/Timer1/持久Timer5），失败/错误/跳过均0；按实际日志类、计数和mtime窗口保全XML/summary至`.amp/in/artifacts/merchant-quota-timer-reports/`。
- [x] 在docs/集成测试.md记录真实命令、计数、反例/正常结果、报告和边界，C-04第20～22/24继续PARTIAL；不自动提交/推送。无独立子代理工具，已逐文件自审；最终仅两处注释补链接，不改变已验证的可执行源码。

```bash
export JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
  -Psupply-chain-integration -Dtest=SupplyChainModuleArchitectureTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  '-Dit.test=RenyueSingleStepIntegrationTest#realTimer*' -Dfailsafe.failIfNoSpecifiedTests=true verify
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
  -Psupply-chain-integration \
  '-Dtest=com.aifuli.module.supplychain.**.*Test,!**.*IntegrationTest,!**.*ContractTest' \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=RenyueSingleStepIntegrationTest,TimerOutboxInboxIntegrationTest,DatabasePersistentTimerIntegrationTest,SingleStepCapacityIntegrationTest,MerchantQuotaIntegrationTest,MerchantQuotaAdminContractTest \
  -Dfailsafe.failIfNoSpecifiedTests=true verify
```
