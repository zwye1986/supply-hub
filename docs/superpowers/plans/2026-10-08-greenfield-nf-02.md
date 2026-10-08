# 新项目 NF-02：Outbox 投递资格与结果真实性实施计划

> **For agentic workers:** 使用 `executing-plans` 在当前会话逐任务执行并设检查点；用户若明确选择委派，再使用 `subagent-driven-development`。步骤使用复选框跟踪。不得自动提交、推送、部署或跨片。

**Goal:** 让现有 Outbox 引擎尊重真实执行资格及状态转换结果，消除未投递却发布和旧执行者误清续租。

**Architecture:** 只改现有引擎及两条测试路径，复用独立供应链 claim 事务服务与旧 LOCAL Handler。引擎内登记按事件 ID、token 和实例绑定；数据库失格与技术异常分开处理，不把旧 Handler 改成事务型。

**Tech Stack:** Java 21、Spring、MyBatis Plus、JUnit 5、Mockito、AssertJ、Logback ListAppender、Maven Surefire/Failsafe、Testcontainers MySQL 8.4。

---

## 1. 已确认规格、范围与执行约定

用户已回复「确认」，随后选择「1」当前会话按检查点实施并要求继续。书面规格为 `docs/superpowers/specs/2026-10-08-greenfield-nf-02-outbox-delivery-design.md`，不降低其条款。基线 HEAD 为 `1e6b414ebdd1b1d1947f14bafa307f1dcb6b2039`，分支 `pi/worktree-740035`。三文件已实现并验证；过程偏差及当前停止点见 §9，不委派、不提交／推送。下方勾选表示已取得对应实施或核验证据，不表示独立审查／全计划验收；有过程缺口的组合项保留未勾选。

**精确代码文件：**

- 修改 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/com/aifuli/module/supplychain/infrastructure/outbox/OutboxDeliveryEngine.java`：资格门禁、三种集中错误码、异常阶段隔离、登记与清理、安全限频诊断。
- 新增 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/infrastructure/outbox/OutboxDeliveryEngineTest.java`：同包单测，真实引擎／注册器，mock claim 和调度器，闩锁控制执行窗口，日志安全断言。
- 修改 `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/infrastructure/TimerOutboxInboxIntegrationTest.java`：保留原 Timer／Inbox／LOCAL 场景，增加真实代理及 MySQL 引擎门禁场景。

其余代码、配置和迁移是保护集合；已有 `docs/research/` 不改不纳入。文档允许更新本计划、NF-02 规格、新项目主设计、B0 主设计页首、业务推进计划及 `docs/集成测试.md` §7.89。任何额外文件需要先报明确增量并确认。

不增加新的公共投递 API。实现时 `deliver(OutboxEventDO)`、登记／续租／清理方法可保留包内供同包单测调用；初始 RED 对原 private 方法用 `ReflectionTestUtils.invokeMethod`，不先改生产可见性来制造 RED。跨包集成测试也用测试反射桥，不增加生产旁路。引擎本身不得新增 `@Transactional`；所有 claim 调用仍经真实代理短事务，工作方法不得在外层写事务中运行。

## 2. Task 0：固定基线与隔离构建证据

**Files:** 仓外证据根及构建副本；本任务不改代码。

- [x] 核 `git status --short`、`git diff --cached --exit-code` 和 `git rev-parse HEAD`，确认只有已知文档与原有研究目录；有未知变更先停报。
- [x] 确认 JDK21、Maven 与 Docker；版本／Docker 错误不记成测试 RED。

```sh
/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin/java -version
mvn -version
docker info
```

- [x] 在下方证据根新建独占目录；若已经存在，改用新后缀并记录，不覆盖历史结果。执行工具的 workdir 设为对应副本，不使用全局 `cd` 或更换当前 Git 工作树。

```python
from pathlib import Path
import subprocess, tarfile

root = Path('/private/var/folders/wj/93_mbx6x3ng3l7y3ldyhs6b80000gn/T/opencode/nf-02-20261008')
root.mkdir(exist_ok=False)
archive = root / 'baseline.tar'
subprocess.run(['git', 'archive', '--format=tar', '-o', str(archive),
                '1e6b414ebdd1b1d1947f14bafa307f1dcb6b2039'], check=True)
work = root / 'build'
work.mkdir()
with tarfile.open(archive) as source:
    source.extractall(work, filter='data')
```

- [x] 对全仓已跟踪非文档文件生成 SHA256 保护清单；每轮只把三条候选的当前工作区字节覆盖到副本，不复制 `.git`、原仓 `target` 或其他未跟踪文件。初始 RED 仅覆盖新增测试；原引擎字节必须与 HEAD 一致。
- [x] 单轮日志及 XML 放在 `runs/<唯一轮次>/`，RED 期望行为断言失败、GREEN 期望 0。命令不得管道到 tee 后丢真实退出码。

```python
import os, shutil, subprocess
from pathlib import Path

root = Path('/private/var/folders/wj/93_mbx6x3ng3l7y3ldyhs6b80000gn/T/opencode/nf-02-20261008')
run = root / 'runs' / '01-start-lost-red'
run.mkdir(parents=True, exist_ok=False)
env = dict(os.environ, JAVA_HOME='/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home')
env['PATH'] = env['JAVA_HOME'] + '/bin:' + env['PATH']
server = 'aifuli-module-supply-chain/aifuli-module-supply-chain-server'
cmd = ['mvn', '-o', '-B', '-ntp', '-pl', server, '-am',
       '-Dtest=OutboxDeliveryEngineTest#lostStartDoesNotDispatchOrRenew',
       '-Dsurefire.failIfNoSpecifiedTests=false', 'test']
(run / 'command.txt').write_text('\n'.join(cmd) + '\n')
with (run / 'maven.log').open('wb') as log:
    result = subprocess.run(cmd, cwd=root / 'build', env=env, stdout=log, stderr=subprocess.STDOUT)
(run / 'exit-code.txt').write_text(str(result.returncode) + '\n')
reports = root / 'build' / server / 'target/surefire-reports'
if reports.is_dir():
    shutil.copytree(reports, run / 'surefire-reports')
```

后续轮次变更唯一目录及选中方法；每轮前清理副本内该插件旧 XML，避免旧方法累计冒充本轮执行，不删除仓库或历史证据。离线依赖缺失可改为在线构建并记录，不改 POM。

## 3. Task 1：启动失格门禁与正常 LOCAL

**Files:** 引擎、新增引擎单测。

- [x] 在新增测试建立 fixture：真实 `OutboxDispatchHandlerRegistry(List.of(handler))`；mock claim；mock `ScheduledThreadPoolExecutor` 返回 mock future。反射设置引擎 `workers` 和 `running`，无真实后台 scanner。`workerId` 用反射读取，不硬编码生产随机值。

```java
private OutboxEventDO event(String type, long token, int attempts, int maxAttempts) {
    return OutboxEventDO.builder().id(1L).eventId("NF02_EVENT")
            .targetType(type).targetName("nf02-local").payloadJson("{}")
            .fencingToken(token).attemptCount(attempts).maxAttempts(maxAttempts).build();
}

@Test
void lostStartDoesNotDispatchOrRenew() {
    OutboxEventDO event = event("LOCAL", 1L, 1, 3);
    when(claim.markDelivering(1L, 1L, workerId)).thenReturn(false);
    ReflectionTestUtils.invokeMethod(engine, "deliver", event);
    verify(handler, never()).dispatch(any());
    verify(claim, never()).publish(anyLong(), anyLong(), anyString());
    verify(claim, never()).fail(anyLong(), anyLong(), anyString(), anyString(), any(), anyBoolean());
    verify(workers, never()).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
}
```

- [x] 按 Task 0 的命令运行该原实现 RED：必须失败在 Handler 或续租被错误调用，不能失败在 mock／反射／编译；归档原 XML。
- [x] 最小修改 `deliver`：先调用启动，false 直接 return；成功之后才启动原续租。此步仅封闭启动门禁，不先横向实现所有错误分支。

```java
long fencing = event.getFencingToken();
if (!claimService.markDelivering(event.getId(), fencing, workerId)) {
    return;
}
scheduleRenewal(event.getId(), fencing);
```

- [x] 同断言 GREEN；加入正常 LOCAL 控制，用 `InOrder` 验启动→Handler→publish、publish true。加入启动 SQL 异常，断言原异常保留、Handler／续租／publish／fail 均零调用。
- [x] 保留这一检查点源码／哈希；不得提交。

## 4. Task 2：未实现目标、失败结果及不确定提交

**Files:** 同一引擎和单测。

- [x] 增加 HTTP、RPC、未知目标参数化负例，启动 true、fail true；断言没有 Handler／publish，fail errorCode 为 `OUTBOX_TARGET_NOT_SUPPORTED`。HTTP 原实现必须出现伪 publish 的 RED；RPC 原错误码不符可分别记录 RED。

```java
@ParameterizedTest
@ValueSource(strings = {"HTTP", "RPC", "UNRECOGNIZED"})
void unsupportedTargetIsNeverPublished(String type) {
    when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
    when(claim.fail(eq(1L), eq(1L), eq(workerId), anyString(), any(), eq(false))).thenReturn(true);
    ReflectionTestUtils.invokeMethod(engine, "deliver", event(type, 1L, 1, 3));
    verify(handler, never()).dispatch(any());
    verify(claim, never()).publish(anyLong(), anyLong(), anyString());
    verify(claim).fail(eq(1L), eq(1L), eq(workerId),
            eq("OUTBOX_TARGET_NOT_SUPPORTED"), any(Duration.class), eq(false));
}
```

- [x] 集中定义三个码，避免以异常类名作为业务错误码；按下方分派顺序失败处理，删除 HTTP 日志即成功分支。保留 `nextBackoff` 原算法与预算取值。

```java
private static final String OUTBOX_TARGET_NOT_SUPPORTED = "OUTBOX_TARGET_NOT_SUPPORTED";
private static final String OUTBOX_HANDLER_NOT_FOUND = "OUTBOX_HANDLER_NOT_FOUND";
private static final String OUTBOX_HANDLER_FAILED = "OUTBOX_HANDLER_FAILED";
```

分派步骤：非 LOCAL 调用 `recordFailure(event, OUTBOX_TARGET_NOT_SUPPORTED, null)` 后返回；LOCAL 查找为空调用缺 Handler 错误后返回；仅在 `handler.dispatch(event)` 周围 catch 业务异常并调用失败转换；publish 放在该 catch **之外**。固定码日志代替原异常文本。

- [x] 新增 publish 提交异常负例；原实现调用 fail 必须 RED。断言异常原样传播且无 fail，另加 publish false 不补 fail／不记成功，publish true 正常。

```java
@Test
void publishExceptionDoesNotBecomeBusinessFailure() {
    RuntimeException uncertain = new IllegalStateException("NF02_SECRET_COMMIT");
    when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
    when(claim.publish(1L, 1L, workerId)).thenThrow(uncertain);
    assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 1, 3)))
            .isSameAs(uncertain);
    verify(claim, never()).fail(anyLong(), anyLong(), anyString(), anyString(), any(), anyBoolean());
}
```

- [x] 实现 `recordFailure`：false 不记录 RETRY／DEAD，true 返回后才记录结果；SQL 异常保留自身及原 Handler 因果。最终该方法在 Task 3 登记已失格时由调用方跳过。

```java
private void recordFailure(OutboxEventDO event, String errorCode, Exception handlerFailure) {
    boolean dead = event.getAttemptCount() >= event.getMaxAttempts();
    final boolean changed;
    try {
        changed = claimService.fail(event.getId(), event.getFencingToken(), workerId,
                errorCode, nextBackoff(event.getAttemptCount()), dead);
    } catch (RuntimeException stateFailure) {
        IllegalStateException combined = new IllegalStateException("OUTBOX_FAILURE_TRANSITION_FAILED", stateFailure);
        if (handlerFailure != null && handlerFailure != stateFailure) {
            combined.addSuppressed(handlerFailure);
        }
        throw combined;
    }
    if (!changed) {
        return;
    }
    if (dead) {
        log.warn("Outbox DEAD 已确认：eventId={}, attempt={}, code={}",
                event.getEventId(), event.getAttemptCount(), errorCode);
    } else {
        log.debug("Outbox RETRY 已确认：eventId={}, attempt={}, code={}",
                event.getEventId(), event.getAttemptCount(), errorCode);
    }
}
```

已确认退避／死信是对 Handler 异常的恢复处理，不是吞异常；转换失败用 cause/suppressed 保留两者，不重入失败转换。false 分支的安全失格诊断在 Task 4 完成。

- [x] 在 fail mock 的 Answer 内断言结果日志尚未出现，返回 true 后才有结果；false／抛异常无 DEAD 日志。加入 Handler 失败稳定码、缺 Handler、最后预算、fail 自身抛异常只调用一次及因果双保留。
- [ ] 对本任务方法逐项定向 RED/GREEN；随后运行整个 `OutboxDeliveryEngineTest` GREEN，归档而不提交。

实际：HTTP／RPC／未知目标和publish异常有03→04证据；失败结果先后、缺Handler及因果双保留等为实现后补充直接GREEN，逐项RED不完整，保留未勾选。

## 5. Task 3：实例绑定续租及生命周期竞态

**Files:** 同一引擎和单测。内部类型只定义在引擎内，不新增 bean／类文件。

- [x] 先增加旧 token 清理新 future 负例：两次调用原 `scheduleRenewal(1L, token)` 分别返回 f1/f2，清理旧身份后断言 f2 从未 cancel；原实现按 ID 清理必须 RED。保存原接口反射版断言；接口切换后保留原证据，新增最终实例断言，不冒称整个测试文件字节相同。
- [x] 用不可变 key 和登记对象替换 ID→future Map，绑定前关闭必须立即取消后绑定的 future。最小登记对象如下，关键字段全由同步方法访问：

```java
record LeaseKey(Long id, long fencingToken) {}

static final class LeaseRegistration {
    final LeaseKey key;
    private java.util.concurrent.ScheduledFuture<?> future;
    private boolean closed;
    private boolean lost;
    private Exception lastRenewalFailure;

    LeaseRegistration(LeaseKey key) { this.key = key; }
    synchronized void bind(java.util.concurrent.ScheduledFuture<?> value) {
        if (closed) value.cancel(false); else future = value;
    }
    synchronized void close(boolean leaseLost) {
        closed = true;
        lost |= leaseLost;
        if (future != null) future.cancel(false);
    }
    synchronized boolean closed() { return closed; }
    synchronized boolean lost() { return lost; }
    synchronized void remember(Exception failure) { lastRenewalFailure = failure; }
    synchronized Exception failure() { return lastRenewalFailure; }
}
```

- [x] 定义 `ConcurrentHashMap<LeaseKey, LeaseRegistration> leases`；`scheduleRenewal(Long id, long fencing)` 返回本次登记或 null。登记／stop 的 Map 集合操作使用同一 `synchronized (leases)` 锁，不在锁内调用 DB 或等待线程终止：

```java
LeaseRegistration registration = new LeaseRegistration(new LeaseKey(id, fencing));
synchronized (leases) {
    if (!running.get() || leases.putIfAbsent(registration.key, registration) != null) {
        return null;
    }
}
try {
    long period = properties.getRenewInterval().toMillis();
    registration.bind(workers.scheduleWithFixedDelay(() -> renew(registration),
            period, period, TimeUnit.MILLISECONDS));
    return registration;
} catch (RuntimeException schedulingFailure) {
    cancelRenewal(registration, false);
    throw schedulingFailure;
}
```

- [x] 定义 `cancelRenewal(LeaseRegistration registration, boolean lost)`：先关闭本次实例，再 `leases.remove(registration.key, registration)`；调用方仅清理自己拿到的非 null 实例。重复登记／stop 后 null 返回不进入 Handler、不清他人实例。

```java
void cancelRenewal(LeaseRegistration registration, boolean lost) {
    registration.close(lost);
    leases.remove(registration.key, registration);
}

void renew(LeaseRegistration registration) {
    if (registration.closed()) return;
    try {
        if (!claimService.renewLease(registration.key.id(), registration.key.fencingToken(),
                workerId, properties.getLeaseDuration())) {
            cancelRenewal(registration, true);
        }
    } catch (RuntimeException technicalFailure) {
        registration.remember(technicalFailure);
        // 此处由 Task 4 的安全限频诊断记录固定 RENEW_TECHNICAL 类别；不打印异常文本。
        // 不取消登记、不立即重试：周期任务继续，数据库裁决有效租约。
    }
}
```

- [x] 在 `deliver` 中取得 registration 后，Handler 前检查 `closed()`；Handler 返回／异常后检查 `lost()`，已失格不 publish／fail；finally 只 `cancelRenewal(registration, false)`。stop 导致 closed 但非 lost，已开始的 Handler 不强制中断，完成是否可写仍由服务当前读决定。
- [x] stop 在停止领取后、等待业务结束**之前**：同 Map 锁取快照并清 Map，逐实例 close(false)，再沿用原 shutdown／30 秒等待。stop 与延迟登记共用锁和 running 检查；future 在 close 后绑定即取消。保留不改数据库状态。
- [x] 使用 mock future 和可控周期 Runnable 确定性验证 true、false、异常→下一周期 true；异常记在登记中，false 标 lost 且 cancel，技术异常不 cancel。Handler Answer 中调用已捕获周期任务，分别验证后续 publish／fail 被抑制。

```java
AtomicReference<Runnable> tick = new AtomicReference<>();
doAnswer(invocation -> {
    tick.set(invocation.getArgument(0));
    return future;
}).when(workers).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), eq(TimeUnit.MILLISECONDS));
when(claim.renewLease(eq(1L), eq(1L), eq(workerId), any()))
        .thenThrow(new IllegalStateException("NF02_SECRET_RENEW")).thenReturn(true).thenReturn(false);
```

- [x] 用闩锁控制 schedule 返回 future 之前的 stop，验证后绑定取消；测试执行器 finally shutdown，每个 Future.get／latch await 使用 5 秒上限，不用裸 sleep。
- [x] 验相同 key putIfAbsent 不覆盖，旧实例条件 remove 不删新实例、旧 token 不取消新 token；调度抛异常不 dispatch／不 fail／不残留登记。登记不存在不是业务失败。
- [ ] 每组 RED/GREEN 后再跑单测全类；保留字节和断言差异，不新增线程池／容量治理或提交。

实际：主要竞态05／06／07→08有证据；同key旧实例替换、登记重复投递及调度异常等是随后直接GREEN，未每组定向RED，保留未勾选。

## 6. Task 4：异步异常出口、结果日志与中文契约

**Files:** 同一引擎和单测。

- [x] 把扫描提交改为 `workers.submit(() -> deliverSafely(event))`。`deliver` 保持技术异常向外传播；安全边界明确采用持久行恢复，不调用额外 fail／dispatch。固定诊断类别为 SCAN_TECHNICAL、DELIVERY_TECHNICAL、RENEW_TECHNICAL、LEASE_LOST，门控用定长 `AtomicLong` 数组／枚举，不按事件创建无界 Map。

```java
void deliverSafely(OutboxEventDO event) {
    try {
        deliver(event);
    } catch (RuntimeException technicalFailure) {
        // 恢复处置：不重写结果；deliver 的 finally 已关闭本次续租，
        // 源状态可能已提交，交给后续数据库当前读／过期回收裁决。
        diagnoseTechnical(event, technicalFailure);
    }
}
```

`diagnoseTechnical` 调用下方 `diagnose`，类别固定为 DELIVERY_TECHNICAL；scan 和 renew 分别用其固定类别。类型分类有界遍历真实 cause，不改／清空异常链，测试直接断言；输出仅固定类别＋eventId／ID／attempt。此边界已采取持久恢复处置，不能写空 catch 或只打印 e.toString。续租记忆保持最近一项，随登记释放，不新增跨任务异常缓存。

```java
enum DiagnosticCategory { SCAN_TECHNICAL, DELIVERY_TECHNICAL, RENEW_TECHNICAL, LEASE_LOST }

private final java.util.concurrent.atomic.AtomicLong[] diagnosticTimes =
        java.util.stream.IntStream.range(0, DiagnosticCategory.values().length)
                .mapToObj(i -> new java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE))
                .toArray(java.util.concurrent.atomic.AtomicLong[]::new);

void diagnoseTechnical(OutboxEventDO event, Exception failure) {
    diagnose(DiagnosticCategory.DELIVERY_TECHNICAL, event, failure);
}

void diagnose(DiagnosticCategory category, OutboxEventDO event, Exception failure) {
    java.util.concurrent.atomic.AtomicLong gate = diagnosticTimes[category.ordinal()];
    long now = System.nanoTime();
    long previous = gate.get();
    if (previous != Long.MIN_VALUE && now - previous < TimeUnit.SECONDS.toNanos(30)) return;
    if (!gate.compareAndSet(previous, now)) return;
    log.warn("Outbox 安全诊断：category={}, eventId={}, id={}, attempt={}, reason={}",
            category, event == null ? null : event.getEventId(),
            event == null ? null : event.getId(), event == null ? null : event.getAttemptCount(),
            failure == null ? "QUALIFICATION_LOST" : technicalReason(failure));
}

static String technicalReason(Throwable failure) {
    java.util.Set<Throwable> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    Throwable current = failure;
    for (int depth = 0; current != null && depth < 16 && seen.add(current); depth++) {
        if (current instanceof java.sql.SQLException) return "SQL_FAILURE";
        current = current.getCause();
    }
    return "EXECUTION_FAILURE";
}
```

限频 gate 只决定诊断呈现，不决定续租／恢复或源状态；renew 已保留真实异常，deliver 异常穿出内部方法再由持久恢复出口处置。配置默认值仍不变。技术类别名称集中在 enum，稳定 reason 字符串集中在此分类方法，不能散落第三方报文。

- [x] `scan` 原 `e.toString` 改为同类固定安全诊断；不改 scanner 调度策略。续租 catch 接入安全诊断，业务失格分支接入 LEASE_LOST 类别；各 30 秒独立限频，不使用原 nano 0 导致第一次无日志的隐含假设。
- [x] 在测试挂 Logback ListAppender，临时 DEBUG、finally 恢复级别并摘 appender；检查 formattedMessage、argumentArray、ThrowableProxy 三个出口。秘密哨兵放 targetName、payload 和异常链，不能仅检查格式串。
- [x] 对失败结果日志先后、失格无假 DEAD、异步 publish 不确定无 fail、相同类别限频／不同类别独立、异常因果保留逐项断言；重复周期异常不得自动终止 future。
- [x] 引擎类、deliver、失败处理、续租登记、stop 和异步出口补中文职责／不变量注释，链接 NF-02 设计 §3／§4；不把 future cancel 解释成业务或远程操作已撤回。
- [ ] 整类单测 GREEN，确认代码仍只有三条候选，无保护文件漂移，设第二检查点；不提交。

实际：13／14轮整类GREEN及用户更新已给出，但全保护清单的字节核验在最终门禁后才完成，不追认为当时已完成，保留过程差异。

## 7. Task 5：真实 MySQL 与旧协议回归

**Files:** `aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/test/java/com/aifuli/module/supplychain/infrastructure/TimerOutboxInboxIntegrationTest.java`。

- [x] 原方法 `timerExecutesRetriesAndDeadLettersAndOutboxDeliversAndInboxDedups` 保留，正常 LOCAL 等待以最终已提交 PUBLISHED 为准，不只等待内存 counter。
- [x] 添加 `applicationContext(Map<String, Object> overrides)`，原方法委托空 Map；在构造 CLI arguments 前 `properties.putAll(overrides)`。新场景关闭两个后台引擎，确认 claim 为 `AopUtils.isAopProxy`，测试入口没有外围事务。测试用引擎反射设置 mock workers 与 running=true，但 claim 必须真实，不能 mock SQL 转换。
- [x] 每例创建唯一 UUID 技术 aggregate/event 身份，避免扫描到其他例残留；用真实仓库 `appendLocal` 创建输入，必要时只在隔离库改变技术 target／预算／lease。局部输入更新如下，更新行数断言 1：

```java
String eventId = outbox.appendLocal("NF02_TEST", UUID.randomUUID().toString(), 0,
        "NF02_TEST_EVENT", RecordingDispatchHandler.TARGET, Map.of("test", true),
        "nf02-trace", null, null, databaseClock.now());
assertThat(jdbc.update("UPDATE sc_outbox_event SET target_type=?, max_attempts=? WHERE event_id=?",
        "HTTP", 1, eventId)).isEqualTo(1);
```

`databaseClock` 从 context 的 `SupplyChainDatabaseClock` bean 取得；事件当前数据从真实 `OutboxEventMapper` 取得，状态用 mapper 常量断言，不复制业务数字。事件创建使用现有签名和数据库时间，不能补商业目录。

- [x] 有效 LOCAL：读取引擎 workerId→真实 claimBatch→反射 deliver；assert Handler 一次、最终 PUBLISHED／publishedAt／清租约，并证明正常转换已提交。
- [x] 启动失格：取得旧 claim 后只在技术库将租约过期并真实 claimBatch 接管；旧引擎执行，assert Handler 0、当前 owner/token/version/error 未变，保存新 claim 字段快照。
- [x] 执行中接管：在同文件新增测试用阻塞 Handler，entered/release 两闩锁；真实 deliver 到 Handler 后，技术 SQL 以库时钟把租约设到过去，真实服务用新 owner 接管，再释放 Handler；等待执行 future，assert 新 claim 状态不被旧执行者覆盖。finally 释放闩锁／关闭测试执行器。只证明源资格，旧副作用不声称回滚。

```java
assertThat(jdbc.update("UPDATE sc_outbox_event SET lease_until=DATE_SUB(CURRENT_TIMESTAMP(3), INTERVAL 1 SECOND) WHERE id=?",
        oldClaim.getId())).isEqualTo(1);
OutboxEventDO replacement = claim.claimBatch("nf02-replacement", 1, Duration.ofSeconds(30)).get(0);
assertThat(replacement.getFencingToken()).isGreaterThan(oldClaim.getFencingToken());
```

- [x] HTTP／RPC：分别 maxAttempts=2 的首次 fail→RETRY，maxAttempts=1 的最后预算 fail→DEAD；assert publishedAt null、availableAt 非空、错误码固定；两种预算分支均经真实引擎与服务，不直接调用 mapper finish 冒充投递。
- [x] Handler 执行期间失格后抛业务异常：真实 fail 返回 false，assert 没有新 DEAD／错误覆盖；日志不伪称失败转换已完成。
- [x] 单例定向 Failsafe 先验证行为负例或既有保护，再跑全类；容器／Liquibase／fixture 错误单列，不为补绿改数据源、Timer、Inbox 或历史迁移。M1 若阻断先停报，不暗加生产池修复。

## 8. Task 6：最终门禁与有限验收

**Files:** 三条代码候选及范围内文档。所有 Maven 命令在独占副本执行，使用 JDK21。

- [x] 同源码构建必要依赖并运行新增引擎测试，供应链以外没有匹配测试，仅构建；核 API 普通测试的完整选集另在下一命令执行。

```sh
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -am -Dtest=OutboxDeliveryEngineTest -Dsurefire.failIfNoSpecifiedTests=false install
```

- [x] API／server 全部 Surefire，保留各 POM 的 Integration／Contract 归属，不用全仓 skipTests；普通测试含全部架构规则。

```sh
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-api,aifuli-module-supply-chain/aifuli-module-supply-chain-server test
```

- [x] Failsafe 三类真实 MySQL＋全部 server 契约；Surefire 在此轮只运行新增引擎测试，避免与上轮计数混淆。

```sh
mvn -o -B -ntp -pl aifuli-module-supply-chain/aifuli-module-supply-chain-server -Psupply-chain-integration -Dtest=OutboxDeliveryEngineTest '-Dit.test=TimerOutboxInboxIntegrationTest,LifecycleFencingIntegrationTest,ClaimRecoveryIntegrationTest,*ContractTest' verify
```

- [x] 每命令退出 0 且原 XML 0 failure/error/skip 才记录通过；解析 API/server Surefire 与 server Failsafe 的真实类／方法集合、BeforeAll 阻断和重复执行。第三条只表示指定集成通过，不称全量。
- [ ] 逐条核验设计 §3（资格／结果／异常／日志）、§4（登记／续租／stop）、§5（兼容边界）、§6（范围）、§7（自动化）。因果／竞态／日志方法都有实际运行 XML，不能用总数绿色抵销未覆盖条款。

本会话已逐条检查功能／范围及实际XML；§7修正前RED过程仍有偏差，因此组合验收项不勾选，不以总数抵销。

- [x] 受测三文件 SHA256 与当前工作区一致；其余已跟踪非文档文件与 Task 0 清单一致；HEAD 不变、暂存区空。新文件也纳入候选清单，不用 git diff --stat 漏计新测试。
- [x] 先规格检查，再质量／安全检查，再核证据与有限结论。当前不自主委派；用户选择委派后才安排独立上下文审查，否则明确记录本会话检查不是独立双审。
- [x] 更新本计划复选框及 `docs/集成测试.md` §7.89：真实命令、日志路径、RED/GREEN、原 XML、退出码／数量、哈希、失败归因和审查边界。同步三份主线文档当前状态，历史证据不覆盖。
- [x] 最终只报告 NF-02 有限范围；不宣称目录事务型消费、整体 B0、资金／华昇或生产部署通过。不提交／推送，不越过下片设计门禁。

## 9. 自核覆盖与当前停止点

规格 §3.1 对应 Task 1／3；§3.2、§3.3 对应 Task 2；§3.4 对应 Task 4；§4.1–§4.3 对应 Task 3；§5／§6 由 Task 0／6 保护范围；§7.1 单测由 Task 1–4，§7.2 MySQL 由 Task 5，§7.3 证据由 Task 0／6。保留现有池饱和、双提交窗口及 M1，未将其降为通过。

状态：`NF02_LIMITED_ACCEPTED_WITH_PROCESS_DEVIATION`。用户在明确获知过程偏差及无独立双审后回复「接受」，按现有有限实现和验证结果关闭NF-02并进入下一片设计。Task0／1实施与证据完成；Task2–4功能已实现，主要负例RED→GREEN且后加保护GREEN，逐项RED与第二检查点即时保护核验偏差保留；Task5真实MySQL已执行；Task6运行与最终范围核证据完成。4个组合复选框保持未勾选，表示历史过程未按原要求全部达成，而非当前等待用户接受；不追认为严格TDD或独立双审。

最终API168＋server1854＋指定Failsafe308，共2330个不重复用例、244个suite，全0；server中包含引擎30项，Failsafe中包含三类MySQL32项及29类契约276项。18／19／20轮受测三文件SHA一致，4004条保护路径在工作区／副本不变；HEAD不变、暂存区空。详细命令、原XML、故障归因与哈希见 `docs/集成测试.md` §7.89，证据根为 `/private/var/folders/wj/93_mbx6x3ng3l7y3ldyhs6b80000gn/T/opencode/nf-02-20261008/`。

当前下一动作：用户已明确接受，进入目录事务型消费设计；下一片规格／实现范围仍需单独确认，不直接编码或接商业生产通道。没有独立双审、没有提交／推送或部署，不重开旧Timer迁移或日志专项。
