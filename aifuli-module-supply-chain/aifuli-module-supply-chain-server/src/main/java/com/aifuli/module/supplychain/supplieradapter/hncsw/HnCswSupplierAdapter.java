package com.aifuli.module.supplychain.supplieradapter.hncsw;

import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.SingleStepCheckpoint;
import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService;
import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService.Body;
import com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy;
import com.aifuli.module.supplychain.supplieradapter.singlestep.SingleStepHttpCallFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import static com.aifuli.module.supplychain.border.fulfillment.domain.SingleStepSupplierFact.*;

/** 湖南直连单步外呼；受理/查单的无签名报告只推进恢复，不据此动账。设计：docs/superpowers/specs/2026-12-01-hn-csw-direct-recharge-design.md#3-四个交互有不同的成功条件。 */
@Slf4j
@RequiredArgsConstructor
public final class HnCswSupplierAdapter implements OperationExecutorPort {
    public static final String TYPE = SingleStepCheckpoint.HN_CSW_ADAPTER_TYPE;
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> FIRST_CREATE_REJECTIONS = Set.of("5", "6", "7", "8", "9", "10", "12", "13", "14", "15");
    private static final Body PROTECTED_BODY = new Body(null, "application/json", "UTF-8", "PROTOCOL_REDACTED");
    private final SupplierEndpointPolicy endpoints;
    private final SupplierCallEvidenceService audit;
    private final SingleStepHttpCallFactory calls = new SingleStepHttpCallFactory();

    @Override public boolean supports(String type) { return TYPE.equals(type); }
    @Override public OperationOutcome execute(OperationTicket ticket) { throw new IllegalStateException("湖南直充必须持单步执行资格"); }

    /** 工厂已按原单认证目标/配置，实际出站仍使用原冻结时限与域名策略，不使用当前版本或重买。 */
    @Override public OperationOutcome execute(OperationTicket ticket, long deadlineNanos) {
        var source = switch (ticket.operationKind()) {
            case FULFILL -> Source.CREATE;
            case QUERY_ORDER -> Source.QUERY;
            default -> throw new IllegalArgumentException("湖南不支持此履约动作");
        };
        var frozen = checkpoint(ticket);
        if (source == Source.CREATE && ticket.executionGeneration() != 1) throw new IllegalStateException("湖南禁止再次创建");
        endpoints.validate(ticket.baseUrl());
        var url = HttpUrl.get(ticket.baseUrl()).newBuilder().addPathSegments(source == Source.CREATE ? "buy" : "query/order").build();
        endpoints.validate(url.toString());
        var fields = commonFields(ticket.merchantAccount()).put("agt_sn", ticket.billno());
        if (source == Source.CREATE) fields.put("agt_pdt_id", frozen.business().externalSkuCode())
                .put("account", ticket.rechargeAccount()).put("notify_url", frozen.business().callbackUrl());
        var request = signedRequest(fields, ticket.resolvedCredentialMaterial(), url);
        var evidence = audit.prepareOperation(ticket.operationNo(), source.name(), ticket.traceId(), PROTECTED_BODY);
        String resultCode = "TRANSPORT_FAILURE";
        Integer status = null;
        long start = System.nanoTime();
        log.info("[hnCswRequest][湖南直充外呼] remoteSystem=HN_CSW, remoteAction={}, operationNo={}, callId={}, attempt={}",
                source, ticket.operationNo(), evidence.id(), ticket.executionGeneration());
        try (var response = calls.newCall(request, frozen.recoveryContract().timeouts(), deadlineNanos).execute()) {
            status = response.code();
            var bytes = response.body() == null ? new byte[0] : response.body().byteStream().readNBytes(HnCswProtocol.MAX_BODY_BYTES + 1);
            try {
                var result = parse(ticket, frozen, source, response.isSuccessful(), bytes);
                resultCode = result.externalErrorCode();
                log.atLevel(result.outcomeClass() == OperationOutcomeClass.MANUAL_REQUIRED || result.outcomeClass() == OperationOutcomeClass.RESULT_UNKNOWN
                        ? org.slf4j.event.Level.WARN : source == Source.QUERY ? org.slf4j.event.Level.DEBUG : org.slf4j.event.Level.INFO)
                        .log("[hnCswResponse][湖南直充响应] callId={}, httpStatus={}, remoteCode={}, outcome={}, elapsedMs={}",
                                evidence.id(), status, resultCode, result.outcomeClass(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
                return result;
            } finally { Arrays.fill(bytes, (byte) 0); }
        } catch (IOException failure) {
            log.warn("[hnCswFailure][湖南直充传输未完成] callId={}, remoteAction={}, elapsedMs={}", evidence.id(), source, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            throw new IllegalStateException("湖南直充网络结果未知", failure);
        } finally {
            audit.recordTerminal(evidence, start, status, resultCode, status == null ? null : PROTECTED_BODY);
        }
    }

    /** 仅用于获批的只读诊断，保留供应商余额原单位，不产生订单审计或账本事件。 */
    public HnCswProtocol.Balance queryBalance(String baseUrl, String merchant, ResolvedCredentialMaterial material) throws IOException {
        endpoints.validate(baseUrl);
        var url = HttpUrl.get(baseUrl).newBuilder().addPathSegments("query/balance").build();
        endpoints.validate(url.toString());
        var timeout = SingleStepCheckpoint.RecoveryContract.hnCsw().timeouts();
        var request = signedRequest(commonFields(merchant), material, url);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout.totalCallTimeoutMs());
        try (var response = calls.newCall(request, timeout, deadline).execute()) {
            if (!response.isSuccessful() || response.body() == null) throw new IOException("湖南余额查询无有效响应");
            var bytes = response.body().byteStream().readNBytes(HnCswProtocol.MAX_BODY_BYTES + 1);
            try { return HnCswProtocol.balance(HnCswProtocol.readObject(bytes)); }
            finally { Arrays.fill(bytes, (byte) 0); }
        }
    }

    static ObjectNode commonFields(String merchant) {
        return HnCswProtocol.JSON.createObjectNode().put("agt_id", merchant).put("timestamp", LocalDateTime.now(SHANGHAI).format(TIMESTAMP));
    }

    static Request signedRequest(ObjectNode fields, ResolvedCredentialMaterial material, HttpUrl url) {
        fields.put("sign", HnCswProtocol.sign(fields, material));
        return new Request.Builder().url(url).post(RequestBody.create(fields.toString(), JSON)).build();
    }

    private SingleStepCheckpoint checkpoint(OperationTicket ticket) {
        var bytes = ticket.checkpointPayload();
        try {
            if (!supports(ticket.adapterType()) || bytes == null) throw new IllegalArgumentException("湖南原单票据缺失");
            var frozen = HnCswProtocol.JSON.readValue(bytes, SingleStepCheckpoint.class);
            if (!supports(frozen.binding().adapterType()) || !ticket.billno().equals(frozen.business().billno())
                    || !ticket.operationNo().equals(frozen.binding().operationNo())) throw new IllegalArgumentException("湖南票据与原单不符");
            return frozen;
        } catch (IOException invalid) { throw new IllegalArgumentException("湖南原单检查点无效"); }
        finally { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    }

    private OperationOutcome parse(OperationTicket ticket, SingleStepCheckpoint frozen, Source source, boolean httpOk, byte[] bytes) {
        var observation = Observation.RESPONSE_UNKNOWN;
        var verification = Verification.UNVERIFIED;
        var outcome = OperationOutcomeClass.RESULT_UNKNOWN;
        String external = ticket.externalOrderNo(), remoteCode = "UNKNOWN_RESPONSE";
        ObjectNode parsed = null;
        if (httpOk) {
            try { parsed = HnCswProtocol.readObject(bytes); }
            catch (IllegalArgumentException invalid) { remoteCode = "INVALID_JSON"; }
        }
        if (parsed != null) {
            String code = parsed.path("code").asText();
            if (code.matches("[0-9]|1[0-5]")) remoteCode = source.name() + "_CODE_" + code;
            var number = parsed.path("trade_sn");
            if (parsed.has("agt_sn") && !ticket.billno().equals(parsed.path("agt_sn").textValue())
                    || parsed.has("agt_id") && !ticket.merchantAccount().equals(parsed.path("agt_id").textValue())
                    || parsed.hasNonNull("trade_sn") && (!number.isTextual() || number.asText().isBlank() || number.asText().length() > 128
                    || external != null && !external.equals(number.textValue()))) {
                verification = Verification.IDENTITY_CONFLICT;
                outcome = OperationOutcomeClass.MANUAL_REQUIRED;
            } else {
                observation = source == Source.CREATE ? ("0".equals(code) ? Observation.ACCEPTED
                        : FIRST_CREATE_REJECTIONS.contains(code) ? Observation.FAILURE : Observation.RESPONSE_UNKNOWN)
                        : switch (code) {
                            case "1" -> Observation.EXISTS_UNKNOWN; // 无签名的成功报告不授予资金终态。
                            case "2" -> Observation.FAILURE;
                            case "3" -> Observation.PROCESSING;
                            case "11" -> Observation.NOT_FOUND;
                            default -> Observation.RESPONSE_UNKNOWN;
                        };
                if (observation != Observation.RESPONSE_UNKNOWN) verification = Verification.TRANSPORT_OBSERVED;
                if (source == Source.CREATE && observation == Observation.ACCEPTED && number.isTextual()) external = number.textValue();
                outcome = switch (observation) {
                    case ACCEPTED, PROCESSING -> OperationOutcomeClass.ACCEPTED;
                    case NOT_FOUND -> OperationOutcomeClass.NOT_FOUND;
                    case FAILURE, EXISTS_UNKNOWN -> OperationOutcomeClass.MANUAL_REQUIRED;
                    default -> OperationOutcomeClass.RESULT_UNKNOWN;
                };
            }
        }
        var fact = new SingleStepSupplierFact(frozen.binding(), source, ticket.billno(), frozen.business().protectedTargetReference().targetDigest(),
                frozen.business().quantity(), verification, observation, external, LocalDateTime.now(SHANGHAI),
                org.apache.commons.codec.digest.DigestUtils.sha256(bytes), null, false);
        return OperationOutcome.builder().outcomeClass(outcome).externalOrderNo(external).externalErrorCode(remoteCode).protocolFact(fact).build();
    }
}
