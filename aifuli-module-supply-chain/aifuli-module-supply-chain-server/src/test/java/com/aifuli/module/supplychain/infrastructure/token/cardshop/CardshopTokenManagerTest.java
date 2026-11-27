package com.aifuli.module.supplychain.infrastructure.token.cardshop;

import com.aifuli.module.supplychain.supplieradapter.cardshop.CardshopHttpClient;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CardshopTokenManagerTest {
    @Test void cacheReadFailurePropagatesWithoutAuthenticationFallback() {
        var redis = mock(StringRedisTemplate.class);
        var redisson = mock(RedissonClient.class);
        var http = mock(CardshopHttpClient.class);
        var failure = new IllegalStateException("redis-unavailable");
        when(redis.execute(any(RedisScript.class), anyList())).thenThrow(failure);
        var manager = new CardshopTokenManager(redis, redisson, http);
        assertThatThrownBy(() -> manager.acquire("https://cardshop.example", "app", "secret", "trace", 100, 100)).isSameAs(failure);
        verifyNoInteractions(redisson, http);
    }

    @Test void lockFailurePropagatesWithoutAuthenticationFallback() {
        var redis = mock(StringRedisTemplate.class);
        var redisson = mock(RedissonClient.class);
        var http = mock(CardshopHttpClient.class);
        var lock = mock(RLock.class);
        var failure = new IllegalStateException("lock-unavailable");
        when(redisson.getLock(anyString())).thenReturn(lock);
        doThrow(failure).when(lock).lock();
        var manager = new CardshopTokenManager(redis, redisson, http);
        assertThatThrownBy(() -> manager.acquire("https://cardshop.example", "app", "secret", "trace", 100, 100)).isSameAs(failure);
        verifyNoInteractions(http);
    }

    @Test void invalidationFailurePropagates() {
        var redis = mock(StringRedisTemplate.class);
        var failure = new IllegalStateException("redis-unavailable");
        when(redis.execute(any(RedisScript.class), anyList(), anyString())).thenThrow(failure);
        var manager = new CardshopTokenManager(redis, mock(RedissonClient.class), mock(CardshopHttpClient.class));
        assertThatThrownBy(() -> manager.invalidate("https://cardshop.example", "app", "rejected")).isSameAs(failure);
    }
}
