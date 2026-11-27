package com.aifuli.module.supplychain.tradecore.catalog.scenic;

import java.math.BigDecimal;
import java.util.Set;

/** 锁票入口不变量；所有校验均在真实供应商调用前完成。 */
public final class ScenicTicketSaleValidator {
    private static final Set<String> CREDENTIAL_TYPES = Set.of("idcard", "passport",
            "foreign_resident_idcard", "hk_macao_tw_rp", "tw_travel_permit");

    private ScenicTicketSaleValidator() { }

    public static long validateNewRequest(ScenicTicketSaleRequest request, long unitPriceCents) {
        if (request == null || blank(request.scenicCode()) || blank(request.repertoireCode())
                || blank(request.sessionCode()) || blank(request.priceCode()) || blank(request.payOrderNo())
                || request.quantity() == null || request.quantity() <= 0 || request.amount() == null
                || request.visitors() == null || request.visitors().size() != request.quantity()) {
            throw invalid();
        }
        for (ScenicTicketVisitor visitor : request.visitors()) {
            if (visitor == null || blank(visitor.name()) || blank(visitor.mobile())
                    || blank(visitor.credentials()) || !CREDENTIAL_TYPES.contains(visitor.credentialsType())) {
                throw invalid();
            }
        }
        final long amount;
        try {
            amount = request.amount().longValueExact();
        } catch (ArithmeticException exception) {
            throw new ScenicTicketException(ScenicTicketFailure.INVALID_ARGUMENT, "票款必须为整数分", exception);
        }
        final long expected;
        try {
            expected = Math.multiplyExact(unitPriceCents, request.quantity().longValue());
        } catch (ArithmeticException exception) {
            throw new ScenicTicketException(ScenicTicketFailure.INVALID_ARGUMENT, "票款超出可表示范围", exception);
        }
        if (amount != expected) throw invalid();
        return amount;
    }

    public static void validateOrderNumbers(String orderNo, String payOrderNo) {
        if (blank(orderNo) || blank(payOrderNo)) throw invalid();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static ScenicTicketException invalid() {
        return new ScenicTicketException(ScenicTicketFailure.INVALID_ARGUMENT, "锁票参数或逐票实名信息不符合契约");
    }
}
