# 华昇单一Token管理实施计划

**目标：** 旧卡管继续履约且独占授权，中台通过受保护内部接口复用Token，消除两端互相刷新失效。

**设计：** `docs/superpowers/specs/2026-11-12-huasheng-single-token-authority-design.md`。两仓本地修改，保留既有未提交工作，不提交推送，不部署、不请求生产Token。

**技术栈：** 旧卡管Java8/Spring Boot2/现有Jackson；中台Java21/Spring Boot3/OkHttp；JUnit5、本地HTTP服务和ArchUnit。无需升级依赖或迁移。

## 1. 旧卡管条件刷新

- [x] 在`/Users/mac/codespace/cardshop/cardShop-admin/src/test/java/com/ruoyi/web/mc/api/service/huasheng/HuashengTokenManagerTest.java`增加公共行为测试，先运行观察编译/行为失败。
- [x] 修改同包main管理器，统一普通读取和失败版本条件刷新，修正TTL及时钟边界；修改`HuashengSupplierTradeServiceImpl.postAuthorized`传递失败请求Token。
- [x] 更新原61交易测试到有参恢复调用，运行完整华昇Token及交易测试。

```java
String oldToken = manager.getToken();
String newToken = manager.refreshToken(oldToken);
assertEquals(newToken, manager.refreshToken(oldToken));
```

## 2. 旧卡管内部Token接口

- [x] 新增`com.ruoyi.web.controller.internal.HuashengTokenBrokerControllerTest`验证实际MVC仅允许pro106内网IP、拒绝伪造转发头/明文/错误账号，成功响应及条件刷新；依用户后续要求移除专用服务密钥。
- [x] 新增`HuashengTokenBrokerProperties`与上述Controller，按设计固定Header/JSON/状态，无正文日志、默认关闭，缺配置启动拒绝。先记录红灯，再完成实现和绿灯。
- [x] 同步旧卡管`doc/华昇卡券供应商接入配置.md`内网部署及生产限制，不改共享安全链或其它接口。

## 3. 中台Token来源接线

- [x] 应用新增`HuashengTokenProvider`，直接管理器实现获取/失败恢复；门面只依赖端口并保持一次61预算。新增基础设施`HuashengCardshopTokenClient`，无本地长期Token缓存。
- [x] 先在`HuashengCardshopTokenClientContractTest`写本地HTTP契约，验证字段、版本、TTL、重定向、错误响应及不可达无回退，再实现客户端。启用配置新增`HuashengTokenProperties`，CARDSHOP仅装配客户端，不装配直接管理器，地址缺失失败；不配置或发送服务密钥。
- [x] 扩展现有`HuashengFulfillmentConfigurationTest`，验证关闭、DIRECT、CARDSHOP与非法来源；保留旧协议测试行为。

```java
HuashengTokenEntry refreshed =
        tokenProvider.refreshAfterRejection(context, rejectedEntry);
```

## 4. 验证与交付

- [x] 旧卡管：`mvn -pl cardShop-admin -am -Dmaven.test.skip=false -DskipTests package`构建；用显式Surefire3.5.4运行本轮`HuashengTokenManagerTest,HuashengTokenBrokerControllerTest,HuashengSupplierTradeServiceImplTest`，其它模块不运行单测。
- [x] 中台：Java21，`mvn -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -DskipTests package`构建；定向运行华昇Test、ContractTest和ArchitectureTest，不弱化默认测试门槛。
- [x] 使用两边真实类和本地假供应商完成跨仓联调，验证Token复用和迟到61，不调用真实华昇。
- [x] 自审diff、安全边界及设计一致性；更新`docs/集成测试.md`实际命令/结果与未执行项，保留所有其它工作。生产发布仍未执行。

2026-11-12本地最终结果：旧卡管48项；中台290项Test/架构及115项HTTP契约全部通过，两仓package成功。跨仓临时TLS夹具验证16个旧版本61收敛与迟到61；另用实钟验证一秒TTL复用、真实到期替换及慢响应不延长有效期。完整命令、初次失败原因、证据和生产未执行项见`docs/集成测试.md`“华昇单一Token管理与pro106来源IP限制”章节。以上勾选仅指本地实施完成，不是生产发布状态。
