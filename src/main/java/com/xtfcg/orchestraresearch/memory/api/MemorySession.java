package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 一次任务内 Agent 使用的记忆会话句柄。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MemorySession {

    private String conversationId;
    private String taskId;
    private String ownerKey;
    private String userId;
    private String userText;
    private boolean resumed;
    private boolean finished;
    private SessionState sessionState;
    private ResumeView resumeView;
    @Builder.Default
    private List<String> activePartitions = new ArrayList<>();
    private List<UserPreference> preferenceCache;
    private List<RecallHit> semanticRecallCache;
    private List<RecallHit> episodicRecallCache;
}
