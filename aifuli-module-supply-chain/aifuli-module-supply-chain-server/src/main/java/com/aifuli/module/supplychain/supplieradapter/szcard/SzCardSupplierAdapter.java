package com.aifuli.module.supplychain.supplieradapter.szcard;

import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.SingleStepCheckpoint;
import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService;
import com.aifuli.module.supplychain.supplieradapter.singlestep.SingleStepHttpCallFactory;
import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.json.JsonMapper;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import org.springframework.stereotype.Component;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.time.*;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import static com.aifuli.module.supplychain.border.fulfillment.domain.SingleStepSupplierFact.*;

/** 年年卡原商户直充及原单补查。见 docs/superpowers/specs/2026-10-15-renyue-qnm-szcard-detailed-design.md §5.3。 */
@Component
@Slf4j
public class SzCardSupplierAdapter implements OperationExecutorPort {
    public static final String TYPE = "SZ_CARD_EQUITY_V1";
    public static final String MD5_KEY = "md5Key";
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_CHECKPOINT_BYTES = 65536;
    private static final String OK = "0", ORDER_NOT_FOUND = "3";
    private static final MediaType JSON_MEDIA = MediaType.get("application/json;charset=utf-8");
    private static final ObjectMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).streamReadConstraints(StreamReadConstraints.builder()
                    .maxNestingDepth(16).maxStringLength(MAX_RESPONSE_BYTES).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final SingleStepHttpCallFactory calls;
    private final SupplierCallEvidenceService audit;

    @Autowired
    public SzCardSupplierAdapter(SupplierCallEvidenceService audit) { this(audit, new SingleStepHttpCallFactory()); }
    SzCardSupplierAdapter(SupplierCallEvidenceService audit, SingleStepHttpCallFactory calls) {
        this.audit = audit;
        this.calls = calls;
    }
    @Override public boolean supports(String type) { return TYPE.equals(type); }
    @Override public OperationOutcome execute(OperationTicket ticket) { throw new IllegalStateException("需要原单执行截止"); }

    @Override public OperationOutcome execute(OperationTicket ticket, long deadlineNanos) {
        byte[] checkpoint = ticket.checkpointPayload();
        SingleStepCheckpoint frozen;
        try {
            if (checkpoint == null || checkpoint.length > MAX_CHECKPOINT_BYTES) throw new IllegalArgumentException("原单检查点缺失或过大");
            frozen = JSON.readValue(checkpoint, SingleStepCheckpoint.class);
        } catch (IOException invalid) { throw new IllegalArgumentException("年年卡检查点不可解析"); }
        finally { if (checkpoint != null) Arrays.fill(checkpoint, (byte) 0); }
        var binding = frozen.binding();
        var business = frozen.business();
        if (!supports(ticket.adapterType()) || !supports(binding.adapterType()) || !binding.operationNo().equals(ticket.operationNo())
                || binding.connectorVersionId() != ticket.connectorVersionId() || binding.offerVersionId() != ticket.offerVersionId()
                || !business.billno().equals(ticket.billno()) || frozen.credentialIdentity().slot() == null
                || ticket.resolvedCredentialMaterial() == null || ticket.merchantAccount() == null || ticket.merchantAccount().isBlank()) {
            throw new IllegalArgumentException("年年卡冻结身份不一致");
        }
        boolean create = ticket.operationKind() == FulfillmentOperationKind.FULFILL;
        if (!create && ticket.operationKind() != FulfillmentOperationKind.QUERY_ORDER) throw new IllegalArgumentException("年年卡操作不支持");
        var base = HttpUrl.get(ticket.baseUrl());
        if (!base.isHttps()) throw new IllegalArgumentException("年年卡原商户地址必须使用 HTTPS");
        var source = create ? Source.CREATE : Source.QUERY;
        var url = base.newBuilder().encodedPath(create ? SzCardProtocol.CREATE_PATH : SzCardProtocol.QUERY_PATH).build();
        long timestamp = System.currentTimeMillis();
        var fields = ticket.resolvedCredentialMaterial().use(MD5_KEY, key -> create
                ? SzCardProtocol.create(ticket.merchantAccount(), business.billno(), business.externalSkuCode(), ticket.rechargeAccount(), business.callbackUrl(), timestamp, key)
                : SzCardProtocol.query(ticket.merchantAccount(), business.billno(), timestamp, key));
        byte[] body;
        try { body = JSON.writeValueAsBytes(fields); }
        catch (IOException invalid) { throw new IllegalStateException("年年卡请求编码失败", invalid); }
        try {
            var request = new Request.Builder().url(url).post(RequestBody.create(body, JSON_MEDIA)).build();
            var evidence = audit.prepareOperation(ticket.operationNo(), source.name(), ticket.traceId(),
                    new SupplierCallEvidenceService.Body(body, JSON_MEDIA.toString(), "UTF-8"));
            long start = System.nanoTime();
            Integer status = null;
            byte[] responseBytes = null;
            log.info("[szCardRequest][年年卡外呼开始] callId={}, operationNo={}, remoteSystem={}, remoteAction={}, attempt={}",
                    evidence.id(), ticket.operationNo(), TYPE, source, 1);
            try (var response = calls.newCall(request, frozen.recoveryContract().timeouts(), deadlineNanos).execute()) {
                status = response.code();
                responseBytes = response.body() == null ? new byte[0] : response.body().byteStream().readNBytes(MAX_RESPONSE_BYTES + 1);
                var outcome = parse(status, responseBytes, ticket, frozen, source);
                var level = switch (outcome.outcomeClass()) {
                    case MANUAL_REQUIRED, RESULT_UNKNOWN -> org.slf4j.event.Level.WARN;
                    case ACCEPTED -> create ? org.slf4j.event.Level.INFO : org.slf4j.event.Level.DEBUG;
                    default -> org.slf4j.event.Level.INFO;
                };
                log.atLevel(level).log("[szCardResponse][年年卡外呼结束] callId={}, httpStatus={}, outcome={}, elapsedMs={}", evidence.id(), status,
                        outcome.outcomeClass(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
                return outcome;
            } catch (IOException failure) {
                log.warn("[szCardFailure][年年卡通信未完成，结果待原单恢复] callId={}, errorCode=TRANSPORT_UNKNOWN, failureStage={}, elapsedMs={}",
                        evidence.id(), status == null ? "EXCHANGE" : "READ_RESPONSE", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
                throw new IllegalStateException("年年卡网络调用未完成", failure);
            } finally {
                boolean overLimit = responseBytes != null && responseBytes.length > MAX_RESPONSE_BYTES;
                audit.recordTerminal(evidence, start, status, responseBytes == null ? "TRANSPORT_FAILURE" : "HTTP_RESPONSE",
                        new SupplierCallEvidenceService.Body(overLimit ? null : responseBytes, null, null, overLimit ? "OVER_LIMIT" : null));
                if (responseBytes != null) Arrays.fill(responseBytes, (byte) 0);
            }
        } finally { Arrays.fill(body, (byte) 0); }
    }

    /** HTTPS 查询响应没有报文签名，只有创建已绑定的外部号可作终态依据。 */
    static OperationOutcome parse(int status, byte[] bytes, OperationTicket ticket, SingleStepCheckpoint frozen, Source source) {
        JsonNode node = null;
        if (status >= 200 && status < 300 && bytes.length <= MAX_RESPONSE_BYTES) {
            try { node = JSON.readTree(bytes); }
            catch (IOException malformed) { /* 非合同回执只生成未知观察，原文保存在受保护审计。 */ }
        }
        Verification verification = status == 401 || status == 403 ? Verification.AUTHENTICATION_FAILED : Verification.UNVERIFIED;
        Observation observation = Observation.RESPONSE_UNKNOWN;
        String external = ticket.externalOrderNo();
        if (node != null && node.isObject()) {
            verification = Verification.VERIFIED;
            String code = node.path("retCode").asText();
            String order = node.path("orderNo").textValue();
            boolean validOrder = order != null && !order.isBlank() && order.length() <= 128;
            if (conflicts(node, "euserOrderNo", ticket.billno()) || conflicts(node, "euserId", ticket.merchantAccount())
                    || conflicts(node, "accountNo", ticket.rechargeAccount()) || node.has("orderNo") && (!validOrder || external != null && !external.equals(order))) {
                verification = Verification.IDENTITY_CONFLICT;
            } else if (node.hasNonNull("cardInfo")) {
                observation = Observation.EXISTS_UNKNOWN;
            } else if (OK.equals(code)) {
                if (!validOrder || source == Source.QUERY && external == null) verification = Verification.IDENTITY_CONFLICT;
                else if (source == Source.CREATE) { external = order; observation = Observation.ACCEPTED; }
                else observation = switch (node.path("orderStatus").asText()) {
                    case "success" -> Observation.SUCCESS;
                    case "fail" -> Observation.FAILURE;
                    case "processing" -> Observation.PROCESSING;
                    default -> Observation.RESPONSE_UNKNOWN;
                };
            } else if (source == Source.QUERY && ORDER_NOT_FOUND.equals(code)) {
                observation = node.has("orderNo") || node.hasNonNull("orderStatus") ? Observation.EXISTS_UNKNOWN : Observation.NOT_FOUND;
            }
        }
        var fact = new SingleStepSupplierFact(frozen.binding(), source, ticket.billno(), frozen.business().protectedTargetReference().targetDigest(),
                1, verification, observation, external, LocalDateTime.now(ZoneId.of(SingleStepCheckpoint.DEADLINE_ZONE_ID)),
                DigestUtils.sha256(bytes), null, false);
        var result = verification == Verification.IDENTITY_CONFLICT || verification == Verification.AUTHENTICATION_FAILED
                ? OperationOutcomeClass.MANUAL_REQUIRED : switch (observation) {
                    case SUCCESS -> OperationOutcomeClass.SUCCEEDED;
                    case ACCEPTED, PROCESSING -> OperationOutcomeClass.ACCEPTED;
                    case EXISTS_UNKNOWN, FAILURE -> OperationOutcomeClass.MANUAL_REQUIRED;
                    case NOT_FOUND -> OperationOutcomeClass.NOT_FOUND;
                    default -> OperationOutcomeClass.RESULT_UNKNOWN;
                };
        return OperationOutcome.builder().outcomeClass(result).externalOrderNo(external).protocolFact(fact).build();
    }

    private static boolean conflicts(JsonNode node, String field, String expected) {
        return node.has(field) && (!node.get(field).isTextual() || !node.get(field).textValue().equals(expected));
    }
}
