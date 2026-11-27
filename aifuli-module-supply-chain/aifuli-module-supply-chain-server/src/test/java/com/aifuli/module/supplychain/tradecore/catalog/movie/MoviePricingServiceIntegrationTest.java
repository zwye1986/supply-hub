package com.aifuli.module.supplychain.tradecore.catalog.movie;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.*;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericBatchPricingService.ProjectOverrides;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.*;
import static org.assertj.core.api.Assertions.*;

/** 生产迁移、真实MySQL行锁与服务事务端到端合同；设计见电影定价模板设计 §7。 */
class MoviePricingServiceIntegrationTest extends MoviePricingMySqlTestSupport {
    /** 完整区域草稿必须显式发布后才可被项目继承。 */
    @Test
    void draftDoesNotApplyAndPublishPreservesCityAndVersionImmutability() {
        Fixture f = fixture();
        TemplateDetail draft = saveBuyerDraft(f, List.of(new RegionRule(RegionType.NATIONAL, null, config("90")),
                new RegionRule(RegionType.CITY, "310100", config("80"))));
        assertThat(draft.template().templateCode()).startsWith("MPT_");
        assertThat(draft.currentVersion()).isNull();
        assertThat(service.findBuyerPricing(f.buyerId(), f.spuId())).isNull();
        assertThatThrownBy(() -> service.requireBuyerTemplate(f.buyerId(), f.spuId()))
                .isInstanceOfSatisfying(ServiceException.class, ex -> assertThat(ex.getCode()).isEqualTo(MOVIE_PRICING_PARENT_REQUIRED.getCode()));
        TemplateDetail published = publish(draft);
        assertThat(service.resolveProjectPricing(f.projectId(), f.spuId()).projectTemplateId()).isNull();
        assertThat(service.resolveProjectPricing(f.projectId(), f.spuId()).templateVersionId()).isEqualTo(published.currentVersion().id());
        PreviewResult city = service.preview(new PreviewCommand(Scope.PROJECT, f.buyerId(), f.projectId(), f.spuId(), null,
                "310100", new PriceDependencies(10000L, 9000L, 7000L), 2));
        assertThat(city.matchedRegionType()).isEqualTo(RegionType.CITY);
        assertThat(city.unitPricing().distributionPriceCents()).isEqualTo(8000L);
        assertThat(city.distributionSubtotalCents()).isEqualTo(16000L);
        assertThat(city.serviceFeeCents()).isEqualTo(200L);
        assertThat(city.payableCents()).isEqualTo(20200L);
        PreviewResult national = service.preview(new PreviewCommand(Scope.BUYER, f.buyerId(), null, f.spuId(), null,
                "110100", new PriceDependencies(10000L, 9000L, 7000L), 1));
        assertThat(national.matchedRegionType()).isEqualTo(RegionType.NATIONAL);
        assertThat(national.matchedCityCode()).isNull();
        assertThatThrownBy(() -> service.saveDraft(new DraftCommand(Scope.BUYER, f.buyerId(), null, f.spuId(), null,
                published.template().version(), published.currentVersion().id(), published.currentVersion().rules()), 7L))
                .isInstanceOfSatisfying(ServiceException.class, ex -> assertThat(ex.getCode()).isEqualTo(MOVIE_PRICING_VERSION_INVALID.getCode()));
        assertThat(service.getDetailByCode(published.template().templateCode()).currentVersion().id()).isEqualTo(published.currentVersion().id());
    }

    /** 草稿覆盖也占用乐观锁版本；陈旧保存/发布不允许覆盖其他管理者。 */
    @Test
    void editingDraftAdvancesVersionAndStaleCommandsRollback() {
        Fixture f = fixture();
        TemplateDetail draft = saveBuyerDraft(f, List.of(new RegionRule(RegionType.NATIONAL, null, config("90"))));
        TemplateDetail edited = service.saveDraft(new DraftCommand(Scope.BUYER, f.buyerId(), null, f.spuId(), "新名称",
                draft.template().version(), draft.drafts().getFirst().id(), List.of(new RegionRule(RegionType.NATIONAL, null, config("85")))), 7L);
        assertThat(edited.template().version()).isEqualTo(draft.template().version() + 1);
        assertThat(edited.drafts()).hasSize(1);
        assertThatThrownBy(() -> publish(draft)).isInstanceOfSatisfying(ServiceException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(MOVIE_PRICING_VERSION_CONFLICT.getCode()));
        assertThat(service.getDetailByCode(edited.template().templateCode()).template().version()).isEqualTo(edited.template().version());
        assertThat(publish(edited).currentVersion().rules().getFirst().config().distributionRule().percentage()).isEqualByComparingTo("85");
    }

    /** 项目第一次覆盖复制城市；后续不跟随采购商任何分组或城市变化。 */
    @Test
    void firstProjectOverrideCopiesAllRulesAndLaterEditsRemainIndependent() {
        Fixture f = fixture();
        TemplateDetail buyer = publish(saveBuyerDraft(f, List.of(new RegionRule(RegionType.NATIONAL, null, config("90")),
                new RegionRule(RegionType.CITY, "310100", config("80")))));
        service.onProjectProductSelected(f.projectId(), f.sku(), ProjectOverrides.allInherited(), 7L);
        assertThat(service.getDetail(Scope.PROJECT, f.buyerId(), f.projectId(), f.spuId())).isNull();
        ProjectOverrides distributionOnly = new ProjectOverrides(false, config("75").distributionRule(), true, null,
                true, null, true, null, true, null);
        service.onProjectProductSelected(f.projectId(), f.sku(), distributionOnly, 7L);
        TemplateDetail own = service.getDetail(Scope.PROJECT, f.buyerId(), f.projectId(), f.spuId());
        assertThat(own.currentVersion().rules()).hasSize(2);
        assertThat(own.currentVersion().rules().stream().filter(r -> r.regionType() == RegionType.CITY).findFirst().orElseThrow()
                .config().distributionRule().percentage()).isEqualByComparingTo("80");
        assertThat(service.resolveProjectPricing(f.projectId(), f.spuId()).projectTemplateId()).isEqualTo(own.template().id());
        String oldRules = jdbc.queryForObject("SELECT ancillary_config_json FROM sc_movie_pricing_expression_rule WHERE template_version_id=? AND rule_code='REGION_1'",
                String.class, own.currentVersion().id());
        service.publishBuyerNational(f.buyerCode(), f.spuId(), buyer.template().version(), config("95"), 7L);
        assertThat(service.resolveProjectPricing(f.projectId(), f.spuId()).nationalConfig().distributionRule().percentage()).isEqualByComparingTo("75");
        TemplateDetail next = service.publishProjectNational(f.projectCode(), f.spuId(), own.template().version(), config("70"), 7L);
        assertThat(next.currentVersion().rules()).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT ancillary_config_json FROM sc_movie_pricing_expression_rule WHERE template_version_id=? AND rule_code='REGION_1'",
                String.class, own.currentVersion().id())).isEqualTo(oldRules);
        service.onProjectProductSelected(f.projectId(), f.sku(), null, 7L);
        service.onProjectProductSelected(f.projectId(), f.sku(), ProjectOverrides.allInherited(), 7L);
        assertThat(service.resolveProjectPricingByCode(f.projectCode(), f.spuId()).templateVersionId()).isEqualTo(next.currentVersion().id());
    }

    /** 从完整管理入口首次建项目草稿，也要保留未提交的上级城市并允许显式同城覆盖。 */
    @Test
    void firstProjectDraftCopiesUneditedCitiesAndOverridesOnlyExplicitCities() {
        Fixture f = fixture();
        TemplateDetail parent = publish(saveBuyerDraft(f, List.of(
                new RegionRule(RegionType.NATIONAL, null, config("90")),
                new RegionRule(RegionType.CITY, "110100", config("80")),
                new RegionRule(RegionType.CITY, "310100", config("85")))));
        TemplateDetail draft = service.saveDraft(new DraftCommand(Scope.PROJECT, f.buyerId(), f.projectId(),
                f.spuId(), null, null, null, List.of(
                        new RegionRule(RegionType.NATIONAL, null, config("75")),
                        new RegionRule(RegionType.CITY, "110100", config("70")))), 7L);
        assertThat(service.resolveProjectPricing(f.projectId(), f.spuId()).projectTemplateId()).isNull();
        TemplateDetail own = publish(draft);
        assertThat(own.currentVersion().rules()).filteredOn(rule -> rule.regionType() == RegionType.CITY)
                .extracting(RegionRule::cityCode).containsExactlyInAnyOrder("110100", "310100");
        assertThat(own.currentVersion().rules().stream().filter(rule -> "110100".equals(rule.cityCode()))
                .findFirst().orElseThrow().config().distributionRule().percentage()).isEqualByComparingTo("70");
        assertThat(own.currentVersion().rules().stream().filter(rule -> "310100".equals(rule.cityCode()))
                .findFirst().orElseThrow().config().distributionRule().percentage()).isEqualByComparingTo("85");
        assertThat(service.resolveProjectPricing(f.projectId(), f.spuId()).projectTemplateId()).isEqualTo(own.template().id());
        assertThat(service.findBuyerPricing(f.buyerId(), f.spuId()).templateVersionId()).isEqualTo(parent.currentVersion().id());
    }

    /** 仅保存项目草稿后，显式选择当前继承版本仍有效；模拟草稿也不能伪造已生效绑定。 */
    @Test
    void projectDraftDoesNotBlockExplicitInheritedVersionPreview() {
        Fixture f = fixture();
        TemplateDetail parent = publish(saveBuyerDraft(f,
                List.of(new RegionRule(RegionType.NATIONAL, null, config("90")))));
        TemplateDetail draft = service.saveDraft(new DraftCommand(Scope.PROJECT, f.buyerId(), f.projectId(),
                f.spuId(), null, null, null,
                List.of(new RegionRule(RegionType.NATIONAL, null, config("75")))), 7L);
        PreviewResult inherited = service.preview(new PreviewCommand(Scope.PROJECT, f.buyerId(), f.projectId(),
                f.spuId(), parent.currentVersion().id(), null, new PriceDependencies(10000L, null, 7000L), 1));
        assertThat(inherited.resolved().projectTemplateId()).isNull();
        assertThat(inherited.resolved().template().scope()).isEqualTo(Scope.BUYER);
        assertThat(inherited.unitPricing().distributionPriceCents()).isEqualTo(9000L);
        PreviewResult simulated = service.preview(new PreviewCommand(Scope.PROJECT, f.buyerId(), f.projectId(),
                f.spuId(), draft.drafts().getFirst().id(), null, new PriceDependencies(10000L, null, 7000L), 1));
        assertThat(simulated.resolved().projectTemplateId()).isNull();
        assertThat(simulated.resolved().template().scope()).isEqualTo(Scope.PROJECT);
        assertThat(simulated.unitPricing().distributionPriceCents()).isEqualTo(7500L);
        assertThat(service.resolveProjectPricing(f.projectId(), f.spuId()).templateVersionId())
                .isEqualTo(parent.currentVersion().id());
    }

    /** 专属存在时仍不能绕过损坏或缺失上级。 */
    @Test
    void projectAlwaysRequiresValidParentAndBrokenPointersNeverBecomeInherited() {
        Fixture f = fixture();
        assertThatThrownBy(() -> service.onProjectProductSelected(f.projectId(), f.sku(), overrides(config("70")), 7L))
                .isInstanceOfSatisfying(ServiceException.class, ex -> assertThat(ex.getCode()).isEqualTo(MOVIE_PRICING_PARENT_REQUIRED.getCode()));
        service.onBuyerProductSelected(f.buyerId(), f.sku(), overrides(config("90")), 7L);
        service.onProjectProductSelected(f.projectId(), f.sku(), overrides(config("70")), 7L);
        ResolvedPricing parent = service.findBuyerPricing(f.buyerId(), f.spuId());
        jdbc.update("UPDATE sc_movie_pricing_template SET current_version_id=NULL WHERE id=?", parent.template().id());
        assertThatThrownBy(() -> service.resolveProjectPricing(f.projectId(), f.spuId())).isInstanceOfSatisfying(ServiceException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(MOVIE_PRICING_PARENT_REQUIRED.getCode()));
        jdbc.update("UPDATE sc_movie_pricing_template SET current_version_id=9223372036854775807 WHERE id=?", parent.template().id());
        assertThatThrownBy(() -> service.findBuyerPricing(f.buyerId(), f.spuId())).isInstanceOfSatisfying(ServiceException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(MOVIE_PRICING_VERSION_INVALID.getCode()));
    }

    /** 第一次采购商配置不能从标准默认层或不完整请求猜出价格。 */
    @Test
    void buyerSelectionWithoutPricingCreatesNothingAndInitialInheritedPricingFails() {
        Fixture f = fixture();
        service.onBuyerProductSelected(f.buyerId(), f.sku(), null, 7L);
        assertThat(service.getDetail(Scope.BUYER, f.buyerId(), null, f.spuId())).isNull();
        assertThatThrownBy(() -> service.onBuyerProductSelected(f.buyerId(), f.sku(), ProjectOverrides.allInherited(), 7L))
                .isInstanceOfSatisfying(ServiceException.class, ex -> assertThat(ex.getCode()).isEqualTo(MOVIE_PRICING_RULE_INVALID.getCode()));
        assertThat(service.getDetail(Scope.BUYER, f.buyerId(), null, f.spuId())).isNull();
        service.onBuyerProductSelected(f.buyerId(), f.sku(), overrides(config("90")), 7L);
        assertThat(service.findBuyerPricing(f.buyerId(), f.spuId())).isNotNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_platform_sku_pricing WHERE platform_sku_id=?", Long.class, f.sku().getId())).isZero();
    }

    /** 城市重复、缺失全国及跨采购商操作必须在写入之前拒绝。 */
    @Test
    void rejectsInvalidRulesCrossOwnershipAndUnselectedProducts() {
        Fixture f = fixture();
        Fixture other = fixture();
        assertThatThrownBy(() -> saveBuyerDraft(f, List.of(new RegionRule(RegionType.CITY, "310100", config("90")))))
                .isInstanceOf(ServiceException.class);
        assertThatThrownBy(() -> saveBuyerDraft(f, List.of(new RegionRule(RegionType.NATIONAL, null, config("90")),
                new RegionRule(RegionType.CITY, "310100", config("80")), new RegionRule(RegionType.CITY, "310100", config("70")))))
                .isInstanceOf(ServiceException.class);
        assertThatThrownBy(() -> service.getDetail(Scope.PROJECT, other.buyerId(), f.projectId(), f.spuId()))
                .isInstanceOfSatisfying(ServiceException.class, ex -> assertThat(ex.getCode()).isEqualTo(MOVIE_PRICING_SCOPE_INVALID.getCode()));
        assertThatThrownBy(() -> service.listTemplates(null, null, null)).isInstanceOf(ServiceException.class);
        assertThatThrownBy(() -> service.getDetail(Scope.BUYER, f.buyerId(), null, other.spuId()))
                .isInstanceOfSatisfying(ServiceException.class, ex -> assertThat(ex.getCode()).isEqualTo(MOVIE_PRICING_PRODUCT_NOT_SELECTED.getCode()));
        assertThat(service.listTemplates(f.buyerId(), null, f.spuId())).isEmpty();
    }

    /** JSON未知字段、缺失字段、未知枚举和结构版本均不能被宽松读取吞掉。 */
    @Test
    void rejectsCorruptedJsonAndForeignVersionOwnership() {
        Fixture f = fixture();
        Fixture other = fixture();
        TemplateDetail published = publish(saveBuyerDraft(f, List.of(new RegionRule(RegionType.NATIONAL, null, config("90")))));
        service.onBuyerProductSelected(other.buyerId(), other.sku(), overrides(config("80")), 7L);
        Long id = published.currentVersion().id();
        String original = jdbc.queryForObject("SELECT ancillary_config_json FROM sc_movie_pricing_expression_rule WHERE template_version_id=?", String.class, id);
        for (String expression : List.of("JSON_SET(ancillary_config_json, '$.unknownField', 1)",
                "JSON_REMOVE(ancillary_config_json, '$.serviceFeeRule.hideCopy')",
                "JSON_SET(ancillary_config_json, '$.distributionRule.mode', 'UNKNOWN')")) {
            jdbc.update("UPDATE sc_movie_pricing_expression_rule SET ancillary_config_json=" + expression + " WHERE template_version_id=?", id);
            assertThatThrownBy(() -> service.findBuyerPricing(f.buyerId(), f.spuId())).isInstanceOfSatisfying(ServiceException.class,
                    ex -> assertThat(ex.getCode()).isEqualTo(MOVIE_PRICING_RULE_INVALID.getCode()));
            jdbc.update("UPDATE sc_movie_pricing_expression_rule SET ancillary_config_json=? WHERE template_version_id=?", original, id);
        }
        assertThatThrownBy(() -> service.preview(new PreviewCommand(Scope.BUYER, other.buyerId(), null, other.spuId(), id, null,
                new PriceDependencies(100L, null, 80L), 1))).isInstanceOfSatisfying(ServiceException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(MOVIE_PRICING_VERSION_INVALID.getCode()));
        jdbc.update("UPDATE sc_movie_pricing_template_version SET schema_version=2 WHERE id=?", id);
        assertThatThrownBy(() -> service.findBuyerPricing(f.buyerId(), f.spuId())).isInstanceOf(ServiceException.class);
    }

    /** 两个管理者同时发布同一草稿时，只允许一个CAS成功。 */
    @Test
    void concurrentPublishHasExactlyOneWinner() throws Exception {
        Fixture f = fixture();
        TemplateDetail draft = saveBuyerDraft(f, List.of(new RegionRule(RegionType.NATIONAL, null, config("90"))));
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Callable<Void> action = () -> {
                ready.countDown();
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                try { publish(draft); successes.incrementAndGet(); }
                catch (ServiceException ex) {
                    assertThat(ex.getCode()).isEqualTo(MOVIE_PRICING_VERSION_CONFLICT.getCode());
                    conflicts.incrementAndGet();
                }
                return null;
            };
            Future<Void> first = executor.submit(action);
            Future<Void> second = executor.submit(action);
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            first.get(30, TimeUnit.SECONDS);
            second.get(30, TimeUnit.SECONDS);
            assertThat(successes.get()).isEqualTo(1);
            assertThat(conflicts.get()).isEqualTo(1);
        } finally { executor.shutdownNow(); }
        assertThat(service.getDetailByCode(draft.template().templateCode()).template().version()).isEqualTo(draft.template().version() + 1);
    }

    /** 加入外层选品事务：后一个失败会回滚此前已发布的模板、规则与指针。 */
    @Test
    void joinedSelectionTransactionRollsBackEveryEarlierMovieWrite() {
        Fixture first = fixture();
        Fixture second = fixture();
        TransactionTemplate tx = new TransactionTemplate(context.getBean("supplyChainTransactionManager", PlatformTransactionManager.class));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            service.onBuyerProductSelected(first.buyerId(), first.sku(), overrides(config("90")), 7L);
            service.onBuyerProductSelected(second.buyerId(), second.sku(), ProjectOverrides.allInherited(), 7L);
        })).isInstanceOf(ServiceException.class);
        assertThat(service.findBuyerPricing(first.buyerId(), first.spuId())).isNull();
        assertThat(service.getDetail(Scope.BUYER, first.buyerId(), null, first.spuId())).isNull();
    }

    /** 不同SPU价格不串用，即使采购商相同且都为电影。 */
    @Test
    void keepsTwoMovieSpuIdentitiesSeparate() {
        Fixture first = fixture();
        Fixture second = fixture();
        jdbc.update("UPDATE sc_buyer_product SET buyer_id=? WHERE platform_sku_id=?", first.buyerId(), second.sku().getId());
        service.onBuyerProductSelected(first.buyerId(), first.sku(), overrides(config("90")), 7L);
        service.onBuyerProductSelected(first.buyerId(), second.sku(), overrides(config("70")), 7L);
        assertThat(service.findBuyerPricing(first.buyerId(), first.spuId()).nationalConfig().distributionRule().percentage()).isEqualByComparingTo("90");
        assertThat(service.findBuyerPricing(first.buyerId(), second.spuId()).nationalConfig().distributionRule().percentage()).isEqualByComparingTo("70");
        assertThat(service.listTemplates(first.buyerId(), null, null)).hasSize(2);
    }

    /** 外部篡改项目专属冗余归属不能被查询当成空绑定。 */
    @Test
    void rejectsForeignBuyerOnExistingProjectTemplate() {
        Fixture f = fixture();
        Fixture other = fixture();
        service.onBuyerProductSelected(f.buyerId(), f.sku(), overrides(config("90")), 7L);
        service.onProjectProductSelected(f.projectId(), f.sku(), overrides(config("70")), 7L);
        Long own = service.resolveProjectPricing(f.projectId(), f.spuId()).projectTemplateId();
        jdbc.update("UPDATE sc_movie_pricing_template SET buyer_id=? WHERE id=?", other.buyerId(), own);
        assertThatThrownBy(() -> service.resolveProjectPricing(f.projectId(), f.spuId())).isInstanceOfSatisfying(ServiceException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(MOVIE_PRICING_SCOPE_INVALID.getCode()));
    }

    /** 字典RPC不可用保持系统故障因果，不得映射成规则业务拒绝。 */
    @Test
    void dictionaryOutageRetainsCauseAndRollsBackDraft() {
        Fixture f = fixture();
        var api = context.getBean(com.aifuli.framework.common.biz.system.dict.DictDataCommonApi.class);
        var original = api.getDictDataList(com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter.DICT_TYPE);
        var outage = new IllegalStateException("测试字典连接不可用");
        org.mockito.Mockito.when(api.getDictDataList(com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter.DICT_TYPE)).thenThrow(outage);
        try {
            assertThatThrownBy(() -> saveBuyerDraft(f, List.of(new RegionRule(RegionType.NATIONAL, null, config("90")))))
                    .isInstanceOf(IllegalStateException.class).hasCause(outage);
        } finally {
            org.mockito.Mockito.doReturn(original).when(api).getDictDataList(com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter.DICT_TYPE);
        }
        assertThat(service.getDetail(Scope.BUYER, f.buyerId(), null, f.spuId())).isNull();
    }

    /** 发布人不能为空，失败不得创建半发布身份或破坏现有草稿。 */
    @Test
    void refusesAnonymousPublishAndRollsBackImmediatePublication() {
        Fixture f = fixture();
        assertThatThrownBy(() -> service.onBuyerProductSelected(f.buyerId(), f.sku(), overrides(config("90")), null))
                .isInstanceOf(ServiceException.class);
        assertThat(service.getDetail(Scope.BUYER, f.buyerId(), null, f.spuId())).isNull();
        TemplateDetail draft = saveBuyerDraft(f, List.of(new RegionRule(RegionType.NATIONAL, null, config("90"))));
        assertThatThrownBy(() -> service.publishByCode(draft.template().templateCode(), draft.drafts().getFirst().id(), draft.template().version(), null))
                .isInstanceOf(ServiceException.class);
        assertThat(service.getDetailByCode(draft.template().templateCode()).template().version()).isEqualTo(draft.template().version());
        assertThat(service.findBuyerPricing(f.buyerId(), f.spuId())).isNull();
    }

    /** 新模板草稿便捷方法。 */
    private TemplateDetail saveBuyerDraft(Fixture f, List<RegionRule> rules) {
        return service.saveDraft(new DraftCommand(Scope.BUYER, f.buyerId(), null, f.spuId(), "采购商电影模板", null, null, rules), 7L);
    }

    /** 发布始终携带读取到的精确身份版本。 */
    private TemplateDetail publish(TemplateDetail draft) {
        return service.publishByCode(draft.template().templateCode(), draft.drafts().getFirst().id(), draft.template().version(), 7L);
    }
}
