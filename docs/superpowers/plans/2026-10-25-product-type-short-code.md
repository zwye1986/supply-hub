# 商品类型短编号实施计划

**目标：** 新增商品类型缺省生成 `PT_001`～`PT_999`，保留旧编码与手填契约。

**架构：** 复用 `ScopedBusinessCodeService` 的独立 PT 根作用域与 MySQL 事务占号，在现有 XML 中增加类型表候选查询。不修改数据库结构或前端实现。

**技术：** Java 21、Spring、MyBatis Plus、JUnit 5、Testcontainers MySQL 8.4。

## 1. 先建立回归

- [x] 新增 `tradecore/catalog/ProductTypeCodeIntegrationTest.java`，使用真实 `ProductTypeAdminService`、`SupplyChainDataSourceConfiguration` 与独立 MySQL 8.4，断言连续创建得到 `PT_001`、`PT_002`。
- [x] 运行 `mvn -o -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Psupply-chain-integration -Dtest=ProductTypeAdminServiceTest -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=ProductTypeCodeIntegrationTest -Dfailsafe.failIfNoSpecifiedTests=false verify`；确认因仍生成 ULID 失败。

## 2. 接入与边界验证

- [x] `infrastructure/identity/ScopedBusinessCodeService.java` 的 `Kind` 增加 `PT("PT", false, "商品类型")`；`mapper/businesscode/BusinessCodeExistingMapper.xml` 增加 `kind == 'PT'` 分支，查询 `SELECT type_code FROM sc_product_type WHERE type_code IN`。
- [x] `tradecore/catalog/application/ProductTypeAdminService.java` 将生成器依赖替换为 `ScopedBusinessCodeService`，缺省调用 `allocateRoot(ScopedBusinessCodeService.Kind.PT, null, command.operatorId()).code()`，手填分支不变；`interfaceapi/admin/ProductTypeAdminController.java` 更新自动编号描述及示例。
- [x] 调整 `ProductTypeAdminServiceTest` 与 `ProductTypeDisableContractTest` 的构造依赖；补齐缺省短码与手填兼容断言。
- [x] 同一集成测试覆盖历史长码、已归档短码冲突、归档不复用、重复名称回滚、外层回滚、容量上限与两个独立上下文并发创建；HTTP 契约覆盖未传/空白编码与历史路径。

## 3. 回归与交付

- [x] JDK 21 运行供应链服务单测（含架构）及本次受影响的集成/契约测试：`ProductTypeCodeIntegrationTest,ProductTypeDisableIntegrationTest,ScopedBusinessCodeIntegrationTest,ProductTypeCodeContractTest,ProductTypeDisableContractTest`。
- [x] 在 `/Users/mac/codespace/supplychainhubweb` 执行 `node --test tests/product-type.test.mjs`。
- [x] 更新 `docs/集成测试.md` 的本次联调步骤与实测结果，执行 `git diff --check`，复核仅涉及已确认范围且保留原有工作区改动。

执行结果：旧实现真实 MySQL 红灯已复现；最终供应链 API 127、server 单元/架构 2439、集成/契约 45 和前端 4 项全部通过。实现与联调步骤见对应设计及 `docs/集成测试.md` 的“商品类型自动短编号（2026-10-25）”章节。未提交、推送或部署。
