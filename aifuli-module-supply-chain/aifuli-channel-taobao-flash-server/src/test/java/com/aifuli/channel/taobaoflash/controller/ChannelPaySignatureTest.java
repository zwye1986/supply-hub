package com.aifuli.channel.taobaoflash.controller;

import com.aifuli.channel.taobaoflash.service.ChannelPaymentService;
import com.aifuli.channel.taobaoflash.service.ChannelRefundService;
import com.aifuli.module.supplychain.api.o2o.dto.PaymentPreparationTicketDTO;
import com.alibaba.fastjson.parser.ParserConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eleme.openapi.h5.sdk.pay.enums.PayStatus;
import eleme.openapi.h5.sdk.pay.enums.RefundStatus;
import eleme.openapi.h5.sdk.pay.enums.ReturnCode;
import eleme.openapi.h5.sdk.pay.model.response.QueryPayResponse;
import eleme.openapi.h5.sdk.pay.model.response.RefundResponse;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ChannelPaySignatureTest {

    private static final String CHANNEL_PATH = "/tbsg/channel";
    private static final String TRANSACTION_ID = "TX-731";
    private static final ObjectMapper JSON = new ObjectMapper();

    private static KeyPair platform;
    private static KeyPair merchant;

    private final ChannelPaymentService payments = mock(ChannelPaymentService.class);
    private final ChannelRefundService refunds = mock(ChannelRefundService.class);
    private MockMvc mvc;

    @BeforeAll
    static void generateKeyPairs() throws Exception {
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        platform = rsa.generateKeyPair();
        merchant = rsa.generateKeyPair();
    }

    @BeforeEach
    void setUp() {
        ChannelPayController controller = new ChannelPayController(payments, refunds);
        ReflectionTestUtils.setField(controller, "platformPublicKey", encode(platform.getPublic().getEncoded()));
        ReflectionTestUtils.setField(controller, "merchantPrivateKey", encode(merchant.getPrivate().getEncoded()));
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setMessageConverters(new StringHttpMessageConverter(UTF_8)).build();
    }

    @Test
    void applicationClasspathEnablesSafeMode() {
        assertThat(ParserConfig.getGlobalInstance().isSafeMode()).isTrue();
    }

    @Test
    void signedPayFormRedirectsToCashier() throws Exception {
        String cashier = "https://cashier.example.test/pay/SC-18";
        PaymentPreparationTicketDTO ticket = new PaymentPreparationTicketDTO();
        ticket.setLaunchDescriptor(cashier);
        when(payments.preparePayment(argThat(req -> TRANSACTION_ID.equals(req.getTransactionId())
                && Integer.valueOf(731).equals(req.getPayAmount())))).thenReturn(ticket);

        mvc.perform(post(CHANNEL_PATH + "/pay").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("transactionId", TRANSACTION_ID).param("payAmount", "731")
                        .param("sign", signRequest("payAmount=731&transactionId=" + TRANSACTION_ID)))
                .andExpect(status().isFound()).andExpect(redirectedUrl(cashier));
    }

    @Test
    void signedQueryReturnsVerifiablePaymentStatus() throws Exception {
        QueryPayResponse response = new QueryPayResponse();
        response.setReturnCode(ReturnCode.SUCCESS.getCode());
        response.setTransactionId(TRANSACTION_ID);
        response.setOutTradeNo("SC-18");
        response.setPayAmount(731);
        response.setPayStatus(PayStatus.SUCCESS.getCode());
        when(payments.queryPay(argThat(req -> TRANSACTION_ID.equals(req.getTransactionId())))).thenReturn(response);

        JsonNode result = performJson("/queryPay", Map.of("transactionId", TRANSACTION_ID,
                "sign", signRequest("transactionId=" + TRANSACTION_ID)));

        assertMerchantSignature(result, "nonceStr=%s&outTradeNo=SC-18&payAmount=731&payStatus="
                + PayStatus.SUCCESS.getCode() + "&returnCode=" + ReturnCode.SUCCESS.getCode()
                + "&transactionId=" + TRANSACTION_ID);
    }

    @Test
    void signedRefundReturnsVerifiableRefundStatus() throws Exception {
        RefundResponse response = new RefundResponse();
        response.setReturnCode(ReturnCode.SUCCESS.getCode());
        response.setOutRefundNo("SR-42");
        response.setRefundAmount(219);
        response.setRefundStatus(RefundStatus.PROCESSING.getCode());
        when(refunds.acceptRefund(argThat(req -> TRANSACTION_ID.equals(req.getTransactionId())
                && "RF-36".equals(req.getRefundNo()) && Integer.valueOf(219).equals(req.getRefundAmount()))))
                .thenReturn(response);

        JsonNode result = performJson("/refund", Map.of("transactionId", TRANSACTION_ID, "refundNo", "RF-36",
                "refundAmount", 219, "sign", signRequest("refundAmount=219&refundNo=RF-36&transactionId="
                        + TRANSACTION_ID)));

        assertMerchantSignature(result, "nonceStr=%s&outRefundNo=SR-42&refundAmount=219&refundStatus="
                + RefundStatus.PROCESSING.getCode() + "&returnCode=" + ReturnCode.SUCCESS.getCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/pay", "/queryPay", "/refund"})
    void tamperedRequestReturnsSignedRejectionWithoutInvokingBusinessService(String path) throws Exception {
        String signature = signRequest("transactionId=" + TRANSACTION_ID);
        JsonNode result = "/pay".equals(path)
                ? perform(post(CHANNEL_PATH + path).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("transactionId", "TX-732").param("sign", signature))
                : performJson(path, Map.of("transactionId", "TX-732", "sign", signature));

        assertThat(result.path("returnCode").asText()).isEqualTo(ReturnCode.SIGN_ERROR.getCode());
        assertMerchantSignature(result, "nonceStr=%s&returnCode=" + ReturnCode.SIGN_ERROR.getCode()
                + "&returnMsg=签名验证失败");
        verifyNoInteractions(payments, refunds);
    }

    private JsonNode performJson(String path, Map<String, ?> body) throws Exception {
        return perform(post(CHANNEL_PATH + path).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(body)));
    }

    private JsonNode perform(MockHttpServletRequestBuilder request) throws Exception {
        return JSON.readTree(mvc.perform(request).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
    }

    private static String signRequest(String canonical) throws Exception {
        Signature rsa = Signature.getInstance("SHA256withRSA");
        rsa.initSign(platform.getPrivate());
        rsa.update(canonical.getBytes(UTF_8));
        return encode(rsa.sign());
    }

    // 对实际响应核对业务字段与签名原文，再用 JCA 独立验签，避免 SDK 自签自验。
    private static void assertMerchantSignature(JsonNode result, String canonicalTemplate) throws Exception {
        String nonce = result.path("nonceStr").asText();
        assertThat(nonce).matches("[a-zA-Z]{32}");
        Map<String, String> fields = new TreeMap<>();
        result.fields().forEachRemaining(field -> fields.put(field.getKey(), field.getValue().asText()));
        String signature = fields.remove("sign");
        String canonical = fields.entrySet().stream().map(field -> field.getKey() + "=" + field.getValue())
                .collect(Collectors.joining("&"));
        assertThat(canonical).isEqualTo(canonicalTemplate.formatted(nonce));

        Signature rsa = Signature.getInstance("SHA256withRSA");
        rsa.initVerify(merchant.getPublic());
        rsa.update(canonical.getBytes(UTF_8));
        assertThat(rsa.verify(Base64.getDecoder().decode(signature))).isTrue();
    }

    private static String encode(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }
}
