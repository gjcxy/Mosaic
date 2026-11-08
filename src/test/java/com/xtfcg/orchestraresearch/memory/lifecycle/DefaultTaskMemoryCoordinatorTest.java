package com.xtfcg.orchestraresearch.memory.lifecycle;

import com.xtfcg.orchestraresearch.memory.api.context.ContextAssembler;
import com.xtfcg.orchestraresearch.memory.api.context.ContextBundle;
import com.xtfcg.orchestraresearch.memory.api.context.ContextRequest;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.MemorySession;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.SessionStartRequest;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallHit;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallQuery;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallResult;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceLoadRequest;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionOutcome;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.shortterm.TaskSummary;
import com.xtfcg.orchestraresearch.memory.api.working.GroupPartition;
import com.xtfcg.orchestraresearch.memory.api.working.PartialTaskState;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStartRequest;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionWrite;
import com.xtfcg.orchestraresearch.memory.api.working.ResumeView;
import com.xtfcg.orchestraresearch.memory.api.working.TaskIdentity;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import com.xtfcg.orchestraresearch.memory.longterm.LongTermMemoryService;
import com.xtfcg.orchestraresearch.memory.longterm.PreferenceService;
import com.xtfcg.orchestraresearch.memory.promotion.PromotionResult;
import com.xtfcg.orchestraresearch.memory.promotion.PromotionService;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DefaultTaskMemoryCoordinatorTest {

    private WorkingMemoryService workingMemoryService;
    private SessionMemoryService sessionMemoryService;
    private LongTermMemoryService longTermMemoryService;
    private PreferenceService preferenceService;
    private PromotionService promotionService;
    private ContextAssembler contextAssembler;
    private LegacySessionMigrator legacySessionMigrator;
    private LegacyCheckpointBridge legacyCheckpointBridge;
    private DefaultTaskMemoryCoordinator coordinator;

    @BeforeEach
    void setUp() {
        workingMemoryService = mock(WorkingMemoryService.class);
        sessionMemoryService = mock(SessionMemoryService.class);
        longTermMemoryService = mock(LongTermMemoryService.class);
        preferenceService = mock(PreferenceService.class);
        promotionService = mock(PromotionService.class);
        contextAssembler = mock(ContextAssembler.class);
        legacySessionMigrator = mock(LegacySessionMigrator.class);
        legacyCheckpointBridge = mock(LegacyCheckpointBridge.class);
        coordinator = new DefaultTaskMemoryCoordinator(workingMemoryService, sessionMemoryService,
                longTermMemoryService, preferenceService, promotionService, contextAssembler,
                legacySessionMigrator, legacyCheckpointBridge);
    }

    private static SessionState sessionState(String unfinishedTaskId) {
        return SessionState.builder()
                .conversationId("conv-1")
                .unfinishedTaskId(unfinishedTaskId)
                .build();
    }

    private static ResumeView resumeView() {
        return ResumeView.builder()
                .targetTask("上次任务")
                .subTaskChain(List.of(ResumeView.SubTaskSnapshot.builder()
                        .agent("researcherAgent").subTask("采集").maxStep(4)
                        .status(PartitionStatus.COMPLETED).ordinal(0).build()))
                .executedIndex(1).build();
    }

    private static MemoryCandidate candidate(MemoryType type, String id) {
        return MemoryCandidate.builder()
                .candidateId(id).type(type).scope(MemoryScope.CONVERSATION)
                .ownerKey("conv-1").memoryKey(type == MemoryType.PREFERENCE ? "report.language" : "market.size")
                .value("v").summary("s").confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL).observedAt(1L)
                .originTaskId("task-1").originConversationId("conv-1").build();
    }

    private static AdmissionDecision decision(String id, boolean accepted) {
        return AdmissionDecision.builder()
                .candidateId(id).accepted(accepted)
                .outcome(accepted ? AdmissionOutcome.ACCEPT : AdmissionOutcome.REJECT)
                .reason("test").decidedAt(1L).build();
    }

    @Test
    void beginStartsRootPartitionAndUsesWorkingMemoryResume() {
        when(sessionMemoryService.load("conv-1")).thenReturn(sessionState("old-task"));
        when(workingMemoryService.restore("old-task")).thenReturn(Optional.of(resumeView()));

        var session = coordinator.begin(new SessionStartRequest("conv-1", "user-1", "当前任务"));

        assertThat(session.getConversationId()).isEqualTo("conv-1");
        assertThat(session.getUserId()).isEqualTo("user-1");
        assertThat(session.isResumed()).isTrue();
        assertThat(session.getResumeView().getTargetTask()).isEqualTo("上次任务");
        assertThat(session.getActivePartitions()).containsExactly("root");
        verify(legacySessionMigrator).migrate("conv-1");
        verify(workingMemoryService).start(any(TaskIdentity.class),
                eq(new PartitionStartRequest("root", null, 0, 0, "planner", "当前任务")));
    }

    @Test
    void beginFallsBackToLegacyCheckpoint() {
        when(sessionMemoryService.load("conv-1")).thenReturn(sessionState(null));
        when(legacyCheckpointBridge.load("conv-1")).thenReturn(Optional.of(resumeView()));

        var session = coordinator.begin(new SessionStartRequest("conv-1", null, "当前任务"));

        assertThat(session.isResumed()).isTrue();
        assertThat(session.getResumeView()).isNotNull();
    }

    @Test
    void assembleCachesStableSectionsOnce() {
        var session = MemorySession.builder()
                .conversationId("conv-1").taskId("task-1").userText("当前任务")
                .sessionState(sessionState(null))
                .build();
        var preference = UserPreference.builder().prefKey("k").prefValue("v").build();
        when(preferenceService.load(new PreferenceLoadRequest("conv-1", null))).thenReturn(List.of(preference));
        when(longTermMemoryService.recall(any())).thenAnswer(invocation -> {
            RecallQuery query = invocation.getArgument(0);
            return RecallResult.builder().hits(List.of(RecallHit.builder()
                    .type(query.getTypes().get(0)).value("hit").build())).build();
        });
        when(contextAssembler.assemble(any())).thenReturn(ContextBundle.builder().build());

        coordinator.assemble(session, 6000);
        coordinator.assemble(session, 6000);

        verify(preferenceService, times(1)).load(new PreferenceLoadRequest("conv-1", null));
        verify(longTermMemoryService, times(2)).recall(any());
        var captor = ArgumentCaptor.forClass(ContextRequest.class);
        verify(contextAssembler, times(2)).assemble(captor.capture());
        assertThat(captor.getValue().getPreferenceCache()).containsExactly(preference);
        assertThat(captor.getValue().getSemanticRecallCache()).hasSize(1);
        assertThat(captor.getValue().getEpisodicRecallCache()).hasSize(1);
    }

    @Test
    void stepStartedAndCompletedWriteWorkingMemory() {
        var session = MemorySession.builder()
                .conversationId("conv-1").taskId("task-1").activePartitions(new java.util.ArrayList<>()).build();
        var partition = GroupPartition.builder().build();
        when(workingMemoryService.start(any(),
                eq(new PartitionStartRequest("solo#0", null, 1, 1, "researcherAgent", "采集"))))
                .thenReturn(partition);
        var write = PartitionWrite.builder().taskId("task-1").groupId("solo#0")
                .partial(PartialTaskState.builder().build()).build();

        assertThat(coordinator.onStepStarted(session,
                new PartitionStartRequest("solo#0", null, 1, 1, "researcherAgent", "采集")))
                .isSameAs(partition);
        coordinator.onStepCompleted(session, write);

        verify(workingMemoryService).start(any(),
                eq(new PartitionStartRequest("solo#0", null, 1, 1, "researcherAgent", "采集")));
        verify(workingMemoryService).append(write);
        assertThat(session.getActivePartitions()).containsExactly("solo#0");
    }

    @Test
    void taskFinishedWritesShortTermAndPromotesAccepted() {
        var session = MemorySession.builder()
                .conversationId("conv-1").taskId("task-1").userText("当前任务")
                .userId("user-1")
                .sessionState(sessionState(null))
                .build();
        var merged = TaskState.builder().goal("当前任务").status(TaskStatus.SUCCEEDED).build();
        when(workingMemoryService.merge("task-1")).thenReturn(merged);
        var semantic = candidate(MemoryType.SEMANTIC, "c1");
        var preference = candidate(MemoryType.PREFERENCE, "c2");
        var rejected = candidate(MemoryType.SEMANTIC, "c3");
        when(promotionService.promote(any(), eq(merged), any())).thenReturn(
                PromotionResult.builder().items(List.of(
                        PromotionResult.PromotionItem.builder()
                                .candidate(semantic).decision(decision("c1", true)).build(),
                        PromotionResult.PromotionItem.builder()
                                .candidate(preference).decision(decision("c2", true)).build(),
                        PromotionResult.PromotionItem.builder()
                                .candidate(rejected).decision(decision("c3", false)).build()))
                        .build());

        coordinator.onTaskFinished(session, TaskOutcome.builder()
                .finalResult("最终报告").status(TaskStatus.SUCCEEDED).build());

        assertThat(session.isFinished()).isTrue();
        verify(workingMemoryService).finish(any(TaskIdentity.class), eq(TaskStatus.SUCCEEDED), any());
        var messagesCaptor = ArgumentCaptor.forClass(SessionState.RecentMessage[].class);
        verify(sessionMemoryService).addTurn(eq("conv-1"), messagesCaptor.capture());
        assertThat(messagesCaptor.getValue()).hasSize(2);
        verify(sessionMemoryService).mergeTaskOutcome(eq("conv-1"), any(TaskSummary.class));
        verify(longTermMemoryService).apply(eq(semantic), any());
        var preferenceCaptor = ArgumentCaptor.forClass(MemoryCandidate.class);
        verify(preferenceService).apply(preferenceCaptor.capture(), any());
        assertThat(preferenceCaptor.getValue().getUserId()).isEqualTo("user-1");
        verify(longTermMemoryService).auditRejection(eq(rejected), any());

        coordinator.onTaskFinished(session, TaskOutcome.builder()
                .finalResult("最终报告").status(TaskStatus.SUCCEEDED).build());
        verify(promotionService, times(1)).promote(any(), any(), any());
    }

    @Test
    void taskCancelledSkipsPromotionAndMarksUnfinished() {
        var session = MemorySession.builder()
                .conversationId("conv-1").taskId("task-1").userText("当前任务")
                .sessionState(sessionState(null))
                .build();

        coordinator.onTaskCancelled(session, "用户取消");

        assertThat(session.isFinished()).isTrue();
        verify(workingMemoryService).finish(any(TaskIdentity.class), eq(TaskStatus.CANCELLED), any());
        var captor = ArgumentCaptor.forClass(TaskSummary.class);
        verify(sessionMemoryService).mergeTaskOutcome(eq("conv-1"), captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(TaskStatus.CANCELLED);
        assertThat(captor.getValue().getSummary()).isEqualTo("用户取消");
        verify(sessionMemoryService, never()).addTurn(anyString(),
                any(SessionState.RecentMessage[].class));
        verifyNoInteractions(promotionService);
    }

    @Test
    void failuresDegradeWithoutThrowing() {
        when(sessionMemoryService.load("conv-1")).thenThrow(new RuntimeException("redis down"));
        when(workingMemoryService.start(any(), any(PartitionStartRequest.class)))
                .thenThrow(new RuntimeException("max partitions"));
        doThrow(new RuntimeException("db down")).when(legacySessionMigrator).migrate("conv-1");

        var session = coordinator.begin(new SessionStartRequest("conv-1", null, "任务"));

        assertThat(session).isNotNull();
        assertThat(session.getSessionState()).isNotNull();
    }
}
