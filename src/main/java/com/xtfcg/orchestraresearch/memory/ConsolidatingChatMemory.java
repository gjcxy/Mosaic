package com.xtfcg.orchestraresearch.memory;

import cn.hutool.core.util.StrUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 预算制会话记忆（实现 Spring AI 的 {@link ChatMemory} 接口，替换原 {@code MessageWindowChatMemory}）。
 * <p>
 * 与窗口版（maxMessages=100 条硬截断）的差异：按 **token 估算**控制预算；
 * 超预算时把最旧一段交给 {@link MemorySummarizer} 压缩成一条摘要（带
 * {@link #MEMORY_SUMMARY_KEY} 标记的 SystemMessage，常驻列表头部、不被二次摘要），
 * 被摘要的消息同步落长期研究记忆后从短期记忆删除。
 * <p>
 * 失败策略：摘要失败宁可暂时超预算也不丢消息（下轮再试）；长期记忆写入失败不影响短期落库。
 * 线程安全说明：同一 conversationId 的 add 在入口 Agent 的串行执行路径上，与既有实现同约定，不加锁。
 */
@Slf4j
public class ConsolidatingChatMemory implements ChatMemory {

    /** 摘要消息的识别标记（存在 SystemMessage 的 metadata 里；metadata 是 Spring AI Message 自带的附加数据 Map，不参与文本） */
    public static final String MEMORY_SUMMARY_KEY = "memory_summary";
    private static final String SUMMARY_MERGE_INSTRUCTION = "请把「原有摘要」与「新增对话」合并为一份新的摘要，保持时间顺序，冗余内容合并。";

    private final ChatMemoryRepository repository;
    private final MemorySummarizer summarizer;
    private final ResearchMemoryService researchMemoryService;

    // ===== 配置（AiConfig 构造时注入；缺省值仅兜底）=====
    /** 短期记忆 token 预算：估算值超过它即触发压缩 */
    private int maxTokens = 6000;
    /** 压缩后保留的近期消息 token 量（一次多压一些，避免每轮都触发 LLM 摘要） */
    private int keepTokens = 2000;
    /** 待摘要段的最小 token：低于它不摘要（省一次 LLM 调用） */
    private int minSummaryTokens = 500;
    private boolean consolidateEnabled = true;

    public ConsolidatingChatMemory(ChatMemoryRepository repository,
                                   MemorySummarizer summarizer,
                                   ResearchMemoryService researchMemoryService) {
        this.repository = repository;
        this.summarizer = summarizer;
        this.researchMemoryService = researchMemoryService;
    }

    @Override
    public void add(String conversationId, List<Message> messages) {
        var history = new ArrayList<Message>(repository.findByConversationId(conversationId));
        history.addAll(messages);
        if (!consolidateEnabled || TokenEstimator.estimate(history) <= maxTokens) {
            repository.saveAll(conversationId, history);
            return;
        }
        var compacted = consolidate(conversationId, history);
        // 摘要失败时 compacted 为 null：宁可暂时超预算，也不静默烧掉上下文
        repository.saveAll(conversationId, compacted == null ? history : compacted);
    }

    @Override
    public List<Message> get(String conversationId) {
        return repository.findByConversationId(conversationId);
    }

    @Override
    public void clear(String conversationId) {
        repository.deleteByConversationId(conversationId);
    }

    /**
     * 压缩：摘要最旧一段 → 合并进头部摘要 → 落长期研究记忆 → 保留近期消息。
     *
     * @return 压缩后的消息列表；摘要失败/不值得摘要时返回 null（调用方保留原列表）
     */
    private List<Message> consolidate(String conversationId, List<Message> messages) {
        var existingSummary = headSummary(messages);
        var startIndex = existingSummary == null ? 0 : 1;
        var oldMessages = messages.subList(startIndex, messages.size());

        // 待摘要段：从最旧开始累计到保留线（keepTokens）之上
        int keepLine = Math.max(0, maxTokens - keepTokens);
        var cut = 0;
        var accumulated = 0;
        while (cut < oldMessages.size() && accumulated < keepLine) {
            accumulated += TokenEstimator.estimate(oldMessages.get(cut));
            cut++;
        }
        var toSummarize = oldMessages.subList(0, cut);
        // 只剩极短一段可摘要时不值得调 LLM
        if (toSummarize.isEmpty() || TokenEstimator.estimate(toSummarize) < minSummaryTokens) {
            return null;
        }

        var summary = summarizer.summarize(buildSummaryInput(existingSummary, toSummarize));
        if (StrUtil.isBlank(summary)) {
            return null;
        }
        // 摘要 + 保留段仍超预算（如摘要没压下来）：放弃本次压缩，保留全量
        if (TokenEstimator.estimate(summary) + TokenEstimator.estimate(oldMessages.subList(cut, oldMessages.size()))
                > maxTokens) {
            log.warn("摘要后仍超预算，保留原消息（scope={}）", conversationId);
            return null;
        }

        recordLongTermMemory(conversationId, toSummarize, summary);

        var compacted = new ArrayList<Message>();
        compacted.add(memorySummaryMessage(summary));
        compacted.addAll(oldMessages.subList(cut, oldMessages.size()));
        log.info("短期记忆压缩完成（scope={}, 原 {} 条 → {} 条）",
                conversationId, messages.size(), compacted.size());
        return compacted;
    }

    /**
     * 摘要段同步沉淀长期研究记忆：任务文本 = 摘要段首条用户消息，摘要 = 压缩结果。
     * 失败不得影响短期记忆写入（本方法内吞掉异常）。
     */
    private void recordLongTermMemory(String conversationId, List<Message> toSummarize, String summary) {
        if (researchMemoryService == null) {
            return;
        }
        try {
            researchMemoryService.recordMemory(firstUserText(toSummarize), summary, conversationId);
        } catch (Exception e) {
            log.warn("长期记忆写入失败（短期记忆不受影响）: {}", e.getMessage());
        }
    }

    private static String firstUserText(List<Message> messages) {
        for (Message message : messages) {
            if (message == null) {
                continue;
            }
            if (message.getMessageType() == org.springframework.ai.chat.messages.MessageType.USER) {
                return message.getText();
            }
        }
        // 摘要段里没有用户消息（极端情况）：用段内首条非空文本兜底
        for (Message message : messages) {
            if (message != null && StrUtil.isNotBlank(message.getText())) {
                return message.getText();
            }
        }
        return "";
    }

    /** 待摘要输入：既有摘要与待摘要段并成一段文本（模型把二者合并为一份新摘要） */
    private static List<Message> buildSummaryInput(SystemMessage existingSummary, List<Message> toSummarize) {
        if (existingSummary == null) {
            return toSummarize;
        }
        var merged = new ArrayList<Message>();
        merged.add(new SystemMessage(SUMMARY_MERGE_INSTRUCTION + "\n原有摘要：\n" + existingSummary.getText()));
        merged.addAll(toSummarize);
        return merged;
    }

    /** 头部摘要：列表首条带 {@link #MEMORY_SUMMARY_KEY} 标记的 SystemMessage */
    private static SystemMessage headSummary(List<Message> messages) {
        if (messages.isEmpty()) {
            return null;
        }
        var first = messages.get(0);
        if (first instanceof SystemMessage systemMessage
                && "true".equals(systemMessage.getMetadata().get(MEMORY_SUMMARY_KEY))) {
            return systemMessage;
        }
        return null;
    }

    /** 构造摘要消息：metadata 只放识别标记，不污染摘要正文 */
    static SystemMessage memorySummaryMessage(String summary) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(MEMORY_SUMMARY_KEY, "true");
        return SystemMessage.builder()
                .text(summary)
                .metadata(metadata)
                .build();
    }

    public void setMaxTokens(int maxTokens) {
        this.maxTokens = maxTokens;
    }

    public void setKeepTokens(int keepTokens) {
        this.keepTokens = keepTokens;
    }

    public void setMinSummaryTokens(int minSummaryTokens) {
        this.minSummaryTokens = minSummaryTokens;
    }

    public void setConsolidateEnabled(boolean consolidateEnabled) {
        this.consolidateEnabled = consolidateEnabled;
    }
}
