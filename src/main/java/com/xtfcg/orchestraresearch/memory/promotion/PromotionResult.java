package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.promotion.AdmissionDecision;
import com.xtfcg.orchestraresearch.memory.api.promotion.MemoryCandidate;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次晋升的完整结果：候选与裁决一一对应，accepted 供 Stage 5 写入。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PromotionResult {

    @Builder.Default
    private List<PromotionItem> items = new ArrayList<>();

    public List<MemoryCandidate> acceptedCandidates() {
        return items.stream()
                .filter(item -> item.getDecision() != null && item.getDecision().isAccepted())
                .map(PromotionItem::getCandidate)
                .toList();
    }

    public List<AdmissionDecision> decisions() {
        return items.stream().map(PromotionItem::getDecision).toList();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PromotionItem {
        private MemoryCandidate candidate;
        private AdmissionDecision decision;
    }
}
