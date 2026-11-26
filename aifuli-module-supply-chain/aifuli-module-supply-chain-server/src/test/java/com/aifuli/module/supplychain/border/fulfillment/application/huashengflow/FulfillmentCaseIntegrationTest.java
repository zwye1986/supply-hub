package com.aifuli.module.supplychain.border.fulfillment.application.huashengflow;

import com.aifuli.module.supplychain.border.fulfillment.application.*;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.*;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.order.dal.dataobject.SupplyChainOrderDO;
import com.aifuli.module.supplychain.border.order.dal.mysql.SupplyChainOrderMapper;
import com.aifuli.module.supplychain.border.order.domain.SupplierOrderOperationStatus;
import com.aifuli.module.supplychain.infrastructure.security.FrozenCredentialSetResolver;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.supplieradapter.metadata.PublishedConnectorConfigurationResolver;
import com.aifuli.module.supplychain.supplieradapter.metadata.HuashengOrderV1Metadata;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.MySQLContainer;
import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 设计 §6、§9.3：独立容器，真实 Spring 事务/Liquibase/Mapper，出站边界挡板绝不连真实供应商。 */
class FulfillmentCaseIntegrationTest {
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4").withDatabaseName("case_flow");
    static ConfigurableApplicationContext context;
    FulfillmentCaseAdminService admin;
    FulfillmentCaseVerifyExecutionService verify;
    FulfillmentCaseRetakeExecutionService retake;
    FulfillmentCaseActionMapper actions;
    FulfillmentOperationMapper operations;
    JdbcTemplate jdbc;
    FixtureData fixture;

    @BeforeAll static void start() {
        MYSQL.start();
        var key = Base64.getEncoder().encodeToString(new byte[32]);
        context = new SpringApplicationBuilder(Config.class).web(WebApplicationType.NONE).run(
                "--aifuli.supply-chain.enabled=true", "--aifuli.supply-chain.datasource.url=" + MYSQL.getJdbcUrl(),
                "--aifuli.supply-chain.datasource.username=" + MYSQL.getUsername(),
                "--aifuli.supply-chain.datasource.password=" + MYSQL.getPassword(),
                "--aifuli.supply-chain.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
                "--aifuli.supply-chain.security.key-version=local-v1",
                "--aifuli.supply-chain.security.envelope-key-base64=" + key,
                "--aifuli.supply-chain.security.fingerprint-key-base64=" + key);
    }
    @AfterAll static void stop() { if (context != null) context.close(); MYSQL.stop(); }
    @BeforeEach void setup() {
        admin = context.getBean(FulfillmentCaseAdminService.class);
        verify = context.getBean(FulfillmentCaseVerifyExecutionService.class);
        retake = context.getBean(FulfillmentCaseRetakeExecutionService.class);
        actions = context.getBean(FulfillmentCaseActionMapper.class);
        operations = context.getBean(FulfillmentOperationMapper.class);
        jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
        reset(context.getBean(HuashengOperationExecutor.class));
        reset(context.getBean(com.aifuli.module.supplychain.routing.application.SupplierRoutingApplicationService.class),
                context.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.CurrentSupplyEligibilityReader.class));
        context.getBean(TestClock.class).offsetSeconds = 0;
        fixture = seed();
    }

    /** §14.1：供应商成功但缺卡只能核实原单，绝不能开放失败释放。 */
    @Test void supplierSucceededMissingAssetCanVerifyButStillCannotConfirmFailure() {
        successfulMissingAsset();
        assertThat(admin.getCaseDetail(fixture.caseDo.getCaseNo()).canConfirmFailure()).isFalse();
        String action = submit();
        assertThat(actions.selectByActionNo(action).getExecutionStatus()).isEqualTo("RECEIVED");
        assertThat(admin.getCaseDetail(fixture.caseDo.getCaseNo()).canConfirmFailure()).isFalse();
        assertThatThrownBy(() -> confirm(action)).isInstanceOf(IllegalStateException.class);
        assertFundsUntouched();
    }

    @Test void offlineEligibilityIgnoresHistoricalSupplierSuccessButHistoryRemainsReadOnly() {
        successfulMissingAsset();
        var detail = admin.getCaseDetail(fixture.caseDo.getCaseNo());
        var detailJson = context.getBean(com.fasterxml.jackson.databind.ObjectMapper.class).valueToTree(detail);
        assertThat(detailJson.path("sourceSupplierId").asLong()).isEqualTo(fixture.bOrder.getSupplierId());
        assertThat(detailJson.path("sourceOfferVersionId").asLong()).isEqualTo(100L);
        assertThat(detailJson.path("sourceConnectorVersionId").asLong()).isEqualTo(200L);
        assertThat(detailJson.path("quantity").asLong()).isEqualTo(1L);
        assertThat(detailJson.path("buyerSettlementAmount").asLong()).isEqualTo(9600L);
        assertThat(detail.canManualFail()).isTrue();
        assertThat(detail.canRefulfillSameSupplier()).isTrue();
        assertThat(detail.canRefulfillReroute()).isTrue();
        String first = id();
        admin.manualFailure(new FulfillmentCaseAdminService.ManualFailureCommand(fixture.caseDo.getCaseNo(), first,
                0L, 1L, "线下已核实", 7L));
        detail = admin.getCaseDetail(fixture.caseDo.getCaseNo());
        assertThat(detail.canManualFail()).isFalse();
        assertThat(detail.canRefulfillSameSupplier()).isFalse();
        var page = new com.aifuli.framework.common.pojo.PageParam(); page.setPageSize(1);
        var result = admin.getActions(fixture.caseDo.getCaseNo(), page);
        assertThat(result.getTotal()).isEqualTo(1L);
        var action = result.getList().getFirst();
        assertThat(action.actionNo()).isEqualTo(first);
        assertThat(action.requestReason()).isEqualTo("线下已核实");
        assertThat(action.actorId()).isEqualTo(7L);
        assertThat(action.resolutionSource()).isEqualTo("OFFLINE");
        assertThat(action.resolutionSnapshotJson()).contains("releasedCents");
        assertThat(action.completedAt()).isNotNull();
    }

    /** §14.2：外呼之外均为真实事务；重投不重取，交付与原预留提交恰一次，Case仍活动。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {201, 202, 203, 301, 302, 303, 304})
    void retakeOrchestrationDeliversAssetAndCommitsOriginalReservationExactlyOnce(int cardType) {
        successfulMissingAsset();
        String query = successfulVerify(HuashengStepFact.RefundStatus.ABSENT);
        String action = submitTake(query);
        when(context.getBean(HuashengOperationExecutor.class).execute(any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            OperationTicket ticket = call.getArgument(0);
            assertThat(ticket.traceId()).isNotBlank().isNotEqualTo(action).isNotEqualTo("fixture-upstream");
            assertThat(org.slf4j.MDC.get("traceId")).isEqualTo(ticket.traceId());
            assertThat(org.slf4j.MDC.get("executionId")).isNotBlank().isNotEqualTo(ticket.traceId());
            assertThat(org.slf4j.MDC.get("originTraceId")).isEqualTo("fixture-earlier-origin");
            assertThat(actions.selectByActionNo(action).getExecutionStatus()).isEqualTo("STARTED");
            assertThat(operations.selectById(fixture.operation.getId()).getStatus())
                    .isEqualTo(SupplierOrderOperationStatus.MANUAL.getCode());
            return takeOutcome(cardType);
        });
        Map<String, String> originalMdc = org.slf4j.MDC.getCopyOfContextMap();
        var callerMdc = Map.of("traceId", "fixture-upstream", "originTraceId", "fixture-earlier-origin",
                "callerKey", "fixture-value");
        org.slf4j.MDC.setContextMap(callerMdc);
        try {
            retake.executeRetake(action);
            assertThat(org.slf4j.MDC.getCopyOfContextMap()).isEqualTo(callerMdc);
            retake.executeRetake(action);
            assertThat(org.slf4j.MDC.getCopyOfContextMap()).isEqualTo(callerMdc);
        } finally {
            if (originalMdc == null) org.slf4j.MDC.clear(); else org.slf4j.MDC.setContextMap(originalMdc);
        }
        verify(context.getBean(HuashengOperationExecutor.class), times(1)).execute(any());
        assertThat(actions.selectByActionNo(action).getExecutionStatus()).isEqualTo("SUCCEEDED");
        assertThat(actions.selectByActionNo(action).getEvidenceCiphertext()).isNotEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_asset WHERE b_order_id=?", Long.class,
                fixture.bOrder.getId())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT committed_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class,
                fixture.request.getRequestNo())).isEqualTo(9600L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_account_ledger WHERE reference_no=? AND entry_type='COMMIT'", Long.class,
                fixture.request.getRequestNo())).isEqualTo(1L);
        assertThat(context.getBean(FulfillmentRequestMapper.class).selectById(fixture.request.getId()).getStatus())
                .isEqualTo(FulfillmentRequestStatus.SUCCEEDED.getCode());
        assertThat(context.getBean(BOrderMapper.class).selectById(fixture.bOrder.getId()).getReportedSupplierSettlementAmount()).isEqualTo(20000L);
        assertThat(context.getBean(FulfillmentExceptionCaseMapper.class).selectById(fixture.caseDo.getId()).getActiveCaseFlag()).isEqualTo(1);
    }

    @Test void retakeRequiresSameCaseFreshAuthenticatedSuccessfulVerification() {
        successfulMissingAsset();
        assertThatThrownBy(() -> submitTake(id())).isInstanceOf(RuntimeException.class);
        String query = successfulVerify(HuashengStepFact.RefundStatus.NONE);
        jdbc.update("UPDATE sc_fulfillment_case_action SET fresh_until=DATE_SUB(CURRENT_TIMESTAMP(3), INTERVAL 1 SECOND) WHERE action_no=?", query);
        assertThatThrownBy(() -> submitTake(query)).isInstanceOf(IllegalStateException.class);
        jdbc.update("UPDATE sc_fulfillment_case_action SET fresh_until=DATE_ADD(CURRENT_TIMESTAMP(3), INTERVAL 1 MINUTE), evidence_ciphertext=X'00' WHERE action_no=?", query);
        assertThatThrownBy(() -> submitTake(query)).isInstanceOf(RuntimeException.class);
        assertFundsUntouched();
    }

    @Test void retakeRejectsOtherOriginalOrderVerificationAndRefund() {
        successfulMissingAsset();
        String originalQuery = successfulVerify(HuashengStepFact.RefundStatus.ABSENT);
        FixtureData original = fixture;
        fixture = seed();
        successfulMissingAsset();
        assertThatThrownBy(() -> submitTake(originalQuery)).isInstanceOf(IllegalStateException.class);
        String refundQuery = successfulVerify(HuashengStepFact.RefundStatus.SUCCESS);
        assertThatThrownBy(() -> submitTake(refundQuery)).isInstanceOf(IllegalStateException.class);
        assertFundsUntouched();
        fixture = original;
        assertFundsUntouched();
    }

    @Test void retakeRejectsReleasedReservationAndChangedGeneration() {
        successfulMissingAsset();
        String query = successfulVerify(HuashengStepFact.RefundStatus.ABSENT);
        long generation = operations.selectById(fixture.operation.getId()).getExecutionGeneration();
        jdbc.update("UPDATE sc_fulfillment_operation SET execution_generation=execution_generation+1 WHERE id=?", fixture.operation.getId());
        assertThatThrownBy(() -> submitTake(query)).isInstanceOf(IllegalStateException.class);
        jdbc.update("UPDATE sc_fulfillment_operation SET execution_generation=? WHERE id=?", generation, fixture.operation.getId());
        var order = context.getBean(SupplyChainOrderMapper.class).selectById(fixture.bOrder.getOrderId());
        context.getBean(com.aifuli.module.supplychain.tradecore.account.application.FundReservationService.class)
                .releaseByReference(fixture.request.getBuyerId(), "CARD_ORDER", fixture.request.getRequestNo(),
                        order.getOrderNo(), "fixture-release", "fixture-release");
        assertThatThrownBy(() -> submitTake(query)).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT committed_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class,
                fixture.request.getRequestNo())).isZero();
    }

    @Test void retakeStartedMarkerPreventsTimerReplayAndExpiredLeaseCannotApplyLateAssets() {
        successfulMissingAsset();
        String action = submitTake(successfulVerify(HuashengStepFact.RefundStatus.ABSENT));
        assertThat(retake.markRetakeStarted(action)).isNotNull();
        assertThat(retake.markRetakeStarted(action)).isNull();
        long generation = operations.selectById(fixture.operation.getId()).getExecutionGeneration();
        jdbc.update("UPDATE sc_fulfillment_case_action SET lease_until=DATE_SUB(CURRENT_TIMESTAMP(3), INTERVAL 1 SECOND) WHERE action_no=?", action);
        retake.finalizeExpiredRetake(action);
        retake.finalizeExpiredRetake(action);
        retake.recordRetakeResult(action, takeOutcome());
        retake.completeRetake(action);
        assertThat(actions.selectByActionNo(action).getExecutionStatus()).isEqualTo("UNKNOWN");
        assertThat(actions.selectByActionNo(action).getActiveIntentFlag()).isNull();
        assertThat(actions.selectByActionNo(action).getEvidenceCiphertext()).isNotEmpty();
        assertThat(operations.selectById(fixture.operation.getId()).getExecutionGeneration()).isGreaterThan(generation);
        assertThat(retake.markRetakeStarted(action)).isNull();
        assertFundsUntouched();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_asset WHERE b_order_id=?", Long.class,
                fixture.bOrder.getId())).isZero();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ASSET", "AUDIT", "LEDGER", "ACTION"})
    void retakePersistenceFailureRollsBackDeliveryButPreservesEncryptedSupplierResult(String failureBoundary) {
        successfulMissingAsset();
        String action = submitTake(successfulVerify(HuashengStepFact.RefundStatus.ABSENT));
        retake.markRetakeStarted(action);
        retake.recordRetakeResult(action, takeOutcome());
        byte[] evidence = actions.selectByActionNo(action).getEvidenceCiphertext();
        String table = switch (failureBoundary) {
            case "ASSET" -> "sc_fulfillment_asset";
            case "AUDIT" -> "sc_order_status_log";
            case "LEDGER" -> "sc_account_ledger";
            case "ACTION" -> "sc_fulfillment_case_action";
            default -> throw new IllegalArgumentException("未知测试失败边界");
        };
        String condition = switch (failureBoundary) {
            case "ASSET" -> "b_order_id <> " + fixture.bOrder.getId();
            case "AUDIT" -> "order_id <> " + fixture.bOrder.getOrderId();
            case "LEDGER" -> "reference_no <> '" + fixture.request.getRequestNo() + "' OR entry_type <> 'COMMIT'";
            case "ACTION" -> "action_no <> '" + action + "' OR execution_status <> 'SUCCEEDED'";
            default -> throw new IllegalArgumentException("未知测试失败边界");
        };
        jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT ck_retake_fixture_rollback CHECK (" + condition + ")");
        try {
            try { retake.completeRetake(action); } catch (RuntimeException expected) { retake.completeRetakeUnknown(action); }
            assertThat(actions.selectByActionNo(action).getExecutionStatus()).isEqualTo("UNKNOWN");
            assertThat(actions.selectByActionNo(action).getEvidenceCiphertext()).isEqualTo(evidence).isNotEmpty();
            assertThat(context.getBean(FulfillmentRequestMapper.class).selectById(fixture.request.getId()).getStatus())
                    .isNotEqualTo(FulfillmentRequestStatus.SUCCEEDED.getCode());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_asset WHERE b_order_id=?", Long.class,
                    fixture.bOrder.getId())).isZero();
            assertFundsUntouched();
        } finally { jdbc.execute("ALTER TABLE " + table + " DROP CHECK ck_retake_fixture_rollback"); }
    }

    @Test void retakeSameFingerprintIsIdempotentButChangedReasonIsRejected() {
        successfulMissingAsset();
        String query = successfulVerify(HuashengStepFact.RefundStatus.ABSENT);
        String action = id();
        long generation = operations.selectById(fixture.operation.getId()).getExecutionGeneration();
        var command = new FulfillmentCaseAdminService.RetryTakeCommand(fixture.caseDo.getCaseNo(), action, query,
                0L, generation, "原单取卡", 7L);
        assertThat(admin.retryTake(command).actionNo()).isEqualTo(action);
        assertThat(jdbc.queryForObject("SELECT request_reason FROM sc_fulfillment_case_action WHERE action_no=?",
                String.class, action)).isEqualTo(command.reason());
        assertThat(admin.retryTake(command).actionNo()).isEqualTo(action);
        assertThatThrownBy(() -> admin.retryTake(new FulfillmentCaseAdminService.RetryTakeCommand(command.caseNo(), action,
                query, 0L, generation, "不同原因", 7L))).isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE action_no=?", Long.class, action)).isEqualTo(1L);
    }

    @Test void retakeClaimRechecksReservationAfterCommandWasAccepted() {
        successfulMissingAsset();
        String action = submitTake(successfulVerify(HuashengStepFact.RefundStatus.NONE));
        var order = context.getBean(SupplyChainOrderMapper.class).selectById(fixture.bOrder.getOrderId());
        context.getBean(com.aifuli.module.supplychain.tradecore.account.application.FundReservationService.class)
                .releaseByReference(fixture.request.getBuyerId(), "CARD_ORDER", fixture.request.getRequestNo(),
                        order.getOrderNo(), "fixture-release", "fixture-release");
        try { assertThat(retake.markRetakeStarted(action)).isNull(); }
        catch (IllegalStateException expected) { /* 拒绝可以在认领边界直接上抛，但绝不能写STARTED。 */ }
        assertThat(actions.selectByActionNo(action).getExecutionStatus()).isNotEqualTo("STARTED");
        verifyNoInteractions(context.getBean(HuashengOperationExecutor.class));
    }

    @Test void retakeCooldownIsIndependentOfQueryCooldownAndDoesNotConsumeAnExtraClaim() {
        successfulMissingAsset();
        String first = submitTake(successfulVerify(HuashengStepFact.RefundStatus.NONE));
        context.getBean(TestClock.class).offsetSeconds += 30;
        assertThat(retake.markRetakeStarted(first)).isNotNull();
        retake.completeRetakeUnknown(first);
        context.getBean(TestClock.class).offsetSeconds += 31;
        String query = successfulVerify(HuashengStepFact.RefundStatus.NONE);
        // QUERY已满60秒；TAKE距上次认领只有31秒，仍应独立拒绝。
        assertThatThrownBy(() -> submitTake(query)).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE b_order_id=? AND take_started_flag=1",
                Long.class, fixture.bOrder.getId())).isEqualTo(1L);
        context.getBean(TestClock.class).offsetSeconds += 30;
        String second = submitTake(query);
        assertThat(retake.markRetakeStarted(second)).isNotNull();
        retake.completeRetakeUnknown(second);
        assertFundsUntouched();
    }

    @Test void retakeBudgetSurvivesUnknownCompletionAndEnforcesSixtySecondCooldown() {
        successfulMissingAsset();
        String first = submitTake(successfulVerify(HuashengStepFact.RefundStatus.NONE));
        assertThat(retake.markRetakeStarted(first)).isNotNull();
        retake.completeRetakeUnknown(first);
        // UNKNOWN消耗永久预算，必须重新核实；原单核实与TAKE的60秒限制都不能被新action绕过。
        assertThatThrownBy(this::submit).isInstanceOf(IllegalStateException.class);
        for (int attempt = 1; attempt < 3; attempt++) {
            context.getBean(TestClock.class).offsetSeconds += 61;
            String action = submitTake(successfulVerify(HuashengStepFact.RefundStatus.NONE));
            assertThat(retake.markRetakeStarted(action)).isNotNull();
            retake.completeRetakeUnknown(action);
        }
        context.getBean(TestClock.class).offsetSeconds += 61;
        String query = successfulVerify(HuashengStepFact.RefundStatus.NONE);
        assertThatThrownBy(() -> submitTake(query)).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE b_order_id=? AND take_started_flag=1",
                Long.class, fixture.bOrder.getId())).isEqualTo(3L);
        assertFundsUntouched();
    }

    /** §14.2：调用诊断失败不能回滚已独立保存的完整TAKE返回。 */
    @Test void retakeCallDiagnosticFailurePreservesFullActionEvidenceAndStopsDelivery() throws Exception {
        successfulMissingAsset();
        String action = submitTake(successfulVerify(HuashengStepFact.RefundStatus.ABSENT));
        var outcome = takeOutcome();
        when(context.getBean(HuashengOperationExecutor.class).execute(any())).thenReturn(outcome);
        jdbc.execute("ALTER TABLE sc_fulfillment_call_log ADD CONSTRAINT ck_retake_diagnostic_rollback CHECK (operation_id <> "
                + fixture.operation.getId() + " OR endpoint_code <> 'TAKE')");
        try {
            assertThat(retake.executeRetake(action)).isEqualTo("TAKE_UNKNOWN");
            assertThat(actions.selectByActionNo(action).getExecutionStatus()).isEqualTo("UNKNOWN");
            assertRecordedTakePayload(action, outcome.assets().getFirst().protectedPayload());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_asset WHERE b_order_id=?", Long.class,
                    fixture.bOrder.getId())).isZero();
            assertFundsUntouched();
        } finally { jdbc.execute("ALTER TABLE sc_fulfillment_call_log DROP CHECK ck_retake_diagnostic_rollback"); }
    }

    /** 合法大字段的双份投影再经Base64编码后会超过BLOB上限，必须完整留证与交付。 */
    @Test void retakeLongCredentialsPersistCompleteEvidenceBeyondBlobLimitAndDeliver() throws Exception {
        successfulMissingAsset();
        String action = submitTake(successfulVerify(HuashengStepFact.RefundStatus.ABSENT));
        var asset = new HuashengType201AssetCodec().toFact(HuashengType201AssetCodecTest.card(
                "{\"type\":201,\"code\":\"" + "C".repeat(14000) + "\",\"pass\":\"" + "P".repeat(14000) + "\"}"));
        var outcome = takeOutcome(asset);
        when(context.getBean(HuashengOperationExecutor.class).execute(any())).thenReturn(outcome);
        assertThat(retake.executeRetake(action)).isEqualTo("TAKE_COMPLETED");
        assertThat(actions.selectByActionNo(action).getExecutionStatus()).isEqualTo("SUCCEEDED");
        assertThat(actions.selectByActionNo(action).getEvidenceCiphertext().length).isGreaterThan(65535);
        assertRecordedTakePayload(action, asset.protectedPayload());
        var saved = context.getBean(FulfillmentAssetMapper.class).selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<FulfillmentAssetDO>()
                        .eq(FulfillmentAssetDO::getBOrderId, fixture.bOrder.getId()));
        assertThat(saved).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_account_ledger WHERE reference_no=? AND entry_type='COMMIT'",
                Long.class, fixture.request.getRequestNo())).isEqualTo(1L);
    }

    @Test void previousRetakeAssetEvidenceBlocksNewTakeEvenAfterFreshSuccessfulQuery() {
        successfulMissingAsset();
        String action = submitTake(successfulVerify(HuashengStepFact.RefundStatus.NONE));
        retake.markRetakeStarted(action);
        retake.recordRetakeResult(action, takeOutcome());
        retake.completeRetakeUnknown(action);
        context.getBean(TestClock.class).offsetSeconds += 61;
        String freshQuery = successfulVerify(HuashengStepFact.RefundStatus.NONE);
        assertThatThrownBy(() -> submitTake(freshQuery)).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE b_order_id=? AND command_type='RETRY_TAKE'",
                Long.class, fixture.bOrder.getId())).isEqualTo(1L);
        assertFundsUntouched();
    }

    /** 回调先取得真实聚合锁并完成资产资金后，人工迟到返回只留证，不覆盖先交付的资产。 */
    @Test void callbackWinsBeforeRetakeReturnAndLateRetakeCannotOverwriteOrCommitTwice() {
        successfulMissingAsset();
        String action = submitTake(successfulVerify(HuashengStepFact.RefundStatus.NONE));
        retake.markRetakeStarted(action);
        jdbc.update("UPDATE sc_fulfillment_operation SET business_send_possible_at=CURRENT_TIMESTAMP(3) WHERE id=?", fixture.operation.getId());
        var callbackAsset = new HuashengType201AssetCodec().toFact(HuashengType201AssetCodecTest.card(
                "{\"type\":201,\"code\":\"callback-code\",\"pass\":\"callback-secret\"}"));
        var callback = new HuashengStepFact(HuashengStepFact.Endpoint.CALLBACK, HuashengStepFact.StepResult.ACCEPTED,
                fixture.bOrder.getBillno(), fixture.bOrder.getBillno(), 1, "200.00", 20000L, HuashengStepFact.Status.SUCCESS,
                HuashengStepFact.RefundStatus.ABSENT, HuashengStepFact.IsTake.Y, callbackAsset.protectedPayload(), List.of());
        context.getBean(HuashengFulfillmentLifecycle.class).applyCallback(fixture.bOrder.getId(), callback,
                List.of(callbackAsset), "fixture-callback-first");
        var saved = context.getBean(FulfillmentAssetMapper.class).selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<FulfillmentAssetDO>()
                        .eq(FulfillmentAssetDO::getBOrderId, fixture.bOrder.getId()));
        assertThat(saved).hasSize(1);
        byte[] winningCiphertext = saved.getFirst().getEncryptedPayload();
        retake.recordRetakeResult(action, takeOutcome());
        retake.completeRetake(action);
        assertThat(actions.selectByActionNo(action).getExecutionStatus()).isEqualTo("UNKNOWN");
        assertThat(actions.selectByActionNo(action).getEvidenceCiphertext()).isNotEmpty();
        assertThat(context.getBean(FulfillmentAssetMapper.class).selectById(saved.getFirst().getId()).getEncryptedPayload())
                .isEqualTo(winningCiphertext);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_asset WHERE b_order_id=?", Long.class,
                fixture.bOrder.getId())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_account_ledger WHERE reference_no=? AND entry_type='COMMIT'",
                Long.class, fixture.request.getRequestNo())).isEqualTo(1L);
    }

    void assertRecordedTakePayload(String actionNo, byte[] expectedPayload) throws Exception {
        var action = actions.selectByActionNo(actionNo);
        byte[] aad = String.join("|", "HS_CASE_TAKE_EVIDENCE", actionNo, action.getCaseNo(), action.getOperationNo(),
                fixture.bOrder.getConnectorVersionId().toString(), fixture.bOrder.getOfferVersionId().toString(),
                action.getActualGeneration().toString()).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] plain = context.getBean(com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort.class)
                .decrypt(action.getEvidenceCiphertext(), action.getEvidenceKeyVersion(), aad);
        try {
            var evidence = context.getBean(com.fasterxml.jackson.databind.ObjectMapper.class).readTree(plain);
            assertThat(evidence.path("completeAsset").asBoolean()).isTrue();
            assertThat(Base64.getDecoder().decode(evidence.path("assetPayload").asText())).isEqualTo(expectedPayload);
        } finally { Arrays.fill(plain, (byte) 0); }
    }

    String successfulVerify(HuashengStepFact.RefundStatus refund) {
        String action = submit();
        assertThat(verify.markVerifyStarted(action)).isNotNull();
        verify.completeVerify(action, new HuashengStepFact(HuashengStepFact.Endpoint.QUERY, HuashengStepFact.StepResult.ACCEPTED,
                fixture.bOrder.getBillno(), fixture.bOrder.getBillno(), 1, "200.00", 20000L, HuashengStepFact.Status.SUCCESS,
                refund, HuashengStepFact.IsTake.Y, null, List.of()));
        return action;
    }

    String submitTake(String query) {
        String action = id();
        admin.retryTake(new FulfillmentCaseAdminService.RetryTakeCommand(fixture.caseDo.getCaseNo(), action, query,
                0L, operations.selectById(fixture.operation.getId()).getExecutionGeneration(), "受控原单取卡测试", 7L));
        return action;
    }

    OperationOutcome takeOutcome() { return takeOutcome(201); }

    OperationOutcome takeOutcome(int cardType) {
        String source = "{\"type\":" + cardType + ",\"code\":\"fixture-code\""
                + (cardType == 202 ? "" : ",\"pass\":\"fixture-secret\"")
                + (cardType == 203 ? ",\"crc\":\"fixture-crc\"" : "")
                + (cardType >= 301 ? ",\"url\":\"https://fixture.invalid/card\",\"urlPass\":\"fixture-url-pass\"" : "") + "}";
        var asset = new HuashengType201AssetCodec().toFact(HuashengType201AssetCodecTest.card(source));
        return takeOutcome(asset);
    }

    OperationOutcome takeOutcome(OperationAssetFact asset) {
        var fact = new HuashengStepFact(HuashengStepFact.Endpoint.TAKE, HuashengStepFact.StepResult.ACCEPTED,
                fixture.bOrder.getBillno(), fixture.bOrder.getBillno(), 1, "200.00", 20000L, HuashengStepFact.Status.SUCCESS,
                HuashengStepFact.RefundStatus.ABSENT, HuashengStepFact.IsTake.Y, asset.protectedPayload(), List.of());
        return OperationOutcome.builder().outcomeClass(OperationOutcomeClass.ACCEPTED).protocolFact(fact)
                .externalOrderNo(fixture.bOrder.getBillno()).assets(List.of(asset)).build();
    }

    void successfulMissingAsset() {
        jdbc.update("UPDATE sc_supply_chain_order SET order_status=?, business_stage=? WHERE id=?",
                com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus.MANUAL.getCode(),
                com.aifuli.module.supplychain.border.order.domain.SupplyChainOrderTypes.STAGE_CARD_MANUAL, fixture.bOrder.getOrderId());
        jdbc.update("UPDATE sc_fulfillment_request SET active_b_order_id=? WHERE id=?", fixture.bOrder.getId(), fixture.request.getId());
        jdbc.update("UPDATE sc_b_order SET fulfillment_status=?, external_order_no=? WHERE id=?",
                com.aifuli.module.supplychain.border.order.domain.BOrderFulfillmentStatus.SUCCEEDED.getCode(), fixture.bOrder.getBillno(), fixture.bOrder.getId());
        jdbc.update("UPDATE sc_fulfillment_exception_case SET reason_code=? WHERE id=?",
                FulfillmentExceptionReasonCodes.HUASHENG_RECOVERY_LIMIT, fixture.caseDo.getId());
    }

    void assertFundsUntouched() {
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class,
                fixture.request.getRequestNo())).isEqualTo(9600L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_account_ledger WHERE reference_no=? AND entry_type IN ('COMMIT','RELEASE')",
                Long.class, fixture.request.getRequestNo())).isZero();
    }

    @Test void orchestrationCommitsStartedBeforeSingleOutsideTransactionQueryAndPersistsEncryptedEvidence() {
        String action = submit();
        when(context.getBean(HuashengOperationExecutor.class).execute(any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(actions.selectByActionNo(action).getExecutionStatus()).isEqualTo("STARTED");
            assertThat(java.time.Duration.between(actions.selectByActionNo(action).getUpdatedAt(),
                    actions.selectByActionNo(action).getLeaseUntil()).getSeconds()).isEqualTo(150L);
            return OperationOutcome.builder().outcomeClass(OperationOutcomeClass.ACCEPTED)
                    .protocolFact(fact(HuashengStepFact.IsTake.N)).build();
        });
        assertThat(verify.executeVerify(action)).isEqualTo("VERIFY_COMPLETED");
        assertThat(verify.executeVerify(action)).isEqualTo("ALREADY_STARTED_OR_FINISHED");
        verify(context.getBean(HuashengOperationExecutor.class), times(1)).execute(any());
        var result = actions.selectByActionNo(action);
        assertThat(result.getExecutionStatus()).isEqualTo("SUCCEEDED");
        assertThat(result.getVerifyConclusion()).isEqualTo(FulfillmentCaseAdminService.CONCLUSION_SUPPLIER_CANCELLED);
        assertThat(result.getEvidenceKeyVersion()).isEqualTo("local-v1");
        assertThat(result.getEvidenceCiphertext()).isNotEmpty();
        assertThat(result.getActiveIntentFlag()).isNull();
    }

    @Test void missingExplicitUntakenProofDoesNotQualifyCancellation() {
        String action = submit();
        verify.markVerifyStarted(action);
        verify.completeVerify(action, fact(HuashengStepFact.IsTake.ABSENT));
        assertThat(actions.selectByActionNo(action).getVerifyConclusion()).isEqualTo(FulfillmentCaseAdminService.CONCLUSION_REFUND_PENDING);
        assertThatThrownBy(() -> confirm(action)).hasMessageContaining("does not qualify");
    }

    @Test void expiryRejectsLateCompletionAndInvalidatesOwnGeneration() {
        String action = submit(); verify.markVerifyStarted(action);
        long generation = actions.selectByActionNo(action).getActualGeneration();
        jdbc.update("UPDATE sc_fulfillment_case_action SET lease_until=DATE_SUB(CURRENT_TIMESTAMP(3), INTERVAL 1 SECOND) WHERE action_no=?", action);
        verify.completeVerify(action, fact(HuashengStepFact.IsTake.N));
        assertThat(actions.selectByActionNo(action).getExecutionStatus()).isEqualTo("UNKNOWN");
        assertThat(operations.selectById(fixture.operation.getId()).getExecutionGeneration()).isEqualTo(generation + 1);
        verify.completeVerify(action, fact(HuashengStepFact.IsTake.N));
        assertThat(actions.selectByActionNo(action).getEvidenceCiphertext()).isNotEmpty();
        assertThat(actions.selectByActionNo(action).getFreshUntil()).isNull();
    }

    @Test void watchdogClearsActiveIntentAtLeaseAndIsIdempotent() {
        String action = submit(); verify.markVerifyStarted(action);
        assertThat(verify.finalizeExpiredVerify(action)).isEqualTo("LEASE_NOT_EXPIRED");
        jdbc.update("UPDATE sc_fulfillment_case_action SET lease_until=DATE_SUB(CURRENT_TIMESTAMP(3), INTERVAL 1 SECOND) WHERE action_no=?", action);
        assertThat(verify.finalizeExpiredVerify(action)).isEqualTo("FINALIZED_UNKNOWN");
        assertThat(verify.finalizeExpiredVerify(action)).isEqualTo("SKIPPED");
        assertThat(actions.selectByActionNo(action).getActiveIntentFlag()).isNull();
    }

    @Test void replayIsIdempotentButChangedActorOrReasonAndNonManualCaseAreRejected() {
        String action = submit();
        var command = new FulfillmentCaseAdminService.VerifySubmitCommand(fixture.caseDo.getCaseNo(), action, 0L, 1L, "test", 7L);
        assertThat(admin.submitVerify(command).actionNo()).isEqualTo(action);
        assertThatThrownBy(() -> admin.submitVerify(new FulfillmentCaseAdminService.VerifySubmitCommand(
                command.caseNo(), action, 0L, 1L, "test", 8L))).hasMessageContaining("fingerprint");
        verify.markVerifyStarted(action); verify.completeVerifyUnknown(action);
        jdbc.update("UPDATE sc_b_order SET fulfillment_status=20 WHERE id=?", fixture.bOrder.getId());
        assertThatThrownBy(this::submit).hasMessageContaining("人工");
    }

    @Test void evidenceTamperAndExpiredFreshnessCannotConfirm() {
        String action = submit(); verify.markVerifyStarted(action); verify.completeVerify(action, fact(HuashengStepFact.IsTake.N));
        jdbc.update("UPDATE sc_fulfillment_case_action SET fresh_until=DATE_SUB(CURRENT_TIMESTAMP(3), INTERVAL 1 SECOND) WHERE action_no=?", action);
        assertThatThrownBy(() -> confirm(action)).hasMessageContaining("fresh");
        jdbc.update("UPDATE sc_fulfillment_case_action SET fresh_until=DATE_ADD(CURRENT_TIMESTAMP(3), INTERVAL 1 MINUTE), evidence_ciphertext=X'00' WHERE action_no=?", action);
        assertThatThrownBy(() -> confirm(action)).isInstanceOf(RuntimeException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE command_type='CONFIRM_FAILURE' AND case_id=?", Long.class, fixture.caseDo.getId())).isZero();
    }

    @Test void cancellationConfirmationClosesRealAggregateCaseAndReleasesExactlyOnce() throws Exception {
        String action = submit(); verify.markVerifyStarted(action); verify.completeVerify(action, fact(HuashengStepFact.IsTake.N));
        var command = new FulfillmentCaseAdminService.ConfirmFailureCommand(fixture.caseDo.getCaseNo(), id(), action,
                0L, actions.selectByActionNo(action).getActualGeneration(), "真实资金验证", 7L);
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> { start.await(); return admin.confirmFailure(command); });
            var second = pool.submit(() -> { start.await(); return admin.confirmFailure(command); });
            start.countDown();
            assertThat(first.get(20, java.util.concurrent.TimeUnit.SECONDS).executionStatus()).isEqualTo("SUCCEEDED");
            assertThat(second.get(20, java.util.concurrent.TimeUnit.SECONDS).executionStatus()).isEqualTo("SUCCEEDED");
        }
        assertThat(admin.confirmFailure(command).executionStatus()).isEqualTo("SUCCEEDED");
        var b = context.getBean(BOrderMapper.class).selectById(fixture.bOrder.getId());
        assertThat(b.getFulfillmentStatus()).isEqualTo((short) 60);
        assertThat(b.getReportedSupplierSettlementAmount()).isEqualTo(20000L);
        assertThat(b.getExternalOrderNo()).isEqualTo(fixture.bOrder.getBillno());
        var c = context.getBean(FulfillmentExceptionCaseMapper.class).selectById(fixture.caseDo.getId());
        assertThat(c.getOperatorId()).isEqualTo(7L);
        assertThat(c.getActiveCaseFlag()).isNull();
        assertThat(c.getResolutionAction()).isEqualTo("CONFIRM_FAILURE");
        assertThat(jdbc.queryForObject("SELECT released_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class, fixture.request.getRequestNo())).isEqualTo(9600L);
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class, fixture.request.getRequestNo())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_account_ledger WHERE reference_no=? AND entry_type='RELEASE'",
                Long.class, fixture.request.getRequestNo())).isEqualTo(1L);
    }

    @Test void lockedReservationCheckHoldsUntilReleaseAndPreventsConcurrentCommit() throws Exception {
        var funds = context.getBean(com.aifuli.module.supplychain.tradecore.account.application.FundReservationService.class);
        String orderNo = context.getBean(SupplyChainOrderMapper.class).selectById(fixture.bOrder.getOrderId()).getOrderNo();
        var tx = new org.springframework.transaction.support.TransactionTemplate(context.getBean(
                "supplyChainTransactionManager", org.springframework.transaction.PlatformTransactionManager.class));
        assertThatThrownBy(() -> funds.lockSnapshotByReference(fixture.request.getBuyerId(), "CARD_ORDER", fixture.request.getRequestNo()))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var started = new java.util.concurrent.CountDownLatch(1);
            var commit = tx.execute(status -> {
                var snapshot = funds.lockSnapshotByReference(fixture.request.getBuyerId(), "CARD_ORDER", fixture.request.getRequestNo());
                assertThat(snapshot.remainingAmount()).isEqualTo(9600L);
                var future = executor.submit(() -> {
                    started.countDown();
                    return funds.commitByReference(fixture.request.getBuyerId(), "CARD_ORDER", fixture.request.getRequestNo(),
                            orderNo, "fixture-commit", "fixture-commit");
                });
                try {
                    assertThat(started.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                    assertThatThrownBy(() -> future.get(300, java.util.concurrent.TimeUnit.MILLISECONDS))
                            .isInstanceOf(java.util.concurrent.TimeoutException.class);
                    funds.releaseByReference(fixture.request.getBuyerId(), "CARD_ORDER", fixture.request.getRequestNo(),
                            orderNo, "fixture-release", "fixture-release");
                    return future;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            });
            assertThatThrownBy(() -> commit.get(5, java.util.concurrent.TimeUnit.SECONDS))
                    .isInstanceOf(java.util.concurrent.ExecutionException.class)
                    .hasCauseInstanceOf(IllegalStateException.class);
        }
        var released = funds.findSnapshotByReference(fixture.request.getBuyerId(), "CARD_ORDER", fixture.request.getRequestNo());
        assertThat(released.committedAmount()).isZero();
        assertThat(released.releasedAmount()).isEqualTo(9600L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_account_ledger WHERE reference_no=? AND entry_type IN ('COMMIT','RELEASE')",
                Long.class, fixture.request.getRequestNo())).isEqualTo(1L);
    }

    @Test void historicalSuccessWithoutDeliveredAssetStillBlocksManualFailureRelease() {
        var op = operations.selectById(fixture.operation.getId());
        var codec = context.getBean(HuashengCheckpointCodec.class);
        var binding = new HuashengCheckpoint.Binding(fixture.bOrder.getId(), fixture.bOrder.getBOrderNo(), op.getOperationNo(), 1,
                AdapterStepCode.PLACE_ORDER, 200L, 100L, op.getConfigDigest());
        var old = codec.decrypt(new HuashengCheckpointCodec.Stored(op.getCheckpointSchemaVersion(), op.getCheckpointKeyVersion(),
                op.getCheckpointCiphertext()), binding);
        var observation = new HuashengCheckpoint.Observation(
                com.aifuli.module.supplychain.supplieradapter.huasheng.protocol.HuashengEndpoint.QUERY,
                fixture.bOrder.getBillno(), fixture.bOrder.getBillno(), 1, "200.00", 20000L,
                com.aifuli.module.supplychain.supplieradapter.huasheng.protocol.HuashengOrderStatus.SUCCESS,
                com.aifuli.module.supplychain.supplieradapter.huasheng.protocol.HuashengField.absent(),
                com.aifuli.module.supplychain.supplieradapter.huasheng.protocol.HuashengField.absent());
        var stored = codec.encrypt(new HuashengCheckpoint(binding, old.placeParameters(), old.orderSn(), observation, old.progress(), null));
        op.setCheckpointSchemaVersion(stored.schemaVersion()); op.setCheckpointKeyVersion(stored.keyVersion());
        op.setCheckpointCiphertext(stored.ciphertext()); operations.updateById(op);
        String action = submit(); verify.markVerifyStarted(action); verify.completeVerify(action, fact(HuashengStepFact.IsTake.N));
        assertThatThrownBy(() -> confirm(action)).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class, fixture.request.getRequestNo())).isEqualTo(9600L);
    }

    @Test void candidateQueryPersistsBackoffAndEarlyNewCommandCannotQuery() {
        candidate(0);
        String action = submit(); verify.markVerifyStarted(action); verify.completeVerify(action, notFound());
        assertThat(actions.selectByActionNo(action).getValidNotCreatedCount()).isEqualTo(1);
        String next = submit();
        assertThat(verify.markVerifyStarted(next)).isNull();
        assertThat(actions.selectByActionNo(next).getExecutionStatus()).isEqualTo("RECEIVED");
        assertThat(actions.selectByActionNo(next).getQueryStartedFlag()).isNull();
    }

    @Test void transientCandidateQueryAdvancesBackoffWithoutIncreasingValidCount() {
        var flow = context.getBean(HuashengFulfillmentLifecycle.class);
        prepareInitialRejection(flow);
        jdbc.update("UPDATE sc_b_order SET fulfillment_status=90 WHERE id=?", fixture.bOrder.getId());
        jdbc.update("UPDATE sc_fulfillment_operation SET status=90 WHERE id=?", fixture.operation.getId());
        var clock = context.getBean(TestClock.class);
        clock.offsetSeconds = 5;
        String first = submit();
        assertThat(verify.markVerifyStarted(first)).isNotNull();
        verify.completeVerify(first, new HuashengStepFact(HuashengStepFact.Endpoint.QUERY, HuashengStepFact.StepResult.RESULT_UNKNOWN,
                fixture.bOrder.getBillno(), null, 0, null, null, null, null, null, null, List.of(), 50, null, null));
        assertThat(actions.selectByActionNo(first).getValidNotCreatedCount()).isZero();
        String second = submit();
        clock.offsetSeconds += 5;
        assertThat(verify.markVerifyStarted(second)).isNull();
        clock.offsetSeconds += 10;
        assertThat(verify.markVerifyStarted(second)).isNotNull();
        verify.completeVerifyUnknown(second);
        verify.completeVerifyUnknown(second);
        verify.completeVerify(second, notFound());
        assertThat(actions.selectByActionNo(second).getExecutionStatus()).isEqualTo("UNKNOWN");
        String third = submit();
        clock.offsetSeconds += 15;
        assertThat(verify.markVerifyStarted(third)).isNull();
        clock.offsetSeconds += 15;
        assertThat(verify.markVerifyStarted(third)).isNotNull();
    }

    @Test void successCallbackOnConflictCaseInvalidatesOldVerificationAndBlocksFutureRelease() {
        String old = submit(); verify.markVerifyStarted(old); verify.completeVerify(old, fact(HuashengStepFact.IsTake.N));
        long generation = actions.selectByActionNo(old).getActualGeneration();
        jdbc.update("UPDATE sc_fulfillment_operation SET business_send_possible_at=CURRENT_TIMESTAMP(3) WHERE id=?", fixture.operation.getId());
        var callback = new HuashengStepFact(HuashengStepFact.Endpoint.CALLBACK, HuashengStepFact.StepResult.ACCEPTED,
                fixture.bOrder.getBillno(), fixture.bOrder.getBillno(), 1, "200.00", 20000L, HuashengStepFact.Status.SUCCESS,
                HuashengStepFact.RefundStatus.ABSENT, HuashengStepFact.IsTake.Y, null, List.of());
        context.getBean(HuashengFulfillmentLifecycle.class).applyCallback(fixture.bOrder.getId(), callback, "callback");
        assertThat(context.getBean(BOrderMapper.class).selectById(fixture.bOrder.getId()).getFulfillmentStatus())
                .isEqualTo(com.aifuli.module.supplychain.border.order.domain.BOrderFulfillmentStatus.SUCCEEDED.getCode());
        assertThat(operations.selectById(fixture.operation.getId()).getExecutionGeneration()).isGreaterThan(generation);
        assertThat(admin.getCaseDetail(fixture.caseDo.getCaseNo()).canConfirmFailure()).isFalse();
        assertThatThrownBy(() -> confirm(old)).isInstanceOf(IllegalStateException.class);
        // 非恢复到限Case仍不能利用成功事实重新取得核实或失败释放入口。
        assertThatThrownBy(this::submit).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class, fixture.request.getRequestNo())).isEqualTo(9600L);
    }

    @Test void concurrentSameActionReturnsOnePersistedCommand() throws Exception {
        var command = new FulfillmentCaseAdminService.VerifySubmitCommand(fixture.caseDo.getCaseNo(), id(), 0L, 1L, "test", 7L);
        var ready = new java.util.concurrent.CountDownLatch(1);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> { ready.await(); return admin.submitVerify(command); });
            var second = pool.submit(() -> { ready.await(); return admin.submitVerify(command); });
            ready.countDown();
            assertThat(first.get(20, java.util.concurrent.TimeUnit.SECONDS).actionNo()).isEqualTo(command.actionNo());
            assertThat(second.get(20, java.util.concurrent.TimeUnit.SECONDS).actionNo()).isEqualTo(command.actionNo());
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE case_id=?", Long.class, fixture.caseDo.getId())).isEqualTo(1);
    }

    @Test void caseAuditWriteFailureRollsBackClosureAndRealFundRelease() {
        String action = submit(); verify.markVerifyStarted(action); verify.completeVerify(action, fact(HuashengStepFact.IsTake.N));
        jdbc.execute("ALTER TABLE sc_fulfillment_exception_case ADD CONSTRAINT ck_case_fixture_rollback CHECK (case_no <> '"
                + fixture.caseDo.getCaseNo() + "' OR resolution_action IS NULL)");
        try {
            assertThatThrownBy(() -> confirm(action)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(context.getBean(BOrderMapper.class).selectById(fixture.bOrder.getId()).getFulfillmentStatus()).isEqualTo((short) 90);
            assertThat(jdbc.queryForObject("SELECT remaining_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class, fixture.request.getRequestNo())).isEqualTo(9600L);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE case_id=? AND command_type='CONFIRM_FAILURE'", Long.class, fixture.caseDo.getId())).isZero();
        } finally { jdbc.execute("ALTER TABLE sc_fulfillment_exception_case DROP CHECK ck_case_fixture_rollback"); }
    }

    @Test void fourthNotCreatedQueryIsPersistedButNeverAutomaticallyReleases() {
        candidate(3);
        String action = submit(); verify.markVerifyStarted(action); verify.completeVerify(action, notFound());
        assertThat(actions.selectByActionNo(action).getValidNotCreatedCount()).isEqualTo(4);
        assertThat(actions.selectByActionNo(action).getVerifyConclusion()).isEqualTo(FulfillmentCaseAdminService.CONCLUSION_NOT_CREATED);
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class, fixture.request.getRequestNo())).isEqualTo(9600L);
        assertThatThrownBy(() -> confirm(action)).isInstanceOf(IllegalStateException.class);
    }

    @Test void fourPersistedQueriesAfterInitialRejectionCloseAutomaticallyAndReleaseOnce() {
        var flow = context.getBean(HuashengFulfillmentLifecycle.class);
        prepareInitialRejection(flow);
        int[] delays = {5, 15, 30, 60};
        for (int i = 0; i < delays.length; i++) {
            assertThat(flow.claimForRecovery(fixture.operation.getOperationNo())).isNull();
            context.getBean(TestClock.class).offsetSeconds += delays[i];
            var permit = flow.claimForRecovery(fixture.operation.getOperationNo());
            assertThat(permit).isNotNull();
            var outcome = OperationOutcome.builder().outcomeClass(OperationOutcomeClass.RESULT_UNKNOWN).protocolFact(notFound()).build();
            var result = flow.apply(permit, outcome, "fixture-query");
            assertThat(result.decision()).isEqualTo(i == 3 ? HuashengFlowDecision.FINAL_NOT_CREATED : HuashengFlowDecision.WAIT_QUERY);
            assertThat(flow.apply(permit, outcome, "replay").applied()).isFalse();
        }
        var b = context.getBean(BOrderMapper.class).selectById(fixture.bOrder.getId());
        assertThat(b.getFulfillmentStatus()).isEqualTo((short) 50);
        assertThat(b.getTerminalReasonCode()).isEqualTo("HUASHENG_NOT_CREATED");
        assertThat(b.getActiveFlag()).isNull();
        assertThat(operations.selectById(fixture.operation.getId()).getStatus()).isEqualTo(SupplierOrderOperationStatus.FAILED.getCode());
        assertThat(context.getBean(FulfillmentRequestMapper.class).selectById(fixture.request.getId()).getStatus()).isEqualTo(FulfillmentRequestStatus.FAILED.getCode());
        assertThat(jdbc.queryForObject("SELECT remaining_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class, fixture.request.getRequestNo())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_account_ledger WHERE reference_no=? AND entry_type='RELEASE'", Long.class, fixture.request.getRequestNo())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_call_log WHERE b_order_id=? AND evidence_ciphertext IS NOT NULL", Long.class, fixture.bOrder.getId())).isEqualTo(5);
    }

    @Test void transientQueryDoesNotCountAndFourManualQueriesOnlyReleaseAfterConfirmation() {
        var flow = context.getBean(HuashengFulfillmentLifecycle.class);
        prepareInitialRejection(flow);
        jdbc.update("UPDATE sc_fulfillment_operation SET status=90 WHERE id=?", fixture.operation.getId());
        jdbc.update("UPDATE sc_b_order SET fulfillment_status=90 WHERE id=?", fixture.bOrder.getId());
        jdbc.update("UPDATE sc_fulfillment_request SET status=90 WHERE id=?", fixture.request.getId());
        int[] delays = {5, 15, 30, 60, 60};
        String last = null;
        for (int i = 0; i < delays.length; i++) {
            context.getBean(TestClock.class).offsetSeconds += delays[i];
            last = submit();
            assertThat(verify.markVerifyStarted(last)).isNotNull();
            var fact = i == 0 ? new HuashengStepFact(HuashengStepFact.Endpoint.QUERY, HuashengStepFact.StepResult.RESULT_UNKNOWN,
                    fixture.bOrder.getBillno(), null, 0, null, null, null, null, null, null, List.of(), 50, null, null) : notFound();
            verify.completeVerify(last, fact);
            assertThat(actions.selectByActionNo(last).getValidNotCreatedCount()).isEqualTo(i);
            assertThat(jdbc.queryForObject("SELECT remaining_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class, fixture.request.getRequestNo())).isEqualTo(9600L);
        }
        confirm(last);
        assertThat(context.getBean(BOrderMapper.class).selectById(fixture.bOrder.getId()).getTerminalReasonCode()).isEqualTo("HUASHENG_NOT_CREATED");
        assertThat(jdbc.queryForObject("SELECT released_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class, fixture.request.getRequestNo())).isEqualTo(9600L);
    }

    void prepareInitialRejection(HuashengFulfillmentLifecycle flow) {
        candidate(0);
        var op = operations.selectById(fixture.operation.getId());
        var binding = new HuashengCheckpoint.Binding(fixture.bOrder.getId(), fixture.bOrder.getBOrderNo(), op.getOperationNo(), 1,
                AdapterStepCode.PLACE_ORDER, 200L, 100L, op.getConfigDigest());
        var codec = context.getBean(HuashengCheckpointCodec.class);
        var cp = codec.decrypt(new HuashengCheckpointCodec.Stored(op.getCheckpointSchemaVersion(), op.getCheckpointKeyVersion(), op.getCheckpointCiphertext()), binding);
        var stored = codec.encrypt(new HuashengCheckpoint(binding, cp.placeParameters(), null, null, cp.progress(), null));
        op.setCheckpointSchemaVersion(stored.schemaVersion()); op.setCheckpointKeyVersion(stored.keyVersion()); op.setCheckpointCiphertext(stored.ciphertext());
        op.setStatus((short) 0); operations.updateById(op);
        jdbc.update("UPDATE sc_b_order SET fulfillment_status=10 WHERE id=?", fixture.bOrder.getId());
        var permit = flow.claimForExecution(op.getOperationNo());
        var fact = new HuashengStepFact(HuashengStepFact.Endpoint.PLACE, HuashengStepFact.StepResult.RESULT_UNKNOWN,
                fixture.bOrder.getBillno(), null, 1, null, null, null, null, null, null,
                List.of(new HuashengStepFact.AttemptObservation("PLACE", 200, 7010, 1, 1, 1, 1, true)), 7010, null, null);
        assertThat(flow.apply(permit, OperationOutcome.builder().outcomeClass(OperationOutcomeClass.RESULT_UNKNOWN).protocolFact(fact).build(), "fixture-reject").decision())
                .isEqualTo(HuashengFlowDecision.WAIT_QUERY);
    }

    void candidate(int count) {
        var op = operations.selectById(fixture.operation.getId());
        var binding = new HuashengCheckpoint.Binding(fixture.bOrder.getId(), fixture.bOrder.getBOrderNo(), op.getOperationNo(), 1,
                AdapterStepCode.PLACE_ORDER, 200L, 100L, new byte[32]);
        var now = context.getBean(SupplyChainDatabaseClock.class).now().withNano(0);
        var cp = new HuashengCheckpoint(binding, new HuashengCheckpoint.PlaceParameters(fixture.bOrder.getBillno(), 1L, 1, 600,
                null, "https://fixture.invalid/callback"), null, null,
                new HuashengCheckpoint.Progress(0, 0, 0, null, null, "fixture"), null,
                new HuashengCheckpoint.NotCreatedCandidate(7010, now.minusMinutes(2), count,
                        count == 0 ? null : now.minusMinutes(1), now.minusSeconds(1), false));
        var stored = context.getBean(HuashengCheckpointCodec.class).encrypt(cp);
        op.setCheckpointSchemaVersion(stored.schemaVersion()); op.setCheckpointKeyVersion(stored.keyVersion());
        op.setCheckpointCiphertext(stored.ciphertext()); operations.updateById(op);
    }

    HuashengStepFact notFound() {
        return new HuashengStepFact(HuashengStepFact.Endpoint.QUERY, HuashengStepFact.StepResult.RESULT_UNKNOWN,
                fixture.bOrder.getBillno(), null, 0, null, null, null, null, null, null, List.of(), 7014, null, null);
    }

    /** 新采购先提交后，旧外呼无论代次是否仍相同，都只能留下原尝试证据。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void supersededTakeCannotDeliverOrCommitButRetainsEncryptedAsset(boolean invalidateGeneration) {
        long nextId = supersedeAttempt(invalidateGeneration);
        var outcome = takeOutcome(new HuashengType201AssetCodec().toFact(HuashengType201AssetCodecTest.card(
                "{\"type\":201,\"code\":\"" + id() + "\",\"pass\":\"fixture-secret\"}")));
        byte[] expectedPayload = ((HuashengStepFact) outcome.protocolFact()).protectedAssetPayload().clone();
        var permit = new HuashengExecutionPermit(fixture.operation.getOperationNo(), fixture.bOrder.getId(), 1L,
                AdapterStepCode.PLACE_ORDER, HuashengFlowTrigger.EXECUTE,
                context.getBean(SupplyChainDatabaseClock.class).now().plusMinutes(1));
        assertThat(context.getBean(HuashengFulfillmentLifecycle.class).apply(permit, outcome, "late-take").applied()).isFalse();
        assertCurrentAttemptUntouched(nextId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_call_log WHERE operation_id=? AND evidence_ciphertext IS NOT NULL",
                Long.class, fixture.operation.getId())).isEqualTo(1L);
        var op = operations.selectById(fixture.operation.getId());
        var cp = context.getBean(HuashengCheckpointCodec.class).decrypt(new HuashengCheckpointCodec.Stored(
                op.getCheckpointSchemaVersion(), op.getCheckpointKeyVersion(), op.getCheckpointCiphertext()),
                new HuashengCheckpoint.Binding(fixture.bOrder.getId(), fixture.bOrder.getBOrderNo(), op.getOperationNo(), 1,
                        AdapterStepCode.PLACE_ORDER, 200L, 100L, new byte[32]));
        assertThat(cp.pendingAssetPayload()).isEqualTo(expectedPayload);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_exception_case WHERE b_order_id=? AND active_case_flag=1",
                Long.class, fixture.bOrder.getId())).isEqualTo(1L);
    }

    @Test void supersededFailureCallbackCannotChangeCurrentRequestAndLeavesObservation() {
        long nextId = supersedeAttempt(false);
        var callback = new HuashengStepFact(HuashengStepFact.Endpoint.CALLBACK, HuashengStepFact.StepResult.ACCEPTED,
                fixture.bOrder.getBillno(), fixture.bOrder.getBillno(), 1, "200.00", 20000L, HuashengStepFact.Status.CANCEL,
                HuashengStepFact.RefundStatus.SUCCESS, HuashengStepFact.IsTake.N, null, List.of());
        context.getBean(HuashengFulfillmentLifecycle.class).applyCallback(fixture.bOrder.getId(), callback, "late-callback");
        assertCurrentAttemptUntouched(nextId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_call_log WHERE operation_id=? AND endpoint_code='CALLBACK'",
                Long.class, fixture.operation.getId())).isEqualTo(1L);
    }

    /** 活动标记不是当前引用的替代品，旧Timer不得消耗预算、发请求或把共享订单转人工。 */
    @Test void timerCannotClaimAttemptNotReferencedByRequestEvenIfItsActiveFlagRemains() {
        jdbc.update("UPDATE sc_fulfillment_request SET active_b_order_id=NULL WHERE id=?", fixture.request.getId());
        jdbc.update("UPDATE sc_fulfillment_operation SET status=?, business_send_possible_at=NULL WHERE id=?",
                SupplierOrderOperationStatus.PENDING.getCode(), fixture.operation.getId());
        var flow = context.getBean(HuashengFulfillmentLifecycle.class);
        assertThat(flow.claimForExecution(fixture.operation.getOperationNo())).isNull();
        assertThat(flow.handlePreparationWatchdog(fixture.operation.getOperationNo())).isFalse();
        jdbc.update("UPDATE sc_fulfillment_operation SET status=? WHERE id=?",
                SupplierOrderOperationStatus.RESULT_UNKNOWN.getCode(), fixture.operation.getId());
        assertThat(flow.claimForRecovery(fixture.operation.getOperationNo())).isNull();
        assertThat(operations.selectById(fixture.operation.getId()).getExecutionGeneration()).isEqualTo(1L);
        assertFundsUntouched();
    }

    @Test void sharedSuccessEntryRejectsOldAttemptDespiteMatchingGeneration() {
        long nextId = supersedeAttempt(false);
        var permit = new HuashengExecutionPermit(fixture.operation.getOperationNo(), fixture.bOrder.getId(), 1L,
                AdapterStepCode.PLACE_ORDER, HuashengFlowTrigger.EXECUTE,
                context.getBean(SupplyChainDatabaseClock.class).now().plusMinutes(1));
        var outcome = takeOutcome(new HuashengType201AssetCodec().toFact(HuashengType201AssetCodecTest.card(
                "{\"type\":201,\"code\":\"" + id() + "\",\"pass\":\"fixture-secret\"}")));
        assertThatThrownBy(() -> context.getBean(SupplierOrderLifecycle.class).commitHuashengSuccess(permit, outcome, "late"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("当前活动尝试");
        assertCurrentAttemptUntouched(nextId);
    }

    @Test void sharedFailureEntryRejectsOldAttemptBeforeCheckingFailureEvidence() {
        long nextId = supersedeAttempt(false);
        var permit = new HuashengExecutionPermit(fixture.operation.getOperationNo(), fixture.bOrder.getId(), 1L,
                AdapterStepCode.PLACE_ORDER, HuashengFlowTrigger.EXECUTE,
                context.getBean(SupplyChainDatabaseClock.class).now().plusMinutes(1));
        assertThatThrownBy(() -> context.getBean(SupplierOrderLifecycle.class).closeHuashengTrustedFailure(permit,
                OperationOutcome.builder().outcomeClass(OperationOutcomeClass.REJECTED).build(), "late",
                new SupplierOrderLifecycle.HuashengTrustedFailureClosure(false,
                        HuashengStableFailureReason.HUASHENG_SUPPLIER_FAILED, "fixture", null)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("当前活动尝试");
        assertCurrentAttemptUntouched(nextId);
    }

    @Test void historicalManualCaseCannotSubmitVerificationForCurrentNewAttempt() {
        long nextId = supersedeAttempt(false);
        jdbc.update("UPDATE sc_b_order SET fulfillment_status=? WHERE id=?",
                com.aifuli.module.supplychain.border.order.domain.BOrderFulfillmentStatus.MANUAL.getCode(), fixture.bOrder.getId());
        jdbc.update("UPDATE sc_fulfillment_exception_case SET active_case_flag=1, status=0, resolved_at=NULL, operator_id=NULL, resolution_action=NULL WHERE id=?",
                fixture.caseDo.getId());
        assertThat(admin.getCaseDetail(fixture.caseDo.getCaseNo()).canVerify()).isFalse();
        assertThatThrownBy(this::submit).isInstanceOf(IllegalStateException.class);
        assertCurrentAttemptUntouched(nextId);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void offlineFailureNeedsNoVerificationReleases2002OnceAndPreservesSupplierEvidence(boolean supplierSucceeded) {
        fixture = seed(2002L);
        jdbc.update("UPDATE sc_supply_chain_order SET order_status=90, business_stage='CARD_MANUAL' WHERE id=?", fixture.bOrder.getOrderId());
        if (supplierSucceeded) successfulMissingAsset();
        var before = operations.selectById(fixture.operation.getId());
        var command = new FulfillmentCaseAdminService.ManualFailureCommand(fixture.caseDo.getCaseNo(), id(),
                0L, 1L, "已线下联系供应商确认失败", 7L);
        assertThat(admin.manualFailure(command).executionStatus()).isEqualTo("SUCCEEDED");
        assertThat(admin.manualFailure(command).executionStatus()).isEqualTo("SUCCEEDED");
        var action = actions.selectByActionNo(command.actionNo());
        assertThat(action.getVerifyActionNo()).isNull();
        assertThat(action.getResolutionSource()).isEqualTo("OFFLINE");
        assertThat(action.getActorId()).isEqualTo(7L);
        assertThat(action.getRequestReason()).isEqualTo(command.reason());
        assertThat(action.getResolutionSnapshotJson()).contains("2002", "reservedCents", "releasedCents");
        assertThat(action.getCompletedAt()).isNotNull();
        var after = operations.selectById(fixture.operation.getId());
        assertThat(after.getCheckpointCiphertext()).isEqualTo(before.getCheckpointCiphertext());
        assertThat(after.getExecutionGeneration()).isEqualTo(2L);
        assertThat(context.getBean(BOrderMapper.class).selectById(fixture.bOrder.getId()).getTerminalReasonCode()).isEqualTo("MANUAL_CONFIRMED_FAILURE");
        assertThat(context.getBean(FulfillmentRequestMapper.class).selectById(fixture.request.getId()).getActiveBOrderId()).isNull();
        assertThat(context.getBean(SupplyChainOrderMapper.class).selectById(fixture.bOrder.getOrderId()).getOrderStatus())
                .isEqualTo(com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus.FAILED.getCode());
        assertThat(jdbc.queryForObject("SELECT released_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class, fixture.request.getRequestNo())).isEqualTo(2002L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_account_ledger WHERE reference_no=? AND entry_type='RELEASE'", Long.class, fixture.request.getRequestNo())).isEqualTo(1L);
        assertThatThrownBy(() -> admin.manualFailure(new FulfillmentCaseAdminService.ManualFailureCommand(
                command.caseNo(), command.actionNo(), 0L, 1L, command.reason(), 8L))).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(context.getBean(HuashengOperationExecutor.class));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ACTION", "CASE", "LEDGER"})
    void offlineFailurePersistenceErrorRollsBackRealReleaseAndAllStates(String boundary) {
        jdbc.update("UPDATE sc_supply_chain_order SET order_status=90, business_stage='CARD_MANUAL' WHERE id=?", fixture.bOrder.getOrderId());
        String table = switch (boundary) {
            case "ACTION" -> "sc_fulfillment_case_action";
            case "CASE" -> "sc_fulfillment_exception_case";
            case "LEDGER" -> "sc_account_ledger";
            default -> throw new IllegalArgumentException(boundary);
        };
        String condition = switch (boundary) {
            case "ACTION" -> "case_id <> " + fixture.caseDo.getId() + " OR command_type <> 'OFFLINE_CONFIRM_FAILURE' OR execution_status <> 'SUCCEEDED'";
            case "CASE" -> "case_no <> '" + fixture.caseDo.getCaseNo() + "' OR resolution_action <> 'OFFLINE_CONFIRM_FAILURE'";
            case "LEDGER" -> "reference_no <> '" + fixture.request.getRequestNo() + "' OR entry_type <> 'RELEASE'";
            default -> throw new IllegalArgumentException(boundary);
        };
        jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT ck_offline_fixture CHECK (" + condition + ")");
        try {
            assertThatThrownBy(() -> admin.manualFailure(new FulfillmentCaseAdminService.ManualFailureCommand(
                    fixture.caseDo.getCaseNo(), id(), 0L, 1L, "线下确认", 7L))).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertFundsUntouched();
            assertThat(context.getBean(BOrderMapper.class).selectById(fixture.bOrder.getId()).getActiveFlag()).isTrue();
            assertThat(context.getBean(SupplyChainOrderMapper.class).selectById(fixture.bOrder.getOrderId()).getOrderStatus()).isEqualTo((short) 90);
            assertThat(operations.selectById(fixture.operation.getId()).getExecutionGeneration()).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE case_id=?", Long.class, fixture.caseDo.getId())).isZero();
        } finally { jdbc.execute("ALTER TABLE " + table + " DROP CHECK ck_offline_fixture"); }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = FulfillmentAssetStatus.class, names = {"AVAILABLE", "DELIVERED", "QUARANTINED"})
    void offlineFailureRejectsDeliverableAssetsButRetainsQuarantinedEvidence(FulfillmentAssetStatus status) {
        successfulMissingAsset();
        LocalDateTime now = context.getBean(SupplyChainDatabaseClock.class).now();
        var asset = FulfillmentAssetDO.builder().assetNo(id()).fulfillmentRequestId(fixture.request.getId())
                .bOrderId(fixture.bOrder.getId()).operationId(fixture.operation.getId()).supplierId(1L)
                .buyerId(fixture.request.getBuyerId()).sequenceNo(1).unitQuantity(1L).assetType("CARD_CODE_SECRET")
                .encryptedPayload(new byte[]{1}).maskedValue("***").fingerprint(id().getBytes(java.nio.charset.StandardCharsets.UTF_8)).keyVersion("local-v1")
                .lifecycleStatus(status.getCode()).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(FulfillmentAssetMapper.class).insert(asset);
        var command = new FulfillmentCaseAdminService.ManualFailureCommand(fixture.caseDo.getCaseNo(), id(), 0L, 1L, "线下核实", 7L);
        var result = admin.manualFailure(command);
        if (status == FulfillmentAssetStatus.QUARANTINED) {
            assertThat(result.executionStatus()).isEqualTo("SUCCEEDED");
            assertThat(jdbc.queryForObject("SELECT released_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class,
                    fixture.request.getRequestNo())).isEqualTo(9600L);
        } else {
            assertThat(result.executionStatus()).isEqualTo("FAILED");
            assertThat(actions.selectByActionNo(command.actionNo()).getResolutionSnapshotJson()).contains("LOCAL_DELIVERY_CONFLICT");
            assertFundsUntouched();
            assertThat(context.getBean(BOrderMapper.class).selectById(fixture.bOrder.getId()).getActiveFlag()).isTrue();
        }
        assertThat(context.getBean(FulfillmentAssetMapper.class).selectById(asset.getId()).getLifecycleStatus()).isEqualTo(status.getCode());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void offlineFailureRejectsConsumedReservationWithoutChangingManualOrder(boolean committed) {
        successfulMissingAsset();
        var funds = context.getBean(com.aifuli.module.supplychain.tradecore.account.application.FundReservationService.class);
        String orderNo = context.getBean(SupplyChainOrderMapper.class).selectById(fixture.bOrder.getOrderId()).getOrderNo();
        if (committed) funds.commitByReference(fixture.request.getBuyerId(), "CARD_ORDER", fixture.request.getRequestNo(), orderNo, "fixture", "fixture");
        else funds.releaseByReference(fixture.request.getBuyerId(), "CARD_ORDER", fixture.request.getRequestNo(), orderNo, "fixture", "fixture");
        var command = new FulfillmentCaseAdminService.ManualFailureCommand(fixture.caseDo.getCaseNo(), id(), 0L, 1L, "线下核实", 7L);
        assertThat(admin.manualFailure(command).executionStatus()).isEqualTo("FAILED");
        assertThat(admin.manualFailure(command).executionStatus()).isEqualTo("FAILED");
        assertThat(actions.selectByActionNo(command.actionNo()).getResolutionSnapshotJson()).contains("RESERVATION_CONFLICT");
        assertThat(context.getBean(SupplyChainOrderMapper.class).selectById(fixture.bOrder.getOrderId()).getOrderStatus()).isEqualTo((short) 90);
        assertThat(context.getBean(BOrderMapper.class).selectById(fixture.bOrder.getId()).getActiveFlag()).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_account_ledger WHERE reference_no=? AND entry_type IN ('COMMIT','RELEASE')",
                Long.class, fixture.request.getRequestNo())).isEqualTo(1L);
    }

    @Test void offlineFailureDoesNotRewriteAlreadyCompletedOperation() {
        successfulMissingAsset();
        jdbc.update("UPDATE sc_fulfillment_operation SET status=?, result_class='ACCEPTED', completed_at=CURRENT_TIMESTAMP(3) WHERE id=?",
                SupplierOrderOperationStatus.SUCCEEDED.getCode(), fixture.operation.getId());
        var before = operations.selectById(fixture.operation.getId());
        assertThat(admin.manualFailure(new FulfillmentCaseAdminService.ManualFailureCommand(
                fixture.caseDo.getCaseNo(), id(), 0L, 1L, "线下核实", 7L)).executionStatus()).isEqualTo("SUCCEEDED");
        var after = operations.selectById(fixture.operation.getId());
        assertThat(after).usingRecursiveComparison().isEqualTo(before);
    }

    @Test void supersededPlaceSuccessCannotAdvanceOrCreateNextOperation() {
        long nextId = supersedeAttempt(true);
        var fact = new HuashengStepFact(HuashengStepFact.Endpoint.PLACE, HuashengStepFact.StepResult.ACCEPTED,
                fixture.bOrder.getBillno(), fixture.bOrder.getBillno(), 1, "200.00", 20000L, HuashengStepFact.Status.SUCCESS,
                HuashengStepFact.RefundStatus.ABSENT, HuashengStepFact.IsTake.N, null, List.of());
        var permit = new HuashengExecutionPermit(fixture.operation.getOperationNo(), fixture.bOrder.getId(), 1L,
                AdapterStepCode.PLACE_ORDER, HuashengFlowTrigger.EXECUTE,
                context.getBean(SupplyChainDatabaseClock.class).now().plusMinutes(1));
        var outcome = OperationOutcome.builder().outcomeClass(OperationOutcomeClass.ACCEPTED).protocolFact(fact).build();
        var flow = context.getBean(HuashengFulfillmentLifecycle.class);
        assertThat(flow.apply(permit, outcome, "late-place").applied()).isFalse();
        assertThat(flow.apply(permit, outcome, "late-place-replay").applied()).isFalse();
        assertCurrentAttemptUntouched(nextId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_operation WHERE b_order_id=?", Long.class,
                fixture.bOrder.getId())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_call_log WHERE operation_id=? AND endpoint_code='PLACE' AND execution_generation=1",
                Long.class, fixture.operation.getId())).isEqualTo(1L);
    }

    @Test void sameSupplierRefulfillmentCreatesNewIdentityAndKeepsOriginalReservation() {
        successfulMissingAsset();
        var catalog = prepareRefulfillmentCatalog();
        var supplier = catalog.supplier();
        var command = new FulfillmentCaseAdminService.RefulfillCommand(fixture.caseDo.getCaseNo(), id(),
                0L, 1L, "原单已线下核实，重新采购", 7L, FulfillmentCaseAdminService.RefulfillMode.SAME_SUPPLIER);
        byte[] sourceCheckpoint = operations.selectById(fixture.operation.getId()).getCheckpointCiphertext();
        assertThat(admin.refulfill(command).executionStatus()).isEqualTo("SUCCEEDED");
        assertThat(admin.refulfill(command).executionStatus()).isEqualTo("SUCCEEDED");
        var action = actions.selectByActionNo(command.actionNo());
        var next = context.getBean(BOrderMapper.class).selectById(action.getTargetBOrderId());
        assertThat(next.getAttemptNo()).isEqualTo(2);
        assertThat(next.getBillno()).isNotEqualTo(fixture.bOrder.getBillno());
        assertThat(next.getSupplierId()).isEqualTo(supplier.getId());
        assertThat(next.getOfferVersionId()).isEqualTo(fixture.bOrder.getOfferVersionId());
        assertThat(next.getConnectorVersionId()).isEqualTo(fixture.bOrder.getConnectorVersionId());
        assertThat(context.getBean(com.fasterxml.jackson.databind.ObjectMapper.class)
                .valueToTree(admin.getAction(command.caseNo(), command.actionNo())).path("targetSupplierId").asLong())
                .isEqualTo(supplier.getId());
        assertThat(context.getBean(FulfillmentRequestMapper.class).selectById(fixture.request.getId()).getActiveBOrderId()).isEqualTo(next.getId());
        var newOperation = operations.selectOne(FulfillmentOperationDO::getOperationNo, action.getTargetOperationNo());
        var cp = context.getBean(HuashengCheckpointCodec.class).decrypt(new HuashengCheckpointCodec.Stored(
                newOperation.getCheckpointSchemaVersion(), newOperation.getCheckpointKeyVersion(), newOperation.getCheckpointCiphertext()),
                new HuashengCheckpoint.Binding(next.getId(), next.getBOrderNo(), newOperation.getOperationNo(), 1,
                        AdapterStepCode.PLACE_ORDER, next.getConnectorVersionId(), next.getOfferVersionId(), newOperation.getConfigDigest()));
        assertThat(cp.placeParameters().couponId()).isEqualTo(1L);
        assertThat(cp.placeParameters().expireTime()).isEqualTo(600);
        assertThat(cp.placeParameters().outOrderSn()).isEqualTo(next.getBillno());
        assertThat(cp.orderSn()).isNull(); assertThat(cp.observation()).isNull(); assertThat(cp.pendingAssetPayload()).isNull();
        assertThat(cp.progress().queryCount()).isZero(); assertThat(cp.progress().recoveryDeadlineAt()).isNull();
        assertThat(operations.selectById(fixture.operation.getId()).getCheckpointCiphertext()).isEqualTo(sourceCheckpoint);
        assertThat(action.getTargetRoutingRoundId()).isNull();
        assertThat(context.getBean(SupplyChainOrderMapper.class).selectById(fixture.bOrder.getOrderId()).getOrderStatus())
                .isEqualTo(com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus.PROCESSING.getCode());
        assertFundsUntouched();
        verifyNoInteractions(context.getBean(HuashengOperationExecutor.class));
        verifyNoInteractions(context.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.CurrentSupplyEligibilityReader.class));
        assertThat(context.getBean(com.fasterxml.jackson.databind.ObjectMapper.class).valueToTree(action).get("resolutionSnapshotJson").asText())
                .contains(HuashengCheckpointCodec.placeDigest(cp.placeParameters()));

        // 走真实Ticket及执行器到通信边界，当前供给商品9999不能覆盖原PLACE商品1；不发任何真实网络请求。
        var permit = context.getBean(HuashengFulfillmentLifecycle.class).claimForExecution(newOperation.getOperationNo());
        var claimed = operations.selectById(newOperation.getId());
        var tickets = new FulfillmentOperationTicketFactory(mock(com.aifuli.module.supplychain.tradecore.supply.dal.mysql.CredentialSlotMapper.class),
                List.of(), context.getBean(FulfillmentCallbackProperties.class), List.of(), context.getBean(HuashengCheckpointCodec.class));
        var ticket = tickets.createForHuasheng(claimed, next, fixture.request, supplier,
                com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferVersionDO.builder().externalSkuCode("9999").build(),
                context.getBean(PublishedConnectorConfigurationResolver.class).resolve(next.getConnectorVersionId()), permit,
                new OperationTicket.CredentialMaterial("fixture-app-secret", "fixture-private-key"), "refulfillment-place");
        var facade = mock(com.aifuli.module.supplychain.border.fulfillment.application.huasheng.HuashengCommunicationFacade.class);
        var callContexts = mock(HuashengCallContextFactory.class);
        when(callContexts.createContext(ticket)).thenReturn(mock(com.aifuli.module.supplychain.border.fulfillment.application.huasheng.HuashengAuthorizedCallContext.class));
        when(facade.place(any(), any(), any(), any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            var request = call.getArgument(1, com.aifuli.module.supplychain.supplieradapter.huasheng.protocol.HuashengPlaceRequest.class);
            assertThat(request.outOrderSn()).isEqualTo(next.getBillno()).isNotEqualTo(fixture.bOrder.getBillno());
            assertThat(request.couponId()).isEqualTo(1L);
            assertThat(request.num()).isEqualTo(cp.placeParameters().num());
            assertThat(request.expireTime()).isEqualTo(600);
            assertThat(request.notifyUrl()).isEqualTo("https://fixture.invalid/callback");
            assertThat(request.outMobile()).isEmpty();
            throw new IllegalStateException("fixture transport unavailable after request capture");
        });
        assertThat(new HuashengOperationExecutor(facade, callContexts).execute(ticket).outcomeClass()).isEqualTo(OperationOutcomeClass.RESULT_UNKNOWN);
        verify(facade).place(any(), any(), any(), any());
    }

    RefulfillmentCatalog prepareRefulfillmentCatalog() {
        LocalDateTime now = context.getBean(SupplyChainDatabaseClock.class).now();
        var sku = com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO.builder()
                .skuCode(id()).spuId(1L).skuName("重采夹具").fulfillmentType("CARD_CODE_SECRET").faceValue(10000L)
                .marketPrice(10000L).suggestedSalePrice(10000L)
                .suggestedSalePriceRuleJson(com.aifuli.module.supplychain.tradecore.catalog.domain.SuggestedSalePriceRule.fixed(10000L))
                .currency("CNY").targetSchemaCode("MOBILE_RECHARGE").targetSchemaVersion(1)
                .resultSchemaCode("CARD_CODE_SECRET").resultSchemaVersion(1).status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper.class).insert(sku);
        var supplier = com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO.builder()
                .supplierCode(id()).supplierName("原供应商").shortName("原供").supplierType("STANDARD_SUPPLIER").status((short) 10)
                .version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper.class).insert(supplier);
        jdbc.update("UPDATE sc_supply_chain_order SET platform_sku_id=? WHERE id=?", sku.getId(), fixture.bOrder.getOrderId());
        jdbc.update("UPDATE sc_fulfillment_request SET platform_sku_id=? WHERE id=?", sku.getId(), fixture.request.getId());
        jdbc.update("UPDATE sc_b_order SET supplier_id=? WHERE id=?", supplier.getId(), fixture.bOrder.getId());
        return new RefulfillmentCatalog(sku, supplier);
    }

    record RefulfillmentCatalog(com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO sku,
                               com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO supplier) { }

    @Test void refulfillmentNoCandidatePreservesManualStateAndHistoryPagesEveryAttemptedAction() {
        successfulMissingAsset(); prepareRefulfillmentCatalog();
        var reader = context.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.CurrentSupplyEligibilityReader.class);
        when(reader.readProject(any())).thenAnswer(call -> {
            var input = call.getArgument(0, com.aifuli.module.supplychain.routing.domain.RoutingInput.class);
            assertThat(input.excludedBOrderId()).isEqualTo(fixture.bOrder.getId());
            assertThat(input.distributionUnitPriceCents()).isEqualTo(9600L);
            return new com.aifuli.module.supplychain.tradecore.catalog.application.CurrentSupplyEligibilityReader.ProjectEligibility(
                    input.projectId(), com.aifuli.module.supplychain.tradecore.catalog.application.SupplyQualification.UNAVAILABLE,
                    null, List.of("NO_ELIGIBLE_CANDIDATE"), input.businessTime(), "fixture", null);
        });
        String first = id(), second = id();
        for (String actionNo : List.of(first, second)) {
            var command = new FulfillmentCaseAdminService.RefulfillCommand(fixture.caseDo.getCaseNo(), actionNo,
                    0L, 1L, "按当前规则采购", 7L, FulfillmentCaseAdminService.RefulfillMode.REROUTE);
            assertThat(admin.refulfill(command).executionStatus()).isEqualTo("FAILED");
            assertThat(admin.refulfill(command).executionStatus()).isEqualTo("FAILED");
        }
        assertManualSourceUnchanged();
        var page = new com.aifuli.framework.common.pojo.PageParam(); page.setPageSize(1);
        var newest = admin.getActions(fixture.caseDo.getCaseNo(), page);
        assertThat(newest.getTotal()).isEqualTo(2L);
        assertThat(newest.getList().getFirst().actionNo()).isEqualTo(second);
        page.setPageNo(2);
        assertThat(admin.getActions(fixture.caseDo.getCaseNo(), page).getList().getFirst().actionNo()).isEqualTo(first);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"checkpoint", "outbox", "action"})
    void refulfillmentPersistenceFailureRollsBackEntireSwitch(String boundary) {
        successfulMissingAsset(); prepareRefulfillmentCatalog();
        String actionNo = id();
        String table = switch (boundary) {
            case "checkpoint" -> "sc_fulfillment_operation";
            case "outbox" -> "sc_outbox_event";
            default -> "sc_fulfillment_case_action";
        };
        String condition = switch (boundary) {
            case "checkpoint" -> "b_order_id <= " + jdbc.queryForObject("SELECT MAX(id) FROM sc_b_order", Long.class);
            case "outbox" -> "causation_id IS NULL OR causation_id <> '" + actionNo + "'";
            default -> "action_no <> '" + actionNo + "'";
        };
        // 每个用例只注入当前写边界故障，既有成功夹具不受影响。
        jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT ck_refulfill_fixture CHECK (" + condition + ")");
        try {
            assertThatThrownBy(() -> admin.refulfill(new FulfillmentCaseAdminService.RefulfillCommand(fixture.caseDo.getCaseNo(),
                    actionNo, 0L, 1L, "重新采购", 7L, FulfillmentCaseAdminService.RefulfillMode.SAME_SUPPLIER)))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class).hasMessageContaining("ck_refulfill_fixture");
            assertManualSourceUnchanged();
            assertThat(actions.selectByActionNo(actionNo)).isNull();
        } finally { jdbc.execute("ALTER TABLE " + table + " DROP CHECK ck_refulfill_fixture"); }
    }

    void assertManualSourceUnchanged() {
        assertFundsUntouched();
        assertThat(context.getBean(FulfillmentRequestMapper.class).selectById(fixture.request.getId()).getActiveBOrderId()).isEqualTo(fixture.bOrder.getId());
        assertThat(context.getBean(SupplyChainOrderMapper.class).selectById(fixture.bOrder.getOrderId()).getOrderStatus())
                .isEqualTo(com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus.MANUAL.getCode());
        assertThat(context.getBean(FulfillmentExceptionCaseMapper.class).selectById(fixture.caseDo.getId()).getActiveCaseFlag()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_b_order WHERE fulfillment_request_id=?", Long.class, fixture.request.getId())).isEqualTo(1L);
        assertThat(context.getBean(BOrderMapper.class).selectById(fixture.bOrder.getId()).getActiveFlag()).isTrue();
        verifyNoInteractions(context.getBean(HuashengOperationExecutor.class));
    }

    @Test void newAttemptTraversesPlaceConfirmTakeAndCommitsOriginalReservationOnce() {
        successfulMissingAsset(); prepareRefulfillmentCatalog();
        var submitted = admin.refulfill(new FulfillmentCaseAdminService.RefulfillCommand(fixture.caseDo.getCaseNo(), id(),
                0L, 1L, "重新采购", 7L, FulfillmentCaseAdminService.RefulfillMode.SAME_SUPPLIER));
        assertThat(submitted.targetBOrderNo()).matches("BO_[0-9]{24}");
        var next = context.getBean(BOrderMapper.class).selectById(submitted.targetBOrderId());
        assertThat(next.getBillno()).matches("[0-9]{24}").isNotEqualTo(next.getBOrderNo().substring(3));
        assertThat(next.getAttemptNo()).isEqualTo(2);
        var flow = context.getBean(HuashengFulfillmentLifecycle.class);
        String operationNo = submitted.targetOperationNo();
        for (var endpoint : List.of(HuashengStepFact.Endpoint.PLACE, HuashengStepFact.Endpoint.CONFIRM, HuashengStepFact.Endpoint.TAKE)) {
            var permit = flow.claimForExecution(operationNo);
            assertThat(permit).isNotNull();
            var asset = endpoint == HuashengStepFact.Endpoint.TAKE
                    ? new HuashengType201AssetCodec().toFact(HuashengType201AssetCodecTest.card(
                    "{\"type\":201,\"code\":\"" + id() + "\",\"pass\":\"fixture-secret\"}")) : null;
            var fact = new HuashengStepFact(endpoint, HuashengStepFact.StepResult.ACCEPTED, next.getBillno(), "NEW_SUPPLIER_ORDER",
                    1, "95.00", 9500L, endpoint == HuashengStepFact.Endpoint.PLACE ? HuashengStepFact.Status.WAIT : HuashengStepFact.Status.SUCCESS,
                    HuashengStepFact.RefundStatus.ABSENT, endpoint == HuashengStepFact.Endpoint.TAKE ? HuashengStepFact.IsTake.Y : HuashengStepFact.IsTake.N,
                    asset == null ? null : asset.protectedPayload(), List.of());
            var outcome = OperationOutcome.builder().outcomeClass(OperationOutcomeClass.ACCEPTED).externalOrderNo("NEW_SUPPLIER_ORDER")
                    .protocolFact(fact).assets(asset == null ? List.of() : List.of(asset)).build();
            assertThat(flow.apply(permit, outcome, "new-attempt-flow").applied()).isTrue();
            if (endpoint != HuashengStepFact.Endpoint.TAKE) operationNo = operations.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<FulfillmentOperationDO>()
                    .eq(FulfillmentOperationDO::getBOrderId, next.getId()).orderByDesc(FulfillmentOperationDO::getSequenceNo)).getFirst().getOperationNo();
        }
        assertThat(context.getBean(FulfillmentRequestMapper.class).selectById(fixture.request.getId()).getStatus()).isEqualTo(FulfillmentRequestStatus.SUCCEEDED.getCode());
        assertThat(jdbc.queryForObject("SELECT committed_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class, fixture.request.getRequestNo())).isEqualTo(9600L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_account_ledger WHERE reference_no=? AND entry_type='COMMIT'", Long.class, fixture.request.getRequestNo())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_asset WHERE b_order_id=?", Long.class, next.getId())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_asset WHERE b_order_id=?", Long.class, fixture.bOrder.getId())).isZero();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void newAttemptFailureReleasesOnlyWithProofOtherwiseOwnsNewManualCase(boolean refundProven) {
        successfulMissingAsset(); prepareRefulfillmentCatalog();
        var submitted = admin.refulfill(new FulfillmentCaseAdminService.RefulfillCommand(fixture.caseDo.getCaseNo(), id(),
                0L, 1L, "重新采购", 7L, FulfillmentCaseAdminService.RefulfillMode.SAME_SUPPLIER));
        var next = context.getBean(BOrderMapper.class).selectById(submitted.targetBOrderId());
        var flow = context.getBean(HuashengFulfillmentLifecycle.class);
        var permit = flow.claimForExecution(submitted.targetOperationNo());
        var fact = new HuashengStepFact(HuashengStepFact.Endpoint.PLACE, HuashengStepFact.StepResult.ACCEPTED,
                next.getBillno(), "NEW_FAILED_ORDER", 1, "95.00", 9500L, HuashengStepFact.Status.FAILED,
                refundProven ? HuashengStepFact.RefundStatus.SUCCESS : HuashengStepFact.RefundStatus.ABSENT,
                HuashengStepFact.IsTake.N, null, List.of());
        assertThat(flow.apply(permit, OperationOutcome.builder().outcomeClass(OperationOutcomeClass.ACCEPTED)
                .externalOrderNo("NEW_FAILED_ORDER").protocolFact(fact).build(), "new-attempt-failure").applied()).isTrue();
        var current = context.getBean(FulfillmentRequestMapper.class).selectById(fixture.request.getId());
        assertThat(current.getStatus()).isEqualTo(refundProven ? FulfillmentRequestStatus.FAILED.getCode() : FulfillmentRequestStatus.MANUAL.getCode());
        assertThat(jdbc.queryForObject("SELECT released_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class,
                fixture.request.getRequestNo())).isEqualTo(refundProven ? 9600L : 0L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_account_ledger WHERE reference_no=? AND entry_type='COMMIT'", Long.class,
                fixture.request.getRequestNo())).isZero();
        if (!refundProven) {
            var newCase = context.getBean(FulfillmentExceptionCaseMapper.class).selectOne(
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<FulfillmentExceptionCaseDO>()
                            .eq(FulfillmentExceptionCaseDO::getBOrderId, next.getId()).eq(FulfillmentExceptionCaseDO::getActiveCaseFlag, 1));
            assertThat(newCase).isNotNull();
            assertThat(newCase.getCaseNo()).isNotEqualTo(fixture.caseDo.getCaseNo());
            assertThat(admin.getCaseDetail(newCase.getCaseNo()).canManualFail()).isTrue();
            assertThat(admin.getCaseDetail(fixture.caseDo.getCaseNo()).canManualFail()).isFalse();
            assertThatThrownBy(() -> admin.manualFailure(new FulfillmentCaseAdminService.ManualFailureCommand(
                    fixture.caseDo.getCaseNo(), id(), 0L, 1L, "历史尝试不得处理当前单", 7L))).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test void reroutePersistsNewRoundAndSelectedOfferWithoutChangingBuyerPrice() {
        successfulMissingAsset();
        var catalog = prepareRefulfillmentCatalog();
        var now = context.getBean(SupplyChainDatabaseClock.class).now();
        var offer = com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferVersionDO.builder()
                .offerId(System.nanoTime()).versionNo(1).externalSkuCode("8765").supplierSettlementUnitPrice(9100L).currency("CNY")
                .connectorVersionId(200L).inventorySourceId(1L).minQuantity(1L).maxQuantity(1L).quantityStep(1L)
                .primaryCapabilityCode("CARD_CODE_SECRET").completionMode("QUERY_OR_CALLBACK").createIdempotencyMode("DEDUP_ONLY")
                .unknownResultPolicy("QUERY_ORDER").partialDeliveryMode("FORBIDDEN").resultMultiplicity("SINGLE")
                .fulfillmentConfigSchemaVersion(1).fulfillmentConfigJson("{}").validFrom(now.minusDays(1)).publishReason("fixture")
                .publishedBy(7L).publishedAt(now).createdAt(now).build();
        context.getBean(com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferVersionMapper.class).insert(offer);
        var candidate = new com.aifuli.module.supplychain.routing.domain.RoutingCandidate(0, catalog.supplier().getId(), catalog.supplier().getSupplierCode(),
                "当前供给", offer.getOfferId(), offer.getId(), 200L, 1L, 9100L, "CNY", null, null, true, "CONFIRMED", List.of(), null, null, null, null);
        var route = new com.aifuli.module.supplychain.routing.application.SupplierRoutingApplicationService.RoutingSnapshot(1L, 2L, 3,
                new byte[32], 4L, "CURRENT_RULE",
                new com.aifuli.module.supplychain.routing.domain.RoutingDecision(candidate, List.of(candidate), "SELECTED"),
                now, "FIXTURE-SKU", "ALL", new com.aifuli.module.supplychain.routing.domain.RoutingSortConfig(
                        com.aifuli.module.supplychain.routing.domain.RoutingStrategy.STABLE,
                        com.aifuli.module.supplychain.routing.domain.RoutingStrategy.PRICE,
                        com.aifuli.module.supplychain.routing.domain.RoutingStrategy.COMPOSITE, 50, 30, 20));
        when(context.getBean(com.aifuli.module.supplychain.tradecore.catalog.application.CurrentSupplyEligibilityReader.class).readProject(any()))
                .thenAnswer(call -> new com.aifuli.module.supplychain.tradecore.catalog.application.CurrentSupplyEligibilityReader.ProjectEligibility(1L,
                        com.aifuli.module.supplychain.tradecore.catalog.application.SupplyQualification.CONFIRMED, route, List.of(), now, "fixture", null));
        var action = admin.refulfill(new FulfillmentCaseAdminService.RefulfillCommand(fixture.caseDo.getCaseNo(), id(), 0L, 1L,
                "当前规则重新采购", 7L, FulfillmentCaseAdminService.RefulfillMode.REROUTE));
        assertThat(action.executionStatus()).isEqualTo("SUCCEEDED");
        var next = context.getBean(BOrderMapper.class).selectById(action.targetBOrderId());
        assertThat(next.getOfferVersionId()).isEqualTo(offer.getId());
        assertThat(next.getSupplierSettlementUnitPrice()).isEqualTo(9100L);
        var round = context.getBean(SupplierRoutingRoundMapper.class).selectById(action.targetRoutingRoundId());
        assertThat(round.getRoundSequence()).isEqualTo(1);
        assertThat(next.getAttemptNo()).isEqualTo(2);
        assertThat(round.getPolicyVersionId()).isEqualTo(2L);
        assertThat(round.getFactSnapshotJson()).contains("9600");
        var record = context.getBean(SupplierRoutingRecordMapper.class).selectOne(SupplierRoutingRecordDO::getRoutingRoundId, round.getId());
        assertThat(record.getAttemptBOrderId()).isEqualTo(next.getId());
        assertThat(record.getSelectedFlag()).isTrue();
        assertFundsUntouched();
    }

    @Test void offlineFailureCompetingWithRefulfillmentCannotBothReleaseAndPurchase() throws Exception {
        successfulMissingAsset(); prepareRefulfillmentCatalog();
        var ready = new java.util.concurrent.CountDownLatch(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var commands = List.<java.util.concurrent.Callable<String>>of(
                    () -> admin.manualFailure(new FulfillmentCaseAdminService.ManualFailureCommand(fixture.caseDo.getCaseNo(), id(), 0L, 1L, "线下失败", 7L)).executionStatus(),
                    () -> admin.refulfill(new FulfillmentCaseAdminService.RefulfillCommand(fixture.caseDo.getCaseNo(), id(), 0L, 1L, "重新采购", 7L,
                            FulfillmentCaseAdminService.RefulfillMode.SAME_SUPPLIER)).executionStatus());
            var futures = commands.stream().map(command -> executor.submit(() -> {
                ready.countDown(); assertThat(start.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                try { return command.call(); } catch (IllegalStateException rejected) { return "REJECTED"; }
            })).toList();
            assertThat(ready.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue(); start.countDown();
            assertThat(List.of(futures.get(0).get(10, java.util.concurrent.TimeUnit.SECONDS), futures.get(1).get(10, java.util.concurrent.TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("SUCCEEDED", "REJECTED");
        }
        long count = jdbc.queryForObject("SELECT COUNT(*) FROM sc_b_order WHERE fulfillment_request_id=?", Long.class, fixture.request.getId());
        assertThat(jdbc.queryForObject("SELECT released_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class, fixture.request.getRequestNo()))
                .isEqualTo(count == 2 ? 0L : 9600L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_case_action WHERE case_id=?", Long.class, fixture.caseDo.getId())).isEqualTo(1L);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void offlineCompletionLogAppearsOnlyAfterCommitAndNotRollback(boolean repurchase) {
        successfulMissingAsset(); prepareRefulfillmentCatalog();
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(FulfillmentCaseAdminService.class);
        var logs = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        logs.start(); logger.addAppender(logs);
        var tx = new org.springframework.transaction.support.TransactionTemplate(context.getBean(
                "supplyChainTransactionManager", org.springframework.transaction.PlatformTransactionManager.class));
        try {
            for (boolean rollback : List.of(true, false)) {
                String actionNo = id();
                tx.executeWithoutResult(status -> {
                    if (repurchase) context.getBean(FulfillmentRefulfillmentLifecycle.class).switchAttempt(
                            new FulfillmentCaseAdminService.RefulfillCommand(fixture.caseDo.getCaseNo(), actionNo, 0L, 1L,
                                    "重新采购", 7L, FulfillmentCaseAdminService.RefulfillMode.SAME_SUPPLIER),
                            new com.aifuli.module.supplychain.infrastructure.identity.OrderNoAllocationService.PurchaseAttemptNumbers(
                                    "000000000000000000000099", "BO_000000000000000000000100"), "log-fixture");
                    else admin.manualFailure(new FulfillmentCaseAdminService.ManualFailureCommand(fixture.caseDo.getCaseNo(),
                            actionNo, 0L, 1L, "线下确认", 7L));
                    assertThat(logs.list).isEmpty();
                    if (rollback) status.setRollbackOnly();
                });
                if (rollback) {
                    assertThat(logs.list).isEmpty();
                    assertManualSourceUnchanged();
                } else {
                    assertThat(logs.list).hasSize(1);
                    assertThat(logs.list.getFirst().getFormattedMessage()).contains(actionNo, fixture.caseDo.getCaseNo(), "actorId=7")
                            .doesNotContain("fixture-secret", "checkpointCiphertext");
                }
            }
        } finally { logger.detachAppender(logs); logs.stop(); }
    }

    @Test void concurrentSameRefulfillmentReturnsSameNewAttempt() throws Exception {
        successfulMissingAsset(); prepareRefulfillmentCatalog();
        var command = new FulfillmentCaseAdminService.RefulfillCommand(fixture.caseDo.getCaseNo(), id(), 0L, 1L, "重新采购", 7L,
                FulfillmentCaseAdminService.RefulfillMode.SAME_SUPPLIER);
        var ready = new java.util.concurrent.CountDownLatch(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<FulfillmentCaseAdminService.CaseActionView> task = () -> {
                ready.countDown(); assertThat(start.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                return admin.refulfill(command);
            };
            var first = executor.submit(task); var second = executor.submit(task);
            assertThat(ready.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue(); start.countDown();
            var firstResult = first.get(10, java.util.concurrent.TimeUnit.SECONDS);
            var secondResult = second.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(firstResult).usingRecursiveComparison().ignoringFields("resolutionSnapshotJson").isEqualTo(secondResult);
            // MySQL JSON会规范化键顺序和空格，重放应保留相同审计内容而非相同文本格式。
            assertThat(new com.fasterxml.jackson.databind.ObjectMapper().readTree(firstResult.resolutionSnapshotJson()))
                    .isEqualTo(new com.fasterxml.jackson.databind.ObjectMapper().readTree(secondResult.resolutionSnapshotJson()));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_b_order WHERE fulfillment_request_id=?", Long.class, fixture.request.getId())).isEqualTo(2L);
        assertFundsUntouched();
    }

    /** 用真实Request行锁固定提交顺序，模拟已发出的TAKE与线下结论竞争，不依赖sleep。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void offlineFailureAndDeliveryCannotBothConsumeReservation(boolean manualFirst) throws Exception {
        successfulMissingAsset();
        String takeAction = submitTake(successfulVerify(HuashengStepFact.RefundStatus.ABSENT));
        var started = retake.markRetakeStarted(takeAction);
        retake.recordRetakeResult(takeAction, takeOutcome(new HuashengType201AssetCodec().toFact(
                HuashengType201AssetCodecTest.card("{\"type\":201,\"code\":\"" + id() + "\",\"pass\":\"fixture-secret\"}"))));
        byte[] takeEvidence = actions.selectByActionNo(takeAction).getEvidenceCiphertext();
        var command = new FulfillmentCaseAdminService.ManualFailureCommand(fixture.caseDo.getCaseNo(), id(),
                0L, started.permit().executionGeneration(), "线下核实", 7L);
        var tx = new org.springframework.transaction.support.TransactionTemplate(context.getBean(
                "supplyChainTransactionManager", org.springframework.transaction.PlatformTransactionManager.class));
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var competingStarted = new java.util.concurrent.CountDownLatch(1);
            var competing = tx.execute(status -> {
                jdbc.queryForList("SELECT id FROM sc_fulfillment_request WHERE id=? FOR UPDATE", fixture.request.getId());
                var future = executor.submit(() -> {
                    competingStarted.countDown();
                    if (manualFirst) { retake.completeRetake(takeAction); return "TAKE_FINALIZED"; }
                    return admin.manualFailure(command).executionStatus();
                });
                try {
                    assertThat(competingStarted.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                    assertThatThrownBy(() -> future.get(200, java.util.concurrent.TimeUnit.MILLISECONDS))
                            .isInstanceOf(java.util.concurrent.TimeoutException.class);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted);
                }
                if (manualFirst) assertThat(admin.manualFailure(command).executionStatus()).isEqualTo("SUCCEEDED");
                else retake.completeRetake(takeAction);
                return future;
            });
            if (manualFirst) assertThat(competing.get(5, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo("TAKE_FINALIZED");
            else assertThatThrownBy(() -> competing.get(5, java.util.concurrent.TimeUnit.SECONDS))
                    .isInstanceOf(java.util.concurrent.ExecutionException.class).hasCauseInstanceOf(IllegalStateException.class);
        }
        assertThat(actions.selectByActionNo(takeAction).getEvidenceCiphertext()).isEqualTo(takeEvidence);
        assertThat(actions.selectByActionNo(takeAction).getExecutionStatus()).isEqualTo(manualFirst ? "UNKNOWN" : "SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_asset WHERE fulfillment_request_id=?", Long.class,
                fixture.request.getId())).isEqualTo(manualFirst ? 0L : 1L);
        assertThat(jdbc.queryForObject("SELECT committed_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class,
                fixture.request.getRequestNo())).isEqualTo(manualFirst ? 0L : 9600L);
        assertThat(jdbc.queryForObject("SELECT released_amount FROM sc_fund_reservation WHERE reference_no=?", Long.class,
                fixture.request.getRequestNo())).isEqualTo(manualFirst ? 9600L : 0L);
    }

    long supersedeAttempt(boolean invalidateGeneration) {
        LocalDateTime now = context.getBean(SupplyChainDatabaseClock.class).now();
        jdbc.update("UPDATE sc_b_order SET active_flag=NULL, fulfillment_status=?, terminal_reason_code='MANUAL_CONFIRMED_FAILURE' WHERE id=?",
                com.aifuli.module.supplychain.border.order.domain.BOrderFulfillmentStatus.FAILED.getCode(), fixture.bOrder.getId());
        jdbc.update("UPDATE sc_fulfillment_operation SET status=?, execution_generation=?, business_send_possible_at=?, execution_lease_until=? WHERE id=?",
                invalidateGeneration ? SupplierOrderOperationStatus.FAILED.getCode() : SupplierOrderOperationStatus.EXECUTING.getCode(),
                invalidateGeneration ? 2L : 1L, now, now.plusMinutes(1), fixture.operation.getId());
        jdbc.update("UPDATE sc_fulfillment_exception_case SET active_case_flag=NULL, status=?, resolved_at=?, operator_id=7, resolution_action='CONFIRM_FAILURE' WHERE id=?",
                FulfillmentExceptionCaseStatus.RESOLVED.getCode(), now, fixture.caseDo.getId());
        var next = BOrderDO.builder().bOrderNo(id()).fulfillmentRequestId(fixture.request.getId()).orderId(fixture.bOrder.getOrderId())
                .attemptNo(2).supplierId(1L).offerId(1L).offerVersionId(100L).connectorVersionId(200L).inventorySourceId(1L)
                .billno(id()).idempotencyKey(id()).requestedQuantity(1L).fulfilledQuantity(0L).supplierSettlementUnitPrice(9500L)
                .expectedSupplierSettlementAmount(9500L).currency("CNY").fulfillmentStatus((short) 10).settlementStatus((short) 0)
                .activeFlag(true).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(BOrderMapper.class).insert(next);
        jdbc.update("UPDATE sc_fulfillment_request SET active_b_order_id=?, status=? WHERE id=?", next.getId(),
                FulfillmentRequestStatus.FULFILLING.getCode(), fixture.request.getId());
        return next.getId();
    }

    void assertCurrentAttemptUntouched(long nextId) {
        var request = context.getBean(FulfillmentRequestMapper.class).selectById(fixture.request.getId());
        assertThat(request.getActiveBOrderId()).isEqualTo(nextId);
        assertThat(request.getStatus()).isEqualTo(FulfillmentRequestStatus.FULFILLING.getCode());
        assertThat(context.getBean(SupplyChainOrderMapper.class).selectById(fixture.bOrder.getOrderId()).getOrderStatus()).isEqualTo((short) 20);
        assertThat(context.getBean(BOrderMapper.class).selectById(nextId).getActiveFlag()).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_fulfillment_asset WHERE fulfillment_request_id=?", Long.class,
                fixture.request.getId())).isZero();
        assertFundsUntouched();
    }

    String submit() {
        var op = operations.selectById(fixture.operation.getId());
        String action = id();
        admin.submitVerify(new FulfillmentCaseAdminService.VerifySubmitCommand(fixture.caseDo.getCaseNo(), action,
                0L, op.getExecutionGeneration(), "test", 7L));
        return action;
    }
    void confirm(String action) {
        var result = actions.selectByActionNo(action);
        admin.confirmFailure(new FulfillmentCaseAdminService.ConfirmFailureCommand(fixture.caseDo.getCaseNo(), id(), action,
                0L, result.getActualGeneration(), "test", 7L));
    }
    HuashengStepFact fact(HuashengStepFact.IsTake take) {
        return new HuashengStepFact(HuashengStepFact.Endpoint.QUERY, HuashengStepFact.StepResult.ACCEPTED,
                fixture.bOrder.getBillno(), fixture.bOrder.getBillno(), 1, "200.00", 20000L, HuashengStepFact.Status.CANCEL,
                HuashengStepFact.RefundStatus.SUCCESS, take, null, List.of());
    }
    static String id() { return UUID.randomUUID().toString().replace("-", ""); }
    FixtureData seed() { return seed(9600L); }
    FixtureData seed(long reservedCents) {
        LocalDateTime now = context.getBean(SupplyChainDatabaseClock.class).now();
        var buyerCode = context.getBean(com.aifuli.module.supplychain.tradecore.buyer.application.BuyerCommandService.class)
                .createBuyer(new com.aifuli.module.supplychain.tradecore.buyer.application.BuyerCommandService.CreateBuyerCommand(
                        null, "Case测试", "Case测试", null, null, "AIFULI_MALL", id(), now, 7L));
        var buyer = context.getBean(com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper.class).selectByBuyerCodeForUpdate(buyerCode);
        context.getBean(com.aifuli.module.supplychain.tradecore.account.application.BuyerAccountOpeningService.class).open(
                new com.aifuli.module.supplychain.tradecore.account.application.BuyerAccountOpeningService.OpeningBalanceCommand(
                        buyerCode, com.aifuli.module.supplychain.tradecore.account.domain.Money.cny(100000L), 7L,
                        "fixture://opening", new byte[32], "fixture", "fixture", "fixture"));
        var order = SupplyChainOrderDO.builder().orderNo(id()).orderType("CARD").buyerId(buyer.getId())
                .buyerCodeSnapshot("buyer").buyerNameSnapshot("buyer").buyerOrderNo(id()).acceptanceReceiptId(System.nanoTime())
                .platformSkuId(1L).detailType("FULFILLMENT").currency("CNY").projectId(1L).orderStatus((short) 20)
                .aftersaleStatus((short) 0).businessStage("FULFILLING").detailVersion(1L).quantity(1L).buyerSettlementAmount(reservedCents)
                .version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(SupplyChainOrderMapper.class).insert(order);
        var request = FulfillmentRequestDO.builder().requestNo(id()).orderId(order.getId()).buyerId(buyer.getId()).listingId(1L)
                .listingVersionId(1L).platformSkuId(1L).targetSchemaCode("MOBILE_RECHARGE").targetSchemaVersion(1)
                .targetCiphertext(new byte[]{1}).targetDigest(new byte[32]).targetKeyVersion("v1").status((short) 90)
                .requestedQuantity(1L).fulfilledQuantity(0L).aggregateVersion(0L).createdAt(now).updatedAt(now).build();
        context.getBean(FulfillmentRequestMapper.class).insert(request);
        var b = BOrderDO.builder().bOrderNo(id()).fulfillmentRequestId(request.getId()).orderId(order.getId()).attemptNo(1)
                .supplierId(1L).offerId(1L).offerVersionId(100L).connectorVersionId(200L).inventorySourceId(1L).billno(id())
                .idempotencyKey(id()).requestedQuantity(1L).fulfilledQuantity(0L).supplierSettlementUnitPrice(9500L)
                .expectedSupplierSettlementAmount(9500L).currency("CNY").fulfillmentStatus((short) 90).settlementStatus((short) 0)
                .activeFlag(true).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(BOrderMapper.class).insert(b);
        request.setActiveBOrderId(b.getId());
        context.getBean(FulfillmentRequestMapper.class).updateById(request);
        var op = FulfillmentOperationDO.builder().operationNo(id()).bOrderId(b.getId()).operationKind("FULFILL")
                .adapterStepCode("PLACE_ORDER").sequenceNo(1).idempotencyKey(id()).configDigest(new byte[32])
                .status((short) 90).attemptCount(0).executionGeneration(1L).version(0L).createdAt(now).updatedAt(now).build();
        operations.insert(op);
        var binding = new HuashengCheckpoint.Binding(b.getId(), b.getBOrderNo(), op.getOperationNo(), 1,
                AdapterStepCode.PLACE_ORDER, 200L, 100L, new byte[32]);
        var cp = new HuashengCheckpoint(binding, new HuashengCheckpoint.PlaceParameters(b.getBillno(), 1L, 1, 600,
                null, "https://fixture.invalid/callback"), b.getBillno(), null,
                new HuashengCheckpoint.Progress(0, 0, 0, null, null, "fixture"), null);
        var stored = context.getBean(HuashengCheckpointCodec.class).encrypt(cp);
        op.setCheckpointSchemaVersion(stored.schemaVersion()); op.setCheckpointKeyVersion(stored.keyVersion());
        op.setCheckpointCiphertext(stored.ciphertext()); operations.updateById(op);
        var c = FulfillmentExceptionCaseDO.builder().caseNo(id()).orderId(order.getId()).fulfillmentRequestId(request.getId())
                .bOrderId(b.getId()).operationId(op.getId()).reasonCode("SETTLEMENT_MISMATCH").status((short) 0)
                .evidenceRef("fixture").evidenceDigest(new byte[32])
                .activeCaseFlag(1).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(FulfillmentExceptionCaseMapper.class).insert(c);
        context.getBean(com.aifuli.module.supplychain.tradecore.account.application.FundReservationService.class).freeze(
                new com.aifuli.module.supplychain.tradecore.account.application.FundReservationService.FreezeCommand(
                        buyer.getId(), "CARD_ORDER", request.getRequestNo(), com.aifuli.module.supplychain.tradecore.account.domain.Money.cny(reservedCents),
                        order.getOrderNo(), "fixture", "fixture"));
        return new FixtureData(b, op, c, request);
    }
    record FixtureData(BOrderDO bOrder, FulfillmentOperationDO operation, FulfillmentExceptionCaseDO caseDo, FulfillmentRequestDO request) { }

    @Configuration(proxyBeanMethods = false)
    @Import({HuashengSettlementIntegrationTest.TestConfig.class, FulfillmentCaseAdminService.class,
            FulfillmentCaseVerifyExecutionService.class, FulfillmentCaseRetakeExecutionService.class,
            FulfillmentRefulfillmentLifecycle.class, FulfillmentAcceptanceLifecycle.class,
            com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository.class})
    static class Config {
        @Bean FulfillmentCallbackProperties callbackProperties() {
            var properties = new FulfillmentCallbackProperties();
            properties.setPublicCallbackBaseUrl("https://fixture.invalid");
            return properties;
        }
        // 首次受理的外围服务不参与本夹具；尝试构造、加密、事务、Mapper与Outbox使用真实实现。
        @Bean com.aifuli.module.supplychain.tradecore.catalog.application.BuyerAcceptanceCatalogResolver catalogResolver() { return mock(com.aifuli.module.supplychain.tradecore.catalog.application.BuyerAcceptanceCatalogResolver.class); }
        @Bean com.aifuli.module.supplychain.tradecore.catalog.application.ProductSellabilityService sellability() { return mock(com.aifuli.module.supplychain.tradecore.catalog.application.ProductSellabilityService.class); }
        @Bean SkuPurchaseLimitService purchaseLimits() { return mock(SkuPurchaseLimitService.class); }
        @Bean com.aifuli.module.supplychain.tradecore.catalog.pricing.StandardPricingQuoteService quotes() { return mock(com.aifuli.module.supplychain.tradecore.catalog.pricing.StandardPricingQuoteService.class); }
        @Bean com.aifuli.module.supplychain.routing.application.SupplierRoutingApplicationService routing() { return mock(com.aifuli.module.supplychain.routing.application.SupplierRoutingApplicationService.class); }
        @Bean com.aifuli.module.supplychain.tradecore.catalog.application.CurrentSupplyEligibilityReader eligibility() { return mock(com.aifuli.module.supplychain.tradecore.catalog.application.CurrentSupplyEligibilityReader.class); }
        @Bean FulfillmentTargetSchemaRegistry targetSchemas() { return mock(FulfillmentTargetSchemaRegistry.class); }
        @Bean com.aifuli.module.supplychain.border.order.domain.OrderSummaryPolicyRegistry summaryPolicies() { return mock(com.aifuli.module.supplychain.border.order.domain.OrderSummaryPolicyRegistry.class); }
        @Bean com.aifuli.module.supplychain.infrastructure.identity.OrderNoAllocationService numbers() {
            var numbers = mock(com.aifuli.module.supplychain.infrastructure.identity.OrderNoAllocationService.class);
            var sequence = new java.util.concurrent.atomic.AtomicLong();
            when(numbers.preparePurchaseAttempt()).thenAnswer(call -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                return new com.aifuli.module.supplychain.infrastructure.identity.OrderNoAllocationService.PurchaseAttemptNumbers(
                        String.format("%024d", sequence.incrementAndGet()), String.format("BO_%024d", sequence.incrementAndGet()));
            });
            return numbers;
        }
        @Bean @Primary TestClock testClock(@org.springframework.beans.factory.annotation.Qualifier("supplyChainDataSource") DataSource source) {
            return new TestClock(source);
        }
        @Bean PublishedConnectorConfigurationResolver connectorResolver() {
            var resolver = mock(PublishedConnectorConfigurationResolver.class);
            when(resolver.resolve(any())).thenReturn(new PublishedConnectorConfigurationResolver.PublishedConnectorConfiguration(
                    "fixture", 200L, 1, HuashengOrderV1Metadata.TYPE, "https://fixture.invalid", "fixture", 1L, "/callback", Set.of()));
            return resolver;
        }
        @Bean FrozenCredentialSetResolver credentials() {
            var resolver = mock(FrozenCredentialSetResolver.class);
            when(resolver.resolve(any(), any(), any())).thenAnswer(call -> new HashMap<>(Map.of(
                    HuashengOrderV1Metadata.APP_SECRET, "fixture".toCharArray(), HuashengOrderV1Metadata.PRIVATE_KEY, "fixture".toCharArray())));
            return resolver;
        }
        @Bean FulfillmentOperationTicketFactory tickets() {
            var factory = mock(FulfillmentOperationTicketFactory.class);
            when(factory.createForHuasheng(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenAnswer(call -> OperationTicket.builder()
                            .operationNo(call.getArgument(0, FulfillmentOperationDO.class).getOperationNo())
                            .billno(call.getArgument(1, BOrderDO.class).getBillno())
                            .adapterType(HuashengOrderV1Metadata.TYPE).traceId(call.getArgument(8, String.class)).build());
            return factory;
        }
        @Bean HuashengOperationExecutor executor() { return mock(HuashengOperationExecutor.class); }
        @Bean(name = "huashengExecutionLock") java.util.concurrent.locks.ReentrantLock lock() { return new java.util.concurrent.locks.ReentrantLock(); }
    }
    /** 仅推进隔离夹具时间，不修改操作/证据/Timer中的权威时间；保留真实数据库时区与毫秒精度。 */
    static class TestClock extends SupplyChainDatabaseClock {
        long offsetSeconds;
        TestClock(DataSource source) { super(source); }
        @Override public LocalDateTime now() { return super.now().plusSeconds(offsetSeconds); }
    }
}
