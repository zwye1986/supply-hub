package com.aifuli.module.supplychain.tradecore.catalog.application;

import com.aifuli.framework.common.util.monitor.TracerUtils;
import com.aifuli.module.supplychain.infrastructure.ledger.LocalLedgerIntentCollector;
import com.aifuli.module.supplychain.infrastructure.outbox.CatalogRefreshMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

/**
 * 真实定价／选品写事务的刷新意图入口，只记录来源，不锁已有LST、不同步发布商业目录。
 * 请求仅在最外层领域写完成后由事务所有者flush，与价格、状态一同提交或回滚。
 * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#3-生产请求与最外层事务收尾。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BuyerSelectionCatalogRefreshRequestService {
    private final LocalLedgerIntentCollector collector;

    /** 来源主键及版本必须来自当前事务真实插入的分销价格版本，不接受外部价格或最终可用性。 */
    public void pricingChanged(String buyerProductCode, Long pricingVersionId, Integer versionNo,
                               Long operatorId, LocalDateTime occurredAt) {
        log.debug("记录目录价格刷新 buyerProductCode={} sourceId={} sourceVersion={} operatorId={}",
                buyerProductCode, pricingVersionId, versionNo, operatorId);
        record(new CatalogRefreshMessage(buyerProductCode, CatalogRefreshMessage.SourceType.BUYER_PRICING,
                Objects.requireNonNull(pricingVersionId, "真实定价版本主键不能为空").toString(),
                Objects.requireNonNull(versionNo, "真实定价版本号不能为空").longValue(),
                CatalogRefreshMessage.Cause.PRICING_CHANGED, operatorId), occurredAt);
    }

    /** 来源版本必须为真实BPD状态写后值，创建／复活／移除使用同一封闭协议。 */
    public void selectionChanged(String buyerProductCode, Long version, Long operatorId, LocalDateTime occurredAt) {
        log.debug("记录目录选品刷新 buyerProductCode={} sourceVersion={} operatorId={}", buyerProductCode, version, operatorId);
        record(new CatalogRefreshMessage(buyerProductCode, CatalogRefreshMessage.SourceType.BUYER_PRODUCT,
                buyerProductCode, Objects.requireNonNull(version, "真实BPD写后版本不能为空"),
                CatalogRefreshMessage.Cause.SELECTION_CHANGED, operatorId), occurredAt);
    }

    private void record(CatalogRefreshMessage message, LocalDateTime occurredAt) {
        String traceId = TracerUtils.getTraceId();
        if (traceId == null || traceId.isBlank()) traceId = "catalog-" + UUID.randomUUID();
        collector.recordOutboxIntent(new LocalLedgerIntentCollector.OutboxIntent(message.aggregateType(),
                message.sourceIdentity(), message.sourceVersion(), CatalogRefreshMessage.EVENT_TYPE,
                CatalogRefreshMessage.TARGET_TYPE, CatalogRefreshMessage.TARGET, CatalogRefreshMessage.PAYLOAD_VERSION,
                CatalogRefreshMessage.PROTOCOL, message.toJson(), traceId, Objects.requireNonNull(occurredAt, "请求发生时间不能为空")));
    }

    /** join只记录；真实代理创建的新事务才允许收尾，不以线程活动状态猜测所有者。 */
    public void finishIfTransactionOwner() {
        if (TransactionAspectSupport.currentTransactionStatus().isNewTransaction()) {
            collector.flushIfPresentAtTransactionEnd();
        }
    }
}
