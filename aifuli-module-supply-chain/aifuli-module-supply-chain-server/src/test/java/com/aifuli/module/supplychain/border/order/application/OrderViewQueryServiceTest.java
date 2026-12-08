package com.aifuli.module.supplychain.border.order.application;

import com.aifuli.framework.common.pojo.PageParam;
import com.aifuli.framework.common.pojo.PageResult;
import com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.BOrderDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentAssetDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentRequestDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.BOrderMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentAssetMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentRequestMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.SensitiveAccessAuditMapper;
import com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentAssetStatus;
import com.aifuli.module.supplychain.border.order.dal.dataobject.SupplyChainOrderDO;
import com.aifuli.module.supplychain.border.order.dal.mysql.OrderStatusLogMapper;
import com.aifuli.module.supplychain.border.order.dal.mysql.SupplyChainOrderMapper;
import com.aifuli.module.supplychain.border.order.domain.BOrderFulfillmentStatus;
import com.aifuli.module.supplychain.border.order.domain.SupplyChainOrderTypes;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.BuyerSkuPricingVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.ProjectSkuPricingVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.StandardPricingQuoteDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.BuyerSkuPricingVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.ProjectSkuPricingVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.StandardPricingQuoteMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 订单视图的编号投影契约：采购商单号属于总单，供应商摘要保持内部尝试身份。
 * 设计：docs/superpowers/specs/2026-09-23-order-frontend-alignment-and-routing-prd-model-design.md#321-订单编号回显修订2026-10-14。
 */
@ExtendWith(MockitoExtension.class)
class OrderViewQueryServiceTest {
    @Mock SupplyChainOrderMapper orders;
    @Mock BOrderMapper attempts;
    @Mock SupplierMapper suppliers;
    @Mock FulfillmentRequestMapper requests;
    @Mock FulfillmentAssetMapper assets;
    @Mock EnvelopeCryptoPort envelopeCrypto;
    @Mock SensitiveAccessAuditMapper auditMapper;
    @Mock BusinessNoGenerator businessNoGenerator;
    @Mock SupplyChainDatabaseClock clock;
    @Mock OrderFailureViewQuery failureViews;
    @Mock OrderStatusLogMapper statusLogs;
    @Mock StandardPricingQuoteMapper quotes;
    @Mock ProjectSkuPricingVersionMapper projectVersions;
    @Mock BuyerSkuPricingVersionMapper buyerVersions;
    @Mock PlatformSkuMapper skus;
    @Mock SupplierOfferMapper offers;
    @InjectMocks OrderViewQueryService service;

    @Spy private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @ParameterizedTest
    @CsvSource({"LEGACY,cardInfos,old-no,old-secret", "CARD_CODE_SECRET,cardInfos,v1-no,v1-secret",
            "VOUCHER_CODE,ticketCodes,v1-code,", "VOUCHER_URL,pickupCodes,https://example.invalid/redeem?a=1,"})
    void platformDetailReadsV1AndLegacyFulfillmentAssets(String type, String field, String value, String secret) {
        String storedType = "LEGACY".equals(type) ? "CARD_CODE_SECRET" : type;
        LocalDateTime expiry = LocalDateTime.of(2029, 9, 8, 0, 0);
        String payload = switch (type) {
            case "LEGACY" -> """
                    {"cardCode":"old-no","cardSecret":"old-secret"}
                    """;
            default -> """
                    {"cardshopPayloadVersion":1,"cardshopAsset":{
                      "sequence_no":1,"asset_id":"test-owner:1","asset_type":"%s","delivery_schema_version":"1",
                      "card_code":%s,"card_secret":%s,"voucher_code":%s,"voucher_url":%s,
                      "validity_unknown":false,"valid_until":"2029-09-07T16:00:00Z","validity_rule":"单卡有效期"}}
                    """.formatted(type, "CARD_CODE_SECRET".equals(type) ? "\"v1-no\"" : "null",
                    "CARD_CODE_SECRET".equals(type) ? "\"v1-secret\"" : "null",
                    "VOUCHER_CODE".equals(type) ? "\"v1-code\"" : "null",
                    "VOUCHER_URL".equals(type) ? "\"https://example.invalid/redeem?a=1\"" : "null");
        };
        when(orders.selectByOrderNo("PLATFORM_A")).thenReturn(order(1L, "PLATFORM_A", "BUYER_A"));
        when(requests.selectByOrderId(1L)).thenReturn(FulfillmentRequestDO.builder().id(2L).build());
        byte[] ciphertext = {1};
        when(assets.selectListByFulfillmentRequestId(2L)).thenReturn(List.of(FulfillmentAssetDO.builder()
                .id(3L).bOrderId(11L).sequenceNo(1).assetType(storedType).externalAssetId("test-owner:1")
                .validUntil(expiry).encryptedPayload(ciphertext).keyVersion("test")
                .lifecycleStatus(FulfillmentAssetStatus.AVAILABLE.getCode()).build()));
        when(envelopeCrypto.decrypt(ciphertext, "test", ("11|1|" + storedType).getBytes(StandardCharsets.UTF_8)))
                .thenReturn(payload.getBytes(StandardCharsets.UTF_8));

        var item = service.get("PLATFORM_A", "PLATFORM", 9001L).items().getFirst();
        if ("cardInfos".equals(field)) {
            assertThat(item.cardInfos()).singleElement().satisfies(card -> {
                assertThat(card.cardCode()).isEqualTo(value);
                assertThat(card.cardSecret()).isEqualTo(secret);
                assertThat(card.validUntil()).isEqualTo(expiry);
            });
        } else {
            assertThat("ticketCodes".equals(field) ? item.ticketCode() : item.pickupCode()).containsExactly(value);
        }
    }

    @Test
    void pageKeepsEachBuyerNumberIncludingOrdersWithoutAttemptsAndMissingNumbers() {
        var first = order(1L, "PLATFORM_A", "BUYER_A");
        var second = order(2L, "PLATFORM_B", "BUYER_B");
        var legacy = order(3L, "PLATFORM_LEGACY", null);
        when(orders.selectPage(any(PageParam.class), any(Wrapper.class)))
                .thenReturn(new PageResult<>(List.of(first, second, legacy), 3L));
        when(attempts.selectList(any(Wrapper.class))).thenReturn(List.of(attempt()));

        var page = service.page(new OrderViewQueryService.OrderViewPageQuery(
                null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, 1, 20, null));
        JsonNode rows = json.valueToTree(page.getList());

        assertThat(rows.get(0).path("distributorOrderNo").textValue()).isEqualTo("BUYER_A");
        assertThat(rows.get(1).path("distributorOrderNo").textValue()).isEqualTo("BUYER_B");
        assertThat(rows.get(1).path("supplierOrders")).isEmpty();
        assertThat(rows.get(2).has("distributorOrderNo")).isTrue();
        assertThat(rows.get(2).path("distributorOrderNo").isNull()).isTrue();
        assertThat(rows.get(0).path("supplierOrders").get(0).path("supplierOrderNo").textValue())
                .isEqualTo("BO_ATTEMPT_A");
    }

    @Test
    void bothDetailViewsKeepTheBuyerNumberAndDoNotReplaceAttemptNumberWithExternalNumber() {
        var order = order(1L, "PLATFORM_A", "BUYER_A");
        order.setBuyerSettlementAmount(2250L);
        var attempt = attempt();
        when(orders.selectByOrderNo("PLATFORM_A")).thenReturn(order);
        when(orders.selectById(1L)).thenReturn(order);
        when(attempts.selectOne(any(Wrapper.class))).thenReturn(attempt);
        when(attempts.selectList(any(Wrapper.class))).thenReturn(List.of(attempt));

        for (var view : List.of(service.get("PLATFORM_A", "PLATFORM", 9001L),
                service.get("BO_ATTEMPT_A", "SUPPLIER", 9001L))) {
            JsonNode result = json.valueToTree(view);
            assertThat(result.path("distributorOrderNo").textValue()).isEqualTo("BUYER_A");
            assertThat(result.path("orderNo").textValue()).isEqualTo("PLATFORM_A");
            assertThat(result.path("supplierOrders").get(0).path("supplierOrderNo").textValue())
                    .isEqualTo("BO_ATTEMPT_A");
            assertThat(result.path("projectPayAmount").longValue()).isEqualTo(2250L);
            assertThat(result.path("distributorPayAmount").longValue()).isEqualTo(2250L);
        }
    }

    @Test
    void onlyPlatformDetailReturnsTheOrdersCurrentSkuImageWhileKeepingItsNameSnapshot() {
        var order = order(1L, "PLATFORM_A", "BUYER_A");
        order.setPlatformSkuId(101L);
        order.setSkuNameSnapshot("下单时的商品名");
        when(orders.selectByOrderNo("PLATFORM_A")).thenReturn(order);
        when(orders.selectById(1L)).thenReturn(order);
        when(attempts.selectOne(any(Wrapper.class))).thenReturn(attempt());
        when(orders.selectPage(any(PageParam.class), any(Wrapper.class)))
                .thenReturn(new PageResult<>(List.of(order), 1L));
        when(skus.selectBatchIds(Set.of(101L))).thenReturn(List.of(PlatformSkuDO.builder().id(101L)
                .skuName("当前商品名").mainImageUrl("https://example.com/sku-main.png").build()));

        JsonNode platform = json.valueToTree(service.get("PLATFORM_A", "PLATFORM", 9001L));
        assertThat(platform.at("/items/0/mainImageUrl").textValue()).isEqualTo("https://example.com/sku-main.png");
        assertThat(platform.at("/items/0/skuName").textValue()).isEqualTo("下单时的商品名");

        JsonNode supplier = json.valueToTree(service.get("BO_ATTEMPT_A", "SUPPLIER", 9001L));
        var page = service.page(new OrderViewQueryService.OrderViewPageQuery(
                null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, 1, 20, null));
        JsonNode pageRows = json.valueToTree(page.getList());
        assertThat(supplier.at("/items/0/mainImageUrl").isNull()).isTrue();
        assertThat(pageRows.at("/0/items/0/mainImageUrl").isNull()).isTrue();
    }

    @Test
    void platformDetailReturnsNullImageWhenSkuIsMissingOrHasNoImage() {
        var order = order(1L, "PLATFORM_A", "BUYER_A");
        order.setPlatformSkuId(101L);
        when(orders.selectByOrderNo("PLATFORM_A")).thenReturn(order);
        when(skus.selectBatchIds(Set.of(101L))).thenReturn(List.of(),
                List.of(PlatformSkuDO.builder().id(101L).build()));

        for (int i = 0; i < 2; i++) {
            JsonNode result = json.valueToTree(service.get("PLATFORM_A", "PLATFORM", 9001L));
            assertThat(result.at("/items/0/mainImageUrl").isNull()).isTrue();
        }
    }

    @ParameterizedTest
    @CsvSource(value = {"false,2250,2250", "true,2500,NULL", "false,0,0"}, nullValues = "NULL")
    void detailReadsFrozenBaseAndExplicitProjectPrice(boolean inherited, long finalPrice, Long exclusivePrice) {
        var order = order(1L, "PLATFORM_A", "BUYER_A");
        order.setPricingQuoteId(101L);
        order.setBuyerSettlementAmount(finalPrice);
        when(orders.selectByOrderNo("PLATFORM_A")).thenReturn(order);
        when(quotes.selectBatchIds(any())).thenReturn(List.of(StandardPricingQuoteDO.builder()
                .id(101L).projectPricingVersionId(201L).distributionUnitPriceCents(finalPrice).build()));
        when(projectVersions.selectById(201L)).thenReturn(ProjectSkuPricingVersionDO.builder()
                .id(201L).buyerPricingVersionId(301L).distributionPriceCents(finalPrice)
                .supplyPriceCents(100L).overrideJson("{\"distributionInherited\":" + inherited + "}").build());
        when(buyerVersions.selectById(301L)).thenReturn(BuyerSkuPricingVersionDO.builder()
                .id(301L).distributionPriceCents(2500L).build());

        JsonNode result = json.valueToTree(service.get("PLATFORM_A", "PLATFORM", 9001L));
        JsonNode item = result.path("items").get(0);
        assertThat(item.path("baseDistPrice").longValue()).isEqualTo(2500L);
        assertThat(item.path("distPrice").longValue()).isEqualTo(finalPrice);
        assertThat(result.path("distPrice").longValue()).isEqualTo(finalPrice);
        assertThat(result.path("projectPayAmount").longValue()).isEqualTo(finalPrice);
        if (exclusivePrice == null) assertThat(item.path("projectPrice").isNull()).isTrue();
        else assertThat(item.path("projectPrice").longValue()).isEqualTo(exclusivePrice);
        assertThat(item.path("supplyPrice").isNull()).isTrue();

        JsonNode replay = json.valueToTree(service.get("PLATFORM_A", "PLATFORM", 9001L));
        assertThat(replay).isEqualTo(result);
    }

    @Test
    void platformSuccessAndSupplierDetailUseTheirOwnAttemptUnitPriceAndName() {
        var order = order(1L, "PLATFORM_A", "BUYER_A");
        order.setDisplaySupplierName("首次供应商");
        order.setQuantity(5L);
        var failed = pricedAttempt(11L, 1, 41L, BOrderFulfillmentStatus.FAILED, 1900L);
        failed.setOfferId(71L);
        when(offers.selectById(71L)).thenReturn(SupplierOfferDO.builder()
                .id(71L).offerSupplyMode("H5_DIRECT").build());
        var succeeded = pricedAttempt(12L, 2, 42L, BOrderFulfillmentStatus.SUCCEEDED, 1800L);
        when(orders.selectByOrderNo("PLATFORM_A")).thenReturn(order);
        when(orders.selectById(1L)).thenReturn(order);
        when(attempts.selectList(any(Wrapper.class))).thenReturn(List.of(failed, succeeded));
        when(attempts.selectOne(any(Wrapper.class))).thenReturn(failed);
        var supplierA = SupplierDO.builder().id(41L).supplierName("供应商甲").build();
        var supplierB = SupplierDO.builder().id(42L).supplierName("供应商乙").build();
        when(suppliers.selectBatchIds(any())).thenReturn(List.of(supplierA, supplierB));
        when(suppliers.selectById(41L)).thenReturn(supplierA);

        JsonNode platform = json.valueToTree(service.get("PLATFORM_A", "PLATFORM", 9001L));
        assertThat(platform.path("supplierName").textValue()).isEqualTo("供应商乙");
        assertThat(platform.path("items").get(0).path("supplyPrice").longValue()).isEqualTo(1800L);
        assertThat(platform.path("supplierOrders").size()).isEqualTo(2);
        JsonNode supplier = json.valueToTree(service.get(failed.getBOrderNo(), "SUPPLIER", 9001L));
        assertThat(supplier.path("supplierName").textValue()).isEqualTo("供应商甲");
        assertThat(supplier.path("supplyMode").textValue()).isEqualTo("H5_DIRECT");
        assertThat(supplier.path("items").get(0).path("supplyPrice").longValue()).isEqualTo(1900L);
        assertThat(order.getDisplaySupplierName()).isEqualTo("首次供应商");
    }

    @Test
    void processingAndManualUseRequestPointerRatherThanLastRowOrStaleActiveFlags() {
        var order = order(1L, "PLATFORM_A", "BUYER_A");
        order.setOrderStatus(SupplyChainOrderStatus.PROCESSING.getCode());
        order.setDisplaySupplierName("首次供应商");
        var old = pricedAttempt(11L, 1, 41L, BOrderFulfillmentStatus.FAILED, 1900L);
        var current = pricedAttempt(12L, 2, 42L, BOrderFulfillmentStatus.PROCESSING, 1750L);
        var laterHistory = pricedAttempt(13L, 3, 41L, BOrderFulfillmentStatus.FAILED, 2000L);
        when(orders.selectByOrderNo("PLATFORM_A")).thenReturn(order);
        when(attempts.selectList(any(Wrapper.class))).thenReturn(List.of(old, current, laterHistory));
        when(suppliers.selectBatchIds(any())).thenReturn(List.of(
                SupplierDO.builder().id(41L).supplierName("供应商甲").build(),
                SupplierDO.builder().id(42L).supplierName("供应商乙").build()));
        var request = FulfillmentRequestDO.builder().orderId(1L).activeBOrderId(12L).build();
        when(requests.selectByOrderId(1L)).thenReturn(request);

        JsonNode result = json.valueToTree(service.get("PLATFORM_A", "PLATFORM", 9001L));
        assertThat(result.path("supplierName").textValue()).isEqualTo("供应商乙");
        assertThat(result.path("items").get(0).path("supplyPrice").longValue()).isEqualTo(1750L);
        order.setOrderStatus(SupplyChainOrderStatus.MANUAL.getCode());
        current.setFulfillmentStatus(BOrderFulfillmentStatus.SUCCEEDED.getCode());
        var summary = new OrderFailureViewQuery.View(
                null, null, 8750L, 8750L, 0L, "CASE_CURRENT", null, "SUCCESS");
        when(failureViews.read(any())).thenAnswer(invocation -> invocation.getArgument(0) == current ? summary : null);
        JsonNode manual = json.valueToTree(service.get("PLATFORM_A", "PLATFORM", 9001L));
        assertThat(manual.path("supplierName").textValue()).isEqualTo("供应商乙");
        assertThat(manual.path("items").get(0).path("supplyPrice").longValue()).isEqualTo(1750L);
        assertThat(manual.path("supplierOrders").get(1).path("failureClosure").path("caseNo").textValue())
                .isEqualTo("CASE_CURRENT");
        request.setActiveBOrderId(999L);
        JsonNode unknown = json.valueToTree(service.get("PLATFORM_A", "PLATFORM", 9001L));
        assertThat(unknown.path("items").get(0).path("supplyPrice").isNull()).isTrue();
        assertThat(unknown.path("supplierName").isNull()).isTrue();
    }

    @Test
    void failedOrderUsesLastAttemptAndLegacyPricesStayNullInsteadOfZero() {
        var order = order(1L, "PLATFORM_A", "BUYER_A");
        order.setOrderStatus(SupplyChainOrderStatus.FAILED.getCode());
        when(requests.selectByOrderId(1L)).thenReturn(FulfillmentRequestDO.builder().orderId(1L).build());
        var history = pricedAttempt(12L, 2, null, BOrderFulfillmentStatus.FAILED, 1700L);
        history.setActiveFlag(null);
        history.setTerminalReasonCode("MANUAL_CONFIRMED_FAILURE");
        var summary = new OrderFailureViewQuery.View(
                "MANUAL_CONFIRMED_FAILURE", null, 8500L, null, null, "CASE_HISTORY", null, "SUCCESS");
        when(failureViews.read(any())).thenAnswer(invocation -> invocation.getArgument(0) == history ? summary : null);
        when(orders.selectByOrderNo("PLATFORM_A")).thenReturn(order);
        when(attempts.selectList(any(Wrapper.class))).thenReturn(List.of(
                pricedAttempt(11L, 1, null, BOrderFulfillmentStatus.FAILED, 1900L),
                history));

        JsonNode result = json.valueToTree(service.get("PLATFORM_A", "PLATFORM", 9001L));
        JsonNode item = result.path("items").get(0);
        assertThat(item.path("supplyPrice").longValue()).isEqualTo(1700L);
        assertThat(item.path("baseDistPrice").isNull()).isTrue();
        assertThat(item.path("projectPrice").isNull()).isTrue();
        assertThat(result.path("projectPayAmount").isNull()).isTrue();
        assertThat(result.path("distributorPayAmount").isNull()).isTrue();
        assertThat(result.path("supplierOrders").get(1).path("failureClosure").path("caseNo").textValue())
                .isEqualTo("CASE_HISTORY");
    }

    @Test
    void successfulPlatformHidesAllFailureSummariesButFailedPlatformKeepsHistory() {
        var order = order(1L, "PLATFORM_A", "BUYER_A");
        var failed = pricedAttempt(11L, 1, null, BOrderFulfillmentStatus.FAILED, 1900L);
        var succeeded = pricedAttempt(12L, 2, null, BOrderFulfillmentStatus.SUCCEEDED, 1800L);
        when(orders.selectByOrderNo("PLATFORM_A")).thenReturn(order);
        when(attempts.selectList(any(Wrapper.class))).thenReturn(List.of(failed, succeeded));
        when(failureViews.read(any())).thenReturn(new OrderFailureViewQuery.View(
                null, null, 9500L, null, null, "CASE_HISTORY", null, null));

        JsonNode success = json.valueToTree(service.get("PLATFORM_A", "PLATFORM", 9001L));
        assertThat(success.path("supplierOrders").size()).isEqualTo(2);
        assertThat(success.path("supplierOrders").get(0).path("failureClosure").isNull()).isTrue();
        assertThat(success.path("supplierOrders").get(1).path("failureClosure").isNull()).isTrue();

        order.setOrderStatus(SupplyChainOrderStatus.FAILED.getCode());
        when(attempts.selectList(any(Wrapper.class))).thenReturn(List.of(failed));
        JsonNode failure = json.valueToTree(service.get("PLATFORM_A", "PLATFORM", 9001L));
        assertThat(failure.path("supplierOrders").get(0).path("failureClosure").path("caseNo").textValue())
                .isEqualTo("CASE_HISTORY");
    }

    private static BOrderDO pricedAttempt(long id, int number, Long supplierId,
                                         BOrderFulfillmentStatus status, long unitPrice) {
        return BOrderDO.builder().id(id).orderId(1L).bOrderNo("BO_" + id).attemptNo(number)
                .supplierId(supplierId).fulfillmentStatus(status.getCode()).activeFlag(true)
                .requestedQuantity(5L).supplierSettlementUnitPrice(unitPrice)
                .expectedSupplierSettlementAmount(unitPrice * 5).build();
    }

    private static SupplyChainOrderDO order(long id, String platformNo, String buyerNo) {
        return SupplyChainOrderDO.builder().id(id).orderNo(platformNo).buyerOrderNo(buyerNo)
                .orderType(SupplyChainOrderTypes.ORDER_TYPE_CARD)
                .orderStatus(SupplyChainOrderStatus.SUCCEEDED.getCode()).quantity(1L).build();
    }

    private static BOrderDO attempt() {
        return BOrderDO.builder().id(11L).orderId(1L).bOrderNo("BO_ATTEMPT_A")
                .billno("OUTBOUND_REQUEST_A").externalOrderNo("EXTERNAL_SUPPLIER_A")
                .fulfillmentStatus(BOrderFulfillmentStatus.SUCCEEDED.getCode()).build();
    }
}
