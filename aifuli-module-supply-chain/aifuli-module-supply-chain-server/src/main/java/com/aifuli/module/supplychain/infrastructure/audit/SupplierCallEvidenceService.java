package com.aifuli.module.supplychain.infrastructure.audit;

import com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/** 逐次外呼的独立审计事务，见 docs/superpowers/specs/2026-11-29-supplier-route-call-evidence-design.md 第 3 节。 */
@Service
public class SupplierCallEvidenceService {

    private enum Direction { REQUEST, RESPONSE }

    private static final int PURGE_BATCH_SIZE = 500;
    private static final ZoneId DATABASE_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String PAYLOAD_STATUS_DESCRIPTION = "AVAILABLE：可读取；EMPTY：空正文；ABSENT：没有正文；"
            + "EXPIRED：已过期；OVER_LIMIT：超限；DEADLINE：读取超时；READ_FAILED：读取失败。";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate auditTransaction;
    private final EnvelopeCryptoPort crypto;
    private final int maxPayloadBytes;
    private final Duration retention;

    public SupplierCallEvidenceService(@Qualifier("supplyChainDataSource") DataSource dataSource,
            @Qualifier("supplyChainTransactionManager") PlatformTransactionManager transactionManager,
            EnvelopeCryptoPort crypto,
            @Value("${aifuli.supply-chain.call-evidence.max-payload-bytes:1048576}") int maxPayloadBytes,
            @Value("${aifuli.supply-chain.call-evidence.retention-days:30}") int retentionDays) {
        if (maxPayloadBytes <= 0 || retentionDays <= 0) {
            throw new IllegalArgumentException("Call evidence budget and retention must be positive");
        }
        this.jdbc = new JdbcTemplate(dataSource);
        this.auditTransaction = new TransactionTemplate(transactionManager);
        this.auditTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.crypto = crypto;
        this.maxPayloadBytes = maxPayloadBytes;
        this.retention = Duration.ofDays(retentionDays);
    }

    /** 调用方必须等待准备事务提交后才能实际发送。 */
    public Call prepareOperation(String operationNo, String action, String traceId, Body request) {
        Call call = jdbc.queryForObject("""
                SELECT b.order_id, b.b_order_no, b.supplier_id, b.connector_version_id
                FROM sc_fulfillment_operation o JOIN sc_b_order b ON b.id = o.b_order_id
                WHERE o.operation_no = ?
                """, (row, index) -> new Call(UUID.randomUUID().toString(), "order:" + row.getLong("order_id"),
                row.getLong("order_id"), row.getString("b_order_no"), operationNo, row.getLong("supplier_id"),
                row.getLong("connector_version_id"), action, traceId, LocalDateTime.now(DATABASE_ZONE)), operationNo);
        prepare(call, request);
        return call;
    }

    /** 调用方必须等待准备事务提交后才能实际发送。 */
    public void prepare(Call call, Body request) {
        auditTransaction.executeWithoutResult(transaction -> {
            jdbc.update("""
                    INSERT INTO sc_supplier_call_evidence
                        (call_id, authorization_scope, order_id, attempt_ref, operation_ref, supplier_id,
                         connector_version_id, action, trace_id, started_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, call.id(), call.scope(), call.orderId(), call.attemptRef(), call.operationRef(),
                    call.supplierId(), call.connectorVersionId(), call.action(), call.traceId(), call.startedAt());
            savePayload(call, Direction.REQUEST, request, call.startedAt());
        });
    }

    /** 首个提交的终态与响应原子保存；调用方应将补写异常与供应商结果独立处理。 */
    public void complete(Call call, long elapsedMs, Integer httpStatus, String resultCode, Body response) {
        complete(call, LocalDateTime.now(DATABASE_ZONE), elapsedMs, httpStatus, resultCode, response);
    }

    /** 审计终态失败独立告警，不能改变已经得到的供应商结果。 */
    public void recordTerminal(Call call, long startedNanos, Integer httpStatus, String result, Body response) {
        if (call == null) return;
        try {
            complete(call, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos),
                    httpStatus, result, response);
        } catch (RuntimeException failure) {
            org.slf4j.LoggerFactory.getLogger(SupplierCallEvidenceService.class).error(
                    "[供应商外呼审计][终态保存失败] callId={}, errorType={}", call.id(), failure.getClass().getSimpleName());
        }
    }

    /** 首个提交的终态与响应原子保存；调用方应将补写异常与供应商结果独立处理。 */
    public void complete(Call call, LocalDateTime finishedAt, long elapsedMs, Integer httpStatus,
            String resultCode, Body response) {
        auditTransaction.executeWithoutResult(transaction -> {
            int updated = jdbc.update("""
                    UPDATE sc_supplier_call_evidence
                    SET finished_at = ?, elapsed_ms = ?, http_status = ?, result_code = ?
                    WHERE call_id = ? AND authorization_scope = ? AND finished_at IS NULL
                    """, finishedAt, elapsedMs, httpStatus, resultCode, call.id(), call.scope());
            if (updated == 1) {
                savePayload(call, Direction.RESPONSE, response, finishedAt);
            }
        });
    }

    /** 按到期时间逐批清除密文，保留调用及原文状态。 */
    public int purgeExpired(LocalDateTime cutoff, int batchSize) {
        return jdbc.update("""
                UPDATE sc_supplier_call_payload
                SET payload_status = 'EXPIRED', ciphertext = NULL, key_version = NULL, expires_at = NULL
                WHERE expires_at <= ?
                ORDER BY expires_at, call_id, direction LIMIT ?
                """, cutoff, batchSize);
    }

    /** 每轮仅清理一批，数据库时间与载荷到期时间使用同一时区。 */
    @Scheduled(fixedDelayString = "${aifuli.supply-chain.call-evidence.cleanup-interval:PT1M}")
    public void purgeExpiredBatch() {
        LocalDateTime databaseNow = jdbc.queryForObject("SELECT CURRENT_TIMESTAMP(3)", LocalDateTime.class);
        purgeExpired(databaseNow, PURGE_BATCH_SIZE);
    }

    /** 按订单批量读取路由可见的调用元数据。查询不读取密文。 */
    public List<CallSummary> listForOrder(long orderId) {
        return jdbc.query("""
                SELECT c.call_id, c.attempt_ref, c.action, c.started_at, c.elapsed_ms, c.http_status, c.result_code,
                       CASE WHEN req.expires_at <= CURRENT_TIMESTAMP(3) THEN 'EXPIRED' ELSE req.payload_status END request_status,
                       CASE WHEN res.expires_at <= CURRENT_TIMESTAMP(3) THEN 'EXPIRED' ELSE res.payload_status END response_status
                FROM sc_supplier_call_evidence c
                LEFT JOIN sc_supplier_call_payload req ON req.call_id = c.call_id AND req.direction = 'REQUEST'
                LEFT JOIN sc_supplier_call_payload res ON res.call_id = c.call_id AND res.direction = 'RESPONSE'
                WHERE c.order_id = ?
                ORDER BY c.started_at, c.call_id
                """, (row, index) -> new CallSummary(row.getString("call_id"), row.getString("attempt_ref"),
                row.getString("action"), row.getObject("started_at", LocalDateTime.class),
                row.getObject("elapsed_ms", Long.class), row.getObject("http_status", Integer.class),
                row.getString("result_code"), row.getString("request_status"), row.getString("response_status")), orderId);
    }

    @Schema(description = "单次真实供应商外呼的摘要，不含请求或响应原文")
    public record CallSummary(
            @Schema(description = "外呼唯一编号；与当前中台订单号共同作为原文接口的路径参数") String callId,
            @Schema(description = "该调用所属的供应商子单号，不是原文接口的 orderNo") String attemptRef,
            @Schema(description = "供应商外呼动作，取值因适配器而异", example = "PLACE") String action,
            @Schema(description = "调用开始时间，Unix 毫秒时间戳", type = "integer", format = "int64") LocalDateTime startedAt,
            @Schema(description = "耗时，单位为毫秒；终态未记录时为空", nullable = true) Long elapsedMs,
            @Schema(description = "实际收到的 HTTP 状态码；未记录时为空", nullable = true) Integer httpStatus,
            @Schema(description = "外呼结果分类；未记录终态时为空。RECEIVED 表示收到响应，不代表供应商履约成功", nullable = true)
            String resultCode,
            @Schema(description = "请求原文状态；未记录该侧时为空。" + PAYLOAD_STATUS_DESCRIPTION, nullable = true) String requestStatus,
            @Schema(description = "响应原文状态；未记录该侧时为空。" + PAYLOAD_STATUS_DESCRIPTION, nullable = true) String responseStatus) {
    }

    /** 仅在订单授权完成后调用。到期载荷即使尚未清理也不可读取。 */
    public List<PayloadView> readPayload(long orderId, String callId) {
        return jdbc.query("""
                SELECT p.direction, p.media_type, p.charset_name, p.key_version, p.ciphertext,
                       CASE WHEN p.expires_at <= CURRENT_TIMESTAMP(3) THEN 'EXPIRED' ELSE p.payload_status END status
                FROM sc_supplier_call_evidence c JOIN sc_supplier_call_payload p ON p.call_id = c.call_id
                WHERE c.order_id = ? AND c.call_id = ? AND c.authorization_scope = ?
                ORDER BY p.direction
                """, (row, index) -> {
            String direction = row.getString("direction");
            String status = row.getString("status");
            byte[] bytes = "AVAILABLE".equals(status)
                    ? crypto.decrypt(row.getBytes("ciphertext"), row.getString("key_version"),
                            (callId + "|order:" + orderId + "|" + direction).getBytes(StandardCharsets.UTF_8)) : null;
            return new PayloadView(direction, status, row.getString("media_type"), row.getString("charset_name"), bytes);
        }, orderId, callId, "order:" + orderId);
    }

    /** bytes 在 JSON 中编码为 Base64，保留非文本和原始编码。 */
    @Schema(description = "单次外呼的一个方向的载荷，仅在授权查询原文时返回")
    public record PayloadView(
            @Schema(description = "载荷方向：REQUEST 为请求，RESPONSE 为响应", allowableValues = {"REQUEST", "RESPONSE"}) String direction,
            @Schema(description = "本次查询时的原文状态。" + PAYLOAD_STATUS_DESCRIPTION,
                    allowableValues = {"AVAILABLE", "EMPTY", "ABSENT", "EXPIRED", "OVER_LIMIT", "DEADLINE", "READ_FAILED"}) String status,
            @Schema(description = "正文媒体类型；未记录时为空", example = "text/plain", nullable = true) String mediaType,
            @Schema(description = "正文字符集，用于将 Base64 解码后的字节转换为文本；未记录时为空", example = "UTF-8", nullable = true)
            String charset,
            @Schema(description = "Base64 编码的原始字节，仅 AVAILABLE 时有值；不是 JSON 对象",
                    type = "string", format = "byte", nullable = true, example = "ZGVtby1yZXF1ZXN0") byte[] bytes) {
    }

    private void savePayload(Call call, Direction direction, Body body, LocalDateTime capturedAt) {
        byte[] bytes = body == null ? null : body.bytes();
        String status = body != null && body.unavailableReason() != null ? body.unavailableReason()
                : bytes == null ? "ABSENT" : bytes.length == 0 ? "EMPTY"
                : bytes.length > maxPayloadBytes ? "OVER_LIMIT" : "AVAILABLE";
        EnvelopeCryptoPort.EncryptedPayload encrypted = !"AVAILABLE".equals(status) ? null
                : crypto.encrypt(bytes, (call.id() + "|" + call.scope() + "|" + direction.name())
                        .getBytes(StandardCharsets.UTF_8));
        jdbc.update("""
                INSERT INTO sc_supplier_call_payload
                    (call_id, direction, payload_status, media_type, charset_name, original_size_bytes,
                     key_version, ciphertext, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, call.id(), direction.name(), status,
                body == null ? null : body.mediaType(), body == null ? null : body.charset(),
                bytes == null ? null : bytes.length, encrypted == null ? null : encrypted.keyVersion(),
                encrypted == null ? null : encrypted.ciphertext(), encrypted == null ? null : capturedAt.plus(retention));
    }

    public record Call(String id, String scope, long orderId, String attemptRef, String operationRef,
                       Long supplierId, Long connectorVersionId, String action, String traceId, LocalDateTime startedAt) {
    }

    public record Body(byte[] bytes, String mediaType, String charset, String unavailableReason) {
        public Body(byte[] bytes, String mediaType, String charset) {
            this(bytes, mediaType, charset, null);
        }
    }
}
