package com.aifuli.module.supplychain.routing.application;

import com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus;
import com.aifuli.module.supplychain.border.order.dal.mysql.SupplyChainOrderMapper;
import com.aifuli.module.supplychain.border.order.domain.SupplyChainOrderTypes;
import com.aifuli.module.supplychain.routing.dal.dataobject.StdRoutingCandidateDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.StdRoutingRuleDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.StdRoutingRuleScopeDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.SupplierRoutingPolicyDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.SupplierRoutingPolicyVersionDO;
import com.aifuli.module.supplychain.routing.dal.mysql.StdRoutingCandidateMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.StdRoutingRuleMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.StdRoutingRuleScopeMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.SupplierRoutingPolicyMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.SupplierRoutingPolicyVersionMapper;
import com.aifuli.module.supplychain.routing.domain.RoutingCandidate;
import com.aifuli.module.supplychain.routing.domain.RoutingDecision;
import com.aifuli.module.supplychain.routing.domain.RoutingInput;
import com.aifuli.module.supplychain.routing.domain.RoutingSortConfig;
import com.aifuli.module.supplychain.routing.domain.RoutingStrategy;
import com.aifuli.module.supplychain.routing.domain.RoutingType;
import com.aifuli.module.supplychain.routing.domain.SupplierRoutingEngine;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProjectDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProjectMapper;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerStatus;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSpuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSpuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.InventorySourceDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDeliveryRegionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierSkuDailyQuotaDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.InventorySourceMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierDeliveryRegionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierSkuDailyQuotaMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.ConnectorVersionStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.InventorySourceStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplierStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 读取已发布配置并构造不可变候选快照，最终选择只委托纯路由内核（PRD 六级范围模型）。
 *
 * <p>规则匹配按 PRD 六级范围逐级裁决，停用规则跳过；
 * 候选按 FIXED 主供应商 / AUTO+SPECIFIED 保序候选 / AUTO+ALL 动态解析三种来源装配；
 * STABLE/PRICE/COMPOSITE 三策略真实生效，评分（offer 人工录入稳定性/时效性）在本层读取后
 * 经 {@link RoutingCandidate} 快照注入引擎，domain 不依赖评分服务。
 * 设计见 {@code docs/superpowers/specs/2026-09-24-standard-order-routing-execution-design.md#3-规则匹配}
 * 与 {@code docs/superpowers/specs/2026-09-23-order-frontend-alignment-and-routing-prd-model-design.md#54-候选解析与三策略排序}。</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SupplierRoutingApplicationService {

    private static final String ROUTING_TYPE = RoutingType.STANDARD_PRODUCT.code();
    private static final String TRANSACTION_MANAGER = "supplyChainTransactionManager";
    private static final short RULE_ENABLED = 10;
    private static final String SCOPE_ALL = "ALL";
    private static final String SCOPE_KIND_DISTRIBUTOR = "DISTRIBUTOR";
    private static final String SCOPE_KIND_PROJECT = "PROJECT";
    private static final String SCOPE_KIND_PRODUCT_TYPE = "PRODUCT_TYPE";
    private static final String ROUTE_MODE_FIXED = "FIXED";
    private static final String ROUTE_MODE_AUTO = "AUTO";
    private static final String CHECK_MODE_UNSUPPORTED = "UNSUPPORTED";
    /** 候选淘汰原因：供货价高于规则配置的最高可接受供货价。 */
    public static final String REJECT_PRICE_OVER_THRESHOLD = "PRICE_OVER_THRESHOLD";
    /** 候选淘汰原因：供应商与平台 SKU 的自然日累计供货配额已耗尽。 */
    public static final String REJECT_DAILY_QUOTA_EXCEEDED = "DAILY_QUOTA_EXCEEDED";
    /** 候选淘汰原因：供应商不覆盖订单收货行政区划。 */
    public static final String REJECT_DELIVERY_REGION_UNCOVERED = "DELIVERY_REGION_UNCOVERED";

    private final SupplierRoutingPolicyMapper policyMapper;
    private final SupplierRoutingPolicyVersionMapper versionMapper;
    private final StdRoutingRuleMapper ruleMapper;
    private final StdRoutingRuleScopeMapper scopeMapper;
    private final StdRoutingCandidateMapper candidateMapper;
    private final BuyerMapper buyerMapper;
    private final BuyerProjectMapper projectMapper;
    private final PlatformSkuMapper skuMapper;
    private final PlatformSpuMapper spuMapper;
    private final SupplierMapper supplierMapper;
    private final SupplierOfferMapper offerMapper;
    private final SupplierOfferVersionMapper offerVersionMapper;
    private final SupplierSkuDailyQuotaMapper dailyQuotaMapper;
    private final SupplierDeliveryRegionMapper deliveryRegionMapper;
    private final SupplyChainOrderMapper orderMapper;
    private final SupplierConnectorMapper connectorMapper;
    private final SupplierConnectorVersionMapper connectorVersionMapper;
    private final InventorySourceMapper inventorySourceMapper;

    /**
     * 真实只读路由；封闭的业务缺条件允许reader捕获后返回UNKNOWN，不污染共享只读事务。
     * 技术损坏仍遵循默认回滚，正常匹配／排序不变。
     * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#5-当前供给与真实自动发布。
     */
    @Transactional(transactionManager = TRANSACTION_MANAGER, readOnly = true,
            noRollbackFor = SupplyQualificationUnavailableException.class)
    public RoutingSnapshot route(RoutingInput input) {
        log.debug("标准商品路由入口 buyerId={} projectId={} platformSkuId={} quantity={} businessTime={}",
                input.buyerId(), input.projectId(), input.platformSkuId(), input.quantity(), input.businessTime());
        if (input.quantity() != 1) {
            throw new IllegalArgumentException("M1 standard-product routing only accepts quantity one");
        }
        requireActiveSubject(input);
        SupplierRoutingPolicyDO policy = requireOnly(
                policyMapper.selectActiveByType(ROUTING_TYPE), "active standard-product routing policy",
                SupplyQualificationUnavailableException.Reason.NO_ACTIVE_POLICY);
        SupplierRoutingPolicyVersionDO version = requireOnly(
                versionMapper.selectEffective(policy.getId(), input.businessTime()),
                "effective published routing policy version",
                SupplyQualificationUnavailableException.Reason.NO_EFFECTIVE_POLICY_VERSION);
        if (!Objects.equals(version.getPolicyId(), policy.getId())) {
            throw new IllegalStateException("Effective routing policy version references another policy: "
                    + version.getId());
        }
        MatchedRule matched = matchRule(version.getId(), input);
        List<CandidateSpec> specs = candidateSpecs(matched.rule(), input);
        if (specs.isEmpty()) {
            String message = "Matched routing rule has no candidates: " + matched.rule().getRuleCode();
            // 只有AUTO＋ALL的真实空offer池是业务未就绪；发布引用缺失仍为技术损坏。
            // 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#5-当前供给与真实自动发布。
            if (ROUTE_MODE_AUTO.equals(matched.rule().getRouteMode())
                    && SCOPE_ALL.equals(matched.rule().getSupplierMode())) {
                throw new SupplyQualificationUnavailableException(
                        SupplyQualificationUnavailableException.Reason.NO_CANDIDATES, message);
            }
            throw new IllegalStateException(message);
        }
        List<RoutingCandidate> candidates = specs.stream()
                .map(spec -> resolveCandidate(spec, input, matched.rule().getMaxSupplyPriceCents()))
                .toList();
        RoutingSortConfig sortConfig = new RoutingSortConfig(
                strategy(matched.rule().getStrategyPriority1()),
                strategy(matched.rule().getStrategyPriority2()),
                strategy(matched.rule().getStrategyPriority3()),
                policy.getStabilityWeight() == null ? RoutingRuleSaveSupport.DEFAULT_WEIGHT_STABILITY
                        : policy.getStabilityWeight(),
                policy.getPriceWeight() == null ? RoutingRuleSaveSupport.DEFAULT_WEIGHT_PRICE
                        : policy.getPriceWeight(),
                policy.getTimelinessWeight() == null ? RoutingRuleSaveSupport.DEFAULT_WEIGHT_TIMELINESS
                        : policy.getTimelinessWeight());
        RoutingDecision decision = new SupplierRoutingEngine().decide(input, candidates, sortConfig);
        return new RoutingSnapshot(policy.getId(), version.getId(), version.getVersionNo(),
                version.getConfigDigest(), matched.rule().getId(), matched.rule().getRuleCode(), decision);
    }

    private static RoutingStrategy strategy(String name) {
        return RoutingStrategy.valueOf(name);
    }

    /**
     * 在启用规则中按 PRD 六级范围逐级匹配，同层再按配置优先级和编码裁决。
     * 供应商指定范围只限定候选池，不与尚未选定的供应商比较；停用规则不会阻断下一级。
     * 设计见 {@code docs/superpowers/specs/2026-09-24-standard-order-routing-execution-design.md#3-规则匹配}。
     */
    private MatchedRule matchRule(Long policyVersionId, RoutingInput input) {
        List<StdRoutingRuleDO> rules = ruleMapper.selectByPolicyVersionId(policyVersionId);
        if (rules.isEmpty()) {
            throw new IllegalStateException("Routing requires at least one published rule, but found 0");
        }
        for (StdRoutingRuleDO rule : rules) {
            if (!Objects.equals(rule.getPolicyVersionId(), policyVersionId)) {
                throw new IllegalStateException("Published routing rule references another policy version: "
                        + rule.getRuleCode());
            }
        }
        BuyerDO buyer = buyerMapper.selectById(input.buyerId());
        String buyerCode = buyer == null ? null : buyer.getBuyerCode();
        String projectCode = resolveProjectCode(input.projectId());
        String productTypeCode = resolveProductTypeCode(input.platformSkuId());

        List<StdRoutingRuleScopeDO> scopes = scopeMapper.selectByRuleIds(
                rules.stream().map(StdRoutingRuleDO::getId).toList());
        return new MatchedRule(selectMatchedRule(rules, scopes, buyerCode, projectCode, productTypeCode));
    }

    /**
     * 无数据库访问的已发布规则裁决核心；停用规则先跳过，再按层级、规则优先级和编码排序。
     * 设计见 {@code docs/superpowers/specs/2026-09-24-standard-order-routing-execution-design.md#3-规则匹配}。
     */
    static StdRoutingRuleDO selectMatchedRule(List<StdRoutingRuleDO> rules,
                                              List<StdRoutingRuleScopeDO> scopeRows,
                                              String buyerCode, String projectCode,
                                              String productTypeCode) {
        Map<Long, List<StdRoutingRuleScopeDO>> scopesByRule = new java.util.HashMap<>();
        for (StdRoutingRuleScopeDO scope : scopeRows) {
            scopesByRule.computeIfAbsent(scope.getRuleId(), ignored -> new ArrayList<>()).add(scope);
        }

        List<RankedRule> matched = new ArrayList<>();
        for (StdRoutingRuleDO rule : rules) {
            if (rule.getStatus() == null || rule.getStatus() != RULE_ENABLED) {
                continue;
            }
            List<StdRoutingRuleScopeDO> scopes = scopesByRule.getOrDefault(rule.getId(), List.of());
            RoutingRuleScopeTier tier;
            try {
                tier = RoutingRuleScopeTier.require(rule.getDistributorMode(), rule.getProjectMode(),
                        rule.getProductTypeMode(), rule.getSupplierMode());
            } catch (IllegalArgumentException invalidScope) {
                throw new IllegalStateException("Published routing rule has unsupported scope: "
                        + rule.getRuleCode(), invalidScope);
            }
            if (!SCOPE_ALL.equals(rule.getDistributorMode())) {
                if (!containsCode(scopes, SCOPE_KIND_DISTRIBUTOR, buyerCode)) {
                    continue;
                }
            }
            if (!SCOPE_ALL.equals(rule.getProjectMode())) {
                if (!containsCode(scopes, SCOPE_KIND_PROJECT, projectCode)) {
                    continue;
                }
            }
            if (!SCOPE_ALL.equals(rule.getProductTypeMode())) {
                if (!containsCode(scopes, SCOPE_KIND_PRODUCT_TYPE, productTypeCode)) {
                    continue;
                }
            }
            matched.add(new RankedRule(rule, tier));
        }
        if (matched.isEmpty()) {
            throw new SupplyQualificationUnavailableException(
                    SupplyQualificationUnavailableException.Reason.NO_MATCHED_RULE,
                    "Routing requires a matched enabled rule or the global default rule");
        }
        matched.sort(Comparator
                .comparingInt((RankedRule item) -> item.tier().ordinal())
                .thenComparingInt(item -> item.rule().getRulePriority() == null ? 0 : item.rule().getRulePriority())
                .thenComparing(item -> item.rule().getRuleCode()));
        RankedRule best = matched.getFirst();
        if (matched.size() > 1) {
            RankedRule second = matched.get(1);
            if (best.tier() == second.tier()
                    && Objects.equals(best.rule().getRulePriority(), second.rule().getRulePriority())
                    && best.rule().getRuleCode().compareTo(second.rule().getRuleCode()) == 0) {
                throw new IllegalStateException("Routing matched conflicting rules: "
                        + best.rule().getRuleCode());
            }
        }
        return best.rule();
    }

    private static boolean containsCode(List<StdRoutingRuleScopeDO> scopes, String kind, String code) {
        if (code == null) {
            return false;
        }
        for (StdRoutingRuleScopeDO scope : scopes) {
            if (kind.equals(scope.getScopeKind()) && code.equals(scope.getScopeCode())) {
                return true;
            }
        }
        return false;
    }

    private String resolveProjectCode(Long projectId) {
        if (projectId == null) {
            return null;
        }
        BuyerProjectDO project = projectMapper.selectById(projectId);
        return project == null ? null : project.getProjectCode();
    }

    /** 商品类型判定键：平台 SKU → SPU → sc_product_type.type_code（设计 §4.6）。 */
    private String resolveProductTypeCode(Long platformSkuId) {
        PlatformSkuDO sku = skuMapper.selectById(platformSkuId);
        if (sku == null || sku.getSpuId() == null) {
            return null;
        }
        PlatformSpuDO spu = spuMapper.selectById(sku.getSpuId());
        return spu == null ? null : spu.getProductType();
    }

    /** 候选来源：FIXED 主供应商 / AUTO+SPECIFIED 保序候选 / AUTO+ALL 按 SKU 有效 offer 动态解析。 */
    private List<CandidateSpec> candidateSpecs(StdRoutingRuleDO rule, RoutingInput input) {
        if (ROUTE_MODE_FIXED.equals(rule.getRouteMode())) {
            if (rule.getPrimarySupplierId() == null) {
                return List.of();
            }
            return List.of(new CandidateSpec(rule.getPrimarySupplierId(), 0,
                    CHECK_MODE_UNSUPPORTED, null, CHECK_MODE_UNSUPPORTED, null, CHECK_MODE_UNSUPPORTED, null));
        }
        if (SCOPE_ALL.equals(rule.getSupplierMode())) {
            Set<Long> supplierIds = new LinkedHashSet<>();
            for (SupplierOfferDO offer : offerMapper.selectPublishedBySku(input.platformSkuId())) {
                if (offer.getSupplierId() == null) {
                    throw new IllegalStateException("Published offer has a missing supplier reference: "
                            + offer.getId());
                }
                supplierIds.add(offer.getSupplierId());
            }
            List<CandidateSpec> specs = new ArrayList<>(supplierIds.size());
            for (Long supplierId : supplierIds) {
                specs.add(new CandidateSpec(supplierId, 0,
                        CHECK_MODE_UNSUPPORTED, null, CHECK_MODE_UNSUPPORTED, null,
                        CHECK_MODE_UNSUPPORTED, null));
            }
            return specs;
        }
        List<StdRoutingCandidateDO> configured = candidateMapper.selectByRuleId(rule.getId());
        List<CandidateSpec> specs = new ArrayList<>(configured.size());
        for (StdRoutingCandidateDO candidate : configured) {
            specs.add(new CandidateSpec(candidate.getSupplierId(), candidate.getCandidatePriority(),
                    candidate.getInventoryCheckMode(), candidate.getInventoryMaxAgeSeconds(),
                    candidate.getBalanceCheckMode(), candidate.getBalanceMaxAgeSeconds(),
                    candidate.getHealthCheckMode(), candidate.getHealthMaxAgeSeconds()));
        }
        return specs;
    }

    private RoutingCandidate resolveCandidate(CandidateSpec configured, RoutingInput input,
                                              Long maxSupplyPriceCents) {
        SupplierDO supplier = supplierMapper.selectById(configured.supplierId());
        if (supplier == null) {
            throw new IllegalStateException("Published routing candidate references a missing supplier");
        }
        List<String> structuralReasons = new ArrayList<>();
        if (supplier.getStatus() != SupplierStatus.ACTIVE.getCode()) {
            structuralReasons.add("SUPPLIER_NOT_ACTIVE");
        }
        List<ResolvedOffer> effectiveOffers = offerMapper
                .selectPublishedBySupplierAndSku(supplier.getId(), input.platformSkuId()).stream()
                .map(offer -> resolveOffer(offer, supplier, input))
                .filter(item -> item != null)
                .toList();
        if (effectiveOffers.isEmpty()) {
            structuralReasons.add("NO_EFFECTIVE_OFFER");
        } else if (effectiveOffers.size() > 1) {
            structuralReasons.add("AMBIGUOUS_EFFECTIVE_OFFER");
        }
        ResolvedOffer resolved = effectiveOffers.size() == 1 ? effectiveOffers.getFirst() : null;
        if (structuralReasons.isEmpty() && exceedsDailyQuota(supplier.getId(), input)) {
            structuralReasons.add(REJECT_DAILY_QUOTA_EXCEEDED);
        }
        if (input.deliveryAdcode() != null && !SupplierDeliveryRegionCoverage.covers(
                supplier.getDeliveryRegionType(), deliveryRegionMapper.selectBySupplierId(supplier.getId())
                        .stream().map(SupplierDeliveryRegionDO::getAdcode).toList(), input.deliveryAdcode())) {
            structuralReasons.add(REJECT_DELIVERY_REGION_UNCOVERED);
        }
        Eligibility eligibility = evaluateEligibility(configured, input, supplier.getSupplierCode(),
                resolved == null ? null : resolved.version().getSupplierSettlementUnitPrice(),
                maxSupplyPriceCents, structuralReasons);
        return new RoutingCandidate(configured.candidatePriority(), supplier.getId(),
                supplier.getSupplierCode(), supplier.getSupplierName(),
                resolved == null ? null : resolved.offer().getId(),
                resolved == null ? null : resolved.version().getId(),
                resolved == null ? null : resolved.version().getConnectorVersionId(),
                resolved == null ? null : resolved.version().getInventorySourceId(),
                resolved == null ? null : resolved.version().getSupplierSettlementUnitPrice(),
                resolved == null ? null : resolved.version().getCurrency(),
                resolved == null ? null : resolved.offer().getStabilityScore(),
                resolved == null ? null : resolved.offer().getTimelinessScore(),
                eligibility.reasons().isEmpty(), eligibility.availabilityClass(), eligibility.reasons(),
                eligibility.inventoryStatus(), eligibility.balanceStatus(), eligibility.healthStatus(),
                eligibility.latestFactAt());
    }

    /**
     * 基于订单事实检查自然日累计配额。生产受理方必须已持有平台 SKU 锁，直到所选订单插入提交；
     * 失败/取消的订单退出统计，重试可重新使用释放的额度。
     * 设计见 {@code docs/superpowers/specs/2026-09-24-standard-order-routing-execution-design.md#4-每日累计配额与并发}。
     */
    private boolean exceedsDailyQuota(Long supplierId, RoutingInput input) {
        SupplierSkuDailyQuotaDO quota = dailyQuotaMapper.selectBySupplierAndSku(
                supplierId, input.platformSkuId());
        if (quota == null) {
            return false;
        }
        LocalDateTime start = input.businessTime().toLocalDate().atStartOfDay();
        Long reserved = orderMapper.sumReservedSupplierSkuQuantity(
                SupplyChainOrderTypes.ORDER_TYPE_CARD, supplierId, input.platformSkuId(),
                start, start.plusDays(1), SupplyChainOrderStatus.FAILED.getCode(),
                SupplyChainOrderStatus.CANCELLED.getCode());
        long used = reserved == null ? 0L : reserved;
        boolean exceeded = used > quota.getDailyLimit() - input.quantity();
        if (exceeded) {
            log.debug("供应商SKU自然日配额不足 supplierId={} platformSkuId={} day={} used={} quantity={} dailyLimit={}",
                    supplierId, input.platformSkuId(), start.toLocalDate(), used,
                    input.quantity(), quota.getDailyLimit());
        }
        return exceeded;
    }

    private ResolvedOffer resolveOffer(SupplierOfferDO offer, SupplierDO supplier, RoutingInput input) {
        if (offer.getStatus() != OfferStatus.PUBLISHED.getCode() || offer.getCurrentVersionId() == null) {
            return null;
        }
        SupplierOfferVersionDO version = offerVersionMapper.selectById(offer.getCurrentVersionId());
        if (version == null || !offer.getId().equals(version.getOfferId())
                || !effectiveAt(version.getValidFrom(), version.getValidTo(), input.businessTime())
                || input.quantity() < version.getMinQuantity()
                || input.quantity() > version.getMaxQuantity()
                || (input.quantity() - version.getMinQuantity()) % version.getQuantityStep() != 0
                || !"CNY".equals(version.getCurrency())) {
            return null;
        }
        SupplierConnectorVersionDO connectorVersion =
                connectorVersionMapper.selectById(version.getConnectorVersionId());
        SupplierConnectorDO connector = connectorVersion == null
                ? null : connectorMapper.selectById(connectorVersion.getConnectorId());
        InventorySourceDO inventory = inventorySourceMapper.selectById(version.getInventorySourceId());
        if (connectorVersion == null || connector == null || inventory == null
                || connectorVersion.getStatus() != ConnectorVersionStatus.PUBLISHED.getCode()
                || connector.getStatus() != 10
                || !connectorVersion.getId().equals(connector.getCurrentVersionId())
                || !connector.getSupplierId().equals(supplier.getId())
                || inventory.getStatus() != InventorySourceStatus.ACTIVE.getCode()
                || !inventory.getSupplierId().equals(supplier.getId())
                || !inventory.getPlatformSkuId().equals(input.platformSkuId())
                || !"REMOTE_ON_DEMAND".equals(inventory.getSourceType())) {
            return null;
        }
        return new ResolvedOffer(offer, version);
    }

    private static Eligibility evaluateEligibility(CandidateSpec configured,
                                                   RoutingInput input, String supplierCode,
                                                   Long unitPrice, Long maxSupplyPriceCents,
                                                   List<String> structuralReasons) {
        List<String> reasons = new ArrayList<>(structuralReasons);
        if (maxSupplyPriceCents != null && unitPrice != null && unitPrice > maxSupplyPriceCents) {
            reasons.add(REJECT_PRICE_OVER_THRESHOLD);
        }
        RoutingInput.CandidateFacts facts = input.factsFor(supplierCode);
        CheckResult inventory = evaluateFact("INVENTORY", configured.inventoryCheckMode(),
                configured.inventoryMaxAgeSeconds(), facts.inventory(), input.businessTime(), null);
        Long requiredBalance = unitPrice == null ? null : Math.multiplyExact(unitPrice, input.quantity());
        CheckResult balance = evaluateFact("BALANCE", configured.balanceCheckMode(),
                configured.balanceMaxAgeSeconds(), facts.balance(), input.businessTime(), requiredBalance);
        CheckResult health = evaluateFact("HEALTH", configured.healthCheckMode(),
                configured.healthMaxAgeSeconds(), facts.health(), input.businessTime(), null);
        Stream.of(inventory, balance, health)
                .map(CheckResult::rejectionReason).filter(Objects::nonNull)
                .forEach(reasons::add);
        boolean unknown = Stream.of(inventory, balance, health)
                .anyMatch(CheckResult::unknown);
        String availability = reasons.isEmpty() ? (unknown ? "UNKNOWN" : "CONFIRMED") : "UNAVAILABLE";
        return new Eligibility(List.copyOf(reasons), availability,
                inventory.snapshotStatus(), balance.snapshotStatus(), health.snapshotStatus(),
                latestFactAt(facts));
    }

    private static CheckResult evaluateFact(String factName, String mode, Integer maxAgeSeconds,
                                            RoutingInput.Fact fact, LocalDateTime businessTime,
                                            Long requiredAmount) {
        if (CHECK_MODE_UNSUPPORTED.equals(mode)) {
            return new CheckResult("NOT_CHECKED", null, false);
        }
        boolean required = "REQUIRED".equals(mode);
        if (fact == null) {
            return new CheckResult("NOT_CAPTURED",
                    required ? factName + "_FACT_REQUIRED" : null, !required);
        }
        boolean fresh = !fact.observedAt().isAfter(businessTime)
                && !fact.observedAt().isBefore(businessTime.minusSeconds(maxAgeSeconds))
                && fact.validUntil().isAfter(businessTime);
        if (!fresh) {
            return new CheckResult("STALE", required ? factName + "_FACT_STALE" : null, !required);
        }
        if (fact.status() == RoutingInput.FactStatus.AVAILABLE) {
            if (requiredAmount != null && (fact.amount() == null || fact.amount() < requiredAmount)) {
                return new CheckResult("INSUFFICIENT", factName + "_INSUFFICIENT", false);
            }
            return new CheckResult("AVAILABLE", null, false);
        }
        if (fact.status() == RoutingInput.FactStatus.UNKNOWN) {
            return new CheckResult("UNKNOWN", required ? factName + "_FACT_UNKNOWN" : null, !required);
        }
        return new CheckResult(fact.status().name(), factName + "_" + fact.status().name(), false);
    }

    private void requireActiveSubject(RoutingInput input) {
        BuyerDO buyer = buyerMapper.selectById(input.buyerId());
        PlatformSkuDO sku = skuMapper.selectById(input.platformSkuId());
        if (buyer == null || buyer.getStatus() != BuyerStatus.ACTIVE.getCode()
                || sku == null || sku.getStatus() != CatalogEntityStatus.ACTIVE.getCode()
                || !input.fulfillmentType().equals(sku.getFulfillmentType())) {
            throw new IllegalArgumentException("Routing buyer or platform SKU is not active and exact");
        }
    }

    private static boolean effectiveAt(LocalDateTime from, LocalDateTime to, LocalDateTime at) {
        return !from.isAfter(at) && (to == null || to.isAfter(at));
    }

    /**
     * 区分零配置的业务缺条件与重复有效配置的完整性失败，不靠异常消息猜测。
     * 设计见 docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#5-当前供给与真实自动发布。
     */
    private static <T> T requireOnly(List<T> values, String description,
                                     SupplyQualificationUnavailableException.Reason absenceReason) {
        if (values.size() != 1) {
            String message = "Routing requires exactly one " + description + ", but found " + values.size();
            if (values.isEmpty()) {
                throw new SupplyQualificationUnavailableException(absenceReason, message);
            }
            throw new IllegalStateException(message);
        }
        return values.getFirst();
    }

    private static LocalDateTime latestFactAt(RoutingInput.CandidateFacts facts) {
        return Stream.of(facts.inventory(), facts.balance(), facts.health())
                .filter(Objects::nonNull)
                .map(RoutingInput.Fact::observedAt)
                .max(Comparator.naturalOrder()).orElse(null);
    }

    public record RoutingSnapshot(Long policyId, Long policyVersionId, int policyVersionNo,
                                  byte[] configDigest, Long ruleId, String ruleCode,
                                  RoutingDecision decision) {
        public RoutingSnapshot {
            configDigest = Arrays.copyOf(configDigest, configDigest.length);
        }

        @Override
        public byte[] configDigest() {
            return Arrays.copyOf(configDigest, configDigest.length);
        }
    }

    private record CandidateSpec(Long supplierId, int candidatePriority,
                                 String inventoryCheckMode, Integer inventoryMaxAgeSeconds,
                                 String balanceCheckMode, Integer balanceMaxAgeSeconds,
                                 String healthCheckMode, Integer healthMaxAgeSeconds) {
    }

    private record MatchedRule(StdRoutingRuleDO rule) {
    }

    private record RankedRule(StdRoutingRuleDO rule, RoutingRuleScopeTier tier) {
    }

    private record ResolvedOffer(SupplierOfferDO offer, SupplierOfferVersionDO version) {
    }

    private record Eligibility(List<String> reasons, String availabilityClass,
                               String inventoryStatus, String balanceStatus, String healthStatus,
                               LocalDateTime latestFactAt) {
    }

    private record CheckResult(String snapshotStatus, String rejectionReason, boolean unknown) {
    }
}
