package com.aifuli.module.supplychain.tradecore.catalog.movie;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aifuli.framework.common.exception.ErrorCode;
import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.framework.tracer.core.async.MdcTaskDecorator;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.ProjectListingMapper;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProductStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProjectStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.ProjectListingStatus;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MovieProjectPricingVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.ProjectBasePricing;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.PublishCommand;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.Scope;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicFormulaRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicHideRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicServiceFeeRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicTaxMetadata;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.FixedOperator;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.PriceBase;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.PriceMode;
import com.aifuli.module.supplychain.tradecore.profile.domain.ProductTypeTag;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_PRODUCT_NOT_SELECTED;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_RULE_INVALID;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_SCOPE_INVALID;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_VERSION_CONFLICT;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_VERSION_INVALID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.ThrowableAssert.ThrowingCallable;

/**
 * 在真实 MySQL 和生产 Liquibase 结构中验证项目基础公式的归属、版本快照与事务边界。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#t06-项目基础公式版本生命周期。
 */
class MovieProjectBasePricingIntegrationTest extends MoviePricingMySqlTestSupport {
    /** 测试发布人和默认公式参数，发布标签以测试字典快照为准。 */
    private static final Long OPERATOR_ID = 9L;
    private static final String FAST_PERCENTAGE = "92.13";
    private static final String SLOW_PERCENTAGE = "86.05";

    /** 通过 Spring 代理调用真实服务以执行事务。 */
    private MovieProjectBasePricingService basePricing;

    /** 在共享数据库夹具上装配 T06 服务。 */
    @Override
    protected Class<?> contextConfiguration() {
        return BasePricingConfiguration.class;
    }

    /** 获取实际的事务代理。 */
    @BeforeEach
    void loadService() {
        basePricing = context.getBean(MovieProjectBasePricingService.class);
    }

    /** 快慢票独立升级，税率标签随版本冻结，模板及标品价格记录保持原值。 */
    @Test
    void publishesIndependentListingsAndPreservesPreviousSnapshots() {
        Fixture fast = fixture();
        Fixture slow = additionalMovieListing(fast);
        ProjectBasePricing unconfigured = current(fast);
        assertThat(unconfigured.configured()).isFalse();
        assertThat(unconfigured.listingCode()).isEqualTo(fast.listingCode());
        assertThat(unconfigured.platformSkuCode()).isEqualTo(fast.sku().getSkuCode());
        assertThat(unconfigured.pricingId()).isNull();
        assertThat(unconfigured.version()).isNull();
        assertThat(unconfigured.currentVersionId()).isNull();
        assertThat(unconfigured.currentVersionNo()).isNull();
        assertThat(unconfigured.config()).isNull();
        assertThat(unconfigured.publishedBy()).isNull();
        assertThat(unconfigured.publishedAt()).isNull();

        ProjectBasePricing first = save(fast, null, config(FAST_PERCENTAGE));
        assertThat(first.version()).isEqualTo(1L);
        assertThat(first.currentVersionNo()).isEqualTo(1);
        assertThat(first.publishedBy()).isEqualTo(OPERATOR_ID);
        assertThat(first.publishedAt()).isNotNull();
        assertThat(first.config().taxMetadata().taxRateLabel()).isEqualTo("不征税");
        assertThat(basePricing.getCurrent(fast.projectId(), fast.listingId())).isEqualTo(first);
        assertThat(current(slow).configured()).isFalse();

        ProjectBasePricing slowFirst = save(slow, null, config(SLOW_PERCENTAGE));
        assertThat(slowFirst.pricingId()).isNotEqualTo(first.pricingId());
        assertThat(slowFirst.currentVersionNo()).isEqualTo(1);
        assertThat(current(slow)).isEqualTo(slowFirst);
        assertThat(current(slow).config().salesRule().mode()).isEqualTo(PriceMode.DIRECT_MARKET_PRICE);

        var versionMapper = context.getBean(MovieProjectPricingVersionMapper.class);
        var oldVersion = versionMapper.selectById(first.currentVersionId());
        var templateDraft = service.saveDraft(draft(fast, Scope.PROJECT, null, null, List.of()), OPERATOR_ID);
        var template = service.publishByCode(templateDraft.templateCode(),
                new PublishCommand(templateDraft.draftVersion().id(), templateDraft.version()), OPERATOR_ID);
        var listingMapper = context.getBean(ProjectListingMapper.class);
        var originalListing = listingMapper.selectById(fast.listingId());

        setTaxRate("新版不征税", true);
        ProjectBasePricing second = save(fast, first.version(), config("95.01"));
        assertThat(second.pricingId()).isEqualTo(first.pricingId());
        assertThat(second.version()).isEqualTo(2L);
        assertThat(second.currentVersionNo()).isEqualTo(2);
        assertThat(second.currentVersionId()).isNotEqualTo(first.currentVersionId());
        assertThat(second.config().taxMetadata().taxRateLabel()).isEqualTo("新版不征税");

        // 禁用字典后，读回的版本仍按其已存税务信息和十进制参数解释。
        setTaxRate("已禁用税率", false);
        assertThat(current(fast)).isEqualTo(second);
        assertThat(current(slow)).isEqualTo(slowFirst);
        assertThat(versionMapper.selectById(first.currentVersionId())).isEqualTo(oldVersion);
        assertThat(service.getDetailByCode(templateDraft.templateCode())).isEqualTo(template);
        assertThat(listingMapper.selectById(fast.listingId())).isEqualTo(originalListing);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_project_listing_version WHERE listing_id=?",
                Long.class, fast.listingId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_project_sku_pricing WHERE listing_id=?",
                Long.class, fast.listingId())).isZero();
    }

    /** 只有归属正确且仍有效的项目、listing 和电影货品可以读写基础公式。 */
    @Test
    void rejectsForeignRemovedAndNonMovieListings() {
        Fixture selected = fixture();
        Fixture otherProject = additionalProject(selected);
        DynamicPricingConfig config = config(FAST_PERCENTAGE);
        assertCode(MOVIE_PRICING_SCOPE_INVALID, () -> basePricing.saveByCode(otherProject.projectCode(),
                selected.listingCode(), null, config, OPERATOR_ID));
        assertCode(MOVIE_PRICING_SCOPE_INVALID, () -> basePricing.getCurrent(otherProject.projectId(), selected.listingId()));
        assertCode(MOVIE_PRICING_PRODUCT_NOT_SELECTED, () -> basePricing.getCurrentByCode(selected.projectCode(), "PLT_MISSING"));

        jdbc.update("UPDATE sc_buyer_project SET status=? WHERE id=?", BuyerProjectStatus.SUSPENDED.getCode(), selected.projectId());
        assertCode(MOVIE_PRICING_SCOPE_INVALID, () -> save(selected, null, config));
        jdbc.update("UPDATE sc_buyer_project SET status=? WHERE id=?", BuyerProjectStatus.ACTIVE.getCode(), selected.projectId());

        jdbc.update("UPDATE sc_buyer_product SET status=? WHERE buyer_id=? AND platform_sku_id=?",
                BuyerProductStatus.REMOVED.getCode(), selected.buyerId(), selected.sku().getId());
        assertCode(MOVIE_PRICING_PRODUCT_NOT_SELECTED, () -> save(selected, null, config));
        jdbc.update("UPDATE sc_buyer_product SET status=? WHERE buyer_id=? AND platform_sku_id=?",
                BuyerProductStatus.ACTIVE.getCode(), selected.buyerId(), selected.sku().getId());

        jdbc.update("UPDATE sc_platform_spu SET product_type=? WHERE id=?", ProductTypeTag.EQUITY_PRODUCT.name(), selected.spuId());
        assertCode(MOVIE_PRICING_SCOPE_INVALID, () -> save(selected, null, config));
        jdbc.update("UPDATE sc_platform_spu SET product_type=? WHERE id=?", ProductTypeTag.MOVIE.name(), selected.spuId());

        jdbc.update("UPDATE sc_project_listing SET status=? WHERE id=?", ProjectListingStatus.REMOVED.getCode(), selected.listingId());
        assertCode(MOVIE_PRICING_PRODUCT_NOT_SELECTED, () -> current(selected));
        assertCode(MOVIE_PRICING_PRODUCT_NOT_SELECTED, () -> save(selected, null, config));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_movie_project_pricing WHERE listing_id=?",
                Long.class, selected.listingId())).isZero();
    }

    /** 失效配置与陈旧编辑均不推进版本，首次建档必须使用空期望版本。 */
    @Test
    void rejectsBadConfigAndStaleVersionBeforeWriting() {
        Fixture selected = fixture();
        DynamicPricingConfig config = config(FAST_PERCENTAGE);
        assertCode(MOVIE_PRICING_VERSION_CONFLICT, () -> save(selected, 0L, config));
        assertCode(MOVIE_PRICING_RULE_INVALID, () -> save(selected, null, null));
        setTaxRate("已禁用税率", false);
        assertCode(MOVIE_PRICING_RULE_INVALID, () -> save(selected, null, config));
        assertThat(current(selected).pricingId()).isNull();

        setTaxRate("不征税", true);
        ProjectBasePricing saved = save(selected, null, config);
        setTaxRate("", true);
        assertCode(MOVIE_PRICING_VERSION_CONFLICT, () -> save(selected, null, config));
        assertCode(MOVIE_PRICING_RULE_INVALID, () -> save(selected, saved.version(), config));
        assertThat(current(selected)).isEqualTo(saved);
        assertThat(versionCount(saved.pricingId())).isEqualTo(1L);
    }

    /** 非空指针指向其他商品版本、未知结构或缺失字段时，查询应报告版本异常。 */
    @Test
    void rejectsCorruptCurrentVersionInsteadOfReturningUnconfigured() {
        Fixture selected = fixture();
        ProjectBasePricing own = save(selected, null, config(FAST_PERCENTAGE));
        ProjectBasePricing foreign = save(additionalMovieListing(selected), null, config(SLOW_PERCENTAGE));
        jdbc.update("UPDATE sc_movie_project_pricing SET current_version_id=? WHERE id=?", foreign.currentVersionId(), own.pricingId());
        assertCode(MOVIE_PRICING_VERSION_INVALID, () -> current(selected));

        // 身份还在而指针为空时仍明确未配置，并保留可用于写入的乐观锁版本。
        jdbc.update("UPDATE sc_movie_project_pricing SET current_version_id=NULL WHERE id=?", own.pricingId());
        ProjectBasePricing unconfigured = current(selected);
        assertThat(unconfigured.configured()).isFalse();
        assertThat(unconfigured.config()).isNull();
        assertThat(unconfigured.pricingId()).isEqualTo(own.pricingId());
        assertThat(unconfigured.version()).isEqualTo(own.version());

        jdbc.update("UPDATE sc_movie_project_pricing SET current_version_id=? WHERE id=?", own.currentVersionId(), own.pricingId());
        jdbc.update("UPDATE sc_movie_project_pricing_version SET schema_version=2 WHERE id=?", own.currentVersionId());
        assertCode(MOVIE_PRICING_VERSION_INVALID, () -> current(selected));

        jdbc.update("""
                UPDATE sc_movie_project_pricing_version
                SET schema_version=1, pricing_config_json=JSON_REMOVE(pricing_config_json, '$.serviceFeeRule.hideCopy')
                WHERE id=?
                """, own.currentVersionId());
        assertCode(MOVIE_PRICING_VERSION_INVALID, () -> current(selected));
    }

    /** 并发首次建档和并发升级均只能各发布一个版本。 */
    @Test
    void concurrentSavesPublishExactlyOneVersionPerExpectedVersion() throws Exception {
        Fixture selected = fixture();
        assertConcurrentSave(selected, null);
        ProjectBasePricing first = current(selected);
        assertThat(first.version()).isEqualTo(1L);
        assertThat(versionCount(first.pricingId())).isEqualTo(1L);

        assertConcurrentSave(selected, first.version());
        ProjectBasePricing next = current(selected);
        assertThat(next.pricingId()).isEqualTo(first.pricingId());
        assertThat(next.version()).isEqualTo(2L);
        assertThat(next.currentVersionNo()).isEqualTo(2);
        assertThat(versionCount(next.pricingId())).isEqualTo(2L);
    }

    /** 外层事务回滚时同时撤销身份、版本和指针，发布日志在真实提交后出现。 */
    @Test
    void keepsProjectAndListingLockedAndRollsBackVersionAndPointer() {
        Fixture selected = fixture();
        DynamicPricingConfig config = config(FAST_PERCENTAGE);
        Logger logger = (Logger) LoggerFactory.getLogger(MovieProjectBasePricingService.class);
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.addAppender(events);
        try (var trace = MDC.putCloseable("traceId", "t06-formula-commit")) {
            var rolledBack = writeTransaction().execute(transaction -> {
                ProjectBasePricing inserted = save(selected, null, config);
                assertThat(inserted.configured()).isTrue();
                assertThat(events.list).isEmpty();
                assertSelectionLocked(selected);
                transaction.setRollbackOnly();
                return inserted;
            });
            assertThat(rolledBack).isNotNull();
            assertThat(current(selected).pricingId()).isNull();
            assertThat(versionCount(rolledBack.pricingId())).isZero();
            assertThat(events.list).isEmpty();

            ProjectBasePricing saved = save(selected, null, config);
            writeTransaction().executeWithoutResult(transaction -> {
                assertThat(save(selected, saved.version(), config(SLOW_PERCENTAGE)).currentVersionNo()).isEqualTo(2);
                transaction.setRollbackOnly();
            });
            assertThat(current(selected)).isEqualTo(saved);
            assertThat(versionCount(saved.pricingId())).isEqualTo(1L);
            assertThat(events.list).singleElement().satisfies(event -> {
                assertThat(event.getMDCPropertyMap()).containsEntry("traceId", "t06-formula-commit");
                assertThat(event.getFormattedMessage()).startsWith("[saveMovieBasePricing]")
                        .contains("listingCode=" + selected.listingCode(), "versionId=" + saved.currentVersionId(), "elapsedMs=")
                        .doesNotContain("distributionRule", FAST_PERCENTAGE, "\n");
            });
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }

    /** 独立连接只能锁采购商，项目和商品当前行必须等公式写事务结束。 */
    private void assertSelectionLocked(Fixture selected) {
        var independent = writeTransaction();
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        independent.executeWithoutResult(transaction -> {
            assertThat(jdbc.queryForObject("SELECT id FROM sc_buyer WHERE id=? FOR UPDATE NOWAIT",
                    Long.class, selected.buyerId())).isEqualTo(selected.buyerId());
            assertLocked("SELECT id FROM sc_buyer_project WHERE id=? FOR UPDATE NOWAIT", selected.projectId());
            assertLocked("SELECT id FROM sc_project_listing WHERE id=? FOR UPDATE NOWAIT", selected.listingId());
        });
    }

    /** MySQL NOWAIT 必须返回锁冲突，避免把其他 SQL 错误当成互斥成立。 */
    private void assertLocked(String sql, Long id) {
        assertThatThrownBy(() -> jdbc.queryForObject(sql, Long.class, id)).rootCause()
                .isInstanceOfSatisfying(SQLException.class, cause -> assertThat(cause.getErrorCode()).isEqualTo(3572));
    }

    /** 两个事务同时提交同一乐观锁版本，回收线程并核对业务码。 */
    private void assertConcurrentSave(Fixture selected, Long expectedVersion) throws Exception {
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        Callable<Integer> write = MdcTaskDecorator.wrap(() -> {
            ready.countDown();
            if (!go.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("并发保存未同时就绪");
            }
            try {
                save(selected, expectedVersion, config(FAST_PERCENTAGE));
                return 0;
            } catch (ServiceException ex) {
                return ex.getCode();
            }
        });
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(write);
            var second = executor.submit(write);
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(0, MOVIE_PRICING_VERSION_CONFLICT.getCode());
        } finally {
            go.countDown();
            executor.shutdownNow();
        }
    }

    /** 完整五组配置覆盖自定义单价、直接市场价与接近持久化上界的元金额。 */
    private static DynamicPricingConfig config(String percentage) {
        return new DynamicPricingConfig(
                new DynamicFormulaRule(PriceMode.CUSTOM, PriceBase.MARKET_PRICE, new BigDecimal(percentage),
                        FixedOperator.ADD, new BigDecimal("999999999.99")),
                new DynamicFormulaRule(PriceMode.DIRECT_MARKET_PRICE, null, null, null, null),
                new DynamicServiceFeeRule(BigDecimal.ONE, FixedOperator.ADD, BigDecimal.ZERO, true, null),
                new DynamicHideRule(new BigDecimal("5.25"), null),
                new DynamicTaxMetadata(false, "NON_TAXABLE", "由服务端覆盖的标签"));
    }

    /** 按实际项目、商品编码保存。 */
    private ProjectBasePricing save(Fixture selected, Long expectedVersion, DynamicPricingConfig config) {
        return basePricing.saveByCode(selected.projectCode(), selected.listingCode(), expectedVersion, config, OPERATOR_ID);
    }

    /** 按实际项目、商品编码读取。 */
    private ProjectBasePricing current(Fixture selected) {
        return basePricing.getCurrentByCode(selected.projectCode(), selected.listingCode());
    }

    /** 查询公式身份下所有不可变版本的数量。 */
    private Long versionCount(Long pricingId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sc_movie_project_pricing_version WHERE project_pricing_id=?",
                Long.class, pricingId);
    }

    /** 使用真实供应链本地事务验证锁和回滚，并保持设计规定的隔离级别。 */
    private TransactionTemplate writeTransaction() {
        var manager = context.getBean(MovieProjectBasePricingService.TRANSACTION_MANAGER, PlatformTransactionManager.class);
        var transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction;
    }

    /** 断言预期业务错误码。 */
    private static void assertCode(ErrorCode code, ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ServiceException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(code.getCode()));
    }

    /** 复用模板测试的真实数据源和字典 RPC 替身。 */
    @Configuration(proxyBeanMethods = false)
    @Import({DatabaseConfiguration.class, MovieProjectBasePricingService.class})
    static class BasePricingConfiguration { }
}
