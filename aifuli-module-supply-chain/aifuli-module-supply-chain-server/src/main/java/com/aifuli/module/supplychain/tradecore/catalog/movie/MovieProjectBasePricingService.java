package com.aifuli.module.supplychain.tradecore.catalog.movie;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProjectDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.ProjectListingDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProductMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProjectMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.ProjectListingMapper;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProductStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerProjectStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.BuyerStatus;
import com.aifuli.module.supplychain.tradecore.buyer.domain.ProjectListingStatus;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MovieProjectPricingDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MovieProjectPricingVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MovieProjectPricingMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MovieProjectPricingVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSpuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.ProjectBasePricing;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.DynamicPricingConfig.DynamicTaxMetadata;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingRuleException;
import com.aifuli.module.supplychain.tradecore.profile.domain.ProductTypeTag;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierLifecycleTransactions;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Objects;
import java.util.concurrent.TimeUnit;

import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_PRODUCT_NOT_SELECTED;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_RULE_INVALID;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_SCOPE_INVALID;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_VERSION_CONFLICT;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.MOVIE_PRICING_VERSION_INVALID;

/**
 * 按项目电影商品的 listing 维护不可变基础公式版本。保存即发布，版本与生效指针同事务提交。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#t06-项目基础公式版本生命周期。
 */
@Service
@Slf4j
@RequiredArgsConstructor
@Transactional(transactionManager = MovieProjectBasePricingService.TRANSACTION_MANAGER,
        readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class MovieProjectBasePricingService {
    /** 公式配置只访问供应链独立事务资源。 */
    static final String TRANSACTION_MANAGER = "supplyChainTransactionManager";
    /** 基础公式 JSON 的当前结构版本。 */
    private static final int CONFIG_SCHEMA_VERSION = 1;

    /** 供应链项目归属、选品和电影商品主数据。 */
    private final BuyerMapper buyerMapper;
    private final BuyerProjectMapper projectMapper;
    private final ProjectListingMapper listingMapper;
    private final BuyerProductMapper productMapper;
    private final PlatformSkuMapper skuMapper;
    private final PlatformSpuMapper spuMapper;
    /** 电影专用公式身份、不可变版本、启用税率与数据库时钟。 */
    private final MovieProjectPricingMapper pricingMapper;
    private final MovieProjectPricingVersionMapper versionMapper;
    private final TaxRateDictionaryAdapter taxDictionary;
    private final SupplyChainDatabaseClock clock;

    /** 按管理端的项目与商品编码查询。 */
    public ProjectBasePricing getCurrentByCode(String projectCode, String listingCode) {
        requireCodes(projectCode, listingCode);
        var project = requireActiveProject(projectMapper.selectByProjectCode(projectCode));
        return readCurrent(requireSelection(project, listingMapper.selectByCode(listingCode)));
    }

    /** 按可信项目和商品主键查询，供取价与项目商品列表复用。 */
    public ProjectBasePricing getCurrent(Long projectId, Long listingId) {
        var project = requireActiveProject(projectId == null ? null : projectMapper.selectById(projectId));
        var listing = listingId == null ? null : listingMapper.selectById(listingId);
        return readCurrent(requireSelection(project, listing));
    }

    /**
     * 先准备完整配置并冻结税率标签，再按项目、listing、公式身份的顺序取当前读。
     * 项目和 listing 的锁持续到提交，与项目停用、项目选品移除的写入串行化。
     */
    @Transactional(transactionManager = TRANSACTION_MANAGER,
            rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public ProjectBasePricing saveByCode(String projectCode, String listingCode, Long expectedVersion,
                                         DynamicPricingConfig config, Long operatorId) {
        long started = System.nanoTime();
        SupplierLifecycleTransactions.requireReadCommitted();
        requireCodes(projectCode, listingCode);

        // 字典调用在取行锁前完成；准入或乐观锁冲突优先于待保存的字段错误。
        DynamicPricingConfig frozen = null;
        ServiceException rejected = null;
        try {
            frozen = freezeConfig(config, operatorId);
        } catch (ServiceException ex) {
            rejected = ex;
        }
        var project = requireActiveProject(projectMapper.selectByProjectCodeForUpdate(projectCode));
        // 先验证编码归属，避免为错误的项目锁住另一项目的商品。
        var located = listingMapper.selectByCode(listingCode);
        requireOwnedListing(project, located);
        var selected = requireSelection(project, listingMapper.selectByIdForUpdate(located.getId()));
        var identity = pricingMapper.selectByListingIdForUpdate(selected.listing().getId());
        requirePricingOwner(selected, identity);
        if (!Objects.equals(expectedVersion, identity == null ? null : identity.getVersion())) {
            throw exception(MOVIE_PRICING_VERSION_CONFLICT);
        }
        if (rejected != null) {
            throw rejected;
        }

        // 唯一 listing 在项目及商品行锁保护下建档，并追加该身份的下一个版本。
        var now = clock.now();
        int versionNo = 1;
        if (identity == null) {
            identity = MovieProjectPricingDO.builder()
                    .listingId(selected.listing().getId()).buyerId(selected.buyerId())
                    .projectId(project.getId()).platformSpuId(selected.sku().getSpuId()).platformSkuId(selected.sku().getId())
                    .version(0L).createdBy(operatorId).updatedBy(operatorId).createdAt(now).updatedAt(now).build();
            pricingMapper.insert(identity);
        } else {
            var latest = versionMapper.selectLatest(identity.getId());
            if (latest != null) {
                versionNo = Math.incrementExact(latest.getVersionNo());
            }
        }
        var published = MovieProjectPricingVersionDO.builder()
                .projectPricingId(identity.getId()).versionNo(versionNo).schemaVersion(CONFIG_SCHEMA_VERSION)
                .pricingConfigJson(MoviePricingJson.write(frozen))
                .publishedBy(operatorId).publishedAt(now).createdAt(now).build();
        versionMapper.insert(published);

        // 仅写电影公式身份的指针和审计字段；更新失败时本次新版本一起回滚。
        Long previousVersionId = identity.getCurrentVersionId();
        long next = Math.incrementExact(identity.getVersion());
        int updated = pricingMapper.update(null, new LambdaUpdateWrapper<MovieProjectPricingDO>()
                .eq(MovieProjectPricingDO::getId, identity.getId())
                .eq(MovieProjectPricingDO::getVersion, identity.getVersion())
                .set(MovieProjectPricingDO::getVersion, next)
                .set(MovieProjectPricingDO::getCurrentVersionId, published.getId())
                .set(MovieProjectPricingDO::getUpdatedBy, operatorId)
                .set(MovieProjectPricingDO::getUpdatedAt, now));
        if (updated != 1) {
            throw exception(MOVIE_PRICING_VERSION_CONFLICT);
        }
        identity.setVersion(next);
        var result = snapshot(selected, identity, published, frozen);
        logAfterCommit(project.getId(), previousVersionId, result, started);
        return result;
    }

    /** 配置本身由 T04 的五组值对象保证完整性，发布人和税率标签在应用层确定。 */
    private DynamicPricingConfig freezeConfig(DynamicPricingConfig config, Long operatorId) {
        if (config == null || operatorId == null || operatorId <= 0) {
            throw exception(MOVIE_PRICING_RULE_INVALID, "必须提供完整基础公式与有效发布人");
        }
        var tax = config.taxMetadata();
        try {
            String label = taxDictionary.requireEnabledLabel(tax.taxRateCode());
            if (label == null || label.isBlank()) {
                throw new IllegalArgumentException("启用的税率缺少标签");
            }
            return new DynamicPricingConfig(config.distributionRule(), config.salesRule(), config.serviceFeeRule(),
                    config.hideRule(), new DynamicTaxMetadata(tax.taxIncluded(), tax.taxRateCode(), label));
        } catch (IllegalArgumentException ex) {
            var failure = exception(MOVIE_PRICING_RULE_INVALID, "税率编码未启用或缺少字典标签");
            failure.initCause(ex);
            throw failure;
        }
    }

    /** 编码只定位项目与商品，归属以供应链库为准。 */
    private static void requireCodes(String projectCode, String listingCode) {
        if (projectCode == null || projectCode.isBlank()) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        if (listingCode == null || listingCode.isBlank()) {
            throw exception(MOVIE_PRICING_PRODUCT_NOT_SELECTED);
        }
    }

    /** 项目行可由写入口预先锁定，采购商状态使用普通读校验。 */
    private BuyerProjectDO requireActiveProject(BuyerProjectDO project) {
        if (project == null || !Objects.equals(project.getStatus(), BuyerProjectStatus.ACTIVE.getCode())) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        var buyer = buyerMapper.selectById(project.getBuyerId());
        if (buyer == null || !Objects.equals(buyer.getStatus(), BuyerStatus.ACTIVE.getCode())) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        return project;
    }

    /** 归属校验优先于商品状态校验，跨项目编码不可用于读取或加锁。 */
    private static void requireOwnedListing(BuyerProjectDO project, ProjectListingDO listing) {
        if (listing == null) {
            throw exception(MOVIE_PRICING_PRODUCT_NOT_SELECTED);
        }
        if (!Objects.equals(project.getId(), listing.getProjectId())) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
    }

    /** 沿项目选品找到商品真实 SKU 和 SPU，快慢票按各自 listing 计算归属。 */
    private SelectedListing requireSelection(BuyerProjectDO project, ProjectListingDO listing) {
        requireOwnedListing(project, listing);
        if (!Objects.equals(listing.getStatus(), ProjectListingStatus.AVAILABLE.getCode())) {
            throw exception(MOVIE_PRICING_PRODUCT_NOT_SELECTED);
        }
        var product = productMapper.selectById(listing.getBuyerProductId());
        if (product == null || !Objects.equals(product.getStatus(), BuyerProductStatus.ACTIVE.getCode())) {
            throw exception(MOVIE_PRICING_PRODUCT_NOT_SELECTED);
        }
        if (!Objects.equals(project.getBuyerId(), product.getBuyerId())) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        var sku = skuMapper.selectById(product.getPlatformSkuId());
        var spu = sku == null || sku.getSpuId() == null ? null : spuMapper.selectById(sku.getSpuId());
        if (spu == null || !ProductTypeTag.MOVIE.name().equals(spu.getProductType())) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        return new SelectedListing(project.getBuyerId(), listing, sku);
    }

    /** 复核已有公式身份的冗余归属，禁止跨项目或 SKU 读取、覆盖版本。 */
    private static void requirePricingOwner(SelectedListing selected, MovieProjectPricingDO identity) {
        if (identity != null && (!Objects.equals(identity.getBuyerId(), selected.buyerId())
                || !Objects.equals(identity.getProjectId(), selected.listing().getProjectId())
                || !Objects.equals(identity.getPlatformSpuId(), selected.sku().getSpuId())
                || !Objects.equals(identity.getPlatformSkuId(), selected.sku().getId()))) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
    }

    /** 只按一次读取的生效指针取不可变版本，空指针与版本损坏分别处理。 */
    private ProjectBasePricing readCurrent(SelectedListing selected) {
        var identity = pricingMapper.selectByListingId(selected.listing().getId());
        requirePricingOwner(selected, identity);
        if (identity == null || identity.getCurrentVersionId() == null) {
            return snapshot(selected, identity, null, null);
        }
        var current = versionMapper.selectById(identity.getCurrentVersionId());
        if (current == null || !Objects.equals(identity.getId(), current.getProjectPricingId())
                || !Objects.equals(current.getSchemaVersion(), CONFIG_SCHEMA_VERSION)
                || current.getVersionNo() == null || current.getVersionNo() < 1
                || current.getPublishedBy() == null || current.getPublishedBy() <= 0 || current.getPublishedAt() == null) {
            throw exception(MOVIE_PRICING_VERSION_INVALID);
        }
        try {
            var config = MoviePricingJson.readBaseConfig(current.getPricingConfigJson());
            String label = config.taxMetadata().taxRateLabel();
            if (label == null || label.isBlank()) {
                throw new IllegalArgumentException("基础公式版本缺少税率标签快照");
            }
            return snapshot(selected, identity, current, config);
        } catch (JsonProcessingException | IllegalArgumentException | PricingRuleException ex) {
            var failure = exception(MOVIE_PRICING_VERSION_INVALID);
            failure.initCause(ex);
            throw failure;
        }
    }

    /** 四项发布字段和配置来自同一版本，未配置时仅保留商品及可用的编辑身份。 */
    private static ProjectBasePricing snapshot(SelectedListing selected, MovieProjectPricingDO identity,
                                               MovieProjectPricingVersionDO current, DynamicPricingConfig config) {
        return new ProjectBasePricing(selected.listing().getListingCode(), selected.sku().getSpuId(),
                selected.sku().getSkuCode(), current != null,
                identity == null ? null : identity.getId(), identity == null ? null : identity.getVersion(),
                current == null ? null : current.getId(), current == null ? null : current.getVersionNo(), config,
                current == null ? null : current.getPublishedBy(), current == null ? null : current.getPublishedAt());
    }

    /** 提交后记录版本变更，外层事务回滚时不产生发布成功日志。 */
    private static void logAfterCommit(Long projectId, Long previousVersionId, ProjectBasePricing result, long started) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    log.info("[saveMovieBasePricing][项目电影商品基础公式发布已提交] projectId={}, listingCode={}, pricingId={}, fromVersionId={}, versionId={}, versionNo={}, operatorId={}, outcome=SUCCESS, elapsedMs={}",
                            projectId, result.listingCode(), result.pricingId(), previousVersionId,
                            result.currentVersionId(), result.currentVersionNo(), result.publishedBy(),
                            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
                }
            });
        }
    }

    /** 已通过归属和有效性校验的项目电影商品。 */
    private record SelectedListing(Long buyerId, ProjectListingDO listing, PlatformSkuDO sku) { }
}
