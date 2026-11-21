package com.xtfcg.orchestraresearch.rag.retrieval;

import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 混合检索对外服务：RagSearchService 的主实现（@Primary）。
 * <p>
 * 委托 {@link HybridRetriever} 执行 pgvector 向量 + ES 全文的 RRF 融合检索，
 * 输出格式与全文通道旧格式一致（"[文档] " + 标题 + 换行 + 内容，向量通道以 source_name 为标题）。
 * <p>
 * @Primary 意图：全库对 RagSearchService 的唯一注入点（RagTool）按类型解析时
 * 优先命中本实现，EsRagSearchService 保留为纯通道与兼容实现；后续新增实现时勿混淆优先级。
 */
@Component
@Primary
public class HybridRagSearchService implements RagSearchService {

    private final HybridRetriever hybridRetriever;

    public HybridRagSearchService(HybridRetriever hybridRetriever) {
        this.hybridRetriever = hybridRetriever;
    }

    @Override
    public List<String> search(String query, int topK) {
        // 改写开关关闭时等同于 retrieve；开启后原 query + 改写 query 各自检索并 RRF 合并
        return hybridRetriever.retrieveWithRewrite(query, topK).stream()
                .map(h -> HybridRetriever.formatHit(h.title(), h.heading(), h.content()))
                .toList();
    }
}
