package com.aifuli.module.supplychain.border.fulfillment.application.cardshop;

import com.aifuli.module.supplychain.border.fulfillment.application.*;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.*;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.*;
import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.border.order.dal.dataobject.SupplyChainOrderDO;
import com.aifuli.module.supplychain.border.order.dal.mysql.SupplyChainOrderMapper;
import com.aifuli.module.supplychain.border.order.domain.*;
import com.aifuli.module.supplychain.infrastructure.configuration.SupplyChainDataSourceConfiguration;
import com.aifuli.module.supplychain.infrastructure.identity.*;
import com.aifuli.module.supplychain.infrastructure.security.AesGcmEnvelopeCrypto;
import com.aifuli.module.supplychain.infrastructure.time.SupplyChainDatabaseClock;
import com.aifuli.module.supplychain.infrastructure.timer.*;
import com.aifuli.module.supplychain.supplieradapter.metadata.PublishedConnectorConfigurationResolver;
import com.aifuli.module.supplychain.tradecore.account.application.*;
import com.aifuli.module.supplychain.tradecore.account.domain.*;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerCommandService;
import com.aifuli.module.supplychain.tradecore.buyer.dal.mysql.BuyerMapper;
import com.aifuli.module.supplychain.tradecore.ledger.application.AccountLedgerWriter;
import com.fasterxml.jackson.databind.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.MySQLContainer;
import javax.sql.DataSource;
import java.time.*;
import java.util.*;
import static org.mockito.Mockito.mock;

/** 独占MySQL、真实资金服务和持久Timer夹具，不连接任何共享环境。 */
class CardshopIntegrationSupport implements AutoCloseable {
    final MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("cardshop_recovery").withUsername("cardshop").withPassword("cardshop");
    ConfigurableApplicationContext context;
    JdbcTemplate jdbc;
    final long buyerId;
    BusinessNoGenerator numbers;
    SupplyChainDatabaseClock clock;

    CardshopIntegrationSupport() {
        mysql.start();
        restart();
        String code = context.getBean(BuyerCommandService.class).createBuyer(new BuyerCommandService.CreateBuyerCommand(
                null, "卡管测试采购商", "卡管测试采购商", null, null, "AIFULI_MALL", "cardshop-it",
                LocalDateTime.now(ZoneOffset.UTC), 1L));
        buyerId = context.getBean(BuyerMapper.class).selectByBuyerCodeForUpdate(code).getId();
        context.getBean(BuyerAccountOpeningService.class).open(new BuyerAccountOpeningService.OpeningBalanceCommand(
                code, Money.cny(10_000_000L), 1L, "evidence://cardshop-it", new byte[32], "期初余额", "it", "it"));
    }

    /** 关闭全部Spring Bean后重建上下文，数据库及持久任务保留，不依赖进程内Permit。 */
    void restart() {
        if (context != null) context.close();
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        context = new SpringApplicationBuilder(Config.class).web(WebApplicationType.NONE).properties(Map.of(
                "aifuli.supply-chain.enabled", true,
                "aifuli.supply-chain.cardshop-fulfillment.enabled", true,
                "aifuli.supply-chain.datasource.url", mysql.getJdbcUrl(),
                "aifuli.supply-chain.datasource.username", mysql.getUsername(),
                "aifuli.supply-chain.datasource.password", mysql.getPassword(),
                "aifuli.supply-chain.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver",
                "aifuli.supply-chain.security.key-version", "cardshop-it",
                "aifuli.supply-chain.security.envelope-key-base64", key,
                "aifuli.supply-chain.security.fingerprint-key-base64", key)).run();
        jdbc = new JdbcTemplate(context.getBean("supplyChainDataSource", DataSource.class));
        numbers = context.getBean(BusinessNoGenerator.class);
        clock = context.getBean(SupplyChainDatabaseClock.class);
    }

    Fixture seed() {
        var now = clock.now();
        String orderNo = numbers.next(BusinessNoPrefixes.SC);
        var order = SupplyChainOrderDO.builder().orderNo(orderNo).orderType("CARD").buyerId(buyerId)
                .buyerCodeSnapshot("it").buyerNameSnapshot("it").buyerOrderNo(orderNo).acceptanceReceiptId(System.nanoTime())
                .platformSkuId(1L).detailType(SupplyChainOrderTypes.DETAIL_TYPE_FULFILLMENT).detailVersion(1L)
                .currency("CNY").projectId(1L).orderStatus((short) 10).aftersaleStatus((short) 0)
                .businessStage("CARD_AWAITING_RESULT").quantity(1L).buyerSettlementAmount(12000L)
                .version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(SupplyChainOrderMapper.class).insert(order);
        var request = FulfillmentRequestDO.builder().requestNo(numbers.next(BusinessNoPrefixes.REQ))
                .orderId(order.getId()).buyerId(buyerId).listingId(1L).listingVersionId(1L).platformSkuId(1L)
                .targetSchemaCode("VOUCHER_DELIVERY_TARGET").targetSchemaVersion(1).targetCiphertext(new byte[]{1})
                .targetDigest(new byte[32]).targetKeyVersion("cardshop-it").status((short) 20)
                .requestedQuantity(1L).fulfilledQuantity(0L).aggregateVersion(0L).createdAt(now).updatedAt(now).build();
        context.getBean(FulfillmentRequestMapper.class).insert(request);
        order.setDetailId(request.getId()); context.getBean(SupplyChainOrderMapper.class).updateById(order);
        var bo = BOrderDO.builder().bOrderNo(numbers.next(BusinessNoPrefixes.BO)).fulfillmentRequestId(request.getId())
                .orderId(order.getId()).attemptNo(1).supplierId(9L).offerId(1L).offerVersionId(100L).connectorVersionId(200L)
                .inventorySourceId(1L).billno(numbers.next(BusinessNoPrefixes.BILL)).idempotencyKey(orderNo)
                .requestedQuantity(1L).fulfilledQuantity(0L).supplierSettlementUnitPrice(10300L)
                .expectedSupplierSettlementAmount(10300L).currency("CNY").fulfillmentStatus((short) 10)
                .settlementStatus((short) 0).activeFlag(true).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(BOrderMapper.class).insert(bo);
        request.setActiveBOrderId(bo.getId()); context.getBean(FulfillmentRequestMapper.class).updateById(request);
        var op = FulfillmentOperationDO.builder().operationNo(numbers.next(BusinessNoPrefixes.OP)).bOrderId(bo.getId())
                .operationKind("FULFILL").adapterStepCode("SEND_KM").sequenceNo(1).idempotencyKey(bo.getBOrderNo())
                .configDigest(new byte[32]).status(SupplierOrderOperationStatus.PENDING.getCode()).attemptCount(0)
                .executionGeneration(0L).version(0L).createdAt(now).updatedAt(now).build();
        context.getBean(FulfillmentOperationMapper.class).insert(op);
        context.getBean(FundReservationService.class).freeze(new FundReservationService.FreezeCommand(
                buyerId, FundReferenceType.CARD_ORDER.code(), request.getRequestNo(), Money.cny(12000), orderNo, "it", "it"));
        return new Fixture(order, request, bo, op);
    }

    OperationTicket ticket(Fixture f) {
        return OperationTicket.builder().operationNo(f.op().getOperationNo()).bOrderNo(f.bo().getBOrderNo())
                .billno(f.bo().getBillno()).adapterType("CARDSHOP_ORDER_V1").connectorVersionId(200L).offerVersionId(100L)
                .operationKind(FulfillmentOperationKind.FULFILL).adapterStepCode(AdapterStepCode.SEND_KM).quantity(1)
                .externalSkuCode("product_1").expectedSupplierSettlementAmount(10300L).baseUrl("https://example.invalid")
                .merchantAccount("app-it").credentialSetId(1L).connectTimeoutMs(1000).readTimeoutMs(2000).traceId("cardshop-it")
                .cardshopCredentialMaterial(new OperationTicket.CardshopCredentialMaterial("synthetic", "0123456789abcdef"))
                .build();
    }

    long amount(Fixture f, String field) {
        if (!Set.of("remaining_amount", "released_amount", "committed_amount").contains(field)) throw new IllegalArgumentException();
        return jdbc.queryForObject("SELECT " + field + " FROM sc_fund_reservation WHERE reference_no=?", Long.class, f.request().getRequestNo());
    }

    FulfillmentOperationDO operation(Fixture f) { return context.getBean(FulfillmentOperationMapper.class).selectById(f.op().getId()); }
    @Override public void close() { context.close(); mysql.stop(); }
    record Fixture(SupplyChainOrderDO order, FulfillmentRequestDO request, BOrderDO bo, FulfillmentOperationDO op) {}

    @Configuration(proxyBeanMethods = false)
    @Import({SupplyChainDataSourceConfiguration.class, UlidGenerator.class, BusinessNoGenerator.class,
            AesGcmEnvelopeCrypto.class, BuyerCommandService.class, BuyerAccountOpeningService.class,
            FundReservationService.class, AccountLedgerWriter.class, CardOrderSummaryPolicy.class,
            SupplierOrderLifecycle.class, DatabasePersistentTimer.class, PersistentTimerHandlerRegistry.class,
            CardshopFulfillmentLifecycle.class, CardshopCheckpointCodec.class,
            CardshopRecoveryService.class, CardshopRecoveryTimerHandler.class})
    static class Config {
        @Bean ObjectMapper json() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean OperationExecutorPort executor() { return mock(OperationExecutorPort.class); }
        @Bean FulfillmentOperationTicketFactory tickets() { return mock(FulfillmentOperationTicketFactory.class); }
        @Bean PublishedConnectorConfigurationResolver connectors() {
            var resolver = mock(PublishedConnectorConfigurationResolver.class);
            var config = mock(PublishedConnectorConfigurationResolver.PublishedConnectorConfiguration.class);
            org.mockito.Mockito.when(config.adapterType()).thenReturn("CARDSHOP_ORDER_V1");
            org.mockito.Mockito.when(resolver.resolve(org.mockito.ArgumentMatchers.anyLong())).thenReturn(config);
            // 恢复/人工核实走只读冻结快照入口；退役场景由独立解析器单测覆盖。
            org.mockito.Mockito.when(resolver.resolveFrozenSnapshot(org.mockito.ArgumentMatchers.anyLong())).thenReturn(config);
            return resolver;
        }
        @Bean RechargeFrequencyLifecycle frequency(
                RechargeFrequencyExecutionMapper ex, RechargeFrequencyEntryMapper entry, RechargeFrequencyQueueMapper queue,
                SupplyChainDatabaseClock clock, SupplyChainOrderMapper orders, BOrderMapper bo, FulfillmentOperationMapper op) {
            return new RechargeFrequencyLifecycle(queue, entry, mock(RechargeFrequencyIdentityService.class),
                    mock(com.aifuli.module.supplychain.tradecore.catalog.application.RechargeFrequencyProductResolver.class),
                    clock, ex, op, bo, orders, mock(RechargeFrequencyWakeScheduler.class), mock(RechargeFrequencyMigrationGateService.class));
        }
    }
}
