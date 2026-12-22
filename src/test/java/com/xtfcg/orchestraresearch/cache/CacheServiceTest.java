package com.xtfcg.orchestraresearch.cache;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 缓存基础设施：命中/未命中、解析损坏、Redis 异常 fail-open、写入校验与指标。
 */
class CacheServiceTest {

    private StringRedisTemplate redis;
    private ValueOperations<String, String> valueOps;
    private CacheProperties properties;
    private SimpleMeterRegistry registry;
    private CacheService service;

    private final Function<String, String> identity = s -> s;
    private final Function<String, String> badParser = s -> {
        throw new IllegalArgumentException("bad json");
    };

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        properties = new CacheProperties();
        properties.setEnabled(true);
        registry = new SimpleMeterRegistry();
        service = new CacheService(redis, properties, new CacheMetrics(registry));
    }

    @Test
    void disabledSkipsRedisCompletely() {
        properties.setEnabled(false);

        assertThat(service.get(CacheDomain.RAG, "CACHE:RAG:v1:x", identity)).isNull();
        service.put(CacheDomain.RAG, "CACHE:RAG:v1:x", "v");
        assertThat(service.increment("CACHE:KB:VERSION")).isNull();
        assertThat(service.isEnabled()).isFalse();
        assertThat(service.isEnabled(CacheDomain.RAG)).isFalse();
        verifyNoInteractions(redis);
    }

    @Test
    void hitMissAndCorruptedValueMetrics() {
        when(valueOps.get("k-hit")).thenReturn("payload");
        when(valueOps.get("k-corrupt")).thenReturn("{bad");

        assertThat(service.get(CacheDomain.RAG, "k-hit", identity)).isEqualTo("payload");
        assertThat(service.get(CacheDomain.RAG, "k-miss", identity)).isNull();
        assertThat(service.get(CacheDomain.RAG, "k-corrupt", badParser)).isNull();

        verify(redis).delete("k-corrupt");
        assertThat(counter("hit")).isEqualTo(1.0);
        assertThat(counter("miss")).isEqualTo(1.0);
        assertThat(counter("error")).isEqualTo(1.0);
        assertThat(registry.get("cache.get.latency").tags("domain", "rag", "result", "hit").timer().count())
                .isEqualTo(1L);
    }

    @Test
    void redisFailureIsFailOpen() {
        when(valueOps.get("k")).thenThrow(new RuntimeException("redis down"));
        when(valueOps.increment("CACHE:KB:VERSION")).thenThrow(new RuntimeException("redis down"));

        assertThat(service.get(CacheDomain.SEARCH, "k", identity)).isNull();
        assertThat(service.increment("CACHE:KB:VERSION")).isNull();

        assertThat(counterFor(CacheDomain.SEARCH, "error")).isEqualTo(1.0);
    }

    @Test
    void putUsesDomainTtlAndSkipsOversizedValues() {
        service.put(CacheDomain.RAG, "k-ok", "value");
        verify(valueOps).set("k-ok", "value", Duration.ofSeconds(86400));

        properties.setMaxValueBytes(4);
        service.put(CacheDomain.RAG, "k-big", "12345");
        verify(valueOps, never()).set("k-big", "12345", Duration.ofSeconds(86400));
        assertThat(registry.get("cache.puts").tags("domain", "rag", "outcome", "ok").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void putAndIncrementFailOpen() {
        doThrow(new RuntimeException("write fail")).when(valueOps).set(anyString(), anyString(), any(Duration.class));
        when(valueOps.increment("v")).thenReturn(3L);

        service.put(CacheDomain.SEARCH, "k", "value");
        assertThat(service.increment("v")).isEqualTo(3L);

        assertThat(registry.get("cache.puts").tags("domain", "search", "outcome", "error").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void domainSwitchAndTtlAreHonored() {
        properties.getRag().setEnabled(false);
        properties.getSearch().setTtlSeconds(120);

        assertThat(service.isEnabled(CacheDomain.RAG)).isFalse();
        assertThat(service.isEnabled(CacheDomain.SEARCH)).isTrue();
        assertThat(service.ttlSeconds(CacheDomain.SEARCH)).isEqualTo(120);

        service.put(CacheDomain.RAG, "k", "v");
        verify(valueOps, never()).set(anyString(), anyString(), any(Duration.class));
        service.put(CacheDomain.SEARCH, "k-search", "v");
        verify(valueOps).set("k-search", "v", Duration.ofSeconds(120));
    }

    @Test
    void readLongParsesVersionAndFailsOpen() {
        when(valueOps.get("CACHE:KB:VERSION")).thenReturn("42");
        when(valueOps.get("bad")).thenReturn("not-number");
        when(valueOps.get("err")).thenThrow(new RuntimeException("down"));

        assertThat(service.readLong("CACHE:KB:VERSION")).isEqualTo(42L);
        assertThat(service.readLong("bad")).isNull();
        assertThat(service.readLong("err")).isNull();
        assertThat(service.readLong("missing")).isNull();
    }

    private double counter(String result) {
        return counterFor(CacheDomain.RAG, result);
    }

    private double counterFor(CacheDomain domain, String result) {
        return registry.get("cache.gets").tags("domain", domain.configKey(), "result", result).counter().count();
    }
}
