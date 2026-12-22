package com.xtfcg.orchestraresearch.rag.retrieval;
import com.xtfcg.orchestraresearch.rag.SearchFilter;
import com.xtfcg.orchestraresearch.rag.store.PgVectorRepository;
import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;
import com.xtfcg.orchestraresearch.rag.config.RagProperties;

import cn.hutool.core.util.StrUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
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
    private final RerankService rerankService;
    private final QueryRewriteService queryRewriteService;
    private final RagProperties ragProperties;

    public HybridRetriever(EmbeddingService embeddingService,
                           PgVectorRepository pgVectorRepository,
                           EsRagSearchService esRagSearchService,
                           RerankService rerankService,
                           QueryRewriteService queryRewriteService,
                           RagProperties ragProperties) {
        this.embeddingService = embeddingService;
        this.pgVectorRepository = pgVectorRepository;
        this.esRagSearchService = esRagSearchService;
        this.rerankService = rerankService;
        this.queryRewriteService = queryRewriteService;
        this.ragProperties = ragProperties;
    }

    /**
     * 混合检索入口：返回融合排序后的命中（标题 + 内容 + 融合分）。
     *
     * @param query 检索关键词
     * @param topK  返回条数上限（&lt;=0 时返回空）
     */
    public List<RetrievalHit> retrieve(String query, int topK) {
        return retrieve(query, topK, SearchFilter.none());
    }

    public List<RetrievalHit> retrieve(String query, int topK, SearchFilter filter) {
        return retrieveWithOutcome(query, topK, filter).hits();
    }

    /**
     * 带降级标记的检索：任一通道失败/嵌入失败/精排失败时 degraded=true，
     * 供上层判断是否可写入结果缓存（降级结果不缓存）。
     */
    public RetrievalOutcome retrieveWithOutcome(String query, int topK, SearchFilter filter) {
        if (topK <= 0) {
            return new RetrievalOutcome(List.of(), false);
        }
        var safeFilter = filter == null ? SearchFilter.none() : filter;
        var hybrid = ragProperties.getHybrid();
        var fetchK = Math.max(1, topK) * Math.max(1, hybrid.getPerChannelMultiplier());
        var k = Math.max(1, hybrid.getRrfK());
        log.debug("混合检索 topK={} fetchK={} domain={} docType={}",
                topK, fetchK, safeFilter.domain(), safeFilter.docType());
        boolean degraded = false;

        // 1. 向量通道：嵌入失败（无 Key/网络问题）降级为仅全文，不阻断检索
        List<PgVectorRepository.VectorHit> vectorHits = List.of();
        if (pgVectorRepository.isAvailable()) {
            try {
                var queryVec = embeddingService.embed(List.of(query)).get(0);
                vectorHits = pgVectorRepository.searchSimilar(
                        queryVec, fetchK, hybrid.getVectorMinScore(), safeFilter);
            } catch (Exception e) {
                degraded = true;
                log.warn("query 嵌入失败，仅走全文通道: {}", e.getMessage());
            }
        } else {
            degraded = true;
        }

        // 2. 全文通道（ES 内部已对异常/索引缺失降级为空）
        var fullTextOutcome = esRagSearchService.searchHitsWithStatus(query, fetchK, safeFilter);
        var fullTextHits = fullTextOutcome.hits();
        if (fullTextOutcome.failed()) {
            degraded = true;
        }

        // 3. RRF 融合 + 跨通道去重：dedupKey = 内容空白归一化，
        //    每通道记录首次出现名次（最小 rank），同内容两通道的分都计入融合
        Map<String, RrfEntry> fused = new LinkedHashMap<>();
        for (int i = 0; i < vectorHits.size(); i++) {
            var hit = vectorHits.get(i);
            merge(fused, hit.fileHash(), hit.chunkIndex(), hit.heading(), hit.text(),
                    hit.sourceName(), i + 1, k);
        }
        for (int i = 0; i < fullTextHits.size(); i++) {
            var hit = fullTextHits.get(i);
            merge(fused, hit.fileHash(), hit.chunkIndex(), hit.heading(), hit.content(),
                    hit.title(), i + 1, k);
        }

        // 4. 确定性排序（融合分降序 → 最小名次升序 → 内容升序）
        var ranked = fused.values().stream()
                .sorted(Comparator.comparingDouble(RrfEntry::score).reversed()
                        .thenComparingInt(RrfEntry::minRank)
                        .thenComparing(e -> e.content))
                .toList();
        // 5. 融合后精排再截断；精排异常/超时回退 RRF 顺序
        var reorderResult = reorder(query, ranked, topK);
        if (reorderResult.degraded()) {
            degraded = true;
        }
        var hits = reorderResult.entries().stream()
                .map(e -> new RetrievalHit(e.title, e.fileHash, e.chunkIndex, e.heading, e.content, e.score))
                .toList();
        return new RetrievalOutcome(hits, degraded);
    }

    /**
     * 查询改写 + 多查询检索：原 query 与改写 query 各自检索，按跨查询 RRF 合并去重后截断 topK。
     * 改写关闭/失败时仅返回原 query，行为与 {@link #retrieve(String, int)} 一致。
     */
    public List<RetrievalHit> retrieveWithRewrite(String query, int topK) {
        return retrieveWithRewrite(query, topK, SearchFilter.none(), false);
    }

    /**
     * @param force true 时忽略改写开关（仅评测 A/B 使用）
     */
    public List<RetrievalHit> retrieveWithRewrite(String query, int topK, boolean forceRewrite) {
        return retrieveWithRewrite(query, topK, SearchFilter.none(), forceRewrite);
    }

    public List<RetrievalHit> retrieveWithRewrite(String query, int topK,
                                                  SearchFilter filter, boolean forceRewrite) {
        return retrieveWithRewriteOutcome(query, topK, filter, forceRewrite).hits();
    }

    /**
     * 带降级标记的改写检索：任一子查询降级则整体标记 degraded=true。
     */
    public RetrievalOutcome retrieveWithRewriteOutcome(String query, int topK,
                                                       SearchFilter filter, boolean forceRewrite) {
        if (topK <= 0) {
            return new RetrievalOutcome(List.of(), false);
        }
        var queries = queryRewriteService.rewrite(query, forceRewrite);
        if (queries.size() <= 1) {
            return retrieveWithOutcome(query, topK, filter);
        }
        boolean degraded = false;
        var resultLists = new ArrayList<List<RetrievalHit>>(queries.size());
        for (var effective : queries) {
            var outcome = retrieveWithOutcome(effective, topK, filter);
            degraded |= outcome.degraded();
            resultLists.add(outcome.hits());
        }
        return new RetrievalOutcome(
                mergeMultiQuery(resultLists, topK, ragProperties.getHybrid().getRrfK()), degraded);
    }

    /**
     * 融合后精排：取 topN 候选交给 reranker，按精排分重排后截断 topK；
     * 开关关闭、候选不足或精排失败时保持 RRF 顺序。
     */
    private ReorderResult reorder(String query, List<RrfEntry> ranked, int topK) {
        var config = ragProperties.getHybrid().getRerank();
        if (!rerankService.isEnabled() || ranked.size() <= topK) {
            return new ReorderResult(ranked.stream().limit(topK).toList(), false);
        }
        int candidateLimit = Math.min(Math.max(1, config.getTopN()), ranked.size());
        var candidates = ranked.subList(0, candidateLimit);
        var documents = candidates.stream()
                .map(e -> StrUtil.truncateUtf8(
                        e.title + "\n" + (StrUtil.isBlank(e.heading) ? "" : e.heading + "\n") + e.content,
                        Math.max(1, config.getMaxDocChars())))
                .toList();
        try {
            var order = rerankService.rank(query, documents);
            var reordered = new ArrayList<RrfEntry>(candidateLimit);
            var seen = new HashSet<Integer>();
            for (int index : order) {
                if (index >= 0 && index < candidates.size() && seen.add(index)) {
                    reordered.add(candidates.get(index));
                }
            }
            // 响应缺项时按原顺序补齐，保证输出条数不因精排减少
            for (int i = 0; i < candidates.size() && reordered.size() < topK; i++) {
                if (seen.add(i)) {
                    reordered.add(candidates.get(i));
                }
            }
            log.debug("rerank 精排候选 {} 条，返回 {} 条", candidateLimit,
                    Math.min(topK, reordered.size()));
            return new ReorderResult(reordered.stream().limit(topK).toList(), false);
        } catch (Exception e) {
            log.warn("rerank 失败，回退 RRF 顺序: {}", e.getMessage());
            return new ReorderResult(ranked.stream().limit(topK).toList(), true);
        }
    }

    private record ReorderResult(List<RrfEntry> entries, boolean degraded) {
    }

    /** 检索结果与降级标记：degraded=true 表示至少一个通道/嵌入/精排发生降级 */
    public record RetrievalOutcome(List<RetrievalHit> hits, boolean degraded) {
        public RetrievalOutcome {
            hits = hits == null ? List.of() : List.copyOf(hits);
        }
    }

    /**
     * 单条命中并入融合表：内容归一化作键，首次出现记录标题与最小名次，同内容再次出现仅累计分。
     */
    private static void merge(Map<String, RrfEntry> fused, String fileHash, int chunkIndex,
                              String heading, String content, String title, int rank, int k) {
        var key = normalize(content);
        var entry = fused.get(key);
        if (entry == null) {
            fused.put(key, new RrfEntry(title, fileHash, chunkIndex, heading,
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
     * 多查询结果合并：按内容归一化去重，各查询名次计入 RRF 分，降序取 topK。
     */
    static List<RetrievalHit> mergeMultiQuery(List<List<RetrievalHit>> resultLists, int topK, int rrfK) {
        if (resultLists == null || resultLists.isEmpty() || topK <= 0) {
            return List.of();
        }
        var k = Math.max(1, rrfK);
        Map<String, MergedEntry> merged = new LinkedHashMap<>();
        for (var hits : resultLists) {
            for (int i = 0; i < hits.size(); i++) {
                var hit = hits.get(i);
                var entry = merged.computeIfAbsent(normalize(hit.content()), key -> new MergedEntry(hit));
                entry.score += 1.0 / (k + i + 1);
                entry.minRank = Math.min(entry.minRank, i + 1);
            }
        }
        return merged.values().stream()
                .sorted(Comparator.comparingDouble(MergedEntry::score).reversed()
                        .thenComparingInt(MergedEntry::minRank)
                        .thenComparing(e -> e.hit.content()))
                .limit(topK)
                .map(e -> new RetrievalHit(e.hit.title(), e.hit.fileHash(), e.hit.chunkIndex(),
                        e.hit.heading(), e.hit.content(), e.score))
                .toList();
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

    /** 带章节路径的输出格式；heading 为空时保持旧格式。 */
    static String formatHit(String title, String heading, String content) {
        var safeHeading = StrUtil.nullToEmpty(heading).trim();
        if (safeHeading.isEmpty()) {
            return formatHit(title, content);
        }
        return "[文档] " + StrUtil.nullToEmpty(title) + "\n[章节] " + safeHeading + "\n"
                + StrUtil.nullToEmpty(content);
    }

    /**
     * 多查询合并条目：保留首个出现的结果元数据，score 为跨查询 RRF 累计分。
     */
    private static final class MergedEntry {
        private final RetrievalHit hit;
        private double score;
        private int minRank = Integer.MAX_VALUE;

        private MergedEntry(RetrievalHit hit) {
            this.hit = hit;
        }

        private double score() {
            return score;
        }

        private int minRank() {
            return minRank;
        }
    }

    /**
     * 融合表条目：标题/内容保留首个出现通道的取值，score 为 RRF 累计分
     */
    private static final class RrfEntry {
        private final String title;
        private final String fileHash;
        private final int chunkIndex;
        private final String heading;
        private final String content;
        private double score;
        private final int minRank;

        private RrfEntry(String title, String fileHash, int chunkIndex, String heading,
                         String content, double score, int minRank) {
            this.title = title;
            this.fileHash = fileHash;
            this.chunkIndex = chunkIndex;
            this.heading = heading;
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
    public record RetrievalHit(String title, String fileHash, int chunkIndex, String heading,
                               String content, double score) {
        public RetrievalHit(String title, String fileHash, int chunkIndex, String content, double score) {
            this(title, fileHash, chunkIndex, "", content, score);
        }

        public String chunkKey() {
            return HybridRetriever.chunkKey(fileHash, chunkIndex);
        }
    }
}
