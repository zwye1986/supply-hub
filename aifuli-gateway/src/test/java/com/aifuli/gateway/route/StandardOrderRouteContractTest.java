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
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/** 精确签名入口配置契约；见 docs/superpowers/specs/2026-10-12-platform-sku-order-contract-design.md#7-端到端安全接线。 */
class StandardOrderRouteContractTest {
    @Test
    void configuredRouteAcceptsOnlyRegisteredPathsWithoutTrailingSlash() {
        var loader = new YamlPropertiesFactoryBean();
        loader.setResources(new ClassPathResource("application.yaml"));
        var properties = loader.getObject();
        var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new PropertiesPropertySource("gateway-yaml", properties));
        var definitions = Binder.get(environment).bind("spring.cloud.gateway.server.webflux.routes",
                Bindable.listOf(RouteDefinition.class)).orElseThrow(IllegalStateException::new);
        var definition = definitions.stream().filter(route -> "supply-chain-standard-orders".equals(route.getId()))
                .findFirst().orElseThrow();
        // 必须走 Gateway 的参数归一化与绑定；手工 split 会把生产无法匹配的配置误测为通过。
        var configurationService = new ConfigurationService(new DefaultListableBeanFactory(), () -> null, () -> null);
        var locator = new RouteDefinitionRouteLocator(() -> Flux.just(definition),
                List.of(new PathRoutePredicateFactory(), new MethodRoutePredicateFactory()),
                List.of(), new GatewayProperties(), configurationService);
        var route = locator.getRoutes().single().block(Duration.ofSeconds(5));
        Predicate<ServerWebExchange> predicate = exchange -> Mono.from(route.getPredicate().apply(exchange))
                .block(Duration.ofSeconds(5));
        for (String version : new String[]{"v1", "v2"}) {
            for (String suffix : new String[]{"", "/query", "/assets/query"}) {
                String path = "/open-api/supply-chain/project/" + version + "/orders" + suffix;
                assertThat(predicate.test(MockServerWebExchange.from(MockServerHttpRequest.post(path))))
                        .as(path).isTrue();
                assertThat(predicate.test(MockServerWebExchange.from(MockServerHttpRequest.post(path + "/"))))
                        .as("尾斜杠不能匹配：" + path).isFalse();
                assertThat(predicate.test(MockServerWebExchange.from(MockServerHttpRequest.post(path + "/child"))))
                        .as("子路径不能匹配：" + path).isFalse();
                assertThat(predicate.test(MockServerWebExchange.from(MockServerHttpRequest.get(path))))
                        .as("GET 不能匹配：" + path).isFalse();
            }
        }
        assertThat(predicate.test(MockServerWebExchange.from(MockServerHttpRequest.post(
                "/open-api/supply-chain/project/v3/orders")))).isFalse();
        assertThat(predicate.test(MockServerWebExchange.from(MockServerHttpRequest.post(
                "/open-api/supply-chain/project/v2/orders-other")))).isFalse();
        assertThat(definition.getFilters()).isEmpty();
    }

    /** 实际执行电影路径断言，防止尾斜杠、扩展子路径或内部 RPC 被路由到公开入口。 */
    @Test
    void movieRouteAcceptsExactlyEightPublicPostsAndLeavesBodyUntouched() {
        var loader = new YamlPropertiesFactoryBean();
        loader.setResources(new ClassPathResource("application.yaml"));
        var properties = loader.getObject();
        String prefix = properties.stringPropertyNames().stream()
                .filter(key -> key.endsWith(".id") && "supply-chain-movie-browse".equals(properties.getProperty(key)))
                .findFirst().orElseThrow().replaceFirst("\\.id$", "");
        var config = new PathRoutePredicateFactory.Config();
        config.setPatterns(Arrays.stream(properties.getProperty(prefix + ".predicates[0].args.patterns").split(","))
                .map(String::trim).toList());
        config.setMatchTrailingSlash(Boolean.parseBoolean(
                properties.getProperty(prefix + ".predicates[0].args.matchTrailingSlash")));
        var predicate = new PathRoutePredicateFactory().apply(config);
        for (String suffix : new String[]{"cities/list", "films/hot", "films/soon", "films/detail",
                "cinemas/list", "cinemas/detail", "cinemas/schedules", "films/shows"}) {
            String path = "/open-api/movie/v1/" + suffix;
            assertThat(predicate.test(MockServerWebExchange.from(MockServerHttpRequest.post(path)))).as(path).isTrue();
            assertThat(predicate.test(MockServerWebExchange.from(MockServerHttpRequest.post(path + "/")))).isFalse();
            assertThat(predicate.test(MockServerWebExchange.from(MockServerHttpRequest.post(path + "/child")))).isFalse();
            assertThat(predicate.test(MockServerWebExchange.from(
                    MockServerHttpRequest.post("/rpc-api/movie/browse/" + suffix)))).isFalse();
        }
        assertThat(config.getPatterns()).hasSize(8);
        assertThat(predicate.test(MockServerWebExchange.from(
                MockServerHttpRequest.post("/open-api/movie/v1/unknown")))).isFalse();
        assertThat(properties.getProperty(prefix + ".predicates[1]")).isEqualTo("Method=POST");
        assertThat(properties.getProperty(prefix + ".uri"))
                .isEqualTo("${AIFULI_GATEWAY_SUPPLY_CHAIN_URI:grayLb://supply-chain-server}");
        assertThat(properties.stringPropertyNames()).noneMatch(key -> key.startsWith(prefix + ".filters"));
    }
}
