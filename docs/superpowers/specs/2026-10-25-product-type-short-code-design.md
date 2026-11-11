# 商品类型自动编号缩短设计

日期：2026-10-25；用户已确认采用 `PT_001`～`PT_999`，仅影响新增商品类型。

## 1. 目标与兼容范围

变更前，商品管理 / 商品类型由 `ProductTypeAdminService.create` 调用 `BusinessNoGenerator`，生成 `PT_` + 26 位 ULID，共 29 位。新建时未指定编码（含空白字符串）的自动编号改为 6 位 `PT_001`～`PT_999`，不含日期、不按时间重置。

历史 ULID、内置类型（如 `EQUITY_PRODUCT`、`MOVIE`）及手工指定编码保持原值，分类、SPU、供货范围、路由与订单中的引用不改写。既有创建接口手工指定编码的 trim / 大写及唯一校验行为保持兼容；本次不新增或收紧手填格式限制。编辑时编码仍不可变。

## 2. 分配与事务

在 `ScopedBusinessCodeService.Kind` 新增独立根作用域 `PT`（owner_id=0），复用 `sc_business_code_scope`、`sc_business_code_claim`、供应链数据库时钟与 `supplyChainTransactionManager`。`ProductTypeAdminService` 仅在缺省编码时调用 `allocateRoot(Kind.PT, null, operatorId)`。

每次在 MySQL 作用域行锁内取 `001`～`999` 中最小可用号；占号与类型插入同事务，创建失败占号回滚。成功分配的号码永久占用，归档或业务行移除不复用。多实例通过数据库锁串行分配，禁止使用进程内计数器或查询 MAX+1。

`BusinessCodeExistingMapper.xml` 增加 `PT` 静态分支，通过 `sc_product_type.type_code` 唯一索引匹配候选完整编码，不过滤状态。历史或手填的 `PT_001`（含归档类型）阻止自动分配该码；旧长码、语义码不会消耗三位号码。保持既有数据库排序规则下的大小写防重语义。号码耗尽沿用 `BUSINESS_CODE_CAPACITY_EXHAUSTED`，不扩位、不回退 ULID、不使用 `000`。

无需 DDL、存量重编号或启动补号；其他业务对象继续使用各自原规则。仅影响独立供应链进程，不修改共享框架、RPC、日志、安全、缓存或事务配置。

## 3. 接口与前端

保持创建响应 `String`、字段名 `typeCode` 和所有接口路径。同步更新 OpenAPI 的自动编号描述与示例，字段仍允许 32 位以容纳历史编码。现有管理端 `/Users/mac/codespace/supplychainhubweb` 的类型表单编码只读且缺省不提交，卡片直接展示返回编码，可兼容新旧格式，无需改动前端。

本设计补充 `2026-09-27-supply-chain-business-code-design.md`，覆盖商品中心详细设计 §4.4 中商品类型缺省使用 ULID 的决策，不改变该接口的其他行为。

## 4. 测试与验收

- 真实 MySQL 8.4 / Liquibase / 应用服务：连续创建返回 `PT_001`、`PT_002`；跳过既有与归档短码；旧长码及内置编码保持不变。
- 创建重复名称失败后占号回滚；外层事务回滚后编号可用；成功创建再归档不复用；号码 `999` 可分配、之后返回明确容量错误且无新类型行。
- 两个独立 Spring 上下文并发创建，返回不同编号且编号与类型行均提交。
- HTTP 契约：空白/未传编码返回短码，手填编码兼容；历史长编号详情与编辑仍可访问。
- 商品类型服务单测、既有禁用集成/契约测试、供应链架构测试；前端现有类型测试验证只读表单与原样展示。
- 联调步骤与实际自动化执行结果写入 `docs/集成测试.md`，自动化不等同于已部署或页面实机验收。
