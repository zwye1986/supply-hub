package com.aifuli.module.supplychain.interfaceapi.open.yangshipin;

import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketSaleRequest;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketVisitor;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.math.BigDecimal;
import java.util.List;

/** 八项锁票字段全部必填；amount以BigDecimal读取防止double丢精度。 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record YangshipinLockRequest(String projectId, String repertoireId, String sessionId, String priceId,
                                    Integer quantity, BigDecimal amount, String payOrderNo,
                                    List<VisitorInfo> visitorInfos) {
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record VisitorInfo(String name, String mobile, String credentials, String credentialsType) { }

    ScenicTicketSaleRequest toDomain() {
        return new ScenicTicketSaleRequest(projectId, repertoireId, sessionId, priceId, quantity, amount, payOrderNo,
                visitorInfos == null ? null : visitorInfos.stream()
                        .map(v -> new ScenicTicketVisitor(v.name(), v.mobile(), v.credentials(), v.credentialsType())).toList());
    }
}
