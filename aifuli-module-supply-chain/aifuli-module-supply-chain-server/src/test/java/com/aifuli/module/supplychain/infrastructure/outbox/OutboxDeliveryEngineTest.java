package com.aifuli.module.supplychain.infrastructure.outbox;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 真实引擎的投递资格与续租行为；仅隔离数据库边界和线程调度，不复制引擎算法。
 * 设计见 docs/superpowers/specs/2026-10-08-greenfield-nf-02-outbox-delivery-design.md#7-自动化验证与有限验收。
 */
class OutboxDeliveryEngineTest {
    private OutboxDeliveryClaimService claim;
    private OutboxDispatchHandler handler;
    private ScheduledThreadPoolExecutor workers;
    private ScheduledFuture<?> future;
    private OutboxDeliveryEngine engine;
    private String workerId;
    private Logger logger;
    private Level previousLevel;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void setUp() {
        claim = mock(OutboxDeliveryClaimService.class);
        handler = mock(OutboxDispatchHandler.class);
        when(handler.targetName()).thenReturn("nf02-local");
        engine = new OutboxDeliveryEngine(claim, new OutboxDispatchHandlerRegistry(List.of(handler)),
                new OutboxDeliveryProperties());
        workers = mock(ScheduledThreadPoolExecutor.class);
        future = mock(ScheduledFuture.class);
        doReturn(future).when(workers).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
        ReflectionTestUtils.setField(engine, "workers", workers);
        ((AtomicBoolean) ReflectionTestUtils.getField(engine, "running")).set(true);
        workerId = (String) ReflectionTestUtils.getField(engine, "workerId");
        logger = (Logger) LoggerFactory.getLogger(OutboxDeliveryEngine.class);
        previousLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(logs);
        logs.stop();
        logger.setLevel(previousLevel);
    }

    private OutboxEventDO event(String type, long token, int attempts, int maxAttempts) {
        return OutboxEventDO.builder().id(1L).eventId("NF02_EVENT")
                .targetType(type).targetName("nf02-local").payloadJson("{}")
                .fencingToken(token).attemptCount(attempts).maxAttempts(maxAttempts).build();
    }

    @Test
    void lostStartDoesNotDispatchOrRenew() {
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(false);
        ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 1, 3));
        verify(handler, never()).dispatch(any());
        verify(claim, never()).publish(anyLong(), anyLong(), anyString());
        verify(claim, never()).fail(anyLong(), anyLong(), anyString(), anyString(), any(), anyBoolean());
        verify(workers, never()).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
    }

    @Test
    void validLocalStartsBeforeDispatchAndPublishesAfterwards() {
        OutboxEventDO event = event("LOCAL", 1L, 1, 3);
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        when(claim.publish(1L, 1L, workerId)).thenReturn(true);
        ReflectionTestUtils.invokeMethod(engine, "deliver", event);
        var order = inOrder(claim, handler);
        order.verify(claim).markDelivering(1L, 1L, workerId);
        order.verify(handler).dispatch(event);
        order.verify(claim).publish(1L, 1L, workerId);
        verify(future).cancel(false);
    }

    @Test
    void startTechnicalFailurePreservesCauseAndDoesNotDispatch() {
        RuntimeException failure = new DataAccessResourceFailureException("NF02_SECRET_START",
                new java.sql.SQLException("NF02_SECRET_START_SQL"));
        when(claim.markDelivering(1L, 1L, workerId)).thenThrow(failure);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 1, 3)))
                .isSameAs(failure);
        assertThat(failure.getCause()).isInstanceOf(java.sql.SQLException.class);
        verify(handler, never()).dispatch(any());
        verify(claim, never()).publish(anyLong(), anyLong(), anyString());
        verify(claim, never()).fail(anyLong(), anyLong(), anyString(), anyString(), any(), anyBoolean());
        verify(workers, never()).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
    }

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

    @Test
    void publishExceptionDoesNotBecomeBusinessFailure() {
        RuntimeException uncertain = new DataAccessResourceFailureException("NF02_SECRET_COMMIT",
                new java.sql.SQLException("NF02_SECRET_COMMIT_SQL"));
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        when(claim.publish(1L, 1L, workerId)).thenThrow(uncertain);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 1, 3)))
                .isSameAs(uncertain);
        verify(claim, never()).fail(anyLong(), anyLong(), anyString(), anyString(), any(), anyBoolean());
        verify(future).cancel(false);
        assertSafeLogs("NF02_SECRET");
    }

    @Test
    void oldTokenCleanupDoesNotCancelNewToken() {
        ScheduledFuture<?> newer = mock(ScheduledFuture.class);
        doReturn(future, newer).when(workers).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
        Object oldRegistration = ReflectionTestUtils.invokeMethod(engine, "scheduleRenewal", 1L, 1L);
        ReflectionTestUtils.invokeMethod(engine, "scheduleRenewal", 1L, 2L);
        ReflectionTestUtils.invokeMethod(engine, "cancelRenewal", oldRegistration, false);
        verify(newer, never()).cancel(anyBoolean());
    }

    @Test
    void renewalFalseStopsItAndPreventsPublication() {
        AtomicReference<Runnable> tick = new AtomicReference<>();
        doAnswer(invocation -> { tick.set(invocation.getArgument(0)); return future; })
                .when(workers).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        when(claim.renewLease(eq(1L), eq(1L), eq(workerId), any())).thenReturn(false);
        doAnswer(invocation -> {
            tick.get().run();
            verify(future).cancel(false);
            return null;
        }).when(handler).dispatch(any());
        ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 1, 3));
        verify(claim, never()).publish(anyLong(), anyLong(), anyString());
        verify(claim, never()).fail(anyLong(), anyLong(), anyString(), anyString(), any(), anyBoolean());
    }

    @Test
    void renewalTechnicalFailureDoesNotTerminatePeriodicCallback() {
        AtomicReference<Runnable> tick = new AtomicReference<>();
        doAnswer(invocation -> { tick.set(invocation.getArgument(0)); return future; })
                .when(workers).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
        when(claim.renewLease(eq(1L), eq(1L), eq(workerId), any()))
                .thenThrow(new IllegalStateException("NF02_SECRET_RENEW")).thenReturn(true);
        ReflectionTestUtils.invokeMethod(engine, "scheduleRenewal", 1L, 1L);
        assertThatCode(() -> tick.get().run()).doesNotThrowAnyException();
        tick.get().run();
        verify(claim, times(2)).renewLease(eq(1L), eq(1L), eq(workerId), any());
        verify(future, never()).cancel(anyBoolean());
    }

    @Test
    void confirmedDeadLetterIsLoggedOnlyAfterTransitionReturns() {
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        doThrow(new IllegalArgumentException("NF02_SECRET_HANDLER")).when(handler).dispatch(any());
        when(claim.fail(eq(1L), eq(1L), eq(workerId), eq("OUTBOX_HANDLER_FAILED"), any(), eq(true)))
                .thenAnswer(invocation -> {
                    assertThat(logs.list).noneMatch(log -> log.getFormattedMessage().contains("DEAD 已确认"));
                    return true;
                });
        ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 3, 3));
        assertThat(logs.list).anyMatch(log -> log.getFormattedMessage().contains("DEAD 已确认"));
        assertSafeLogs("NF02_SECRET");
    }

    @Test
    void rejectedFailureHasNoDeadLetterResult() {
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        doThrow(new IllegalArgumentException("NF02_SECRET_HANDLER")).when(handler).dispatch(any());
        ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 3, 3));
        assertThat(logs.list).noneMatch(log -> log.getFormattedMessage().contains("DEAD 已确认"));
        verify(claim).fail(eq(1L), eq(1L), eq(workerId), eq("OUTBOX_HANDLER_FAILED"), any(), eq(true));
    }

    @Test
    void failureTransitionErrorPreservesBothCausesAndIsNotRetried() {
        RuntimeException handlerFailure = new IllegalArgumentException("NF02_SECRET_HANDLER");
        RuntimeException stateFailure = new DataAccessResourceFailureException("NF02_SECRET_STATE",
                new java.sql.SQLException("NF02_SECRET_STATE_SQL"));
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        doThrow(handlerFailure).when(handler).dispatch(any());
        when(claim.fail(anyLong(), anyLong(), anyString(), anyString(), any(), anyBoolean())).thenThrow(stateFailure);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 3, 3)))
                .hasCause(stateFailure).satisfies(failure -> assertThat(failure.getSuppressed()).containsExactly(handlerFailure));
        verify(claim).fail(anyLong(), anyLong(), anyString(), anyString(), any(), anyBoolean());
        assertThat(logs.list).noneMatch(log -> log.getFormattedMessage().contains("DEAD 已确认"));
        assertSafeLogs("NF02_SECRET");
    }

    @Test
    void duplicateRegistrationDoesNotReplaceExistingFuture() {
        ReflectionTestUtils.invokeMethod(engine, "scheduleRenewal", 1L, 1L);
        ReflectionTestUtils.invokeMethod(engine, "scheduleRenewal", 1L, 1L);
        verify(workers, times(1)).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
    }

    @Test
    void stopBeforeFutureBindingCancelsLateFuture() throws Exception {
        CountDownLatch scheduled = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            scheduled.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return future;
        }).when(workers).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
        var executor = Executors.newSingleThreadExecutor();
        try {
            var registration = executor.submit(() -> ReflectionTestUtils.invokeMethod(engine, "scheduleRenewal", 1L, 1L));
            assertThat(scheduled.await(5, TimeUnit.SECONDS)).isTrue();
            engine.stop();
            release.countDown();
            registration.get(5, TimeUnit.SECONDS);
            verify(future).cancel(false);
            assertThat((Map<?, ?>) ReflectionTestUtils.getField(engine, "leases")).isEmpty();
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void scannerDiagnosticDoesNotExposeExceptionText() {
        when(claim.claimBatch(anyString(), anyInt(), any())).thenThrow(new IllegalStateException("NF02_SECRET_SCAN"));
        ReflectionTestUtils.invokeMethod(engine, "scan");
        assertSafeLogs("NF02_SECRET_SCAN");
        assertThat(logs.list).isNotEmpty();
    }

    @Test
    void asynchronousPublishFailureDoesNotEscapeOrRewriteState() {
        OutboxEventDO event = event("LOCAL", 1L, 1, 3);
        when(claim.claimBatch(anyString(), anyInt(), any())).thenReturn(List.of(event));
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        when(claim.publish(1L, 1L, workerId)).thenThrow(new IllegalStateException("NF02_SECRET_ASYNC"));
        AtomicReference<Runnable> work = new AtomicReference<>();
        doAnswer(invocation -> { work.set(invocation.getArgument(0)); return null; }).when(workers).submit(any(Runnable.class));
        ReflectionTestUtils.invokeMethod(engine, "scan");
        assertThatCode(() -> work.get().run()).doesNotThrowAnyException();
        verify(claim, never()).fail(anyLong(), anyLong(), anyString(), anyString(), any(), anyBoolean());
        verify(future).cancel(false);
        assertSafeLogs("NF02_SECRET_ASYNC");
        assertThat(logs.list).anyMatch(log -> log.getFormattedMessage().contains("DELIVERY_TECHNICAL"));
    }

    private void assertSafeLogs(String secret) {
        for (ILoggingEvent log : logs.list) {
            assertThat(log.getFormattedMessage()).doesNotContain(secret);
            if (log.getArgumentArray() != null) {
                for (Object argument : log.getArgumentArray()) {
                    assertThat(argument == null ? "null" : String.valueOf(argument)).doesNotContain(secret);
                    assertThat(argument instanceof Throwable).isFalse();
                }
            }
            assertThat(log.getThrowableProxy()).isNull();
        }
    }

    @Test
    void duplicateDeliveryDoesNotDispatchOrCleanExistingRegistration() {
        Object registration = ReflectionTestUtils.invokeMethod(engine, "scheduleRenewal", 1L, 1L);
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 1, 3));
        verify(handler, never()).dispatch(any());
        verify(future, never()).cancel(anyBoolean());
        assertThat(((Map<?, ?>) ReflectionTestUtils.getField(engine, "leases")).containsValue(registration)).isTrue();
    }

    @Test
    void schedulingFailureDoesNotLeaveRegistrationOrEnterHandler() {
        RuntimeException schedulingFailure = new RejectedExecutionException("NF02_SECRET_SCHEDULING");
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        doThrow(schedulingFailure).when(workers).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 1, 3)))
                .isSameAs(schedulingFailure);
        verify(handler, never()).dispatch(any());
        verify(claim, never()).fail(anyLong(), anyLong(), anyString(), anyString(), any(), anyBoolean());
        assertThat((Map<?, ?>) ReflectionTestUtils.getField(engine, "leases")).isEmpty();
    }

    @Test
    void lateDeliveryAfterStopDoesNotScheduleOrDispatch() {
        engine.stop();
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 1, 3));
        verify(handler, never()).dispatch(any());
        verify(workers, never()).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
    }

    @Test
    void renewalFailureIsRememberedWithoutCorruptingCause() {
        RuntimeException failure = new IllegalStateException("NF02_SECRET_RENEW", new java.sql.SQLException("NF02_SECRET_SQL"));
        AtomicReference<Runnable> tick = new AtomicReference<>();
        doAnswer(invocation -> { tick.set(invocation.getArgument(0)); return future; })
                .when(workers).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
        when(claim.renewLease(eq(1L), eq(1L), eq(workerId), any())).thenThrow(failure);
        Object registration = ReflectionTestUtils.invokeMethod(engine, "scheduleRenewal", 1L, 1L);
        tick.get().run();
        tick.get().run();
        assertThat(ReflectionTestUtils.getField(registration, "lastRenewalFailure")).isSameAs(failure);
        assertThat(failure.getCause()).isInstanceOf(java.sql.SQLException.class);
        assertSafeLogs("NF02_SECRET");
        assertThat(logs.list).filteredOn(log -> log.getFormattedMessage().contains("RENEW_TECHNICAL")).hasSize(1);
        assertThat(logs.list).anyMatch(log -> log.getFormattedMessage().contains("SQL_FAILURE"));
        verify(future, never()).cancel(anyBoolean());
    }

    @Test
    void knownLeaseLossPreventsFailureAfterHandlerThrows() {
        AtomicReference<Runnable> tick = new AtomicReference<>();
        doAnswer(invocation -> { tick.set(invocation.getArgument(0)); return future; })
                .when(workers).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        doAnswer(invocation -> {
            tick.get().run();
            throw new IllegalStateException("NF02_SECRET_AFTER_LOSS");
        }).when(handler).dispatch(any());
        ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 3, 3));
        verify(claim, never()).fail(anyLong(), anyLong(), anyString(), anyString(), any(), anyBoolean());
        verify(claim, never()).publish(anyLong(), anyLong(), anyString());
        verify(future).cancel(false);
    }

    @Test
    void lostLeaseBeforeHandlerDoesNotEnterBusiness() {
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(0)).run();
            return future;
        }).when(workers).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
        ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 1, 3));
        verify(handler, never()).dispatch(any());
        verify(future).cancel(false);
        verify(claim, never()).publish(anyLong(), anyLong(), anyString());
    }

    @Test
    void oldInstanceCleanupCannotRemoveReplacementAtSameKey() {
        Object old = ReflectionTestUtils.invokeMethod(engine, "scheduleRenewal", 1L, 1L);
        ReflectionTestUtils.invokeMethod(engine, "cancelRenewal", old, false);
        ScheduledFuture<?> replacementFuture = mock(ScheduledFuture.class);
        doReturn(replacementFuture).when(workers).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
        Object replacement = ReflectionTestUtils.invokeMethod(engine, "scheduleRenewal", 1L, 1L);
        ReflectionTestUtils.invokeMethod(engine, "cancelRenewal", old, false);
        assertThat(((Map<?, ?>) ReflectionTestUtils.getField(engine, "leases")).containsValue(replacement)).isTrue();
        verify(replacementFuture, never()).cancel(anyBoolean());
    }

    @Test
    void missingHandlerUsesStableCodeAndNeverPublishes() {
        OutboxEventDO event = event("LOCAL", 1L, 1, 3);
        event.setTargetName("NF02_SECRET_TARGET");
        event.setPayloadJson("{\"secret\":\"NF02_SECRET_PAYLOAD\"}");
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        when(claim.fail(anyLong(), anyLong(), anyString(), anyString(), any(), anyBoolean())).thenReturn(true);
        ReflectionTestUtils.invokeMethod(engine, "deliver", event);
        verify(claim).fail(eq(1L), eq(1L), eq(workerId), eq("OUTBOX_HANDLER_NOT_FOUND"), any(), eq(false));
        verify(handler, never()).dispatch(any());
        verify(claim, never()).publish(anyLong(), anyLong(), anyString());
        assertSafeLogs("NF02_SECRET");
    }

    @Test
    void publicationFalseHasNoSuccessOrFailureRewrite() {
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 1, 3));
        assertThat(logs.list).noneMatch(log -> log.getFormattedMessage().contains("PUBLISHED 已确认"));
        verify(claim, never()).fail(anyLong(), anyLong(), anyString(), anyString(), any(), anyBoolean());
    }

    @Test
    void diagnosticCategoriesHaveIndependentRateLimits() {
        when(claim.claimBatch(anyString(), anyInt(), any())).thenThrow(new IllegalStateException("NF02_SECRET_SCAN"));
        ReflectionTestUtils.invokeMethod(engine, "scan");
        ReflectionTestUtils.invokeMethod(engine, "scan");
        ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 1, 3));
        ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 1, 3));
        assertThat(logs.list).filteredOn(log -> log.getFormattedMessage().contains("SCAN_TECHNICAL")).hasSize(1);
        assertThat(logs.list).filteredOn(log -> log.getFormattedMessage().contains("LEASE_LOST")).hasSize(1);
        assertSafeLogs("NF02_SECRET");
    }

    @Test
    void handlerFailureLogsRetryOnlyAfterConfirmedTransition() {
        when(claim.markDelivering(1L, 1L, workerId)).thenReturn(true);
        doThrow(new IllegalStateException("NF02_SECRET_RETRY_HANDLER")).when(handler).dispatch(any());
        when(claim.fail(eq(1L), eq(1L), eq(workerId), eq("OUTBOX_HANDLER_FAILED"), any(), eq(false)))
                .thenAnswer(invocation -> {
                    assertThat(logs.list).noneMatch(log -> log.getFormattedMessage().contains("RETRY 已确认"));
                    return true;
                });
        ReflectionTestUtils.invokeMethod(engine, "deliver", event("LOCAL", 1L, 1, 3));
        assertThat(logs.list).anyMatch(log -> log.getFormattedMessage().contains("RETRY 已确认"));
        verify(claim, never()).publish(anyLong(), anyLong(), anyString());
        assertSafeLogs("NF02_SECRET");
    }

    @Test
    void renewalFalseHasSafeLostQualificationDiagnostic() {
        AtomicReference<Runnable> tick = new AtomicReference<>();
        doAnswer(invocation -> { tick.set(invocation.getArgument(0)); return future; })
                .when(workers).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
        ReflectionTestUtils.invokeMethod(engine, "scheduleRenewal", 1L, 1L);
        tick.get().run();
        assertThat(logs.list).anyMatch(log -> log.getFormattedMessage().contains("LEASE_LOST"));
        verify(future).cancel(false);
    }

    @Test
    void diagnosticGateAllowsNextIntervalWithoutRealSleep() {
        when(claim.claimBatch(anyString(), anyInt(), any())).thenThrow(new IllegalStateException("NF02_SECRET_SCAN"));
        ReflectionTestUtils.invokeMethod(engine, "scan");
        ReflectionTestUtils.invokeMethod(engine, "scan");
        var gates = (java.util.concurrent.atomic.AtomicLong[]) ReflectionTestUtils.getField(engine, "diagnosticTimes");
        for (var gate : gates) {
            if (gate.get() != Long.MIN_VALUE) {
                gate.set(System.nanoTime() - TimeUnit.SECONDS.toNanos(31));
            }
        }
        ReflectionTestUtils.invokeMethod(engine, "scan");
        assertThat(logs.list).filteredOn(log -> log.getFormattedMessage().contains("SCAN_TECHNICAL")).hasSize(2);
        assertSafeLogs("NF02_SECRET");
    }
}
