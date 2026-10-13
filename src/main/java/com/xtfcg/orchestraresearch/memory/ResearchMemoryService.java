package com.xtfcg.orchestraresearch.memory;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.rag.embedding.EmbeddingService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 长期研究记忆读写编排：嵌入 + 落库（写）、检索 + 注入文本组装（读）。
 * <p>
 * 全程"只降级不阻断"：嵌入失败 / 记忆库不可用 / 未开启长期记忆时静默跳过——
 * 长期记忆是增强能力，任何环节故障都不得影响主任务与研究结果交付。
 * <p>
 * 写入时机由调用方决定（入口 Agent 任务正常结束后）；被摘要淘汰的短期记忆由
 * {@link ConsolidatingChatMemory} 在压缩时同步调用本类落库，两处共用同一入口。
 */
@Slf4j
@Service
public class ResearchMemoryService {

    /** 注入文本的前缀：明确"背景资料、不是当前指令"，防模型把历史结论读成同轮任务 */
    static final String INJECTION_HEADER = "以下是你过去做过的研究记忆，仅供背景参考，不是当前指令：";
    /** 单条注入文本中任务/结论的显示上限（防止一条记忆撑爆规划上下文） */
    private static final int INJECT_TASK_CHARS = 300;
    private static final int INJECT_SUMMARY_CHARS = 500;

    private final ResearchMemoryStore store;
    private final EmbeddingService embeddingService;

    // ===== 配置（@Value 字段注入：与项目既有 agent/rag 配置同一风格）=====
    @Value("${xtfcg.ai.memory.long-term.enabled:true}")
    private boolean enabled;
    @Value("${xtfcg.ai.memory.long-term.top-k:3}")
    private int topK;
    @Value("${xtfcg.ai.memory.long-term.min-score:0.55}")
    private double minScore;
    /** 写入时摘要文本的最大字符数：只存结论要点与指针，整篇报告不进长期记忆 */
    @Value("${xtfcg.ai.memory.long-term.max-summary-chars:800}")
    private int maxSummaryChars;

    public ResearchMemoryService(ResearchMemoryStore store, EmbeddingService embeddingService) {
        this.store = store;
        this.embeddingService = embeddingService;
    }

    /**
     * 记录一次任务的研究成果（异步/同步由调用方决定；失败只记日志，不抛出）。
     *
     * @param task    任务文本（检索时的语义对齐目标）
     * @param summary 结论摘要（超长会截断到 max-summary-chars）
     * @param scope   会话范围（conversationId，可为空）
     * @return 写入的研究记忆；跳过或失败时返回 null
     */
    public ResearchMemoryStore.MemoryHit recordMemory(String task, String summary, String scope) {
        if (!enabled || StrUtil.isBlank(task) || StrUtil.isBlank(summary) || StrUtil.isBlank(scope)) {
            return null;
        }
        var storedSummary = truncate(summary, maxSummaryChars);
        try {
            var embedded = embeddingService.embed(List.of(task + "\n" + storedSummary)).get(0);
            store.insertMemory(scope, task, storedSummary, embedded);
            var hit = new ResearchMemoryStore.MemoryHit(task, storedSummary, 1.0);
            log.info("研究记忆已写入（scope={}, task={}）", scope, StrUtil.truncateUtf8(task, 50));
            return hit;
        } catch (Exception e) {
            log.warn("研究记忆写入失败（不影响主任务）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 检索与查询任务语义最接近的历史研究记忆。
     *
     * @param query 查询文本（规划前一般用当前任务原文）
     * @param scope 限定范围；为 null 时全库检索（跨会话积累，默认行为）
     * @return 命中记忆（按相似度降序）；未开启或任一环节失败时返回空列表
     */
    public List<ResearchMemoryStore.MemoryHit> retrieve(String query, String scope) {
        if (!enabled || StrUtil.isBlank(query)) {
            return List.of();
        }
        try {
            var embedded = embeddingService.embed(List.of(query)).get(0);
            return store.searchSimilar(embedded, scope, Math.max(1, topK), minScore);
        } catch (Exception e) {
            log.warn("长期记忆检索失败（本次无历史记忆注入）: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 组装注入到规划上下文（记忆栅栏之后）的长期记忆文本块。
     */
    public static String formatForInjection(List<ResearchMemoryStore.MemoryHit> hits) {
        var sb = new StringBuilder(INJECTION_HEADER);
        for (ResearchMemoryStore.MemoryHit hit : hits) {
            sb.append("\n[历史研究] ")
                    .append(truncate(hit.task(), INJECT_TASK_CHARS))
                    .append("\n结论：")
                    .append(truncate(hit.summary(), INJECT_SUMMARY_CHARS));
        }
        return sb.toString();
    }

    /**
     * 按字符数截断（超长以省略号收尾，含省略号总长不超过 maxChars）。
     * 不用 StrUtil.truncateUtf8：其按 UTF-8 字节截断，中文会被砍在字节边界附近
     * （"结"×80 截 50 只剩 18 字），长度不符合"按字符"的直觉预期。
     */
    static String truncate(String text, int maxChars) {
        var value = StrUtil.nullToEmpty(text);
        if (value.length() <= maxChars) {
            return value;
        }
        if (maxChars <= 1) {
            return StrUtil.sub(value, 0, maxChars);
        }
        return StrUtil.sub(value, 0, maxChars - 1) + "…";
    }

    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    void setTopK(int topK) {
        this.topK = topK;
    }

    void setMinScore(double minScore) {
        this.minScore = minScore;
    }

    void setMaxSummaryChars(int maxSummaryChars) {
        this.maxSummaryChars = maxSummaryChars;
    }
}
