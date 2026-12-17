package com.aifuli.module.supplychain.testsupport;

import com.aifuli.module.supplychain.infrastructure.ledger.DefaultAppendScheduleIdentityLedgerService;
import com.aifuli.module.supplychain.infrastructure.outbox.OutboxEventRepository;
import com.aifuli.module.supplychain.infrastructure.security.AdapterTypeAllowList;
import com.aifuli.module.supplychain.infrastructure.security.EnvironmentCredentialProvider;
import com.aifuli.module.supplychain.infrastructure.security.SupplierEndpointPolicy;
import com.aifuli.module.supplychain.infrastructure.timer.DatabasePersistentTimer;
import com.aifuli.module.supplychain.infrastructure.timer.PersistentTimerHandlerRegistry;
import com.aifuli.module.supplychain.supplieradapter.metadata.AdapterMetadataRegistry;
import com.aifuli.module.supplychain.supplieradapter.metadata.Capability;
import com.aifuli.module.supplychain.supplieradapter.metadata.ClosedJsonSchemaValidator;
import com.aifuli.module.supplychain.supplieradapter.metadata.QnmGameOrderV1Metadata;
import com.aifuli.module.supplychain.tradecore.supply.application.ConnectorCredentialBindingValidator;
import com.aifuli.module.supplychain.tradecore.supply.application.ConnectorPublicationService;
import com.aifuli.module.supplychain.tradecore.supply.application.ConnectorValidationRecordService;
import com.aifuli.module.supplychain.tradecore.supply.application.ConnectorValidationService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierConfigurationCommandService;
import com.aifuli.module.supplychain.tradecore.supply.application.SupplierOfferPublicationService;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.time.Duration;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 普通业务回归共用真实 QNM 技术配置和报价发布器；不启动 Timer/Outbox 消费，不接入供应商网络。
 * 设计见 docs/superpowers/specs/2026-10-24-sku-shelf-and-commercial-offer-design.md#52-履约版本与历史冻结。
 */
@Configuration(proxyBeanMethods = false)
@Import({ProductCenterTestConfiguration.class, OutboxEventRepository.class, DatabasePersistentTimer.class,
        PersistentTimerHandlerRegistry.class, DefaultAppendScheduleIdentityLedgerService.class,
        QnmGameOrderV1Metadata.class, AdapterMetadataRegistry.class, ClosedJsonSchemaValidator.class,
        EnvironmentCredentialProvider.class, SupplierEndpointPolicy.class, AdapterTypeAllowList.class,
        ConnectorCredentialBindingValidator.class, SupplierConfigurationCommandService.class,
        ConnectorValidationRecordService.class, ConnectorValidationService.class, ConnectorPublicationService.class,
        SupplierOfferPublicationService.class})
public class CommercialOfferTestConfiguration {
    private static final String TEST_HOST = "supplier.example.invalid";
    private static final String SECRET_KEY = "COMMERCIAL_OFFER_FIXTURE_KEY";
    private static final long OPERATOR_ID = 1L;

    /** 只在本测试上下文放行保留域名和 QNM，凭据为占位值。 */
    public static Map<String, Object> connectorProperties() {
        return Map.of("aifuli.supply-chain.connector.allowed-hosts", TEST_HOST,
                "aifuli.supply-chain.connector.allowed-adapter-types", QnmGameOrderV1Metadata.TYPE,
                SECRET_KEY, "commercial-offer-fixture-placeholder");
    }

    /** 为已启用供应商走真实草稿、映射、校验和发布，报价、库存来源与绑定留给业务保存创建。 */
    public static void publishDirectRechargeConnector(ApplicationContext context, String supplierCode) {
        var configuration = context.getBean(SupplierConfigurationCommandService.class);
        String slotNo = configuration.createCredentialSlot(new SupplierConfigurationCommandService.CreateCredentialSlotCommand(
                "ENV", "env:" + SECRET_KEY, "fixture-****", "v1", OPERATOR_ID));
        var draft = configuration.createConnectorDraft(new SupplierConfigurationCommandService.CreateConnectorDraftCommand(
                supplierCode, "PRIMARY", QnmGameOrderV1Metadata.TYPE, "https://" + TEST_HOST, "fixture-merchant",
                slotNo, "V1", "/callbacks/qnm/game-order/v1", 3_000, 10_000, 100, 20, "{}", OPERATOR_ID));
        configuration.initializeMappings(draft.connectorVersionId(), OPERATOR_ID);
        var capabilities = context.getBean(QnmGameOrderV1Metadata.class).capabilities().stream()
                .map(Capability::name).collect(Collectors.toSet());
        context.getBean(ConnectorValidationService.class).validate(new ConnectorValidationService.ValidateConnectorCommand(
                draft.connectorVersionId(), capabilities, Duration.ofMinutes(10), OPERATOR_ID, "测试协议与凭据引用",
                "commercial-offer-fixture-validation"));
        context.getBean(ConnectorPublicationService.class).publish(new ConnectorPublicationService.PublishConnectorCommand(
                draft.connectorNo(), draft.connectorVersionId(), 0L, OPERATOR_ID, "测试连接器发布",
                "commercial-offer-fixture-publication", null, null));
    }
}
