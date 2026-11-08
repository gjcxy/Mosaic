package com.xtfcg.orchestraresearch.memory.api;

import com.xtfcg.orchestraresearch.memory.api.shared.MemorySchemaVersion;
import com.xtfcg.orchestraresearch.memory.api.shared.MemorySource;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.shortterm.MessageRole;
import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SessionStateJsonTest {

    @Test
    void jsonRoundTripPreservesWindowAndSummary() {
        var original = SessionState.builder()
                .conversationId("conv-1")
                .rollingSummary("用户偏好中文报告")
                .recentMessages(List.of(
                        SessionState.RecentMessage.builder()
                                .role(MessageRole.USER).text("调研新能源汽车").taskId("task-1").at(1L).build(),
                        SessionState.RecentMessage.builder()
                                .role(MessageRole.ASSISTANT).text("已完成初稿").taskId("task-1").at(2L).build(),
                        SessionState.RecentMessage.builder()
                                .role(MessageRole.USER).text("再补充出口数据").taskId("task-2").at(3L).build()))
                .overflowMessages(List.of(
                        SessionState.RecentMessage.builder()
                                .role(MessageRole.USER).text("待摘要消息").taskId("task-2").at(9L).build()))
                .lastTaskId("task-2")
                .unfinishedTaskId("task-2")
                .taskRefs(List.of(SessionState.TaskRef.builder()
                        .taskId("task-1")
                        .goal("调研新能源汽车")
                        .status(TaskStatus.SUCCEEDED)
                        .summary("初稿完成")
                        .artifactRefs(List.of("artifact://r1"))
                        .endedAt(4L)
                        .build()))
                .activeConstraints(List.of(TaskState.Constraint.builder()
                        .id("c1")
                        .text("这次先给 3 条")
                        .source(MemorySource.USER_EXPLICIT)
                        .temporary(true)
                        .observedAt(5L)
                        .build()))
                .summaryUpdatedAt(6L)
                .updatedAt(7L)
                .expiresAt(8L)
                .build();

        var restored = JSONUtil.toBean(JSONUtil.toJsonStr(original), SessionState.class);

        assertThat(restored.getSchemaVersion()).isEqualTo(MemorySchemaVersion.CURRENT);
        assertThat(restored.getConversationId()).isEqualTo("conv-1");
        assertThat(restored.getRollingSummary()).isEqualTo("用户偏好中文报告");
        assertThat(restored.getRecentMessages()).hasSize(3);
        assertThat(restored.getRecentMessages().get(0).getRole()).isEqualTo(MessageRole.USER);
        assertThat(restored.getRecentMessages().get(2).getTaskId()).isEqualTo("task-2");
        assertThat(restored.getOverflowMessages()).hasSize(1);
        assertThat(restored.getOverflowMessages().get(0).getText()).isEqualTo("待摘要消息");
        assertThat(restored.getLastTaskId()).isEqualTo("task-2");
        assertThat(restored.getUnfinishedTaskId()).isEqualTo("task-2");
        assertThat(restored.getTaskRefs().get(0).getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(restored.getTaskRefs().get(0).getArtifactRefs()).containsExactly("artifact://r1");
        assertThat(restored.getActiveConstraints().get(0).isTemporary()).isTrue();
        assertThat(restored.getSummaryUpdatedAt()).isEqualTo(6L);
        assertThat(restored.getUpdatedAt()).isEqualTo(7L);
        assertThat(restored.getExpiresAt()).isEqualTo(8L);
    }
}
