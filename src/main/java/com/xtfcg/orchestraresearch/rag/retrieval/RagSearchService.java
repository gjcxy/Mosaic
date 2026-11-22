package com.xtfcg.orchestraresearch.rag.retrieval;

import com.xtfcg.orchestraresearch.rag.SearchFilter;

import java.util.List;

/**
 * 知识库检索服务接口
 * <p>
 * 供 RagTool 调用，屏蔽底层存储实现。当前主实现为 {@link HybridRagSearchService}（@Primary）：
 * pgvector 向量检索 + Elasticsearch 全文检索的 RRF 混合融合（见 {@link HybridRetriever}）；
 * {@link EsRagSearchService} 保留为纯全文通道与兼容实现。
 */
public interface RagSearchService {

    /**
     * 检索知识库，返回与查询最相关的文档片段
     *
     * @param query 检索关键词
     * @param topK  返回条数
     * @return 文档片段列表，无结果或检索失败时返回空列表
     */
    List<String> search(String query, int topK);

    /**
     * 带标签过滤的检索。
     */
    List<String> search(String query, int topK, SearchFilter filter);
}
