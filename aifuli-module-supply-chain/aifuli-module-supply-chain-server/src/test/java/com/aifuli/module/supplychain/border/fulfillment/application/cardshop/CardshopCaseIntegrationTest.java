package com.aifuli.module.supplychain.border.fulfillment.application.cardshop;

import com.aifuli.module.supplychain.border.fulfillment.application.*;
import com.aifuli.module.supplychain.border.fulfillment.application.huashengflow.HuashengCheckpointCodec;
import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.infrastructure.timer.*;
import com.aifuli.module.supplychain.infrastructure.timer.dal.mysql.TimerTaskMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 卡管MANUAL只允许原单核实，不能通过华昇动作绕过到账判据。设计见卡管接入§6.3。 */
class CardshopCaseIntegrationTest {
    static CardshopIntegrationSupport db;
    static org.springframework.context.ConfigurableApplicationContext adminContext;
    static FulfillmentCaseAdminService admin;

    @BeforeAll static void start() {
        db = new CardshopIntegrationSupport();
        adminContext = new SpringApplicationBuilder(AdminConfig.class).parent(db.context)
                .web(WebApplicationType.NONE).properties("aifuli.supply-chain.cardshop-fulfillment.enabled=true").run();
        admin = adminContext.getBean(FulfillmentCaseAdminService.class);
    }
    @AfterAll static void stop() { if (adminContext != null) adminContext.close(); if (db != null) db.close(); }
    @BeforeEach void resetOutboundFixtures() {
        reset(db.context.getBean(OperationExecutorPort.class), db.context.getBean(FulfillmentOperationTicketFactory.class));
    }

    @Test void manualCardshopAcceptsOneIdempotentVerifyWithoutReleasingFunds() throws Exception {
        var f = manual();
        String caseNo = caseNo(f);
        var detail = admin.getCaseDetail(caseNo);
        assertThatThrownBy(() -> admin.submitVerify(new FulfillmentCaseAdminService.VerifySubmitCommand(caseNo,
                "CS-VERSION-" + f.op().getId(), detail.caseVersion() + 1, detail.generation(), "旧Case版本", 7L)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> admin.submitVerify(new FulfillmentCaseAdminService.VerifySubmitCommand(caseNo,
                "CS-GEN-" + f.op().getId(), detail.caseVersion(), detail.generation() + 1, "旧执行代次", 7L)))
                .isInstanceOf(IllegalStateException.class);
        var command = new FulfillmentCaseAdminService.VerifySubmitCommand(caseNo, "CS-VERIFY-" + f.op().getId(),
                detail.caseVersion(), detail.generation(), "核对原单退款", 7L);
        var received = admin.submitVerify(command);
        assertThat(received.executionStatus()).isEqualTo("RECEIVED");
        assertThat(admin.submitVerify(command).actionNo()).isEqualTo(received.actionNo());
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
        var task = db.context.getBean(TimerTaskMapper.class).selectByTypeAndKey("CARDSHOP_CASE_VERIFY", "start:" + received.actionNo());
        assertThat(task).isNotNull();
        assertThatThrownBy(() -> admin.submitVerify(new FulfillmentCaseAdminService.VerifySubmitCommand(caseNo,
                received.actionNo(), detail.caseVersion(), detail.generation(), "异参", 7L)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> admin.confirmFailure(new FulfillmentCaseAdminService.ConfirmFailureCommand(caseNo,
                "CS-CLOSE-" + f.op().getId(), received.actionNo(), detail.caseVersion(), detail.generation(), "绕过退款", 7L)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> admin.retryTake(new FulfillmentCaseAdminService.RetryTakeCommand(caseNo,
                "CS-TAKE-" + f.op().getId(), received.actionNo(), detail.caseVersion(), detail.generation(), "绕过卡管原单", 7L)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> admin.submitVerify(new FulfillmentCaseAdminService.VerifySubmitCommand(caseNo,
                received.actionNo(), detail.caseVersion(), detail.generation(), "核对原单退款", 8L)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void pendingThenRefundedOnlyReleasesOnceAndHistoricalActionKeepsItsOwnObservation() throws Exception {
        var f = manual(); stubTicket(f);
        var executor = db.context.getBean(OperationExecutorPort.class);
        var queries = new java.util.ArrayList<OperationTicket>();
        when(executor.execute(org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
            var ticket = (OperationTicket) call.getArgument(0); queries.add(ticket);
            assertThat(ticket.operationKind()).isEqualTo(FulfillmentOperationKind.QUERY_ORDER);
            assertThat(ticket.billno()).isEqualTo(f.bo().getBillno());
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return CardshopSettlementIntegrationTest.failed(f, queries.size() + 1,
                    queries.size() == 1 ? "REFUND_PENDING" : "REFUNDED", queries.size() == 1 ? 0 : 10300,
                    queries.size() == 1 ? null : "REFUND_1", "CS_1");
        });
        var service = adminContext.getBean(CardshopCaseService.class);
        var first = submit(f, "PENDING-");
        service.execute(first.actionNo(), null); service.execute(first.actionNo(), null);
        assertThat(queries).hasSize(1);
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
        assertThat(db.operation(f).getStatus()).isEqualTo(com.aifuli.module.supplychain.border.order.domain.SupplierOrderOperationStatus.MANUAL.getCode());
        var second = submit(f, "REFUNDED-");
        service.execute(second.actionNo(), null); service.execute(second.actionNo(), null);
        assertThat(queries).hasSize(2);
        assertThat(db.amount(f, "released_amount")).isEqualTo(12000);
        assertThat(db.amount(f, "committed_amount")).isZero();
        assertThat(admin.getCaseDetail(caseNo(f)).cardshop().canVerifyOriginalOrder()).isFalse();
        assertThat(admin.getAction(caseNo(f), first.actionNo()).cardshop().supplierChargeState()).isEqualTo("REFUND_PENDING");
        var result = admin.getAction(caseNo(f), second.actionNo());
        assertThat(result.cardshop().refundedAmountFen()).isEqualTo("10300");
        assertThat(result.cardshop().refundRecordId()).isEqualTo("REFUND_1");
        var serialized = new ObjectMapper().findAndRegisterModules().valueToTree(result);
        assertThat(serialized.path("refundedAmountFen").isTextual()).isTrue();
        assertThat(serialized.path("supplierObservedVersion").asText()).isEqualTo("3");
        assertThat(serialized.has("cardshop")).isFalse();
    }

    @Test void notFoundAndTransportUnknownRemainDistinctInActionHistory() {
        var f = manual(); stubTicket(f);
        var executor = db.context.getBean(OperationExecutorPort.class);
        var service = adminContext.getBean(CardshopCaseService.class);
        when(executor.execute(org.mockito.ArgumentMatchers.any())).thenReturn(
                OperationOutcome.builder().outcomeClass(OperationOutcomeClass.RESULT_UNKNOWN)
                        .externalErrorCode("NOT_FOUND").build(),
                OperationOutcome.builder().outcomeClass(OperationOutcomeClass.RESULT_UNKNOWN).build());
        var missing = submit(f, "MISSING-");
        service.execute(missing.actionNo(), null);
        var unknown = submit(f, "UNKNOWN-");
        service.execute(unknown.actionNo(), null);

        var first = admin.getAction(caseNo(f), missing.actionNo());
        var second = admin.getAction(caseNo(f), unknown.actionNo());
        assertThat(first.executionStatus()).isEqualTo("UNKNOWN");
        assertThat(first.externalSupplierStatus()).isEqualTo("NOT_FOUND");
        assertThat(second.executionStatus()).isEqualTo("UNKNOWN");
        assertThat(second.externalSupplierStatus()).isNull();
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
        assertThat(db.amount(f, "released_amount")).isZero();
        assertThat(admin.getCaseDetail(caseNo(f)).cardshop().canVerifyOriginalOrder()).isTrue();
    }

    @Test void startedCrashExpiresWithoutSecondQueryAndLateResultCannotRelease() {
        var f = manual(); stubTicket(f);
        var action = submit(f, "CRASH-");
        var service = adminContext.getBean(CardshopCaseService.class);
        var permit = service.start(action.actionNo(), "before-crash");
        assertThat(permit).isNotNull();
        assertThat(service.start(action.actionNo(), "duplicate")).isNull();
        db.jdbc.update("UPDATE sc_fulfillment_case_action SET lease_until=DATE_SUB(NOW(3),INTERVAL 1 SECOND) WHERE action_no=?", action.actionNo());
        service.execute(action.actionNo(), null);
        assertThat(admin.getAction(caseNo(f), action.actionNo()).executionStatus()).isEqualTo("UNKNOWN");
        assertThat(service.complete(action.actionNo(), permit,
                CardshopSettlementIntegrationTest.failed(f, 2, "REFUNDED", 10300, "REFUND_1", "CS_1"), "late"))
                .isEqualTo("STALE_ACTION");
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
        assertThat(submit(f, "RETRY-NEW-").executionStatus()).isEqualTo("RECEIVED");
    }

    @Test void legalActionNumbersCannotCollideWithAnotherActionsFinalizer() {
        var f = manual(); stubTicket(f);
        when(db.context.getBean(OperationExecutorPort.class).execute(org.mockito.ArgumentMatchers.any()))
                .thenReturn(OperationOutcome.builder().outcomeClass(OperationOutcomeClass.RESULT_UNKNOWN).build());
        var service = adminContext.getBean(CardshopCaseService.class);
        String base = "COLLIDE-" + f.op().getId();
        var detail = admin.getCaseDetail(caseNo(f));
        var first = admin.submitVerify(new FulfillmentCaseAdminService.VerifySubmitCommand(caseNo(f), base + ":finalize",
                detail.caseVersion(), detail.generation(), "先核实后缀编号", 7L));
        service.execute(first.actionNo(), null);
        detail = admin.getCaseDetail(caseNo(f));
        var second = admin.submitVerify(new FulfillmentCaseAdminService.VerifySubmitCommand(caseNo(f), base,
                detail.caseVersion(), detail.generation(), "再核实原编号", 7L));
        service.execute(second.actionNo(), null);
        assertThat(admin.getAction(caseNo(f), second.actionNo()).executionStatus()).isEqualTo("UNKNOWN");
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
    }

    @Test void frozenMaterialFailureTerminatesUnstartedIntentAndAllowsFreshCommand() {
        var f = manual();
        when(db.context.getBean(FulfillmentOperationTicketFactory.class).create(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString()))
                .thenThrow(new IllegalStateException("合成冻结凭据不可用"));
        var action = submit(f, "NO-MATERIAL-");
        var service = adminContext.getBean(CardshopCaseService.class);
        assertThatThrownBy(() -> service.execute(action.actionNo(), null)).isInstanceOf(IllegalStateException.class);
        assertThat(admin.getAction(caseNo(f), action.actionNo()).executionStatus()).isEqualTo("UNKNOWN");
        assertThat(admin.getCaseDetail(caseNo(f)).cardshop().canVerifyOriginalOrder()).isTrue();
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
        service.execute(action.actionNo(), null);
        reset(db.context.getBean(FulfillmentOperationTicketFactory.class));
        stubTicket(f);
        assertThat(submit(f, "FIXED-MATERIAL-").executionStatus()).isEqualTo("RECEIVED");
        verifyNoInteractions(db.context.getBean(OperationExecutorPort.class));
    }

    @Test void persistedManualTaskKeepsOriginalSourceAndRestoresCallingContext() throws Exception {
        var f = manual(); stubTicket(f);
        org.slf4j.MDC.put("traceId", "http-source");
        org.slf4j.MDC.put("originTraceId", "original-source");
        try {
            var action = submit(f, "TRACE-");
            var task = db.context.getBean(TimerTaskMapper.class).selectByTypeAndKey("CARDSHOP_CASE_VERIFY", "start:" + action.actionNo());
            var payload = new ObjectMapper().readTree(task.getPayloadJson());
            assertThat(payload.path("originTraceId").asText()).isEqualTo("original-source");
            when(db.context.getBean(OperationExecutorPort.class).execute(org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
                assertThat(org.slf4j.MDC.get("traceId")).isNotEqualTo("http-source");
                assertThat(org.slf4j.MDC.get("executionId")).isNotEqualTo(org.slf4j.MDC.get("traceId"));
                assertThat(org.slf4j.MDC.get("originTraceId")).isEqualTo("original-source");
                return OperationOutcome.builder().outcomeClass(OperationOutcomeClass.RESULT_UNKNOWN).build();
            });
            adminContext.getBean(CardshopCaseTimerHandler.class).handle(new TimerTaskContext(task.getTaskNo(), task.getId(), 1, 1, "node"), payload);
            assertThat(org.slf4j.MDC.get("traceId")).isEqualTo("http-source");
            assertThat(org.slf4j.MDC.get("originTraceId")).isEqualTo("original-source");
        } finally { org.slf4j.MDC.clear(); }
    }

    @Test void unknownAndIncompleteRefundRemainManualAndPreserveReservation() {
        var f = manual(); stubTicket(f);
        var executor = db.context.getBean(OperationExecutorPort.class);
        when(executor.execute(org.mockito.ArgumentMatchers.any())).thenReturn(
                OperationOutcome.builder().outcomeClass(OperationOutcomeClass.RESULT_UNKNOWN).build(),
                CardshopSettlementIntegrationTest.failed(f, 2, "REFUNDED", 10300, null, "CS_1"));
        var service = adminContext.getBean(CardshopCaseService.class);
        var unknown = submit(f, "UNKNOWN-"); service.execute(unknown.actionNo(), null);
        assertThat(admin.getAction(caseNo(f), unknown.actionNo()).executionStatus()).isEqualTo("UNKNOWN");
        assertThat(admin.getAction(caseNo(f), unknown.actionNo()).cardshop().chargedAmountFen()).isNull();
        var incomplete = submit(f, "NO-RECEIPT-"); service.execute(incomplete.actionNo(), null);
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
        assertThat(db.amount(f, "released_amount")).isZero();
        assertThat(admin.getCaseDetail(caseNo(f)).canConfirmFailure()).isFalse();
        assertThat(db.operation(f).getStatus()).isEqualTo(com.aifuli.module.supplychain.border.order.domain.SupplierOrderOperationStatus.MANUAL.getCode());
    }

    @Test void completeSuccessRecoversOriginalManualOrderWithOneEncryptedAssetAndCommit() {
        var f = manual(); stubTicket(f);
        var asset = new ObjectMapper().createObjectNode().put("sequence_no", 1).put("asset_id", "CASE-ASSET-" + f.op().getId())
                .put("asset_type", "VOUCHER_CODE").put("delivery_schema_version", "1").putNull("card_code").putNull("card_secret")
                .put("voucher_code", " synthetic-case-" + f.op().getId() + " \n").putNull("voucher_url")
                .put("validity_unknown", true).putNull("valid_until").put("validity_rule", "按激活规则");
        var success = OperationOutcome.builder().outcomeClass(OperationOutcomeClass.SUCCEEDED)
                .externalOrderNo("CS_1_" + f.op().getId()).reportedSettlementAmount(10300L)
                .assets(java.util.List.of(new CardshopAssetCodec().toFact(asset)))
                .protocolFact(new CardshopOrderFact("CS_1_" + f.op().getId(), f.bo().getBillno(), 2, "SUCCEEDED", true, 1,
                        "CHARGED", 10300, 0, "PAY_1", null)).build();
        when(db.context.getBean(OperationExecutorPort.class).execute(org.mockito.ArgumentMatchers.any())).thenReturn(success);
        var action = submit(f, "SUCCESS-");
        var service = adminContext.getBean(CardshopCaseService.class);
        service.execute(action.actionNo(), null); service.execute(action.actionNo(), null);
        assertThat(db.amount(f, "committed_amount")).isEqualTo(12000);
        assertThat(db.amount(f, "released_amount")).isZero();
        assertThat(db.jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_asset WHERE b_order_id=?", Long.class, f.bo().getId())).isEqualTo(1);
        assertThat(admin.getCaseDetail(caseNo(f)).cardshop().canVerifyOriginalOrder()).isFalse();
        assertThat(admin.getAction(caseNo(f), action.actionNo()).cardshop().supplierOrderState()).isEqualTo("SUCCEEDED");
    }

    static FulfillmentCaseAdminService.CaseActionView submit(CardshopIntegrationSupport.Fixture f, String prefix) {
        var detail = admin.getCaseDetail(caseNo(f));
        return admin.submitVerify(new FulfillmentCaseAdminService.VerifySubmitCommand(caseNo(f), prefix + f.op().getId(),
                detail.caseVersion(), detail.generation(), "原单核实", 7L));
    }

    /** RECONCILE_REQUIRED端到端：MANUAL、预占不释放、详情与动作证据持续可见、允许再次核实。设计§4.5。 */
    @Test void reconcileRequiredKeepsFundsAndChargeStateVisibleAcrossVerify() throws Exception {
        var f = manual(); stubTicket(f);
        var executor = db.context.getBean(OperationExecutorPort.class);
        var queries = new java.util.ArrayList<OperationTicket>();
        when(executor.execute(org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
            queries.add(call.getArgument(0));
            return CardshopSettlementIntegrationTest.failed(f, queries.size() + 1, "RECONCILE_REQUIRED", 0, null, "CS_1");
        });
        var service = adminContext.getBean(CardshopCaseService.class);
        var first = submit(f, "RECONCILE-");
        service.execute(first.actionNo(), null);
        assertThat(queries).hasSize(1);
        assertThat(db.operation(f).getStatus()).isEqualTo(com.aifuli.module.supplychain.border.order.domain.SupplierOrderOperationStatus.MANUAL.getCode());
        assertThat(db.amount(f, "remaining_amount")).isEqualTo(12000);
        assertThat(db.amount(f, "released_amount")).isZero();
        assertThat(admin.getCaseDetail(caseNo(f)).cardshop().supplierChargeState()).isEqualTo("RECONCILE_REQUIRED");
        assertThat(admin.getAction(caseNo(f), first.actionNo()).cardshop().supplierChargeState()).isEqualTo("RECONCILE_REQUIRED");
        assertThat(admin.getCaseDetail(caseNo(f)).cardshop().canVerifyOriginalOrder()).isTrue();
        var second = submit(f, "RECONCILE-AGAIN-");
        service.execute(second.actionNo(), null);
        assertThat(queries).hasSize(2);
        assertThat(db.amount(f, "released_amount")).isZero();
        assertThat(admin.getAction(caseNo(f), second.actionNo()).cardshop().supplierChargeState()).isEqualTo("RECONCILE_REQUIRED");
    }
    static void stubTicket(CardshopIntegrationSupport.Fixture f) {
        when(db.context.getBean(FulfillmentOperationTicketFactory.class).create(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(call -> db.ticket(f).toBuilder().operationKind(FulfillmentOperationKind.QUERY_ORDER)
                        .adapterStepCode(AdapterStepCode.QUERY_ORDER).traceId(call.getArgument(9)).build());
    }

    static CardshopIntegrationSupport.Fixture manual() {
        var f = db.seed();
        var flow = db.context.getBean(CardshopFulfillmentLifecycle.class);
        var permit = flow.claim(f.op().getOperationNo(), db.ticket(f), false, null);
        flow.apply(permit, CardshopSettlementIntegrationTest.failed(f, 1, "REFUND_PENDING", 0, null, "CS_1"), "case-it");
        db.jdbc.update("UPDATE sc_fulfillment_operation SET execution_lease_until=DATE_SUB(NOW(3),INTERVAL 1 SECOND),"
                + "next_recover_at=DATE_SUB(NOW(3),INTERVAL 1 SECOND),recovery_deadline_at=DATE_SUB(NOW(3),INTERVAL 1 SECOND) WHERE id=?", f.op().getId());
        flow.claim(f.op().getOperationNo(), db.ticket(f), true, permit.generation());
        return f;
    }
    static String caseNo(CardshopIntegrationSupport.Fixture f) {
        return db.jdbc.queryForObject("SELECT case_no FROM sc_fulfillment_exception_case WHERE operation_id=?", String.class, f.op().getId());
    }
    @Configuration(proxyBeanMethods = false)
    @org.springframework.transaction.annotation.EnableTransactionManagement
    @Import({FulfillmentCaseAdminService.class, CardshopCaseService.class, CardshopCaseTimerHandler.class,
            DatabasePersistentTimer.class, PersistentTimerHandlerRegistry.class,
            FulfillmentCaseRetakeExecutionService.class,
            com.aifuli.module.supplychain.infrastructure.ledger.DefaultAppendScheduleIdentityLedgerService.class})
    static class AdminConfig {
        @Bean HuashengCheckpointCodec huasheng() { return mock(HuashengCheckpointCodec.class); }
        @Bean FulfillmentCaseVerifyExecutionService huashengVerify() { return mock(FulfillmentCaseVerifyExecutionService.class); }
    }
}
