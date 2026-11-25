package com.aifuli.module.supplychain.border.scenicticket.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ScenicOrderProtocolStatusTest {

    @Test
    void aggregatesOnlyCommittedTicketFacts() {
        assertThat(ScenicOrderProtocolStatus.aggregate(List.of(
                ScenicTicketStatus.UNUSED, ScenicTicketStatus.UNUSED))).isEqualTo(3);
        assertThat(ScenicOrderProtocolStatus.aggregate(List.of(
                ScenicTicketStatus.REDEEMED, ScenicTicketStatus.REDEEMED))).isEqualTo(5);
        assertThat(ScenicOrderProtocolStatus.aggregate(List.of(
                ScenicTicketStatus.REFUNDED, ScenicTicketStatus.REFUNDED))).isEqualTo(6);
        assertThat(ScenicOrderProtocolStatus.aggregate(List.of(
                ScenicTicketStatus.UNUSED, ScenicTicketStatus.REDEEMED))).isEqualTo(7);
        assertThat(ScenicOrderProtocolStatus.aggregate(List.of(
                ScenicTicketStatus.UNUSED, ScenicTicketStatus.REFUNDED))).isEqualTo(8);
        assertThatThrownBy(() -> ScenicOrderProtocolStatus.aggregate(List.of(
                ScenicTicketStatus.REDEEMED, ScenicTicketStatus.REFUNDED)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ScenicOrderProtocolStatus.aggregate(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void exposesStringTicketStatus() {
        assertThat(ScenicTicketStatus.UNUSED.protocolCode()).isEqualTo("1");
        assertThat(ScenicTicketStatus.REDEEMED.protocolCode()).isEqualTo("2");
        assertThat(ScenicTicketStatus.REFUNDED.protocolCode()).isEqualTo("3");
    }
}
