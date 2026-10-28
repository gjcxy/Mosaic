package com.xtfcg.orchestraresearch.memory.api;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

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
