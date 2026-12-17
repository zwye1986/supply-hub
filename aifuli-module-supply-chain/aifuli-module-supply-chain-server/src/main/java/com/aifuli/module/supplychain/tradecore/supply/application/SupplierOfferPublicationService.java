package com.aifuli.module.supplychain.tradecore.supply.application;

import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;

import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import com.aifuli.module.supplychain.infrastructure.security.AdapterTypeAllowList;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimer;
import com.aifuli.module.supplychain.supplieradapter.metadata.AdapterMetadata;
import com.aifuli.module.supplychain.supplieradapter.metadata.AdapterMetadataRegistry;
import com.aifuli.module.supplychain.supplieradapter.metadata.Capability;
import com.aifuli.module.supplychain.supplieradapter.metadata.CardshopOrderV1Metadata;
import com.aifuli.module.supplychain.supplieradapter.metadata.ClosedJsonSchemaValidator;
import com.aifuli.module.supplychain.supplieradapter.metadata.CompletionMode;
import com.aifuli.module.supplychain.supplieradapter.metadata.CreateIdempotencyMode;
import com.aifuli.module.supplychain.supplieradapter.metadata.ExecutionProfileDefaults;
import com.aifuli.module.supplychain.supplieradapter.metadata.PartialDeliveryMode;
import com.aifuli.module.supplychain.supplieradapter.metadata.ResultMultiplicity;
import com.aifuli.module.supplychain.supplieradapter.metadata.UnknownResultPolicy;
import com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityDO;
import com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.domain.FulfillmentType;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductSellabilityService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductSupplyShelfService;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuPricingMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuPricingBatchLock;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.PricingDependencyChangedEvent;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.InventorySourceDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierExternalSkuBindingDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.InventorySourceMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.CredentialSetMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferPriceMode;
import java.util.Objects;
import java.util.List;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierExternalSkuBindingMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.ConnectorVersionStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.CredentialStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.InventorySourceStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferFulfillmentScore;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplierStatus;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Import;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.time.LocalDateTime;

import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.OFFER_CAPABILITY_MISSING;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.OFFER_SAVE_NOT_READY;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SUPPLIER_NO_PUBLISHED_CONNECTOR;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SUPPLIER_OFFER_EXTERNAL_SKU_CONFLICT;

/**
 * 在调用方的事务中冻结可执行履约版本；存量技术协调另起事务，不改变商业条款或 SKU 上下架。
 * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#52-履约版本与历史冻结。
 */
@Service
@Slf4j
@RequiredArgsConstructor
@Import(SupplierOfferMaterializationTimerHandler.class)
public class SupplierOfferPublicationService {

    private final SupplyChainDatabaseClock databaseClock;
    private final PersistentTimer timer;
    @jakarta.annotation.Resource private ProductSupplyShelfService shelfService;
    @jakarta.annotation.Resource private PlatformSkuMapper skuMapper;
    @jakarta.annotation.Resource private PlatformSkuPricingMapper pricingMapper;
    @jakarta.annotation.Resource private ConnectorCredentialBindingValidator credentialBindingValidator;

    private static final String TRANSACTION_MANAGER = "supplyChainTransactionManager";
    private static final String OUTBOX_TARGET = "supply-availability-recalculation";
    /** 远程按需库存来源类型（c3 自动开通/复用与发布校验共用，消除散落字面量，AGENTS.md §7）。 */
    private static final String SOURCE_TYPE_REMOTE_ON_DEMAND = "REMOTE_ON_DEMAND";
    /** 当前商业模型默认数量步长：1表示不设阶梯，仍受最小/最大数量限制。 */
    private static final long DEFAULT_QUANTITY_STEP = 1L;
    /** 自动生成完整执行快照的稳定原因，不代表运营再次发布商业报价。 */
    private static final String AUTO_MATERIALIZATION_REASON = "COMMERCIAL_AUTO_MATERIALIZATION";

    private final SupplierMapper supplierMapper;
    private final SupplierConnectorMapper connectorMapper;
    private final SupplierConnectorVersionMapper connectorVersionMapper;
    private final SupplierConnectorCapabilityMapper capabilityMapper;
    private final InventorySourceMapper inventorySourceMapper;
    private final SupplierOfferMapper offerMapper;
    private final SupplierOfferVersionMapper offerVersionMapper;
    private final SupplierExternalSkuBindingMapper externalSkuBindingMapper;
    private final AdapterMetadataRegistry metadataRegistry;
    private final ClosedJsonSchemaValidator schemaValidator;
    private final BusinessNoGenerator businessNoGenerator;
    private final OutboxEventRepository outboxRepository;
    private final ObjectMapper objectMapper;
    private final ProductSellabilityService productSellabilityService;
    private final ApplicationEventPublisher eventPublisher;
    /** 商业保存、技术快照发布与执行共用 adapterType 白名单。 */
    private final AdapterTypeAllowList adapterTypeAllowList;
    private final CredentialSetMapper credentialSetMapper;

    /**
     * 技术端新增库存也先锁供应商；草稿来源尚不可履约，后续启用时再同步重算。
     * 见 docs/superpowers/specs/2026-10-11-supplier-offer-lifecycle-design.md#34-闭环四同步重算的锁顺序与并发事务规范。
     */
    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public String createRemoteOnDemandInventory(CreateInventorySourceCommand command) {
        SupplierLifecycleTransactions.requireReadCommitted();
        SupplierDO supplier = requireActiveSupplier(command.supplierCode());
        PlatformSkuDO sku = requireActiveSku(command.platformSkuCode());
        LocalDateTime now = now();
        InventorySourceDO source = InventorySourceDO.builder()
                .sourceNo(businessNoGenerator.next("INV_")).supplierId(supplier.getId())
                .platformSkuId(sku.getId()).sourceType(SOURCE_TYPE_REMOTE_ON_DEMAND)
                .externalSourceCode(command.externalSourceCode()).ownerType("SUPPLIER")
                .status(InventorySourceStatus.DRAFT.getCode()).version(0L)
                .createdBy(command.operatorId()).createdAt(now)
                .updatedBy(command.operatorId()).updatedAt(now).build();
        inventorySourceMapper.insert(source);
        return source.getSourceNo();
    }

    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void activateInventorySource(String sourceNo, long expectedVersion, Long operatorId) {
        SupplierLifecycleTransactions.requireReadCommitted();
        InventorySourceDO probe = inventorySourceMapper.selectByNo(sourceNo);
        if (probe == null || supplierMapper.selectByIdForUpdate(probe.getSupplierId()) == null) {
            throw new IllegalStateException("Inventory source supplier is missing");
        }
        var offers = offerMapper.selectPublishedBySupplier(probe.getSupplierId());
        var skuIds = offers.stream().map(SupplierOfferDO::getPlatformSkuId).distinct().sorted().toList();
        shelfService.lockSkus(skuIds);
        InventorySourceDO source = inventorySourceMapper.selectByNoForUpdate(sourceNo);
        if (source == null || !Objects.equals(source.getSupplierId(), probe.getSupplierId())
                || source.getStatus() != InventorySourceStatus.DRAFT.getCode()
                || source.getVersion() != expectedVersion) {
            throw new IllegalStateException("Inventory source is not an expected draft");
        }
        source.setStatus(InventorySourceStatus.ACTIVE.getCode());
        source.setUpdatedBy(operatorId);
        source.setUpdatedAt(now());
        if (inventorySourceMapper.updateById(source) != 1) {
            throw new IllegalStateException("Inventory source activation lost optimistic lock");
        }
        requestMaterialization(source.getSupplierId(), "inventory:" + sourceNo + ":" + source.getVersion(), operatorId);
        notifyPricing(skuIds);
    }

    /**
     * 遗留技术端身份创建只生成未生效关系，不能借技术发布激活商业条款。
     * 管理端新增/改价必须走合作保存入口即时生效；本入口不改SKU销售意图。
     * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#53-旧合作状态与旧接口。
     */
    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public String createOffer(CreateOfferCommand command) {
        SupplierLifecycleTransactions.requireReadCommitted();
        SupplierDO supplier = requireActiveSupplier(command.supplierCode());
        PlatformSkuDO sku = requireActiveSku(command.platformSkuCode());
        LocalDateTime now = now();
        SupplierOfferDO offer = SupplierOfferDO.builder()
                .offerNo(businessNoGenerator.next("OFR_")).offerCode(command.offerCode())
                .supplierId(supplier.getId()).platformSkuId(sku.getId())
                .stabilityScore(OfferFulfillmentScore.DEFAULT)
                .timelinessScore(OfferFulfillmentScore.DEFAULT)
                .status(OfferStatus.SUSPENDED.getCode()).version(0L)
                .createdBy(command.operatorId()).createdAt(now)
                .updatedBy(command.operatorId()).updatedAt(now).build();
        offerMapper.insert(offer);
        return offer.getOfferNo();
    }

    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public PublishResult publish(PublishOfferCommand command) {
        SupplierLifecycleTransactions.requireReadCommitted();
        validateCommercialTerms(command);
        SupplierOfferDO probe = offerMapper.selectByNo(command.offerNo());
        if (probe == null) {
            throw new IllegalStateException("Supplier offer is missing");
        }
        SupplierDO supplier = supplierMapper.selectByIdForUpdate(probe.getSupplierId());
        if (supplier == null || supplier.getStatus() != SupplierStatus.ACTIVE.getCode()) {
            throw new IllegalStateException("Offer supplier is not active");
        }
        shelfService.lockSkus(List.of(probe.getPlatformSkuId()));
        LockedConnector locked = lockConnector(supplier, command.connectorVersionId());
        SupplierOfferDO offer = offerMapper.selectByNoForUpdate(command.offerNo());
        if (offer == null || !Objects.equals(offer.getSupplierId(), supplier.getId())
                || offer.getVersion() != command.expectedOfferVersion()
                || offer.getStatus() == OfferStatus.RETIRED.getCode()) {
            throw new IllegalStateException("Supplier offer is not publishable at the expected version");
        }
        PlatformSkuDO sku = skuMapper.selectById(offer.getPlatformSkuId());
        if (sku == null || offer.getStatus() != OfferStatus.PUBLISHED.getCode()) {
            throw new IllegalStateException("请先使用合作保存生效商业条款，技术发布不能激活历史草稿");
        }
        SupplierOfferVersionDO current = offer.getCurrentVersionId() == null ? null
                : offerVersionMapper.selectById(offer.getCurrentVersionId());
        var terms = SupplierOfferEligibilityService.commercialTerms(offer, current, now());
        if (terms == null) {
            throw new IllegalStateException("请先使用合作保存生效商业条款，技术发布不能创建当前商业事实");
        }
        // NULL历史权威是原真实版本而非遗留身份草稿；连生效窗口也不得被技术刷新改写或延长。
        // 新修订的商业期限独立于执行快照，仍允许技术端管理其执行窗口。
        // 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#51-当前商业事实的唯一来源。
        if (!Objects.equals(terms.unitPriceCents(), command.supplierSettlementUnitPrice())
                || !Objects.equals(terms.externalSkuCode(), command.externalSkuCode())
                || !Objects.equals(terms.minQuantity(), command.minQuantity())
                || !Objects.equals(SupplierOfferEligibilityService.executionMaxQuantity(
                        terms.maxQuantity(), locked.connector().getAdapterType()), command.maxQuantity())
                || !Objects.equals(terms.quantityStep(), command.quantityStep())
                || (offer.getCommercialRevision() == null && (!Objects.equals(current.getValidFrom(), command.validFrom())
                || !Objects.equals(current.getValidTo(), command.validTo())))) {
            throw new IllegalArgumentException("技术发布不能覆盖当前商业条款，请使用合作保存入口");
        }
        InventorySourceDO source = inventorySourceMapper.selectByNoForUpdate(command.inventorySourceNo());
        PublishResult result = publishLocked(command, offer, supplier, sku, locked, source, false);
        notifyPricing(List.of(offer.getPlatformSkuId()));
        return result;
    }

    /**
     * 调用者已按供应商→全批SKU→凭据集→连接器/版本/能力→Offer→库存顺序完成当前读。
     * 本方法只冻结新履约版本，不反向取锁、不递归物化或重算；批量定价由最外层统一通知。
     * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#8-事务并发与所有权。
     */
    private PublishResult publishLocked(PublishOfferCommand command, SupplierOfferDO offer, SupplierDO supplier,
                                        PlatformSkuDO sku, LockedConnector locked, InventorySourceDO source,
                                        boolean commercialSave) {
        validateCommercialTerms(command);
        SupplierConnectorDO connector = locked.connector();
        SupplierConnectorVersionDO connectorVersion = locked.version();
        if (source == null || source.getStatus() == null || source.getStatus() != InventorySourceStatus.ACTIVE.getCode()
                || !Objects.equals(source.getSupplierId(), offer.getSupplierId())
                || !Objects.equals(source.getPlatformSkuId(), offer.getPlatformSkuId())
                || !SOURCE_TYPE_REMOTE_ON_DEMAND.equals(source.getSourceType())) {
            throw new IllegalStateException("Offer inventory source is not an active matching remote source");
        }
        Capability capability = Capability.valueOf(command.primaryCapabilityCode());
        if (!SupplierOfferEligibilityService.executionCapabilitiesEnabled(sku.getFulfillmentType(), capability.name(),
                command.completionMode(), command.unknownResultPolicy(), locked.capabilities())) {
            throw exception(OFFER_CAPABILITY_MISSING, supplier.getSupplierCode(), capability.name());
        }
        AdapterMetadata metadata = metadataRegistry.require(connector.getAdapterType());
        // 手工发布和自动物化在同一写入边界封闭卡管画像，不能只依赖默认值。
        // 设计见 docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#61-元数据和冻结执行参数。
        if (metadata instanceof CardshopOrderV1Metadata) {
            // 发布与执行票据共用同一编码契约；带.等非法编码不得进入供给版本，避免首次执行在领取前失败。
            if (command.externalSkuCode() == null || !command.externalSkuCode().matches(
                    CardshopOrderV1Metadata.EXTERNAL_SKU_CODE_PATTERN)) {
                String reason = "卡管商品编码必须符合执行票据字符集与长度[A-Za-z0-9_-]{1,32}";
                if (commercialSave) throw exception(OFFER_SAVE_NOT_READY, sku.getSkuCode(), reason);
                throw new IllegalArgumentException(reason);
            }
            ExecutionProfileDefaults profile = metadata.defaultExecutionProfile();
            if (command.minQuantity() != 1 || command.maxQuantity() != 1 || command.quantityStep() != 1
                    || capability != Capability.ISSUE_ASSET
                    || !profile.completionMode().code().equals(command.completionMode())
                    || !profile.createIdempotencyMode().code().equals(command.createIdempotencyMode())
                    || !profile.unknownResultPolicy().code().equals(command.unknownResultPolicy())
                    || !profile.partialDeliveryMode().code().equals(command.partialDeliveryMode())
                    || !profile.resultMultiplicity().code().equals(command.resultMultiplicity())) {
                throw new IllegalArgumentException("卡管供给仅允许单张资产与封闭查单画像");
            }
        }
        int schemaVersion = metadata.offerSchemaVersion();
        JsonNode config = parse(command.fulfillmentConfigJson());
        schemaValidator.validate(metadata.offerSchemaResource(), config);
        metadata.validateOfferConfig(schemaVersion, config);
        String normalizedConfig = normalize(config);

        SupplierOfferVersionDO latest = offerVersionMapper.selectLatest(offer.getId());
        int versionNo = latest == null ? 1 : latest.getVersionNo() + 1;
        LocalDateTime now = now();
        SupplierOfferVersionDO version = SupplierOfferVersionDO.builder()
                .offerId(offer.getId()).versionNo(versionNo).externalSkuCode(command.externalSkuCode())
                .commercialRevision(offer.getCommercialRevision())
                .supplierSettlementUnitPrice(command.supplierSettlementUnitPrice()).currency("CNY")
                .connectorVersionId(connectorVersion.getId()).inventorySourceId(source.getId())
                .minQuantity(command.minQuantity()).maxQuantity(command.maxQuantity())
                .quantityStep(command.quantityStep()).primaryCapabilityCode(capability.name())
                .completionMode(command.completionMode())
                .createIdempotencyMode(command.createIdempotencyMode())
                .unknownResultPolicy(command.unknownResultPolicy())
                .partialDeliveryMode(command.partialDeliveryMode())
                .resultMultiplicity(command.resultMultiplicity())
                .fulfillmentConfigSchemaVersion(schemaVersion)
                .fulfillmentConfigJson(normalizedConfig).validFrom(command.validFrom())
                .validTo(command.validTo()).publishReason(command.publishReason())
                .publishedBy(command.operatorId()).publishedAt(now).createdAt(now).build();
        offerVersionMapper.insert(version);
        upsertExternalSkuBinding(offer, version, connector, now, commercialSave);

        long nextAggregateVersion = offer.getVersion() + 1;
        int updated = offerMapper.update(null, new LambdaUpdateWrapper<SupplierOfferDO>()
                .eq(SupplierOfferDO::getId, offer.getId())
                .eq(SupplierOfferDO::getVersion, offer.getVersion())
                .set(SupplierOfferDO::getCurrentVersionId, version.getId())
                .set(SupplierOfferDO::getStatus, OfferStatus.PUBLISHED.getCode())
                .set(SupplierOfferDO::getUpdatedBy, command.operatorId())
                .set(SupplierOfferDO::getUpdatedAt, now)
                .set(SupplierOfferDO::getVersion, nextAggregateVersion));
        if (updated != 1) {
            throw new IllegalStateException("Offer publication lost optimistic lock");
        }
        outboxRepository.appendLocal("SUPPLIER_OFFER", offer.getOfferNo(), nextAggregateVersion,
                "SUPPLIER_OFFER_PUBLISHED", OUTBOX_TARGET,
                new OfferPublishedPayload(offer.getOfferNo(), version.getId(), versionNo,
                        offer.getPlatformSkuId(), offer.getSupplierId()),
                command.traceId(), command.correlationId(), command.causationId(), now);
        return new PublishResult(offer.getOfferNo(), version.getId(), versionNo, nextAggregateVersion);
    }

    /**
     * 旧单货源上架/发布变更接口仅保留迁移拒绝，不写SKU状态、商业条款或执行版本。
     * 商业保存已在原事务准备完整执行快照，不得借此绕过准入。
     * 设计见 {@code docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#53-旧合作状态与旧接口}。
     */
    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public PublishResult listOnShelf(ListOnShelfCommand command) {
        SupplierLifecycleTransactions.requireReadCommitted();
        throw new IllegalArgumentException("单货源上架/发布变更已停用，请使用合作保存或SKU上下架入口");
    }

    /**
     * 与存量技术变更原子登记任务；商业保存不依赖该任务。
     * changeKey须包含真实变更身份及修订，任务只携带定位信息，消费时重读当前事实。
     * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#52-履约版本与历史冻结。
     */
    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void requestMaterialization(Long supplierId, String changeKey, Long operatorId) {
        SupplierLifecycleTransactions.requireReadCommitted();
        for (SupplierOfferDO offer : offerMapper.selectPublishedBySupplier(supplierId)) {
            scheduleMaterialization(offer, changeKey + ":" + offer.getOfferNo(), operatorId);
        }
    }

    private void scheduleMaterialization(SupplierOfferDO offer, String changeKey, Long operatorId) {
        var payload = objectMapper.createObjectNode().put("supplierId", offer.getSupplierId())
                .put("offerNo", offer.getOfferNo()).put("operatorId", operatorId);
        String origin = com.aifuli.framework.common.util.monitor.TracerUtils.getTraceId();
        if (origin != null && !origin.isBlank()) payload.put("originTraceId", origin);
        timer.scheduleOnce(SupplierOfferMaterializationTimerHandler.TASK_TYPE, changeKey, payload,
                databaseClock.toInstant(now()));
    }

    /** 后台独立事务持供应商及全批SKU锁后准备技术依赖；损坏引用明确失败并交由Timer重试。 */
    private LockedConnector prepareMaterialization(SupplierDO supplier) {
        SupplierConnectorDO connector = connectorMapper.selectPublishedBySupplier(supplier.getId());
        if (connector == null || connector.getCurrentVersionId() == null) return null;
        SupplierConnectorVersionDO version = connectorVersionMapper.selectById(connector.getCurrentVersionId());
        if (version == null || !Objects.equals(version.getConnectorId(), connector.getId())
                || !Objects.equals(connector.getSupplierId(), supplier.getId())) {
            throw new IllegalStateException("Published connector reference is corrupted");
        }
        if (!Objects.equals(connector.getStatus(), SupplierOfferEligibilityService.CONNECTOR_ACTIVE)
                || !Objects.equals(version.getStatus(), ConnectorVersionStatus.PUBLISHED.getCode())
                || !adapterTypeAllowList.isAllowed(connector.getAdapterType())) return null;
        return lockConnector(supplier, null);
    }

    /** 合作保存已锁供应商及全部目标 SKU；同批只锁一次共同的技术配置。 */
    LockedConnector lockConnectorForCommercialSave(SupplierDO supplier, String skuCode) {
        if (!Objects.equals(supplier.getStatus(), SupplierStatus.ACTIVE.getCode())) {
            throw exception(OFFER_SAVE_NOT_READY, skuCode, "请先启用供应商");
        }
        return lockConnector(supplier, null, skuCode);
    }

    /** 在商业保存事务内准备真实快照；不另开事务、调度补版本任务或先行重算价格。 */
    void materializeCommercialSave(SupplierOfferDO offer, SupplierDO supplier, PlatformSkuDO sku,
                                   LockedConnector locked, Long operatorId) {
        materializePrepared(offer, supplier, sku, locked, operatorId, true);
    }

    /**
     * 在预先取得的真实技术锁内物化当前商业修订。不会递归触发定价/平台状态联动，也不改历史版本。
     * 即使SKU已下架也可以准备技术快照，但恢复配置不会自动上架它。
     */
    private void materializePrepared(SupplierOfferDO offer, SupplierDO supplier, PlatformSkuDO sku,
                                     LockedConnector locked, Long operatorId, boolean commercialSave) {
        SupplierOfferVersionDO current = offer.getCurrentVersionId() == null ? null : offerVersionMapper.selectById(offer.getCurrentVersionId());
        var terms = SupplierOfferEligibilityService.commercialTerms(offer, current, now());
        if (sku == null) throw new IllegalStateException("Offer SKU is missing");
        if (offer.getCommercialRevision() == null || terms == null || locked == null
                || !Objects.equals(supplier.getStatus(), SupplierStatus.ACTIVE.getCode())) {
            if (commercialSave) throw new IllegalStateException("Validated commercial offer is not materializable");
            return;
        }
        Capability capability = derivePrimaryCapability(sku.getFulfillmentType());
        String adapterType = locked.connector().getAdapterType();
        AdapterMetadata metadata = metadataRegistry.require(adapterType);
        ExecutionProfileDefaults profile = metadata.defaultExecutionProfile();
        if (!SupplierOfferEligibilityService.executionCapabilitiesEnabled(sku.getFulfillmentType(), capability.name(),
                profile.completionMode().code(), profile.unknownResultPolicy().code(), locked.capabilities())) {
            if (commercialSave) {
                throw exception(OFFER_SAVE_NOT_READY, sku.getSkuCode(),
                        "请在履约技术配置中启用匹配的履约能力（含所需查单或回调能力）并重新发布连接器");
            }
            throw exception(OFFER_CAPABILITY_MISSING, supplier.getSupplierCode(), capability.name());
        }
        long executionMaxQuantity = SupplierOfferEligibilityService.executionMaxQuantity(terms.maxQuantity(), adapterType);
        if (commercialSave && executionMaxQuantity < terms.minQuantity()) {
            throw exception(OFFER_SAVE_NOT_READY, sku.getSkuCode(), "最低起购量超过履约上限，请调整数量");
        }
        String sourceNo = ensureActiveRemoteInventory(offer, operatorId);
        InventorySourceDO source = inventorySourceMapper.selectByNoForUpdate(sourceNo);
        if (current != null && SupplierOfferEligibilityService.matchesCurrentCommercial(offer, current, adapterType)
                && Objects.equals(current.getConnectorVersionId(), locked.version().getId())
                && Objects.equals(current.getInventorySourceId(), source.getId())
                && Objects.equals(current.getPrimaryCapabilityCode(), capability.name())
                && Objects.equals(current.getCompletionMode(), profile.completionMode().code())
                && Objects.equals(current.getCreateIdempotencyMode(), profile.createIdempotencyMode().code())
                && Objects.equals(current.getUnknownResultPolicy(), profile.unknownResultPolicy().code())
                && Objects.equals(current.getPartialDeliveryMode(), profile.partialDeliveryMode().code())
                && Objects.equals(current.getResultMultiplicity(), profile.resultMultiplicity().code())
                && Objects.equals(current.getFulfillmentConfigSchemaVersion(), metadata.offerSchemaVersion())
                && Objects.equals(parse(current.getFulfillmentConfigJson()), parse(profile.fulfillmentConfigJson()))
                && current.getValidFrom() != null && !current.getValidFrom().isAfter(now())
                && (current.getValidTo() == null || current.getValidTo().isAfter(now()))) return;
        String traceId = com.aifuli.framework.common.util.monitor.TracerUtils.getTraceId();
        if (traceId == null || traceId.isBlank()) traceId = "admin-" + java.util.UUID.randomUUID();
        publishLocked(new PublishOfferCommand(offer.getOfferNo(), offer.getVersion(), terms.externalSkuCode(), terms.unitPriceCents(),
                locked.version().getId(), sourceNo, terms.minQuantity(),
                executionMaxQuantity,
                terms.quantityStep(), capability.name(),
                profile.completionMode().code(), profile.createIdempotencyMode().code(), profile.unknownResultPolicy().code(),
                profile.partialDeliveryMode().code(), profile.resultMultiplicity().code(), profile.fulfillmentConfigJson(),
                now(), null, AUTO_MATERIALIZATION_REASON, operatorId, traceId, null, null),
                offer, supplier, sku, locked, source, commercialSave);
    }

    /**
     * 可靠任务的独立事务入口：按锁后最新商业事实准备完整快照，不写SKU状态、不回滚已提交的报价。
     * 同供应商串行化与一致快照复用使迟到、重复及租约重领幂等；旧NULL合作和移除关系不被启用。
     * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#8-事务并发与所有权。
     */
    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void materializeOffer(Long supplierId, String offerNo, Long operatorId) {
        SupplierLifecycleTransactions.requireReadCommitted();
        SupplierDO supplier = supplierMapper.selectByIdForUpdate(supplierId);
        if (supplier == null || !Objects.equals(supplier.getStatus(), SupplierStatus.ACTIVE.getCode())) return;
        SupplierOfferDO probe = offerMapper.selectByNo(offerNo);
        if (probe == null || !Objects.equals(probe.getSupplierId(), supplierId)) {
            throw new IllegalStateException("Materialization offer does not belong to supplier");
        }
        if (!Objects.equals(probe.getStatus(), OfferStatus.PUBLISHED.getCode())
                || probe.getCommercialRevision() == null || !OfferPriceMode.FIXED.name().equals(probe.getPriceMode())) return;
        shelfService.lockSkus(List.of(probe.getPlatformSkuId()));
        LockedConnector locked = prepareMaterialization(supplier);
        if (locked == null) throw new IllegalStateException("Offer execution connector is not ready");
        SupplierOfferDO offer = offerMapper.selectByNoForUpdate(offerNo);
        materializePrepared(offer, supplier, skuMapper.selectById(offer.getPlatformSkuId()), locked, operatorId, false);
        notifyPricing(List.of(offer.getPlatformSkuId()));
    }

    /**
     * 技术条件修复后由真实管理操作人同步恢复当前执行快照；保留死信与商业事实，不创建订单。
     * 供应商互斥后核对版本，再复用原物化锁序；执行版本、定价和恢复审计在同一事务提交。
     * 见 docs/superpowers/specs/2026-11-12-supply-materialization-recovery-design.md#2-恢复入口。
     */
    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public MaterializationRecoveryResult rematerialize(String offerNo, long expectedOfferVersion,
                                                       Long operatorId, String reason, String traceId) {
        SupplierLifecycleTransactions.requireReadCommitted();
        if (operatorId == null || operatorId <= 0) {
            throw new IllegalArgumentException("恢复物化需要真实管理操作人");
        }
        SupplierOfferDO located = offerMapper.selectByNo(offerNo);
        if (located == null) throw new IllegalArgumentException("供应商报价不存在");
        SupplierDO supplier = supplierMapper.selectByIdForUpdate(located.getSupplierId());
        SupplierOfferDO current = offerMapper.selectByNo(offerNo);
        if (supplier == null || !Objects.equals(supplier.getStatus(), SupplierStatus.ACTIVE.getCode())
                || current.getVersion() != expectedOfferVersion
                || !Objects.equals(current.getStatus(), OfferStatus.PUBLISHED.getCode())
                || current.getCommercialRevision() == null || !OfferPriceMode.FIXED.name().equals(current.getPriceMode())) {
            throw new IllegalStateException("当前报价不满足恢复条件或版本已变化，请重新查询");
        }
        // 当前事务已由本入口建立RC；内部复用不会绕过事务，也不提前锁Offer造成技术依赖反序。
        materializeOffer(supplier.getId(), offerNo, operatorId);
        SupplierOfferDO recovered = offerMapper.selectByNo(offerNo);
        if (recovered.getCurrentVersionId() == null) {
            throw new IllegalStateException("物化未生成当前履约版本");
        }
        outboxRepository.appendLocal("SUPPLIER_OFFER", offerNo, recovered.getVersion(),
                "SUPPLIER_OFFER_MATERIALIZATION_RECOVERED", OUTBOX_TARGET,
                new MaterializationRecoveryPayload(offerNo, recovered.getCurrentVersionId(),
                        expectedOfferVersion, recovered.getVersion(), operatorId, reason),
                traceId, null, null, now());
        return new MaterializationRecoveryResult(offerNo, recovered.getCurrentVersionId(), recovered.getVersion());
    }

    private void notifyPricing(java.util.Collection<Long> skuIds) {
        PlatformSkuPricingBatchLock.lockOrCreateByIds(pricingMapper, skuIds, now());
        skuIds.stream().sorted().forEach(id -> eventPublisher.publishEvent(new PricingDependencyChangedEvent(id)));
    }

    /**
     * c3 库存自动开通/复用（§2 不变量 8）：同供应商 + 同 SKU 已有 ACTIVE 的 {@code REMOTE_ON_DEMAND} 来源则复用，
     * 否则在当前供应商锁内直接新建 ACTIVE 来源；来源创建与 Offer 发布整体回滚，避免多次上架堆积来源。
     * 见 {@code docs/superpowers/specs/2026-10-11-supplier-offer-lifecycle-design.md#34-闭环四同步重算的锁顺序与并发事务规范}。
     */
    private String ensureActiveRemoteInventory(SupplierOfferDO offer, Long operatorId) {
        InventorySourceDO existing = inventorySourceMapper.selectActiveBySupplierSkuAndTypeForUpdate(
                offer.getSupplierId(), offer.getPlatformSkuId(), SOURCE_TYPE_REMOTE_ON_DEMAND);
        if (existing != null) {
            return existing.getSourceNo();
        }
        LocalDateTime now = now();
        InventorySourceDO source = InventorySourceDO.builder()
                .sourceNo(businessNoGenerator.next("INV_"))
                .supplierId(offer.getSupplierId())
                .platformSkuId(offer.getPlatformSkuId())
                .sourceType(SOURCE_TYPE_REMOTE_ON_DEMAND)
                .externalSourceCode(offer.getExternalSkuCode())
                .ownerType("SUPPLIER")
                .status(InventorySourceStatus.ACTIVE.getCode()).version(0L)
                .createdBy(operatorId).createdAt(now)
                .updatedBy(operatorId).updatedAt(now).build();
        inventorySourceMapper.insert(source);
        return source.getSourceNo();
    }

    private void upsertExternalSkuBinding(SupplierOfferDO offer, SupplierOfferVersionDO version,
                                          SupplierConnectorDO connector, LocalDateTime now, boolean commercialSave) {
        SupplierExternalSkuBindingDO conflict = externalSkuBindingMapper.selectByConnectorAndExternalSku(
                connector.getId(), version.getExternalSkuCode());
        if (conflict != null && !conflict.getOfferId().equals(offer.getId())) {
            // 身份唯一键约束商业占用；断连改码后旧技术绑定可能滞后，不能因此阻塞合法编码转移。
            // NULL历史身份的未发布草稿不构成释放依据；绑定回收与新执行版本同事务，旧订单版本不变。
            // 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#52-履约版本与历史冻结。
            SupplierOfferDO previousOffer = offerMapper.selectById(conflict.getOfferId());
            if (previousOffer == null || !Objects.equals(previousOffer.getSupplierId(), offer.getSupplierId())) {
                throw new IllegalStateException("External SKU binding owner is missing or mismatched");
            }
            assertBindingVersionOwner(conflict);
            boolean released = Objects.equals(previousOffer.getStatus(), OfferStatus.RETIRED.getCode())
                    || (previousOffer.getCommercialRevision() != null
                    && !Objects.equals(previousOffer.getExternalSkuCode(), version.getExternalSkuCode()));
            if (!released) {
                if (commercialSave) {
                    throw exception(SUPPLIER_OFFER_EXTERNAL_SKU_CONFLICT, version.getExternalSkuCode(),
                            "合作商品「" + previousOffer.getOfferNo() + "」");
                }
                throw new IllegalStateException("External SKU is already bound to another offer");
            }
            if (externalSkuBindingMapper.deleteById(conflict.getId()) != 1) {
                throw new IllegalStateException("Released external SKU binding changed during publication");
            }
        }
        SupplierExternalSkuBindingDO binding = externalSkuBindingMapper.selectByOfferIdForUpdate(offer.getId());
        if (binding == null) {
            externalSkuBindingMapper.insert(SupplierExternalSkuBindingDO.builder()
                    .connectorId(connector.getId()).externalSkuCode(version.getExternalSkuCode())
                    .offerId(offer.getId()).offerVersionId(version.getId())
                    .version(0L).updatedAt(now).build());
            return;
        }
        assertBindingVersionOwner(binding);
        binding.setConnectorId(connector.getId());
        binding.setExternalSkuCode(version.getExternalSkuCode());
        binding.setOfferVersionId(version.getId());
        binding.setUpdatedAt(now);
        if (externalSkuBindingMapper.updateById(binding) != 1) {
            throw new IllegalStateException("External SKU binding update lost optimistic lock");
        }
    }

    private void assertBindingVersionOwner(SupplierExternalSkuBindingDO binding) {
        var boundVersion = offerVersionMapper.selectById(binding.getOfferVersionId());
        if (boundVersion == null || !Objects.equals(boundVersion.getOfferId(), binding.getOfferId())) {
            throw new IllegalStateException("External SKU binding version is missing or ownership mismatched");
        }
    }

    /** 先定位凭据集，再按固定顺序锁后重读与核对全部发布依赖。设计见上述设计§3.4。 */
    private LockedConnector lockConnector(SupplierDO supplier, Long requestedVersionId) {
        return lockConnector(supplier, requestedVersionId, null);
    }

    private LockedConnector lockConnector(SupplierDO supplier, Long requestedVersionId, String commercialSkuCode) {
        SupplierConnectorVersionDO requested = requestedVersionId == null ? null
                : connectorVersionMapper.selectById(requestedVersionId);
        SupplierConnectorDO located = requestedVersionId == null ? connectorMapper.selectPublishedBySupplier(supplier.getId())
                : requested == null ? null : connectorMapper.selectById(requested.getConnectorId());
        if (located == null || located.getCurrentVersionId() == null) {
            if (commercialSkuCode != null) {
                throw exception(OFFER_SAVE_NOT_READY, commercialSkuCode, "请先在履约技术配置中发布有效连接器");
            }
            throw exception(SUPPLIER_NO_PUBLISHED_CONNECTOR, supplier.getSupplierCode());
        }
        Long versionId = requestedVersionId == null ? located.getCurrentVersionId() : requestedVersionId;
        SupplierConnectorVersionDO versionProbe = requestedVersionId == null
                ? connectorVersionMapper.selectById(versionId) : requested;
        if (versionProbe == null) {
            if (commercialSkuCode != null) throw new IllegalStateException("Published connector version is missing");
            throw exception(SUPPLIER_NO_PUBLISHED_CONNECTOR, supplier.getSupplierCode());
        }
        Long credentialSetId = versionProbe.getCredentialSetId();
        if (credentialSetId != null) {
            var credentialSet = credentialSetMapper.selectByIdForUpdate(credentialSetId);
            if (credentialSet == null || (commercialSkuCode != null
                    && !Objects.equals(credentialSet.getSupplierId(), supplier.getId()))) {
                throw new IllegalStateException("Connector credential set is missing or ownership mismatched");
            }
            if (commercialSkuCode != null && !Objects.equals(credentialSet.getStatus(), CredentialStatus.ACTIVE.getCode())) {
                throw exception(OFFER_SAVE_NOT_READY, commercialSkuCode, "请启用凭据集并重新发布连接器");
            }
        }
        SupplierConnectorDO connector = connectorMapper.selectByIdForUpdate(located.getId());
        SupplierConnectorVersionDO version = connectorVersionMapper.selectByIdForUpdate(versionId);
        if (connector == null || version == null
                || !Objects.equals(connector.getSupplierId(), supplier.getId())
                || !Objects.equals(version.getConnectorId(), connector.getId())
                || !Objects.equals(version.getId(), connector.getCurrentVersionId())
                || !Objects.equals(version.getCredentialSetId(), credentialSetId)) {
            if (commercialSkuCode != null) throw new IllegalStateException("Published connector reference is corrupted");
            throw exception(SUPPLIER_NO_PUBLISHED_CONNECTOR, supplier.getSupplierCode());
        }
        if (!Objects.equals(connector.getStatus(), SupplierOfferEligibilityService.CONNECTOR_ACTIVE)
                || !Objects.equals(version.getStatus(), ConnectorVersionStatus.PUBLISHED.getCode())) {
            if (commercialSkuCode != null) {
                throw exception(OFFER_SAVE_NOT_READY, commercialSkuCode, "请先在履约技术配置中发布有效连接器");
            }
            throw exception(SUPPLIER_NO_PUBLISHED_CONNECTOR, supplier.getSupplierCode());
        }
        if (!adapterTypeAllowList.isAllowed(connector.getAdapterType())) {
            if (commercialSkuCode != null) {
                throw exception(OFFER_SAVE_NOT_READY, commercialSkuCode, "连接器适配器未在白名单启用，请联系管理员");
            }
            throw exception(SUPPLIER_NO_PUBLISHED_CONNECTOR, supplier.getSupplierCode());
        }
        if (commercialSkuCode != null) {
            credentialBindingValidator.verify(metadataRegistry.require(connector.getAdapterType()), supplier.getId(), version, true);
        }
        List<SupplierConnectorCapabilityDO> capabilities = capabilityMapper.selectByConnectorVersionIdForUpdate(versionId);
        return new LockedConnector(connector, version, capabilities);
    }

    private static void requireFixedMode(SupplierOfferDO offer) {
        if (offer.getPriceMode() != null && !OfferPriceMode.FIXED.name().equals(offer.getPriceMode())) {
            throw new IllegalArgumentException("Phase one publication only supports FIXED price mode");
        }
    }

    private static void requireFixedDraft(SupplierOfferDO offer) {
        requireFixedMode(offer);
        if (!OfferPriceMode.FIXED.name().equals(offer.getPriceMode()) || offer.getDraftUnitPrice() == null
                || offer.getDraftUnitPrice() <= 0 || offer.getExternalSkuCode() == null || offer.getExternalSkuCode().isBlank()
                || offer.getDraftMinQuantity() == null || offer.getDraftMinQuantity() <= 0
                || offer.getDraftMaxQuantity() == null || offer.getDraftMaxQuantity() < offer.getDraftMinQuantity()) {
            throw new IllegalArgumentException("FIXED draft price, external SKU and quantity are required for publication");
        }
    }

    record LockedConnector(SupplierConnectorDO connector, SupplierConnectorVersionDO version,
                                    List<SupplierConnectorCapabilityDO> capabilities) { }

    /**
     * fulfillmentType→primaryCapability 单一映射（B1 上架即发布自动选定主能力，与
     * {@link #requireCapabilityMatchesSku} 共用，消除双份漂移）。设计见
     * {@code docs/superpowers/specs/2026-10-03-supplier-offer-publication-admin-design.md#9-测试}：
     * DIRECT_RECHARGE→CREATE_RECHARGE；VOUCHER_CODE/CARD_CODE_SECRET/VOUCHER_URL→ISSUE_ASSET；
     * ACCOUNT_BOUND_BENEFIT→BIND_BENEFIT；未知类型由 {@link FulfillmentType#fromCode} 抛
     * IllegalArgumentException。
     */
    public static Capability derivePrimaryCapability(String fulfillmentTypeCode) {
        return switch (FulfillmentType.fromCode(fulfillmentTypeCode)) {
            case DIRECT_RECHARGE -> Capability.CREATE_RECHARGE;
            case VOUCHER_CODE, CARD_CODE_SECRET, VOUCHER_URL -> Capability.ISSUE_ASSET;
            case ACCOUNT_BOUND_BENEFIT -> Capability.BIND_BENEFIT;
        };
    }

    private static void validateCommercialTerms(PublishOfferCommand command) {
        if (command.supplierSettlementUnitPrice() < 0 || command.minQuantity() <= 0
                || command.maxQuantity() < command.minQuantity() || command.quantityStep() <= 0
                || command.validFrom() == null
                || (command.validTo() != null && !command.validTo().isAfter(command.validFrom()))) {
            throw new IllegalArgumentException("Offer commercial terms or execution profile is invalid");
        }
        // 执行画像五维度取封闭枚举校验：枚举即前后端允许值的单一来源（T1 GET 暴露给前端下拉），消除漂移。
        CompletionMode.fromCode(command.completionMode());
        CreateIdempotencyMode createIdempotencyMode = CreateIdempotencyMode.fromCode(command.createIdempotencyMode());
        UnknownResultPolicy unknownResultPolicy = UnknownResultPolicy.fromCode(command.unknownResultPolicy());
        PartialDeliveryMode.fromCode(command.partialDeliveryMode());
        ResultMultiplicity.fromCode(command.resultMultiplicity());
        if (unknownResultPolicy == UnknownResultPolicy.REPLAY_SAME_KEY
                && createIdempotencyMode != CreateIdempotencyMode.REPLAYABLE_RESULT) {
            throw new IllegalArgumentException("REPLAY_SAME_KEY requires REPLAYABLE_RESULT");
        }
    }

    private SupplierDO requireActiveSupplier(String supplierCode) {
        SupplierDO supplier = supplierMapper.selectByCodeForUpdate(supplierCode);
        if (supplier == null || supplier.getStatus() != SupplierStatus.ACTIVE.getCode()
                || !"STANDARD_SUPPLIER".equals(supplier.getSupplierType())) {
            throw new IllegalArgumentException("Active standard supplier does not exist: " + supplierCode);
        }
        return supplier;
    }

    private PlatformSkuDO requireActiveSku(String skuCode) {
        return productSellabilityService.requireSellableByCode(skuCode).sku();
    }

    private JsonNode parse(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("Fulfillment config is invalid JSON", exception);
        }
    }

    private String normalize(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("Fulfillment config cannot be normalized", exception);
        }
    }

    private LocalDateTime now() {
        return databaseClock.now();
    }

    public record CreateInventorySourceCommand(String supplierCode, String platformSkuCode,
                                               String externalSourceCode, Long operatorId) {
    }

    public record CreateOfferCommand(String supplierCode, String platformSkuCode,
                                     String offerCode, Long operatorId) {
    }

    public record PublishOfferCommand(String offerNo, long expectedOfferVersion,
                                      String externalSkuCode, long supplierSettlementUnitPrice,
                                      Long connectorVersionId, String inventorySourceNo,
                                      long minQuantity, long maxQuantity, long quantityStep,
                                      String primaryCapabilityCode, String completionMode,
                                      String createIdempotencyMode, String unknownResultPolicy,
                                      String partialDeliveryMode, String resultMultiplicity,
                                      String fulfillmentConfigJson,
                                      LocalDateTime validFrom, LocalDateTime validTo,
                                      String publishReason, Long operatorId, String traceId,
                                      String correlationId, String causationId) {
    }

    public record PublishResult(String offerNo, Long offerVersionId,
                                int offerVersionNo, long aggregateVersion) {
    }

    public record MaterializationRecoveryResult(String offerNo, Long offerVersionId, long aggregateVersion) { }

    public record MaterializationRecoveryPayload(String offerNo, Long offerVersionId,
                                                  long previousOfferVersion, long offerVersion,
                                                  Long operatorId, String reason) { }

    /**
     * 旧接口兼容入参；保留反序列化形状但执行时明确拒绝，不再承载商业发布。
     * 设计见 {@code docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#53-旧合作状态与旧接口}。
     */
    public record ListOnShelfCommand(String supplierCode, String offerNo, LocalDateTime validTo,
                                     Long operatorId, String traceId, String correlationId,
                                     String causationId) {
    }

    public record OfferPublishedPayload(String offerNo, Long offerVersionId, int offerVersionNo,
                                        Long platformSkuId, Long supplierId) {
    }
}
