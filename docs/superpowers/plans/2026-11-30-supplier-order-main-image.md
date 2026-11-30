# 供应商订单详情商品主图实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** 修复禅道 Bug 252，让供应商订单详情返回当前平台 SKU 的可空 `mainImageUrl`，并在生成的 Swagger/OpenAPI 中展示字段语义；不修改前端。

**Architecture:** 沿用 `SupplierOrderAdminQueryService` 现有的总单、SKU、SPU 与 Offer 批量装配，把已读取的 `PlatformSkuDO.mainImageUrl` 传入现有 `SupplierOrderView`。不新增持久化字段、SQL、依赖或订单快照。

**Tech Stack:** Java 21、Spring MVC、MyBatis Plus、Jackson、springdoc-openapi、JUnit 5、Mockito、AssertJ、Maven。

---

### Task 1: 更新已确认设计及联调说明

**Files:**
- Modify: `docs/superpowers/specs/2026-09-21-supplier-order-admin-readonly-design.md`
- Modify: `docs/集成测试.md`

- [x] 在设计 §4.1 固化字段名、当前 SKU 语义、空值、仅后端范围及自动 OpenAPI 来源。
- [x] 在 `docs/集成测试.md` 增加发布后只读验收：配置主图的 SKU 返回原地址；未配置或档案缺失返回 `null`；Swagger 详情响应包含 `mainImageUrl`。不记录尚未执行的真实环境结果。

### Task 2: 以失败测试复现详情字段缺口

**Files:**
- Modify: `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/border/order/application/SupplierOrderAdminQueryServiceTest.java`
- Create: `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/interfaceapi/admin/SupplierOrderAdminOpenApiContractTest.java`

- [x] 服务测试构造带 `platformSkuId` 的总单及 `PlatformSkuDO.builder().mainImageUrl("https://example.com/sku-main.png").build()`，调用 `get`，断言 `view.mainImageUrl()` 等于该地址；沿用缺失 SKU 用例断言 JSON 的 `mainImageUrl` 为 `null`。
- [x] OpenAPI 测试以 `AnnotationConfigWebApplicationContext`、`MockMvcBuilders` 和项目已有 springdoc 配置请求 `/v3/api-docs`，读取 `/supply-chain/supplier-orders/{bOrderNo}` 的详情响应，断言 `$ref` 指向的 `SupplierOrderView` 具有字符串 `mainImageUrl`，且描述包含当前 SKU 与空值语义。
- [x] 运行：

```bash
mvn -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server \
  -Dtest='SupplierOrderAdminQueryServiceTest,SupplierOrderAdminOpenApiContractTest' test
```

预期 RED：服务测试因 `mainImageUrl` 访问器不存在而编译失败；可独立编译的 OpenAPI 测试因字段不存在而失败。先修正测试自身错误，直到失败原因确为字段缺口。

### Task 3: 最小实现及 Swagger 契约

**Files:**
- Modify: `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/border/order/application/SupplierOrderAdminQueryService.java`
- Modify: `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/interfaceapi/admin/SupplierOrderAdminController.java`

- [x] `assembleRows` 仅在 `detail` 为 true 时取 `sku.getMainImageUrl()`，传给 `toView`；`toView` 在 `order.getSkuNameSnapshot()` 后构造 `mainImageUrl`。
- [x] `SupplierOrderView` 在 `skuName` 后增加：

```java
@Schema(description = "SKU主图地址；取当前平台SKU商品资料，未配置或SKU档案缺失时为空")
String mainImageUrl,
```

- [x] 详情 `@Operation.description` 补充“`mainImageUrl` 为当前 SKU 主图地址，未配置时为空”，不改变路径、权限或安全边界。
- [x] 重跑 Task 2 命令，预期两项测试类全绿。

### Task 4: 回归、范围检查与交付

**Files:**
- Verify only; no commit, push, deployment, shared-data write, or Zentao state change without user authorization.

- [x] 运行服务测试类、OpenAPI 契约和 `SupplyChainModuleArchitectureTest`，并执行 `git diff --check`。
- [x] 检查完整 diff，确认没有前端文件、依赖、DDL、密钥、无关重构或失效注释；确认服务装配未新增逐行查询。
- [x] 报告本地修改及实际测试结果，明确尚未部署，因此共享测试环境旧响应不会自动改变；不将 Bug 标记为已解决。
