package com.xtfcg.orchestraresearch.memory.api;

import com.xtfcg.orchestraresearch.memory.api.context.ContextRequest;
import com.xtfcg.orchestraresearch.memory.api.lifecycle.MemorySession;
import com.xtfcg.orchestraresearch.memory.api.longterm.RecallHit;
import com.xtfcg.orchestraresearch.memory.api.preference.UserPreference;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryScope;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryStatus;
import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import com.xtfcg.orchestraresearch.memory.api.shortterm.MessageRole;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.PartitionStatus;
import com.xtfcg.orchestraresearch.memory.api.working.ResumeView;
import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ContextContractJsonTest {

    @Test
    void memorySessionRoundTripPreservesTaskCaches() {
        var sessionState = SessionState.builder()
                .conversationId("conv-1")
                .rollingSummary("摘要")
                .recentMessages(List.of(SessionState.RecentMessage.builder()
                        .role(MessageRole.USER).text("上一轮").taskId("task-0").at(1L).build()))
                .build();
        var resume = ResumeView.builder()
                .targetTask("上次任务")
                .subTaskChain(List.of(ResumeView.SubTaskSnapshot.builder()
                        .agent("researcherAgent").subTask("采集").maxStep(4)
                        .status(PartitionStatus.COMPLETED).ordinal(0).build()))
                .executedIndex(1).build();
        var hit = RecallHit.builder()
                .type(MemoryType.SEMANTIC).id(10L).memoryKey("k")
                .value("v").score(0.8).confidence(0.9)
                .source(MemorySource.VERIFIED_TOOL).updatedAt(2L).build();

        var original = MemorySession.builder()
                .conversationId("conv-1")
                .taskId("task-1")
                .ownerKey("conv-1")
                .userId("user-1")
                .userText("当前任务")
                .resumed(true)
                .finished(false)
                .sessionState(sessionState)
                .resumeView(resume)
                .activePartitions(List.of("root", "solo#0"))
                .preferenceCache(List.of(UserPreference.builder()
                        .id(20L).scope(MemoryScope.GLOBAL).ownerKey("user-1")
                        .prefKey("report.language").prefValue("中文")
                        .status(MemoryStatus.ACTIVE).build()))
                .semanticRecallCache(List.of(hit))
                .episodicRecallCache(List.of())
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), MemorySession.class);

        assertThat(restored.getUserId()).isEqualTo("user-1");
        assertThat(restored.isFinished()).isFalse();
        assertThat(restored.getSessionState().getRollingSummary()).isEqualTo("摘要");
        assertThat(restored.getResumeView().getSubTaskChain()).hasSize(1);
        assertThat(restored.getPreferenceCache()).hasSize(1);
        assertThat(restored.getSemanticRecallCache()).hasSize(1);
        assertThat(restored.getEpisodicRecallCache()).isEmpty();
    }

    @Test
    void contextRequestRoundTripPreservesOptionalCaches() {
        var request = ContextRequest.builder()
                .conversationId("conv-1")
                .userId("user-1")
                .ownerKey("conv-1")
                .taskId("task-1")
                .taskText("当前任务")
                .tokenBudget(6000)
                .includeLongTerm(true)
                .sessionState(SessionState.builder().conversationId("conv-1").build())
                .resumeView(ResumeView.builder().targetTask("上次任务").build())
                .preferenceCache(List.of())
                .semanticRecallCache(List.of())
                .episodicRecallCache(List.of())
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(request), ContextRequest.class);

        assertThat(restored.getUserId()).isEqualTo("user-1");
        assertThat(restored.getTokenBudget()).isEqualTo(6000);
        assertThat(restored.isIncludeLongTerm()).isTrue();
        assertThat(restored.getSessionState().getConversationId()).isEqualTo("conv-1");
        assertThat(restored.getResumeView().getTargetTask()).isEqualTo("上次任务");
        assertThat(restored.getPreferenceCache()).isEmpty();
        assertThat(restored.getSemanticRecallCache()).isEmpty();
        assertThat(restored.getEpisodicRecallCache()).isEmpty();
    }
}
