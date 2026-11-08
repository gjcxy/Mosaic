package com.xtfcg.orchestraresearch.memory.api.longterm;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 长期记忆写入结果。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WriteResult {

    private WriteOutcome outcome;
    private Long memoryId;
    private Integer version;
    private Long auditId;
    private String reason;
}
