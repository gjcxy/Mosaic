package com.xtfcg.orchestraresearch.memory.shortterm;

import com.xtfcg.orchestraresearch.memory.MemorySummarizer;
import com.xtfcg.orchestraresearch.memory.api.shortterm.MessageRole;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.config.SessionMemoryProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SessionSummaryConsolidatorTest {

    private MemorySummarizer summarizer;
    private SessionMemoryProperties props;
    private SessionSummaryConsolidator consolidator;

    @BeforeEach
    void setUp() {
        summarizer = mock(MemorySummarizer.class);
        props = new SessionMemoryProperties();
        consolidator = new SessionSummaryConsolidator(summarizer, props);
    }

    private static SessionState.RecentMessage msg(MessageRole role, String text) {
        return SessionState.RecentMessage.builder().role(role).text(text).at(1L).build();
    }

    private SessionSummaryConsolidator.Result consolidate(String summary,
                                                          List<SessionState.RecentMessage> overflow,
                                                          List<SessionState.RecentMessage> evicted) {
        return consolidator.consolidate(new ConsolidationInput(summary, overflow, evicted));
    }

    @Test
    void successfulMergeClearsOverflowAndIncludesExistingSummary() {
        when(summarizer.summarize(anyList())).thenReturn("新摘要");

        var result = consolidate("旧摘要",
                List.of(msg(MessageRole.USER, "旧问题")),
                List.of(msg(MessageRole.ASSISTANT, "新结果")));

        assertThat(result.rollingSummary()).isEqualTo("新摘要");
        assertThat(result.overflowMessages()).isEmpty();
        assertThat(result.summaryChanged()).isTrue();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Message>> captor = ArgumentCaptor.forClass(List.class);
        verify(summarizer).summarize(captor.capture());
        var input = captor.getValue();
        assertThat(input.get(0)).isInstanceOf(SystemMessage.class);
        assertThat(input.get(0).getText()).contains("旧摘要");
        assertThat(input.get(1)).isInstanceOf(UserMessage.class);
        assertThat(input.get(2)).isInstanceOf(AssistantMessage.class);
    }

    @Test
    void failedMergeKeepsAllPendingMessages() {
        when(summarizer.summarize(anyList())).thenReturn(null);

        var result = consolidate("旧摘要", List.of(),
                List.of(msg(MessageRole.USER, "a"), msg(MessageRole.ASSISTANT, "b")));

        assertThat(result.rollingSummary()).isEqualTo("旧摘要");
        assertThat(result.overflowMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("a", "b");
        assertThat(result.summaryChanged()).isFalse();
    }

    @Test
    void retrySucceedsAfterEarlierFailure() {
        when(summarizer.summarize(anyList())).thenReturn(null);
        var failed = consolidate("",
                List.of(), List.of(msg(MessageRole.USER, "a")));

        when(summarizer.summarize(anyList())).thenReturn("重试摘要");
        var retried = consolidate(failed.rollingSummary(),
                failed.overflowMessages(), List.of(msg(MessageRole.ASSISTANT, "b")));

        assertThat(retried.rollingSummary()).isEqualTo("重试摘要");
        assertThat(retried.overflowMessages()).isEmpty();
    }

    @Test
    void overflowOverCapConvertsOldestToExcerptWithoutLlm() {
        props.setOverflowMax(2);
        when(summarizer.summarize(anyList())).thenReturn(null);

        var result = consolidate("",
                List.of(msg(MessageRole.USER, "m1")),
                List.of(msg(MessageRole.USER, "m2"), msg(MessageRole.ASSISTANT, "m3")));

        assertThat(result.rollingSummary()).contains("[未摘要原文] 用户: m1");
        assertThat(result.overflowMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("m2", "m3");
        assertThat(result.summaryChanged()).isTrue();
    }

    @Test
    void oversizedSummaryIsShrunkWhenNothingPending() {
        props.setSummaryMaxChars(10);
        when(summarizer.summarize(anyList())).thenReturn("短摘要");

        var result = consolidate("这是一段超过上限的会话摘要", List.of(), List.of());

        assertThat(result.rollingSummary()).isEqualTo("短摘要");
        assertThat(result.summaryChanged()).isTrue();
    }

    @Test
    void oversizedSummaryIsKeptWhenShrinkFails() {
        props.setSummaryMaxChars(10);
        when(summarizer.summarize(anyList())).thenReturn(null);

        var result = consolidate("这是一段超过上限的会话摘要", List.of(), List.of());

        assertThat(result.rollingSummary()).isEqualTo("这是一段超过上限的会话摘要");
        assertThat(result.summaryChanged()).isFalse();
    }

    @Test
    void withinLimitAndNoPendingDoesNotCallSummarizer() {
        var result = consolidate("短摘要", List.of(), List.of());

        assertThat(result.rollingSummary()).isEqualTo("短摘要");
        assertThat(result.summaryChanged()).isFalse();
        verifyNoInteractions(summarizer);
    }
}
