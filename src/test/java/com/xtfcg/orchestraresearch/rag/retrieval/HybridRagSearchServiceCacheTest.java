package com.xtfcg.orchestraresearch.rag.retrieval;

import com.xtfcg.orchestraresearch.cache.CacheDomain;
import com.xtfcg.orchestraresearch.cache.CacheKeys;
import com.xtfcg.orchestraresearch.cache.CacheProperties;
import com.xtfcg.orchestraresearch.cache.CacheService;
import com.xtfcg.orchestraresearch.observability.ExternalCallCounter;
import com.xtfcg.orchestraresearch.rag.SearchFilter;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RAG 结果缓存：命中不调 retriever；未命中且非降级/非空才写缓存；键包含版本与配置指纹。
 */
class HybridRagSearchServiceCacheTest {

    private HybridRetriever retriever;
    private RagProperties ragProperties;
    private CacheService cacheService;
    private CacheKeys cacheKeys;
    private ExternalCallCounter externalCallCounter;
    private HybridRagSearchService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        retriever = mock(HybridRetriever.class);
        ragProperties = new RagProperties();
        var cacheProperties = new CacheProperties();
        cacheProperties.setEnabled(true);
        cacheKeys = new CacheKeys(cacheProperties);
        cacheService = mock(CacheService.class);
        externalCallCounter = new ExternalCallCounter();
        service = new HybridRagSearchService(retriever, ragProperties);
        ReflectionTestUtils.setField(service, "cacheService", cacheService);
        ReflectionTestUtils.setField(service, "cacheKeys", cacheKeys);
        ReflectionTestUtils.setField(service, "externalCallCounter", externalCallCounter);
        when(cacheService.isEnabled(CacheDomain.RAG)).thenReturn(true);
        when(cacheService.readLong("CACHE:KB:VERSION")).thenReturn(42L);
    }

    private void stubGetResult(List<String> result) {
        when(cacheService.get(eq(CacheDomain.RAG), anyString(),
                ArgumentMatchers.<Function<String, List<String>>>any())).thenReturn(result);
    }

    private static HybridRetriever.RetrievalHit hit(String content) {
        return new HybridRetriever.RetrievalHit("来源.docx", "hash-1", 0, "## 节", content, 0.5);
    }

    @Test
    void cacheHitSkipsRetrieverAndExternalCallCounter() {
        stubGetResult(List.of("[文档] 缓存结果"));

        var results = service.search("查询", 3);

        assertThat(results).containsExactly("[文档] 缓存结果");
        verify(retriever, never()).retrieveWithRewriteOutcome(anyString(), anyInt(), any(), anyBoolean());
        verify(retriever, never()).retrieveWithRewrite(anyString(), anyInt(), any(), anyBoolean());
        assertThat(externalCallCounter.drain().ragSearches()).isZero();
    }

    @Test
    void cacheMissStoresFormattedResultWithVersionAndConfigFingerprint() {
        stubGetResult(null);
        when(retriever.retrieveWithRewriteOutcome("查询", 3, SearchFilter.none(), false))
                .thenReturn(new HybridRetriever.RetrievalOutcome(List.of(hit("内容块")), false));

        var results = service.search("查询", 3);

        assertThat(results).containsExactly("[文档] 来源.docx\n[章节] ## 节\n内容块");
        var keyCaptor = ArgumentCaptor.forClass(String.class);
        var valueCaptor = ArgumentCaptor.forClass(String.class);
        verify(cacheService).put(eq(CacheDomain.RAG), keyCaptor.capture(), valueCaptor.capture());
        var expectedKey = cacheKeys.rag("查询", 3, SearchFilter.none(),
                HybridRagSearchService.configFingerprint(ragProperties), 42L);
        assertThat(keyCaptor.getValue()).isEqualTo(expectedKey);
        assertThat(valueCaptor.getValue()).contains("\"schema\":1").contains("内容块");
        assertThat(externalCallCounter.drain().ragSearches()).isEqualTo(1);
    }

    @Test
    void degradedOrEmptyResultIsNotCached() {
        stubGetResult(null);
        when(retriever.retrieveWithRewriteOutcome("降级", 3, SearchFilter.none(), false))
                .thenReturn(new HybridRetriever.RetrievalOutcome(List.of(hit("部分结果")), true));
        when(retriever.retrieveWithRewriteOutcome("空", 3, SearchFilter.none(), false))
                .thenReturn(new HybridRetriever.RetrievalOutcome(List.of(), false));

        assertThat(service.search("降级", 3)).hasSize(1);
        assertThat(service.search("空", 3)).isEmpty();

        verify(cacheService, never()).put(eq(CacheDomain.RAG), anyString(), anyString());
    }

    @Test
    void kbVersionChangesCacheKey() {
        stubGetResult(null);
        when(cacheService.readLong("CACHE:KB:VERSION")).thenReturn(1L, 2L);
        when(retriever.retrieveWithRewriteOutcome("查询", 3, SearchFilter.none(), false))
                .thenReturn(new HybridRetriever.RetrievalOutcome(List.of(hit("内容")), false));

        service.search("查询", 3);
        service.search("查询", 3);

        var keys = ArgumentCaptor.forClass(String.class);
        verify(cacheService, times(2)).put(eq(CacheDomain.RAG), keys.capture(), anyString());
        assertThat(keys.getAllValues()).hasSize(2).doesNotHaveDuplicates();
    }

    @Test
    void encodeDecodeRoundTripAndCorruptedPayloadRejected() {
        var encoded = HybridRagSearchService.encodeCached(List.of("a", "b"));

        assertThat(HybridRagSearchService.decodeCached(encoded)).containsExactly("a", "b");
        assertThatThrownBy(() -> HybridRagSearchService.decodeCached("{\"schema\":2,\"lines\":[]}"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> HybridRagSearchService.decodeCached("{\"schema\":1}"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
