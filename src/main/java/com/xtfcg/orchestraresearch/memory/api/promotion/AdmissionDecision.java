package com.xtfcg.orchestraresearch.memory.api.promotion;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** 准入裁决结果，包含逐条规则结果与原因。 */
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

    /** 单条准入规则的裁决结果。 */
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
