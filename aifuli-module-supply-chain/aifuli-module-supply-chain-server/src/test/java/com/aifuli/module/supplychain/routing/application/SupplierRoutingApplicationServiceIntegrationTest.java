package com.aifuli.module.supplychain.routing.application;

import com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus;
import com.aifuli.module.supplychain.border.order.dal.mysql.SupplyChainOrderMapper;
import com.aifuli.module.supplychain.border.order.domain.BOrderFulfillmentStatus;
import com.aifuli.module.supplychain.tradecore.catalog.application.CurrentSupplyEligibilityReader;
import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.UlidGenerator;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import com.aifuli.module.supplychain.routing.domain.RoutingCandidate;
import com.aifuli.module.supplychain.routing.domain.RoutingInput;
import com.aifuli.module.supplychain.routing.domain.RoutingSortConfig;
import com.aifuli.module.supplychain.routing.domain.RoutingStrategy;
import com.aifuli.module.supplychain.routing.domain.SupplierRoutingEngine;
import com.aifuli.module.supplychain.testsupport.ProductCenterTestConfiguration;
import com.aifuli.module.supplychain.testsupport.RoutingPolicyPresetFixture;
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
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDeliveryRegionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.CredentialSlotMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.InventorySourceMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierDeliveryRegionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierDailyQuotaAdminService;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实 MySQL 验证 PRD 四级范围模型的策略发布与确定性路由：
 * 稳定优先策略选中高价高评分供应商、健康事实降级到后备、offer 版本替换后快照切换、
 * 版本区间重叠拒绝与按业务时间连续生效。
 * 设计见 {@code docs/superpowers/specs/2026-09-23-order-frontend-alignment-and-routing-prd-model-design.md#54 与 #55}。
 */
class SupplierRoutingApplicationServiceIntegrationTest {

    private static final String PROJECT_CODE = "ROUTE_PROJECT";
    private static final String PRODUCT_TYPE_CODE = "EQUITY_PRODUCT";

    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain")
            .withUsername("supply_chain")
            .withPassword("supply_chain");

    private static final String EXTERNAL_JDBC_URL = System.getProperty("supply-chain.test.jdbc-url");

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
    void publishesExactPolicyAndRoutesByStablePriorityWithoutDynamicScoring() {
        try (ConfigurableApplicationContext context = applicationContext()) {
            BuyerCommandService buyerService = context.getBean(BuyerCommandService.class);
            ProductCatalogCommandService catalogService = context.getBean(ProductCatalogCommandService.class);
            RoutingPolicyPublicationService publication =
                    context.getBean(RoutingPolicyPublicationService.class);
            SupplierRoutingApplicationService routing =
                    context.getBean(SupplierRoutingApplicationService.class);
            BuyerMapper buyerMapper = context.getBean(BuyerMapper.class);
            BuyerProjectMapper projectMapper = context.getBean(BuyerProjectMapper.class);
            PlatformSkuMapper skuMapper = context.getBean(PlatformSkuMapper.class);
            SupplierMapper supplierMapper = context.getBean(SupplierMapper.class);
            SupplierDeliveryRegionMapper regionMapper = context.getBean(SupplierDeliveryRegionMapper.class);
            SupplierDailyQuotaAdminService quotaAdmin = context.getBean(SupplierDailyQuotaAdminService.class);
            CredentialSlotMapper credentialMapper = context.getBean(CredentialSlotMapper.class);
            SupplierConnectorMapper connectorMapper = context.getBean(SupplierConnectorMapper.class);
            SupplierConnectorVersionMapper connectorVersionMapper =
                    context.getBean(SupplierConnectorVersionMapper.class);
            InventorySourceMapper inventoryMapper = context.getBean(InventorySourceMapper.class);
            SupplierOfferMapper offerMapper = context.getBean(SupplierOfferMapper.class);
            SupplierOfferVersionMapper offerVersionMapper = context.getBean(SupplierOfferVersionMapper.class);
            com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityMapper capabilityMapper =
                    context.getBean(com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityMapper.class);
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(
                    "supplyChainDataSource", javax.sql.DataSource.class));

            LocalDateTime now = jdbc.queryForObject("SELECT NOW(3)", LocalDateTime.class);
            createBuyerAndSku(buyerService, catalogService, now);
            // 准备既存已上架 SKU，不借人工接口绕过首次合作规则；本类只验证路由。
            jdbc.update("UPDATE sc_platform_sku SET status=10 WHERE sku_code='SKU_001_100'");
            BuyerDO buyer = buyerMapper.selectByBuyerCode("BYR_001");
            BuyerProjectDO project = BuyerProjectDO.builder()
                    .projectCode(PROJECT_CODE).projectName("路由测试项目").buyerId(buyer.getId())
                    .catalogMode("MANAGED").settlementPartyType("DISTRIBUTOR")
                    .status((short) 10).version(0L).createdBy(1L).createdAt(now)
                    .updatedBy(1L).updatedAt(now).build();
            projectMapper.insert(project);
            PlatformSkuDO sku = skuMapper.selectByCode("SKU_001_100");
            OfferFixture qnm = createOfferFixture("QINAMENG", "奇那梦", 900L, 90, 80, sku, now,
                    supplierMapper, credentialMapper, connectorMapper, connectorVersionMapper,
                    inventoryMapper, offerMapper, offerVersionMapper, capabilityMapper);
            OfferFixture zeta = createOfferFixture("ZETA", "后备供应商", 100L, 60, 50, sku, now,
                    supplierMapper, credentialMapper, connectorMapper, connectorVersionMapper,
                    inventoryMapper, offerMapper, offerVersionMapper, capabilityMapper);

            RoutingPolicyPresetFixture.includeInProjectCatalog(jdbc, List.of(PROJECT_CODE), List.of(sku.getSkuCode()));
            assertThatThrownBy(() -> publication.createDraft(duplicateRuleDraft(now, jdbc)))
                    .isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class)
                    .extracting(error -> ((com.aifuli.framework.common.exception.ServiceException) error).getCode())
                    .isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.ROUTING_RULE_SCOPE_DUPLICATED.getCode());
            assertThatThrownBy(() -> publication.createDraft(emptyCandidateDraft(now, jdbc)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("at least 2 suppliers");

            // 接续 044 真实种子发布完整第二版，而非由普通草稿引导新策略。
            var draft = RoutingPolicyPresetFixture.publishSuccessor(jdbc, publication, validRules(), now);
            assertThat(draft.versionNo()).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT HEX(config_digest) FROM sc_supplier_routing_policy_version WHERE id=?",
                    String.class, draft.policyVersionId())).hasSize(64);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event "
                    + "WHERE event_type = 'ROUTING_POLICY_PUBLISHED'", Long.class)).isEqualTo(1L);
            // PRD 五级范围模型：规则行 + 分销商范围行 + 两条候选行落库
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_std_routing_rule "
                    + "WHERE rule_code = 'WS_TELCO' AND route_mode = 'AUTO'", Long.class)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_std_routing_rule_scope "
                    + "WHERE scope_kind = 'DISTRIBUTOR' AND scope_code = 'BYR_001'", Long.class))
                    .isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_std_routing_candidate",
                    Long.class)).isEqualTo(2L);

            RoutingInput input = new RoutingInput(buyer.getId(), project.getId(), sku.getId(),
                    "DIRECT_RECHARGE", 1L, now, Map.of(), null, 9_800L);
            SupplierRoutingApplicationService.RoutingSnapshot first = routing.route(input);
            assertThat(first.policyVersionId()).isEqualTo(draft.policyVersionId());
            assertThat(first.configDigest()).hasSize(32);
            assertThat(first.decision().selected()).isTrue();
            assertThat(first.decision().selectedCandidate())
                    .extracting(RoutingCandidate::supplierCode,
                            RoutingCandidate::offerVersionId,
                            RoutingCandidate::supplierSettlementUnitPrice,
                            RoutingCandidate::availabilityClass)
                    .containsExactly("QINAMENG", qnm.offerVersionId(), 900L, "UNKNOWN");
            assertThat(first.decision().orderedCandidates())
                    .extracting(RoutingCandidate::supplierCode)
                    .containsExactly("QINAMENG", "ZETA");

            List<RoutingCandidate> shuffled = new ArrayList<>(first.decision().orderedCandidates());
            SupplierRoutingEngine engine = new SupplierRoutingEngine();
            RoutingSortConfig sortConfig = new RoutingSortConfig(
                    RoutingStrategy.STABLE, RoutingStrategy.PRICE, RoutingStrategy.COMPOSITE, 40, 30, 30);
            Random random = new Random(20260812L);
            for (int attempt = 0; attempt < 100; attempt++) {
                Collections.shuffle(shuffled, random);
                assertThat(engine.decide(input, shuffled, sortConfig)
                        .selectedCandidate().supplierCode())
                        .isEqualTo("QINAMENG");
            }

            RoutingInput.Fact qnmHealthError = new RoutingInput.Fact(
                    RoutingInput.FactStatus.ERROR, null,
                    now.minusSeconds(10), now.plusSeconds(50));
            RoutingInput degraded = new RoutingInput(buyer.getId(), project.getId(), sku.getId(),
                    "DIRECT_RECHARGE", 1L, now,
                    Map.of("QINAMENG", new RoutingInput.CandidateFacts(null, null, qnmHealthError)), null, 9_800L);
            SupplierRoutingApplicationService.RoutingSnapshot fallback = routing.route(degraded);
            assertThat(fallback.decision().selectedCandidate().supplierCode()).isEqualTo("ZETA");
            assertThat(fallback.decision().orderedCandidates().getFirst().rejectionReasons())
                    .containsExactly("HEALTH_ERROR");
            assertThat(fallback.decision().orderedCandidates().get(1).supplierSettlementUnitPrice())
                    .isEqualTo(zeta.price());

            // 自然日累计配额与 Offer 单笔 maxQuantity 独立：占满后改选后备，失败/取消释放。
            SupplierDO qnmSupplier = supplierMapper.selectByCode("QINAMENG");
            assertThat(quotaAdmin.put("QINAMENG", sku.getSkuCode(), 1L, 1L).dailyLimit())
                    .isEqualTo(1L);
            assertThat(quotaAdmin.get("QINAMENG", sku.getSkuCode()).dailyLimit()).isEqualTo(1L);
            // 昨天的平台订单今天采购，必须按 BOrder 的尝试日占用今天配额。
            insertQuotaOrder(jdbc, buyer, sku, qnmSupplier, now, 1);
            SupplierRoutingApplicationService.RoutingSnapshot fullQuota = routing.route(input);
            assertThat(fullQuota.decision().selectedCandidate().supplierCode()).isEqualTo("ZETA");
            assertThat(fullQuota.decision().orderedCandidates().getFirst().rejectionReasons())
                    .contains(SupplierRoutingApplicationService.REJECT_DAILY_QUOTA_EXCEEDED);
            Long sourceBOrderId = jdbc.queryForObject("SELECT id FROM sc_b_order WHERE b_order_no = ?",
                    Long.class, "QUOTA_B_ORDER_1");
            RoutingInput replacingSource = new RoutingInput(buyer.getId(), project.getId(), sku.getId(),
                    "DIRECT_RECHARGE", 1L, now, Map.of(), null, 9_800L, sourceBOrderId);
            assertThat(routing.route(replacingSource).decision().selectedCandidate().supplierCode())
                    .isEqualTo("QINAMENG");
            assertThat(routing.exceedsDailyQuotaForRefulfillment(qnmSupplier.getId(), sku.getId(), 1, null)).isTrue();
            assertThat(routing.exceedsDailyQuotaForRefulfillment(qnmSupplier.getId(), sku.getId(), 1, sourceBOrderId)).isFalse();
            assertThat(routing.exceedsDailyQuotaForRefulfillment(qnmSupplier.getId(), sku.getId(), 1, -1L)).isTrue();
            var reader = context.getBean(CurrentSupplyEligibilityReader.class);
            assertThat(reader.readProject(replacingSource).routingSnapshot().decision()
                    .selectedCandidate().supplierCode()).isEqualTo("QINAMENG");
            // 仍按原冻结结算价防亏损，排除源尝试不代表可以用最新价格授权。
            var frozenLow = new RoutingInput(buyer.getId(), project.getId(), sku.getId(),
                    "DIRECT_RECHARGE", 1L, now.minusYears(1), Map.of(), null, 800L, sourceBOrderId);
            var lowPriceDecision = reader.readProject(frozenLow).routingSnapshot().decision();
            assertThat(lowPriceDecision.orderedCandidates().getFirst().rejectionReasons()).contains("NEGATIVE_MARGIN");
            assertThat(lowPriceDecision.selectedCandidate().supplierCode()).isEqualTo("ZETA");
            // 排除源不豁免同供应商的其他订单；重路由也不能选择已被其他订单占满的供应商。
            insertQuotaOrder(jdbc, buyer, sku, qnmSupplier, now, 2);
            assertThat(routing.exceedsDailyQuotaForRefulfillment(qnmSupplier.getId(), sku.getId(), 1, sourceBOrderId)).isTrue();
            assertThat(routing.route(replacingSource).decision().selectedCandidate().supplierCode()).isEqualTo("ZETA");
            jdbc.update("UPDATE sc_b_order SET fulfillment_status = 50, active_flag = NULL WHERE b_order_no = ?",
                    "QUOTA_B_ORDER_2");

            // 同一尝试同时 active 和成功也只能计 1；平台退款不返还供应商采购配额。
            jdbc.update("UPDATE sc_b_order SET fulfillment_status = ? WHERE id = ?",
                    BOrderFulfillmentStatus.SUCCEEDED.getCode(), sourceBOrderId);
            var orderMapper = context.getBean(SupplyChainOrderMapper.class);
            LocalDateTime day = now.toLocalDate().atStartOfDay();
            assertThat(orderMapper.sumReservedSupplierSkuQuantity("CARD", qnmSupplier.getId(), sku.getId(),
                    day, day.plusDays(1), BOrderFulfillmentStatus.SUCCEEDED.getCode(), null)).isEqualTo(1L);
            jdbc.update("UPDATE sc_b_order SET active_flag = NULL WHERE id = ?", sourceBOrderId);
            jdbc.update("UPDATE sc_supply_chain_order SET order_status = ?, aftersale_status = 30 WHERE order_no = ?",
                    SupplyChainOrderStatus.SUCCEEDED.getCode(), "QUOTA_ORDER_1");
            assertThat(routing.exceedsDailyQuotaForRefulfillment(qnmSupplier.getId(), sku.getId(), 1, null)).isTrue();
            assertThat(routing.route(input).decision().selectedCandidate().supplierCode()).isEqualTo("ZETA");
            jdbc.update("UPDATE sc_b_order SET fulfillment_status = 50, active_flag = NULL WHERE b_order_no = ?",
                    "QUOTA_B_ORDER_1");
            jdbc.update("UPDATE sc_supply_chain_order SET order_status = ? WHERE order_no = ?",
                    SupplyChainOrderStatus.FAILED.getCode(), "QUOTA_ORDER_1");
            assertThat(routing.route(input).decision().selectedCandidate().supplierCode()).isEqualTo("QINAMENG");
            jdbc.update("UPDATE sc_b_order SET fulfillment_status = ? WHERE id = ?",
                    BOrderFulfillmentStatus.CANCELLED.getCode(), sourceBOrderId);
            jdbc.update("UPDATE sc_supply_chain_order SET order_status = ? WHERE order_no = ?",
                    SupplyChainOrderStatus.CANCELLED.getCode(), "QUOTA_ORDER_1");
            assertThat(routing.route(input).decision().selectedCandidate().supplierCode()).isEqualTo("QINAMENG");
            jdbc.update("UPDATE sc_b_order SET fulfillment_status = 10, active_flag = 1, created_at = ? WHERE b_order_no = ?",
                    now.minusDays(1), "QUOTA_B_ORDER_1");
            jdbc.update("UPDATE sc_supply_chain_order SET order_status = ?, created_at = ? WHERE order_no = ?",
                    SupplyChainOrderStatus.PROCESSING.getCode(), now.minusDays(1), "QUOTA_ORDER_1");
            assertThat(routing.route(input).decision().selectedCandidate().supplierCode()).isEqualTo("QINAMENG");
            // 外层已建立旧 RR 快照，新入口仍看到随后提交的占用；未提交失活不能绕过排除身份。
            TransactionTemplate outer = new TransactionTemplate(context.getBean("supplyChainTransactionManager",
                    PlatformTransactionManager.class));
            outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            TransactionTemplate independent = new TransactionTemplate(context.getBean("supplyChainTransactionManager",
                    PlatformTransactionManager.class));
            independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            outer.executeWithoutResult(status -> {
                assertThat(orderMapper.sumReservedSupplierSkuQuantity("CARD", qnmSupplier.getId(), sku.getId(),
                        day, day.plusDays(1), BOrderFulfillmentStatus.SUCCEEDED.getCode(), null)).isZero();
                independent.executeWithoutResult(ignored -> jdbc.update(
                        "UPDATE sc_b_order SET fulfillment_status = 10, active_flag = 1, created_at = ? WHERE id = ?",
                        now, sourceBOrderId));
                assertThat(orderMapper.sumReservedSupplierSkuQuantity("CARD", qnmSupplier.getId(), sku.getId(),
                        day, day.plusDays(1), BOrderFulfillmentStatus.SUCCEEDED.getCode(), null)).isZero();
                jdbc.update("UPDATE sc_b_order SET active_flag = NULL WHERE id = ?", sourceBOrderId);
                assertThat(routing.exceedsDailyQuotaForRefulfillment(qnmSupplier.getId(), sku.getId(), 1, null)).isTrue();
                assertThat(routing.exceedsDailyQuotaForRefulfillment(qnmSupplier.getId(), sku.getId(), 1, sourceBOrderId)).isFalse();
                status.setRollbackOnly();
            });
            quotaAdmin.delete("QINAMENG", sku.getSkuCode(), 1L);
            assertThat(quotaAdmin.get("QINAMENG", sku.getSkuCode()).dailyLimit()).isNull();

            // 有收货地区才检查：全国供应商可用，指定北京的后备供应商不覆盖上海。
            qnmSupplier.setDeliveryRegionType("NATIONWIDE");
            assertThat(supplierMapper.updateById(qnmSupplier)).isEqualTo(1);
            SupplierDO zetaSupplier = supplierMapper.selectByCode("ZETA");
            zetaSupplier.setDeliveryRegionType("DESIGNATED");
            assertThat(supplierMapper.updateById(zetaSupplier)).isEqualTo(1);
            regionMapper.insert(SupplierDeliveryRegionDO.builder()
                    .supplierId(zetaSupplier.getId()).adcode("110000")
                    .createdAt(now).build());
            RoutingInput shanghai = new RoutingInput(buyer.getId(), project.getId(), sku.getId(),
                    "DIRECT_RECHARGE", 1L, now, Map.of(), "310101", 9_800L);
            SupplierRoutingApplicationService.RoutingSnapshot regionFiltered = routing.route(shanghai);
            assertThat(regionFiltered.decision().selectedCandidate().supplierCode()).isEqualTo("QINAMENG");
            assertThat(regionFiltered.decision().orderedCandidates().get(1).rejectionReasons())
                    .contains(SupplierRoutingApplicationService.REJECT_DELIVERY_REGION_UNCOVERED);

            Long replacementVersionId = replaceCurrentOfferVersion(
                    qnm.offerId(), qnm.connectorVersionId(), qnm.inventorySourceId(),
                    850L, now, offerMapper, offerVersionMapper);
            SupplierRoutingApplicationService.RoutingSnapshot afterReplacement = routing.route(input);
            assertThat(afterReplacement.decision().selectedCandidate().offerVersionId())
                    .isEqualTo(replacementVersionId);
            assertThat(first.decision().selectedCandidate().offerVersionId())
                    .isEqualTo(qnm.offerVersionId());

            RoutingPolicyPublicationService.DraftResult overlap = publication.createDraft(
                    new RoutingPolicyPublicationService.CreateDraftCommand(
                            RoutingPolicyPresetFixture.PRESET_POLICY_CODE, "标准商品供给路由", "重叠版本",
                            now.plusHours(1), now.plusDays(2), RoutingPolicyPresetFixture.withPublishedDefault(jdbc, validRules()), 1L, 40, 30, 30));
            assertThatThrownBy(() -> publication.publish(
                    new RoutingPolicyPublicationService.PublishCommand(
                            overlap.policyVersionId(), 0L, "非法重叠版本",
                            1L, "trace-overlap", null, null)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("overlaps a published version");

            jdbc.update("UPDATE sc_supplier_routing_policy_version SET valid_to=? WHERE id=?", now.plusDays(1), draft.policyVersionId());
            RoutingPolicyPublicationService.DraftResult scheduled = publication.createDraft(
                    new RoutingPolicyPublicationService.CreateDraftCommand(
                            RoutingPolicyPresetFixture.PRESET_POLICY_CODE, "标准商品供给路由", "下一生效版本",
                            now.plusDays(1), now.plusDays(2), RoutingPolicyPresetFixture.withPublishedDefault(jdbc, validRules()), 1L, 40, 30, 30));
            publication.publish(new RoutingPolicyPublicationService.PublishCommand(
                    scheduled.policyVersionId(), 0L, "按业务时间连续生效",
                    1L, "trace-scheduled", null, null));
            RoutingInput futureInput = new RoutingInput(buyer.getId(), project.getId(), sku.getId(),
                    "DIRECT_RECHARGE", 1L, now.plusDays(1).plusMinutes(1), Map.of(), null, 9_800L);
            assertThat(routing.route(futureInput).policyVersionId())
                    .isEqualTo(scheduled.policyVersionId());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_outbox_event "
                    + "WHERE event_type = 'ROUTING_POLICY_PUBLISHED'", Long.class)).isEqualTo(2L);

            // T5：真实 COMPOSITE 选路必须使用业务时刻的版本权重，不能读策略身份行或草稿。
            // 60/20/20 时 QINAMENG=7000、ZETA=6600；40/30/30 时为6000、6900。
            // 见 docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#72-独立草稿与未来版本。
            var stableRule = validRules().getFirst();
            var compositeRule = new RoutingPolicyPublicationService.RuleDraft(
                    stableRule.ruleCode(), stableRule.ruleName(), stableRule.routeMode(), null,
                    stableRule.distributorMode(), stableRule.distributorCodes(),
                    stableRule.projectMode(), stableRule.projectCodes(),
                    stableRule.productTypeMode(), stableRule.productTypeCodes(),
                    stableRule.supplierMode(), stableRule.supplierCodes(),
                    stableRule.productMode(), stableRule.skuCodes(),
                    null, "COMPOSITE", "STABLE", "PRICE", 10, (short) 10, false,
                    stableRule.candidates());
            LocalDateTime weightedFrom = now.plusDays(2);
            LocalDateTime weightSwitchAt = now.plusDays(3);
            var weightedV1 = publication.createDraft(new RoutingPolicyPublicationService.CreateDraftCommand(
                    RoutingPolicyPresetFixture.PRESET_POLICY_CODE, "标准商品供给路由", "综合权重v1",
                    weightedFrom, weightSwitchAt,
                    RoutingPolicyPresetFixture.withPublishedDefault(jdbc, List.of(compositeRule)),
                    1L, 60, 20, 20));
            publication.publish(new RoutingPolicyPublicationService.PublishCommand(
                    weightedV1.policyVersionId(), 0L, "发布综合权重v1", 1L, "trace-weights-v1", null, null));
            RoutingInput beforeSwitch = new RoutingInput(buyer.getId(), project.getId(), sku.getId(),
                    "DIRECT_RECHARGE", 1L, weightSwitchAt.minusNanos(1_000_000), Map.of(), null, 9_800L);
            assertThat(routing.route(beforeSwitch).decision().selectedCandidate().supplierCode())
                    .isEqualTo("QINAMENG");

            var weightedV2 = publication.createDraft(new RoutingPolicyPublicationService.CreateDraftCommand(
                    RoutingPolicyPresetFixture.PRESET_POLICY_CODE, "标准商品供给路由", "综合权重v2",
                    weightSwitchAt, now.plusDays(4),
                    RoutingPolicyPresetFixture.withPublishedDefault(jdbc, List.of(compositeRule)),
                    1L, 40, 30, 30));
            var duringDraft = routing.route(beforeSwitch);
            assertThat(duringDraft.policyVersionId()).isEqualTo(weightedV1.policyVersionId());
            assertThat(duringDraft.decision().selectedCandidate().supplierCode()).isEqualTo("QINAMENG");
            assertThat(duringDraft.nextFactBoundary()).isEqualTo(weightSwitchAt);

            publication.publish(new RoutingPolicyPublicationService.PublishCommand(
                    weightedV2.policyVersionId(), 0L, "发布未来综合权重v2", 1L, "trace-weights-v2", null, null));
            var beforePublishedSwitch = routing.route(beforeSwitch);
            assertThat(beforePublishedSwitch.decision().selectedCandidate().supplierCode()).isEqualTo("QINAMENG");
            assertThat(beforePublishedSwitch.nextFactBoundary()).isEqualTo(weightSwitchAt);
            RoutingInput atSwitch = new RoutingInput(buyer.getId(), project.getId(), sku.getId(),
                    "DIRECT_RECHARGE", 1L, weightSwitchAt, Map.of(), null, 9_800L);
            var afterSwitch = routing.route(atSwitch);
            assertThat(afterSwitch.policyVersionId()).isEqualTo(weightedV2.policyVersionId());
            assertThat(afterSwitch.decision().selectedCandidate().supplierCode()).isEqualTo("ZETA");
            assertThat(afterSwitch.nextFactBoundary()).isEqualTo(now.plusDays(4));

            // 同SPU新增SKU不能沿用旧SKU指定规则；身份由platformSkuId解析，不由调用者补编码。
            // 设计见 docs/superpowers/specs/2026-11-09-routing-sku-configuration-detailed-design.md#8-运行匹配与冻结。
            catalogService.createSku(new ProductCatalogCommandService.CreateSkuCommand(
                    "SKU_001_101", "SPU_001", "同SPU后续新增SKU", "DIRECT_RECHARGE", 10_000L, "CNY", 1L));
            jdbc.update("UPDATE sc_platform_sku SET status=? WHERE sku_code=?", (short) 10, "SKU_001_101");
            PlatformSkuDO sibling = skuMapper.selectByCode("SKU_001_101");
            assertThat(sibling.getSpuId()).isEqualTo(sku.getSpuId());
            createOfferFixture("ETA", "新SKU供应商", 500L, 70, 70, sibling, now,
                    supplierMapper, credentialMapper, connectorMapper, connectorVersionMapper,
                    inventoryMapper, offerMapper, offerVersionMapper, capabilityMapper);
            var skuVersion = publication.createDraft(new RoutingPolicyPublicationService.CreateDraftCommand(
                    RoutingPolicyPresetFixture.PRESET_POLICY_CODE, "标准商品供给路由", "SKU精确路由",
                    now.plusDays(4), now.plusDays(5),
                    RoutingPolicyPresetFixture.withPublishedDefault(jdbc, validRules()), 1L, 60, 20, 20));
            publication.publish(new RoutingPolicyPublicationService.PublishCommand(
                    skuVersion.policyVersionId(), 0L, "SKU精确匹配", 1L, "trace-sku-specific", null, null));
            RoutingInput specifiedInput = new RoutingInput(buyer.getId(), project.getId(), sku.getId(),
                    "DIRECT_RECHARGE", 1L, now.plusDays(4), Map.of(), null, 9_800L);
            var specifiedSnapshot = routing.route(specifiedInput);
            assertThat(specifiedSnapshot.ruleCode()).isEqualTo("WS_TELCO");
            assertThat(specifiedSnapshot.skuCode()).isEqualTo(sku.getSkuCode());
            assertThat(specifiedSnapshot.productMode()).isEqualTo("SPECIFIED");
            assertThat(specifiedSnapshot.sortConfig()).isEqualTo(new RoutingSortConfig(
                    RoutingStrategy.STABLE, RoutingStrategy.PRICE, RoutingStrategy.COMPOSITE, 60, 20, 20));
            var siblingSnapshot = routing.route(new RoutingInput(buyer.getId(), project.getId(), sibling.getId(),
                    "DIRECT_RECHARGE", 1L, now.plusDays(4), Map.of(), null, 9_800L));
            assertThat(siblingSnapshot.ruleCode()).isEqualTo("GLOBAL_DEFAULT");
            assertThat(siblingSnapshot.productMode()).isEqualTo("ALL");
            assertThat(siblingSnapshot.skuCode()).isEqualTo("SKU_001_101");
            assertThat(siblingSnapshot.decision().selectedCandidate().supplierCode()).isEqualTo("ETA");

            var originalRule = validRules().getFirst();
            var disabledRule = new RoutingPolicyPublicationService.RuleDraft(
                    originalRule.ruleCode(), originalRule.ruleName(), originalRule.routeMode(), null,
                    originalRule.distributorMode(), originalRule.distributorCodes(),
                    originalRule.projectMode(), originalRule.projectCodes(),
                    originalRule.productTypeMode(), originalRule.productTypeCodes(),
                    originalRule.supplierMode(), originalRule.supplierCodes(),
                    originalRule.productMode(), originalRule.skuCodes(), null,
                    "STABLE", "PRICE", "COMPOSITE", 10, (short) 20, false, originalRule.candidates());
            var disabledVersion = publication.createDraft(new RoutingPolicyPublicationService.CreateDraftCommand(
                    RoutingPolicyPresetFixture.PRESET_POLICY_CODE, "标准商品供给路由", "停用指定SKU规则",
                    now.plusDays(5), now.plusDays(6),
                    RoutingPolicyPresetFixture.withPublishedDefault(jdbc, List.of(disabledRule)), 1L, 40, 30, 30));
            publication.publish(new RoutingPolicyPublicationService.PublishCommand(
                    disabledVersion.policyVersionId(), 0L, "停用后回落默认", 1L, "trace-sku-disabled", null, null));
            var disabledSnapshot = routing.route(new RoutingInput(buyer.getId(), project.getId(), sku.getId(),
                    "DIRECT_RECHARGE", 1L, now.plusDays(5), Map.of(), null, 9_800L));
            assertThat(disabledSnapshot.ruleCode()).isEqualTo("GLOBAL_DEFAULT");
            assertThat(disabledSnapshot.decision().selected()).isTrue();
            assertThat(specifiedSnapshot.policyVersionId()).isEqualTo(skuVersion.policyVersionId());
            assertThat(specifiedSnapshot.ruleCode()).isEqualTo("WS_TELCO");
            assertThat(java.util.HexFormat.of().formatHex(specifiedSnapshot.configDigest()))
                    .isEqualTo(skuVersion.configDigestHex());
            assertThat(specifiedSnapshot.sortConfig().stabilityWeight()).isEqualTo(60);

            var rejectedRule = new RoutingPolicyPublicationService.RuleDraft(
                    originalRule.ruleCode(), originalRule.ruleName(), originalRule.routeMode(), null,
                    originalRule.distributorMode(), originalRule.distributorCodes(),
                    originalRule.projectMode(), originalRule.projectCodes(),
                    originalRule.productTypeMode(), originalRule.productTypeCodes(),
                    originalRule.supplierMode(), originalRule.supplierCodes(),
                    originalRule.productMode(), originalRule.skuCodes(), 50L,
                    "STABLE", "PRICE", "COMPOSITE", 10, (short) 10, false, originalRule.candidates());
            var rejectedVersion = publication.createDraft(new RoutingPolicyPublicationService.CreateDraftCommand(
                    RoutingPolicyPresetFixture.PRESET_POLICY_CODE, "标准商品供给路由", "指定规则无合格候选",
                    now.plusDays(6), now.plusDays(7),
                    RoutingPolicyPresetFixture.withPublishedDefault(jdbc, List.of(rejectedRule)), 1L, 40, 30, 30));
            publication.publish(new RoutingPolicyPublicationService.PublishCommand(
                    rejectedVersion.policyVersionId(), 0L, "无合格候选不回退规则", 1L, "trace-sku-rejected", null, null));
            var rejectedSnapshot = routing.route(new RoutingInput(buyer.getId(), project.getId(), sku.getId(),
                    "DIRECT_RECHARGE", 1L, now.plusDays(6), Map.of(), null, 9_800L));
            assertThat(rejectedSnapshot.ruleCode()).isEqualTo("WS_TELCO");
            assertThat(rejectedSnapshot.decision().selected()).isFalse();
            assertThat(rejectedSnapshot.decision().orderedCandidates()).allSatisfy(candidate ->
                    assertThat(candidate.rejectionReasons()).contains(SupplierRoutingApplicationService.REJECT_PRICE_OVER_THRESHOLD));

            // 旧版本全空快照不得使用身份行权重或默认40/30/30继续选路。
            jdbc.update("UPDATE sc_supplier_routing_policy_version "
                    + "SET stability_weight=NULL, price_weight=NULL, timeliness_weight=NULL WHERE id=?",
                    weightedV1.policyVersionId());
            assertThatThrownBy(() -> routing.route(beforeSwitch))
                    .isInstanceOf(com.aifuli.framework.common.exception.ServiceException.class)
                    .extracting(error -> ((com.aifuli.framework.common.exception.ServiceException) error).getCode())
                    .isEqualTo(com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants
                            .ROUTING_POLICY_WEIGHT_SNAPSHOT_MISSING.getCode());

            // 用跨供应商、跨自然日的独立订单验证精确聚合，并记录真实 Mapper SQL 的执行计划。
            // 2000 个历史尝试仅 20 个属于目标供应商今天，避免小表 EXPLAIN 掩盖历史扫描成本。
            outer.executeWithoutResult(ignored -> {
                for (int sequence = 3; sequence <= 2002; sequence++) {
                    insertQuotaOrder(jdbc, buyer, sku, sequence % 2 == 0 ? qnmSupplier : zetaSupplier,
                            sequence % 100 == 0 ? now : now.minusDays(30), sequence);
                }
            });
            assertThat(orderMapper.sumReservedSupplierSkuQuantity("CARD", qnmSupplier.getId(), sku.getId(),
                    day, day.plusDays(1), BOrderFulfillmentStatus.SUCCEEDED.getCode(), sourceBOrderId)).isEqualTo(20L);
            // 新批量夹具需先更新统计信息，避免优化器仍按空表估算选择计划。
            jdbc.execute("ANALYZE TABLE sc_b_order, sc_fulfillment_request, sc_supply_chain_order");
            Map<String, Object> parameters = new LinkedHashMap<>();
            parameters.put("orderType", "CARD");
            parameters.put("supplierId", qnmSupplier.getId());
            parameters.put("platformSkuId", sku.getId());
            parameters.put("startInclusive", day);
            parameters.put("endExclusive", day.plusDays(1));
            parameters.put("succeededStatus", BOrderFulfillmentStatus.SUCCEEDED.getCode());
            parameters.put("excludedBOrderId", sourceBOrderId);
            var statement = context.getBean("supplyChainSqlSessionFactory", org.apache.ibatis.session.SqlSessionFactory.class)
                    .getConfiguration().getMappedStatement(SupplyChainOrderMapper.class.getName()
                            + ".sumReservedSupplierSkuQuantity").getBoundSql(parameters);
            Object[] arguments = statement.getParameterMappings().stream()
                    .map(mapping -> parameters.get(mapping.getProperty())).toArray();
            System.out.println("QUOTA_EXPLAIN_2002=" + jdbc.queryForList("EXPLAIN " + statement.getSql(), arguments));
            System.out.println("QUOTA_EXPLAIN_ANALYZE_2002="
                    + jdbc.queryForList("EXPLAIN ANALYZE " + statement.getSql(), arguments));
        }
    }

    private static void createBuyerAndSku(BuyerCommandService buyerService,
                                          ProductCatalogCommandService catalog,
                                          LocalDateTime now) {
        buyerService.createBuyer(new BuyerCommandService.CreateBuyerCommand(
                null, "吾盛", "吾盛", null, null,
                "AIFULI_MALL", "tenant-routing", now.minusMinutes(1), 1L));
        catalog.createBrand(new ProductCatalogCommandService.CreateBrandCommand(
                "BRD_001", "路由测试品牌", null, null, 0, 1L));
        catalog.changeBrandStatus("BRD_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createCategory(new ProductCatalogCommandService.CreateCategoryCommand(
                "CAT_001", "路由直充", null, 0, 1L));
        catalog.changeCategoryStatus("CAT_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createSpu(new ProductCatalogCommandService.CreateSpuCommand(
                "SPU_001", "BRD_001", "CAT_001",
                "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD",
                "路由话费直充", null, null, "中台受理后不可自动退款或撤销", 1L));
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(
                "SKU_001_100", "SPU_001", "路由话费直充 100 元",
                "DIRECT_RECHARGE", 10_000L, "CNY", 1L));
    }

    private static void insertQuotaOrder(JdbcTemplate jdbc, BuyerDO buyer, PlatformSkuDO sku,
                                         SupplierDO supplier, LocalDateTime acceptedAt, int sequence) {
        jdbc.update("""
                INSERT INTO sc_supply_chain_order
                    (order_no, order_type, buyer_id, buyer_code_snapshot, buyer_name_snapshot,
                     buyer_user_id, buyer_order_no, acceptance_receipt_id,
                     display_supplier_id, display_supplier_code, display_supplier_name,
                     buyer_settlement_amount, currency, platform_sku_id,
                     sku_code_snapshot, sku_name_snapshot, quantity,
                     order_status, aftersale_status, business_stage, detail_type, detail_version,
                     request_fingerprint, version, created_at, updated_at)
                VALUES (?, 'CARD', ?, ?, ?, ?, ?, ?, ?, ?, ?,
                        100, 'CNY', ?, ?, ?, 1, 10, 0, 'ACCEPTED', 'FULFILLMENT', 0,
                        ?, 0, ?, ?)
                """, "QUOTA_ORDER_" + sequence, buyer.getId(), buyer.getBuyerCode(), buyer.getBuyerName(),
                null, "quota-buyer-order-" + sequence, 999_000L + sequence,
                supplier.getId(), supplier.getSupplierCode(), supplier.getSupplierName(),
                sku.getId(), sku.getSkuCode(), sku.getSkuName(), new byte[32], acceptedAt.minusDays(1), acceptedAt);
        Long orderId = jdbc.queryForObject("SELECT id FROM sc_supply_chain_order WHERE order_no = ?",
                Long.class, "QUOTA_ORDER_" + sequence);
        jdbc.update("""
                INSERT INTO sc_fulfillment_request
                    (request_no, order_id, buyer_id, listing_id, listing_version_id, platform_sku_id,
                     target_schema_code, target_schema_version, target_ciphertext, target_digest,
                     target_key_version, requested_quantity, status, created_at, updated_at)
                VALUES (?, ?, ?, 1, 1, ?, 'CARD', 1, ?, ?, 'v1', 1, 20, ?, ?)
                """, "QUOTA_REQUEST_" + sequence, orderId, buyer.getId(), sku.getId(), new byte[]{1}, new byte[32], acceptedAt, acceptedAt);
        Long requestId = jdbc.queryForObject("SELECT id FROM sc_fulfillment_request WHERE request_no = ?",
                Long.class, "QUOTA_REQUEST_" + sequence);
        jdbc.update("""
                INSERT INTO sc_b_order
                    (b_order_no, fulfillment_request_id, order_id, attempt_no, supplier_id, offer_id,
                     offer_version_id, connector_version_id, inventory_source_id, billno, idempotency_key,
                     requested_quantity, supplier_settlement_unit_price, expected_supplier_settlement_amount,
                     currency, fulfillment_status, settlement_status, active_flag, created_at, updated_at)
                VALUES (?, ?, ?, 1, ?, 1, 1, 1, 1, ?, ?,
                        1, 100, 100, 'CNY', 10, 0, 1, ?, ?)
                """, "QUOTA_B_ORDER_" + sequence, requestId, orderId, supplier.getId(),
                "QUOTA_BILL_" + sequence, "QUOTA_IDEMPOTENCY_" + sequence, acceptedAt, acceptedAt);
    }

    private static OfferFixture createOfferFixture(
            String supplierCode, String supplierName, long price,
            int stabilityScore, int timelinessScore, PlatformSkuDO sku, LocalDateTime now,
            SupplierMapper supplierMapper, CredentialSlotMapper credentialMapper,
            SupplierConnectorMapper connectorMapper, SupplierConnectorVersionMapper connectorVersionMapper,
            InventorySourceMapper inventoryMapper, SupplierOfferMapper offerMapper,
            SupplierOfferVersionMapper offerVersionMapper,
            com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityMapper capabilityMapper) {
        SupplierDO supplier = SupplierDO.builder()
                .supplierCode(supplierCode).supplierName(supplierName).shortName(supplierName)
                .supplierType("STANDARD_SUPPLIER").status(SupplierStatus.ACTIVE.getCode()).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        supplierMapper.insert(supplier);
        CredentialSlotDO credential = CredentialSlotDO.builder()
                .slotNo("CRD_FIX_" + supplierCode).providerType("ENV")
                .secretRef("env:FIX_" + supplierCode).maskedHint("fixture-****")
                .activeSecretVersion("v1").status((short) 10).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        credentialMapper.insert(credential);
        SupplierConnectorDO connector = SupplierConnectorDO.builder()
                .connectorNo("CON_FIX_" + supplierCode).supplierId(supplier.getId())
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
        // 结构资格使用真实已启用能力；执行画像同时要求查单与回调。设计见生命周期设计§3.2。
        for (String code : List.of("CREATE_RECHARGE", "QUERY_ORDER", "RECEIVE_CALLBACK")) {
            capabilityMapper.insert(com.aifuli.module.supplychain.supplieradapter.metadata.SupplierConnectorCapabilityDO.builder()
                    .connectorVersionId(connectorVersion.getId()).capabilityCode(code).enabled((short)1)
                    .metadataVersion(1).createdAt(now).build());
        }

        connector.setCurrentVersionId(connectorVersion.getId());
        connector.setUpdatedAt(now);
        assertThat(connectorMapper.updateById(connector)).isEqualTo(1);

        InventorySourceDO inventory = InventorySourceDO.builder()
                .sourceNo("INV_FIX_" + supplierCode).supplierId(supplier.getId())
                .platformSkuId(sku.getId()).sourceType("REMOTE_ON_DEMAND")
                .externalSourceCode("REMOTE_" + supplierCode).ownerType("SUPPLIER")
                .status(InventorySourceStatus.ACTIVE.getCode()).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        inventoryMapper.insert(inventory);
        SupplierOfferDO offer = SupplierOfferDO.builder()
                .offerNo("OFR_FIX_" + supplierCode).offerCode("TELCO_100")
                .supplierId(supplier.getId()).platformSkuId(sku.getId())
                .stabilityScore(stabilityScore).timelinessScore(timelinessScore)
                .status(OfferStatus.PUBLISHED.getCode()).version(0L)
                .createdBy(1L).createdAt(now).updatedBy(1L).updatedAt(now).build();
        offerMapper.insert(offer);
        SupplierOfferVersionDO offerVersion = offerVersion(offer.getId(), 1,
                connectorVersion.getId(), inventory.getId(), price, now);
        offerVersionMapper.insert(offerVersion);
        offer.setCurrentVersionId(offerVersion.getId());
        offer.setUpdatedAt(now);
        assertThat(offerMapper.updateById(offer)).isEqualTo(1);
        return new OfferFixture(offer.getId(), offerVersion.getId(), connectorVersion.getId(),
                inventory.getId(), price);
    }

    private static Long replaceCurrentOfferVersion(
            Long offerId, Long connectorVersionId, Long inventorySourceId, long price, LocalDateTime now,
            SupplierOfferMapper offerMapper, SupplierOfferVersionMapper offerVersionMapper) {
        SupplierOfferVersionDO replacement = offerVersion(
                offerId, 2, connectorVersionId, inventorySourceId, price, now.minusMinutes(1));
        offerVersionMapper.insert(replacement);
        SupplierOfferDO offer = offerMapper.selectById(offerId);
        offer.setCurrentVersionId(replacement.getId());
        offer.setUpdatedAt(now);
        assertThat(offerMapper.updateById(offer)).isEqualTo(1);
        return replacement.getId();
    }

    private static SupplierOfferVersionDO offerVersion(
            Long offerId, int versionNo, Long connectorVersionId,
            Long inventorySourceId, long price, LocalDateTime validFrom) {
        return SupplierOfferVersionDO.builder()
                .offerId(offerId).versionNo(versionNo).externalSkuCode("EXT-" + offerId)
                .supplierSettlementUnitPrice(price).currency("CNY")
                .connectorVersionId(connectorVersionId).inventorySourceId(inventorySourceId)
                .minQuantity(1L).maxQuantity(1L).quantityStep(1L)
                .primaryCapabilityCode("CREATE_RECHARGE").completionMode("QUERY_OR_CALLBACK")
                .createIdempotencyMode("DEDUP_ONLY").unknownResultPolicy("QUERY_ORDER")
                .partialDeliveryMode("FORBIDDEN").resultMultiplicity("NONE")
                .fulfillmentConfigSchemaVersion(1).fulfillmentConfigJson("{}")
                .validFrom(validFrom.minusHours(1)).publishReason("routing fixture")
                .publishedBy(1L).publishedAt(validFrom).createdAt(validFrom).build();
    }

    /**
     * PRD 四维组合规则：分销商、项目、商品类型及供应商候选均指定，AUTO+SPECIFIED 双候选；
     * 稳定优先策略（QINAMENG 评分 90 &gt; ZETA 60，价格更高仍被选中）。
     */
    private static List<RoutingPolicyPublicationService.RuleDraft> validRules() {
        return List.of(new RoutingPolicyPublicationService.RuleDraft(
                "WS_TELCO", "吾盛话费路由", "AUTO", null,
                "SPECIFIED", List.of("BYR_001"),
                "SPECIFIED", List.of(PROJECT_CODE),
                "SPECIFIED", List.of(PRODUCT_TYPE_CODE),
                "SPECIFIED", List.of("QINAMENG", "ZETA"),
                "SPECIFIED", List.of("SKU_001_100"),
                null, "STABLE", "PRICE", "COMPOSITE",
                10, (short) 10, false,
                List.of(optionalHealthCandidate("QINAMENG", 0),
                        optionalHealthCandidate("ZETA", 1))));
    }

    private static RoutingPolicyPublicationService.CandidateDraft optionalHealthCandidate(
            String supplierCode, int candidatePriority) {
        return new RoutingPolicyPublicationService.CandidateDraft(
                supplierCode, candidatePriority, "UNSUPPORTED", null,
                "UNSUPPORTED", null, "OPTIONAL", 60);
    }

    private static RoutingPolicyPublicationService.CreateDraftCommand duplicateRuleDraft(LocalDateTime now, JdbcTemplate jdbc) {
        RoutingPolicyPublicationService.RuleDraft rule = validRules().getFirst();
        RoutingPolicyPublicationService.RuleDraft duplicate =
                new RoutingPolicyPublicationService.RuleDraft(
                        "WS_TELCO_DUP", "重复范围规则", "AUTO", null,
                        rule.distributorMode(), rule.distributorCodes(),
                        rule.projectMode(), rule.projectCodes(),
                        rule.productTypeMode(), rule.productTypeCodes(),
                        rule.supplierMode(), rule.supplierCodes(),
                        rule.productMode(), rule.skuCodes(),
                        null, "STABLE", "PRICE", "COMPOSITE",
                        20, (short) 10, false, rule.candidates());
        return new RoutingPolicyPublicationService.CreateDraftCommand(
                RoutingPolicyPresetFixture.PRESET_POLICY_CODE, "标准商品供给路由", "重复规则",
                now, now.plusDays(1), RoutingPolicyPresetFixture.withPublishedDefault(jdbc, List.of(rule, duplicate)), 1L, 40, 30, 30);
    }

    private static RoutingPolicyPublicationService.CreateDraftCommand emptyCandidateDraft(LocalDateTime now, JdbcTemplate jdbc) {
        RoutingPolicyPublicationService.RuleDraft empty =
                new RoutingPolicyPublicationService.RuleDraft(
                        "EMPTY", "空候选", "AUTO", null,
                        "SPECIFIED", List.of("BYR_001"),
                        "SPECIFIED", List.of(PROJECT_CODE),
                        "SPECIFIED", List.of(PRODUCT_TYPE_CODE),
                        "SPECIFIED", List.of(),
                        "SPECIFIED", List.of("SKU_001_100"),
                        null, "STABLE", "PRICE", "COMPOSITE",
                        10, (short) 10, false, List.of());
        return new RoutingPolicyPublicationService.CreateDraftCommand(
                RoutingPolicyPresetFixture.PRESET_POLICY_CODE, "标准商品供给路由", "空候选",
                now, now.plusDays(1), RoutingPolicyPresetFixture.withPublishedDefault(jdbc, List.of(empty)), 1L, 40, 30, 30);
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
            RoutingPolicyPublicationService.class, SupplierRoutingApplicationService.class, CurrentSupplyEligibilityReader.class,
            SupplierDailyQuotaAdminService.class})
    static class TestConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper().findAndRegisterModules();
        }
    }

    private record OfferFixture(Long offerId, Long offerVersionId,
                                Long connectorVersionId, Long inventorySourceId, long price) {
    }
}
