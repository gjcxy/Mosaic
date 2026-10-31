package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 上下文装配请求参数。 */
@Data
@Builder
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
}
