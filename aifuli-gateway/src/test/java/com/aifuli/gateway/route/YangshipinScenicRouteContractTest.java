package com.aifuli.gateway.route;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.cloud.gateway.config.GatewayProperties;
import org.springframework.cloud.gateway.handler.predicate.MethodRoutePredicateFactory;
import org.springframework.cloud.gateway.handler.predicate.PathRoutePredicateFactory;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionRouteLocator;
import org.springframework.cloud.gateway.support.ConfigurationService;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 央视频五路径只在精确方法/路径匹配时透传，且默认不向生产公开。 */
class YangshipinScenicRouteContractTest {
    @Test
    void exactFiveRoutesAndNoBodyRewrite() {
        assertThat(definitions(null)).noneMatch(route -> route.getId().startsWith("supply-chain-yangshipin-scenic-"));
        for (var definition : definitions("application-yangshipin-gateway.yaml")) {
            var configurationService = new ConfigurationService(new DefaultListableBeanFactory(), () -> null, () -> null);
            var route = new RouteDefinitionRouteLocator(() -> Flux.just(definition),
                    List.of(new PathRoutePredicateFactory(), new MethodRoutePredicateFactory()), List.of(),
                    new GatewayProperties(), configurationService).getRoutes().single().block(Duration.ofSeconds(5));
            if (definition.getId().endsWith("catalog")) {
                assertThat(matches(route, "GET", "/open-api/yangshipin/v1/project/list")).isTrue();
                assertThat(matches(route, "POST", "/open-api/yangshipin/v1/project/list")).isFalse();
            } else {
                for (String suffix : new String[]{"ticket/lock", "ticket/unlock", "order/complete", "order/info"}) {
                    String path = "/open-api/yangshipin/v1/" + suffix;
                    assertThat(matches(route, "POST", path)).as(path).isTrue();
                    assertThat(matches(route, "GET", path)).isFalse();
                    assertThat(matches(route, "POST", path + "/")).isFalse();
                    assertThat(matches(route, "POST", path + "/child")).isFalse();
                }
            }
            assertThat(definition.getFilters()).isEmpty();
            assertThat(definition.getUri().toString()).isEqualTo("grayLb://supply-chain-server");
        }
    }

    private static java.util.List<RouteDefinition> definitions(String resource) {
        var loader = new YamlPropertiesFactoryBean();
        loader.setResources(new ClassPathResource(resource == null ? "application.yaml" : resource));
        var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new PropertiesPropertySource("gateway-yaml", loader.getObject()));
        return Binder.get(environment).bind("spring.cloud.gateway.server.webflux.routes",
                Bindable.listOf(RouteDefinition.class)).orElseThrow(IllegalStateException::new);
    }

    private static boolean matches(org.springframework.cloud.gateway.route.Route route, String method, String path) {
        return Mono.from(route.getPredicate().apply(MockServerWebExchange.from(
                MockServerHttpRequest.method(method, path)))).block(Duration.ofSeconds(5));
    }
}
