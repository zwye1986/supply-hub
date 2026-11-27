# 商品与合作商品统一目录排序实施计划

> **For agentic workers:** 使用 executing-plans 在当前独立工作区实施，按下面步骤逐项验证。

**Goal:** 两个接口统一按 SPU 编码、SKU 编码升序，保留原分页粒度、筛选和投影。

**Architecture:** 商品聚合仍先按 SPU 分页，再读取 SKU。合作商品以 LEFT JOIN 获取平台主数据排序键，在数据库排序后分页；普通分页与全量查询共用 XML 片段，不在页内排序。

**Tech Stack:** Java 21、MyBatis Plus、XML Mapper、JUnit 5、Testcontainers MySQL 8.4、Liquibase。

---

### 1. 设计与回归夹具

- [x] 更新商品中心设计 §4.1.9、管理端 API 设计 §3.2/§5.5，明确编码比较、NULL、排序兜底及分页粒度。
- [x] 在 `ProductCenterIntegrationTest` 添加真实数据库用例：编码顺序与主键/更新时间相反，断言单 SPU 分页仍返回完整的有序 SKU；类型筛选及 `pageSize=-1` 保持正确。
- [x] 在 `SupplierOfferLifecycleIntegrationTest` 添加真实数据库用例：Offer 添加顺序与商品顺序交错、SKU 编码跨 SPU 反序，断言逐页、全量、筛选、total、已退役/其他供应商排除及缺失主数据保留。
- [x] 在旧实现上运行新增方法，确认因排序不符失败，而非夹具或启动错误。

### 2. 最小实现

- [x] `ProductCatalogQueryService.managementPage`：SPU 使用 `.orderByAsc(PlatformSpuDO::getSpuCode).orderByAsc(PlatformSpuDO::getId)`；SKU 使用 `.orderByAsc(PlatformSkuDO::getSkuCode).orderByAsc(PlatformSkuDO::getId)`。
- [x] `SupplierOfferMapper` 增加分页与全量读取签名，参数为 supplierId、retiredStatus、可选 skuIds；新增 `mapper/supply/SupplierOfferMapper.xml` 共用 SELECT，LEFT JOIN SKU/SPU，以 `spu.spu_code ASC, sku.sku_code ASC, offer.id ASC` 排序。
- [x] `SupplierCooperativeProductService.page` 保留原候选 SKU 计算及空集返回，将候选集传入专用查询；用 `MyBatisUtils.buildPage` 分页，`PageParam.PAGE_SIZE_NONE` 分支调用同口径全量查询并以列表长度计数。
- [x] 更新两个 Controller 的排序说明及服务/Mapper 中文职责注释；调整现有合作商品单测 Mapper 桩，保留原字段断言。

### 3. 验证与交付

- [x] 重跑新增真实 MySQL 用例及所属集成测试整组，确认绿灯。
- [x] 运行供应链全量单元/架构测试及 ProductCenterContractTest、SupplierAdminRestContractTest，其他模块单测不运行。
- [x] 使用实际前端组件检查代表性列表顺序、SKU 展开及原分页；只用隔离本地模拟返回，不修改前端源码，不冒充已部署联调。
- [x] 在 `docs/集成测试.md` 记录红绿证据、命令、人工联调步骤与未执行限制；审查 diff，无用户提交授权则保留未提交状态。

验证命令（JDK 21）：

```bash
JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home \
mvn -o -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am \
  -Psupply-chain-integration \
  '-Dtest=com.aifuli.module.supplychain.**.*Test,!**/*IntegrationTest,!**/*ContractTest' \
  '-Dit.test=ProductCenterIntegrationTest,SupplierOfferLifecycleIntegrationTest,ProductCenterContractTest,SupplierAdminRestContractTest' \
  -Dsurefire.failIfNoSpecifiedTests=false -Dfailsafe.failIfNoSpecifiedTests=false verify
```
