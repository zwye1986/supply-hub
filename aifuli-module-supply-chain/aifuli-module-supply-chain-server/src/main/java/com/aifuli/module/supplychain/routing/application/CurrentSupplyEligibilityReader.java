package com.aifuli.module.supplychain.routing.application;

import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.border.fulfillment.domain.OperationExecutorPort;
import com.aifuli.module.supplychain.supplieradapter.metadata.*;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierOfferPublicationService;
import com.aifuli.module.supplychain.routing.domain.RoutingInput;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProductStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProjectStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerStatus;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.catalog.domain.ListingAvailability;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.PricingStatus;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.supply.domain.ConnectorVersionStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.InventorySourceStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

/**
 * 当前本地供给的独立只读视图；不加入目录写事务的旧 RR、不取行锁、不调用供应商。
 * <p>当前检查点交付主体／价格／项目、供货引用与配置／能力／注册核验，完整正向供给仍失败关闭，
 * 不可用于声称 AUTO 已可发布。设计见
 * docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#51-reader-分步实现与失败关闭检查点。</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CurrentSupplyEligibilityReader {
    private static final String TRANSACTION_MANAGER = "supplyChainTransactionManager";
    private static final String CURRENCY_CNY = "CNY";
    private static final long STANDARD_QUANTITY = 1L;
    private static final long MAX_EVALUATION_INTERVAL_SECONDS = 30L;
    private static final String REMOTE_ON_DEMAND = "REMOTE_ON_DEMAND";
    /** sc_supplier_connector.status的启用值；连接器身份无独立状态枚举，不借用供应商状态。 */
    private static final short CONNECTOR_ENABLED = 10;

    private final BuyerMapper buyers;
    private final PlatformSkuMapper skus;
    private final PlatformSpuMapper spus;
    private final BrandMapper brands;
    private final ProductCategoryMapper categories;
    private final ProductTypeMapper types;
    private final BuyerProductMapper products;
    private final BuyerSkuPricingMapper prices;
    private final BuyerSkuPricingVersionMapper priceVersions;
    private final ProjectListingMapper listings;
    private final BuyerProjectMapper projects;
    private final SupplierRoutingApplicationService routing;
    private final SupplierOfferMapper offers;
    private final SupplierOfferVersionMapper offerVersions;
    private final SupplierConnectorMapper connectors;
    private final SupplierConnectorVersionMapper connectorVersions;
    private final InventorySourceMapper inventorySources;
    private final SupplierConnectorCapabilityMapper capabilityMapper;
    private final AdapterMetadataRegistry metadataRegistry;
    private final ClosedJsonSchemaValidator schemaValidator;
    private final OperationExecutorPort executor;
    private final SupplyChainDatabaseClock clock;
    private final ObjectMapper json;

    /**
     * 每次经独立 Spring 代理建立新 RR，basis 只保留真实引用，不包含凭据／供应商配置。
     * 仅捕获封闭业务缺条件，完整性错误向上抛出，不能把损坏降级为 UNKNOWN。
     * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#51-reader-分步实现与失败关闭检查点。
     */
    @Transactional(transactionManager = TRANSACTION_MANAGER, propagation = Propagation.REQUIRES_NEW,
            readOnly = true, isolation = Isolation.REPEATABLE_READ, rollbackFor = Exception.class)
    public Evaluation evaluate(Long buyerId, Long platformSkuId) {
        log.debug("当前供给新视图评估 buyerId={} platformSkuId={}", buyerId, platformSkuId);
        if (buyerId == null || platformSkuId == null) {
            throw new IllegalArgumentException("Supply evaluation buyer and SKU are required");
        }
        LocalDateTime now = clock.now();
        ObjectNode basis = json.createObjectNode().put("buyerId", buyerId).put("platformSkuId", platformSkuId);
        BuyerDO buyer = buyers.selectById(buyerId);
        PlatformSkuDO sku = skus.selectById(platformSkuId);
        if (buyer == null || sku == null) {
            throw new IllegalArgumentException("Supply evaluation buyer or SKU does not exist");
        }
        basis.put("buyerVersion", buyer.getVersion()).put("skuVersion", sku.getVersion());
        if (!active(buyer.getStatus(), BuyerStatus.ACTIVE.getCode())) {
            return result(ListingAvailability.UNAVAILABLE, Reason.BUYER_NOT_ACTIVE, basis, now);
        }
        PlatformSpuDO spu = requireReference(spus.selectById(sku.getSpuId()), "SPU");
        BrandDO brand = requireReference(brands.selectById(spu.getBrandId()), "brand");
        ProductCategoryDO category = requireReference(categories.selectById(spu.getPrimaryCategoryId()), "category");
        ProductTypeDO type = requireReference(types.selectByCode(spu.getProductType()), "product type");
        basis.put("spuId", spu.getId()).put("spuVersion", spu.getVersion())
                .put("brandId", brand.getId()).put("brandVersion", brand.getVersion())
                .put("categoryId", category.getId()).put("categoryVersion", category.getVersion())
                .put("productTypeId", type.getId()).put("productTypeVersion", type.getVersion());
        if (!active(sku.getStatus(), CatalogEntityStatus.ACTIVE.getCode())
                || !active(spu.getStatus(), CatalogEntityStatus.ACTIVE.getCode())
                || !active(brand.getStatus(), CatalogEntityStatus.ACTIVE.getCode())
                || !active(category.getStatus(), CatalogEntityStatus.ACTIVE.getCode())
                || !active(type.getStatus(), CatalogEntityStatus.ACTIVE.getCode())) {
            return result(ListingAvailability.UNAVAILABLE, Reason.PRODUCT_NOT_ACTIVE, basis, now);
        }
        BuyerProductDO product = products.selectByBuyerAndSku(buyerId, platformSkuId);
        if (product == null) return result(ListingAvailability.UNAVAILABLE, Reason.NO_BUYER_PRODUCT, basis, now);
        if (!Objects.equals(product.getBuyerId(), buyerId) || !Objects.equals(product.getPlatformSkuId(), platformSkuId)) {
            throw new IllegalStateException("Buyer product references another buyer or SKU");
        }
        basis.put("buyerProductId", product.getId()).put("buyerProductVersion", product.getVersion());
        if (!active(product.getStatus(), BuyerProductStatus.ACTIVE.getCode())) {
            return result(ListingAvailability.UNAVAILABLE, Reason.BUYER_PRODUCT_NOT_ACTIVE, basis, now);
        }
        BuyerSkuPricingDO price = prices.selectByBuyerProductId(product.getId());
        if (price == null) return result(ListingAvailability.UNAVAILABLE, Reason.UNPRICED, basis, now);
        if (!Objects.equals(price.getBuyerProductId(), product.getId())) {
            throw new IllegalStateException("Buyer pricing identity references another buyer product");
        }
        basis.put("buyerPricingId", price.getId()).put("buyerPricingVersion", price.getVersion());
        if (price.getCurrentVersionId() == null) {
            return result(ListingAvailability.UNAVAILABLE, Reason.UNPRICED, basis, now);
        }
        BuyerSkuPricingVersionDO source = requireReference(priceVersions.selectById(price.getCurrentVersionId()),
                "pricing version");
        if (!Objects.equals(source.getPricingId(), price.getId())) {
            throw new IllegalStateException("Current pricing version references another pricing identity");
        }
        basis.put("sourceBuyerPricingVersionId", source.getId());
        if (!PricingStatus.READY.name().equals(price.getPricingStatus())
                || !PricingStatus.READY.name().equals(source.getPricingStatus())) {
            return result(ListingAvailability.UNAVAILABLE, Reason.PRICING_NOT_READY, basis, now);
        }
        if (source.getDistributionPriceCents() == null || source.getDistributionPriceCents() < 0
                || !CURRENCY_CNY.equals(source.getCurrency())) {
            throw new IllegalStateException("READY pricing version has invalid amount or currency");
        }
        List<BuyerProjectDO> activeProjects = new ArrayList<>();
        for (ProjectListingDO listing : listings.selectAvailableByBuyerProductId(product.getId())) {
            if (!Objects.equals(listing.getBuyerProductId(), product.getId())) {
                throw new IllegalStateException("Available project listing references another buyer product");
            }
            BuyerProjectDO project = requireReference(projects.selectById(listing.getProjectId()), "project");
            if (!Objects.equals(project.getBuyerId(), buyerId)) {
                throw new IllegalStateException("Available project references another buyer");
            }
            if (active(project.getStatus(), BuyerProjectStatus.ACTIVE.getCode())) activeProjects.add(project);
        }
        activeProjects.sort(Comparator.comparing(BuyerProjectDO::getId));
        var projectBasis = basis.putArray("projects");
        List<Long> projectIds = activeProjects.isEmpty() ? java.util.Collections.singletonList(null)
                : activeProjects.stream().map(BuyerProjectDO::getId).distinct().toList();
        String firstReason = null;
        ListingAvailability negativeAvailability = ListingAvailability.UNAVAILABLE;
        for (Long projectId : projectIds) {
            ObjectNode entry = projectBasis.addObject();
            if (projectId == null) entry.putNull("projectId"); else entry.put("projectId", projectId);
            try {
                var snapshot = routing.route(new RoutingInput(buyerId, projectId, platformSkuId, sku.getFulfillmentType(),
                        STANDARD_QUANTITY, now, Map.of()));
                var readiness = verifySupplyReferences(snapshot, platformSkuId, sku.getFulfillmentType(), now);
                var selected = snapshot.decision().selectedCandidate();
                if (selected != null && readiness.get(selected.supplierId()) != null) {
                    var unavailable = readiness.get(selected.supplierId());
                    entry.put("reasonCode", unavailable.name());
                    if (firstReason == null) firstReason = unavailable.name();
                    if (unavailable != Reason.EXECUTION_CAPABILITY_NOT_READY) negativeAvailability = ListingAvailability.UNKNOWN;
                    continue;
                }
                // TODO 冻结凭据／执行身份、路由业务结果聚合和最小有效边界未完成，不得伪装AVAILABLE。
                // docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#51-reader-分步实现与失败关闭检查点
                // docs/superpowers/plans/2026-10-08-bc-01-automatic-catalog-publication.md#5-task-2真实供给读取与商业发布规则
                throw new UnsupportedOperationException("Current supply positive qualification is not implemented");
            } catch (SupplyQualificationUnavailableException absence) {
                entry.put("reasonCode", absence.reason().name());
                if (firstReason == null) firstReason = absence.reason().name();
                negativeAvailability = ListingAvailability.UNKNOWN;
            }
        }
        return result(negativeAvailability, firstReason, basis, now);
    }

    /**
     * 原route会过滤业务不适用报价；reader须额外核每条发布引用，不能把缺行／异归属当空供给。
     * 按真实候选顺序普通读，不重选供应商、不取锁，重复当前有效供给必须技术失败。
     * 引用完整后追加配置／能力／代码注册核验；不代表冻结凭据和最小期限已经就绪。
     * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#52-正向供货引用完整性子步。
     */
    private Map<Long, Reason> verifySupplyReferences(SupplierRoutingApplicationService.RoutingSnapshot snapshot,
                                        Long skuId, String fulfillmentType, LocalDateTime now) {
        Map<Long, Reason> readiness = new HashMap<>();
        for (var candidate : snapshot.decision().orderedCandidates()) {
            int effectiveOffers = 0;
            List<SupplyConfiguration> configurations = new ArrayList<>();
            for (SupplierOfferDO offer : offers.selectPublishedBySupplierAndSku(candidate.supplierId(), skuId)) {
                if (!Objects.equals(offer.getSupplierId(), candidate.supplierId())
                        || !Objects.equals(offer.getPlatformSkuId(), skuId)) {
                    throw new IllegalStateException("Current supply offer ownership is invalid");
                }
                Long versionId = requireReference(offer.getCurrentVersionId(), "current offer version");
                SupplierOfferVersionDO version = requireReference(offerVersions.selectById(versionId), "offer version");
                if (!Objects.equals(version.getOfferId(), offer.getId())) {
                    throw new IllegalStateException("Current supply offer version ownership is invalid");
                }
                verifyCommercialStructure(version);
                SupplierConnectorVersionDO connectorVersion = requireReference(connectorVersions.selectById(
                        requireReference(version.getConnectorVersionId(), "connector version ID")), "connector version");
                SupplierConnectorDO connector = requireReference(connectors.selectById(
                        requireReference(connectorVersion.getConnectorId(), "connector identity ID")), "connector identity");
                if (!Objects.equals(connector.getSupplierId(), candidate.supplierId())) {
                    throw new IllegalStateException("Current supply connector ownership is invalid");
                }
                if (connector.getCurrentVersionId() != null) {
                    SupplierConnectorVersionDO current = requireReference(
                            connectorVersions.selectById(connector.getCurrentVersionId()), "current connector version");
                    if (!Objects.equals(current.getConnectorId(), connector.getId())) {
                        throw new IllegalStateException("Current supply current connector version ownership is invalid");
                    }
                }
                InventorySourceDO inventory = requireReference(inventorySources.selectById(
                        requireReference(version.getInventorySourceId(), "inventory source ID")), "inventory source");
                if (!Objects.equals(inventory.getSupplierId(), candidate.supplierId())
                        || !Objects.equals(inventory.getPlatformSkuId(), skuId)) {
                    throw new IllegalStateException("Current supply inventory ownership is invalid");
                }
                configurations.add(new SupplyConfiguration(version, connectorVersion, connector));
                if (active(offer.getStatus(), OfferStatus.PUBLISHED.getCode())
                        && !version.getValidFrom().isAfter(now)
                        && (version.getValidTo() == null || version.getValidTo().isAfter(now))
                        && STANDARD_QUANTITY >= version.getMinQuantity() && STANDARD_QUANTITY <= version.getMaxQuantity()
                        && (STANDARD_QUANTITY - version.getMinQuantity()) % version.getQuantityStep() == 0
                        && CURRENCY_CNY.equals(version.getCurrency())
                        && active(connectorVersion.getStatus(), ConnectorVersionStatus.PUBLISHED.getCode())
                        && active(connector.getStatus(), CONNECTOR_ENABLED)
                        && Objects.equals(connectorVersion.getId(), connector.getCurrentVersionId())
                        && active(inventory.getStatus(), InventorySourceStatus.ACTIVE.getCode())
                        && REMOTE_ON_DEMAND.equals(inventory.getSourceType())) {
                    effectiveOffers++;
                }
            }
            if (effectiveOffers > 1) {
                throw new IllegalStateException("Current supply has duplicate effective offers for supplier "
                        + candidate.supplierId() + " and SKU " + skuId);
            }
            for (SupplyConfiguration configuration : configurations) {
                Reason reason = verifyConfiguration(configuration, fulfillmentType);
                if (Objects.equals(configuration.offer().getId(), candidate.offerVersionId()) && reason != null) {
                    readiness.put(candidate.supplierId(), reason);
                }
            }
        }
        return readiness;
    }

    /**
     * 先核已发布字节与封闭画像／能力行，再核真实代码注册；业务缺能力与损坏数据分开。
     * 只使用supports查注册，不执行供应商，不向basis投影配置或凭据。
     * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#53-配置能力及代码注册核验子步。
     */
    private Reason verifyConfiguration(SupplyConfiguration configuration, String fulfillmentType) {
        var offer = configuration.offer();
        var version = configuration.version();
        JsonNode connectorConfig = parseConfiguration(version.getAdapterConfigJson(), "connector config");
        JsonNode offerConfig = parseConfiguration(offer.getFulfillmentConfigJson(), "fulfillment config");
        JsonNode extraConfig = parseConfiguration(version.getExtraConfig() == null ? "{}" : version.getExtraConfig(),
                "extra config");
        Capability primary;
        CompletionMode completion;
        UnknownResultPolicy unknown;
        try {
            primary = Capability.valueOf(offer.getPrimaryCapabilityCode());
            completion = CompletionMode.fromCode(offer.getCompletionMode());
            var idempotency = CreateIdempotencyMode.fromCode(offer.getCreateIdempotencyMode());
            unknown = UnknownResultPolicy.fromCode(offer.getUnknownResultPolicy());
            PartialDeliveryMode.fromCode(offer.getPartialDeliveryMode());
            ResultMultiplicity.fromCode(offer.getResultMultiplicity());
            if (unknown == UnknownResultPolicy.REPLAY_SAME_KEY && idempotency != CreateIdempotencyMode.REPLAYABLE_RESULT) {
                throw new IllegalArgumentException("Replay requires replayable result");
            }
        } catch (IllegalArgumentException | NullPointerException failure) {
            throw new IllegalStateException("Current supply execution profile is invalid", failure);
        }
        if (offer.getExternalSkuCode() == null || offer.getExternalSkuCode().isBlank()) {
            throw new IllegalStateException("Current supply external SKU code is missing");
        }
        Set<Capability> enabled = new HashSet<>();
        Set<Capability> declared = new HashSet<>();
        for (var row : capabilityMapper.selectByConnectorVersionId(version.getId())) {
            if (!Objects.equals(row.getConnectorVersionId(), version.getId())) {
                throw new IllegalStateException("Current supply capability ownership is invalid");
            }
            Capability capability;
            try {
                capability = Capability.valueOf(row.getCapabilityCode());
            } catch (IllegalArgumentException | NullPointerException failure) {
                throw new IllegalStateException("Current supply capability code is invalid", failure);
            }
            if (!declared.add(capability)) throw new IllegalStateException("Current supply has duplicate capability rows");
            if (row.getEnabled() == null || (row.getEnabled() != 0 && row.getEnabled() != 1)) {
                throw new IllegalStateException("Current supply capability enabled flag is invalid");
            }
            if (row.getEnabled() == 1) enabled.add(capability);
        }
        var metadata = metadataRegistry.all().stream()
                .filter(value -> Objects.equals(value.adapterType(), configuration.connector().getAdapterType()))
                .findFirst().orElse(null);
        if (metadata == null) return Reason.ADAPTER_METADATA_NOT_READY;
        schemaValidator.validate(metadata.connectorSchemaResource(), connectorConfig);
        if (version.getAdapterConfigSchemaVersion() == null || offer.getFulfillmentConfigSchemaVersion() == null) {
            throw new IllegalStateException("Current supply config Schema version is missing");
        }
        metadata.validateConnectorConfig(version.getAdapterConfigSchemaVersion(), connectorConfig);
        schemaValidator.validate(metadata.offerSchemaResource(), offerConfig);
        metadata.validateOfferConfig(offer.getFulfillmentConfigSchemaVersion(), offerConfig);
        schemaValidator.validate(metadata.extraConfigSchemaResource(), extraConfig);
        Set<Capability> required = new HashSet<>();
        required.add(primary);
        if (completion == CompletionMode.QUERY || completion == CompletionMode.QUERY_OR_CALLBACK
                || unknown == UnknownResultPolicy.QUERY_ORDER) required.add(Capability.QUERY_ORDER);
        if (completion == CompletionMode.CALLBACK || completion == CompletionMode.QUERY_OR_CALLBACK
                || unknown == UnknownResultPolicy.WAIT_CALLBACK) required.add(Capability.RECEIVE_CALLBACK);
        if (primary != SupplierOfferPublicationService.derivePrimaryCapability(fulfillmentType)
                || !enabled.containsAll(required) || !metadata.capabilities().containsAll(enabled)) {
            return Reason.EXECUTION_CAPABILITY_NOT_READY;
        }
        return executor.supports(configuration.connector().getAdapterType()) ? null : Reason.OPERATION_EXECUTOR_NOT_READY;
    }

    /** 私有严格读取器不污染共享Mapper；重复键／尾随内容和语法错误保留原因，不降级为UNKNOWN。 */
    private JsonNode parseConfiguration(String text, String description) {
        if (text == null) throw new IllegalStateException("Current supply " + description + " is missing");
        try {
            JsonNode parsed = json.copy().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(text);
            if (parsed == null || !parsed.isObject()) {
                throw new IllegalStateException("Current supply " + description + " must be an object");
            }
            return parsed;
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Current supply " + description + " is invalid JSON", failure);
        }
    }

    private record SupplyConfiguration(SupplierOfferVersionDO offer, SupplierConnectorVersionDO version,
                                       SupplierConnectorDO connector) { }

    /** 已发布商业结构损坏与正常到期／数量不匹配分开处理；不放宽route的数量1规则。 */
    private static void verifyCommercialStructure(SupplierOfferVersionDO version) {
        if (version.getSupplierSettlementUnitPrice() == null || version.getSupplierSettlementUnitPrice() < 0
                || version.getMinQuantity() == null || version.getMinQuantity() <= 0
                || version.getMaxQuantity() == null || version.getMaxQuantity() < version.getMinQuantity()
                || version.getQuantityStep() == null || version.getQuantityStep() <= 0
                || version.getValidFrom() == null
                || (version.getValidTo() != null && !version.getValidTo().isAfter(version.getValidFrom()))) {
            throw new IllegalStateException("Current supply offer commercial terms are invalid");
        }
    }

    private static boolean active(Short status, short expected) { return status != null && status == expected; }

    private static <T> T requireReference(T value, String name) {
        if (value == null) throw new IllegalStateException("Current supply references missing " + name);
        return value;
    }

    private Evaluation result(ListingAvailability availability, Reason reason, ObjectNode basis, LocalDateTime now) {
        return result(availability, reason.name(), basis, now);
    }

    private Evaluation result(ListingAvailability availability, String reason, ObjectNode basis, LocalDateTime now) {
        basis.put("availability", availability.name()).put("reasonCode", reason);
        String encoded = basis.toString();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(encoded.getBytes(StandardCharsets.UTF_8));
            return new Evaluation(availability, reason, digest, encoded, now, now.plusSeconds(MAX_EVALUATION_INTERVAL_SECONDS));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable for supply basis", failure);
        }
    }

    private enum Reason {
        BUYER_NOT_ACTIVE, PRODUCT_NOT_ACTIVE, NO_BUYER_PRODUCT, BUYER_PRODUCT_NOT_ACTIVE, UNPRICED, PRICING_NOT_READY,
        ADAPTER_METADATA_NOT_READY, EXECUTION_CAPABILITY_NOT_READY, OPERATION_EXECUTOR_NOT_READY
    }

    /** 不包含DAL的不可变评估快照；摘要不可被调用者变更。设计见上方§5.1。 */
    public record Evaluation(ListingAvailability availability, String reasonCode, byte[] basisDigest,
                             String basisJson, LocalDateTime evaluatedAt, LocalDateTime validUntil) {
        public Evaluation { basisDigest = Arrays.copyOf(basisDigest, basisDigest.length); }
        @Override public byte[] basisDigest() { return Arrays.copyOf(basisDigest, basisDigest.length); }
    }
}
