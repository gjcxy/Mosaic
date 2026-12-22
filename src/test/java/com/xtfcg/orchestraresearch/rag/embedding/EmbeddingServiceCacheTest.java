package com.xtfcg.orchestraresearch.rag.embedding;

import com.xtfcg.orchestraresearch.cache.CacheBypass;
import com.xtfcg.orchestraresearch.cache.CacheDomain;
import com.xtfcg.orchestraresearch.cache.CacheKeys;
import com.xtfcg.orchestraresearch.cache.CacheProperties;
import com.xtfcg.orchestraresearch.cache.CacheService;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Embedding 内容缓存：按文本命中/部分命中/去重请求/旁路与损坏值重算。
 */
class EmbeddingServiceCacheTest {

    static class StubEmbeddingService extends EmbeddingService {
        final List<List<String>> batches = new ArrayList<>();

        StubEmbeddingService(VectorStoreConfig.EmbeddingModelConfig config, RagProperties ragProperties) {
            super(config, ragProperties);
        }

        @Override
        List<float[]> embedBatch(List<String> batch) {
            batches.add(List.copyOf(batch));
            return batch.stream().map(text -> new float[]{text.length(), 1f}).toList();
        }
    }

    private StubEmbeddingService service;
    private CacheKeys cacheKeys;
    private Map<String, String> store;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        var config = new VectorStoreConfig.EmbeddingModelConfig();
        ReflectionTestUtils.setField(config, "modelName", "test-embed");
        ReflectionTestUtils.setField(config, "dimensions", 2);
        var cacheProperties = new CacheProperties();
        cacheProperties.setEnabled(true);
        cacheKeys = new CacheKeys(cacheProperties);
        store = new HashMap<>();
        var cacheService = mock(CacheService.class);
        when(cacheService.isEnabled(CacheDomain.EMBEDDING)).thenReturn(true);
        when(cacheService.get(eq(CacheDomain.EMBEDDING), anyString(),
                ArgumentMatchers.<Function<String, float[]>>any())).thenAnswer(invocation -> {
            var raw = store.get(invocation.getArgument(1, String.class));
            if (raw == null) {
                return null;
            }
            Function<String, float[]> parser = invocation.getArgument(2);
            try {
                return parser.apply(raw);
            } catch (RuntimeException e) {
                return null;
            }
        });
        doAnswer(invocation -> {
            store.put(invocation.getArgument(1, String.class), invocation.getArgument(2, String.class));
            return null;
        }).when(cacheService).put(eq(CacheDomain.EMBEDDING), anyString(), anyString());

        service = new StubEmbeddingService(config, new RagProperties());
        ReflectionTestUtils.setField(service, "cacheService", cacheService);
        ReflectionTestUtils.setField(service, "cacheKeys", cacheKeys);
    }

    @Test
    void cachesByTextPreservesOrderAndDeduplicatesMissing() {
        var first = service.embed(List.of("a", "bbb"));

        assertThat(first).hasSize(2);
        assertThat(first.get(0)).containsExactly(1f, 1f);
        assertThat(first.get(1)).containsExactly(3f, 1f);
        assertThat(service.batches).hasSize(1);

        var second = service.embed(List.of("a", "bbb"));
        assertThat(second.get(0)).containsExactly(1f, 1f);
        assertThat(second.get(1)).containsExactly(3f, 1f);
        assertThat(service.batches).hasSize(1);

        var third = service.embed(List.of("a", "cccc", "cccc"));
        assertThat(third).hasSize(3);
        assertThat(third.get(1)).containsExactly(4f, 1f);
        assertThat(third.get(2)).containsExactly(4f, 1f);
        assertThat(service.batches).hasSize(2);
        assertThat(service.batches.get(1)).containsExactly("cccc");
    }

    @Test
    void bypassSkipsCacheReadAndWrite() {
        try (var ignored = CacheBypass.open()) {
            service.embed(List.of("a"));
            service.embed(List.of("a"));
        }

        assertThat(service.batches).hasSize(2);
        assertThat(store).isEmpty();
    }

    @Test
    void corruptedCacheEntryIsRecomputedAndOverwritten() {
        var key = cacheKeys.embedding("a", "test-embed", 2);
        store.put(key, "{corrupted");

        var result = service.embed(List.of("a"));

        assertThat(result.get(0)).containsExactly(1f, 1f);
        assertThat(service.batches).hasSize(1);
        assertThat(store.get(key)).contains("\"schema\":1");
    }

    @Test
    void vectorCodecRoundTripAndInvalidPayload() {
        var encoded = service.encodeVector(new float[]{1.5f, -2.25f});

        assertThat(service.decodeVector(encoded)).containsExactly(1.5f, -2.25f);
        assertThatThrownBy(() -> service.decodeVector("{\"schema\":2,\"dims\":2,\"data\":\"\"}"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.decodeVector("{\"schema\":1,\"dims\":3,\"data\":\"\"}"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
