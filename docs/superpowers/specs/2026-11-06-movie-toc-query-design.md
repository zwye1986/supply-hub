# 电影 ToC 供给查询接口详细设计

## 1. 已确认范围与访问链路

2026-11-06 用户确认：本次完成城市列表、热映/待映影片列表、影院列表/详情、影片详情、影院排期、影片场次查询；采用项目应用 HMAC 鉴权，展示售价取同一逻辑场次当前有效供给的最低 `netPrice`。不新增加价公式，不使用 `minSettlementPrice` 作为展示价。

访问链路为接入应用服务端 → 网关 → supply-chain-server 项目验签 → movie-server 受控查询 RPC。应用密钥只保存在接入应用服务端。复用中台既有凭证状态、生效窗口、时间戳、防重放与能力校验，八个操作均要求项目 ACTIVE、MOVIE 能力启用及 NONE scope；参数全部放 JSON 正文，拒绝 query string，签名覆盖原始正文。电影服务不读取中台表，也不增加凭证副本。

## 2. 对外 HTTP 合同

统一前缀 `/open-api/movie/v1`，全部使用 POST、`application/json`，响应为 `CommonResult<T>`。复用 `ProjectAppAuthSigner` 的十类头及契约版本 `1.0.0`，操作码精确匹配下表；buyerUserId/channelCode 留空。所有查询不生成订单、不选供应商、不外呼供应商实时接口。

| 后缀 | operationCode | 请求 DTO | 响应 |
| --- | --- | --- | --- |
| /cities/list | MOVIE_CITY_LIST | EmptyRequest `{}` | List<CityView> |
| /films/hot | MOVIE_FILM_HOT_LIST | FilmListRequest | PageResult<FilmView> |
| /films/soon | MOVIE_FILM_SOON_LIST | FilmListRequest | PageResult<FilmView> |
| /films/detail | MOVIE_FILM_DETAIL | FilmDetailRequest | FilmView |
| /cinemas/list | MOVIE_CINEMA_LIST | CinemaListRequest | PageResult<CinemaView> |
| /cinemas/detail | MOVIE_CINEMA_DETAIL | CinemaDetailRequest | CinemaView |
| /cinemas/schedules | MOVIE_CINEMA_SCHEDULE_LIST | CinemaScheduleRequest | PageResult<ScheduleView> |
| /films/shows | MOVIE_FILM_SHOW_LIST | FilmShowRequest | PageResult<ScheduleView> |

所有 DTO 为 `movie-api` 中 `com.aifuli.module.movie.api.dto.MovieBrowseDTO` 的嵌套 record，字段有中文语义注释。页码 pageNo 默认1、范围1..100000，pageSize 默认20、范围1..100。城市、影片和影院使用标准业务编码，不使用供应商 ID。

- EmptyRequest：无字段。
- FilmListRequest：cityCode（必填）、keyword（可选，最长100）、pageNo、pageSize。
- FilmDetailRequest：filmCode（必填）。
- CinemaListRequest：cityCode（必填）、keyword（可选）、regionName（可选）、filmCode（可选）、showDate（可选）、pageNo、pageSize；showDate 仅在指定 filmCode 时允许，防止忽略筛选条件。
- CinemaDetailRequest：cinemaCode（必填）。
- CinemaScheduleRequest：cinemaCode、showDate（均必填）、filmCode（可选）、pageNo、pageSize。
- FilmShowRequest：cityCode、filmCode、showDate（均必填）、cinemaCode（可选）、pageNo、pageSize。
- CityView：cityCode、cityName、pinYin、firstLetter、isHot。
- FilmView：filmCode、filmName、posterUrl、duration、publishDate、director、castActors、intro、filmType、score、isPresell。
- CinemaView：cinemaCode、cinemaName、cityCode、cityName、regionName、address、longitude、latitude、phone。
- ScheduleView：showGroupId、cityCode、cinemaCode、cinemaName、filmCode、filmName、posterUrl、hallName、versionType、showDate（LocalDate）、showTime、closeTime、stopSellTime（后三项 LocalDateTime，Asia/Shanghai）、standardSalePriceYuan（BigDecimal，人民币元两位小数）。

跨进程时间 JSON 合同固定为 ISO 字符串：LocalDate 为 yyyy-MM-dd，场次三个 LocalDateTime 字段使用 ISO_LOCAL_DATE_TIME（保留已有毫秒精度），语义时区为 Asia/Shanghai。中台共享 Jackson 当前默认把 LocalDateTime 按主机时区解析/输出 EpochMillis，与电影默认 ISO 不一致；故仅在电影共享 DTO 上显式指定 JSR310 序列化/反序列化器及 STRING 形态，避免远端 ISO 被共享反序列化器静默解析为1970年。不得修改全局 Jackson 或依赖部署主机默认时区。

日期按 ISO yyyy-MM-dd 传递。分页返回 total 与 list，排序包含编码或逻辑场次 ID，保证同数据集分页稳定。主数据详情不存在或已停用返回 NOT_FOUND；非法字段及组合返回 BAD_REQUEST。上游配置或数据库故障明确失败，不能变为空成功。

## 3. 主数据与在售语义

城市列表只读取启用城市，按热门优先、首字母、cityCode 排序。热映列表为该启用城市中拥有当前有效在售排期、上架且 isPresell=NOW_SHOWING 的影片。待映列表读取上架且 isPresell=PRESELL 的影片主数据，不要求已有排期，以保留未排片待映影片；cityCode 仍须对应启用城市。沿用现有影片状态投影，不在本次修改同步的状态优先规则。

影院列表只包含启用城市下营业影院，可按名称、行政区筛选；指定 filmCode 时仅返回有对应在售排期的影院，可进一步指定日期。影片/影院详情不返回数据库主键、状态管理字段及供应商映射；影院所属城市停用时详情不可见。全部 MySQL 条件复用 MyBatis Plus LambdaWrapper，不新增注解 SQL。

`MovieCatalogQueryService` 提供 `cities()`、`hotFilms(FilmListRequest)`、`soonFilms(FilmListRequest)`、`filmDetail(FilmDetailRequest)`、`cinemas(CinemaListRequest)`、`cinemaDetail(CinemaDetailRequest)`；供 controller 与排期服务复用的 `requireCity(String)`、`requireFilm(String)`、`requireCinema(String)` 返回已校验的标准 DO。

## 4. 在售读取与逻辑场次聚合

新增只读 `MovieBrowseScheduleRepository`，复用 `MovieSupplierAccountProvider.accounts()` 每请求一次取得当前渠道选择、已启用账号和发布版本；空渠道返回空供给，配置 RPC 故障直接失败。采集渠道选择沿用 `movie.supply.enabled-channels`，本次不引入未实现的项目账号绑定或项目加价能力。已认证且开通 MOVIE 的项目查询同一平台供给池。

仓库提供 `filmCodes(String cityCode)`、`cinemaCodes(String cityCode, String filmCode, LocalDate showDate)`、`schedules(String cityCode, String cinemaCode, String filmCode, LocalDate showDate, int pageNo, int pageSize)`。前两项返回 List<String>；schedules 返回 PageResult<ScheduleView>。同一仓库调用只冻结一次当前时刻、停售提前量和账号版本集合。

MongoDB 查询固定 primary/majority，条件含 schemaVersion=2、supplyEnabled != false、showTime > now+动态停售提前量，按 channel/accountRef/configVersion 精确 OR 限定。聚合前只保留当前 MySQL 中启用城市、营业影院、上架影片及启用渠道映射，防止同步快照中的旧启用状态暴露已下架数据。只返回查询所需展示字段，不读取或序列化供应商成本、账号、原始 ID、原始分区价。

影院排期与影片场次共用相同聚合：按 showGroupId 去重，展示价取组内最低 netPrice；同价按源 _id 稳定选取展示元数据；开场/逻辑键定义继续沿用既有归一规则。候选分组不保证跨供应商物理场次相同，本次仅供浏览，不能替代后续验座。输出按 showTime、cinemaCode、showGroupId 稳定排序，在 MongoDB 聚合中分组后分页和统计，禁止将城市全量场次加载到应用后分页。动态停售时间为 showTime-提前量，结果不回写数据库。

`MovieScheduleQueryService` 提供 `cinemaSchedules(CinemaScheduleRequest)` 和 `filmShows(FilmShowRequest)`，先复用主数据校验，再调用上述仓库。

## 5. 内部 RPC 与安全

`movie-api` 新增 `MovieBrowseApi`，Feign contextId=movieBrowse，服务名沿用 RpcConstants.NAME，八个后缀与公开端一致，内部前缀 `/rpc-api/movie/browse`，每方法第一个参数为 `@RequestHeader("X-Movie-Browse-Token") String token`、第二个为 `@Valid @RequestBody` 对应请求。方法名 cities、hotFilms、soonFilms、filmDetail、cinemas、cinemaDetail、cinemaSchedules、filmShows。

中台显式注册该 Feign，消费 `movie.browse.rpc-token`，默认要求下游 HTTPS；仅受控本地联调可设置 `movie.browse.rpc-require-https=false`。电影入站精确匹配八个 POST 路径并恒定时间比对同名独立令牌（32..512字符），默认要求 HTTPS，无令牌或不满足条件返回401，其他路径继续拒绝。不复用含供应商密钥的配置 RPC 令牌，不开放 RPC 通配路径。内部接口不信任请求中的 projectId；平台供给无项目私有数据，中台仍必须在控制器中读取可信项目上下文，认证关闭时失败关闭。

### 5.1 MOVIE 能力开通与前向迁移

现有项目能力表与能力审计表的 CHECK 只允许 STANDARD_PRODUCT/O2O/INSTORE，现有管理写入口也只允许标准品，无法直接开通电影查询。本次以新的 Liquibase 前向变更扩展两表能力 CHECK，保留既有变更集与审计历史。项目能力管理沿用既有权限、乐观锁版本和审计流程，仅增加 MOVIE 查询能力的开通/停用；不新增电影采购账户、订单、路由或定价模板。原有标准品管理路径与语义保持不变，不开放任意能力字符串写入。

发布须先在独立供应链库执行该前向迁移，再通过既有能力管理开通指定项目 MOVIE。未迁移、未开通或停用时签名查询继续失败关闭，不能自动开通全部项目。电影库不变。该能力配置与鉴权变更纳入供应链适用单元、契约、架构及真实 MySQL 集成门禁，未执行门禁按 NOT_RUN 记录。

本轮影响 gateway 的新增精确路由、供应链的显式 RPC 与项目操作登记、电影独立安全链；不改既有凭证解析、数据源、事务和其它场景。更新适用的供应链契约、安全与架构门禁；新路径遵循现有日志保护，错误不能回显内部账号或第三方报文。HTTP 查询只读，不承诺 MySQL/Mongo 跨库快照隔离。

## 6. 验证约束

遵守工作区要求不执行 Maven/Gradle 构建，电影模块不新增自动化单测；通过独立临时运行场景验证聚合、分页、停售边界与价格规则，清理临时脚本。供应链新增认证行为应覆盖签名篡改、能力未开通、重放及关闭认证时拒绝，按实际可执行环境记录结果。运行态缺基础设施或编译制品时明确记录验证限制，不把静态解析视为端到端通过。详细联调步骤与实际证据维护在 `docs/集成测试.md`。
