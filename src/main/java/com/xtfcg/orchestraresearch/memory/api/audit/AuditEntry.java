package com.xtfcg.orchestraresearch.memory.api.audit;

import com.xtfcg.orchestraresearch.memory.api.shared.MemoryType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 长期记忆变更审计记录，append-only。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditEntry {

    private Long auditId;
    private MemoryType memoryType;
    private Long memoryId;
    private String candidateId;
    private String memoryKey;
    private AuditAction action;
    private String oldValue;
    private String newValue;
    private DecisionFactors decisionFactors;
    private String reason;
    private String actor;
    private long createdAt;

    /** 审计时记录的裁决因子。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DecisionFactors {
        private double sourceCredibility;
        private double confidence;
        private long observedAt;
        private int evidenceCount;
    }
}
