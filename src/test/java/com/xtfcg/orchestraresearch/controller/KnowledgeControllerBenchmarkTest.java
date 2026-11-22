package com.xtfcg.orchestraresearch.controller;

import com.xtfcg.orchestraresearch.rag.SearchFilter;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;
import com.xtfcg.orchestraresearch.rag.ingest.KnowledgeImportService;
import com.xtfcg.orchestraresearch.rag.retrieval.EsRagSearchService;
import com.xtfcg.orchestraresearch.rag.retrieval.HybridRetriever;
import com.xtfcg.orchestraresearch.rag.retrieval.RagSearchService;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * /knowledge/benchmark 三策略映射测试：命中必须透出块级 chunkKey（fileHash_chunkIndex），
 * 并支持可选的 domain / docType 过滤。
 */
class KnowledgeControllerBenchmarkTest {

    private final KnowledgeImportService importService = mock(KnowledgeImportService.class);
    private final RagSearchService ragSearchService = mock(RagSearchService.class);
    private final HybridRetriever hybridRetriever = mock(HybridRetriever.class);
    private final PgVectorRepository pgVectorRepository = mock(PgVectorRepository.class);
    private final EsRagSearchService esRagSearchService = mock(EsRagSearchService.class);
    private final EmbeddingService embeddingService = mock(EmbeddingService.class);
    private final RagProperties ragProperties = new RagProperties();
    private final KnowledgeController controller = new KnowledgeController(
            importService, ragSearchService, hybridRetriever, pgVectorRepository,
            esRagSearchService, embeddingService, ragProperties);

    @Test
    void vectorBenchmarkExposesChunkKey() {
        when(pgVectorRepository.isAvailable()).thenReturn(true);
        when(embeddingService.embed(anyList())).thenReturn(List.of(new float[]{0.1f}));
        when(pgVectorRepository.searchSimilar(any(), anyInt(), anyDouble(), any(SearchFilter.class))).thenReturn(
                List.of(new PgVectorRepository.VectorHit("a.docx", "hash-a", 2, "内容", 0.9)));

        var hits = controller.benchmark("q", "vector", 3, null, null);

        assertThat(hits).extracting(KnowledgeController.BenchmarkHit::chunkKey)
                .containsExactly("hash-a_2");
    }

    @Test
    void esBenchmarkExposesChunkKey() {
        when(esRagSearchService.searchHits("q", 3, SearchFilter.none())).thenReturn(
                List.of(new EsRagSearchService.FullTextHit("a.docx", "hash-a", 1, "内容", 8.0)));

        var hits = controller.benchmark("q", "es", 3, null, null);

        assertThat(hits).extracting(KnowledgeController.BenchmarkHit::chunkKey)
                .containsExactly("hash-a_1");
    }

    @Test
    void hybridBenchmarkExposesChunkKey() {
        when(hybridRetriever.retrieve("q", 3, SearchFilter.none())).thenReturn(
                List.of(new HybridRetriever.RetrievalHit("a.docx", "hash-a", 0, "内容", 0.5)));

        var hits = controller.benchmark("q", "hybrid", 3, null, null);

        assertThat(hits).extracting(KnowledgeController.BenchmarkHit::chunkKey)
                .containsExactly("hash-a_0");
    }

    @Test
    void hybridBenchmarkExposesHeading() {
        when(hybridRetriever.retrieve("q", 3, SearchFilter.none())).thenReturn(
                List.of(new HybridRetriever.RetrievalHit("a.docx", "hash-a", 0, "## 节", "内容", 0.5)));

        var hits = controller.benchmark("q", "hybrid", 3, null, null);

        assertThat(hits.get(0).heading()).isEqualTo("## 节");
    }

    @Test
    void rewriteBenchmarkForcesQueryRewrite() {
        when(hybridRetriever.retrieveWithRewrite("q", 3, SearchFilter.none(), true)).thenReturn(
                List.of(new HybridRetriever.RetrievalHit("a.docx", "hash-a", 1, "内容", 0.5)));

        var hits = controller.benchmark("q", "rewrite", 3, null, null);

        assertThat(hits).extracting(KnowledgeController.BenchmarkHit::chunkKey)
                .containsExactly("hash-a_1");
    }

    @Test
    void benchmarkPassesExplicitFilters() {
        var filter = new SearchFilter("ai_industry", "report");
        when(hybridRetriever.retrieve("q", 3, filter)).thenReturn(
                List.of(new HybridRetriever.RetrievalHit("a.docx", "hash-a", 0, "内容", 0.5)));

        var hits = controller.benchmark("q", "hybrid", 3, "ai_industry", "report");

        assertThat(hits).extracting(KnowledgeController.BenchmarkHit::chunkKey)
                .containsExactly("hash-a_0");
        verify(hybridRetriever).retrieve("q", 3, filter);
    }
}
