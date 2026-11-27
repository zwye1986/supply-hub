package com.aifuli.module.supplychain.application.facade;

import com.aifuli.module.supplychain.border.scenicticket.application.ScenicTicketLifecycle;
import com.aifuli.module.supplychain.border.scenicticket.application.ScenicTicketOrderCreationCoordinator;
import com.aifuli.module.supplychain.border.scenicticket.domain.ScenicOperationAction;
import com.aifuli.module.supplychain.infrastructure.identity.BusinessNoGenerator;
import com.aifuli.module.supplychain.infrastructure.identity.OrderNoAllocationService;
import com.aifuli.module.supplychain.supplieradapter.scenic.ScenicTicketSupplier;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerProjectAccessResolver;
import com.aifuli.module.supplychain.tradecore.buyer.application.BuyerResolver;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicCatalogService;
import com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class YangshipinScenicTicketFacadeTest {
    private ScenicTicketLifecycle lifecycle;
    private ScenicTicketSupplier supplier;
    private ScenicTicketResultRecorder recorder;
    private YangshipinScenicTicketFacade facade;

    @BeforeEach
    void setUp() {
        lifecycle = mock(ScenicTicketLifecycle.class);
        supplier = mock(ScenicTicketSupplier.class);
        recorder = mock(ScenicTicketResultRecorder.class);
        ObjectProvider<ScenicTicketSupplier> supplierProvider = mock(ObjectProvider.class);
        when(supplierProvider.getIfAvailable()).thenReturn(supplier);
        ObjectProvider<ScenicTicketResultRecorder> recorderProvider = mock(ObjectProvider.class);
        when(recorderProvider.getObject()).thenReturn(recorder);
        facade = new YangshipinScenicTicketFacade(lifecycle, mock(ScenicCatalogService.class),
                mock(BuyerProjectAccessResolver.class), mock(BuyerResolver.class),
                mock(com.aifuli.module.supplychain.border.scenicticket.application.ScenicTicketSensitiveCodec.class),
                mock(ScenicTicketOrderCreationCoordinator.class), mock(BusinessNoGenerator.class), supplierProvider, recorderProvider);
        when(recorder.record(any(), any(), any())).thenAnswer(invocation ->
                new ScenicTicketException(com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketFailure.RESULT_UNKNOWN,
                        "待核实"));
    }

    @Test
    void onlyReturnsSuccessAfterFullIssueCommit() {
        var preparation = new ScenicTicketLifecycle.IssuePreparation(new ScenicTicketSupplier.IssueRequest(
                "ORDER", "OP", "LOCK", List.of(1, 2)), null, false, false);
        when(lifecycle.prepareIssue(1L, "ORDER", "PAY")).thenReturn(preparation);
        var issued = new ScenicTicketSupplier.IssueData("ORDER-CODE", List.of(
                new ScenicTicketSupplier.IssuedTicket(1, "T1", "QR1"),
                new ScenicTicketSupplier.IssuedTicket(2, "T2", "QR2")));
        when(supplier.issue(preparation.request())).thenReturn(ScenicTicketSupplier.SupplierResult.success(issued));
        facade.complete(1L, 2L, "ORDER", "PAY");
        verify(lifecycle).issueSucceeded("ORDER", issued);
        verify(supplier, never()).query(any());
    }

    @Test
    void incompleteSupplierTicketsDoNotReturnSuccess() {
        var preparation = new ScenicTicketLifecycle.IssuePreparation(new ScenicTicketSupplier.IssueRequest(
                "ORDER", "OP", "LOCK", List.of(1, 2)), null, false, false);
        when(lifecycle.prepareIssue(1L, "ORDER", "PAY")).thenReturn(preparation);
        var partial = new ScenicTicketSupplier.IssueData("ORDER-CODE", List.of(
                new ScenicTicketSupplier.IssuedTicket(1, "T1", "QR1")));
        when(supplier.issue(preparation.request())).thenReturn(ScenicTicketSupplier.SupplierResult.success(partial));
        doThrow(new ScenicTicketException(com.aifuli.module.supplychain.tradecore.catalog.scenic.ScenicTicketFailure.RESULT_UNKNOWN,
                "不完整")).when(lifecycle).issueSucceeded("ORDER", partial);
        assertThatThrownBy(() -> facade.complete(1L, 2L, "ORDER", "PAY"))
                .isInstanceOf(ScenicTicketException.class);
        verify(recorder).unknown("ORDER", ScenicOperationAction.ISSUE, "INCOMPLETE_ISSUE_RESULT");
    }

    @Test
    void lostResponseRecoversWithOriginalRequestNumberWithoutReissue() {
        var preparation = new ScenicTicketLifecycle.IssuePreparation(new ScenicTicketSupplier.IssueRequest(
                "ORDER", "OP", "LOCK", List.of(1)), new ScenicTicketSupplier.QueryRequest("ORDER", "OP", null),
                false, true);
        when(lifecycle.prepareIssue(1L, "ORDER", "PAY")).thenReturn(preparation);
        var issued = new ScenicTicketSupplier.IssueData("ORDER-CODE", List.of(
                new ScenicTicketSupplier.IssuedTicket(1, "T1", "QR1")));
        when(supplier.query(preparation.recovery())).thenReturn(ScenicTicketSupplier.SupplierResult.success(
                new ScenicTicketSupplier.QueryData(null, null, issued)));
        facade.complete(1L, 2L, "ORDER", "PAY");
        verify(supplier, never()).issue(any());
        verify(lifecycle).issueSucceeded("ORDER", issued);
    }

    @Test
    void localQueryNeverCallsSupplier() {
        facade.info(1L, 2L, "ORDER", "PAY");
        verify(lifecycle).queryIssued(1L, "ORDER", "PAY");
        verifyNoInteractions(supplier);
    }
}
