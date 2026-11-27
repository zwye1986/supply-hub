package com.aifuli.module.supplychain.routing.application;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.UlidGenerator;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import com.aifuli.module.supplychain.routing.application.RoutingRuleAdminQueryService.RoutingRuleView;
import com.aifuli.module.supplychain.routing.application.RoutingRuleSaveSupport.NormalizedRulePatch;
import com.aifuli.module.supplychain.routing.application.RoutingRuleSaveSupport.WeightInput;
import com.aifuli.module.supplychain.routing.dal.dataobject.SupplierRoutingPolicyDO;
import com.aifuli.module.supplychain.routing.dal.dataobject.SupplierRoutingPolicyVersionDO;
import com.aifuli.module.supplychain.routing.dal.mysql.SupplierRoutingPolicyMapper;
import com.aifuli.module.supplychain.routing.dal.mysql.SupplierRoutingPolicyVersionMapper;
import com.aifuli.module.supplychain.routing.domain.RoutingCandidate;
import com.aifuli.module.supplychain.routing.domain.RoutingInput;
import com.aifuli.module.supplychain.testsupport.ProductCenterTestConfiguration;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerCommandService;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProjectDO;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProjectMapper;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.CredentialSlotDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.InventorySourceDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierConnectorVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.CredentialSlotMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.InventorySourceMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorVersionMapper;
import com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityDO;
import com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.ConnectorVersionStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.InventorySourceStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplierStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.testcontainers.containers.MySQLContainer;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ROUTING_RULE_NOT_FOUND;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ROUTING_RULE_PROJECT_BUYER_MISMATCH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实 MySQL 验证路由规则页补丁后继发布（PRD 四级范围模型）：
 * 候选顺序变更生效、路由选中随候选优先级变化、删除最后一条启用规则拒绝。
 *
 * <p>两条候选 offer 同价同评分（无稳定性评分），三策略比较全部打平，
 * 由候选优先级稳定裁决，从而隔离验证「补丁后候选顺序」对路由结果的影响。
 * 设计见 {@code docs/superpowers/specs/2026-09-23-order-frontend-alignment-and-routing-prd-model-design.md#55}。</p>
 */
class RoutingRuleAdminWriteIntegrationTest {

    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain")
            .withUsername("supply_chain")
            .withPassword("supply_chain")
            // 仅可销毁容器允许测试账号创建故障注入触发器，沿用Timer集成测试配置。
            .withCommand("--log-bin-trust-function-creators=1");

    private static final String EXTERNAL_JDBC_URL = System.getProperty("supply-chain.test.jdbc-url");
    private static final String POLICY_CODE = "STANDARD_PRODUCT_PRIMARY";
    private static final String POLICY_NAME = "标准商品供给路由";
    private static final String BUYER_CODE = "BYR_001";
    private static final String PROJECT_CODE = "WRITE_PROJECT";
    private static final String PRODUCT_TYPE_CODE = "EQUITY_PRODUCT";
    private static final String SKU_200 = "SKU_001_200";
    private static final String SKU_OTHER = "SKU_001_100";
    private static final String SUPPLIER_A = "QINAMENG_WRITE";
    private static final String SUPPLIER_B = "ZETA_WRITE";
    private static final String RULE_1 = "RR_WRITE_1";
    private static final String RULE_2 = "RR_WRITE_2";
    private static final Long OPERATOR_ID = 2016L;

    @BeforeAll
    static void startContainer() {
        if (EXTERNAL_JDBC_URL == null) {
            MYSQL.start();
        }
    }

    @AfterAll
    static void stopContainer() {
        if (EXTERNAL_JDBC_URL == null && MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Test
    void updateSwapsCandidateOrderThenRouteFollowsNewPriorityAndDeleteLastRejected() {
        try (ConfigurableApplicationContext context = applicationContext()) {
            BuyerCommandService buyerService = context.getBean(BuyerCommandService.class);
            ProductCatalogCommandService catalogService = context.getBean(ProductCatalogCommandService.class);
            RoutingPolicyPublicationService publication =
                    context.getBean(RoutingPolicyPublicationService.class);
            RoutingRuleAdminCommandService commandService =
                    context.getBean(RoutingRuleAdminCommandService.class);
            RoutingRuleAdminQueryService queryService =
                    context.getBean(RoutingRuleAdminQueryService.class);
            SupplierRoutingApplicationService routing =
                    context.getBean(SupplierRoutingApplicationService.class);
            SupplierRoutingPolicyVersionMapper versionMapper =
                    context.getBean(SupplierRoutingPolicyVersionMapper.class);
            SupplyChainDatabaseClockAdapter clock = new SupplyChainDatabaseClockAdapter(context);
            BuyerMapper buyerMapper = context.getBean(BuyerMapper.class);
            BuyerProjectMapper projectMapper = context.getBean(BuyerProjectMapper.class);
            PlatformSkuMapper skuMapper = context.getBean(PlatformSkuMapper.class);
            SupplierMapper supplierMapper = context.getBean(SupplierMapper.class);
            CredentialSlotMapper credentialMapper = context.getBean(CredentialSlotMapper.class);
            SupplierConnectorMapper connectorMapper = context.getBean(SupplierConnectorMapper.class);
            SupplierConnectorVersionMapper connectorVersionMapper =
                    context.getBean(SupplierConnectorVersionMapper.class);
            SupplierConnectorCapabilityMapper capabilityMapper =
                    context.getBean(SupplierConnectorCapabilityMapper.class);
            InventorySourceMapper inventoryMapper = context.getBean(InventorySourceMapper.class);
            SupplierOfferMapper offerMapper = context.getBean(SupplierOfferMapper.class);
            SupplierOfferVersionMapper offerVersionMapper =
                    context.getBean(SupplierOfferVersionMapper.class);

            LocalDateTime seedNow = clock.now().withNano(0);
            seedBuyerAndSku(buyerService, catalogService, seedNow);
            BuyerDO buyer = buyerMapper.selectByBuyerCode(BUYER_CODE);
            BuyerProjectDO project = BuyerProjectDO.builder()
                    .projectCode(PROJECT_CODE).projectName("写测路由项目").buyerId(buyer.getId())
                    .catalogMode("MANAGED").settlementPartyType("DISTRIBUTOR")
                    .status((short) 10).version(0L).createdBy(1L).createdAt(seedNow)
                    .updatedBy(1L).updatedAt(seedNow).build();
            projectMapper.insert(project);
            PlatformSkuDO sku200 = skuMapper.selectByCode(SKU_200);
            // 路由写测使用既存 ACTIVE 目录，不测试草稿首次合作上架流程。
            sku200.setStatus(CatalogEntityStatus.ACTIVE.getCode());
            skuMapper.updateById(sku200);
            PlatformSkuDO otherSku = skuMapper.selectByCode(SKU_OTHER);
            otherSku.setStatus(CatalogEntityStatus.ACTIVE.getCode());
            skuMapper.updateById(otherSku);
            var buyerProductMapper = context.getBean(
                    com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerProductMapper.class);
            var listingMapper = context.getBean(
                    com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.ProjectListingMapper.class);
            for (PlatformSkuDO selected : List.of(sku200, otherSku)) {
                var product = com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.BuyerProductDO.builder()
                        .buyerProductCode("BP_WRITE_" + selected.getSkuCode()).buyerId(buyer.getId())
                        .platformSkuId(selected.getId()).status((short) 10).version(0L)
                        .createdBy(1L).createdAt(seedNow).updatedBy(1L).updatedAt(seedNow).build();
                buyerProductMapper.insert(product);
                listingMapper.insert(com.aifuli.module.supplychain.tradecore.buyer.dal.dataobject.ProjectListingDO.builder()
                        .listingCode("PL_WRITE_" + selected.getSkuCode()).projectId(project.getId())
                        .buyerProductId(product.getId()).status((short) 10).version(0L)
                        .createdBy(1L).createdAt(seedNow).updatedBy(1L).updatedAt(seedNow).build());
            }
            // 双候选同价（500 分）且无评分：三策略打平，候选优先级裁决。
            createOfferFixture(SUPPLIER_A, "奇那梦写测", 500L, sku200, seedNow,
                    supplierMapper, credentialMapper, connectorMapper, connectorVersionMapper,
                    capabilityMapper, inventoryMapper, offerMapper, offerVersionMapper);
            createOfferFixture(SUPPLIER_B, "后备写测", 500L, sku200, seedNow,
                    supplierMapper, credentialMapper, connectorMapper, connectorVersionMapper,
                    capabilityMapper, inventoryMapper, offerMapper, offerVersionMapper);

            // 044 预置引导策略已带开放区间生效版本（GLOBAL_DEFAULT），写测夹具接续其后继发布
            // 首组业务规则（版本 2）：与管理端真实首笔操作同路径，避免与预置版本区间重叠。
            SupplierRoutingPolicyMapper policyMapper = context.getBean(SupplierRoutingPolicyMapper.class);
            SupplierRoutingPolicyDO presetPolicy = policyMapper.selectByCode(POLICY_CODE);
            assertThat(presetPolicy).isNotNull();
            SupplierRoutingPolicyVersionDO presetVersion = versionMapper
                    .selectEffective(presetPolicy.getId(), seedNow).getFirst();
            RoutingPolicyPublicationService.SuccessorPublishResult published =
                    publication.publishSuccessorStandardProductRules(
                            new RoutingPolicyPublicationService.SuccessorPublishCommand(
                                    POLICY_CODE, POLICY_NAME, 1L, "trace-write-seed",
                                    List.of(disabledRule(RULE_1, "写测规则一"),
                                            enabledRule(RULE_2, "写测规则二"), defaultRule()),
                                    presetVersion.getId(), presetVersion.getVersion(), seedNow,
                                    40, 30, 30));
            assertThat(published.versionNo()).isEqualTo(2);
            Long firstVersionId = published.policyVersionId();

            var jdbc = new org.springframework.jdbc.core.JdbcTemplate(
                    context.getBean("supplyChainDataSource", javax.sql.DataSource.class));
            // 历史空编辑人必须如实继承，不能因后继复制变成本次操作人。
            jdbc.update("UPDATE sc_std_routing_rule SET created_by=NULL,updated_by=NULL,created_at=?,updated_at=? WHERE policy_version_id=? AND rule_code=?",
                    seedNow.minusDays(2), seedNow.minusDays(1), firstVersionId, RULE_1);
            Map<String, Object> untouchedMetadata = jdbc.queryForMap(
                    "SELECT created_by,created_at,updated_by,updated_at FROM sc_std_routing_rule WHERE policy_version_id=? AND rule_code=?",
                    firstVersionId, RULE_1);
            Map<String, Object> editedMetadata = jdbc.queryForMap(
                    "SELECT created_by,created_at,updated_by,updated_at FROM sc_std_routing_rule WHERE policy_version_id=? AND rule_code=?",
                    firstVersionId, RULE_2);
            RoutingRuleView before = queryService.get(RULE_2);
            assertThat(before.supplierCodes()).containsExactly(SUPPLIER_A, SUPPLIER_B);

            RoutingInput routeInput = new RoutingInput(buyer.getId(), project.getId(), sku200.getId(),
                    "DIRECT_RECHARGE", 1L, clock.now(), Map.of(), null, 19_800L);
            SupplierRoutingApplicationService.RoutingSnapshot beforeRoute = routing.route(routeInput);
            assertThat(beforeRoute.decision().selectedCandidate().supplierCode()).isEqualTo(SUPPLIER_A);
            assertThat(beforeRoute.decision().reasonCode())
                    .isEqualTo("SELECTED_BY_STRATEGY_STABLE_PRICE_COMPOSITE");

            LocalDateTime beforeUpdate = clock.now();
            NormalizedRulePatch swapPatch = new NormalizedRulePatch(
                    RULE_2, "写测规则二", RoutingRuleRouteMode.AUTO, RoutingRuleStatus.ENABLED,
                    RoutingRuleScopeMode.SPECIFIED, List.of(BUYER_CODE),
                    RoutingRuleScopeMode.SPECIFIED, List.of(PROJECT_CODE),
                    RoutingRuleScopeMode.SPECIFIED, List.of(PRODUCT_TYPE_CODE),
                    RoutingRuleScopeMode.SPECIFIED, List.of(SUPPLIER_B, SUPPLIER_A),
                    null,
                    List.of(RoutingRuleStrategy.STABLE, RoutingRuleStrategy.PRICE,
                            RoutingRuleStrategy.COMPOSITE),
                    new WeightInput(40, 30, 30), null, List.of(SKU_200));
            RoutingRuleView updatedView = commandService.update(RULE_2, swapPatch, OPERATOR_ID);
            assertThat(updatedView.ruleCode()).isEqualTo(RULE_2);
            assertThat(updatedView.supplierCodes()).containsExactly(SUPPLIER_B, SUPPLIER_A);
            assertThat(updatedView.skuCodes()).containsExactly(SKU_200);
            assertThat(queryService.get(RULE_1).skuCodes()).containsExactly(SKU_OTHER);
            assertThat(jdbc.queryForMap(
                    "SELECT created_by,created_at,updated_by,updated_at FROM sc_std_routing_rule WHERE policy_version_id=? AND rule_code=?",
                    updatedView.policyVersionId(), RULE_1)).isEqualTo(untouchedMetadata);
            Map<String, Object> changedMetadata = jdbc.queryForMap(
                    "SELECT created_by,created_at,updated_by,updated_at FROM sc_std_routing_rule WHERE policy_version_id=? AND rule_code=?",
                    updatedView.policyVersionId(), RULE_2);
            assertThat(changedMetadata).containsEntry("created_by", editedMetadata.get("created_by"))
                    .containsEntry("created_at", editedMetadata.get("created_at"))
                    .containsEntry("updated_by", OPERATOR_ID);
            assertThat(queryService.get(RULE_1).updater()).isNull();

            LocalDateTime afterUpdateAt = clock.now();
            SupplierRoutingPolicyVersionDO closed = versionMapper.selectById(firstVersionId);
            assertThat(closed.getValidTo()).isNotNull();
            assertThat(closed.getValidTo()).isAfterOrEqualTo(beforeUpdate.withNano(0));
            assertThat(closed.getValidTo()).isBeforeOrEqualTo(afterUpdateAt);

            List<SupplierRoutingPolicyVersionDO> effective =
                    versionMapper.selectEffective(presetPolicy.getId(), afterUpdateAt);
            assertThat(effective).hasSize(1);
            assertThat(effective.getFirst().getId()).isNotEqualTo(firstVersionId);
            // 预置版本 1 → 夹具后继版本 2 → 管理端补丁版本 3
            assertThat(effective.getFirst().getVersionNo()).isEqualTo(3);
            assertThat(effective.getFirst().getValidFrom()).isEqualTo(closed.getValidTo());

            SupplierRoutingApplicationService.RoutingSnapshot afterRoute = routing.route(
                    new RoutingInput(buyer.getId(), project.getId(), sku200.getId(), "DIRECT_RECHARGE",
                            1L, afterUpdateAt, Map.of(), null, 19_800L));
            assertThat(afterRoute.policyVersionId()).isEqualTo(effective.getFirst().getId());
            assertThat(afterRoute.decision().selected()).isTrue();
            assertThat(afterRoute.decision().selectedCandidate())
                    .extracting(RoutingCandidate::supplierCode)
                    .isEqualTo(SUPPLIER_B);
            assertThat(afterRoute.decision().orderedCandidates())
                    .extracting(RoutingCandidate::supplierCode)
                    .containsExactly(SUPPLIER_B, SUPPLIER_A);
            assertThat(afterRoute.decision().reasonCode())
                    .isEqualTo("SELECTED_BY_STRATEGY_STABLE_PRICE_COMPOSITE");

            NormalizedRulePatch weightOnly = new NormalizedRulePatch(
                    RULE_2, swapPatch.name(), swapPatch.routeMode(), swapPatch.status(),
                    swapPatch.distributorMode(), swapPatch.distributorCodes(),
                    swapPatch.projectMode(), swapPatch.projectCodes(),
                    swapPatch.productTypeMode(), swapPatch.productTypeCodes(),
                    swapPatch.supplierMode(), swapPatch.orderedSupplierCodes(), null,
                    swapPatch.strategies(), new WeightInput(60, 20, 20), null, swapPatch.skuCodes());
            RoutingRuleView weightChanged = commandService.update(RULE_2, weightOnly, OPERATOR_ID + 1);
            assertThat(weightChanged.weights().stability()).isEqualTo(60);
            assertThat(jdbc.queryForMap(
                    "SELECT created_by,created_at,updated_by,updated_at FROM sc_std_routing_rule WHERE policy_version_id=? AND rule_code=?",
                    weightChanged.policyVersionId(), RULE_2)).isEqualTo(changedMetadata);

            NormalizedRulePatch sparseWeightOnly = new NormalizedRulePatch(
                    RULE_1, "写测规则一", swapPatch.routeMode(), RoutingRuleStatus.DISABLED,
                    swapPatch.distributorMode(), swapPatch.distributorCodes(),
                    swapPatch.projectMode(), swapPatch.projectCodes(),
                    swapPatch.productTypeMode(), swapPatch.productTypeCodes(),
                    swapPatch.supplierMode(), List.of(SUPPLIER_A, SUPPLIER_B), null,
                    swapPatch.strategies(), weightOnly.weights(), null, List.of(SKU_OTHER));
            var sparseUnchanged = commandService.update(RULE_1, sparseWeightOnly, OPERATOR_ID + 1);
            assertThat(jdbc.queryForMap(
                    "SELECT created_by,created_at,updated_by,updated_at FROM sc_std_routing_rule WHERE policy_version_id=? AND rule_code=?",
                    sparseUnchanged.policyVersionId(), RULE_1)).isEqualTo(untouchedMetadata);
            assertThat(jdbc.queryForList("SELECT c.candidate_priority FROM sc_std_routing_candidate c "
                            + "JOIN sc_std_routing_rule r ON r.id=c.rule_id WHERE r.policy_version_id=? AND r.rule_code=? ORDER BY c.candidate_priority",
                    Integer.class, sparseUnchanged.policyVersionId(), RULE_1)).containsExactly(0, 10);

            // 新增配置从当前已发布规则读取共享权重，提交同值不回退旧默认40/30/30。
            var initializedWeights = queryService.get("GLOBAL_DEFAULT").weights();
            NormalizedRulePatch initializedNew = new NormalizedRulePatch(
                    null, "继承当前权重的新规则", swapPatch.routeMode(), RoutingRuleStatus.DISABLED,
                    swapPatch.distributorMode(), swapPatch.distributorCodes(),
                    swapPatch.projectMode(), swapPatch.projectCodes(),
                    swapPatch.productTypeMode(), swapPatch.productTypeCodes(),
                    swapPatch.supplierMode(), swapPatch.orderedSupplierCodes(), null,
                    swapPatch.strategies(), new WeightInput(initializedWeights.stability(),
                            initializedWeights.price(), initializedWeights.timeliness()), null, List.of(SKU_OTHER));
            var initializedView = commandService.create(initializedNew, OPERATOR_ID);
            assertThat(initializedView.weights()).isEqualTo(new RoutingRuleAdminQueryService.WeightView(60, 20, 20));
            commandService.delete(initializedView.ruleCode(), OPERATOR_ID);

            Long rollbackVersionId = queryService.get(RULE_2).policyVersionId();
            Long versionsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_routing_policy_version", Long.class);
            Long eventsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event", Long.class);
            jdbc.execute("CREATE TRIGGER t5_reject_outbox BEFORE INSERT ON sc_outbox_event "
                    + "FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='T5_OUTBOX_FAILURE'");
            try {
                assertThatThrownBy(() -> commandService.update(RULE_2, swapPatch, OPERATOR_ID + 2))
                        .hasStackTraceContaining("T5_OUTBOX_FAILURE");
            } finally {
                jdbc.execute("DROP TRIGGER t5_reject_outbox");
            }
            assertThat(queryService.get(RULE_2).policyVersionId()).isEqualTo(rollbackVersionId);
            assertThat(queryService.get(RULE_2).weights()).isEqualTo(initializedView.weights());
            assertThat(versionMapper.selectById(rollbackVersionId).getValidTo()).isNull();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_routing_policy_version", Long.class))
                    .isEqualTo(versionsBefore);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event", Long.class)).isEqualTo(eventsBefore);

            // 同规则的下架项可保留；复制到另一规则不得冒用保留资格。
            otherSku.setStatus(CatalogEntityStatus.INACTIVE.getCode());
            skuMapper.updateById(otherSku);
            NormalizedRulePatch retainedPatch = new NormalizedRulePatch(
                    RULE_1, "写测规则一改名", RoutingRuleRouteMode.AUTO, RoutingRuleStatus.DISABLED,
                    swapPatch.distributorMode(), swapPatch.distributorCodes(),
                    swapPatch.projectMode(), swapPatch.projectCodes(),
                    swapPatch.productTypeMode(), swapPatch.productTypeCodes(),
                    swapPatch.supplierMode(), swapPatch.orderedSupplierCodes(), null,
                    swapPatch.strategies(), swapPatch.weights(), null, List.of(SKU_OTHER));
            commandService.update(RULE_1, retainedPatch, OPERATOR_ID);
            assertThat(queryService.get(RULE_1).skuCodes()).containsExactly(SKU_OTHER);
            assertThat(queryService.get(RULE_2).skuCodes()).containsExactly(SKU_200);
            Long stableVersionId = queryService.get(RULE_2).policyVersionId();
            Long outboxBefore = jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE event_type = ?",
                    Long.class, "ROUTING_POLICY_PUBLISHED");
            for (String invalidCode : List.of(SKU_OTHER, "MISSING_SKU")) {
                NormalizedRulePatch copiedPatch = new NormalizedRulePatch(
                        RULE_2, swapPatch.name(), swapPatch.routeMode(), swapPatch.status(),
                        swapPatch.distributorMode(), swapPatch.distributorCodes(),
                        swapPatch.projectMode(), swapPatch.projectCodes(),
                        swapPatch.productTypeMode(), swapPatch.productTypeCodes(),
                        swapPatch.supplierMode(), swapPatch.orderedSupplierCodes(), null,
                        swapPatch.strategies(), swapPatch.weights(), null, List.of(invalidCode));
                assertThatThrownBy(() -> commandService.update(RULE_2, copiedPatch, OPERATOR_ID))
                        .isInstanceOf(ServiceException.class).hasMessageContaining(invalidCode)
                        .extracting(ex -> ((ServiceException) ex).getCode())
                        .isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ROUTING_RULE_PRODUCT_INVALID.getCode());
                assertThat(queryService.get(RULE_2).policyVersionId()).isEqualTo(stableVersionId);
                assertThat(queryService.get(RULE_2).skuCodes()).containsExactly(SKU_200);
                assertThat(versionMapper.selectById(stableVersionId).getValidTo()).isNull();
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event WHERE event_type = ?",
                        Long.class, "ROUTING_POLICY_PUBLISHED")).isEqualTo(outboxBefore);
            }

            commandService.delete(RULE_1, OPERATOR_ID);
            assertThatThrownBy(() -> queryService.get(RULE_1))
                    .isInstanceOf(ServiceException.class);
            assertThat(queryService.get(RULE_2).ruleCode()).isEqualTo(RULE_2);

            // 默认规则始终保留，不能经删除或状态入口破坏兜底。
            assertThatThrownBy(() -> commandService.delete("GLOBAL_DEFAULT", OPERATOR_ID))
                    .isInstanceOf(ServiceException.class)
                    .extracting(ex -> ((ServiceException) ex).getCode())
                    .isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ROUTING_RULE_PROTECTED.getCode());
            assertThatThrownBy(() -> commandService.changeStatus("GLOBAL_DEFAULT", RoutingRuleStatus.DISABLED, OPERATOR_ID))
                    .isInstanceOf(ServiceException.class)
                    .extracting(ex -> ((ServiceException) ex).getCode())
                    .isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ROUTING_RULE_PROTECTED.getCode());

            String otherBuyerCode = buyerService.createBuyer(new BuyerCommandService.CreateBuyerCommand(
                    null, "异属路由分销商", "异属路由分销商", null, null,
                    "AIFULI_MALL", "tenant-routing-write-other", seedNow.minusMinutes(1), 1L));
            // 直调草稿发布路径也须校验项目归属，不能只依赖管理端请求校验。
            assertThatThrownBy(() -> publication.createDraft(
                    new RoutingPolicyPublicationService.CreateDraftCommand(
                            POLICY_CODE, POLICY_NAME, "项目归属不符草稿", clock.now().plusMinutes(1), null,
                            List.of(projectAllSuppliersRule("RR_WRONG_PROJECT", otherBuyerCode), defaultRule()),
                            OPERATOR_ID, 40, 30, 30)))
                    .isInstanceOf(ServiceException.class)
                    .extracting(ex -> ((ServiceException) ex).getCode())
                    .isEqualTo(ROUTING_RULE_PROJECT_BUYER_MISMATCH.getCode());

            NormalizedRulePatch projectPatch = new NormalizedRulePatch(
                    null, "项目通用供给路由", RoutingRuleRouteMode.AUTO, RoutingRuleStatus.ENABLED,
                    RoutingRuleScopeMode.SPECIFIED, List.of(BUYER_CODE),
                    RoutingRuleScopeMode.SPECIFIED, List.of(PROJECT_CODE),
                    RoutingRuleScopeMode.ALL, List.of(), RoutingRuleScopeMode.ALL, List.of(),
                    null, List.of(RoutingRuleStrategy.STABLE, RoutingRuleStrategy.PRICE,
                            RoutingRuleStrategy.COMPOSITE), new WeightInput(40, 30, 30), null, List.of(SKU_200));
            RoutingRuleView projectView = commandService.create(projectPatch, OPERATOR_ID);
            assertThat(projectView.supplierMode()).isEqualTo(RoutingRuleScopeMode.ALL);
            assertThat(projectView.supplierCodes()).isEmpty();
            commandService.changeStatus(RULE_2, RoutingRuleStatus.DISABLED, OPERATOR_ID);
            assertThat(queryService.get(RULE_2).skuCodes()).containsExactly(SKU_200);
            assertThat(queryService.get(projectView.ruleCode()).skuCodes()).containsExactly(SKU_200);

            SupplierRoutingApplicationService.RoutingSnapshot projectRoute = routing.route(
                    new RoutingInput(buyer.getId(), project.getId(), sku200.getId(), "DIRECT_RECHARGE",
                            1L, clock.now(), Map.of(), null, 19_800L));
            assertThat(projectRoute.decision().selected()).isTrue();
            assertThat(projectRoute.decision().orderedCandidates())
                    .extracting(RoutingCandidate::supplierCode)
                    .containsExactlyInAnyOrder(SUPPLIER_A, SUPPLIER_B);
        }
    }

    /** 分销商+项目通用层：AUTO+ALL 不持久化候选，按订单 SKU 有效报价动态解析。 */
    private static RoutingPolicyPublicationService.RuleDraft projectAllSuppliersRule(
            String ruleCode, String buyerCode) {
        return new RoutingPolicyPublicationService.RuleDraft(
                ruleCode, "项目通用规则", "AUTO", null,
                "SPECIFIED", List.of(buyerCode), "SPECIFIED", List.of(PROJECT_CODE),
                "ALL", List.of(), "ALL", List.of(), "SPECIFIED", List.of(SKU_200), null,
                "STABLE", "PRICE", "COMPOSITE", 100, (short) 10, false, List.of());
    }

    /** 停用规则：不参与匹配与启用集范围唯一性校验，仅验证可被删除。 */
    private static RoutingPolicyPublicationService.RuleDraft disabledRule(
            String ruleCode, String ruleName) {
        return new RoutingPolicyPublicationService.RuleDraft(
                ruleCode, ruleName, "AUTO", null,
                "SPECIFIED", List.of(BUYER_CODE),
                "SPECIFIED", List.of(PROJECT_CODE),
                "SPECIFIED", List.of(PRODUCT_TYPE_CODE),
                "SPECIFIED", List.of(SUPPLIER_A, SUPPLIER_B),
                "SPECIFIED", List.of(SKU_OTHER),
                null, "STABLE", "PRICE", "COMPOSITE",
                5, (short) 20, false,
                List.of(candidate(SUPPLIER_A, 0), candidate(SUPPLIER_B, 10)));
    }

    /** 启用规则：四维组合，AUTO+SPECIFIED 双候选。 */
    private static RoutingPolicyPublicationService.RuleDraft enabledRule(
            String ruleCode, String ruleName) {
        return new RoutingPolicyPublicationService.RuleDraft(
                ruleCode, ruleName, "AUTO", null,
                "SPECIFIED", List.of(BUYER_CODE),
                "SPECIFIED", List.of(PROJECT_CODE),
                "SPECIFIED", List.of(PRODUCT_TYPE_CODE),
                "SPECIFIED", List.of(SUPPLIER_A, SUPPLIER_B),
                "SPECIFIED", List.of(SKU_200),
                null, "STABLE", "PRICE", "COMPOSITE",
                10, (short) 10, false,
                List.of(candidate(SUPPLIER_A, 0), candidate(SUPPLIER_B, 1)));
    }

    private static RoutingPolicyPublicationService.RuleDraft defaultRule() {
        return new RoutingPolicyPublicationService.RuleDraft("GLOBAL_DEFAULT", "全局默认规则", "AUTO", null,
                "ALL", List.of(), "ALL", List.of(), "ALL", List.of(), "ALL", List.of(),
                "ALL", List.of(), null, "STABLE", "PRICE", "COMPOSITE", 9999, (short) 10, true, List.of());
    }

    private static void seedBuyerAndSku(
            BuyerCommandService buyerService, ProductCatalogCommandService catalog, LocalDateTime now) {
        buyerService.createBuyer(new BuyerCommandService.CreateBuyerCommand(
                null, "吾盛写测", "吾盛写测", null, null,
                "AIFULI_MALL", "tenant-routing-write", now.minusMinutes(1), 1L));
        catalog.createBrand(new ProductCatalogCommandService.CreateBrandCommand(
                "BRD_001", "写测路由品牌", null, null, 0, 1L));
        catalog.changeBrandStatus("BRD_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createCategory(new ProductCatalogCommandService.CreateCategoryCommand(
                "CAT_001", "写测直充", null, 0, 1L));
        catalog.changeCategoryStatus("CAT_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createSpu(new ProductCatalogCommandService.CreateSpuCommand(
                "SPU_001", "BRD_001", "CAT_001",
                "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD",
                "写测话费直充", null, null, "中台受理后不可自动退款或撤销", 1L));
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(
                SKU_200, "SPU_001", "写测话费直充 200 元",
                "DIRECT_RECHARGE", 20_000L, "CNY", 1L));
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(
                SKU_OTHER, "SPU_001", "写测话费直充 100 元",
                "DIRECT_RECHARGE", 10_000L, "CNY", 1L));
    }

    private static void createOfferFixture(
            String supplierCode, String supplierName, long price, PlatformSkuDO sku, LocalDateTime now,
            SupplierMapper supplierMapper, CredentialSlotMapper credentialMapper,
            SupplierConnectorMapper connectorMapper, SupplierConnectorVersionMapper connectorVersionMapper,
            SupplierConnectorCapabilityMapper capabilityMapper,
            InventorySourceMapper inventoryMapper, SupplierOfferMapper offerMapper,
            SupplierOfferVersionMapper offerVersionMapper) {
        SupplierDO supplier = SupplierDO.builder()
                .supplierCode(supplierCode).supplierName(supplierName).shortName(supplierName)
                .supplierType("STANDARD_SUPPLIER").status(SupplierStatus.ACTIVE.getCode()).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        supplierMapper.insert(supplier);
        CredentialSlotDO credential = CredentialSlotDO.builder()
                .slotNo("CRD_WRITE_" + supplierCode).providerType("ENV")
                .secretRef("env:WRITE_" + supplierCode).maskedHint("fixture-****")
                .activeSecretVersion("v1").status((short) 10).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        credentialMapper.insert(credential);
        SupplierConnectorDO connector = SupplierConnectorDO.builder()
                .connectorNo("CON_WRITE_" + supplierCode).supplierId(supplier.getId())
                .connectorCode("PRIMARY").adapterType("QNM_GAME_ORDER_V1")
                .status((short) 10).version(0L).createdBy(1L).createdAt(now)
                .updatedBy(1L).updatedAt(now).build();
        connectorMapper.insert(connector);
        SupplierConnectorVersionDO connectorVersion = SupplierConnectorVersionDO.builder()
                .connectorId(connector.getId()).versionNo(1).baseUrl("https://fixture.invalid")
                .merchantAccount("fixture").credentialSlotId(credential.getId()).protocolVersion("V1")
                .callbackPath("/fixture/callback").connectTimeoutMs(1_000).readTimeoutMs(3_000)
                .rateLimit(10).concurrencyLimit(2).adapterConfigSchemaVersion(1)
                .adapterConfigJson("{}").validationStatus((short) 10).validatedAt(now)
                .validationExpiresAt(now.plusDays(1)).publishedAt(now).configDigest(new byte[32])
                .status(ConnectorVersionStatus.PUBLISHED.getCode()).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        connectorVersionMapper.insert(connectorVersion);
        // 共享结构有效性守卫要求主能力及执行画像所需查询/回调能力启用（生命周期设计 §3.2）。
        for (String capabilityCode : List.of("CREATE_RECHARGE", "QUERY_ORDER", "RECEIVE_CALLBACK")) {
            capabilityMapper.insert(SupplierConnectorCapabilityDO.builder()
                    .connectorVersionId(connectorVersion.getId()).capabilityCode(capabilityCode)
                    .enabled((short) 1).metadataVersion(1).createdAt(now).build());
        }
        connector.setCurrentVersionId(connectorVersion.getId());
        connector.setUpdatedAt(now);
        assertThat(connectorMapper.updateById(connector)).isEqualTo(1);

        InventorySourceDO inventory = InventorySourceDO.builder()
                .sourceNo("INV_WRITE_" + supplierCode).supplierId(supplier.getId())
                .platformSkuId(sku.getId()).sourceType("REMOTE_ON_DEMAND")
                .externalSourceCode("REMOTE_" + supplierCode).ownerType("SUPPLIER")
                .status(InventorySourceStatus.ACTIVE.getCode()).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        inventoryMapper.insert(inventory);
        SupplierOfferDO offer = SupplierOfferDO.builder()
                .offerNo("OFR_WRITE_" + supplierCode).offerCode("TELCO_WRITE")
                .supplierId(supplier.getId()).platformSkuId(sku.getId())
                .status(OfferStatus.PUBLISHED.getCode()).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        offerMapper.insert(offer);
        SupplierOfferVersionDO offerVersion = SupplierOfferVersionDO.builder()
                .offerId(offer.getId()).versionNo(1).externalSkuCode("EXT-" + offer.getId())
                .supplierSettlementUnitPrice(price).currency("CNY")
                .connectorVersionId(connectorVersion.getId()).inventorySourceId(inventory.getId())
                .minQuantity(1L).maxQuantity(1L).quantityStep(1L)
                .primaryCapabilityCode("CREATE_RECHARGE").completionMode("QUERY_OR_CALLBACK")
                .createIdempotencyMode("DEDUP_ONLY").unknownResultPolicy("QUERY_ORDER")
                .partialDeliveryMode("FORBIDDEN").resultMultiplicity("NONE")
                .fulfillmentConfigSchemaVersion(1).fulfillmentConfigJson("{}")
                .validFrom(now.minusHours(1)).publishReason("write routing fixture")
                .publishedBy(1L).publishedAt(now).createdAt(now).build();
        offerVersionMapper.insert(offerVersion);
        offer.setCurrentVersionId(offerVersion.getId());
        offer.setUpdatedAt(now);
        assertThat(offerMapper.updateById(offer)).isEqualTo(1);
    }

    private static RoutingPolicyPublicationService.CandidateDraft candidate(
            String supplierCode, int candidatePriority) {
        return new RoutingPolicyPublicationService.CandidateDraft(
                supplierCode, candidatePriority, "UNSUPPORTED", null,
                "UNSUPPORTED", null, "UNSUPPORTED", null);
    }

    /** 便捷封装数据库时钟，避免正文反复 getBean。 */
    private static final class SupplyChainDatabaseClockAdapter {
        private final com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock delegate;

        SupplyChainDatabaseClockAdapter(ConfigurableApplicationContext context) {
            this.delegate = context.getBean(
                    com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock.class);
        }

        LocalDateTime now() {
            return delegate.now();
        }
    }

    private ConfigurableApplicationContext applicationContext() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("aifuli.supply-chain.enabled", true);
properties.put("aifuli.supply-chain.connector.allowed-adapter-types", "QNM_GAME_ORDER_V1");
        properties.put("aifuli.supply-chain.datasource.url", jdbcUrl());
        properties.put("aifuli.supply-chain.datasource.username", username());
        properties.put("aifuli.supply-chain.datasource.password", password());
        properties.put("aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver");
        return new SpringApplicationBuilder(TestConfiguration.class)
                .web(WebApplicationType.NONE).properties(properties).run();
    }

    private static String jdbcUrl() {
        return EXTERNAL_JDBC_URL != null ? EXTERNAL_JDBC_URL : MYSQL.getJdbcUrl();
    }

    private static String username() {
        return EXTERNAL_JDBC_URL != null
                ? System.getProperty("supply-chain.test.jdbc-username", "root") : MYSQL.getUsername();
    }

    private static String password() {
        return EXTERNAL_JDBC_URL != null
                ? System.getProperty("supply-chain.test.jdbc-password", "") : MYSQL.getPassword();
    }

    @Configuration(proxyBeanMethods = false)
    @Import({SupplyChainDataSourceConfiguration.class, UlidGenerator.class, BusinessNoGenerator.class,
            OutboxEventRepository.class, BuyerCommandService.class, ProductCatalogCommandService.class,
            com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogQueryService.class,
            ProductCenterTestConfiguration.class,
            RoutingPolicyPublicationService.class, SupplierRoutingApplicationService.class,
            RoutingRuleAdminQueryService.class, RoutingRuleAdminCommandService.class})
    static class TestConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper().findAndRegisterModules();
        }
    }
}
