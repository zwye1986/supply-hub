# 电影 RPC 契约模块

本模块提供服务寻址常量、`MovieBrowseApi` 八项只读供给查询及共享请求/响应 DTO，直接继承根 POM。
接口合同见 [电影 ToC 查询设计](../docs/superpowers/specs/2026-11-06-movie-toc-query-design.md)，验座与履约目标合同见 [电影总体设计](../docs/business/电影子系统与中台履约详细设计.md)第4.2、4.4节。

- 服务名：`movie-server`；RPC 前缀：`/rpc-api/movie`。
- 商城、供应链中台只能依赖本 API 模块，不能依赖电影 Server 或扫描其实现包。
- 调用方使用仓库统一版本 `${revision}`，并通过 `@EnableFeignClients(clients = {...})` 显式注册实际使用的接口。
- 电影金额使用人民币元 `BigDecimal`；DTO 不包含商城积分、租户定价或供应商密钥。
- DTO 字段涉及 MySQL 表时，注释与相应 DDL `COMMENT` 的业务含义保持一致。

查询内部前缀为 `/rpc-api/movie/browse`，使用独立 `X-Movie-Browse-Token`；普通接入应用经中台 `/open-api/movie/v1` 完成项目 HMAC 认证。场次展示价为最低有效 `netPrice`，不返回供应商成本。日期及场次时间固定 ISO 字符串，避免中台共享 EpochMillis 默认改变电影合同。验座报价、锁座及出票 RPC 仍按总体设计另行实现。
