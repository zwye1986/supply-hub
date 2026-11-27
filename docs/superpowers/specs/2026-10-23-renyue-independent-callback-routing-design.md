# 仁跃直充独立回调地址生成与入口接线设计

## 1. 状态、目标和授权边界

**状态：2026-10-31 用户明确确认“按现有设计继续”，本地实现与适用自动化验收完成，未部署。** 本次同意不扩展为远端部署、模拟发单、共享数据库迁移、修改旧卡管或Git提交/推送授权。

目标：中台新订单的CallbackUrl在受理时使用实际连接器版本ID生成并冻结，经独立HTTPS域名/路径到达中台；旧卡管配置、订单及回调完全不动。

- 旧卡管：`http://apitest.kalaiwang.com/api/renyue/recharge/callback`，保持原样。
- 中台目标：`https://supplyhubtest.qihaofu.cn/callbacks/suppliers/renyue/<实际连接器版本ID>`。
- 版本路径只是有限原单定位，不是认证凭证；现有回执认证、StoreNo/OrderNo/目标核对、Inbox和资金幂等仍是接管条件。
- 两系统共用官方模拟商户不等于共用回调；独立回调不证明商户单号或商户总额度隔离。后续发单仍须确认唯一单号、模拟账号/商品/价格和额度/账号协作范围。

上位设计：`docs/superpowers/specs/2026-10-15-renyue-qnm-szcard-detailed-design.md`§3.1、§5.1.3；现状记录：`docs/集成测试.md`「2026-10-23 仁跃回调与旧卡管分离核对」。本片不解除正式准入、独立向量或回调失败重投门禁。

## 2. 实际问题和方案选择

### 2.1 已核对问题

1. FulfillmentAcceptanceLifecycle.createSingleStepOperation直接拼接publicCallbackBaseUrl和callbackPath，没有替换`{connectorVersionId}`。
2. TicketFactory从已冻结business.callbackUrl原样读取，RenyueProtocol把该值放入实际请求；不能指望发送时自动展开模板。
3. 既有仁跃夹具配置模板，但MockMvc手工构造实际ID来投递回调，未断言发往供应商的CallbackUrl，掩盖了实际下单地址错误。
4. 本地网关已有仅单版本POST的仁跃路由，服务安全配置/Controller也已存在；仓库及pro197当前Nginx模板却缺该路径，公网会落静态HTTP200兜底。不将该200当业务ACK。
5. pro143当前供应链/网关镜像分别为90c945ec-amd64/4a9cb954-amd64，未逐项核制品或Nacos动态路由；本片不根据本地代码推断其已经可用。

### 2.2 选择A：受理冻结时严格生成（推荐）

新增无Spring依赖的纯函数类`border/fulfillment/application/singlestep/RenyueCallbackUrl`，在生成SingleStepCheckpoint.Business之前调用，输入为环境base、原连接器callbackPath、实际connectorVersionId。仅对RENYUE_RECHARGE_V2使用，不泛化改变TEST_SINGLE_STEP、旧QNM、华昇或SZ_CARD。

其它方案：
- B：在Adapter发送前替换。虽然改动少，但冻结内容与真实签名字段不一致，重启/配置变化更难审计，不采用。
- C：运营手工填实际ID、完全不用模板。可避免替换，但连接器版本更换容易错绑；只支持与当前ID完全匹配的具体路径作为兼容输入，不将手工约定替代代码校验。

## 3. 地址生成合同

### 3.1 base只接受HTTPS origin

仅仁跃分支校验：必须为绝对HTTPS URI，有合法ASCII主机，无userinfo、query、fragment；路径只能空或单个`/`，端口省略或为1～65535。禁止前后空白、控制字符、反斜杠、不完整authority及其它scheme。拒绝base内嵌旧卡管路径、管理API前缀或代理子目录，不用trim、重编码、normalize等方式修复非法输入。

本类不硬编码测试域名，不新增网络DNS/可达性检查；环境base由部署方控制。不宣称此校验已证明域名归属、TLS证书/公网可达性或所有环境隔离。合法base保留原authority，去掉唯一尾`/`后拼接受控路径。

### 3.2 path及实际版本

实际版本ID必须为正Long；生成十进制标准字符串。callbackPath仅接受以下二者：

1. 精确模板`/callbacks/suppliers/renyue/{connectorVersionId}`。
2. 与本次实际版本ID精确一致的具体路径，例如ID123时仅`/callbacks/suppliers/renyue/123`。

输出统一为`origin + /callbacks/suppliers/renyue/ + 实际ID`，不使用任意URI模板解析器。拒绝空值、相对路径、其它版本/供应商、旧卡管路径、额外层级、尾斜杠、query/fragment、编码路径、前导零及其它占位符。不得把连接器身份ID误当版本ID。

固定中文配置错误不包含base/path/用户输入，不新增日志或错误处理策略。受理事务抛出异常，沿现有原子性合同回滚该次订单/预留/操作/Timer/Outbox业务写入，既有独立受理回执行为不变；不会到达CREATE发送标记或远端HTTP。不能用无来源默认URL兜底。

### 3.3 冻结和原单恢复

生成完成后，实际URL进入SingleStepCheckpoint.Business、配置摘要及加密检查点；TicketFactory和Adapter仍原样读取，不在重试/查询时用当前base重算，不改变签名先取原值后form编码规则。

只影响新受理仁跃单；不批量改历史检查点，不自动把旧单占位地址修成新地址。若以后发现已发送订单冻结错误URL，转独立原单核实，不重发CREATE；本次不设计历史补偿或重投转发。

## 4. Nginx、网关与服务接线

### 4.1 本地Nginx模板变更

修改`script/deploy/supplyhub-test/nginx/supplyhubtest.qihaofu.cn.conf`的HTTPS server，追加仁跃精确正则location：

- 匹配`^/callbacks/suppliers/renyue/[1-9][0-9]{0,18}$`。Long最大值仍由Controller校验，不声称正则完成数值范围验证。
- 仅POST允许转发；其它方法返回405，不转上游。
- proxy_pass仍为`http://172.19.64.105:59080`，不带URI后缀、不rewrite/strip正文，不追加或合并query/form身份。应用层继续拒绝query。
- `client_max_body_size 1m`；保留Host、X-Real-IP、X-Forwarded-For、X-Forwarded-Proto；`proxy_intercept_errors off`，纯文本`success`/`fail`原样返回。历史错误JSON合同已由2026-11-25用户决定替换为cardshop式纯文本失败ACK。
- 增加普通prefix兜底`location /callbacks/suppliers/renyue { return 404; }`，避免缺ID/额外层级/其它后缀落静态200。该prefix**不能使用^~**，否则会屏蔽合法正则location。
- 不扩大`/callbacks/**`免鉴权，不修改其它回调/站点，不新增日志正文或认证头打印。

正则location中的`{0,18}`需按Nginx配置语法正确引用整个表达式，避免花括号被当block token；用真实Nginx根配置校验，不仅检查文本包含。

### 4.2 网关与服务保持既有合同

沿用网关`Path=/callbacks/suppliers/renyue/{connectorVersionId}`＋`Method=POST`、无过滤器的原样转发，以及服务POST单版本免登录和Controller严格参数/Content-Type/原始form认证。不新增其它路由或放宽到GET/全前缀。

本片可扩展既有路由合同测试，但不修改网关生产路由或共享追踪。保留回调敏感日志保护回归；全系统日志规范已完整阅读，本片无新日志/MDC/encoder或异常策略变更，不宣称完成八进程日志验收。

## 5. 自动化验收

### 5.1 地址纯单测

新`RenyueCallbackUrlTest`覆盖模板/具体ID、带/不带尾slash的base、合法端口、Long最大值；拒绝错版本、零/负/null ID、前导零、路径混淆及占位残留；base的HTTP/userinfo/query/fragment/目录/空白/控制字符等均拒绝。不发起网络请求。

### 5.2 真实MySQL＋物理HTTP

扩展`RenyueSingleStepIntegrationTest`：
- CREATE真实MockWebServer收到的CallbackUrl必须等于环境base＋当前原连接器版本ID，不能含花括号或旧卡管地址，签名仍通过既有独立规范串检查。
- 使用实际发送的URL路径驱动MockMvc回调（只为本机场景去掉origin），两次成功回调只COMMIT一次；不再用手工真实ID掩盖发送字段错误。
- 受理后重开容器并改变当前公网base，执行原单CREATE/检查Ticket仍保留原冻结URL，不读取新值兜底。
- 错版本具体路径/非法base导致受理失败，原业务订单/预留/操作/可靠任务写入不留半份；独立受理回执不按空库断言误判。
- 原19项及真实Metadata兼容场景全部回归，非仁跃冻结地址测试保持原值，旧QNM/华昇不改变。

先测试证明真实HTTP的CallbackUrl含占位符这一行为RED，再按最小实现GREEN。编译/夹具错误不计业务RED，禁止为了过测试改MockWebServer伪造正确地址。

### 5.3 入口测试

添加本地Nginx模板合同与真实隔离Nginx验收，使用完全本机上游记录器：合法POST路径/body/content-type/trace-id原样，返回`success`或`fail`纯文本原样；无ID/错前缀/多层/尾斜杠为404、GET为405、不进入上游。只在测试根配置替换上游和证书依赖，不修改远端站点。

优先使用本机已有或获准使用的隔离容器Nginx版本，记录真实版本、完整根配置`nginx -t`和运行结果；本机没有合适环境时明确阻塞，不能拿正则字符串测试代替Nginx运行通过，也不自动到pro197改配置验证。Nginx1.13.7实机完整根配置验证留至获部署授权后执行。

运行供应链全部单测/架构及仁跃/冻结/恢复/回调适用MySQL与契约；显式运行网关RenyueCallbackRouteContractTest及直接相关敏感日志回归（不将“其它模块可跳单测”理解为禁止必要回归）。所有报告逐类核新XML、退出码、mtime，不累计历史轮次。

## 6. 文件范围及整体影响

预期修改：
- 新增纯函数`RenyueCallbackUrl.java`及单测。
- `FulfillmentAcceptanceLifecycle.java`仅仁跃新单URL分支。
- `RenyueSingleStepIntegrationTest.java`等最小夹具/断言补齐。
- supplyhub-test Nginx模板、相应本机验证测试/说明。
- 本稿、实施计划、上位设计接续与`docs/集成测试.md`。

不改DTO/DDL/历史changeSet/凭据/商户额度/生产Metadata注册，不触碰旧卡管仓库或远端配置。仅供应链独立进程新单受理路径受影响；共享前端无新接口字段，本期不修改前端。保留已有Timer/Metadata所有未提交修改，不清工作树。

## 7. 远端阶段和完成措辞

本地实现完成不代表公网回调已经可用。远端执行需用户另行确认：
1. pro143供应链/网关实际制品与Nacos路径检查、兼容版本部署及可能的迁移整体影响；不因只加回调功能就忽略当前工作树含069/070迁移。
2. pro197仅此HTTPS站点location增量、受保护备份、完整`nginx -t`、reload和回退；保留其它路由。
3. 无真实订单的格式/认证拒绝探针，验证应用返回而非静态兜底；该探针也是单独的远端执行范围，尚未运行。
4. 公网URL实际可达后，再获模拟账号/商品/次数和CallbackUrl发单授权；不复用旧卡管回调接管中台订单。

本片本地交付措辞为“独立回调URL生成与入口模板准备完成”，不能宣称已部署/收到官方回调/正式准入完成。供应商回执与失败重投证据、生产额度/白名单等门禁继续保留，C-04仍PARTIAL。


## 8. 本地交付与证据（2026-10-31）

已完成受理冻结前实际版本URL生成、严格配置拒绝、真实HTTP/签名/发送路径回调及重启冻结/回滚验收；仓库Nginx模板单版本POST与404兜底已准备。原单/非仁跃及生产Metadata注册不变。Timer原验收准备阶段的一秒执行速度假设已按额度设计§8.3修正，真实扫描仍用DB墙钟。

最终组合verify退出0、BUILD SUCCESS，25分19秒：供应链254类2552项单测/架构、14类191项真实MySQL/契约全部通过，失败/错误/跳过均0；另网关路由/共享Web保护5项、Nginx1.28.0根配置校验及4项验收通过。已用实际日志执行类匹配新XML、四项计数和mtime窗口；旧Surefire中残留的同名Contract报告被时间窗口排除，不混入Failsafe计数。证据`.amp/in/artifacts/codex-renyue-callback-regression-reports/summary.json`及同前缀日志，详见`docs/集成测试.md`「2026-10-31 Pi会话接续与仁跃独立回调本地接线」。Nginx运行器仅保留实际验证过的NGINX_BINARY/本机程序入口，不自动下载/安装。

仅本地准备完成，不表示pro197 1.13.7/公网/动态网关、生产供给或供应商准入通过；第7节远端阶段均未执行。未提交/推送、部署、操作共享库或调用真实供应商。
