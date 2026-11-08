package com.xtfcg.orchestraresearch.memory.shortterm;

import com.xtfcg.orchestraresearch.memory.MemorySummarizer;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySchemaVersion;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.shortterm.MessageRole;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.shortterm.TaskSummary;
import com.xtfcg.orchestraresearch.memory.config.SessionMemoryProperties;
import com.xtfcg.orchestraresearch.memory.storage.SessionStateStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DefaultSessionMemoryServiceTest {

    private SessionStateStore store;
    private MemorySummarizer summarizer;
    private SessionMemoryProperties props;
    private DefaultSessionMemoryService service;

    @BeforeEach
    void setUp() {
        store = mock(SessionStateStore.class);
        summarizer = mock(MemorySummarizer.class);
        props = new SessionMemoryProperties();
        service = new DefaultSessionMemoryService(store,
                new SessionSummaryConsolidator(summarizer, props), props);
    }

    private static SessionState.RecentMessage msg(MessageRole role, String text) {
        return SessionState.RecentMessage.builder().role(role).text(text).at(1L).build();
    }

    private static SessionState state(List<SessionState.RecentMessage> recent,
                                      List<SessionState.RecentMessage> overflow,
                                      List<SessionState.TaskRef> refs) {
        return SessionState.builder()
                .conversationId("conv-1")
                .recentMessages(new ArrayList<>(recent))
                .overflowMessages(new ArrayList<>(overflow))
                .taskRefs(new ArrayList<>(refs))
                .updatedAt(1L)
                .expiresAt(System.currentTimeMillis() + 60_000)
                .build();
    }

    @Test
    void loadReturnsEmptyStateWhenMissing() {
        when(store.find("conv-1")).thenReturn(Optional.empty());

        var state = service.load("conv-1");

        assertThat(state.getConversationId()).isEqualTo("conv-1");
        assertThat(state.getSchemaVersion()).isEqualTo(MemorySchemaVersion.CURRENT);
        assertThat(state.getRecentMessages()).isEmpty();
        assertThat(state.getOverflowMessages()).isEmpty();
    }

    @Test
    void addTurnWithinWindowSavesMessagesWithoutSummary() {
        when(store.find("conv-1")).thenReturn(Optional.empty());

        service.addTurn("conv-1", msg(MessageRole.USER, "你好"), msg(MessageRole.ASSISTANT, "收到"));

        var captor = ArgumentCaptor.forClass(SessionState.class);
        verify(store).save(captor.capture());
        var saved = captor.getValue();
        assertThat(saved.getRecentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("你好", "收到");
        assertThat(saved.getRollingSummary()).isBlank();
        assertThat(saved.getOverflowMessages()).isEmpty();
        assertThat(saved.getExpiresAt()).isGreaterThan(saved.getUpdatedAt());
        verifyNoInteractions(summarizer);
    }

    @Test
    void addTurnBeyondWindowSummarizesEvictedMessages() {
        props.setWindowSize(2);
        when(store.find("conv-1")).thenReturn(Optional.of(state(
                List.of(msg(MessageRole.USER, "a"), msg(MessageRole.ASSISTANT, "b")),
                List.of(), List.of())));
        when(summarizer.summarize(anyList())).thenReturn("滚动摘要");

        service.addTurn("conv-1", msg(MessageRole.USER, "c"));

        var captor = ArgumentCaptor.forClass(SessionState.class);
        verify(store).save(captor.capture());
        var saved = captor.getValue();
        assertThat(saved.getRecentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("b", "c");
        assertThat(saved.getRollingSummary()).isEqualTo("滚动摘要");
        assertThat(saved.getOverflowMessages()).isEmpty();
        assertThat(saved.getSummaryUpdatedAt()).isNotNull();
    }

    @Test
    void summaryFailureKeepsEvictedMessagesInOverflow() {
        props.setWindowSize(2);
        when(store.find("conv-1")).thenReturn(Optional.of(state(
                List.of(msg(MessageRole.USER, "a"), msg(MessageRole.ASSISTANT, "b")),
                List.of(), List.of())));
        when(summarizer.summarize(anyList())).thenReturn(null);

        service.addTurn("conv-1", msg(MessageRole.USER, "c"));

        var captor = ArgumentCaptor.forClass(SessionState.class);
        verify(store).save(captor.capture());
        var saved = captor.getValue();
        assertThat(saved.getRecentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("b", "c");
        assertThat(saved.getOverflowMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("a");
        assertThat(saved.getRollingSummary()).isBlank();
    }

    @Test
    void nextTurnRetriesOverflow() {
        props.setWindowSize(2);
        when(store.find("conv-1")).thenReturn(Optional.of(state(
                List.of(msg(MessageRole.ASSISTANT, "b"), msg(MessageRole.USER, "c")),
                List.of(msg(MessageRole.USER, "a")), List.of())));
        when(summarizer.summarize(anyList())).thenReturn("重试摘要");

        service.addTurn("conv-1", msg(MessageRole.ASSISTANT, "d"));

        var captor = ArgumentCaptor.forClass(SessionState.class);
        verify(store).save(captor.capture());
        var saved = captor.getValue();
        assertThat(saved.getOverflowMessages()).isEmpty();
        assertThat(saved.getRollingSummary()).isEqualTo("重试摘要");
        assertThat(saved.getRecentMessages()).extracting(SessionState.RecentMessage::getText)
                .containsExactly("c", "d");
    }

    @Test
    void mergeTaskOutcomeUpsertsAndCapsRefs() {
        props.setMaxTaskRefs(2);
        var refs = List.of(
                SessionState.TaskRef.builder()
                        .taskId("t1").goal("a").status(TaskStatus.SUCCEEDED).endedAt(1L).build(),
                SessionState.TaskRef.builder()
                        .taskId("t2").goal("b").status(TaskStatus.SUCCEEDED).endedAt(2L).build());
        when(store.find("conv-1")).thenReturn(Optional.of(state(List.of(), List.of(), refs)));

        var updated = service.mergeTaskOutcome("conv-1", TaskSummary.builder()
                .taskId("t3").goal("c").status(TaskStatus.SUCCEEDED).summary("完成")
                .artifactRefs(List.of("artifact://r3")).endedAt(3L)
                .build());

        assertThat(updated.getTaskRefs()).extracting(SessionState.TaskRef::getTaskId)
                .containsExactly("t2", "t3");
        assertThat(updated.getLastTaskId()).isEqualTo("t3");
        assertThat(updated.getUnfinishedTaskId()).isNull();
        verify(store).save(updated);
    }

    @Test
    void mergeTaskOutcomeFailedMarksUnfinished() {
        when(store.find("conv-1")).thenReturn(Optional.of(state(List.of(), List.of(), List.of())));

        var updated = service.mergeTaskOutcome("conv-1", TaskSummary.builder()
                .taskId("t1").goal("a").status(TaskStatus.FAILED).summary("失败").endedAt(1L)
                .build());

        assertThat(updated.getUnfinishedTaskId()).isEqualTo("t1");
        assertThat(updated.getLastTaskId()).isEqualTo("t1");
    }

    @Test
    void mergeTaskOutcomeIsIdempotentForSameTask() {
        var existing = SessionState.TaskRef.builder()
                .taskId("t1").goal("old").status(TaskStatus.RUNNING).endedAt(1L).build();
        when(store.find("conv-1")).thenReturn(Optional.of(state(
                List.of(), List.of(), List.of(existing))));

        service.mergeTaskOutcome("conv-1", TaskSummary.builder()
                .taskId("t1").goal("new").status(TaskStatus.SUCCEEDED).summary("done").endedAt(2L)
                .build());

        var captor = ArgumentCaptor.forClass(SessionState.class);
        verify(store).save(captor.capture());
        assertThat(captor.getValue().getTaskRefs()).hasSize(1);
        assertThat(captor.getValue().getTaskRefs().get(0).getGoal()).isEqualTo("new");
    }

    @Test
    void clearDeletesSession() {
        service.clear("conv-1");

        verify(store).delete("conv-1");
    }

    @Test
    void cleanupReportsRemovedSessions() {
        when(store.cleanup()).thenReturn(3);

        var report = service.cleanup();

        assertThat(report.getRemovedSessions()).isEqualTo(3);
        assertThat(report.getRemovedTasks()).isZero();
        assertThat(report.getRemovedPartitions()).isZero();
        assertThat(report.getRemovedEpisodic()).isZero();
        assertThat(report.getRemovedAudit()).isZero();
    }

    @Test
    void blankConversationIdIsIgnored() {
        service.addTurn(" ", msg(MessageRole.USER, "a"));

        verify(store, never()).save(any());
    }
}
