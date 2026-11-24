package com.aifuli.module.supplychain.routing.application;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.routing.dal.dataobject.StdRoutingRuleDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.StdRoutingRuleScopeDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.SupplierRoutingPolicyDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.SupplierRoutingPolicyVersionDO;
import com.aifuli.module.supplychain.routing.dal.mysql.StdRoutingCandidateMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.StdRoutingRuleMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.StdRoutingRuleScopeMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.SupplierRoutingPolicyMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.SupplierRoutingPolicyVersionMapper;
import com.aifuli.module.supplychain.routing.domain.RoutingType;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProjectDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProjectMapper;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerStatus;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProductTypeMapper;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogQueryService;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ROUTING_RULE_PROJECT_BUYER_MISMATCH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 后继发布：关闭版本必须归属 command.policyCode 对应策略（PRD 四级范围模型）。
 * 设计见 {@code docs/superpowers/specs/2026-09-23-order-frontend-alignment-and-routing-prd-model-design.md#55-保存校验}。
 */
class RoutingPolicyPublicationSuccessorOwnershipTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 9, 23, 10, 50);
    private static final LocalDateTime VALID_FROM = NOW.minusHours(1);
    private static final String POLICY_CODE = "STANDARD_PRODUCT_PRIMARY";
    private static final String POLICY_NAME = "标准商品供给路由";

    private final SupplyChainDatabaseClock databaseClock = mock(SupplyChainDatabaseClock.class);
    private final SupplierRoutingPolicyMapper policyMapper = mock(SupplierRoutingPolicyMapper.class);
    private final SupplierRoutingPolicyVersionMapper versionMapper =
            mock(SupplierRoutingPolicyVersionMapper.class);
    private final StdRoutingRuleMapper ruleMapper = mock(StdRoutingRuleMapper.class);
    private final StdRoutingRuleScopeMapper scopeMapper = mock(StdRoutingRuleScopeMapper.class);
    private final StdRoutingCandidateMapper candidateMapper = mock(StdRoutingCandidateMapper.class);
    private final BuyerMapper buyerMapper = mock(BuyerMapper.class);
    private final BuyerProjectMapper projectMapper = mock(BuyerProjectMapper.class);
    private final ProductCatalogQueryService catalog = mock(ProductCatalogQueryService.class);
    private RoutingPolicyPublicationService service;

    @BeforeEach
    void setUp() {
        service = new RoutingPolicyPublicationService(
                databaseClock, policyMapper, versionMapper,
                ruleMapper, scopeMapper, candidateMapper,
                buyerMapper, projectMapper,
                mock(ProductTypeMapper.class), mock(SupplierMapper.class),
                mock(OutboxEventRepository.class), catalog);
        when(databaseClock.now()).thenReturn(NOW);
    }

    @Test
    void rejectsDraftWithoutTrustedPublishedDefaultBeforeWritingAnything() {
        when(policyMapper.selectByCodeForUpdate(POLICY_CODE)).thenReturn(null);
        assertThatThrownBy(() -> service.createDraft(new RoutingPolicyPublicationService.CreateDraftCommand(
                POLICY_CODE, POLICY_NAME, "不能自行初始化", NOW, null,
                List.of(autoAllSuppliersRule("RR_NEW", "普通规则")), 1L, 40, 30, 30)))
                .isInstanceOf(ServiceException.class);
        org.mockito.Mockito.verifyNoInteractions(ruleMapper, scopeMapper, candidateMapper);
    }

    @Test
    void rejectsCloseVersionBelongingToAnotherPolicy() {
        SupplierRoutingPolicyVersionDO closing = SupplierRoutingPolicyVersionDO.builder()
                .id(100L).policyId(9L).versionNo(1).validFrom(VALID_FROM)
                .status((short) 10).version(1L).build();
        when(versionMapper.selectByIdForUpdate(100L)).thenReturn(closing);
        when(policyMapper.selectByCodeForUpdate(POLICY_CODE))
                .thenReturn(SupplierRoutingPolicyDO.builder()
                        .id(1L).policyCode(POLICY_CODE)
                        .policyName(POLICY_NAME).status((short) 10).version(0L).build());

        assertThatThrownBy(() -> service.publishSuccessorStandardProductRules(command()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not belong to policy code " + POLICY_CODE);

        verify(versionMapper).selectByIdForUpdate(100L);
        verify(policyMapper).selectByCodeForUpdate(POLICY_CODE);
        verifyNoMoreInteractions(versionMapper);
    }

    @Test
    void rejectsCloseVersionWhenPolicyCodeMissing() {
        SupplierRoutingPolicyVersionDO closing = SupplierRoutingPolicyVersionDO.builder()
                .id(100L).policyId(9L).versionNo(1).validFrom(VALID_FROM)
                .status((short) 10).version(1L).build();
        when(versionMapper.selectByIdForUpdate(100L)).thenReturn(closing);
        when(policyMapper.selectByCodeForUpdate(POLICY_CODE)).thenReturn(null);

        assertThatThrownBy(() -> service.publishSuccessorStandardProductRules(command()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not belong to policy code " + POLICY_CODE);

        verify(versionMapper).selectByIdForUpdate(100L);
        verify(policyMapper).selectByCodeForUpdate(POLICY_CODE);
        verifyNoMoreInteractions(versionMapper);
    }

    @Test
    void rejectsExistingDraftWhenStoredProjectBelongsToAnotherBuyer() {
        SupplierRoutingPolicyVersionDO draft = SupplierRoutingPolicyVersionDO.builder()
                .id(200L).policyId(1L).versionNo(2).validFrom(NOW).status((short) 0).version(0L)
                .stabilityWeight(40).priceWeight(30).timelinessWeight(30).build();
        SupplierRoutingPolicyDO policy = SupplierRoutingPolicyDO.builder()
                .id(1L).policyCode(POLICY_CODE).routingType(RoutingType.STANDARD_PRODUCT.code())
                .status((short) 20).build();
        StdRoutingRuleDO rule = StdRoutingRuleDO.builder()
                .id(300L).ruleCode("RR_OLD_DRAFT").ruleName("旧草稿").routeMode("AUTO")
                .distributorMode("SPECIFIED").projectMode("SPECIFIED")
                .productTypeMode("ALL").supplierMode("ALL").productMode("SPECIFIED")
                .strategyPriority1("STABLE").strategyPriority2("PRICE").strategyPriority3("COMPOSITE")
                .rulePriority(100).protectedRule(false).status((short) 10).build();
        when(versionMapper.selectByIdForUpdate(200L)).thenReturn(draft);
        when(policyMapper.selectByIdForUpdate(1L)).thenReturn(policy);
        trustedPredecessor();
        when(policyMapper.selectActiveByType(RoutingType.STANDARD_PRODUCT.code())).thenReturn(List.of());
        when(ruleMapper.selectByPolicyVersionId(200L)).thenReturn(List.of(defaultRow(), rule));
        when(scopeMapper.selectByRuleIds(List.of(99L, 300L))).thenReturn(List.of(
                StdRoutingRuleScopeDO.builder().ruleId(300L).scopeKind("DISTRIBUTOR").scopeCode("BUYER_A").build(),
                StdRoutingRuleScopeDO.builder().ruleId(300L).scopeKind("PROJECT").scopeCode("PROJECT_B").build(),
                StdRoutingRuleScopeDO.builder().ruleId(300L).scopeKind("PLATFORM_SKU").scopeCode("SKU_A").build()));
        org.mockito.Mockito.doThrow(com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception(
                ROUTING_RULE_PROJECT_BUYER_MISMATCH)).when(catalog).validateRoutingProducts(List.of("SKU_A"), List.of(),
                new ProductCatalogQueryService.RoutingProductQuery(List.of("BUYER_A"), List.of("PROJECT_B"),
                        List.of(), null, null, null));

        assertThatThrownBy(() -> service.publish(new RoutingPolicyPublicationService.PublishCommand(
                200L, 0L, "发布旧草稿", 1L, "trace-old-draft", null, null)))
                .isInstanceOfSatisfying(ServiceException.class, exception ->
                        assertThat(exception.getCode())
                                .isEqualTo(ROUTING_RULE_PROJECT_BUYER_MISMATCH.getCode()));
        org.mockito.Mockito.verifyNoInteractions(buyerMapper, projectMapper);
        verify(candidateMapper).selectByRuleIds(List.of(99L, 300L));
    }

    @Test
    void defaultCanOnlyReorderStrategiesAndNeverChangeItsName() {
        trustedPredecessor();
        var original = defaultDraft();
        var renamed = new RoutingPolicyPublicationService.RuleDraft(original.ruleCode(), "假默认",
                original.routeMode(), null, "ALL", List.of(), "ALL", List.of(), "ALL", List.of(),
                "ALL", List.of(), "ALL", List.of(), null,
                "PRICE", "STABLE", "COMPOSITE", 100, (short) 10, true, List.of());
        assertThatThrownBy(() -> service.createDraft(draftCommand(List.of(renamed))))
                .isInstanceOfSatisfying(ServiceException.class, error -> assertThat(error.getCode())
                        .isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ROUTING_RULE_PROTECTED.getCode()));
    }

    @Test
    void trustedDefaultCannotBeDisabledThroughDraftOrPublish() {
        trustedPredecessor();
        var disabled = new RoutingPolicyPublicationService.RuleDraft("GLOBAL_DEFAULT", "全局默认", "AUTO", null,
                "ALL", List.of(), "ALL", List.of(), "ALL", List.of(), "ALL", List.of(),
                "ALL", List.of(), null, "STABLE", "PRICE", "COMPOSITE", 100, (short) 20, true, List.of());
        assertThatThrownBy(() -> service.createDraft(draftCommand(List.of(disabled))))
                .isInstanceOfSatisfying(ServiceException.class, error -> assertThat(error.getCode())
                        .isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ROUTING_RULE_PROTECTED.getCode()));
        when(versionMapper.selectByIdForUpdate(200L)).thenReturn(SupplierRoutingPolicyVersionDO.builder()
                .id(200L).policyId(1L).validFrom(NOW).version(0L).status((short) 0)
                .stabilityWeight(40).priceWeight(30).timelinessWeight(30).build());
        when(policyMapper.selectByIdForUpdate(1L)).thenReturn(SupplierRoutingPolicyDO.builder()
                .id(1L).routingType(RoutingType.STANDARD_PRODUCT.code()).status((short) 10).build());
        var row = defaultRow();
        row.setStatus((short) 20);
        when(ruleMapper.selectByPolicyVersionId(200L)).thenReturn(List.of(row));
        assertThatThrownBy(() -> service.publish(new RoutingPolicyPublicationService.PublishCommand(
                200L, 0L, "禁止停用默认", 1L, "trace-protected", null, null)))
                .isInstanceOfSatisfying(ServiceException.class, error -> assertThat(error.getCode())
                        .isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ROUTING_RULE_PROTECTED.getCode()));
    }

    @Test
    void ordinaryRuleCannotClaimAllOrProtectionAndCannotOmitSkuEvenWhenDisabled() {
        trustedPredecessor();
        for (var ordinary : List.of(
                ordinary("ALL", List.of(), false, (short) 10),
                ordinary("SPECIFIED", List.of("SKU_A"), true, (short) 10),
                ordinary("SPECIFIED", List.of(), false, (short) 20))) {
            assertThatThrownBy(() -> service.createDraft(draftCommand(List.of(defaultDraft(), ordinary))))
                    .isInstanceOf(ServiceException.class);
        }
    }

    @Test
    void retainedProductsAreTakenOnlyFromSameRuleInLatestPredecessor() {
        trustedPredecessor();
        StdRoutingRuleDO old = StdRoutingRuleDO.builder().id(101L).ruleCode("RR_OTHER")
                .ruleName("另一规则").routeMode("AUTO").distributorMode("ALL").projectMode("ALL")
                .productTypeMode("ALL").supplierMode("ALL").productMode("SPECIFIED")
                .strategyPriority1("STABLE").strategyPriority2("PRICE").strategyPriority3("COMPOSITE")
                .rulePriority(100).status((short) 10).protectedRule(false).build();
        when(ruleMapper.selectByPolicyVersionId(100L)).thenReturn(List.of(defaultRow(), old));
        when(scopeMapper.selectByRuleIds(List.of(99L, 101L))).thenReturn(List.of(
                StdRoutingRuleScopeDO.builder().ruleId(101L).scopeKind("PLATFORM_SKU").scopeCode("SKU_A").build()));
        service.createDraft(draftCommand(List.of(defaultDraft(), ordinary("SPECIFIED", List.of("SKU_A"), false, (short) 10))));
        verify(catalog).validateRoutingProducts(List.of("SKU_A"), List.of(),
                new ProductCatalogQueryService.RoutingProductQuery(List.of(), List.of(), List.of(), null, null, null));
    }

    @Test
    void draftDigestUsesFixedVersionTwoJsonAndExplicitNulls() throws Exception {
        trustedPredecessor();
        var result = service.createDraft(draftCommand(List.of(defaultDraft())));
        String json = "{\"digestSchemaVersion\":2,\"policyCode\":\"STANDARD_PRODUCT_PRIMARY\",\"versionName\":\"草稿\","
                + "\"validFrom\":\"2026-09-23T10:50:00.000\",\"validTo\":null,\"weights\":{\"stability\":40,\"price\":30,\"timeliness\":30},"
                + "\"rules\":[{\"ruleCode\":\"GLOBAL_DEFAULT\",\"ruleName\":\"全局默认\",\"routeMode\":\"AUTO\",\"primarySupplierCode\":null,"
                + "\"distributorMode\":\"ALL\",\"distributorCodes\":[],\"projectMode\":\"ALL\",\"projectCodes\":[],"
                + "\"productTypeMode\":\"ALL\",\"productTypeCodes\":[],\"supplierMode\":\"ALL\",\"supplierCodes\":[],"
                + "\"productMode\":\"ALL\",\"skuCodes\":[],\"maxSupplyPriceCents\":null,\"strategy1\":\"STABLE\","
                + "\"strategy2\":\"PRICE\",\"strategy3\":\"COMPOSITE\",\"rulePriority\":100,\"status\":10,\"protectedRule\":true,\"candidates\":[]}]}";
        assertThat(result.configDigestHex()).isEqualTo(java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(json.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        var version = org.mockito.ArgumentCaptor.forClass(SupplierRoutingPolicyVersionDO.class);
        verify(versionMapper).insert(version.capture());
        assertThat(version.getValue().getStabilityWeight()).isEqualTo(40);
        assertThat(version.getValue().getPriceWeight()).isEqualTo(30);
        assertThat(version.getValue().getTimelinessWeight()).isEqualTo(30);
        org.mockito.Mockito.verify(policyMapper, org.mockito.Mockito.never())
                .updateById(org.mockito.ArgumentMatchers.any(SupplierRoutingPolicyDO.class));
    }

    @Test
    void digestDistinguishesBothIntervalEndpointsWithinSameSecond() {
        trustedPredecessor();
        LocalDateTime from = NOW.withNano(123_000_000);
        LocalDateTime to = NOW.plusDays(1).withNano(456_000_000);
        var base = new RoutingPolicyPublicationService.CreateDraftCommand(POLICY_CODE, POLICY_NAME, "毫秒草稿",
                from, to, List.of(defaultDraft()), 1L, 40, 30, 30);
        String digest = service.createDraft(base).configDigestHex();
        var changedFrom = new RoutingPolicyPublicationService.CreateDraftCommand(POLICY_CODE, POLICY_NAME, "毫秒草稿",
                from.plusNanos(1_000_000), to, List.of(defaultDraft()), 1L, 40, 30, 30);
        var changedTo = new RoutingPolicyPublicationService.CreateDraftCommand(POLICY_CODE, POLICY_NAME, "毫秒草稿",
                from, to.plusNanos(1_000_000), List.of(defaultDraft()), 1L, 40, 30, 30);
        assertThat(service.createDraft(changedFrom).configDigestHex()).isNotEqualTo(digest);
        assertThat(service.createDraft(changedTo).configDigestHex()).isNotEqualTo(digest);
        var subMillisecond = new RoutingPolicyPublicationService.CreateDraftCommand(POLICY_CODE, POLICY_NAME, "毫秒草稿",
                from.plusNanos(999_999), to.plusNanos(999_999), List.of(defaultDraft()), 1L, 40, 30, 30);
        assertThat(subMillisecond.validFrom()).isEqualTo(from);
        assertThat(subMillisecond.validTo()).isEqualTo(to);
        assertThat(service.createDraft(subMillisecond).configDigestHex()).isEqualTo(digest);
    }

    @Test
    void skuSetOrderDoesNotChangeDigestButMembershipDoes() {
        trustedPredecessor();
        String a = service.createDraft(draftCommand(List.of(defaultDraft(),
                ordinary("SPECIFIED", List.of("SKU_A", "SKU_B"), false, (short) 10)))).configDigestHex();
        String reordered = service.createDraft(draftCommand(List.of(defaultDraft(),
                ordinary("SPECIFIED", List.of("SKU_B", "SKU_A", "SKU_B"), false, (short) 10)))).configDigestHex();
        String changed = service.createDraft(draftCommand(List.of(defaultDraft(),
                ordinary("SPECIFIED", List.of("SKU_C", "SKU_B"), false, (short) 10)))).configDigestHex();
        assertThat(a).isEqualTo(reordered).isNotEqualTo(changed);
    }

    @Test
    void fiveDimensionalKeyUsesSetsNotCountsOrCommaSerialization() {
        var a = RoutingRuleScopeKey.of("ALL", List.of(), "ALL", List.of(), "ALL", List.of(),
                "SPECIFIED", List.of("SKU_A", "SKU_B"), "AUTO", "SPECIFIED", List.of("S1", "S2"), null);
        var reordered = RoutingRuleScopeKey.of("ALL", List.of(), "ALL", List.of(), "ALL", List.of(),
                "SPECIFIED", List.of("SKU_B", "SKU_A", "SKU_A"), "AUTO", "SPECIFIED", List.of("S2", "S1"), null);
        var differentSuppliers = RoutingRuleScopeKey.of("ALL", List.of(), "ALL", List.of(), "ALL", List.of(),
                "SPECIFIED", List.of("SKU_A", "SKU_B"), "AUTO", "SPECIFIED", List.of("S3", "S4"), null);
        var comma = RoutingRuleScopeKey.of("ALL", List.of(), "ALL", List.of(), "ALL", List.of(),
                "SPECIFIED", List.of("SKU_A,SKU_B"), "AUTO", "SPECIFIED", List.of("S1", "S2"), null);
        assertThat(a).isEqualTo(reordered).isNotEqualTo(differentSuppliers).isNotEqualTo(comma);
        var fixed = RoutingRuleScopeKey.of("ALL", List.of(), "ALL", List.of(), "ALL", List.of(),
                "SPECIFIED", List.of("SKU_A"), "FIXED", "ALL", List.of(), "S1");
        var auto = RoutingRuleScopeKey.of("ALL", List.of(), "ALL", List.of(), "ALL", List.of(),
                "SPECIFIED", List.of("SKU_A"), "AUTO", "SPECIFIED", List.of("S1"), null);
        assertThat(fixed).isEqualTo(auto);
    }

    private void trustedPredecessor() {
        when(policyMapper.selectByCodeForUpdate(POLICY_CODE)).thenReturn(SupplierRoutingPolicyDO.builder()
                .id(1L).policyCode(POLICY_CODE).policyName(POLICY_NAME)
                .routingType(RoutingType.STANDARD_PRODUCT.code()).status((short) 10).version(0L).build());
        when(versionMapper.selectPublished(1L)).thenReturn(List.of(SupplierRoutingPolicyVersionDO.builder()
                .id(100L).policyId(1L).validFrom(VALID_FROM).validTo(NOW).status((short) 10).build()));
        when(ruleMapper.selectByPolicyVersionId(100L)).thenReturn(List.of(defaultRow()));
    }

    private static StdRoutingRuleDO defaultRow() {
        return StdRoutingRuleDO.builder().id(99L).ruleCode("GLOBAL_DEFAULT").ruleName("全局默认")
                .routeMode("AUTO").distributorMode("ALL").projectMode("ALL").productTypeMode("ALL")
                .supplierMode("ALL").productMode("ALL").strategyPriority1("STABLE")
                .strategyPriority2("PRICE").strategyPriority3("COMPOSITE")
                .rulePriority(100).status((short) 10).protectedRule(true).build();
    }

    static RoutingPolicyPublicationService.RuleDraft defaultDraft() {
        return new RoutingPolicyPublicationService.RuleDraft("GLOBAL_DEFAULT", "全局默认", "AUTO", null,
                "ALL", List.of(), "ALL", List.of(), "ALL", List.of(), "ALL", List.of(),
                "ALL", List.of(), null, "STABLE", "PRICE", "COMPOSITE", 100, (short) 10, true, List.of());
    }

    private static RoutingPolicyPublicationService.RuleDraft ordinary(String mode, List<String> skus,
                                                                      boolean protectedRule, short status) {
        return new RoutingPolicyPublicationService.RuleDraft("RR_NEW", "普通规则", "AUTO", null,
                "ALL", List.of(), "ALL", List.of(), "ALL", List.of(), "ALL", List.of(),
                mode, skus, null, "STABLE", "PRICE", "COMPOSITE", 100, status, protectedRule, List.of());
    }

    private static RoutingPolicyPublicationService.CreateDraftCommand draftCommand(
            List<RoutingPolicyPublicationService.RuleDraft> rules) {
        return new RoutingPolicyPublicationService.CreateDraftCommand(POLICY_CODE, POLICY_NAME, "草稿",
                NOW, null, rules, 1L, 40, 30, 30);
    }

    private static RoutingPolicyPublicationService.SuccessorPublishCommand command() {
        return new RoutingPolicyPublicationService.SuccessorPublishCommand(
                POLICY_CODE, POLICY_NAME, 1L, "trace-own",
                List.of(autoAllSuppliersRule("RR_1", "规则")),
                100L, 1L, NOW,
                40, 30, 30);
    }

    /** AUTO + 全部供应商的合法规则草稿（候选动态解析，无候选行）。 */
    static RoutingPolicyPublicationService.RuleDraft autoAllSuppliersRule(String ruleCode, String ruleName) {
        return new RoutingPolicyPublicationService.RuleDraft(
                ruleCode, ruleName, "AUTO", null,
                "ALL", List.of(),
                "ALL", List.of(),
                "ALL", List.of(),
                "ALL", List.of(),
                "SPECIFIED", List.of("SKU_A"),
                null,
                "STABLE", "PRICE", "COMPOSITE",
                100, (short) 10, false,
                List.of());
    }
}
