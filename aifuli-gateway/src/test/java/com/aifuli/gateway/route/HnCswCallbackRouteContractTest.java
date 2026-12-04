package com.aifuli.gateway.route;

import com.aifuli.framework.common.util.http.ApiAccessLogPathUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.cloud.gateway.handler.predicate.MethodRoutePredicateFactory;
import org.springframework.cloud.gateway.handler.predicate.PathRoutePredicateFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.cloud.gateway.config.GatewayProperties;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionRouteLocator;
import org.springframework.cloud.gateway.support.ConfigurationService;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class HnCswCallbackRouteContractTest {
    private static final String ROOT = "/callbacks/suppliers/hn-csw";

    @Test void postOnlyWithoutRewrites() {
        var loader = new YamlPropertiesFactoryBean();
        loader.setResources(new ClassPathResource("application.yaml"));
        var yaml = loader.getObject();
        var env = new StandardEnvironment();
        env.getPropertySources().addFirst(new PropertiesPropertySource("gateway-yaml", yaml));
        var definition = Binder.get(env).bind("spring.cloud.gateway.server.webflux.routes", Bindable.listOf(RouteDefinition.class))
                .get().stream().filter(d -> d.getId().equals("supply-chain-hn-csw-callback")).findFirst().orElseThrow();
        assertThat(definition.getUri().toString()).isEqualTo("grayLb://supply-chain-server");
        assertThat(definition.getFilters()).isEmpty();
        var locator = new RouteDefinitionRouteLocator(() -> Flux.just(definition), List.of(new PathRoutePredicateFactory(),
                new MethodRoutePredicateFactory()), List.of(), new GatewayProperties(),
                new ConfigurationService(new DefaultListableBeanFactory(), () -> null, () -> null));
        var route = locator.getRoutes().single().block();
        java.util.function.Predicate<MockServerWebExchange> accepts = exchange -> Mono.from(route.getPredicate().apply(exchange)).block();
        assertThat(accepts.test(MockServerWebExchange.from(MockServerHttpRequest.post(ROOT + "/42")))).isTrue();
        assertThat(accepts.test(MockServerWebExchange.from(MockServerHttpRequest.get(ROOT + "/42")))).isFalse();
        for (String invalid : List.of(ROOT, ROOT + "/0", ROOT + "/abc", ROOT + "/01", ROOT + "/42/", ROOT + "/42/extra", ROOT + "-other/42")) {
            assertThat(accepts.test(MockServerWebExchange.from(MockServerHttpRequest.post(invalid)))).as(invalid).isFalse();
        }
    }

    @Test void signedJsonAndUnknownSubpathsUseExistingServletAndGatewayPrivacyBoundary() {
        assertThat(ApiAccessLogPathUtils.isSensitiveProtectionPath("/sc" + ROOT + "/42", "/sc")).isTrue();
        assertThat(ApiAccessLogPathUtils.safeSupplierCallbackUrl(ROOT + "/private/subpath", "")).isEqualTo(ROOT + "/[version]");
        assertThat(ApiAccessLogPathUtils.isSensitiveProtectionPath(ROOT + "-other/42", "")).isFalse();
    }
}
