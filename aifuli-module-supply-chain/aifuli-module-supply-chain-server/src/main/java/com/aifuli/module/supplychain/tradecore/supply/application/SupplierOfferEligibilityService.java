package com.aifuli.module.supplychain.tradecore.supply.application;

import com.aifuli.module.supplychain.infrastructure.security.AdapterTypeAllowList;
import com.aifuli.module.supplychain.supplieradapter.metadata.*;
import com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityMapper;
import com.aifuli.module.supplychain.tradecore.account.domain.Money;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductSellabilityService;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.StandardPricingQuoteService;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSpuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSpuMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.supply.domain.*;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 商业供给与执行资格分别解析：商业成本不依赖技术就绪，执行必须满足真实快照与当前商业一致。
 * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#32-正常合作供给与执行资格分开。
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class SupplierOfferEligibilityService {

    public static final short CONNECTOR_ACTIVE = 10;
    private static final String REMOTE_ON_DEMAND = "REMOTE_ON_DEMAND";

    private final SupplierMapper supplierMapper;
    private final SupplierConnectorMapper connectorMapper;
    private final SupplierConnectorVersionMapper connectorVersionMapper;
    private final SupplierConnectorCapabilityMapper capabilityMapper;
    private final InventorySourceMapper inventorySourceMapper;
    private final SupplierOfferMapper offerMapper;
    private final SupplierOfferVersionMapper offerVersionMapper;
    private final PlatformSkuMapper skuMapper;
    private final PlatformSpuMapper spuMapper;
    private final ProductSellabilityService productSellabilityService;
    private final AdapterTypeAllowList adapterTypeAllowList;
    private final AdapterMetadataRegistry metadataRegistry;

    @jakarta.annotation.Resource(name = "supplyChainSqlSessionFactory")
    private org.apache.ibatis.session.SqlSessionFactory sqlSessionFactory;

    /** 商业事实不是履约版本；新条款不得构造带假技术ID的版本。 */
    public record CommercialTerms(Long unitPriceCents, String externalSkuCode, Long minQuantity,
                                  Long maxQuantity, Long quantityStep) {
        public boolean supports(long quantity) {
            return minQuantity != null && minQuantity > 0 && maxQuantity != null
                    && quantityStep != null && quantityStep > 0 && quantity >= minQuantity
                    && quantity <= maxQuantity && (quantity - minQuantity) % quantityStep == 0;
        }
    }

    /**
     * 当前身份修订为权威；NULL历史只读取真实已生效版本，绝不激活遗留身份草稿。
     * 悬空或错归属指针是损坏引用，不降级成普通依赖缺失。
     * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#51-当前商业事实的唯一来源。
     */
    public static CommercialTerms commercialTerms(SupplierOfferDO offer, SupplierOfferVersionDO version,
                                                   LocalDateTime at) {
        if (offer == null || at == null) return null;
        if (offer.getCurrentVersionId() != null && (version == null
                || !Objects.equals(offer.getCurrentVersionId(), version.getId())
                || !Objects.equals(offer.getId(), version.getOfferId()))) {
            throw new IllegalStateException("Current offer version is missing or ownership mismatched");
        }
        if (!Objects.equals(offer.getStatus(), OfferStatus.PUBLISHED.getCode())) return null;
        if (offer.getCommercialRevision() != null) {
            if (offer.getCommercialRevision() <= 0) throw new IllegalStateException("Invalid commercial revision");
            if (!OfferPriceMode.FIXED.name().equals(offer.getPriceMode())
                    || offer.getDraftUnitPrice() == null || offer.getDraftUnitPrice() <= 0
                    || offer.getExternalSkuCode() == null || offer.getExternalSkuCode().isBlank()
                    || offer.getOfferSupplyMode() == null) return null;
            CommercialTerms terms = new CommercialTerms(offer.getDraftUnitPrice(), offer.getExternalSkuCode(),
                    offer.getDraftMinQuantity(), offer.getDraftMaxQuantity(), 1L);
            return terms.minQuantity() != null && terms.supports(terms.minQuantity()) ? terms : null;
        }
        if (version == null || version.getValidFrom() == null || version.getValidFrom().isAfter(at)
                || (version.getValidTo() != null && !version.getValidTo().isAfter(at))
                || !Money.CURRENCY_CNY.equals(version.getCurrency())
                || version.getSupplierSettlementUnitPrice() == null || version.getSupplierSettlementUnitPrice() < 0) return null;
        return new CommercialTerms(version.getSupplierSettlementUnitPrice(), version.getExternalSkuCode(),
                version.getMinQuantity(), version.getMaxQuantity(), version.getQuantityStep());
    }

    /** 卡管供货上限保留在商业报价，执行快照冻结单张上限，见 2026-11-13 卡管接入设计 §6.1。 */
    static Long executionMaxQuantity(Long supplyMaxQuantity, String adapterType) {
        if (CardshopOrderV1Metadata.TYPE.equals(adapterType)) {
            return 1L;
        }
        return supplyMaxQuantity;
    }

    /** 新执行必须匹配修订及映射后的商业冻结字段；历史NULL继续保留原版本权威。 */
    static boolean matchesCurrentCommercial(SupplierOfferDO offer, SupplierOfferVersionDO version, String adapterType) {
        if (offer == null || version == null) return false;
        return offer.getCommercialRevision() == null || (OfferPriceMode.FIXED.name().equals(offer.getPriceMode())
                && Objects.equals(offer.getCommercialRevision(), version.getCommercialRevision())
                && Objects.equals(offer.getDraftUnitPrice(), version.getSupplierSettlementUnitPrice())
                && Objects.equals(offer.getExternalSkuCode(), version.getExternalSkuCode())
                && Objects.equals(offer.getDraftMinQuantity(), version.getMinQuantity())
                && Objects.equals(executionMaxQuantity(offer.getDraftMaxQuantity(), adapterType), version.getMaxQuantity())
                && Objects.equals(version.getQuantityStep(), 1L)
                && Money.CURRENCY_CNY.equals(version.getCurrency()));
    }

    /**
     * 供人工上架与最后供给退出共用，不要求SKU上架、连接器、能力或库存。
     * 锁后清理本供应链会话一级缓存，保证RC读取等待期间其它供应商提交的事实。
     * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#8-事务并发与所有权。
     */
    public boolean hasNormalSupply(Long skuId, LocalDateTime at) {
        if (sqlSessionFactory != null) {
            Object resource = org.springframework.transaction.support.TransactionSynchronizationManager.getResource(sqlSessionFactory);
            if (resource instanceof org.mybatis.spring.SqlSessionHolder holder) holder.getSqlSession().clearCache();
        }
        return skuId != null && resolveCommercialPrices(List.of(skuId), at, false).containsKey(skuId);
    }

    public record PublishEligibility(boolean canPublish, String publishBlockedReason) {
        public static PublishEligibility allowed() {
            return new PublishEligibility(true, null);
        }

        public static PublishEligibility blocked(String reason) {
            return new PublishEligibility(false, reason);
        }
    }

    public record EligibleOfferCandidate(
            SupplierOfferDO offer,
            SupplierDO supplier,
            SupplierOfferVersionDO version,
            Long settlementUnitPrice
    ) {
    }

    /**
     * 兼容旧列表的技术诊断（纯只读，不写库、不外呼），不授权已停用的业务上下架接口。
     * 商业保存和首次SKU上架不依赖该诊断；执行准入仍由结构资格判定。
     * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#53-旧合作状态与旧接口。
     */
    public PublishEligibility checkPublishEligibility(SupplierOfferDO offer, SupplierDO supplier,
                                                      PlatformSkuDO sku, PlatformSpuDO spu) {
        if (offer == null || offer.getStatus() == null || offer.getStatus() == OfferStatus.RETIRED.getCode()
                || supplier == null || !Objects.equals(offer.getSupplierId(), supplier.getId())) {
            return PublishEligibility.blocked("合作商品已移除或归属不匹配");
        }
        if (supplier.getStatus() == null || supplier.getStatus() != SupplierStatus.ACTIVE.getCode()) {
            return PublishEligibility.blocked("供应商非正常营业状态");
        }
        if (sku == null || spu == null || !Objects.equals(offer.getPlatformSkuId(), sku.getId())
                || !Objects.equals(sku.getSpuId(), spu.getId()) || !productSellabilityService.isSellable(sku, spu)) {
            return PublishEligibility.blocked("平台商品或规格未上架不可售");
        }
        if (offer.getExternalSkuCode() == null || offer.getExternalSkuCode().isBlank()) {
            return PublishEligibility.blocked("缺少供应商商品编码");
        }
        if (!OfferPriceMode.FIXED.name().equals(offer.getPriceMode())) {
            return PublishEligibility.blocked("一期仅支持FIXED固定供货价上架");
        }
        if (offer.getDraftUnitPrice() == null || offer.getDraftUnitPrice() <= 0) {
            return PublishEligibility.blocked("固定供货价必须大于0");
        }
        if (offer.getDraftMinQuantity() == null || offer.getDraftMinQuantity() <= 0
                || offer.getDraftMaxQuantity() == null || offer.getDraftMaxQuantity() < offer.getDraftMinQuantity()) {
            return PublishEligibility.blocked("供货数量范围无效");
        }
        SupplierConnectorDO connector = connectorMapper.selectPublishedBySupplier(supplier.getId());
        if (connector == null || connector.getCurrentVersionId() == null) {
            return PublishEligibility.blocked("供应商未配置已发布连接器");
        }
        if (connector.getStatus() == null || connector.getStatus() != CONNECTOR_ACTIVE) {
            return PublishEligibility.blocked("供应商连接器非正常状态");
        }
        if (!adapterTypeAllowList.isAllowed(connector.getAdapterType())) {
            return PublishEligibility.blocked("连接器适配器类型未在白名单启用");
        }
        SupplierConnectorVersionDO connectorVersion =
                connectorVersionMapper.selectById(connector.getCurrentVersionId());
        if (connectorVersion == null || connectorVersion.getStatus() == null
                || connectorVersion.getStatus() != ConnectorVersionStatus.PUBLISHED.getCode()
                || !Objects.equals(connector.getSupplierId(), supplier.getId())
                || !Objects.equals(connectorVersion.getConnectorId(), connector.getId())
                || !Objects.equals(connectorVersion.getId(), connector.getCurrentVersionId())) {
            return PublishEligibility.blocked("供应商连接器当前版本未发布");
        }

        try {
            Capability requiredCapability = SupplierOfferPublicationService.derivePrimaryCapability(sku.getFulfillmentType());
            ExecutionProfileDefaults profile = metadataRegistry.require(connector.getAdapterType()).defaultExecutionProfile();
            if (!executionCapabilitiesEnabled(sku.getFulfillmentType(), requiredCapability.name(),
                    profile.completionMode().code(), profile.unknownResultPolicy().code(),
                    capabilityMapper.selectByConnectorVersionId(connectorVersion.getId()))) {
                return PublishEligibility.blocked("连接器未启用所需履约主能力或查询/回调能力");
            }
        } catch (IllegalArgumentException invalidProfile) {
            return PublishEligibility.blocked("平台SKU履约类型或连接器执行画像不受支持");
        }

        return PublishEligibility.allowed();
    }

    /**
     * 判定真实执行快照的结构资格，并验证其与当前商业修订/字段一致。
     * 仅供路由及履约资格使用；定价成本走独立商业解析，不能再被技术配置阻断。
     */
    public boolean isStructurallyEligible(SupplierOfferDO offer,
                                         SupplierDO supplier,
                                         SupplierOfferVersionDO version,
                                         SupplierConnectorDO connector,
                                         SupplierConnectorVersionDO connectorVersion,
                                         InventorySourceDO inventory,
                                         PlatformSkuDO sku, PlatformSpuDO spu,
                                         List<SupplierConnectorCapabilityDO> capabilities,
                                         LocalDateTime at) {
        if (offer == null || offer.getStatus() == null
                || offer.getStatus() != OfferStatus.PUBLISHED.getCode()) {
            return false;
        }
        if (supplier == null || supplier.getStatus() == null
                || supplier.getStatus() != SupplierStatus.ACTIVE.getCode()
                || !Objects.equals(offer.getSupplierId(), supplier.getId())) {
            return false;
        }
        if (version == null || offer.getCurrentVersionId() == null
                || !Objects.equals(offer.getCurrentVersionId(), version.getId())
                || !Objects.equals(offer.getId(), version.getOfferId())) {
            return false;
        }
        if (version.getValidFrom() == null || at == null
                || version.getSupplierSettlementUnitPrice() == null || version.getSupplierSettlementUnitPrice() < 0
                || version.getValidFrom().isAfter(at)) {
            return false;
        }
        if (version.getValidTo() != null && !version.getValidTo().isAfter(at)) {
            return false;
        }
        if (!Money.CURRENCY_CNY.equals(version.getCurrency())) {
            return false;
        }
        if (connector == null || connector.getStatus() == null || connector.getStatus() != CONNECTOR_ACTIVE
                || !Objects.equals(connector.getSupplierId(), supplier.getId())) {
            return false;
        }
        if (!matchesCurrentCommercial(offer, version, connector.getAdapterType())) {
            return false;
        }
        if (connectorVersion == null || connectorVersion.getStatus() == null
                || connectorVersion.getStatus() != ConnectorVersionStatus.PUBLISHED.getCode()
                || !Objects.equals(connectorVersion.getId(), connector.getCurrentVersionId())
                || !Objects.equals(connectorVersion.getId(), version.getConnectorVersionId())
                || !Objects.equals(connectorVersion.getConnectorId(), connector.getId())) {
            return false;
        }
        if (!adapterTypeAllowList.isAllowed(connector.getAdapterType())) {
            return false;
        }
        if (inventory == null || inventory.getStatus() == null || inventory.getStatus() != InventorySourceStatus.ACTIVE.getCode()
                || !REMOTE_ON_DEMAND.equals(inventory.getSourceType())
                || !Objects.equals(inventory.getId(), version.getInventorySourceId())
                || !Objects.equals(inventory.getSupplierId(), supplier.getId())
                || !Objects.equals(inventory.getPlatformSkuId(), offer.getPlatformSkuId())) {
            return false;
        }
        if (sku == null || spu == null || !Objects.equals(offer.getPlatformSkuId(), sku.getId())
                || !Objects.equals(sku.getSpuId(), spu.getId())
                || !productSellabilityService.isSellable(sku, spu)) {
            return false;
        }
        return executionCapabilitiesEnabled(sku.getFulfillmentType(), version.getPrimaryCapabilityCode(),
                version.getCompletionMode(), version.getUnknownResultPolicy(), capabilities);
    }

    /**
     * 主能力必须与当前SKU匹配，冻结执行画像用到的查询/回调能力必须同时启用。
     * 只判断调用者已加载的事实，不获取行锁或额外查询，定价与路由复用同一规则。
     * 设计见 docs/superpowers/specs/2026-10-11-supplier-offer-lifecycle-design.md#32-闭环二路由与定价资格统一结构有效性。
     */
    public static boolean executionCapabilitiesEnabled(String fulfillmentType, String primaryCapability,
                                                        String completion, String unknown,
                                                        List<SupplierConnectorCapabilityDO> capabilities) {
        try {
            Capability required = SupplierOfferPublicationService.derivePrimaryCapability(fulfillmentType);
            if (!required.name().equals(primaryCapability)) {
                return false;
            }
            Set<String> enabled = capabilities == null ? Set.of() : capabilities.stream()
                    .filter(row -> row.getEnabled() != null && row.getEnabled() == 1)
                    .map(SupplierConnectorCapabilityDO::getCapabilityCode).collect(Collectors.toSet());
            CompletionMode mode = CompletionMode.fromCode(completion);
            UnknownResultPolicy policy = UnknownResultPolicy.fromCode(unknown);
            return enabled.contains(required.name())
                    && (!(mode == CompletionMode.QUERY || mode == CompletionMode.QUERY_OR_CALLBACK
                    || policy == UnknownResultPolicy.QUERY_ORDER) || enabled.contains(Capability.QUERY_ORDER.name()))
                    && (!(mode == CompletionMode.CALLBACK || mode == CompletionMode.QUERY_OR_CALLBACK
                    || policy == UnknownResultPolicy.WAIT_CALLBACK) || enabled.contains(Capability.RECEIVE_CALLBACK.name()));
        } catch (IllegalArgumentException invalidProfile) {
            return false;
        }
    }

    /** 共享数量口径；不改写合法起购量。设计见上述设计§3.2。 */
    public static boolean isQuantityEligible(SupplierOfferVersionDO version, long quantity) {
        return version != null && version.getMinQuantity() != null && version.getMinQuantity() > 0
                && version.getMaxQuantity() != null && version.getQuantityStep() != null
                && version.getQuantityStep() > 0 && quantity >= version.getMinQuantity()
                && quantity <= version.getMaxQuantity()
                && (quantity - version.getMinQuantity()) % version.getQuantityStep() == 0;
    }

    /**
     * 解析指定平台SKU的真实可执行候选版本，供路由及只读履约资格调用。
     * 通用定价应调用最低商业供货价解析，不以这些执行候选决定商业成本。
     */
    public List<EligibleOfferCandidate> resolveEligibleCandidates(Long platformSkuId, LocalDateTime now) {
        if (platformSkuId == null || now == null) {
            return List.of();
        }
        return resolveEligibleCandidates(List.of(platformSkuId), now);
    }

    /**
     * 批量解析多个平台 SKU 的最低有效供货价（批量加载避免 N+1）。
     * 供 ProductCatalogQueryService、PlatformSkuQueryService 调用。
     */
    public Map<Long, Long> resolveMinimumSupplyPrices(Collection<Long> platformSkuIds, LocalDateTime now) {
        return resolveCommercialPrices(platformSkuIds, now, true);
    }

    private Map<Long, Long> resolveCommercialPrices(Collection<Long> platformSkuIds, LocalDateTime now, boolean quantityOne) {
        Map<Long, Long> prices = new HashMap<>();
        if (platformSkuIds == null || platformSkuIds.isEmpty() || now == null) return prices;
        Map<Long, PlatformSkuDO> skus = skuMapper.selectBatchIds(platformSkuIds).stream()
                .collect(Collectors.toMap(PlatformSkuDO::getId, sku -> sku));
        Set<Long> spuIds = skus.values().stream().map(PlatformSkuDO::getSpuId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, PlatformSpuDO> spus = spuIds.isEmpty() ? Map.of() : spuMapper.selectBatchIds(spuIds).stream()
                .collect(Collectors.toMap(PlatformSpuDO::getId, spu -> spu));
        var offers = offerMapper.selectList(new LambdaQueryWrapper<SupplierOfferDO>()
                .in(SupplierOfferDO::getPlatformSkuId, platformSkuIds).eq(SupplierOfferDO::getStatus, OfferStatus.PUBLISHED.getCode()));
        Set<Long> supplierIds = offers.stream().map(SupplierOfferDO::getSupplierId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, SupplierDO> suppliers = supplierIds.isEmpty() ? Map.of() : supplierMapper.selectBatchIds(supplierIds).stream()
                .collect(Collectors.toMap(SupplierDO::getId, supplier -> supplier));
        Set<Long> versionIds = offers.stream().map(SupplierOfferDO::getCurrentVersionId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, SupplierOfferVersionDO> versions = versionIds.isEmpty() ? Map.of() : offerVersionMapper.selectBatchIds(versionIds).stream()
                .collect(Collectors.toMap(SupplierOfferVersionDO::getId, version -> version));
        for (SupplierOfferDO offer : offers) {
            CommercialTerms terms = commercialTerms(offer,
                    offer.getCurrentVersionId() == null ? null : versions.get(offer.getCurrentVersionId()), now);
            PlatformSkuDO sku = skus.get(offer.getPlatformSkuId());
            PlatformSpuDO spu = sku == null ? null : spus.get(sku.getSpuId());
            SupplierDO supplier = suppliers.get(offer.getSupplierId());
            if (terms != null && terms.minQuantity() != null && terms.supports(terms.minQuantity())
                    && (!quantityOne || terms.supports(StandardPricingQuoteService.SUPPORTED_QUANTITY))
                    && supplier != null && Objects.equals(supplier.getStatus(), SupplierStatus.ACTIVE.getCode())
                    && sku != null && sku.getStatus() != null && sku.getStatus() != CatalogEntityStatus.ARCHIVED.getCode()
                    && spu != null && spu.getStatus() != null && spu.getStatus() != CatalogEntityStatus.ARCHIVED.getCode()) {
                prices.merge(sku.getId(), terms.unitPriceCents(), Math::min);
            }
        }
        return prices;
    }

    /** 批量加载供给依赖及能力，候选数增加不增加数据库查询次数。设计见上述设计§3.2。 */
    public List<EligibleOfferCandidate> resolveEligibleCandidates(Collection<Long> platformSkuIds, LocalDateTime now) {
        if (platformSkuIds == null || platformSkuIds.isEmpty() || now == null) {
            return List.of();
        }
        List<PlatformSkuDO> skus = skuMapper.selectBatchIds(platformSkuIds);
        if (skus.isEmpty()) {
            return List.of();
        }
        Set<Long> spuIds = skus.stream().map(PlatformSkuDO::getSpuId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, PlatformSpuDO> spuMap = spuIds.isEmpty() ? Map.of()
                : spuMapper.selectBatchIds(spuIds).stream().collect(Collectors.toMap(PlatformSpuDO::getId, s -> s));

        Map<Long, PlatformSkuDO> skuMap = skus.stream().collect(Collectors.toMap(PlatformSkuDO::getId, sku -> sku));
        Map<Long, Boolean> skuSellableMap = new HashMap<>();
        for (PlatformSkuDO sku : skus) {
            PlatformSpuDO spu = spuMap.get(sku.getSpuId());
            skuSellableMap.put(sku.getId(), productSellabilityService.isSellable(sku, spu));
        }

        List<SupplierOfferDO> offers = offerMapper.selectList(new LambdaQueryWrapper<SupplierOfferDO>()
                .in(SupplierOfferDO::getPlatformSkuId, platformSkuIds)
                .eq(SupplierOfferDO::getStatus, OfferStatus.PUBLISHED.getCode()));
        if (offers.isEmpty()) {
            return List.of();
        }

        Set<Long> supplierIds = offers.stream().map(SupplierOfferDO::getSupplierId).filter(Objects::nonNull).collect(Collectors.toSet());
        Set<Long> versionIds = offers.stream().map(SupplierOfferDO::getCurrentVersionId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, SupplierDO> supplierMap = supplierIds.isEmpty() ? Map.of()
                : supplierMapper.selectBatchIds(supplierIds).stream().collect(Collectors.toMap(SupplierDO::getId, s -> s));
        Map<Long, SupplierOfferVersionDO> versionMap = versionIds.isEmpty() ? Map.of()
                : offerVersionMapper.selectBatchIds(versionIds).stream().collect(Collectors.toMap(SupplierOfferVersionDO::getId, v -> v));

        Set<Long> connectorVersionIds = versionMap.values().stream().map(SupplierOfferVersionDO::getConnectorVersionId).filter(Objects::nonNull).collect(Collectors.toSet());
        Set<Long> inventorySourceIds = versionMap.values().stream().map(SupplierOfferVersionDO::getInventorySourceId).filter(Objects::nonNull).collect(Collectors.toSet());

        Map<Long, SupplierConnectorVersionDO> connectorVersionMap = connectorVersionIds.isEmpty() ? Map.of()
                : connectorVersionMapper.selectBatchIds(connectorVersionIds).stream().collect(Collectors.toMap(SupplierConnectorVersionDO::getId, cv -> cv));
        Set<Long> connectorIds = connectorVersionMap.values().stream().map(SupplierConnectorVersionDO::getConnectorId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, SupplierConnectorDO> connectorMap = connectorIds.isEmpty() ? Map.of()
                : connectorMapper.selectBatchIds(connectorIds).stream().collect(Collectors.toMap(SupplierConnectorDO::getId, c -> c));

        Map<Long, InventorySourceDO> inventoryMap = inventorySourceIds.isEmpty() ? Map.of()
                : inventorySourceMapper.selectBatchIds(inventorySourceIds).stream().collect(Collectors.toMap(InventorySourceDO::getId, i -> i));

        Map<Long, List<SupplierConnectorCapabilityDO>> capabilityMap = connectorVersionIds.isEmpty() ? Map.of()
                : capabilityMapper.selectList(new LambdaQueryWrapper<SupplierConnectorCapabilityDO>()
                .in(SupplierConnectorCapabilityDO::getConnectorVersionId, connectorVersionIds)).stream()
                .collect(Collectors.groupingBy(SupplierConnectorCapabilityDO::getConnectorVersionId));
        List<EligibleOfferCandidate> candidates = new ArrayList<>();
        for (SupplierOfferDO offer : offers) {
            Long skuId = offer.getPlatformSkuId();
            if (!Boolean.TRUE.equals(skuSellableMap.get(skuId))) {
                continue;
            }
            if (offer.getCurrentVersionId() == null) {
                continue;
            }
            SupplierDO supplier = supplierMap.get(offer.getSupplierId());
            SupplierOfferVersionDO version = versionMap.get(offer.getCurrentVersionId());
            if (supplier == null || version == null) {
                continue;
            }
            SupplierConnectorVersionDO connectorVersion = connectorVersionMap.get(version.getConnectorVersionId());
            SupplierConnectorDO connector = connectorVersion == null ? null : connectorMap.get(connectorVersion.getConnectorId());
            InventorySourceDO inventory = inventoryMap.get(version.getInventorySourceId());

            if (isStructurallyEligible(offer, supplier, version, connector, connectorVersion, inventory, skuMap.get(skuId), spuMap.get(skuMap.get(skuId).getSpuId()),
                    connectorVersion == null ? List.of() : capabilityMap.getOrDefault(connectorVersion.getId(), List.of()), now)) {
                candidates.add(new EligibleOfferCandidate(offer, supplier, version, version.getSupplierSettlementUnitPrice()));
            }
        }
        return candidates;
    }
}
