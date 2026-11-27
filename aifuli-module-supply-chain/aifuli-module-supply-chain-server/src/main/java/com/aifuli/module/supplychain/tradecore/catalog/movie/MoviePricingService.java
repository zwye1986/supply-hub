package com.aifuli.module.supplychain.tradecore.catalog.movie;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoPrefixes;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.integration.system.TaxRateDictionaryAdapter;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProductDO;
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
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MoviePricingExpressionRuleDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MoviePricingTemplateDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MoviePricingTemplateVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSpuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MoviePricingExpressionRuleMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MoviePricingTemplateMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MoviePricingTemplateVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSpuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.movie.MoviePricingModels.*;
import com.aifuli.module.supplychain.tradecore.catalog.pricing.rule.PricingRuleEngine;
import com.aifuli.module.supplychain.tradecore.profile.domain.ProductTypeTag;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierLifecycleTransactions;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.*;

/**
 * 按采购商或项目及电影 SPU 管理模板生命周期。写入按采购商行锁串行化，草稿、发布和指针变更各自原子提交。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#t05-模板版本生命周期。
 */
@Service
@Slf4j
@RequiredArgsConstructor
@Transactional(transactionManager = "supplyChainTransactionManager", readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class MoviePricingService {
    /** 电影模板读写均使用供应链独立事务管理器。 */
    private static final String TX = "supplyChainTransactionManager";
    /** 电影类型取商品主数据枚举；模板 JSON 当前只接受结构版本 1。 */
    public static final String MOVIE_PRODUCT_TYPE = ProductTypeTag.MOVIE.name();
    private static final int CONFIG_SCHEMA_VERSION = 1;
    private static final int MAX_TEMPLATE_NAME_LENGTH = 255;

    /** 模板身份、版本及表达式规则由供应链独立库持有。 */
    private final MoviePricingTemplateMapper templateMapper;
    private final MoviePricingTemplateVersionMapper versionMapper;
    private final MoviePricingExpressionRuleMapper ruleMapper;
    /** 按真实采购商、项目与选品校验归属。 */
    private final BuyerMapper buyerMapper;
    private final BuyerProjectMapper projectMapper;
    private final BuyerProductMapper productMapper;
    private final ProjectListingMapper listingMapper;
    private final PlatformSpuMapper spuMapper;
    private final PlatformSkuMapper skuMapper;
    /** 复用电影规则引擎及系统启用税率字典。 */
    private final PricingRuleEngine engine;
    private final TaxRateDictionaryAdapter taxDictionary;
    private final BusinessNoGenerator businessNoGenerator;
    private final SupplyChainDatabaseClock clock;

    /** 从可信平台 SPU 判断 SKU 所属类型。 */
    public boolean isMovieSku(PlatformSkuDO sku) {
        if (sku == null || sku.getSpuId() == null) {
            throw exception(PLATFORM_SKU_NOT_FOUND);
        }
        PlatformSpuDO spu = spuMapper.selectById(sku.getSpuId());
        if (spu == null) {
            throw exception(PLATFORM_SPU_NOT_FOUND);
        }
        return MOVIE_PRODUCT_TYPE.equals(spu.getProductType());
    }

    /** 供只持有 SKU 主键的调用方隔离电影商品。 */
    public boolean isMovieSkuId(Long skuId) {
        return isMovieSku(skuId == null ? null : skuMapper.selectById(skuId));
    }

    /**
     * 保存草稿在取锁前编译规则和查询税率。锁内校验活跃归属、选品和乐观锁，再更新草稿。
     * 草稿只推进身份版本，发布指针保持原值，见详细设计的「T05 模板版本生命周期」。
     */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public DraftSaved saveDraft(DraftCommand command, Long operatorId) {
        long started = System.nanoTime();
        if (command == null || !positive(command.buyerId())) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        SupplierLifecycleTransactions.requireReadCommitted();
        String name;
        List<RuleSnapshot> rules;
        try {
            // 名称和规则共用锁外准备，陈旧编辑或失效选品优先于字段错误。
            name = checkedTemplateName(command.templateName());
            rules = MoviePricingTemplateRules.forDraft(command.rules(), engine, taxDictionary);
        } catch (ServiceException rejected) {
            // 仍以当前写入资格和版本为先，锁外校验失败不能掩盖已发布或陈旧的编辑目标。
            lockDraftForSave(command);
            throw rejected;
        }
        DraftEdit edit = lockDraftForSave(command);
        MoviePricingTemplateDO template = edit.template();
        MoviePricingTemplateVersionDO draft = edit.draft();
        LocalDateTime now = clock.now();
        if (template == null) {
            template = createTemplate(command, edit.buyer(), edit.project(), name, operatorId, now);
        }
        if (draft == null) {
            draft = createDraft(template.getId(), now);
        }
        replaceRules(draft.getId(), rules, now);
        advanceTemplate(template, name, null, operatorId, now);
        DraftVersion saved = new DraftVersion(draft.getId(), draft.getVersionNo(), VersionStatus.DRAFT, draft.getSchemaVersion(), rules);
        DraftSaved result = new DraftSaved(template.getTemplateCode(), template.getVersion(), saved);
        logAfterCommit(() -> log.info("[saveDraft][电影定价草稿保存已提交] templateCode={}, versionId={}, versionNo={}, ruleCount={}, operatorId={}, toStatus={}, outcome=SUCCESS, elapsedMs={}",
                result.templateCode(), saved.id(), saved.versionNo(), rules.size(), operatorId, saved.status(), elapsedMs(started)));
        return result;
    }

    /** 采购商串行锁内确认可写配置身份和草稿，首次保存允许尚未创建模板。 */
    private DraftEdit lockDraftForSave(DraftCommand command) {
        BuyerDO buyer = lockBuyer(command.buyerId());
        BuyerProjectDO project = requireSelectedContext(command.scope(), buyer.getId(), command.projectId(), command.platformSpuId(), true);
        MoviePricingTemplateDO template = findTemplate(command.scope(), buyer.getId(), command.projectId(), command.platformSpuId());
        checkExpected(template, command.expectedVersion());
        currentVersion(template);
        MoviePricingTemplateVersionDO draft = command.draftVersionId() == null
                ? null : requireDraft(template, command.draftVersionId());
        return new DraftEdit(buyer, project, template, draft);
    }

    /** 已确认归属及版本的草稿写入上下文，仅供当前事务使用。 */
    private record DraftEdit(BuyerDO buyer, BuyerProjectDO project, MoviePricingTemplateDO template,
                             MoviePricingTemplateVersionDO draft) { }

    /**
     * 先准备草稿的规则和税务快照，再按采购商、项目、有效分销商品、模板顺序取锁。每次草稿写入都推进模板版本，
     * 因此锁内校验 expectedVersion 可确认预读配置仍对应本次发布。
     */
    @Transactional(transactionManager = TX, rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public TemplateDetail publishByCode(String templateCode, PublishCommand command, Long operatorId) {
        long started = System.nanoTime();
        if (command == null || !positive(operatorId)) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        SupplierLifecycleTransactions.requireReadCommitted();
        MoviePricingTemplateDO before = requireByCode(templateCode);
        checkExpected(before, command.expectedVersion());
        List<RuleSnapshot> rules;
        try {
            MoviePricingTemplateVersionDO candidate = requireDraft(before, command.draftVersionId());
            rules = MoviePricingTemplateRules.forPublication(loadRules(candidate.getId()), engine, taxDictionary);
        } catch (ServiceException rejected) {
            // 预读期间草稿可能已被发布，先用当前读区分版本冲突与真实的草稿校验错误。
            lockTemplateForPublication(before, command.expectedVersion());
            throw rejected;
        }
        MoviePricingTemplateDO template = lockTemplateForPublication(before, command.expectedVersion());
        MoviePricingTemplateVersionDO draft = requireDraft(template, command.draftVersionId());
        LocalDateTime now = clock.now();
        replaceRules(draft.getId(), rules, now);
        publishVersion(draft, operatorId, now);
        advanceTemplate(template, null, draft.getId(), operatorId, now);
        TemplateDetail result = detail(template);
        logAfterCommit(() -> log.info("[publishByCode][电影定价版本发布已提交] templateCode={}, versionId={}, versionNo={}, ruleCount={}, operatorId={}, fromStatus={}, toStatus={}, outcome=SUCCESS, elapsedMs={}",
                templateCode, draft.getId(), draft.getVersionNo(), rules.size(), operatorId,
                VersionStatus.DRAFT, VersionStatus.PUBLISHED, elapsedMs(started)));
        return result;
    }

    /** 准入行与下架操作串行，模板当前读复核预读版本。锁序见详细设计 §4.4。 */
    private MoviePricingTemplateDO lockTemplateForPublication(MoviePricingTemplateDO before, Long expectedVersion) {
        lockBuyer(before.getBuyerId());
        Scope scope = parseScope(before.getScopeType());
        requireSelectedContext(scope, before.getBuyerId(), before.getProjectId(), before.getPlatformSpuId(), true);
        MoviePricingTemplateDO template = templateMapper.selectOneForUpdate(MoviePricingTemplateDO::getId, before.getId());
        validateIdentity(template, scope, before.getBuyerId(), before.getProjectId(), before.getPlatformSpuId());
        checkExpected(template, expectedVersion);
        currentVersion(template);
        return template;
    }

    /** 查询指定作用域的模板详情，归属内没有模板时返回空。 */
    public TemplateDetail getDetail(Scope scope, Long buyerId, Long projectId, Long spuId) {
        requireBuyer(buyerId);
        requireTemplateOwnership(scope, buyerId, projectId, spuId);
        MoviePricingTemplateDO template = findTemplate(scope, buyerId, projectId, spuId);
        return template == null ? null : detail(template);
    }

    /** 按模板编码查询当前发布版、草稿和历史索引。 */
    public TemplateDetail getDetailByCode(String code) {
        return detail(requireManagedTemplate(code));
    }

    /** 按归属读取本作用域的版本。可显式选择历史发布版或草稿；默认只读当前发布指针。 */
    public VersionSnapshot getVersion(Scope scope, Long buyerId, Long projectId, Long spuId, Long versionId) {
        requireBuyer(buyerId);
        requireTemplateOwnership(scope, buyerId, projectId, spuId);
        MoviePricingTemplateDO template = findTemplate(scope, buyerId, projectId, spuId);
        if (versionId != null) {
            return versionSnapshot(requireVersion(template, versionId));
        }
        MoviePricingTemplateVersionDO current = currentVersion(template);
        return current == null ? null : versionSnapshot(current);
    }

    /** 查看指定历史版本时校验版本确实属于路径指定的模板。 */
    public VersionSnapshot getVersionByCode(String code, Long versionId) {
        return versionSnapshot(requireVersion(requireManagedTemplate(code), versionId));
    }

    /** 采购商必填，可进一步按其所属项目、电影 SPU 收窄。 */
    public List<TemplateDetail> listTemplates(Long buyerId, Long projectId, Long spuId) {
        requireBuyer(buyerId);
        if (projectId != null) {
            requireOwnedProject(buyerId, projectId, false);
        }
        if (spuId != null) {
            requireMovieSpu(spuId);
        }
        List<MoviePricingTemplateDO> templates = templateMapper.selectList(new LambdaQueryWrapper<MoviePricingTemplateDO>()
                .eq(MoviePricingTemplateDO::getBuyerId, buyerId)
                .eq(projectId != null, MoviePricingTemplateDO::getProjectId, projectId)
                .eq(spuId != null, MoviePricingTemplateDO::getPlatformSpuId, spuId)
                .orderByAsc(MoviePricingTemplateDO::getId));
        List<TemplateDetail> results = new ArrayList<>(templates.size());
        for (MoviePricingTemplateDO template : templates) {
            requireTemplateOwnership(parseScope(template.getScopeType()), buyerId, template.getProjectId(), template.getPlatformSpuId());
            results.add(detail(template));
        }
        return List.copyOf(results);
    }

    /** 采购商商品列表只回显已发布的模板摘要。 */
    public ResolvedPricing findBuyerPricing(Long buyerId, Long spuId) {
        if (buyerId == null || spuId == null) {
            return null;
        }
        return resolved(findTemplate(Scope.BUYER, buyerId, null, spuId), null);
    }

    /** 商品分页的模板配置摘要，允许回显停用采购商或项目已保存的版本。 */
    public ResolvedPricing resolveProjectPricing(Long projectId, Long spuId) {
        BuyerProjectDO project = requireProject(projectId);
        requireBuyer(project.getBuyerId());
        return resolveProjectTemplate(project, spuId);
    }

    /** 项目模板状态入口额外校验项目已选中电影 SPU。 */
    public ResolvedPricing resolveProjectPricingByCode(String projectCode, Long spuId) {
        BuyerProjectDO project = projectMapper.selectByProjectCode(projectCode);
        if (project == null) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        requireActiveBuyer(requireBuyer(project.getBuyerId()));
        requireSelectedContext(Scope.PROJECT, project.getBuyerId(), project.getId(), spuId, false);
        return resolveProjectTemplate(project, spuId);
    }

    private ResolvedPricing resolveProjectTemplate(BuyerProjectDO project, Long spuId) {
        MoviePricingTemplateDO own = findTemplate(Scope.PROJECT, project.getBuyerId(), project.getId(), spuId);
        return own != null && own.getCurrentVersionId() != null
                ? resolved(own, own.getId()) : findBuyerPricing(project.getBuyerId(), spuId);
    }

    /** 配置档案只验证采购商、项目与电影 SPU 的真实归属，可读取下架或停用后的历史模板。 */
    private BuyerProjectDO requireTemplateOwnership(Scope scope, Long buyerId, Long projectId, Long spuId) {
        return requireTemplateOwnership(scope, buyerId, projectId, spuId, false);
    }

    /** 写入时锁定项目档案直至提交，与项目停用和选品下架共用同一项目行。 */
    private BuyerProjectDO requireTemplateOwnership(Scope scope, Long buyerId, Long projectId, Long spuId, boolean forUpdate) {
        if (scope == null || !positive(spuId) || (scope == Scope.BUYER && projectId != null)) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        BuyerProjectDO project = scope == Scope.PROJECT ? requireOwnedProject(buyerId, projectId, forUpdate) : null;
        requireMovieSpu(spuId);
        return project;
    }

    /**
     * 写入以项目锁稳定项目选品，再以分销商品当前读稳定采购商选品。多个 SKU 中任一有效选品即可准入。
     * 只读摘要使用一致性读。锁序见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#t05-模板版本生命周期。
     */
    private BuyerProjectDO requireSelectedContext(Scope scope, Long buyerId, Long projectId, Long spuId, boolean forUpdate) {
        BuyerProjectDO project = requireTemplateOwnership(scope, buyerId, projectId, spuId, forUpdate);
        if (project != null && !Objects.equals(project.getStatus(), BuyerProjectStatus.ACTIVE.getCode())) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        for (PlatformSkuDO sku : skuMapper.selectList(new LambdaQueryWrapper<PlatformSkuDO>()
                .eq(PlatformSkuDO::getSpuId, spuId).orderByAsc(PlatformSkuDO::getId))) {
            // 普通读仅定位不可变的分销商品身份。写入口按清单、分销商品顺序取当前状态。
            BuyerProductDO product = productMapper.selectByBuyerAndSku(buyerId, sku.getId());
            if (product == null) {
                continue;
            }
            if (project != null) {
                var availableListing = new LambdaQueryWrapper<ProjectListingDO>()
                        .eq(ProjectListingDO::getProjectId, projectId).eq(ProjectListingDO::getBuyerProductId, product.getId())
                        .eq(ProjectListingDO::getStatus, ProjectListingStatus.AVAILABLE.getCode());
                ProjectListingDO listing = forUpdate ? listingMapper.selectOneForUpdate(availableListing) : listingMapper.selectOne(availableListing);
                if (listing == null) {
                    continue;
                }
            }
            if (forUpdate) {
                product = productMapper.selectByIdForUpdate(product.getId());
            }
            if (product != null && Objects.equals(product.getStatus(), BuyerProductStatus.ACTIVE.getCode())) {
                return project;
            }
        }
        throw exception(MOVIE_PRICING_PRODUCT_NOT_SELECTED);
    }

    private BuyerDO requireBuyer(Long id) {
        BuyerDO buyer = positive(id) ? buyerMapper.selectById(id) : null;
        if (buyer == null) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        return buyer;
    }

    /** 写入使用当前读锁定采购商，再按规则访问项目、模板和选品。 */
    private BuyerDO lockBuyer(Long id) {
        return requireActiveBuyer(positive(id) ? buyerMapper.selectOneForUpdate(BuyerDO::getId, id) : null);
    }

    private BuyerDO requireActiveBuyer(BuyerDO buyer) {
        if (buyer == null || !Objects.equals(buyer.getStatus(), BuyerStatus.ACTIVE.getCode())) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        return buyer;
    }

    private BuyerProjectDO requireProject(Long id) {
        BuyerProjectDO project = positive(id) ? projectMapper.selectById(id) : null;
        if (project == null) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        return project;
    }

    /** 写入口按项目主键取当前行，归属及状态均以锁定的项目记录为准。 */
    private BuyerProjectDO requireOwnedProject(Long buyerId, Long projectId, boolean forUpdate) {
        if (!positive(projectId)) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        BuyerProjectDO project = forUpdate ? projectMapper.selectByIdForUpdate(projectId) : projectMapper.selectById(projectId);
        if (project == null || !Objects.equals(buyerId, project.getBuyerId())) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
        return project;
    }

    private void requireMovieSpu(Long id) {
        PlatformSpuDO spu = spuMapper.selectById(id);
        if (spu == null) {
            throw exception(PLATFORM_SPU_NOT_FOUND);
        }
        if (!MOVIE_PRODUCT_TYPE.equals(spu.getProductType())) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
    }

    /** 唯一身份查询后复核冗余采购商归属，防止项目归属错配。 */
    private MoviePricingTemplateDO findTemplate(Scope scope, Long buyerId, Long projectId, Long spuId) {
        var query = new LambdaQueryWrapper<MoviePricingTemplateDO>()
                .eq(MoviePricingTemplateDO::getScopeType, scope.name())
                .eq(MoviePricingTemplateDO::getPlatformSpuId, spuId);
        if (scope == Scope.BUYER) {
            query.eq(MoviePricingTemplateDO::getBuyerId, buyerId);
        } else {
            query.eq(MoviePricingTemplateDO::getProjectId, projectId);
        }
        MoviePricingTemplateDO template = templateMapper.selectOne(query);
        if (template != null) {
            validateIdentity(template, scope, buyerId, projectId, spuId);
        }
        return template;
    }

    private void validateIdentity(MoviePricingTemplateDO template, Scope scope, Long buyerId, Long projectId, Long spuId) {
        if (template == null || !scope.name().equals(template.getScopeType()) || !Objects.equals(buyerId, template.getBuyerId())
                || !Objects.equals(projectId, template.getProjectId()) || !Objects.equals(spuId, template.getPlatformSpuId())) {
            throw exception(MOVIE_PRICING_SCOPE_INVALID);
        }
    }

    private MoviePricingTemplateDO requireByCode(String code) {
        MoviePricingTemplateDO template = code == null || code.isBlank() ? null
                : templateMapper.selectOne(MoviePricingTemplateDO::getTemplateCode, code);
        if (template == null) {
            throw exception(MOVIE_PRICING_TEMPLATE_NOT_FOUND);
        }
        return template;
    }

    private MoviePricingTemplateDO requireManagedTemplate(String code) {
        MoviePricingTemplateDO template = requireByCode(code);
        requireBuyer(template.getBuyerId());
        requireTemplateOwnership(parseScope(template.getScopeType()), template.getBuyerId(), template.getProjectId(), template.getPlatformSpuId());
        return template;
    }

    private void checkExpected(MoviePricingTemplateDO template, Long expectedVersion) {
        Long current = template == null ? null : template.getVersion();
        if (!Objects.equals(current, expectedVersion)) {
            throw exception(MOVIE_PRICING_VERSION_CONFLICT);
        }
    }

    private MoviePricingTemplateDO createTemplate(DraftCommand command, BuyerDO buyer, BuyerProjectDO project,
                                                  String name, Long operatorId, LocalDateTime now) {
        MoviePricingTemplateDO template = MoviePricingTemplateDO.builder()
                .templateCode(businessNoGenerator.next(BusinessNoPrefixes.MPT))
                .templateName(name == null ? defaultTemplateName(buyer, project) : name)
                .scopeType(command.scope().name()).buyerId(buyer.getId()).projectId(command.projectId())
                .platformSpuId(command.platformSpuId()).version(0L)
                .createdBy(operatorId).updatedBy(operatorId).createdAt(now).updatedAt(now).build();
        templateMapper.insert(template);
        return template;
    }

    private String checkedTemplateName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        if (name.codePointCount(0, name.length()) > MAX_TEMPLATE_NAME_LENGTH) {
            throw exception(MOVIE_PRICING_RULE_INVALID, "模板名称超出长度上限");
        }
        return name;
    }

    /** 默认名称按完整 Unicode 码点截取，避免在列长边界拆断展示字符。 */
    private String defaultTemplateName(BuyerDO buyer, BuyerProjectDO project) {
        String owner = project == null ? buyer.getBuyerName() : buyer.getBuyerName() + " " + project.getProjectName();
        String name = owner + " 电影定价模板";
        return name.substring(0, name.offsetByCodePoints(0, Math.min(name.codePointCount(0, name.length()), MAX_TEMPLATE_NAME_LENGTH)));
    }

    private MoviePricingTemplateVersionDO createDraft(Long templateId, LocalDateTime now) {
        var recent = versionMapper.selectOne(new LambdaQueryWrapper<MoviePricingTemplateVersionDO>()
                .eq(MoviePricingTemplateVersionDO::getTemplateId, templateId)
                .orderByDesc(MoviePricingTemplateVersionDO::getVersionNo).last("LIMIT 1"));
        int number = recent == null ? 1 : Math.incrementExact(recent.getVersionNo());
        var draft = MoviePricingTemplateVersionDO.builder().templateId(templateId).versionNo(number)
                .schemaVersion(CONFIG_SCHEMA_VERSION).status(VersionStatus.DRAFT.name()).createdAt(now).build();
        versionMapper.insert(draft);
        return draft;
    }

    /** 在草稿状态下全量固化，原稿、三式和税务快照同事务落库。 */
    private void replaceRules(Long versionId, List<RuleSnapshot> rules, LocalDateTime now) {
        ruleMapper.deleteByTemplateVersionId(versionId);
        for (RuleSnapshot rule : rules) {
            var visual = rule.visualConfig();
            ruleMapper.insert(MoviePricingExpressionRuleDO.builder()
                    .templateVersionId(versionId).ruleCode(rule.ruleCode()).ruleName(rule.ruleName())
                    .priority(rule.priority()).ruleMode(rule.ruleMode().name())
                    .visualSchemaVersion(rule.visualSchemaVersion())
                    .visualConfigJson(visual == null ? null : MoviePricingJson.write(visual))
                    .conditionExpression(rule.conditionExpression())
                    .distributionPriceExpression(rule.distributionPriceExpression())
                    .salesPriceExpression(rule.salesPriceExpression())
                    .ancillaryConfigJson(MoviePricingJson.write(rule.ancillaryConfig())).createdAt(now).build());
        }
    }

    /** 状态更新只允许 DRAFT 转为 PUBLISHED，发布人和发布时间同时落库。 */
    private void publishVersion(MoviePricingTemplateVersionDO draft, Long operatorId, LocalDateTime now) {
        int updated = versionMapper.update(null, new LambdaUpdateWrapper<MoviePricingTemplateVersionDO>()
                .eq(MoviePricingTemplateVersionDO::getId, draft.getId())
                .eq(MoviePricingTemplateVersionDO::getTemplateId, draft.getTemplateId())
                .eq(MoviePricingTemplateVersionDO::getStatus, VersionStatus.DRAFT.name())
                .set(MoviePricingTemplateVersionDO::getStatus, VersionStatus.PUBLISHED.name())
                .set(MoviePricingTemplateVersionDO::getPublishedBy, operatorId)
                .set(MoviePricingTemplateVersionDO::getPublishedAt, now));
        if (updated != 1) {
            throw exception(MOVIE_PRICING_VERSION_CONFLICT);
        }
    }

    /** 使用显式 CAS 推进乐观锁，仅发布入口写生效指针。 */
    private void advanceTemplate(MoviePricingTemplateDO template, String name, Long publishedId,
                                 Long operatorId, LocalDateTime now) {
        long next = Math.incrementExact(template.getVersion());
        int updated = templateMapper.update(null, new LambdaUpdateWrapper<MoviePricingTemplateDO>()
                .eq(MoviePricingTemplateDO::getId, template.getId())
                .eq(MoviePricingTemplateDO::getVersion, template.getVersion())
                .set(MoviePricingTemplateDO::getVersion, next)
                .set(publishedId != null, MoviePricingTemplateDO::getCurrentVersionId, publishedId)
                .set(name != null, MoviePricingTemplateDO::getTemplateName, name)
                .set(MoviePricingTemplateDO::getUpdatedBy, operatorId).set(MoviePricingTemplateDO::getUpdatedAt, now));
        if (updated != 1) {
            throw exception(MOVIE_PRICING_VERSION_CONFLICT);
        }
        template.setVersion(next);
        if (name != null) {
            template.setTemplateName(name);
        }
        if (publishedId != null) {
            template.setCurrentVersionId(publishedId);
        }
    }

    private MoviePricingTemplateVersionDO requireDraft(MoviePricingTemplateDO template, Long id) {
        MoviePricingTemplateVersionDO version = requireVersion(template, id);
        if (!VersionStatus.DRAFT.name().equals(version.getStatus())) {
            throw exception(MOVIE_PRICING_VERSION_INVALID);
        }
        return version;
    }

    private MoviePricingTemplateVersionDO requireVersion(MoviePricingTemplateDO template, Long id) {
        MoviePricingTemplateVersionDO version = template != null && positive(id) ? versionMapper.selectById(id) : null;
        validateVersion(template, version);
        return version;
    }

    /** 校验结构和发布审计，损坏的非空指针显式失败。 */
    private VersionStatus validateVersion(MoviePricingTemplateDO template, MoviePricingTemplateVersionDO version) {
        if (template == null || version == null || !Objects.equals(template.getId(), version.getTemplateId())
                || !Objects.equals(version.getSchemaVersion(), CONFIG_SCHEMA_VERSION)
                || version.getVersionNo() == null || version.getVersionNo() < 1) {
            throw exception(MOVIE_PRICING_VERSION_INVALID);
        }
        if (VersionStatus.DRAFT.name().equals(version.getStatus())
                && version.getPublishedBy() == null && version.getPublishedAt() == null) {
            return VersionStatus.DRAFT;
        }
        if (VersionStatus.PUBLISHED.name().equals(version.getStatus())
                && positive(version.getPublishedBy()) && version.getPublishedAt() != null) {
            return VersionStatus.PUBLISHED;
        }
        throw exception(MOVIE_PRICING_VERSION_INVALID);
    }

    private MoviePricingTemplateVersionDO currentVersion(MoviePricingTemplateDO template) {
        if (template == null || template.getCurrentVersionId() == null) {
            return null;
        }
        MoviePricingTemplateVersionDO version = requireVersion(template, template.getCurrentVersionId());
        if (!VersionStatus.PUBLISHED.name().equals(version.getStatus())) {
            throw exception(MOVIE_PRICING_VERSION_INVALID);
        }
        return version;
    }

    private List<RuleSnapshot> loadRules(Long versionId) {
        return ruleMapper.selectListByTemplateVersionIdOrderByPriorityAsc(versionId).stream()
                .map(row -> MoviePricingTemplateRules.fromRow(row, engine.schema())).toList();
    }

    /** 同一读事务下取得当前指针、草稿和历史索引，历史规则按指定版本装载。 */
    private TemplateDetail detail(MoviePricingTemplateDO template) {
        var current = currentVersion(template);
        var versions = versionMapper.selectList(new LambdaQueryWrapper<MoviePricingTemplateVersionDO>()
                .eq(MoviePricingTemplateVersionDO::getTemplateId, template.getId())
                .orderByAsc(MoviePricingTemplateVersionDO::getVersionNo));
        List<VersionSnapshot> drafts = new ArrayList<>();
        List<PublishedVersion> published = new ArrayList<>();
        for (MoviePricingTemplateVersionDO version : versions) {
            VersionStatus status = validateVersion(template, version);
            if (status == VersionStatus.DRAFT) {
                drafts.add(versionSnapshot(version));
            } else {
                published.add(new PublishedVersion(version.getId(), version.getVersionNo(), status,
                        version.getSchemaVersion(), version.getPublishedBy(), version.getPublishedAt()));
            }
        }
        return new TemplateDetail(snapshot(template), current == null ? null : versionSnapshot(current),
                List.copyOf(drafts), List.copyOf(published.reversed()));
    }

    private TemplateSnapshot snapshot(MoviePricingTemplateDO template) {
        return new TemplateSnapshot(template.getId(), template.getTemplateCode(), template.getTemplateName(),
                parseScope(template.getScopeType()), template.getBuyerId(), template.getProjectId(),
                template.getPlatformSpuId(), template.getCurrentVersionId(), template.getVersion());
    }

    private VersionSnapshot versionSnapshot(MoviePricingTemplateVersionDO version) {
        return new VersionSnapshot(version.getId(), version.getTemplateId(), version.getVersionNo(),
                VersionStatus.valueOf(version.getStatus()), version.getSchemaVersion(), loadRules(version.getId()),
                version.getPublishedBy(), version.getPublishedAt());
    }

    private ResolvedPricing resolved(MoviePricingTemplateDO template, Long projectTemplateId) {
        var current = currentVersion(template);
        return current == null ? null : new ResolvedPricing(projectTemplateId, snapshot(template),
                current.getId(), current.getVersionNo());
    }

    private Scope parseScope(String value) {
        try {
            return Scope.valueOf(value);
        } catch (IllegalArgumentException ex) {
            var failure = exception(MOVIE_PRICING_SCOPE_INVALID);
            failure.initCause(ex);
            throw failure;
        }
    }

    /** 由真实事务提交回调记录业务结果，回滚路径不会执行该日志。 */
    private static void logAfterCommit(Runnable event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    event.run();
                }
            });
        }
    }

    /** 用单调时钟统计从应用入口至提交确认的耗时。 */
    private static long elapsedMs(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    private static boolean positive(Long id) {
        return id != null && id > 0;
    }
}
