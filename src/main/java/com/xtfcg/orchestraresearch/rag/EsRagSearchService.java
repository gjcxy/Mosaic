package com.xtfcg.orchestraresearch.rag;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.query_dsl.MultiMatchQuery;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 基于 Elasticsearch 的知识库检索实现
 * <p>
 * 对知识库索引执行全文检索（match 匹配 title/content 字段），
 * 返回命中文档的内容片段。索引不存在、连接失败等异常情况优雅降级为空结果，
 * 保证研究员智能体不会因知识库不可用而中断采集流程。
 */
@Slf4j
@Component
public class EsRagSearchService implements RagSearchService {

    private static final String FIELD_TITLE = "title";
    private static final String FIELD_CONTENT = "content";

    private final ElasticsearchClient client;
    private final String indexName;

    public EsRagSearchService(ElasticsearchClient client,
                              @Value("${xtfcg.rag.index-name:knowledge}") String indexName) {
        this.client = client;
        this.indexName = indexName;
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<String> search(String query, int topK) {
        try {
            SearchRequest request = new SearchRequest.Builder()
                    .index(indexName)
                    .query(q -> q.multiMatch(MultiMatchQuery.of(m -> m
                            .fields(List.of(FIELD_TITLE, FIELD_CONTENT))
                            .query(query))))
                    .size(topK)
                    .build();
            SearchResponse<Map<String, Object>> response =
                    client.search(request, (Class<Map<String, Object>>) (Class<?>) Map.class);

            List<String> results = new ArrayList<>();
            for (var hit : response.hits().hits()) {
                Map<String, Object> source = hit.source();
                if (source == null) {
                    continue;
                }
                var title = source.getOrDefault(FIELD_TITLE, "").toString();
                var content = source.getOrDefault(FIELD_CONTENT, "").toString();
                results.add("[文档] " + title + "\n" + content);
            }
            return results;
        } catch (Exception e) {
            log.warn("知识库检索失败（索引:{}, query:{}），返回空结果: {}", indexName, query, e.getMessage());
            return List.of();
        }
    }
}
