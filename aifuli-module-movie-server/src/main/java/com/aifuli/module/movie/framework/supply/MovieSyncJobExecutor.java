package com.aifuli.module.movie.framework.supply;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.framework.common.util.monitor.TracerUtils;
import com.xxl.job.core.context.XxlJobHelper;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 电影 XXL-JOB 执行边界，承接失败指标和安全诊断，不参与业务编排或类别锁。
 * 设计：docs/superpowers/specs/2026-09-16-movie-supply-schedule-design.md#5-同步调度与恢复
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class MovieSyncJobExecutor {
    /** 日志规范定义的后台执行编号，与跨服务 traceId 分开。 */
    private static final String EXECUTION_ID_KEY = "executionId";
    /** 沿用原调度器的失败指标，避免迁移后丢失监控。 */
    private final MeterRegistry meterRegistry;

    /**
     * 独立任务建立本轮关联编号，工作线程继承；退出恢复已有上下文而非无条件清空。
     * 设计：docs/superpowers/specs/2026-09-16-movie-supply-schedule-design.md#76-排期有界并发与分段耗时2026-11-05
     */
    public void execute(String handlerName, Runnable task) {
        Map<String, String> previous = MDC.getCopyOfContextMap();
        try {
            // 独立轮次不继承线程遗留的来源或请求字段，退出时仍恢复完整原快照。
            MDC.clear();
            MDC.put(TracerUtils.MDC_KEY_TRACE_ID, UUID.randomUUID().toString().replace("-", ""));
            MDC.put(EXECUTION_ID_KEY, UUID.randomUUID().toString().replace("-", ""));
            executeTask(handlerName, task);
        } finally {
            if (previous == null || previous.isEmpty()) {
                MDC.clear();
            } else {
                MDC.setContextMap(previous);
            }
        }
    }

    /** 每轮委托一个业务入口；保留有界安全因果链，明确向调度中心回报失败。 */
    private void executeTask(String handlerName, Runnable task) {
        log.info("[movieSyncJob][电影同步任务开始] handler={}, jobId={}", handlerName, XxlJobHelper.getJobId());
        try {
            task.run();
        } catch (Exception failure) {
            meterRegistry.counter("movie.supply.sync.task.failures").increment();
            // 只保留有界诊断，异常 message 可能包含供应商凭证、URL 或原始响应。
            List<String> causes = new ArrayList<>();
            Throwable current = failure;
            while (current != null && causes.size() < 10) {
                String location = current.getStackTrace().length == 0 ? "unknown" : current.getStackTrace()[0].toString();
                String code = current instanceof SQLException sql ? "/sqlCode=" + sql.getErrorCode() : "";
                causes.add(current.getClass().getSimpleName() + code + "@" + location);
                current = current.getCause();
            }
            String message = "电影同步任务失败 handler=" + handlerName + "，安全因果链=" + causes;
            if (failure instanceof ServiceException rejection) {
                log.warn("[movieSyncJob][电影同步任务被拒绝] handler={}, errorCode={}, causes={}",
                        handlerName, rejection.getCode(), causes);
            } else {
                log.error("[movieSyncJob][电影同步任务失败] handler={}, causes={}", handlerName, causes);
            }
            // XXL-JOB 按失败状态结束本轮；脱离调度上下文调用时必须抛回原始异常。
            if (!XxlJobHelper.handleFail(message)) {
                throw failure;
            }
        }
    }
}
