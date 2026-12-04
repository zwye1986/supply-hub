package com.aifuli.module.supplychain.border.fulfillment;

import com.aifuli.module.supplychain.border.fulfillment.application.singlestep.SingleStepCallbackApplicationService;
import com.aifuli.module.supplychain.border.fulfillment.domain.SingleStepCallbackException;
import com.aifuli.module.supplychain.interfaceapi.callback.SingleStepSupplierCallbackController;
import com.aifuli.module.supplychain.infrastructure.security.SupplyChainSecurityConfiguration;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.http.MediaType;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.assertj.core.api.Assertions.*;

/** 与cardshop一致：提交后success，处理失败纯文本fail；不修改华昇HTTP合同。 */
class SingleStepCallbackRestContractTest {
    private SingleStepCallbackApplicationService application;
    private MockMvc mvc;
    @BeforeEach void start() {
        application = mock(SingleStepCallbackApplicationService.class);
        mvc = MockMvcBuilders.standaloneSetup(new SingleStepSupplierCallbackController(application))
                .addFilters(new com.aifuli.framework.tracer.core.filter.TraceFilter()).build();
    }
    @Test void supplierWithoutTraceHeaderUsesExistingEntryTrace() throws Exception {
        var response = mvc.perform(post("/callbacks/suppliers/renyue/5").contentType(MediaType.APPLICATION_FORM_URLENCODED).content("x=y"))
                .andExpect(status().isOk()).andReturn().getResponse();
        var trace = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(application).handleRenyue(eq(5L), any(), trace.capture());
        assertThat(trace.getValue()).isNotBlank().isEqualTo(response.getHeader("trace-id"));
        assertThat(org.slf4j.MDC.get("traceId")).isNull();
    }
    @Test void szCardUsesDedicatedJsonEntryAndExactAckAfterCommit() throws Exception {
        String path = "/callbacks/suppliers/sz-card/5";
        mvc.perform(post(path).contentType(MediaType.APPLICATION_FORM_URLENCODED)).andExpect(content().bytes("fail".getBytes()));
        mvc.perform(post(path + "?sign=query").contentType(MediaType.APPLICATION_JSON)).andExpect(content().bytes("fail".getBytes()));
        verifyNoInteractions(application);
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN)).andExpect(content().bytes("success".getBytes()));
        verify(application).handleSzCard(eq(5L), any(), anyString());
        doThrow(new IllegalStateException("private")).when(application).handleSzCard(any(), any(), any());
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)).andExpect(content().bytes("fail".getBytes()));
    }
    @Test void successIsExactPlaintextAndServiceReceivesRawBodyBeforeAck() throws Exception {
        doAnswer(call -> { assertThat(((java.io.InputStream) call.getArgument(1)).readAllBytes()).containsExactly("StoreNo=raw%2Bbody".getBytes()); return null; })
                .when(application).handleRenyue(eq(5L), any(), eq("trace-http"));
        mvc.perform(post("/callbacks/suppliers/renyue/5").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .header("trace-id", "trace-http").content("StoreNo=raw%2Bbody"))
                .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN)).andExpect(content().bytes("success".getBytes()));
        verify(application).handleRenyue(eq(5L), any(), eq("trace-http"));
    }
    @ParameterizedTest @EnumSource(SingleStepCallbackException.Code.class)
    void failureIs200PlaintextFailWithoutErrorJson(SingleStepCallbackException.Code code) throws Exception {
        doThrow(new SingleStepCallbackException(code)).when(application).handleRenyue(any(), any(), any());
        mvc.perform(post("/callbacks/suppliers/renyue/5").contentType(MediaType.APPLICATION_FORM_URLENCODED).content("x=y"))
                .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().bytes("fail".getBytes()))
                .andExpect(jsonPath("$.code").doesNotExist());
    }
    @Test void rolledBackOrUnexpectedFailureCannotAckOrEchoException() throws Exception {
        doThrow(new IllegalStateException("PRIVATE_TARGET_OR_SQL", new java.sql.SQLException("PRIVATE_KEY")))
                .when(application).handleRenyue(any(), any(), any());
        var response = mvc.perform(post("/callbacks/suppliers/renyue/5").contentType(MediaType.APPLICATION_FORM_URLENCODED).content("x=y"))
                .andExpect(status().isOk()).andExpect(content().bytes("fail".getBytes())).andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("PRIVATE", "success");
    }
    /** 业务拒绝单行WARN；不以供应商HTTP200或异常原文冒充成功/安全响应。 */
    @Test void serviceRejectionIsWarnWithoutStackOrOriginalMessage() throws Exception {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(SingleStepSupplierCallbackController.class);
        var logs = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        logs.start(); logger.addAppender(logs);
        try {
            doThrow(new com.aifuli.framework.common.exception.ServiceException(12345, "SYNTHETIC_PRIVATE_REJECTION"))
                    .when(application).handleRenyue(any(), any(), any());
            var response = mvc.perform(post("/callbacks/suppliers/renyue/5").contentType(MediaType.APPLICATION_FORM_URLENCODED))
                    .andExpect(status().isOk()).andExpect(content().bytes("fail".getBytes()))
                    .andReturn().getResponse();
            assertThat(response.getContentAsString()).doesNotContain("SYNTHETIC_PRIVATE_REJECTION");
            assertThat(logs.list).hasSize(1).allSatisfy(event -> {
                assertThat(event.getLevel()).isEqualTo(ch.qos.logback.classic.Level.WARN);
                assertThat(event.getThrowableProxy()).isNull();
                assertThat(event.getFormattedMessage()).doesNotContain("SYNTHETIC_PRIVATE_REJECTION");
            });
        } finally { logger.detachAppender(logs); logs.stop(); }
    }

    /** 安全异常副本不能丢失suppressed；循环异常图必须有界且不读取原消息。 */
    @Test void systemFailurePreservesSanitizedCauseAndSuppressedWithoutCycles() throws Exception {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(SingleStepSupplierCallbackController.class);
        var logs = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        logs.start(); logger.addAppender(logs);
        try {
            var cause = new java.sql.SQLException("SYNTHETIC_PRIVATE_CAUSE");
            var failure = new IllegalStateException("SYNTHETIC_PRIVATE_FAILURE", cause);
            var suppressed = new java.io.IOException("SYNTHETIC_PRIVATE_SUPPRESSED");
            failure.addSuppressed(suppressed); suppressed.addSuppressed(failure);
            doThrow(failure).when(application).handleRenyue(any(), any(), any());
            mvc.perform(post("/callbacks/suppliers/renyue/5").contentType(MediaType.APPLICATION_FORM_URLENCODED))
                    .andExpect(status().isOk()).andExpect(content().bytes("fail".getBytes()));
            assertThat(logs.list).hasSize(1);
            var event = logs.list.getFirst();
            assertThat(event.getLevel()).isEqualTo(ch.qos.logback.classic.Level.ERROR);
            var safe = event.getThrowableProxy();
            assertThat(safe.getMessage()).isEqualTo(IllegalStateException.class.getName());
            assertThat(safe.getCause().getMessage()).isEqualTo(java.sql.SQLException.class.getName());
            assertThat(safe.getSuppressed()).hasSize(1);
            assertThat(safe.getSuppressed()[0].getMessage()).isEqualTo(java.io.IOException.class.getName());
            assertThat(ch.qos.logback.classic.spi.ThrowableProxyUtil.asString(safe)).doesNotContain("SYNTHETIC_PRIVATE");
        } finally { logger.detachAppender(logs); logs.stop(); }
    }

    @ParameterizedTest @ValueSource(strings = {"bad", "0", "-1", "9223372036854775808"})
    void invalidVersionReturns200ErrorNotFramework400(String version) throws Exception {
        mvc.perform(post("/callbacks/suppliers/renyue/" + version).contentType(MediaType.APPLICATION_FORM_URLENCODED).content("x=y"))
                .andExpect(status().isOk()).andExpect(content().string("fail"));
        verifyNoInteractions(application);
    }
    @ParameterizedTest @ValueSource(strings = {"application/json", "text/plain", "application/*", "*/*", "application/x-www-form-urlencoded;charset=GBK"})
    void unsupportedContentTypeReturns200Error(String type) throws Exception {
        mvc.perform(post("/callbacks/suppliers/renyue/5").contentType(type).content("x=y"))
                .andExpect(status().isOk()).andExpect(content().string("fail"));
        verifyNoInteractions(application);
    }
    @Test void queryParametersCannotEnterFormAuthentication() throws Exception {
        mvc.perform(post("/callbacks/suppliers/renyue/5?StoreNo=query").contentType(MediaType.APPLICATION_FORM_URLENCODED).content("x=y"))
                .andExpect(status().isOk()).andExpect(content().string("fail"));
        verifyNoInteractions(application);
    }
    @Test void tokenBypassIsOnlyOnePostPathSegment() throws Exception {
        try (var context = new org.springframework.web.context.support.AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new org.springframework.mock.web.MockServletContext()); context.register(Security.class); context.refresh();
            var filter = context.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class);
            var secured = MockMvcBuilders.standaloneSetup(new SingleStepSupplierCallbackController(application),
                    new com.aifuli.module.supplychain.interfaceapi.callback.HnCswCallbackController(application)).addFilters(filter).build();
            secured.perform(post("/callbacks/suppliers/renyue/5").contentType(MediaType.APPLICATION_FORM_URLENCODED)).andExpect(status().isOk());
            secured.perform(post("/callbacks/suppliers/hn-csw/5").contentType(MediaType.TEXT_PLAIN))
                    .andExpect(status().isBadRequest()).andExpect(content().string("{\"code\":1}"));
            for (String path : java.util.List.of("/callbacks/suppliers/renyue/5/extra", "/callbacks/suppliers/renyue",
                    "/callbacks/suppliers/hn-csw/5/extra", "/callbacks/suppliers/hn-csw", "/admin-api/supply-chain/supplier")) {
                assertThat(secured.perform(post(path)).andReturn().getResponse().getStatus()).isIn(401, 403);
            }
            assertThat(secured.perform(get("/callbacks/suppliers/renyue/5")).andReturn().getResponse().getStatus()).isIn(401, 403);
            assertThat(secured.perform(get("/callbacks/suppliers/hn-csw/5")).andReturn().getResponse().getStatus()).isIn(401, 403);
        }
    }
    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
    @org.springframework.web.servlet.config.annotation.EnableWebMvc
    static class Security {
        @org.springframework.context.annotation.Bean org.springframework.security.web.SecurityFilterChain filter(org.springframework.security.config.annotation.web.builders.HttpSecurity http) throws Exception {
            http.csrf(c -> c.disable());
            http.authorizeHttpRequests(registry -> { new SupplyChainSecurityConfiguration().supplyChainAuthorizeRequestsCustomizer().customize(registry); registry.anyRequest().denyAll(); });
            return http.build();
        }
    }
}
