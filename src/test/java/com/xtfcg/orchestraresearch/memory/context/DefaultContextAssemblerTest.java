package com.xtfcg.orchestraresearch.memory.context;

import com.xtfcg.orchestraresearch.memory.api.context.ContextBlock;
import com.xtfcg.orchestraresearch.memory.api.context.ContextRequest;
import com.xtfcg.orchestraresearch.memory.api.context.ContextSection;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallHit;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallQuery;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallResult;
import com.xtfcg.orchestraresearch.memory.api.preference.PreferenceLoadRequest;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryStatus;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.shortterm.MessageRole;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.working.PlanItemStatus;
import com.xtfcg.orchestraresearch.memory.api.working.ResumeView;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import com.xtfcg.orchestraresearch.memory.config.ContextProperties;
import com.xtfcg.orchestraresearch.memory.longterm.LongTermMemoryService;
import com.xtfcg.orchestraresearch.memory.longterm.PreferenceService;
import com.xtfcg.orchestraresearch.memory.shortterm.SessionMemoryService;
import com.xtfcg.orchestraresearch.memory.working.WorkingMemoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DefaultContextAssemblerTest {

    private SessionMemoryService sessionMemoryService;
    private WorkingMemoryService workingMemoryService;
    private LongTermMemoryService longTermMemoryService;
    private PreferenceService preferenceService;
    private DefaultContextAssembler assembler;

    @BeforeEach
    void setUp() {
        sessionMemoryService = mock(SessionMemoryService.class);
        workingMemoryService = mock(WorkingMemoryService.class);
        longTermMemoryService = mock(LongTermMemoryService.class);
        preferenceService = mock(PreferenceService.class);
        assembler = new DefaultContextAssembler(sessionMemoryService, workingMemoryService,
                longTermMemoryService, preferenceService, new ContextProperties());
    }

    private static SessionState session() {
        return SessionState.builder()
                .conversationId("conv-1")
                .rollingSummary("会话摘要")
                .recentMessages(List.of(
                        SessionState.RecentMessage.builder()
                                .role(MessageRole.USER).text("上一轮问题").taskId("task-0").at(1L).build(),
                        SessionState.RecentMessage.builder()
                                .role(MessageRole.ASSISTANT).text("上一轮回答").taskId("task-0").at(2L).build()))
                .activeConstraints(List.of(TaskState.Constraint.builder()
                        .id("c1").text("本次用中文").source(MemorySource.USER_EXPLICIT)
                        .temporary(true).observedAt(3L).build()))
                .build();
    }

    private static TaskState working() {
        return TaskState.builder()
                .goal("调研新能源汽车")
                .constraints(List.of(TaskState.Constraint.builder()
                        .id("c1").text("报告用中文").source(MemorySource.USER_EXPLICIT).build()))
                .plan(List.of(TaskState.PlanItem.builder()
                        .id("solo#0").agent("researcherAgent").description("采集数据")
                        .status(PlanItemStatus.DONE).round(1).ordinal(0).build()))
                .toolResults(List.of(TaskState.ToolResultRef.builder()
                        .stepId("solo#0").tool("researcherAgent").status("DONE")
                        .summary("采集完成").observedAt(1L).build()))
                .facts(List.of(TaskState.Fact.builder()
                        .key("market.size").text("增长 30%").source(MemorySource.VERIFIED_TOOL)
                        .confidence(0.9).observedAt(2L).build()))
                .rollingSummary("工作摘要")
                .status(TaskStatus.RUNNING)
                .updatedAt(3L)
                .build();
    }

    private static UserPreference preference() {
        return UserPreference.builder()
                .id(20L).scope(MemoryScope.GLOBAL).ownerKey("user-1")
                .prefKey("report.language").prefValue("中文")
                .confidence(0.95).source(MemorySource.USER_EXPLICIT)
                .status(MemoryStatus.ACTIVE).build();
    }

    private static RecallHit hit(MemoryType type) {
        return RecallHit.builder()
                .type(type).id(10L).memoryKey("market.size").value("增长 30%")
                .score(0.8).confidence(0.9).source(MemorySource.VERIFIED_TOOL)
                .updatedAt(4L).build();
    }

    private ContextRequest request(int budget, boolean includeLongTerm) {
        return ContextRequest.builder()
                .conversationId("conv-1").userId("user-1").ownerKey("conv-1")
                .taskId("task-1").taskText("调研新能源汽车")
                .tokenBudget(budget).includeLongTerm(includeLongTerm)
                .build();
    }

    @Test
    void assemblesFixedSectionOrderWithPreferencesAndLongTerm() {
        when(sessionMemoryService.load("conv-1")).thenReturn(session());
        when(workingMemoryService.merge("task-1")).thenReturn(working());
        when(preferenceService.load(new PreferenceLoadRequest("conv-1", "user-1"))).thenReturn(List.of(preference()));
        when(longTermMemoryService.recall(any())).thenAnswer(invocation -> {
            RecallQuery query = invocation.getArgument(0);
            var type = query.getTypes().get(0);
            return RecallResult.builder().hits(List.of(hit(type))).build();
        });

        var bundle = assembler.assemble(request(6000, true));

        assertThat(bundle.getBlocks()).extracting(ContextBlock::getSection).containsExactly(
                ContextSection.TASK,
                ContextSection.USER_PREFERENCES,
                ContextSection.WORKING_STATE,
                ContextSection.SESSION_SUMMARY,
                ContextSection.LONG_TERM_SEMANTIC,
                ContextSection.LONG_TERM_EPISODIC,
                ContextSection.RECENT_TURNS);
        assertThat(bundle.getOmittedSections()).isEmpty();
        assertThat(bundle.getBlocks().get(1).getContent())
                .contains("用户长期偏好").contains("report.language: 中文");
        assertThat(bundle.getBlocks().get(2).getContent())
                .contains("调研新能源汽车").contains("采集数据").contains("增长 30%");
        assertThat(bundle.getBlocks().get(4).getContent()).contains("长期语义记忆");
        assertThat(bundle.getBlocks().get(6).getContent()).contains("上一轮问题");
    }

    @Test
    void taskAndPreferencesAreNeverOmittedByBudget() {
        when(sessionMemoryService.load("conv-1")).thenReturn(session());
        when(workingMemoryService.merge("task-1")).thenReturn(working());
        when(preferenceService.load(new PreferenceLoadRequest("conv-1", "user-1"))).thenReturn(List.of(preference()));
        when(longTermMemoryService.recall(any())).thenReturn(
                RecallResult.builder().hits(List.of()).build());

        var bundle = assembler.assemble(request(1, true));

        assertThat(bundle.getBlocks()).extracting(ContextBlock::getSection)
                .contains(ContextSection.TASK, ContextSection.USER_PREFERENCES);
        assertThat(bundle.getOmittedSections())
                .contains(ContextSection.WORKING_STATE, ContextSection.RECENT_TURNS,
                        ContextSection.SESSION_SUMMARY);
    }

    @Test
    void preferenceMaxItemsTruncatesAndNotes() {
        var props = new ContextProperties();
        props.setPreferenceMaxItems(1);
        assembler = new DefaultContextAssembler(sessionMemoryService, workingMemoryService,
                longTermMemoryService, preferenceService, props);
        when(sessionMemoryService.load("conv-1")).thenReturn(SessionState.builder().conversationId("conv-1").build());
        when(preferenceService.load(new PreferenceLoadRequest("conv-1", "user-1"))).thenReturn(List.of(
                UserPreference.builder().scope(MemoryScope.GLOBAL).ownerKey("user-1")
                        .prefKey("a").prefValue("1").status(MemoryStatus.ACTIVE).build(),
                UserPreference.builder().scope(MemoryScope.GLOBAL).ownerKey("user-1")
                        .prefKey("b").prefValue("2").status(MemoryStatus.ACTIVE).build()));

        var bundle = assembler.assemble(request(6000, false));

        var preferences = bundle.getBlocks().stream()
                .filter(block -> block.getSection() == ContextSection.USER_PREFERENCES)
                .findFirst().orElseThrow();
        assertThat(preferences.getContent()).contains("a: 1").doesNotContain("b: 2")
                .contains("已截断");
    }

    @Test
    void emptyWorkingStateIsSkippedAndResumeViewIsUsed() {
        var resume = ResumeView.builder()
                .targetTask("上次任务")
                .subTaskChain(List.of(ResumeView.SubTaskSnapshot.builder()
                        .agent("researcherAgent").subTask("采集").maxStep(4)
                        .status(PartitionStatus.COMPLETED).ordinal(0).build()))
                .executedIndex(1).build();
        when(sessionMemoryService.load("conv-1")).thenReturn(SessionState.builder().conversationId("conv-1").build());
        when(workingMemoryService.merge("task-1")).thenReturn(TaskState.builder().status(TaskStatus.RUNNING).build());
        when(preferenceService.load(new PreferenceLoadRequest("conv-1", "user-1"))).thenReturn(List.of());
        when(longTermMemoryService.recall(any())).thenReturn(RecallResult.builder().hits(List.of()).build());

        var request = request(6000, false).toBuilder().resumeView(resume).build();
        var bundle = assembler.assemble(request);

        assertThat(bundle.getBlocks()).extracting(ContextBlock::getSection)
                .contains(ContextSection.RESUME_VIEW, ContextSection.TASK)
                .doesNotContain(ContextSection.WORKING_STATE);
        assertThat(bundle.getBlocks().stream()
                .filter(block -> block.getSection() == ContextSection.RESUME_VIEW)
                .findFirst().orElseThrow().getContent())
                .contains("上次任务").contains("不是当前任务");
    }

    @Test
    void longTermDisabledSkipsRecallAndFailuresDegrade() {
        when(sessionMemoryService.load("conv-1")).thenReturn(SessionState.builder().conversationId("conv-1").build());
        when(preferenceService.load(any(PreferenceLoadRequest.class)))
                .thenThrow(new RuntimeException("db down"));
        when(workingMemoryService.merge(anyString())).thenThrow(new RuntimeException("redis down"));

        var bundle = assembler.assemble(request(6000, false));

        assertThat(bundle.getBlocks()).extracting(ContextBlock::getSection)
                .contains(ContextSection.TASK)
                .doesNotContain(ContextSection.USER_PREFERENCES, ContextSection.WORKING_STATE);
        verify(longTermMemoryService, never()).recall(any());
    }

    @Test
    void cachesInRequestAvoidSecondRead() {
        var request = request(6000, true).toBuilder()
                .sessionState(SessionState.builder().conversationId("conv-1").build())
                .preferenceCache(List.of(preference()))
                .semanticRecallCache(List.of(hit(MemoryType.SEMANTIC)))
                .episodicRecallCache(List.of(hit(MemoryType.EPISODIC)))
                .build();
        when(workingMemoryService.merge("task-1")).thenReturn(TaskState.builder().status(TaskStatus.RUNNING).build());

        var bundle = assembler.assemble(request);

        assertThat(bundle.getBlocks()).extracting(ContextBlock::getSection)
                .contains(ContextSection.LONG_TERM_SEMANTIC, ContextSection.LONG_TERM_EPISODIC);
        verifyNoInteractions(sessionMemoryService, preferenceService, longTermMemoryService);
    }
}
