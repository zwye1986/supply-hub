package com.aifuli.module.supplychain.border.fulfillment.application.huashengflow;

import com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentInternalOnlySerializer;
import com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentProtocolFact;
import com.aifuli.module.supplychain.supplieradapter.huasheng.failure.HuashengFailureDiagnostics.HuashengCauseKind;
import com.aifuli.module.supplychain.supplieradapter.huasheng.protocol.HuashengSecurityReason;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;

import java.util.List;
import java.util.Objects;

/**
 * 华昇单步骤执行纯协议事实。
 *
 * <p>职责：
 * 承载向华昇发起单次步骤（PLACE/CONFIRM/QUERY/TAKE）后的领域纯事实数据，
 * 绝不携带 Mapper、A5 对象、Throwable、原始报文或资金动作。
 *
 * <p>设计详见 {@code docs/superpowers/specs/2026-10-09-huasheng-type201-production-closure-design.md#31-边界与责任矩阵}
 * 以及 {@code docs/superpowers/specs/2026-10-09-huasheng-type201-production-closure-design.md#33-冻结投影与首单-checkpoint}。</p>
 */
@JsonSerialize(using = FulfillmentInternalOnlySerializer.class)
public final class HuashengStepFact implements FulfillmentProtocolFact {

    public enum Endpoint {
        PLACE, CONFIRM, QUERY, TAKE, CALLBACK
    }

    public enum StepResult {
        ACCEPTED, RESULT_UNKNOWN
    }

    public enum Status {
        WAIT, SUCCESS, FAILED, CANCEL, UNKNOWN
    }

    public enum RefundStatus {
        ABSENT, NONE, WAIT, SUCCESS
    }

    public enum IsTake {
        ABSENT, N, Y
    }

    /** 安全失败细因，仅用于诊断，不参与供应商业务码与资金决策。设计：2026-10-13 华昇错误分类设计 §11.2。 */
    public enum FailureReason {
        MONEY_INVALID, ENVELOPE_INVALID, DATA_MISSING, IDENTITY_MISMATCH, QUANTITY_MISMATCH,
        STATE_CONFLICT, CARD_PAYLOAD_INVALID, RESPONSE_TOO_LARGE, PREFLIGHT, HTTP_ERROR, TRANSPORT_FAILURE,
        INVALID_RESPONSE, LOCAL_FAILURE, EXECUTION_FAILURE, CARD_COUNT_MISMATCH, UNSUPPORTED_CARD_TYPE,
        ASSET_CONVERSION_FAILED
    }

    /** 物理外呼安全尝试观察事实（不包含明文报文、密钥或 Throwable）。 */
    @JsonSerialize(using = FulfillmentInternalOnlySerializer.class)
    public record AttemptObservation(
            String endpoint,
            Integer httpStatus,
            Integer rawBusinessCode,
            long durationMs,
            long requestBytes,
            long responseBytes,
            int physicalSendCount,
            boolean wasBusinessCallStarted
    ) {
        @Override
        public String toString() {
            return "AttemptObservation[endpoint=" + endpoint + ", httpStatus=" + httpStatus + ", code=" + rawBusinessCode + "]";
        }
    }

    private final Endpoint endpoint;
    private final StepResult resultClass;
    private final String outOrderSn;
    private final String orderSn;
    private final int num;
    private final String totalPriceRaw;
    private final Long totalPriceMinorUnits;
    private final Status status;
    private final RefundStatus refundStatus;
    private final IsTake isTake;
    private final byte[] protectedAssetPayload;
    private final List<AttemptObservation> attempts;
    /** 本次调用最终业务错误码；无业务响应（HTTP/网络/解析/准备失败）时为 null。设计：2026-10-13 华昇错误分类设计 §4.1。 */
    private final Integer rawErrorCode;
    /** 66 安全校验拒绝的受控原因分类；仅匹配官方固定提示，未匹配为 null。 */
    private final HuashengSecurityReason securityReason;
    /** 供应商诊断编号；仅接收无控制字符且不超过128字符的合法编号，不替换平台 traceId。 */
    private final String supplierTraceId;
    /** 只承载封闭枚举，旧调用者缺省为空，不保存异常或自由文本。设计：2026-10-13 华昇错误分类设计 §11.2。 */
    private final FailureReason failureReason;
    private final HuashengCauseKind causeKind;
    /** 已可信解析的协议数字卡型，保序且保留重复；不携带卡值。设计：2026-10-29-huasheng-seven-card-delivery-design.md §6。 */
    private final List<Integer> cardTypes;

    public HuashengStepFact(
            Endpoint endpoint,
            StepResult resultClass,
            String outOrderSn,
            String orderSn,
            int num,
            String totalPriceRaw,
            Long totalPriceMinorUnits,
            Status status,
            RefundStatus refundStatus,
            IsTake isTake,
            byte[] protectedAssetPayload,
            List<AttemptObservation> attempts
    ) {
        this(endpoint, resultClass, outOrderSn, orderSn, num, totalPriceRaw, totalPriceMinorUnits,
                status, refundStatus, isTake, protectedAssetPayload, attempts, null, null, null);
    }

    public HuashengStepFact(
            Endpoint endpoint,
            StepResult resultClass,
            String outOrderSn,
            String orderSn,
            int num,
            String totalPriceRaw,
            Long totalPriceMinorUnits,
            Status status,
            RefundStatus refundStatus,
            IsTake isTake,
            byte[] protectedAssetPayload,
            List<AttemptObservation> attempts,
            Integer rawErrorCode,
            HuashengSecurityReason securityReason,
            String supplierTraceId
    ) {
        this(endpoint, resultClass, outOrderSn, orderSn, num, totalPriceRaw, totalPriceMinorUnits,
                status, refundStatus, isTake, protectedAssetPayload, attempts, rawErrorCode, securityReason,
                supplierTraceId, null, null);
    }

    /**
     * 带安全诊断的步骤事实入口；不改变旧构造与业务判据，诊断不得持有原始异常或卡值。
     * 设计：docs/superpowers/specs/2026-10-13-huasheng-error-classification-and-failure-closure-design.md#112-步骤事实与安全投影。
     */
    public HuashengStepFact(
            Endpoint endpoint, StepResult resultClass, String outOrderSn, String orderSn, int num,
            String totalPriceRaw, Long totalPriceMinorUnits, Status status, RefundStatus refundStatus,
            IsTake isTake, byte[] protectedAssetPayload, List<AttemptObservation> attempts,
            Integer rawErrorCode, HuashengSecurityReason securityReason, String supplierTraceId,
            FailureReason failureReason, HuashengCauseKind causeKind
    ) {
        this(endpoint, resultClass, outOrderSn, orderSn, num, totalPriceRaw, totalPriceMinorUnits,
                status, refundStatus, isTake, protectedAssetPayload, attempts, rawErrorCode, securityReason,
                supplierTraceId, failureReason, causeKind, List.of());
    }

    /** 完整诊断入口；旧构造不推测卡型，数字列表防御复制。设计同 §6。 */
    public HuashengStepFact(
            Endpoint endpoint, StepResult resultClass, String outOrderSn, String orderSn, int num,
            String totalPriceRaw, Long totalPriceMinorUnits, Status status, RefundStatus refundStatus,
            IsTake isTake, byte[] protectedAssetPayload, List<AttemptObservation> attempts,
            Integer rawErrorCode, HuashengSecurityReason securityReason, String supplierTraceId,
            FailureReason failureReason, HuashengCauseKind causeKind, List<Integer> cardTypes
    ) {
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint is required");
        this.resultClass = Objects.requireNonNull(resultClass, "resultClass is required");
        this.outOrderSn = Objects.requireNonNull(outOrderSn, "outOrderSn is required");
        this.orderSn = orderSn;
        this.num = num;
        this.totalPriceRaw = totalPriceRaw;
        this.totalPriceMinorUnits = totalPriceMinorUnits;
        this.status = status;
        this.refundStatus = refundStatus == null ? RefundStatus.ABSENT : refundStatus;
        this.isTake = isTake == null ? IsTake.ABSENT : isTake;
        this.protectedAssetPayload = protectedAssetPayload == null ? null : protectedAssetPayload.clone();
        this.attempts = attempts == null ? List.of() : List.copyOf(attempts);
        if (rawErrorCode != null && rawErrorCode == 0) {
            throw new IllegalArgumentException("rawErrorCode不允许为0");
        }
        this.rawErrorCode = rawErrorCode;
        this.securityReason = securityReason;
        this.supplierTraceId = supplierTraceId == null || supplierTraceId.isEmpty() ? null : supplierTraceId;
        this.failureReason = failureReason;
        this.causeKind = causeKind;
        this.cardTypes = cardTypes == null ? List.of() : List.copyOf(cardTypes);
    }

    public Endpoint endpoint() { return endpoint; }
    public StepResult resultClass() { return resultClass; }
    public String outOrderSn() { return outOrderSn; }
    public String orderSn() { return orderSn; }
    public int num() { return num; }
    public String totalPriceRaw() { return totalPriceRaw; }
    public Long totalPriceMinorUnits() { return totalPriceMinorUnits; }
    public Status status() { return status; }
    public RefundStatus refundStatus() { return refundStatus; }
    public IsTake isTake() { return isTake; }
    public byte[] protectedAssetPayload() { return protectedAssetPayload == null ? null : protectedAssetPayload.clone(); }
    public List<AttemptObservation> attempts() { return attempts; }
    public Integer rawErrorCode() { return rawErrorCode; }
    public HuashengSecurityReason securityReason() { return securityReason; }
    public String supplierTraceId() { return supplierTraceId; }
    public FailureReason failureReason() { return failureReason; }
    public HuashengCauseKind causeKind() { return causeKind; }
    public List<Integer> cardTypes() { return cardTypes; }

    @Override
    public String toString() {
        return "HuashengStepFact[endpoint=" + endpoint + ", result=" + resultClass + ", outOrderSn=" + outOrderSn + "]";
    }
}
