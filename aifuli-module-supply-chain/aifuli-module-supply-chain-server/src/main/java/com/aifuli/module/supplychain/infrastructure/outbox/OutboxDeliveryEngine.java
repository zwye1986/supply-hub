package com.aifuli.module.supplychain.infrastructure.outbox;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Outbox 至少一次投递引擎：扫描抢占由短事务完成，LOCAL 目标投递给注册处理器，
 * 未实现的直接传输目标失败关闭；旧 LOCAL Handler 在事务外执行，仍为至少一次语义。
 *
 * <p>启动／状态结果与本次续租身份按
 * {@code docs/superpowers/specs/2026-10-08-greenfield-nf-02-outbox-delivery-design.md#3-引擎执行协议} 收口；
 * 不提供源事件与旧 Handler 业务的同事务提交，不保证外呼恰一次。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(OutboxDeliveryProperties.class)
public class OutboxDeliveryEngine implements SmartLifecycle {

    private static final String TARGET_LOCAL = "LOCAL";
    private static final String OUTBOX_TARGET_NOT_SUPPORTED = "OUTBOX_TARGET_NOT_SUPPORTED";
    private static final String OUTBOX_HANDLER_NOT_FOUND = "OUTBOX_HANDLER_NOT_FOUND";
    private static final String OUTBOX_HANDLER_FAILED = "OUTBOX_HANDLER_FAILED";

    private final OutboxDeliveryClaimService claimService;
    private final OutboxDispatchHandlerRegistry handlerRegistry;
    private final OutboxDeliveryProperties properties;
    private final String workerId = "outbox-" + UUID.randomUUID();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private static final long DIAGNOSTIC_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(30);
    private final AtomicLong[] diagnosticTimes = java.util.stream.IntStream
            .range(0, DiagnosticCategory.values().length)
            .mapToObj(i -> new AtomicLong(Long.MIN_VALUE)).toArray(AtomicLong[]::new);

    private ScheduledExecutorService scanner;
    private ScheduledThreadPoolExecutor workers;
    private final ConcurrentHashMap<LeaseKey, LeaseRegistration> leases = new ConcurrentHashMap<>();

    @PostConstruct
    void validate() {
        if (properties.getLeaseDuration().toMillis() <= properties.getRenewInterval().toMillis()) {
            throw new IllegalStateException("outbox renewInterval must be smaller than leaseDuration");
        }
    }

    @Override
    public void start() {
        if (!properties.isEnabled()) {
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }
        workers = new ScheduledThreadPoolExecutor(properties.getWorkerPoolSize());
        workers.setRemoveOnCancelPolicy(true);
        workers.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        scanner = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "supply-chain-outbox-scanner");
            t.setDaemon(true);
            return t;
        });
        long intervalMs = properties.getScanInterval().toMillis();
        scanner.scheduleWithFixedDelay(this::scan, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
        log.info("OutboxDeliveryEngine started: workerId={}, workerPoolSize={}", workerId,
                properties.getWorkerPoolSize());
    }

    /**
     * 停止领取后先关闭本次登记，再沿用既有线程池的优雅等待。
     * Map 锁仅协调登记与快照，不持锁等待业务或访问数据库；关闭不写源状态、不撤回旧副作用。
     * 设计见 docs/superpowers/specs/2026-10-08-greenfield-nf-02-outbox-delivery-design.md#43-生命周期有限改动。
     */
    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (scanner != null) {
            scanner.shutdownNow();
        }
        List<LeaseRegistration> registrations;
        synchronized (leases) {
            registrations = List.copyOf(leases.values());
            leases.clear();
        }
        registrations.forEach(registration -> registration.close(false));
        if (workers != null) {
            workers.shutdown();
            try {
                workers.awaitTermination(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    private void scan() {
        if (!running.get()) {
            return;
        }
        try {
            List<OutboxEventDO> claimed = claimService.claimBatch(workerId,
                    properties.getBatchSize(), properties.getLeaseDuration());
            for (OutboxEventDO event : claimed) {
                workers.submit(() -> deliverSafely(event));
            }
        } catch (Exception failure) {
            // 未提交扫描由原短事务回滚；已领取但提交执行失败的行保留租约等待恢复，不伪造失败状态。
            diagnose(DiagnosticCategory.SCAN_TECHNICAL, null, failure);
        }
    }

    /**
     * 异步技术失败出口：状态提交可能不确定，不转成业务失败或再次投递。
     * 内部方法已清理本次续租，保留持久源行供数据库当前读／租约回收裁决。
     * 设计见 docs/superpowers/specs/2026-10-08-greenfield-nf-02-outbox-delivery-design.md#33-完成与失败结果。
     */
    private void deliverSafely(OutboxEventDO event) {
        try {
            deliver(event);
        } catch (RuntimeException technicalFailure) {
            diagnose(DiagnosticCategory.DELIVERY_TECHNICAL, event, technicalFailure);
        }
    }

    /**
     * 经 claim 代理确认启动已提交后才分派；boolean 失格和技术异常不能混同。
     * 仅捕获 Handler 的业务异常，publish 放在该边界之外，避免不确定提交被补写为失败。
     * 本方法不持外围业务事务，Handler 的已提交动作不因本次 finally 回滚。
     * 设计见 docs/superpowers/specs/2026-10-08-greenfield-nf-02-outbox-delivery-design.md#3-引擎执行协议。
     */
    private void deliver(OutboxEventDO event) {
        long fencing = event.getFencingToken();
        log.debug("Outbox 投递入口：eventId={}, id={}, token={}, attempt={}, localTarget={}",
                event.getEventId(), event.getId(), fencing, event.getAttemptCount(),
                TARGET_LOCAL.equals(event.getTargetType()));
        if (!claimService.markDelivering(event.getId(), fencing, workerId)) {
            diagnose(DiagnosticCategory.LEASE_LOST, event, null);
            return;
        }
        LeaseRegistration registration = scheduleRenewal(event.getId(), fencing);
        if (registration == null) {
            return;
        }
        try {
            if (registration.closed()) {
                return;
            }
            if (!TARGET_LOCAL.equals(event.getTargetType())) {
                if (!registration.lost()) {
                    recordFailure(event, OUTBOX_TARGET_NOT_SUPPORTED, null);
                }
                return;
            }
            OutboxDispatchHandler handler = handlerRegistry.find(event.getTargetName());
            if (handler == null) {
                if (!registration.lost()) {
                    recordFailure(event, OUTBOX_HANDLER_NOT_FOUND, null);
                }
                return;
            }
            try {
                handler.dispatch(event);
            } catch (Exception handlerFailure) {
                if (!registration.lost()) {
                    recordFailure(event, OUTBOX_HANDLER_FAILED, handlerFailure);
                }
                return;
            }
            if (!registration.lost()) {
                if (claimService.publish(event.getId(), fencing, workerId)) {
                    log.debug("Outbox PUBLISHED 已确认：eventId={}, attempt={}",
                            event.getEventId(), event.getAttemptCount());
                } else {
                    diagnose(DiagnosticCategory.LEASE_LOST, event, null);
                }
            }
        } finally {
            cancelRenewal(registration, false);
        }
    }

    /**
     * 沿用持久预算与退避，只有 fail 正常返回 true 才记录 RETRY／DEAD 已确认。
     * 转换异常同时保留状态与原 Handler 两个原因，不循环 fail，不把异常文本当持久错误码。
     * 设计见 docs/superpowers/specs/2026-10-08-greenfield-nf-02-outbox-delivery-design.md#33-完成与失败结果。
     */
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
            diagnose(DiagnosticCategory.LEASE_LOST, event, null);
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

    private Duration nextBackoff(int attemptCount) {
        long base = properties.getBackoffBase().toMillis();
        long max = properties.getBackoffMax().toMillis();
        long value = base * (1L << Math.min(attemptCount, 10));
        return Duration.ofMillis(Math.min(value, max));
    }

    /**
     * 先确定 key／实例所有权，再提交周期任务；同键重复或 stop 后不取得所有权。
     * close 可以早于 future 绑定，bind 会取消迟到的 future；失败仅清理自己的实例。
     * 设计见 docs/superpowers/specs/2026-10-08-greenfield-nf-02-outbox-delivery-design.md#41-登记对象。
     */
    private LeaseRegistration scheduleRenewal(Long id, long fencing) {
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
    }

    /** key 与实例双重匹配，旧 token 或已关闭旧实例均不得清理其他执行者。 */
    private void cancelRenewal(LeaseRegistration registration, boolean lost) {
        registration.close(lost);
        leases.remove(registration.key, registration);
    }

    /**
     * false 确认失格并停止本次周期；技术异常记忆原因并继续原周期，不猜测源行结果。
     * 已在途续租与状态转换仍由服务当前读／CAS 裁决，内存标志不承诺消除并发窗口。
     * 设计见 docs/superpowers/specs/2026-10-08-greenfield-nf-02-outbox-delivery-design.md#42-返回值与异常。
     */
    private void renew(LeaseRegistration registration) {
        if (registration.closed()) {
            return;
        }
        try {
            if (!claimService.renewLease(registration.key.id(), registration.key.fencingToken(),
                    workerId, properties.getLeaseDuration())) {
                cancelRenewal(registration, true);
                diagnose(DiagnosticCategory.LEASE_LOST, null, null);
            }
        } catch (RuntimeException technicalFailure) {
            registration.remember(technicalFailure);
            // 保留真实原因并继续原周期；不把数据库异常当作失格或成功续租，不追加业务状态。
            diagnose(DiagnosticCategory.RENEW_TECHNICAL, null, technicalFailure);
        }
    }

    /** 固定类别的有界诊断，不以 eventId 建立无界缓存，不输出异常报文或第三方目标。 */
    private void diagnose(DiagnosticCategory category, OutboxEventDO event, Exception failure) {
        AtomicLong gate = diagnosticTimes[category.ordinal()];
        long now = System.nanoTime();
        long previous = gate.get();
        if (previous != Long.MIN_VALUE && now - previous < DIAGNOSTIC_INTERVAL_NANOS) {
            return;
        }
        if (!gate.compareAndSet(previous, now)) {
            return;
        }
        log.warn("Outbox 安全诊断：category={}, eventId={}, id={}, attempt={}, reason={}",
                category, event == null ? null : event.getEventId(),
                event == null ? null : event.getId(), event == null ? null : event.getAttemptCount(),
                failure == null ? "QUALIFICATION_LOST" : technicalReason(failure));
    }

    /** 有界检查内部 cause 的技术类别，原异常链不裁剪、不改写；诊断只用固定文本。 */
    private static String technicalReason(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = failure;
        for (int depth = 0; current != null && depth < 16 && seen.add(current); depth++) {
            if (current instanceof java.sql.SQLException) {
                return "SQL_FAILURE";
            }
            current = current.getCause();
        }
        return "EXECUTION_FAILURE";
    }

    private enum DiagnosticCategory {
        SCAN_TECHNICAL, DELIVERY_TECHNICAL, RENEW_TECHNICAL, LEASE_LOST
    }

    /** 本次 claim 的不可变数据库身份；owner 始终为本引擎 workerId。 */
    private record LeaseKey(Long id, long fencingToken) { }

    /**
     * 每次执行独占的登记实例；全部可变字段在同一对象监视器下访问。
     * 仅记忆最近一次续租异常，随登记释放；close／bind 封闭 future 迟到窗口并保持幂等取消。
     * 设计见 docs/superpowers/specs/2026-10-08-greenfield-nf-02-outbox-delivery-design.md#41-登记对象。
     */
    private static final class LeaseRegistration {
        private final LeaseKey key;
        private java.util.concurrent.ScheduledFuture<?> future;
        private boolean closed;
        private boolean lost;
        private Exception lastRenewalFailure;

        private LeaseRegistration(LeaseKey key) {
            this.key = key;
        }

        synchronized void bind(java.util.concurrent.ScheduledFuture<?> value) {
            if (closed) {
                value.cancel(false);
            } else {
                future = value;
            }
        }

        synchronized void close(boolean leaseLost) {
            lost |= leaseLost;
            if (!closed) {
                closed = true;
                if (future != null) {
                    future.cancel(false);
                }
            }
        }

        synchronized boolean closed() {
            return closed;
        }

        synchronized boolean lost() {
            return lost;
        }

        synchronized void remember(Exception failure) {
            lastRenewalFailure = failure;
        }
    }
}
