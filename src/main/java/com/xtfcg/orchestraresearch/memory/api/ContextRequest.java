package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** 上下文装配请求参数。 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ContextRequest {

    private String conversationId;
    private String userId;
    private String ownerKey;
    private String taskId;
    private String taskText;
    private int tokenBudget;
    private boolean includeLongTerm;
    private SessionState sessionState;
    private ResumeView resumeView;
    private List<UserPreference> preferenceCache;
    private List<RecallHit> semanticRecallCache;
    private List<RecallHit> episodicRecallCache;
}
