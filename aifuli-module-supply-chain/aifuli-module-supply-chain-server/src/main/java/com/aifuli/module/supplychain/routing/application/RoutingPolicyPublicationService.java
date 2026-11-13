package com.aifuli.module.supplychain.routing.application;

import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;

import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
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
import com.aifuli.module.supplychain.routing.domain.RoutingStrategy;
import com.aifuli.module.supplychain.routing.domain.RoutingType;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProjectMapper;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogQueryService;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProductTypeMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplierStatus;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Arrays;
import java.util.Set;

import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.*;
import static com.aifuli.module.supplychain.routing.dal.mysql.StdRoutingRuleScopeMapper.SCOPE_KIND_PLATFORM_SKU;

/**
 * 标准商品路由草稿与不可变发布入口，统一执行可信默认、SKU完整性和跨时间发布核验。
 * 版本冻结权重与schemaVersion2摘要，不修改策略身份行权重。
 * 设计见 docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#6-默认保护判重与摘要。
 */
@Service
@RequiredArgsConstructor
public class RoutingPolicyPublicationService {

    private final SupplyChainDatabaseClock databaseClock;

    private static final String TRANSACTION_MANAGER = "supplyChainTransactionManager";
    private static final String ROUTING_TYPE = RoutingType.STANDARD_PRODUCT.code();
    private static final short POLICY_ACTIVE = 10;
    private static final short POLICY_INACTIVE = 20;
    private static final short POLICY_ARCHIVED = 90;
    private static final short VERSION_DRAFT = 0;
    private static final short VERSION_PUBLISHED = 10;
    private static final short RULE_ENABLED = 10;
    private static final short RULE_DISABLED = 20;
    private static final Set<String> CHECK_MODES = Set.of("REQUIRED", "OPTIONAL", "UNSUPPORTED");
    private static final Set<String> SCOPE_MODES = Set.of("ALL", "SPECIFIED");
    private static final Set<String> ROUTE_MODES = Set.of("AUTO", "FIXED");
    private static final String GLOBAL_DEFAULT = "GLOBAL_DEFAULT";
    private static final ObjectMapper DIGEST_JSON = new ObjectMapper();

    private final SupplierRoutingPolicyMapper policyMapper;
    private final SupplierRoutingPolicyVersionMapper versionMapper;
    private final StdRoutingRuleMapper ruleMapper;
    private final StdRoutingRuleScopeMapper scopeMapper;
    private final StdRoutingCandidateMapper candidateMapper;
    private final BuyerMapper buyerMapper;
    private final BuyerProjectMapper projectMapper;
    private final ProductTypeMapper productTypeMapper;
    private final SupplierMapper supplierMapper;
    private final OutboxEventRepository outboxRepository;
    private final ProductCatalogQueryService catalogQueryService;

    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class)
    public DraftResult createDraft(CreateDraftCommand command) {
        return createDraft(command, null);
    }

    private DraftResult createDraft(CreateDraftCommand command, SupplierRoutingPolicyVersionDO predecessor) {
        validateDraftCommand(command);
        LocalDateTime now = now();
        SupplierRoutingPolicyDO policy = policyMapper.selectByCodeForUpdate(command.policyCode());
        if (policy == null) {
            throw exception(ROUTING_RULE_DEFAULT_INVALID);
        } else {
            if (!ROUTING_TYPE.equals(policy.getRoutingType()) || policy.getStatus() == POLICY_ARCHIVED) {
                throw new IllegalStateException("Routing policy cannot accept a standard-product draft");
            }
            if (!policy.getPolicyName().equals(command.policyName())) {
                throw new IllegalArgumentException("Routing policy name cannot be changed through a version draft");
            }
        }

        SupplierRoutingPolicyVersionDO latest = versionMapper.selectLatest(policy.getId());
        int versionNo = latest == null ? 1 : latest.getVersionNo() + 1;
        List<StoredRule> trustedRules = predecessorRules(policy.getId(), command.validFrom(), predecessor);
        List<ResolvedRule> resolvedRules = resolveAndValidateRules(command.rules(),
                trustedRules.stream().map(StoredRule::draft).toList());
        byte[] digest = digest(command, resolvedRules);
        SupplierRoutingPolicyVersionDO version = SupplierRoutingPolicyVersionDO.builder()
                .policyId(policy.getId()).versionNo(versionNo).versionName(command.versionName())
                .validFrom(command.validFrom()).validTo(command.validTo()).configDigest(digest)
                .stabilityWeight(command.stabilityWeight()).priceWeight(command.priceWeight())
                .timelinessWeight(command.timelinessWeight())
                .status(VERSION_DRAFT).version(0L).createdBy(command.operatorId()).createdAt(now)
                .updatedBy(command.operatorId()).updatedAt(now).build();
        versionMapper.insert(version);

        for (ResolvedRule resolved : resolvedRules) {
            RuleDraft draft = resolved.draft();
            StdRoutingRuleDO rule = StdRoutingRuleDO.builder()
                    .policyVersionId(version.getId()).ruleCode(draft.ruleCode())
                    .ruleName(draft.ruleName()).routeMode(draft.routeMode())
                    .primarySupplierId(resolved.primarySupplier() == null ? null : resolved.primarySupplier().getId())
                    .distributorMode(draft.distributorMode())
                    .projectMode(draft.projectMode())
                    .productTypeMode(draft.productTypeMode())
                    .supplierMode(draft.supplierMode())
                    .productMode(draft.productMode())
                    .maxSupplyPriceCents(draft.maxSupplyPriceCents())
                    .strategyPriority1(draft.strategy1()).strategyPriority2(draft.strategy2())
                    .strategyPriority3(draft.strategy3())
                    .rulePriority(draft.rulePriority()).status(draft.status())
                    .protectedRule(draft.protectedRule()).version(0L)
                    .createdBy(command.operatorId()).createdAt(now)
                    .updatedBy(command.operatorId()).updatedAt(now).build();
            inheritRuleMetadata(rule, draft, trustedRules, command.operatorId(), now);
            ruleMapper.insert(rule);
            insertScopes(rule.getId(), draft, command.operatorId(), now);
            for (ResolvedCandidate candidate : resolved.candidates()) {
                CandidateDraft candidateDraft = candidate.draft();
                candidateMapper.insert(StdRoutingCandidateDO.builder()
                        .ruleId(rule.getId()).supplierId(candidate.supplier().getId())
                        .candidatePriority(candidateDraft.candidatePriority())
                        .inventoryCheckMode(candidateDraft.inventoryCheckMode())
                        .inventoryMaxAgeSeconds(candidateDraft.inventoryMaxAgeSeconds())
                        .balanceCheckMode(candidateDraft.balanceCheckMode())
                        .balanceMaxAgeSeconds(candidateDraft.balanceMaxAgeSeconds())
                        .healthCheckMode(candidateDraft.healthCheckMode())
                        .healthMaxAgeSeconds(candidateDraft.healthMaxAgeSeconds())
                        .version(0L).createdBy(command.operatorId()).createdAt(now)
                        .updatedBy(command.operatorId()).updatedAt(now).build());
            }
        }
        return new DraftResult(policy.getId(), version.getId(), versionNo,
                HexFormat.of().formatHex(digest));
    }

    private void insertScopes(Long ruleId, RuleDraft draft, Long operatorId, LocalDateTime now) {
        insertScopeLines(ruleId, "DISTRIBUTOR", draft.distributorCodes(), operatorId, now);
        insertScopeLines(ruleId, "PROJECT", draft.projectCodes(), operatorId, now);
        insertScopeLines(ruleId, "PRODUCT_TYPE", draft.productTypeCodes(), operatorId, now);
        insertScopeLines(ruleId, SCOPE_KIND_PLATFORM_SKU, draft.skuCodes(), operatorId, now);
    }

    private void insertScopeLines(Long ruleId, String kind, List<String> codes, Long operatorId, LocalDateTime now) {
        for (String code : codes) {
            scopeMapper.insert(StdRoutingRuleScopeDO.builder()
                    .ruleId(ruleId).scopeKind(kind).scopeCode(code).createdAt(now).build());
        }
    }

    /**
     * 关闭旧生效版本的 valid_to，再以完整规则集 createDraft + publish（同一事务）。
     * 不得改写已发布版本内的规则/范围/候选行；仅 UPDATE 旧版本区间终点。
     * 设计见 {@code docs/superpowers/specs/2026-09-23-order-frontend-alignment-and-routing-prd-model-design.md#55}。
     */
    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class)
    public SuccessorPublishResult publishSuccessorStandardProductRules(SuccessorPublishCommand command) {
        validateSuccessorCommand(command);
        SupplierRoutingPolicyVersionDO closing = null;
        if (command.closeVersionId() != null) {
            closing = versionMapper.selectByIdForUpdate(command.closeVersionId());
            if (closing == null || closing.getStatus() != VERSION_PUBLISHED
                    || closing.getVersion() != command.closeExpectedVersion()) {
                throw new IllegalStateException("Routing policy version cannot be closed for successor publish");
            }
            if (!command.effectiveAt().isAfter(closing.getValidFrom())) {
                throw new IllegalStateException(
                        "Routing policy version effective interval cannot close at or before valid_from");
            }
        }

        SupplierRoutingPolicyDO policy = policyMapper.selectByCodeForUpdate(command.policyCode());
        if (policy == null) {
            if (closing != null) {
                throw new IllegalStateException(
                        "Closing routing policy version does not belong to policy code " + command.policyCode());
            }
            throw exception(ROUTING_RULE_DEFAULT_INVALID);
        }
        if (closing != null && !closing.getPolicyId().equals(policy.getId())) {
            throw new IllegalStateException(
                    "Closing routing policy version does not belong to policy code " + command.policyCode());
        }
        if (closing != null) {
            LocalDateTime stamp = now();
            closing.setValidTo(command.effectiveAt());
            closing.setUpdatedBy(command.operatorId());
            closing.setUpdatedAt(stamp);
            if (versionMapper.updateById(closing) != 1) {
                throw new IllegalStateException("Routing policy version close lost optimistic lock");
            }
        }

        DraftResult draft = createDraft(new CreateDraftCommand(
                command.policyCode(), command.policyName(),
                "规则页保存 " + command.effectiveAt(),
                command.effectiveAt(), null, command.rules(), command.operatorId(),
                command.stabilityWeight(), command.priceWeight(), command.timelinessWeight()), closing);
        // createDraft 插入时乐观锁 version 固定为 0；本方法经 this 自调用，与外层同一事务。
        PublishResult published = publish(new PublishCommand(
                draft.policyVersionId(), 0L, "管理端路由规则页保存",
                command.operatorId(), command.traceId(), null, null), closing);
        return new SuccessorPublishResult(published.policyCode(), published.policyVersionId(),
                published.versionNo());
    }

    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class)
    public PublishResult publish(PublishCommand command) {
        return publish(command, null);
    }

    private PublishResult publish(PublishCommand command, SupplierRoutingPolicyVersionDO predecessor) {
        if (command.policyVersionId() == null || command.expectedVersion() < 0
                || command.operatorId() == null || isBlank(command.publishReason())
                || isBlank(command.traceId())) {
            throw new IllegalArgumentException("Routing policy publication command is incomplete");
        }
        SupplierRoutingPolicyVersionDO version = versionMapper.selectByIdForUpdate(command.policyVersionId());
        if (version == null || version.getStatus() != VERSION_DRAFT
                || version.getVersion() != command.expectedVersion()) {
            throw new IllegalStateException("Routing policy version is not an expected draft");
        }
        SupplierRoutingPolicyDO policy = policyMapper.selectByIdForUpdate(version.getPolicyId());
        if (policy == null || policy.getStatus() == POLICY_ARCHIVED
                || !ROUTING_TYPE.equals(policy.getRoutingType())) {
            throw new IllegalStateException("Routing policy is not publishable");
        }
        requireNoPublishedOverlap(version, versionMapper.selectPublished(policy.getId()));
        List<SupplierRoutingPolicyDO> active = policyMapper.selectActiveByType(ROUTING_TYPE);
        if (active.stream().anyMatch(item -> !item.getId().equals(policy.getId()))) {
            throw new IllegalStateException("Another standard-product routing policy is active");
        }
        requireVersionWeights(version);
        List<StoredRule> storedRules = readRules(version.getId());
        List<StoredRule> trustedRules = predecessorRules(policy.getId(), version.getValidFrom(), predecessor);
        List<ResolvedRule> resolved = resolveAndValidateRules(
                storedRules.stream().map(StoredRule::draft).toList(),
                trustedRules.stream().map(StoredRule::draft).toList());
        byte[] actualDigest = digest(new CreateDraftCommand(policy.getPolicyCode(), policy.getPolicyName(),
                version.getVersionName(), version.getValidFrom(), version.getValidTo(),
                resolved.stream().map(ResolvedRule::draft).toList(), version.getCreatedBy(),
                version.getStabilityWeight(), version.getPriceWeight(), version.getTimelinessWeight()), resolved);
        if (!Arrays.equals(actualDigest, version.getConfigDigest())) {
            throw exception(ROUTING_RULE_VERSION_CONFLICT);
        }

        // 发布时的前驱可能晚于建草稿时；编辑事实取配置提交者，不取本次发布者。
        // 显式set允许继承历史空用户值，不能让ORM忽略null后残留草稿操作人。
        // 设计见 docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#73-规则编辑元数据。
        for (StoredRule stored : storedRules) {
            StdRoutingRuleDO rule = stored.row();
            inheritRuleMetadata(rule, stored.draft(), trustedRules, version.getCreatedBy(), version.getCreatedAt());
            ruleMapper.update(null, new LambdaUpdateWrapper<StdRoutingRuleDO>()
                    .eq(StdRoutingRuleDO::getId, rule.getId())
                    .set(StdRoutingRuleDO::getCreatedBy, rule.getCreatedBy())
                    .set(StdRoutingRuleDO::getCreatedAt, rule.getCreatedAt())
                    .set(StdRoutingRuleDO::getUpdatedBy, rule.getUpdatedBy())
                    .set(StdRoutingRuleDO::getUpdatedAt, rule.getUpdatedAt()));
        }
        LocalDateTime now = now();
        version.setStatus(VERSION_PUBLISHED);
        version.setPublishReason(command.publishReason());
        version.setPublishedBy(command.operatorId());
        version.setPublishedAt(now);
        version.setUpdatedBy(command.operatorId());
        version.setUpdatedAt(now);
        if (versionMapper.updateById(version) != 1) {
            throw new IllegalStateException("Routing policy version publication lost optimistic lock");
        }

        policy.setStatus(POLICY_ACTIVE);
        policy.setActiveFlag((short) 1);
        policy.setUpdatedBy(command.operatorId());
        policy.setUpdatedAt(now);
        if (policyMapper.updateById(policy) != 1) {
            throw new IllegalStateException("Routing policy activation lost optimistic lock");
        }
        outboxRepository.appendLocal("ROUTING_POLICY", policy.getPolicyCode(), policy.getVersion(),
                "ROUTING_POLICY_PUBLISHED", "supply-availability-recalculation",
                new PolicyPublishedPayload(policy.getPolicyCode(), version.getId(), version.getVersionNo(),
                        HexFormat.of().formatHex(version.getConfigDigest())),
                command.traceId(), command.correlationId(), command.causationId(), now);
        return new PublishResult(policy.getPolicyCode(), version.getId(), version.getVersionNo(),
                policy.getVersion(), HexFormat.of().formatHex(version.getConfigDigest()));
    }

    private List<ResolvedRule> resolveAndValidateRules(List<RuleDraft> rules, List<RuleDraft> trustedRules) {
        validateDefault(rules, trustedRules);
        Set<String> ruleCodes = new HashSet<>();
        Set<RoutingRuleScopeKey> enabledScopeKeys = new HashSet<>();
        Set<String> enabledNames = new HashSet<>();
        List<ResolvedRule> result = new ArrayList<>();
        for (RuleDraft rule : rules) {
            validateRuleStructure(rule, ruleCodes);
            if (rule.status() == RULE_ENABLED) {
                if (!enabledScopeKeys.add(scopeKey(rule))) {
                    throw exception(ROUTING_RULE_SCOPE_DUPLICATED);
                }
                if (!enabledNames.add(rule.ruleName().trim())) {
                    throw exception(ROUTING_RULE_NAME_DUPLICATED);
                }
            }
            if (!GLOBAL_DEFAULT.equals(rule.ruleCode())) {
                List<String> retained = trustedRules.stream()
                        .filter(old -> old.ruleCode().equals(rule.ruleCode()))
                        .findFirst().map(RuleDraft::skuCodes).orElse(List.of());
                catalogQueryService.validateRoutingProducts(rule.skuCodes(), retained,
                        new ProductCatalogQueryService.RoutingProductQuery(rule.distributorCodes(),
                                rule.projectCodes(), rule.productTypeCodes(), null, null, null));
            }
            SupplierDO primary = rule.primarySupplierCode() == null ? null
                    : requireActiveStandardSupplier(rule.primarySupplierCode());
            // 普通规则的目录引用与项目归属已由catalog在本边界一次核对；默认规范形状不带范围。
            List<ResolvedCandidate> candidates = new ArrayList<>();
            Set<String> supplierCodes = new HashSet<>();
            for (CandidateDraft candidate : rule.candidates()) {
                validateCandidate(candidate);
                if (!supplierCodes.add(candidate.supplierCode())) {
                    throw new IllegalArgumentException("Duplicate supplier in routing rule: "
                            + candidate.supplierCode());
                }
                candidates.add(new ResolvedCandidate(candidate,
                        requireActiveStandardSupplier(candidate.supplierCode())));
            }
            result.add(new ResolvedRule(rule, primary, List.copyOf(candidates)));
        }
        return List.copyOf(result);
    }

    private void validateRuleStructure(RuleDraft rule, Set<String> ruleCodes) {
        if (isBlank(rule.ruleCode()) || isBlank(rule.ruleName()) || !ROUTE_MODES.contains(rule.routeMode())
                || !SCOPE_MODES.contains(rule.distributorMode())
                || !SCOPE_MODES.contains(rule.projectMode())
                || !SCOPE_MODES.contains(rule.productTypeMode())
                || !SCOPE_MODES.contains(rule.supplierMode())
                || rule.rulePriority() < 0 || rule.status() != RULE_ENABLED && rule.status() != RULE_DISABLED
                || !ruleCodes.add(rule.ruleCode())) {
            throw new IllegalArgumentException("Routing rule is incomplete or duplicated: " + rule.ruleCode());
        }
        RoutingRuleScopeTier.require(rule.distributorMode(), rule.projectMode(),
                rule.productTypeMode(), rule.supplierMode());
        if (isBlank(rule.strategy1()) || isBlank(rule.strategy2()) || isBlank(rule.strategy3())
                || !isValidStrategyPermutation(rule.strategy1(), rule.strategy2(), rule.strategy3())) {
            throw new IllegalArgumentException("Routing rule strategies must be a permutation: " + rule.ruleCode());
        }
        if ("SPECIFIED".equals(rule.distributorMode()) && rule.distributorCodes().isEmpty()) {
            throw new IllegalArgumentException("Routing rule distributor scope is empty: " + rule.ruleCode());
        }
        if ("SPECIFIED".equals(rule.projectMode()) && rule.projectCodes().isEmpty()) {
            throw new IllegalArgumentException("Routing rule project scope is empty: " + rule.ruleCode());
        }
        if ("SPECIFIED".equals(rule.productTypeMode()) && rule.productTypeCodes().isEmpty()) {
            throw new IllegalArgumentException("Routing rule product type scope is empty: " + rule.ruleCode());
        }
        if ("FIXED".equals(rule.routeMode())) {
            if (isBlank(rule.primarySupplierCode())) {
                throw new IllegalArgumentException("Fixed routing rule lacks primary supplier: " + rule.ruleCode());
            }
            if (!rule.supplierCodes().isEmpty() || !rule.candidates().isEmpty()
                    || !"SPECIFIED".equals(rule.distributorMode())
                    || !"SPECIFIED".equals(rule.projectMode())
                    || !"SPECIFIED".equals(rule.productTypeMode())
                    || !"SPECIFIED".equals(rule.supplierMode())) {
                throw new IllegalArgumentException("Fixed routing rule must not carry candidates: " + rule.ruleCode());
            }
        } else if ("SPECIFIED".equals(rule.supplierMode()) && rule.supplierCodes().size() < 2) {
            throw new IllegalArgumentException("Auto specified routing rule needs at least 2 suppliers: "
                    + rule.ruleCode());
        }
        if ((rule.maxSupplyPriceCents() != null && rule.maxSupplyPriceCents() <= 0)) {
            throw new IllegalArgumentException("Routing rule max supply price must be positive: " + rule.ruleCode());
        }
        if ("ALL".equals(rule.distributorMode()) && !rule.distributorCodes().isEmpty()
                || "ALL".equals(rule.projectMode()) && !rule.projectCodes().isEmpty()
                || "ALL".equals(rule.productTypeMode()) && !rule.productTypeCodes().isEmpty()
                || "ALL".equals(rule.supplierMode()) && !rule.supplierCodes().isEmpty()) {
            throw exception(ROUTING_RULE_SCOPE_UNSUPPORTED);
        }
        if ("AUTO".equals(rule.routeMode()) && (rule.primarySupplierCode() != null
                || !new HashSet<>(rule.supplierCodes()).equals(rule.candidates().stream()
                .map(CandidateDraft::supplierCode).collect(java.util.stream.Collectors.toSet())))) {
            throw exception(ROUTING_RULE_SCOPE_UNSUPPORTED);
        }
    }

    private static boolean isValidStrategyPermutation(String first, String second, String third) {
        try {
            RoutingStrategy.valueOf(first);
            RoutingStrategy.valueOf(second);
            RoutingStrategy.valueOf(third);
        } catch (IllegalArgumentException exception) {
            return false;
        }
        return new HashSet<>(List.of(first, second, third)).size() == 3;
    }

    private static RoutingRuleScopeKey scopeKey(RuleDraft rule) {
        return RoutingRuleScopeKey.of(rule.distributorMode(), rule.distributorCodes(),
                rule.projectMode(), rule.projectCodes(), rule.productTypeMode(), rule.productTypeCodes(),
                rule.productMode(), rule.skuCodes(), rule.routeMode(), rule.supplierMode(),
                rule.supplierCodes(), rule.primarySupplierCode());
    }

    /** 前驱按生效起点而非版本号选择；后继入口显式传入已锁定的closeVersion，不能偷换保留资格。 */
    private List<StoredRule> predecessorRules(Long policyId, LocalDateTime validFrom,
                                             SupplierRoutingPolicyVersionDO predecessor) {
        SupplierRoutingPolicyVersionDO trusted = predecessor != null ? predecessor
                : versionMapper.selectPublished(policyId).stream()
                .filter(version -> version.getValidFrom().isBefore(validFrom))
                .max(Comparator.comparing(SupplierRoutingPolicyVersionDO::getValidFrom)
                        .thenComparing(SupplierRoutingPolicyVersionDO::getId)).orElse(null);
        return trusted == null ? List.of() : readRules(trusted.getId());
    }

    private static void validateDefault(List<RuleDraft> rules, List<RuleDraft> trustedRules) {
        List<RuleDraft> defaults = rules.stream().filter(rule -> GLOBAL_DEFAULT.equals(rule.ruleCode())).toList();
        List<RuleDraft> trusted = trustedRules.stream()
                .filter(rule -> GLOBAL_DEFAULT.equals(rule.ruleCode())).toList();
        if (defaults.size() != 1 || trusted.size() != 1 || !canonicalDefault(trusted.getFirst())
                || !defaults.getFirst().protectedRule()) {
            throw exception(ROUTING_RULE_DEFAULT_INVALID);
        }
        RuleDraft current = defaults.getFirst();
        RuleDraft original = trusted.getFirst();
        if (!canonicalDefault(current) || !Objects.equals(current.ruleName(), original.ruleName())
                || current.rulePriority() != original.rulePriority()
                || !Objects.equals(current.maxSupplyPriceCents(), original.maxSupplyPriceCents())) {
            throw exception(ROUTING_RULE_PROTECTED);
        }
        for (RuleDraft rule : rules) {
            if (GLOBAL_DEFAULT.equals(rule.ruleCode())) {
                continue;
            }
            if (rule.protectedRule() || !RoutingRuleScopeMode.SPECIFIED.name().equals(rule.productMode())) {
                throw exception(ROUTING_RULE_DEFAULT_INVALID);
            }
            if (rule.skuCodes().isEmpty()) {
                throw exception(ROUTING_RULE_PRODUCTS_REQUIRED);
            }
        }
    }

    private static boolean canonicalDefault(RuleDraft rule) {
        return rule.protectedRule() && "AUTO".equals(rule.routeMode()) && rule.status() == RULE_ENABLED
                && "ALL".equals(rule.distributorMode()) && rule.distributorCodes().isEmpty()
                && "ALL".equals(rule.projectMode()) && rule.projectCodes().isEmpty()
                && "ALL".equals(rule.productTypeMode()) && rule.productTypeCodes().isEmpty()
                && "ALL".equals(rule.supplierMode()) && rule.supplierCodes().isEmpty()
                && "ALL".equals(rule.productMode()) && rule.skuCodes().isEmpty()
                && rule.primarySupplierCode() == null && rule.candidates().isEmpty();
    }

    /** 数据库草稿重建为同一业务表达，发布复核不再维护第二套判重或完整性规则。 */
    private List<StoredRule> readRules(Long versionId) {
        List<StoredRule> result = new ArrayList<>();
        List<StdRoutingRuleDO> rules = ruleMapper.selectByPolicyVersionId(versionId);
        List<Long> ruleIds = rules.stream().map(StdRoutingRuleDO::getId).toList();
        Map<Long, List<StdRoutingRuleScopeDO>> scopesByRule = scopeMapper.selectByRuleIds(ruleIds).stream()
                .collect(java.util.stream.Collectors.groupingBy(StdRoutingRuleScopeDO::getRuleId));
        Map<Long, List<StdRoutingCandidateDO>> candidatesByRule = candidateMapper.selectByRuleIds(ruleIds).stream()
                .collect(java.util.stream.Collectors.groupingBy(StdRoutingCandidateDO::getRuleId));
        for (StdRoutingRuleDO rule : rules) {
            List<StdRoutingRuleScopeDO> scopes = scopesByRule.getOrDefault(rule.getId(), List.of());
            List<StdRoutingCandidateDO> candidates = candidatesByRule.getOrDefault(rule.getId(), List.of());
            List<CandidateDraft> candidateDrafts = new ArrayList<>();
            for (StdRoutingCandidateDO candidate : candidates) {
                candidateDrafts.add(new CandidateDraft(supplierCode(candidate.getSupplierId()),
                        candidate.getCandidatePriority(), candidate.getInventoryCheckMode(),
                        candidate.getInventoryMaxAgeSeconds(), candidate.getBalanceCheckMode(),
                        candidate.getBalanceMaxAgeSeconds(), candidate.getHealthCheckMode(),
                        candidate.getHealthMaxAgeSeconds()));
            }
            result.add(new StoredRule(rule, new RuleDraft(rule.getRuleCode(), rule.getRuleName(), rule.getRouteMode(),
                    rule.getPrimarySupplierId() == null ? null : supplierCode(rule.getPrimarySupplierId()),
                    rule.getDistributorMode(), scopeCodes(scopes, "DISTRIBUTOR"),
                    rule.getProjectMode(), scopeCodes(scopes, "PROJECT"),
                    rule.getProductTypeMode(), scopeCodes(scopes, "PRODUCT_TYPE"),
                    rule.getSupplierMode(), candidateDrafts.stream().map(CandidateDraft::supplierCode).toList(),
                    rule.getProductMode(), scopeCodes(scopes, SCOPE_KIND_PLATFORM_SKU),
                    rule.getMaxSupplyPriceCents(), rule.getStrategyPriority1(), rule.getStrategyPriority2(),
                    rule.getStrategyPriority3(), rule.getRulePriority(), rule.getStatus(),
                    Boolean.TRUE.equals(rule.getProtectedRule()), candidateDrafts)));
        }
        return List.copyOf(result);
    }

    /** 同编码承接可信创建事实；仅规则业务内容变化才产生新的编辑事实。 */
    private static void inheritRuleMetadata(StdRoutingRuleDO rule, RuleDraft draft, List<StoredRule> trustedRules,
                                            Long operatorId, LocalDateTime submittedAt) {
        StoredRule previous = trustedRules.stream().filter(item -> item.draft().ruleCode().equals(draft.ruleCode()))
                .findFirst().orElse(null);
        rule.setCreatedBy(previous == null ? operatorId : previous.row().getCreatedBy());
        rule.setCreatedAt(previous == null ? submittedAt : previous.row().getCreatedAt());
        boolean unchanged = previous != null && canonicalRule(draft).equals(canonicalRule(previous.draft()));
        rule.setUpdatedBy(unchanged ? previous.row().getUpdatedBy() : operatorId);
        rule.setUpdatedAt(unchanged ? previous.row().getUpdatedAt() : submittedAt);
    }

    /** 库内业务表达与可信元数据成对读取，不把历史身份暴露到客户端草稿。 */
    private record StoredRule(StdRoutingRuleDO row, RuleDraft draft) {
    }

    private String supplierCode(Long supplierId) {
        SupplierDO supplier = supplierMapper.selectById(supplierId);
        if (supplier == null) {
            throw exception(ROUTING_RULE_SCOPE_UNSUPPORTED);
        }
        return supplier.getSupplierCode();
    }

    private static List<String> scopeCodes(List<StdRoutingRuleScopeDO> scopes, String kind) {
        return scopes.stream()
                .filter(scope -> kind.equals(scope.getScopeKind()))
                .map(StdRoutingRuleScopeDO::getScopeCode).distinct().sorted().toList();
    }

    private SupplierDO requireActiveStandardSupplier(String supplierCode) {
        SupplierDO supplier = supplierMapper.selectByCode(supplierCode);
        if (supplier == null || supplier.getStatus() != SupplierStatus.ACTIVE.getCode()
                || !"STANDARD_SUPPLIER".equals(supplier.getSupplierType())) {
            throw new IllegalArgumentException("Active standard supplier does not exist: " + supplierCode);
        }
        return supplier;
    }

    private static void requireNoPublishedOverlap(SupplierRoutingPolicyVersionDO draft,
                                                  List<SupplierRoutingPolicyVersionDO> published) {
        boolean overlap = published.stream().anyMatch(existing ->
                startsBeforeEnd(draft.getValidFrom(), existing.getValidTo())
                        && startsBeforeEnd(existing.getValidFrom(), draft.getValidTo()));
        if (overlap) {
            throw new IllegalStateException("Routing policy version effective interval overlaps a published version");
        }
    }

    private static boolean startsBeforeEnd(LocalDateTime start, LocalDateTime end) {
        return end == null || start.isBefore(end);
    }

    private static void validateDraftCommand(CreateDraftCommand command) {
        requireWeights(command.stabilityWeight(), command.priceWeight(), command.timelinessWeight());
        if (isBlank(command.policyCode()) || isBlank(command.policyName())
                || isBlank(command.versionName()) || command.validFrom() == null
                || (command.validTo() != null && !command.validTo().isAfter(command.validFrom()))
                || command.operatorId() == null || command.rules() == null || command.rules().isEmpty()
                || command.stabilityWeight() + command.priceWeight() + command.timelinessWeight()
                        != RoutingRuleSaveSupport.WEIGHT_SUM) {
            throw new IllegalArgumentException("Routing policy draft command is incomplete");
        }
    }

    private static void validateSuccessorCommand(SuccessorPublishCommand command) {
        requireWeights(command.stabilityWeight(), command.priceWeight(), command.timelinessWeight());
        if (command == null || isBlank(command.policyCode()) || isBlank(command.policyName())
                || command.operatorId() == null || isBlank(command.traceId())
                || command.rules() == null || command.rules().isEmpty()
                || command.effectiveAt() == null || command.closeExpectedVersion() < 0
                || command.stabilityWeight() + command.priceWeight() + command.timelinessWeight()
                        != RoutingRuleSaveSupport.WEIGHT_SUM) {
            throw new IllegalArgumentException("Routing policy successor publish command is incomplete");
        }
    }

    private static void validateCandidate(CandidateDraft candidate) {
        if (candidate == null || isBlank(candidate.supplierCode()) || candidate.candidatePriority() < 0) {
            throw new IllegalArgumentException("Routing candidate is incomplete");
        }
        requireCheckMode(candidate.inventoryCheckMode(), candidate.inventoryMaxAgeSeconds(), "inventory");
        requireCheckMode(candidate.balanceCheckMode(), candidate.balanceMaxAgeSeconds(), "balance");
        requireCheckMode(candidate.healthCheckMode(), candidate.healthMaxAgeSeconds(), "health");
    }

    private static void requireCheckMode(String mode, Integer maxAge, String factName) {
        if (!CHECK_MODES.contains(mode)
                || ("UNSUPPORTED".equals(mode) && maxAge != null)
                || (!"UNSUPPORTED".equals(mode) && (maxAge == null || maxAge <= 0))) {
            throw new IllegalArgumentException("Invalid " + factName + " check mode");
        }
    }

    private static byte[] digest(CreateDraftCommand command, List<ResolvedRule> resolvedRules) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("digestSchemaVersion", 2);
        canonical.put("policyCode", command.policyCode());
        canonical.put("versionName", command.versionName());
        // 摘要覆盖DATETIME(3)的完整生效边界，不能沿HTTP秒级展示格式丢弃毫秒。
        var timeFormat = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS");
        canonical.put("validFrom", command.validFrom().format(timeFormat));
        canonical.put("validTo", command.validTo() == null ? null : command.validTo().format(timeFormat));
        Map<String, Object> weights = new LinkedHashMap<>();
        weights.put("stability", command.stabilityWeight());
        weights.put("price", command.priceWeight());
        weights.put("timeliness", command.timelinessWeight());
        canonical.put("weights", weights);
        List<Map<String, Object>> rules = new ArrayList<>();
        resolvedRules.stream().sorted(Comparator.comparing(item -> item.draft().ruleCode()))
                .forEach(rule -> rules.add(canonicalRule(rule.draft())));
        canonical.put("rules", rules);
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(DIGEST_JSON.writeValueAsString(canonical).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException | JsonProcessingException exception) {
            throw new IllegalStateException("Cannot encode routing configuration digest", exception);
        }
    }

    /** 摘要与D4内容比较共用业务字段口径，不包括版本权重和编辑/发布元数据。 */
    private static Map<String, Object> canonicalRule(RuleDraft draft) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("ruleCode", draft.ruleCode());
        item.put("ruleName", draft.ruleName());
        item.put("routeMode", draft.routeMode());
        item.put("primarySupplierCode", draft.primarySupplierCode());
        item.put("distributorMode", draft.distributorMode());
        item.put("distributorCodes", draft.distributorCodes().stream().sorted().toList());
        item.put("projectMode", draft.projectMode());
        item.put("projectCodes", draft.projectCodes().stream().sorted().toList());
        item.put("productTypeMode", draft.productTypeMode());
        item.put("productTypeCodes", draft.productTypeCodes().stream().sorted().toList());
        item.put("supplierMode", draft.supplierMode());
        item.put("supplierCodes", draft.supplierCodes().stream().sorted().toList());
        item.put("productMode", draft.productMode());
        item.put("skuCodes", draft.skuCodes().stream().sorted().toList());
        item.put("maxSupplyPriceCents", draft.maxSupplyPriceCents());
        item.put("strategy1", draft.strategy1());
        item.put("strategy2", draft.strategy2());
        item.put("strategy3", draft.strategy3());
        item.put("rulePriority", draft.rulePriority());
        item.put("status", draft.status());
        item.put("protectedRule", draft.protectedRule());
        item.put("candidates", draft.candidates().stream()
                .sorted(Comparator.comparing(CandidateDraft::supplierCode)).toList());
        return item;
    }

    private static void requireVersionWeights(SupplierRoutingPolicyVersionDO version) {
        if (version.getStabilityWeight() == null || version.getPriceWeight() == null
                || version.getTimelinessWeight() == null) {
            throw exception(ROUTING_POLICY_WEIGHT_SNAPSHOT_MISSING);
        }
        requireWeights(version.getStabilityWeight(), version.getPriceWeight(), version.getTimelinessWeight());
    }

    private static void requireWeights(int stability, int price, int timeliness) {
        if (stability < 0 || stability > RoutingRuleSaveSupport.WEIGHT_SUM
                || price < 0 || price > RoutingRuleSaveSupport.WEIGHT_SUM
                || timeliness < 0 || timeliness > RoutingRuleSaveSupport.WEIGHT_SUM
                || stability + price + timeliness != RoutingRuleSaveSupport.WEIGHT_SUM) {
            throw exception(ROUTING_RULE_WEIGHTS_INVALID);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private LocalDateTime now() {
        return databaseClock.now();
    }

    public record CreateDraftCommand(String policyCode, String policyName, String versionName,
                                     LocalDateTime validFrom, LocalDateTime validTo,
                                     List<RuleDraft> rules, Long operatorId,
                                     int stabilityWeight, int priceWeight, int timelinessWeight) {
        public CreateDraftCommand {
            rules = rules == null ? null : List.copyOf(rules);
            // 入库与签名共用同一毫秒精度，避免JDBC/数据库对更高精度值的舍入造成重建漂移。
            validFrom = validFrom == null ? null : validFrom.truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
            validTo = validTo == null ? null : validTo.truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        }
    }

    /**
     * PRD 四级范围规则草稿。supplierCodes 为 AUTO+SPECIFIED 的有序候选；
     * FIXED 时 primarySupplierCode 必填且 supplierCodes 为空。
     */
    public record RuleDraft(String ruleCode, String ruleName, String routeMode, String primarySupplierCode,
                            String distributorMode, List<String> distributorCodes,
                            String projectMode, List<String> projectCodes,
                            String productTypeMode, List<String> productTypeCodes,
                            String supplierMode, List<String> supplierCodes,
                            String productMode, List<String> skuCodes,
                            Long maxSupplyPriceCents,
                            String strategy1, String strategy2, String strategy3,
                            int rulePriority, short status, boolean protectedRule,
                            List<CandidateDraft> candidates) {
        public RuleDraft {
            distributorCodes = normalizeCodes(distributorCodes);
            projectCodes = normalizeCodes(projectCodes);
            productTypeCodes = normalizeCodes(productTypeCodes);
            supplierCodes = normalizeCodes(supplierCodes);
            skuCodes = normalizeCodes(skuCodes);
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
        }
    }

    private static List<String> normalizeCodes(List<String> codes) {
        return codes == null ? List.of() : codes.stream().filter(Objects::nonNull)
                .map(String::trim).filter(code -> !code.isEmpty()).distinct().toList();
    }

    public record CandidateDraft(String supplierCode, int candidatePriority,
                                 String inventoryCheckMode, Integer inventoryMaxAgeSeconds,
                                 String balanceCheckMode, Integer balanceMaxAgeSeconds,
                                 String healthCheckMode, Integer healthMaxAgeSeconds) {
    }

    public record PublishCommand(Long policyVersionId, long expectedVersion, String publishReason,
                                 Long operatorId, String traceId,
                                 String correlationId, String causationId) {
    }

    public record DraftResult(Long policyId, Long policyVersionId,
                              int versionNo, String configDigestHex) {
    }

    public record PublishResult(String policyCode, Long policyVersionId, int versionNo,
                                long policyAggregateVersion, String configDigestHex) {
    }

    /** 后继发布结果：新生效版本身份。 */
    public record SuccessorPublishResult(String policyCode, Long policyVersionId, int versionNo) {
    }

    /**
     * 后继发布命令：rules为完整规则集，closeVersionId为可信前驱；缺合法默认不得引导首发。
     * 三权只冻结到新版本，不回写策略身份行。
     */
    public record SuccessorPublishCommand(String policyCode, String policyName,
                                          Long operatorId, String traceId,
                                          List<RuleDraft> rules,
                                          Long closeVersionId, long closeExpectedVersion,
                                          LocalDateTime effectiveAt,
                                          int stabilityWeight, int priceWeight, int timelinessWeight) {
        public SuccessorPublishCommand {
            rules = rules == null ? null : List.copyOf(rules);
            effectiveAt = effectiveAt == null ? null : effectiveAt.truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        }
    }

    public record PolicyPublishedPayload(String policyCode, Long policyVersionId,
                                         int versionNo, String configDigestHex) {
    }

    private record ResolvedRule(RuleDraft draft, SupplierDO primarySupplier,
                                List<ResolvedCandidate> candidates) {
    }

    private record ResolvedCandidate(CandidateDraft draft, SupplierDO supplier) {
    }
}
