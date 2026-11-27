package com.aifuli.module.supplychain.infrastructure.security;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aifuli.framework.apilog.core.annotation.ApiAccessLog;
import com.aifuli.framework.apilog.core.filter.ApiAccessLogFilter;
import com.aifuli.framework.apilog.core.interceptor.ApiAccessLogInterceptor;
import com.aifuli.framework.common.biz.infra.logger.ApiAccessLogCommonApi;
import com.aifuli.framework.common.biz.infra.logger.ApiErrorLogCommonApi;
import com.aifuli.framework.common.biz.infra.logger.dto.ApiAccessLogCreateReqDTO;
import com.aifuli.framework.common.biz.infra.logger.dto.ApiErrorLogCreateReqDTO;
import com.aifuli.framework.common.util.http.ApiAccessLogPathUtils;
import com.aifuli.framework.common.pojo.CommonResult;
import com.aifuli.framework.web.core.util.WebFrameworkUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.http.converter.HttpMessageNotReadableException;
import com.aifuli.framework.common.util.spring.SpringUtils;
import com.aifuli.framework.web.config.WebProperties;
import com.aifuli.framework.web.core.filter.CacheRequestBodyWrapper;
import com.aifuli.framework.web.core.handler.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 凭据写入不得泄漏到共享日志链路；见
 * docs/superpowers/specs/2026-10-03-supplier-offer-publication-admin-design.md#151-凭据写入日志保护。 */
class SupplierCredentialLoggingTest {
    private static final String PATH = "/admin-api/supply-chain/supplier-config/credential-items";
    private static final String SECRET = "SYNTHETIC_CREDENTIAL_SECRET";
    /** 草稿写入使用真实管理端前缀，规则正文与凭据均受共享日志层保护。 */
    private static final String MOVIE_DRAFT = "/admin-api/supply-chain/movie/pricing/templates/drafts";

    @Test
    void credentialPathsAreProtectedWithContextAndAdjacentPathsStayOrdinary() {
        for (String path : new String[]{PATH, "/supply-chain/supplier-config/credential-items",
                "/admin-api/supply-chain/supplier-config/credential-slots",
                "/admin-api/supply-chain/supplier-config/connectors/drafts",
                "/supply-chain/supplier-config/connectors/drafts/child"}) {
            assertThat(ApiAccessLogPathUtils.isSensitivePlatformPath(path)).isTrue();
            assertThat(ApiAccessLogPathUtils.isSensitiveProtectionPath("/sc" + path, "/sc")).isTrue();
        }
        assertThat(ApiAccessLogPathUtils.isSensitivePlatformPath(PATH + "-other")).isFalse();
        assertThat(ApiAccessLogPathUtils.isSensitivePlatformPath("/admin-api/supply-chain/supplier-config/connectors/drafts-other"))
                .isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {PATH, MOVIE_DRAFT, "/admin-api/supply-chain/supplier-config/connectors/drafts",
            "/supply-chain/supplier-config/connectors/drafts/child"})
    void filterOmitsBodyAndQueryWithoutConsumingForwardedBytes(String path) throws Exception {
        ApiAccessLogCommonApi api = mock(ApiAccessLogCommonApi.class);
        WebProperties properties = new WebProperties();
        // 裸路径部署仍通过实际 Filter：配置对应 API 前缀，避免默认 /admin-api 跳过测试链。
        if (path.startsWith("/supply-chain/")) properties.getAdminApi().setPrefix("/supply-chain");
        ApiAccessLogFilter filter = new ApiAccessLogFilter(properties, "supply-chain-server", api);
        for (String body : new String[]{"{\"extraConfig\":\"{}\"}", "{\"secretValue\":\"" + SECRET + "\"}", "{invalid:" + SECRET,
                "{\"extraConfig\":\"{\\\"token\\\":\\\"" + SECRET + "\\\"}\"}",
                "{\"extraConfig\":\"{invalid:" + SECRET + "\"}"}) {
            MockHttpServletRequest raw = request("/sc" + path, body);
            raw.setContextPath("/sc");
            MockHttpServletResponse response = new MockHttpServletResponse();
            raw.setAttribute(ApiAccessLogInterceptor.ATTRIBUTE_HANDLER_METHOD,
                    new HandlerMethod(new ResponseLoggingController(), ResponseLoggingController.class.getMethod("write")));
            filter.doFilter(new CacheRequestBodyWrapper(raw), response, (req, res) -> {
                WebFrameworkUtils.setCommonResult(req, CommonResult.success(SECRET));
                assertThat(new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8)).isEqualTo(body);
            });
            ArgumentCaptor<ApiAccessLogCreateReqDTO> captor = ArgumentCaptor.forClass(ApiAccessLogCreateReqDTO.class);
            verify(api, atLeastOnce()).createApiAccessLogAsync(captor.capture());
            assertThat(captor.getValue().getRequestParams()).isNull();
            assertThat(captor.getValue().getResponseBody()).isNull();
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {PATH, MOVIE_DRAFT, "/admin-api/supply-chain/supplier-config/connectors/drafts",
            "/supply-chain/supplier-config/connectors/drafts/child"})
    void nonProductionInterceptorDoesNotPrintPlaintext(String path) throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(ApiAccessLogInterceptor.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start(); logger.addAppender(appender);
        try (var mocked = mockStatic(SpringUtils.class)) {
            mocked.when(SpringUtils::isProd).thenReturn(false);
            new ApiAccessLogInterceptor().preHandle(new CacheRequestBodyWrapper(request(path,
                    "{\"extraConfig\":\"{\\\"token\\\":\\\"" + SECRET + "\\\"}\"}")), new MockHttpServletResponse(), null);
            assertThat(appender.list).isNotEmpty();
            assertThat(appender.list).allSatisfy(event -> assertThat(event.getFormattedMessage()).doesNotContain(SECRET));
        } finally { logger.detachAppender(appender); appender.stop(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {PATH, MOVIE_DRAFT, "/admin-api/supply-chain/supplier-config/connectors/drafts",
            "/supply-chain/supplier-config/connectors/drafts/child"})
    void systemFailureOmitsCredentialBodyAndExceptionTextFromErrorLog(String path) {
        ApiErrorLogCommonApi api = mock(ApiErrorLogCommonApi.class);
        GlobalExceptionHandler handler = new GlobalExceptionHandler("supply-chain-server", api);
        MockHttpServletRequest request = request(path, "{\"extraConfig\":\"{\\\"token\\\":\\\"" + SECRET + "\\\"}\"}");
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, response));
        try {
            assertThat(handler.allExceptionHandler(request, new IllegalStateException(SECRET)).getCode()).isEqualTo(500);
            ArgumentCaptor<ApiErrorLogCreateReqDTO> captor = ArgumentCaptor.forClass(ApiErrorLogCreateReqDTO.class);
            verify(api).createApiErrorLogAsync(captor.capture());
            assertThat(captor.getValue().getRequestParams()).isEqualTo("{}");
            assertThat(captor.getValue().getExceptionMessage()).doesNotContain(SECRET);
            assertThat(captor.getValue().getExceptionStackTrace()).doesNotContain(SECRET);
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        } finally { RequestContextHolder.resetRequestAttributes(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {PATH, "/admin-api/supply-chain/supplier-config/connectors/drafts",
            "/supply-chain/supplier-config/connectors/drafts/child"})
    void invalidCredentialJsonReturnsSafeParameterError(String path) {
        GlobalExceptionHandler handler = new GlobalExceptionHandler("supply-chain-server", mock(ApiErrorLogCommonApi.class));
        MockHttpServletRequest request = request(path, "{invalid:" + SECRET);
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, response));
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start(); logger.addAppender(appender);
        try {
            var result = handler.allExceptionHandler(request, new HttpMessageNotReadableException(SECRET));
            assertThat(result.getCode()).isEqualTo(400);
            assertThat(result.getMsg()).doesNotContain(SECRET);
            assertThat(appender.list).isNotEmpty().allSatisfy(event ->
                    assertThat(event.getFormattedMessage()).doesNotContain(SECRET));
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        } finally {
            RequestContextHolder.resetRequestAttributes(); logger.detachAppender(appender); appender.stop();
        }
    }


    /** 真正封闭 Schema 拒绝及字符串解析失败仍走同一安全 Filter/异常处理链。 */
    @ParameterizedTest
    @ValueSource(strings = {"{\"token\":\"SYNTHETIC_CREDENTIAL_SECRET\"}", "{invalid:SYNTHETIC_CREDENTIAL_SECRET"})
    void draftSchemaAndMalformedExtraConfigRejectWithoutLoggingMaterial(String extra) throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        String body = json.writeValueAsString(java.util.Map.of("extraConfig", extra));
        var raw = request("/sc/admin-api/supply-chain/supplier-config/connectors/drafts", body);
        raw.setContextPath("/sc");
        var response = new MockHttpServletResponse();
        var accessApi = mock(ApiAccessLogCommonApi.class);
        var errorApi = mock(ApiErrorLogCommonApi.class);
        var handler = new GlobalExceptionHandler("supply-chain-server", errorApi);
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start(); logger.addAppender(appender);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(raw, response));
        try {
            new ApiAccessLogFilter(new WebProperties(), "supply-chain-server", accessApi)
                    .doFilter(new CacheRequestBodyWrapper(raw), response, (req, res) -> {
                        assertThat(new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8)).isEqualTo(body);
                        Exception rejection;
                        try {
                            new com.aifuli.module.supplychain.supplieradapter.metadata.ClosedJsonSchemaValidator(json)
                                    .validate("supply-chain/adapter-schemas/qnm-game-order-v1-connector.schema.json",
                                            json.readTree(json.readTree(body).get("extraConfig").asText()));
                            throw new AssertionError("Invalid extraConfig unexpectedly passed Schema");
                        } catch (Exception failure) {
                            rejection = new IllegalArgumentException("Invalid extraConfig", failure);
                        }
                        var result = handler.allExceptionHandler(raw, rejection);
                        // 保留现有 Schema IllegalArgumentException 的系统错误码；保护不得改变领域错误映射。
                        assertThat(result.getCode()).isEqualTo(500);
                        assertThat(result.getMsg()).doesNotContain(SECRET);
                        WebFrameworkUtils.setCommonResult(req, result);
                    });
            var logs = ArgumentCaptor.forClass(ApiAccessLogCreateReqDTO.class);
            verify(accessApi).createApiAccessLogAsync(logs.capture());
            assertThat(logs.getValue().getRequestParams()).isNull();
            assertThat(logs.getValue().getResponseBody()).isNull();
            assertThat(appender.list).isNotEmpty().allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).doesNotContain(SECRET);
                assertThat(event.getThrowableProxy()).isNull();
            });
            var errors = ArgumentCaptor.forClass(ApiErrorLogCreateReqDTO.class);
            verify(errorApi).createApiErrorLogAsync(errors.capture());
            assertThat(errors.getValue().getRequestParams()).isEqualTo("{}");
            assertThat(errors.getValue().getExceptionMessage()).doesNotContain(SECRET);
            assertThat(errors.getValue().getExceptionRootCauseMessage()).doesNotContain(SECRET);
            assertThat(errors.getValue().getExceptionStackTrace()).doesNotContain(SECRET);
        } finally {
            RequestContextHolder.resetRequestAttributes(); logger.detachAppender(appender); appender.stop();
        }
    }

    /** 即使控制器主动开启响应日志，凭据路径仍须强制省略。 */
    public static class ResponseLoggingController {
        @ApiAccessLog(responseEnable = true)
        public void write() { }
    }

    /** 安全层直接响应也须向访问审计传递真实结果，敏感路径仍禁止记录正文。
     * 设计见 docs/superpowers/specs/2026-10-04-logging-standardization-spec.md#311-servlet安全拒绝与访问审计业务码2026-11-11。 */
    @ParameterizedTest
    @ValueSource(strings = {"unauthorized", "sso-expired", "other-auth-error", "forbidden"})
    void securityRejectionsKeepResponseAndAuditResultsConsistent(String scenario) throws Exception {
        for (String path : new String[]{"/admin-api/supply-chain/projects", PATH}) {
            var raw = request(path, "{\"secretValue\":\"" + SECRET + "\"}");
            var response = new MockHttpServletResponse();
            var api = mock(ApiAccessLogCommonApi.class);
            int expectedCode = 401;
            String expectedMessage = "账号未登录";
            if (scenario.equals("sso-expired")) {
                com.aifuli.framework.security.core.util.SecurityFrameworkUtils.setAuthenticationError(raw,
                        CommonResult.error(40101, "平台会话已过期，请重新登录"));
                expectedCode = 40101;
                expectedMessage = "平台会话已过期，请重新登录";
            } else if (scenario.equals("other-auth-error")) {
                com.aifuli.framework.security.core.util.SecurityFrameworkUtils.setAuthenticationError(raw,
                        CommonResult.error(400, "不得直接透传的认证上下文"));
            } else if (scenario.equals("forbidden")) {
                expectedCode = 403;
                expectedMessage = "没有该操作权限";
            }
            new ApiAccessLogFilter(new WebProperties(), "supply-chain-server", api).doFilter(raw, response, (req, res) -> {
                if (scenario.equals("forbidden")) {
                    new com.aifuli.framework.security.core.handler.AccessDeniedHandlerImpl().handle(
                            raw, response, new org.springframework.security.access.AccessDeniedException("denied"));
                } else {
                    new com.aifuli.framework.security.core.handler.AuthenticationEntryPointImpl().commence(
                            raw, response, new org.springframework.security.authentication.InsufficientAuthenticationException("missing token"));
                }
            });
            var body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getContentAsString());
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(body.get("code").asInt()).isEqualTo(expectedCode);
            assertThat(body.get("msg").asText()).isEqualTo(expectedMessage);
            var audit = ArgumentCaptor.forClass(ApiAccessLogCreateReqDTO.class);
            verify(api).createApiAccessLogAsync(audit.capture());
            assertThat(audit.getValue().getResultCode()).isEqualTo(expectedCode);
            assertThat(audit.getValue().getResultMsg()).isEqualTo(expectedMessage);
            assertThat(audit.getValue().getResponseBody()).isNull();
            if (path.equals(PATH)) assertThat(audit.getValue().getRequestParams()).isNull();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 422})
    void mvcResultsStillReachAccessAudit(int code) throws Exception {
        var raw = new MockHttpServletRequest("GET", "/admin-api/supply-chain/projects");
        var response = new MockHttpServletResponse();
        var api = mock(ApiAccessLogCommonApi.class);
        new ApiAccessLogFilter(new WebProperties(), "supply-chain-server", api).doFilter(raw, response, (req, res) -> {
            CommonResult<?> result = code == 0 ? CommonResult.success(true) : CommonResult.error(422, "对照业务拒绝");
            Object actual = new com.aifuli.framework.web.core.handler.GlobalResponseBodyHandler().beforeBodyWrite(
                    result, null, org.springframework.http.MediaType.APPLICATION_JSON, null,
                    new org.springframework.http.server.ServletServerHttpRequest(raw),
                    new org.springframework.http.server.ServletServerHttpResponse(response));
            com.aifuli.framework.common.util.servlet.ServletUtils.writeJSON(response, actual);
        });
        var body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getContentAsString());
        var audit = ArgumentCaptor.forClass(ApiAccessLogCreateReqDTO.class);
        verify(api).createApiAccessLogAsync(audit.capture());
        assertThat(body.get("code").asInt()).isEqualTo(code);
        assertThat(audit.getValue().getResultCode()).isEqualTo(code);
        assertThat(audit.getValue().getResultMsg()).isEqualTo(body.get("msg").asText());
    }

    @Test
    void unhandledFailureStillPropagatesAndIsNotAuditedAsSuccess() {
        var raw = new MockHttpServletRequest("GET", "/admin-api/supply-chain/projects");
        var api = mock(ApiAccessLogCommonApi.class);
        var failure = new IllegalStateException("offline failure control");
        assertThatThrownBy(() -> new ApiAccessLogFilter(new WebProperties(), "supply-chain-server", api)
                .doFilter(raw, new MockHttpServletResponse(), (req, res) -> { throw failure; }))
                .isSameAs(failure);
        var audit = ArgumentCaptor.forClass(ApiAccessLogCreateReqDTO.class);
        verify(api).createApiAccessLogAsync(audit.capture());
        assertThat(audit.getValue().getResultCode()).isEqualTo(500);
        assertThat(audit.getValue().getResultMsg()).contains("offline failure control");
    }

    private static MockHttpServletRequest request(String path, String body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setContentType("application/json");
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        request.addParameter("secretValue", SECRET);
        return request;
    }
}
