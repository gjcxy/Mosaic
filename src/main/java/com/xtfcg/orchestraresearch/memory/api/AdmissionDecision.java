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
public class AdmissionDecision {

    private String candidateId;
    private boolean accepted;
    private AdmissionOutcome outcome;
    @Builder.Default
    private List<RuleResult> ruleResults = new ArrayList<>();
    private String reason;
    private long decidedAt;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RuleResult {
        private String ruleId;
        private boolean passed;
        private String reason;
    }
}
