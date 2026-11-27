package com.aifuli.module.supplychain.tradecore.catalog.movie;

import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoPrefixes;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.buyer.domain.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.*;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.*;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.*;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericBatchPricingService.ProjectOverrides;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.GenericPricingCalculator.*;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.ProjectPricingConfigMerger;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.*;

/**
 * 电影SPU的采购商默认与项目独立模板。所有写入以采购商行锁串行化，不反向锁项目。
 * 设计见 docs/superpowers/specs/2026-11-10-movie-pricing-template-design.md §7。
 */
@Service
@RequiredArgsConstructor
@Transactional(transactionManager = "supplyChainTransactionManager", readOnly = true)
public class MoviePricingService {
    /** 与既有选品共享的本地事务管理器。 */
    private static final String TX = "supplyChainTransactionManager";
    /** 电影商品类型与持久化配置协议版本。 */
    public static final String MOVIE_PRODUCT_TYPE = com.aifuli.module.supplychain.tradecore.profile.domain.ProductTypeTag.MOVIE.name();
    private static final int CONFIG_SCHEMA_VERSION = 1;
    /** 与模板名称列长度一致，仅限制自动生成的展示名称，不参与身份解析。 */
    private static final int MAX_TEMPLATE_NAME_LENGTH = 255;
    /** 独立严格JSON协议，避免应用全局宽松反序列化吞掉错误字段。 */
    private final ObjectMapper json = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(com.fasterxml.jackson.databind.MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
    /** 模板身份、版本与区域规则仓储。 */
    private final MoviePricingTemplateMapper templateMapper;
    private final MoviePricingTemplateVersionMapper versionMapper;
    private final MoviePricingExpressionRuleMapper expressionRuleMapper;
    /** 归属与已选品校验仓储。 */
    private final BuyerMapper buyerMapper;
    private final BuyerProjectMapper projectMapper;
    private final BuyerProductMapper productMapper;
    private final ProjectListingMapper listingMapper;
    private final PlatformSpuMapper spuMapper;
    private final PlatformSkuMapper skuMapper;
    /** 统一业务编码、数据库时钟与动态税率字典。 */
    private final BusinessNoGenerator businessNoGenerator;
    private final SupplyChainDatabaseClock clock;
    private final TaxRateDictionaryAdapter taxDictionary;
    /** 复用既有纯金额公式。 */
    private static final GenericPricingCalculator CALCULATOR = new GenericPricingCalculator();

    /** 只认真实SPU的电影类型，缺失SPU明确报错。 */
    public boolean isMovieSku(PlatformSkuDO sku) {
        if (sku == null || sku.getSpuId() == null) throw exception(PLATFORM_SKU_NOT_FOUND);
        PlatformSpuDO spu = spuMapper.selectById(sku.getSpuId());
        if (spu == null) throw exception(PLATFORM_SPU_NOT_FOUND);
        return MOVIE_PRODUCT_TYPE.equals(spu.getProductType());
    }

    /** 按SKU身份判断电影，供未载入SKU的旧入口隔离。 */
    public boolean isMovieSkuId(Long skuId) {
        return isMovieSku(skuId == null ? null : skuMapper.selectById(skuId));
    }

    /** 采购商选品只在显式携带配置时发布，首次配置不能依靠默认值补全。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void onBuyerProductSelected(Long buyerId, PlatformSkuDO sku, ProjectOverrides pricing, Long operatorId) {
        if (!isMovieSku(sku)) throw exception(MOVIE_PRICING_SCOPE_INVALID);
        lockBuyer(buyerId);
        requireContext(Scope.BUYER, buyerId, null, sku.getSpuId());
        if (pricing == null) return;
        MoviePricingTemplateDO template = findTemplate(Scope.BUYER, buyerId, null, sku.getSpuId());
        publishNationalLocked(new NationalCommand(Scope.BUYER, buyerId, null, sku.getSpuId(), null,
                template == null ? null : template.getVersion(), pricing), operatorId);
    }

    /** 在项目listing写入前拿上级锁并验证已发布默认模板。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void requireBuyerTemplate(Long buyerId, Long platformSpuId) {
        lockBuyer(buyerId);
        requireParent(buyerId, platformSpuId);
    }

    /** 首次明确覆盖才复制完整上级；普通重复选品保留已有专属。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void onProjectProductSelected(Long projectId, PlatformSkuDO sku, ProjectOverrides pricing, Long operatorId) {
        if (!isMovieSku(sku)) throw exception(MOVIE_PRICING_SCOPE_INVALID);
        BuyerProjectDO project = requireProject(projectId);
        lockBuyer(project.getBuyerId());
        requireContext(Scope.PROJECT, project.getBuyerId(), projectId, sku.getSpuId());
        requireParent(project.getBuyerId(), sku.getSpuId());
        if (pricing == null || allInherited(pricing)) return;
        MoviePricingTemplateDO template = findTemplate(Scope.PROJECT, project.getBuyerId(), projectId, sku.getSpuId());
        publishNationalLocked(new NationalCommand(Scope.PROJECT, project.getBuyerId(), projectId, sku.getSpuId(), null,
                template == null ? null : template.getVersion(), pricing), operatorId);
    }

    /** 未创建或仅草稿返回空，损坏的非空指针绝不降级成未定价。 */
    public ResolvedPricing findBuyerPricing(Long buyerId, Long platformSpuId) {
        if (buyerId == null || platformSpuId == null) return null;
        MoviePricingTemplateDO template = findTemplate(Scope.BUYER, buyerId, null, platformSpuId);
        if (template == null) return null;
        validateIdentity(template, Scope.BUYER, buyerId, null, platformSpuId);
        return template.getCurrentVersionId() == null ? null : resolved(template, null);
    }

    /** 即使已有专属，也始终要求同采购商同SPU上级可用。 */
    public ResolvedPricing resolveProjectPricing(Long projectId, Long platformSpuId) {
        BuyerProjectDO project = requireProject(projectId);
        requireBuyer(project.getBuyerId());
        MoviePricingTemplateDO parent = requireParent(project.getBuyerId(), platformSpuId);
        MoviePricingTemplateDO own = findTemplate(Scope.PROJECT, project.getBuyerId(), projectId, platformSpuId);
        if (own == null) return resolved(parent, null);
        validateIdentity(own, Scope.PROJECT, project.getBuyerId(), projectId, platformSpuId);
        return own.getCurrentVersionId() == null ? resolved(parent, null) : resolved(own, own.getId());
    }

    /** 保存草稿也推进身份版本，已发布版本不可编辑。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public TemplateDetail saveDraft(DraftCommand command, Long operatorId) {
        if (command == null) throw exception(MOVIE_PRICING_SCOPE_INVALID);
        Long buyerId = ownerBuyer(command.scope(), command.buyerId(), command.projectId());
        lockBuyer(buyerId);
        requireContext(command.scope(), buyerId, command.projectId(), command.platformSpuId());
        MoviePricingTemplateDO parent = command.scope() == Scope.PROJECT ? requireParent(buyerId, command.platformSpuId()) : null;
        MoviePricingTemplateDO template = findTemplate(command.scope(), buyerId, command.projectId(), command.platformSpuId());
        checkExpected(template, command.expectedVersion());
        List<RegionRule> rules = validateRules(command.rules(), true);
        // 首次项目草稿也必须复制城市快照，不能因请求只编辑全国而丢失上级城市规则。
        if (parent != null && command.draftVersionId() == null
                && (template == null || template.getCurrentVersionId() == null)) {
            Set<String> explicitCities = new HashSet<>();
            for (RegionRule rule : rules) if (rule.regionType() == RegionType.CITY) explicitCities.add(rule.cityCode());
            List<RegionRule> copiedRules = new ArrayList<>(rules);
            for (RegionRule rule : currentVersion(parent).rules()) {
                if (rule.regionType() == RegionType.CITY && !explicitCities.contains(rule.cityCode())) copiedRules.add(rule);
            }
            rules = List.copyOf(copiedRules);
        }
        if (template == null) {
            if (command.draftVersionId() != null) throw exception(MOVIE_PRICING_VERSION_INVALID);
            template = createTemplate(command.scope(), buyerId, command.projectId(), command.platformSpuId(), command.templateName(), operatorId);
        }
        MoviePricingTemplateVersionDO draft;
        if (command.draftVersionId() == null) {
            draft = createVersion(template);
        } else {
            draft = requireDraft(template, command.draftVersionId());
            expressionRuleMapper.delete(new LambdaQueryWrapper<MoviePricingExpressionRuleDO>().eq(MoviePricingExpressionRuleDO::getTemplateVersionId, draft.getId()));
        }
        insertRules(draft.getId(), rules);
        touch(template, command.templateName(), operatorId);
        return detail(template);
    }

    /** 发布原子切换指针且保留发布快照。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public TemplateDetail publish(PublishCommand command, Long operatorId) {
        if (command == null || command.templateId() == null) throw exception(MOVIE_PRICING_TEMPLATE_NOT_FOUND);
        MoviePricingTemplateDO before = templateMapper.selectById(command.templateId());
        if (before == null) throw exception(MOVIE_PRICING_TEMPLATE_NOT_FOUND);
        lockBuyer(before.getBuyerId());
        // 锁后使用不同于预读的锁定查询，避免一级缓存返回并发发布前的旧 version；见设计 §7.3。
        MoviePricingTemplateDO template = templateMapper.selectOne(new LambdaQueryWrapper<MoviePricingTemplateDO>()
                .eq(MoviePricingTemplateDO::getId, before.getId()).last("FOR UPDATE"));
        validateIdentity(template, parseScope(before.getScopeType()), before.getBuyerId(), before.getProjectId(), before.getPlatformSpuId());
        requireContext(parseScope(template.getScopeType()), template.getBuyerId(), template.getProjectId(), template.getPlatformSpuId());
        if (Scope.PROJECT.name().equals(template.getScopeType())) requireParent(template.getBuyerId(), template.getPlatformSpuId());
        checkExpected(template, command.expectedVersion());
        MoviePricingTemplateVersionDO draft = requireDraft(template, command.draftVersionId());
        // 发布重新校验动态税率，但不改草稿配置及将要成为不可变的规则。
        validateRules(loadRules(draft), true);
        publishVersion(template, draft, operatorId);
        touch(template, null, operatorId);
        return detail(template);
    }

    /** 全国快捷编辑入口，所有城市原样保留。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public TemplateDetail publishNational(NationalCommand command, Long operatorId) {
        if (command == null) throw exception(MOVIE_PRICING_SCOPE_INVALID);
        Long buyerId = ownerBuyer(command.scope(), command.buyerId(), command.projectId());
        lockBuyer(buyerId);
        return publishNationalLocked(new NationalCommand(command.scope(), buyerId, command.projectId(), command.platformSpuId(),
                command.templateName(), command.expectedVersion(), command.pricing()), operatorId);
    }

    /** 已持采购商锁时合并全国配置，只从当前版本或首次项目上级复制。 */
    private TemplateDetail publishNationalLocked(NationalCommand command, Long operatorId) {
        requireContext(command.scope(), command.buyerId(), command.projectId(), command.platformSpuId());
        MoviePricingTemplateDO parent = command.scope() == Scope.PROJECT ? requireParent(command.buyerId(), command.platformSpuId()) : null;
        MoviePricingTemplateDO template = findTemplate(command.scope(), command.buyerId(), command.projectId(), command.platformSpuId());
        checkExpected(template, command.expectedVersion());
        List<RegionRule> base = List.of();
        if (template != null && template.getCurrentVersionId() != null) base = currentVersion(template).rules();
        else if (parent != null) base = currentVersion(parent).rules();
        PricingConfig current = base.isEmpty() ? null : national(base).config();
        PricingConfig next = merge(current, command.pricing());
        List<RegionRule> rules = new ArrayList<>(base.size() + 1);
        rules.add(new RegionRule(RegionType.NATIONAL, null, next));
        for (RegionRule rule : base) if (rule.regionType() == RegionType.CITY) rules.add(rule);
        rules = validateRules(rules, true);
        if (template == null) template = createTemplate(command.scope(), command.buyerId(), command.projectId(), command.platformSpuId(), command.templateName(), operatorId);
        MoviePricingTemplateVersionDO version = createVersion(template);
        insertRules(version.getId(), rules);
        publishVersion(template, version, operatorId);
        touch(template, command.templateName(), operatorId);
        return detail(template);
    }

    /** 按归属读取，无模板返回空。 */
    public TemplateDetail getDetail(Scope scope, Long buyerId, Long projectId, Long platformSpuId) {
        buyerId = ownerBuyer(scope, buyerId, projectId);
        requireContext(scope, buyerId, projectId, platformSpuId);
        if (scope == Scope.PROJECT) requireParent(buyerId, platformSpuId);
        MoviePricingTemplateDO template = findTemplate(scope, buyerId, projectId, platformSpuId);
        return template == null ? null : detail(template);
    }

    /** 编码路径归属及选品校验由服务封装。 */
    public TemplateDetail getDetailByCode(String code) {
        MoviePricingTemplateDO template = requireByCode(code);
        return getDetail(parseScope(template.getScopeType()), template.getBuyerId(), template.getProjectId(), template.getPlatformSpuId());
    }

    /** 编码发布与主键发布共用同一锁和事务。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public TemplateDetail publishByCode(String code, Long draftVersionId, Long expectedVersion, Long operatorId) {
        return publish(new PublishCommand(requireByCode(code).getId(), draftVersionId, expectedVersion), operatorId);
    }

    /** 采购商筛选是必填边界，防止跨租户全表扫描。 */
    public List<TemplateDetail> listTemplates(Long buyerId, Long projectId, Long platformSpuId) {
        requireBuyer(buyerId);
        if (projectId != null && !Objects.equals(requireProject(projectId).getBuyerId(), buyerId)) throw exception(MOVIE_PRICING_SCOPE_INVALID);
        if (platformSpuId != null) requireMovieSpu(platformSpuId);
        List<MoviePricingTemplateDO> templates = templateMapper.selectList(new LambdaQueryWrapper<MoviePricingTemplateDO>()
                .eq(MoviePricingTemplateDO::getBuyerId, buyerId)
                .eq(projectId != null, MoviePricingTemplateDO::getProjectId, projectId)
                .eq(platformSpuId != null, MoviePricingTemplateDO::getPlatformSpuId, platformSpuId)
                .orderByAsc(MoviePricingTemplateDO::getId));
        List<TemplateDetail> result = new ArrayList<>(templates.size());
        for (MoviePricingTemplateDO template : templates) {
            Scope scope = parseScope(template.getScopeType());
            requireContext(scope, buyerId, template.getProjectId(), template.getPlatformSpuId());
            if (scope == Scope.PROJECT) requireParent(buyerId, template.getPlatformSpuId());
            result.add(detail(template));
        }
        return List.copyOf(result);
    }

    /** 新版草稿接口取代全国快捷发布。 */
    @Deprecated(forRemoval = true)
    /** 全国编码快捷入口仅负责身份解析与完整覆盖转换。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public TemplateDetail publishBuyerNational(String buyerCode, Long spuId, Long expectedVersion, PricingConfig config, Long operatorId) {
        BuyerDO buyer = buyerMapper.selectByBuyerCode(buyerCode);
        if (buyer == null) throw exception(MOVIE_PRICING_SCOPE_INVALID);
        return publishNational(new NationalCommand(Scope.BUYER, buyer.getId(), null, spuId, null, expectedVersion, fullOverride(config)), operatorId);
    }

    /** 新版草稿接口取代全国快捷发布。 */
    @Deprecated(forRemoval = true)
    /** 项目编码快捷入口不取得项目行锁。 */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public TemplateDetail publishProjectNational(String projectCode, Long spuId, Long expectedVersion, PricingConfig config, Long operatorId) {
        BuyerProjectDO project = projectMapper.selectByProjectCode(projectCode);
        if (project == null) throw exception(MOVIE_PRICING_SCOPE_INVALID);
        return publishNational(new NationalCommand(Scope.PROJECT, project.getBuyerId(), project.getId(), spuId, null, expectedVersion, fullOverride(config)), operatorId);
    }

    /** 项目编码查询同时校验项目已开通该SPU。 */
    public ResolvedPricing resolveProjectPricingByCode(String projectCode, Long spuId) {
        BuyerProjectDO project = projectMapper.selectByProjectCode(projectCode);
        if (project == null) throw exception(MOVIE_PRICING_SCOPE_INVALID);
        requireContext(Scope.PROJECT, project.getBuyerId(), project.getId(), spuId);
        return resolveProjectPricing(project.getId(), spuId);
    }

    /** 全国或城市整条规则试算，禁止将缺失依赖当成零。 */
    public PreviewResult preview(PreviewCommand command) {
        if (command == null) throw exception(MOVIE_PRICING_RULE_INVALID, "试算请求不能为空");
        Long buyerId = ownerBuyer(command.scope(), command.buyerId(), command.projectId());
        requireContext(command.scope(), buyerId, command.projectId(), command.platformSpuId());
        ResolvedPricing resolved = command.scope() == Scope.PROJECT
                ? resolveProjectPricing(command.projectId(), command.platformSpuId()) : findBuyerPricing(buyerId, command.platformSpuId());
        MoviePricingTemplateDO template = findTemplate(command.scope(), buyerId, command.projectId(), command.platformSpuId());
        MoviePricingTemplateVersionDO version;
        if (command.templateVersionId() != null) {
            // 仅有项目草稿不等于已有专属绑定；显式选择当前继承版本仍应使用采购商来源。
            version = versionMapper.selectById(command.templateVersionId());
            if (resolved != null && Objects.equals(command.templateVersionId(), resolved.templateVersionId())) {
                template = templateMapper.selectById(resolved.template().id());
            } else if (template == null && resolved != null) {
                template = templateMapper.selectById(resolved.template().id());
            }
            requireVersionOwner(template, version);
        } else {
            if (resolved == null) throw exception(MOVIE_PRICING_TEMPLATE_NOT_FOUND);
            template = templateMapper.selectById(resolved.template().id());
            version = versionMapper.selectById(resolved.templateVersionId());
            requireVersionOwner(template, version);
        }
        List<RegionRule> rules = loadRules(version);
        RegionRule selected = national(rules);
        if (command.cityCode() != null && !command.cityCode().isBlank()) {
            for (RegionRule rule : rules) if (rule.regionType() == RegionType.CITY && command.cityCode().equals(rule.cityCode())) selected = rule;
        }
        // 显式草稿试算也返回本次实际使用的来源，避免全国配置与版本错配。
        Long projectTemplateId = Scope.PROJECT.name().equals(template.getScopeType())
                && template.getCurrentVersionId() != null ? template.getId() : null;
        ResolvedPricing source = new ResolvedPricing(projectTemplateId,
                snapshot(template), version.getId(), version.getVersionNo(), national(rules).config());
        return calculatePreview(source, version.getId(), selected, command.dependencies(), command.quantity());
    }

    /** 可独立测试的整单金额编排：单票舍入后乘票数，整单服务费只计算一次。 */
    static PreviewResult calculatePreview(ResolvedPricing resolved, Long versionId, RegionRule rule, PriceDependencies dependencies, long quantity) {
        if (quantity <= 0 || dependencies == null || dependencies.marketPriceCents() < 0
                || dependencies.suggestedSalePriceCents() != null && dependencies.suggestedSalePriceCents() < 0
                || dependencies.supplyPriceCents() != null && dependencies.supplyPriceCents() < 0) {
            throw exception(MOVIE_PRICING_RULE_INVALID, "票数或价格基数非法");
        }
        try {
            PricingResult unit = CALCULATOR.calculate(rule.config(), dependencies);
            if (unit.status() == PricingStatus.DEPENDENCY_MISSING) {
                return new PreviewResult(resolved, versionId, rule.regionType(), rule.cityCode(), unit, quantity, null, null, null, null);
            }
            long distribution = Math.multiplyExact(unit.distributionPriceCents(), quantity);
            long sales = Math.multiplyExact(unit.salesPriceCents(), quantity);
            long fee = CALCULATOR.calculateServiceFee(rule.config().serviceFeeRule(), sales);
            return new PreviewResult(resolved, versionId, rule.regionType(), rule.cityCode(), unit, quantity,
                    distribution, sales, fee, Math.addExact(sales, fee));
        } catch (IllegalArgumentException | ArithmeticException | NullPointerException ex) {
            throw invalidRule("金额计算非法或超出范围", ex);
        }
    }

    /** 查询有效采购商；空主键不可形成无条件查询。 */
    private BuyerDO requireBuyer(Long id) {
        BuyerDO buyer = id == null ? null : buyerMapper.selectById(id);
        if (buyer == null || !Objects.equals(buyer.getStatus(), BuyerStatus.ACTIVE.getCode())) throw exception(MOVIE_PRICING_SCOPE_INVALID);
        return buyer;
    }

    /** 写入统一要求RC事务，当前读锁定采购商，不再反向锁项目。 */
    private void lockBuyer(Long id) {
        com.aifuli.module.supplychain.tradecore.supply.application.SupplierLifecycleTransactions.requireReadCommitted();
        BuyerDO buyer = id == null ? null : buyerMapper.selectOneForUpdate(BuyerDO::getId, id);
        if (buyer == null || !Objects.equals(buyer.getStatus(), BuyerStatus.ACTIVE.getCode())) throw exception(MOVIE_PRICING_SCOPE_INVALID);
    }

    /** 项目仅普通读，归属不可由调用者伪造。 */
    private BuyerProjectDO requireProject(Long id) {
        BuyerProjectDO project = id == null ? null : projectMapper.selectById(id);
        if (project == null || !Objects.equals(project.getStatus(), BuyerProjectStatus.ACTIVE.getCode())) throw exception(MOVIE_PRICING_SCOPE_INVALID);
        return project;
    }

    /** 统一解析采购商归属，项目请求可省略冗余采购商主键。 */
    private Long ownerBuyer(Scope scope, Long buyerId, Long projectId) {
        if (scope == null || scope == Scope.BUYER && projectId != null) throw exception(MOVIE_PRICING_SCOPE_INVALID);
        if (scope == Scope.PROJECT) {
            Long actual = requireProject(projectId).getBuyerId();
            if (buyerId != null && !buyerId.equals(actual)) throw exception(MOVIE_PRICING_SCOPE_INVALID);
            return actual;
        }
        if (buyerId == null) throw exception(MOVIE_PRICING_SCOPE_INVALID);
        return buyerId;
    }

    /** 管理入口必须是电影SPU且已在对应采购商/项目目录建立有效选品。 */
    private void requireContext(Scope scope, Long buyerId, Long projectId, Long spuId) {
        if (!Objects.equals(ownerBuyer(scope, buyerId, projectId), buyerId)) throw exception(MOVIE_PRICING_SCOPE_INVALID);
        requireBuyer(buyerId);
        requireMovieSpu(spuId);
        List<PlatformSkuDO> skus = skuMapper.selectList(new LambdaQueryWrapper<PlatformSkuDO>().eq(PlatformSkuDO::getSpuId, spuId));
        for (PlatformSkuDO sku : skus) {
            BuyerProductDO product = productMapper.selectByBuyerAndSku(buyerId, sku.getId());
            if (product == null || !Objects.equals(product.getStatus(), BuyerProductStatus.ACTIVE.getCode())) continue;
            if (scope == Scope.BUYER) return;
            ProjectListingDO listing = listingMapper.selectByProjectAndBuyerProduct(projectId, product.getId());
            if (listing != null && Objects.equals(listing.getStatus(), ProjectListingStatus.AVAILABLE.getCode())) return;
        }
        throw exception(MOVIE_PRICING_PRODUCT_NOT_SELECTED);
    }

    /** 类型常量与商品主数据同义，不能由商品名称推断。 */
    private void requireMovieSpu(Long id) {
        PlatformSpuDO spu = id == null ? null : spuMapper.selectById(id);
        if (spu == null) throw exception(PLATFORM_SPU_NOT_FOUND);
        if (!MOVIE_PRODUCT_TYPE.equals(spu.getProductType())) throw exception(MOVIE_PRICING_SCOPE_INVALID);
    }

    /** 项目独立发布也不能绕过采购商全国兜底。 */
    private MoviePricingTemplateDO requireParent(Long buyerId, Long spuId) {
        MoviePricingTemplateDO parent = findTemplate(Scope.BUYER, buyerId, null, spuId);
        if (parent == null || parent.getCurrentVersionId() == null) throw exception(MOVIE_PRICING_PARENT_REQUIRED);
        validateIdentity(parent, Scope.BUYER, buyerId, null, spuId);
        currentVersion(parent);
        return parent;
    }

    /** 唯一归属查询同时核验冗余采购商归属，防止坏数据被当成继承。 */
    private MoviePricingTemplateDO findTemplate(Scope scope, Long buyerId, Long projectId, Long spuId) {
        LambdaQueryWrapper<MoviePricingTemplateDO> query = new LambdaQueryWrapper<MoviePricingTemplateDO>()
                .eq(MoviePricingTemplateDO::getScopeType, scope.name()).eq(MoviePricingTemplateDO::getPlatformSpuId, spuId);
        if (scope == Scope.BUYER) query.eq(MoviePricingTemplateDO::getBuyerId, buyerId);
        else query.eq(MoviePricingTemplateDO::getProjectId, projectId);
        MoviePricingTemplateDO template = templateMapper.selectOne(query);
        if (template != null) validateIdentity(template, scope, buyerId, projectId, spuId);
        return template;
    }

    /** 校验模板不可变归属。 */
    private void validateIdentity(MoviePricingTemplateDO template, Scope scope, Long buyerId, Long projectId, Long spuId) {
        if (template == null || !scope.name().equals(template.getScopeType()) || !Objects.equals(buyerId, template.getBuyerId())
                || !Objects.equals(projectId, template.getProjectId()) || !Objects.equals(spuId, template.getPlatformSpuId())) throw exception(MOVIE_PRICING_SCOPE_INVALID);
    }

    /** 已有身份期望版本必须精确匹配，新建只接受空。 */
    private void checkExpected(MoviePricingTemplateDO template, Long expected) {
        if (template == null ? expected != null : expected == null || !expected.equals(template.getVersion())) throw exception(MOVIE_PRICING_VERSION_CONFLICT);
    }

    /** 创建身份时不设置发布指针。 */
    private MoviePricingTemplateDO createTemplate(Scope scope, Long buyerId, Long projectId, Long spuId, String name, Long operatorId) {
        MoviePricingTemplateDO template = MoviePricingTemplateDO.builder().templateCode(businessNoGenerator.next(BusinessNoPrefixes.MPT))
                .templateName(name == null || name.isBlank() ? defaultTemplateName(scope, buyerId, projectId) : name)
                .scopeType(scope.name()).buyerId(buyerId).projectId(projectId).platformSpuId(spuId).version(0L)
                .createdBy(operatorId).updatedBy(operatorId).createdAt(clock.now()).updatedAt(clock.now()).build();
        templateMapper.insert(template);
        return template;
    }

    /** 默认名称包含所属主体，过长时按完整 Unicode 码点截取，避免拆断展示字符。 */
    private String defaultTemplateName(Scope scope, Long buyerId, Long projectId) {
        String name = requireBuyer(buyerId).getBuyerName();
        if (scope == Scope.PROJECT) name += " " + requireProject(projectId).getProjectName();
        name += "模板";
        if (name.length() <= MAX_TEMPLATE_NAME_LENGTH) return name;
        int codePoints = Math.min(MAX_TEMPLATE_NAME_LENGTH, name.codePointCount(0, name.length()));
        return name.substring(0, name.offsetByCodePoints(0, codePoints));
    }

    /** 序号包括草稿，在采购商锁内递增。 */
    private MoviePricingTemplateVersionDO createVersion(MoviePricingTemplateDO template) {
        List<MoviePricingTemplateVersionDO> last = versionMapper.selectList(new LambdaQueryWrapper<MoviePricingTemplateVersionDO>()
                .eq(MoviePricingTemplateVersionDO::getTemplateId, template.getId()).orderByDesc(MoviePricingTemplateVersionDO::getVersionNo).last("LIMIT 1"));
        int number = last.isEmpty() ? 1 : Math.incrementExact(last.getFirst().getVersionNo());
        MoviePricingTemplateVersionDO version = MoviePricingTemplateVersionDO.builder().templateId(template.getId()).versionNo(number)
                .schemaVersion(CONFIG_SCHEMA_VERSION).status(VersionStatus.DRAFT.name()).createdAt(clock.now()).build();
        versionMapper.insert(version);
        return version;
    }

    /** 全量保存规则，唯一性已在内存先校验。 */
    private void insertRules(Long versionId, List<RegionRule> rules) {
        int priority = 1;
        for (RegionRule rule : rules) {
            try {
                String config = json.writeValueAsString(rule.config());
                expressionRuleMapper.insert(MoviePricingExpressionRuleDO.builder().templateVersionId(versionId)
                        .ruleCode("REGION_" + priority).ruleName(rule.regionType() == RegionType.NATIONAL ? "全国" : rule.cityCode())
                        .priority(priority++).ruleMode("EXPRESSION").conditionExpression("true")
                        .distributionPriceExpression("0").salesPriceExpression("0")
                        .ancillaryConfigJson(config).createdAt(clock.now()).build());
            } catch (JsonProcessingException ex) {
                throw invalidRule("配置无法序列化", ex);
            }
        }
    }

    /** 发布只允许DRAFT到PUBLISHED一次。 */
    private void publishVersion(MoviePricingTemplateDO template, MoviePricingTemplateVersionDO version, Long operatorId) {
        if (operatorId == null) throw exception(MOVIE_PRICING_SCOPE_INVALID);
        int updated = versionMapper.update(null, new LambdaUpdateWrapper<MoviePricingTemplateVersionDO>()
                .eq(MoviePricingTemplateVersionDO::getId, version.getId()).eq(MoviePricingTemplateVersionDO::getTemplateId, template.getId())
                .eq(MoviePricingTemplateVersionDO::getStatus, VersionStatus.DRAFT.name())
                .set(MoviePricingTemplateVersionDO::getStatus, VersionStatus.PUBLISHED.name())
                .set(MoviePricingTemplateVersionDO::getPublishedBy, operatorId).set(MoviePricingTemplateVersionDO::getPublishedAt, clock.now()));
        if (updated != 1) throw exception(MOVIE_PRICING_VERSION_CONFLICT);
        template.setCurrentVersionId(version.getId());
    }

    /** 显式CAS使草稿也推进version，不依赖MyBatis插件是否装配。 */
    private void touch(MoviePricingTemplateDO template, String name, Long operatorId) {
        long next = Math.incrementExact(template.getVersion());
        LambdaUpdateWrapper<MoviePricingTemplateDO> update = new LambdaUpdateWrapper<MoviePricingTemplateDO>()
                .eq(MoviePricingTemplateDO::getId, template.getId()).eq(MoviePricingTemplateDO::getVersion, template.getVersion())
                .set(MoviePricingTemplateDO::getVersion, next).set(MoviePricingTemplateDO::getCurrentVersionId, template.getCurrentVersionId())
                .set(MoviePricingTemplateDO::getUpdatedBy, operatorId).set(MoviePricingTemplateDO::getUpdatedAt, clock.now());
        if (name != null && !name.isBlank()) update.set(MoviePricingTemplateDO::getTemplateName, name);
        if (templateMapper.update(null, update) != 1) throw exception(MOVIE_PRICING_VERSION_CONFLICT);
        template.setVersion(next);
        if (name != null && !name.isBlank()) template.setTemplateName(name);
    }

    /** 草稿必须属于当前模板，发布后任何编辑均拒绝。 */
    private MoviePricingTemplateVersionDO requireDraft(MoviePricingTemplateDO template, Long id) {
        MoviePricingTemplateVersionDO version = id == null ? null : versionMapper.selectById(id);
        requireVersionOwner(template, version);
        if (!VersionStatus.DRAFT.name().equals(version.getStatus())) throw exception(MOVIE_PRICING_VERSION_INVALID);
        return version;
    }

    /** 只接受本模板已知结构版本，损坏状态明确失败。 */
    private void requireVersionOwner(MoviePricingTemplateDO template, MoviePricingTemplateVersionDO version) {
        if (template == null || version == null || !Objects.equals(template.getId(), version.getTemplateId())
                || !Objects.equals(version.getSchemaVersion(), CONFIG_SCHEMA_VERSION) || version.getVersionNo() == null || version.getVersionNo() <= 0
                || !(VersionStatus.DRAFT.name().equals(version.getStatus()) || VersionStatus.PUBLISHED.name().equals(version.getStatus()))) throw exception(MOVIE_PRICING_VERSION_INVALID);
    }

    /** 当前指针必须指向自身已发布且完整的版本。 */
    private VersionSnapshot currentVersion(MoviePricingTemplateDO template) {
        if (template.getCurrentVersionId() == null) return null;
        MoviePricingTemplateVersionDO version = versionMapper.selectById(template.getCurrentVersionId());
        requireVersionOwner(template, version);
        if (!VersionStatus.PUBLISHED.name().equals(version.getStatus())) throw exception(MOVIE_PRICING_VERSION_INVALID);
        return versionSnapshot(version);
    }

    /** 读取JSON保持严格，不查动态税率字典改变历史读可用性。 */
    private List<RegionRule> loadRules(MoviePricingTemplateVersionDO version) {
        List<MoviePricingExpressionRuleDO> stored = expressionRuleMapper.selectList(
                new LambdaQueryWrapper<MoviePricingExpressionRuleDO>()
                        .eq(MoviePricingExpressionRuleDO::getTemplateVersionId, version.getId())
                        .orderByAsc(MoviePricingExpressionRuleDO::getPriority));
        List<RegionRule> rules = new ArrayList<>(stored.size());
        for (MoviePricingExpressionRuleDO rule : stored) {
            try {
                RegionType regionType = "REGION_1".equals(rule.getRuleCode()) ? RegionType.NATIONAL : RegionType.CITY;
                rules.add(new RegionRule(regionType, regionType == RegionType.NATIONAL ? null : rule.getRuleName(),
                        json.readValue(rule.getAncillaryConfigJson(), PricingConfig.class)));
            } catch (JsonProcessingException | IllegalArgumentException | NullPointerException ex) {
                throw invalidRule("区域配置JSON损坏", ex);
            }
        }
        return validateRules(rules, false);
    }

    /** 恰一条全国且城市不重复，所有区域均是完整五组配置。 */
    private List<RegionRule> validateRules(List<RegionRule> rules, boolean normalizeTax) {
        if (rules == null || rules.isEmpty()) throw exception(MOVIE_PRICING_RULE_INVALID, "必须有全国兜底");
        Set<String> cities = new HashSet<>();
        int nationalCount = 0;
        List<RegionRule> result = new ArrayList<>(rules.size());
        for (RegionRule rule : rules) {
            if (rule == null || rule.regionType() == null) throw exception(MOVIE_PRICING_RULE_INVALID, "区域类型缺失");
            if (rule.regionType() == RegionType.NATIONAL) {
                if (rule.cityCode() != null || ++nationalCount > 1) throw exception(MOVIE_PRICING_RULE_INVALID, "全国规则重复或含城市编码");
            } else if (rule.cityCode() == null || rule.cityCode().isBlank() || !rule.cityCode().equals(rule.cityCode().trim()) || !cities.add(rule.cityCode())) {
                throw exception(MOVIE_PRICING_RULE_INVALID, "城市编码缺失或重复");
            }
            PricingConfig config = validateConfig(rule.config(), normalizeTax);
            result.add(new RegionRule(rule.regionType(), rule.cityCode(), config));
        }
        if (nationalCount != 1) throw exception(MOVIE_PRICING_RULE_INVALID, "必须有全国兜底");
        return List.copyOf(result);
    }

    /** 复用公式校验及税率字典，错误信息只输出封闭说明。 */
    private PricingConfig validateConfig(PricingConfig config, boolean normalizeTax) {
        try {
            if (config == null || config.distributionRule() == null || config.salesRule() == null || config.serviceFeeRule() == null
                    || config.hideRule() == null || config.taxMetadata() == null || config.distributionRule().mode() == null || config.salesRule().mode() == null) throw new IllegalArgumentException();
            GenericPricingCalculator.validate(config);
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw invalidRule("完整定价配置非法", ex);
        }
        if (!normalizeTax) return config;
        // 字典RPC故障保留原异常上抛，只有已知输入错误映射为稳定业务拒绝。
        final TaxMetadata tax;
        try {
            tax = taxDictionary.requireEnabled(config.taxMetadata().taxIncluded(), config.taxMetadata().taxRateCode());
        } catch (IllegalArgumentException ex) {
            throw invalidRule("税率非法", ex);
        }
        return new PricingConfig(config.distributionRule(), config.salesRule(), config.serviceFeeRule(), config.hideRule(), tax);
    }

    /** 首次采购商必须五组全部显式，已有版本才允许继承当前分组。 */
    private PricingConfig merge(PricingConfig current, ProjectOverrides overrides) {
        if (overrides == null) throw exception(MOVIE_PRICING_RULE_INVALID, "全国配置不能为空");
        if (current == null && (overrides.distributionInherited() || overrides.salesInherited() || overrides.serviceFeeInherited()
                || overrides.hideInherited() || overrides.taxInherited())) throw exception(MOVIE_PRICING_RULE_INVALID, "首次采购商必须提供完整配置");
        try {
            PricingConfig result = current == null ? new PricingConfig(overrides.distributionRule(), overrides.salesRule(), overrides.serviceFeeRule(), overrides.hideRule(), overrides.taxMetadata())
                    : ProjectPricingConfigMerger.merge(current, overrides);
            return validateConfig(result, false);
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw invalidRule("覆盖配置缺失", ex);
        }
    }

    /** 判断是否完全继承，避免创建无意义专属绑定。 */
    private static boolean allInherited(ProjectOverrides overrides) {
        return overrides.distributionInherited() && overrides.salesInherited() && overrides.serviceFeeInherited() && overrides.hideInherited() && overrides.taxInherited();
    }

    /** 完整配置转为五组明确覆盖。 */
    private ProjectOverrides fullOverride(PricingConfig config) {
        validateConfig(config, false);
        return new ProjectOverrides(false, config.distributionRule(), false, config.salesRule(), false, config.serviceFeeRule(), false, config.hideRule(), false, config.taxMetadata());
    }

    /** 区域规则完整校验后获取全国兜底。 */
    private static RegionRule national(List<RegionRule> rules) {
        return rules.stream().filter(rule -> rule.regionType() == RegionType.NATIONAL).findFirst()
                .orElseThrow(() -> exception(MOVIE_PRICING_RULE_INVALID, "必须有全国兜底"));
    }

    /** 只允许封闭作用域值。 */
    private Scope parseScope(String scope) {
        try { return Scope.valueOf(scope); }
        catch (IllegalArgumentException | NullPointerException ex) {
            var failure = exception(MOVIE_PRICING_SCOPE_INVALID);
            failure.initCause(ex);
            throw failure;
        }
    }

    /** 编码必须唯一且存在。 */
    private MoviePricingTemplateDO requireByCode(String code) {
        if (code == null || code.isBlank()) throw exception(MOVIE_PRICING_TEMPLATE_NOT_FOUND);
        MoviePricingTemplateDO template = templateMapper.selectOne(new LambdaQueryWrapper<MoviePricingTemplateDO>().eq(MoviePricingTemplateDO::getTemplateCode, code));
        if (template == null) throw exception(MOVIE_PRICING_TEMPLATE_NOT_FOUND);
        return template;
    }

    /** 身份快照保留真实范围。 */
    private TemplateSnapshot snapshot(MoviePricingTemplateDO template) {
        return new TemplateSnapshot(template.getId(), template.getTemplateCode(), template.getTemplateName(), parseScope(template.getScopeType()),
                template.getBuyerId(), template.getProjectId(), template.getPlatformSpuId(), template.getCurrentVersionId(), template.getVersion());
    }

    /** 版本快照统一载入完整区域规则。 */
    private VersionSnapshot versionSnapshot(MoviePricingTemplateVersionDO version) {
        return new VersionSnapshot(version.getId(), version.getTemplateId(), version.getVersionNo(), VersionStatus.valueOf(version.getStatus()),
                loadRules(version), version.getPublishedBy(), version.getPublishedAt());
    }

    /** 详情始终校验当前指针和所有草稿。 */
    private TemplateDetail detail(MoviePricingTemplateDO template) {
        VersionSnapshot current = currentVersion(template);
        List<MoviePricingTemplateVersionDO> drafts = versionMapper.selectList(new LambdaQueryWrapper<MoviePricingTemplateVersionDO>()
                .eq(MoviePricingTemplateVersionDO::getTemplateId, template.getId()).eq(MoviePricingTemplateVersionDO::getStatus, VersionStatus.DRAFT.name())
                .orderByAsc(MoviePricingTemplateVersionDO::getVersionNo));
        List<VersionSnapshot> snapshots = new ArrayList<>(drafts.size());
        for (MoviePricingTemplateVersionDO draft : drafts) {
            requireVersionOwner(template, draft);
            snapshots.add(versionSnapshot(draft));
        }
        return new TemplateDetail(snapshot(template), current, List.copyOf(snapshots));
    }

    /** 解析生效版本及全国配置，不混用采购商主键作为项目绑定。 */
    private ResolvedPricing resolved(MoviePricingTemplateDO template, Long projectTemplateId) {
        VersionSnapshot version = currentVersion(template);
        if (version == null) throw exception(MOVIE_PRICING_TEMPLATE_NOT_FOUND);
        return new ResolvedPricing(projectTemplateId, snapshot(template), version.id(), version.versionNo(), national(version.rules()).config());
    }

    /** 转换已知业务输入错误时保留原异常因果，禁止输出配置JSON。 */
    private static com.aifuli.framework.common.exception.ServiceException invalidRule(String detail, Throwable cause) {
        var failure = exception(MOVIE_PRICING_RULE_INVALID, detail);
        failure.initCause(cause);
        return failure;
    }
}
