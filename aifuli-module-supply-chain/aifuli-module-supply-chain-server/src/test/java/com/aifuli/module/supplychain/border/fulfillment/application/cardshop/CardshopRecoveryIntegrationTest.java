package com.aifuli.module.supplychain.border.fulfillment.application.cardshop;

import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.fulfillment.application.FulfillmentOperationTicketFactory;
import com.aifuli.module.supplychain.infrastructure.timer.*;
import com.aifuli.module.supplychain.infrastructure.timer.dal.mysql.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class CardshopRecoveryIntegrationTest {
    static CardshopIntegrationSupport db;
    @BeforeAll static void start() { db = new CardshopIntegrationSupport(); }
    @AfterAll static void stop() { if (db != null) db.close(); }

    @Test void claimAndRecoveryTaskAreCommittedTogetherAndRestartOnlyQueriesOriginal() throws Exception {
        var f = db.seed(); var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
        var first = flow.claim(f.op().getOperationNo(), db.ticket(f), false, null);
        assertThat(first).isNotNull();
        var persisted = db.operation(f);
        assertThat(persisted.getCheckpointCiphertext()).isNotEmpty();
        assertThat(persisted.getBusinessSendPossibleAt()).isNotNull();
        assertThat(flow.claim(f.op().getOperationNo(), db.ticket(f), false, null)).isNull();
        var tasks = db.context.getBean(TimerTaskMapper.class);
        var task = tasks.selectByTypeAndKey(CardshopFulfillmentLifecycle.RECOVERY_TASK,
                f.op().getOperationNo() + ":1:lease");
        assertThat(task).isNotNull();
        // 首次领取后未调用适配器即模拟进程退出；新的节点只使用数据库任务与冻结原单恢复。
        due(f);
        db.jdbc.update("UPDATE sc_timer_task SET next_fire_at=DATE_SUB(NOW(3), INTERVAL 1 SECOND) WHERE id=?", task.getId());
        var claims = new TimerClaimService(tasks, db.context.getBean(TimerExecutionMapper.class), db.numbers, db.clock);
        var batch = new TransactionTemplate(db.context.getBean("supplyChainTransactionManager", PlatformTransactionManager.class))
                .execute(status -> claims.claimBatch("node-after-restart", 100, Duration.ofSeconds(60)));
        var claimed = batch.stream().filter(c -> c.taskId().equals(task.getId())).findFirst().orElseThrow();
        var payload = new ObjectMapper().readTree(claimed.payloadJson());
        var second = flow.claim(payload.path("operationNo").asText(), db.ticket(f).toBuilder()
                .operationKind(FulfillmentOperationKind.QUERY_ORDER).adapterStepCode(AdapterStepCode.QUERY_ORDER).build(),
                true, payload.path("generation").longValue());
        assertThat(second.generation()).isEqualTo(2);
        assertThat(second.ticket().operationKind()).isEqualTo(FulfillmentOperationKind.QUERY_ORDER);
        assertThat(second.ticket().billno()).isEqualTo(f.bo().getBillno());
        assertThat(second.ticket().connectorVersionId()).isEqualTo(200);
        assertThat(second.ticket().offerVersionId()).isEqualTo(100);
        assertThat(flow.apply(first, unknown(), "late-first-thread")).isEqualTo("STALE_PERMIT");
        flow.apply(second, unknown(), "restart-query");
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
        assertThat(tasks.selectByTypeAndKey(CardshopFulfillmentLifecycle.RECOVERY_TASK,
                f.op().getOperationNo() + ":2:result")).isNotNull();
    }

    @Test void twoIndependentNodesCannotClaimSameRecoveryGeneration() throws Exception {
        var f = db.seed(); var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
        var first = flow.claim(f.op().getOperationNo(), db.ticket(f), false, null);
        due(f);
        var go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<CardshopFulfillmentLifecycle.Permit> claim = () -> { go.await(); return flow.claim(f.op().getOperationNo(), db.ticket(f), true, first.generation()); };
            var a = pool.submit(claim); var b = pool.submit(claim); go.countDown();
            assertThat(Arrays.asList(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)).stream().filter(Objects::nonNull).count()).isEqualTo(1);
        }
        assertThat(db.operation(f).getExecutionGeneration()).isEqualTo(2);
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
    }

    @Test void rebuiltApplicationConsumesDurableTaskThroughRealHandlerAndOnlyQueriesOriginal() throws Exception {
        var f = db.seed();
        var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
        flow.claim(f.op().getOperationNo(), db.ticket(f), false, null);
        var task = db.context.getBean(TimerTaskMapper.class).selectByTypeAndKey(
                CardshopFulfillmentLifecycle.RECOVERY_TASK, f.op().getOperationNo() + ":1:lease");
        db.restart();
        due(f);
        var factory = db.context.getBean(FulfillmentOperationTicketFactory.class);
        when(factory.create(any(), any(), any(), any(), any(), any(), any(), any(), any(), anyString()))
                .thenAnswer(call -> db.ticket(f).toBuilder().operationKind(call.getArgument(6))
                        .adapterStepCode(AdapterStepCode.QUERY_ORDER).traceId(call.getArgument(9)).build());
        var executor = db.context.getBean(OperationExecutorPort.class);
        var sent = new java.util.ArrayList<OperationTicket>();
        when(executor.execute(any())).thenAnswer(call -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            var ticket = (OperationTicket) call.getArgument(0); sent.add(ticket);
            return CardshopSettlementIntegrationTest.failed(f, 2, "REFUNDED", 10300, "REFUND_1", "CS_1");
        });
        var handler = db.context.getBean(CardshopRecoveryTimerHandler.class);
        var previous = org.slf4j.MDC.getCopyOfContextMap();
        try {
            org.slf4j.MDC.put("traceId", "parent-trace");
            handler.handle(new TimerTaskContext(task.getTaskNo(), task.getId(), 1, 1, "new-node"),
                    new ObjectMapper().readTree(task.getPayloadJson()));
            assertThat(org.slf4j.MDC.get("traceId")).isEqualTo("parent-trace");
        } finally {
            if (previous == null) org.slf4j.MDC.clear(); else org.slf4j.MDC.setContextMap(previous);
        }
        assertThat(sent).hasSize(1);
        assertThat(sent.getFirst().operationKind()).isEqualTo(FulfillmentOperationKind.QUERY_ORDER);
        assertThat(sent.getFirst().billno()).isEqualTo(f.bo().getBillno());
        assertThat(sent.getFirst().executionGeneration()).isEqualTo(2);
        assertThat(sent.getFirst().traceId()).isNotEqualTo("parent-trace");
        assertThat(db.amount(f, "released_amount")).isEqualTo(12000);
        handler.handle(new TimerTaskContext(task.getTaskNo(), task.getId(), 2, 2, "new-node"),
                new ObjectMapper().readTree(task.getPayloadJson()));
        assertThat(sent).hasSize(1);
    }

    @Test void repeatedNotFoundRetainsFundsAndDeadlineBecomesOneManualCaseNotNewCreate() {
        var f = db.seed(); var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
        var permit = flow.claim(f.op().getOperationNo(), db.ticket(f), false, null);
        for (int i = 0; i < 4; i++) {
            flow.apply(permit, unknown(), "not-found"); due(f);
            permit = flow.claim(f.op().getOperationNo(), db.ticket(f), true, permit.generation());
            assertThat(permit).isNotNull();
        }
        flow.apply(permit, unknown(), "not-found"); due(f);
        db.jdbc.update("UPDATE sc_fulfillment_operation SET recovery_deadline_at=DATE_SUB(NOW(3),INTERVAL 1 SECOND) WHERE id=?", f.op().getId());
        assertThat(flow.claim(f.op().getOperationNo(), db.ticket(f), true, permit.generation())).isNull();
        assertThat(db.operation(f).getStatus()).isEqualTo(com.aifuli.module.supplychain.border.order.domain.SupplierOrderOperationStatus.MANUAL.getCode());
        assertThat(db.operation(f).getCompletedAt()).isNull();
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
        assertThat(db.amount(f, "released_amount")).isZero();
        assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM sc_b_order WHERE order_id=?", Long.class, f.order().getId())).isEqualTo(1);
        assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_exception_case WHERE operation_id=? AND active_case_flag=1",
                Long.class, f.op().getId())).isEqualTo(1);
    }

    @Test void timerInsertFailureRollsBackClaimCheckpointAndSendMarker() {
        var f = db.seed(); var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
        db.jdbc.execute("ALTER TABLE sc_timer_task ADD CONSTRAINT ck_cs_timer_test CHECK (idempotency_key <> '" + f.op().getOperationNo() + ":1:lease')");
        try {
            assertThatThrownBy(() -> flow.claim(f.op().getOperationNo(), db.ticket(f), false, null))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(db.operation(f).getStatus()).isEqualTo((short) 0);
            assertThat(db.operation(f).getCheckpointCiphertext()).isNull();
            assertThat(db.operation(f).getBusinessSendPossibleAt()).isNull();
        } finally { db.jdbc.execute("ALTER TABLE sc_timer_task DROP CHECK ck_cs_timer_test"); }
    }

    @Test void changedFrozenPriceOrIdentityCannotBeUsedForRecovery() {
        var f = db.seed(); var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
        flow.claim(f.op().getOperationNo(), db.ticket(f), false, null); due(f);
        assertThatThrownBy(() -> flow.claim(f.op().getOperationNo(), db.ticket(f).toBuilder().externalSkuCode("new-product").build(), true, 1L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(db.operation(f).getExecutionGeneration()).isEqualTo(1);
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
    }

    @Test void oldVersionIsObservationOnlyAndSameVersionConflictCannotRelease() {
        var f = db.seed(); var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
        var first = flow.claim(f.op().getOperationNo(), db.ticket(f), false, null);
        flow.apply(first, CardshopSettlementIntegrationTest.failed(f, 3, "REFUND_PENDING", 0, null, "CS_1"), "v3");
        due(f);
        var second = flow.claim(f.op().getOperationNo(), db.ticket(f), true, 1L);
        assertThat(flow.apply(second, CardshopSettlementIntegrationTest.failed(f, 2, "REFUNDED", 10300, "REFUND", "CS_1"), "v2"))
                .isEqualTo("OLD_SNAPSHOT");
        assertThat(db.amount(f, "released_amount")).isZero();
        due(f);
        var third = flow.claim(f.op().getOperationNo(), db.ticket(f), true, 2L);
        assertThat(flow.apply(third, CardshopSettlementIntegrationTest.failed(f, 3, "REFUNDED", 10300, "REFUND", "CS_1"), "v3-conflict"))
                .isEqualTo("CARDSHOP_SNAPSHOT_CONFLICT");
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
    }

    /** 连接器退役后在途恢复仍只读原冻结快照查单并收敛资金；首次FULFILL仍被PUBLISHED门禁拒绝。设计§6.2第8条。 */
    @Test void retiredConnectorStillAllowsRecoveryQueryButNotFirstFulfill() throws Exception {
        var f = db.seed();
        var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
        flow.claim(f.op().getOperationNo(), db.ticket(f), false, null);
        var task = db.context.getBean(TimerTaskMapper.class).selectByTypeAndKey(
                CardshopFulfillmentLifecycle.RECOVERY_TASK, f.op().getOperationNo() + ":1:lease");
        var resolver = db.context.getBean(com.aifuli.module.supplychain.supplieradapter.metadata.PublishedConnectorConfigurationResolver.class);
        var config = resolver.resolveFrozenSnapshot(200L);
        // 模拟退役：仅PUBLISHED入口拒绝，只读冻结快照仍可解析原版本。
        when(resolver.resolve(anyLong())).thenThrow(new IllegalStateException("Connector version is not published"));
        try {
            var factory = db.context.getBean(FulfillmentOperationTicketFactory.class);
            when(factory.create(any(), any(), any(), any(), any(), any(), any(), any(), any(), anyString()))
                    .thenAnswer(call -> db.ticket(f).toBuilder().operationKind(call.getArgument(6))
                            .adapterStepCode(AdapterStepCode.QUERY_ORDER).traceId(call.getArgument(9)).build());
            var executor = db.context.getBean(OperationExecutorPort.class);
            var sent = new java.util.ArrayList<OperationTicket>();
            when(executor.execute(any())).thenAnswer(call -> {
                sent.add(call.getArgument(0));
                return CardshopSettlementIntegrationTest.failed(f, 2, "REFUNDED", 10300, "REFUND_1", "CS_1");
            });
            due(f);
            var handler = db.context.getBean(CardshopRecoveryTimerHandler.class);
            handler.handle(new TimerTaskContext(task.getTaskNo(), task.getId(), 1, 1, "retired-node"),
                    new ObjectMapper().readTree(task.getPayloadJson()));
            assertThat(sent).hasSize(1);
            assertThat(sent.getFirst().operationKind()).isEqualTo(FulfillmentOperationKind.QUERY_ORDER);
            assertThat(sent.getFirst().billno()).isEqualTo(f.bo().getBillno());
            assertThat(db.amount(f, "released_amount")).isEqualTo(12000);
            var fresh = db.seed();
            assertThatThrownBy(() -> db.context.getBean(CardshopRecoveryService.class)
                    .run(fresh.op().getOperationNo(), false, null, null))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            org.mockito.Mockito.doReturn(config).when(resolver).resolve(anyLong());
        }
    }

    private static OperationOutcome unknown() { return OperationOutcome.builder().outcomeClass(OperationOutcomeClass.RESULT_UNKNOWN).build(); }
    private static void due(CardshopIntegrationSupport.Fixture f) {
        db.jdbc.update("UPDATE sc_fulfillment_operation SET execution_lease_until=DATE_SUB(NOW(3),INTERVAL 1 SECOND),next_recover_at=DATE_SUB(NOW(3),INTERVAL 1 SECOND) WHERE id=?", f.op().getId());
    }
}
