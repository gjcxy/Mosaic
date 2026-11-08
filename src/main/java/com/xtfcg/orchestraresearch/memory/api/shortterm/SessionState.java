package com.xtfcg.orchestraresearch.memory.api.shortterm;

import com.xtfcg.orchestraresearch.memory.api.shared.MemorySchemaVersion;
import com.xtfcg.orchestraresearch.memory.api.shared.TaskStatus;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 短期记忆的会话状态：原文窗口、滚动摘要与任务引用。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SessionState {

    @Builder.Default
    private String schemaVersion = MemorySchemaVersion.CURRENT;
    private String conversationId;
    private String rollingSummary;
    @Builder.Default
    private List<RecentMessage> recentMessages = new ArrayList<>();
    @Builder.Default
    private List<RecentMessage> overflowMessages = new ArrayList<>();
    private String lastTaskId;
    private String unfinishedTaskId;
    @Builder.Default
    private List<TaskRef> taskRefs = new ArrayList<>();
    @Builder.Default
    private List<TaskState.Constraint> activeConstraints = new ArrayList<>();
    private Long summaryUpdatedAt;
    private long updatedAt;
    private long expiresAt;

    /** 窗口中的一条原文消息。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RecentMessage {
        private MessageRole role;
        private String text;
        private String taskId;
        private long at;
    }

    /** 会话内已完成/未完成任务的任务引用。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TaskRef {
        private String taskId;
        private String goal;
        private TaskStatus status;
        private String summary;
        @Builder.Default
        private List<String> artifactRefs = new ArrayList<>();
        private long endedAt;
    }
}
