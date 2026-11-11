# 项目商品列表当前价格实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** 无项目专属价时显示当前上级分销价、专属规则为空，不改变下单及历史报价。

**Architecture:** 在原查询服务统一金额和来源选择，当前通用配置优先、无通用配置才保留旧 L3。项目详情计数使用同一优先级。前端只在显式覆盖时展示项目公式。

**Tech Stack:** Java21、Spring、MyBatis Plus、JUnit、Testcontainers MySQL、Vue3、Element Plus、Node test。

---

- [x] 更新查询、接口与集成测试：非对称旧冻结/当前上级价，继承覆盖旧L3，零价/空价，保留历史L3；旧实现查询20项中9项断言失败、计数5项中1项失败。
- [x] 修改 `ProjectListingQueryService.toListItem`：`covered = genericCovered || savedOverrides == null && legacyL3`；`final = genericCovered ? currentProjectPrice : covered ? legacyPrice : distPriceCents`；来源同口径；`pricingRule()` 返回 null。
- [x] 修改 `ProjectAdminQueryService` 计数：仅没有当前通用指针时采用旧 L3；保留原指针完整性校验。
- [x] 修改实际前端 `project/detail/ProductList.vue`：仅 `projectPriceCovered && distributionInherited === false` 时展示公式，其余 `-`；真实 SFC 回归验证继承残留规则、显式零价与空价。
- [x] JDK21 离线 Maven verify：供应链API127、server2494、定向集成/契约16共2637项通过；最终命令只运行供应链包单测，详细命令见集成测试文档。
- [x] 前端45项测试、构建、定向ESLint及新测试格式通过；真实组件截图已检查。类型检查54条错误、Stylelint5条基线错误如实记录，未扩大范围处理。
- [x] 更新 `docs/集成测试.md`，记录验证结果和未部署边界；未提交、推送或操作共享数据。
