package com.aifuli.gateway.route;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.cloud.gateway.config.GatewayProperties;
import org.springframework.cloud.gateway.config.PropertiesRouteDefinitionLocator;
import org.springframework.cloud.gateway.handler.predicate.MethodRoutePredicateFactory;
import org.springframework.cloud.gateway.handler.predicate.PathRoutePredicateFactory;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionRouteLocator;
import org.springframework.cloud.gateway.support.ConfigurationService;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 央视频路由通过真实主配置加载，默认关闭且不得覆盖既有网关路由。 */
class YangshipinScenicRouteContractTest {
    private static final String ROUTES_SWITCH = "aifuli.gateway.yangshipin.routes.enabled";
    private static final String YANGSHIPIN_ROUTE_PREFIX = "supply-chain-yangshipin-scenic-";

    @Test
    void mainConfigurationPreservesExistingRoutesAndDisablesYangshipinByDefault() {
        var routes = enabledMainConfigurationRoutes(null);

        assertThat(routes).extracting(RouteDefinition::getId).contains(
                "system-admin-api", "supply-chain-admin-api", "supply-chain-standard-orders",
                "supply-chain-movie-browse", "supply-chain-huasheng-callback");
        assertThat(routes).noneMatch(route -> route.getId().startsWith(YANGSHIPIN_ROUTE_PREFIX));
    }

    @Test
    void mainConfigurationEnablesYangshipinWithoutReplacingExistingRoutes() {
        var routes = enabledMainConfigurationRoutes(true);

        assertThat(routes).extracting(RouteDefinition::getId).contains(
                "system-admin-api", "supply-chain-admin-api", "supply-chain-standard-orders",
                "supply-chain-movie-browse", "supply-chain-huasheng-callback");
        var yangshipinRoutes = routes.stream()
                .filter(route -> route.getId().startsWith(YANGSHIPIN_ROUTE_PREFIX)).toList();
        assertThat(yangshipinRoutes).extracting(RouteDefinition::getId).containsExactlyInAnyOrder(
                "supply-chain-yangshipin-scenic-catalog", "supply-chain-yangshipin-scenic-commands");
        for (var definition : yangshipinRoutes) {
            var route = materialize(definition);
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

    /** 真实处理 spring.config.import，不能只分别解析 YAML 而漏掉列表替换。 */
    private static List<RouteDefinition> enabledMainConfigurationRoutes(Boolean yangshipinEnabled) {
        var environment = new StandardEnvironment();
        var properties = new HashMap<String, Object>();
        properties.put("spring.cloud.nacos.config.enabled", "false");
        if (yangshipinEnabled != null) {
            properties.put(ROUTES_SWITCH, String.valueOf(yangshipinEnabled));
        }
        environment.getPropertySources().addFirst(new MapPropertySource("isolated-gateway-test", properties));
        ConfigDataEnvironmentPostProcessor.applyTo(environment);
        var gatewayProperties = Binder.get(environment)
                .bind(GatewayProperties.PREFIX, GatewayProperties.class).orElseThrow(IllegalStateException::new);
        return new PropertiesRouteDefinitionLocator(gatewayProperties).getRouteDefinitions().collectList().block();
    }

    private static org.springframework.cloud.gateway.route.Route materialize(RouteDefinition definition) {
        var configurationService = new ConfigurationService(new DefaultListableBeanFactory(), () -> null, () -> null);
        return new RouteDefinitionRouteLocator(() -> Flux.just(definition),
                List.of(new PathRoutePredicateFactory(), new MethodRoutePredicateFactory()), List.of(),
                new GatewayProperties(), configurationService).getRoutes().single().block(Duration.ofSeconds(5));
    }

    private static boolean matches(org.springframework.cloud.gateway.route.Route route, String method, String path) {
        return Mono.from(route.getPredicate().apply(MockServerWebExchange.from(
                MockServerHttpRequest.method(method, path)))).block(Duration.ofSeconds(5));
    }
}
