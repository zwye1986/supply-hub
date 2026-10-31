# 阿里云 OSS 原生 SDK 与内网上传设计

## 1. 背景与已确认范围

2026-10-26，用户报告管理端上传1.62MB证书约11秒。真实网关、infra日志及只读数据库证据见 `docs/集成测试.md#图片上传约-11-秒oss-公网出站链路排查2026-10-26`。当前已存储到阿里云OSS，但经AWS S3兼容SDK同步转传至公网endpoint。用户明确选择方案2：参考旧卡管，改用阿里云原生OSS SDK，同时让测试服务器走内网，返回公网图片地址。

参考实现位于 `/Users/mac/codespace/cardshop/ruoyi-common/src/main/java/com/ruoyi/common/utils/OssUtils.java` 与 `cardShop-admin/.../OssController.java`；旧前端在 `/Users/mac/codespace/frontend/cardshop/src/components/oss/OssImageUpload.vue`。只参考后端OSS上传模式，不继承旧实现的固定image/jpg、split取扩展名、吞异常返回null或HTTP地址。

## 2. 客户端分派与兼容契约

保留 `storage=20`、`S3FileClientConfig` 的JSON类标识及现有配置ID，不迁移历史文件记录，不新增存储字典，前端仍调用 `/admin-api/infra/file/upload`。在 `S3FileClient` 内按标准阿里云OSS endpoint严格识别并委托 `AliyunOssFileClient`；支持带/不带HTTP(S)协议的 `oss-<region>.aliyuncs.com`、`oss-<region>-internal.aliyuncs.com`，拒绝相似后缀/路径/带用户凭证地址误识别。MinIO、AWS、腾讯云等继续原S3实现。由委托选择逻辑决定SDK，不根据domain或桶名猜测供应商。

原生实现继续使用现有FileClient的上传、下载、删除、PUT预签名与GET预签名契约。调用端不感知SDK切换，文件记录仍由FileService在上传成功后插入。异常保持传播，由现有HTTP终结边界记录堆栈；原生适配层仅记录request和唯一response/failure摘要，不重复记录堆栈。不修改供应链数据源、事务、RPC、安全、网关或外部服务注册。

## 3. 内外网地址与资源管理

服务端PUT/GET/DELETE使用配置endpoint，显式采用HTTPS默认协议；测试环境配置改为 `oss-cn-shanghai-internal.aliyuncs.com`。不在代码中强制把所有环境公网地址替换为内网，以保证本地开发或其它网络部署仍可配置公网访问。

浏览器URL始终由公网domain生成，domain为空时从OSS endpoint移除 `-internal` 并组合桶名，避免返回内网地址。公开文件保留现有URL行为；私有GET与浏览器PUT使用公网endpoint签名，不把内网host泄漏给浏览器。标准OSS域名按桶子域名生成，自定义域名用CNAME模式签名；domain支持域名根地址，不承诺自定义反代路径前缀签名。保留原默认24小时签名有效期与显式GET过期秒数。

原生SDK版本使用3.18.3。每次实际操作创建一个客户端，在finally中shutdown；下载用try-with-resources关闭OSSObject及响应流，上传使用字节流并设置真实Content-Length、Content-Type。该资源模式与旧卡管一致，避免增加现有工厂的生命周期及并发刷新协议，连接初始化耗时留待真实验收测量。签名在本地生成，不调用公网对象接口。SDK不启用全局报文日志，不记录配置或凭证；已有S3配置toString排除AK/SK，避免基类初始化/刷新摘要输出凭证。原生适配器禁用SDK隐式重试（maxErrorRetry=0），每次操作只有一个实际尝试，request/response或failure使用同一callId、attempt=1、稳定动作和数值elapsedMs；失败摘要WARN且继续保留因果上抛，HTTP边界负责最终异常。该选择避免写入未知结果的透明重发，失败由调用方显式处理。签名是本地计算，不记录为网络外呼。日志沿用当前encoder能力，不宣称message字段已经成为ES顶层结构化字段，不修改共享日志组件。后续如需连接复用，须另行设计配置刷新与在途请求安全关闭。

## 4. 测试环境切换与回退

提供 `script/deploy/supplyhub-test/2026-10-26-oss-internal-endpoint.sql`，仅针对已核验的主配置36、storage20、bucket=aifuli-mall-test、现有公网domain及原公网endpoint，以JSON_SET更新endpoint和region，不包含AK/SK、不替换整个JSON。执行前检查同region/VPC可达、旧值备份和影响范围，更新期望一行；回退脚本仅在endpoint仍为本次内网值时恢复公网endpoint及原空region。两脚本须在infra所属数据库执行，不能由供应链代码访问infra表。

代码发布与配置切换分开：先发布支持原生SDK的infra制品，再经管理端配置接口切换（优先，可立即清缓存），或维护窗口执行脚本并重启infra确保缓存与SDK切换。该配置作用于所有infra上传调用方及历史文件读取/删除，不能只验收某个供应商页面。保持公网domain及原对象key，历史图片仍应可访问。本轮完成本地代码和可审核脚本，未自动部署或执行共享数据库切换。

## 5. 验证与交付门禁

采用本机HTTP假OSS服务验证真实SDK发出OSS授权PUT、原始文件字节、Content-Type、对象key编码及GET/DELETE；验证失败不返回成功且响应资源关闭。无需真实凭证，不访问共享业务库。验证公开URL、私有GET和PUT签名均为公网host，默认domain不含internal，签名方法/有效期正确；验证现有S3客户端自动委托与其它提供商分支保留。验证旧S3配置JSON读写兼容。针对本次修改编译infra及直接依赖，并打包同样聚合infra的aifuli-server核对新增SDK运行依赖；不运行其它无关模块单测；供应链未改动，不把infra验证写成供应链全量门禁。

实机部署后另验：同一专用PNG上传、HTTP200且业务码0、对象实际大小与摘要一致、返回公网URL可读、历史图片可读、专用文件可删除；比较网关和infra耗时，分开记录本地假服务与真实OSS结果。内网HEAD成功只证明可达，不能作为内网上传提速已生效的证据。同步维护 `docs/集成测试.md`。
