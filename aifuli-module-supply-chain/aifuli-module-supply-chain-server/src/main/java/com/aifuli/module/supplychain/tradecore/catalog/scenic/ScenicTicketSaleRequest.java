package com.aifuli.module.supplychain.tradecore.catalog.scenic;

import java.math.BigDecimal;
import java.util.List;

/** 首次锁票输入；重放以订单快照为准，不重新使用当前目录价格。 */
public record ScenicTicketSaleRequest(String scenicCode, String repertoireCode, String sessionCode,
                                      String priceCode, Integer quantity, BigDecimal amount,
                                      String payOrderNo, List<ScenicTicketVisitor> visitors) {
}
