package com.aifuli.module.supplychain.routing.application;

import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.border.fulfillment.domain.OperationExecutorPort;
import com.aifuli.module.supplychain.supplieradapter.metadata.*;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierOfferPublicationService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierCooperativeProductService;
import com.aifuli.module.supplychain.tradecore.supply.domain.CredentialStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.FulfillmentStatus;
import com.aifuli.module.supplychain.routing.domain.RoutingInput;
import com.aifuli.module.supplychain.routing.domain.RoutingType;
import com.aifuli.module.supplychain.routing.dal.mysql.SupplierRoutingPolicyMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.SupplierRoutingPolicyVersionMapper;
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
 * <p>核主体／价格／项目、供货与冻结执行身份，保留真实路由首选并收敛本地最小有效期；
 * 该只读结果不代表AUTO生命周期已接通。设计见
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
    private final CredentialSlotMapper credentialSlots;
    private final CredentialSetMapper credentialSets;
    private final CredentialItemMapper credentialItems;
    private final SupplierRoutingPolicyMapper routingPolicies;
    private final SupplierRoutingPolicyVersionMapper routingPolicyVersions;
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
        Boundary boundary = new Boundary(now);
        collectPolicyBoundaries(boundary);
        String firstReason = null;
        ListingAvailability aggregate = ListingAvailability.UNAVAILABLE;
        for (Long projectId : projectIds) {
            ObjectNode entry = projectBasis.addObject();
            if (projectId == null) entry.putNull("projectId"); else entry.put("projectId", projectId);
            try {
                var snapshot = routing.route(new RoutingInput(buyerId, projectId, platformSkuId, sku.getFulfillmentType(),
                        STANDARD_QUANTITY, now, Map.of()));
                entry.put("policyId", snapshot.policyId()).put("policyVersionId", snapshot.policyVersionId())
                        .put("policyVersionNo", snapshot.policyVersionNo()).put("ruleId", snapshot.ruleId());
                var readiness = verifySupplyReferences(snapshot, platformSkuId, sku.getFulfillmentType(), now, boundary);
                var candidateBasis = entry.putArray("candidates");
                for (var candidate : snapshot.decision().orderedCandidates()) {
                    ObjectNode item = candidateBasis.addObject().put("supplierId", candidate.supplierId())
                            .put("eligible", candidate.eligible()).put("availabilityClass", candidate.availabilityClass())
                            .put("offerId", candidate.offerId()).put("offerVersionId", candidate.offerVersionId())
                            .put("connectorVersionId", candidate.connectorVersionId())
                            .put("inventorySourceId", candidate.inventorySourceId())
                            .put("inventoryFactStatus", candidate.inventoryFactStatus())
                            .put("balanceFactStatus", candidate.balanceFactStatus())
                            .put("healthFactStatus", candidate.healthFactStatus());
                    var rejected = item.putArray("rejectionReasons"); candidate.rejectionReasons().forEach(rejected::add);
                }
                var selected = snapshot.decision().selectedCandidate();
                String reason;
                ListingAvailability availability;
                if (selected == null) {
                    var rejected = snapshot.decision().orderedCandidates();
                    boolean missingFacts = !rejected.isEmpty() && rejected.stream().allMatch(candidate ->
                            candidate.rejectionReasons().stream().allMatch(CurrentSupplyEligibilityReader::missingRequiredFact));
                    availability = missingFacts ? ListingAvailability.UNKNOWN : ListingAvailability.UNAVAILABLE;
                    reason = rejected.stream().flatMap(candidate -> candidate.rejectionReasons().stream())
                            .findFirst().orElse(snapshot.decision().reasonCode());
                } else {
                    entry.put("selectedSupplierId", selected.supplierId());
                    Reason unavailable = readiness.get(selected.supplierId());
                    if (unavailable != null) {
                        availability = unavailable.unknown() ? ListingAvailability.UNKNOWN : ListingAvailability.UNAVAILABLE;
                        reason = unavailable.name();
                    } else if (!"CONFIRMED".equals(selected.availabilityClass())) {
                        availability = ListingAvailability.UNKNOWN;
                        reason = Reason.SELECTED_SUPPLY_UNKNOWN.name();
                    } else {
                        availability = ListingAvailability.AVAILABLE;
                        reason = Reason.SUPPLY_CONFIRMED.name();
                    }
                }
                entry.put("availability", availability.name()).put("reasonCode", reason);
                if (firstReason == null || precedence(availability) > precedence(aggregate)) firstReason = reason;
                if (precedence(availability) > precedence(aggregate)) aggregate = availability;
            } catch (SupplyQualificationUnavailableException absence) {
                entry.put("availability", ListingAvailability.UNKNOWN.name()).put("reasonCode", absence.reason().name());
                if (firstReason == null || aggregate == ListingAvailability.UNAVAILABLE) firstReason = absence.reason().name();
                if (aggregate != ListingAvailability.AVAILABLE) aggregate = ListingAvailability.UNKNOWN;
            }
        }
        return result(aggregate, firstReason, basis, now, boundary.until);
    }

    /** 管理UNKNOWN只解释缺REQUIRED事实，不改变原eligible、排序或已知不可用原因。 */
    private static boolean missingRequiredFact(String reason) {
        return REQUIRED_FACT_ABSENCES.contains(reason);
    }

    private static final Set<String> REQUIRED_FACT_ABSENCES = Set.of(
            "INVENTORY_FACT_REQUIRED", "INVENTORY_FACT_STALE", "INVENTORY_FACT_UNKNOWN",
            "BALANCE_FACT_REQUIRED", "BALANCE_FACT_STALE", "BALANCE_FACT_UNKNOWN",
            "HEALTH_FACT_REQUIRED", "HEALTH_FACT_STALE", "HEALTH_FACT_UNKNOWN");

    private static int precedence(ListingAvailability availability) {
        return switch (availability) { case AVAILABLE -> 2; case UNKNOWN -> 1; case UNAVAILABLE -> 0; };
    }

    /**
     * 新RR内读所有已引用ACTIVE策略的发布时间窗，负向结果也不能跨过下一生效点。
     * 不读取草稿、不取锁、不把连接器发布校验报告期限当运行时期限。
     * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#55-最小有效期与正向reader收口。
     */
    private void collectPolicyBoundaries(Boundary boundary) {
        for (var policy : routingPolicies.selectActiveByType(RoutingType.STANDARD_PRODUCT.code())) {
            for (var version : routingPolicyVersions.selectPublished(policy.getId())) {
                if (!Objects.equals(version.getPolicyId(), policy.getId())) {
                    throw new IllegalStateException("Current supply published policy version ownership is invalid");
                }
                if (version.getValidFrom() == null
                        || (version.getValidTo() != null && !version.getValidTo().isAfter(version.getValidFrom()))) {
                    throw new IllegalStateException("Current supply policy validity is invalid");
                }
                boundary.include(version.getValidFrom()); boundary.include(version.getValidTo());
            }
        }
    }

    /** 只接受严格未来边界；自然日截断为保守缓存期限，不是配额锁或自动调度承诺。 */
    private static final class Boundary {
        private final LocalDateTime now;
        private LocalDateTime until;
        private Boundary(LocalDateTime now) {
            this.now = now;
            until = now.plusSeconds(MAX_EVALUATION_INTERVAL_SECONDS);
            include(now.toLocalDate().plusDays(1).atStartOfDay());
        }
        private void include(LocalDateTime point) {
            if (point != null && point.isAfter(now) && point.isBefore(until)) until = point;
        }
    }

    /**
     * 原route会过滤业务不适用报价；reader须额外核每条发布引用，不能把缺行／异归属当空供给。
     * 按真实候选顺序普通读，不重选供应商、不取锁，重复当前有效供给必须技术失败。
     * 引用完整后追加配置／能力／代码注册与冻结身份核验；未来报价时间窗参与保守期限。
     * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#52-正向供货引用完整性子步。
     */
    private Map<Long, Reason> verifySupplyReferences(SupplierRoutingApplicationService.RoutingSnapshot snapshot,
                                         Long skuId, String fulfillmentType, LocalDateTime now, Boundary boundary) {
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
                boundary.include(version.getValidFrom()); boundary.include(version.getValidTo());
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
                configurations.add(new SupplyConfiguration(offer, version, connectorVersion, connector));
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
        Reason credentialReason = verifyCredentialIdentity(configuration, metadata);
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
        if (!executor.supports(configuration.connector().getAdapterType())) return Reason.OPERATION_EXECUTOR_NOT_READY;
        if (credentialReason != null) return credentialReason;
        return SupplierCooperativeProductService.computeFulfillmentStatus(configuration.identity(), offer)
                == FulfillmentStatus.STALE ? Reason.EXECUTION_IDENTITY_STALE : null;
    }

    /**
     * 只读凭据身份与状态，不读取环境秘密、不解密。损坏引用先上抛，合法停用／身份漂移为业务未就绪。
     * 单槽没有冻结版本字段，仅核既有引用；集按四个非秘密字段比较，不依赖JSON数组顺序。
     * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#54-冻结凭据与执行身份子步。
     */
    private Reason verifyCredentialIdentity(SupplyConfiguration configuration, AdapterMetadata metadata) {
        var version = configuration.version();
        boolean slot = version.getCredentialSlotId() != null;
        boolean set = version.getCredentialSetId() != null;
        if (slot == set || (metadata != null
                && (metadata.credentialBindingMode() == CredentialBindingMode.SINGLE_SLOT) != slot)) {
            throw new IllegalStateException("Current supply credential binding mode or exclusive reference is invalid");
        }
        if (slot) {
            requirePositive(version.getCredentialSlotId(), "credential slot ID");
            if (version.getCredentialItemSnapshot() != null) {
                throw new IllegalStateException("Current supply credential snapshot is invalid for single slot");
            }
            var row = requireReference(credentialSlots.selectById(version.getCredentialSlotId()), "credential slot");
            verifyCredentialStatus(row.getStatus());
            verifyProvider(row.getProviderType());
            if (row.getActiveSecretVersion() == null || row.getActiveSecretVersion().isBlank()) {
                throw new IllegalStateException("Current supply credential slot version is invalid");
            }
            return active(row.getStatus(), CredentialStatus.ACTIVE.getCode()) ? null : Reason.CREDENTIAL_NOT_READY;
        }
        requirePositive(version.getCredentialSetId(), "credential set ID");
        var row = requireReference(credentialSets.selectById(version.getCredentialSetId()), "credential set");
        if (!Objects.equals(row.getSupplierId(), configuration.connector().getSupplierId())) {
            throw new IllegalStateException("Current supply credential set ownership is invalid");
        }
        verifyCredentialStatus(row.getStatus());
        Map<String, CredentialIdentity> frozen = parseCredentialSnapshot(version.getCredentialItemSnapshot());
        if (metadata != null && !frozen.keySet().equals(metadata.credentialKeys())) {
            throw new IllegalStateException("Current supply credential snapshot keys do not match adapter");
        }
        boolean unavailable = !active(row.getStatus(), CredentialStatus.ACTIVE.getCode());
        for (var identity : frozen.values()) {
            var item = requireReference(credentialItems.selectById(identity.itemId()), "credential item");
            verifyCredentialItem(item, row.getId());
            unavailable |= !active(item.getStatus(), CredentialStatus.ACTIVE.getCode());
        }
        Map<String, CredentialIdentity> current = new HashMap<>();
        for (var item : credentialItems.selectListBySetId(row.getId())) {
            verifyCredentialItem(item, row.getId());
            if (active(item.getStatus(), CredentialStatus.ACTIVE.getCode())) {
                var identity = new CredentialIdentity(item.getId(), item.getItemKey(), item.getProviderType(),
                        item.getActiveSecretVersion());
                if (current.put(item.getItemKey(), identity) != null) {
                    throw new IllegalStateException("Current supply has duplicate credential item keys");
                }
            }
        }
        if (unavailable) return Reason.CREDENTIAL_NOT_READY;
        return frozen.equals(current) ? null : Reason.CREDENTIAL_IDENTITY_STALE;
    }

    /** 封闭快照严格保留整数token／字段集和唯一身份，不接受秘密字段或解析后的数值强制转换。 */
    private Map<String, CredentialIdentity> parseCredentialSnapshot(String text) {
        if (text == null) throw new IllegalStateException("Current supply credential snapshot is missing");
        try {
            JsonNode array = json.copy().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(text);
            if (array == null || !array.isArray() || array.isEmpty()) {
                throw new IllegalStateException("Current supply credential snapshot must be a nonempty array");
            }
            Map<String, CredentialIdentity> result = new HashMap<>();
            Set<Long> ids = new HashSet<>();
            Set<String> fields = Set.of("itemId", "itemKey", "providerType", "activeSecretVersion");
            for (JsonNode item : array) {
                Set<String> names = new HashSet<>(); item.fieldNames().forEachRemaining(names::add);
                if (!item.isObject() || !names.equals(fields)
                        || !item.get("itemId").isIntegralNumber() || !item.get("itemId").canConvertToLong()
                        || item.get("itemId").longValue() <= 0
                        || !item.get("itemKey").isTextual() || item.get("itemKey").textValue().isBlank()
                        || !item.get("providerType").isTextual()
                        || !item.get("activeSecretVersion").isIntegralNumber()
                        || !item.get("activeSecretVersion").canConvertToInt()
                        || item.get("activeSecretVersion").intValue() <= 0) {
                    throw new IllegalStateException("Current supply credential snapshot identity is invalid");
                }
                String provider = item.get("providerType").textValue(); verifyProvider(provider);
                var identity = new CredentialIdentity(item.get("itemId").longValue(), item.get("itemKey").textValue(),
                        provider, item.get("activeSecretVersion").intValue());
                if (!ids.add(identity.itemId()) || result.put(identity.itemKey(), identity) != null) {
                    throw new IllegalStateException("Current supply credential snapshot has duplicate identities");
                }
            }
            return result;
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Current supply credential snapshot is invalid JSON", failure);
        }
    }

    private static void verifyCredentialItem(CredentialItemDO item, Long setId) {
        if (!Objects.equals(item.getCredentialSetId(), setId)) {
            throw new IllegalStateException("Current supply credential item ownership is invalid");
        }
        requirePositive(item.getId(), "credential item ID");
        if (item.getItemKey() == null || item.getItemKey().isBlank()
                || item.getActiveSecretVersion() == null || item.getActiveSecretVersion() <= 0) {
            throw new IllegalStateException("Current supply credential item identity or version is invalid");
        }
        verifyProvider(item.getProviderType()); verifyCredentialStatus(item.getStatus());
    }

    private static void verifyCredentialStatus(Short status) {
        if (status == null || Arrays.stream(CredentialStatus.values()).noneMatch(value -> value.getCode() == status)) {
            throw new IllegalStateException("Current supply credential status is invalid");
        }
    }

    /** 托管类型仅核声明，不代表本reader具备ENV／ENVELOPE／KMS秘密解析能力。 */
    private static void verifyProvider(String provider) {
        if (!CREDENTIAL_PROVIDERS.contains(provider == null ? "" : provider)) {
            throw new IllegalStateException("Current supply credential provider is invalid");
        }
    }

    private static void requirePositive(Long id, String name) {
        if (id == null || id <= 0) throw new IllegalStateException("Current supply " + name + " is invalid");
    }

    private static final Set<String> CREDENTIAL_PROVIDERS = Set.of("ENV", "ENVELOPE", "KMS");
    private record CredentialIdentity(Long itemId, String itemKey, String providerType, int activeSecretVersion) { }

    /** 私有严格读取器不污染共享ObjectMapper；重复键／尾随内容和语法错误保留原因，不降级为UNKNOWN。 */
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

    private record SupplyConfiguration(SupplierOfferDO identity, SupplierOfferVersionDO offer, SupplierConnectorVersionDO version,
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
        return result(availability, reason, basis, now, new Boundary(now).until);
    }

    private Evaluation result(ListingAvailability availability, String reason, ObjectNode basis, LocalDateTime now,
                              LocalDateTime validUntil) {
        basis.put("availability", availability.name()).put("reasonCode", reason);
        String encoded = basis.toString();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(encoded.getBytes(StandardCharsets.UTF_8));
            return new Evaluation(availability, reason, digest, encoded, now, validUntil);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable for supply basis", failure);
        }
    }

    private enum Reason {
        BUYER_NOT_ACTIVE, PRODUCT_NOT_ACTIVE, NO_BUYER_PRODUCT, BUYER_PRODUCT_NOT_ACTIVE, UNPRICED, PRICING_NOT_READY,
        ADAPTER_METADATA_NOT_READY, EXECUTION_CAPABILITY_NOT_READY, OPERATION_EXECUTOR_NOT_READY,
        CREDENTIAL_NOT_READY, CREDENTIAL_IDENTITY_STALE, EXECUTION_IDENTITY_STALE,
        SELECTED_SUPPLY_UNKNOWN, SUPPLY_CONFIRMED;

        boolean unknown() { return this == ADAPTER_METADATA_NOT_READY || this == OPERATION_EXECUTOR_NOT_READY; }
    }

    /** 不包含DAL的不可变评估快照；摘要不可被调用者变更。设计见上方§5.1。 */
    public record Evaluation(ListingAvailability availability, String reasonCode, byte[] basisDigest,
                             String basisJson, LocalDateTime evaluatedAt, LocalDateTime validUntil) {
        public Evaluation { basisDigest = Arrays.copyOf(basisDigest, basisDigest.length); }
        @Override public byte[] basisDigest() { return Arrays.copyOf(basisDigest, basisDigest.length); }
    }
}
