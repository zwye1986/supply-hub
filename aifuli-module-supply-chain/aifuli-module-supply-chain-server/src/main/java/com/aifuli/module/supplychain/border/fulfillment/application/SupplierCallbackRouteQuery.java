package com.aifuli.module.supplychain.border.fulfillment.application;

import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.BOrderDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.dataobject.FulfillmentOperationDO;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.BOrderMapper;
import com.aifuli.module.supplychain.border.fulfillment.dal.mysql.FulfillmentOperationMapper;
import com.aifuli.module.supplychain.border.fulfillment.domain.AdapterStepCode;
import com.aifuli.module.supplychain.border.fulfillment.domain.FulfillmentOperationKind;
import com.aifuli.module.supplychain.supplieradapter.renyue.RenyueSupplierAdapter;
import com.aifuli.module.supplychain.supplieradapter.szcard.SzCardCallbackParser;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierConnectorVersionMapper;
import com.aifuli.module.supplychain.tradecore.supply.dal.mysql.SupplierMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 只读确认原履约单归属，不验供应商签名、不调用回调或查询供应商。
 * 设计见 docs/superpowers/plans/2026-12-03-supplier-callback-route-resolution.md#首期部署边界与配置。
 */
@Service
@RequiredArgsConstructor
public class SupplierCallbackRouteQuery {
    private final Environment environment;
    private final SupplierMapper suppliers;
    private final BOrderMapper orders;
    private final SupplierConnectorVersionMapper versions;
    private final SupplierConnectorMapper connectors;
    private final FulfillmentOperationMapper operations;

    /** 在供应链只读事务中读取原单与已提交的发送证据；已归档原单仍可命中。 */
    @Transactional(transactionManager = "supplyChainTransactionManager", readOnly = true)
    public Resolution resolve(Supplier supplier, String merchantOrderNo, String supplierOrderNo) {
        String supplierCode = environment.getProperty(supplier.propertyPrefix() + "supplier-code", "");
        String merchantAccount = environment.getProperty(supplier.propertyPrefix() + "merchant-account", "");
        if (supplierCode.isBlank() || merchantAccount.isBlank()) {
            return new Resolution(Decision.CONFLICT, null);
        }
        var identity = suppliers.selectByCode(supplierCode);
        if (identity == null || !supplierCode.equals(identity.getSupplierCode())) {
            return new Resolution(Decision.CONFLICT, null);
        }

        var order = orders.selectOne(new LambdaQueryWrapper<BOrderDO>()
                .eq(BOrderDO::getSupplierId, identity.getId()).eq(BOrderDO::getBillno, merchantOrderNo));
        // MySQL 的该唯一键按不区分大小写和重音的 collation 比较；供应商订单键须精确相等。
        if (order == null || !merchantOrderNo.equals(order.getBillno())) {
            return new Resolution(Decision.NOT_FOUND, null);
        }
        Long versionId = order.getConnectorVersionId();
        if (versionId == null || versionId <= 0 || (supplierOrderNo != null && order.getExternalOrderNo() != null
                && !supplierOrderNo.equals(order.getExternalOrderNo()))) {
            return new Resolution(Decision.CONFLICT, null);
        }
        var version = versions.selectById(versionId);
        if (version == null || !merchantAccount.equals(version.getMerchantAccount())) {
            return new Resolution(Decision.CONFLICT, null);
        }
        var connector = connectors.selectById(version.getConnectorId());
        if (connector == null || !identity.getId().equals(connector.getSupplierId())
                || !supplier.adapterType.equals(connector.getAdapterType())) {
            return new Resolution(Decision.CONFLICT, null);
        }
        var candidates = operations.selectList(new LambdaQueryWrapper<FulfillmentOperationDO>()
                .select(FulfillmentOperationDO::getId, FulfillmentOperationDO::getBusinessSendPossibleAt,
                        FulfillmentOperationDO::getExecutionGeneration)
                .eq(FulfillmentOperationDO::getBOrderId, order.getId())
                .eq(FulfillmentOperationDO::getOperationKind, FulfillmentOperationKind.FULFILL.name())
                .eq(FulfillmentOperationDO::getAdapterStepCode, AdapterStepCode.SEND.name()).last("LIMIT 2"));
        if (candidates.size() != 1) {
            return new Resolution(Decision.CONFLICT, null);
        }
        var send = candidates.getFirst();
        if (send.getBusinessSendPossibleAt() == null || send.getExecutionGeneration() == null
                || send.getExecutionGeneration() <= 0
                // 只核对原 SEND 有没有冻结材料；不读取密文，也不触碰供应商凭据。
                || !operations.exists(new LambdaQueryWrapper<FulfillmentOperationDO>()
                        .eq(FulfillmentOperationDO::getId, send.getId())
                        .isNotNull(FulfillmentOperationDO::getCheckpointSchemaVersion)
                        .isNotNull(FulfillmentOperationDO::getCheckpointKeyVersion)
                        .isNotNull(FulfillmentOperationDO::getCheckpointCiphertext))) {
            return new Resolution(Decision.CONFLICT, null);
        }
        return new Resolution(Decision.MATCHED, versionId.toString());
    }

    /** 内网供应商标识到适配器和部署配置前缀的固定映射。 */
    public enum Supplier {
        SZ_CARD("sz-card", SzCardCallbackParser.TYPE),
        RENYUE("renyue", RenyueSupplierAdapter.TYPE);

        private final String propertyKey;
        private final String adapterType;

        Supplier(String propertyKey, String adapterType) {
            this.propertyKey = propertyKey;
            this.adapterType = adapterType;
        }

        public String propertyPrefix() {
            return "supplier-callback-route." + propertyKey + ".";
        }
    }

    public enum Decision { MATCHED, NOT_FOUND, CONFLICT }

    public record Resolution(Decision decision, String connectorVersionId) { }
}
