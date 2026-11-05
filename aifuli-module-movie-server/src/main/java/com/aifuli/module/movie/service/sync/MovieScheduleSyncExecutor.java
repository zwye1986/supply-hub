package com.aifuli.module.movie.service.sync;

import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 单轮排期的有界执行作用域；调度线程收割结果，工作线程仅处理独立影院。
 * 必须在整轮锁作用域内关闭，且全部工作线程退出前不得释放整轮锁。
 * 设计：docs/superpowers/specs/2026-09-16-movie-supply-schedule-design.md#76-排期有界并发与分段耗时2026-11-05
 */
@Slf4j
final class MovieScheduleSyncExecutor implements AutoCloseable {
    /** 容量等待和结果轮询的检查间隔，保持取消可感知。 */
    private static final long CHECK_INTERVAL_MS = 200;
    /** 退出等待超过该秒数只提示一次，不以超时为由提前释放整轮锁。 */
    private static final long SHUTDOWN_NOTICE_SECONDS = 30;
    /** 本轮唯一的调度线程，工作线程同时感知其取消信号。 */
    private final Thread owner = Thread.currentThread();
    /** 原有跨实例会话锁守卫，连接访问由 MovieSyncLock 串行保护。 */
    private final Runnable lockGuard;
    /** 所有工作线程共享首个终止原因，防止失锁后继续处理其它影院。 */
    private final AtomicReference<MovieSyncAbortedException> aborted = new AtomicReference<>();
    /** 待收割的 Future 仅由调度线程修改，数量受提交窗口限制。 */
    private final Set<Future<?>> pending = new HashSet<>();
    /** 每轮独占执行器，不复用其它任务的线程或无限排队。 */
    private final ThreadPoolExecutor executor;
    /** 在途与排队任务总上限，避免一次性提交全国影院。 */
    private final int maxPending;
    /** 关闭标记对所有工作线程可见。 */
    private volatile boolean closed;

    /** 创建固定并发、有界队列的轮次执行器；构造期间不启动工作线程。 */
    MovieScheduleSyncExecutor(int concurrency, int queueCapacity, Runnable lockGuard) {
        this.lockGuard = lockGuard;
        this.maxPending = concurrency + queueCapacity;
        AtomicInteger sequence = new AtomicInteger();
        this.executor = new ThreadPoolExecutor(concurrency, concurrency, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity), action -> {
                    Thread thread = new Thread(action, "movie-schedule-" + sequence.incrementAndGet());
                    thread.setDaemon(false);
                    return thread;
                }, (action, pool) -> {
                    // 完成通知可能早于工作线程再次取队列；短暂满载时施加背压，不额外开线程。
                    try {
                        do {
                            check();
                            if (pool.isShutdown()) {
                                throw new RejectedExecutionException("电影排期执行器已经关闭");
                            }
                        } while (!pool.getQueue().offer(action, CHECK_INTERVAL_MS, TimeUnit.MILLISECONDS));
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw abort("电影排期等待队列容量时被中断", exception);
                    }
                });
    }

    /**
     * 处理一页影院，按完成顺序归并；普通影院失败由调用方转换为结果。
     * 页面返回时本页任务已全部收割，因此账号切换和下一页不会留下隐式后台工作。
     */
    <T, R> void execute(List<T> items, Function<T, R> action, Consumer<R> receiver) {
        ExecutorCompletionService<R> completion = new ExecutorCompletionService<>(executor, new ArrayBlockingQueue<>(maxPending));
        for (T item : items) {
            check();
            while (pending.size() >= maxPending) {
                receive(completion, receiver);
            }
            pending.add(completion.submit(withContext(() -> {
                check();
                try {
                    return action.apply(item);
                } catch (MovieSyncAbortedException exception) {
                    aborted.compareAndSet(null, exception);
                    throw exception;
                }
            })));
        }
        while (!pending.isEmpty()) {
            receive(completion, receiver);
        }
    }

    /** 返回包含轮次取消检查的守卫，供刷新版本、转换和事务写入边界复用。 */
    Runnable guard() {
        return this::checkLock;
    }

    /** 队列及结果操作只检查内存取消信号，避免每次派发都增加一次串行 JDBC 往返。 */
    private void check() {
        MovieSyncAbortedException failure = aborted.get();
        if (failure != null) {
            throw failure;
        }
        if (closed || owner.isInterrupted() || Thread.currentThread().isInterrupted()) {
            throw abort("电影排期同步已经取消或被中断", null);
        }
    }

    /** 写入及外呼边界检查真实会话锁，失锁原因仅建立一次并向其它线程传播。 */
    private void checkLock() {
        check();
        try {
            lockGuard.run();
        } catch (MovieSyncAbortedException exception) {
            aborted.compareAndSet(null, exception);
            throw aborted.get();
        }
    }

    /** 调度线程独占归并结果；轮询用于及时响应其它工作线程发现的失锁。 */
    private <R> void receive(ExecutorCompletionService<R> completion, Consumer<R> receiver) {
        try {
            Future<R> completed;
            do {
                check();
                completed = completion.poll(CHECK_INTERVAL_MS, TimeUnit.MILLISECONDS);
                if (completed == null) {
                    checkLock();
                }
            } while (completed == null);
            pending.remove(completed);
            receiver.accept(completed.get());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw abort("电影排期等待影院结果时被中断", exception);
        } catch (ExecutionException exception) {
            // 原始异常保留因果，最终失败日志仍只由 Job 执行边界记录。
            if (exception.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("电影排期工作线程执行失败", exception.getCause());
        }
    }

    /** 原生线程池显式传递 MDC，语义与公共 MdcTaskDecorator 一致，不引入 monitor 依赖。 */
    private <R> Callable<R> withContext(Callable<R> action) {
        Map<String, String> parent = MDC.getCopyOfContextMap();
        return () -> {
            Map<String, String> previous = MDC.getCopyOfContextMap();
            try {
                restoreContext(parent);
                return action.call();
            } finally {
                restoreContext(previous);
            }
        };
    }

    /** 恢复原上下文；仅原快照为空时清理，不能污染调用线程或复用线程。 */
    private static void restoreContext(Map<String, String> context) {
        if (context == null || context.isEmpty()) {
            MDC.clear();
        } else {
            MDC.setContextMap(context);
        }
    }

    /** 保存首个轮次终止原因，避免后续取消覆盖最先发现的故障。 */
    private MovieSyncAbortedException abort(String message, Throwable cause) {
        aborted.compareAndSet(null, new MovieSyncAbortedException(message, cause));
        return aborted.get();
    }

    /**
     * 取消未完成任务并等待线程真正结束；Future.cancel 并不证明在途数据库操作已经退出。
     * 等待时暂存中断信号，最终恢复；不把等待超时转换成允许提前释放会话锁。
     */
    @Override
    public void close() {
        closed = true;
        boolean interrupted = Thread.interrupted();
        long started = System.nanoTime();
        boolean noticeLogged = false;
        pending.forEach(future -> future.cancel(true));
        executor.shutdownNow();
        try {
            while (!executor.isTerminated()) {
                try {
                    executor.awaitTermination(1, TimeUnit.SECONDS);
                } catch (InterruptedException exception) {
                    interrupted = true;
                }
                if (!noticeLogged && System.nanoTime() - started
                        >= TimeUnit.SECONDS.toNanos(SHUTDOWN_NOTICE_SECONDS)) {
                    log.warn("[movieScheduleDrain][等待影院工作线程退出] activeCount={}, elapsedMs={}",
                            executor.getActiveCount(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
                    noticeLogged = true;
                }
            }
        } finally {
            pending.clear();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
