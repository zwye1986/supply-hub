package com.aifuli.module.supplychain.supplieradapter.cardshop;

import com.aifuli.module.supplychain.border.fulfillment.domain.*;
import com.aifuli.module.supplychain.infrastructure.token.cardshop.CardshopTokenManager;
import com.aifuli.module.supplychain.supplieradapter.CompositeOperationExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 通过公开执行器验证单次发送及已有适配器分派不变。 */
class CardshopOperationExecutorTest {
    private final CardshopHttpClient http = mock(CardshopHttpClient.class);
    private final CardshopTokenManager tokens = mock(CardshopTokenManager.class);
    private final CardshopOperationExecutor executor = new CardshopOperationExecutor(http,tokens,new CardshopProtocol());
    private OperationTicket ticket() { return CardshopProtocolTest.ticket().toBuilder().baseUrl("https://cardshop.invalid")
            .merchantAccount("APP").connectTimeoutMs(1000).readTimeoutMs(1500).traceId("TRACE").build(); }
    @Test void authenticationRejectionInvalidatesOnlyUsedTokenAndDoesNotReplayCreate() throws Exception {
        when(tokens.acquire(anyString(),anyString(),anyString(),anyString(),anyInt(),anyInt())).thenReturn("TOKEN");
        when(http.post(anyString(),anyString(),any(),anyString(),anyString(),anyInt(),anyInt()))
                .thenReturn(new CardshopHttpClient.Exchange(200,new ObjectMapper().readTree("{\"code\":401}"),null));
        assertThat(executor.execute(ticket()).outcomeClass()).isEqualTo(OperationOutcomeClass.RESULT_UNKNOWN);
        verify(tokens).invalidate("https://cardshop.invalid","APP","TOKEN");
        verify(http,times(1)).post(eq("https://cardshop.invalid"),eq(CardshopProtocol.CREATE_PATH),any(),eq("TOKEN"),eq("TRACE"),eq(1000),eq(1500));
        verify(tokens,times(1)).acquire(anyString(),anyString(),anyString(),anyString(),anyInt(),anyInt());
    }
    @Test void timeoutKeepsUnknownAndNeverRetriesCreateOrFallsBackToOtherExecutor() throws Exception {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(CardshopOperationExecutor.class);
        var logs = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        logs.start(); logger.addAppender(logs);
        try {
        when(tokens.acquire(anyString(),anyString(),anyString(),anyString(),anyInt(),anyInt())).thenReturn("TOKEN");
        when(http.post(anyString(),anyString(),any(),anyString(),anyString(),anyInt(),anyInt()))
                .thenThrow(new IOException("synthetic-sensitive-value",new java.net.SocketTimeoutException("sensitive-cause")));
        var legacy = mock(OperationExecutorPort.class); when(legacy.supports("LEGACY")).thenReturn(true);
        var composite = new CompositeOperationExecutor(List.of(legacy,executor));
        assertThat(composite.execute(ticket()).outcomeClass()).isEqualTo(OperationOutcomeClass.RESULT_UNKNOWN);
        verify(http,times(1)).post(anyString(),anyString(),any(),anyString(),anyString(),anyInt(),anyInt());
        verify(legacy,never()).execute(any());
        var old = ticket().toBuilder().adapterType("LEGACY").build();
        var accepted = OperationOutcome.builder().outcomeClass(OperationOutcomeClass.ACCEPTED).build();
        when(legacy.execute(old)).thenReturn(accepted); assertThat(composite.execute(old)).isSameAs(accepted);
        assertThat(logs.list).hasSize(1);
        assertThat(logs.list.getFirst().getFormattedMessage()).contains("java.io.IOException", "java.net.SocketTimeoutException")
                .doesNotContain("synthetic-sensitive-value", "sensitive-cause", "TOKEN");
        assertThat(logs.list.getFirst().getThrowableProxy()).isNull();
        } finally { logger.detachAppender(logs); logs.stop(); }
    }
    @Test void queryUsesOriginalBillnoAndMissingMaterialCannotSend() throws Exception {
        when(tokens.acquire(anyString(),anyString(),anyString(),anyString(),anyInt(),anyInt())).thenReturn("TOKEN");
        when(http.post(anyString(),anyString(),any(),anyString(),anyString(),anyInt(),anyInt()))
                .thenReturn(new CardshopHttpClient.Exchange(503,new ObjectMapper().createObjectNode(),null));
        assertThat(executor.execute(ticket().toBuilder().operationKind(FulfillmentOperationKind.QUERY_ORDER).build()).outcomeClass())
                .isEqualTo(OperationOutcomeClass.RESULT_UNKNOWN);
        verify(http).post(anyString(),eq(CardshopProtocol.QUERY_PATH),argThat(body -> body.path("out_order_sn").asText().equals("BO_Test-1")
                && body.path("operation").asText().equals("ORDER_QUERY")),eq("TOKEN"),anyString(),anyInt(),anyInt());
        clearInvocations(tokens,http);
        assertThat(executor.execute(ticket().toBuilder().cardshopCredentialMaterial(null).build()).outcomeClass()).isEqualTo(OperationOutcomeClass.MANUAL_REQUIRED);
        verifyNoInteractions(tokens,http);
    }
}
