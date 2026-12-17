package com.aifuli.module.supplychain.tradecore.supply;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.UlidGenerator;
import com.aifuli.module.supplychain.infrastructure.ledger.DefaultAppendScheduleIdentityLedgerService;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import com.aifuli.module.supplychain.infrastructure.security.AdapterTypeAllowList;
import com.aifuli.module.supplychain.infrastructure.security.EnvironmentCredentialProvider;
import com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy;
import com.aifuli.module.supplychain.infrastructure.timer.DatabasePersistentTimer;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandlerRegistry;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.supplieradapter.metadata.AdapterMetadata;
import com.aifuli.module.supplychain.supplieradapter.metadata.AdapterMetadataRegistry;
import com.aifuli.module.supplychain.supplieradapter.metadata.Capability;
import com.aifuli.module.supplychain.supplieradapter.metadata.ClosedJsonSchemaValidator;
import com.aifuli.module.supplychain.supplieradapter.metadata.ExecutionProfileDefaults;
import com.aifuli.module.supplychain.supplieradapter.metadata.PublishedConnectorConfigurationResolver;
import com.aifuli.module.supplychain.supplieradapter.metadata.QnmGameOrderV1Metadata;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.catalog.domain.FulfillmentType;
import com.aifuli.module.supplychain.tradecore.supply.application.ConnectorPublicationService;
import com.aifuli.module.supplychain.tradecore.supply.application.ConnectorValidationRecordService;
import com.aifuli.module.supplychain.tradecore.supply.application.ConnectorValidationService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierConfigurationCommandService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierCooperativeProductService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierCooperativeProductService.DraftLine;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierCooperativeProductService.OfferListItem;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierOfferPublicationService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierOfferPublicationService.ListOnShelfCommand;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierOfferPublicationService.PublishOfferCommand;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierSupplyScopeService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierSupplyScopeService.ScopeLine;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.InventorySourceDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferVersionDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.InventorySourceMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierSupplyScopeMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferFulfillmentScore;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus;
import com.aifuli.module.supplychain.testsupport.ProductCenterTestConfiguration;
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
import org.testcontainers.containers.MySQLContainer;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 旧业务上下架入口迁移拒绝回归（真实MySQL+Liquibase），验证拒绝不写SKU/商业/执行事实。
 * 保留技术配置发布、乐观锁、冻结版本/绑定回滚及密钥不落库护栏；快照只由真实商业保存事务生成。
 * 设计见 {@code docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#53-旧合作状态与旧接口}。
 */
class OfferListOnShelfIntegrationTest {

    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain").withUsername("supply_chain").withPassword("supply_chain");

    private static final String EXTERNAL_JDBC_URL = System.getProperty("supply-chain.test.jdbc-url");
    private static final String TEST_SECRET = "integration-secret-must-not-enter-database";
    private static final String DIRECT_SKU = "SKU_001_100";
    // SKU 编码父段必须等于所属 SPU 的内部短序号：BOUND_SKU 挂在第二个 SPU（SPU_002，短序号 002）下，
    // 故为 SKU_002_001（ScopedBusinessCodeFormat 强校验父段一致）。
    private static final String BOUND_SKU = "SKU_002_001";
    private static final String DIRECT_EXTERNAL_CODE = "QNM-TELCO-100";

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
    void retiredShelfApiRejectsWithoutWritesWhileCommercialSaveOwnsCurrentFacts() {
        try (ConfigurableApplicationContext context = applicationContext()) {
            ProductCatalogCommandService catalog = context.getBean(ProductCatalogCommandService.class);
            SupplierConfigurationCommandService configuration =
                    context.getBean(SupplierConfigurationCommandService.class);
            ConnectorValidationService validation = context.getBean(ConnectorValidationService.class);
            ConnectorPublicationService publication = context.getBean(ConnectorPublicationService.class);
            SupplierSupplyScopeService scopes = context.getBean(SupplierSupplyScopeService.class);
            SupplierCooperativeProductService offers = context.getBean(SupplierCooperativeProductService.class);
            SupplierOfferPublicationService offerPublication =
                    context.getBean(SupplierOfferPublicationService.class);
            AdapterMetadataRegistry registry = context.getBean(AdapterMetadataRegistry.class);
            SupplierMapper supplierMapper = context.getBean(SupplierMapper.class);
            SupplierOfferMapper offerMapper = context.getBean(SupplierOfferMapper.class);
            SupplierOfferVersionMapper offerVersionMapper = context.getBean(SupplierOfferVersionMapper.class);
            InventorySourceMapper inventorySourceMapper = context.getBean(InventorySourceMapper.class);
            PlatformSkuMapper skuMapper = context.getBean(PlatformSkuMapper.class);
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(
                    "supplyChainDataSource", javax.sql.DataSource.class));

            ExecutionProfileDefaults qnmProfile =
                    registry.require(QnmGameOrderV1Metadata.TYPE).defaultExecutionProfile();

            // 目录：一个 SPU 下挂两条 SKU——直充（可履约）与账号绑定权益（QNM 未启用 BIND_BENEFIT，制造能力缺口）。
            seedCatalog(catalog);

            // 供应商 + 供货配置（EQUITY/EQUITY_PRODUCT/VIRTUAL_CARD，枚举名全等命中，无需类目树）。
            String supplierCode = configuration.createSupplier(
                    new SupplierConfigurationCommandService.CreateSupplierCommand(
                            null, "QNM", "QNM", "STANDARD_SUPPLIER", null, 1L));
            Long supplierId = supplierMapper.selectByCode(supplierCode).getId();
            scopes.replaceAll(supplierCode, List.of(new ScopeLine(
                    "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD", List.of("API_DIRECT"), 1_000L, 1L)), 1L);
            Long directSkuId = skuMapper.selectByCode(DIRECT_SKU).getId();

            // 技术菜单链路：凭据槽（ENV 引用）→ 连接器草稿 → 映射初始化 → 校验 → 发布（产出 C3 唯一已发布连接器版本）。
            String slotNo = configuration.createCredentialSlot(
                    new SupplierConfigurationCommandService.CreateCredentialSlotCommand(
                            "ENV", "env:QNM_TEST_USERKEY", "qnm-****", "v1", 1L));
            SupplierConfigurationCommandService.DraftConnectorResult draft =
                    configuration.createConnectorDraft(draft(
                            supplierCode, slotNo, QnmGameOrderV1Metadata.TYPE,
                            "https://api.qinameng.com", "{}", "PRIMARY"));
            configuration.initializeMappings(draft.connectorVersionId(), 1L);
            validation.validate(validate(draft.connectorVersionId()));
            publication.publish(new ConnectorPublicationService.PublishConnectorCommand(
                    draft.connectorNo(), draft.connectorVersionId(), 0L, 1L,
                    "B1 集成测试连接器发布", "trace-connector", null, null));

            var timersAfterConnectorPublish = jdbc.queryForList("SELECT id FROM sc_timer_task ORDER BY id", Long.class);
            var direct = new DraftLine(DIRECT_SKU, "FIXED", 9_700L, null, null, "API_DIRECT", 500L, 1L,
                    DIRECT_EXTERNAL_CODE);
            var bound = new DraftLine(BOUND_SKU, "FIXED", 8_800L, null, null, "API_DIRECT", 300L, 1L,
                    "QNM-BOUND-100");
            assertMissingCapability(() -> offers.createPublished(supplierCode, List.of(direct, bound), 1L));
            assertThat(offers.listLive(supplierCode)).isEmpty();
            assertThat(inventorySourceMapper.selectActiveBySupplierSkuAndType(supplierId, directSkuId, "REMOTE_ON_DEMAND")).isNull();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_external_sku_binding WHERE connector_id = "
                    + "(SELECT connector_id FROM sc_supplier_connector_version WHERE id = ?)",
                    Long.class, draft.connectorVersionId())).isZero();
            String directOfferNo = offers.createPublished(supplierCode, List.of(direct), 1L).getFirst();

            // 只为旧接口拒绝与移除兼容性准备历史未物化身份；新保存不能产生这个缺能力状态。
            String boundOfferNo = "OFR_LEGACY_BOUND";
            var scope = context.getBean(SupplierSupplyScopeMapper.class).selectBySupplierId(supplierId).getFirst();
            var now = context.getBean(SupplyChainDatabaseClock.class).now();
            offerMapper.insert(SupplierOfferDO.builder().offerNo(boundOfferNo).offerCode(BOUND_SKU + "_" + boundOfferNo)
                    .supplierId(supplierId).platformSkuId(skuMapper.selectByCode(BOUND_SKU).getId()).supplyScopeId(scope.getId())
                    .externalSkuCode(bound.externalSkuCode()).priceMode(bound.priceMode()).draftUnitPrice(bound.unitPriceCents())
                    .offerSupplyMode(bound.supplyMode()).draftMaxQuantity(bound.maxQuantity()).draftMinQuantity(bound.minQuantity())
                    .stabilityScore(OfferFulfillmentScore.DEFAULT).timelinessScore(OfferFulfillmentScore.DEFAULT)
                    .status(OfferStatus.PUBLISHED.getCode()).commercialRevision(1L).version(0L)
                    .createdBy(1L).updatedBy(1L).createdAt(now).updatedAt(now).build());

            // 旧接口不能再充当业务发布器；调用前后商业、SKU、执行快照、绑定、outbox均不改变。
            assertThat(offerMapper.selectPublishedBySupplierAndSku(supplierId, directSkuId)).hasSize(1);
            OfferListItem before = findItem(offers.page(supplierCode, null, null, null, 1, 20).getList(), directOfferNo);
            assertThat(before.fulfillmentStatus()).isEqualTo("READY");
            assertThat(before.currentVersionId()).isNotNull();
            assertThat(before.platformSkuStatus()).isEqualTo(CatalogEntityStatus.ACTIVE.getCode());
            assertThat(before.externalSkuCode()).isEqualTo(DIRECT_EXTERNAL_CODE);

            for (String table : List.of("sc_supplier_offer", "sc_platform_sku", "sc_supplier_offer_version",
                    "sc_supplier_external_sku_binding", "sc_inventory_source", "sc_outbox_event")) {
                var rows = jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id");
                for (String number : List.of(directOfferNo, boundOfferNo)) {
                    assertThatThrownBy(() -> offerPublication.listOnShelf(new ListOnShelfCommand(
                            supplierCode, number, null, 1L, "trace-legacy", null, null)))
                            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("合作保存");
                    for (OfferStatus target : List.of(OfferStatus.PUBLISHED, OfferStatus.SUSPENDED)) {
                        assertThatThrownBy(() -> offers.changeOfferStatus(supplierCode, number, target, 1L))
                                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("SKU");
                    }
                }
                assertThat(jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id")).isEqualTo(rows);
            }
            assertThat(offerMapper.selectByNo(boundOfferNo).getCurrentVersionId()).isNull();
            assertThat(offerMapper.selectByNo(boundOfferNo).getStatus()).isEqualTo(OfferStatus.PUBLISHED.getCode());

            SupplierOfferDO listed = offerMapper.selectByNo(directOfferNo);
            assertThat(listed.getCurrentVersionId()).isNotNull();
            assertThat(listed.getVersion()).isEqualTo(1L);
            assertThat(listed.getStatus()).isEqualTo(OfferStatus.PUBLISHED.getCode());

            SupplierOfferVersionDO version = offerVersionMapper.selectById(listed.getCurrentVersionId());
            assertThat(version.getExternalSkuCode()).isEqualTo(DIRECT_EXTERNAL_CODE);
            assertThat(version.getSupplierSettlementUnitPrice()).isEqualTo(9_700L);
            assertThat(version.getCurrency()).isEqualTo("CNY");
            assertThat(version.getMinQuantity()).isEqualTo(1L);
            assertThat(version.getMaxQuantity()).isEqualTo(500L);
            assertThat(version.getPrimaryCapabilityCode()).isEqualTo(Capability.CREATE_RECHARGE.name());
            assertThat(version.getCompletionMode()).isEqualTo(qnmProfile.completionMode().code());
            assertThat(version.getCreateIdempotencyMode()).isEqualTo(qnmProfile.createIdempotencyMode().code());
            assertThat(version.getUnknownResultPolicy()).isEqualTo(qnmProfile.unknownResultPolicy().code());
            assertThat(version.getPartialDeliveryMode()).isEqualTo(qnmProfile.partialDeliveryMode().code());
            assertThat(version.getResultMultiplicity()).isEqualTo(qnmProfile.resultMultiplicity().code());
            assertThat(version.getFulfillmentConfigJson()).isEqualTo(qnmProfile.fulfillmentConfigJson());
            assertThat(version.getValidFrom()).isNotNull();
            assertThat(version.getValidTo()).isNull();

            // c3 库存自动开通：ACTIVE + REMOTE_ON_DEMAND，外部来源编码继承身份行 externalSkuCode。
            InventorySourceDO source = inventorySourceMapper.selectActiveBySupplierSkuAndType(
                    supplierId, directSkuId, "REMOTE_ON_DEMAND");
            assertThat(source).isNotNull();
            assertThat(source.getExternalSourceCode()).isEqualTo(DIRECT_EXTERNAL_CODE);

            // binding upsert：一条身份行对应一条绑定。
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_external_sku_binding "
                    + "WHERE offer_id = ?", Long.class, listed.getId())).isEqualTo(1L);

            // 路由由跳过变命中（status==PUBLISHED 且 current_version_id 非空，§2 不变量 2）。
            assertThat(offerMapper.selectPublishedBySupplierAndSku(supplierId, directSkuId)).hasSize(1);
            OfferListItem ready = findItem(offers.page(supplierCode, null, null, null, 1, 20).getList(), directOfferNo);
            assertThat(ready.fulfillmentStatus()).isEqualTo("READY");
            assertThat(ready.currentVersionId()).isEqualTo(listed.getCurrentVersionId());
            assertThat(ready.offerVersion()).isEqualTo(1L);

            // ⑥ 乐观锁：以陈旧 expectedOfferVersion(0) 直接发布被拒（当前聚合版本已为 1）。
            assertThatThrownBy(() -> offerPublication.publish(stalePublish(
                    directOfferNo, 0L, draft.connectorVersionId(), source.getSourceNo(), qnmProfile)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("not publishable at the expected version");

            // 改价立即切换到新的执行快照，旧快照保持冻结；旧接口拒绝不得改变新指针。
            offers.updateCommercial(supplierCode, directOfferNo,
                    new DraftLine(DIRECT_SKU, "FIXED", 9_500L, null, null, "API_DIRECT", 500L, 1L,
                            DIRECT_EXTERNAL_CODE), 1L);
            SupplierOfferDO repriced = offerMapper.selectByNo(directOfferNo);
            assertThat(repriced.getCurrentVersionId()).isNotNull().isNotEqualTo(version.getId());
            assertThat(repriced.getDraftUnitPrice()).isEqualTo(9_500L);
            assertThat(offerVersionMapper.selectById(version.getId())).isEqualTo(version);
            assertThatThrownBy(() -> offerPublication.listOnShelf(new ListOnShelfCommand(
                    supplierCode, directOfferNo, null, 1L, "trace-relist", null, null)))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("已停用");
            assertThat(offerMapper.selectByNo(directOfferNo)).isEqualTo(repriced);
            SupplierOfferVersionDO secondVersion = offerVersionMapper.selectById(repriced.getCurrentVersionId());
            assertThat(secondVersion.getVersionNo()).isEqualTo(2);
            assertThat(secondVersion.getCommercialRevision()).isEqualTo(2L);
            assertThat(secondVersion.getSupplierSettlementUnitPrice()).isEqualTo(9_500L);
            assertThat(secondVersion.getExternalSkuCode()).isEqualTo(DIRECT_EXTERNAL_CODE);
            OfferListItem readyAgain = findItem(offers.page(supplierCode, null, null, null, 1, 20).getList(), directOfferNo);
            assertThat(readyAgain.fulfillmentStatus()).isEqualTo("READY");
            assertThat(readyAgain.offerVersion()).isEqualTo(repriced.getVersion());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_supplier_external_sku_binding "
                    + "WHERE offer_id = ?", Long.class, listed.getId())).isEqualTo(1L);

            // 旧无快照身份仍可移除并保留历史；同码不再能绕过新保存的能力校验。
            offers.retire(supplierCode, boundOfferNo, 1L);
            assertMissingCapability(() -> offers.createPublished(supplierCode, List.of(bound), 1L));
            assertThat(offerMapper.selectByNo(boundOfferNo).getStatus()).isEqualTo(OfferStatus.RETIRED.getCode());
            assertThat(offerMapper.selectByNo(boundOfferNo).getCurrentVersionId()).isNull();

            // 已具备能力的 SKU 同码重建时，商业事实与绑定同步回收，后段失败必须一起回滚。
            offers.retire(supplierCode, directOfferNo, 1L);
            org.springframework.transaction.support.TransactionTemplate rollback =
                    new org.springframework.transaction.support.TransactionTemplate(context.getBean(
                            "supplyChainTransactionManager", org.springframework.transaction.PlatformTransactionManager.class));
            rollback.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
            assertThatThrownBy(() -> rollback.executeWithoutResult(status -> {
                String number = offers.createPublished(supplierCode, List.of(new DraftLine(
                        DIRECT_SKU, "FIXED", 9_400L, null, null, "API_DIRECT", 500L, 1L, DIRECT_EXTERNAL_CODE)), 1L).getFirst();
                SupplierOfferDO pending = offerMapper.selectByNo(number);
                assertThat(pending.getCurrentVersionId()).isNotNull();
                assertThat(jdbc.queryForObject("SELECT offer_id FROM sc_supplier_external_sku_binding "
                        + "WHERE external_sku_code = ?", Long.class, DIRECT_EXTERNAL_CODE)).isEqualTo(pending.getId());
                throw new IllegalStateException("测试发布后续失败，必须恢复旧绑定");
            })).isInstanceOf(IllegalStateException.class).hasMessage("测试发布后续失败，必须恢复旧绑定");
            assertThat(jdbc.queryForObject("SELECT offer_id FROM sc_supplier_external_sku_binding "
                    + "WHERE external_sku_code = ?", Long.class, DIRECT_EXTERNAL_CODE)).isEqualTo(listed.getId());
            assertThat(offers.listLive(supplierCode)).isEmpty();
            String replacement = offers.createPublished(supplierCode, List.of(new DraftLine(
                    DIRECT_SKU, "FIXED", 9_400L, null, null, "API_DIRECT", 500L, 1L, DIRECT_EXTERNAL_CODE)), 1L).getFirst();
            SupplierOfferDO replacementOffer = offerMapper.selectByNo(replacement);
            assertThat(replacementOffer.getCurrentVersionId()).isNotNull();
            assertThat(jdbc.queryForObject("SELECT offer_id FROM sc_supplier_external_sku_binding "
                    + "WHERE external_sku_code = ?", Long.class, DIRECT_EXTERNAL_CODE))
                    .isEqualTo(replacementOffer.getId());
            assertThat(jdbc.queryForObject("SELECT offer_version_id FROM sc_supplier_external_sku_binding "
                    + "WHERE offer_id = ?", Long.class, replacementOffer.getId()))
                    .isEqualTo(replacementOffer.getCurrentVersionId());
            assertThat(offerMapper.selectByNo(directOfferNo).getStatus()).isEqualTo(OfferStatus.RETIRED.getCode());
            assertThat(offerVersionMapper.selectById(version.getId())).isEqualTo(version);
            assertThat(offerVersionMapper.selectById(secondVersion.getId())).isEqualTo(secondVersion);
            assertThat(offerMapper.selectPublishedBySupplierAndSku(supplierId, directSkuId))
                    .extracting(SupplierOfferDO::getId).containsExactly(replacementOffer.getId());
            assertThat(jdbc.queryForList("SELECT id FROM sc_timer_task ORDER BY id", Long.class))
                    .isEqualTo(timersAfterConnectorPublish);

            // 凭据密钥永不入库（F1-hybrid 护栏，§2 不变量 11）。
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sc_credential_slot "
                    + "WHERE secret_ref LIKE ?", Long.class, "%" + TEST_SECRET + "%")).isZero();
        }
    }

    private static OfferListItem findItem(List<OfferListItem> items, String offerNo) {
        return items.stream().filter(item -> offerNo.equals(item.offerNo())).findFirst().orElseThrow();
    }

    private static void assertMissingCapability(Runnable save) {
        assertThatThrownBy(save::run).isInstanceOf(ServiceException.class)
                .hasMessageContainingAll(BOUND_SKU, "启用匹配的履约能力", "重新发布连接器")
                .extracting(failure -> ((ServiceException) failure).getCode()).isEqualTo(1_050_001_209);
    }

    private static void seedCatalog(ProductCatalogCommandService catalog) {
        catalog.createBrand(new ProductCatalogCommandService.CreateBrandCommand(
                "BRD_001", "QNM 测试品牌", null, null, 0, 1L));
        catalog.changeBrandStatus("BRD_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createCategory(new ProductCatalogCommandService.CreateCategoryCommand(
                "CAT_001", "QNM 直充", null, 0, 1L));
        catalog.changeCategoryStatus("CAT_001", CatalogEntityStatus.ACTIVE, 1L);
        // SPU 履约类型决定其下 SKU 的履约类型（createSku 强校验 SKU.fulfillmentType 必须等于 SPU.fulfillmentType，
        // 见 ProductCatalogCommandService#createSku）。③ 直充 SKU 与 ④ 能力缺口 SKU 派生主能力不同
        // （DIRECT_RECHARGE→CREATE_RECHARGE 在 QNM 验证集内；ACCOUNT_BOUND_BENEFIT→BIND_BENEFIT 不在），
        // 故必须分属两个 fulfillmentType 不同的 SPU。设计见 §9 fulfillmentType→primaryCapability 单一映射。
        catalog.createSpu(new ProductCatalogCommandService.CreateSpuCommand(
                "SPU_001", "BRD_001", "CAT_001",
                "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD",
                "QNM 话费直充", null, null, "中台受理后不可自动退款或撤销",
                FulfillmentType.DIRECT_RECHARGE.name(), 1L));
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(
                DIRECT_SKU, "SPU_001", "话费直充 100 元", FulfillmentType.DIRECT_RECHARGE.name(),
                10_000L, "CNY", 1L));
        catalog.createSpu(new ProductCatalogCommandService.CreateSpuCommand(
                "SPU_002", "BRD_001", "CAT_001",
                "EQUITY", "EQUITY_PRODUCT", "VIRTUAL_CARD",
                "QNM 账号绑定权益", null, null, "中台受理后不可自动退款或撤销",
                FulfillmentType.ACCOUNT_BOUND_BENEFIT.name(), 1L));
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(
                BOUND_SKU, "SPU_002", "账号绑定权益 100 元", FulfillmentType.ACCOUNT_BOUND_BENEFIT.name(),
                10_000L, "CNY", 1L));
    }

    private static SupplierConfigurationCommandService.CreateConnectorDraftCommand draft(
            String supplierCode, String slotNo, String adapterType, String baseUrl, String config, String code) {
        return new SupplierConfigurationCommandService.CreateConnectorDraftCommand(
                supplierCode, code, adapterType, baseUrl, "qnm-user", slotNo, "V1",
                "/callbacks/qnm/game-order/v1", 3_000, 10_000, 100, 20, config, 1L);
    }

    private static ConnectorValidationService.ValidateConnectorCommand validate(Long versionId) {
        return new ConnectorValidationService.ValidateConnectorCommand(versionId,
                Set.of("ISSUE_ASSET", "CREATE_RECHARGE", "QUERY_ORDER",
                        "RECEIVE_CALLBACK", "QUERY_BALANCE"),
                Duration.ofMinutes(10), 1L, "验证 QNM 协议与凭证引用", "trace-validation");
    }

    /** ⑥ 陈旧版本直接发布：商业条款合法但 expectedOfferVersion 落后于当前聚合版本，应被乐观锁拒绝。 */
    private static PublishOfferCommand stalePublish(String offerNo, long expectedVersion, Long connectorVersionId,
                                                    String sourceNo, ExecutionProfileDefaults profile) {
        return new PublishOfferCommand(
                offerNo, expectedVersion, DIRECT_EXTERNAL_CODE, 9_500L, connectorVersionId, sourceNo,
                1L, 500L, 1L, Capability.CREATE_RECHARGE.name(),
                profile.completionMode().code(), profile.createIdempotencyMode().code(),
                profile.unknownResultPolicy().code(), profile.partialDeliveryMode().code(),
                profile.resultMultiplicity().code(), profile.fulfillmentConfigJson(),
                LocalDateTime.now(ZoneOffset.UTC), null, "陈旧版本重放", 1L,
                "trace-stale", null, null);
    }

    private ConfigurableApplicationContext applicationContext() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("aifuli.supply-chain.enabled", true);
        properties.put("aifuli.supply-chain.datasource.url", jdbcUrl());
        properties.put("aifuli.supply-chain.datasource.username", username());
        properties.put("aifuli.supply-chain.datasource.password", password());
        properties.put("aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver");
        properties.put("aifuli.supply-chain.connector.allowed-hosts", "api.qinameng.com");
        // §6.8 adapterType 白名单灰度闸门：Phase 1 仅放行 QNM（dogfood/集成测试），上架步骤 2 的 C3 候选据此过滤。
        properties.put("aifuli.supply-chain.connector.allowed-adapter-types", QnmGameOrderV1Metadata.TYPE);
        properties.put("QNM_TEST_USERKEY", TEST_SECRET);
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
    @Import({com.aifuli.module.supplychain.tradecore.supply.application.ConnectorCredentialBindingValidator.class,SupplyChainDataSourceConfiguration.class, UlidGenerator.class, BusinessNoGenerator.class,
            OutboxEventRepository.class, ProductCatalogCommandService.class, ProductCenterTestConfiguration.class,
            DatabasePersistentTimer.class, PersistentTimerHandlerRegistry.class,
            DefaultAppendScheduleIdentityLedgerService.class,
            QnmGameOrderV1Metadata.class, AdapterMetadataRegistry.class, ClosedJsonSchemaValidator.class,
            EnvironmentCredentialProvider.class, SupplierEndpointPolicy.class, AdapterTypeAllowList.class,
            SupplierConfigurationCommandService.class, ConnectorValidationRecordService.class,
            ConnectorValidationService.class, ConnectorPublicationService.class,
            SupplierOfferPublicationService.class, PublishedConnectorConfigurationResolver.class,
            SupplierSupplyScopeService.class, SupplierCooperativeProductService.class})
    static class TestConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper().findAndRegisterModules();
        }
    }
}
