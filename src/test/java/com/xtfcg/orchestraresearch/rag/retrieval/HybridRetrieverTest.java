package com.xtfcg.orchestraresearch.rag.retrieval;
import com.xtfcg.orchestraresearch.rag.SearchFilter;
import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingException;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import com.xtfcg.orchestraresearch.rag.SourceType;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;
import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * HybridRetriever 单元测试（mock 全部依赖）：
 * RRF 跨通道排序、跨通道去重、各退化路径（pgvector 不可用/嵌入失败/双通道空）、
 * fetchK 预取倍数、topK 截断、标签过滤透传。
 */
class HybridRetrieverTest {

    private EmbeddingService embeddingService;
    private PgVectorRepository repository;
    private EsRagSearchService esRagSearchService;
    private RerankService rerankService;
    private QueryRewriteService queryRewriteService;
    private RagProperties ragProperties;
    private HybridRetriever retriever;

    @BeforeEach
    void setUp() {
        embeddingService = mock(EmbeddingService.class);
        repository = mock(PgVectorRepository.class);
        esRagSearchService = mock(EsRagSearchService.class);
        rerankService = mock(RerankService.class);
        queryRewriteService = mock(QueryRewriteService.class);
        ragProperties = new RagProperties();
        retriever = new HybridRetriever(embeddingService, repository, esRagSearchService,
                rerankService, queryRewriteService, ragProperties);
        when(repository.isAvailable()).thenReturn(true);
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}));
        when(esRagSearchService.searchHitsWithStatus(any(), anyInt(), any(SearchFilter.class)))
                .thenReturn(outcome(List.of()));
        when(rerankService.isEnabled()).thenReturn(false);
    }

    private static PgVectorRepository.VectorHit vectorHit(String text) {
        return new PgVectorRepository.VectorHit("向量来源.docx", "hash-v", 2, text, 0.9);
    }

    private static HybridRetriever.RetrievalHit hit(String content) {
        return new HybridRetriever.RetrievalHit("标题", "hash", 0, content, 0.5);
    }

    private static EsRagSearchService.FullTextHit fullTextHit(String content) {
        return new EsRagSearchService.FullTextHit("全文标题", "hash-f", 1, content, 8.0);
    }

    private static EsRagSearchService.SearchOutcome outcome(List<EsRagSearchService.FullTextHit> hits) {
        return new EsRagSearchService.SearchOutcome(hits, false);
    }

    @Test
    void rrfFusesChannelsAndDedupesAcrossChannels() {
        // 向量通道: [V1(rank1), V2(rank2)]；全文通道: [F1(rank1), V2(rank2, 与向量通道 V2 同内容)]
        when(repository.searchSimilar(any(), anyInt(), anyDouble(), any(SearchFilter.class))).thenReturn(
                List.of(vectorHit("向量内容一"), vectorHit("向量内容二")));
        when(esRagSearchService.searchHitsWithStatus(eq("查询"), eq(6), any(SearchFilter.class))).thenReturn(
                outcome(List.of(fullTextHit("全文内容一"), fullTextHit("向量内容二"))));

        var hits = retriever.retrieve("查询", 3);

        // V2 两通道分都计入（1/61 + 1/62）排第一；V1 与 F1 同分，按内容升序 F1 在前
        assertThat(hits).extracting(HybridRetriever.RetrievalHit::content)
                .containsExactly("向量内容二", "全文内容一", "向量内容一");
        // 跨通道去重：同内容只出一条
        assertThat(hits).hasSize(3);
        // fetchK = topK × 2 传给两通道
        verify(repository).searchSimilar(any(), eq(6), anyDouble(), any(SearchFilter.class));
        verify(esRagSearchService).searchHitsWithStatus(eq("查询"), eq(6), any(SearchFilter.class));
        // 向量通道标题用 source_name
        assertThat(hits.get(0).title()).isEqualTo("向量来源.docx");
        // 融合命中保留块标识（首次出现通道：向量）
        assertThat(hits.get(0).chunkKey()).isEqualTo("hash-v_2");
    }

    @Test
    void filterIsPassedToBothChannels() {
        var filter = new SearchFilter("ai_industry", "report");
        when(repository.searchSimilar(any(), anyInt(), anyDouble(), eq(filter))).thenReturn(List.of());
        when(esRagSearchService.searchHitsWithStatus(eq("查询"), eq(6), eq(filter))).thenReturn(outcome(List.of()));

        retriever.retrieve("查询", 3, filter);

        verify(repository).searchSimilar(any(), eq(6), anyDouble(), eq(filter));
        verify(esRagSearchService).searchHitsWithStatus(eq("查询"), eq(6), eq(filter));
    }

    @Test
    void rrfKeepsHeadingFromFirstChannel() {
        when(repository.searchSimilar(any(), anyInt(), anyDouble(), any(SearchFilter.class))).thenReturn(
                List.of(new PgVectorRepository.VectorHit("来源.docx", "hash-v", 2, "## 节", "内容", 0.9)));

        var hits = retriever.retrieve("查询", 3);

        assertThat(hits.get(0).heading()).isEqualTo("## 节");
    }

    @Test
    void pgVectorUnavailableSkipsEmbeddingAndUsesFullTextOnly() {
        when(repository.isAvailable()).thenReturn(false);
        when(esRagSearchService.searchHitsWithStatus(any(), anyInt(), any(SearchFilter.class))).thenReturn(
                outcome(List.of(fullTextHit("全文内容一"))));

        var hits = retriever.retrieve("查询", 3);

        assertThat(hits).extracting(HybridRetriever.RetrievalHit::content)
                .containsExactly("全文内容一");
        verify(embeddingService, never()).embed(anyList());
        verify(repository, never()).searchSimilar(any(), anyInt(), anyDouble(), any(SearchFilter.class));
    }

    @Test
    void embeddingFailureFallsBackToFullTextOnly() {
        when(embeddingService.embed(anyList())).thenThrow(new EmbeddingException("api key 缺失"));

        var hits = retriever.retrieve("查询", 3);

        assertThat(hits).isEmpty();
        verify(repository, never()).searchSimilar(any(), anyInt(), anyDouble(), any(SearchFilter.class));
    }

    @Test
    void bothChannelsEmptyReturnsEmpty() {
        assertThat(retriever.retrieve("查询", 3)).isEmpty();
    }

    @Test
    void topKTruncatesFusedResults() {
        when(repository.searchSimilar(any(), anyInt(), anyDouble(), any(SearchFilter.class))).thenReturn(
                List.of(vectorHit("v1"), vectorHit("v2"), vectorHit("v3"), vectorHit("v4")));

        var hits = retriever.retrieve("查询", 2);

        assertThat(hits).hasSize(2);
        assertThat(hits.get(0).content()).isEqualTo("v1");
        assertThat(hits.get(1).content()).isEqualTo("v2");
    }

    @Test
    void nonPositiveTopKReturnsEmptyWithoutAnyCall() {
        assertThat(retriever.retrieve("查询", 0)).isEmpty();
        verify(embeddingService, never()).embed(anyList());
        verify(esRagSearchService, never()).searchHitsWithStatus(any(), anyInt(), any(SearchFilter.class));
    }

    @Test
    void vectorMinScorePassedThroughToRepository() {
        ragProperties.getHybrid().setVectorMinScore(0.3);
        when(repository.searchSimilar(any(), anyInt(), anyDouble(), any(SearchFilter.class))).thenReturn(List.of());

        retriever.retrieve("查询", 3);

        verify(repository).searchSimilar(any(), anyInt(), eq(0.3), any(SearchFilter.class));
    }

    @Test
    void rerankReordersFusedCandidates() {
        when(repository.searchSimilar(any(), anyInt(), anyDouble(), any(SearchFilter.class))).thenReturn(
                List.of(vectorHit("v1"), vectorHit("v2"), vectorHit("v3"),
                        vectorHit("v4"), vectorHit("v5")));
        when(rerankService.isEnabled()).thenReturn(true);
        when(rerankService.rank(eq("查询"), anyList())).thenReturn(List.of(2, 0, 1, 3, 4));

        var hits = retriever.retrieve("查询", 3);

        assertThat(hits).extracting(HybridRetriever.RetrievalHit::content)
                .containsExactly("v3", "v1", "v2");
        verify(rerankService).rank(eq("查询"), argThat(docs -> docs.size() == 5));
    }

    @Test
    void rerankFailureFallsBackToRrfOrder() {
        when(repository.searchSimilar(any(), anyInt(), anyDouble(), any(SearchFilter.class))).thenReturn(
                List.of(vectorHit("v1"), vectorHit("v2"), vectorHit("v3")));
        when(rerankService.isEnabled()).thenReturn(true);
        when(rerankService.rank(any(), anyList())).thenThrow(new RerankException("rerank down"));

        var hits = retriever.retrieve("查询", 2);

        assertThat(hits).extracting(HybridRetriever.RetrievalHit::content)
                .containsExactly("v1", "v2");
    }

    @Test
    void mergeMultiQueryFusesRanksAndDedupes() {
        var first = List.of(hit("A"), hit("B"));
        var second = List.of(hit("B"), hit("C"));

        var merged = HybridRetriever.mergeMultiQuery(List.of(first, second), 3, 60);

        assertThat(merged).extracting(HybridRetriever.RetrievalHit::content)
                .containsExactly("B", "A", "C");
    }

    @Test
    void mergeMultiQueryRespectsTopK() {
        var first = List.of(hit("A"), hit("B"), hit("C"));

        assertThat(HybridRetriever.mergeMultiQuery(List.of(first), 2, 60))
                .extracting(HybridRetriever.RetrievalHit::content)
                .containsExactly("A", "B");
    }

    @Test
    void mergeMultiQueryHandlesEmptyLists() {
        assertThat(HybridRetriever.mergeMultiQuery(List.of(), 3, 60)).isEmpty();
        assertThat(HybridRetriever.mergeMultiQuery(List.of(List.of(), List.of()), 3, 60)).isEmpty();
    }

    @Test
    void retrieveWithRewriteQueriesEveryVariantAndMerges() {
        when(queryRewriteService.rewrite("原始", false)).thenReturn(List.of("原始", "改写"));
        when(embeddingService.embed(anyList())).thenAnswer(invocation -> {
            List<String> texts = invocation.getArgument(0);
            return List.of(new float[]{"改写".equals(texts.get(0)) ? 2f : 1f});
        });
        when(repository.searchSimilar(any(), anyInt(), anyDouble(), any(SearchFilter.class)))
                .thenAnswer(invocation -> {
                    float[] vector = invocation.getArgument(0);
                    return vector[0] == 2f ? List.of(vectorHit("B")) : List.of(vectorHit("A"));
                });

        var hits = retriever.retrieveWithRewrite("原始", 2);

        assertThat(hits).extracting(HybridRetriever.RetrievalHit::content)
                .containsExactly("A", "B");
        verify(embeddingService, org.mockito.Mockito.times(2)).embed(anyList());
    }

    @Test
    void retrieveWithRewriteForceFlagPassedThrough() {
        when(queryRewriteService.rewrite("原始", true)).thenReturn(List.of("原始"));
        when(repository.searchSimilar(any(), anyInt(), anyDouble(), any(SearchFilter.class)))
                .thenReturn(List.of(vectorHit("A")));

        retriever.retrieveWithRewrite("原始", 2, true);

        verify(queryRewriteService).rewrite("原始", true);
    }

    @Test
    void rerankReceivesAtMostTopNCandidates() {
        var hits = IntStream.rangeClosed(1, 25).mapToObj(i -> vectorHit("v" + i)).toList();
        when(repository.searchSimilar(any(), anyInt(), anyDouble(), any(SearchFilter.class))).thenReturn(hits);
        when(rerankService.isEnabled()).thenReturn(true);
        when(rerankService.rank(any(), anyList())).thenAnswer(invocation -> {
            List<String> docs = invocation.getArgument(1);
            return IntStream.range(0, docs.size()).boxed().toList();
        });

        retriever.retrieve("查询", 3);

        verify(rerankService).rank(eq("查询"), argThat(docs -> docs.size() == 20));
    }
}
