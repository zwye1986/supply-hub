# 禅道164商品详情供应商补齐实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 商品详情返回与管理列表同口径的SKU合作供应商，不改变已有供应价。

**Architecture:** 在 `ProductCatalogQueryService` 内共用批量供应商投影，详情 `SkuDetail` 增加 `List<SupplierSimpleInfo> suppliers`。查询未退役Offer、过滤正常供应商，空关联返回空列表；无需新增接口、SQL、前端或迁移。

**Tech Stack:** Java21、Spring Boot、MyBatis Plus、JUnit5、MockMvc、Testcontainers MySQL8.4、Liquibase。

设计依据：`docs/superpowers/specs/2026-09-11-supply-chain-product-center-design.md` §4.1.2。当前目录已为 `dev-1103-bugs` 隔离worktree，本轮不提交、推送或部署。

## Task 1：设计与真实回归先行

- [x] 更新商品中心设计 §4.1.2，明确暂停Offer仍展示、非正常供应商和退役Offer不展示、空数组、SKU隔离及只读兼容。
- [x] 在 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/tradecore/catalog/ProductCenterIntegrationTest.java` 扩展真实HTTP回归，夹具包含同SPU三个SKU：第一个关联两个正常供应商（上架/暂停Offer）及非正常/退役干扰项，第二个仅关联另一正常供应商，第三个无关联。断言JSON供应商编码/名称与独立预期、空数组、有效供应价8700分及其它SKU空价；并对照列表、不含SKU的详情。
- [x] 对未修改实现运行 `ProductCenterIntegrationTest#detailReturnsOnlyNormalCooperativeSuppliersPerSku`，因缺少 `suppliers` 字段断言失败（Errors=0），证据 `.amp/in/bug164-red.log`。

## Task 2：最小实现及契约兼容

- [x] 修改 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/tradecore/catalog/application/ProductCatalogQueryService.java`：新增批量投影 `Map<Long, List<SupplierSimpleInfo>> suppliersBySkuIds(List<Long> skuIds)`，复用原列表查询/过滤过程，退役状态改用已有 `OfferStatus.RETIRED.getCode()`。空SKU及无供应商直接返回空Map，按Offer遍历顺序按SKU归组，不新增排序或去重规则。
- [x] 原列表供应商加载/逐行组装改为读取共享投影；详情同批加载后以 `getOrDefault(sku.getId(), List.of())` 填充新增字段，保留现有价格解析与顺序。
- [x] 更新 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/interfaceapi/admin/ProductCenterContractTest.java` 两个直接构造 `SkuDetail` 的夹具传入空列表，现有OpenAPI契约补充供应商数组类型和元素字段检查；保留原图片别名和字典码验证。
- [x] 重跑同一真实HTTP回归确认转绿，再执行整组商品中心及列表查询回归。定向67项通过，证据 `.amp/in/bug164-green-final.log`。

## Task 3：门禁与交付记录

- [x] 使用以下命令运行供应链单元/架构与相关集成/契约测试：API127、server2489、集成/契约34，合计2650项通过，失败/错误/跳过均0；不运行其它模块单元测试。证据 `.amp/in/bug164-final.log`。

```bash
JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home \
mvn -o -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
  -Psupply-chain-integration \
  '-Dtest=com.aifuli.module.supplychain.**.*Test,!**/*IntegrationTest,!**/*ContractTest' \
  '-Dit.test=ProductCenterIntegrationTest,ProductCenterContractTest' \
  -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false verify
```

- [x] 检查 `git diff --check` 与最终差异，把真实红绿结果、覆盖范围、未部署事实及后续公网/浏览器验收步骤追加到 `docs/集成测试.md`，不覆写先前只读环境复验记录。真实详情组件隔离夹具浏览器DOM与截图检查通过，前端无源码修改。
- [ ] 经授权部署后才能将前述6个SPU/12个SKU的列表/详情供应商集合一致、供应价不变及页面实际展示标记为运行环境验收通过；当前交付仅本地实现与自动化验证。
