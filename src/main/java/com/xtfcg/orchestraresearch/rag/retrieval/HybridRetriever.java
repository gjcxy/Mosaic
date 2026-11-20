package com.xtfcg.orchestraresearch.rag.retrieval;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;
import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;

import cn.hutool.core.util.StrUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 混合检索：pgvector 向量检索（语义）与 Elasticsearch 全文检索（关键词）的 RRF 融合。
 * <p>
 * 流程：嵌入 query → 向量通道（pgvector 可用时，SQL 侧 min-score 过滤）→ 全文通道（ES 内部已降级）→
 * RRF 倒数排名融合（score = Σ 1/(k + rank)，rank 从 1 起算）→ 内容归一化跨通道去重 → 确定性排序截断 topK。
 * 单通道退化安全：仅剩一个通道时 RRF 是名次的单调变换，等价于直接取该通道 topK。
 * 任一通道不可用/嵌入失败只降级不阻断，保证研究员采集流程不受影响。
 */
@Slf4j
@Component
public class HybridRetriever {

    private final EmbeddingService embeddingService;
    private final PgVectorRepository pgVectorRepository;
    private final EsRagSearchService esRagSearchService;
    private final RagProperties ragProperties;

    public HybridRetriever(EmbeddingService embeddingService,
                           PgVectorRepository pgVectorRepository,
                           EsRagSearchService esRagSearchService,
                           RagProperties ragProperties) {
        this.embeddingService = embeddingService;
        this.pgVectorRepository = pgVectorRepository;
        this.esRagSearchService = esRagSearchService;
        this.ragProperties = ragProperties;
    }

    /**
     * 混合检索入口：返回融合排序后的命中（标题 + 内容 + 融合分）。
     *
     * @param query 检索关键词
     * @param topK  返回条数上限（&lt;=0 时返回空）
     */
    public List<RetrievalHit> retrieve(String query, int topK) {
        if (topK <= 0) {
            return List.of();
        }
        var hybrid = ragProperties.getHybrid();
        var fetchK = Math.max(1, topK) * Math.max(1, hybrid.getPerChannelMultiplier());
        var k = Math.max(1, hybrid.getRrfK());
        log.debug("混合检索 topK={} fetchK={}", topK, fetchK);

        // 1. 向量通道：嵌入失败（无 Key/网络问题）降级为仅全文，不阻断检索
        List<PgVectorRepository.VectorHit> vectorHits = List.of();
        if (pgVectorRepository.isAvailable()) {
            try {
                var queryVec = embeddingService.embed(List.of(query)).get(0);
                vectorHits = pgVectorRepository.searchSimilar(queryVec, fetchK, hybrid.getVectorMinScore());
            } catch (Exception e) {
                log.warn("query 嵌入失败，仅走全文通道: {}", e.getMessage());
            }
        }

        // 2. 全文通道（ES 内部已对异常/索引缺失降级为空）
        var fullTextHits = esRagSearchService.searchHits(query, fetchK);

        // 3. RRF 融合 + 跨通道去重：dedupKey = 内容空白归一化，
        //    每通道记录首次出现名次（最小 rank），同内容两通道的分都计入融合
        Map<String, RrfEntry> fused = new LinkedHashMap<>();
        for (int i = 0; i < vectorHits.size(); i++) {
            var hit = vectorHits.get(i);
            merge(fused, hit.fileHash(), hit.chunkIndex(), hit.text(), hit.sourceName(), i + 1, k);
        }
        for (int i = 0; i < fullTextHits.size(); i++) {
            var hit = fullTextHits.get(i);
            merge(fused, hit.fileHash(), hit.chunkIndex(), hit.content(), hit.title(), i + 1, k);
        }

        // 4. 确定性排序（融合分降序 → 最小名次升序 → 内容升序）后截断 topK
        return fused.values().stream()
                .sorted(Comparator.comparingDouble(RrfEntry::score).reversed()
                        .thenComparingInt(RrfEntry::minRank)
                        .thenComparing(e -> e.content))
                .limit(topK)
                .map(e -> new RetrievalHit(e.title, e.fileHash, e.chunkIndex, e.content, e.score))
                .toList();
    }

    /**
     * 单条命中并入融合表：内容归一化作键，首次出现记录标题与最小名次，同内容再次出现仅累计分。
     */
    private static void merge(Map<String, RrfEntry> fused, String fileHash, int chunkIndex,
                              String content, String title, int rank, int k) {
        var key = normalize(content);
        var entry = fused.get(key);
        if (entry == null) {
            fused.put(key, new RrfEntry(title, fileHash, chunkIndex,
                    content, 1.0 / (k + rank), rank));
        } else {
            // 同内容已存在：各通道 rank 递增，此名次必然 ≥ 已有最小名次，仅累计 RRF 分
            entry.score += 1.0 / (k + rank);
        }
    }

    /**
     * 内容归一化：空白折叠后 trim，作为跨通道去重键。
     * 全文与分块文本差异较大时去重是 best-effort，不保证 100% 命中。
     */
    static String normalize(String text) {
        return StrUtil.nullToEmpty(text).replaceAll("\\s+", " ").trim();
    }

    /**
     * 块级标识：与 ES 文档 _id 一致（fileHash_chunkIndex）。
     */
    public static String chunkKey(String fileHash, int chunkIndex) {
        return fileHash + "_" + chunkIndex;
    }

    /**
     * 统一输出格式：与全文通道旧格式一致（"[文档] " + 标题 + 换行 + 内容）。
     */
    static String formatHit(String title, String content) {
        return "[文档] " + StrUtil.nullToEmpty(title) + "\n" + StrUtil.nullToEmpty(content);
    }

    /**
     * 融合表条目：标题/内容保留首个出现通道的取值，score 为 RRF 累计分
     */
    private static final class RrfEntry {
        private final String title;
        private final String fileHash;
        private final int chunkIndex;
        private final String content;
        private double score;
        private final int minRank;

        private RrfEntry(String title, String fileHash, int chunkIndex,
                         String content, double score, int minRank) {
            this.title = title;
            this.fileHash = fileHash;
            this.chunkIndex = chunkIndex;
            this.content = content;
            this.score = score;
            this.minRank = minRank;
        }

        private double score() {
            return score;
        }

        private int minRank() {
            return minRank;
        }
    }

    /**
     * 融合命中：标题 + 来源文件指纹 + 块序号 + 内容 + RRF 融合分。
     * chunkKey 由文件指纹与块序号派生，避免与 fileHash 相邻的冗余字符串参数。
     */
    public record RetrievalHit(String title, String fileHash, int chunkIndex,
                               String content, double score) {

        public String chunkKey() {
            return HybridRetriever.chunkKey(fileHash, chunkIndex);
        }
    }
}
