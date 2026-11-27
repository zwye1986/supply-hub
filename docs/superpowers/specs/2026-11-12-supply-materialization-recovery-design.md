# 生产供给物化与目录恢复设计

## 1. 已批准范围与现场事实

2026-11-12 用户批准修复 pro106 生产，明确目录后台操作人 id=1，禁止重试真实订单。沿用现有供应链独立事务、表所有权、权限及审计，不涉及电影迁移、旧卡管、网关或前端发布。

只读核验：SKU 6 的 Offer 已生效但无履约版本；AUTO LST 6 为 DRAFT，投影原因 NO_EFFECTIVE_OFFER；36 条物化任务已死信。运行配置没有适配器白名单与目录系统操作人。已发布连接器为 HUA_SHENG_ORDER_V1，版本1。订单回执1为可重试拒绝、version=1，无报价及订单关联。

## 2. 恢复入口

在现有技术管理 Controller 增加 POST `/supply-chain/supplier-config/offers/rematerialize`，继承 `supply-chain:admin` 权限；请求仅含 offerNo、expectedOfferVersion、reason，操作人从真实登录上下文取得。

独立 READ_COMMITTED 事务按现有供应商→SKU→凭据集→连接器→Offer→库存锁序重用 `materializeOffer`。只允许当前 PUBLISHED、FIXED、非空商业修订的合作报价；核对供应商锁后的 expectedOfferVersion。完整冻结版本和定价重算失败整体回滚；不修改价格、商业修订或 SKU 上下架意图，不重置旧死信，不伪造新商业变更。

成功在同一事务追加 `SUPPLIER_OFFER_MATERIALIZATION_RECOVERED` 事件，保留真实 operatorId、reason、原/新 Offer 版本及履约版本；响应返回当前履约版本。重复旧 expectedVersion 拒绝；已齐备快照复用现有物化幂等规则。

## 3. 两个 LOCAL 目标的真实消费

新增供给目录重算编排，注册 `supplier-config-cache-invalidation`、`supply-availability-recalculation` 两个目标。现有执行配置按版本从数据库读取，没有待失效的连接器本地缓存；旧目标名保留兼容历史事件，实际重新读取当前供给并重算定价及 AUTO 目录，不能注册空消费者假确认。

- SUPPLIER_CONNECTOR：按 aggregateId 定位连接器，收集其供应商当前生效报价的 SKU，逐 SKU 调用现有定价代理，再刷新对应 AUTO 非退役目录。
- SUPPLIER_OFFER：按 aggregateId 读取当前 Offer，重算本 SKU 定价及 AUTO 目录；包含发布和本次恢复事件。
- ROUTING_POLICY：规则只改变资格，不修改价格；按现有有界主键扫描重新刷新全部 AUTO 非退役目录。

不从迟到事件的历史 payload 恢复旧指针。目录逐条走事务外刷新门面；不复用有可变游标且吞单条失败的后台 sweep 实例。遍历冻结上界，每页至多100个ID，按主键推进；技术失败直接上抛交 Outbox 重试，不把部分完成记成功。重复消费通过现有定价依赖比较、目录摘要/版本与 CAS 幂等收敛，无需另加消费标记。每次独立消费建立新的 traceId/executionId，以事件 traceId 为 originTraceId，finally 恢复线程原 MDC。

## 4. 生产执行与回退

先在隔离 MySQL 用真实 Liquibase、事务和 Mapper 证明恢复及重复消费；运行受影响单测、HTTP契约和架构门禁。候选生产包从已部署冻结源码加本次白名单文件组合，不构建整个当前分支，不引入072/073电影迁移或无关依赖升级。复用当前生产镜像运行层，仅替换 JAR。

备份生产 Nacos、env、Compose、容器身份及任务/交易只读基线；只增加 `connector.allowed-adapter-types=HUA_SHENG_ORDER_V1` 与 `catalog.system-operator-id=1`，然后仅替换供应链容器。核验镜像/JAR哈希、配置、Liquibase历史与其他服务未变。正常管理会话逐项执行18条现有华昇 Offer 的恢复命令，不执行SQL修补、不重发连接器发布。

验收18条报价履约版本与商业字段一致、目录按真实资格发布、定价READY、相关 Outbox 已发布、旧36条死信不变、原订单回执/报价/订单/供应商调用不变。任何失败保留真实状态停止后续业务写入；启动失败恢复原Compose/配置与镜像，不盲目循环部署或重试。

## 5. 验证要求

- 在现有生命周期集成测试增加：真实死信后恢复产生执行版本且不改商业状态；旧死信/执行审计不变；过期版本、白名单拒绝均无新增版本或恢复事件。
- 在现有目录集成测试增加：两个目标被真实注册；连接器/Offer/路由事件刷新实际目录；重复、迟到、暂停/退役及刷新异常不假成功；MDC恢复。
- HTTP 契约验证请求校验、登录操作人、路径及权限；架构测试不变。
- 生产只验恢复条件，不重试原订单或创建新订单，不获取真实供应商Token。
