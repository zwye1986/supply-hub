package com.aifuli.module.supplychain.interfaceapi.rpc;

import com.aifuli.framework.common.biz.system.oauth2.OAuth2TokenCommonApi;
import com.aifuli.framework.security.config.AifuliWebSecurityConfigurerAdapter;
import com.aifuli.framework.security.config.SecurityProperties;
import com.aifuli.framework.security.core.filter.TokenAuthenticationFilter;
import com.aifuli.framework.web.config.WebProperties;
import com.aifuli.framework.web.core.handler.GlobalExceptionHandler;
import com.aifuli.module.supplychain.border.fulfillment.application.SupplierCallbackRouteQuery;
import com.aifuli.module.supplychain.border.fulfillment.application.SupplierCallbackRouteQuery.Decision;
import com.aifuli.module.supplychain.border.fulfillment.application.SupplierCallbackRouteQuery.Resolution;
import com.aifuli.module.supplychain.border.fulfillment.application.SupplierCallbackRouteQuery.Supplier;
import com.aifuli.module.supplychain.infrastructure.security.SupplyChainSecurityConfiguration;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

class SupplierCallbackRouteContractTest {
    private static final String PATH = "/internal/supplier-callback-routes/resolve";
    private static final String HEADER = "X-Supplier-Callback-Route-Token";
    private static final String TOKEN = "synthetic-sz-card-contract-token-1234";
    private static final String ORDER = "{\"supplier\":\"SZ_CARD\",\"merchantOrderNo\":\"0007\",\"supplierOrderNo\":\"Ext-8\"}";
    private final SupplierCallbackRouteQuery query = mock(SupplierCallbackRouteQuery.class);
    private final MockEnvironment environment = new MockEnvironment();
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = standaloneSetup(new SupplierCallbackRouteController(query, environment)).build();
    }

    @Test
    void requiresDedicatedTokenForThisSupplierOverSecureTransport() throws Exception {
        request(ORDER, TOKEN, true).andExpect(status().isForbidden());
        environment.setProperty("supplier-callback-route.sz-card.token", TOKEN);
        request(ORDER, null, true).andExpect(status().isForbidden());
        request(ORDER, "ordinary-user-token", true).andExpect(status().isForbidden());
        request(ORDER, TOKEN, false).andExpect(status().isForbidden());
        request(ORDER.replace("SZ_CARD", "RENYUE"), TOKEN, true).andExpect(status().isForbidden());
        environment.setProperty("supplier-callback-route.renyue.token", TOKEN);
        request(ORDER, TOKEN, true).andExpect(status().isForbidden());
        verifyNoInteractions(query);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"supplier\":\"SZ_CARD\",\"merchantOrderNo\":7}",
            "{\"supplier\":\"SZ_CARD\",\"merchantOrderNo\":\" 0007\"}",
            "{\"supplier\":\"SZ_CARD\",\"merchantOrderNo\":\"0007\",\"supplierOrderNo\":false}",
            "{\"supplier\":\"SZ_CARD\",\"merchantOrderNo\":\"0007\",\"supplierOrderNo\":null}",
            "{\"supplier\":\"SZ_CARD\",\"merchantOrderNo\":\"0007\",\"extra\":true}",
            "{\"supplier\":\"UNKNOWN\",\"merchantOrderNo\":\"0007\"}",
            "{\"supplier\":\"SZ_CARD\",\"merchantOrderNo\":\"0007\",\"merchantOrderNo\":\"7\"}", "{"
    })
    void rejectsInvalidJsonAndNonTextOrderNumbers(String body) throws Exception {
        environment.setProperty("supplier-callback-route.sz-card.token", TOKEN);
        request(body, TOKEN, true).andExpect(status().isBadRequest());
        verifyNoInteractions(query);
    }

    @Test
    void rejectsDuplicateCredentialsAndWrongContentTypeBeforeLookup() throws Exception {
        environment.setProperty("supplier-callback-route.sz-card.token", TOKEN);
        mvc.perform(post(PATH).secure(true).header(HEADER, TOKEN, TOKEN).contentType("application/json").content(ORDER))
                .andExpect(status().isForbidden());
        mvc.perform(post(PATH).secure(true).header(HEADER, TOKEN).contentType("text/plain").content(ORDER))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(query);
    }

    @Test
    void actualSecurityChainAllowsOnlyTheServiceCredentialThroughTheMvcBoundary() throws Exception {
        environment.setProperty("supplier-callback-route.sz-card.token", TOKEN);
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.setEnvironment(environment);
            context.register(SecurityFixture.class, SupplierCallbackRouteController.class);
            context.refresh();
            mvc = webAppContextSetup(context).addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
            var lookup = context.getBean(SupplierCallbackRouteQuery.class);
            request(ORDER, null, true).andExpect(status().isForbidden());
            verifyNoInteractions(lookup);
            when(lookup.resolve(Supplier.SZ_CARD, "0007", "Ext-8")).thenReturn(new Resolution(Decision.NOT_FOUND, null));
            request(ORDER, TOKEN, true).andExpect(status().isOk()).andExpect(jsonPath("$.decision").value("NOT_FOUND"));
        }
    }

    @Test
    void sendsExactKeyAndOnlyReturnsDecisionAndFrozenVersion() throws Exception {
        environment.setProperty("supplier-callback-route.sz-card.token", TOKEN);
        when(query.resolve(Supplier.SZ_CARD, "0007", "Ext-8"))
                .thenReturn(new Resolution(Decision.MATCHED, "9007199254740993"),
                        new Resolution(Decision.NOT_FOUND, null), new Resolution(Decision.CONFLICT, null))
                .thenThrow(new DataAccessResourceFailureException("fixture-sensitive-value"));
        request(ORDER, TOKEN, true).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("{\"decision\":\"MATCHED\",\"connectorVersionId\":\"9007199254740993\"}",
                        org.springframework.test.json.JsonCompareMode.STRICT));
        request(ORDER, TOKEN, true).andExpect(status().isOk()).andExpect(content().json("{\"decision\":\"NOT_FOUND\"}",
                org.springframework.test.json.JsonCompareMode.STRICT));
        request(ORDER, TOKEN, true).andExpect(status().isConflict()).andExpect(content().string(""));
        request(ORDER, TOKEN, true).andExpect(status().isServiceUnavailable()).andExpect(content().string(""));
    }

    private ResultActions request(String body, String token, boolean secure) throws Exception {
        var request = post(PATH).secure(secure).contentType("application/json").content(body);
        if (token != null) {
            request.header(HEADER, token);
        }
        return mvc.perform(request);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @Import({AifuliWebSecurityConfigurerAdapter.class, SupplyChainSecurityConfiguration.class})
    static class SecurityFixture {
        @Bean WebProperties webProperties() { return new WebProperties(); }
        @Bean SecurityProperties securityProperties() { return new SecurityProperties(); }
        @Bean AuthenticationEntryPoint authenticationEntryPoint() { return (request, response, error) -> response.setStatus(401); }
        @Bean AccessDeniedHandler accessDeniedHandler() { return (request, response, error) -> response.setStatus(403); }
        @Bean SupplierCallbackRouteQuery query() { return mock(SupplierCallbackRouteQuery.class); }
        @Bean TokenAuthenticationFilter tokenFilter(SecurityProperties properties) {
            return new TokenAuthenticationFilter(properties, mock(GlobalExceptionHandler.class), mock(OAuth2TokenCommonApi.class));
        }
    }
}
