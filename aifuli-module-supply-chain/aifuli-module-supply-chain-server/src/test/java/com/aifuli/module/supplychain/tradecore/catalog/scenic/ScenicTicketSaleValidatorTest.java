package com.aifuli.module.supplychain.tradecore.catalog.scenic;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ScenicTicketSaleValidatorTest {

    @Test
    void requiresExactCentAmountAndOneVisitorPerTicket() {
        var visitors = List.of(new ScenicTicketVisitor("甲", "13800000000", "ID-A", "idcard"),
                new ScenicTicketVisitor("乙", "13900000000", "ID-B", "passport"));
        var request = new ScenicTicketSaleRequest("SCENIC", "REPERTOIRE", "SESSION", "PRICE",
                2, new BigDecimal("12000"), "YSP-001", visitors);

        assertThat(ScenicTicketSaleValidator.validateNewRequest(request, 6000L)).isEqualTo(12000L);
        assertThatThrownBy(() -> ScenicTicketSaleValidator.validateNewRequest(
                new ScenicTicketSaleRequest("SCENIC", "REPERTOIRE", "SESSION", "PRICE", 2,
                        new BigDecimal("12000.5"), "YSP-001", visitors), 6000L))
                .isInstanceOf(ScenicTicketException.class)
                .extracting(ex -> ((ScenicTicketException) ex).reason())
                .isEqualTo(ScenicTicketFailure.INVALID_ARGUMENT);
        assertThatThrownBy(() -> ScenicTicketSaleValidator.validateNewRequest(
                new ScenicTicketSaleRequest("SCENIC", "REPERTOIRE", "SESSION", "PRICE", 2,
                        new BigDecimal("11999"), "YSP-001", visitors), 6000L))
                .isInstanceOf(ScenicTicketException.class);
        assertThatThrownBy(() -> ScenicTicketSaleValidator.validateNewRequest(
                new ScenicTicketSaleRequest("SCENIC", "REPERTOIRE", "SESSION", "PRICE", 2,
                        new BigDecimal("12000"), "YSP-001", visitors.subList(0, 1)), 6000L))
                .isInstanceOf(ScenicTicketException.class);
    }

    @Test
    void rejectsBlankCombinationAndUnknownCredentialTypeBeforeCallingSupplier() {
        assertThatThrownBy(() -> ScenicTicketSaleValidator.validateNewRequest(
                new ScenicTicketSaleRequest("", "REPERTOIRE", "SESSION", "PRICE", 1,
                        BigDecimal.ONE, "YSP-001", List.of(new ScenicTicketVisitor(
                        "甲", "13800000000", "ID-A", "other"))), 1L))
                .isInstanceOf(ScenicTicketException.class)
                .extracting(ex -> ((ScenicTicketException) ex).reason())
                .isEqualTo(ScenicTicketFailure.INVALID_ARGUMENT);
    }
}
