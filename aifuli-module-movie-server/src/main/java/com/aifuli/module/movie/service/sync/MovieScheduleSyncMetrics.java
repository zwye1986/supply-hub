package com.aifuli.module.movie.service.sync;

import lombok.extern.slf4j.Slf4j;

import java.util.EnumMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * 单轮排期分段计时，工作线程仅累计数值，全部线程退出后由调度线程输出一次汇总。
 * 并发耗时为累计值，锁守卫与所在阶段嵌套，不能直接相加推导整轮墙钟耗时。
 * 设计：docs/superpowers/specs/2026-09-16-movie-supply-schedule-design.md#76-排期有界并发与分段耗时2026-11-05
 */
@Slf4j
final class MovieScheduleSyncMetrics {
    /** 固定阶段集合，不把账号、影院等高基数值作为聚合桶。 */
    enum Phase {
        /** 外呼前申请刷新版本，包含申请边界的守卫。 */
        REFRESH,
        /** 读取标准影院和城市。 */
        MASTER_DATA,
        /** 账号闸门等待、供应商网络请求与协议解析。 */
        SUPPLIER,
        /** 影片映射解析和排期文档转换。 */
        CONVERSION,
        /** 整院 MongoDB 事务，包含事务重试及内部守卫。 */
        MONGO,
        /** 会话锁守卫及其连接串行等待，与其它阶段可能嵌套。 */
        GUARD
    }

    /** 单调时钟记录整轮耗时，不受服务器校时影响。 */
    private final long started = System.nanoTime();
    /** 桶结构构造后不再改变，数值由 LongAdder 支持工作线程并发累计。 */
    private final EnumMap<Phase, LongAdder> elapsedNanos = new EnumMap<>(Phase.class);
    private final EnumMap<Phase, LongAdder> counts = new EnumMap<>(Phase.class);

    /** 在提交任何工作线程前初始化固定桶。 */
    MovieScheduleSyncMetrics() {
        for (Phase phase : Phase.values()) {
            elapsedNanos.put(phase, new LongAdder());
            counts.put(phase, new LongAdder());
        }
    }

    /** 成功和失败均记录实际尝试耗时，不截获或重复打印异常。 */
    <T> T measure(Phase phase, Supplier<T> action) {
        long phaseStarted = System.nanoTime();
        try {
            return action.get();
        } finally {
            elapsedNanos.get(phase).add(System.nanoTime() - phaseStarted);
            counts.get(phase).increment();
        }
    }

    /** 无返回值阶段复用相同计时语义。 */
    void measureAction(Phase phase, Runnable action) {
        measure(phase, () -> {
            action.run();
            return null;
        });
    }

    /** 包装每次实际调用的锁守卫，捕获工作线程等待共享连接的时间。 */
    Runnable guard(Runnable action) {
        return () -> measureAction(Phase.GUARD, action);
    }

    /** 仅在线程全部收敛后读取最终累计值，消息字段仍为本地文本，不冒充 ES 顶层字段。 */
    void finish(int concurrency, int queueCapacity) {
        log.info("[movieScheduleTiming][电影排期同步耗时汇总] concurrency={}, queueCapacity={}, "
                        + "supplierCalls={}, guardChecks={}, refreshElapsedMs={}, masterDataElapsedMs={}, "
                        + "supplierElapsedMs={}, conversionElapsedMs={}, mongoElapsedMs={}, guardElapsedMs={}, elapsedMs={}",
                concurrency, queueCapacity, counts.get(Phase.SUPPLIER).sum(), counts.get(Phase.GUARD).sum(),
                milliseconds(Phase.REFRESH), milliseconds(Phase.MASTER_DATA), milliseconds(Phase.SUPPLIER),
                milliseconds(Phase.CONVERSION), milliseconds(Phase.MONGO), milliseconds(Phase.GUARD),
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
    }

    /** 输出数值型毫秒，纳秒先累计再转换，避免短操作逐次取整丢失。 */
    private long milliseconds(Phase phase) {
        return TimeUnit.NANOSECONDS.toMillis(elapsedNanos.get(phase).sum());
    }
}
