package com.aifuli.module.supplychain.tradecore.supply;

import com.aifuli.framework.common.exception.ServiceException;
import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.UlidGenerator;
import com.aifuli.module.supplychain.infrastructure.security.AesGcmEnvelopeCrypto;
import com.aifuli.module.supplychain.interfaceapi.admin.SupplierAdminController;
import com.aifuli.module.supplychain.tradecore.catalog.application.CategoryCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.application.ProductCatalogCommandService;
import com.aifuli.module.supplychain.tradecore.catalog.domain.CatalogEntityStatus;
import com.aifuli.module.supplychain.tradecore.catalog.domain.FulfillmentType;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierCooperativeProductService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierCooperativeProductService.DraftLine;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierCooperativeProductService.OfferListItem;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierProfileCommandService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierProfileCommandService.ContactLine;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierProfileCommandService.CreateSupplierProfileCommand;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierProfileCommandService.UpdateSupplierProfileCommand;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierProfileQueryService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierProfileQueryService.SupplierDetail;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierSupplyScopeService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierSupplyScopeService.ScopeLine;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierSettlementAccountDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierSettlementLedgerDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierSettlementAccountMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierSettlementLedgerMapper;
import com.aifuli.module.supplychain.tradecore.supply.domain.OfferStatus;
import com.aifuli.module.supplychain.tradecore.supply.domain.SupplierStatus;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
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
import com.aifuli.module.supplychain.testsupport.CommercialOfferTestConfiguration;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.testcontainers.containers.MySQLContainer;

import java.time.LocalDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SUPPLIER_CREDIT_CODE_DUPLICATE;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SUPPLIER_OPENING_ALREADY_DONE;
import static com.aifuli.module.supplychain.error.SupplyChainErrorCodeConstants.SUPPLIER_SCOPE_CONFLICT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 供应商管理端建档、期初、供货配置与合作商品上架。
 *
 * <p>设计见 {@code docs/superpowers/specs/2026-08-28-supply-chain-prd-alignment-design.md#15-供应商管理端原型已确认}。</p>
 */
class SupplierAdminProfileIntegrationTest {

    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("supply_chain")
            .withUsername("supply_chain")
            .withPassword("supply_chain");

    private static final String EXTERNAL_JDBC_URL = System.getProperty("supply-chain.test.jdbc-url");
    private static final String KEY_BASE64 = Base64.getEncoder().encodeToString(new byte[32]);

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

    /**
     * 编号片段必须在真实 MySQL 分页前筛选；HTTP 多选与日期端点共同约束结果，归档行不能混入。
     * 设计见 docs/superpowers/specs/2026-09-02-supply-chain-admin-frontend-api-design.md#51-列表。
     */
    @Test
    void filtersSupplierCodeFragmentBeforePagingWithRepeatedStatusesAndIsoDates() throws Exception {
        try (ConfigurableApplicationContext context = applicationContext()) {
            var command = context.getBean(SupplierProfileCommandService.class);
            var query = context.getBean(SupplierProfileQueryService.class);
            var mapper = context.getBean(SupplierMapper.class);
            var codes = List.of("SPL_FILTER008_A", "OLD008NEXT", "SPL_FILTER008_ARCHIVED",
                    "SPL_FILTER009_A", "SPL_FILTER008_OLD", "SPL_FILTER008_BLACKLIST");
            var statuses = List.of(SupplierStatus.ACTIVE, SupplierStatus.SUSPENDED, SupplierStatus.ARCHIVED,
                    SupplierStatus.ACTIVE, SupplierStatus.ACTIVE, SupplierStatus.BLACKLIST);
            var from = LocalDateTime.of(2026, 10, 20, 0, 0);
            var to = LocalDateTime.of(2026, 10, 20, 23, 59, 59);
            var times = List.of(from, to, from.plusHours(12), from.plusHours(1), from.minusSeconds(1), from.plusHours(2));
            for (int i = 0; i < codes.size(); i++) {
                String generatedCode = command.create(createCommand("编号筛选夹具" + i, "FILTER-CREDIT-" + i, 0L));
                // 仅在独占测试库构造历史编号和确定时间，不修改生产编号生成或生命周期入口。
                mapper.update(null, new LambdaUpdateWrapper<SupplierDO>()
                        .eq(SupplierDO::getSupplierCode, generatedCode)
                        .set(SupplierDO::getSupplierCode, codes.get(i))
                        .set(SupplierDO::getStatus, statuses.get(i).getCode())
                        .set(SupplierDO::getUpdatedAt, times.get(i)));
            }
            var mvc = MockMvcBuilders.standaloneSetup(
                    new SupplierAdminController(null, query, null, null, null, null, null)).build();
            String path = "/supply-chain/suppliers";
            mvc.perform(get(path).param("supplierCode", "008"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data.total").value(4));
            for (String separator : List.of(" ", "T")) {
                for (int pageNo : List.of(1, 2)) {
                    mvc.perform(get(path).param("supplierCode", "008")
                                    .queryParam("status", "ACTIVE", "SUSPENDED")
                                    .queryParam("updatedFrom", "2026-10-20" + separator + "00:00:00")
                                    .queryParam("updatedTo", "2026-10-20" + separator + "23:59:59")
                                    .param("pageNo", String.valueOf(pageNo)).param("pageSize", "1"))
                            .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                            .andExpect(jsonPath("$.data.total").value(2))
                            .andExpect(jsonPath("$.data.list.length()").value(1))
                            .andExpect(jsonPath("$.data.list[0].supplierCode").value(codes.get(2 - pageNo)));
                }
                mvc.perform(get(path).param("supplierCode", "008")
                                .queryParam("updatedFrom", "2026-10-20" + separator + "00:00:01"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2));
                mvc.perform(get(path).param("supplierCode", "008")
                                .queryParam("updatedTo", "2026-10-20" + separator + "23:59:58"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(3));
            }
            mvc.perform(get(path).param("supplierCode", codes.getFirst()))
                    .andExpect(jsonPath("$.data.total").value(1))
                    .andExpect(jsonPath("$.data.list[0].supplierCode").value(codes.getFirst()));
            mvc.perform(get(path).param("supplierCode", "UNMATCHED-CODE"))
                    .andExpect(jsonPath("$.data.total").value(0))
                    .andExpect(jsonPath("$.data.list").isEmpty());
            mvc.perform(get(path).param("supplierCode", "008").param("view", "simple"))
                    .andExpect(jsonPath("$.data").isEmpty());
            mvc.perform(get(path).param("supplierCode", codes.getFirst()).param("view", "simple"))
                    .andExpect(jsonPath("$.data.length()").value(1))
                    .andExpect(jsonPath("$.data[0].supplierCode").value(codes.getFirst()));
            for (String invalid : List.of("2026-02-30 00:00:00", "2026/10/20 00:00:00")) {
                mvc.perform(get(path).queryParam("updatedFrom", invalid)).andExpect(status().isBadRequest());
                mvc.perform(get(path).queryParam("updatedTo", invalid)).andExpect(status().isBadRequest());
            }
        }
    }

    @Test
    void createsOpeningBalanceZeroAndRejectsSecondBalanceAndCountsDistinctSpu() {
        try (ConfigurableApplicationContext context = applicationContext()) {
            SupplierProfileCommandService command = context.getBean(SupplierProfileCommandService.class);
            SupplierProfileQueryService query = context.getBean(SupplierProfileQueryService.class);
            SupplierSupplyScopeService scopes = context.getBean(SupplierSupplyScopeService.class);
            SupplierCooperativeProductService offers = context.getBean(SupplierCooperativeProductService.class);
            ProductCatalogCommandService catalog = context.getBean(ProductCatalogCommandService.class);
            SupplierMapper supplierMapper = context.getBean(SupplierMapper.class);
            SupplierSettlementAccountMapper accountMapper =
                    context.getBean(SupplierSettlementAccountMapper.class);
            SupplierSettlementLedgerMapper ledgerMapper =
                    context.getBean(SupplierSettlementLedgerMapper.class);

            String supplierCode = command.create(createCommand("测试供应商", "91110000000000001X", 0L));
            assertThat(supplierCode).matches("SPL_[0-9]{3}");

            SupplierDO supplier = supplierMapper.selectByCode(supplierCode);
            assertThat(supplier.getSupplierType()).isEqualTo("STANDARD_SUPPLIER");
            assertThat(supplier.getStatus()).isEqualTo(SupplierStatus.ACTIVE.getCode());

            SupplierSettlementAccountDO account = accountMapper.selectBySupplierId(supplier.getId());
            assertThat(account.getBalance()).isZero();
            assertThat(account.getAccountNo()).startsWith("SSA_");
            List<SupplierSettlementLedgerDO> ledgers = ledgerMapper.selectList(
                    new LambdaQueryWrapper<SupplierSettlementLedgerDO>()
                            .eq(SupplierSettlementLedgerDO::getAccountId, account.getId()));
            assertThat(ledgers).hasSize(1);
            assertThat(ledgers.getFirst().getEntryKey())
                    .isEqualTo("OPENING_BALANCE:" + supplier.getId() + ":CNY");
            assertThat(ledgers.getFirst().getBalanceDelta()).isZero();
            assertThat(ledgers.getFirst().getAuditNote()).isEqualTo("供应商建档期初");

            SupplierDetail detail = query.get(supplierCode);
            assertThat(detail.settlementBalanceCents()).isZero();
            assertThat(detail.accountBalanceCents()).isZero();
            assertThat(detail.deliveryRegions()).isEmpty();
            assertThat(detail.bankAccount()).isEqualTo("6222021234567890");
            assertThat(detail.legalPersonMobile()).isEqualTo("13900139000");
            assertThat(detail.id()).isEqualTo(supplier.getId());
            // createCommand 通过单列 licenseFileKey 回填，详情数组应含同一 fileKey
            assertThat(detail.licenseFileKeys()).containsExactly("license-key-1");
            assertThat(detail.licenseFileKey()).isEqualTo("license-key-1");

            String licensedCode = command.create(createCommand("证件供应商", "91110000000000002X", 0L,
                    List.of("license-key-a", "license-key-b"), null));
            SupplierDetail licensed = query.get(licensedCode);
            assertThat(licensed.id()).isNotNull();
            assertThat(licensed.licenseFileKeys()).containsExactly("license-key-a", "license-key-b");
            assertThat(licensed.qualificationFileKeys()).isEmpty();

            assertThatThrownBy(() -> command.update(updateCommand(supplierCode, "测试供应商",
                    "91110000000000001X", 0L)))
                    .isInstanceOf(ServiceException.class)
                    .extracting(ex -> ((ServiceException) ex).getCode())
                    .isEqualTo(SUPPLIER_OPENING_ALREADY_DONE.getCode());

            command.update(updateCommand(supplierCode, "测试供应商", "91110000000000001X", null));
            SupplierDetail afterUpdate = query.get(supplierCode);
            assertThat(afterUpdate.licenseFileKey()).isEqualTo("license-key-1");
            assertThat(afterUpdate.licenseFileKeys()).containsExactly("license-key-1");
            assertThat(afterUpdate.idFrontFileKey()).isEqualTo("id-front-key");
            assertThat(afterUpdate.legalPersonIdNo()).isEqualTo("0005");
            assertThat(afterUpdate.onboardedAt().getYear()).isGreaterThan(2020);

            assertThatThrownBy(() -> command.create(createCommand("测试供应商", "91110000000000001X", 0L)))
                    .isInstanceOf(ServiceException.class)
                    .extracting(ex -> ((ServiceException) ex).getCode())
                    .isEqualTo(SUPPLIER_CREDIT_CODE_DUPLICATE.getCode());

            command.changeStatus(supplierCode, SupplierStatus.BLACKLIST, 1L);
            command.changeStatus(supplierCode, SupplierStatus.ACTIVE, 1L);

            seedCatalog(catalog, context.getBean(CategoryCommandService.class));
            scopes.replaceAll(supplierCode, List.of(new ScopeLine(
                    "MOVIE", "MOVIE", "MOVIE_TICKET", List.of("API_DIRECT", "H5"), 100L, 101L)), 1L);
            var savedScopes = query.listSupplyScopes(supplierCode);
            assertThat(savedScopes).hasSize(1);
            assertThat(savedScopes.getFirst().supplyModes()).containsExactly("API_DIRECT", "H5");
            assertThat(savedScopes.getFirst().minQuantity()).isEqualTo(101L);

            assertThatThrownBy(() -> scopes.replaceAll(supplierCode, List.of(
                    new ScopeLine("MOVIE", "MOVIE", "MOVIE_TICKET", List.of("API_DIRECT"), 100L, 1L),
                    new ScopeLine("MOVIE", "MOVIE", "MOVIE_TICKET", List.of("H5"), 50L, 1L)), 1L))
                    .isInstanceOf(ServiceException.class)
                    .extracting(ex -> ((ServiceException) ex).getCode())
                    .isEqualTo(SUPPLIER_SCOPE_CONFLICT.getCode());

            CommercialOfferTestConfiguration.publishDirectRechargeConnector(context, supplierCode);
            List<String> offerNos = offers.createDrafts(supplierCode, List.of(
                    new DraftLine("SKU_001_100", "FIXED", 9_800L, null, null, "API_DIRECT", 100L, 1L, "QNM-SKU-001-100"),
                    new DraftLine("SKU_001_200", "FIXED", 19_800L, null, null, "API_DIRECT", 50L, 1L, "QNM-SKU-001-200")), 1L);
            assertThat(offerNos).hasSize(2);
            SupplierDetail afterOffers = query.get(supplierCode);
            assertThat(afterOffers.spuCount()).isEqualTo(1L);

            assertThatThrownBy(() -> offers.createDrafts(supplierCode, List.of(
                    new DraftLine("SKU_001_100", "FIXED", 9_800L, null, null, "API_DIRECT", 100L, 1L, "QNM-SKU-001-100")), 1L))
                    .isInstanceOf(ServiceException.class)
                    .extracting(ex -> ((ServiceException) ex).getCode())
                    .isEqualTo(SUPPLIER_SCOPE_CONFLICT.getCode());

            offers.retire(supplierCode, offerNos.getFirst(), 1L);
            var remainingPage = offers.page(supplierCode, null, null, null, 1, 20);
            assertThat(remainingPage.getList()).extracting(OfferListItem::offerNo)
                    .doesNotContain(offerNos.getFirst());

            List<String> readded = offers.createDrafts(supplierCode, List.of(
                    // 重加商业保存即生效，但不恢复已下架SKU；旧退役身份与冻结版本继续保留。
                    // 设计见docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#53-旧合作状态与旧接口。
                    new DraftLine("SKU_001_100", "FIXED", 9_500L, null, null, "API_DIRECT", 80L, 1L, "QNM-SKU-001-100-RE")), 1L);
            assertThat(readded).hasSize(1);
            List<SupplierOfferDO> live = offers.listLive(supplierCode);
            assertThat(live).hasSize(2);
            assertThat(live).extracting(SupplierOfferDO::getStatus)
                    .containsOnly(OfferStatus.PUBLISHED.getCode());
            assertThat(live).allSatisfy(offer -> assertThat(offer.getCurrentVersionId()).isNotNull());

            String patchOfferNo = offerNos.get(1);
            var offerMapper = context.getBean(SupplierOfferMapper.class);
            var beforePatch = offerMapper.selectByNo(patchOfferNo);
            for (OfferStatus target : List.of(OfferStatus.SUSPENDED, OfferStatus.PUBLISHED)) {
                assertThatThrownBy(() -> offers.changeOfferStatus(supplierCode, patchOfferNo, target, 1L))
                        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("合作保存");
            }
            assertThat(offerMapper.selectByNo(patchOfferNo)).isEqualTo(beforePatch);
            assertThat(offers.listLive(supplierCode)).filteredOn(row -> patchOfferNo.equals(row.getOfferNo()))
                    .extracting(SupplierOfferDO::getStatus)
                    .containsExactly(OfferStatus.PUBLISHED.getCode());
            var currentItems = offers.page(supplierCode, null, null, null, 1, 20).getList();
            assertThat(currentItems).filteredOn(item -> readded.getFirst().equals(item.offerNo()))
                    .extracting(OfferListItem::platformSkuStatus).containsExactly(CatalogEntityStatus.INACTIVE.getCode());
        }
    }

    private static void seedCatalog(ProductCatalogCommandService catalog, CategoryCommandService categories) {
        catalog.createBrand(new ProductCatalogCommandService.CreateBrandCommand(
                "BRD_001", "影院品牌", null, null, 0, 1L));
        catalog.changeBrandStatus("BRD_001", CatalogEntityStatus.ACTIVE, 1L);
        categories.create(new CategoryCommandService.CreateCommand(
                "CAT_001", "权益商品", "MOVIE", null, null, 0, (short) 1,
                CatalogEntityStatus.DRAFT.getCode(), 1L));
        catalog.changeCategoryStatus("CAT_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createCategory(new ProductCatalogCommandService.CreateCategoryCommand(
                "CAT_001_001", "卡券", "CAT_001", 0, 1L));
        catalog.changeCategoryStatus("CAT_001_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createCategory(new ProductCatalogCommandService.CreateCategoryCommand(
                "CAT_002_001", "电影快充", "CAT_001_001", 0, 1L));
        catalog.changeCategoryStatus("CAT_002_001", CatalogEntityStatus.ACTIVE, 1L);
        catalog.createSpu(new ProductCatalogCommandService.CreateSpuCommand(
                "SPU_001", "BRD_001", "CAT_002_001",
                "MOVIE", "MOVIE", "MOVIE_TICKET",
                "电影票", null, null, null, 1L));
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(
                "SKU_001_100", "SPU_001", "电影票 100", FulfillmentType.DIRECT_RECHARGE.name(),
                10_000L, "CNY", 1L));
        catalog.createSku(new ProductCatalogCommandService.CreateSkuCommand(
                "SKU_001_200", "SPU_001", "电影票 200", FulfillmentType.DIRECT_RECHARGE.name(),
                20_000L, "CNY", 1L));
    }

    private static CreateSupplierProfileCommand createCommand(String name, String creditCode, long opening) {
        return createCommand(name, creditCode, opening, null, null);
    }

    private static CreateSupplierProfileCommand createCommand(String name, String creditCode, long opening,
                                                              List<String> licenseFileKeys,
                                                              List<String> qualificationFileKeys) {
        return new CreateSupplierProfileCommand(
                name,
                List.of(new ContactLine("张三", "13800138000", "a@b.c")),
                "NATIONWIDE",
                List.of(),
                Boolean.FALSE,
                null,
                null,
                null,
                7,
                null,
                java.time.LocalDateTime.of(1970, 1, 1, 0, 0),
                SupplierStatus.ACTIVE,
                null,
                "测试科技有限公司",
                creditCode,
                "李四",
                "0005",
                "13900139000",
                "上海市浦东新区",
                "测试银行",
                "6222021234567890",
                "license-key-1",
                "id-front-key",
                "id-back-key",
                null,
                licenseFileKeys,
                qualificationFileKeys,
                opening,
                1L,
                "supplier-admin-it");
    }

    private static UpdateSupplierProfileCommand updateCommand(String supplierCode, String name,
                                                              String creditCode, Long opening) {
        return new UpdateSupplierProfileCommand(
                supplierCode,
                name,
                List.of(new ContactLine("张三", "13800138000", "a@b.c")),
                "NATIONWIDE",
                List.of(),
                Boolean.FALSE,
                null,
                null,
                null,
                7,
                null,
                java.time.LocalDateTime.of(1970, 1, 1, 0, 0),
                null,
                "测试科技有限公司",
                creditCode,
                "李四",
                "0005",
                "13900139000",
                "上海市浦东新区",
                "测试银行",
                "6222021234567890",
                "license-key-1",
                "id-front-key",
                "id-back-key",
                null,
                null,
                null,
                opening,
                1L);
    }

    private ConfigurableApplicationContext applicationContext() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("aifuli.supply-chain.enabled", true);
        properties.put("aifuli.supply-chain.datasource.url", jdbcUrl());
        properties.put("aifuli.supply-chain.datasource.username", username());
        properties.put("aifuli.supply-chain.datasource.password", password());
        properties.put("aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver");
        properties.put("aifuli.supply-chain.security.key-version", "test-v1");
        properties.put("aifuli.supply-chain.security.envelope-key-base64", KEY_BASE64);
        properties.put("aifuli.supply-chain.security.fingerprint-key-base64", KEY_BASE64);
        return new SpringApplicationBuilder(TestConfiguration.class)
                .web(WebApplicationType.NONE)
                .properties(CommercialOfferTestConfiguration.connectorProperties())
                .properties(properties)
                .run();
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
            AesGcmEnvelopeCrypto.class, ProductCatalogCommandService.class, CommercialOfferTestConfiguration.class,
            SupplierProfileCommandService.class, SupplierProfileQueryService.class,
            SupplierSupplyScopeService.class, SupplierCooperativeProductService.class})
    static class TestConfiguration {
        @Bean ObjectMapper objectMapper() { return new ObjectMapper().findAndRegisterModules(); }
    }
}
