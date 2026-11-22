package com.xtfcg.orchestraresearch.rag.retrieval;
import com.xtfcg.orchestraresearch.rag.SearchFilter;
import com.xtfcg.orchestraresearch.rag.config.VectorStoreConfig;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import com.xtfcg.orchestraresearch.rag.SourceType;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.core.search.HitsMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * EsRagSearchService 单元测试（mock ElasticsearchClient，不依赖真实 ES）：
 * searchHits 结构化返回、search() 兼容旧格式、异常降级空结果。
 */
class EsRagSearchServiceTest {

    private ElasticsearchClient client;
    private EsRagSearchService service;

    @BeforeEach
    void setUp() {
        client = mock(ElasticsearchClient.class);
        service = new EsRagSearchService(client, "knowledge");
    }

    @SuppressWarnings("unchecked")
    private void stubSearch(List<Hit<Map<String, Object>>> hits) throws IOException {
        var response = mock(SearchResponse.class);
        var hitsMetadata = mock(HitsMetadata.class);
        when(hitsMetadata.hits()).thenReturn(hits);
        when(response.hits()).thenReturn(hitsMetadata);
        when(client.search(any(SearchRequest.class), any(Class.class))).thenReturn(response);
    }

    private static Hit<Map<String, Object>> hit(String title, String content, Double score) {
        @SuppressWarnings("unchecked")
        Hit<Map<String, Object>> hit = mock(Hit.class);
        when(hit.source()).thenReturn(Map.of(
                "title", title, "content", content, "heading", "## 节",
                "file_hash", "hash-a", "chunk_index", 2));
        when(hit.score()).thenReturn(score);
        return hit;
    }

    private static Hit<Map<String, Object>> hitWithoutHeading(String title, String content, Double score) {
        @SuppressWarnings("unchecked")
        Hit<Map<String, Object>> hit = mock(Hit.class);
        when(hit.source()).thenReturn(Map.of(
                "title", title, "content", content, "file_hash", "hash-a", "chunk_index", 2));
        when(hit.score()).thenReturn(score);
        return hit;
    }

    @Test
    void searchHitsReturnsStructuredHits() throws IOException {
        stubSearch(List.of(hit("文档A", "内容A", 0.9), hit("文档B", "内容B", null)));

        var hits = service.searchHits("关键词", 5);

        assertThat(hits).hasSize(2);
        assertThat(hits.get(0).title()).isEqualTo("文档A");
        assertThat(hits.get(0).content()).isEqualTo("内容A");
        assertThat(hits.get(0).fileHash()).isEqualTo("hash-a");
        assertThat(hits.get(0).chunkIndex()).isEqualTo(2);
        assertThat(hits.get(0).heading()).isEqualTo("## 节");
        assertThat(hits.get(0).score()).isEqualTo(0.9);
        // score 为 null 时防御性取 0.0
        assertThat(hits.get(1).score()).isEqualTo(0.0);
    }

    @Test
    void searchKeepsLegacyFormat() throws IOException {
        stubSearch(List.of(hitWithoutHeading("文档A", "内容A", 0.9)));

        var results = service.search("关键词", 5);

        assertThat(results).containsExactly("[文档] 文档A\n内容A");
    }

    @Test
    void searchFormatsHeadingWhenPresent() throws IOException {
        stubSearch(List.of(hit("文档A", "内容A", 0.9)));

        var results = service.search("关键词", 5);

        assertThat(results).containsExactly("[文档] 文档A\n[章节] ## 节\n内容A");
    }

    @Test
    void searchHitsAddsDomainAndDocTypeFilters() throws IOException {
        stubSearch(List.of(hit("文档A", "内容A", 0.9)));

        service.searchHits("关键词", 5, new SearchFilter("ai_industry", "report"));

        var captor = org.mockito.ArgumentCaptor.forClass(SearchRequest.class);
        org.mockito.Mockito.verify(client).search(captor.capture(), any(Class.class));
        var query = captor.getValue().query();
        assertThat(query.isBool()).isTrue();
        assertThat(query.bool().filter()).hasSize(2);
        assertThat(query.bool().filter().get(0).term().field()).isEqualTo("domain");
        assertThat(query.bool().filter().get(0).term().value().stringValue()).isEqualTo("ai_industry");
        assertThat(query.bool().filter().get(1).term().field()).isEqualTo("doc_type");
    }

    @Test
    void searchDegradesToEmptyOnException() throws IOException {
        when(client.search(any(SearchRequest.class), any(Class.class)))
                .thenThrow(new IOException("es down"));

        assertThat(service.search("关键词", 5)).isEmpty();
        assertThat(service.searchHits("关键词", 5)).isEmpty();
    }
}
