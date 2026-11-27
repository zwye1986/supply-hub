package com.aifuli.module.supplychain.tradecore.catalog.movie;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aifuli.framework.common.biz.system.dict.DictDataCommonApi;
import com.aifuli.framework.common.exception.ErrorCode;
import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProjectStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.ProjectListingStatus;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.*;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;

/** 生产 073 迁移、MySQL、表达式引擎和真实本地事务的模板生命周期验证。 */
class MoviePricingServiceIntegrationTest extends MoviePricingMySqlTestSupport {
    private static final long OPERATOR = 9L;
    private static final String BEIJING_TWO_TICKETS = "(cityCode == \"110100\" && quantity >= 2)";

    /** 项目独立发布同城市两条规则，历史版本完整保留，后续草稿与公开指针隔离。 */
    @Test
    void publishesProjectWithoutBuyerTemplateAndKeepsHistoricalRules() {
        Fixture f = fixture();
        RuleDraft visual = beijingVisual(2);
        RuleDraft manual = expression("BEIJING_CINEMA", 20, "cityCode == '110100' && cinemaCode == 'BJ01'");
        DraftSaved first = service.saveDraft(draft(f, Scope.PROJECT, null, null, List.of(manual, visual)), OPERATOR);
        assertThat(first.version()).isEqualTo(1L);
        assertThat(first.draftVersion().status()).isEqualTo(VersionStatus.DRAFT);
        assertThat(first.draftVersion().schemaVersion()).isEqualTo(1);
        assertThat(service.getVersion(Scope.PROJECT, f.buyerId(), f.projectId(), f.spuId(), null)).isNull();
        assertThat(service.getVersion(Scope.BUYER, f.buyerId(), null, f.spuId(), null)).isNull();

        // 用 MySQL 回读原稿和三式，验证精确小数往返及手写模式的 SQL NULL。
        VersionSnapshot stored = service.getVersionByCode(first.templateCode(), first.draftVersion().id());
        assertThat(stored.rules()).extracting(RuleSnapshot::ruleCode).containsExactly("BJ_MULTI_TICKET", "BEIJING_CINEMA");
        RuleSnapshot storedVisual = stored.rules().getFirst();
        assertThat(storedVisual.visualConfig()).isEqualTo(visual.visualConfig());
        assertThat(storedVisual.conditionExpression()).isEqualTo(BEIJING_TWO_TICKETS);
        assertThat(storedVisual.distributionPriceExpression()).isEqualTo("marketPrice * 0.85 + 2");
        assertThat(storedVisual.salesPriceExpression()).isEqualTo("marketPrice * 0.9 + 3");
        assertThat(stored.rules().getLast().conditionExpression()).isEqualTo(manual.conditionExpression());
        assertThat(stored.rules().getLast().visualConfig()).isNull();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM sc_movie_pricing_expression_rule
                WHERE template_version_id=? AND rule_mode='EXPRESSION'
                    AND visual_schema_version IS NULL AND visual_config_json IS NULL
                """, Long.class, stored.id())).isEqualTo(1L);

        TemplateDetail v1 = publish(first);
        assertThat(v1.template().version()).isEqualTo(2L);
        assertThat(v1.currentVersion().id()).isEqualTo(stored.id());
        assertThat(v1.currentVersion().publishedBy()).isEqualTo(OPERATOR);
        assertThat(v1.currentVersion().rules().getFirst().taxMetadata().taxRateLabel()).isEqualTo("不征税");
        assertThat(v1.drafts()).isEmpty();

        setTaxRate("新版不征税标签", true);
        DraftSaved next = service.saveDraft(draft(f, Scope.PROJECT, v1.template().version(), null,
                List.of(beijingVisual(3))), OPERATOR);
        assertThat(next.draftVersion().versionNo()).isEqualTo(2);
        assertThat(service.getVersion(Scope.PROJECT, f.buyerId(), f.projectId(), f.spuId(), null)).isEqualTo(v1.currentVersion());
        assertThat(service.getVersion(Scope.PROJECT, f.buyerId(), f.projectId(), f.spuId(), next.draftVersion().id())
                .rules().getFirst().conditionExpression()).contains("quantity >= 3");

        TemplateDetail v2 = publish(next);
        assertThat(v2.currentVersion().rules().getFirst().taxMetadata().taxRateLabel()).isEqualTo("新版不征税标签");
        assertThat(v2.publishedVersions()).extracting(PublishedVersion::id).containsExactly(next.draftVersion().id(), stored.id());
        assertThat(service.getVersionByCode(first.templateCode(), stored.id())).isEqualTo(v1.currentVersion());
        assertThat(service.listTemplates(f.buyerId(), f.projectId(), f.spuId())).containsExactly(v2);
    }

    /** 全量覆盖同一草稿，拒绝陈旧发布与编辑已发布版本，空规则集仍可发布。 */
    @Test
    void editsDraftByVersionAndPublishesAnEmptyRuleSet() {
        Fixture f = fixture();
        DraftSaved first = service.saveDraft(draft(f, Scope.BUYER, null, null, List.of(beijingVisual(2))), OPERATOR);
        DraftSaved cleared = service.saveDraft(draft(f, Scope.BUYER, first.version(), first.draftVersion().id(), List.of()), OPERATOR);
        assertThat(cleared.draftVersion().id()).isEqualTo(first.draftVersion().id());
        assertThat(cleared.draftVersion().versionNo()).isEqualTo(first.draftVersion().versionNo());
        assertThat(cleared.version()).isEqualTo(first.version() + 1);
        assertCode(MOVIE_PRICING_VERSION_CONFLICT, () -> publish(first));
        assertThat(service.getDetailByCode(first.templateCode()).currentVersion()).isNull();

        setTaxRate("已停用", false);
        TemplateDetail published = publish(cleared);
        assertThat(published.currentVersion().status()).isEqualTo(VersionStatus.PUBLISHED);
        assertThat(published.currentVersion().rules()).isEmpty();
        assertCode(MOVIE_PRICING_VERSION_INVALID, () -> service.saveDraft(draft(f, Scope.BUYER,
                published.template().version(), published.currentVersion().id(), List.of(beijingVisual(2))), OPERATOR));
    }

    /**
     * 陈旧草稿保存必须保留最新草稿、模板乐观锁和当前发布指针。
     * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#t05-模板版本生命周期。
     */
    @Test
    void rejectsStaleDraftEditWithoutOverwritingStoredState() {
        // 先发布基线规则，再用更新后的乐观锁编辑同一下一版草稿。
        Fixture fixture = fixture();
        TemplateDetail published = publish(service.saveDraft(draft(fixture, Scope.BUYER, null, null,
                List.of(beijingVisual(2))), OPERATOR));
        DraftSaved original = service.saveDraft(draft(fixture, Scope.BUYER, published.template().version(), null,
                List.of(beijingVisual(3))), OPERATOR);
        Long draftId = original.draftVersion().id();
        DraftSaved latest = service.saveDraft(draft(fixture, Scope.BUYER, original.version(), draftId,
                List.of(beijingVisual(4))), OPERATOR);

        // 模拟旧页面提交另一条合法配置，使拒绝结果只取决于陈旧的期望版本。
        assertCode(MOVIE_PRICING_VERSION_CONFLICT, () -> service.saveDraft(draft(fixture, Scope.BUYER,
                original.version(), draftId, List.of(beijingVisual(5))), OPERATOR));

        // 从 MySQL 回读，核对发布指针和最新草稿的版本、状态及完整规则。
        TemplateDetail stored = service.getDetailByCode(latest.templateCode());
        assertThat(stored.template().version()).isEqualTo(latest.version());
        assertThat(stored.template().currentVersionId()).isEqualTo(published.currentVersion().id());
        assertThat(stored.currentVersion()).isEqualTo(published.currentVersion());
        assertThat(stored.drafts()).singleElement().satisfies(saved -> {
            assertThat(saved.id()).isEqualTo(draftId);
            assertThat(saved.versionNo()).isEqualTo(latest.draftVersion().versionNo());
            assertThat(saved.status()).isEqualTo(VersionStatus.DRAFT);
            assertThat(saved.rules()).isEqualTo(latest.draftVersion().rules());
        });
    }

    /** 发布重新编译已保存的 VISUAL 原稿，并按当时字典取标签，历史读取不查字典。 */
    @Test
    void publicationRebuildsVisualExpressionsAndRefreshesTaxSnapshot() {
        Fixture f = fixture();
        DraftSaved saved = service.saveDraft(draft(f, Scope.BUYER, null, null, List.of(beijingVisual(2))), OPERATOR);
        Long draftId = saved.draftVersion().id();
        jdbc.update("UPDATE sc_movie_pricing_expression_rule SET distribution_price_expression=? WHERE template_version_id=?",
                "marketPrice", draftId);
        setTaxRate("发布时税务标签", true);
        TemplateDetail published = publish(saved);
        assertThat(published.currentVersion().rules().getFirst().distributionPriceExpression()).isEqualTo("marketPrice * 0.85 + 2");
        setTaxRate("字典已停用", false);
        assertThat(service.getVersionByCode(saved.templateCode(), draftId).rules().getFirst()
                .taxMetadata().taxRateLabel()).isEqualTo("发布时税务标签");
    }

    /** 发布失败保留草稿、旧指针和乐观锁，库存原稿与手写表达式都须重新校验。 */
    @Test
    void rejectsDisabledTaxAndInvalidStoredDraftsWithoutMovingThePointer() {
        Fixture f = fixture();
        TemplateDetail active = publish(service.saveDraft(draft(f, Scope.PROJECT, null, null, List.of()), OPERATOR));
        DraftSaved next = service.saveDraft(draft(f, Scope.PROJECT, active.template().version(), null,
                List.of(beijingVisual(2), expression("MANUAL", 20, "quantity >= 2"))), OPERATOR);
        Long draftId = next.draftVersion().id();

        setTaxRate("已停用", false);
        assertCode(MOVIE_PRICING_RULE_INVALID, () -> publish(next));
        setTaxRate("不征税", true);
        jdbc.update("UPDATE sc_movie_pricing_expression_rule SET condition_expression=? WHERE template_version_id=? AND rule_code=?",
                "marketPrice > 10", draftId, "MANUAL");
        assertCode(MOVIE_PRICING_RULE_INVALID, () -> publish(next));
        jdbc.update("""
                UPDATE sc_movie_pricing_expression_rule
                SET visual_config_json=JSON_SET(visual_config_json, '$.legacy', true)
                WHERE template_version_id=? AND rule_code=?
                """, draftId, "BJ_MULTI_TICKET");
        assertCode(MOVIE_PRICING_VERSION_INVALID, () -> publish(next));
        assertThat(service.getVersion(Scope.PROJECT, f.buyerId(), f.projectId(), f.spuId(), null)).isEqualTo(active.currentVersion());
        assertThat(jdbc.queryForObject("SELECT version FROM sc_movie_pricing_template WHERE template_code=?", Long.class,
                next.templateCode())).isEqualTo(next.version());
        assertThat(jdbc.queryForObject("SELECT status FROM sc_movie_pricing_template_version WHERE id=?", String.class,
                draftId)).isEqualTo(VersionStatus.DRAFT.name());
    }

    /** 版本号不能跨模板使用，采购商、项目和有效选品均由真实关系确认。 */
    @Test
    void rejectsWrongScopeUnselectedProductsAndForeignVersions() {
        Fixture f = fixture();
        Fixture other = fixture();
        DraftSaved own = service.saveDraft(draft(f, Scope.PROJECT, null, null, List.of()), OPERATOR);
        DraftSaved foreign = service.saveDraft(draft(other, Scope.PROJECT, null, null, List.of()), OPERATOR);
        assertCode(MOVIE_PRICING_SCOPE_INVALID, () -> service.saveDraft(new DraftCommand(Scope.PROJECT, other.buyerId(),
                f.projectId(), f.spuId(), null, null, null, List.of()), OPERATOR));
        assertCode(MOVIE_PRICING_VERSION_INVALID, () -> service.getVersionByCode(own.templateCode(), foreign.draftVersion().id()));
        assertCode(MOVIE_PRICING_VERSION_INVALID, () -> service.publishByCode(own.templateCode(),
                new PublishCommand(foreign.draftVersion().id(), own.version()), OPERATOR));
        assertCode(MOVIE_PRICING_VERSION_INVALID, () -> service.saveDraft(draft(f, Scope.PROJECT, own.version(),
                foreign.draftVersion().id(), List.of()), OPERATOR));
        assertCode(MOVIE_PRICING_SCOPE_INVALID, () -> service.publishByCode(own.templateCode(),
                new PublishCommand(own.draftVersion().id(), own.version()), null));

        jdbc.update("UPDATE sc_project_listing SET status=? WHERE project_id=?", ProjectListingStatus.REMOVED.getCode(), f.projectId());
        assertCode(MOVIE_PRICING_PRODUCT_NOT_SELECTED, () -> publish(own));
        assertThat(service.getDetailByCode(foreign.templateCode()).currentVersion()).isNull();
    }

    /** 同采购商的一个项目移除选品后，三个模板及各自版本仍可读取。 */
    @Test
    void keepsTemplateArchiveReadableAfterSelectionRemovalAndSuspension() {
        Fixture first = fixture();
        Fixture second = additionalProject(first);
        TemplateDetail buyer = publish(service.saveDraft(draft(first, Scope.BUYER, null, null, List.of()), OPERATOR));
        TemplateDetail projectOne = publish(service.saveDraft(draft(first, Scope.PROJECT, null, null, List.of()), OPERATOR));
        DraftSaved original = service.saveDraft(draft(second, Scope.PROJECT, null, null, List.of(beijingVisual(2))), OPERATOR);
        TemplateDetail projectTwo = publish(original);
        DraftSaved next = service.saveDraft(draft(second, Scope.PROJECT, projectTwo.template().version(), null,
                List.of(beijingVisual(3))), OPERATOR);
        TemplateDetail latest = publish(next);
        DraftSaved unpublished = service.saveDraft(draft(second, Scope.PROJECT, latest.template().version(), null, List.of()), OPERATOR);

        jdbc.update("UPDATE sc_project_listing SET status=? WHERE project_id=?",
                ProjectListingStatus.REMOVED.getCode(), second.projectId());
        assertThat(service.listTemplates(first.buyerId(), null, null)).extracting(detail -> detail.template().templateCode())
                .containsExactly(buyer.template().templateCode(), projectOne.template().templateCode(), original.templateCode());
        assertThat(service.getVersionByCode(original.templateCode(), original.draftVersion().id()))
                .isEqualTo(projectTwo.currentVersion());
        assertThat(service.getVersion(Scope.PROJECT, second.buyerId(), second.projectId(), second.spuId(), null))
                .isEqualTo(latest.currentVersion());
        assertCode(MOVIE_PRICING_PRODUCT_NOT_SELECTED, () -> publish(unpublished));
        assertCode(MOVIE_PRICING_PRODUCT_NOT_SELECTED, () -> service.saveDraft(draft(second, Scope.PROJECT,
                unpublished.version(), unpublished.draftVersion().id(), List.of()), OPERATOR));

        jdbc.update("UPDATE sc_buyer_project SET status=? WHERE id=?", BuyerProjectStatus.SUSPENDED.getCode(), second.projectId());
        jdbc.update("UPDATE sc_buyer SET status=? WHERE id=?", BuyerStatus.SUSPENDED.getCode(), second.buyerId());
        assertThat(service.listTemplates(second.buyerId(), second.projectId(), second.spuId()))
                .extracting(detail -> detail.template().templateCode()).containsExactly(original.templateCode());
        assertThat(service.getDetail(Scope.PROJECT, second.buyerId(), second.projectId(), second.spuId()))
                .isEqualTo(service.getDetailByCode(original.templateCode()));
        assertThat(service.getVersionByCode(original.templateCode(), original.draftVersion().id()))
                .isEqualTo(projectTwo.currentVersion());
        assertThat(service.getVersionByCode(original.templateCode(), unpublished.draftVersion().id()).status())
                .isEqualTo(VersionStatus.DRAFT);
        assertCode(MOVIE_PRICING_SCOPE_INVALID, () -> publish(unpublished));
    }

    /** 非空指针若误指向其它模板、草稿或未知结构版本，读取应明确拒绝。 */
    @Test
    void rejectsDamagedCurrentVersionPointers() {
        Fixture f = fixture();
        DraftSaved own = service.saveDraft(draft(f, Scope.PROJECT, null, null, List.of()), OPERATOR);
        DraftSaved buyer = service.saveDraft(draft(f, Scope.BUYER, null, null, List.of()), OPERATOR);
        Long foreignPublished = publish(buyer).currentVersion().id();
        for (Long invalidId : List.of(own.draftVersion().id(), foreignPublished, Long.MAX_VALUE)) {
            jdbc.update("UPDATE sc_movie_pricing_template SET current_version_id=? WHERE template_code=?", invalidId, own.templateCode());
            assertCode(MOVIE_PRICING_VERSION_INVALID, () -> service.getDetailByCode(own.templateCode()));
        }
        jdbc.update("UPDATE sc_movie_pricing_template_version SET schema_version=2 WHERE id=?", foreignPublished);
        assertCode(MOVIE_PRICING_VERSION_INVALID, () -> service.getVersionByCode(buyer.templateCode(), foreignPublished));
    }

    /** 两个并发发布共用期望版本，一个成功，另一个草稿仍可供刷新后编辑。 */
    @Test
    void concurrentPublicationHasOneWinner() throws Exception {
        Fixture f = fixture();
        DraftSaved first = service.saveDraft(draft(f, Scope.PROJECT, null, null, List.of()), OPERATOR);
        DraftSaved second = service.saveDraft(draft(f, Scope.PROJECT, first.version(), null, List.of()), OPERATOR);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var one = executor.submit(() -> publishConcurrently(first, second.version(), ready, go));
            var two = executor.submit(() -> publishConcurrently(second, second.version(), ready, go));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            assertThat(List.of(one.get(10, TimeUnit.SECONDS), two.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(0, MOVIE_PRICING_VERSION_CONFLICT.getCode());
        } finally {
            go.countDown();
            executor.shutdownNow();
        }
        TemplateDetail detail = service.getDetailByCode(first.templateCode());
        assertThat(detail.template().version()).isEqualTo(second.version() + 1);
        assertThat(detail.publishedVersions()).hasSize(1);
        assertThat(detail.drafts()).hasSize(1);
        assertThat(detail.template().currentVersionId()).isEqualTo(detail.publishedVersions().getFirst().id());
    }

    /**
     * 从第二个事务尝试获取下架所需的行锁；即使当前写入已完成 SQL，提交前下架也不能越过它。
     * 见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#t05-模板版本生命周期。
     */
    @ParameterizedTest
    @EnumSource(Scope.class)
    void draftAndPublicationKeepSelectionLockedUntilCommit(Scope scope) {
        Fixture f = fixture();
        DraftSaved saved = writeTransaction().execute(status -> {
            DraftSaved result = service.saveDraft(draft(f, scope, null, null, List.of()), OPERATOR);
            assertSelectionLocked(f, scope);
            return result;
        });
        writeTransaction().executeWithoutResult(status -> {
            publish(saved);
            assertSelectionLocked(f, scope);
        });
        assertThat(service.getDetailByCode(saved.templateCode()).currentVersion().id()).isEqualTo(saved.draftVersion().id());
    }

    /** NOWAIT 只接受 MySQL 的锁冲突，SQL 错误或找不到夹具均会令测试失败。 */
    private void assertSelectionLocked(Fixture f, Scope scope) {
        var separate = writeTransaction();
        separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        separate.executeWithoutResult(status -> {
            if (scope == Scope.PROJECT) {
                assertRowLocked("SELECT id FROM sc_buyer_project WHERE id=? FOR UPDATE NOWAIT", f.projectId());
                assertRowLocked("SELECT id FROM sc_project_listing WHERE project_id=? FOR UPDATE NOWAIT", f.projectId());
            }
            assertRowLocked("SELECT id FROM sc_buyer_product WHERE buyer_id=? FOR UPDATE NOWAIT", f.buyerId());
        });
    }

    /** 独立连接只查询该采购商测试夹具的唯一记录。 */
    private void assertRowLocked(String sql, Long id) {
        assertThatThrownBy(() -> jdbc.queryForObject(sql, Long.class, id)).rootCause()
                .isInstanceOfSatisfying(SQLException.class, cause -> assertThat(cause.getErrorCode()).isEqualTo(3572));
    }

    /** 字典查询中由另一条 MySQL 连接 NOWAIT 锁同一采购商，证明两条写路径均在取锁前外呼。 */
    @Test
    void queriesTaxBeforeTakingBuyerLockForDraftAndPublication() {
        Fixture fixture = fixture();
        var independent = writeTransaction();
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var client = context.getBean(DictDataCommonApi.class);
        var dictionary = client.getDictDataList(TaxRateDictionaryAdapter.DICT_TYPE);
        var probes = new AtomicInteger();
        doAnswer(invocation -> {
            Long lockedId = independent.execute(status -> jdbc.queryForObject(
                    "SELECT id FROM sc_buyer WHERE id=? FOR UPDATE NOWAIT", Long.class, fixture.buyerId()));
            assertThat(lockedId).isEqualTo(fixture.buyerId());
            probes.incrementAndGet();
            return dictionary;
        }).when(client).getDictDataList(TaxRateDictionaryAdapter.DICT_TYPE);

        DraftSaved saved = service.saveDraft(draft(fixture, Scope.BUYER, null, null, List.of(beijingVisual(2))), OPERATOR);
        assertThat(publish(saved).currentVersion().status()).isEqualTo(VersionStatus.PUBLISHED);
        assertThat(probes.get()).isEqualTo(2);
    }

    /** 事务回滚恢复规则和指针，草稿及发布的成功日志仅在真实提交后出现。 */
    @Test
    void rollsBackRulesAndPointerTogetherAndLogsOnlyAfterCommit() {
        Fixture f = fixture();
        Logger logger = (Logger) LoggerFactory.getLogger(MoviePricingService.class);
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.addAppender(events);
        try (var trace = MDC.putCloseable("traceId", "t05-template-commit")) {
            DraftSaved saved = service.saveDraft(draft(f, Scope.BUYER, null, null, List.of(beijingVisual(2))), OPERATOR);
            assertThat(events.list).hasSize(1);
            assertCommitEvent(events.list.getFirst(), "[saveDraft]", saved, "toStatus=DRAFT");

            setTaxRate("事务内更新的标签", true);
            writeTransaction().executeWithoutResult(status -> {
                DraftSaved edited = service.saveDraft(draft(f, Scope.BUYER, saved.version(), saved.draftVersion().id(),
                        List.of(beijingVisual(3))), OPERATOR);
                assertThat(publish(edited).currentVersion().rules().getFirst().taxMetadata().taxRateLabel()).isEqualTo("事务内更新的标签");
                assertThat(events.list).hasSize(1);
                status.setRollbackOnly();
            });
            TemplateDetail detail = service.getDetailByCode(saved.templateCode());
            assertThat(detail.template().version()).isEqualTo(saved.version());
            assertThat(detail.currentVersion()).isNull();
            assertThat(detail.drafts().getFirst().rules().getFirst().taxMetadata().taxRateLabel()).isEqualTo("不征税");

            publish(saved);
            assertThat(events.list).hasSize(2);
            assertCommitEvent(events.list.getLast(), "[publishByCode]", saved, "fromStatus=DRAFT, toStatus=PUBLISHED");
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }

    /** 验证日志沿用调用链编号，并仅回显版本与操作元数据。 */
    private void assertCommitEvent(ILoggingEvent event, String action, DraftSaved saved, String status) {
        assertThat(event.getMDCPropertyMap()).containsEntry("traceId", "t05-template-commit");
        assertThat(event.getFormattedMessage()).startsWith(action).contains("templateCode=" + saved.templateCode(),
                "versionId=" + saved.draftVersion().id(), "versionNo=" + saved.draftVersion().versionNo(),
                "ruleCount=1", "operatorId=" + OPERATOR, status, "outcome=SUCCESS", "elapsedMs=")
                .doesNotContain("marketPrice", "visualConfig", "\n");
    }

    /** 使用生产事务管理器验证真实提交及隔离行为。 */
    private TransactionTemplate writeTransaction() {
        var transaction = new TransactionTemplate(context.getBean("supplyChainTransactionManager", PlatformTransactionManager.class));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction;
    }

    private int publishConcurrently(DraftSaved draft, Long version, CountDownLatch ready, CountDownLatch go) throws InterruptedException {
        ready.countDown();
        if (!go.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("并发发布未同时就绪");
        }
        try {
            service.publishByCode(draft.templateCode(), new PublishCommand(draft.draftVersion().id(), version), OPERATOR);
            return 0;
        } catch (ServiceException ex) {
            return ex.getCode();
        }
    }

    private TemplateDetail publish(DraftSaved draft) {
        return service.publishByCode(draft.templateCode(), new PublishCommand(draft.draftVersion().id(), draft.version()), OPERATOR);
    }

    private static void assertCode(ErrorCode code, ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ServiceException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(code.getCode()));
    }
}
