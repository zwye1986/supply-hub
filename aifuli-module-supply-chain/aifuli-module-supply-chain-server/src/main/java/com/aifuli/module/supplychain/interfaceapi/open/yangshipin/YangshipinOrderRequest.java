package com.aifuli.module.supplychain.interfaceapi.open.yangshipin;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record YangshipinOrderRequest(String orderNo, String payOrderNo) {
}
