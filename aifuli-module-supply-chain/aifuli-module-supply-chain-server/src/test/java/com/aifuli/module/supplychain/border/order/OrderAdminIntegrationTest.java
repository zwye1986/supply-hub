package com.aifuli.module.supplychain.border.order;

import com.aifuli.module.supplychain.api.order.dto.DetailAvailability;
import com.aifuli.module.supplychain.api.order.dto.SupplyChainAftersaleStatus;
import com.aifuli.module.supplychain.api.order.dto.SupplyChainOrderStatus;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.BOrderDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentRequestDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.SupplierRoutingRecordDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.SupplierRoutingRoundDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.BOrderMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentRequestMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.SupplierRoutingRecordMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.SupplierRoutingRoundMapper;
import com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentInitialStatuses;
import com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentRequestStatus;
import com.aifuli.module.supplychain.border.instore.dal.dataobject.InstoreChannelOrderDO;
import com.aifuli.module.supplychain.border.instore.dal.dataobject.InstorePaymentFlowDO;
import com.aifuli.module.supplychain.border.instore.dal.mysql.InstoreChannelOrderMapper;
import com.aifuli.module.supplychain.border.instore.dal.mysql.InstorePaymentFlowMapper;
import com.aifuli.module.supplychain.border.instore.domain.InstoreOrderStatus;
import com.aifuli.module.supplychain.border.instore.domain.InstorePaymentFlowStatus;
import com.aifuli.module.supplychain.border.o2o.dal.dataobject.O2OChannelDetailDO;
import com.aifuli.module.supplychain.border.o2o.dal.mysql.O2OChannelDetailMapper;
import com.aifuli.module.supplychain.border.o2o.domain.O2OChannelFulfillmentStatus;
import com.aifuli.module.supplychain.border.o2o.domain.O2ODetailStatus;
import com.aifuli.module.supplychain.border.o2o.domain.O2OFundStatus;
import com.aifuli.module.supplychain.border.o2o.domain.O2OPaymentStatus;
import com.aifuli.module.supplychain.border.order.application.OrderAdminQueryService;
import com.aifuli.module.supplychain.border.order.application.OrderAdminQueryService.OrderPageQuery;
import com.aifuli.module.supplychain.border.order.application.OrderFailureViewQuery;
import com.aifuli.module.supplychain.border.order.application.OrderViewQueryService;
import com.aifuli.module.supplychain.border.order.application.OrderViewQueryService.OrderView;
import com.aifuli.module.supplychain.border.order.application.OrderViewQueryService.OrderViewPageQuery;
import com.aifuli.module.supplychain.border.order.application.SupplierOrderAdminQueryService;
import com.aifuli.module.supplychain.border.order.application.SupplierOrderAdminQueryService.SupplierOrderPageQuery;
import com.aifuli.module.supplychain.border.order.application.SupplierOrderAdminQueryService.SupplierOrderView;
import com.aifuli.module.supplychain.border.order.dal.dataobject.SupplyChainOrderDO;
import com.aifuli.module.supplychain.border.order.dal.mysql.SupplyChainOrderMapper;
import com.aifuli.module.supplychain.border.order.domain.BOrderFulfillmentStatus;
import com.aifuli.module.supplychain.border.order.domain.BOrderSettlementStatus;
import com.aifuli.module.supplychain.border.order.domain.SupplyChainOrderType;
import com.aifuli.module.supplychain.border.order.domain.SupplyChainOrderTypes;
import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.UlidGenerator;
import com.aifuli.module.supplychain.infrastructure.security.EnvelopeCryptoPort;
import com.aifuli.module.supplychain.infrastructure.security.HmacFingerprintPort;
import com.aifuli.module.supplychain.routing.domain.RoutingDecisionStatus;
import com.aifuli.module.supplychain.tradecore.account.application.FundReservationService;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSkuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.PlatformSpuDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSkuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.PlatformSpuMapper;
import com.aifuli.module.supplychain.tradecore.catalog.domain.SuggestedSalePriceRule;
import com.aifuli.module.supplychain.tradecore.ledger.application.AccountLedgerWriter;
import com.aifuli.module.supplychain.tradecore.supply.dal.dataobject.SupplierOfferDO;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierOfferMapper;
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
import org.testcontainers.containers.MySQLContainer;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 真实 MySQL/Liquibase 验证平台订单列表、CARD/O2O/INSTORE 类型化详情、CARD 路由记录回放，
 * 以及供应商履约尝试只读列表/详情。
 * 设计见 {@code docs/superpowers/specs/2026-09-12-supply-chain-order-admin-readonly-design.md#7-测试与联调门禁}、
 * {@code docs/superpowers/specs/2026-09-21-order-routing-records-admin-design.md}
 * 与 {@code docs/superpowers/specs/2026-09-21-supplier-order-admin-readonly-design.md#7-测试门禁}。
 */
class OrderAdminIntegrationTest {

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
    void readsThreeOrderTypesAndDegradesMissingDetail() {
        try (ConfigurableApplicationContext context = applicationContext()) {
            String suffix = Long.toUnsignedString(System.nanoTime(), 36);
            SupplyChainOrderMapper orderMapper = context.getBean(SupplyChainOrderMapper.class);
            FulfillmentRequestMapper fulfillmentMapper = context.getBean(FulfillmentRequestMapper.class);
            O2OChannelDetailMapper o2oMapper = context.getBean(O2OChannelDetailMapper.class);
            InstoreChannelOrderMapper instoreMapper = context.getBean(InstoreChannelOrderMapper.class);
            InstorePaymentFlowMapper flowMapper = context.getBean(InstorePaymentFlowMapper.class);
            OrderAdminQueryService service = context.getBean(OrderAdminQueryService.class);
            LocalDateTime now = LocalDateTime.of(2026, 9, 12, 13, 0);

            SupplyChainOrderDO card = insertOrder(orderMapper, suffix, "CARD", now,
                    SupplyChainOrderTypes.ORDER_TYPE_CARD, SupplyChainOrderTypes.DETAIL_TYPE_FULFILLMENT);
            FulfillmentRequestDO fulfillment = FulfillmentRequestDO.builder()
                    .requestNo("FR_" + suffix).orderId(card.getId()).buyerId(101L).listingId(201L)
                    .listingVersionId(301L).platformSkuId(401L).targetSchemaCode("VOUCHER_DELIVERY_TARGET")
                    .targetSchemaVersion(1).targetCiphertext(new byte[]{1}).targetDigest(bytes(1))
                    .targetKeyVersion("test-v1").requestedQuantity(1L).fulfilledQuantity(0L)
                    .status(FulfillmentRequestStatus.FULFILLING.getCode()).aggregateVersion(1L)
                    .createdAt(now).updatedAt(now).build();
            fulfillmentMapper.insert(fulfillment);
            attachDetail(orderMapper, card, fulfillment.getId());

            SupplyChainOrderDO o2o = insertOrder(orderMapper, suffix, "O2O", now.plusSeconds(1),
                    SupplyChainOrderTypes.ORDER_TYPE_O2O, SupplyChainOrderTypes.DETAIL_TYPE_O2O_CHANNEL);
            O2OChannelDetailDO o2oDetail = O2OChannelDetailDO.builder()
                    .channelDetailNo("OD_" + suffix).orderId(o2o.getId()).buyerId(102L).buyerUserId("user-o2o")
                    .channelCode("ELEME").channelUserBindingId(501L).channelUserId("anonymous")
                    .transactionId("TX_" + suffix).supplierChannelBindingId(601L).supplierId(701L)
                    .supplierCodeSnapshot("SPL_O2O").supplierNameSnapshot("O2O供应商")
                    .externalStoreId("STORE_1").externalStoreName("O2O门店").storeSnapshotJson("{}")
                    .outTradeNo("OUT_O2O_" + suffix).channelPayAmount(200L).buyerPaidAmount(200L)
                    .buyerSettlementAmount(200L).currency("CNY").cashierReference("PAY_O2O")
                    .paymentStatus(O2OPaymentStatus.PAID.getCode()).fundStatus(O2OFundStatus.COMMITTED.getCode())
                    .channelFulfillmentStatus(O2OChannelFulfillmentStatus.PROCESSING.getCode())
                    .totalChannelRefundAmount(0L).totalBuyerRefundAmount(0L).totalAccountReturnAmount(0L)
                    .status(O2ODetailStatus.PROCESSING.getCode()).version(0L).createdAt(now).updatedAt(now).build();
            o2oMapper.insert(o2oDetail);
            attachDetail(orderMapper, o2o, o2oDetail.getId());

            SupplyChainOrderDO instore = insertOrder(orderMapper, suffix, "INSTORE", now.plusSeconds(2),
                    SupplyChainOrderTypes.ORDER_TYPE_INSTORE, SupplyChainOrderTypes.DETAIL_TYPE_INSTORE_CHANNEL);
            InstoreChannelOrderDO instoreDetail = InstoreChannelOrderDO.builder()
                    .instoreOrderNo("IO_" + suffix).orderId(instore.getId()).buyerId(103L).projectId(801L)
                    .cashierProfileVersionId(901L).sourceSystem("AIFULI_MALL").externalTenantId("tenant-1")
                    .buyerUserId("user-instore").channelCode("RT_MART").channelUserBindingId(1001L)
                    .channelOrderId("RT_" + suffix).companyCode("COMPANY").supplierChannelBindingId(1101L)
                    .supplierId(1201L).supplierCodeSnapshot("SPL_RT").supplierNameSnapshot("大润发")
                    .externalStoreId("SHOP_1").externalStoreName("大润发一店").storeSnapshotJson("{}")
                    .totalAmount(300L).totalPaidAmount(300L).currency("CNY")
                    .totalChannelRefundAmount(0L).totalBuyerRefundAmount(0L).totalAccountReturnAmount(0L)
                    .orderStatus(InstoreOrderStatus.COMPLETED.getCode()).version(0L)
                    .createdAt(now).updatedAt(now).completedAt(now).build();
            instoreMapper.insert(instoreDetail);
            attachDetail(orderMapper, instore, instoreDetail.getId());
            flowMapper.insert(InstorePaymentFlowDO.builder()
                    .paymentFlowNo("PF_" + suffix).instoreOrderId(instoreDetail.getId()).orderId(instore.getId())
                    .flowSequence(1).channelCode("RT_MART").tradeId("TRADE_" + suffix).userCode("member-1")
                    .payAmount(300L).orderType(1).payStatus(InstorePaymentFlowStatus.PAID.getCode())
                    .outTradeNo("OUT_RT_" + suffix).cashierUrl("https://secret.invalid")
                    .cashierReference("PAY_RT").buyerPaidAmount(300L).payTime(now)
                    .externalTransactionId("EXT_RT_" + suffix).requestFingerprint(bytes(2)).version(0L)
                    .createdAt(now).updatedAt(now).completedAt(now).build());

            SupplyChainOrderDO missing = insertOrder(orderMapper, suffix, "MISSING", now.plusSeconds(3),
                    SupplyChainOrderTypes.ORDER_TYPE_CARD, SupplyChainOrderTypes.DETAIL_TYPE_FULFILLMENT);
            missing.setPlatformSkuId(999_999L);
            assertThat(orderMapper.updateById(missing)).isEqualTo(1);

            var filtered = service.page(new OrderPageQuery(card.getOrderNo(), null, null, null, null,
                    SupplyChainOrderType.CARD, SupplyChainOrderStatus.PROCESSING,
                    SupplyChainAftersaleStatus.NONE, now.minusSeconds(1), now.plusSeconds(1), 1, 20));
            assertThat(filtered.getList()).hasSize(1);
            assertThat(filtered.getList().getFirst().orderNo()).isEqualTo(card.getOrderNo());

            var cardResult = service.get(card.getOrderNo());
            assertThat(cardResult.card().requestNo()).isEqualTo("FR_" + suffix);
            assertThat(cardResult.o2o()).isNull();

            var o2oResult = service.get(o2o.getOrderNo());
            assertThat(o2oResult.o2o().transactionId()).isEqualTo("TX_" + suffix);
            assertThat(o2oResult.card()).isNull();

            var instoreResult = service.get(instore.getOrderNo());
            assertThat(instoreResult.instore().paymentFlows()).hasSize(1);
            assertThat(instoreResult.instore().paymentFlows().getFirst().tradeId()).isEqualTo("TRADE_" + suffix);

            var unavailable = service.get(missing.getOrderNo());
            assertThat(unavailable.detailAvailability()).isEqualTo(DetailAvailability.UNAVAILABLE);
            assertThat(unavailable.card()).isNull();

            insertCardRoutingSnapshot(context, card, fulfillment, suffix, now);
            var routing = service.getRoutingRecords(card.getOrderNo());
            assertThat(routing.orderType()).isEqualTo(SupplyChainOrderType.CARD);
            assertThat(routing.rounds()).hasSize(1);
            assertThat(routing.rounds().getFirst().decisionStatus()).isEqualTo(RoutingDecisionStatus.SELECTED);
            assertThat(routing.rounds().getFirst().candidates()).extracting(candidate -> candidate.supplierCode())
                    .containsExactly("SPL_A", "SPL_B");
            assertThat(routing.rounds().getFirst().candidates().getFirst().selected()).isTrue();
            assertThat(routing.rounds().getFirst().candidates().getFirst().attemptBOrderNo())
                    .isEqualTo("BO_" + suffix);
            assertThat(routing.rounds().getFirst().candidates().getFirst().supplierSettlementUnitPrice())
                    .isEqualTo(9_800L);
            assertThat(routing.rounds().getFirst().candidates().get(1).selected()).isFalse();
            assertThat(service.getRoutingRecords(o2o.getOrderNo()).rounds()).isEmpty();
            assertThat(service.getRoutingRecords(instore.getOrderNo()).rounds()).isEmpty();

            // 用直充区分 CARD 默认卡密映射；Offer 当前配置在旧订单查询时即时生效。
            // 设计：docs/superpowers/specs/2026-09-21-supplier-order-admin-readonly-design.md#83-回归与交付边界。
            var spuMapper = context.getBean(PlatformSpuMapper.class);
            var skuMapper = context.getBean(PlatformSkuMapper.class);
            var offerMapper = context.getBean(SupplierOfferMapper.class);
            var spu = PlatformSpuDO.builder().spuCode("SPU_" + suffix).spuName("测试权益")
                    .brandId(1L).primaryCategoryId(1L).productType("EQUITY_PRODUCT")
                    .status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
            spuMapper.insert(spu);
            skuMapper.insert(PlatformSkuDO.builder().id(401L).spuId(spu.getId()).skuCode("SKU_1")
                    .skuName("测试直充").fulfillmentType("DIRECT_RECHARGE").faceValue(100L).currency("CNY")
                    .suggestedSalePrice(100L).suggestedSalePriceRuleJson(SuggestedSalePriceRule.fixed(100L))
                    .resultSchemaCode("RECHARGE_RESULT").resultSchemaVersion(1).status((short) 10)
                    .version(0L).createdAt(now).updatedAt(now).build());
            var offer = SupplierOfferDO.builder().id(21L).offerNo("OF_" + suffix).offerCode("CURRENT")
                    .supplierId(11L).platformSkuId(401L).offerSupplyMode("API_DIRECT")
                    .status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
            offerMapper.insert(offer);
            SupplierOrderAdminQueryService supplierOrders = context.getBean(SupplierOrderAdminQueryService.class);
            var supplierPage = supplierOrders.page(new SupplierOrderPageQuery(null, card.getOrderNo(),
                    null, null, null, null, null, 1, 20, null));
            assertThat(supplierPage.getList()).hasSize(1);
            assertThat(supplierPage.getList().getFirst().bOrderNo()).isEqualTo("BO_" + suffix);
            assertThat(supplierPage.getList().getFirst().attemptNo()).isEqualTo(1);
            assertThat(supplierPage.getList().getFirst().fulfillmentStatus())
                    .isEqualTo(BOrderFulfillmentStatus.WAITING);
            assertThat(supplierPage.getList().getFirst().settlementStatus())
                    .isEqualTo(BOrderSettlementStatus.PENDING);
            assertThat(supplierPage.getList().getFirst().supplierSettlementUnitPrice()).isEqualTo(9_800L);
            var supplierDetail = supplierOrders.get("BO_" + suffix);
            assertThat(supplierDetail.orderNo()).isEqualTo(card.getOrderNo());
            assertThat(supplierDetail.billno()).isEqualTo("BILL_" + suffix);
            assertThat(supplierPage.getList().getFirst().bizType()).isEqualTo("VIRTUAL_RECHARGE");
            assertThat(supplierDetail.bizType()).isEqualTo("VIRTUAL_RECHARGE");
            assertThat(supplierPage.getList().getFirst().supplyMode()).isEqualTo("API_DIRECT");
            assertThat(supplierDetail.supplyMode()).isEqualTo("API_DIRECT");
            assertThat(supplierDetail.failureClosure()).isNotNull();
            offer.setOfferSupplyMode("DROP_SHIP");
            assertThat(offerMapper.updateById(offer)).isEqualTo(1);
            assertThat(supplierOrders.get("BO_" + suffix).supplyMode()).isEqualTo("DROP_SHIP");
            assertThat(supplierOrders.page(new SupplierOrderPageQuery(null, card.getOrderNo(),
                    null, null, null, null, null, 1, 20, null)).getList().getFirst().supplyMode()).isEqualTo("DROP_SHIP");
            var attemptMapper = context.getBean(BOrderMapper.class);
            var attempt = attemptMapper.selectOne(new LambdaQueryWrapper<BOrderDO>()
                    .eq(BOrderDO::getBOrderNo, "BO_" + suffix));
            assertThat(attemptMapper.update(new LambdaUpdateWrapper<BOrderDO>()
                    .eq(BOrderDO::getId, attempt.getId())
                    .set(BOrderDO::getFulfillmentStatus, BOrderFulfillmentStatus.SUCCEEDED.getCode())
                    .set(BOrderDO::getFulfilledQuantity, 1L)
                    .set(BOrderDO::getActiveFlag, null)
                    .set(BOrderDO::getCompletedAt, now))).isEqualTo(1);
            assertThat(supplierOrders.get("BO_" + suffix).failureClosure()).isNull();
            verifyCurrentProductTypeFiltering(context, card, spu, suffix, now);
            offerMapper.deleteById(offer.getId());
            skuMapper.deleteById(401L);
            assertThat(supplierOrders.get("BO_" + suffix).supplyMode()).isNull();
            assertThat(supplierOrders.get("BO_" + suffix).bizType()).isNull();
            assertThat(supplierOrders.page(new SupplierOrderPageQuery(null, o2o.getOrderNo(),
                    null, null, null, null, null, 1, 20, null)).getList()).isEmpty();
        }
    }

    private static void verifyCurrentProductTypeFiltering(ConfigurableApplicationContext context,
            SupplyChainOrderDO card, PlatformSpuDO spu, String suffix, LocalDateTime now) {
        String customType = "PT_" + suffix.toUpperCase(java.util.Locale.ROOT);
        var platform = context.getBean(OrderViewQueryService.class);
        var suppliers = context.getBean(SupplierOrderAdminQueryService.class);
        var orders = context.getBean(SupplyChainOrderMapper.class);
        var spus = context.getBean(PlatformSpuMapper.class);
        var skus = context.getBean(PlatformSkuMapper.class);
        var attempts = context.getBean(BOrderMapper.class);

        var secondSpu = PlatformSpuDO.builder().spuCode("SPU_B_" + suffix).spuName("另一商品")
                .brandId(1L).primaryCategoryId(1L).productType(customType)
                .status((short) 10).version(0L).createdAt(now).updatedAt(now).build();
        spus.insert(secondSpu);
        var secondSku = skus.selectById(card.getPlatformSkuId());
        secondSku.setId(null);
        secondSku.setSpuId(secondSpu.getId());
        secondSku.setSkuCode("SKU_B_" + suffix);
        skus.insert(secondSku);
        var secondOrder = insertOrder(orders, suffix, "CARD_B", now.plusSeconds(1),
                SupplyChainOrderTypes.ORDER_TYPE_CARD, SupplyChainOrderTypes.DETAIL_TYPE_FULFILLMENT);
        secondOrder.setPlatformSkuId(secondSku.getId());
        assertThat(orders.updateById(secondOrder)).isEqualTo(1);

        var retry = attempts.selectOne(new LambdaQueryWrapper<BOrderDO>().eq(BOrderDO::getOrderId, card.getId()));
        retry.setId(null);
        retry.setBOrderNo("BO_B_" + suffix);
        retry.setAttemptNo(2);
        retry.setBillno("BILL_B_" + suffix);
        retry.setIdempotencyKey("IDEM_B_" + suffix);
        retry.setCreatedAt(now.plusSeconds(1));
        attempts.insert(retry);

        var combined = platformTypeQuery(List.of("EQUITY_PRODUCT", customType), null, null);
        var platformPage = platform.page(combined);
        assertThat(platformPage.getTotal()).isEqualTo(2);
        assertThat(platformPage.getList()).extracting(OrderView::orderNo).containsExactly(secondOrder.getOrderNo());
        assertThat(platform.exportRows(combined)).extracting(OrderView::orderNo)
                .containsExactly(secondOrder.getOrderNo(), card.getOrderNo());
        assertThat(platform.page(platformTypeQuery(List.of("EQUITY_PRODUCT"), List.of("VIRTUAL_CARD"), null))
                .getTotal()).isZero();
        assertThat(platform.page(platformTypeQuery(List.of(customType), List.of("VIRTUAL_RECHARGE"), card.getOrderNo()))
                .getTotal()).isZero();
        assertThat(platform.page(platformTypeQuery(null, List.of("VIRTUAL_RECHARGE"), card.getOrderNo()))
                .getTotal()).isEqualTo(1);
        var supplierQuery = new SupplierOrderPageQuery(null, card.getOrderNo(), null, null, null,
                null, null, 1, 1, "EQUITY_PRODUCT");
        var page = suppliers.page(supplierQuery);
        assertThat(page.getTotal()).isEqualTo(2);
        assertThat(page.getList()).extracting(SupplierOrderView::bOrderNo).containsExactly(retry.getBOrderNo());
        assertThat(page.getList().getFirst().orderType()).isEqualTo(SupplyChainOrderType.CARD);

        spu.setProductType(customType);
        assertThat(spus.updateById(spu)).isEqualTo(1);
        assertThat(suppliers.page(supplierQuery).getTotal()).isZero();
        assertThat(suppliers.page(new SupplierOrderPageQuery(null, card.getOrderNo(), null, null, null,
                null, null, 2, 1, customType)).getList()).extracting(SupplierOrderView::bOrderNo)
                .containsExactly("BO_" + suffix);
        assertThat(platform.page(platformTypeQuery(List.of("EQUITY_PRODUCT"), null, card.getOrderNo()))
                .getTotal()).isZero();
        assertThat(platform.exportRows(platformTypeQuery(List.of(customType), null, card.getOrderNo())))
                .extracting(OrderView::orderNo).containsExactly(card.getOrderNo());
    }

    private static OrderViewPageQuery platformTypeQuery(List<String> types, List<String> bizTypes, String orderNo) {
        return new OrderViewPageQuery(orderNo, null, null, null, null, bizTypes, null,
                null, null, null, null, null, null, null, null, 1, 1, types);
    }

    private static void insertCardRoutingSnapshot(ConfigurableApplicationContext context,
                                                  SupplyChainOrderDO card,
                                                  FulfillmentRequestDO fulfillment,
                                                  String suffix, LocalDateTime now) {
        SupplierRoutingRoundMapper roundMapper = context.getBean(SupplierRoutingRoundMapper.class);
        SupplierRoutingRecordMapper recordMapper = context.getBean(SupplierRoutingRecordMapper.class);
        BOrderMapper bOrderMapper = context.getBean(BOrderMapper.class);
        SupplierRoutingRoundDO round = SupplierRoutingRoundDO.builder()
                .routingRoundNo("RR_" + suffix).buyerId(card.getBuyerId())
                .routingSubjectType("STANDARD_REQUEST").routingSubjectKey(card.getBuyerOrderNo())
                .routingType("STANDARD_PRODUCT").orderId(card.getId())
                .fulfillmentRequestId(fulfillment.getId()).roundSequence(1)
                .policyId(1L).policyVersionId(2L).matchedRuleId(3L)
                .routingInputDigest(bytes(5)).snapshotSchemaVersion(1)
                .factSnapshotJson("{\"schemaVersion\":1,\"candidates\":[]}")
                .candidateCount(2).decisionStatus(RoutingDecisionStatus.SELECTED.getCode())
                .decisionReasonCode("SELECTED_BY_STABLE_PRIORITY")
                .decisionReasonMessage("按已发布路由规则选中首个合格供应商")
                .computedAt(now).createdAt(now).build();
        roundMapper.insert(round);
        SupplierRoutingRecordDO selected = SupplierRoutingRecordDO.builder()
                .routingRoundId(round.getId()).candidateSequence(1).supplierId(11L)
                .supplierCodeSnapshot("SPL_A").supplierNameSnapshot("甲供应商")
                .offerId(21L).offerVersionId(22L).connectorVersionId(23L).inventorySourceId(24L)
                .configuredPriority(0).availabilityClass("CONFIRMED")
                .supplierSettlementUnitPrice(9_800L).checkSnapshotSchemaVersion(1)
                .checkResultJson("{\"inventory\":\"UNUSED\",\"balance\":\"UNUSED\",\"health\":\"UNUSED\",\"reasons\":[]}")
                .eligibleFlag(true).decisionReasonCode("SELECTED").decisionReasonMessage("SELECTED")
                .selectedFlag(true).createdAt(now).build();
        recordMapper.insert(selected);
        recordMapper.insert(SupplierRoutingRecordDO.builder()
                .routingRoundId(round.getId()).candidateSequence(2).supplierId(12L)
                .supplierCodeSnapshot("SPL_B").supplierNameSnapshot("乙供应商")
                .offerId(31L).offerVersionId(32L).connectorVersionId(33L).inventorySourceId(34L)
                .configuredPriority(10).availabilityClass("CONFIRMED")
                .supplierSettlementUnitPrice(10_800L).checkSnapshotSchemaVersion(1)
                .checkResultJson("{\"inventory\":\"UNUSED\",\"balance\":\"UNUSED\",\"health\":\"UNUSED\",\"reasons\":[]}")
                .eligibleFlag(true).decisionReasonCode("ELIGIBLE_NOT_SELECTED")
                .decisionReasonMessage("ELIGIBLE_NOT_SELECTED").createdAt(now).build());
        BOrderDO attempt = BOrderDO.builder()
                .bOrderNo("BO_" + suffix).fulfillmentRequestId(fulfillment.getId())
                .orderId(card.getId()).attemptNo(1).supplierId(11L)
                .offerId(21L).offerVersionId(22L).connectorVersionId(23L).inventorySourceId(24L)
                .billno("BILL_" + suffix).idempotencyKey("IDEM_" + suffix)
                .requestedQuantity(1L).fulfilledQuantity(0L)
                .supplierSettlementUnitPrice(9_800L).expectedSupplierSettlementAmount(9_800L)
                .currency("CNY").fulfillmentStatus(FulfillmentInitialStatuses.B_ORDER_PENDING)
                .settlementStatus(FulfillmentInitialStatuses.B_ORDER_SETTLEMENT_PENDING)
                .activeFlag(Boolean.TRUE).version(0L).createdAt(now).updatedAt(now).build();
        bOrderMapper.insert(attempt);
        assertThat(recordMapper.attachBOrder(selected.getId(), attempt.getId())).isEqualTo(1);
    }

    private static SupplyChainOrderDO insertOrder(SupplyChainOrderMapper mapper, String suffix, String label,
                                                   LocalDateTime createdAt, String orderType, String detailType) {
        boolean o2o = SupplyChainOrderTypes.ORDER_TYPE_O2O.equals(orderType);
        boolean card = SupplyChainOrderTypes.ORDER_TYPE_CARD.equals(orderType);
        long settlementAmount = card ? 100L : o2o ? 200L : 300L;
        SupplyChainOrderDO order = SupplyChainOrderDO.builder()
                .orderNo("SC_" + label + "_" + suffix).orderType(orderType)
                .buyerId((long) label.hashCode() & Integer.MAX_VALUE).buyerCodeSnapshot("BYR_" + label)
                // 052 变更集（提交 8fa03c9）新增 ck_sc_order_card_user_identity：CARD 标准商品订单无购买人身份，
                // buyer_user_id 必须为空；INSTORE/O2O 场景受理时固化故保留。详见 docs/集成测试.md §7.75 Task4 身份移除。
                .buyerNameSnapshot(label + "分销商").buyerUserId(card ? null : "user-" + label)
                .buyerOrderNo(o2o ? null : "BUYER_" + label + "_" + suffix)
                .acceptanceReceiptId(card ? Math.abs((long) (label + suffix).hashCode()) + 1L : null)
                .displaySupplierId(o2o || !card ? 701L : 702L).displaySupplierCode("SPL_" + label)
                .displaySupplierName(label + "供应商").buyerSettlementAmount(settlementAmount)
                .currency("CNY").platformSkuId(card ? 401L : null).skuCodeSnapshot(card ? "SKU_1" : null)
                .skuNameSnapshot(card ? "测试商品" : null).quantity(card ? 1L : null)
                .buyerOrderDigest(card ? bytes(3) : null).orderStatus(SupplyChainOrderStatus.PROCESSING.getCode())
                .aftersaleStatus(SupplyChainAftersaleStatus.NONE.getCode()).businessStage(label + "_PROCESSING")
                .detailType(detailType).detailId(null).detailVersion(1L).requestFingerprint(bytes(4))
                .version(0L).createdAt(createdAt).updatedAt(createdAt).build();
        mapper.insert(order);
        return order;
    }

    private static void attachDetail(SupplyChainOrderMapper mapper, SupplyChainOrderDO order, Long detailId) {
        order.setDetailId(detailId);
        assertThat(mapper.updateById(order)).isEqualTo(1);
    }

    private ConfigurableApplicationContext applicationContext() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("aifuli.supply-chain.enabled", true);
        properties.put("aifuli.supply-chain.datasource.url", jdbcUrl());
        properties.put("aifuli.supply-chain.datasource.username", username());
        properties.put("aifuli.supply-chain.datasource.password", password());
        properties.put("aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver");
        return new SpringApplicationBuilder(TestConfiguration.class)
                .web(WebApplicationType.NONE)
                .properties(properties)
                .run();
    }

    private static byte[] bytes(int seed) {
        byte[] value = new byte[32];
        value[0] = (byte) seed;
        return value;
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
    @Import({SupplyChainDataSourceConfiguration.class, OrderAdminQueryService.class, OrderViewQueryService.class,
            SupplierOrderAdminQueryService.class, OrderFailureViewQuery.class, FundReservationService.class,
            AccountLedgerWriter.class, BusinessNoGenerator.class, UlidGenerator.class})
    static class TestConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper().findAndRegisterModules();
        }

        @Bean
        EnvelopeCryptoPort envelopeCryptoPort() {
            return mock(EnvelopeCryptoPort.class);
        }

        @Bean
        HmacFingerprintPort hmacFingerprintPort() {
            return mock(HmacFingerprintPort.class);
        }
    }
}
