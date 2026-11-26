package com.aifuli.module.supplychain.infrastructure.token.cardshop;

import com.aifuli.module.supplychain.supplieradapter.cardshop.CardshopHttpClientTest;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.config.Config;
import org.redisson.spring.data.connection.RedissonConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 专用容器只映射随机loopback端口，不读取应用Redis配置。 */
class CardshopTokenManagerIntegrationTest {
    @Test void sharesAcrossNodesSecretsAndVersionsAndConditionallyInvalidates() throws Exception {
        try (var redis = redis(); var server = new MockWebServer()) {
            redis.start();
            var firstRedis = Redisson.create(config(redis.getMappedPort(6379)));
            var secondRedis = Redisson.create(config(redis.getMappedPort(6379)));
            var template = new StringRedisTemplate(new RedissonConnectionFactory(firstRedis));
            var secondTemplate = new StringRedisTemplate(new RedissonConnectionFactory(secondRedis));
            try (var pool = Executors.newFixedThreadPool(2)) {
                var first = new CardshopTokenManager(template, firstRedis, CardshopHttpClientTest.localClient(server));
                var second = new CardshopTokenManager(secondTemplate, secondRedis, CardshopHttpClientTest.localClient(server));
                server.enqueue(token("old-token", 10).setBodyDelay(250, TimeUnit.MILLISECONDS));
                var start = new CountDownLatch(1);
                var a = pool.submit(() -> { start.await(); return first.acquire("https://cardshop.example", "app", "secret-v1", "t", 500, 1000); });
                var b = pool.submit(() -> { start.await(); return second.acquire("https://cardshop.example/", "app", "secret-v2", "t", 500, 1000); });
                start.countDown();
                assertThat(a.get(5, TimeUnit.SECONDS)).isEqualTo("old-token");
                assertThat(b.get(5, TimeUnit.SECONDS)).isEqualTo("old-token");
                assertThat(server.getRequestCount()).isEqualTo(1);
                var request = server.takeRequest();
                assertThat(request.getPath()).isEqualTo("/cardapi/auth/getToken");
                assertThat(request.getHeader("Authorization")).isNull();
                assertThat(request.getBody().readUtf8()).contains("app_id", "app_secret");
                var keys = template.keys("sc:cardshop:token:*");
                assertThat(keys).hasSize(1);
                String tokenKey = keys.iterator().next();
                assertThat(template.getExpire(tokenKey, TimeUnit.MILLISECONDS)).isBetween(1L, 9750L);
                first.invalidate("https://cardshop.example", "app", "old-token");
                server.enqueue(token("new-token", 10));
                assertThat(second.acquire("https://cardshop.example", "app", "secret", "t", 500, 500)).isEqualTo("new-token");
                first.invalidate("https://cardshop.example", "app", "old-token");
                assertThat(first.acquire("https://cardshop.example", "app", "secret", "t", 500, 500)).isEqualTo("new-token");
                assertThat(server.getRequestCount()).isEqualTo(2);
                // PTTL=-1不能当作永久有效；共享存储上的不带有效期值必须重新认证。
                template.opsForValue().set(tokenKey, "persistent-invalid-token");
                assertThat(template.getExpire(tokenKey, TimeUnit.MILLISECONDS)).isEqualTo(-1L);
                server.enqueue(token("known-expiry-token", 10));
                assertThat(second.acquire("https://cardshop.example", "app", "secret", "t", 500, 500)).isEqualTo("known-expiry-token");
                assertThat(template.getExpire(tokenKey, TimeUnit.MILLISECONDS)).isBetween(1L, 10000L);
                // 环境不同不能复用另一个环境的Token。
                server.enqueue(token("other-environment", 10));
                assertThat(first.acquire("https://cardshop.example/staging", "app", "secret", "t", 500, 500)).isEqualTo("other-environment");
                assertThat(server.takeRequest().getPath()).isEqualTo("/cardapi/auth/getToken");
                assertThat(server.takeRequest().getPath()).isEqualTo("/cardapi/auth/getToken");
                assertThat(server.takeRequest().getPath()).isEqualTo("/staging/cardapi/auth/getToken");
            } finally {
                firstRedis.shutdown(); secondRedis.shutdown();
            }
        }
    }

    @Test void rejectsUnknownOrAlreadyElapsedTtlAndDoesNotCacheIt() throws Exception {
        try (var redis = redis(); var server = new MockWebServer()) {
            redis.start();
            var redisson = Redisson.create(config(redis.getMappedPort(6379)));
            var template = new StringRedisTemplate(new RedissonConnectionFactory(redisson));
            try {
                var manager = new CardshopTokenManager(template, redisson, CardshopHttpClientTest.localClient(server));
                for (String ttl : new String[]{"0", "-1", "null", "\"60\"", "1.5", "9223372036854775808"}) {
                    server.enqueue(new MockResponse().setBody("{\"code\":200,\"data\":{\"token\":\"secret\",\"expires_in_seconds\":" + ttl + "}}"));
                    assertThatThrownBy(() -> manager.acquire("https://cardshop.example", "app", "secret", "t", 500, 500)).isInstanceOf(IOException.class);
                }
                server.enqueue(token("elapsed", 1).setBodyDelay(1100, TimeUnit.MILLISECONDS));
                assertThatThrownBy(() -> manager.acquire("https://cardshop.example", "app", "secret", "t", 500, 2000)).isInstanceOf(IOException.class);
                assertThat(template.keys("sc:cardshop:token:*")).isEmpty();
                server.enqueue(new MockResponse().setResponseCode(401).setBody("{}"));
                assertThatThrownBy(() -> manager.acquire("https://cardshop.example", "app", "secret", "t", 500, 500)).isInstanceOf(IOException.class);
                assertThat(server.getRequestCount()).isEqualTo(8);
            } finally { redisson.shutdown(); }
        }
    }

    private static GenericContainer<?> redis() {
        return new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
                .withLabel("amp.thread", "cardshop-t7-http-token")
                .withLabel("amp.purpose", "isolated-cardshop-token-test")
                .withExposedPorts(6379).withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
                        new PortBinding(Ports.Binding.bindIpAndPort("127.0.0.1", 0), new ExposedPort(6379))));
    }

    private static Config config(int port) {
        var config = new Config();
        config.useSingleServer().setAddress("redis://127.0.0.1:" + port).setConnectionMinimumIdleSize(1).setConnectionPoolSize(2);
        return config;
    }

    private static MockResponse token(String token, int ttlSeconds) {
        return new MockResponse().setBody("{\"code\":200,\"data\":{\"token\":\"" + token + "\",\"expires_in_seconds\":" + ttlSeconds + "}}");
    }
}
