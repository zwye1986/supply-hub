package com.aifuli.module.supplychain.routing.application;

import com.aifuli.module.supplychain.border.order.dal.mysql.SupplyChainOrderMapper;
import com.aifuli.module.supplychain.routing.dal.dataobject.StdRoutingRuleDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.StdRoutingRuleScopeDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.SupplierRoutingPolicyDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.SupplierRoutingPolicyVersionDO;
import com.aifuli.module.supplychain.routing.dal.mysql.StdRoutingCandidateMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.StdRoutingRuleMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.StdRoutingRuleScopeMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.SupplierRoutingPolicyMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.SupplierRoutingPolicyVersionMapper;
import com.aifuli.module.supplychain.routing.domain.RoutingInput;
import com.aifuli.module.supplychain.routing.domain.RoutingType;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProjectDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProjectMapper;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerStatus;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSpuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSpuDO;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.InventorySourceMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierDeliveryRegionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierSkuDailyQuotaMapper;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static com.aifuli.module.supplychain.routing.application.SupplyQualificationUnavailableException.Reason.*;
import static com.aifuli.module.supplychain.routing.application.RoutingRuleRouteMode.FIXED;
import static com.aifuli.module.supplychain.routing.application.RoutingRuleScopeMode.SPECIFIED;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

/**
 * 调用真实路由编排，仅控制持久化读结果，证明业务缺条件不吞技术损坏。
 * 设计见 {@code docs/superpowers/specs/2026-10-08-bc-01-automatic-catalog-publication-design.md#5-当前供给与真实自动发布}。
 */
class SupplyQualificationUnavailableTest {

    private static final Long BUYER_ID = 1L;
    private static final Long SKU_ID = 2L;
    private static final Long POLICY_ID = 3L;
    private static final Long VERSION_ID = 4L;
    private static final Long SUPPLIER_ID = 5L;
    private static final Long RULE_ID = 6L;
    private static final Long PROJECT_ID = 7L;
    private static final Long SPU_ID = 8L;
    private static final String ROUTING_TYPE = RoutingType.STANDARD_PRODUCT.code();
    private static final short RULE_ENABLED = 10;
    private static final short RULE_DISABLED = 20;
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 9, 10, 0);
    private static final RoutingInput INPUT = new RoutingInput(BUYER_ID, null, SKU_ID,
            "VIRTUAL", 1, NOW, Map.of());

    @Test
    void noActivePolicyIsTypedBusinessAbsence() {
        Fixture f = new Fixture();
        when(f.policies.selectActiveByType(ROUTING_TYPE)).thenReturn(List.of());
        absent(f, NO_ACTIVE_POLICY);
        verifyNoInteractions(f.versions, f.rules, f.offers);
    }

    @Test
    void noEffectiveVersionIsTypedBusinessAbsence() {
        Fixture f = new Fixture();
        when(f.versions.selectEffective(POLICY_ID, NOW)).thenReturn(List.of());
        absent(f, NO_EFFECTIVE_POLICY_VERSION);
        verifyNoInteractions(f.rules, f.offers);
    }

    @Test
    void disabledRulesAreTypedNoMatchInsteadOfDamagedPublication() {
        Fixture f = new Fixture();
        f.rule.setStatus(RULE_DISABLED);
        absent(f, NO_MATCHED_RULE);
        verifyNoInteractions(f.offers);
    }

    @Test
    void autoAllWithoutPublishedOffersIsTypedNoCandidates() {
        Fixture f = new Fixture();
        when(f.offers.selectPublishedBySku(SKU_ID)).thenReturn(List.of());
        absent(f, NO_CANDIDATES);
        verifyNoInteractions(f.candidates);
    }

    @Test
    void autoAllOfferMissingSupplierReferenceRemainsTechnicalFailure() {
        Fixture f = new Fixture();
        when(f.offers.selectPublishedBySku(SKU_ID)).thenReturn(List.of(SupplierOfferDO.builder()
                .id(9L).platformSkuId(SKU_ID).build()));
        technical(f, "missing supplier reference");
    }

    @Test
    void ruleOwnedByAnotherPublishedVersionRemainsTechnicalFailure() {
        Fixture f = new Fixture();
        f.rule.setPolicyVersionId(VERSION_ID + 1);
        technical(f, "references another policy version");
    }

    @Test
    void caughtBusinessAbsenceDoesNotPoisonReaderTransaction() throws Exception {
        Fixture f = new Fixture();
        when(f.policies.selectActiveByType(ROUTING_TYPE)).thenReturn(List.of());
        TransactionFixture tx = new TransactionFixture(f);
        tx.outer.executeWithoutResult(status -> {
            assertThatThrownBy(() -> tx.route.route(INPUT))
                    .isInstanceOf(SupplyQualificationUnavailableException.class);
            assertThat(status.isRollbackOnly()).isFalse();
        });
        verify(tx.connection).commit();
        verify(tx.connection, never()).rollback();
    }

    @Test
    void caughtTechnicalFailureStillMarksSharedTransactionForRollback() throws Exception {
        Fixture f = new Fixture();
        when(f.policies.selectActiveByType(ROUTING_TYPE)).thenReturn(List.of(f.policy, f.policy));
        TransactionFixture tx = new TransactionFixture(f);
        assertThatThrownBy(() -> tx.outer.executeWithoutResult(status -> {
            assertThatThrownBy(() -> tx.route.route(INPUT))
                    .isInstanceOf(IllegalStateException.class)
                    .isNotInstanceOf(SupplyQualificationUnavailableException.class);
            assertThat(status.isRollbackOnly()).isTrue();
        })).isInstanceOf(UnexpectedRollbackException.class);
        verify(tx.connection).rollback();
        verify(tx.connection, never()).commit();
    }

    /** 真实Spring事务拦截与事务管理器；JDBC只负责可观察commit/rollback，不冒称MySQL新视图证据。 */
    private static final class TransactionFixture {
        final Connection connection = mock(Connection.class);
        final TransactionTemplate outer;
        final SupplierRoutingApplicationService route;

        TransactionFixture(Fixture f) throws Exception {
            DataSource source = mock(DataSource.class);
            when(source.getConnection()).thenReturn(connection);
            when(connection.getAutoCommit()).thenReturn(true);
            var manager = new DataSourceTransactionManager(source);
            outer = new TransactionTemplate(manager);
            outer.setReadOnly(true);
            var interceptor = new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource());
            interceptor.afterPropertiesSet();
            var proxy = new ProxyFactory(f.service);
            proxy.setProxyTargetClass(true);
            proxy.addAdvice(interceptor);
            route = (SupplierRoutingApplicationService) proxy.getProxy();
        }
    }

    @Test
    void duplicateActivePoliciesRemainTechnicalFailure() {
        Fixture f = new Fixture();
        when(f.policies.selectActiveByType(ROUTING_TYPE)).thenReturn(List.of(f.policy, f.policy));
        technical(f, "found 2");
        verifyNoInteractions(f.versions);
    }

    @Test
    void duplicateEffectiveVersionsRemainTechnicalFailure() {
        Fixture f = new Fixture();
        when(f.versions.selectEffective(POLICY_ID, NOW)).thenReturn(List.of(f.version, f.version));
        technical(f, "found 2");
        verifyNoInteractions(f.rules);
    }

    @Test
    void effectiveVersionOwnedByAnotherPolicyRemainsTechnicalFailure() {
        Fixture f = new Fixture();
        f.version.setPolicyId(POLICY_ID + 1);
        technical(f, "references another policy");
        verifyNoInteractions(f.rules);
    }

    @Test
    void publishedVersionWithoutAnyRulesRemainsTechnicalFailure() {
        Fixture f = new Fixture();
        when(f.rules.selectByPolicyVersionId(VERSION_ID)).thenReturn(List.of());
        technical(f, "at least one published rule");
    }

    @Test
    void fixedRuleMissingPrimarySupplierRemainsTechnicalFailure() {
        Fixture f = new Fixture();
        f.rule.setRouteMode(FIXED.name());
        technical(f, "no candidates");
    }

    @Test
    void specifiedRuleMissingPublishedCandidatesRemainsTechnicalFailure() {
        Fixture f = new Fixture();
        f.input = new RoutingInput(BUYER_ID, PROJECT_ID, SKU_ID, INPUT.fulfillmentType(), 1, NOW, Map.of());
        f.rule.setDistributorMode(SPECIFIED.name());
        f.rule.setProjectMode(SPECIFIED.name());
        f.rule.setProductTypeMode(SPECIFIED.name());
        f.rule.setSupplierMode(SPECIFIED.name());
        when(f.projects.selectById(PROJECT_ID)).thenReturn(BuyerProjectDO.builder()
                .id(PROJECT_ID).projectCode("PRJ_TEST").build());
        when(f.spus.selectById(SPU_ID)).thenReturn(PlatformSpuDO.builder()
                .id(SPU_ID).productType("TYPE_TEST").build());
        when(f.scopes.selectByRuleIds(anyList())).thenReturn(List.of(
                scope("DISTRIBUTOR", "BUY_TEST"), scope("PROJECT", "PRJ_TEST"),
                scope("PRODUCT_TYPE", "TYPE_TEST")));
        when(f.candidates.selectByRuleId(RULE_ID)).thenReturn(List.of());
        technical(f, "no candidates");
    }

    private static StdRoutingRuleScopeDO scope(String kind, String code) {
        return StdRoutingRuleScopeDO.builder().ruleId(RULE_ID).scopeKind(kind).scopeCode(code).build();
    }

    @Test
    void publishedCandidateMissingSupplierRemainsTechnicalFailure() {
        Fixture f = new Fixture();
        f.rule.setRouteMode(FIXED.name());
        f.rule.setPrimarySupplierId(SUPPLIER_ID);
        technical(f, "missing supplier");
    }

    @Test
    void unsupportedPublishedScopeRemainsTechnicalFailureWithCause() {
        Fixture f = new Fixture();
        f.rule.setDistributorMode("DAMAGED_SCOPE");
        assertThatThrownBy(() -> f.service.route(f.input))
                .isInstanceOf(IllegalStateException.class)
                .isNotInstanceOf(SupplyQualificationUnavailableException.class)
                .hasMessageContaining("unsupported scope")
                .hasCauseInstanceOf(IllegalArgumentException.class);
    }

    private static void absent(Fixture f, SupplyQualificationUnavailableException.Reason reason) {
        assertThatThrownBy(() -> f.service.route(f.input))
                .isInstanceOf(SupplyQualificationUnavailableException.class)
                .satisfies(error -> assertThat(((SupplyQualificationUnavailableException) error).reason())
                        .isEqualTo(reason));
    }

    private static void technical(Fixture f, String message) {
        assertThatThrownBy(() -> f.service.route(f.input))
                .isInstanceOf(IllegalStateException.class)
                .isNotInstanceOf(SupplyQualificationUnavailableException.class)
                .hasMessageContaining(message);
    }

    private static final class Fixture {
        final SupplierRoutingPolicyMapper policies = mock(SupplierRoutingPolicyMapper.class);
        final SupplierRoutingPolicyVersionMapper versions = mock(SupplierRoutingPolicyVersionMapper.class);
        final StdRoutingRuleMapper rules = mock(StdRoutingRuleMapper.class);
        final StdRoutingRuleScopeMapper scopes = mock(StdRoutingRuleScopeMapper.class);
        final StdRoutingCandidateMapper candidates = mock(StdRoutingCandidateMapper.class);
        final BuyerMapper buyers = mock(BuyerMapper.class);
        final BuyerProjectMapper projects = mock(BuyerProjectMapper.class);
        final PlatformSkuMapper skus = mock(PlatformSkuMapper.class);
        final PlatformSpuMapper spus = mock(PlatformSpuMapper.class);
        final SupplierOfferMapper offers = mock(SupplierOfferMapper.class);
        RoutingInput input = INPUT;
        final SupplierRoutingPolicyDO policy = SupplierRoutingPolicyDO.builder().id(POLICY_ID).build();
        final SupplierRoutingPolicyVersionDO version = SupplierRoutingPolicyVersionDO.builder()
                .id(VERSION_ID).policyId(POLICY_ID).build();
        final StdRoutingRuleDO rule = StdRoutingRuleDO.builder().id(RULE_ID)
                .policyVersionId(VERSION_ID).ruleCode("RULE_TEST").routeMode(RoutingRuleRouteMode.AUTO.name())
                .distributorMode(RoutingRuleScopeMode.ALL.name()).projectMode(RoutingRuleScopeMode.ALL.name())
                .productTypeMode(RoutingRuleScopeMode.ALL.name()).supplierMode(RoutingRuleScopeMode.ALL.name())
                .status(RULE_ENABLED).build();
        final SupplierRoutingApplicationService service = new SupplierRoutingApplicationService(
                policies, versions, rules, scopes, candidates, buyers, projects,
                skus, spus, mock(SupplierMapper.class),
                offers, mock(SupplierOfferVersionMapper.class), mock(SupplierSkuDailyQuotaMapper.class),
                mock(SupplierDeliveryRegionMapper.class), mock(SupplyChainOrderMapper.class),
                mock(SupplierConnectorMapper.class), mock(SupplierConnectorVersionMapper.class),
                mock(InventorySourceMapper.class));

        Fixture() {
            when(buyers.selectById(BUYER_ID)).thenReturn(BuyerDO.builder()
                    .id(BUYER_ID).buyerCode("BUY_TEST").status(BuyerStatus.ACTIVE.getCode()).build());
            when(skus.selectById(SKU_ID)).thenReturn(PlatformSkuDO.builder().id(SKU_ID).spuId(SPU_ID)
                    .status(CatalogEntityStatus.ACTIVE.getCode()).fulfillmentType(INPUT.fulfillmentType()).build());
            when(policies.selectActiveByType(ROUTING_TYPE)).thenReturn(List.of(policy));
            when(versions.selectEffective(POLICY_ID, NOW)).thenReturn(List.of(version));
            when(rules.selectByPolicyVersionId(VERSION_ID)).thenReturn(List.of(rule));
            when(scopes.selectByRuleIds(anyList())).thenReturn(List.of());
        }
    }
}
