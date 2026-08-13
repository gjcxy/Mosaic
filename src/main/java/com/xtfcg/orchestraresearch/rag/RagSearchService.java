package com.xtfcg.orchestraresearch.rag;

import java.util.List;

/**
 * 知识库检索服务接口
 * <p>
 * 供 RagTool 调用，屏蔽底层存储实现（当前为 Elasticsearch 全文检索，
 * 后续可扩展 pgvector 向量检索形成混合检索，见 {@link HybridRetriever}）。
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
}
