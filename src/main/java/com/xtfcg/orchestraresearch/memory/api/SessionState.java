package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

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
