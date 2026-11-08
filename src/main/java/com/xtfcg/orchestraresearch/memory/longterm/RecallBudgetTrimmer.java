package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.longterm.RecallHit;

import java.util.ArrayList;
import java.util.List;

/**
 * 按字符预算裁剪召回内容：装不下时截断最后一条并标记 omitted，不静默丢弃整条。
 */
public final class RecallBudgetTrimmer {

    private RecallBudgetTrimmer() {
    }

    public static TrimResult trim(List<RecallHit> hits, int maxChars) {
        if (hits == null || hits.isEmpty()) {
            return new TrimResult(List.of(), false);
        }
        var budget = Math.max(1, maxChars);
        var kept = new ArrayList<RecallHit>();
        var used = 0;
        var omitted = false;
        for (var hit : hits) {
            var content = content(hit);
            if (used + content.length() <= budget) {
                kept.add(hit);
                used += content.length();
                continue;
            }
            var remaining = budget - used;
            if (remaining > 0) {
                kept.add(copyWithContent(hit, content.substring(0, remaining)));
            }
            omitted = true;
            break;
        }
        return new TrimResult(kept, omitted);
    }

    private static String content(RecallHit hit) {
        return hit == null || hit.getValue() == null ? "" : hit.getValue();
    }

    private static RecallHit copyWithContent(RecallHit hit, String value) {
        return RecallHit.builder()
                .type(hit.getType())
                .id(hit.getId())
                .memoryKey(hit.getMemoryKey())
                .value(value)
                .score(hit.getScore())
                .confidence(hit.getConfidence())
                .source(hit.getSource())
                .updatedAt(hit.getUpdatedAt())
                .evidence(hit.getEvidence() == null ? new ArrayList<>() : new ArrayList<>(hit.getEvidence()))
                .build();
    }

    public record TrimResult(List<RecallHit> hits, boolean omitted) {
    }
}
