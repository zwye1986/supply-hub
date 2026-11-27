package com.aifuli.module.supplychain.tradecore.supply.application;

import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductClassificationValidationService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductTypeValidationService;
import com.aifuli.module.supplychain.tradecore.profile.domain.ClosedEnums;
import com.aifuli.module.supplychain.tradecore.profile.domain.SellableCategory;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierSupplyScopeDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierSupplyScopeModeDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierSupplyScopeMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierSupplyScopeModeMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplyMode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;

import static com.aifuli.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SUPPLIER_NOT_FOUND;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SUPPLIER_SCOPE_CONFLICT;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SUPPLY_SCOPE_MODE_INVALID;

/**
 * 供货配置整表替换。供货模式落在子表，一行对应多种模式；三码（可售品类/商品类型/商品分类）互相独立，
 * 不校验父子链，唯一性以供应商内三码组合判重。允许最低起订量为预留字段，仅存储和回显。
 * 商品分类写入与SPU相同：封闭枚举名或类目 {@code category_code}。保存校验与三元组唯一键保持兼容；
 * 合作商品命中仅比较类型和分类祖先覆盖，不比较可售品类，见
 * {@code docs/superpowers/specs/2026-10-20-supplier-supply-scope-matching-design.md#3-写入口与保留边界}。
 * 设计见 {@code docs/superpowers/specs/2026-09-07-供应链管理端表单字典与标品标签设计.md#41-rest}、
 * {@code docs/superpowers/specs/2026-09-11-supply-chain-product-center-design.md#1-核心决策与设计基线}（d34）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SupplierSupplyScopeService {

    private final SupplyChainDatabaseClock databaseClock;

    private static final String TRANSACTION_MANAGER = "supplyChainTransactionManager";

    private final SupplierMapper supplierMapper;
    private final SupplierSupplyScopeMapper scopeMapper;
    private final SupplierSupplyScopeModeMapper modeMapper;
    private final ProductTypeValidationService productTypeValidationService;
    private final ProductClassificationValidationService productClassificationValidationService;
    private final SupplierCooperativeProductService cooperativeProductService;

    /**
     * 全量保存供应商配置，带id行保留身份。删除或类型、分类改变前，以旧配置确定原合作商品并退役；
     * 不因新配置或其它范围仍能覆盖而转移关系。校验、退役、同步定价与配置替换同一RC事务，失败全回滚。
     * 先锁供应商串行化生命周期写，拒绝非RC外层；无FK，先删除模式再替换范围。
     * 设计见 {@code docs/superpowers/specs/2026-10-20-supply-scope-change-retirement-design.md#4-事务定价与并发}。
     */
    @Transactional(transactionManager = TRANSACTION_MANAGER, rollbackFor = Exception.class,
            isolation = Isolation.READ_COMMITTED)
    public void replaceAll(String supplierCode, List<ScopeLine> lines, Long operatorId) {
        SupplierLifecycleTransactions.requireReadCommitted();
        log.info("保存供货配置 supplierCode={} lineCount={} operatorId={}",
                supplierCode, lines == null ? 0 : lines.size(), operatorId);
        SupplierDO supplier = supplierMapper.selectByCodeForUpdate(supplierCode);
        if (supplier == null) {
            throw exception(SUPPLIER_NOT_FOUND);
        }
        List<SupplierSupplyScopeDO> existing = scopeMapper.selectBySupplierId(supplier.getId());
        Map<Long, SupplierSupplyScopeDO> existingById = new HashMap<>();
        existing.forEach(scope -> existingById.put(scope.getId(), scope));
        Set<Long> retainedIds = new HashSet<>();
        Set<Long> changedIds = new HashSet<>();
        List<ScopeLine> resolved = new ArrayList<>();
        Set<String> triples = new HashSet<>();
        List<ScopeLine> normalized = lines == null ? List.of() : lines;
        Map<String, String> normalizedProductTypes = new HashMap<>();
        Map<String, String> normalizedClassifications = new HashMap<>();
        int modeCount = 0;
        for (ScopeLine line : normalized) {
            String sellableCategory = ClosedEnums.parseRequired(SellableCategory.class, line.sellableCategory()).name();
            String productType = normalizedProductTypes.computeIfAbsent(line.productType(),
                    code -> productTypeValidationService.requireActiveForUpdate(code).getTypeCode());
            String productClassification = normalizedClassifications.computeIfAbsent(line.productClassification(),
                    code -> productClassificationValidationService.requireWritable(code, true, null));
            String key = sellableCategory + ":" + productType + ":" + productClassification;
            if (!triples.add(key)) {
                throw exception(SUPPLIER_SCOPE_CONFLICT);
            }
            List<String> modes = validatedModeCodes(line.supplyModes());
            modeCount += modes.size();
            Long id = line.id();
            if (id == null) {
                // 兼容旧客户端的原样保存；只能按完整三元组对应，不按请求位置猜测行身份。
                id = existing.stream().filter(scope -> sellableCategory.equals(scope.getSellableCategory())
                                && productType.equals(scope.getProductType())
                                && productClassification.equals(scope.getProductClassification()))
                        .map(SupplierSupplyScopeDO::getId).findFirst().orElse(null);
            }
            if (id != null) {
                SupplierSupplyScopeDO original = existingById.get(id);
                if (original == null || !retainedIds.add(id)) {
                    throw exception(SUPPLIER_SCOPE_CONFLICT);
                }
                if (!Objects.equals(original.getProductType(), productType)
                        || !Objects.equals(original.getProductClassification(), productClassification)) {
                    changedIds.add(id);
                }
            }
            resolved.add(new ScopeLine(id, sellableCategory, productType, productClassification,
                    modes, line.maxQuantity(), line.minQuantity()));
            if (line.minQuantity() == null || line.maxQuantity() == null
                    || line.minQuantity() < 1 || line.maxQuantity() < 1) {
                throw new IllegalArgumentException("Supply scope quantity is invalid");
            }
        }
        if (resolved.stream().anyMatch(line -> line.id() == null) && retainedIds.size() < existing.size()) {
            // 旧端未传身份且新旧行无法对应：拒绝，而不是静默绕过变更退役。
            throw exception(SUPPLIER_SCOPE_CONFLICT);
        }
        // 删除与类型/分类编辑共用旧配置归属及退役事务；重新添加相同范围不能恢复旧合作关系。
        existing.stream().map(SupplierSupplyScopeDO::getId)
                .filter(id -> !retainedIds.contains(id)).forEach(changedIds::add);
        cooperativeProductService.retireForScopeChanges(supplier, existing, changedIds, operatorId);
        log.info("保存供货配置校验完成 supplierCode={} lineCount={} modeCount={} operatorId={}",
                supplierCode, normalized.size(), modeCount, operatorId);
        LocalDateTime now = databaseClock.now();
        List<Long> existingIds = existing.stream()
                .map(SupplierSupplyScopeDO::getId)
                .toList();
        modeMapper.deleteByScopeIds(existingIds);
        scopeMapper.deleteBySupplierId(supplier.getId());
        try {
            for (ScopeLine line : resolved) {
                List<String> modes = line.supplyModes();
                SupplierSupplyScopeDO original = existingById.get(line.id());
                SupplierSupplyScopeDO scope = SupplierSupplyScopeDO.builder()
                        .id(line.id())
                        .supplierId(supplier.getId())
                        .sellableCategory(ClosedEnums.parseRequired(SellableCategory.class, line.sellableCategory()).name())
                        .productType(line.productType())
                        .productClassification(line.productClassification())
                        .maxQuantity(line.maxQuantity())
                        .minQuantity(line.minQuantity())
                        .version(original == null ? 0L : original.getVersion() + 1)
                        .createdBy(original == null ? operatorId : original.getCreatedBy())
                        .createdAt(original == null ? now : original.getCreatedAt())
                        .updatedBy(operatorId)
                        .updatedAt(now)
                        .build();
                scopeMapper.insert(scope);
                for (String mode : modes) {
                    modeMapper.insert(SupplierSupplyScopeModeDO.builder()
                            .supplyScopeId(scope.getId())
                            .supplyMode(mode)
                            .createdAt(now)
                            .build());
                }
            }
        } catch (DuplicateKeyException duplicate) {
            throw exception(SUPPLIER_SCOPE_CONFLICT);
        }
    }

    public List<SupplierSupplyScopeDO> list(String supplierCode) {
        SupplierDO supplier = supplierMapper.selectByCode(supplierCode);
        if (supplier == null) {
            throw exception(SUPPLIER_NOT_FOUND);
        }
        return scopeMapper.selectBySupplierId(supplier.getId());
    }

    /**
     * 空集合或未知模式码一律 {@code SUPPLY_SCOPE_MODE_INVALID}。
     * {@link SupplyMode#fromCode(String)} 的 {@link IllegalArgumentException} 包装后上抛，不吞异常。
     */
    private List<String> validatedModeCodes(List<String> supplyModes) {
        if (supplyModes == null || supplyModes.isEmpty()) {
            throw exception(SUPPLY_SCOPE_MODE_INVALID);
        }
        List<String> codes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String code : supplyModes) {
            SupplyMode mode;
            try {
                mode = SupplyMode.fromCode(code);
            } catch (IllegalArgumentException ex) {
                ServiceException invalid = exception(SUPPLY_SCOPE_MODE_INVALID);
                invalid.initCause(ex);
                throw invalid;
            }
            if (seen.add(mode.name())) {
                codes.add(mode.name());
            }
        }
        return codes;
    }

    /**
     * 供货配置一行：三码互相独立、不校验父子链，供应商内三码组合唯一；供货模式为多选。
     * {@code minQuantity} 为允许最低起订量预留字段，只做正整数校验，不与 {@code maxQuantity} 比较，
     * 也不参与供货范围命中、合作商品默认值或下单校验。
     * 设计见 {@code docs/superpowers/specs/2026-09-07-供应链管理端表单字典与标品标签设计.md#41-rest}。
     */
    public record ScopeLine(Long id, String sellableCategory, String productType, String productClassification,
                            List<String> supplyModes, Long maxQuantity, Long minQuantity) {
        /** 兼容既有Java调用；已有行编辑须携带id，不能依赖本构造猜测变更来源。 */
        public ScopeLine(String sellableCategory, String productType, String productClassification,
                         List<String> supplyModes, Long maxQuantity, Long minQuantity) {
            this(null, sellableCategory, productType, productClassification, supplyModes, maxQuantity, minQuantity);
        }
    }
}
