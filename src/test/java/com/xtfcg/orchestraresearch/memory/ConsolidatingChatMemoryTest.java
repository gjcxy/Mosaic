package com.xtfcg.orchestraresearch.memory;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * ConsolidatingChatMemory 单元测试（预算制短期记忆）：
 * 未超预算原样落库；超预算 = 摘要最旧段 + 头部摘要 + 丢弃被摘要消息 + 落长期记忆；
 * 摘要失败宁可超预算也不丢消息；已有头部摘要绝不被二次摘要；长期记忆故障不阻断读写。
 */
class ConsolidatingChatMemoryTest {

    private static final String CONV = "conv-1";

    private ChatMemoryRepository repository;
    private MemorySummarizer summarizer;
    private ResearchMemoryService researchMemoryService;
    private ConsolidatingChatMemory memory;

    @BeforeEach
    void setUp() {
        repository = mock(ChatMemoryRepository.class);
        summarizer = mock(MemorySummarizer.class);
        researchMemoryService = mock(ResearchMemoryService.class);
        memory = new ConsolidatingChatMemory(repository, summarizer, researchMemoryService);
        memory.setMaxTokens(500);
        memory.setKeepTokens(100);
        memory.setMinSummaryTokens(100);
        memory.setConsolidateEnabled(true);
    }

    /** 生成指定字符数的中文填充文本（每字符 1 token，估算精确可控） */
    private static String bigText(int chars) {
        return "甲".repeat(chars);
    }

    /** 每对 = 83 token 的问题 + 83 token 的回答（3 对 = 498 token，加 "新问题" 后越过 500 预算） */
    private static List<Message> regularMessages(int count) {
        var list = new ArrayList<Message>();
        for (int i = 0; i < count; i++) {
            list.add(new UserMessage("问题" + i + bigText(80)));
            list.add(new AssistantMessage("回答" + i + bigText(80)));
        }
        return list;
    }

    private List<Message> savedMessages() {
        var captor = ArgumentCaptor.forClass(List.class);
        verify(repository).saveAll(eq(CONV), captor.capture());
        var saved = new ArrayList<Message>();
        for (Object o : captor.getValue()) {
            saved.add((Message) o);
        }
        return saved;
    }

    @Test
    void underBudgetPersistsAppendedMessages() {
        when(repository.findByConversationId(CONV)).thenReturn(List.of());

        memory.add(CONV, new UserMessage("短问题"));

        var saved = savedMessages();
        assertThat(saved).extracting(Message::getText).containsExactly("短问题");
        verifyNoInteractions(summarizer);
    }

    @Test
    void overBudgetSummarizesOldestSegmentAndDropsIt() {
        when(repository.findByConversationId(CONV)).thenReturn(regularMessages(3));
        when(summarizer.summarize(anyList())).thenReturn("前两轮对话摘要");

        memory.add(CONV, new UserMessage("新问题"));

        var saved = savedMessages();
        // 头部一条带标记的 SystemMessage 摘要（识别标记存 metadata，不污染摘要正文）+ 最近一段原文 + 新消息
        assertThat(saved.get(0).getMessageType()).isEqualTo(MessageType.SYSTEM);
        assertThat(saved.get(0).getText()).isEqualTo("前两轮对话摘要");
        assertThat(saved.get(0).getMetadata()).containsEntry(ConsolidatingChatMemory.MEMORY_SUMMARY_KEY, "true");
        assertThat(saved.subList(1, saved.size())).extracting(Message::getText)
                .containsExactly("回答2" + bigText(80), "新问题");
        // 被摘要的消息同步落长期记忆（scope = 会话 ID，任务取摘要段首条用户消息）
        verify(researchMemoryService).recordMemory(eq("问题0" + bigText(80)), eq("前两轮对话摘要"), eq(CONV));
    }

    @Test
    void existingSummaryIsNeverSummarizedAgain() {
        var existingSummary = SystemMessage.builder()
                .text("已有摘要")
                .metadata(Map.<String, Object>of(ConsolidatingChatMemory.MEMORY_SUMMARY_KEY, "true"))
                .build();
        var history = new ArrayList<Message>();
        history.add(existingSummary);
        history.addAll(regularMessages(3));
        when(repository.findByConversationId(CONV)).thenReturn(history);
        when(summarizer.summarize(anyList())).thenReturn("合并后的新摘要");

        memory.add(CONV, new UserMessage("新问题"));

        var summaryInputCaptor = ArgumentCaptor.forClass(List.class);
        verify(summarizer).summarize(summaryInputCaptor.capture());
        var summarized = new ArrayList<Message>();
        for (Object o : summaryInputCaptor.getValue()) {
            summarized.add((Message) o);
        }
        assertThat(summarized).extracting(Message::getText).doesNotContain("已有摘要");
        // 头部摘要更新为合并结果，位置仍在最前
        var saved = savedMessages();
        assertThat(saved.get(0).getText()).isEqualTo("合并后的新摘要");
        assertThat(saved.get(0).getMetadata()).containsEntry(ConsolidatingChatMemory.MEMORY_SUMMARY_KEY, "true");
    }

    @Test
    void summarizationFailureKeepsAllMessages() {
        when(repository.findByConversationId(CONV)).thenReturn(regularMessages(3));
        when(summarizer.summarize(anyList())).thenReturn(null);

        memory.add(CONV, new UserMessage("新问题"));

        var saved = savedMessages();
        // 宁可短期超预算，也不静默烧掉上下文：全部消息原样保留
        assertThat(saved).hasSize(7);
        assertThat(saved.get(6).getText()).isEqualTo("新问题");
    }

    @Test
    void longTermMemoryFailureDoesNotBreakSaving() {
        when(repository.findByConversationId(CONV)).thenReturn(regularMessages(3));
        when(summarizer.summarize(anyList())).thenReturn("摘要");
        org.mockito.Mockito.doThrow(new RuntimeException("db down"))
                .when(researchMemoryService).recordMemory(anyString(), anyString(), anyString());

        memory.add(CONV, new UserMessage("新问题"));

        assertThat(savedMessages()).isNotEmpty();
    }

    @Test
    void disabledConsolidationPersistsEverything() {
        memory.setConsolidateEnabled(false);
        when(repository.findByConversationId(CONV)).thenReturn(regularMessages(3));

        memory.add(CONV, new UserMessage("新问题"));

        assertThat(savedMessages()).hasSize(7);
        verifyNoInteractions(summarizer);
        verifyNoInteractions(researchMemoryService);
    }

    @Test
    void getReadsRepositoryAsIs() {
        when(repository.findByConversationId(CONV)).thenReturn(List.of(new UserMessage("历史")));

        var messages = memory.get(CONV);

        assertThat(messages).extracting(Message::getText).containsExactly("历史");
        verify(repository, never()).saveAll(anyString(), anyList());
    }

    @Test
    void clearDelegatesToRepository() {
        memory.clear(CONV);

        verify(repository).deleteByConversationId(CONV);
    }
}
