package com.aifuli.module.supplychain.supplieradapter.cardshop;

import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.infrastructure.audit.SupplierCallEvidenceService;
import com.aifuli.module.supplychain.infrastructure.token.cardshop.CardshopTokenManager;
import com.aifuli.module.supplychain.supplieradapter.metadata.CardshopOrderV1Metadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.time.Instant;
import java.util.*;

/**
 * 卡管单次创建/原单查询执行器，只产出协议事实，不修改订单、资产存储或资金。
 * 认证失败仅条件淘汰本次Token；传输不确定绝不重放创建，交由T9持久恢复核实。
 * 设计：docs/superpowers/specs/2026-11-13-cardshop-aggregate-supplier-integration-design.md#61-元数据和冻结执行参数。
 */
public final class CardshopOperationExecutor implements OperationExecutorPort {
    private static final Logger LOG = LoggerFactory.getLogger(CardshopOperationExecutor.class);
    private final CardshopHttpClient http;
    private final CardshopTokenManager tokens;
    private final CardshopProtocol protocol;
    private final SupplierCallEvidenceService audit;

    public CardshopOperationExecutor(CardshopHttpClient http, CardshopTokenManager tokens, CardshopProtocol protocol) {
        this(http, tokens, protocol, null);
    }

    public CardshopOperationExecutor(CardshopHttpClient http, CardshopTokenManager tokens, CardshopProtocol protocol,
            SupplierCallEvidenceService audit) {
        this.http = http; this.tokens = tokens; this.protocol = protocol; this.audit = audit;
    }

    @Override public boolean supports(String adapterType) { return CardshopOrderV1Metadata.TYPE.equals(adapterType); }

    @Override public OperationOutcome execute(OperationTicket ticket) {
        if (!supports(ticket.adapterType())) throw new IllegalArgumentException("不支持的卡管适配器类型");
        if (ticket.cardshopCredentialMaterial()==null
                || (ticket.operationKind()!=FulfillmentOperationKind.FULFILL && ticket.operationKind()!=FulfillmentOperationKind.QUERY_ORDER)) {
            return CardshopProtocol.manual();
        }
        try {
            String token = tokens.acquire(ticket.baseUrl(),ticket.merchantAccount(),ticket.cardshopCredentialMaterial().appSecret(),
                    ticket.traceId(),ticket.connectTimeoutMs(),ticket.readTimeoutMs());
            boolean query = ticket.operationKind()==FulfillmentOperationKind.QUERY_ORDER;
            var body = protocol.request(ticket,query,Instant.now().getEpochSecond(),UUID.randomUUID().toString().replace("-",""));
            String path = query ? CardshopProtocol.QUERY_PATH : CardshopProtocol.CREATE_PATH;
            var exchange = audit == null
                    ? http.post(ticket.baseUrl(), path, body, token, ticket.traceId(), ticket.connectTimeoutMs(), ticket.readTimeoutMs())
                    : http.post(ticket.baseUrl(), path, body, token, ticket.traceId(), ticket.connectTimeoutMs(), ticket.readTimeoutMs(),
                            audit, ticket.operationNo());
            var code = exchange.body().path("code");
            boolean authenticationRejected = exchange.httpStatus()==CardshopProtocol.AUTH_REJECTED
                    || (code.isIntegralNumber() && code.canConvertToInt() && code.intValue()==CardshopProtocol.AUTH_REJECTED);
            if (authenticationRejected) tokens.invalidate(ticket.baseUrl(),ticket.merchantAccount(),token);
            var result = authenticationRejected || exchange.httpStatus()!=200
                    ? CardshopProtocol.unknown() : protocol.decodeEnvelope(ticket,exchange.body());
            return new OperationOutcome(result.outcomeClass(),result.externalOrderNo(),result.reportedSettlementAmount(),
                    result.externalErrorCode(),null,result.assets(),null,exchange.digest(),null,result.protocolFact());
        } catch (IOException failure) {
            // 原异常message可能含URL或报文；保留类型、原调用栈及因果顺序，不输出任何异常原文。
            LOG.warn("[cardshopUnknown][卡管通信结果待核实] operationNo={}, outcome=RESULT_UNKNOWN, diagnostic={}",
                    ticket.operationNo(),safeDiagnostic(failure));
            return CardshopProtocol.unknown();
        }
    }

    private static String safeDiagnostic(Throwable failure) {
        var chain = new StringJoiner(" <- ");
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current=failure; current!=null && seen.add(current); current=current.getCause()) {
            chain.add(current.getClass().getName()+Arrays.toString(current.getStackTrace()));
        }
        return chain.toString();
    }
}
