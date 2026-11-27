package com.aifuli.module.supplychain.tradecore.catalog.application;

import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingService;

import com.aifuli.module.supplychain.tradecore.catalog.pricing.SuggestedSalePriceResolver;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.SuggestedSalePriceResolver.Resolution;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.annotation.Resource;

import com.aifuli.framework.common.pojo.PageParam;
import com.aifuli.framework.common.pojo.PageResult;
import com.aifuli.framework.mybatis.core.util.MyBatisUtils;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProductDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProjectDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.ProjectListingDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProductMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProjectMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.ProjectListingMapper;
import com.aifuli.module.supplychain.tradecore.buyer.domain.ProjectListingStatus;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProjectListingPriceSource.PriceBasis;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSpuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.ProductCategoryDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.ProductTypeDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.ProjectListingVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.ProjectSkuPricingDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.ProjectSkuPricingVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSpuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProductCategoryMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProductTypeMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectListingVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectSkuPricingMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectSkuPricingVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericBatchPricingService.ProjectOverrides;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.FormulaRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.HideRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.ServiceFeeRule;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.TaxMetadata;
import com.aifuli.module.supplychain.tradecore.profile.domain.PriceSource;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.PROJECT_NOT_FOUND;

/**
 * 项目商品列表：显式项目分销价覆盖显示当前项目金额，无覆盖显示当前上级分销价；
 * 无通用配置的历史 L3 保留兼容展示，不修改下单报价和历史冻结记录。
 * 设计见 {@code docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#72-项目商品}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProjectListingQueryService {

    @Resource
    private com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock databaseClock;

    @Resource
    private SuggestedSalePriceResolver suggestedSalePriceResolver;

    private static final int DEFAULT_PAGE_NO = 1;
    private static final int DEFAULT_PAGE_SIZE = 20;

    private final BuyerProjectMapper projectMapper;
    private final BuyerMapper buyerMapper;
    private final ProjectListingMapper listingMapper;
    private final ProjectListingVersionMapper listingVersionMapper;
    private final ProjectSkuPricingMapper projectPricingMapper;
    private final ProjectSkuPricingVersionMapper projectPricingVersionMapper;
    private final BuyerProductMapper productMapper;
    private final PlatformSkuMapper skuMapper;
    private final PlatformSpuMapper spuMapper;
    private final ProductTypeMapper productTypeMapper;
    private final ProductCategoryMapper categoryMapper;
    private final ProjectListingPriceSource priceSource;
    private final ObjectMapper objectMapper;
    /** 电影只回显模板引用，不冻结通用金额；见电影定价设计§7。 */
    private final com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingService moviePricingService;

    /**
     * 分页未移除项目商品，按 SPU 编码、SKU 编码升序。配置只取当前综合定价版本；本页身份和版本分别批量读取，
     * 以同一只读事务视图避免保存时指针切换导致配置错配，不触发价格重算或版本写入。
     * 设计见 {@code docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#72-项目商品}。
     */
    @Transactional(transactionManager = "supplyChainTransactionManager", readOnly = true)
    public PageResult<ProjectListingListItem> page(String projectCode, Integer pageNo, Integer pageSize) {
        return page(projectCode, List.of(), pageNo, pageSize);
    }

    /**
     * 按平台 SPU 的动态商品类型过滤项目现有商品；过滤与总数统计均在数据库分页前完成。
     * 普通查询与类型筛选均在分页前按 SPU 编码、SKU 编码和 listing 主键升序，保持按 listing 行分页。
     * 设计见 {@code docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#72-项目商品}。
     */
    @Transactional(transactionManager = "supplyChainTransactionManager", readOnly = true)
    public PageResult<ProjectListingListItem> page(String projectCode, List<String> productType,
                                                    Integer pageNo, Integer pageSize) {
        List<String> productTypes = normalizeProductTypes(productType);
        log.info("分页查询项目商品 projectCode={} productTypes={} pageNo={} pageSize={}",
                projectCode, productTypes, pageNo, pageSize);
        BuyerProjectDO project = projectMapper.selectByProjectCode(projectCode);
        if (project == null) {
            throw exception(PROJECT_NOT_FOUND);
        }
        PageParam pageParam = new PageParam();
        pageParam.setPageNo(pageNo == null ? DEFAULT_PAGE_NO : pageNo);
        pageParam.setPageSize(pageSize == null ? DEFAULT_PAGE_SIZE : pageSize);
        PageResult<ProjectListingDO> page;
        if (PageParam.PAGE_SIZE_NONE.equals(pageParam.getPageSize())) {
            List<ProjectListingDO> all = listingMapper.selectAllByProductTypes(project.getId(),
                    ProjectListingStatus.AVAILABLE.getCode(), productTypes);
            page = new PageResult<>(all, (long) all.size());
        } else {
            IPage<ProjectListingDO> filtered = listingMapper.selectPageByProductTypes(
                    MyBatisUtils.buildPage(pageParam), project.getId(),
                    ProjectListingStatus.AVAILABLE.getCode(), productTypes);
            page = new PageResult<>(filtered.getRecords(), filtered.getTotal());
        }
        Map<Long, ProjectSkuPricingVersionDO> pricingVersions = currentPricingVersions(page.getList());
        Map<Long, ProductContext> products = loadProducts(page.getList());
        var skus = products.values().stream().map(ProductContext::sku).filter(Objects::nonNull).toList();
        var suggestedPrices = resolveSuggestedPrices(skus,
                skus.stream().anyMatch(SuggestedSalePriceResolver::isDynamic) ? databaseClock.now() : null);
        Map<Long, PlatformSpuDO> spus = loadSpus(products.values());
        Map<String, String> typeNames = loadTypeNames(spus.values());
        Map<Long, String> categoryNames = loadCategoryNames(spus.values());
        String buyerName = loadBuyerName(project, page.getList());
        List<ProjectListingListItem> items = new ArrayList<>();
        for (ProjectListingDO listing : page.getList()) {
            ProductContext product = products.get(listing.getId());
            PlatformSpuDO spu = product == null || product.sku() == null ? null
                    : spus.get(product.sku().getSpuId());
            items.add(toListItem(listing, pricingVersions.get(listing.getId()), product, spu,
                    typeNames, categoryNames, project.getProjectName(), buyerName,
                    product == null || product.sku() == null ? null : suggestedPrices.get(product.sku().getId())));
        }
        return new PageResult<>(items, page.getTotal());
    }

    /**
     * 来源名称只取项目关联分销商档案，不按组织等级或历史 L1/L2 编码推测上级。
     * 同页共享一次名称查询；空页或缺失关联时不查询，档案缺失只令展示名称为空，不改变价格。
     * 设计见 {@code docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#72-项目商品}。
     */
    private String loadBuyerName(BuyerProjectDO project, List<ProjectListingDO> listings) {
        if (listings.isEmpty() || project.getBuyerId() == null) {
            return null;
        }
        BuyerDO buyer = buyerMapper.selectById(project.getBuyerId());
        return buyer == null ? null : buyer.getBuyerName();
    }

    /**
     * 先限定当前页 listing，再批量读取 SPU、类型和主类目展示主数据；缺失关联只影响展示，不推算价格。
     * 设计见 {@code docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#72-项目商品}。
     */
    private Map<Long, ProductContext> loadProducts(List<ProjectListingDO> listings) {
        Map<Long, ProductContext> result = new HashMap<>();
        for (ProjectListingDO listing : listings) {
            BuyerProductDO product = listing.getBuyerProductId() == null
                    ? null : productMapper.selectById(listing.getBuyerProductId());
            PlatformSkuDO sku = product == null || product.getPlatformSkuId() == null
                    ? null : skuMapper.selectById(product.getPlatformSkuId());
            result.put(listing.getId(), new ProductContext(product, sku));
        }
        return result;
    }

    private Map<Long, PlatformSpuDO> loadSpus(Collection<ProductContext> products) {
        List<Long> ids = products.stream().map(ProductContext::sku).filter(Objects::nonNull)
                .map(PlatformSkuDO::getSpuId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return spuMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(PlatformSpuDO::getId, Function.identity()));
    }

    private Map<String, String> loadTypeNames(Collection<PlatformSpuDO> spus) {
        List<String> codes = spus.stream().map(PlatformSpuDO::getProductType)
                .filter(Objects::nonNull).distinct().toList();
        if (codes.isEmpty()) {
            return Map.of();
        }
        return productTypeMapper.selectList(new LambdaQueryWrapper<ProductTypeDO>()
                        .in(ProductTypeDO::getTypeCode, codes)).stream()
                .collect(Collectors.toMap(ProductTypeDO::getTypeCode, ProductTypeDO::getTypeName));
    }

    private Map<Long, String> loadCategoryNames(Collection<PlatformSpuDO> spus) {
        List<Long> ids = spus.stream().map(PlatformSpuDO::getPrimaryCategoryId)
                .filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return categoryMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(ProductCategoryDO::getId, ProductCategoryDO::getCategoryName));
    }

    private record ProductContext(BuyerProductDO product, PlatformSkuDO sku) { }

    private static List<String> normalizeProductTypes(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> codes = new LinkedHashSet<>();
        for (String item : raw) {
            if (item == null || item.isBlank()) {
                continue;
            }
            for (String part : item.split(",")) {
                String code = part.trim();
                if (!code.isEmpty()) {
                    codes.add(code);
                }
            }
        }
        return List.copyOf(codes);
    }

    /**
     * 只从已分页且已限定项目的 listing 加载定价身份，再按 current_version_id 批量读取版本。
     * 指针异常必须显式失败，避免将历史旧版或继承后的有效配置误当作用户保存的项目规则。
     * 设计见 {@code docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#72-项目商品}。
     */
    private Map<Long, ProjectSkuPricingVersionDO> currentPricingVersions(List<ProjectListingDO> listings) {
        if (listings.isEmpty()) {
            return Map.of();
        }
        List<Long> listingIds = listings.stream().map(ProjectListingDO::getId).toList();
        List<ProjectSkuPricingDO> identities = projectPricingMapper.selectList(
                new LambdaQueryWrapper<ProjectSkuPricingDO>()
                        .in(ProjectSkuPricingDO::getListingId, listingIds));
        Set<Long> versionIds = identities.stream().map(ProjectSkuPricingDO::getCurrentVersionId)
                .filter(id -> id != null).collect(Collectors.toSet());
        if (versionIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, ProjectSkuPricingVersionDO> versionsById = projectPricingVersionMapper.selectList(
                new LambdaQueryWrapper<ProjectSkuPricingVersionDO>()
                        .in(ProjectSkuPricingVersionDO::getId, versionIds)).stream()
                .collect(Collectors.toMap(ProjectSkuPricingVersionDO::getId, Function.identity()));
        Map<Long, ProjectSkuPricingVersionDO> byListing = new HashMap<>();
        for (ProjectSkuPricingDO identity : identities) {
            if (identity.getCurrentVersionId() == null) {
                continue;
            }
            ProjectSkuPricingVersionDO version = versionsById.get(identity.getCurrentVersionId());
            if (version == null || !identity.getId().equals(version.getPricingId())) {
                throw new IllegalStateException("project pricing current version is missing or mismatched for listingId="
                        + identity.getListingId());
            }
            byListing.put(identity.getListingId(), version);
        }
        return byListing;
    }

    private ProjectListingListItem toListItem(ProjectListingDO listing, ProjectSkuPricingVersionDO pricingVersion,
                                              ProductContext context, PlatformSpuDO spu,
                                              Map<String, String> typeNames, Map<Long, String> categoryNames,
                                              String projectName, String buyerName, Resolution suggestedPrice) {
        BuyerProductDO product = context == null ? null : context.product();
        PlatformSkuDO sku = context == null ? null : context.sku();
        boolean movie = spu != null && MoviePricingService.MOVIE_PRODUCT_TYPE.equals(spu.getProductType());
        var moviePricing = movie ? moviePricingService.resolveProjectPricing(listing.getProjectId(), sku.getSpuId()) : null;
        PriceBasis basis = movie || product == null ? null : priceSource.resolve(product);
        Long suggestPriceCents = movie || sku == null ? null : priceSource.legacyPlatformPrice(sku.getId());
        Long platformBasePriceCents = basis == null ? null : basis.platformBaseCents();
        Long distPriceCents = basis == null ? null : basis.distributionCents();
        ProjectListingVersionDO frozen = movie || listing.getCurrentVersionId() == null
                ? null : listingVersionMapper.selectById(listing.getCurrentVersionId());
        ProjectOverrides savedOverrides = movie ? null : savedPricingOverrides(listing.getId(), pricingVersion);
        boolean genericCovered = savedOverrides != null && !savedOverrides.distributionInherited();
        // 当前继承配置优先于旧 L3 标记；仅历史无通用配置行保留旧专属价。
        // 只调整管理端投影，不改变订单首次报价及历史冻结版本，见管理端 API 设计 §7.2。
        boolean covered = genericCovered || savedOverrides == null && frozen != null
                && PriceSource.L3.name().equals(frozen.getSettlementPriceLevel());
        Long finalPriceCents = genericCovered ? pricingVersion.getDistributionPriceCents()
                : covered ? frozen.getBuyerSettlementUnitPrice() : distPriceCents;
        // 未发布电影模板时摘要和定价来源均为空，见详细设计的「T05 模板版本生命周期」。
        boolean projectPriceCovered = movie ? moviePricing != null && moviePricing.projectTemplateId() != null : covered;
        String priceSourceName = movie && moviePricing == null ? null : projectPriceCovered ? projectName : buyerName;
        // 名称与原项目专属价标记共用同一判断；不以金额是否为空、为零或相等推断来源。
        // 设计见 docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#72-项目商品。
        return new ProjectListingListItem(
                listing.getListingCode(),
                sku == null ? null : sku.getSkuCode(),
                sku == null ? null : sku.getSkuName(),
                spu == null ? null : spu.getSpuCode(),
                spu == null ? null : spu.getSpuName(),
                spu == null ? null : spu.getProductType(),
                spu == null || spu.getProductType() == null ? null : typeNames.get(spu.getProductType()),
                spu == null ? null : spu.getProductClassification(),
                spu == null || spu.getPrimaryCategoryId() == null
                        ? null : categoryNames.get(spu.getPrimaryCategoryId()),
                sku == null ? null : sku.getMarketPrice(),
                suggestPriceCents,
                suggestedPrice == null ? null : suggestedPrice.amountCents(),
                platformBasePriceCents,
                distPriceCents,
                covered ? finalPriceCents : null,
                finalPriceCents,
                covered ? PriceSource.L3.name()
                        : basis == null || basis.distributionSource() == null ? null : basis.distributionSource().name(),
                priceSourceName,
                projectPriceCovered,
                savedOverrides == null ? null : ProjectPricingConfigView.from(savedOverrides),
                sku == null ? null : sku.getTargetSchemaCode(),
                sku == null ? null : sku.getTargetSchemaVersion(), suggestedPrice, moviePricing);
    }

    /** 当前版本未发布时返回 null；已发布却无法解析时保留异常因果，禁止伪造全继承配置。 */
    private ProjectOverrides savedPricingOverrides(Long listingId, ProjectSkuPricingVersionDO pricingVersion) {
        if (pricingVersion == null) {
            return null;
        }
        try {
            ProjectOverrides config = objectMapper.readValue(pricingVersion.getOverrideJson(), ProjectOverrides.class);
            if (config == null) {
                throw new IllegalStateException("project pricing config is null for listingId=" + listingId);
            }
            return config;
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            throw new IllegalStateException("project pricing config is invalid for listingId=" + listingId, ex);
        }
    }

    /**
     * 项目商品列表行。金额单位 CNY 分。
     * 设计见 {@code docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#72-项目商品}。
     * 目标 Schema 仅投影平台 SKU 主数据，不按分类推测，见
     * docs/superpowers/specs/2026-10-14-admin-order-entry-design.md#3-http-契约。
     */
    @Schema(name = "ProjectListingListItem", description = "项目商品列表行；金额均为 CNY 分")
    public record ProjectListingListItem(
            @Schema(description = "项目商品稳定业务编码") String listingCode,
            @Schema(description = "平台 SKU 永久业务编码；平台 SKU 缺失时为空") String platformSkuCode,
            @Schema(description = "平台 SKU 名称；平台 SKU 缺失时为空") String skuName,
            @Schema(description = "平台SPU永久业务编码；关联 SPU 缺失时为空") String spuCode,
            @Schema(description = "平台SPU标准名称；关联 SPU 缺失时为空") String spuName,
            @Schema(description = "平台 SPU 动态商品类型编码；关联 SPU 缺失时为空") String productType,
            @Schema(description = "平台 SPU 动态商品类型名称；类型主数据缺失时为空") String productTypeName,
            @Schema(description = "平台 SPU 商品分类供货命中码；关联 SPU 缺失时为空") String productClassification,
            @Schema(description = "平台主类目的类目名称；主类目缺失时为空") String categoryName,
            @Schema(description = "市场划线价/吊牌价，单位为分；平台 SKU 缺失时为空，0 为有效值") Long marketPriceCents,
            @Schema(description = "历史 L1 建议结算价兼容字段，单位 CNY 分；无旧 L1 时为空") Long suggestPriceCents,
            @Schema(description = "当前有效销售建议价，单位CNY分；平台SKU缺失、供应价规则待计算或失败时为空", nullable = true) Long suggestedSalePriceCents,
            @Schema(description = "旧 L3 调价模式使用的 B 端平台基价，单位 CNY 分；无有效基价时为空") Long platformBasePriceCents,
            @Schema(description = "当前分销商有效分销价，优先通用定价版本，单位 CNY 分；未定价时为空") Long distPriceCents,
            @Schema(description = "当前项目显式覆盖分销价时取当前项目版本分销价；仅无通用版本的历史 L3 取旧专属价，否则为空，单位 CNY 分") Long projectPriceCents,
            @Schema(description = "有项目专属分销价时取项目价，否则取当前上级分销价 distPriceCents；缺价为空，单位 CNY 分") Long finalPriceCents,
            @Schema(description = "当前展示结算价来源层级：项目专属价 L3，否则为当前上级分销价的 L1 或 L2") String priceSource,
            @Schema(description = "定价来源名称：项目专属分销价返回当前项目名称，否则返回项目关联分销商名称；对应名称或档案缺失时为空")
            String priceSourceName,
            @Schema(description = "当前通用项目分销价显式覆盖，或无当前通用版本且旧冻结版本结算层级为 L3") boolean projectPriceCovered,
            @Schema(description = "当前项目综合定价版本保存的五组继承开关及覆盖规则；无当前版本时为空")
            ProjectPricingConfigView projectPricingConfig,
            @Schema(description = "履约目标封闭Schema编码") String targetSchemaCode,
            @Schema(description = "履约目标Schema版本") Integer targetSchemaVersion,
            @JsonIgnore @Schema(hidden = true) Resolution suggestedPriceResolution,
            @Schema(description = "电影已发布的模板配置摘要；未发布时为空，projectTemplateId为空表示采购商模板")
            com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.ResolvedPricing moviePricing) {

        /** 保留兼容字段但不注入默认公式；前端仅展示当前项目显式覆盖规则，见管理端 API 设计 §7.2。 */
        @JsonProperty(value = "pricingRule", access = JsonProperty.Access.READ_ONLY)
        @Schema(description = "兼容展示字段，固定为空；项目专属规则读取当前配置中 distributionInherited=false 的 distributionRule", nullable = true)
        public String pricingRule() {
            return null;
        }

        @JsonProperty(value = "suggestedSalePriceStatus", access = JsonProperty.Access.READ_ONLY)
        @Schema(description = "当前销售建议价状态：READY可用、DEPENDENCY_MISSING待计算、CALCULATION_FAILED计算失败")
        public String suggestedSalePriceStatus() {
            return suggestedPriceResolution == null ? null : suggestedPriceResolution.status().name();
        }

        @JsonProperty(value = "suggestedSalePriceUnavailableReason", access = JsonProperty.Access.READ_ONLY)
        @Schema(description = "当前销售建议价不可用原因编码；READY时为空")
        public String suggestedSalePriceUnavailableReason() {
            return suggestedPriceResolution == null ? null : suggestedPriceResolution.unavailableReason();
        }

        @JsonProperty(value = "lastValidSuggestedSalePrice", access = JsonProperty.Access.READ_ONLY)
        @Schema(description = "最近一次成功计算的销售建议价，仅供历史参考，单位CNY分")
        public Long lastValidSuggestedSalePrice() {
            return suggestedPriceResolution == null ? null : suggestedPriceResolution.lastValidPriceCents();
        }

        @JsonProperty(value = "lastValidSuggestedSalePriceCalculatedAt", access = JsonProperty.Access.READ_ONLY)
        @Schema(description = "最近一次成功计算销售建议价的数据库时间，毫秒时间戳，仅供历史参考", type = "integer", format = "int64")
        public LocalDateTime lastValidSuggestedSalePriceCalculatedAt() {
            return suggestedPriceResolution == null ? null : suggestedPriceResolution.lastValidCalculatedAt();
        }
    }

    /**
     * 项目已保存覆盖配置的真实响应类型。逐字段复制持久化的 {@link ProjectOverrides}，不合并上游有效值，
     * 因此既保持原有 JSON 键和值，也让 Swagger 直接解析实际类型及其子对象。
     * 设计见 {@code docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#72-项目商品}。
     */
    @Schema(name = "ProjectPricingConfigView", description = "项目当前版本保存的五组配置。每组 Inherited=true 表示继承分销商配置、计算时忽略本组规则；false 表示使用本项目覆盖规则。继承时规则对象通常为 null，但已保存的非空规则仍原样回显。此对象不是合并后的有效配置或旧 L3 冻结价。")
    public record ProjectPricingConfigView(
            @Schema(description = "分销价是否继承分销商配置；true 继承，false 使用 distributionRule") boolean distributionInherited,
            @Schema(description = "项目分销价覆盖公式；distributionInherited=true 时通常为 null，若保存了规则仍原样回显但不参与计算")
            ProjectFormulaRuleView distributionRule,
            @Schema(description = "销售价是否继承分销商配置；true 继承，false 使用 salesRule") boolean salesInherited,
            @Schema(description = "项目销售价覆盖公式；salesInherited=true 时通常为 null，若保存了规则仍原样回显但不参与计算")
            ProjectFormulaRuleView salesRule,
            @Schema(description = "服务费是否继承分销商配置；true 继承，false 使用 serviceFeeRule") boolean serviceFeeInherited,
            @Schema(description = "项目服务费覆盖公式；serviceFeeInherited=true 时通常为 null，若保存了规则仍原样回显但不参与计算")
            ProjectServiceFeeRuleView serviceFeeRule,
            @Schema(description = "利润隐藏阈值是否继承分销商配置；true 继承，false 使用 hideRule") boolean hideInherited,
            @Schema(description = "项目利润隐藏阈值；hideInherited=true 时通常为 null，若保存了规则仍原样回显但不参与计算")
            ProjectHideRuleView hideRule,
            @Schema(description = "税务展示属性是否继承分销商配置；true 继承，false 使用 taxMetadata") boolean taxInherited,
            @Schema(description = "项目税务展示属性；taxInherited=true 时为 null；税务不参与价格计算")
            ProjectTaxMetadataView taxMetadata) {

        public static ProjectPricingConfigView from(ProjectOverrides source) {
            return new ProjectPricingConfigView(
                    source.distributionInherited(), ProjectFormulaRuleView.from(source.distributionRule()),
                    source.salesInherited(), ProjectFormulaRuleView.from(source.salesRule()),
                    source.serviceFeeInherited(), ProjectServiceFeeRuleView.from(source.serviceFeeRule()),
                    source.hideInherited(), ProjectHideRuleView.from(source.hideRule()),
                    source.taxInherited(), ProjectTaxMetadataView.from(source.taxMetadata()));
        }
    }

    /** 价格公式回显；设计见 {@code docs/superpowers/specs/2026-09-15-generic-batch-pricing-design.md#2-公式与精度}。 */
    @Schema(name = "ProjectFormulaRuleView", description = "项目分销价或销售价覆盖公式；对应的 distributionInherited/salesInherited=true 时通常为 null，已保存的非空规则仍回显但不参与计算。CUSTOM 时按 (base × percentage / 100) operator operand 计算，最终金额四舍五入到分；DIRECT_MARKET_PRICE 时直接等于市场价，其余字段为空。")
    public record ProjectFormulaRuleView(
            @Schema(description = "调价方式：DIRECT_MARKET_PRICE 直接等于市场价；CUSTOM 自定义公式", example = "CUSTOM") String mode,
            @Schema(description = "CUSTOM 的价格基数：MARKET_PRICE 市场价、SUGGESTED_SALE_PRICE 销售建议价、SUPPLY_PRICE 最低有效供货价；直接等于市场价时为 null", example = "MARKET_PRICE") String base,
            @Schema(description = "CUSTOM 的基数百分比，大于 0、最多两位小数；100 表示基数原值，85 表示基数的 85%；直接等于市场价时为 null", example = "85") BigDecimal percentage,
            @Schema(description = "CUSTOM 的运算符：ADD 加、SUBTRACT 减、MULTIPLY 乘、DIVIDE 除；直接等于市场价时为 null", example = "SUBTRACT") String operator,
            @Schema(description = "CUSTOM 的运算值，非负；ADD/SUBTRACT 的单位为元、最多两位小数，MULTIPLY/DIVIDE 为无单位系数、最多四位小数，DIVIDE 不得为 0；直接等于市场价时为 null", example = "1.50") BigDecimal operand) {

        static ProjectFormulaRuleView from(FormulaRule source) {
            return source == null ? null : new ProjectFormulaRuleView(
                    source.mode() == null ? null : source.mode().name(),
                    source.base() == null ? null : source.base().name(), source.percentage(),
                    source.operator() == null ? null : source.operator().name(), source.operand());
        }
    }

    /** 服务费规则回显；设计见 {@code docs/superpowers/specs/2026-09-15-generic-batch-pricing-design.md#2-公式与精度}。 */
    @Schema(name = "ProjectServiceFeeRuleView", description = "项目服务费覆盖规则；serviceFeeInherited=true 时通常为 null，已保存的非空规则仍回显但不参与计算。按 (商品小计 × percentage / 100) operator operand 计算，最终金额四舍五入到分。")
    public record ProjectServiceFeeRuleView(
            @Schema(description = "商品小计的百分比，大于 0、最多两位小数；2 表示商品小计的 2%", example = "2") BigDecimal percentage,
            @Schema(description = "服务费运算符：ADD 加、SUBTRACT 减、MULTIPLY 乘、DIVIDE 除", example = "ADD") String operator,
            @Schema(description = "服务费运算值，非负；加减单位为元、最多两位小数，乘除为无单位系数、最多四位小数，除数不得为 0", example = "1.00") BigDecimal operand,
            @Schema(description = "是否隐藏自定义服务费文案；不影响费用金额或收取", example = "false") boolean hideCopy,
            @Schema(description = "服务费自定义展示文案；hideCopy=false 时应提供，未配置时为空", example = "服务费") String copy) {

        static ProjectServiceFeeRuleView from(ServiceFeeRule source) {
            return source == null ? null : new ProjectServiceFeeRuleView(source.percentage(),
                    source.operator() == null ? null : source.operator().name(), source.operand(),
                    source.hideCopy(), source.copy());
        }
    }

    /** 利润隐藏规则回显；设计见 {@code docs/superpowers/specs/2026-09-15-generic-batch-pricing-design.md#2-公式与精度}。 */
    @Schema(name = "ProjectHideRuleView", description = "项目利润隐藏阈值；hideInherited=true 时通常为 null，已保存的非空规则仍回显但不参与计算。分销区与销售区同时配置时取较高值；利润率严格低于该值时用户端隐藏商品。")
    public record ProjectHideRuleView(
            @Schema(description = "分销区利润隐藏阈值，百分数 0 到 100、最多两位小数；未配置时为 null", example = "12.50")
            BigDecimal distributionThresholdPercent,
            @Schema(description = "销售区利润隐藏阈值，百分数 0 到 100、最多两位小数；未配置时为 null", example = "10")
            BigDecimal salesThresholdPercent) {

        static ProjectHideRuleView from(HideRule source) {
            return source == null ? null : new ProjectHideRuleView(
                    source.distributionThresholdPercent(), source.salesThresholdPercent());
        }
    }

    /** 税务展示属性回显；设计见 {@code docs/superpowers/specs/2026-09-15-generic-batch-pricing-design.md#4-税务展示属性}。 */
    @Schema(name = "ProjectTaxMetadataView", description = "项目税务展示属性；taxInherited=true 时此对象为 null。使用保存后归一化的值，不参与价格计算。")
    public record ProjectTaxMetadataView(
            @Schema(description = "true 含税，false 不含税；不含税时 taxRateCode 必须为 NON_TAXABLE", example = "true") Boolean taxIncluded,
            @Schema(description = "system 动态字典 supply_chain_tax_rate 的启用编码；不含税时为 NON_TAXABLE", example = "SIX_PERCENT") String taxRateCode,
            @Schema(description = "保存时解析并冻结的税率名称；字典未提供名称时为 null", example = "6%") String taxRateLabel) {

        static ProjectTaxMetadataView from(TaxMetadata source) {
            return source == null ? null : new ProjectTaxMetadataView(
                    source.taxIncluded(), source.taxRateCode(), source.taxRateLabel());
        }
    }

    /**
     * 同页动态规则共用数据库时刻并批量解析；非动态规则保持原金额来源，动态规则绝不回退兼容列。
     * 设计见 docs/superpowers/specs/2026-10-19-suggested-sale-price-supply-base-design.md#4-数据模型与唯一取值入口。
     */
    private java.util.Map<Long, Resolution> resolveSuggestedPrices(java.util.Collection<PlatformSkuDO> skus,
                                                                  LocalDateTime now) {
        var dynamic = skus.stream().filter(SuggestedSalePriceResolver::isDynamic).toList();
        var resolved = dynamic.isEmpty() ? java.util.Map.<Long, Resolution>of()
                : suggestedSalePriceResolver.resolve(dynamic, now);
        java.util.Map<Long, Resolution> prices = new java.util.HashMap<>(resolved);
        for (PlatformSkuDO sku : skus) {
            if (!SuggestedSalePriceResolver.isDynamic(sku)) {
                prices.put(sku.getId(), SuggestedSalePriceResolver.evaluate(sku, null, null, now));
            }
        }
        return prices;
    }
}
