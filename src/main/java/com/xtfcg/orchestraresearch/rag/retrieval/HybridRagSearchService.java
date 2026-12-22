package com.xtfcg.orchestraresearch.rag.retrieval;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.cache.CacheDomain;
import com.xtfcg.orchestraresearch.cache.CacheKeys;
import com.xtfcg.orchestraresearch.cache.CacheService;
import com.xtfcg.orchestraresearch.observability.ExternalCallCounter;
import com.xtfcg.orchestraresearch.rag.SearchFilter;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;
import jakarta.annotation.Resource;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 混合检索对外服务：RagSearchService 的主实现（@Primary）。
 * <p>
 * 委托 {@link HybridRetriever} 执行 pgvector 向量 + ES 全文的 RRF 融合检索，
 * 输出格式与全文通道旧格式一致（"[文档] " + 标题 + 换行 + 内容，向量通道以 source_name 为标题）。
 * <p>
 * 业务缓存：RAG 域缓存以「规范化 query + topK + 过滤条件 + 检索配置指纹 + 知识库版本」为 key，
 * 降级/空结果不写入；/knowledge/benchmark 不经过本服务，始终实时检索。
 */
@Component
@Primary
public class HybridRagSearchService implements RagSearchService {

    private final HybridRetriever hybridRetriever;
    private final RagProperties ragProperties;
    @Resource
    private ExternalCallCounter externalCallCounter;
    @Resource
    private CacheService cacheService;
    @Resource
    private CacheKeys cacheKeys;

    public HybridRagSearchService(HybridRetriever hybridRetriever, RagProperties ragProperties) {
        this.hybridRetriever = hybridRetriever;
        this.ragProperties = ragProperties;
    }

    @Override
    public List<String> search(String query, int topK) {
        return search(query, topK, productionFilter());
    }

    @Override
    public List<String> search(String query, int topK, SearchFilter filter) {
        if (cacheService == null || cacheKeys == null || !cacheService.isEnabled(CacheDomain.RAG)) {
            recordRagSearch();
            return formatHits(hybridRetriever.retrieveWithRewrite(query, topK, filter, false));
        }
        var version = cacheService.readLong(cacheKeys.kbVersionKey());
        var key = cacheKeys.rag(query, topK, filter, configFingerprint(ragProperties), version == null ? 0L : version);
        var cached = cacheService.get(CacheDomain.RAG, key, HybridRagSearchService::decodeCached);
        if (cached != null) {
            return cached;
        }
        recordRagSearch();
        var outcome = hybridRetriever.retrieveWithRewriteOutcome(query, topK, filter, false);
        var results = formatHits(outcome.hits());
        if (!outcome.degraded() && !results.isEmpty()) {
            cacheService.put(CacheDomain.RAG, key, encodeCached(results));
        }
        return results;
    }

    private void recordRagSearch() {
        if (externalCallCounter != null) {
            externalCallCounter.ragSearch();
        }
    }

    private static List<String> formatHits(List<HybridRetriever.RetrievalHit> hits) {
        return hits.stream()
                .map(h -> HybridRetriever.formatHit(h.title(), h.heading(), h.content()))
                .toList();
    }

    /**
     * 影响检索结果的配置指纹（不含 domain/docType/topK，它们单独进 key）。
     */
    static String configFingerprint(RagProperties properties) {
        var hybrid = properties.getHybrid();
        var rerank = hybrid.getRerank();
        var rewrite = properties.getRewrite();
        return String.join("|",
                "rrf=" + hybrid.getRrfK(),
                "mul=" + hybrid.getPerChannelMultiplier(),
                "min=" + hybrid.getVectorMinScore(),
                "rr=" + rerank.isEnabled() + ":" + StrUtil.nullToEmpty(rerank.getModel())
                        + ":" + rerank.getTopN() + ":" + rerank.getMaxDocChars(),
                "rw=" + rewrite.isEnabled() + ":" + StrUtil.nullToEmpty(rewrite.getModel())
                        + ":" + rewrite.getMaxQueries());
    }

    static String encodeCached(List<String> lines) {
        return JSONUtil.createObj()
                .set("schema", 1)
                .set("lines", lines)
                .toString();
    }

    static List<String> decodeCached(String raw) {
        var obj = JSONUtil.parseObj(raw);
        if (obj.getInt("schema", -1) != 1) {
            throw new IllegalArgumentException("unsupported RAG cache schema");
        }
        var lines = obj.getJSONArray("lines");
        if (lines == null) {
            throw new IllegalArgumentException("RAG cache missing lines");
        }
        var results = new ArrayList<String>(lines.size());
        for (Object line : lines) {
            results.add(String.valueOf(line));
        }
        return List.copyOf(results);
    }

    private SearchFilter productionFilter() {
        var retrieval = ragProperties.getRetrieval();
        return new SearchFilter(retrieval.getDomain(), retrieval.getDocType());
    }
}
