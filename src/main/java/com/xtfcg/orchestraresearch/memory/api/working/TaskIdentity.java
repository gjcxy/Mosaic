package com.xtfcg.orchestraresearch.memory.api.working;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 任务身份：会话 ID 与任务 ID。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskIdentity {

    private String conversationId;
    private String taskId;
}
