package com.aifuli.module.supplychain.supplieradapter.hncsw;

import com.aifuli.module.supplychain.border.fulfillment.domain.OperationTicket;
import com.aifuli.module.supplychain.border.fulfillment.domain.SingleStepCallbackException;
import com.aifuli.module.supplychain.border.fulfillment.domain.SingleStepSupplierFact;
import com.aifuli.module.supplychain.border.fulfillment.domain.singlestep.SingleStepCheckpoint;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.Arrays;
import static com.aifuli.module.supplychain.border.fulfillment.domain.SingleStepCallbackException.Code.*;

/** 湖南通知只解释完结报告；签名正确不等于零交付或资金提交。设计见 docs/superpowers/specs/2026-12-01-hn-csw-direct-recharge-design.md#5-回调-ack采购资金和供应商成本分别判断。 */
public final class HnCswCallbackParser {
    private HnCswCallbackParser() { }

    /** 仅提取有界 JSON 中的原单定位字段；验签时仍保留扩展字段与原值。 */
    public static ObjectNode read(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(HnCswProtocol.MAX_BODY_BYTES + 1);
        try {
            var fields = HnCswProtocol.readObject(bytes);
            if (!fields.path("agt_sn").isTextual() || !fields.path("agt_sn").textValue().matches("[0-9]{24}")) {
                throw new SingleStepCallbackException(INVALID_CALLBACK);
            }
            return fields;
        } catch (IllegalArgumentException invalid) {
            throw new SingleStepCallbackException(INVALID_CALLBACK);
        } finally { Arrays.fill(bytes, (byte) 0); }
    }

    /** 使用冻结槽验完整报文；外单号与已知值的比较在结果锁内完成，矛盾事实得以持久化。 */
    public static SingleStepSupplierFact parse(ObjectNode fields, OperationTicket ticket, SingleStepCheckpoint frozen, LocalDateTime now) {
        boolean verified;
        try { verified = HnCswProtocol.verify(fields, ticket.resolvedCredentialMaterial()); }
        catch (IllegalArgumentException invalid) { throw new SingleStepCallbackException(INVALID_CALLBACK); }
        if (!verified) throw new SingleStepCallbackException(AUTHENTICATION_FAILED);
        if (!ticket.billno().equals(fields.path("agt_sn").textValue())
                || fields.has("agt_id") && !ticket.merchantAccount().equals(fields.path("agt_id").asText())) {
            throw new SingleStepCallbackException(IDENTITY_CONFLICT);
        }
        var trade = fields.path("trade_sn").textValue();
        var timestamp = fields.path("timestamp");
        if (trade == null || trade.isBlank() || trade.length() > 128 || !(timestamp.isTextual() || timestamp.isIntegralNumber())
                || timestamp.asText().isBlank()) throw new SingleStepCallbackException(INVALID_CALLBACK);
        var observation = switch (fields.path("state").asText()) {
            case "1" -> SingleStepSupplierFact.Observation.SUCCESS;
            case "2" -> SingleStepSupplierFact.Observation.FAILURE;
            default -> throw new SingleStepCallbackException(INVALID_CALLBACK);
        };
        return new SingleStepSupplierFact(frozen.binding(), SingleStepSupplierFact.Source.CALLBACK, ticket.billno(),
                frozen.business().protectedTargetReference().targetDigest(), frozen.business().quantity(), SingleStepSupplierFact.Verification.VERIFIED,
                observation, trade, now, org.apache.commons.codec.digest.DigestUtils.sha256(fields.get("sign").textValue()), null, false);
    }
}
