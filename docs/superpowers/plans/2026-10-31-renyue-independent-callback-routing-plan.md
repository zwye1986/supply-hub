# 仁跃独立回调地址与入口本地接线实施计划

> **For agentic workers:** 使用 executing-plans 在本会话串行实施；沿用 Dev-1031 隔离工作树，保留 Timer/Metadata 未提交成果，不提交或推送。

**Goal:** 新受理仁跃单冻结带实际连接器版本 ID 的 HTTPS 回调地址，并准备可本机验证的 Nginx 入口。

**Architecture:** 在受理编排调用无 Spring 依赖的 RenyueCallbackUrl；下游继续使用已冻结地址。Nginx 仅允许单版本 POST，拒绝路径落入静态 200。

**Tech Stack:** Java 21、JUnit 5、MySQL 8.4/Testcontainers、MockWebServer、Python unittest、隔离 Nginx。

设计：[已确认详细设计](../specs/2026-10-23-renyue-independent-callback-routing-design.md)。本计划不授权远端部署、共享数据库写入或供应商调用。

## 1. 文件职责

Java 路径前缀为 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/`。

- 新增 `main/java/com/aifuli/module/supplychain/border/fulfillment/application/singlestep/RenyueCallbackUrl.java`：严格 origin/path/正版本校验和生成。
- 新增同包 `test/java/.../RenyueCallbackUrlTest.java`：合法值及混淆输入。
- 修改 `main/java/com/aifuli/module/supplychain/border/fulfillment/application/FulfillmentAcceptanceLifecycle.java`：只在仁跃受理时生成 URL。
- 修改 `test/java/com/aifuli/module/supplychain/border/fulfillment/RenyueSingleStepIntegrationTest.java`：真实请求 URL、发送签名、从发送路径回调、重启冻结、受理回滚。
- 修改 `script/deploy/supplyhub-test/nginx/supplyhubtest.qihaofu.cn.conf`，新增 `script/test/test_renyue_callback_nginx.py`：真实模板在隔离 Nginx 中校验和透传验收。
- 更新上位详细设计、开发计划、当前设计与 `docs/集成测试.md`。

## 2. RED：先暴露真实发送缺陷

- [x] 在已有 CREATE/回调一次结算测试中取出真实 RecordedRequest，断言 `CallbackUrl == "https://platform.invalid/callbacks/suppliers/renyue/" + 原单版本ID`，验 SHA256withRSA 请求签名；从实际发送 URI 的 path 驱动两次回调。
- [x] 执行 JDK21 离线 Maven `verify -Psupply-chain-integration -Dtest=NoSuchTestClass -Dsurefire.failIfNoSpecifiedTests=false '-Dit.test=RenyueSingleStepIntegrationTest#createThenAuthenticatedCallbackAndAckLossReplayCommitOnlyOnce' -Dfailsafe.failIfNoSpecifiedTests=true`（`-pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am`）。期望行为断言显示实际 URL 含占位符；不把编译/夹具失败算 RED。
- [x] 新增纯 URL 测试，覆盖严格合同的合法/非法输入；新增未启用入口模板的本机 Nginx 反例。

## 3. GREEN：受理冻结生成

- [x] 纯函数签名 `public static String generate(String base, String callbackPath, Long connectorVersionId)`；正 Long、模板或精确具体路径；HTTPS origin 无 userinfo/query/fragment/目录，合法 ASCII host/端口，无空白/控制/反斜线。异常固定中文，不回显输入。
- [x] 受理中只对 `RenyueSupplierAdapter.TYPE.equals(config.adapterType())` 调用生成器，其它类型保留现有拼接。
- [x] 新增重启改 base 后实际 CREATE 仍使用旧冻结值的场景；错版本路径和 HTTP base 分别受理失败，核订单/请求/预留/操作/任务/Outbox/账本无半份写入，允许独立受理回执存在。
- [x] 定向纯测和全部仁跃集成 GREEN，核新 XML/退出码。

## 4. GREEN：隔离 Nginx 入口

- [x] 模板追加引号包围的正则 `^/callbacks/suppliers/renyue/[1-9][0-9]{0,18}$`、非 POST 405、1m 正文、原样 proxy、必要转发头及 `proxy_intercept_errors off`；普通 prefix 拒绝兜底 404。
- [x] Python unittest 使用临时根配置及合成证书，将模板上游替换为本机记录器；运行真实 `nginx -t`，断言 POST path/body/content-type/trace-id 和纯文本/安全 JSON ACK 原样；非法路径 404/GET 405 不到上游。
- [x] 本机无 Nginx 时准备隔离容器或临时编译程序，不修改远端；记录版本、启动/根配置/测试退出结果，显式保留 pro197 1.13.7 实机验证未执行。

## 5. 回归、审阅和交付

- [x] 运行供应链全部 `*Test`（排除 Integration/Contract），仁跃协议、Metadata、冻结、恢复、回调及华昇冻结适用集成/契约；另显式跑网关路由和回调敏感日志回归。
- [x] 定向GREEN及最终组合实际运行类名与新 XML/四项计数/mtime 对照保全 `.amp/in/artifacts/codex-renyue-callback-*`，不累计历史报告。
- [x] 逐文件自审非仁跃行为、无生产 Metadata 注册、原单地址不重算、资金回滚与入口拒绝；`git diff --check`。
- [x] 文档记录本轮范围、RED/GREEN、命令/数量/限制，保留生产关闭、C-04 PARTIAL、供应商准入和远端未验收边界；不 Git 提交/推送。


## 执行证据接续

2026-10-31：真实HTTP占位URL反例1失败/0错误；纯函数43失败/0错误；最小实现后纯URL43＋架构31＋仁跃23共97项全通过。Nginx1.28.0本机编译，完整根配置校验及4项合同/真实运行通过；旧模板真实运行反例2失败/0错误。网关路由1＋共享Web日志保护4共5项通过。全部证据在`.amp/in/artifacts/codex-renyue-callback-*`，最终组合verify退出0、BUILD SUCCESS，25分19秒：254类2552项单测/架构＋14类191项集成/契约全通过，268份新XML及summary已按执行类/四计数/mtime核验保全，不累计定向轮次。全部变更保留本地，不提交/推送。
