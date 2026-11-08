package com.xtfcg.orchestraresearch.memory.api.longterm;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 长期记忆删除结果。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DeleteResult {

    private DeleteOutcome outcome;
    private Long auditId;
    private String reason;
}
