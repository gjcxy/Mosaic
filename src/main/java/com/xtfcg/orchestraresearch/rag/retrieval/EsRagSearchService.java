package com.xtfcg.orchestraresearch.rag.retrieval;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.query_dsl.MultiMatchQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import com.xtfcg.orchestraresearch.rag.SearchFilter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 基于 Elasticsearch 的知识库全文检索通道
 * <p>
 * 对知识库索引执行全文检索（multi_match 匹配 title/content 字段），
 * 是混合检索（{@link HybridRetriever}）的关键词通道；也独立实现 {@link RagSearchService} 以兼容直接注入。
 * 索引不存在、连接失败等异常情况优雅降级为空结果，保证研究员智能体不会因知识库不可用而中断采集流程。
 */
@Slf4j
@Component
public class EsRagSearchService implements RagSearchService {

    private static final String FIELD_TITLE = "title";
    private static final String FIELD_CONTENT = "content";
    private static final String FIELD_HEADING = "heading";
    private static final String FIELD_DOMAIN = "domain";
    private static final String FIELD_DOC_TYPE = "doc_type";

    private final ElasticsearchClient client;
    private final String indexName;

    public EsRagSearchService(ElasticsearchClient client,
                              @Value("${xtfcg.rag.index-name:knowledge}") String indexName) {
        this.client = client;
        this.indexName = indexName;
    }

    @Override
    public List<String> search(String query, int topK) {
        return search(query, topK, SearchFilter.none());
    }

    @Override
    public List<String> search(String query, int topK, SearchFilter filter) {
        return searchHits(query, topK, filter).stream()
                .map(h -> HybridRetriever.formatHit(h.title(), h.heading(), h.content()))
                .toList();
    }

    /**
     * 结构化全文检索：返回命中的标题、内容与 ES 相关度分（混合检索融合用）。
     *
     * @param query 检索关键词
     * @param topK  返回条数上限
     */
    public List<FullTextHit> searchHits(String query, int topK) {
        return searchHits(query, topK, SearchFilter.none());
    }

    @SuppressWarnings("unchecked")
    public List<FullTextHit> searchHits(String query, int topK, SearchFilter filter) {
        return searchHitsWithStatus(query, topK, filter).hits();
    }

    /**
     * 带降级状态的全文检索：异常/索引缺失时 failed=true（供上层决定是否写缓存）。
     */
    @SuppressWarnings("unchecked")
    public SearchOutcome searchHitsWithStatus(String query, int topK, SearchFilter filter) {
        try {
            var safeFilter = filter == null ? SearchFilter.none() : filter;
            var filters = new ArrayList<Query>();
            if (safeFilter.hasDomain()) {
                filters.add(Query.of(q -> q.term(t -> t.field(FIELD_DOMAIN).value(safeFilter.domain()))));
            }
            if (safeFilter.hasDocType()) {
                filters.add(Query.of(q -> q.term(t -> t.field(FIELD_DOC_TYPE).value(safeFilter.docType()))));
            }
            var builder = new SearchRequest.Builder().index(indexName).size(topK);
            if (filters.isEmpty()) {
                builder.query(q -> q.multiMatch(MultiMatchQuery.of(m -> m
                        .fields(List.of(FIELD_TITLE, FIELD_CONTENT, FIELD_HEADING))
                        .query(query))));
            } else {
                builder.query(q -> q.bool(b -> {
                    b.must(m -> m.multiMatch(MultiMatchQuery.of(mm -> mm
                            .fields(List.of(FIELD_TITLE, FIELD_CONTENT, FIELD_HEADING))
                            .query(query))));
                    b.filter(filters);
                    return b;
                }));
            }
            SearchRequest request = builder.build();
            SearchResponse<Map<String, Object>> response =
                    client.search(request, (Class<Map<String, Object>>) (Class<?>) Map.class);

            List<FullTextHit> results = new ArrayList<>();
            for (var hit : response.hits().hits()) {
                Map<String, Object> source = hit.source();
                if (source == null) {
                    continue;
                }
                var title = source.getOrDefault(FIELD_TITLE, "").toString();
                var content = source.getOrDefault(FIELD_CONTENT, "").toString();
                var heading = source.getOrDefault(FIELD_HEADING, "").toString();
                var fileHash = source.getOrDefault("file_hash", "").toString();
                var chunkIndex = chunkIndexOf(source);
                // score 防御性判空：无 sort 场景理论上有值，null 按 0.0 处理
                results.add(new FullTextHit(title, fileHash, chunkIndex, heading, content,
                        hit.score() == null ? 0.0 : hit.score()));
            }
            return new SearchOutcome(results, false);
        } catch (Exception e) {
            log.warn("知识库检索失败（索引:{}, query:{}），返回空结果: {}", indexName, query, e.getMessage());
            return new SearchOutcome(List.of(), true);
        }
    }

    /**
     * 从 ES 文档源解析块序号；缺失或非法时返回 -1。
     */
    private static int chunkIndexOf(Map<String, Object> source) {
        var raw = source.get("chunk_index");
        if (raw instanceof Number number) {
            return number.intValue();
        }
        if (raw == null) {
            return -1;
        }
        try {
            return Integer.parseInt(raw.toString());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * 全文检索命中：标题 + 块序号 + 内容 + ES 相关度分
     */
    public record FullTextHit(String title, String fileHash, int chunkIndex, String heading,
                              String content, double score) {
        public FullTextHit(String title, String fileHash, int chunkIndex, String content, double score) {
            this(title, fileHash, chunkIndex, "", content, score);
        }
    }

    /** 全文检索结果与降级标记：failed 仅在 ES 异常/索引不可用时为 true */
    public record SearchOutcome(List<FullTextHit> hits, boolean failed) {
        public SearchOutcome {
            hits = hits == null ? List.of() : List.copyOf(hits);
        }
    }
}
