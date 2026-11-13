# 微服务日志与 ELK 集成详细设计

> 日期：2026-10-04
> 状态：阶段一至阶段三已实施完成 / 验证通过
> 依赖前置：`docs/superpowers/specs/2026-10-01-pro143-elk-docker-compose-deployment-design.md`
> 目标环境：`pro143` 测试集群（`8.133.164.143` / `172.19.64.105`）及后续生产环境
> 2026-10-08 校准：本文描述既有集成实现；全系统统一准则以 `docs/superpowers/specs/2026-10-04-logging-standardization-spec.md` 为准。既有验证主要覆盖框架及试点，不表示八个独立进程全部接入、生产部署或新增字段契约已完成。

---

## 1. 背景与核心决策 (ADR)

### 1.1 背景
当前平台已按微服务架构解耦为 8 个独立服务进程（应用名为 `gateway-server`、`supply-chain-server`、`member-server`、`system-server`、`infra-server`、`movie-server`、`taobao-flash-channel`、`aifuli-server`）。在多进程分布式拓扑下，排查跨服务请求、排查异步事件与定位线上偶发异常亟需统一的集中式日志检索平台。
`pro143` 测试环境已于 2026-10-01 完成 ELK 8.17.0 基础环境搭建（ES 监听 9201，Kibana 监听 5601，Logstash 监听 5044 及 50000），现需制定应用日志与 ELK 栈对接的完整技术标准与集成规范。

### 1.2 核心决策矩阵

基于系统调研与多轮技术推演，确定以下架构决策：

| 决策编号 | 决策项 | 选定方案 | 决策依据与取舍说明 |
| :--- | :--- | :--- | :--- |
| **d1** | **日志采集架构** | **Logback TCP 异步直连 Logstash (50000 端口)** | 采用 `logstash-logback-encoder`。免除在每台宿主机部署维护 Filebeat 代理的运维成本，轻量高效，满足当前演进阶段的快速集中化需求。 |
| **d2** | **组件沉淀与配置** | **框架层统一沉淀至 `aifuli-spring-boot-starter-monitor`** | 在通用监控 Starter 中统一定义依赖与共享 Logback 模版。通过 `application.yaml` / 环境变量控制开关与连接端点，所有微服务独立进程一致复用。 |
| **d3** | **链路追踪与 MDC 治理** | **既有入站继承、Agent/UUID 兜底与 Feign 透传；目标统一平台编号** | 当前 Servlet 入站优先 Header，`TracerUtils` 则优先 Agent，encoder 从 MDC 读取；不能据此保证启用 Agent 时三者始终一致。目标由平台入口编号贯穿 Header/MDC/ELK，Agent 编号不同时单独关联，见全系统规范第 5 章；该修正尚待实施验证。 |
| **d4** | **背压保护与容灾策略** | **TCP 满队列非等待丢弃 + 本地文件双写 + 本地测试默认静默** | TCP 使用有界 RingBuffer、固定 `appendTimeout=0`，只保障满队列入队不等待，不保障整个日志调用零耗时；本地文件保留为排障兜底，但异步队列、关闭和磁盘故障下不承诺无损。本地与单元测试环境默认关闭 TCP 发送。 |
| **d5** | **ES 索引组织规则** | **按应用维度分流 (`app-logs-%{[app_name]}-%{+YYYY.MM.dd}`)** | Logstash 根据元数据 `app_name` 动态分流。Kibana 中支持以 `app-logs-*` 宽索引通配检索全链路，也支持按单一微服务隔离生命周期（如高频网关 vs 核心供链）。 |
| **d6** | **既有敏感数据保护边界（本次不设计）** | **保持已有业务规则** | 2026-10-08 全系统规范修订明确不设计或调整敏感信息策略；本次日志规范与集成校准不增加新保护组件，也不放宽现有保护规则。 |

---

## 2. 总体架构拓扑与数据流

### 2.1 端到端拓扑架构

```
 [客户端 / 前端]
        │
        │ HTTP 请求 (带或不带 trace-id)
        ▼
┌──────────────────┐
│  aifuli-gateway   │ ──(生成/透传 traceId, 写入 MDC)
└────────┬─────────┘
         │
         │ Feign / HTTP RPC (Header: trace-id)
         ▼
┌──────────────────────────────┐
│ aifuli-module-supply-chain   │ (TraceFilter / Feign 拦截器继承 traceId)
│ (及其他 7 个微服务进程)       │
└────────┬─────────────────────┘
         │
         ├─────────────────────────────────────────┐
         │ 1. 本地落盘 (RollingFileAppender)       │ 2. 异步网络传输 (LogstashTcpSocketAppender)
         ▼                                         ▼
   /data/logs/{app}.log                      [有界环形缓冲 RingBuffer: 8192]
  (故障兜底排查/本地持久化)                                 │
                                                   │ TCP 50000 (JSON Lines)
                                                   ▼
                                       ┌───────────────────────┐
                                       │   Logstash 8.17.0     │
                                       │ (动态解析 app_name /  │
                                       │  @timestamp 统一转换) │
                                       └───────────┬───────────┘
                                                   │
                                                   │ HTTP 9200
                                                   ▼
                                       ┌───────────────────────┐
                                       │ Elasticsearch 8.17.0  │
                                       │ app-logs-{app}-YYYY.MM│
                                       └───────────┬───────────┘
                                                   │
                                                   │ 检索查询 (5601)
                                                   ▼
                                       ┌───────────────────────┐
                                       │     Kibana 控制台     │
                                       │ (Index: app-logs-*)   │
                                       └───────────────────────┘
```

### 2.2 链路交互时序

```mermaid
sequenceDiagram
    autonumber
    actor User as 用户/前端
    participant GW as aifuli-gateway
    participant SC as supply-chain-server
    participant Logstash as Logstash (TCP 50000)
    participant ES as Elasticsearch (9201)

    User->>GW: 业务请求 /admin-api/...
    Note over GW: 1. TraceFilter 提取或生成 traceId<br/>2. 存入 MDC("traceId")
    GW->>SC: Feign 调用 (Header: trace-id=xxx)
    Note over SC: 1. TraceFilter 拦截提取 Header<br/>2. 存入 MDC("traceId")
    SC->>SC: 业务处理 (打日志 log.info("处理订单..."))
    Note over SC: Logback 输出：<br/>- 本地文件写入<br/>- 异步丢入 RingBuffer
    SC-->>Logstash: TCP 发送 JSON 数据帧 (含 traceId, app_name)
    SC-->>GW: 返回响应 (Header: trace-id=xxx)
    GW-->>User: 返回响应 (Header: trace-id=xxx)
    Logstash->>ES: 写入索引 app-logs-supply-chain-server-YYYY.MM.DD
```

---

## 3. 公共 Starter 模块设计 (`aifuli-spring-boot-starter-monitor`)

### 3.1 Maven 依赖引入
在 `aifuli-framework/aifuli-spring-boot-starter-monitor/pom.xml` 中引入 `logstash-logback-encoder`：

```xml
<!-- Logstash Logback 结构化日志编码器 -->
<dependency>
    <groupId>net.logstash.logback</groupId>
    <artifactId>logstash-logback-encoder</artifactId>
    <version>8.0</version>
</dependency>
```

> **版本兼容性说明**：
> 本工程基于 JDK 21 和 Spring Boot 3.5.x，Logback 版本为 1.5.x。`logstash-logback-encoder` 8.0 官方原生支持 Logback 1.5.x 与 Jackson 2.17+，无兼容性冲突。

### 3.2 配置属性定义 (`LoggingElkProperties`)

在 `aifuli-spring-boot-starter-monitor` 中增加配置绑定类：

```java
package com.aifuli.framework.tracer.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "aifuli.logging.elk")
public class LoggingElkProperties {

    /**
     * 是否开启 ELK Logstash TCP 日志推送
     */
    private boolean enabled = false;

    /**
     * Logstash TCP 主机地址
     */
    private String host = "127.0.0.1";

    /**
     * Logstash TCP 端口号
     */
    private int port = 50000;

    /**
     * 队列缓冲大小 (默认 8192)
     */
    private int ringBufferSize = 8192;

    /**
     * 重连延迟时间 (毫秒，默认 5000)
     */
    private int reconnectionDelay = 5000;
}
```

---

## 4. 全链路 TraceId 与 MDC 治理

### 4.1 TraceFilter 改造与 MDC 注入规范

集成前的 `TraceFilter`（位于 `aifuli-framework/aifuli-spring-boot-starter-monitor`）仅向响应头添加 SkyWalking 的 `traceId`，未写入 MDC，且无 JavaAgent 时为空。以下为 2026-10-04 集成示例，不替代当前源码；本次全系统规范确认的平台编号统一与入口原上下文恢复仍须后续实施。

```java
package com.aifuli.framework.tracer.core.filter;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import com.aifuli.framework.common.util.monitor.TracerUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 增强型 Trace 过滤器：
 * 1. 优先提取请求头中的 trace-id
 * 2. 其次获取 SkyWalking traceId
 * 3. 兜底自动生成 UUID (去横线)
 * 4. 存入 MDC 及响应 Header，并在请求结束时清理 MDC
 */
public class TraceFilter extends OncePerRequestFilter {

    public static final String HEADER_NAME_TRACE_ID = "trace-id";
    public static final String MDC_KEY_TRACE_ID = "traceId";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String traceId = request.getHeader(HEADER_NAME_TRACE_ID);
        if (StrUtil.isBlank(traceId)) {
            traceId = TracerUtils.getTraceId();
        }
        if (StrUtil.isBlank(traceId) || "[TID: N/A]".equalsIgnoreCase(traceId)) {
            traceId = IdUtil.fastSimpleUUID();
        }

        MDC.put(MDC_KEY_TRACE_ID, traceId);
        response.addHeader(HEADER_NAME_TRACE_ID, traceId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY_TRACE_ID);
        }
    }
}
```

### 4.2 Feign 跨微服务链路透传

在 `aifuli-framework/aifuli-spring-boot-starter-rpc` 中配置 Feign 请求拦截器 `TraceRequestInterceptor`：

```java
package com.aifuli.framework.rpc.core.interceptor;

import cn.hutool.core.util.StrUtil;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.slf4j.MDC;

public class TraceRequestInterceptor implements RequestInterceptor {

    private static final String HEADER_NAME_TRACE_ID = "trace-id";
    private static final String MDC_KEY_TRACE_ID = "traceId";

    @Override
    public void apply(RequestTemplate template) {
        String traceId = MDC.get(MDC_KEY_TRACE_ID);
        if (StrUtil.isNotBlank(traceId)) {
            template.header(HEADER_NAME_TRACE_ID, traceId);
        }
    }
}
```

### 4.3 S3：网关 WebFlux TraceId 所有权与 Reactor MDC 作用域

**问题与边界**：网关运行 WebFlux，§4.1 的 Servlet `TraceFilter` 不在网关请求链中。原 `AccessLogFilter` 仅把编号写进 Header 和访问日志 DTO/message；ELK encoder 从 `%mdc{traceId}` 取顶层字段，因此 message 内含编号不能证明顶层字段非空。本节只修网关的 Reactor 传播，不调整 CORS、ELK 配置或其它服务。

**入口所有权**：新增 Spring 管理、`Ordered.HIGHEST_PRECEDENCE` 的 `TraceWebFilter`，覆盖路由前的 WebFilter 链。每次请求优先复用非空请求 `trace-id`，否则生成无横线 UUID；同一编号存入 exchange attribute、请求单值 Header 与专用 Reactor Context key `aifuli.gateway.traceId`。`AccessLogFilter` 复用该编号；直接调用访问过滤器的单测兼容通过同一入口工具取得编号，但真实请求的 MDC 传播必须经过 WebFilter。网关响应 `trace-id` 由 WebFilter 所有，入口先 `set`，`beforeCommit` 再 `set`：即使下游追加相同或不同编号，提交时也只保留网关请求的一个值；禁止用第一项截断掩盖冲突。Spring 的 `ExceptionHandlingWebHandler` 位于 WebFilter 链之外，异常兜底不能从已退出的内层 Context 自动获得编号；`GlobalExceptionHandler` 使用共享 exchange attribute 重新进入同一 Context 作用域后再执行原处理逻辑，保持异常分类、正文保护与响应语义不变。

**桥接选型**：先核验本地 Maven 实际依赖与 Reactor 源码/API。受测基线为 Reactor 3.7.18 / Spring WebFlux 6.2.18；当前依赖树没有 Micrometer `context-propagation`。自动传播方案需要新增 ThreadLocalAccessor 依赖与全局自动传播开关，生命周期不能按命名 Hook 独立撤销；本次选择命名 `Hooks.onEachOperator` + `Operators.lift`，只管理网关自己的 Hook，不清空其它 Hook。仅包装 `onNext` 不够：必须覆盖 `onSubscribe`、`onNext`、`onError`、`onComplete` 和 Subscription 的 `request/cancel`。另外对普通 Mono/Flux 的订阅执行建立作用域，覆盖 scheduler 上的 `defer`/`fromCallable` 与过滤器链构造日志；不能假设信号回调自动包住订阅 Supplier。保留 ConnectableFlux/ParallelFlux 的 Reactor 类型，普通 Mono/Flux 采用非融合边界以保证 MDC 回调不被 fusion 的 `poll` 绕过；测试同时验证标量、范围、filter 与 scheduler 操作符不会破坏信号语义。该方案增加逐操作符包装开销，不承诺未经压测的吞吐指标。

**作用域不变量**：仅从当前 Subscriber Context 读取网关 key，不从工作线程的旧 MDC 推断 traceId。进入订阅、信号或控制回调时保存执行线程完整 MDC 快照，有 key 时覆盖 `traceId`，无 key 时移除 `traceId`（其它字段保留）；所有退出路径均在 `finally` 恢复完整原快照，原为空才 clear。这样嵌套请求、取消、异常与线程复用不会污染调用者或其它请求。Spring 初始化注册命名 Hook，销毁只撤销这个名字；已组装 Publisher 内的 wrapper 生命周期遵循 Reactor 装配语义，关闭后新装配链不再桥接。

**访问日志与敏感正文**：敏感正文保护分支仍直接透传原请求/响应流，不读取、缓存或重编码正文，不记录原始 query/body 或异常消息。真实访问日志在成功、异常、取消收尾都必须通过 Context 作用域获得顶层 traceId；普通正文分支也统一终止收尾，不能只在 `.then` 成功路径打印。不得借修追踪改动敏感路径范围或脱敏规则。

**验收与证据**：先用现有生产实现取得行为 RED（不是编译/fixture 错误），再最小修复 GREEN。测试调用真实 WebFilter/AccessLogFilter，通过真实 `LoggingEventCompositeJsonEncoder` 和 `%mdc{traceId}` 编码生产日志事件并解析顶层 JSON；覆盖成功、异步异常、取消、`publishOn/subscribeOn`、并发编号隔离、完整 MDC 恢复、onSubscribe/request/cancel、单值响应头最终提交及 Hook 独立生命周期。敏感路径保持现有凭据测试，并增加取消场景。Maven 使用固定 SHA archive 的 scratch 无旧 target 独占副本、`-pl aifuli-gateway -am`，归档命令、原始 RED/GREEN XML 与受测文件 SHA-256。此证据只证明本地网关行为和编码，不声称真实 Gateway→微服务→Logstash/ES 联调。

### 4.4 网关 HTTP 状态异常分级（2026-11-12）

生产 `/actuator/health`、`/actuator/gateway/routes` 在无 Actuator 端点的制品上进入静态资源兜底并抛出 `NoResourceFoundException`（属于 `ResponseStatusException`）；订单未匹配路由同样返回 404。这些请求拒绝不应被记录为未处理系统故障。`GlobalExceptionHandler` 对 4xx 状态只记录一次单行 WARN（动作、路径、方法及状态），不附异常对象；非 4xx 的既有 ERROR 分支保持，普通路径保留系统故障堆栈。标准订单和华昇回调继续使用既有安全路径，不输出 query、正文或异常 reason/cause，响应继续通用“请求失败”与 `Cache-Control: no-store`。不改变现有 HTTP 200 + CommonResult 的响应契约，不改 Reactor MDC Hook，也不为消除 404 擅自添加或公开 Actuator。

验证使用真实处理器，覆盖静态资源 404、普通状态 405、敏感路径 404、503 和非状态系统异常对照；核对业务码、单值 trace-id、WARN/ERROR 与堆栈，以及既有敏感输出保护。生产健康检查沿用现有 TCP 与启动日志，HTTP 200 但 CommonResult.code=404 不是健康通过；生产配置发布或网关制品替换、重启另行审批。

2026-11-12 用户后续明确授权生产发布及重启，pro106 Gateway 已于 20:40:08（北京时间）更新启动并 healthy。候选以原生产 JAR 为基线，仅替换异常处理类和 application.yaml，保留生产 Nacos 3.1.0 等全部依赖；同一候选完成 44 项回归及 27 次本地真实 HTTP 验证。生产探针确认订单负例及两个 Actuator 404 共八条单行 WARN，带对应 traceId，无本次 NoResourceFoundException 堆栈；未公开 Actuator、未改变 TCP 健康检查，未重启其他容器。实际证据见 `docs/集成测试.md` 的“2026-11-12 生产 Gateway 路由修正、制品发布与重启验收”；不扩展为全系统 ELK 验收。

---

## 5. Logback 配置模板与 Appender 规格

### 5.1 可复用 Logback 片段设计 (`logback-elk-appender.xml`)

在 `aifuli-spring-boot-starter-monitor` 的 `src/main/resources/` 中沉淀 `logback-elk-appender.xml`：

```xml
<included>
    <springProperty scope="context" name="APP_NAME" source="spring.application.name" defaultValue="unknown-service"/>
    <springProperty scope="context" name="ACTIVE_PROFILE" source="spring.profiles.active" defaultValue="default"/>
    <springProperty scope="context" name="ELK_ENABLED" source="aifuli.logging.elk.enabled" defaultValue="false"/>
    <springProperty scope="context" name="ELK_HOST" source="aifuli.logging.elk.host" defaultValue="127.0.0.1"/>
    <springProperty scope="context" name="ELK_PORT" source="aifuli.logging.elk.port" defaultValue="50000"/>
    <springProperty scope="context" name="ELK_RING_BUFFER_SIZE" source="aifuli.logging.elk.ring-buffer-size" defaultValue="8192"/>
    <springProperty scope="context" name="ELK_RECONNECTION_DELAY" source="aifuli.logging.elk.reconnection-delay" defaultValue="5000"/>

    <!-- 仅在显式开启 ELK 时定义并启动 Logstash TCP Appender，实现本地与未开启环境的物理静默 -->
    <if condition='property("ELK_ENABLED").equalsIgnoreCase("true")'>
        <then>
            <appender name="LOGSTASH_TCP" class="net.logstash.logback.appender.LogstashTcpSocketAppender">
                <destination>${ELK_HOST}:${ELK_PORT}</destination>

                <!-- 有界队列与背压保护 -->
                <ringBufferSize>${ELK_RING_BUFFER_SIZE}</ringBufferSize>
                <writeBufferSize>16384</writeBufferSize>
                <reconnectionDelay>${ELK_RECONNECTION_DELAY}</reconnectionDelay>

                <!-- 异步非阻塞：0ms 超时即队列满时直接丢弃，坚决不阻塞业务主线程 -->
                <appendTimeout>0</appendTimeout>

                <encoder class="net.logstash.logback.encoder.LoggingEventCompositeJsonEncoder">
                    <providers>
                        <timestamp>
                            <timeZone>Asia/Shanghai</timeZone>
                        </timestamp>
                        <pattern>
                            <pattern>
                                {
                                    "app_name": "${APP_NAME}",
                                    "env": "${ACTIVE_PROFILE}",
                                    "level": "%level",
                                    "thread": "%thread",
                                    "logger": "%logger{50}",
                                    "line": "%line",
                                    "traceId": "%mdc{traceId}",
                                    "message": "%msg",
                                    "stack_trace": "%throwable"
                                }
                            </pattern>
                        </pattern>
                    </providers>
                </encoder>
            </appender>
        </then>
    </if>
</included>
```

### 5.1.1 固定非等待契约与验证边界（评审修正）

- XML 的 `<appendTimeout>0</appendTimeout>` 固定为 0ms，不提供 `LoggingElkProperties.appendTimeout` 可调字段；该约束只保障 TCP 队列满时不等待，不保证整个日志调用零耗时或本地文件零阻塞。
- 使用实际 BOM 依赖，通过 Spring Boot `LogbackLoggingSystem.initialize` 加载 gateway/system/supply-chain 完整根配置；每个组合在独立 JVM 内运行，不污染 Surefire 全局 LoggerContext/System properties。真实 loopback 随机端口监听，覆盖 dev/true、dev/false、local/false、local/true，验证真实日志顶层 JSON 与本地文件 traceId，finally 关闭 context/socket/线程。
- 有限观察期内无连接，只证明该窗口没有连接，不能推出所有后台开销为零。local/true 在受测实际版本下，未被 root 引用的 Appender 被跳过；不将这一行为推断为所有版本保证，也不以 root 引用为空证明未实例化。
- 保留 `<if condition>` 弃用告警，暂不猜测替代 API；本轮只消除嵌套条件与 TCP Appender 未知 `neverBlock` 属性告警。
- 新完整配置测试直接 GREEN 属于补回归覆盖；RED 仅在独占验证副本将共享片段替换为 HEAD 基线的无条件定义后取得，并保留真实失败 XML。构建超时、编译失败或部分 XML 不得报告完整门禁全绿。

### 5.2 微服务根 Logback 整合 (`logback-spring.xml`)

各微服务进程（例如 `supply-chain-server`、`gateway`、`system-server` 等）的 `logback-spring.xml` 统一按以下结构引入：

```xml
<configuration>
    <!-- 控制台与文件基础定义（均包含链路追踪标识 traceId） -->
    <property name="CONSOLE_LOG_PATTERN" value="%d{yyyy-MM-dd HH:mm:ss.SSS} [%thread] %highlight(%-5level) %cyan(%logger{50}:%L) - [%X{traceId}] %msg%n"/>
    <property name="FILE_LOG_PATTERN" value="%d{yyyy-MM-dd HH:mm:ss.SSS} [%thread] %-5level %logger{50}:%L - [%X{traceId}] %msg%n"/>

    <!-- 本地控制台与滚动文件 Appender -->
    <include resource="org/springframework/boot/logging/logback/defaults.xml" />
    <include resource="logback-elk-appender.xml"/>

    <root level="INFO">
        <appender-ref ref="STDOUT"/>
        <appender-ref ref="ASYNC"/>
    </root>

    <!-- 仅在非本地环境且显式开启时挂载 TCP Appender（顶层条件避免 root 嵌套标签警告） -->
    <springProfile name="dev,test,prod">
        <if condition='property("ELK_ENABLED").equalsIgnoreCase("true")'>
            <then>
                <root level="INFO">
                    <appender-ref ref="LOGSTASH_TCP"/>
                </root>
            </then>
        </if>
    </springProfile>
</configuration>
```

---

## 6. Logstash 管道配置 (`script/deploy/elk/logstash/pipeline/logstash.conf`)

Logstash 管道将接收到的 TCP JSON 数据帧提取 `app_name`，并路由写入对应的 Elasticsearch 索引：

```text
input {
  beats {
    port => 5044
  }
  tcp {
    port => 50000
    codec => json_lines
  }
}

filter {
  # 统一处理时间戳
  if [timestamp] {
    date {
      match => [ "timestamp", "ISO8601", "yyyy-MM-dd HH:mm:ss.SSS" ]
      target => "@timestamp"
    }
  }

  # 兜底默认 app_name，防止字段缺失导致索引语法错误
  if ![app_name] {
    if [@metadata][beat] {
      mutate {
        add_field => { "app_name" => "%{[@metadata][beat]}" }
      }
    } else {
      mutate {
        add_field => { "app_name" => "default" }
      }
    }
  }

  # 强制转换为小写，确保符合 Elasticsearch 索引命名规范
  mutate {
    lowercase => [ "app_name" ]
  }
}

output {
  elasticsearch {
    hosts => ["http://elasticsearch:9200"]
    index => "app-logs-%{[app_name]}-%{+YYYY.MM.dd}"
  }
}
```

---

## 6.1 Elasticsearch 索引生命周期 (ILM) 与模板设计

为防止测试机 `pro143` 磁盘被持续生成的按天索引写满，在 Elasticsearch 中配置专用 ILM 策略与全局 Composable 模板：

1. **生命周期策略 (`app-logs-ilm-policy`)**：
   - **Hot 阶段**：`min_age: 0ms`，设置主分片调度优先级 `priority: 100`；
   - **Delete 阶段**：`min_age: 30d`，超过 30 天的历史日志索引自动触发物理删除，释放磁盘；
2. **索引模版 (`app-logs-template`)**：
   - 匹配模式：`app-logs-*`，优先级：`200`；
   - 参数配置：
     - `number_of_shards: 1`（单主分片）；
     - `number_of_replicas: 0`（单节点测试环境禁用副本，索引健康度由 Yellow 优化为 Green）；
     - `index.lifecycle.name: "app-logs-ilm-policy"`（新建索引自动挂载生命周期策略）。
3. **运维脚本**：
   - 配置文件沉淀于 `script/deploy/elk/elasticsearch/ilm/`；
   - 一键初始化脚本：`script/deploy/elk/init-elk-ilm.sh`。

---

## 7. 容灾、性能与防风暴规范

1. **TCP 满队列非等待契约**：
   `LogstashTcpSocketAppender` 在配置模板中固定 `<appendTimeout>0</appendTimeout>`，不提供可放大的等待配置；网络中断、实例重启或突发流量导致 RingBuffer 满时，新事件不等待队列空位而直接丢弃。此约束不等于整个日志调用零耗时，不覆盖序列化、控制台与本地文件队列/磁盘的等待和故障边界。
2. **磁盘文件双写防线**：
   本地保留 `RollingFileAppender`（10MB 切分、30 天历史基线）作为独立排障兜底。当前文件 AsyncAppender 队列为 512、discardingThreshold 为 0，队列满可能等待，强制退出、关闭未完成或磁盘故障可能丢失日志，不能承诺完备无损。目标容量上限和实际保留期按全系统规范 §6.1 及部署预算落实。
3. **环境物理隔离与本地静默**：
   `aifuli.logging.elk.enabled=false` 时共享片段条件阻断 TCP Appender 声明；local 与单测默认关闭。local/true 是不同边界：根配置不挂载引用，在受测版本跳过未引用 Appender 的初始化，不能推断为所有版本的保证。完整配置测试与有限 socket 观察窗口无连接只证明受测组合和窗口内静默，不宣称一切后台开销为零。
4. **日志防风暴机制**：
   高频路径（如定时任务轮询、消息消费重试）遵循工程规范第 6 条，采用按错误码聚合与抽样打印策略，避免大批量无意义刷屏造成 TCP 缓冲积压。

---

## 8. 实施路径与验证验收步骤

### 阶段一：框架层能力沉淀
1. 在 `aifuli-framework/aifuli-spring-boot-starter-monitor` 中引入 `logstash-logback-encoder:8.0`；
2. 升级 `TraceFilter`：增强 MDC 注入与 UUID 兜底生成逻辑；
3. 增加 `logback-elk-appender.xml` 共享配置模版；
4. 在 `aifuli-spring-boot-starter-rpc` 注入 `TraceRequestInterceptor` 实现 Feign 透传。

### 阶段二：Logstash 配置与管道升级
1. 更新 `script/deploy/elk/logstash/pipeline/logstash.conf`；
2. 在 `pro143` 执行热重载或重启 Logstash 容器：`docker compose restart logstash`；
3. 使用 `nc -vz 127.0.0.1 50000` 验证 TCP 监听就绪。

### 阶段三：微服务试点接入与验证
1. 优先在 `aifuli-gateway` 与 `aifuli-module-supply-chain-server` 引入配置；
2. 在 `application-dev.yaml` 中配置：
   ```yaml
   aifuli:
     logging:
       elk:
         enabled: true
         host: 172.19.64.105
         port: 50000
   ```
3. 发起端到端跨服务请求，在 Kibana (`http://8.133.164.143:5601`) 建立 `app-logs-*` 索引模式；
4. 检索特定 `traceId`，验证网关和供应链服务的日志能在同一时间线完整呈现。

### 阶段四：Elasticsearch 索引生命周期 (ILM) 策略上线与防爆盘保护
1. 在 ES 创建 `app-logs-ilm-policy`（30 天自动删除）；
2. 创建 `app-logs-template` 索引模版（单分片、零副本、自动挂载 ILM）；
3. 存量索引追溯绑定并验证健康度恢复为 Green；
4. 验证新建索引自动挂载 ILM 策略。

### 阶段五：文档归档
1. 同步更新 `docs/集成测试.md` 第 8 章节，追加端到端联调测试用例、ILM 运维命令与验证证据。

### 2026-10-08 全系统规范的后续落地边界

以上阶段保留既有试点实施路径；后续按 `docs/superpowers/specs/2026-10-04-logging-standardization-spec.md#10-分阶段落地与验收门禁` 推进，不能以既有阶段完成状态覆盖新增事项：

- 八个独立进程逐个验证根配置、依赖、真实启动和专用 logger 路由；现有配置接入主要覆盖 gateway、system、supply-chain。
- 新增结构化字段、显式 mapping、平台/Agent 编号分离、后台执行/来源关联及防风暴均待实施；当前 message 内键值不是可聚合的顶层字段。
- 当前按日索引加 30d ILM 删除，不是 rollover 或归档；ILM 年龄基于索引且后台执行，零副本仅用于单节点测试。Logstash 日期按 UTC 切分，本地显示时区不决定索引日期。
- 真实浏览器的 `trace-id` 可见性、环境隔离、生产容量与副本预算须按部署条件验证和批准，不在本次文档修订中部署或作通过声明。
- 新验收清单维护于 `docs/集成测试.md` §8.12；历史结果与待实施场景分别记录。
